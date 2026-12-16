package com.opsdeck.app.model

import com.opsdeck.app.model.HttpTransport.safeString
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.security.PrivateKey
import java.security.Signature
import java.util.UUID

/**
 * Direct Google Cloud Platform (GCP) Compute Engine REST client using Service Account JWT OAuth2 (RS256).
 * Rotates a VM's ephemeral External NAT IP directly from the phone while preserving its existing
 * `networkTier` (e.g. `STANDARD` on `e2-micro` Always Free Tier).
 */
object GcpIpRotator {

    private const val TAG = "GcpIpRotator"
    private const val COMPUTE_SCOPE = "https://www.googleapis.com/auth/compute"

    internal data class ParsedServiceAccount(
        val projectId: String,
        val clientEmail: String,
        val privateKeyPem: String,
        val tokenUri: String
    )

    internal fun parseServiceAccountJson(rawJson: String): Result<ParsedServiceAccount> = runCatching {
        val obj = JsonParser.parseString(rawJson.trim()).takeIf { it.isJsonObject }?.asJsonObject
            ?: return Result.failure(IllegalArgumentException("Service account JSON must be a JSON object"))
        val projectId = obj.safeString("project_id")
        val clientEmail = obj.safeString("client_email")
        val privateKey = obj.safeString("private_key")
        val tokenUri = obj.safeString("token_uri").ifBlank { "https://oauth2.googleapis.com/token" }
        require(projectId.isNotBlank()) { "Missing project_id in GCP Service Account JSON" }
        require(clientEmail.isNotBlank()) { "Missing client_email in GCP Service Account JSON" }
        require(privateKey.contains("PRIVATE KEY")) { "Missing private_key in GCP Service Account JSON" }
        ParsedServiceAccount(projectId, clientEmail, privateKey, tokenUri)
    }

    suspend fun rotateEphemeralPublicIp(
        account: GcpCloudAccount,
        fallbackInstanceName: String = com.opsdeck.app.config.AppCatalog.current.gcp.nodeHostnames.firstOrNull().orEmpty()
    ): Result<CloudIpRotationResult> = withContext(Dispatchers.IO) {
        val sa = parseServiceAccountJson(account.serviceAccountJson).getOrElse { err ->
            return@withContext Result.failure(err)
        }
        val zone = account.zone.trim()
        val cleanFallback = fallbackInstanceName.trim()
        val defaultInstance = com.opsdeck.app.config.AppCatalog.current.gcp.nodeHostnames.firstOrNull().orEmpty()
        val instanceName = if (cleanFallback.isNotBlank() && !cleanFallback.equals(defaultInstance, ignoreCase = true)) {
            cleanFallback
        } else {
            account.instanceName.trim().ifBlank { cleanFallback }.ifBlank { defaultInstance }
        }
        if (zone.isBlank() || instanceName.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("GCP zone and instance name are required."))
        }

        val privateKey = runCatching { OciIpRotator.parseRsaPrivateKey(sa.privateKeyPem) }.getOrElse { err ->
            return@withContext Result.failure(IllegalArgumentException("Invalid GCP private_key PEM: ${err.message}", err))
        }

        try {
            val accessToken = fetchOAuthAccessToken(sa, privateKey).getOrElse { err ->
                return@withContext Result.failure(err)
            }

            val baseInstanceUrl = "https://compute.googleapis.com/compute/v1/projects/${urlEnc(sa.projectId)}/zones/${urlEnc(zone)}/instances/${urlEnc(instanceName)}"

            // 1. Inspect current instance networkInterface, accessConfig name, and networkTier
            val (getCode, getBody) = gcpRequest("GET", baseInstanceUrl, accessToken, null)
            if (getCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("GCP get instance failed (HTTP $getCode): ${getBody.take(180)}"))
            }
            val instJson = JsonParser.parseString(getBody).asJsonObject
            val nic0 = instJson.getAsJsonArray("networkInterfaces")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                ?: return@withContext Result.failure(IllegalStateException("GCP instance '$instanceName' has no networkInterfaces"))
            val nicName = nic0.safeString("name").ifBlank { "nic0" }
            val existingAc = nic0.getAsJsonArray("accessConfigs")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            val acName = existingAc?.safeString("name").orEmpty()
                .ifBlank { account.accessConfigName.trim().ifBlank { "External NAT" } }
            val networkTier = existingAc?.safeString("networkTier").orEmpty().ifBlank { "STANDARD" }
            val oldNatIp = existingAc?.safeString("natIP").orEmpty()

            // 2. Delete existing External NAT access config (if present). requestId makes a re-send a no-op.
            val providerLabel = "Google Cloud ($zone)"
            if (existingAc != null) {
                val delUrl = "$baseInstanceUrl/deleteAccessConfig?accessConfig=${urlEnc(acName)}&networkInterface=${urlEnc(nicName)}" +
                    "&requestId=${UUID.randomUUID()}"
                val (delCode, delBody) = gcpRequest("POST", delUrl, accessToken, "")
                if (delCode !in 200..299) {
                    return@withContext Result.failure(IllegalStateException("GCP deleteAccessConfig failed (HTTP $delCode): ${delBody.take(180)}"))
                }
                val delOpName = JsonParser.parseString(delBody).takeIf { it.isJsonObject }?.asJsonObject?.safeString("name").orEmpty()
                if (delOpName.isNotBlank()) {
                    waitForZoneOperation(sa.projectId, zone, delOpName, accessToken).getOrElse { err ->
                        return@withContext Result.failure(
                            CloudIpPartialFailureException(
                                providerLabel = providerLabel,
                                oldPublicIp = oldNatIp,
                                reason = "GCP deleteAccessConfig submitted but confirmation failed: ${err.message}",
                                cause = err
                            )
                        )
                    }
                }
            }

            // 3. Add a fresh ephemeral External NAT access config preserving networkTier.
            // One requestId per logical add, reused across retries so GCP never applies it twice. After an operation
            // that GCP confirmed as failed, a new id is needed: re-sending the old one just returns the failed op.
            fun newAddUrl() = "$baseInstanceUrl/addAccessConfig?networkInterface=${urlEnc(nicName)}&requestId=${UUID.randomUUID()}"
            var addUrl = newAddUrl()
            val addPayload = JsonObject().apply {
                addProperty("type", "ONE_TO_ONE_NAT")
                addProperty("name", acName)
                addProperty("networkTier", networkTier)
            }.toString()
            var addFailure = ""
            var addErr: Exception? = null
            for (attempt in 1..3) {
                if (attempt > 1) {
                    delay(1_500L * attempt)
                    // A previous attempt may have landed (lost response / op timeout): check before re-sending.
                    val current = readCurrentNatIp(baseInstanceUrl, accessToken)
                    if (!current.isNullOrBlank()) break
                }
                try {
                    val (addCode, addBody) = gcpRequest("POST", addUrl, accessToken, addPayload)
                    addErr = null
                    if (addCode in 200..299) {
                        val addOpName = JsonParser.parseString(addBody).takeIf { it.isJsonObject }?.asJsonObject?.safeString("name").orEmpty()
                        val opResult = if (addOpName.isNotBlank()) {
                            waitForZoneOperation(sa.projectId, zone, addOpName, accessToken)
                        } else {
                            Result.success(Unit)
                        }
                        if (opResult.isSuccess) {
                            addFailure = ""
                            break
                        }
                        addFailure = opResult.exceptionOrNull()?.message ?: "zone operation failed"
                        addUrl = newAddUrl()
                        continue
                    }
                    addFailure = "HTTP $addCode: ${addBody.take(180)}"
                    val retryableHttp = addCode == 409 || addCode == 429 || addCode in 500..599
                    if (!retryableHttp) break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: java.io.IOException) {
                    addErr = e
                    addFailure = e.message ?: e.javaClass.simpleName
                }
            }

            // 4. Read back the newly assigned natIP
            val newNatIp = readCurrentNatIp(baseInstanceUrl, accessToken).orEmpty()

            if (!IpAddressValidator.isValidIpv4(newNatIp)) {
                val reason = "GCP addAccessConfig did not yield a valid natIP ('$newNatIp')" +
                    if (addFailure.isNotBlank()) ": $addFailure" else ""
                if (existingAc != null) {
                    return@withContext Result.failure(
                        CloudIpPartialFailureException(
                            providerLabel = providerLabel,
                            oldPublicIp = oldNatIp,
                            reason = reason,
                            cause = addErr
                        )
                    )
                }
                return@withContext Result.failure(IllegalStateException(reason, addErr))
            }

            SafeLog.i(TAG, "Rotated GCP ($zone/$instanceName) Public IP: $oldNatIp -> $newNatIp (tier=$networkTier)")
            Result.success(
                CloudIpRotationResult(
                    newPublicIp = newNatIp,
                    providerLabel = providerLabel,
                    detail = "Rotated $networkTier ephemeral natIP on $instanceName (${oldNatIp.ifBlank { "none" }} -> $newNatIp)."
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w(TAG, "rotateEphemeralPublicIp($zone/$instanceName)", e)
            Result.failure(e)
        }
    }

    internal fun buildSignedJwtAssertion(
        sa: ParsedServiceAccount,
        privateKey: PrivateKey,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val header = """{"alg":"RS256","typ":"JWT"}"""
        val claims = JsonObject().apply {
            addProperty("iss", sa.clientEmail)
            addProperty("scope", COMPUTE_SCOPE)
            addProperty("aud", sa.tokenUri)
            addProperty("iat", nowEpochSec)
            addProperty("exp", nowEpochSec + 300L)
        }.toString()
        val signingInput = "${base64UrlNoPad(header.toByteArray(Charsets.UTF_8))}.${base64UrlNoPad(claims.toByteArray(Charsets.UTF_8))}"
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(signingInput.toByteArray(Charsets.UTF_8))
        }.sign()
        return "$signingInput.${base64UrlNoPad(sig)}"
    }

    private suspend fun fetchOAuthAccessToken(
        sa: ParsedServiceAccount,
        privateKey: PrivateKey
    ): Result<String> {
        val assertion = buildSignedJwtAssertion(sa, privateKey)
        val form = "grant_type=${urlEnc("urn:ietf:params:oauth:grant-type:jwt-bearer")}&assertion=${urlEnc(assertion)}"
        return try {
            val resp = HttpTransport.executeSuspend(
                method = "POST",
                url = sa.tokenUri,
                body = form.toByteArray(Charsets.UTF_8),
                contentType = "application/x-www-form-urlencoded",
                connectTimeoutMs = 10_000,
                readTimeoutMs = 15_000
            )
            if (!resp.isSuccessful) {
                return Result.failure(IllegalStateException("GCP OAuth2 token failed (HTTP ${resp.code}): ${HttpTransport.extractJsonError(resp.body, 180)}"))
            }
            val token = JsonParser.parseString(resp.body).takeIf { it.isJsonObject }?.asJsonObject?.safeString("access_token").orEmpty()
            if (token.isBlank()) Result.failure(IllegalStateException("GCP OAuth2 response missing access_token"))
            else Result.success(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun isNonRetryableOpPollStatus(httpCode: Int): Boolean =
        httpCode in 400..499 && httpCode != 429

    private suspend fun waitForZoneOperation(
        projectId: String,
        zone: String,
        opName: String,
        accessToken: String
    ): Result<Unit> {
        val opUrl = "https://compute.googleapis.com/compute/v1/projects/${urlEnc(projectId)}/zones/${urlEnc(zone)}/operations/${urlEnc(opName)}"
        var consecutiveIoErrors = 0
        repeat(20) {
            val pollResult = try {
                gcpRequest("GET", opUrl, accessToken, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                consecutiveIoErrors++
                SafeLog.w(TAG, "waitForZoneOperation($opName) transient IO error #$consecutiveIoErrors: ${e.message}")
                if (consecutiveIoErrors >= 3) {
                    return Result.failure(IllegalStateException("Network error polling GCP operation $opName: ${e.message}", e))
                }
                delay(1_500L)
                return@repeat
            }
            consecutiveIoErrors = 0
            val (code, body) = pollResult
            if (code in 200..299) {
                val obj = runCatching { JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject }.getOrNull()
                val status = obj?.safeString("status").orEmpty()
                if (status.equals("DONE", ignoreCase = true)) {
                    val errObj = obj?.getAsJsonObject("error")
                    if (errObj != null) {
                        return Result.failure(IllegalStateException("GCP zone operation error: ${errObj.toString().take(180)}"))
                    }
                    return Result.success(Unit)
                }
            } else if (isNonRetryableOpPollStatus(code)) {
                return Result.failure(IllegalStateException("GCP zone operation poll failed (HTTP $code): ${body.take(180)}"))
            }
            delay(1_500L)
        }
        return Result.failure(IllegalStateException("Timed out waiting for GCP zone operation $opName"))
    }

    /** natIP of nic0's first accessConfig: the address, "" when none, or null when the GET failed. */
    private suspend fun readCurrentNatIp(baseInstanceUrl: String, accessToken: String): String? = try {
        val (code, body) = gcpRequest("GET", baseInstanceUrl, accessToken, null)
        if (code !in 200..299) {
            null
        } else {
            JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
                ?.getAsJsonArray("networkInterfaces")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                ?.getAsJsonArray("accessConfigs")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                ?.safeString("natIP").orEmpty()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SafeLog.w(TAG, "readCurrentNatIp", e)
        null
    }

    private suspend fun gcpRequest(
        method: String,
        urlString: String,
        accessToken: String,
        jsonBody: String?
    ): Pair<Int, String> {
        val resp = HttpTransport.executeSuspend(
            method = method,
            url = urlString,
            headers = mapOf("Authorization" to "Bearer $accessToken"),
            body = jsonBody?.toByteArray(Charsets.UTF_8),
            contentType = if (jsonBody != null) "application/json; charset=utf-8" else null,
            connectTimeoutMs = 12_000,
            readTimeoutMs = 20_000
        )
        return resp.code to resp.body
    }

    private fun base64UrlNoPad(bytes: ByteArray): String =
        Base64Compat.encodeToString(bytes)
            .replace('+', '-')
            .replace('/', '_')
            .trimEnd('=')

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
