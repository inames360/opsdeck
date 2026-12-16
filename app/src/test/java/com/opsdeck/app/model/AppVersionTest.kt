package com.opsdeck.app.model

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {

    @Test
    fun `indexToSuffix converts indices to correct alphabetic string`() {
        assertEquals("a", AppVersion.indexToSuffix(0))
        assertEquals("b", AppVersion.indexToSuffix(1))
        assertEquals("z", AppVersion.indexToSuffix(25))
        assertEquals("aa", AppVersion.indexToSuffix(26))
        assertEquals("ab", AppVersion.indexToSuffix(27))
        assertEquals("az", AppVersion.indexToSuffix(51))
        assertEquals("ba", AppVersion.indexToSuffix(52))
        assertEquals("zz", AppVersion.indexToSuffix(701))
        assertEquals("aaa", AppVersion.indexToSuffix(702))
    }

    @Test
    fun `suffixToIndex converts alphabetic strings to correct index`() {
        assertEquals(-1, AppVersion.suffixToIndex(""))
        assertEquals(0, AppVersion.suffixToIndex("a"))
        assertEquals(1, AppVersion.suffixToIndex("b"))
        assertEquals(25, AppVersion.suffixToIndex("z"))
        assertEquals(26, AppVersion.suffixToIndex("aa"))
        assertEquals(27, AppVersion.suffixToIndex("ab"))
        assertEquals(51, AppVersion.suffixToIndex("az"))
        assertEquals(52, AppVersion.suffixToIndex("ba"))
        assertEquals(701, AppVersion.suffixToIndex("zz"))
        assertEquals(702, AppVersion.suffixToIndex("aaa"))
    }

    @Test
    fun `indexToSuffix and suffixToIndex bijectively round trip`() {
        for (i in 0..1000) {
            val suffix = AppVersion.indexToSuffix(i)
            val backIndex = AppVersion.suffixToIndex(suffix)
            assertEquals("Failed round trip for index $i (suffix $suffix)", i, backIndex)
        }
    }

    @Test
    fun `parseVersion handles base versions and suffixes`() {
        val parsedA = AppVersion.parseVersion("v26.11.4a")
        assertEquals("v26.11.4a", parsedA.raw)
        assertEquals("26.11.4", parsedA.baseDate)
        assertEquals("a", parsedA.suffix)
        assertEquals(0, parsedA.suffixIndex)

        val parsedAA = AppVersion.parseVersion("v26.11.4aa")
        assertEquals("v26.11.4aa", parsedAA.raw)
        assertEquals("26.11.4", parsedAA.baseDate)
        assertEquals("aa", parsedAA.suffix)
        assertEquals(26, parsedAA.suffixIndex)

        val parsedBase = AppVersion.parseVersion("v26.11.4")
        assertEquals("v26.11.4", parsedBase.raw)
        assertEquals("26.11.4", parsedBase.baseDate)
        assertEquals("", parsedBase.suffix)
        assertEquals(-1, parsedBase.suffixIndex)
    }

    @Test
    fun `compareVersions orders same-day suffixes and date rollovers accurately`() {
        assertTrue(AppVersion.compareVersions("v26.11.4i", "v26.11.4a") > 0)
        assertTrue(AppVersion.compareVersions("v26.11.4a", "v26.11.4i") < 0)
        assertEquals(0, AppVersion.compareVersions("v26.11.4i", "V26.11.4I"))
        assertTrue(AppVersion.compareVersions("v26.11.4aa", "v26.11.4z") > 0)
        assertTrue(AppVersion.compareVersions("v26.11.5a", "v26.11.4zz") > 0)
    }

    @Test
    fun `generateNextVersion increments suffix on same date`() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 4)
        }
        val date = cal.time

        val next1 = AppVersion.generateNextVersion("v26.11.4", date)
        assertEquals("v26.11.4a", next1)

        val next2 = AppVersion.generateNextVersion("v26.11.4a", date)
        assertEquals("v26.11.4b", next2)

        val next3 = AppVersion.generateNextVersion("v26.11.4z", date)
        assertEquals("v26.11.4aa", next3)

        val next4 = AppVersion.generateNextVersion("v26.11.4aa", date)
        assertEquals("v26.11.4ab", next4)
    }

    @Test
    fun `generateNextVersion resets suffix to a on date rollover`() {
        val calNew = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 5) }

        val oldVer = "v26.11.4z"
        val nextDayVer = AppVersion.generateNextVersion(oldVer, calNew.time)
        assertEquals("v26.11.5a", nextDayVer)
    }

    @Test
    fun `isDuplicate correctly identifies matching version strings`() {
        assertTrue(AppVersion.isDuplicate("v26.11.4a", "V26.11.4A"))
        assertTrue(AppVersion.isDuplicate("v26.11.4a ", "v26.11.4a"))
        assertFalse(AppVersion.isDuplicate("v26.11.4a", "v26.11.4b"))
    }

    @Test
    fun `formatGitCommitMessage includes version tag`() {
        val msg = AppVersion.formatGitCommitMessage("v26.11.4a", "Fix SSH reconnect issue")
        assertEquals("[v26.11.4a] Fix SSH reconnect issue", msg)
    }

    @Test
    fun `formatChangelogEntry formats correct markdown block`() {
        val entry = AppVersion.formatChangelogEntry(
            version = "v26.11.4a",
            timestampStr = "2026-11-04 14:30:00",
            filesChanged = listOf("SshEngine.kt", "RealNetworkProbeEngine.kt"),
            changes = listOf("Fixed SSH reconnect issue", "Fixed port scan timeout handling"),
            reason = "Improve reliability"
        )
        assertTrue(entry.contains("## v26.11.4a"))
        assertTrue(entry.contains("2026-11-04 14:30:00"))
        assertTrue(entry.contains("- SshEngine.kt"))
        assertTrue(entry.contains("- Fixed SSH reconnect issue"))
        assertTrue(entry.contains("- Improve reliability"))
    }
}
