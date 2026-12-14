package pl.gravity.launcher

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Czujniki rejestrowane tylko wtedy, gdy są potrzebne:
 *  - żadna symulacja nie jest widoczna (blokada, aplikacja, zgaszony ekran, pulpit bez trybu
 *    grawitacji, zamknięta szuflada): NIC
 *  - symulacja widoczna, ale wszystko leży: tylko akcelerometr ~15 Hz (wykrywa przechył/potrząśnięcie)
 *  - symulacja trwa: grawitacja + przyspieszenie liniowe + żyroskop
 */
class SensorHub(ctx: Context) : SensorEventListener {

    interface Client {
        val sensorLive: Boolean
        val sensorRunning: Boolean
        fun onWakeMotion()
    }

    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val linSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val gravity = floatArrayOf(0f, SensorManager.GRAVITY_EARTH, 0f)
    val linear = FloatArray(3)
    val omega = FloatArray(3)
    val alpha = FloatArray(3)

    private val clients = LinkedHashSet<Client>()
    private var accelPeriod = NONE
    private var fusedOn = false
    private var wakeArmed = false

    private val lp = floatArrayOf(0f, SensorManager.GRAVITY_EARTH, 0f)
    private var lpInit = false
    private var lastAccelNs = 0L
    private val restG = FloatArray(3)
    private var lastGyroNs = 0L
    private val prevOmega = FloatArray(3)
    private var lastSummary = ""

    fun register(c: Client) {
        clients += c
    }

    fun unregister(c: Client) {
        clients -= c
        refresh()
    }

    fun refresh() {
        var anyLive = false
        var anyRunning = false
        var anyResting = false
        for (c in clients) {
            if (!c.sensorLive) continue
            anyLive = true
            if (c.sensorRunning) anyRunning = true else anyResting = true
        }
        val wantAccel = when {
            !anyLive || accel == null -> NONE
            anyRunning && (gravSensor == null || linSensor == null) -> FAST_US
            anyResting -> SLOW_US
            else -> NONE
        }
        if (wantAccel != accelPeriod) {
            if (accelPeriod != NONE) sm.unregisterListener(this, accel)
            if (wantAccel != NONE) {
                lpInit = false
                sm.registerListener(this, accel, wantAccel)
            }
            accelPeriod = wantAccel
        }
        if (anyRunning != fusedOn) {
            if (anyRunning) {
                gravSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
                linSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
                gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
                lastGyroNs = 0L
            } else {
                gravSensor?.let { sm.unregisterListener(this, it) }
                linSensor?.let { sm.unregisterListener(this, it) }
                gyro?.let { sm.unregisterListener(this, it) }
                linear.fill(0f); omega.fill(0f); alpha.fill(0f)
            }
            fusedOn = anyRunning
        }
        val wantArm = anyResting && accelPeriod != NONE
        if (wantArm && !wakeArmed) gravity.copyInto(restG)
        wakeArmed = wantArm
        val summary = "accel=${if (accelPeriod == NONE) "off" else "${accelPeriod}us"} fused=$fusedOn armed=$wakeArmed"
        if (summary != lastSummary) {
            lastSummary = summary
            Log.d(TAG, "czujniki: $summary")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> onAccel(e.timestamp, v[0], v[1], v[2])
            Sensor.TYPE_GRAVITY -> {
                gravity[0] = v[0]; gravity[1] = v[1]; gravity[2] = v[2]
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                linear[0] = v[0]; linear[1] = v[1]; linear[2] = v[2]
            }
            Sensor.TYPE_GYROSCOPE -> {
                val t = e.timestamp
                if (lastGyroNs != 0L) {
                    val dt = (t - lastGyroNs) / 1e9f
                    if (dt > 0.0005f && dt < 0.2f) {
                        for (k in 0..2) {
                            val a = (v[k] - prevOmega[k]) / dt
                            alpha[k] += (a - alpha[k]) * 0.3f
                        }
                    }
                }
                lastGyroNs = t
                for (k in 0..2) {
                    prevOmega[k] = v[k]
                    omega[k] = v[k]
                }
            }
        }
    }

    private fun onAccel(t: Long, ax: Float, ay: Float, az: Float) {
        if (!lpInit) {
            lp[0] = ax; lp[1] = ay; lp[2] = az
            lpInit = true
            lastAccelNs = t
            return
        }
        val dt = ((t - lastAccelNs) / 1e9f).coerceIn(0.001f, 0.2f)
        lastAccelNs = t
        val k = dt / (0.18f + dt)
        lp[0] += (ax - lp[0]) * k
        lp[1] += (ay - lp[1]) * k
        lp[2] += (az - lp[2]) * k
        val hx = ax - lp[0]
        val hy = ay - lp[1]
        val hz = az - lp[2]
        if (!fusedOn || gravSensor == null) lp.copyInto(gravity)
        if (fusedOn && linSensor == null) {
            linear[0] = hx; linear[1] = hy; linear[2] = hz
        }
        if (wakeArmed) {
            val mag = sqrt(hx * hx + hy * hy + hz * hz)
            if (angle(lp, restG) > WAKE_ANGLE || mag > WAKE_JOLT) {
                wakeArmed = false
                for (c in clients.toList()) if (c.sensorLive && !c.sensorRunning) c.onWakeMotion()
            }
        }
    }

    private fun angle(a: FloatArray, b: FloatArray): Float {
        val la = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        val lb = sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
        if (la < 1e-3f || lb < 1e-3f) return 0f
        val c = ((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (la * lb)).coerceIn(-1f, 1f)
        return acos(c)
    }

    companion object {
        private const val TAG = "GravitySensors"
        private const val NONE = -1
        private const val FAST_US = 10_000
        private const val SLOW_US = 66_000
        private const val WAKE_ANGLE = 0.09f
        private const val WAKE_JOLT = 2.2f
    }
}
