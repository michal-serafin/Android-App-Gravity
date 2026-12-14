package pl.gravity.launcher

import android.graphics.Matrix
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/**
 * „Squish”: ikony jak żelki.
 *  - uderzenie spłaszcza ikonę wzdłuż kierunku zderzenia (pole powierzchni bez zmian), potem kilka
 *    gasnących drgań – sprężyna liczona razem z fizyką,
 *  - w szybkim locie ikona lekko wydłuża się w kierunku ruchu,
 *  - dwa palce na jednej ikonie rozciągają ją (od [STRETCH_MIN] squishiness), po puszczeniu odskakuje.
 * [amount] 0 = sztywne jak dawniej (zero kosztu), 1 = galaretka. Nic się nie liczy, gdy wszystko leży.
 */
class Squish(private val world: PhysicsWorld, private val density: Float) {

    var amount = 0.5f
    /** sprężystość widżetów (osobny suwak): 0 = sztywne, 1 = mocno żelowe */
    var boxAmount = 0.55f

    private fun amt(i: Int) = if (world.isBox(i)) boxAmount else amount

    private var s = FloatArray(0)      // odkształcenie wzdłuż osi: <0 spłaszczenie, >0 wydłużenie
    private var sv = FloatArray(0)     // jego prędkość
    private var axX = FloatArray(0)
    private var axY = FloatArray(0)
    private var held = BooleanArray(0) // rozciągana palcami
    var busy = false
        private set

    private fun ensure() {
        val n = world.n
        if (s.size == n) return
        s = FloatArray(n); sv = FloatArray(n)
        axX = FloatArray(n) { 0f }; axY = FloatArray(n) { 1f }
        held = BooleanArray(n)
    }

    /** po kroku fizyki: uderzenia → kopnięcie sprężyny, potem jej ruch */
    fun update(dt: Float) {
        ensure()
        val w = world
        val n = w.n
        if (amount <= 0.001f && boxAmount <= 0.001f) {
            if (busy) { s.fill(0f); sv.fill(0f) }
            busy = false
            for (i in 0 until n) w.hitV[i] = 0f
            return
        }
        var any = false
        for (i in 0 until n) {
            val am = amt(i)
            if (am <= 0.001f) {
                w.hitV[i] = 0f
                if (s[i] != 0f || sv[i] != 0f) { s[i] = 0f; sv[i] = 0f }
                held[i] = false
                continue
            }
            // siła: na 100% efekty o 25% mocniejsze niż pierwsza wersja (gain 1.25)
            val g = am * 1.25f
            // im więcej squish, tym miększa sprężyna: niższa częstotliwość i słabsze tłumienie (dłuższe drganie)
            val om = OMEGA * (1f - 0.25f * am)
            val damp = DAMPING * (1f - 0.3f * am)
            val minHit = 140f * density * (1f - 0.5f * am)
            val k = om * om
            val c = 2f * damp * om
            val hv = w.hitV[i]
            // uderzenia ikon liczy Slime (organiczna fala); tu tylko widżety – spłaszczenie całego prostokąta
            if (hv > minHit && !held[i] && w.isBox(i)) {
                // siła uderzenia → docelowe spłaszczenie (max ~40% przy galarecie)
                // widżety mają własny suwak ([boxAmount]); 55% = dawne zachowanie przy 100% ikon
                val kick = min(1f, (hv - minHit) / (2600f * density)) * MAX_SQUASH * g
                if (kick > abs(s[i]) * 0.6f) {
                    val nl = hypot(w.hitNx[i], w.hitNy[i])
                    if (nl > 0.01f) { axX[i] = w.hitNx[i] / nl; axY[i] = w.hitNy[i] / nl }
                    if (s[i] > 0f) s[i] = 0f
                    sv[i] = -kick * om * 1.6f
                }
            }
            w.hitV[i] = 0f
            if (held[i]) { any = true; continue }
            if (s[i] == 0f && sv[i] == 0f) continue
            sv[i] += (-k * s[i] - c * sv[i]) * dt
            s[i] = (s[i] + sv[i] * dt).coerceIn(-0.62f, 1.1f)
            if (abs(s[i]) < 0.003f && abs(sv[i]) < 0.05f) { s[i] = 0f; sv[i] = 0f } else any = true
        }
        busy = any
    }

    // ---------------------------------------------------------------- rozciąganie palcami

    fun canStretch(box: Boolean = false) = (if (box) boxAmount else amount) >= STRETCH_MIN

    /** siła efektów: 0…1.25 (100% suwaka = o 25% więcej niż pierwsza wersja) */
    private fun gain() = amount * 1.25f

    /** dwa palce na ikonie [i]: oś = linia między palcami, [factor] = odległość / odległość na starcie */
    fun stretch(i: Int, ax: Float, ay: Float, factor: Float) {
        ensure()
        if (i !in s.indices) return
        val l = hypot(ax, ay)
        if (l < 0.01f) return
        held[i] = true
        axX[i] = ax / l; axY[i] = ay / l
        // im więcej squish, tym dalej da się rozciągnąć
        val maxS = 0.25f + 0.7f * amt(i)
        s[i] = (factor - 1f).coerceIn(-0.5f, maxS)
        sv[i] = 0f
        busy = true
    }

    /** puszczony – sprężyna wraca z drganiem */
    fun release(i: Int) {
        if (i !in held.indices) return
        held[i] = false
    }

    fun releaseAll() = held.fill(false)

    // ---------------------------------------------------------------- rysowanie

    /**
     * Macierz odkształcenia ciała [i] wokół punktu (cx, cy) w osiach ekranu. false = brak odkształcenia
     * (wtedy [m] nie jest ruszana – nic nie trzeba rysować inaczej).
     */
    fun fill(i: Int, cx: Float, cy: Float, m: Matrix): Boolean {
        val w = world
        if (i >= s.size || amt(i) <= 0.001f) return false
        // 1) sprężyna uderzenia / rozciągania
        var a = 1f; var b = 0f; var cc = 0f; var d = 1f
        val si = s[i]
        val has1 = si != 0f
        if (has1) {
            val p = 1f + si
            val q = 1f / p
            val ux = axX[i]; val uy = axY[i]
            a = q + (p - q) * ux * ux; b = (p - q) * ux * uy; cc = b; d = q + (p - q) * uy * uy
        }
        // 2) wydłużenie w locie (spokojne dryfowanie i stos – bez)
        val vx = w.vx[i]; val vy = w.vy[i]
        val sp = sqrt(vx * vx + vy * vy)
        val minSp = 700f * density
        val has2 = !w.isBox(i) && !w.softBodies && sp > minSp && !w.grabbed[i] && !w.asleep[i] && !held[i]
        if (has2) {
            val st = min(MAX_STRETCH, (sp - minSp) / (7000f * density)) * gain()
            val p = 1f + st
            val q = 1f / p
            val ux = vx / sp; val uy = vy / sp
            val va = q + (p - q) * ux * ux; val vb = (p - q) * ux * uy; val vd = q + (p - q) * uy * uy
            // V * A
            val na = va * a + vb * cc; val nb = va * b + vb * d
            val nc = vb * a + vd * cc; val nd = vb * b + vd * d
            a = na; b = nb; cc = nc; d = nd
        }
        if (!has1 && !has2) return false
        m.setValues(floatArrayOf(a, b, cx - a * cx - b * cy, cc, d, cy - cc * cx - d * cy, 0f, 0f, 1f))
        return true
    }

    companion object {
        /** sprężyna ~5 Hz, słabo tłumiona – 2–3 widoczne drgnięcia */
        private const val OMEGA = 2f * Math.PI.toFloat() * 5f
        private const val DAMPING = 0.22f
        private const val MAX_SQUASH = 0.42f
        private const val MAX_STRETCH = 0.22f
        /** od tej squishiness działa rozciąganie dwoma palcami */
        const val STRETCH_MIN = 0.5f
    }
}
