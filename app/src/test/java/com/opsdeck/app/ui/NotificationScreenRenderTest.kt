package com.opsdeck.app.ui

import android.app.Notification
import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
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
    // vpn down, vpn up, direct down, direct up, totals
    private val quiet = VpnTrafficTracker.TrafficSample(40L, 35L, 220L, 115L, 2_306_867L, 0L, 9_751_756L, 0L)
    private val fast = VpnTrafficTracker.TrafficSample(48_758_784L, 3_250_585L, 13_002_342L, 1_153_434L, 13_314_398_617L, 0L, 356_515_840L, 0L)
    private val longest = VpnTrafficTracker.TrafficSample(1_047_000L, 1_047_000L, 1_047_000L, 1_047_000L, 107_000_000_000L, 0L, 107_000_000_000L, 0L)

    private fun context(tag: String): Context = ApplicationProvider.getApplicationContext<Context>().let { c ->
        c.createConfigurationContext(Configuration(c.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
    }

    private fun save(name: String, view: View, width: Int, back: Int?) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (back != null) canvas.drawColor(back)
        view.draw(canvas)
        val dir = File(System.getProperty("screens.outDir"), System.getProperty("screens.label") ?: "latest").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Android's own look. */
    private fun stock(name: String, context: Context, shown: Notification) {
        val builder = Notification.Builder.recoverBuilder(context, shown)
        listOf("closed" to builder.createContentView(), "open" to builder.createBigContentView()).forEach { (kind, remote) ->
            if (remote == null) { println("PICNOTE: stock $name $kind has no view"); return@forEach }
            val parent = FrameLayout(context)
            parent.addView(remote.apply(context, parent))
            save("stock_${name}_$kind", parent, (380 * context.resources.displayMetrics.density).toInt(), Color.WHITE)
        }
    }

    /** The row of the screenshot, in twice its pixels of 922 across: text from 197, time up to 793, title up to 310 wide, lines up to 633 wide. */
    private fun phone(name: String, context: Context, shown: Notification, time: String, disconnect: String) {
        val s = 2f
        val regular = Typeface.create("sans-serif", Typeface.NORMAL)
        val size = Paint().apply { typeface = regular; textSize = 1000f }.measureText("Direct ↓220B/s ↑115B/s · 9.3MB").let { 558f * s / it * 1000f }
        val x = shown.extras
        val open = x.getCharSequence("android.bigText") ?: x.getCharSequence("android.text") ?: ""
        listOf("closed" to x.getCharSequence("android.text"), "open" to open).forEach { (kind, body) ->
            val parent = FrameLayout(context)
            fun text(value: CharSequence, left: Int, top: Int, room: Int, one: Boolean, bold: Boolean = false, color: Int = Color.WHITE, scale: Float = 1f) = TextView(context).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * scale)
                typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else regular
                setTextColor(color)
                includeFontPadding = false
                setLineSpacing(10f * s, 1f)
                if (one) { maxLines = 1; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
                text = value
                parent.addView(this, FrameLayout.LayoutParams(if (room > 0) (room * s).toInt() else -2, -2).apply { leftMargin = (left * s).toInt(); topMargin = (top * s).toInt() })
            }
            val title = text(x.getCharSequence("android.title")!!, 153, 34, 310, one = true, bold = true)
            val right = text(time, 0, 36, 0, one = true, color = 0xFFC4C6C6.toInt(), scale = .9f)
            right.measure(0, 0)
            (right.layoutParams as FrameLayout.LayoutParams).leftMargin = (750 * s).toInt() - right.measuredWidth
            val lines = text(body ?: "", 153, 88, 633, one = kind == "closed")
            lines.measure(View.MeasureSpec.makeMeasureSpec((633 * s).toInt(), View.MeasureSpec.EXACTLY), 0)
            var bottom = 88 + (lines.measuredHeight / s).toInt()
            if (kind == "open") {
                text(disconnect, 174, bottom + 62, 0, one = true, scale = .9f)
                bottom += 62 + 62
            }
            val card = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)
                    p.color = 0xFF737878.toInt()
                    canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 56 * s, 56 * s, p)
                    p.color = 0xFF10192C.toInt()
                    canvas.drawRoundRect(36 * s, 32 * s, 120 * s, 116 * s, 22 * s, 22 * s, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = 5 * s; p.color = 0xFF3FA9F5.toInt()
                    val shield = Path().apply { moveTo(78 * s, 42 * s); lineTo(104 * s, 53 * s); lineTo(104 * s, 76 * s); quadTo(102 * s, 97 * s, 78 * s, 107 * s); quadTo(54 * s, 97 * s, 52 * s, 76 * s); lineTo(52 * s, 53 * s); close() }
                    canvas.drawPath(shield, p)
                    p.color = 0xFFC4C6C6.toInt(); p.strokeWidth = 4 * s
                    val up = kind == "open"
                    canvas.drawPath(Path().apply { moveTo(764 * s, (if (up) 57 else 47) * s); lineTo(775 * s, (if (up) 47 else 57) * s); lineTo(786 * s, (if (up) 57 else 47) * s) }, p)
                    if (up) { p.style = Paint.Style.FILL; p.color = 0xFF868A8A.toInt(); canvas.drawRoundRect(142 * s, (bottom - 80) * s, 370 * s, (bottom - 6) * s, 37 * s, 37 * s, p) }
                }
            }
            parent.addView(card, 0, FrameLayout.LayoutParams(-1, ((bottom + 34) * s).toInt()))
            save("phone_${name}_$kind", parent, (835 * s).toInt(), null)
            fun cut(v: TextView) = v.layout.let { l -> (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 } }
            println("PICNOTE: ${System.getProperty("screens.label")} $name $kind title='${title.text}' cut=${cut(title)} width=${title.paint.measureText(title.text.toString()) / s}/310 | text='${lines.text.toString().replace("\n", " // ")}' cut=${cut(lines)} lines=${lines.lineCount} widest=${lines.text.lines().maxOf { lines.paint.measureText(it) } / s}/633")
        }
    }

    @Test
    fun cards() = listOf("en" to "en-US", "zh" to "zh-Hant-HK").forEach { (short, tag) ->
        val context = context(tag)
        val time = if (short == "en") "49 minutes ago" else "49 分鐘前"
        val disconnect = if (short == "en") "Disconnect" else "中斷連接"
        val tunnel = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "jp", activeProfileName = "Tokyo", vpnOnlyFor = listOf(TrafficKind.AI, TrafficKind.HONG_KONG))
        val down = tunnel.copy(standIns = listOf(RouteStandIn(TrafficKind.HONG_KONG, "HK", TrafficRoute.DIRECT)))
        val adsOnly = tunnel.copy(activeProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, vpnOnlyFor = null)
        listOf(Triple("quiet", tunnel, quiet), Triple("fast", tunnel, fast), Triple("down", down, fast), Triple("longest", tunnel, longest), Triple("ads", adsOnly, fast)).forEach { (name, state, sample) ->
            val shown = VpnNotificationFactory.buildForegroundNotification(context, state, VpnServiceRuntimeSupport.buildTrafficNotificationPayload(sample))
            phone("${name}_$short", context, shown, time, disconnect)
            stock("${name}_$short", context, shown)
        }
    }
}
