package pl.gravity.launcher

import android.content.Context
import android.view.Choreographer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Pętla symulacji zsynchronizowana z vsync ekranu (Choreographer: 60/90/120 Hz).
 * Działa tylko gdy [live] i coś się rusza – gdy wszystko leży, zatrzymuje się całkowicie
 * (zero klatek, zero żyroskopu), a obudzić ją może dotyk albo przechył (tani akcelerometr).
 */
class Simulation(ctx: Context, private val sensors: SensorHub, private val name: String) :
    Choreographer.FrameCallback, SensorHub.Client {

    interface Listener {
        /** przed krokiem fizyki (np. animacje promieni) */
        fun onBeforeStep(dt: Float) {}
        /** po kroku – odśwież widok */
        fun onSimFrame()
        /** coś jeszcze animuje -> nie usypiaj */
        fun isSimBusy(): Boolean = false
    }

    val world = PhysicsWorld()
    /** ikony jak żelki (spłaszczenie przy uderzeniu, wydłużenie w locie, rozciąganie palcami) */
    val squish: Squish
    /** organiczna galaretka ikon i tryb wody (kształt kropli w fizyce) */
    val slime: Slime
    /** woda bez rdzenia (miękkie krople) */
    val soft: SoftWater
    var listener: Listener? = null
    var onActiveChanged: ((Boolean) -> Unit)? = null
    /**
     * Wszystko już tylko powoli dojeżdża do spoczynku (nikt nie trzyma, telefon nieruchomy): wystarczy zwykłe
     * odświeżanie ekranu (60 Hz) – połowa kroków fizyki i klatek w długim ogonie uspokajania się kropli
     */
    var calm = false
        private set
    var onCalmChanged: ((Boolean) -> Unit)? = null
    private var calmT = 0f

    var gravityStrength = 1f
    /** siła reakcji na ruch telefonu (szarpnięcia, obrót w płaszczyźnie ekranu); 1 = pełna fizyka, 0 = brak */
    var motionStrength = 1f
    var shakeGain = 1f

    var live = false
        private set
    var running = false
        private set
    override val sensorLive get() = live
    override val sensorRunning get() = running

    private val density = ctx.resources.displayMetrics.density
    private val appCtx: Context = ctx.applicationContext
    private val basePpm: Float = run {
        val dm = ctx.resources.displayMetrics
        val dpi = if (dm.ydpi in 120f..900f) dm.ydpi else dm.densityDpi.toFloat()
        dpi / 0.0254f * 0.3f
    }
    private val choreographer = Choreographer.getInstance()
    private var lastFrameNs = 0L
    private var checkTimer = 0f
    private var checkX = FloatArray(0)
    private var checkY = FloatArray(0)

    init {
        squish = Squish(world, density)
        slime = Slime(world, density)
        soft = SoftWater(world, density)
        slime.soft = soft
        sensors.register(this)
    }

    fun setLive(v: Boolean) {
        if (live == v) return
        live = v
        if (v) {
            sensors.refresh()
            wake()
        } else {
            stop()
            sensors.refresh()
        }
    }

    fun wake() {
        if (!live || running || world.n == 0) return
        running = true
        runFor = 0f
        lastFrameNs = 0L
        resetSleepCheck()
        sensors.refresh()
        choreographer.postFrameCallback(this)
        onActiveChanged?.invoke(true)
    }

    private fun setCalm(v: Boolean) {
        calmT = 0f
        if (calm == v) return
        calm = v
        onCalmChanged?.invoke(v)
    }

    /** wolno = najszybsze ciało poniżej ~[CALM_V] dp/s przez chwilę; z powrotem szybko od razu powyżej [FAST_V] */
    private fun updateCalm(dt: Float) {
        val w = world
        var v2 = 0f
        var held = false
        for (i in 0 until w.n) {
            if (w.grabbed[i]) held = true
            val spin = w.av[i] * w.r[i]
            val s = w.vx[i] * w.vx[i] + w.vy[i] * w.vy[i] + spin * spin
            if (s > v2) v2 = s
        }
        val v = sqrt(v2) / density
        val shaken = len(sensors.linear) > 0.8f || len(sensors.omega) > 0.4f
        val fast = held || shaken || squish.busy || v > FAST_V
        if (calm) {
            if (fast) setCalm(false)
        } else if (!fast && v < CALM_V) {
            calmT += dt
            if (calmT >= 0.25f) setCalm(true)
        } else calmT = 0f
    }

    fun stop() {
        if (!running) return
        setCalm(false)
        running = false
        choreographer.removeFrameCallback(this)
        sensors.refresh()
        onActiveChanged?.invoke(false)
    }

    override fun onWakeMotion() = wake()

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (lastFrameNs == 0L) 1f / 120f else ((frameTimeNanos - lastFrameNs) / 1e9f).coerceIn(0.0005f, 1f / 30f)
        lastFrameNs = frameTimeNanos
        listener?.onBeforeStep(dt)
        feedInputs()
        world.impactMin = 320f * density
        // przy 60 Hz (spokojne dojeżdżanie) dwa kroki po pół klatki: fizyka taka sama jak przy 120 Hz,
        // oszczędza się tylko ekran i rysowanie – dłuższy krok zmieniał zachowanie kropli
        val steps = if (dt > 1f / 90f) 2 else 1
        repeat(steps) {
            world.step(dt / steps)
            soft.step(dt / steps)
        }
        if (world.impactMax > 0f) {
            // 0 przy progu, 1 przy mocnym rzucie
            Haptics.impact(appCtx, ((world.impactMax - world.impactMin) / (2200f * density)).coerceIn(0f, 1f))
            world.impactMax = 0f
        }
        slime.update(dt)        // przed Squish – ten zeruje odczyty uderzeń
        squish.update(dt)
        listener?.onSimFrame()
        updateCalm(dt)
        if (checkSleep(dt)) stop() else choreographer.postFrameCallback(this)
    }

    private fun dead(v: Float, z: Float) = if (abs(v) <= z) 0f else v - Math.signum(v) * z

    private fun feedInputs() {
        val w = world
        val ppm = basePpm
        w.pxPerMeter = ppm
        val k = ppm * gravityStrength
        val g = sensors.gravity
        // odczyt czujnika wskazuje "w górę"; ciała przyspieszają przeciwnie. ekran: x bez zmian, y odwrócone
        w.gx = -g[0] * k
        w.gy = g[1] * k
        // docisk do szyby (tarcie) zawsze dodatni – także przy ujemnej grawitacji
        w.gz = abs(g[2] * k)
        // reakcja na ruch telefonu – osobny suwak (przy delikatnej grawitacji pełna siła szarpnięć „rzuca” ikonami)
        val motion = motionStrength
        val la = sensors.linear
        val m = sqrt(la[0] * la[0] + la[1] * la[1] + la[2] * la[2])
        val f = if (m > 0.35f) (m - 0.35f) / m else 0f
        w.shakeX = -la[0] * f * ppm * shakeGain * motion
        w.shakeY = la[1] * f * ppm * shakeGain * motion
        w.motionGain = motion
        // przechył w przód/tył i na boki: obrót jest wokół nadgarstka, nie środka ekranu – siła odśrodkowa
        // z tych osi byłaby sztuczna, więc liczy się tylko obrót w płaszczyźnie ekranu (oś z)
        w.omega[0] = 0f; w.omega[1] = 0f
        w.alpha[0] = 0f; w.alpha[1] = 0f
        w.omega[2] = dead(sensors.omega[2], 0.06f)
        w.alpha[2] = dead(sensors.alpha[2], 1.5f)
        w.restThreshold = max(70f * density, hypot(w.gx, w.gy) / 480f * 2.5f)
        // stos (gdy śpi) budzi dopiero zmiana przechyłu o ok. 6° pełnej grawitacji
        w.wakeAccel = 0.1f * android.hardware.SensorManager.GRAVITY_EARTH * k
        w.maxSpeed = 9000f * density
    }

    /** jak długo pętla działa bez przerwy (diagnostyka „nie zasypia”) */
    private var runFor = 0f
    private var lastResets = 0
    private var lastUntangles = 0

    fun resetSleepCheck() {
        checkTimer = 0f
        checkX = world.x.copyOf(world.n)
        checkY = world.y.copyOf(world.n)
    }

    private fun checkSleep(dt: Float): Boolean {
        val w = world
        var grabbed = false
        for (i in 0 until w.n) if (w.grabbed[i]) {
            grabbed = true
            break
        }
        if (grabbed || squish.busy || listener?.isSimBusy() == true) {
            val before = runFor
            runFor += dt
            if (runFor > 8f && (runFor % 2f) < (before % 2f) && !grabbed)
                android.util.Log.d("GravitySim", "$name nie śpi %.0fs: squish.busy=%b listener.busy=%b".format(runFor, squish.busy, listener?.isSimBusy() == true))
            checkTimer = 0f
            calmWindows = 0
            return false
        }
        checkTimer += dt
        if (checkTimer < 0.4f) return false
        if (checkX.size != w.n) {
            resetSleepCheck()
            return false
        }
        var maxD = 0f
        var maxAv = 0f
        for (i in 0 until w.n) {
            val d = abs(w.x[i] - checkX[i]) + abs(w.y[i] - checkY[i])
            if (d > maxD) maxD = d
            val a = abs(w.av[i])
            if (a > maxAv) maxAv = a
        }
        resetSleepCheck()
        if (soft.resets != lastResets || soft.untangles != lastUntangles) {
            android.util.Log.d("GravitySim", "$name: kropla odbudowana ${soft.resets - lastResets}×, rozplątana ${soft.untangles - lastUntangles}× (maxD=%.1fdp)".format(maxD / density))
            lastResets = soft.resets; lastUntangles = soft.untangles
        }
        val calm = len(sensors.linear) < 0.8f && len(sensors.omega) < 0.4f
        runFor += 0.4f
        if (runFor > 8f) android.util.Log.d("GravitySim", "$name nie śpi %.0fs: maxD=%.1fdp maxAv=%.2f calm=%b lin=%.2f omg=%.2f soft.busy=%b slime.busy=%b g=(%.0f,%.0f,%.0f) 60Hz=%b"
            .format(runFor, maxD / density, maxAv, calm, len(sensors.linear), len(sensors.omega), soft.busy, slime.busy, w.gx, w.gy, w.gz, this.calm))
        val still = maxD < 2f * density
        // woda bez rdzenia potrafi bardzo powoli pełznąć (kałuże dopasowują się do siebie) – taki ruch też usypia,
        // tylko po dłuższej chwili (inaczej pulpit nie zasypiał wcale)
        val slow = soft.enabled && maxD < 5f * density
        if ((still || slow) && maxAv < 0.6f && calm) {
            // kształty jeszcze drgają – daj im chwilę; jeśli ciała dalej stoją, dociągnij je i uśpij
            if ((slime.busy || soft.busy || !still) && ++calmWindows < (if (still) 3 else 6)) return false
            if (slime.busy) slime.settle()
            calmWindows = 0
            w.stopAll()
            soft.stopAll()
            return true
        }
        calmWindows = 0
        return false
    }

    private var calmWindows = 0

    private companion object {
        const val CALM_V = 120f
        const val FAST_V = 300f
    }

    private fun len(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])

    override fun toString() = "Simulation($name)"
}
