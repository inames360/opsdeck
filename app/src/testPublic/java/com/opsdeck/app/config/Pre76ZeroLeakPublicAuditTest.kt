package com.opsdeck.app.config

import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.SafeLog
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class Pre76ZeroLeakPublicAuditTest {

    private val root: File = File(System.getProperty("opsdeck.projectDir") ?: error("opsdeck.projectDir not set"))

    @Before
    fun setUp() {
        SafeLog.clearForTests()
    }

    @After
    fun tearDown() {
        SafeLog.clearForTests()
    }

    @Test
    fun noDirectAndroidLogOrPrintlnOutsideSafeLog() {
        val directLog = Regex("""\bLog\.(?:v|d|i|w|e|wtf)\s*\(""")
        val directPrintln = Regex("""\bprintln\s*\(""")
        val violations = mutableListOf<String>()
        listOf("app/src/main", "core/common/src/main").forEach { dir ->
            File(root, dir).walkTopDown()
                .filter { it.isFile && it.extension == "kt" && it.name != "SafeLog.kt" }
                .forEach { file ->
                    val text = file.readText(Charsets.UTF_8)
                    if (directLog.containsMatchIn(text)) {
                        violations += "${file.relativeTo(root).path}: direct Log.* call"
                    }
                    if (directPrintln.containsMatchIn(text)) {
                        violations += "${file.relativeTo(root).path}: direct println() call"
                    }
                }
        }
        assertTrue("Direct logging bypassing SafeLog found: $violations", violations.isEmpty())
    }

    @Test
    fun logRedactorScrubsQueryTokensOcidsJwtsAndSecrets() {
        val jwt = listOf("eyJ" + "a".repeat(12), "eyJ" + "b".repeat(12), "c".repeat(12)).joinToString(".")
        val gh = "ghp_" + "a".repeat(36)
        val aws = "AKIA" + "1234567890ABCDEF"
        val sk = "sk-proj-" + "b".repeat(28)
        val cf = "cfut_" + "c".repeat(32)
        val ts = "tskey-api-abc12345-" + "d".repeat(20)
        val ocid = "ocid1.user.oc1..realuserocid" + "e".repeat(20)

        val sample = """
            url=https://example.net/cb?token=secretTokenVal&pbk=myPublicKey123&sid=abcd1234
            vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?pbk=xyz
            jwt=$jwt gh=$gh aws=$aws sk=$sk cf=$cf ts=$ts ocid=$ocid
            {"oauthClientSecret":"superClientSecret","keyPassphrase":"pass123","cloudflareApiToken":"cf999"}
            Authorization: Bearer bearerSecretValue
        """.trimIndent()

        val redacted = LogRedactor.redact(sample)
        listOf(
            "secretTokenVal",
            "myPublicKey123",
            "abcd1234",
            "11111111-2222-3333-4444-555555555555",
            jwt,
            gh,
            aws,
            sk,
            cf,
            ts,
            ocid,
            "superClientSecret",
            "pass123",
            "cf999",
            "bearerSecretValue"
        ).forEach { secret ->
            assertFalse("Secret '$secret' leaked after LogRedactor.redact()", redacted.contains(secret))
        }
        assertTrue(redacted.contains("[REDACTED_OCID]"))
        assertTrue(redacted.contains("[REDACTED_JWT]"))
        assertTrue(redacted.contains("[REDACTED_CF_TOKEN]"))
        assertTrue(redacted.contains("[REDACTED_TSKEY]"))
    }

    @Test
    fun safeLogRedactsEntriesImmediatelyOnLogCall() {
        SafeLog.w("Audit", "Webhook failed at https://example.net/hook?token=topSecret999")
        SafeLog.e("Audit", "Auth error", IllegalStateException("Authorization: Bearer superSecretBearer"))

        val messages = SafeLog.recentEntries(10).map { it.message }
        assertTrue(messages.size >= 2)
        messages.forEach { msg ->
            assertFalse("Raw token leaked into SafeLog buffer: $msg", msg.contains("topSecret999"))
            assertFalse("Raw Bearer leaked into SafeLog buffer: $msg", msg.contains("superSecretBearer"))
        }
    }
}
