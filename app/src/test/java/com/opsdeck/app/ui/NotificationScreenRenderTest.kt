package com.opsdeck.app.ui

import android.app.Notification
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.R
import com.opsdeck.app.vpn.*
import java.io.File
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class NotificationScreenRenderTest {
    private val sample = VpnTrafficTracker.TrafficSample(1_258_291L, 51_200L, 86_016L, 12_288L, 1_288_490_188L, 0L, 356_515_840L, 0L)
    private fun context(tag: String): Context = ApplicationProvider.getApplicationContext<Context>().let { c ->
        c.createConfigurationContext(Configuration(c.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
    }

    private fun draw(name: String, context: Context, shown: Notification) {
        val builder = Notification.Builder.recoverBuilder(context, shown)
        listOf("collapsed" to builder.createContentView(), "expanded" to builder.createBigContentView()).forEach { (kind, remote) ->
            if (remote == null) { println("PICNOTE: $name $kind has no view"); return@forEach }
            val parent = FrameLayout(context)
            val view = remote.apply(context, parent)
            parent.addView(view)
            parent.setBackgroundColor(Color.WHITE)
            val width = (380 * context.resources.displayMetrics.density).toInt()
            parent.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            val bitmap = Bitmap.createBitmap(parent.width, parent.height, Bitmap.Config.ARGB_8888)
            parent.draw(Canvas(bitmap))
            val dir = File(System.getProperty("screens.outDir"), System.getProperty("screens.label") ?: "latest").apply { mkdirs() }
            File(dir, "${name}_$kind.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun cards() = listOf("en" to "en-US", "zh" to "zh-Hant-HK").forEach { (short, tag) ->
        val context = context(tag)
        val speed = VpnServiceRuntimeSupport.buildTrafficNotificationPayload(sample)
        val tunnel = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "jp", activeProfileName = "Tokyo", adBlockEnabled = true, vpnOnlyFor = listOf(TrafficKind.AI, TrafficKind.HONG_KONG))
        draw("usual_$short", context, VpnNotificationFactory.buildForegroundNotification(context, tunnel, speed))
        val down = tunnel.copy(standIns = listOf(RouteStandIn(TrafficKind.HONG_KONG, "HK", TrafficRoute.DIRECT)))
        draw("down_$short", context, VpnNotificationFactory.buildForegroundNotification(context, down, speed))
    }
}
