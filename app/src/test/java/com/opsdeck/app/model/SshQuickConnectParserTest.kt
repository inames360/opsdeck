package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SshQuickConnectParserTest {

    @Test
    fun parsesStandardSshCommandWithPortFlag() {
        val parsed = SshQuickConnectParser.parse("ssh ubuntu@203.0.113.10 -p 2222")
        assertNotNull(parsed)
        assertEquals("ubuntu", parsed?.user)
        assertEquals("203.0.113.10", parsed?.host)
        assertEquals(2222, parsed?.port)
        assertEquals("ssh ubuntu@203.0.113.10 -p 2222", parsed?.formattedCommand)
        assertTrue(SshQuickConnectParser.isDirectSshCommand("ssh ubuntu@203.0.113.10 -p 2222"))
    }

    @Test
    fun parsesPortBeforeHostAndCompactFlagForms() {
        val parsed = SshQuickConnectParser.parse("SSH -p2022 -l admin server.example.com")
        assertNotNull(parsed)
        assertEquals("admin", parsed?.user)
        assertEquals("server.example.com", parsed?.host)
        assertEquals(2022, parsed?.port)
    }

    @Test
    fun parsesCompactUserHostPortAndDefaults() {
        val withPort = SshQuickConnectParser.parse("admin@100.64.0.12:5022")
        assertEquals(SshQuickConnectTarget("admin", "100.64.0.12", 5022), withPort)

        val hostOnly = SshQuickConnectParser.parse("192.168.1.50", defaultUser = "admin")
        assertEquals(SshQuickConnectTarget("admin", "192.168.1.50", 22), hostOnly)
        assertFalse(SshQuickConnectParser.isDirectSshCommand("192.168.1.50"))
    }

    @Test
    fun parsesIpv6TargetsWithAndWithoutBrackets() {
        val bracketed = SshQuickConnectParser.parse("root@[2001:db8::1]:2222")
        assertEquals(SshQuickConnectTarget("root", "2001:db8::1", 2222), bracketed)

        val bare = SshQuickConnectParser.parse("ssh admin@2001:db8::2 -p 2202")
        assertEquals(SshQuickConnectTarget("admin", "2001:db8::2", 2202), bare)
    }

    @Test
    fun ignoresCommonSshOptionsWhenParsing() {
        val parsed = SshQuickConnectParser.parse("ssh -v -o StrictHostKeyChecking=no -i ~/.ssh/id_ed25519 root@10.0.0.5 -p 2222")
        assertEquals(SshQuickConnectTarget("root", "10.0.0.5", 2222), parsed)
    }

    @Test
    fun optionsOfTheRemoteCommandAreNotForSsh() {
        val target = SshQuickConnectTarget("root", "203.0.113.4", 22)
        assertEquals(target, SshQuickConnectParser.parse("ssh root@203.0.113.4 ls -la"))
        assertEquals(target, SshQuickConnectParser.parse("ssh root@203.0.113.4 mkdir -p /srv/data"))
        assertEquals(target.copy(port = 2222), SshQuickConnectParser.parse("ssh root@203.0.113.4 -p 2222 docker ps -l"))
        assertEquals(target.copy(user = "ops"), SshQuickConnectParser.parse("ssh 203.0.113.4 -l ops uptime"))
    }

    @Test
    fun rejectsInvalidPortsAndMalformedInputs() {
        assertNull(SshQuickConnectParser.parse(""))
        assertNull(SshQuickConnectParser.parse("ssh"))
        assertNull(SshQuickConnectParser.parse("ssh root@203.0.113.4 -p 70000"))
        assertNull(SshQuickConnectParser.parse("ssh root@203.0.113.4 -p abc"))
        assertNull(SshQuickConnectParser.parse("@203.0.113.4"))
        assertNull(SshQuickConnectParser.parse("root@203.0.113.4:0"))
    }

    @Test
    fun buildsAdHocFleetNodeCleanly() {
        val node = SshQuickConnectParser.parse("ssh root@198.51.100.4 -p 2222")?.toAdHocNode()
        assertNotNull(node)
        assertEquals("198.51.100.4:2222", node?.hostname)
        assertEquals("198.51.100.4", node?.publicIp)
        assertEquals("", node?.tailscaleIp)
        assertEquals("root", node?.sshUser)
        assertEquals(2222, node?.sshPort)
        assertEquals(SshQuickConnectTarget.AD_HOC_PROVIDER, node?.provider)
    }
}
