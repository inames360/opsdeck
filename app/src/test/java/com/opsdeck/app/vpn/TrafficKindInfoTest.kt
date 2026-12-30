package com.opsdeck.app.vpn

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every kind of traffic has its texts and apps in one table. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrafficKindInfoTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val chinese = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("zh-Hant-HK")) })

    @Test
    fun `every kind has texts of its own in both languages`() = listOf(context, chinese).forEach { language ->
        val texts = TrafficKind.entries.flatMap { kind ->
            listOf(kind.info.titleRes, kind.info.hintRes, kind.info.trafficRes, onlyTitleRes(listOf(kind))).map { language.getString(it) }.distinct()
        }
        assertTrue(texts.none { it.isBlank() })
        assertEquals(texts.size, texts.toSet().size)
    }

    @Test
    fun `every kind has apps, and an app is found by one kind only`() {
        val installed = TrafficKind.entries.flatMap { it.info.apps.exactPackages }.toSet()
        val found = TrafficKind.entries.map { VpnSettings().appsOf(it, installed, "self") }
        assertTrue(found.none { it.isEmpty() })
        assertEquals(found.sumOf { it.size }, found.flatten().toSet().size)
    }

    @Test
    fun `the routes of a place keep every kind`() = VpnPlace.entries.forEach { place ->
        val routes = PlaceRoutes.of(place, restDirect = true) { it.name }
        TrafficKind.entries.forEach { assertEquals(it.name, routes.targetOf(it)) }
    }
}
