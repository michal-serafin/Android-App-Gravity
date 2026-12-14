package pl.gravity.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils

/** Geometria "bańki" ikony: ikona + podpis pod nią mieszczą się w okręgu o promieniu radius(). */
object IconGeom {
    fun labelH(s: Float) = s * 0.26f
    /** szerokość podpisu w koszu (mieści się w bańce) */
    fun labelW(s: Float) = s * 1.24f
    /** szerokość podpisu na pulpicie – pełne nazwy jak w HyperOS, np. „InPost Mobile” */
    fun labelWideW(s: Float) = s * 1.75f

    fun radius(s: Float, labels: Boolean): Float {
        if (!labels) return s * 0.52f
        val a = s * 0.04f + s + s * 0.04f + labelH(s)
        val hw = labelW(s) / 2f
        return (a * a + hw * hw) / (2f * a)
    }

    /** przesunięcie środka ikony względem środka bańki */
    fun iconOffY(s: Float, labels: Boolean) = if (labels) -radius(s, true) + s * 0.04f + s / 2f else 0f

    /** górna krawędź podpisu względem środka bańki */
    fun labelTop(s: Float) = -radius(s, true) + s * 0.04f + s + s * 0.04f
}

/** Bitmapy ikon i podpisów, wspólne dla pulpitu, doku i szuflady. */
class IconCache(private val ctx: Context) {
    private val icons = HashMap<String, Triple<AppEntry, Int, Bitmap>>()
    private val labels = HashMap<String, Triple<AppEntry, Int, Bitmap>>()
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun icon(a: AppEntry, px: Int): Bitmap {
        val c = icons[a.key]
        if (c != null && c.first === a && c.second == px) return c.third
        val s = px.coerceAtLeast(8)
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val d = (a.icon.constantState?.newDrawable(ctx.resources) ?: a.icon).mutate()
        val cv = Canvas(b)
        if (d !is android.graphics.drawable.AdaptiveIconDrawable) {
            // stare (kwadratowe) ikony przycinamy do koła, jak robi HyperOS
            val path = android.graphics.Path().apply { addCircle(s / 2f, s / 2f, s * 0.46f, android.graphics.Path.Direction.CW) }
            cv.clipPath(path)
            d.setBounds((s * 0.04f).toInt(), (s * 0.04f).toInt(), (s * 0.96f).toInt(), (s * 0.96f).toInt())
        } else {
            d.setBounds(0, 0, s, s)
        }
        d.draw(cv)
        icons[a.key] = Triple(a, px, b)
        return b
    }

    fun label(a: AppEntry, px: Int, wide: Boolean = true): Bitmap {
        val map = if (wide) labels else narrowLabels
        val c = map[a.key]
        if (c != null && c.first === a && c.second == px) return c.third
        val s = px.toFloat()
        val w = (if (wide) IconGeom.labelWideW(s) else IconGeom.labelW(s)).toInt().coerceAtLeast(1)
        val h = IconGeom.labelH(s).toInt().coerceAtLeast(1)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        textPaint.textSize = s * 0.2f
        textPaint.setShadowLayer(s * 0.045f, 0f, s * 0.012f, 0xC0000000.toInt())
        val text = TextUtils.ellipsize(a.label, textPaint, w - s * 0.08f, TextUtils.TruncateAt.END).toString()
        val fm = textPaint.fontMetrics
        Canvas(b).drawText(text, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
        map[a.key] = Triple(a, px, b)
        return b
    }

    private val narrowLabels = HashMap<String, Triple<AppEntry, Int, Bitmap>>()

    fun trim(keep: Set<String>) {
        icons.keys.retainAll(keep)
        labels.keys.retainAll(keep)
        narrowLabels.keys.retainAll(keep)
    }
}
