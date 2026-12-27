package com.opsdeck.app.model

import com.opsdeck.app.model.HttpTransport.safeString
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Direct Oracle Cloud Infrastructure (OCI) Core Services REST client with RSA-SHA256 HTTP Signature (v1).
 * Rotates an instance's ephemeral Public IP directly from the phone even when the old IP is blocked.
 */
object OciIpRotator {
    private val rfc1123DateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
    }

    private const val TAG = "OciIpRotator"
    private const val PENDING_PROVIDER = "oci"

    /** Answers instead of Oracle Cloud: method, path, body -> status, body. */
    internal var transportForTests: ((String, String, String?) -> Pair<Int, String>)? = null

    /**
     * Rotates the ephemeral Public IP currently assigned to [oldPublicIp] in [account.region]:
     * 1. `POST /20160918/publicIps/actions/getByIpAddress` -> locates publicIp OCID & `privateIpId`
     * 2. `DELETE /20160918/publicIps/{publicIpId}` -> releases the old ephemeral IP
     * 3. `POST /20160918/publicIps` -> allocates a brand-new ephemeral IP on the same `privateIpId`
     *
     * After step 2 Oracle no longer knows [oldPublicIp], so [pending] remembers the VM: a later call goes on at step 3.
     */
    suspend fun rotateEphemeralPublicIp(
        account: OciRegionAccount,
        oldPublicIp: String,
        pending: PendingIpRotations? = null
    ): Result<CloudIpRotationResult> = withContext(Dispatchers.IO) {
        if (!account.isConfigured) {
            return@withContext Result.failure(IllegalStateException("OCI credentials for ${account.region} are incomplete."))
        }
        val cleanOldIp = oldPublicIp.trim()
        if (!IpAddressValidator.isValidIpv4(cleanOldIp)) {
            return@withContext Result.failure(IllegalArgumentException("Current Public IP '$cleanOldIp' is not a valid IPv4 address."))
        }
        val host = "iaas.${account.region.trim().lowercase()}.oraclecloud.com"
        val privateKey = runCatching { parseRsaPrivateKey(account.privateKeyPem) }.getOrElse { err ->
            return@withContext Result.failure(IllegalArgumentException("Invalid OCI private key PEM: ${err.message}", err))
        }

        val providerLabel = "Oracle Cloud (${account.region})"
        fun isNewIp(ip: String?) = !ip.isNullOrBlank() && IpAddressValidator.isValidIpv4(ip) && ip != cleanOldIp

        try {
            // 0. An earlier try released the old IP: do not look that address up, it is gone
            val unfinished = pending?.find(cleanOldIp)?.takeIf { it.provider == PENDING_PROVIDER && it.place == account.region.trim().lowercase() }
            if (unfinished != null) {
                val current = queryPublicIpForPrivateIp(host, unfinished.target, account, privateKey)
                    ?: return@withContext Result.failure(IllegalStateException("Could not read the current public IP of this VM from Oracle Cloud. Nothing was changed. Try again."))
                if (isNewIp(current)) {
                    return@withContext Result.success(
                        CloudIpRotationResult(current, providerLabel, "The earlier change had already assigned $current (was $cleanOldIp).")
                    )
                }
                if (current.isBlank()) {
                    return@withContext assignNewIp(host, account, privateKey, unfinished.target, unfinished.extra.ifBlank { account.effectiveCompartmentOcid }, cleanOldIp, providerLabel)
                }
            }

            // 1. Lookup current public IP record (read-only lookup: safe to retry once on transient error)
            val lookupBody = JsonObject().apply { addProperty("ipAddress", cleanOldIp) }.toString()
            val (lookupCode, lookupResp) = signedReadRequestWithRetry(
                method = "POST",
                host = host,
                path = "/20160918/publicIps/actions/getByIpAddress",
                body = lookupBody,
                account = account,
                privateKey = privateKey
            )
            if (lookupCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("OCI lookup failed (HTTP $lookupCode): ${lookupResp.take(180)}"))
            }
            val lookupJson = JsonParser.parseString(lookupResp).takeIf { it.isJsonObject }?.asJsonObject
                ?: return@withContext Result.failure(IllegalStateException("OCI lookup returned non-JSON response"))
            val publicIpId = lookupJson.safeString("id")
            val privateIpId = lookupJson.safeString("privateIpId")
            val compartmentId = lookupJson.safeString("compartmentId").ifBlank { account.effectiveCompartmentOcid }
            val lifetime = lookupJson.safeString("lifetime")

            if (publicIpId.isBlank() || privateIpId.isBlank()) {
                return@withContext Result.failure(IllegalStateException("OCI lookup did not return publicIpId/privateIpId for $cleanOldIp."))
            }
            if (!lifetime.equals("EPHEMERAL", ignoreCase = true) && lifetime.isNotBlank()) {
                return@withContext Result.failure(IllegalStateException("Public IP $cleanOldIp is $lifetime (not EPHEMERAL). Aborting to avoid deleting a reserved IP."))
            }

            // 2. Delete old ephemeral public IP
            pending?.remember(PendingIpRotation(cleanOldIp, PENDING_PROVIDER, account.region.trim().lowercase(), privateIpId, compartmentId))
            val deleteFailure = try {
                val (delCode, delResp) = signedRequest(
                    method = "DELETE",
                    host = host,
                    path = "/20160918/publicIps/$publicIpId",
                    body = null,
                    account = account,
                    privateKey = privateKey
                )
                if (delCode in 200..299) null else "HTTP $delCode: ${delResp.take(180)}"
            } catch (e: java.io.IOException) {
                e.message ?: e.javaClass.simpleName
            }
            if (deleteFailure != null) {
                // A lost answer does not say whether the IP is still there
                val current = queryPublicIpForPrivateIp(host, privateIpId, account, privateKey)
                if (current == null) {
                    return@withContext Result.failure(
                        IllegalStateException("The old IP $cleanOldIp may already be released: $deleteFailure. Press Replace IP again to check and finish.")
                    )
                }
                if (current == cleanOldIp) {
                    return@withContext Result.failure(IllegalStateException("OCI delete old IP failed ($deleteFailure). $cleanOldIp is still in use."))
                }
            }
            assignNewIp(host, account, privateKey, privateIpId, compartmentId, cleanOldIp, providerLabel)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w(TAG, "rotateEphemeralPublicIp(${account.region})", e)
            Result.failure(e)
        }
    }

    /**
     * Allocates a new ephemeral public IP on [privateIpId] (brief settle + retry on 409 Conflict).
     * The old IP is gone here: any failure is a partial failure (VM has no public IP).
     */
    private suspend fun assignNewIp(
        host: String,
        account: OciRegionAccount,
        privateKey: PrivateKey,
        privateIpId: String,
        compartmentId: String,
        cleanOldIp: String,
        providerLabel: String
    ): Result<CloudIpRotationResult> {
        delay(2_000L)
        val createBody = JsonObject().apply {
            addProperty("compartmentId", compartmentId)
            addProperty("lifetime", "EPHEMERAL")
            addProperty("privateIpId", privateIpId)
        }.toString()
        // One idempotency token per logical create, reused across retries so OCI never allocates twice.
        val retryToken = UUID.randomUUID().toString()
        var newIp = ""
        var lastFailure = ""
        var lastCreateErr: Exception? = null
        for (attempt in 1..5) {
            if (attempt > 1) {
                delay(500L * attempt)
                // A previous attempt may have succeeded server-side (timeout / 409): check before re-sending.
                val existingIp = queryPublicIpForPrivateIp(host, privateIpId, account, privateKey)
                if (!existingIp.isNullOrBlank() && IpAddressValidator.isValidIpv4(existingIp) && existingIp != cleanOldIp) {
                    SafeLog.i(TAG, "OCI create attempt ${attempt - 1} already assigned $existingIp; treating as success")
                    newIp = existingIp
                    break
                }
            }
            try {
                val (createCode, createResp) = signedRequest(
                    method = "POST",
                    host = host,
                    path = "/20160918/publicIps",
                    body = createBody,
                    account = account,
                    privateKey = privateKey,
                    extraHeaders = mapOf("opc-retry-token" to retryToken)
                )
                lastCreateErr = null
                if (createCode in 200..299) {
                    val createdJson = runCatching {
                        JsonParser.parseString(createResp).takeIf { it.isJsonObject }?.asJsonObject
                    }.getOrNull()
                    val created = createdJson?.safeString("ipAddress").orEmpty()
                    if (IpAddressValidator.isValidIpv4(created)) {
                        newIp = created
                        break
                    }
                    lastFailure = "OCI create returned no valid ipAddress ('$created')"
                    continue
                }
                lastFailure = "HTTP $createCode: ${createResp.take(180)}"
                val retryableHttp = createCode == 409 || createCode == 429 || createCode in 500..599
                if (!retryableHttp) break
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                lastCreateErr = e
                lastFailure = e.message ?: e.javaClass.simpleName
            }
        }
        if (newIp.isBlank()) {
            // Final check: the last attempt may have landed even though its response was lost.
            val finalIp = queryPublicIpForPrivateIp(host, privateIpId, account, privateKey)
            if (!finalIp.isNullOrBlank() && IpAddressValidator.isValidIpv4(finalIp) && finalIp != cleanOldIp) {
                newIp = finalIp
            } else {
                SafeLog.w(TAG, "OCI (${account.region}) released $cleanOldIp but could not assign a new IP: $lastFailure")
                return Result.failure(
                    CloudIpPartialFailureException(
                        providerLabel = providerLabel,
                        oldPublicIp = cleanOldIp,
                        reason = "OCI create new IP failed: $lastFailure",
                        cause = lastCreateErr
                    )
                )
            }
        }

        SafeLog.i(TAG, "Rotated OCI (${account.region}) Public IP: $cleanOldIp -> $newIp")
        return Result.success(
            CloudIpRotationResult(
                newPublicIp = newIp,
                providerLabel = providerLabel,
                detail = "Rotated ephemeral Public IP via OCI API ($cleanOldIp -> $newIp)."
            )
        )
    }

    internal fun buildAuthorizationHeader(
        method: String,
        host: String,
        path: String,
        dateHeader: String,
        bodyBytes: ByteArray?,
        account: OciRegionAccount,
        privateKey: PrivateKey
    ): Pair<String, Map<String, String>> {
        val extraHeaders = LinkedHashMap<String, String>()
        extraHeaders["date"] = dateHeader
        extraHeaders["host"] = host

        val headerNames = mutableListOf("(request-target)", "date", "host")
        val signingLines = mutableListOf(
            "(request-target): ${method.lowercase(Locale.US)} $path",
            "date: $dateHeader",
            "host: $host"
        )

        if (bodyBytes != null) {
            val sha256 = Base64Compat.encodeToString(MessageDigest.getInstance("SHA-256").digest(bodyBytes))
            val contentLen = bodyBytes.size.toString()
            val contentType = "application/json"
            extraHeaders["content-length"] = contentLen
            extraHeaders["content-type"] = contentType
            extraHeaders["x-content-sha256"] = sha256

            headerNames.addAll(listOf("content-length", "content-type", "x-content-sha256"))
            signingLines.add("content-length: $contentLen")
            signingLines.add("content-type: $contentType")
            signingLines.add("x-content-sha256: $sha256")
        }

        val signingString = signingLines.joinToString("\n")
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(signingString.toByteArray(Charsets.UTF_8))
        }.sign()
        val sigBase64 = Base64Compat.encodeToString(sig)
        val keyId = "${account.tenancyOcid.trim()}/${account.userOcid.trim()}/${account.fingerprint.trim()}"
        val authHeader = "Signature version=\"1\",headers=\"${headerNames.joinToString(" ")}\",keyId=\"$keyId\",algorithm=\"rsa-sha256\",signature=\"$sigBase64\""
        return authHeader to extraHeaders
    }

    /**
     * Returns the ephemeral public IP currently bound to [privateIpId]: the address, "" when none is
     * assigned (HTTP 404), or null when the state could not be determined.
     */
    private suspend fun queryPublicIpForPrivateIp(
        host: String,
        privateIpId: String,
        account: OciRegionAccount,
        privateKey: PrivateKey
    ): String? = try {
        val (code, resp) = signedReadRequestWithRetry(
            method = "POST",
            host = host,
            path = "/20160918/publicIps/actions/getByPrivateIpId",
            body = JsonObject().apply { addProperty("privateIpId", privateIpId) }.toString(),
            account = account,
            privateKey = privateKey
        )
        when {
            code == 404 -> ""
            code in 200..299 -> {
                val obj = JsonParser.parseString(resp).takeIf { it.isJsonObject }?.asJsonObject
                val state = obj?.safeString("lifecycleState").orEmpty().uppercase(Locale.US)
                // The just-deleted IP can linger as TERMINATING; it is not an assignment.
                if (state == "TERMINATING" || state == "TERMINATED") "" else obj?.safeString("ipAddress").orEmpty()
            }
            else -> null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SafeLog.w(TAG, "queryPublicIpForPrivateIp", e)
        null
    }

    internal fun isRetryableReadStatus(httpCode: Int): Boolean =
        httpCode == 429 || httpCode in 500..599

    /** Executes an idempotent read-only OCI lookup with at most 1 retry on transient IOException or 429/5xx. */
    private suspend fun signedReadRequestWithRetry(
        method: String,
        host: String,
        path: String,
        body: String?,
        account: OciRegionAccount,
        privateKey: PrivateKey
    ): Pair<Int, String> {
        for (attempt in 1..2) {
            try {
                val res = signedRequest(method, host, path, body, account, privateKey)
                if (attempt == 1 && isRetryableReadStatus(res.first)) {
                    delay(400L)
                    continue
                }
                return res
            } catch (e: java.io.IOException) {
                if (attempt == 1) {
                    delay(400L)
                } else {
                    throw e
                }
            }
        }
        return signedRequest(method, host, path, body, account, privateKey)
    }

    private suspend fun signedRequest(
        method: String,
        host: String,
        path: String,
        body: String?,
        account: OciRegionAccount,
        privateKey: PrivateKey,
        extraHeaders: Map<String, String> = emptyMap()
    ): Pair<Int, String> {
        transportForTests?.let { return it(method, path, body) }
        val dateHeader = (rfc1123DateFormat.get() ?: SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }).format(Date())
        val bodyBytes = body?.toByteArray(Charsets.UTF_8)
        val (authHeader, headers) = buildAuthorizationHeader(method, host, path, dateHeader, bodyBytes, account, privateKey)

        val allHeaders = buildMap {
            put("Authorization", authHeader)
            headers.forEach { (k, v) ->
                if (!k.equals("host", ignoreCase = true) && !k.equals("content-type", ignoreCase = true)) {
                    put(k, v)
                }
            }
            extraHeaders.forEach { (k, v) -> put(k, v) }
        }
        val resp = HttpTransport.executeSuspend(
            method = method,
            url = "https://$host$path",
            headers = allHeaders,
            body = bodyBytes,
            contentType = if (bodyBytes != null) "application/json" else null,
            connectTimeoutMs = 12_000,
            readTimeoutMs = 20_000
        )
        return resp.code to resp.body
    }

    /**
     * Parses both PKCS#8 (`BEGIN PRIVATE KEY`) and PKCS#1 (`BEGIN RSA PRIVATE KEY`) PEM keys
     * using only standard JVM/Android JCA APIs.
     */
    internal fun parseRsaPrivateKey(pem: String): PrivateKey {
        val trimmed = pem.trim()
        val pkcs1Start = "-----BEGIN RSA PRIVATE KEY-----"
        val pkcs1End = "-----END RSA PRIVATE KEY-----"
        val pkcs8Start = "-----BEGIN PRIVATE KEY-----"
        val pkcs8End = "-----END PRIVATE KEY-----"
        val (isPkcs1, bodySlice) = when {
            trimmed.contains(pkcs1Start) && trimmed.contains(pkcs1End) -> {
                val startIdx = trimmed.indexOf(pkcs1Start) + pkcs1Start.length
                val endIdx = trimmed.indexOf(pkcs1End, startIdx)
                if (endIdx < 0) throw IllegalArgumentException("Malformed PKCS#1 PEM key")
                true to trimmed.substring(startIdx, endIdx)
            }
            trimmed.contains(pkcs8Start) && trimmed.contains(pkcs8End) -> {
                val startIdx = trimmed.indexOf(pkcs8Start) + pkcs8Start.length
                val endIdx = trimmed.indexOf(pkcs8End, startIdx)
                if (endIdx < 0) throw IllegalArgumentException("Malformed PKCS#8 PEM key")
                false to trimmed.substring(startIdx, endIdx)
            }
            else -> {
                val isPkcs1Fallback = trimmed.contains("BEGIN RSA PRIVATE KEY")
                val stripped = trimmed
                    .replace(pkcs8Start, "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replace(pkcs1Start, "")
                    .replace(pkcs1End, "")
                isPkcs1Fallback to stripped
            }
        }
        val base64Body = bodySlice.replace(Regex("\\s+"), "")
        val keyBytes = Base64Compat.decode(base64Body)
        val pkcs8Bytes = if (isPkcs1) wrapPkcs1InPkcs8(keyBytes) else keyBytes
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8Bytes))
    }

    /** Wraps raw DER PKCS#1 RSAPrivateKey bytes inside a PKCS#8 PrivateKeyInfo ASN.1 envelope. */
    private fun wrapPkcs1InPkcs8(pkcs1: ByteArray): ByteArray {
        // AlgorithmIdentifier for rsaEncryption (1.2.840.113549.1.1.1 + NULL)
        val algId = byteArrayOf(
            0x30, 0x0d,
            0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x01,
            0x05, 0x00
        )
        val version = byteArrayOf(0x02, 0x01, 0x00)
        val octetString = derTag(0x04, pkcs1)
        val inner = ByteArrayOutputStream().apply {
            write(version)
            write(algId)
            write(octetString)
        }.toByteArray()
        return derTag(0x30, inner)
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            else -> {
                out.write(0x82)
                out.write((len shr 8) and 0xff)
                out.write(len and 0xff)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}
