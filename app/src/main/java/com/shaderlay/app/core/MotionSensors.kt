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
import kotlin.math.exp

/**
 * Feeds the accelerometer and gyroscope to shaders that react to tilt (glare, sunlight shimmer).
 *
 * Readings are turned into screen space (x right, y up, z out of the screen) using the
 * display's current rotation, so tilt follows what the player sees even on handhelds whose
 * panel is mounted sideways. The rest pose drifts slowly toward how the device is being held,
 * so shaders measure tilt from a natural grip rather than from lying flat; [recenter] snaps it.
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
                if (!hasRest) {
                    v.copyInto(rest)
                    hasRest = true
                } else {
                    val dt = (event.timestamp - lastAccelNs).coerceIn(0, 200_000_000) / 1e9f
                    val k = 1f - exp(-dt / REST_SECONDS)
                    for (i in 0..2) rest[i] += (v[i] - rest[i]) * k
                }
                lastAccelNs = event.timestamp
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

    /** Device axes to screen axes for the current display rotation. */
    private fun toScreen(d: FloatArray): FloatArray = when (display.rotation) {
        Surface.ROTATION_90 -> floatArrayOf(-d[1], d[0], d[2])
        Surface.ROTATION_180 -> floatArrayOf(-d[0], -d[1], d[2])
        Surface.ROTATION_270 -> floatArrayOf(d[1], -d[0], d[2])
        else -> floatArrayOf(d[0], d[1], d[2])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        /** How long the rest pose takes to settle on a new grip. */
        const val REST_SECONDS = 6f
        const val PUSH_NS = 15_000_000L
    }
}
