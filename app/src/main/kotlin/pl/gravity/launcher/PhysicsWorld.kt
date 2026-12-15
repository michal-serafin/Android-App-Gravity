package pl.gravity.launcher

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fizyka 2D: dyski (ikony, obracają się) i prostokąty (widżety, bez obrotu, cięższe).
 * Jednostki: piksele, sekundy. Oś y w dół, dodatni kąt = zgodnie z zegarem.
 *
 * - pole przyspieszeń: grawitacja w płaszczyźnie ekranu + bezwładność od potrząsania
 *   + siły odśrodkowa, Eulera i Coriolisa od obrotu telefonu (żyroskop)
 * - kolizje metodą impulsów: restytucja + tarcie Coulomba (z obrotem dysków)
 * - tarcie o "szybę" proporcjonalne do grawitacji prostopadłej do ekranu
 */
class PhysicsWorld {
    var n = 0
        private set
    var x = FloatArray(0)
        private set
    var y = FloatArray(0)
        private set
    var vx = FloatArray(0)
        private set
    var vy = FloatArray(0)
        private set
    var ang = FloatArray(0)
        private set
    var av = FloatArray(0)
        private set
    /** promień dysku (dla prostokąta: promień opisany – tylko informacyjnie) */
    var r = FloatArray(0)
        private set
    /** pół-szerokość / pół-wysokość prostokąta; hw == 0 -> dysk */
    var hw = FloatArray(0)
        private set
    var hh = FloatArray(0)
        private set
    var invM = FloatArray(0)
    /** odwrotny moment bezwładności (dysk: 2/(m r²), prostokąt: 12/(m (w²+h²))) */
    var invI = FloatArray(0)
    /** złapane „na gwoździu”: punkt ciała (w jego układzie) trzymany pod palcem, reszta wisi i się kołysze */
    var pinned = BooleanArray(0)
    private var pinLX = FloatArray(0)
    private var pinLY = FloatArray(0)
        private set
    /** duch = bez kolizji (np. ikona znikająca przy zmianie filtra) */
    var ghost = BooleanArray(0)
        private set
    var grabbed = BooleanArray(0)
        private set
    var tx = FloatArray(0)
        private set
    var ty = FloatArray(0)
        private set

    // granice
    var left = 0f
    var top = 0f
    var right = 100f
    var bottom = 100f
    var screenW = 100f
    var screenH = 100f
    var cornerRadius = 0f

    // materiał
    var restitution = 0.45f
    /** sprężystość zderzeń ikona–ikona (osobno od ścian) */
    var bodyRestitution = 0.45f
    var friction = 0.4f
    var surfaceFriction = 0.25f
    var rotation = true

    /** obrót ciała: w wodzie krople się nie kręcą, ale widżety tak */
    private fun rot(i: Int) = rotation && (!gel || isBox(i))

    /** woda bez rdzenia: krople prowadzi [SoftWater] – świat ich nie integruje ani nie zderza (widżety tak) */
    var softBodies = false
    private fun ext(i: Int) = softBodies && !isBox(i)
    var maxSpeed = 15000f
    var restThreshold = 100f
    /** najmocniejsze uderzenie (px/s) od ostatniego odczytu – do wibracji */
    var impactMax = 0f
    /** prędkość uderzenia, od której liczy się do [impactMax] */
    var impactMin = 600f
    /** maks. prędkość obrotu ikony (rad/s) – bez tego ciasny stos potrafi kręcić się w nieskończoność */
    var maxSpin = 22f
    private var contacts = IntArray(0)
    /** najmocniejsze uderzenie każdego ciała od ostatniego odczytu (Squish): prędkość i normalna zderzenia */
    var hitV = FloatArray(0)
    var hitNx = FloatArray(0)
    var hitNy = FloatArray(0)

    /**
     * Woda (ultra-żel): dyski (ikony) mają kształt slime'a z [shape] – promień zależy od kierunku.
     * Zderzenia, ściany i dotyk liczą dokładnie ten obrys, który widać.
     */
    var gel = false
    var shape: Slime? = null
    /** kierunek grawitacji (jednostkowy, wygładzony) – „dół” kropli */
    var gux = 0f
        private set
    var guy = 1f
        private set
    var axisMoving = false
        private set

    private fun shaped(i: Int) = gel && shape != null && !isBox(i)

    /**
     * Woda: fizyka liczy tylko „rdzeń” kropli (koło [coreK]·r); widoczny kształt rozpycha się do pełnej
     * powierzchni i jest przycinany na sąsiadach, ścianach i widżetach – stos zgniata się bez pustek.
     */
    var coreK = 0.84f
    /** woda: siła spływania kropli z wierzchu stosu w bok (ułamek grawitacji) */
    private val LEVEL = 0.7f
    private val lvl = FloatArray(2)

    /** promień ciała [i] w zderzeniach (woda: rdzeń); dla zwykłego dysku = r */
    fun extent(i: Int, nx: Float, ny: Float): Float = if (shaped(i)) r[i] * coreK else r[i]

    /** widoczny promień w kierunku (nx, ny) – do dotyku */
    private fun visualExtent(i: Int, nx: Float, ny: Float): Float {
        val s = shape
        if (!shaped(i) || s == null) return r[i]
        return r[i] * s.multAt(i, atan2(ny, nx))
    }

    /** najdalszy punkt obrysu w kierunku (nx, ny) – do ścian */
    private fun support(i: Int, nx: Float, ny: Float): Float = if (shaped(i)) r[i] * coreK else r[i]

    /** największy promień (do wczesnego odrzucania par) */
    private fun rMax(i: Int) = if (shaped(i)) r[i] * coreK else r[i]

    /** ciało dotyka czegoś (ciała albo ściany) w ostatnim podkroku */
    fun touching(i: Int) = i < contacts.size && contacts[i] > 0

    private fun noteHit(i: Int, v: Float, nx: Float, ny: Float) {
        if (v > hitV[i]) { hitV[i] = v; hitNx[i] = nx; hitNy[i] = ny }
    }

    /**
     * Twarde granice (szuflada): na końcu każdego podkroku ciała są rozsuwane czysto pozycyjnie,
     * od spodu stosu (wg kierunku grawitacji) w górę, a niższe ciało jest podporą (nie rusza się).
     * Dzięki temu wysoki stos nie ugina się jak sprężyna i ikony nie wchodzą na siebie.
     */
    var hardContacts = false
    var hardPasses = 2
    /** wypychanie w górę zakleszczonych par stojących obok siebie (patrz circleCircle) */
    var popUp = false
    var killApproach = true
    var hardEvery = true
    var dynSleep = true
    var asymSupport = true
    /** prędkość (px/s), poniżej której ciało w kontakcie z sąsiadami jest wyhamowywane – stos zasypia zamiast drgać */
    var settleSpeed = 0f

    /**
     * Tarcie statyczne przez usypianie (jak piasek): ciało w spoczynku i w kontakcie zamarza – nie liczy grawitacji,
     * a dla innych jest nieruchomą podporą. Budzi się przy wyraźnej zmianie przechyłu ([wakeAccel]),
     * potrąceniu ([wakeSpeed]), złapaniu albo utracie podparcia. W spoczynku drgania są niemożliwe z definicji.
     */
    var sleepEnabled = false
    var sleepSpeed = 22f
    var sleepTime = 0.2f
    var wakeSpeed = 90f
    /** zmiana wektora grawitacji (px/s²), która budzi cały stos; ustawiana przez symulację */
    var wakeAccel = 0f
    var asleep = BooleanArray(0)
        private set
    /** podparcie po lewej / prawej stronie linii grawitacji (stabilne leżenie = obie strony albo dno) */
    private var supL = BooleanArray(0)
    private var supR = BooleanArray(0)
    private var gnx = 0f
    private var gny = 0f
    private var gFlat = true
    /** pary dwóch śpiących liczone tylko w pierwszej iteracji podkroku (styk/podparcie), potem pomijane */
    private var countSleeping = true
    private var still = FloatArray(0)
    private var sleepR = FloatArray(0)
    private var refGx = 0f
    private var refGy = 0f
    private var bL = 0f; private var bT = 0f; private var bR = 0f; private var bB = 0f

    fun isAsleep(i: Int) = i < asleep.size && asleep[i]

    fun wakeAll() {
        asleep.fill(false)
        still.fill(0f)
    }

    private fun wakeBody(i: Int) {
        asleep[i] = false
        still[i] = 0f
    }

    private fun sleepy(i: Int) = sleepEnabled && asleep[i]

    /** (dx,dy) – kierunek od ciała do tego, co je podpiera */
    private fun noteSupport(i: Int, dx: Float, dy: Float) {
        if (!sleepEnabled) return
        if (gFlat) { supL[i] = true; supR[i] = true; return }
        val d = dx * gnx + dy * gny
        if (d < -0.1f) return            // podpora nad ciałem nie trzyma
        if (d > 0.92f) { supL[i] = true; supR[i] = true; return }   // dno / ikona dokładnie pod spodem
        val c = gnx * dy - gny * dx
        if (c > 0.05f) supR[i] = true else if (c < -0.05f) supL[i] = true
    }

    private fun stable(i: Int) = supL[i] && supR[i]
    private var projecting = false

    /**
     * Ściśnięty stos (palec pcha ikony w sufit albo ikona leży przy ścianie naprzeciw grawitacji):
     * zasada „niższe ciało jest podporą” blokowała wtedy całą kolumnę – ikony nie mogły rozjechać się na boki
     * i wchodziły w siebie. W takich miejscach pary rozsuwamy symetrycznie.
     */
    var compressFix = true
    var grabPasses = 10
    /** 0 – bez obsługi sufitu, 1 – rozsuwanie po równo, 2 – sufit jak lustrzana podłoga */
    var ceilMode = 2
    private var pressed = BooleanArray(0)
    /** dotyka ściany naprzeciw grawitacji („sufitu”) – bez propagacji w dół stosu */
    private var atCeil = BooleanArray(0)
    private var anyGrab = false

    private fun markPressed() {
        if (pressed.size != n) pressed = BooleanArray(n)
        if (atCeil.size != n) atCeil = BooleanArray(n)
        anyGrab = false
        for (i in 0 until n) if (grabbed[i]) { anyGrab = true; break }
        val g = sqrt(gx * gx + gy * gy)
        if (g < 1f) { pressed.fill(false); atCeil.fill(false); return }
        val ux = gx / g
        val uy = gy / g
        for (i in 0 until n) {
            // dotyka ściany po stronie „w górę” (naprzeciw grawitacji)
            pressed[i] = (uy > 0.3f && y[i] - ey(i) <= top + 1.5f) || (uy < -0.3f && y[i] + ey(i) >= bottom - 1.5f) ||
                (ux > 0.3f && x[i] - ex(i) <= left + 1.5f) || (ux < -0.3f && x[i] + ex(i) >= right - 1.5f)
            atCeil[i] = pressed[i]
        }
    }

    // wejścia (px/s²) – ustawiane co klatkę
    var gx = 0f
    var gy = 0f
    var gz = 0f
    /** mnożnik sił od ruchu telefonu (obrót w płaszczyźnie ekranu) – skalowany z grawitacją */
    var motionGain = 1f
    var shakeX = 0f
    var shakeY = 0f
    val omega = FloatArray(3)
    val alpha = FloatArray(3)
    var pxPerMeter = 1000f

    fun allocate(count: Int) {
        n = count
        x = FloatArray(count); y = FloatArray(count)
        vx = FloatArray(count); vy = FloatArray(count)
        ang = FloatArray(count); av = FloatArray(count)
        r = FloatArray(count); hw = FloatArray(count); hh = FloatArray(count)
        invM = FloatArray(count) { 1f }
        invI = FloatArray(count)
        pinned = BooleanArray(count)
        pinLX = FloatArray(count)
        pinLY = FloatArray(count)
        ghost = BooleanArray(count)
        grabbed = BooleanArray(count)
        tx = FloatArray(count); ty = FloatArray(count)
        contacts = IntArray(count)
        hitV = FloatArray(count); hitNx = FloatArray(count); hitNy = FloatArray(count)
        asleep = BooleanArray(count)
        supL = BooleanArray(count)
        supR = BooleanArray(count)
        still = FloatArray(count)
        sleepR = FloatArray(count)
    }

    fun isBox(i: Int) = hw[i] > 0f

    /**
     * Złap ciało w punkcie (px, py) jak na gwoździu: ten punkt idzie za palcem ([tx]/[ty] = palec),
     * a grawitacja obraca resztę wokół niego (wahadło). Puszczenie: grabbed = false.
     */
    fun pin(i: Int, px: Float, py: Float) {
        val dx = px - x[i]
        val dy = py - y[i]
        val c = cos(ang[i]); val s = sin(ang[i])
        pinLX[i] = dx * c + dy * s
        pinLY[i] = -dx * s + dy * c
        pinned[i] = true
        grabbed[i] = true
        tx[i] = px; ty[i] = py
    }

    /**
     * Rzut ciała trzymanego na gwoździu: punkt pod palcem dostaje prędkość palca (vfx, vfy), obrót zostaje.
     * Bez tego zostawała prędkość z ostatniego podkroku – zwykle ~0, bo punkt już dogonił palec.
     */
    fun throwPinned(i: Int, vfx: Float, vfy: Float) {
        val c = cos(ang[i]); val s = sin(ang[i])
        val rx = pinLX[i] * c - pinLY[i] * s
        val ry = pinLX[i] * s + pinLY[i] * c
        val a = if (rot(i)) av[i] else 0f
        vx[i] = vfx + a * ry
        vy[i] = vfy - a * rx
    }

    /** prędkość w punkcie gwoździa ma doprowadzić go do palca w tym podkroku (twarde więzy z obrotem) */
    private fun solvePins(h: Float) {
        for (i in 0 until n) {
            if (!pinned[i]) continue
            val c = cos(ang[i]); val s = sin(ang[i])
            val rx = pinLX[i] * c - pinLY[i] * s
            val ry = pinLX[i] * s + pinLY[i] * c
            // cel gwoździa tak, żeby obrys nie wyszedł za ekran: palec może jechać dalej, widżet staje przy
            // krawędzi (ściany wpychające środek szarpały nim pod palcem, a bez nich wyjeżdżał poza pulpit)
            var gx0 = tx[i]; var gy0 = ty[i]
            if (isBox(i)) {
                val ax = ex(i); val ay = ey(i)
                val cx = (gx0 - rx).coerceIn(left + ax, max(left + ax, right - ax))
                val cy = (gy0 - ry).coerceIn(top + ay, max(top + ay, bottom - ay))
                gx0 = cx + rx; gy0 = cy + ry
            }
            val tvx = (gx0 - (x[i] + rx)) / h
            val tvy = (gy0 - (y[i] + ry)) / h
            val dvx = tvx - (vx[i] - av[i] * ry)
            val dvy = tvy - (vy[i] + av[i] * rx)
            val im = invM[i]
            val ii = if (rot(i)) invI[i] else 0f
            val k11 = im + ii * ry * ry
            val k12 = -ii * rx * ry
            val k22 = im + ii * rx * rx
            val det = k11 * k22 - k12 * k12
            if (det <= 1e-12f) continue
            val px = (k22 * dvx - k12 * dvy) / det
            val py = (-k12 * dvx + k11 * dvy) / det
            vx[i] += px * im; vy[i] += py * im
            av[i] += ii * (rx * py - ry * px)
            // tłumienie kołysania (inaczej wahadło bujałoby się bez końca)
            av[i] *= (1f - 1.6f * h).coerceAtLeast(0f)
        }
    }

    /** masa proporcjonalna do pola; dysk o promieniu [refRadius] ma masę 1 */
    fun computeMasses(refRadius: Float) {
        val ref = (PI * refRadius * refRadius).toFloat().coerceAtLeast(1f)
        for (i in 0 until n) {
            val area = if (isBox(i)) 4f * hw[i] * hh[i] else (PI * r[i] * r[i]).toFloat()
            invM[i] = ref / area.coerceAtLeast(1f)
            invI[i] = if (isBox(i)) 3f * invM[i] / (hw[i] * hw[i] + hh[i] * hh[i]).coerceAtLeast(1f)
            else 2f * invM[i] / (r[i] * r[i]).coerceAtLeast(1f)
        }
    }

    fun hit(px: Float, py: Float): Int {
        for (i in n - 1 downTo 0) {
            if (ghost[i]) continue
            if (isBox(i)) {
                // punkt w układzie obróconego prostokąta
                val dx = px - x[i]
                val dy = py - y[i]
                val c = cos(ang[i]); val s = sin(ang[i])
                if (abs(dx * c + dy * s) <= hw[i] && abs(-dx * s + dy * c) <= hh[i]) return i
            } else {
                val dx = px - x[i]
                val dy = py - y[i]
                val d2 = dx * dx + dy * dy
                if (!shaped(i)) {
                    if (d2 <= r[i] * r[i]) return i
                } else {
                    // kropla (woda): dotyk trafia dokładnie w obrys, który widać
                    val d = sqrt(d2)
                    if (d < 1e-3f || d <= visualExtent(i, dx / d, dy / d)) return i
                }
            }
        }
        return -1
    }

    /** połowa szerokości/wysokości obrysu (AABB) – dla obróconego prostokąta większa niż hw/hh */
    private fun ex(i: Int): Float {
        if (!isBox(i)) return if (!shaped(i)) r[i] else max(support(i, 1f, 0f), support(i, -1f, 0f))
        if (ang[i] == 0f) return hw[i]
        return abs(cos(ang[i])) * hw[i] + abs(sin(ang[i])) * hh[i]
    }

    private fun ey(i: Int): Float {
        if (!isBox(i)) return if (!shaped(i)) r[i] else max(support(i, 0f, 1f), support(i, 0f, -1f))
        if (ang[i] == 0f) return hh[i]
        return abs(sin(ang[i])) * hw[i] + abs(cos(ang[i])) * hh[i]
    }

    fun clampAll() {
        for (i in 0 until n) clampBody(i)
    }

    fun clampBody(i: Int) {
        if (pinned[i] && grabbed[i]) return
        // kroplę bez rdzenia trzymają w ekranie jej własne punkty – dosuwanie środka o promień od ściany
        // podnosiło płaską kałużę przy każdym powrocie na pulpit (stos podskakiwał)
        if (ext(i)) return
        val ax = ex(i)
        val ay = ey(i)
        x[i] = x[i].coerceIn(left + ax, max(left + ax, right - ax))
        y[i] = y[i].coerceIn(top + ay, max(top + ay, bottom - ay))
    }

    fun stopAll() {
        for (i in 0 until n) {
            vx[i] = 0f; vy[i] = 0f; av[i] = 0f
        }
    }

    fun step(dt: Float) {
        if (n == 0 || dt <= 0f) return
        if (gel) {
            // oś spłaszczenia płynnie za grawitacją (drobne drgania ręki nie obracają kropli; przy nieważkości zostaje)
            val g = sqrt(gx * gx + gy * gy)
            if (g > 1f) {
                // martwa strefa ~4°: drżenie ręki nie zmienia kształtu kropli (i pozwala symulacji zasnąć);
                // większy przechył – oś płynnie dojeżdża aż do zera różnicy
                val tx = gx / g; val ty = gy / g
                val dot = tx * gux + ty * guy
                if (dot < 0.9976f || axisMoving) {
                    axisMoving = dot < 0.99995f
                    val k = min(1f, 5f * dt)
                    val nx = gux + (tx - gux) * k
                    val ny = guy + (ty - guy) * k
                    val l = sqrt(nx * nx + ny * ny)
                    if (l > 1e-3f) { gux = nx / l; guy = ny / l }
                    if (!axisMoving) { gux = tx; guy = ty }
                }
            }
        }
        // przy wielu ciałach mniej podkroków – inaczej wolna klatka wydłuża dt i spirala spowolnień się nakręca
        val sub = ceil(dt * 480f).toInt().coerceIn(2, if (n > 50) 4 else 8)
        if (sleepEnabled) {
            val g = sqrt(gx * gx + gy * gy)
            // telefon prawie płasko (przechył < ~5°): w płaszczyźnie ekranu brak „dołu” – każdy styk trzyma
            gFlat = g < 1f || g < 0.8f * wakeAccel
            if (!gFlat) { gnx = gx / g; gny = gy / g }
        }
        val h = dt / sub
        for (i in 0 until n) if (pinned[i] && !grabbed[i]) pinned[i] = false
        for (i in 0 until n) if (grabbed[i] && !pinned[i] && !ext(i)) {
            vx[i] = ((tx[i] - x[i]) / dt).coerceIn(-maxSpeed, maxSpeed)
            vy[i] = ((ty[i] - y[i]) / dt).coerceIn(-maxSpeed, maxSpeed)
            av[i] *= 0.85f
        }
        if (sleepEnabled) wakeCheck()
        // dużo ciał (szuflada) = głębokie stosy: więcej iteracji, żeby się nie przenikały i nie drgały
        val iters = if (n > 120) 6 else if (n > 50) 4 else 3
        repeat(sub) { s ->
            solvePins(h)
            if (gel && !softBodies) { levelWater(h); cohesion(h) }
            integrate(h)
            if (terminalSpeed > 0f) airDrag(h)
            contacts.fill(0)
            if (sleepEnabled) { supL.fill(false); supR.fill(false) }
            buildGrid()
            repeat(iters) { it2 ->
                countSleeping = it2 == 0
                solvePairs()
                solveBounds()
            }
            countSleeping = true
            if (hardContacts && (hardEvery || s == sub - 1)) {
                projecting = true
                if (compressFix) markPressed()
                // przeciąganie palcem gwałtownie ściska stos – więcej przejść, żeby ikony nie wchodziły w siebie
                repeat(if (compressFix && anyGrab && ceilMode == 1) grabPasses else hardPasses) {
                    clampFree()
                    solvePairsOrdered(false)
                    // sufit: drugi przebieg od góry, żeby dociśnięcie zeszło po stosie w jednym kroku
                    if (compressFix && ceilMode == 2 && anyPressed()) solvePairsOrdered(true)
                }
                clampFree()
                projecting = false
            }
            if (settleSpeed > 0f) settle()
            if (sleepEnabled) sleepUpdate(h)
        }
    }

    /**
     * Woda: powierzchnia się poziomuje. Kropla na wierzchu stosu (nic na niej nie leży), która wystaje ponad
     * powierzchnię obok o więcej niż ~pół kropli, spływa w bok – w stronę niższego miejsca. Bez tego krople
     * stały w idealnych kolumnach jak cegły (bez tarcia to równowaga chwiejna, ale liczona dokładnie nie pęka),
     * a po przechyle zostawała ściana przy krawędzi zamiast tafli prostopadłej do grawitacji.
     */
    private fun levelWater(h: Float) {
        val g = sqrt(gx * gx + gy * gy)
        if (g < 1f) return
        val ux = gx / g; val uy = gy / g          // dół
        val tx = -uy; val ty = ux                  // w bok
        for (i in 0 until n) {
            if (isBox(i) || grabbed[i] || ghost[i] || contacts[i] == 0) continue
            val ri = r[i] * coreK
            // leży bezpośrednio na podłodze (ściana w kierunku grawitacji) – nie rozlewa się dalej
            val fx = x[i] + ux * ri * 1.15f; val fy = y[i] + uy * ri * 1.15f
            if (fx < left || fx > right || fy < top || fy > bottom) continue
            val myTop = -(x[i] * ux + y[i] * uy) + ri
            var covered = false
            var side0 = Float.NEGATIVE_INFINITY
            var side1 = Float.NEGATIVE_INFINITY
            for (j in 0 until n) {
                if (j == i || ghost[j]) continue
                val dx = x[j] - x[i]; val dy = y[j] - y[i]
                val up = -(dx * ux + dy * uy)
                val lat = dx * tx + dy * ty
                val rj = if (isBox(j)) max(hw[j], hh[j]) else r[j] * coreK
                val reach = ri + rj
                if (abs(lat) < reach * 0.7f && up > 0f && up < reach * 1.25f) { covered = true; break }
                if (abs(lat) > reach * 0.5f && abs(lat) < reach * 1.6f && abs(up) < reach * 2f) {
                    val jt = -(x[j] * ux + y[j] * uy) + rj
                    if (lat < 0f) side0 = max(side0, jt) else side1 = max(side1, jt)
                }
            }
            if (covered) continue
            // o ile wystaje ponad każdą ze stron (ściana = nie spłynie tam)
            for (s in 0..1) {
                val sg = if (s == 0) -1f else 1f
                val px = x[i] + tx * sg * ri * 1.6f; val py = y[i] + ty * sg * ri * 1.6f
                if (px < left || px > right || py < top || py > bottom) { lvl[s] = Float.NEGATIVE_INFINITY; continue }
                val sideTop = if (s == 0) side0 else side1
                lvl[s] = if (sideTop == Float.NEGATIVE_INFINITY) 4f * ri else myTop - sideTop
            }
            val lo = if (lvl[0] >= lvl[1]) 0 else 1
            val hdLo = lvl[lo]                    // o ile niższa jest niższa strona
            val hdHi = lvl[1 - lo]                // ujemne = wyższa strona (ściana = -∞)
            if (hdLo == Float.NEGATIVE_INFINITY) continue
            var k = 0f
            // wieża: więcej niż jedna warstwa ponad sąsiadem, w wyraźnie niższą stronę (przy remisie stoi –
            // inaczej kropla w rowku na szczycie toczyła się tam i z powrotem bez końca)
            if (hdLo >= ri * 1.9f && hdLo > hdHi + ri * 0.6f) k = min(1f, (hdLo - ri * 1.9f) / ri)
            // zbocze: z jednej strony wyżej (albo ściana), z drugiej niżej – powierzchnia jest pochylona
            // względem grawitacji, więc woda spływa (bez tego stos w rzędach trzymał się do ~60–80° przechyłu)
            if (hdLo > ri * 0.3f && hdHi < -ri * 0.25f)
                k = max(k, min(1f, (hdLo - max(hdHi, -2f * ri)) / (2f * ri)))
            if (k <= 0f) continue
            val dir = if (lo == 0) -1f else 1f
            val a = g * LEVEL * k
            vx[i] += tx * dir * a * h
            vy[i] += ty * dir * a * h
        }
    }

    /**
     * Opór powietrza (woda): kwadratowy, dobrany tak, że spadająca kropla dochodzi do [terminalSpeed] zamiast
     * przyspieszać bez końca (w wodzie nie ma tarcia o szybę, które normalnie hamuje ikony przy odchylonym telefonie).
     */
    var terminalSpeed = 0f

    /** spójność masy (suwak testowy 0..1): siła przyciągania bliskich kropli i zasięg mostków */
    var cohesion = 0.5f

    /** zasięg spójności poza stykiem rdzeni (ułamek promienia) – ten sam, do którego rysowane są mostki */
    val cohesionReach get() = 0.3f + 1.3f * cohesion

    /**
     * Woda jako jedna masa: krople w pobliżu siebie (szczelina do ~[cohesionReach] promienia) przyciągają się –
     * słabo przy samym styku i przy końcu zasięgu, najmocniej pośrodku (napięcie powierzchniowe). Wyciągnięta
     * kropla ciągnie sąsiadów, a mostek między nimi pęka dopiero na końcu zasięgu.
     */
    private fun cohesion(h: Float) {
        if (cohesion < 0.01f) return
        val gE = 9.81f * pxPerMeter
        val a0 = 1.1f * cohesion * max(sqrt(gx * gx + gy * gy), 0.03f * gE)
        val reachK = cohesionReach
        for (i in 0 until n) {
            if (isBox(i) || ghost[i]) continue
            for (j in i + 1 until n) {
                if (isBox(j) || ghost[j]) continue
                val dx = x[j] - x[i]; val dy = y[j] - y[i]
                val d0 = (r[i] + r[j]) * coreK
                val range = d0 + reachK * min(r[i], r[j])
                val d2 = dx * dx + dy * dy
                if (d2 >= range * range) continue
                val d = sqrt(d2)
                if (d <= d0 || d < 1e-3f) continue
                val f = a0 * sin(PI.toFloat() * (d - d0) / (range - d0)) * h
                val nx = dx / d; val ny = dy / d
                vx[i] += nx * f; vy[i] += ny * f
                vx[j] -= nx * f; vy[j] -= ny * f
            }
        }
    }

    private fun airDrag(h: Float) {
        val g = sqrt(gx * gx + gy * gy).coerceAtLeast(1f)
        val c = g / (terminalSpeed * terminalSpeed)
        for (i in 0 until n) {
            if (isBox(i) || grabbed[i] || ext(i)) continue
            val v = sqrt(vx[i] * vx[i] + vy[i] * vy[i])
            if (v < 1f) continue
            val k = 1f / (1f + c * v * h)          // stabilnie także przy szybkim rzucie
            vx[i] *= k; vy[i] *= k
        }
    }

    // ---------------------------------------------------------------- integracja

    private fun integrate(h: Float) {
        val invPpm = 1f / pxPerMeter
        val cx = screenW * 0.5f
        val cy = screenH * 0.5f
        val wx = omega[0]; val wy = omega[1]; val wz = omega[2]
        val az = alpha[2]
        val spin = abs(wx) + abs(wy) + abs(wz) + abs(az) > 1e-4f
        val drop = surfaceFriction * gz * h
        val drag = 1f - 0.08f * h
        val spinDrag = 1f - 1.2f * h
        val minSpinDecel = 2.5f * h
        val maxS = maxSpeed
        for (i in 0 until n) {
            if (ext(i)) continue
            if (sleepEnabled && asleep[i]) {
                vx[i] = 0f; vy[i] = 0f; av[i] = 0f
                continue
            }
            if (grabbed[i] && !pinned[i]) {
                x[i] += vx[i] * h
                y[i] += vy[i] * h
                continue
            }
            var ax = gx + shakeX
            var ay = gy + shakeY
            if (spin) {
                val rx = (x[i] - cx) * invPpm
                val ry = -(y[i] - cy) * invPpm
                val vdx = vx[i] * invPpm
                val vdy = -vy[i] * invPpm
                val ux = -wz * ry
                val uy = wz * rx
                val uz = wx * ry - wy * rx
                val cxv = wy * uz - wz * uy
                val cyv = wz * ux - wx * uz
                val fx = -cxv + az * ry + 2f * wz * vdy
                val fy = -cyv - az * rx - 2f * wz * vdx
                ax += fx * pxPerMeter * motionGain
                ay -= fy * pxPerMeter * motionGain
            }
            var nvx = (vx[i] + ax * h) * drag
            var nvy = (vy[i] + ay * h) * drag
            val sp = sqrt(nvx * nvx + nvy * nvy)
            if (sp <= drop) {
                nvx = 0f; nvy = 0f
            } else {
                var k = if (drop > 0f) (sp - drop) / sp else 1f
                if (sp * k > maxS) k = maxS / sp
                nvx *= k; nvy *= k
            }
            vx[i] = nvx
            vy[i] = nvy
            if (rot(i) && r[i] > 0f) {
                // w kontakcie z sąsiadami obrót gaśnie szybciej (opór toczenia)
                val c = min(contacts[i], 4)
                var a = av[i] * spinDrag * (1f - 1.5f * c * h).coerceAtLeast(0.5f)
                a = a.coerceIn(-maxSpin, maxSpin)
                // wiszący na palcu: bez hamowania „z leżenia” – ma zawisnąć pionowo, kołysząc się
                val ad = if (pinned[i]) 0f else max(2f * drop / r[i], minSpinDecel)
                av[i] = if (abs(a) <= ad) 0f else a - sign(a) * ad
                ang[i] += av[i] * h
            } else {
                av[i] = 0f
                // bez obracania ikony powoli się prostują
                if (ang[i] != 0f) ang[i] = if (abs(ang[i]) < 0.002f) 0f else ang[i] * (1f - 6f * h).coerceAtLeast(0f)
            }
            x[i] += nvx * h
            y[i] += nvy * h
        }
    }

    // ---------------------------------------------------------------- broadphase
    // siatka; ciało trafia do wszystkich komórek, które zachodzi jego AABB.
    // para jest sprawdzana tylko w komórce zawierającej lewy-górny róg przecięcia ich AABB
    // (dzięki temu żadna para nie jest liczona dwa razy)

    private var cell = 64f
    private var cols = 1
    private var rows = 1
    private var head = IntArray(0)
    private var entBody = IntArray(64)
    private var entNext = IntArray(64)
    private var entCount = 0

    private fun buildGrid() {
        var maxD = 24f
        for (i in 0 until n) if (!isBox(i)) maxD = max(maxD, 2f * rMax(i))
        cell = maxD
        cols = max(1, ceil(screenW / cell).toInt() + 2)
        rows = max(1, ceil(screenH / cell).toInt() + 2)
        val cells = cols * rows
        if (head.size < cells) head = IntArray(cells)
        head.fill(-1, 0, cells)
        entCount = 0
        for (i in 0 until n) {
            if (ghost[i] || ext(i)) continue
            val c0 = colOf(x[i] - ex(i)); val c1 = colOf(x[i] + ex(i))
            val r0 = rowOf(y[i] - ey(i)); val r1 = rowOf(y[i] + ey(i))
            for (rr in r0..r1) for (cc in c0..c1) {
                if (entCount == entBody.size) {
                    entBody = entBody.copyOf(entCount * 2)
                    entNext = entNext.copyOf(entCount * 2)
                }
                val c = cc + rr * cols
                entBody[entCount] = i
                entNext[entCount] = head[c]
                head[c] = entCount
                entCount++
            }
        }
    }

    private fun colOf(px: Float) = ((px / cell).toInt() + 1).coerceIn(0, cols - 1)
    private fun rowOf(py: Float) = ((py / cell).toInt() + 1).coerceIn(0, rows - 1)

    private fun solvePairs() {
        val cells = cols * rows
        for (c in 0 until cells) {
            var a = head[c]
            while (a != -1) {
                val i = entBody[a]
                var b = entNext[a]
                while (b != -1) {
                    val j = entBody[b]
                    if (i != j) pairInCell(i, j, c)
                    b = entNext[b]
                }
                a = entNext[a]
            }
        }
    }

    /** jak [solvePairs], ale komórki od spodu stosu (zgodnie z grawitacją) w górę */
    private fun anyPressed(): Boolean { for (i in 0 until n) if (pressed[i]) return true; return false }

    private fun solvePairsOrdered(fromTop: Boolean) {
        val rowDown = (gy > 0f) != fromTop
        val colDown = (gx > 0f) != fromTop
        for (ri in 0 until rows) {
            val rr = if (rowDown) rows - 1 - ri else ri
            for (ci in 0 until cols) {
                val cc = if (colDown) cols - 1 - ci else ci
                val c = cc + rr * cols
                var a = head[c]
                while (a != -1) {
                    val i = entBody[a]
                    var b = entNext[a]
                    while (b != -1) {
                        val j = entBody[b]
                        if (i != j) pairInCell(i, j, c)
                        b = entNext[b]
                    }
                    a = entNext[a]
                }
            }
        }
    }

    /** budzenie całego stosu: wyraźna zmiana przechyłu, szarpnięcie, obrót telefonu albo zmiana granic */
    private fun wakeCheck() {
        val dx = gx - refGx
        val dy = gy - refGy
        val wa2 = wakeAccel * wakeAccel
        val shake = shakeX * shakeX + shakeY * shakeY
        val bounds = left != bL || top != bT || right != bR || bottom != bB
        // przechył NIE budzi całego stosu: śpiące ciała co krok sprawdzają podparcie względem obecnej grawitacji
        // i budzą się pojedynczo, gdy tracą równowagę (lawina od krawędzi, reszta stoi)
        // duży obrót telefonu (ponad ~60° od chwili zaśnięcia stosu, np. do góry nogami): budzi wszystko –
        // inaczej ikony uśpione przy „suficie” wisiały tam, podpierając się nawzajem o ściany
        val g2 = gx * gx + gy * gy
        val r2 = refGx * refGx + refGy * refGy
        val turned = g2 > 1f && r2 > 1f && gx * refGx + gy * refGy < 0.5f * sqrt(g2 * r2)
        if (bounds || turned || (wakeAccel > 0f && shake > wa2) || abs(omega[2]) > 0.25f) {
            wakeAll()
            refGx = gx; refGy = gy
            bL = left; bT = top; bR = right; bB = bottom
        }
        for (i in 0 until n) {
            // złapane albo zmieniające rozmiar (animacje filtrów) – zawsze żywe
            if (grabbed[i] || ghost[i]) wakeBody(i)
            else if (asleep[i] && r[i] != sleepR[i]) wakeBody(i)
        }
    }

    private fun sleepUpdate(h: Float) {
        // próg nie niższy niż przyrost prędkości z grawitacji w jednym podkroku (inaczej przy 60 Hz nic nie zaśnie)
        val sp = if (dynSleep) max(sleepSpeed, 1.5f * sqrt(gx * gx + gy * gy) * h) else sleepSpeed
        val s2 = sp * sp
        for (i in 0 until n) {
            if (grabbed[i] || ghost[i]) continue
            if (asleep[i]) {
                if (contacts[i] == 0 || !stable(i) || (compressFix && atCeil.size == n && atCeil[i])) wakeBody(i)   // straciło podparcie / wisi pod sufitem
                continue
            }
            val v2 = vx[i] * vx[i] + vy[i] * vy[i]
            // przy suficie nie zasypia (inaczej rząd pod sufitem mógł zasnąć w powietrzu, podparty z boków)
            val ceil = compressFix && atCeil.size == n && atCeil[i]
            if (contacts[i] > 0 && stable(i) && !ceil && v2 < s2) {
                still[i] += h
                if (still[i] >= sleepTime) {
                    asleep[i] = true
                    vx[i] = 0f; vy[i] = 0f; av[i] = 0f
                    sleepR[i] = r[i]
                    // odniesienie przechyłu = chwila, w której stos zasypia
                    refGx = gx; refGy = gy
                }
            } else {
                still[i] = 0f
            }
        }
    }

    /** ciała dotykające sąsiadów i prawie nieruchome: mocne tłumienie (spoczynek zamiast mikrodrgań) */
    private fun settle() {
        val s2 = settleSpeed * settleSpeed
        for (i in 0 until n) {
            if (grabbed[i] || contacts[i] < 2) continue
            // przy suficie bez tłumienia: grupka dotykająca sufitu ma swobodnie spaść, a nie pełznąć ~9 px/s
            if (compressFix && atCeil.size == n && atCeil[i]) continue
            val v2 = vx[i] * vx[i] + vy[i] * vy[i]
            if (v2 < s2) {
                vx[i] *= 0.3f; vy[i] *= 0.3f
                av[i] *= 0.3f
            }
        }
    }

    private fun clampFree() {
        for (i in 0 until n) clampBody(i)
    }

    private fun pairInCell(i: Int, j: Int, c: Int) {
        if (sleepEnabled && !countSleeping && asleep[i] && asleep[j]) return
        val iMinX = x[i] - ex(i); val iMaxX = x[i] + ex(i)
        val iMinY = y[i] - ey(i); val iMaxY = y[i] + ey(i)
        val jMinX = x[j] - ex(j); val jMaxX = x[j] + ex(j)
        val jMinY = y[j] - ey(j); val jMaxY = y[j] + ey(j)
        if (iMaxX < jMinX || jMaxX < iMinX || iMaxY < jMinY || jMaxY < iMinY) return
        val ix = max(iMinX, jMinX)
        val iy = max(iMinY, jMinY)
        if (colOf(ix) + rowOf(iy) * cols != c) return
        collide(i, j)
    }

    private fun collide(i: Int, j: Int) {
        if (grabbed[i] && grabbed[j]) return
        val bi = isBox(i)
        val bj = isBox(j)
        when {
            !bi && !bj -> circleCircle(i, j)
            bi && bj -> boxBox(i, j)
            bi -> circleBox(j, i)
            else -> circleBox(i, j)
        }
    }

    private fun circleCircle(i: Int, j: Int) {
        val dx = x[j] - x[i]
        val dy = y[j] - y[i]
        var rs = r[i] + r[j]
        val d2 = dx * dx + dy * dy
        // śpiące ciała liczą styk z małym zapasem – inaczej spoczywający stos „traciłby podparcie”
        val m = if (sleepEnabled && (asleep[i] || asleep[j])) 1.5f else 0f
        val gelPair = shaped(i) || shaped(j)
        if (gelPair) {
            // elipsy: najpierw tani test na największych promieniach, potem promienie wzdłuż linii środków
            val rm = rMax(i) + rMax(j)
            if (d2 >= (rm + m) * (rm + m)) return
            val dd = sqrt(d2)
            if (dd > 1e-3f) rs = extent(i, dx / dd, dy / dd) + extent(j, dx / dd, dy / dd)
        }
        if (d2 >= (rs + m) * (rs + m)) return
        val d = sqrt(d2)
        if (d >= rs) {
            contacts[i]++; contacts[j]++
            if (d > 1e-3f) { noteSupport(i, dx / d, dy / d); noteSupport(j, -dx / d, -dy / d) }
            return
        }
        var nx = if (d < 1e-3f) 1f else dx / d
        var ny = if (d < 1e-3f) 0f else dy / d
        val pen = rs - d
        // wciśnięte obok siebie w poprzek grawitacji (np. przepełniony rząd na dnie): czysto poziome rozpychanie
        // nigdy ich nie rozdzieli – przechyl kierunek w górę, żeby j „wyskoczyło” piętro wyżej
        val g2 = gx * gx + gy * gy
        if (popUp && g2 > 1f && pen > 0.15f * min(r[i], r[j])) {
            val gl = sqrt(g2)
            val ux = gx / gl; val uy = gy / gl
            if (abs(nx * ux + ny * uy) < 0.2f) {
                nx -= ux * 0.45f; ny -= uy * 0.45f
                val l = sqrt(nx * nx + ny * ny)
                nx /= l; ny /= l
            }
        }
        resolve(i, j, nx, ny, pen, if (gelPair) extent(i, nx, ny) else r[i], if (gelPair) extent(j, nx, ny) else r[j])
    }

    /** c = dysk, b = (obrócony) prostokąt; normalna od dysku do prostokąta */
    private fun circleBox(c: Int, b: Int) {
        val cs = cos(ang[b]); val sn = sin(ang[b])
        val dx0 = x[c] - x[b]
        val dy0 = y[c] - y[b]
        val lx = dx0 * cs + dy0 * sn
        val ly = -dx0 * sn + dy0 * cs
        val qlx = lx.coerceIn(-hw[b], hw[b])
        val qly = ly.coerceIn(-hh[b], hh[b])
        val qx = x[b] + qlx * cs - qly * sn
        val qy = y[b] + qlx * sn + qly * cs
        val dx = x[c] - qx
        val dy = y[c] - qy
        val d2 = dx * dx + dy * dy
        var rad = r[c]
        if (d2 > 1e-6f && shaped(c)) {
            val dd = sqrt(d2)
            rad = extent(c, dx / dd, dy / dd)
        }
        if (d2 > 1e-6f) {
            val m = if (sleepEnabled && (asleep[c] || asleep[b])) 1.5f else 0f
            if (d2 >= (rad + m) * (rad + m)) return
            val d = sqrt(d2)
            if (d >= rad) {
                contacts[c]++; contacts[b]++
                noteSupport(c, -dx / d, -dy / d); noteSupport(b, dx / d, dy / d)
                return
            }
            boxContact(c, b, -dx / d, -dy / d, rad - d, qx, qy)
        } else {
            // środek dysku w środku prostokąta – wypchnij najkrótszą drogą (w układzie prostokąta)
            val dl = lx + hw[b]; val dr = hw[b] - lx; val dt = ly + hh[b]; val db = hh[b] - ly
            val m = min(min(dl, dr), min(dt, db))
            when (m) {
                dl -> boxContact(c, b, cs, sn, dl + rad, x[c], y[c])
                dr -> boxContact(c, b, -cs, -sn, dr + rad, x[c], y[c])
                dt -> boxContact(c, b, -sn, cs, dt + rad, x[c], y[c])
                else -> boxContact(c, b, sn, -cs, db + rad, x[c], y[c])
            }
        }
    }

    /** dwa obrócone prostokąty: SAT na 4 osiach, punkt styku = średnia rogów leżących w drugim prostokącie */
    private fun boxBox(i: Int, j: Int) {
        val ci = cos(ang[i]); val si = sin(ang[i])
        val cj = cos(ang[j]); val sj = sin(ang[j])
        val dx = x[j] - x[i]
        val dy = y[j] - y[i]
        var best = Float.MAX_VALUE
        var bnx = 0f
        var bny = 0f
        for (k in 0 until 4) {
            val ax = when (k) { 0 -> ci; 1 -> -si; 2 -> cj; else -> -sj }
            val ay = when (k) { 0 -> si; 1 -> ci; 2 -> sj; else -> cj }
            val ra = hw[i] * abs(ci * ax + si * ay) + hh[i] * abs(-si * ax + ci * ay)
            val rb = hw[j] * abs(cj * ax + sj * ay) + hh[j] * abs(-sj * ax + cj * ay)
            val dd = dx * ax + dy * ay
            val o = ra + rb - abs(dd)
            if (o <= 0f) return
            if (o < best) {
                best = o
                val sg = if (dd >= 0f) 1f else -1f
                bnx = ax * sg; bny = ay * sg
            }
        }
        var sx = 0f
        var sy = 0f
        var cnt = 0
        fun corners(a: Int, b: Int, ca: Float, sa: Float, cb: Float, sb: Float) {
            for (k in 0 until 4) {
                val ux = if (k and 1 == 0) -1f else 1f
                val uy = if (k < 2) -1f else 1f
                val px = x[a] + ux * hw[a] * ca - uy * hh[a] * sa
                val py = y[a] + ux * hw[a] * sa + uy * hh[a] * ca
                val qx = px - x[b]; val qy = py - y[b]
                if (abs(qx * cb + qy * sb) <= hw[b] + 0.5f && abs(-qx * sb + qy * cb) <= hh[b] + 0.5f) {
                    sx += px; sy += py; cnt++
                }
            }
        }
        corners(i, j, ci, si, cj, sj)
        corners(j, i, cj, sj, ci, si)
        val cpx = if (cnt > 0) sx / cnt else (x[i] + x[j]) * 0.5f
        val cpy = if (cnt > 0) sy / cnt else (y[i] + y[j]) * 0.5f
        boxContact(i, j, bnx, bny, best, cpx, cpy)
    }

    private fun boxContact(i: Int, j: Int, nx: Float, ny: Float, pen: Float, cpx: Float, cpy: Float) {
        if (projecting || sleepEnabled) resolve(i, j, nx, ny, pen, 0f, 0f)
        else resolvePoint(i, j, nx, ny, pen, cpx, cpy)
    }

    /** impuls w punkcie styku (cpx, cpy) z pełnym obrotem obu ciał – prostokąty się przechylają i obracają */
    private fun resolvePoint(i: Int, j: Int, nx: Float, ny: Float, pen: Float, cpx: Float, cpy: Float) {
        contacts[i]++; contacts[j]++
        val imi = if (grabbed[i]) 0f else invM[i]
        val imj = if (grabbed[j]) 0f else invM[j]
        val ims = imi + imj
        if (ims <= 0f) return
        val corr = max(pen - 0.8f, 0f) * 0.6f / ims
        x[i] -= nx * corr * imi; y[i] -= ny * corr * imi
        x[j] += nx * corr * imj; y[j] += ny * corr * imj

        val ii = if (rot(i) && !grabbed[i]) invI[i] else 0f
        val ij = if (rot(j) && !grabbed[j]) invI[j] else 0f
        val rix = cpx - x[i]; val riy = cpy - y[i]
        val rjx = cpx - x[j]; val rjy = cpy - y[j]
        val rvx = (vx[j] - av[j] * rjy) - (vx[i] - av[i] * riy)
        val rvy = (vy[j] + av[j] * rjx) - (vy[i] + av[i] * rix)
        val vn = rvx * nx + rvy * ny
        if (vn >= 0f) return
        if (-vn > impactMin && !grabbed[i] && !grabbed[j] && -vn > impactMax) impactMax = -vn
        noteHit(i, -vn, nx, ny); noteHit(j, -vn, nx, ny)
        val rni = rix * ny - riy * nx
        val rnj = rjx * ny - rjy * nx
        val e = if (-vn > restThreshold * 0.5f) bodyRestitution else 0f
        val jn = -(1f + e) * vn / (ims + ii * rni * rni + ij * rnj * rnj)
        val tX = -ny
        val tY = nx
        val vt = rvx * tX + rvy * tY
        val rti = rix * tY - riy * tX
        val rtj = rjx * tY - rjy * tX
        val maxF = friction * jn
        val jt = (-vt / (ims + ii * rti * rti + ij * rtj * rtj)).coerceIn(-maxF, maxF)
        val px = jn * nx + jt * tX
        val py = jn * ny + jt * tY
        vx[i] -= px * imi; vy[i] -= py * imi
        vx[j] += px * imj; vy[j] += py * imj
        av[i] -= ii * (rix * py - riy * px)
        av[j] += ij * (rjx * py - rjy * px)
    }

    /**
     * Impuls między i a j. n – normalna od i do j, pen – głębokość, ai/aj – ramię obrotu
     * (promień dysku; 0 dla prostokąta).
     */
    private fun resolve(i: Int, j: Int, nx: Float, ny: Float, pen: Float, ai: Float, aj: Float) {
        var si = sleepy(i)
        var sj = sleepy(j)
        if (si && sj) {
            // dwa śpiące: sztywny stos, nic do liczenia
            contacts[i]++; contacts[j]++
            noteSupport(i, nx, ny); noteSupport(j, -nx, -ny)
            return
        }
        if (si || sj) {
            // żywe uderza w śpiące: mocne potrącenie, złapanie albo głębokie wejście budzą; słabe – śpiące jest skałą
            val vn0 = (vx[j] - vx[i]) * nx + (vy[j] - vy[i]) * ny
            val awake = if (si) j else i
            if (-vn0 > wakeSpeed || grabbed[awake] || pen > 3f) {
                if (si) { wakeBody(i); si = false } else { wakeBody(j); sj = false }
            }
        }
        val imi = if (grabbed[i] || si) 0f else invM[i]
        val imj = if (grabbed[j] || sj) 0f else invM[j]
        val ims = imi + imj
        if (ims <= 0f) return

        if (projecting) {
            // twarde rozsunięcie: niższe ciało (dalej wzdłuż grawitacji) jest podporą
            var wi = imi
            var wj = imj
            val atTop = compressFix && (pressed[i] || pressed[j])
            if (ceilMode == 1) {
                // (stary wariant) rozsuwanie po równo przy ściśnięciu
                val squeezed = compressFix && (anyGrab || atTop)
                if (atTop && pen > 1f) { pressed[i] = true; pressed[j] = true }
                if (asymSupport && !squeezed && gx * gx + gy * gy > 1f) {
                    val di = x[i] * gx + y[i] * gy
                    val dj = x[j] * gx + y[j] * gy
                    val eps = 0.25f * sqrt(gx * gx + gy * gy)
                    if (di > dj + eps && wj > 0f) wi = 0f
                    else if (dj > di + eps && wi > 0f) wj = 0f
                }
            } else if (asymSupport && gx * gx + gy * gy > 1f) {
                // podłoga: niższe ciało jest podporą. sufit jak lustrzana podłoga: przy ciałach dociśniętych do sufitu
                // podporą jest wyższe (bliżej sufitu), a odpychane jest niższe – dociśnięcie schodzi w dół po stosie
                val di = x[i] * gx + y[i] * gy
                val dj = x[j] * gx + y[j] * gy
                val eps = 0.25f * sqrt(gx * gx + gy * gy)
                if (atTop && ceilMode == 2) {
                    if (di + eps < dj && wj > 0f) { wi = 0f; if (pen > 1f) pressed[j] = true }
                    else if (dj + eps < di && wi > 0f) { wj = 0f; if (pen > 1f) pressed[i] = true }
                } else {
                    if (di > dj + eps && wj > 0f) wi = 0f
                    else if (dj > di + eps && wi > 0f) wj = 0f
                }
            }
            val ws = wi + wj
            if (ws <= 0f) return
            // usuń prędkość skierowaną w podporę (także przy styku w granicach luzu): zablokowany stos zbiera
            // z grawitacji prędkość w dół, która niewidocznie co krok wciska ikony jedna w drugą i nie daje im zasnąć
            if (killApproach) {
                val rvn = (vx[j] - vx[i]) * nx + (vy[j] - vy[i]) * ny
                if (rvn < 0f) {
                    val jn = -rvn / ws
                    vx[i] -= nx * jn * wi; vy[i] -= ny * jn * wi
                    vx[j] += nx * jn * wj; vy[j] += ny * jn * wj
                }
            }
            val p = pen - 0.5f
            if (p <= 0f) return
            x[i] -= nx * p * wi / ws; y[i] -= ny * p * wi / ws
            x[j] += nx * p * wj / ws; y[j] += ny * p * wj / ws
            return
        }

        contacts[i]++; contacts[j]++
        noteSupport(i, nx, ny); noteSupport(j, -nx, -ny)
        val corr = max(pen - 0.8f, 0f) * 0.6f / ims
        x[i] -= nx * corr * imi; y[i] -= ny * corr * imi
        x[j] += nx * corr * imj; y[j] += ny * corr * imj

        val rvx = vx[j] - vx[i]
        val rvy = vy[j] - vy[i]
        val vn = rvx * nx + rvy * ny
        if (vn >= 0f) return
        if (-vn > impactMin && !grabbed[i] && !grabbed[j] && -vn > impactMax) impactMax = -vn
        noteHit(i, -vn, nx, ny); noteHit(j, -vn, nx, ny)
        // między ikonami próg odbicia niższy – przy słabej grawitacji zderzenia są wolne, a mają być sprężyste
        val e = if (-vn > restThreshold * 0.5f) bodyRestitution else 0f
        val jn = -(1f + e) * vn / ims

        val tX = -ny
        val tY = nx
        val iIi = if (rot(i) && !grabbed[i] && ai > 0f) 2f * invM[i] / (ai * ai) else 0f
        val iIj = if (rot(j) && !grabbed[j] && aj > 0f) 2f * invM[j] / (aj * aj) else 0f
        val vt = rvx * tX + rvy * tY - av[j] * aj - av[i] * ai
        val k = ims + iIi * ai * ai + iIj * aj * aj
        val maxF = friction * jn
        val jt = (-vt / k).coerceIn(-maxF, maxF)

        val px = jn * nx + jt * tX
        val py = jn * ny + jt * tY
        vx[i] -= px * imi; vy[i] -= py * imi
        vx[j] += px * imj; vy[j] += py * imj
        av[i] -= iIi * ai * jt
        av[j] -= iIj * aj * jt
    }

    // ---------------------------------------------------------------- ściany

    private fun solveBounds() {
        val rc = cornerRadius
        for (i in 0 until n) {
            if (ext(i)) continue
            if (grabbed[i]) {
                // wiszący na palcu: bez wpychania środka w ekran (to szarpało i wyrywało go spod palca)
                if (!pinned[i]) clampBody(i)
                continue
            }
            if (isBox(i) && !(sleepEnabled && asleep[i])) {
                boxWalls(i)
                continue
            }
            val ax = ex(i)
            val ay = ey(i)
            val arm = if (isBox(i)) 0f else min(ax, ay)
            if (!isBox(i) && rc > r[i]) corner(i, rc)
            // kropla: każda ściana liczy swój najdalszy punkt obrysu (kształt nie jest symetryczny)
            val sh = shaped(i)
            val minX = left + (if (sh) support(i, -1f, 0f) else ax)
            val maxX = max(minX, right - (if (sh) support(i, 1f, 0f) else ax))
            val minY = top + (if (sh) support(i, 0f, -1f) else ay)
            val maxY = max(minY, bottom - (if (sh) support(i, 0f, 1f) else ay))
            if (sleepEnabled && asleep[i]) {
                // śpiące przy ścianie: tylko styk (podparcie), bez ruchu
                if (x[i] < minX + 1.5f) { contacts[i]++; noteSupport(i, -1f, 0f) }
                if (x[i] > maxX - 1.5f) { contacts[i]++; noteSupport(i, 1f, 0f) }
                if (y[i] < minY + 1.5f) { contacts[i]++; noteSupport(i, 0f, -1f) }
                if (y[i] > maxY - 1.5f) { contacts[i]++; noteSupport(i, 0f, 1f) }
                continue
            }
            if (x[i] < minX) wall(i, 1f, 0f, minX - x[i], arm)
            if (x[i] > maxX) wall(i, -1f, 0f, x[i] - maxX, arm)
            if (y[i] < minY) wall(i, 0f, 1f, minY - y[i], arm)
            if (y[i] > maxY) wall(i, 0f, -1f, y[i] - maxY, arm)
        }
    }

    /** ściany dla (obróconego) prostokąta: styk w każdym rogu, który wyszedł poza kosz */
    private fun boxWalls(i: Int) {
        for (k in 0 until 4) {
            val c = cos(ang[i]); val s = sin(ang[i])
            val ux = if (k and 1 == 0) -1f else 1f
            val uy = if (k < 2) -1f else 1f
            val cx = x[i] + ux * hw[i] * c - uy * hh[i] * s
            val cy = y[i] + ux * hw[i] * s + uy * hh[i] * c
            if (cx < left) wallPoint(i, 1f, 0f, left - cx, cx, cy)
            else if (cx > right) wallPoint(i, -1f, 0f, cx - right, cx, cy)
            if (cy < top) wallPoint(i, 0f, 1f, top - cy, cx, cy)
            else if (cy > bottom) wallPoint(i, 0f, -1f, cy - bottom, cx, cy)
        }
        // obrys większy niż kosz (np. ogromny widżet) – przynajmniej środek w środku
        clampBody(i)
    }

    private fun wallPoint(i: Int, nx: Float, ny: Float, pen: Float, cpx: Float, cpy: Float) {
        x[i] += nx * pen
        y[i] += ny * pen
        contacts[i]++
        noteSupport(i, -nx, -ny)
        val im = invM[i]
        val ii = if (rot(i)) invI[i] else 0f
        val rx = cpx - x[i]
        val ry = cpy - y[i]
        val vcx = vx[i] - av[i] * ry
        val vcy = vy[i] + av[i] * rx
        val vn = vcx * nx + vcy * ny
        if (vn >= 0f) return
        // trzymane palcem i wciskane w ścianę: bez wibracji i bez „uderzeń” co klatkę
        if (!grabbed[i]) {
            if (-vn > impactMin && -vn > impactMax) impactMax = -vn
            noteHit(i, -vn, nx, ny)
        }
        val e = if (-vn > restThreshold) restitution else 0f
        val rn = rx * ny - ry * nx
        val jn = -(1f + e) * vn / (im + ii * rn * rn)
        val tX = -ny
        val tY = nx
        val vt = vcx * tX + vcy * tY
        val rt = rx * tY - ry * tX
        val maxF = friction * 0.5f * jn
        val jt = (-vt / (im + ii * rt * rt)).coerceIn(-maxF, maxF)
        val px = jn * nx + jt * tX
        val py = jn * ny + jt * tY
        vx[i] += px * im; vy[i] += py * im
        av[i] += ii * (rx * py - ry * px)
    }

    private fun corner(i: Int, rc: Float) {
        val px = x[i]
        val py = y[i]
        val ccx = when {
            px < rc -> rc
            px > screenW - rc -> screenW - rc
            else -> return
        }
        val ccy = when {
            py < rc -> rc
            py > screenH - rc -> screenH - rc
            else -> return
        }
        val dx = px - ccx
        val dy = py - ccy
        val d = sqrt(dx * dx + dy * dy)
        val lim = rc - r[i]
        if (d > lim && d > 1e-3f) wall(i, -dx / d, -dy / d, d - lim, r[i])
    }

    private fun wall(i: Int, nx: Float, ny: Float, pen: Float, arm: Float) {
        x[i] += nx * pen
        y[i] += ny * pen
        contacts[i]++
        noteSupport(i, -nx, -ny)
        val vn = vx[i] * nx + vy[i] * ny
        if (vn >= 0f) return
        // trzymane palcem i wciskane w ścianę: bez wibracji i bez „uderzeń” co klatkę
        if (!grabbed[i]) {
            if (-vn > impactMin && -vn > impactMax) impactMax = -vn
            noteHit(i, -vn, nx, ny)
        }
        val e = if (-vn > restThreshold) restitution else 0f
        val jn = -(1f + e) * vn
        val tX = -ny
        val tY = nx
        val iI = if (rot(i) && arm > 0f) 2f / (arm * arm) else 0f
        val vt = vx[i] * tX + vy[i] * tY - av[i] * arm
        val k = 1f + iI * arm * arm
        // ściany są śliskie: napór stosu dociskał ikony do boku, a tarcie trzymało je w słupku nad stosem
        val maxF = friction * 0.12f * jn
        val jt = (-vt / k).coerceIn(-maxF, maxF)
        vx[i] += jn * nx + jt * tX
        vy[i] += jn * ny + jt * tY
        av[i] -= iI * arm * jt
    }
}
