package com.shaderlay.app.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import com.shaderlay.app.engine.NativeEngine
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.sqrt

/** How the neutral ("level") position for tilt shaders is chosen. */
enum class NeutralMode(val key: String, val label: String) {
    /** Fixed, but re-levels after a posture change (held still, far from neutral). */
    Auto("auto", "Auto"),

    /** Only changes on Recenter. */
    Fixed("fixed", "Fixed"),

    /** Eases toward how the device is being held. */
    Follow("follow", "Follow grip");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Auto
    }
}

/**
 * Feeds the accelerometer and gyroscope to shaders that react to tilt (glare, sunlight shimmer).
 *
 * Readings are turned into screen space (x right, y up, z out of the screen) using the
 * display's current rotation, so tilt follows what the player sees even on handhelds whose
 * panel is mounted sideways.
 *
 * Shaders get the raw reading (tilt from lying flat) and a neutral reading (tilt from how the
 * player holds the device). Only the neutral reading depends on [mode].
 */
class MotionSensors(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val accelSensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val accel = FloatArray(3)
    private val gyro = FloatArray(3)
    private val rest = FloatArray(3)
    private var hasRest = false
    private var lastAccelNs = 0L
    private var lastPushNs = 0L
    private val out = FloatArray(9)

    // Auto mode: a new posture is a direction held still, far from neutral, for a while.
    private val postureDir = FloatArray(3)
    private var postureSinceNs = 0L
    private var relevel: FloatArray? = null

    var mode: NeutralMode = NeutralMode.Auto
    var running = false
        private set

    val available: Boolean get() = accelSensor != null

    fun start() {
        if (running || accelSensor == null) return
        running = true
        hasRest = false
        manager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME)
        gyroSensor?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        if (!running) return
        running = false
        manager.unregisterListener(this)
        out.fill(0f)
        NativeEngine.nativeSetSensors(out)
    }

    /** Take the current grip as level. */
    fun recenter() {
        hasRest = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = toScreen(event.values)
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                v.copyInto(accel)
                val dt = (event.timestamp - lastAccelNs).coerceIn(0, 200_000_000) / 1e9f
                lastAccelNs = event.timestamp
                if (!hasRest) {
                    v.copyInto(rest)
                    hasRest = true
                    relevel = null
                    postureSinceNs = 0L
                } else {
                    updateRest(v, dt, event.timestamp)
                }
            }
            Sensor.TYPE_GYROSCOPE -> v.copyInto(gyro)
        }
        if (event.timestamp - lastPushNs >= PUSH_NS) {
            lastPushNs = event.timestamp
            accel.copyInto(out, 0)
            gyro.copyInto(out, 3)
            rest.copyInto(out, 6)
            NativeEngine.nativeSetSensors(out)
        }
    }

    private fun updateRest(v: FloatArray, dt: Float, now: Long) {
        when (mode) {
            NeutralMode.Fixed -> Unit
            NeutralMode.Follow -> ease(rest, v, dt, FOLLOW_SECONDS)
            NeutralMode.Auto -> {
                relevel?.let { target ->
                    ease(rest, target, dt, RELEVEL_SECONDS)
                    if (angle(rest, target) < 1f) relevel = null
                    return
                }
                val still = sqrt(gyro[0] * gyro[0] + gyro[1] * gyro[1] + gyro[2] * gyro[2]) < STILL_RAD_PER_S
                val far = angle(v, rest) > POSTURE_DEGREES
                when {
                    !still || !far -> postureSinceNs = 0L
                    postureSinceNs == 0L || angle(v, postureDir) > STEADY_DEGREES -> {
                        v.copyInto(postureDir)
                        postureSinceNs = now
                    }
                    now - postureSinceNs >= POSTURE_HOLD_NS -> {
                        relevel = v.copyOf()
                        postureSinceNs = 0L
                    }
                }
            }
        }
    }

    private fun ease(value: FloatArray, target: FloatArray, dt: Float, seconds: Float) {
        val k = 1f - exp(-dt / seconds)
        for (i in 0..2) value[i] += (target[i] - value[i]) * k
    }

    /** Angle between two vectors, in degrees. */
    private fun angle(a: FloatArray, b: FloatArray): Float {
        val la = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        val lb = sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
        if (la < 0.01f || lb < 0.01f) return 0f
        val dot = ((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (la * lb)).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(dot).toDouble()).toFloat()
    }

    /** Device axes to screen axes for the current display rotation. */
    private fun toScreen(d: FloatArray): FloatArray = when (display.rotation) {
        Surface.ROTATION_90 -> floatArrayOf(-d[1], d[0], d[2])
        Surface.ROTATION_180 -> floatArrayOf(-d[0], -d[1], d[2])
        Surface.ROTATION_270 -> floatArrayOf(d[1], -d[0], d[2])
        else -> floatArrayOf(d[0], d[1], d[2])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        /** Follow grip: how long the neutral position takes to settle on a new grip. */
        const val FOLLOW_SECONDS = 8f

        /** Auto: how far from neutral, how still, and for how long counts as a new posture. */
        const val POSTURE_DEGREES = 25f
        const val STEADY_DEGREES = 6f
        const val STILL_RAD_PER_S = 0.25f
        const val POSTURE_HOLD_NS = 3_000_000_000L
        const val RELEVEL_SECONDS = 0.25f

        const val PUSH_NS = 15_000_000L
    }
}
