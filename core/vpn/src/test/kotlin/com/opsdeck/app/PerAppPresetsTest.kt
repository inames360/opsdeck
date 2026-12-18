package com.opsdeck.app

import com.opsdeck.app.vpn.AI_ONLY_SELECTED_PRESET_PACKAGES
import com.opsdeck.app.vpn.GFW_ONLY_SELECTED_PRESET_PACKAGES
import com.opsdeck.app.vpn.PerAppPresetApplyMode
import com.opsdeck.app.vpn.PerAppPresets
import com.opsdeck.app.vpn.PerAppProxyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerAppPresetsTest {

    @Test
    fun `built-in presets are well-formed with unique ids and no duplicate packages`() {
        val ids = PerAppPresets.ALL_BUILT_IN.map { it.id }
        assertEquals(8, ids.size)
        assertEquals(ids.size, ids.distinct().size)

        PerAppPresets.ALL_BUILT_IN.forEach { preset ->
            assertTrue("${preset.id} label blank", preset.label.isNotBlank())
            assertTrue("${preset.id} shortLabel blank", preset.shortLabel.isNotBlank())
            assertTrue("${preset.id} description blank", preset.description.isNotBlank())
            assertTrue(
                "${preset.id} must target ONLY_SELECTED or BYPASS_SELECTED",
                preset.targetMode == PerAppProxyMode.ONLY_SELECTED || preset.targetMode == PerAppProxyMode.BYPASS_SELECTED
            )
            assertEquals(
                "${preset.id} has duplicate exactPackages",
                preset.exactPackages.size,
                preset.exactPackages.distinct().size
            )
            preset.packagePrefixes.forEach { prefix ->
                assertTrue("${preset.id} prefix '$prefix' must end with '.'", prefix.endsWith("."))
            }
            assertNotNull(PerAppPresets.findById(preset.id))
        }
    }

    @Test
    fun `ai preset includes Claude Duet and modern 2026 ai apps`() {
        val expected = listOf(
            "com.anthropic.claude",
            "com.anthropic.aibo",
            "com.openai.chatgpt",
            "com.openai.sora",
            "com.google.android.apps.bard",
            "com.google.android.apps.labs.language.tailwind",
            "com.google.android.apps.labs.whisk",
            "com.google.android.apps.antigravity",
            "ai.x.grok",
            "ai.perplexity.app.android",
            "ai.perplexity.app",
            "ai.perplexity.comet",
            "tech.butterfly.app",
            "ai.mainfunc.genspark",
            "com.heygen.app",
            "ai.inflection.pi",
            "com.luma.ai.dream.machine",
            "app.gamma.mobile",
            "com.aisense.otter",
            "com.selabs.speak",
            "com.you.browser",
            "kling.ai.video.chat",
            "ai.hailuo.video"
        )
        assertTrue(AI_ONLY_SELECTED_PRESET_PACKAGES.containsAll(expected))
        assertTrue(GFW_ONLY_SELECTED_PRESET_PACKAGES.containsAll(expected))
    }

    @Test
    fun `prefix matching auto-detects newly released sibling apps and ignores near matches or self`() {
        val installed = setOf(
            "com.anthropic.claude",
            "com.anthropic.aibo",
            "com.anthropic.cowork",
            "com.openai.codex",
            "ai.perplexity.next",
            "com.google.android.apps.labs.opal",
            "com.openair.weather",
            "com.opsdeck.app",
            "com.opsdeck.app.private"
        )

        val resolved = PerAppPresets.resolve(PerAppPresets.AI_APPS, installed)
        assertEquals(listOf("com.anthropic.claude", "com.anthropic.aibo"), resolved.exactMatched)
        assertEquals(
            listOf(
                "ai.perplexity.next",
                "com.anthropic.cowork",
                "com.google.android.apps.labs.opal",
                "com.openai.codex"
            ),
            resolved.prefixMatched
        )
        assertEquals(6, resolved.totalCount)
        assertEquals(4, resolved.autoDetectedCount)
        assertFalse("com.openair.weather" in resolved.packages)
        assertFalse("com.opsdeck.app" in resolved.packages)

        val privateFlavor = PerAppPresets.resolve(
            PerAppPresets.AI_APPS,
            installed + "com.anthropic.private",
            selfPackageName = "com.opsdeck.app.private"
        )
        assertFalse("com.opsdeck.app.private" in privateFlavor.packages)
    }

    @Test
    fun `gfw global combines all global categories and bypass cn targets bypass mode`() {
        val globalCategories = listOf(
            PerAppPresets.AI_APPS,
            PerAppPresets.GOOGLE_SUITE,
            PerAppPresets.SOCIAL_CHAT,
            PerAppPresets.BROWSERS,
            PerAppPresets.DEV_CLOUD,
            PerAppPresets.MEDIA_NEWS
        )
        globalCategories.forEach { cat ->
            assertTrue(
                "GFW_GLOBAL missing exact packages from ${cat.id}",
                PerAppPresets.GFW_GLOBAL.exactPackages.containsAll(cat.exactPackages)
            )
            assertTrue(
                "GFW_GLOBAL missing prefixes from ${cat.id}",
                PerAppPresets.GFW_GLOBAL.packagePrefixes.containsAll(cat.packagePrefixes)
            )
        }

        assertEquals(PerAppProxyMode.BYPASS_SELECTED, PerAppPresets.BYPASS_CN_LOCAL.targetMode)
        assertTrue(
            PerAppPresets.BYPASS_CN_LOCAL.exactPackages.containsAll(
                listOf(
                    "com.tencent.mm",
                    "com.eg.android.AlipayGphone",
                    "com.taobao.taobao",
                    "com.autonavi.minimap",
                    "com.xingin.xhs",
                    "tv.danmaku.bili"
                )
            )
        )
    }

    @Test
    fun `applyPreset handles replace, merge same mode, merge opposite mode, and empty match`() {
        val installed = setOf(
            "com.anthropic.claude",
            "com.anthropic.aibo",
            "com.anthropic.future",
            "org.telegram.messenger",
            "com.tencent.mm"
        )

        val replaced = PerAppPresets.applyPreset(
            preset = PerAppPresets.AI_APPS,
            currentMode = PerAppProxyMode.ALL_APPS,
            currentSelected = listOf("com.tencent.mm"),
            installedPackages = installed,
            applyMode = PerAppPresetApplyMode.REPLACE
        )
        assertEquals(PerAppProxyMode.ONLY_SELECTED, replaced.mode)
        assertEquals(listOf("com.anthropic.claude", "com.anthropic.aibo", "com.anthropic.future"), replaced.packages)
        assertEquals(3, replaced.matchedCount)
        assertEquals(1, replaced.autoDetectedCount)

        val mergedSameMode = PerAppPresets.applyPreset(
            preset = PerAppPresets.SOCIAL_CHAT,
            currentMode = PerAppProxyMode.ONLY_SELECTED,
            currentSelected = listOf("com.anthropic.aibo"),
            installedPackages = installed,
            applyMode = PerAppPresetApplyMode.MERGE
        )
        assertEquals(PerAppProxyMode.ONLY_SELECTED, mergedSameMode.mode)
        assertEquals(listOf("com.anthropic.aibo", "org.telegram.messenger"), mergedSameMode.packages)
        assertEquals(1, mergedSameMode.addedCount)

        val mergedFromOppositeMode = PerAppPresets.applyPreset(
            preset = PerAppPresets.SOCIAL_CHAT,
            currentMode = PerAppProxyMode.BYPASS_SELECTED,
            currentSelected = listOf("com.tencent.mm"),
            installedPackages = installed,
            applyMode = PerAppPresetApplyMode.MERGE
        )
        assertEquals(PerAppProxyMode.ONLY_SELECTED, mergedFromOppositeMode.mode)
        assertEquals(listOf("org.telegram.messenger"), mergedFromOppositeMode.packages)
        assertFalse("com.tencent.mm" in mergedFromOppositeMode.packages)

        val noMatch = PerAppPresets.applyPreset(
            preset = PerAppPresets.BROWSERS,
            currentMode = PerAppProxyMode.ONLY_SELECTED,
            currentSelected = listOf("com.anthropic.aibo"),
            installedPackages = installed,
            applyMode = PerAppPresetApplyMode.REPLACE
        )
        assertEquals(0, noMatch.matchedCount)
        assertEquals(PerAppProxyMode.ONLY_SELECTED, noMatch.mode)
        assertEquals(listOf("com.anthropic.aibo"), noMatch.packages)
    }

    @Test
    fun `applyCustomPackages enforces mode isolation and filters to installed packages`() {
        val installed = setOf("com.anthropic.aibo", "com.discord", "com.tencent.mm")

        val merged = PerAppPresets.applyCustomPackages(
            targetMode = PerAppProxyMode.ALL_APPS,
            presetPackages = listOf(" com.anthropic.aibo ", "com.not.installed", "com.opsdeck.app"),
            currentMode = PerAppProxyMode.ONLY_SELECTED,
            currentSelected = listOf("com.discord"),
            installedPackages = installed,
            applyMode = PerAppPresetApplyMode.MERGE
        )
        assertEquals(PerAppProxyMode.ONLY_SELECTED, merged.mode)
        assertEquals(listOf("com.discord", "com.anthropic.aibo"), merged.packages)
        assertEquals(1, merged.addedCount)

        val switched = PerAppPresets.applyCustomPackages(
            targetMode = PerAppProxyMode.BYPASS_SELECTED,
            presetPackages = listOf("com.tencent.mm"),
            currentMode = PerAppProxyMode.ONLY_SELECTED,
            currentSelected = listOf("com.discord"),
            installedPackages = installed,
            applyMode = PerAppPresetApplyMode.MERGE
        )
        assertEquals(PerAppProxyMode.BYPASS_SELECTED, switched.mode)
        assertEquals(listOf("com.tencent.mm"), switched.packages)
    }

    @Test
    fun `findUnselectedAiApps flags newly installed Claude Duet only for active AI users`() {
        val installed = setOf(
            "com.anthropic.claude",
            "com.anthropic.aibo",
            "com.anthropic.cowork",
            "com.google.android.gms",
            "com.tencent.mm"
        )

        val detected = PerAppPresets.findUnselectedAiApps(
            currentMode = PerAppProxyMode.ONLY_SELECTED,
            currentSelected = setOf("com.anthropic.claude", "com.google.android.gms"),
            installedPackages = installed
        )
        assertEquals(listOf("com.anthropic.aibo", "com.anthropic.cowork"), detected)

        val gmsOnly = PerAppPresets.findUnselectedAiApps(
            currentMode = PerAppProxyMode.ONLY_SELECTED,
            currentSelected = setOf("com.google.android.gms"),
            installedPackages = installed
        )
        assertTrue(gmsOnly.isEmpty())

        val bypassMode = PerAppPresets.findUnselectedAiApps(
            currentMode = PerAppProxyMode.BYPASS_SELECTED,
            currentSelected = setOf("com.anthropic.claude"),
            installedPackages = installed
        )
        assertTrue(bypassMode.isEmpty())

        val loadingState = PerAppPresets.findUnselectedAiApps(
            currentMode = PerAppProxyMode.ONLY_SELECTED,
            currentSelected = setOf("com.anthropic.claude"),
            installedPackages = emptySet()
        )
        assertTrue(loadingState.isEmpty())
    }

    @Test
    fun `categoryTagFor classifies apps accurately`() {
        assertEquals("AI", PerAppPresets.categoryTagFor("com.anthropic.aibo"))
        assertEquals("AI", PerAppPresets.categoryTagFor("com.anthropic.future"))
        assertEquals("Google", PerAppPresets.categoryTagFor("com.google.android.gms"))
        assertEquals("Browser", PerAppPresets.categoryTagFor("com.android.chrome"))
        assertEquals("Social", PerAppPresets.categoryTagFor("org.telegram.messenger"))
        assertEquals("Dev", PerAppPresets.categoryTagFor("com.github.android"))
        assertEquals("Media", PerAppPresets.categoryTagFor("com.spotify.music"))
        assertEquals("CN", PerAppPresets.categoryTagFor("com.tencent.mm"))
        assertNull(PerAppPresets.categoryTagFor("com.example.unknown"))
    }
}
