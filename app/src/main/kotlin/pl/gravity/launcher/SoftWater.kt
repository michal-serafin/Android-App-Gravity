package pl.gravity.launcher

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Woda bez rdzenia: każda kropla (ikona) to miękkie ciało z [K] punktów na obwodzie – nic sztywnego w środku.
 *
 *  - pole powierzchni stałe (woda jest nieściśliwa) – twarde więzy,
 *  - napięcie powierzchniowe: każda krawędź ściąga swoje końce ze stałą siłą → bez grawitacji kropla jest okrągła,
 *    z grawitacją rozlewa się tym bardziej, im słabsze napięcie ([fluidity]),
 *  - lepkość gasi drgania wewnątrz kropli,
 *  - zderzenia punkt po punkcie: ściany, dokładny (obrócony) prostokąt widżetu i obrysy innych kropli.
 *
 * Kropla położona na rogu przewiesza się i spływa, wciska się w szczeliny, przy przechyle stos płynie.
 * Świat ([PhysicsWorld]) dalej prowadzi widżety; krople prowadzi ta klasa i co klatkę oddaje światu ich środki
 * i prędkości (dotyk, rysowanie, strony pulpitu działają bez zmian). Zmiany z zewnątrz (przesunięcie środka,
 * rzut – nowa prędkość) są przenoszone na punkty.
 *
 * Metoda: dynamika pozycyjna (PBD) – stabilna przy dużych krokach, bez wybuchów.
 */
class SoftWater(private val w: PhysicsWorld, private val density: Float) {

    /** włączone: ultra-żel + „woda bez rdzenia” */
    var enabled = false
        set(v) {
            field = v
            w.softBodies = v
            if (!v) n = -1
        }

    /** płynność kształtu (suwak 0…1): mało = okrągła kropla, dużo = kałuża */
    var fluidity = 0.12f
    /**
     * Konsystencja kropli 0..1 (suwak): lepkość – 0 = rzadka jak woda (od razu zmienia kształt),
     * 1 = gęsta jak żel (kształt zmienia powoli). Mnożnik lepkości 0.1×…4×.
     */
    var consistency = 0.5f
    /** zasięg kropli (promienie) – powyżej 100% płynności rośnie, żeby kałuża mogła się dalej rozlać */
    private var reachMax = MAX_REACH
    private var outlineVisc = VEL_SMOOTH_RATE
    private var smoothN = SMOOTH_N

    var busy = false
    /** diagnostyka „skoków”: ile razy kropla została odbudowana od zera / rozplątana */
    var resets = 0
    var untangles = 0
        private set

    private var n = -1
    private var px = FloatArray(0); private var py = FloatArray(0)
    private var qx = FloatArray(0); private var qy = FloatArray(0)
    private var vx = FloatArray(0); private var vy = FloatArray(0)
    private var area0 = FloatArray(0)
    private var lastX = FloatArray(0); private var lastY = FloatArray(0)
    private var lastVx = FloatArray(0); private var lastVy = FloatArray(0)
    private var bx0 = FloatArray(0); private var by0 = FloatArray(0)
    private var bx1 = FloatArray(0); private var by1 = FloatArray(0)
    /** punkt dotyka ściany/widżetu w tym podkroku: normalna (do tarcia) */
    private var cnx = FloatArray(0); private var cny = FloatArray(0)
    /** sztywność obrysu: pełna przy styku z inną kroplą, mała dla kropli leżącej osobno (pełne rozlanie) */
    private var bend = FloatArray(0)
    /** 0 = leży, 1 = w locie albo w palcach (łagodne przejście); napięcie kropli w tym podkroku */
    private var air = FloatArray(0); private var ten = FloatArray(0)
    /** energia kropli przed podkrokiem i bilans grup stykających się kropli ([balanceEnergy]) */
    private var e0 = FloatArray(0); private var gain = FloatArray(0); private var kin = FloatArray(0)
    private var group = IntArray(0); private var driven = BooleanArray(0)
    /** środki kropli z bieżącej iteracji (strona wypychania z przeszkód) */
    private var ccx = FloatArray(0); private var ccy = FloatArray(0)
    private var touch = BooleanArray(0)
    /** kropla czegoś dotyka (ściana, widżet, inna kropla) */
    private var landed = BooleanArray(0)
    /** łączne przesunięcie widżetu przez wodę w tej klatce (do prędkości na koniec kroku) */
    private var boxDx = FloatArray(0); private var boxDy = FloatArray(0); private var boxDa = FloatArray(0)
    /** punkt dociśnięty w ostatnim przejściu zderzeń (sąsiad, widżet, ściana) – pole odzyskują pozostałe */
    private var pressed = BooleanArray(0)
    /** czego dotyka punkt (do tarcia względnego): -1 ściana, inaczej indeks kropli albo widżetu */
    private var cref = IntArray(0)
    /** średnia prędkość kropli w podkroku (odniesienie tarcia dla sąsiadów) */
    private var dmx = FloatArray(0); private var dmy = FloatArray(0)

    private fun soft(i: Int) = !w.isBox(i)

    /** tablice świata, dla których liczone są punkty – nowe (allocate) = świat zbudowany od nowa */
    private var worldX: FloatArray? = null

    /** kształty do odtworzenia po zbudowaniu świata (np. powrót na pulpit): punkty względem środków, n*K*2 */
    var pending: FloatArray? = null

    private fun ensure() {
        val c = w.n
        // świat zbudowany od nowa (zmiana pulpitu, blokada ekranu…) – nawet przy tej samej liczbie elementów
        // inne ciała mogą być na tych indeksach: punkty od nowa (inaczej kropla po widżecie była zapadnięta)
        if (c == n && w.x === worldX) return
        worldX = w.x
        n = c
        px = FloatArray(c * K); py = FloatArray(c * K)
        qx = FloatArray(c * K); qy = FloatArray(c * K)
        vx = FloatArray(c * K); vy = FloatArray(c * K)
        cnx = FloatArray(c * K); cny = FloatArray(c * K)
        touch = BooleanArray(c * K)
        landed = BooleanArray(c) { true }
        pressed = BooleanArray(c * K)
        cref = IntArray(c * K)
        dmx = FloatArray(c); dmy = FloatArray(c)
        area0 = FloatArray(c)
        lastX = FloatArray(c); lastY = FloatArray(c)
        lastVx = FloatArray(c); lastVy = FloatArray(c)
        bx0 = FloatArray(c); by0 = FloatArray(c); bx1 = FloatArray(c); by1 = FloatArray(c)
        ccx = FloatArray(c); ccy = FloatArray(c)
        bend = FloatArray(c) { BEND_TOUCH }
        air = FloatArray(c); ten = FloatArray(c); phase = FloatArray(c) { Float.NaN }
        e0 = FloatArray(c); gain = FloatArray(c); kin = FloatArray(c); group = IntArray(c); driven = BooleanArray(c)
        boxDx = FloatArray(c); boxDy = FloatArray(c); boxDa = FloatArray(c)
        val pd = pending
        pending = null
        for (i in 0 until c) {
            if (!soft(i)) continue
            if (pd != null && pd.size == c * K * 2 && !pd[i * K * 2].isNaN()) restoreBody(i, pd)
            else initBody(i)
        }
    }

    private fun restoreBody(i: Int, pd: FloatArray) {
        val b = i * K
        for (k in 0 until K) {
            px[b + k] = w.x[i] + pd[(b + k) * 2]
            py[b + k] = w.y[i] + pd[(b + k) * 2 + 1]
            vx[b + k] = 0f; vy[b + k] = 0f
        }
        area0[i] = 0.5f * K * w.r[i] * w.r[i] * sin(2f * PI.toFloat() / K)
        if (!healthy(i)) initBody(i) else writeBack(i)
    }

    /** kształty kropli względem ich środków (do zapamiętania przy odłączeniu strony); null = brak */
    fun exportRel(): FloatArray? {
        if (!enabled || n != w.n || w.x !== worldX || n <= 0) return null
        val out = FloatArray(n * K * 2) { Float.NaN }
        for (i in 0 until n) {
            if (!soft(i)) continue
            val b = i * K
            for (k in 0 until K) {
                out[(b + k) * 2] = px[b + k] - w.x[i]
                out[(b + k) * 2 + 1] = py[b + k] - w.y[i]
            }
        }
        return out
    }

    /** kropla w porządku: skończone liczby i pole niezapadnięte */
    private fun healthy(i: Int): Boolean {
        val b = i * K
        for (k in 0 until K) if (px[b + k].isNaN() || py[b + k].isNaN() || px[b + k].isInfinite() || py[b + k].isInfinite()) return false
        // pole ze znakiem: odwrócona („na lewą stronę”) kropla ma ujemne – więzy pola pompowałyby ją bez końca
        val a = area(b)
        if (!(a > area0[i] * 0.3f && a < area0[i] * 3f)) return false
        var cx = 0f; var cy = 0f
        for (k in 0 until K) { cx += px[b + k]; cy += py[b + k] }
        cx /= K; cy /= K
        val lim = w.r[i] * (reachMax + 0.6f)
        for (k in 0 until K) {
            val dx = px[b + k] - cx; val dy = py[b + k] - cy
            if (dx * dx + dy * dy > lim * lim) return false
        }
        return true
    }

    /** nowa kropla: elipsa o polu koła ikony, lekko rozlana wzdłuż grawitacji (nie „topnieje” od kuli) */
    private fun initBody(i: Int) {
        val b = i * K
        val r = w.r[i]
        if (w.x[i].isNaN() || w.y[i].isNaN()) { w.x[i] = (w.left + w.right) / 2f; w.y[i] = (w.top + w.bottom) / 2f }
        val ux = w.gux; val uy = w.guy          // dół
        // bok tak, żeby (bok, dół) miał tę samą orientację co osie ekranu (x, y) – inaczej kropla startowała
        // odwrócona („na lewą stronę”, ujemne pole): uznawana za zepsutą, co klatkę odbudowywana jako sztywna kula
        val tx = uy; val ty = -ux
        val a = 1.25f
        for (k in 0 until K) {
            val c = COS[k]; val s = SIN[k]
            // współrzędne w osiach (bok, dół)
            val lt = c * r * a
            val ld = s * r / a
            px[b + k] = w.x[i] + tx * lt + ux * ld
            py[b + k] = w.y[i] + ty * lt + uy * ld
            vx[b + k] = w.vx[i]; vy[b + k] = w.vy[i]
        }
        // pole koła z K punktów (wpisany wielokąt) – stałe niezależnie od kształtu startowego
        area0[i] = 0.5f * K * r * r * sin(2f * PI.toFloat() / K)
        if (area(b) < 0f) reverse(b)
        writeBack(i)
    }

    /** obrys nie jest prostym wielokątem: obiega środek nie raz (suma skrętów ≠ 360°) albo krawędzie się krzyżują */
    private fun tangled(i: Int): Boolean = !windingOk(i * K) || crossing(i * K) >= 0

    /** obrys obiega środek dokładnie raz (suma kątów skrętu ±2π) */
    private fun windingOk(b: Int): Boolean {
        var turn = 0f
        for (k in 0 until K) {
            val kp = if (k == 0) K - 1 else k - 1
            val kn = if (k == K - 1) 0 else k + 1
            val ax = px[b + k] - px[b + kp]; val ay = py[b + k] - py[b + kp]
            val bx = px[b + kn] - px[b + k]; val by = py[b + kn] - py[b + k]
            turn += kotlin.math.atan2(ax * by - ay * bx, ax * bx + ay * by)
        }
        return abs(abs(turn) - 2f * PI.toFloat()) <= 1f
    }

    /** pierwsza para krzyżujących się (niesąsiednich) krawędzi jako e * K + f, albo -1 */
    private fun crossing(b: Int): Int {
        for (e in 0 until K) {
            val e1 = if (e == K - 1) 0 else e + 1
            val ax = px[b + e]; val ay = py[b + e]; val bx = px[b + e1]; val by = py[b + e1]
            for (f in e + 2 until K) {
                if (e == 0 && f == K - 1) continue
                val f1 = if (f == K - 1) 0 else f + 1
                val cx = px[b + f]; val cy = py[b + f]; val dx = px[b + f1]; val dy = py[b + f1]
                val d1 = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
                val d2 = (bx - ax) * (dy - ay) - (by - ay) * (dx - ax)
                if ((d1 > 0f) == (d2 > 0f)) continue
                val d3 = (dx - cx) * (ay - cy) - (dy - cy) * (ax - cx)
                val d4 = (dx - cx) * (by - cy) - (dy - cy) * (bx - cx)
                if ((d3 > 0f) != (d4 > 0f)) return e * K + f
            }
        }
        return -1
    }

    private val ordA = FloatArray(K)
    private val ordI = IntArray(K)
    private val tmpP = FloatArray(K * 4)

    /**
     * Rozplątanie. Najpierw lokalnie (2-opt): krawędzie e i f się przecięły – odwrócenie kolejności punktów
     * e+1..f usuwa pętelkę, a punkty zostają na miejscu (kształt bez zmian). Dawniej zawsze układaliśmy wszystkie
     * punkty według kąta wokół środka: dla kropli niewypukłej (np. leżącej na innej jak rogalik) dawało to inny,
     * błędny kształt – kropla na styku „podskakiwała” zamiast spokojnie się ułożyć (log: 6–12× na 0.4 s).
     * Pełne ułożenie wokół środka tylko, gdy obrys owinął się podwójnie.
     */
    private fun untangle(i: Int) {
        val b = i * K
        repeat(6) {
            val c = crossing(b)
            if (c < 0) {
                if (windingOk(b)) { if (area(b) < 0f) reverse(b); return }
                return@repeat
            }
            var lo = c / K + 1; var hi = c % K
            while (lo < hi) { swapPts(b + lo, b + hi); lo++; hi-- }
        }
        if (windingOk(b) && crossing(b) < 0) { if (area(b) < 0f) reverse(b); return }
        sortAround(i)
    }

    private fun swapPts(a: Int, c: Int) {
        var t = px[a]; px[a] = px[c]; px[c] = t
        t = py[a]; py[a] = py[c]; py[c] = t
        t = vx[a]; vx[a] = vx[c]; vx[c] = t
        t = vy[a]; vy[a] = vy[c]; vy[c] = t
    }

    /** ostateczność: punkty po kolei wokół środka (prosty wielokąt); pole dopełni się samo w kilku klatkach */
    private fun sortAround(i: Int) {
        val b = i * K
        var cx = 0f; var cy = 0f
        for (k in 0 until K) { cx += px[b + k]; cy += py[b + k] }
        cx /= K; cy /= K
        for (k in 0 until K) { ordI[k] = k; ordA[k] = kotlin.math.atan2(py[b + k] - cy, px[b + k] - cx) }
        for (a in 1 until K) {
            val ki = ordI[a]; val ka = ordA[a]
            var j = a - 1
            while (j >= 0 && ordA[j] > ka) { ordA[j + 1] = ordA[j]; ordI[j + 1] = ordI[j]; j-- }
            ordA[j + 1] = ka; ordI[j + 1] = ki
        }
        for (k in 0 until K) {
            val s = b + ordI[k]
            tmpP[k * 4] = px[s]; tmpP[k * 4 + 1] = py[s]; tmpP[k * 4 + 2] = vx[s]; tmpP[k * 4 + 3] = vy[s]
        }
        for (k in 0 until K) {
            px[b + k] = tmpP[k * 4]; py[b + k] = tmpP[k * 4 + 1]; vx[b + k] = tmpP[k * 4 + 2]; vy[b + k] = tmpP[k * 4 + 3]
        }
        if (area(b) < 0f) reverse(b)
    }

    /** odwróć kolejność punktów (orientacja obrysu) */
    private fun reverse(b: Int) {
        var lo = 1; var hi = K - 1
        while (lo < hi) {
            var t = px[b + lo]; px[b + lo] = px[b + hi]; px[b + hi] = t
            t = py[b + lo]; py[b + lo] = py[b + hi]; py[b + hi] = t
            t = vx[b + lo]; vx[b + lo] = vx[b + hi]; vx[b + hi] = t
            t = vy[b + lo]; vy[b + lo] = vy[b + hi]; vy[b + hi] = t
            lo++; hi--
        }
    }

    private fun area(b: Int): Float {
        var s = 0f
        for (k in 0 until K) {
            val k1 = if (k == K - 1) 0 else k + 1
            s += px[b + k] * py[b + k1] - px[b + k1] * py[b + k]
        }
        return 0.5f * s
    }

    /** środek i średnia prędkość → świat */
    private fun writeBack(i: Int) {
        val b = i * K
        var sx = 0f; var sy = 0f; var svx = 0f; var svy = 0f
        for (k in 0 until K) { sx += px[b + k]; sy += py[b + k]; svx += vx[b + k]; svy += vy[b + k] }
        val cx = sx / K; val cy = sy / K
        w.x[i] = cx; w.y[i] = cy
        w.vx[i] = svx / K; w.vy[i] = svy / K
        lastX[i] = cx; lastY[i] = cy
        lastVx[i] = w.vx[i]; lastVy[i] = w.vy[i]
    }

    /** zmiany z zewnątrz (zmiana pulpitu, układanie, rzut, zatrzymanie) przenieś na punkty */
    private fun syncFromWorld(i: Int) {
        val b = i * K
        val dx = w.x[i] - lastX[i]; val dy = w.y[i] - lastY[i]
        if (abs(dx) > 0.01f || abs(dy) > 0.01f) {
            for (k in 0 until K) { px[b + k] += dx; py[b + k] += dy }
            lastX[i] = w.x[i]; lastY[i] = w.y[i]
        }
        val dvx = w.vx[i] - lastVx[i]; val dvy = w.vy[i] - lastVy[i]
        if (abs(dvx) > 0.5f || abs(dvy) > 0.5f) {
            for (k in 0 until K) { vx[b + k] += dvx; vy[b + k] += dvy }
            lastVx[i] = w.vx[i]; lastVy[i] = w.vy[i]
        }
    }

    fun stopAll() {
        vx.fill(0f); vy.fill(0f)
        for (i in 0 until min(n, w.n)) if (soft(i)) { lastVx[i] = 0f; lastVy[i] = 0f; w.vx[i] = 0f; w.vy[i] = 0f }
        busy = false
    }

    fun step(dt: Float) {
        if (!enabled || w.n == 0 || dt <= 0f) return
        ensure()
        for (i in 0 until n) if (soft(i)) syncFromWorld(i)
        val gRef = max(sqrt(w.gx * w.gx + w.gy * w.gy + w.gz * w.gz), 1f)
        // silniejsza grawitacja mocniej ściska stos – potrzebuje krótszych podkroków, żeby leżał spokojnie
        val sub = (SUB * sqrt(gRef / (SUB_G * density))).roundToInt().coerceIn(SUB, 2 * SUB)
        val h = dt / sub
        lastH = h
        // napięcie: przy płynności 0 kropla prawie okrągła, przy ~12% rozlana w miękką kroplę; od połowy suwaka
        // napięcie dalej spada (dawniej stawało na 0.25 g – nawet na 100% krople trzymały kuliste kształty),
        // przy 100% kropla rozlewa się w kałużę
        val s = ((fluidity - 0.5f) / 0.5f).coerceIn(0f, 1f)
        val sm = s * s * (3f - 2f * s)
        // 100–150%: napięcie spada dalej (do 1/5), a kałuża może sięgać dalej (do 2× zasięgu)
        val over = ((fluidity - 1f) / 0.5f).coerceIn(0f, 1f)
        val tension = gRef * ((0.25f * (1f - sm) + 0.008f * sm) * (1f - 0.8f * over) + 6f * exp(-11f * fluidity))
        reachMax = MAX_REACH * (1f + over)
        // wygładzenie w poprzek też działa jak napięcie (ściąga w kulkę) – od 75% płynności słabnie, od 125% znika;
        // przed zaplątaniem chroni wtedy sztywność na załamaniach ([stiffen])
        smoothN = SMOOTH_N * (1f - ((fluidity - 0.75f) / 0.5f).coerceIn(0f, 1f))
        val viscMul = 0.1f * Math.pow(40.0, consistency.coerceIn(0f, 1f).toDouble()).toFloat()
        val visc = 7f * viscMul
        outlineVisc = VEL_SMOOTH_RATE * viscMul
        val maxV = w.maxSpeed
        val depen = MAX_DEPEN * density
        val rebound = MAX_REBOUND * density
        var anyFast = false
        repeat(sub) {
            // --- siły → prędkości, przewidywane położenia
            val ax = w.gx + w.shakeX; val ay = w.gy + w.shakeY
            for (i in 0 until n) {
                if (!soft(i)) continue
                val b = i * K
                // w powietrzu i w palcach kroplę zbiera napięcie powierzchniowe, na podłożu znów się rozlewa
                air[i] += ((if (w.grabbed[i] || !landed[i]) 1f else 0f) - air[i]) * min(AIR_RATE * h, 1f)
                val tn = tension + max(AIR_TENSION * gRef - tension, 0f) * air[i]
                ten[i] = tn
                e0[i] = energy(b, tn)
                // sztywność przechodzi łagodnie (~0.2 s), żeby kształt nie przeskakiwał przy zetknięciu
                val bt = if (hitLeft.size > i && hitLeft[i] > 0) BEND_TOUCH else BEND_ALONE
                bend[i] += (bt - bend[i]) * min(5f * h, 1f)
                // napięcie powierzchniowe: stała siła wzdłuż każdej krawędzi
                for (k in 0 until K) {
                    val k1 = if (k == K - 1) 0 else k + 1
                    val ex = px[b + k1] - px[b + k]; val ey = py[b + k1] - py[b + k]
                    val l = sqrt(ex * ex + ey * ey)
                    if (l < 1e-4f) continue
                    val f = tn * h / l
                    vx[b + k] += ex * f; vy[b + k] += ey * f
                    vx[b + k1] -= ex * f; vy[b + k1] -= ey * f
                }
                var mvx = 0f; var mvy = 0f
                for (k in 0 until K) { mvx += vx[b + k]; mvy += vy[b + k] }
                mvx /= K; mvy /= K
                // trzymana palcem: środek jedzie do palca, kształt dalej żyje
                if (w.grabbed[i]) {
                    var cx = 0f; var cy = 0f
                    for (k in 0 until K) { cx += px[b + k]; cy += py[b + k] }
                    cx /= K; cy /= K
                    val tvx = ((w.tx[i] - cx) / (h * sub)).coerceIn(-maxV, maxV)
                    val tvy = ((w.ty[i] - cy) / (h * sub)).coerceIn(-maxV, maxV)
                    val dvx = tvx - mvx; val dvy = tvy - mvy
                    for (k in 0 until K) { vx[b + k] += dvx; vy[b + k] += dvy }
                    mvx = tvx; mvy = tvy
                } else {
                    for (k in 0 until K) { vx[b + k] += ax * h; vy[b + k] += ay * h }
                    mvx += ax * h; mvy += ay * h
                }
                // lepkość: ruch względem średniej kropli wygasa
                val keep = 1f / (1f + visc * h)
                // opór powietrza (spokojna prędkość spadania)
                val sp = sqrt(mvx * mvx + mvy * mvy)
                val ts = w.terminalSpeed
                val drag = if (ts > 0f && !w.grabbed[i]) 1f / (1f + gRef / (ts * ts) * sp * h) else 1f
                // tarcie o szybę (Coulomba, od docisku gz): na płasko leżącym telefonie kropla stoi, zamiast bez
                // końca dryfować jak w nieważkości (pulpit nie zasypiał, ikony „skakały”); pionowo gz≈0 – bez zmian
                val glass = if (w.grabbed[i]) 0f else GLASS_MU * abs(w.gz) * h
                for (k in 0 until K) {
                    val j = b + k
                    var nvx = (mvx + (vx[j] - mvx) * keep) * drag
                    var nvy = (mvy + (vy[j] - mvy) * keep) * drag
                    if (glass > 0f) {
                        val gs = sqrt(nvx * nvx + nvy * nvy)
                        if (gs <= glass) { nvx = 0f; nvy = 0f } else { val f = 1f - glass / gs; nvx *= f; nvy *= f }
                    }
                    val s = sqrt(nvx * nvx + nvy * nvy)
                    if (s > maxV) { nvx *= maxV / s; nvy *= maxV / s }
                    vx[j] = nvx; vy[j] = nvy
                    qx[j] = px[j]; qy[j] = py[j]
                    px[j] += nvx * h; py[j] += nvy * h
                    touch[j] = false
                }
            }
            if (dropHit.size < n) { dropHit = BooleanArray(n); hitLeft = IntArray(n); preV = FloatArray(2 * n); bodyV = FloatArray(2 * n) }
            if (pairN != n) { pairN = n; pnx = FloatArray(n * n); pny = FloatArray(n * n); pairs = IntArray(n * n) }
            java.util.Arrays.fill(dropHit, false)
            for (p in 0 until pairCnt) { pnx[pairs[p]] = 0f; pny[pairs[p]] = 0f }
            pairCnt = 0
            // --- więzy
            repeat(ITERS) {
                // w trakcie: rozpychają się wszystkie punkty (dociśnięte słabiej) – ciśnienie przechodzi przez stos
                // na sąsiadów i podpiera widżet; inaczej dolne krople dźwigały cały ciężar i były miażdżone
                for (i in 0 until n) if (soft(i)) { keepArea(i, false); spacing(i); reach(i) }
                collide(h)
            }
            // na koniec: zderzenia, dopełnienie pola tylko wolnymi punktami (kropla przelewa się w wolne miejsce
            // zamiast maleć w ścisku) i jeszcze raz zderzenia – dopełnienie potrafiło wepchnąć punkty w widżet
            // albo w sąsiada i tak je rysowaliśmy (widżet „zakrywał” krople, krople nachodziły na siebie)
            for (i in 0 until n) if (soft(i)) reach(i)
            collide(h)
            for (i in 0 until n) if (soft(i)) keepArea(i, true)
            collide(h)
            // --- prędkości z przesunięć, tarcie przy styku
            // średnie prędkości kropli – odniesienie dla tarcia między kroplami
            for (i in 0 until n) {
                if (!soft(i)) continue
                val b = i * K
                var sx = 0f; var sy = 0f
                for (k in 0 until K) { sx += px[b + k] - qx[b + k]; sy += py[b + k] - qy[b + k] }
                dmx[i] = sx / (K * h); dmy[i] = sy / (K * h)
            }
            val frWall = 1f / (1f + FRICTION_RATE * h)
            val frDrop = 1f / (1f + DROP_FRICTION_RATE * h)
            val push = gRef * h * SPLASH_G
            for (i in 0 until n) {
                if (!soft(i)) continue
                val b = i * K
                var pmx = 0f; var pmy = 0f; var dropTouch = dropHit[i]; var any = dropTouch
                for (k in 0 until K) {
                    if (touch[b + k]) any = true
                    pmx += vx[b + k]; pmy += vy[b + k]
                    val o = cref[b + k]
                    if (touch[b + k] && o >= 0 && o < n && !w.isBox(o)) dropTouch = true
                }
                landed[i] = any
                pmx /= K; pmy /= K
                preV[2 * i] = pmx; preV[2 * i + 1] = pmy
                // pamięć styku: tuż po rozdzieleniu ściśnięta kropla jeszcze odzyskuje kształt i to też ją odpychało
                if (dropTouch) hitLeft[i] = HIT_MEMORY else if (hitLeft[i] > 0) { hitLeft[i]--; dropTouch = true }
                for (k in 0 until K) {
                    val j = b + k
                    // prędkość przed więzami (z sił) – więzy mogą ją wyhamować albo skręcić, ale nie przyspieszyć
                    // ponad nią więcej niż [MAX_DEPEN]: głębokie nachodzenie rozwiązane w jednym podkroku
                    // dawało ogromną prędkość i kropla „wystrzeliwała”
                    val pvx = vx[j]; val pvy = vy[j]
                    var nvx = (px[j] - qx[j]) / h
                    var nvy = (py[j] - qy[j]) / h
                    if (touch[j]) {
                        // tarcie względem tego, czego punkt dotyka (ściana stoi, widżet i sąsiad się ruszają) –
                        // tempo na sekundę, nie na podkrok
                        val o = cref[j]
                        val nx = cnx[j]; val ny = cny[j]
                        if (o >= 0 && o < n && !w.isBox(o)) {
                            // kropla–kropla: tylko tłumienie względnego ślizgu wzdłuż styku (w poprzek działają
                            // same zderzenia) – przejmowanie prędkości sąsiada także w poprzek krążyło po stosie
                            // i podtrzymywało drgania bez końca
                            val ux = nvx - dmx[o]; val uy = nvy - dmy[o]
                            val vn = ux * nx + uy * ny
                            val k = 1f - frDrop
                            nvx -= (ux - vn * nx) * k
                            nvy -= (uy - vn * ny) * k
                            // krople po zderzeniu nie odskakują od siebie (woda nie jest sprężysta): rozjeżdżają
                            // się najwyżej powoli – tylko odbiera energię, więc nie rozkręca drgań w stosie
                            if (vn > rebound) { nvx -= (vn - rebound) * nx; nvy -= (vn - rebound) * ny }
                        } else {
                            // ściana albo widżet: niesprężysty styk + tarcie, względem ruchu przeszkody
                            var rvx = 0f; var rvy = 0f
                            if (o >= 0 && o < n) { rvx = w.vx[o]; rvy = w.vy[o] }
                            val ux = nvx - rvx; val uy = nvy - rvy
                            val vn = ux * nx + uy * ny
                            val tvx = ux - vn * nx; val tvy = uy - vn * ny
                            nvx = rvx + tvx * frWall + max(vn, 0f) * nx
                            nvy = rvy + tvy * frWall + max(vn, 0f) * ny
                        }
                    }
                    // więzy mogą punkt zatrzymać, ale nie odbić go z powrotem szybciej niż [MAX_REBOUND]:
                    // szybka kropla wbita w sąsiada była wypychana i zawracała z prawie pełną prędkością („wyrzut”)
                    val ps = sqrt(pvx * pvx + pvy * pvy)
                    if (ps > 1f) {
                        val ux = pvx / ps; val uy = pvy / ps
                        val back = -(nvx * ux + nvy * uy)
                        if (back > rebound) { nvx += (back - rebound) * ux; nvy += (back - rebound) * uy }
                    }
                    val lim = ps + depen
                    val s2 = nvx * nvx + nvy * nvy
                    if (s2 > lim * lim) { val k = lim / sqrt(s2); nvx *= k; nvy *= k }
                    vx[j] = nvx; vy[j] = nvy
                }
                // zderzenie z inną kroplą odbiera kropli prędkość, ale prawie jej nie dodaje: rozpychanie nachodzących
                // na siebie kropli (podkrok po podkroku) robiło z 700 dp/s w dół 250 w bok i 250 w górę – kropla
                // spadająca na inną była odrzucana, obie rozjeżdżały się na boki. Przyrost najwyżej ~[SPLASH_G] g
                // (stos dalej podtrzymuje kroplę, rzucona dalej pcha sąsiada), skręt w bok najwyżej [SPLASH] prędkości
                if (dropTouch && !w.grabbed[i]) {
                    var qmx = 0f; var qmy = 0f
                    for (k in 0 until K) { qmx += vx[b + k]; qmy += vy[b + k] }
                    qmx /= K; qmy /= K
                    val ps = sqrt(pmx * pmx + pmy * pmy)
                    var tx: Float; var ty: Float
                    if (ps > 1f) {
                        val ux = pmx / ps; val uy = pmy / ps
                        val along = (qmx * ux + qmy * uy).coerceIn(-push, ps + push)
                        var ex = qmx - (qmx * ux + qmy * uy) * ux; var ey = qmy - (qmx * ux + qmy * uy) * uy
                        val el = sqrt(ex * ex + ey * ey); val emax = SPLASH * ps + push
                        if (el > emax) { ex *= emax / el; ey *= emax / el }
                        tx = along * ux + ex; ty = along * uy + ey
                    } else {
                        tx = qmx; ty = qmy
                        val ql = sqrt(tx * tx + ty * ty)
                        if (ql > push) { tx *= push / ql; ty *= push / ql }
                    }
                    // i nie podrzuca: pod górę (przeciw grawitacji w płaszczyźnie ekranu) najwyżej [MAX_REBOUND] –
                    // małe skręty w kolejnych podkrokach składały się w lot pod górę
                    val gl = sqrt(ax * ax + ay * ay)
                    if (gl > 0.2f * gRef) {
                        val up = -(tx * ax + ty * ay) / gl
                        // (kropli, która już leciała w górę – rzuconej, podrzuconej wstrząsem – nie hamujemy)
                        val was = -(pmx * ax + pmy * ay) / gl
                        val upMax = if (was > THROWN * density) was else rebound
                        if (up > upMax) { val e = (up - upMax) / gl; tx += e * ax; ty += e * ay }
                    }
                    val cx = tx - qmx; val cy = ty - qmy
                    if (cx != 0f || cy != 0f) for (k in 0 until K) { vx[b + k] += cx; vy[b + k] += cy }
                }
            }
            dropBodies()
            balanceEnergy(ax, ay)
            // lepkość obrysu: prędkość punktu dąży do średniej sąsiadów – wygasza drgania i zygzaki obrysu, ale
            // (w przeciwieństwie do wygładzania położeń) nie ciągnie kropli do kuli, więc nie psuje suwaka płynności.
            // Bez niej, przy słabym wygładzaniu, obrysy stale drżały i na prawie płasko leżącym telefonie
            // co chwilę obsuwały stertę (pulpit nie zasypiał ~20 s)
            val vs = (outlineVisc * h).coerceAtMost(0.25f)
            val fast2 = SLEEP_V * SLEEP_V * density * density
            for (i in 0 until n) {
                if (!soft(i)) continue
                val b = i * K
                for (k in 0 until K) {
                    val kp = if (k == 0) K - 1 else k - 1
                    val kn = if (k == K - 1) 0 else k + 1
                    gxs[k] = 0.5f * (vx[b + kp] + vx[b + kn]) - vx[b + k]
                    gys[k] = 0.5f * (vy[b + kp] + vy[b + kn]) - vy[b + k]
                }
                for (k in 0 until K) {
                    val j = b + k
                    vx[j] += vs * gxs[k]; vy[j] += vs * gys[k]
                    if (vx[j] * vx[j] + vy[j] * vy[j] > fast2) anyFast = true
                }
            }
        }
        boxVelocities(dt)
        for (i in 0 until n) if (soft(i)) {
            // zabezpieczenie: zapadnięta albo zepsuta kropla wraca jako świeża (zamiast utknąć niewidoczna)
            if (!healthy(i)) { initBody(i); resets++; continue }
            // zawinięta (obrys obiega środek dwa razy albo przecina sam siebie): pole ze znakiem wyglądało na
            // pełne, a widać było jedną pętlę – kroplę o połowie wielkości. Punkty po kolei wokół środka.
            if (tangled(i)) { untangle(i); untangles++ }
            writeBack(i)
        }
        var grab = false
        for (i in 0 until n) if (soft(i) && w.grabbed[i]) grab = true
        busy = anyFast || grab
    }

    private fun collide(h: Float) {
        java.util.Arrays.fill(pressed, false)
        bounds()
        dropsPairs()
        bounds()
        for (i in 0 until n) if (soft(i)) boxes(i, h)
        for (i in 0 until n) if (soft(i)) walls(i)
    }

    /**
     * Widżet odepchnięty przez wodę: woda tylko wyhamowuje ruch w swoją stronę (najwyżej do zera), nie odbija.
     * Dawniej każda poprawka dodawała prędkość przesunięcie/podkrok – 3× za dużo – i widżet podskakiwał na
     * kroplach bez końca (symulacja nigdy nie zasypiała).
     */
    private fun boxVelocities(dt: Float) {
        for (o in 0 until min(n, w.n)) {
            val dx = boxDx[o]; val dy = boxDy[o]; val da = boxDa[o]
            boxDx[o] = 0f; boxDy[o] = 0f; boxDa[o] = 0f
            if (!w.isBox(o)) continue
            val d = sqrt(dx * dx + dy * dy)
            if (d > 1e-4f) {
                val nx = dx / d; val ny = dy / d
                val vn = w.vx[o] * nx + w.vy[o] * ny
                if (vn < 0f) {
                    val add = min(-vn, d / dt)
                    w.vx[o] += nx * add; w.vy[o] += ny * add
                }
            }
            if (da != 0f && w.av[o] * da < 0f) {
                val add = min(abs(w.av[o]), abs(da) / dt)
                w.av[o] += if (da > 0f) add else -add
            }
            // woda nie wypycha widżetu za krawędź ekranu
            if (d > 1e-4f || da != 0f) w.clampBody(o)
        }
    }

    /** pole stałe (twardo): przesunięcie punktów wzdłuż gradientu pola */
    private fun keepArea(i: Int, onlyFree: Boolean) {
        val b = i * K
        val a = area(b)
        if (a <= 0f) return          // odwrócona – nie pompować (zdrowie kropli ją odbuduje)
        val c = a - area0[i]
        if (abs(c) < 1e-3f) return
        // gradient pola; dociśnięte punkty nie ruszają się (pole odzyskują wolne – kropla przelewa się w wolne
        // miejsce zamiast wpychać się w sąsiada, który zaraz ją odepchnie, przez co w ścisku malała)
        var free = 0
        for (k in 0 until K) if (!pressed[b + k]) free++
        // tylko wolne (dopełnienie na koniec kroku) albo wszystkie, dociśnięte z mniejszą wagą
        val pw = if (onlyFree && free >= 3) 0f else PRESSED_W
        var g2 = 0f
        for (k in 0 until K) {
            val kp = if (k == 0) K - 1 else k - 1
            val kn = if (k == K - 1) 0 else k + 1
            val wk = if (pressed[b + k]) pw else 1f
            gxs[k] = 0.5f * (py[b + kn] - py[b + kp]) * wk
            gys[k] = 0.5f * (px[b + kp] - px[b + kn]) * wk
            g2 += gxs[k] * gxs[k] + gys[k] * gys[k]
        }
        if (g2 < 1e-6f) return
        val l = -c / g2
        // jedna poprawka przesuwa punkt najwyżej o 1% promienia (przejść jest kilkanaście na klatkę): duże
        // poprawki szarpały całą kroplą, gdy pole miało odzyskać tylko kilka wolnych punktów
        var mg = 0f
        for (k in 0 until K) mg = max(mg, abs(l) * sqrt(gxs[k] * gxs[k] + gys[k] * gys[k]))
        // mocno zgniecioną (np. ikony ułożone jedna na drugiej) trzeba odbudować szybciej, zanim się zapadnie
        val cap = (0.01f + 0.2f * max(abs(c) / area0[i] - 0.1f, 0f)) * w.r[i]
        val f = if (mg > cap) l * cap / mg else l
        for (k in 0 until K) { px[b + k] += f * gxs[k]; py[b + k] += f * gys[k] }
    }

    /** kropla nie rozciąga się dalej niż [MAX_REACH] promieni od środka (punkty „zostawione” za przeszkodą wracają) */
    private fun reach(i: Int) {
        val b = i * K
        var cx = 0f; var cy = 0f
        for (k in 0 until K) { cx += px[b + k]; cy += py[b + k] }
        cx /= K; cy /= K
        ccx[i] = cx; ccy[i] = cy
        val lim = w.r[i] * (reachMax + (min(AIR_REACH, reachMax) - reachMax) * air[i])
        for (k in 0 until K) {
            val dx = px[b + k] - cx; val dy = py[b + k] - cy
            val d2 = dx * dx + dy * dy
            if (d2 > lim * lim) {
                val s = lim / sqrt(d2)
                px[b + k] = cx + dx * s; py[b + k] = cy + dy * s
            }
        }
    }

    private val gxs = FloatArray(K)
    private val gys = FloatArray(K)

    /** punkty równo rozłożone na obwodzie + lekkie wygładzenie (bez zygzaków) */
    private fun spacing(i: Int) {
        val b = i * K
        var per = 0f
        for (k in 0 until K) {
            val k1 = if (k == K - 1) 0 else k + 1
            val ex = px[b + k1] - px[b + k]; val ey = py[b + k1] - py[b + k]
            per += sqrt(ex * ex + ey * ey)
        }
        val L = per / K
        for (k in 0 until K) {
            val k1 = if (k == K - 1) 0 else k + 1
            val ex = px[b + k1] - px[b + k]; val ey = py[b + k1] - py[b + k]
            val l = sqrt(ex * ex + ey * ey)
            if (l < 1e-4f) continue
            val c = (l - L) / l * 0.5f * SPACING
            px[b + k] += ex * c; py[b + k] += ey * c
            px[b + k1] -= ex * c; py[b + k1] -= ey * c
        }
        // wygładzenie: wzdłuż obrysu (równe odstępy) + bardzo słabo w poprzek (tylko przeciw zygzakom –
        // mocniej działałoby jak dodatkowe napięcie powierzchniowe i suwak płynności nic by nie zmieniał)
        for (k in 0 until K) {
            val kp = if (k == 0) K - 1 else k - 1
            val kn = if (k == K - 1) 0 else k + 1
            val lx = 0.5f * (px[b + kp] + px[b + kn]) - px[b + k]
            val ly = 0.5f * (py[b + kp] + py[b + kn]) - py[b + k]
            var ttx = px[b + kn] - px[b + kp]; var tty = py[b + kn] - py[b + kp]
            val tl = sqrt(ttx * ttx + tty * tty)
            if (tl > 1e-4f) { ttx /= tl; tty /= tl }
            val along = lx * ttx + ly * tty
            val nx = lx - along * ttx; val ny = ly - along * tty
            gxs[k] = along * ttx * SMOOTH_T + nx * smoothN
            gys[k] = along * tty * SMOOTH_T + ny * smoothN
        }
        for (k in 0 until K) { px[b + k] += gxs[k]; py[b + k] += gys[k] }
        stiffen(b, bend[i] / 64f)
    }

    /**
     * Sztywność obrysu na zginanie – tylko tam, gdzie obrys się załamuje ([KINK]). Łagodne łuki zostają wiotkie,
     * więc kropla płynie jak rzadki szlam; sztywność na całym obrysie robiła z niej galaretkę. Ściśnięty, wiotki obrys zaplątywał się setki razy
     * na sekundę, a każde rozplątanie i dopełnienie pola szarpało kroplą – to były „strzelające” ikony.
     */
    private fun stiffen(b: Int, c: Float) {
        java.util.Arrays.fill(gxs, 0f); java.util.Arrays.fill(gys, 0f)
        for (k in 0 until K) {
            // krawędź k→n1 i jej sąsiadki: u (przed), v (sama), z (za)
            val a = W1[k]; val n1 = N1[k]; val n2 = N2[k]
            val ux = px[b + k] - px[b + a]; val uy = py[b + k] - py[b + a]
            val ex = px[b + n1] - px[b + k]; val ey = py[b + n1] - py[b + k]
            val zx = px[b + n2] - px[b + n1]; val zy = py[b + n2] - py[b + n1]
            val l2 = ex * ex + ey * ey + 1e-6f
            // ostrość załamania: 0 = prosto, 1 = kąt prosty, 2 = obrys zawraca
            val s1 = 1f - (ux * ex + uy * ey) / sqrt((ux * ux + uy * uy + 1e-6f) * l2)
            val s2 = 1f - (zx * ex + zy * ey) / sqrt((zx * zx + zy * zy + 1e-6f) * l2)
            val sharp = ((max(s1, s2) - KINK) / 0.6f).coerceIn(0f, 1f)
            val f = c * (BEND_SMOOTH + (1f - BEND_SMOOTH) * sharp)
            // siły czterech punktów sumują się do zera – sztywność nie popycha kropli
            val dx = f * (zx - 2f * ex + ux); val dy = f * (zy - 2f * ey + uy)
            gxs[n2] -= dx; gys[n2] -= dy; gxs[n1] += 3f * dx; gys[n1] += 3f * dy
            gxs[k] -= 3f * dx; gys[k] -= 3f * dy; gxs[a] += dx; gys[a] += dy
        }
        for (k in 0 until K) { px[b + k] += gxs[k]; py[b + k] += gys[k] }
    }

    private fun bounds() {
        for (i in 0 until n) {
            if (!soft(i)) continue
            val b = i * K
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (k in 0 until K) {
                val x = px[b + k]; val y = py[b + k]
                if (x < x0) x0 = x; if (x > x1) x1 = x
                if (y < y0) y0 = y; if (y > y1) y1 = y
            }
            bx0[i] = x0; by0[i] = y0; bx1[i] = x1; by1[i] = y1
        }
    }

    private fun contact(j: Int, nx: Float, ny: Float, vIn: Float, ref: Int = -1) {
        touch[j] = true; cnx[j] = nx; cny[j] = ny; cref[j] = ref
        pressed[j] = true
        if (vIn > w.impactMin && vIn > w.impactMax) w.impactMax = vIn
    }

    private fun walls(i: Int) {
        val b = i * K
        val l = w.left; val t = w.top; val r = w.right; val bo = w.bottom
        // siła uderzenia z prędkości punktu przed więzami (nie z przesunięcia – to zawiera poprawki pola i zderzeń,
        // przez co stos leżący przy ścianie „uderzał” co klatkę i telefon brzęczał bez przerwy)
        for (k in 0 until K) {
            val j = b + k
            if (px[j] < l) { contact(j, 1f, 0f, -vx[j]); px[j] = l }
            else if (px[j] > r) { contact(j, -1f, 0f, vx[j]); px[j] = r }
            if (py[j] < t) { contact(j, 0f, 1f, -vy[j]); py[j] = t }
            else if (py[j] > bo) { contact(j, 0f, -1f, vy[j]); py[j] = bo }
        }
    }

    private var lastH = 1f / 360f

    /** punkt kropli w (obróconym) prostokącie widżetu: wypchnij przez najbliższy bok; widżet dostaje odrzut */
    private fun boxes(i: Int, h: Float) {
        lastH = h
        val b = i * K
        // widżet czuje opór całej kropli (ciśnienie), nie pojedynczego punktu – woda go podpiera
        val wp = w.invM[i] * BOX_PUSH
        for (o in 0 until w.n) {
            if (!w.isBox(o) || w.ghost[o]) continue
            val ox = w.x[o]; val oy = w.y[o]
            val hw = w.hw[o]; val hh = w.hh[o]
            val ext = hw + hh
            if (bx1[i] < ox - ext || bx0[i] > ox + ext || by1[i] < oy - ext || by0[i] > oy + ext) continue
            val c = cos(w.ang[o]); val s = sin(w.ang[o])
            val held = w.grabbed[o]
            // trzymany palcem: idzie za palcem (woda go nie przesuwa – inaczej palec dociągał go z powrotem
            // i skakał); za ekran już nie wyjedzie, więc nie wgniata kropli w podłogę
            val wb = if (held) 0f else w.invM[o]
            val wi = if (held || !w.rotation) 0f else w.invI[o]
            for (k in 0 until K) {
                val j = b + k
                val dx = px[j] - ox; val dy = py[j] - oy
                val lx = dx * c + dy * s
                val ly = -dx * s + dy * c
                if (abs(lx) >= hw || abs(ly) >= hh) continue
                // wyjście przez bok, po którego stronie leży reszta kropli (środek) – inaczej szybki widżet
                // przepychał punkty na drugą stronę i kropla owijała się wokół niego, przekręcona
                val cdx = ccx[i] - ox; val cdy = ccy[i] - oy
                val clx = cdx * c + cdy * s
                val cly = -cdx * s + cdy * c
                var lnx = 0f; var lny = 0f; var pen = Float.MAX_VALUE
                for (side in 0 until 4) {
                    val sx = if (side == 0) 1f else if (side == 1) -1f else 0f
                    val sy = if (side == 2) 1f else if (side == 3) -1f else 0f
                    var d = if (sx != 0f) hw - sx * lx else hh - sy * ly
                    // środek kropli wyraźnie po przeciwnej stronie tego boku → ten bok tylko w ostateczności
                    val cs = if (sx != 0f) sx * clx - hw else sy * cly - hh
                    if (cs < -0.5f * w.r[i]) d += 4f * (hw + hh)
                    if (d < pen) { pen = d; lnx = sx; lny = sy }
                }
                val nx = lnx * c - lny * s
                val ny = lnx * s + lny * c
                val rn = dx * ny - dy * nx
                val wB = wb + wi * rn * rn
                // punkt oparty o ścianę nie ma dokąd ustąpić – całą poprawkę bierze widżet (woda nieściśliwa)
                val wpj = if (touch[j] && cref[j] == -1 && wB > 0f) 0f else wp
                val sc = pen / (wpj + wB)
                val vIn = -(vx[j] * nx + vy[j] * ny)
                px[j] += nx * wpj * sc; py[j] += ny * wpj * sc
                contact(j, nx, ny, vIn, o)
                if (wB > 0f) {
                    val mx = -nx * wb * sc; val my = -ny * wb * sc
                    val da = -wi * rn * sc
                    w.x[o] += mx; w.y[o] += my; w.ang[o] += da
                    boxDx[o] += mx; boxDy[o] += my; boxDa[o] += da
                }
            }
            cornersInto(i, o, wp, wb, wi)
        }
    }

    /**
     * Róg (przechylonego) widżetu w środku kropli: między punktami kropli – test punktów go nie widzi i róg
     * wchodził głęboko w kroplę, zakrywając ją. Najbliższa krawędź kropli wgina się do rogu, widżet dostaje odrzut.
     */
    private fun cornersInto(i: Int, o: Int, wp: Float, wb: Float, wi: Float) {
        val b = i * K
        val c = cos(w.ang[o]); val s = sin(w.ang[o])
        val hw = w.hw[o]; val hh = w.hh[o]
        for (q in 0 until 4) {
            val lx = if (q == 0 || q == 3) hw else -hw
            val ly = if (q < 2) hh else -hh
            val rx = lx * c - ly * s; val ry = lx * s + ly * c
            val x = w.x[o] + rx; val y = w.y[o] + ry
            if (x < bx0[i] || x > bx1[i] || y < by0[i] || y > by1[i]) continue
            var inside = false
            var e0 = K - 1
            for (e in 0 until K) {
                val ax = px[b + e0]; val ay = py[b + e0]
                val cx = px[b + e]; val cy = py[b + e]
                if ((ay > y) != (cy > y) && x < (cx - ax) * (y - ay) / (cy - ay) + ax) inside = !inside
                e0 = e
            }
            if (!inside) continue
            var best = Float.MAX_VALUE; var bt = 0f; var be = 0; var qx0 = 0f; var qy0 = 0f
            e0 = K - 1
            for (e in 0 until K) {
                val ax = px[b + e0]; val ay = py[b + e0]
                val ex = px[b + e] - ax; val ey = py[b + e] - ay
                val l2 = ex * ex + ey * ey
                val tt = if (l2 < 1e-6f) 0f else (((x - ax) * ex + (y - ay) * ey) / l2).coerceIn(0f, 1f)
                val cx = ax + ex * tt; val cy = ay + ey * tt
                val d2 = (cx - x) * (cx - x) + (cy - y) * (cy - y)
                if (d2 < best) { best = d2; bt = tt; be = e0; qx0 = cx; qy0 = cy }
                e0 = e
            }
            val pen = sqrt(best)
            if (pen < 1e-3f) continue
            // krawędź kropli jedzie do rogu (n), widżet w przeciwną stronę
            val nx = (x - qx0) / pen; val ny = (y - qy0) / pen
            val e1 = if (be == K - 1) 0 else be + 1
            val u0 = 1f - bt; val u1 = bt
            val rn = rx * ny - ry * nx
            val wB = wb + wi * rn * rn
            val wall = (touch[b + be] && cref[b + be] == -1) || (touch[b + e1] && cref[b + e1] == -1)
            val wpe = if (wall && wB > 0f) 0f else wp
            val sc = pen / (wpe * (u0 * u0 + u1 * u1) + wB)
            px[b + be] += nx * wpe * u0 * sc; py[b + be] += ny * wpe * u0 * sc
            px[b + e1] += nx * wpe * u1 * sc; py[b + e1] += ny * wpe * u1 * sc
            pressed[b + be] = true; pressed[b + e1] = true
            touch[b + be] = true; cnx[b + be] = nx; cny[b + be] = ny; cref[b + be] = o
            touch[b + e1] = true; cnx[b + e1] = nx; cny[b + e1] = ny; cref[b + e1] = o
            if (wB > 0f) {
                val mx = -nx * wb * sc; val my = -ny * wb * sc
                val da = -wi * rn * sc
                w.x[o] += mx; w.y[o] += my; w.ang[o] += da
                boxDx[o] += mx; boxDy[o] += my; boxDa[o] += da
            }
        }
    }

    /** krople między sobą: punkt jednej w obrysie drugiej → na najbliższą krawędź, krawędź oddaje */
    private fun dropsPairs() {
        for (i in 0 until n) {
            if (!soft(i)) continue
            for (j in i + 1 until n) {
                if (!soft(j)) continue
                if (bx1[i] < bx0[j] - skin || bx0[i] > bx1[j] + skin || by1[i] < by0[j] - skin || by0[i] > by1[j] + skin) continue
                separateCores(i, j)
                pointsInto(i, j)
                pointsInto(j, i)
            }
        }
    }

    /** splątane krople (środki bardzo blisko – np. po zbudowaniu świata): rozepchnij całe krople od środków */
    private fun separateCores(i: Int, j: Int) {
        val bi = i * K; val bj = j * K
        var cix = 0f; var ciy = 0f; var cjx = 0f; var cjy = 0f
        for (k in 0 until K) { cix += px[bi + k]; ciy += py[bi + k]; cjx += px[bj + k]; cjy += py[bj + k] }
        cix /= K; ciy /= K; cjx /= K; cjy /= K
        var dx = cjx - cix; var dy = cjy - ciy
        val d = sqrt(dx * dx + dy * dy)
        if (d < 1e-3f) { dx = 0f; dy = 1f } else { dx /= d; dy /= d }
        // próg z rzeczywistego kształtu: zasięg obu kropli wzdłuż linii środków (płaska kałuża na płaskiej kałuży
        // ma mały zasięg w pionie – leżą blisko i to normalne; dwie okrągłe krople tak blisko są splątane)
        var ei = 0f; var ej = 0f
        for (k in 0 until K) {
            val a = (px[bi + k] - cix) * dx + (py[bi + k] - ciy) * dy
            if (a > ei) ei = a
            val bb = -((px[bj + k] - cjx) * dx + (py[bj + k] - cjy) * dy)
            if (bb > ej) ej = bb
        }
        val minD = CORE_SEP * (ei + ej)
        if (d >= minD) return
        dropHit[i] = true; dropHit[j] = true
        val wi = w.invM[i]; val wj = w.invM[j]
        val s = (minD - d) / (wi + wj).coerceAtLeast(1e-4f) * 0.5f
        addPush(i, j, -dx * s * wi, -dy * s * wi); addPush(j, i, dx * s * wj, dy * s * wj)
        for (k in 0 until K) {
            px[bi + k] -= dx * s * wi; py[bi + k] -= dy * s * wi
            px[bj + k] += dx * s * wj; py[bj + k] += dy * s * wj
        }
    }

    private val skin = 0.8f * density
    /** kropla w tym podkroku rozpychana od innej kropli (także całą – [separateCores], który nie ustawia [touch]) */
    private var dropHit = BooleanArray(0)
    private var hitLeft = IntArray(0)
    /** średnia prędkość kropli przed więzami / po nich (do zderzeń całych kropel) */
    private var preV = FloatArray(0); private var bodyV = FloatArray(0)
    /** pary stykających się kropli (a < o): suma przesunięć „a” od „o” w tym podkroku = kierunek styku */
    private var pnx = FloatArray(0); private var pny = FloatArray(0)
    private var pairs = IntArray(0); private var pairCnt = 0; private var pairN = 0

    /** zapisz styk kropli: [a] została przesunięta o (mx, my) (średnio) przez [o] */
    private fun addPush(a: Int, o: Int, mx: Float, my: Float) {
        val key = if (a < o) a * pairN + o else o * pairN + a
        val sg = if (a < o) 1f else -1f
        if (pnx[key] == 0f && pny[key] == 0f && pairCnt < pairs.size) pairs[pairCnt++] = key
        pnx[key] += sg * mx; pny[key] += sg * my
        if (pnx[key] == 0f && pny[key] == 0f) pnx[key] = 1e-9f
    }

    /**
     * Zderzenia całych kropel: styk dwóch kropel może zatrzymać ich dosuwanie, ale nie może dodać odsuwania – wzdłuż
     * kierunku styku oddalają się najwyżej tak szybko, jak przed więzami. Wypychanie nachodzących obrysów zmienia
     * dalej kształt i położenie, ale nie rozpędza kropel od siebie (spadająca kropla nie odbija się od leżącej,
     * stos nie „gotuje się”). Kilka przejść – stos kropel.
     */
    private fun dropBodies() {
        if (pairCnt == 0) return
        for (i in 0 until n) {
            if (!soft(i)) continue
            val b = i * K
            var sx = 0f; var sy = 0f
            for (k in 0 until K) { sx += vx[b + k]; sy += vy[b + k] }
            bodyV[2 * i] = sx / K; bodyV[2 * i + 1] = sy / K
        }
        repeat(4) {
            for (p in 0 until pairCnt) {
                val key = pairs[p]
                val a = key / pairN; val o = key % pairN
                var nx = pnx[key]; var ny = pny[key]
                val l = sqrt(nx * nx + ny * ny)
                if (l < 1e-6f) continue
                nx /= l; ny /= l
                val wa = if (w.grabbed[a]) 0f else w.invM[a]
                val wo = if (w.grabbed[o]) 0f else w.invM[o]
                val ws = wa + wo
                if (ws <= 0f) continue
                val vn = (bodyV[2 * a] - bodyV[2 * o]) * nx + (bodyV[2 * a + 1] - bodyV[2 * o + 1]) * ny
                val vn0 = (preV[2 * a] - preV[2 * o]) * nx + (preV[2 * a + 1] - preV[2 * o + 1]) * ny
                val ex = vn - max(vn0, 0f)
                if (ex <= 0f) continue
                bodyV[2 * a] -= ex * nx * wa / ws; bodyV[2 * a + 1] -= ex * ny * wa / ws
                bodyV[2 * o] += ex * nx * wo / ws; bodyV[2 * o + 1] += ex * ny * wo / ws
            }
        }
        for (i in 0 until n) {
            if (!soft(i)) continue
            val b = i * K
            var sx = 0f; var sy = 0f
            for (k in 0 until K) { sx += vx[b + k]; sy += vy[b + k] }
            val cx = bodyV[2 * i] - sx / K; val cy = bodyV[2 * i + 1] - sy / K
            if (cx != 0f || cy != 0f) for (k in 0 until K) { vx[b + k] += cx; vy[b + k] += cy }
        }
    }

    /** energia kropli (na jednostkę masy punktu): ruch + napięcie powierzchniowe */
    private fun energy(b: Int, tension: Float): Float {
        var e = 0f; var per = 0f
        for (k in 0 until K) {
            val j = b + k; val j1 = b + N1[k]
            e += vx[j] * vx[j] + vy[j] * vy[j]
            val ex = px[j1] - px[j]; val ey = py[j1] - py[j]
            per += sqrt(ex * ex + ey * ey)
        }
        return 0.5f * e + tension * per
    }

    private fun root(i: Int): Int { var r = i; while (group[r] != r) r = group[r]; return r }

    /**
     * Zasada zachowania energii: grupa stykających się kropli nie może mieć po podkroku więcej energii, niż miała
     * plus praca grawitacji. Więzy (pole, odstępy, zderzenia) to poprawki położeń liczone po kolei i w ścisku
     * oddawały ruch, którego nikt nie włożył – leżący stos sam się „gotował” i wyrzucał ikony. Nadmiar jest
     * odbierany z prędkości całej grupy. Trzymane palcem (kropla albo widżet) wnoszą energię naprawdę – bez zmian.
     */
    private fun balanceEnergy(ax: Float, ay: Float) {
        for (i in 0 until n) { group[i] = i; gain[i] = 0f; kin[i] = 0f; driven[i] = false }
        for (p in 0 until pairCnt) { val a = root(pairs[p] / pairN); val o = root(pairs[p] % pairN); if (a != o) group[a] = o }
        for (i in 0 until n) {
            if (!soft(i)) continue
            val b = i * K
            var work = 0f; var v2 = 0f; var held = w.grabbed[i]
            for (k in 0 until K) {
                val j = b + k
                work += ax * (px[j] - qx[j]) + ay * (py[j] - qy[j])
                v2 += vx[j] * vx[j] + vy[j] * vy[j]
                val o = cref[j]
                if (touch[j] && o >= 0 && o < n && w.isBox(o) && w.grabbed[o]) held = true
            }
            val g = root(i); val m = 1f / w.invM[i].coerceAtLeast(1e-6f)
            gain[g] += (energy(b, ten[i]) - e0[i] - work) * m
            kin[g] += 0.5f * v2 * m
            if (held) driven[g] = true
        }
        for (i in 0 until n) {
            if (!soft(i)) continue
            val g = root(i)
            if (driven[g] || gain[g] <= 0f || kin[g] <= 0f) continue
            val s = sqrt(max(0f, 1f - gain[g] / kin[g]))
            val b = i * K
            for (k in 0 until K) { vx[b + k] *= s; vy[b + k] *= s }
        }
    }

    private fun pointsInto(a: Int, o: Int) {
        val ba = a * K; val bo = o * K
        val wa = w.invM[a] * K
        val wo = w.invM[o] * K
        val x0 = bx0[o]; val y0 = by0[o]; val x1 = bx1[o]; val y1 = by1[o]
        for (k in 0 until K) {
            val j = ba + k
            val x = px[j]; val y = py[j]
            if (x < x0 - skin || x > x1 + skin || y < y0 - skin || y > y1 + skin) continue
            // w wielokącie? (promień w prawo)
            var inside = false
            var e0 = K - 1
            for (e in 0 until K) {
                val ax = px[bo + e0]; val ay = py[bo + e0]
                val cx = px[bo + e]; val cy = py[bo + e]
                if ((ay > y) != (cy > y) && x < (cx - ax) * (y - ay) / (cy - ay) + ax) inside = !inside
                e0 = e
            }
            // najbliższa krawędź
            var best = Float.MAX_VALUE
            var bt = 0f; var be = 0
            var qx0 = 0f; var qy0 = 0f
            e0 = K - 1
            for (e in 0 until K) {
                val ax = px[bo + e0]; val ay = py[bo + e0]
                val bx = px[bo + e]; val by = py[bo + e]
                // punkt na zewnątrz: liczą się tylko krawędzie bliższe niż margines (większość odpada tanio)
                if (!inside && ((ax < x - skin && bx < x - skin) || (ax > x + skin && bx > x + skin) ||
                        (ay < y - skin && by < y - skin) || (ay > y + skin && by > y + skin))) { e0 = e; continue }
                val ex = bx - ax; val ey = by - ay
                val l2 = ex * ex + ey * ey
                val t = if (l2 < 1e-6f) 0f else (((x - ax) * ex + (y - ay) * ey) / l2).coerceIn(0f, 1f)
                val cx = ax + ex * t; val cy = ay + ey * t
                var d2 = (cx - x) * (cx - x) + (cy - y) * (cy - y)
                // krawędź po stronie własnej kropli – inaczej głęboki punkt przechodził na wylot i krople się splatały
                if (inside && (cx - x) * (ccx[a] - x) + (cy - y) * (ccy[a] - y) < -0.5f * w.r[a] * sqrt(d2)) d2 += 16f * w.r[o] * w.r[o]
                if (d2 < best) { best = d2; bt = t; be = e0; qx0 = cx; qy0 = cy }
                e0 = e
            }
            if (best == Float.MAX_VALUE) continue
            var dx = qx0 - x; var dy = qy0 - y
            val dl = sqrt(dx * dx + dy * dy)
            if (!inside && dl >= skin) continue
            // dokładnie na margines [skin] od krawędzi (krawędzie między punktami nie wchodzą w sąsiada). Dawniej
            // margines dostawał tylko punkt, który już wszedł w sąsiada: przeskakiwał o 0.8 dp na zewnątrz, opadał
            // i tak w kółko – każdy styk drżał z prędkością ~300 dp/s
            if (dl > 1e-4f) { val k2 = if (inside) (dl + skin) / dl else (dl - skin) / dl; dx *= k2; dy *= k2 }
            val e1 = if (be == K - 1) 0 else be + 1
            val u0 = 1f - bt; val u1 = bt
            val s = 1f / (wa + wo * (u0 * u0 + u1 * u1))
            px[j] += dx * wa * s; py[j] += dy * wa * s
            addPush(a, o, dx * wa * s / K, dy * wa * s / K); addPush(o, a, -dx * wo * s / K, -dy * wo * s / K)
            px[bo + be] -= dx * wo * u0 * s; py[bo + be] -= dy * wo * u0 * s
            px[bo + e1] -= dx * wo * u1 * s; py[bo + e1] -= dy * wo * u1 * s
            pressed[j] = true; pressed[bo + be] = true; pressed[bo + e1] = true
            // styk kropla–kropla (tarcie względne – dawniej żadnego: stos pełzł bez końca)
            if (dl > 1e-4f) {
                val nx = dx; val ny = dy
                val nl = sqrt(nx * nx + ny * ny).coerceAtLeast(1e-6f)
                touch[j] = true; cnx[j] = nx / nl; cny[j] = ny / nl; cref[j] = o
                touch[bo + be] = true; cnx[bo + be] = -nx / nl; cny[bo + be] = -ny / nl; cref[bo + be] = a
                touch[bo + e1] = true; cnx[bo + e1] = -nx / nl; cny[bo + e1] = -ny / nl; cref[bo + e1] = a
            }
        }
    }

    /** obrót numeracji punktów względem ekranu (ikona na kropli stoi prosto, choć punkty krążą po obwodzie) */
    private var phase = FloatArray(0)

    /**
     * Gładki obrys do rysowania: [Slime.KH] punktów krzywej (B-sklejana) prowadzonej po obrysie, względem środka,
     * w promieniach ikony: out[off + 2k], out[off + 2k + 1]. Punkt k odpowiada kierunkowi k na okrągłej ikonie.
     * Idzie po obwodzie, a nie promieniami ze środka – wygięta kropla nie dostaje kolców ani załamań.
     */
    fun contour(i: Int, out: FloatArray, off: Int) {
        val cnt = Slime.KH
        if (i >= n || i >= w.n || !soft(i)) {
            for (k in 0 until cnt) { out[off + 2 * k] = Slime.COSH[k]; out[off + 2 * k + 1] = Slime.SINH[k] }
            return
        }
        val b = i * K
        val cx = w.x[i]; val cy = w.y[i]
        val r = w.r[i].coerceAtLeast(1f)
        // średnie przesunięcie kątowe punktów względem równego koła
        var sc = 0f; var ss = 0f
        for (k in 0 until K) {
            val dx = px[b + k] - cx; val dy = py[b + k] - cy
            sc += dx * COS[k] + dy * SIN[k]
            ss += dy * COS[k] - dx * SIN[k]
        }
        val target = kotlin.math.atan2(ss, sc)
        val twoPi = 2f * PI.toFloat()
        if (phase[i].isNaN()) phase[i] = target else {
            var d = target - phase[i]
            d -= twoPi * kotlin.math.floor(d / twoPi + 0.5f)
            // mały dryf wygładzony; po przenumerowaniu punktów (rozplątanie) od razu
            phase[i] += if (abs(d) > 0.5f) d else d * 0.3f
        }
        val shift = phase[i] / twoPi * K
        for (q in 0 until cnt) {
            var u = q.toFloat() * K / cnt - shift
            u -= kotlin.math.floor(u / K) * K
            val k1 = u.toInt() % K
            val f = u - kotlin.math.floor(u)
            val j0 = b + W1[k1]; val j1 = b + k1; val j2 = b + N1[k1]; val j3 = b + N2[k1]
            val g = 1f - f
            val a0 = g * g * g / 6f; val a1 = (3f * f * f * f - 6f * f * f + 4f) / 6f; val a3 = f * f * f / 6f
            val a2 = 1f - a0 - a1 - a3
            out[off + 2 * q] = (a0 * px[j0] + a1 * px[j1] + a2 * px[j2] + a3 * px[j3] - cx) / r
            out[off + 2 * q + 1] = (a0 * py[j0] + a1 * py[j1] + a2 * py[j2] + a3 * py[j3] - cy) / r
        }
    }

    /**
     * Obrys dla rysowania: promień w [Slime.KH] stałych kierunkach od środka (gęsto – płaski placek nie traci
     * końców), w promieniach ikony.
     * Promień = najdalsze przecięcie z obrysem w tym kierunku.
     */
    fun radial(i: Int, out: FloatArray, off: Int): Float {
        val cnt = Slime.KH
        if (i >= n || i >= w.n || !soft(i)) { for (k in 0 until cnt) out[off + k] = 1f; return 1f }
        val b = i * K
        val cx = w.x[i]; val cy = w.y[i]
        val r = w.r[i].coerceAtLeast(1f)
        var mx = 0f
        for (k in 0 until cnt) {
            val dx = Slime.COSH[k]; val dy = Slime.SINH[k]
            var tBest = -1f
            var e0 = K - 1
            for (e in 0 until K) {
                val ax = px[b + e0] - cx; val ay = py[b + e0] - cy
                val ex = px[b + e] - px[b + e0]; val ey = py[b + e] - py[b + e0]
                val den = dx * ey - dy * ex
                if (abs(den) > 1e-6f) {
                    val t = (ax * ey - ay * ex) / den
                    val u = (ax * dy - ay * dx) / den
                    if (t > 0f && u >= 0f && u <= 1f && t > tBest) tBest = t
                }
                e0 = e
            }
            val m = if (tBest > 0f) tBest / r else 1f
            out[off + k] = m
            if (m > mx) mx = m
        }
        return mx
    }

    companion object {
        const val K = Slime.K
        /** napięcie kropli w locie i w palcach (× g): zbiera się w okrągłą kroplę zamiast lecieć jak rozciągnięta kość */
        private const val AIR_TENSION = 2.2f
        /** najdalszy zasięg kropli w locie (promienie ikony) */
        private const val AIR_REACH = 1.7f
        /** więcej krótszych podkroków zamiast wielu przejść więzów: spokojniejszy stos przy podobnym koszcie */
        private const val SUB = 4
        private const val ITERS = 3
        /** grawitacja (dp/s²), do której wystarcza [SUB] podkroków; wyżej liczba rośnie (najwyżej dwa razy) */
        private const val SUB_G = 4300f
        /** ile więzy (wypychanie, pole) mogą dodać do prędkości punktu (dp/s) */
        private const val MAX_DEPEN = 300f
        /** najszybsze odbicie po zderzeniu (dp/s) – woda nie odskakuje */
        private const val MAX_REBOUND = 60f
        /** kropla szybsza niż to w górę (dp/s) została rzucona – wolniejszy ruch w górę to drganie stosu */
        private const val THROWN = 700f
        /** krople, których środki są bliżej niż ta część sumy ich zasięgów, są rozpychane całe */
        private const val CORE_SEP = 0.35f
        /** waga dociśniętych punktów przy odzyskiwaniu pola w trakcie kroku */
        private const val PRESSED_W = 0.6f
        /** odwrotność masy punktu kropli wobec widżetu (× invM kropli); mniej = woda mocniej pcha widżet */
        private const val BOX_PUSH = 3f
        private const val SPACING = 0.3f
        /** najdalej od środka, dokąd sięga kropla (promienie ikony) */
        private const val MAX_REACH = 2.8f
        private const val SMOOTH_T = 0.05f
        /**
         * 0.004 (15× na klatkę) działało jak drugie, stałe napięcie powierzchniowe: powyżej ~30% suwak płynności
         * nic już nie zmieniał (pomiar: szerokość kropli 1.87→1.95 średnicy dla 30→100%). Przy 0.001: 2.03→2.78,
         * a przy 0% bez zmian; zygzaków dalej brak.
         */
        private const val SMOOTH_N = 0.001f
        /** tarcie o szybę: kropla rusza z miejsca dopiero przy pochyleniu ~3° od płaskiego (tg 3° ≈ 0.05) */
        private const val GLASS_MU = 0.05f
        /** lepkość obrysu (1/s): zygzak wygasa w ~10 ms, spłaszczanie się kropli w ~50 ms */
        private const val VEL_SMOOTH_RATE = 50f
        /** tarcie o ściany i widżety: jak szybko gaśnie ślizg (1/s) */
        private const val FRICTION_RATE = 2.5f
        /** tarcie kropla–kropla (1/s) – prawie żadne: krople szlamu ślizgają się po sobie */
        private const val DROP_FRICTION_RATE = 0.3f
        private const val SLEEP_V = 14f
        /** o ile (× g) zderzenie z inną kroplą może najwyżej przyspieszyć kroplę */
        private const val SPLASH_G = 1.2f
        /** jaka część prędkości może przy zderzeniu kropli skręcić w bok (rozbryzg) */
        private const val SPLASH = 0.3f
        /** przez ile podkroków po styku z kroplą obowiązuje to ograniczenie (~25 ms) */
        private const val HIT_MEMORY = 12
        /** sztywność obrysu na zginanie (część zygzaka prostowana w jednym przejściu) */
        /** jak szybko kropla w locie się zbiera, a po lądowaniu rozlewa (1/s) */
        private const val AIR_RATE = 14f
        private const val BEND_TOUCH = 0.15f
        private const val BEND_ALONE = 0.003f
        /** od jakiego załamania obrys sztywnieje (1 − cos kąta) i jaka część sztywności zostaje na łagodnych łukach */
        private const val KINK = 0.25f
        private const val BEND_SMOOTH = 0.3f
        /** indeksy sąsiadów punktu na obwodzie (poprzednie W, następne N) */
        private val W1 = IntArray(K) { (it + K - 1) % K }
        private val N1 = IntArray(K) { (it + 1) % K }
        private val N2 = IntArray(K) { (it + 2) % K }
        private val COS = FloatArray(K) { cos(it * 2f * PI.toFloat() / K) }
        private val SIN = FloatArray(K) { sin(it * 2f * PI.toFloat() / K) }
    }
}
