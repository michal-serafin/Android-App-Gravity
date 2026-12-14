package pl.gravity.launcher

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

/** Wspólny wygląd „matowego szkła” dla ustawień, przewodnika i menu. */
object Glass {
    const val TEXT = 0xF2FFFFFF.toInt()
    const val TEXT_DIM = 0xB3FFFFFF.toInt()
    const val TEXT_FAINT = 0x8CFFFFFF.toInt()
    const val ACCENT = 0xFF6EA8FF.toInt()
    const val DANGER = 0xFFFF6B6B.toInt()

    private fun dp(ctx: Context, v: Float) = (v * ctx.resources.displayMetrics.density).roundToInt()

    fun blurOn(act: Activity) = Build.VERSION.SDK_INT >= 31 &&
        runCatching { act.windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

    /** lekka niebieska poświata: mocniejsza u góry, słabsza u dołu; gradient promienisty od środka krawędzi */
    const val GLOW = 0x4F8CFF
    fun glow(radius: Float, cy: Float, alpha: Int): Drawable = GradientDrawable().apply {
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = radius
        setGradientCenter(0.5f, cy)
        colors = intArrayOf((alpha shl 24) or GLOW, (alpha / 3 shl 24) or GLOW, GLOW)
    }

    /**
     * tło pełnoekranowe: przyciemnienie + poświata u góry i u dołu. Całość można wygaszać przez .alpha
     * (szuflada i ostatnie aplikacje płynnie się pojawiają).
     */
    fun backdrop(ctx: Context, dim: Int): LayerDrawable {
        val w = ctx.resources.displayMetrics.widthPixels.toFloat()
        return LayerDrawable(arrayOf(ColorDrawable(dim), glow(w * 1.05f, 0f, 0x42), glow(w * 0.9f, 1f, 0x24)))
    }

    /** okno: rozmyte to, co pod spodem (pulpit albo tapeta) i ciemna szyba; bez rozmycia – prawie kryjące tło */
    fun setupWindow(act: Activity) {
        val blur = blurOn(act)
        act.window.setBackgroundDrawable(backdrop(act, if (blur) 0x9E0C0C10.toInt() else 0xF5121216.toInt()))
        if (blur && Build.VERSION.SDK_INT >= 31) {
            // rozmycie wymaga istniejącego DecorView (w onCreate przed setContentView go nie ma → NPE);
            // dostęp do decorView go tworzy, a gdyby system i tak odmówił – okno zostaje bez rozmycia, nie pada
            runCatching {
                act.window.decorView
                act.window.setBackgroundBlurRadius(dp(act, 48f))
            }
        }
    }

    /** karta sekcji: zaokrąglony, półprzezroczysty panel z cienką jasną obwódką */
    fun card(act: Activity): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(act, 16f)
        setPadding(p, dp(act, 6f), p, dp(act, 10f))
        background = GradientDrawable().apply {
            cornerRadius = dp(act, 24f).toFloat()
            setColor(if (blurOn(act)) 0x1FFFFFFF else 0xFF1D1D23.toInt())
            setStroke(dp(act, 1f), 0x1AFFFFFF)
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    fun title(tv: TextView) = tv.apply {
        textSize = 30f
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        setTextColor(TEXT)
        letterSpacing = -0.01f
    }

    /** nagłówek sekcji nad kartą: małe, rozstrzelone, przygaszone litery */
    fun header(tv: TextView) = tv.apply {
        textSize = 12.5f
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        isAllCaps = true
        letterSpacing = 0.09f
        setTextColor(TEXT_FAINT)
    }

    fun body(tv: TextView, dim: Boolean = false) = tv.apply { setTextColor(if (dim) TEXT_DIM else TEXT) }

    /** przycisk: szklana „pigułka” z podświetleniem przy dotyku */
    fun button(b: Button) = b.apply {
        isAllCaps = false
        textSize = 15f
        setTextColor(TEXT)
        stateListAnimator = null
        minHeight = dp(context, 48f)
        val r = dp(context, 18f).toFloat()
        background = RippleDrawable(
            ColorStateList.valueOf(0x33FFFFFF),
            GradientDrawable().apply { cornerRadius = r; setColor(0x24FFFFFF); setStroke(dp(context, 1f), 0x1FFFFFFF) },
            GradientDrawable().apply { cornerRadius = r; setColor(Color.WHITE) },
        )
    }

    fun switch(s: Switch) = s.apply {
        setTextColor(TEXT)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, 0xFFBDBDC4.toInt()))
        trackTintList = ColorStateList(states, intArrayOf(ACCENT, 0x40FFFFFF))
    }

    fun seek(sb: SeekBar) = sb.apply {
        progressTintList = ColorStateList.valueOf(ACCENT)
        progressBackgroundTintList = ColorStateList.valueOf(0x40FFFFFF)
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
    }
}
