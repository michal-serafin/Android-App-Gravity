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

    /** ultra-żel: ikony powoli rozpływają się pod grawitacją i leżą warstwami jedna na drugiej */
    var gel = false
        set(v) {
            field = v
            world.gel = v
            if (!v) world.flat.fill(0f)
        }
    private var gelBusy = false

    /**
     * Docelowe spłaszczenie: leżąca ikona – podstawa + ciężar ikon nad nią (dolne bardziej płaskie),
     * w locie lekko okrągła, złapana palcem – prawie kula. Zmiana powolna, jak topniejąca galaretka.
     */
    private fun updateGel(dt: Float) {
        val w = world
        val n = w.n
        if (w.flat.size != n) return
        val gl = hypot(w.gx, w.gy)
        val strong = gl > 1f
        val ux = w.gux; val uy = w.guy
        var any = false
        for (i in 0 until n) {
            if (w.isBox(i)) { w.flat[i] = 0f; continue }
            val target: Float
            val rate: Float
            if (w.grabbed[i]) {
                target = 0.08f; rate = 9f
            } else if (w.touching(i) && strong) {
                // ciężar: ikony w kolumnie nad tą (przeciwnie do grawitacji), zachodzące na nią w poprzek
                var load = 0
                for (j in 0 until n) {
                    if (j == i || w.isBox(j)) continue
                    val dx = w.x[j] - w.x[i]; val dy = w.y[j] - w.y[i]
                    val along = dx * ux + dy * uy
                    val across = abs(-dx * uy + dy * ux)
                    if (along < -0.5f * w.r[i] && across < (w.r[i] + w.r[j]) * 0.85f) load++
                }
                target = GEL_BASE + GEL_LOAD * min(load, 5)
                rate = 2.2f
            } else {
                target = if (strong) 0.14f else 0.1f
                rate = 2.5f
            }
            val f = w.flat[i]
            val nf = f + (target - f) * min(1f, rate * dt)
            w.flat[i] = if (abs(nf - target) < 0.002f) target else nf
            if (w.flat[i] != target) any = true
        }
        gelBusy = any
    }

    /** po kroku fizyki: uderzenia → kopnięcie sprężyny, potem jej ruch */
    fun update(dt: Float) {
        ensure()
        val w = world
        val n = w.n
        if (gel) updateGel(dt) else gelBusy = false
        if (amount <= 0.001f) {
            if (busy) { s.fill(0f); sv.fill(0f) }
            busy = gelBusy
            for (i in 0 until n) w.hitV[i] = 0f
            return
        }
        // siła: na 100% efekty o 25% mocniejsze niż pierwsza wersja (gain 1.25)
        val g = gain()
        // im więcej squish, tym miększa sprężyna: niższa częstotliwość i słabsze tłumienie (dłuższe drganie)
        val om = OMEGA * (1f - 0.25f * amount)
        val damp = DAMPING * (1f - 0.3f * amount)
        val minHit = 140f * density * (1f - 0.5f * amount)
        val k = om * om
        val c = 2f * damp * om
        var any = false
        for (i in 0 until n) {
            val hv = w.hitV[i]
            if (hv > minHit && !held[i]) {
                // siła uderzenia → docelowe spłaszczenie (max ~40% przy galarecie)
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
        busy = any || gelBusy
    }

    // ---------------------------------------------------------------- rozciąganie palcami

    fun canStretch() = amount >= STRETCH_MIN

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
        val maxS = 0.25f + 0.7f * amount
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
        val gf = if (gel && i < w.flat.size && !w.isBox(i)) w.flat[i] else 0f
        if ((amount <= 0.001f && gf == 0f) || i >= s.size) return false
        // 1) sprężyna uderzenia / rozciągania
        var a = 1f; var b = 0f; var cc = 0f; var d = 1f
        val si = if (amount <= 0.001f) 0f else s[i]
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
        val has2 = amount > 0.001f && sp > minSp && !w.grabbed[i] && !w.asleep[i] && !held[i]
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
        // 3) ultra-żel: spłaszczenie wzdłuż grawitacji – dokładnie ten kształt, który liczy fizyka
        if (gf != 0f) {
            val p = 1f / (1f + gf)        // wzdłuż grawitacji
            val q = 1f + gf               // w poprzek
            val ux = w.gux; val uy = w.guy
            val ga = q + (p - q) * ux * ux; val gb = (p - q) * ux * uy; val gd = q + (p - q) * uy * uy
            val na = ga * a + gb * cc; val nb = ga * b + gb * d
            val nc = gb * a + gd * cc; val nd = gb * b + gd * d
            a = na; b = nb; cc = nc; d = nd
        }
        if (!has1 && !has2 && gf == 0f) return false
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
        /** ultra-żel: spłaszczenie leżącej ikony i dodatek za każdą ikonę nad nią */
        private const val GEL_BASE = 0.3f
        private const val GEL_LOAD = 0.075f
    }
}
