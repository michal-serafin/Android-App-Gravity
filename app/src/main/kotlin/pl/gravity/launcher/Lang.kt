package pl.gravity.launcher

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.roundToInt

/** Język interfejsu Gravity: domyślnie angielski, opcjonalnie polski (Ustawienia → Language). */
object Lang {
    @Volatile
    private var cached: Boolean? = null

    fun isPolish(ctx: Context): Boolean =
        cached ?: (Prefs(ctx).language == "pl").also { cached = it }

    fun set(ctx: Context, code: String) {
        Prefs(ctx).language = code
        cached = code == "pl"
    }
}

/** tekst w bieżącym języku Gravity */
fun Context.tr(en: String, pl: String): String = if (Lang.isPolish(this)) pl else en

/**
 * Wibracje. Trzy osobne przełączniki (uderzenia ikon, gesty, dotyk) i dwa zestawy suwaków:
 * uderzenia mają własną długość/siłę, gesty i dotyk dzielą drugi zestaw.
 */
object Haptics {
    const val MAX_MS = 100
    private var lastImpact = 0L
    private var vib: Vibrator? = null

    private fun vibrator(ctx: Context): Vibrator? =
        vib ?: Compat.vibrator(ctx)?.takeIf { it.hasVibrator() }?.also { vib = it }

    private fun buzz(ctx: Context, ms: Int, amp: Int) {
        if (ms <= 0) return
        val v = vibrator(ctx) ?: return
        // siła = długość w ms (jak w ustawieniach systemu); amplituda zawsze pełna
        val a = if (v.hasAmplitudeControl()) amp.coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
        runCatching { v.vibrate(VibrationEffect.createOneShot(ms.toLong().coerceAtLeast(1), a)) }
    }

    /** przytrzymanie ikony, pasek kolorów itp. */
    fun tick(ctx: Context, scale: Float = 1f) {
        val p = Prefs(ctx)
        if (!p.hapticTouch) return
        buzz(ctx, (p.hapticMs * scale).toInt().coerceAtLeast(if (p.hapticMs > 0) 1 else 0), 255)
    }

    /** gesty nawigacji */
    fun gesture(ctx: Context, scale: Float = 1f) {
        val p = Prefs(ctx)
        if (!p.hapticGestures) return
        buzz(ctx, (p.hapticMs * scale).toInt().coerceAtLeast(if (p.hapticMs > 0) 1 else 0), 255)
    }

    /** uderzenie ikony o ikonę/krawędź; strength 0..1 = jak mocne było uderzenie */
    fun impact(ctx: Context, strength: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastImpact < 45) return
        val p = Prefs(ctx)
        if (!p.hapticImpacts || p.impactMs <= 0) return
        lastImpact = now
        // mocniejsze uderzenie = dłuższa wibracja, maks. ustawione ms
        buzz(ctx, (p.impactMs * (0.3f + 0.7f * strength)).roundToInt().coerceAtLeast(1), 255)
    }
}
