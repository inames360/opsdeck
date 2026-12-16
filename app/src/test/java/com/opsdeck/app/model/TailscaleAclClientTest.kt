package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleAclClientTest {

    private val sampleHujson = """
        // Tailnet policy file with comments and trailing commas
        {
          "hosts": {
            "bravo": "100.64.1.2",
            "legacy-ip": "198.51.100.11",
          },
          "acls": [
            { "action": "accept", "src": ["*"], "dst": ["*:*"] },
          ],
          // Private DERP relay map
          "derpMap": {
            "OmitDefaultRegions": false,
            "Regions": {
              "900": {
                "RegionID": 900,
                "RegionCode": "us-private",
                "RegionName": "Private EU relay",
                "Nodes": [
                  {
                    "Name": "900a",
                    "RegionID": 900,
                    "HostName": "bravo.example.net",
                    "IPv4": "198.51.100.11", // current OCI IP
                    "IPv6": "none",
                    "DERPPort": 443,
                    "STUNPort": -1,
                  },
                ],
              },
            },
          },
        }
    """.trimIndent()

    @Test
    fun replaceDerpMapIpv4_updatesOnlyDerpNodeAndPreservesComments() {
        val result = TailscaleAclClient.replaceDerpMapIpv4(
            hujson = sampleHujson,
            oldIp = "198.51.100.11",
            newIp = "203.0.113.188",
            hostHints = listOf("bravo.example.net", "bravo")
        )

        assertTrue(result.updated)
        assertEquals("bravo.example.net", result.matchedHost)
        assertEquals("198.51.100.11", result.previousIpv4)
        // Updated inside derpMap
        assertTrue(result.newHujson.contains("\"IPv4\": \"203.0.113.188\", // current OCI IP"))
        // Unrelated IP outside derpMap is untouched
        assertTrue(result.newHujson.contains("\"legacy-ip\": \"198.51.100.11\","))
        // Top-level HuJSON comment preserved
        assertTrue(result.newHujson.contains("// Tailnet policy file with comments"))
    }

    @Test
    fun replaceDerpMapIpv4_handlesDnsOnlyNodeWithoutHardcodedIpv4() {
        val dnsOnlyPolicy = """
            {
              "derpMap": {
                "Regions": {
                  "900": {
                    "Nodes": [
                      { "Name": "900a", "RegionID": 900, "HostName": "bravo.example.net", "DERPPort": 443 }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val result = TailscaleAclClient.replaceDerpMapIpv4(
            hujson = dnsOnlyPolicy,
            oldIp = "198.51.100.11",
            newIp = "203.0.113.188",
            hostHints = listOf("bravo.example.net")
        )

        assertFalse(result.updated)
        assertTrue(result.message.contains("DNS-only", ignoreCase = true))
    }

    @Test
    fun parseDerpEntries_extractsHostIpv4AndPort() {
        val entries = TailscaleAclClient.parseDerpEntries(sampleHujson)
        assertEquals(1, entries.size)
        assertEquals("900a", entries[0].name)
        assertEquals("bravo.example.net", entries[0].hostName)
        assertEquals("198.51.100.11", entries[0].ipv4)
        assertEquals("443", entries[0].derpPort)
    }

    @Test
    fun isDerpNode_matchesDerpRelaysAndExcludesExitNodeOnly() {
        val bravo = FleetInventory.INITIAL_NODES.first { it.hostname == "bravo" }
        val relay = FleetNode(hostname = "relay-1", roles = listOf("web"), containers = listOf(DockerContainer("c1", "derp", "example/derp-relay:1", "Up", "443/tcp", "--", "--")))
        val namedLikeRelay = FleetNode(hostname = "derp-1", roles = listOf("web"))
        val delta = FleetInventory.INITIAL_NODES.first { it.hostname == "delta" }
        val charlie = FleetInventory.INITIAL_NODES.first { it.hostname == "charlie" }

        assertTrue(TailscaleAclClient.isDerpNode(bravo))
        assertTrue(TailscaleAclClient.isDerpNode(relay))
        assertFalse("hostnames never make a DERP relay", TailscaleAclClient.isDerpNode(namedLikeRelay))
        assertFalse(TailscaleAclClient.isDerpNode(delta))
        assertFalse(TailscaleAclClient.isDerpNode(charlie))
    }
}
