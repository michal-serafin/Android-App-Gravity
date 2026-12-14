package pl.gravity.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.provider.AlarmClock
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.util.TimeZone

/**
 * Wbudowany podwójny zegar w stylu HyperOS: dwie kolumny „miasto / godzina / data”.
 * Lewa kolumna = strefa telefonu, prawa = [secondZone]. Dotknięcie w dowolnym miejscu otwiera aplikację Zegar.
 */
class DualClockView(ctx: Context, secondZone: String) : LinearLayout(ctx) {

    private val columns = ArrayList<Triple<TextView, TextClock, TextClock>>()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val local = TimeZone.getDefault().id
        val zones = listOf(null to cityOf(local), secondZone.ifEmpty { "Europe/London" }.let { it to cityOf(it) })
        for ((tz, city) in zones) {
            val col = LinearLayout(ctx).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val cityView = TextView(ctx).apply {
                text = city
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setShadowLayer(6f, 0f, 1f, 0x66000000)
            }
            val time = TextClock(ctx).apply {
                format24Hour = "HH:mm"
                format12Hour = "h:mm"
                timeZone = tz
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                gravity = Gravity.CENTER
                includeFontPadding = false
                letterSpacing = -0.02f
                setShadowLayer(8f, 0f, 1f, 0x55000000)
            }
            val date = TextClock(ctx).apply {
                format24Hour = "MM/dd EEE"
                format12Hour = "MM/dd EEE"
                timeZone = tz
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setShadowLayer(6f, 0f, 1f, 0x66000000)
            }
            col.addView(cityView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            col.addView(time, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            col.addView(date, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(col, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            columns += Triple(cityView, time, date)
        }
        setOnClickListener { openClock() }
    }

    /**
     * Aplikacja Zegar jak z ikony. ACTION_SHOW_ALARMS wprost nie działa: HyperOS wymaga do niego uprawnienia
     * SET_ALARM i odmawiał (Permission Denial) – dlatego zegar nigdy nic nie otwierał. Znajdujemy więc
     * aplikację, która obsługuje budziki, i uruchamiamy jej ekran startowy (bez żadnych uprawnień).
     */
    private fun openClock() {
        runCatching {
            val pm = context.packageManager
            val pkg = pm.resolveActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS), 0)?.activityInfo?.packageName
            val launch = pkg?.let { pm.getLaunchIntentForPackage(it) } ?: return
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { android.util.Log.w("GravityClock", "nie można otworzyć zegara", it) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        // rozmiary jak w HyperOS: duża godzina, mały podpis
        val colW = w / 2f
        val big = minOf(colW * 0.265f, h * 0.32f)
        val small = big * 0.3f
        post {
            for ((c, t, d) in columns) {
                c.setTextSize(TypedValue.COMPLEX_UNIT_PX, small)
                t.setTextSize(TypedValue.COMPLEX_UNIT_PX, big)
                d.setTextSize(TypedValue.COMPLEX_UNIT_PX, small)
            }
        }
    }

    companion object {
        fun cityOf(zoneId: String): String =
            zoneId.substringAfterLast('/').replace('_', ' ')
    }
}
