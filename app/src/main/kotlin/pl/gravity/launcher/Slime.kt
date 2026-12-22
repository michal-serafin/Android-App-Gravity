package pl.gravity.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Slime: każda ikona ma [K] promieni-sprężyn rozłożonych równo wokół środka (w osiach ekranu),
 * sprzężonych z sąsiadami. Promień k = r · m[k]. Uderzenie spłaszcza kroplę wzdłuż normalnej
 * i wypycha boki, sąsiedzi przenoszą falę dookoła, pole powierzchni zostaje stałe – stąd organiczne,
 * nieregularne drgania zamiast owalu.
 *
 *  - [amount] (squishiness): zwykłe ikony – fala w małym zakresie, rysowana wygięciem bitmapy na siatce,
 *  - [water] (ultra-żel, pulpit): kropla ma własny nieregularny kształt (kilka harmonicznych), leżąc rozlewa
 *    się – szeroka podstawa z „ramionami”, kopuła u góry – i tak samo liczą ją zderzenia, ściany i dotyk.
 *
 * Gdy wszystko leży i nic nie drga, nic się nie liczy (Simulation usypia).
 */
class Slime(private val world: PhysicsWorld, private val density: Float) {

    var amount = 0.5f
    /** woda: 0 = gęsty żel, 1 = prawie woda (rozlewa się szerzej, miększa, dłużej faluje) */
    var wateriness = 0.6f
    /** skala efektów: suwak 0…1 → 0…2.67 (poprzednie 100% = 60% suwaka) */
    // suwak 0…1 → 0…5.33; poprzednie 100% (2.67) to teraz 50%. Do 2.67 wzory jak dawniej,
    // powyżej [wx] – nadwyżka, która dalej zmiękcza, rozlewa i wzmacnia plusk (z bezpiecznymi granicami)
    private val wt get() = min(wateriness * W_FULL, W_OLD)
    private val wx get() = max(0f, wateriness * W_FULL - W_OLD)
    /** płynność kształtu: poniżej 8% kropla coraz bardziej trzyma swój kształt (0% = okrągła, tylko drga) */
    private val keep get() = (wateriness / 0.08f).coerceIn(0f, 1f)
    var water = false
        set(v) {
            field = v
            world.gel = v
            world.shape = if (v) this else null
        }

    private var n = -1
    private var m = FloatArray(0)      // n*K: mnożnik promienia
    private var mv = FloatArray(0)     // n*K: jego prędkość
    private var tgt = FloatArray(0)    // n*K: kształt docelowy (spoczynkowy)
    private var seed = FloatArray(0)   // n*K: własna nieregularność kropli (woda)
    private var rest = FloatArray(0)   // 0…1: kropla leży
    private var flat = FloatArray(0)   // spłaszczenie wzdłuż grawitacji
    private var flatT = FloatArray(0)  // jego cel
    private var lying = BooleanArray(0) // stan „leży” z histerezą
    /** woda: placek po uderzeniu (0…1) i jego oś (normalna zderzenia) */
    private var splat = FloatArray(0)
    private var spX = FloatArray(0)
    private var spY = FloatArray(0)
    /** o ile wzrósł placek w tej klatce (świeże uderzenie) */
    private var splatNew = 0f
    private var airT = FloatArray(0)    // czas bez styku
    private var maxM = FloatArray(0)
    private var deformed = BooleanArray(0)
    var busy = false
        private set
    /** pierwsza klatka po przydziale: kształt od razu = docelowy */
    private var fresh = false

    val active get() = water || amount > 0.001f

    /** woda bez rdzenia: kształt kropli liczy [SoftWater], tu tylko obrys do rysowania */
    var soft: SoftWater? = null

    /** ciała już stoją: dociągnij kształty do celu i zatrzymaj (żeby mikrodrgania nie trzymały symulacji) */
    fun settle() {
        val nb = min(world.n, rest.size)
        for (i in 0 until nb) {
            val b = i * K
            for (k in 0 until K) { m[b + k] = tgt[b + k]; mv[b + k] = 0f }
            flat[i] = flatT[i]
            rest[i] = if (rest[i] >= 0.5f) 1f else 0f
        }
        busy = false
    }

    /** kopia kształtów (bez dynamiki) dla strony odłączonej od fizyki; oś „dołu” z chwili zamrożenia */
    var frozenUx = 0f
        private set
    var frozenUy = 1f
        private set

    /**
     * Woda bez rdzenia: obrys w [KH] kierunkach, liczony wprost z punktów fizyki. 20 kierunków (co 18°) gubiło
     * ostre końce płaskich placków – narysowana kropla pod widżetem miała połowę swojego pola („malała”).
     * null = zwykły tryb (sprężyny [m]).
     */
    var mHi: FloatArray? = null
        private set
    /**
     * Ten sam obrys do rysowania: gładka krzywa po obwodzie kropli ([KH] punktów x, y w promieniach ikony).
     * Promienie [mHi] zostają dla dotyku; rysowana nimi wygięta albo rozciągnięta kropla miała kanty i kolce.
     */
    private var curve: FloatArray? = null

    fun frozenCopy(): Slime {
        val c = Slime(world, density)
        c.n = n
        c.m = m.copyOf()
        c.mHi = mHi?.copyOf()
        c.curve = curve?.copyOf()
        c.maxM = maxM.copyOf()
        c.deformed = deformed.copyOf()
        c.frozenUx = world.gux
        c.frozenUy = world.guy
        return c
    }


    private fun ensure() {
        val c = world.n
        if (c == n) return
        n = c
        mHi = null
        curve = null
        m = FloatArray(c * K) { 1f }
        mv = FloatArray(c * K)
        tgt = FloatArray(c * K) { 1f }
        seed = FloatArray(c * K)
        // nowy świat (np. zmiana pulpitu): krople startują już rozlane, bez ponownego „topnienia” od kuli
        rest = FloatArray(c) { 1f }
        flat = FloatArray(c) { (min(1.6f, 0.38f + 0.6f * wt) + 0.15f * wx) * keep }
        flatT = flat.copyOf()
        lying = BooleanArray(c) { true }
        splat = FloatArray(c); spX = FloatArray(c); spY = FloatArray(c) { 1f }
        airT = FloatArray(c)
        fresh = true
        maxM = FloatArray(c) { 1f }
        deformed = BooleanArray(c)
        val rnd = java.util.Random(c * 7919L + 17)
        for (i in 0 until c) {
            // każda kropla inna: 2., 3. i 5. harmoniczna o losowych fazach (miękkie, „gumowe” wybrzuszenia)
            val p2 = rnd.nextFloat() * 6.283f; val p3 = rnd.nextFloat() * 6.283f; val p5 = rnd.nextFloat() * 6.283f
            val a2 = 0.025f + 0.02f * rnd.nextFloat()
            val a3 = 0.02f + 0.02f * rnd.nextFloat()
            val a5 = 0.008f + 0.01f * rnd.nextFloat()
            for (k in 0 until K) {
                val ph = ANG[k]
                seed[i * K + k] = a2 * cos(2 * ph + p2) + a3 * cos(3 * ph + p3) + a5 * cos(5 * ph + p5)
            }
        }
    }

    // ---------------------------------------------------------------- kształt docelowy (woda)

    /** kształt spoczynkowy kropli [i] w osiach ekranu; pole = pole koła r (średnia m² = 1) */
    private fun buildTarget(i: Int) {
        val w = world
        val b = i * K
        if (!water || w.isBox(i)) {
            for (k in 0 until K) tgt[b + k] = 1f
            return
        }
        val ux = w.gux; val uy = w.guy          // „w dół”
        val f = flat[i]
        val ea = 1f + f                         // półoś w poprzek
        val eb = 1f / (1f + f)                  // półoś wzdłuż grawitacji
        val re = rest[i]
        val spl = splat[i] * (min(1.5f, 0.55f + 0.45f * wt) + 0.15f * wx) * keep   // placek: przy dużej wodnistości proporcje do ~6:1
        // lot: kształt łezki – ogon z tyłu (przeciwnie do ruchu), przód okrągły; długość ogona rośnie z prędkością
        val vx = w.vx[i]; val vy = w.vy[i]
        val sp = hypot(vx, vy)
        // próg niski – przy słabej grawitacji pulpitu krople spadają wolno, a łezka ma być widać od razu
        val minSp = 110f * density
        val tear = if (sp > minSp) min(1f, (sp - minSp) / (1100f * density)) * (min(1.1f, 0.4f + 0.3f * wt) + 0.1f * wx) * keep * (1f - re) else 0f
        val mx = if (sp > 1e-3f) vx / sp else 0f
        val my = if (sp > 1e-3f) vy / sp else 0f
        var sum2 = 0f
        for (k in 0 until K) {
            val dx = COS[k]; val dy = SIN[k]
            val along = dx * ux + dy * uy        // 1 = prosto w dół
            val across = -dx * uy + dy * ux
            var r = 1f / sqrt((across / ea) * (across / ea) + (along / eb) * (along / eb))
            // kąt od „dołu”: 0 = dół, π = góra
            val fromDown = kotlin.math.acos(along.coerceIn(-1f, 1f))
            // leżąca kropla rozlewa się: jedna szeroka, płaska podstawa (plateau od dołu do ~65°, bez dołka
            // pośrodku – wcześniejsze dwa garby po bokach dawały dwa płaty), wyżej łagodne „ramiona”; góra bez wcięć
            val base = exp(-(fromDown / 1.2f).let { val q = it * it; q * q })
            val arm = exp(-((fromDown - 1.75f) / 0.45f).let { it * it })
            r *= 1f + re * keep * ((0.16f + 0.2f * wt + 0.1f * wx) * base + (0.02f + 0.03f * wt + 0.03f * wx) * arm)
            r *= 1f + seed[b + k] * (0.6f + 0.4f * re)
            if (tear > 0f) {
                val cm = dx * mx + dy * my               // 1 = przód (kierunek ruchu), -1 = tył
                val back = max(0f, -cm)
                // ostry ogon (wysoka potęga = wąski szpic) i lekko spłaszczony, szeroki przód
                r *= 1f + tear * (1.6f * back * back * back * back + 0.25f * back) - tear * 0.12f * max(0f, cm) * max(0f, cm)
            }
            if (spl > 0f) {
                // placek: elipsa spłaszczona wzdłuż normalnej uderzenia, szeroka wzdłuż powierzchni
                val cn = dx * spX[i] + dy * spY[i]
                val ct = -dx * spY[i] + dy * spX[i]
                val pa = 1f + spl
                val pb = 1f / (1f + spl)
                r *= 1f / sqrt((cn / pb) * (cn / pb) + (ct / pa) * (ct / pa))
            }
            tgt[b + k] = r
            sum2 += r * r
        }
        convex(tgt, null, b)
        sum2 = 0f
        for (k in 0 until K) sum2 += tgt[b + k] * tgt[b + k]
        val norm = 1f / sqrt(sum2 / K)
        for (k in 0 until K) tgt[b + k] *= norm
    }

    /**
     * Bez fałd: punkt obrysu nie może zapaść się do środka poza cięciwę między sąsiadami (lekka tolerancja
     * zostawia miękkie falowanie). To usuwa „wciętą” oś przy mocnym ściśnięciu.
     */
    private fun convex(arr: FloatArray, vel: FloatArray?, b: Int) {
        repeat(2) {
            for (k in 0 until K) {
                val m1 = arr[b + (k + K - 1) % K]
                val m2 = arr[b + (k + 1) % K]
                val lim = 2f * m1 * m2 * COSD / (m1 + m2) * 0.985f
                if (arr[b + k] < lim) {
                    arr[b + k] = lim
                    if (vel != null && vel[b + k] < 0f) vel[b + k] = 0f
                }
            }
        }
    }

    private val lim = FloatArray(K)
    private val sm = FloatArray(K)

    /**
     * Woda: kropla dostaje miejsce aż do płaszczyzny w pół drogi (wg promieni) do każdego sąsiada, do ścian
     * i do widżetów – tam spłaszcza się we wspólną ściankę; brakującą powierzchnię oddaje wolnym bokom (wydyma się).
     */
    private fun squeeze(i: Int) {
        val w = world
        val b = i * K
        val x = w.x[i]; val y = w.y[i]
        val r = w.r[i]
        for (k in 0 until K) lim[k] = 3f
        fun plane(nx: Float, ny: Float, dist: Float) {
            for (k in 0 until K) {
                val c = COS[k] * nx + SIN[k] * ny
                if (c > 0.02f) {
                    val l = dist / (c * r)
                    if (l < lim[k]) lim[k] = l
                }
            }
        }
        for (j in 0 until n) {
            if (j == i) continue
            val dx = w.x[j] - x; val dy = w.y[j] - y
            if (w.isBox(j)) {
                // najbliższy punkt (obróconego) prostokąta widżetu
                val cs = cos(w.ang[j]); val sn = sin(w.ang[j])
                val lx = (-dx) * cs + (-dy) * sn
                val ly = -(-dx) * sn + (-dy) * cs
                val qlx = lx.coerceIn(-w.hw[j], w.hw[j]); val qly = ly.coerceIn(-w.hh[j], w.hh[j])
                val qx = w.x[j] + qlx * cs - qly * sn - x
                val qy = w.y[j] + qlx * sn + qly * cs - y
                val d = hypot(qx, qy)
                if (d < 1e-3f || d > r * 2.5f) continue
                plane(qx / d, qy / d, d)
            } else {
                val d = hypot(dx, dy)
                val rj = w.r[j]
                if (d < 1e-3f || d > (r + rj) * 1.6f) continue
                plane(dx / d, dy / d, d * r / (r + rj))
            }
        }
        // ściany i podłoga
        plane(-1f, 0f, x - w.left)
        plane(1f, 0f, w.right - x)
        plane(0f, -1f, y - w.top)
        plane(0f, 1f, w.bottom - y)
        // styk: kropla zawsze dopływa do powierzchni, której dotyka jej rdzeń w fizyce (sąsiad, ściana, podłoga,
        // widżet) – widoczny styk = styk w fizyce, bez szpar; przy plusku także do powierzchni nieco dalej
        val reach = world.coreK + 0.3f + 0.4f * splat[i]
        for (k in 0 until K) if (lim[k] < reach) tgt[b + k] = lim[k]
        for (k in 0 until K) if (tgt[b + k] > lim[k]) tgt[b + k] = lim[k]
        // zaokrąglone narożniki między ściankami: zgniecione balony z wodą, nie płytki
        repeat(3) {
            for (k in 0 until K) sm[k] = 0.5f * tgt[b + k] + 0.25f * (tgt[b + (k + K - 1) % K] + tgt[b + (k + 1) % K])
            for (k in 0 until K) tgt[b + k] = min(sm[k], lim[k])
        }
        // woda jest nieściśliwa: pole kropli zostaje stałe – ściśnięta przelewa się w wolne strony
        // (nadmiar – chudnie, brak – wydyma się tam, gdzie jest miejsce)
        repeat(6) {
            var all = 0f
            var free = 0f
            for (k in 0 until K) {
                if (tgt[b + k] > lim[k]) tgt[b + k] = lim[k]
                val v = tgt[b + k] * tgt[b + k]
                all += v
                if (tgt[b + k] < lim[k] * 0.999f) free += v
            }
            val need = K.toFloat() - all
            if (abs(need) <= 0.002f * K || free < 1e-3f) return@repeat
            val s = sqrt(max(0.3f, (free + need) / free)).coerceIn(0.7f, 1.5f)
            for (k in 0 until K) if (tgt[b + k] < lim[k] * 0.999f) tgt[b + k] = min(tgt[b + k] * s, MAX_SPREAD)
        }
        for (k in 0 until K) if (tgt[b + k] > lim[k]) tgt[b + k] = lim[k]
        convex(tgt, null, b)
    }

    // ---------------------------------------------------------------- dynamika

    /**
     * „Leży” z histerezą: styk na granicy potrafi znikać co klatkę – bez tego kropla migała między
     * leży / nie leży, kształt się zmieniał, styk znowu… i symulacja nigdy nie zasypiała.
     */
    private fun isLying(i: Int, dt: Float, strong: Boolean, slow: Float): Boolean {
        val w = world
        val sp = hypot(w.vx[i], w.vy[i])
        if (w.touching(i)) airT[i] = 0f else airT[i] += dt
        lying[i] = if (lying[i]) {
            !(w.grabbed[i] || !strong || sp > slow * 1.8f || airT[i] > 0.12f)
        } else {
            !w.grabbed[i] && strong && w.touching(i) && sp < slow
        }
        return lying[i]
    }

    fun update(dt: Float) {
        ensure()
        val w = world
        if (!active) {
            if (busy) { m.fill(1f); mv.fill(0f); deformed.fill(false); maxM.fill(1f); busy = false }
            return
        }
        val sw = soft
        if (water && sw != null && sw.enabled) {
            var hi = mHi
            if (hi == null || hi.size != n * KH) { hi = FloatArray(n * KH) { 1f }; mHi = hi }
            var cv = curve
            if (cv == null || cv.size != n * KH * 2) { cv = FloatArray(n * KH * 2); curve = cv }
            for (i in 0 until min(n, w.n)) {
                val mx = sw.radial(i, hi, i * KH)
                sw.contour(i, cv, i * KH * 2)
                // zgrubny obrys (co [SUB_H]-ty kierunek) dla tego, co dalej czyta [m]
                for (k in 0 until K) m[i * K + k] = hi[i * KH + k * SUB_H]
                maxM[i] = mx
                deformed[i] = true
                for (k in 0 until K) mv[i * K + k] = 0f
            }
            busy = false
            fresh = false
            return
        }
        mHi = null
        curve = null
        val g = hypot(w.gx, w.gy)
        val strong = g > 1f
        val gRef = 9.81f * w.pxPerMeter
        val slow = 260f * density
        // zwykłe ikony: mały zakres; woda: pełny
        val amp = if (water) 1f else amount * 1.25f * 0.55f
        val om = OMEGA * (if (water) (max(0.2f, 0.75f - 0.4f * wt) - 0.03f * wx) * (2f - keep) else 1f - 0.2f * amount)
        val kS = om * om
        val cD = 2f * (if (water) DAMP * (max(0.45f, 1.25f - 0.5f * wt) - 0.08f * wx) else DAMP) * om
        // im bardziej wodniste, tym mniejszy rdzeń w fizyce – krople mocniej się zgniatają i zlewają w stosie
        // mniejszy rdzeń: krople mocniej się zgniatają, stos jest niższy i bardziej płynny
        // rdzeń prawie pełny: w gęstym stosie komórka kropli ma ~93% jej pola (resztę dopełnia przelewanie się) –
        // przy mniejszym kropla w ścisku traciła połowę pola i wyglądała na zgniecioną
        if (water) world.coreK = 0.95f + (0.91f - 0.02f * wx - 0.95f) * keep
        val kL = kS * COUPLE
        val minHit = 140f * density
        var any = false
        val h = dt / 2f
        for (i in 0 until n) {
            if (w.isBox(i)) continue
            val b = i * K
            // --- woda: spłaszczenie i rozlewanie leżącej kropli (płynne, bez skoków)
            if (water) {
                val ly = isLying(i, dt, strong, slow)
                // oderwanie od podłoża szybko (łezka od razu), osiadanie wolniej
                rest[i] += ((if (ly) 1f else 0f) - rest[i]) * min(1f, (if (ly) 3.5f else 9f) * dt)
                val wf = (min(1.6f, 0.38f + 0.6f * wt) + 0.15f * wx) * keep   // spłaszczenie leżącej kropli
                val ft = if (w.grabbed[i]) 0.04f else 0.08f + (wf - 0.08f) * rest[i] * min(1f, g / (0.03f * gRef) + 0.3f)
                flatT[i] = ft
                // w powietrzu / złapana: szybko okrągła (łezka widoczna od razu); leżąc rozlewa się wolniej
                flat[i] += (ft - flat[i]) * min(1f, (if (w.grabbed[i] || ft < flat[i]) 9f else 2.8f) * dt)
                if (abs(flat[i] - ft) < 0.003f) flat[i] = ft
            } else {
                // zwykła galaretka: leżąc lekko osiada pod własnym ciężarem (zależnie od siły grawitacji)
                val ly = isLying(i, dt, strong, slow)
                // oderwanie od podłoża szybko (łezka od razu), osiadanie wolniej
                rest[i] += ((if (ly) 1f else 0f) - rest[i]) * min(1f, (if (ly) 3.5f else 9f) * dt)
            }
            if (water) {
                // plusk: mocne uderzenie rozpłaszcza kroplę w placek wzdłuż powierzchni; zbiera się powoli
                val hv0 = w.hitV[i]
                if (hv0 > 250f * density) {
                    // siła plusku zależy od prędkości uderzenia w szerokim zakresie: lekkie stuknięcie – mały plusk
                    val s = min(1f, (hv0 - 250f * density) / (4500f * density))
                    val nl = hypot(w.hitNx[i], w.hitNy[i])
                    if (s > splat[i] && nl > 0.01f) {
                        splatNew = s - splat[i]
                        splat[i] = s
                        spX[i] = w.hitNx[i] / nl; spY[i] = w.hitNy[i] / nl
                    }
                }
                if (splat[i] > 0f) {
                    // przy powierzchni zbiera się w ~0.3–0.6 s (wodniste dłużej); w powietrzu znika od razu
                    val air = airT[i] > 0.04f
                    splat[i] -= dt * (if (air) 10f else max(1.6f, 3.4f - 0.7f * wt) - 0.2f * wx)
                    if (splat[i] < 0.01f || w.grabbed[i]) splat[i] = 0f
                    any = true
                }
            }
            buildTarget(i)
            if (water) squeeze(i)
            if (water && splatNew > 0.05f) {
                // plusk w chwili uderzenia: kropla od razu rozbryzguje się w placek (z rozpędem – lekko za daleko),
                // dopiero potem miękka sprężyna powoli ją zbiera
                val jump = min(0.85f, 0.2f + 0.65f * splatNew)
                for (k in 0 until K) {
                    val j = b + k
                    val d = tgt[j] - m[j]
                    m[j] += d * jump
                    mv[j] = d * (1f - jump) * 18f + d * 6f
                }
            }
            splatNew = 0f
            if (fresh) for (k in 0 until K) { m[b + k] = tgt[b + k]; mv[b + k] = 0f }
            if (!water && rest[i] > 0.01f && strong) {
                // osiadanie: spłaszczenie wzdłuż grawitacji, maks. ~7% przy pełnej ziemskiej i 100%
                val sag = rest[i] * min(1f, g / gRef) * 0.07f * amp / 0.69f
                val ux = w.gx / g; val uy = w.gy / g
                for (k in 0 until K) {
                    val c = COS[k] * ux + SIN[k] * uy
                    tgt[b + k] *= 1f - sag * (c * c - 0.5f) * 2f
                }
            }
            // --- uderzenie: spłaszczenie wzdłuż normalnej, boki wypchnięte (wzór cos² – pole bez zmian)
            val hv = w.hitV[i]
            if (hv > minHit) {
                val nl = hypot(w.hitNx[i], w.hitNy[i])
                if (nl > 0.01f) {
                    val nx = w.hitNx[i] / nl; val ny = w.hitNy[i] / nl
                    // już mocno ściśnięta (np. dociśnięta widżetem) – kolejne uderzenia nie pogłębiają ściśnięcia
                    val cur = 1f - multAt(i, atan2(ny, nx))
                    val room = (1f - cur / (if (water) 0.6f else 0.35f)).coerceIn(0f, 1f)
                    val kick = min(1f, (hv - minHit) / (2600f * density)) * MAX_KICK * amp * om * room * (if (water) 1.5f else 1f)
                    // pierwszy „rzut” mocniejszy, z drobną losową asymetrią – fala nie jest idealnie symetryczna
                    for (k in 0 until K) {
                        val c = COS[k] * nx + SIN[k] * ny
                        mv[b + k] -= kick * (c * c - 0.5f) * 2f * (1f + 0.25f * seed[b + ((k + 3) % K)] * 10f)
                    }
                }
            }
            // --- sprężyny: do kształtu + z sąsiadami (fala obiega kroplę), 2 podkroki
            repeat(2) {
                for (k in 0 until K) {
                    val j = b + k
                    val prev = b + (k + K - 1) % K
                    val next = b + (k + 1) % K
                    // sąsiedzi sprzężeni przez odchyłkę od kształtu: fala obiega kroplę, a spoczynek = dokładnie kształt
                    val dj = m[j] - tgt[j]
                    val a = -kS * dj + kL * ((m[prev] - tgt[prev]) + (m[next] - tgt[next]) - 2f * dj) - cD * mv[j]
                    mv[j] += a * h
                }
                for (k in 0 until K) {
                    val j = b + k
                    m[j] = (m[j] + mv[j] * h).coerceIn(0.35f, 2.2f)
                }
            }
            convex(m, mv, b)
            if (water) {
                // twarda granica: nawet falując kropla nie wchodzi w sąsiada, ścianę ani widżet
                for (k in 0 until K) {
                    val j = b + k
                    if (m[j] > lim[k]) { m[j] = lim[k]; if (mv[j] > 0f) mv[j] = 0f }
                }
            }
            // --- pole powierzchni stałe (łagodnie, żeby nie dodawać energii)
            var s2 = 0f
            var t2 = 0f
            for (k in 0 until K) { s2 += m[b + k] * m[b + k]; t2 += tgt[b + k] * tgt[b + k] }
            if (s2 > 1e-4f) {
                val corr = 1f + 0.5f * (sqrt(t2 / s2) - 1f)
                for (k in 0 until K) m[b + k] *= corr
            }
            // --- czy coś jeszcze drga
            var mx = 0f
            var dev = 0f
            var moving = false
            for (k in 0 until K) {
                val j = b + k
                mx = max(mx, m[j])
                dev = max(dev, abs(m[j] - 1f))
                if (abs(m[j] - tgt[j]) > 0.003f || abs(mv[j]) > 0.03f) moving = true
            }
            if (!moving) {
                // dociągnij do kształtu i zatrzymaj (inaczej mikrodrgania trzymałyby symulację)
                for (k in 0 until K) { m[b + k] = tgt[b + k]; mv[b + k] = 0f }
            }
            // „leży” dociąga się do 0/1 i staje (bez tego wykładnicze dochodzenie trzymałoby symulację)
            if (rest[i] < 0.01f) rest[i] = 0f else if (rest[i] > 0.99f) rest[i] = 1f
            if (water && flat[i] != flatT[i]) moving = true
            if (rest[i] != 0f && rest[i] != 1f) moving = true
            maxM[i] = mx
            deformed[i] = dev > 0.004f
            if (moving) any = true
        }
        busy = any
        fresh = false
    }

    // ---------------------------------------------------------------- odczyt kształtu

    fun isDeformed(i: Int) = i < deformed.size && deformed[i]

    fun maxMult(i: Int) = if (i < maxM.size) maxM[i] else 1f

    /** mnożnik promienia w kierunku kąta [phi] (osie ekranu), liniowo między sprężynami */
    fun multAt(i: Int, phi: Float): Float {
        if (i >= n) return 1f
        val hi = mHi
        if (hi != null && hi.size == n * KH) {
            var u = phi / STEP_H
            u -= kotlin.math.floor(u / KH) * KH
            val k1 = u.toInt() % KH
            val k2 = (k1 + 1) % KH
            val f = u - u.toInt()
            val b = i * KH
            return hi[b + k1] + (hi[b + k2] - hi[b + k1]) * f
        }
        var u = phi / STEP
        u -= kotlin.math.floor(u / K) * K
        val k1 = u.toInt() % K
        val k0 = (k1 + K - 1) % K
        val k2 = (k1 + 1) % K
        val k3 = (k1 + 2) % K
        val f = u - u.toInt()
        val b = i * K
        // gładko (Catmull-Rom) między sprężynami – liniowo obrys i ikona miały „kanty” co 18°
        val p0 = m[b + k0]; val p1 = m[b + k1]; val p2 = m[b + k2]; val p3 = m[b + k3]
        val f2 = f * f; val f3 = f2 * f
        return 0.5f * (2f * p1 + (p2 - p0) * f + (2f * p0 - 5f * p1 + 4f * p2 - p3) * f2 + (3f * p1 - p0 - 3f * p2 + p3) * f3)
    }

    /** podparcie (najdalszy punkt obrysu w kierunku n) jako mnożnik r – do ścian */
    fun support(i: Int, nx: Float, ny: Float): Float {
        if (i >= n) return 1f
        val b = i * K
        var best = 0f
        for (k in 0 until K) {
            val d = m[b + k] * (COS[k] * nx + SIN[k] * ny)
            if (d > best) best = d
        }
        return best
    }

    /** gładki obrys (Catmull-Rom przez punkty sprężyn) w osiach ekranu */
    fun outline(i: Int, cx: Float, cy: Float, r: Float, out: Path) {
        out.rewind()
        if (i >= n) { out.addCircle(cx, cy, r, Path.Direction.CW); return }
        val cv = curve
        if (cv != null && cv.size == n * KH * 2) {
            val bh = i * KH * 2
            for (k in 0 until KH) {
                val x = cx + r * cv[bh + 2 * k]
                val y = cy + r * cv[bh + 2 * k + 1]
                if (k == 0) out.moveTo(x, y) else out.lineTo(x, y)
            }
            out.close()
            return
        }
        val b = i * K
        val px = tmpX; val py = tmpY
        for (k in 0 until K) {
            px[k] = cx + COS[k] * r * m[b + k]
            py[k] = cy + SIN[k] * r * m[b + k]
        }
        out.moveTo(px[0], py[0])
        for (k in 0 until K) {
            val k0 = (k + K - 1) % K; val k2 = (k + 1) % K; val k3 = (k + 2) % K
            out.cubicTo(
                px[k] + (px[k2] - px[k0]) / 6f, py[k] + (py[k2] - py[k0]) / 6f,
                px[k2] - (px[k3] - px[k]) / 6f, py[k2] - (py[k3] - py[k]) / 6f,
                px[k2], py[k2],
            )
        }
        out.close()
    }

    private val tmpX = FloatArray(K)
    private val tmpY = FloatArray(K)
    private val verts = FloatArray((GRID + 1) * (GRID + 1) * 2)

    /**
     * Bitmapa ikony wygięta jak galaretka: siatka [GRID]×[GRID], każdy węzeł odsunięty promieniowo
     * od środka ciała (ccx, ccy) o mnożnik kształtu; [factor] = jaka część odkształcenia trafia w ikonę,
     * [angOff] = obrót widoku (kąty sprężyn są w osiach ekranu).
     */
    fun drawWarped(
        canvas: Canvas, bmp: Bitmap, left: Float, top: Float, size: Float,
        ccx: Float, ccy: Float, angOff: Float, i: Int, factor: Float, paint: Paint,
    ) {
        var p = 0
        for (gy in 0..GRID) for (gx in 0..GRID) {
            val x = left + size * gx / GRID
            val y = top + size * gy / GRID
            val dx = x - ccx; val dy = y - ccy
            val mm = if (abs(dx) + abs(dy) < 0.01f) 1f else 1f + factor * (multAt(i, atan2(dy, dx) + angOff) - 1f)
            verts[p++] = ccx + dx * mm
            verts[p++] = ccy + dy * mm
        }
        canvas.drawBitmapMesh(bmp, GRID, GRID, verts, 0, null, 0, paint)
    }

    private val vertsF = FloatArray((GRID_F + 1) * (GRID_F + 1) * 2)

    /**
     * Woda: cała ikona rozciągnięta na obrys kropli – okrąg wpisany w ikonę (jej treść) trafia dokładnie
     * na brzeg kropli, rogi bitmapy (przezroczyste) wychodzą poza nią. (cx, cy, r) = ciało w fizyce.
     */
    fun drawFilled(canvas: Canvas, bmp: Bitmap, cx: Float, cy: Float, r: Float, i: Int, paint: Paint) {
        val half = 0.5f
        val content = 0.46f                     // promień treści ikony (jak w IconCache) względem boku
        val cv = curve?.takeIf { i < n && it.size == n * KH * 2 }
        val b = i * KH * 2
        var p = 0
        for (gy in 0..GRID_F) for (gx in 0..GRID_F) {
            val u = gx.toFloat() / GRID_F - half
            val v = gy.toFloat() / GRID_F - half
            val rho = sqrt(u * u + v * v)
            if (rho < 1e-4f) { vertsF[p++] = cx; vertsF[p++] = cy; continue }
            if (cv != null) {
                var q = atan2(v, u) / STEP_H
                if (q < 0f) q += KH
                val k1 = q.toInt() % KH
                val k2 = (k1 + 1) % KH
                val f = q - q.toInt()
                val s = r * (rho / content)
                vertsF[p++] = cx + s * (cv[b + 2 * k1] + (cv[b + 2 * k2] - cv[b + 2 * k1]) * f)
                vertsF[p++] = cy + s * (cv[b + 2 * k1 + 1] + (cv[b + 2 * k2 + 1] - cv[b + 2 * k1 + 1]) * f)
                continue
            }
            val rr = r * multAt(i, atan2(v, u)) * (rho / content)
            vertsF[p++] = cx + u / rho * rr
            vertsF[p++] = cy + v / rho * rr
        }
        canvas.drawBitmapMesh(bmp, GRID_F, GRID_F, vertsF, 0, null, 0, paint)
    }

    companion object {
        private const val GRID_F = 26
        const val K = 20
        /** gęsty obrys wody: [SUB_H] kierunków na jeden z [K] */
        const val SUB_H = 5
        const val KH = K * SUB_H
        private val STEP_H = (2 * PI / KH).toFloat()
        val COSH = FloatArray(KH) { cos(it * STEP_H) }
        val SINH = FloatArray(KH) { sin(it * STEP_H) }
        private const val W_OLD = 1.6f / 0.6f
        private const val W_FULL = W_OLD * 2f
        private const val GRID = 12
        private val STEP = (2 * PI / K).toFloat()
        private val ANG = FloatArray(K) { it * STEP }
        private val COS = FloatArray(K) { cos(it * STEP) }
        private val SIN = FloatArray(K) { sin(it * STEP) }
        private val COSD = cos(STEP)
        /** ~4 Hz, słabo tłumione; sprzężenie z sąsiadami przenosi falę dookoła */
        private val OMEGA = (2 * PI * 4.2).toFloat()
        private const val DAMP = 0.16f
        private const val COUPLE = 0.55f
        /** najdalej, dokąd przelewa się ściśnięta kropla (promienie) */
        private const val MAX_SPREAD = 2.4f
        private const val MAX_KICK = 0.5f
    }
}
