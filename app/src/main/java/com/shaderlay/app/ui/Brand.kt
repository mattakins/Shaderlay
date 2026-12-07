package com.shaderlay.app.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.provider.Settings
import android.view.Surface
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shaderlay.app.core.AppIcon
import com.shaderlay.app.core.IconColor
import kotlin.math.sqrt

/** How far the "S" moves at full tilt, as a fraction of the logo's size. */
private const val FOREGROUND_TRAVEL = 0.035f

/** The glass moves the other way, by this much of the "S"'s offset. */
private const val BACKGROUND_RATIO = 0.5f

/** Tilt (in units of gravity along the screen) that gives full travel. */
private const val FULL_TILT = 0.35f

/**
 * The app icon as a two-layer logo: the CRT glass and the "S" shift against each other as the
 * device tilts. It centers on however the device is held and drifts back there when it rests.
 * Static when the system's "remove animations" setting is on.
 */
@Composable
fun TiltLogo(color: IconColor, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tilt = remember { TiltState() }
    val animate = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    if (animate) {
        // Only listen while the screen is in front.
        LifecycleResumeEffect(Unit) {
            val stop = tilt.start(context)
            onPauseOrDispose { stop() }
        }
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).semantics { contentDescription = "Shaderlay" },
    ) {
        Crossfade(color, label = "logo") { c ->
            Box(Modifier.fillMaxSize()) {
                Image(
                    painterResource(c.logoBackground),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        // Slightly larger so its edges never show as it moves.
                        val travel = this.size.width * FOREGROUND_TRAVEL * BACKGROUND_RATIO
                        scaleX = 1f + 2.5f * FOREGROUND_TRAVEL * BACKGROUND_RATIO
                        scaleY = scaleX
                        translationX = -tilt.x * travel
                        translationY = -tilt.y * travel
                    },
                )
                Image(
                    painterResource(c.logoForeground),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        val travel = this.size.width * FOREGROUND_TRAVEL
                        translationX = tilt.x * travel
                        translationY = tilt.y * travel
                    },
                )
            }
        }
    }
}

/**
 * Screen-space tilt in -1..1 from the device's gravity, relative to a rest pose that slowly
 * follows how the device is held. UI only: separate from the sensors that feed the shaders.
 */
private class TiltState : SensorEventListener {
    var x by mutableStateOf(0f)
        private set
    var y by mutableStateOf(0f)
        private set

    private var display: android.view.Display? = null
    private var rest: FloatArray? = null
    private var lastNs = 0L
    private val matrix = FloatArray(9)

    fun start(context: Context): () -> Unit {
        val sm = context.getSystemService(SensorManager::class.java) ?: return {}
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return {}
        display = context.display
        rest = null
        lastNs = 0L
        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        return { sm.unregisterListener(this) }
    }

    override fun onSensorChanged(e: SensorEvent) {
        // Gravity in device coordinates (x right, y up in the natural orientation), unit length.
        val g = if (e.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(matrix, e.values)
            floatArrayOf(matrix[6], matrix[7], matrix[8])
        } else {
            val n = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
            if (n < 1e-3f) return
            floatArrayOf(e.values[0] / n, e.values[1] / n, e.values[2] / n)
        }
        // Into screen coordinates for the current rotation.
        val (sx, sy) = when (display?.rotation) {
            Surface.ROTATION_90 -> -g[1] to g[0]
            Surface.ROTATION_180 -> -g[0] to -g[1]
            Surface.ROTATION_270 -> g[1] to -g[0]
            else -> g[0] to g[1]
        }
        val dt = if (lastNs == 0L) 0f else ((e.timestamp - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = e.timestamp
        val r = rest ?: floatArrayOf(sx, sy).also { rest = it }
        // The rest pose catches up over a few seconds, so the logo recenters on the new grip.
        val follow = (dt / 3f).coerceAtMost(1f)
        r[0] += (sx - r[0]) * follow
        r[1] += (sy - r[1]) * follow
        // Tilting right (gravity toward the left edge) moves the "S" right; down moves it down.
        val tx = (-(sx - r[0]) / FULL_TILT).coerceIn(-1f, 1f)
        val ty = ((sy - r[1]) / FULL_TILT).coerceIn(-1f, 1f)
        // Low-pass, so sensor noise doesn't make the logo shimmer.
        val smooth = (dt / 0.12f).coerceAtMost(1f)
        x += (tx - x) * smooth
        y += (ty - y) * smooth
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/** A row of the four launcher icon colors; the selected one is ringed. */
@Composable
fun IconPicker(selected: IconColor, onSelect: (IconColor) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().widthIn(max = 360.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IconColor.entries.forEach { c ->
                val on = c == selected
                val ring by animateColorAsState(if (on) Ink.text else Ink.ground, label = "ring")
                val pad by animateDpAsState(if (on) 4.dp else 0.dp, label = "pad")
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier.widthIn(max = 64.dp).fillMaxWidth().aspectRatio(1f)
                            .focusRing(RoundedCornerShape(18.dp))
                            .clip(RoundedCornerShape(18.dp))
                            .border(2.dp, ring, RoundedCornerShape(18.dp))
                            .clickable(role = Role.RadioButton) { onSelect(c) }
                            .semantics { this.selected = on }
                            .padding(pad),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))) {
                            Image(painterResource(c.logoBackground), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Image(painterResource(c.logoForeground), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                    }
                    val label by animateColorAsState(if (on) Ink.text else Ink.muted, label = "label")
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(c.label, style = Type.small.copy(color = label), maxLines = 1)
                        if (c.phosphor != null) Text(c.phosphor, style = Type.small.copy(color = Ink.faint), maxLines = 1)
                    }
                }
            }
        }
        Text(
            "Some launchers move or remove the home-screen shortcut when the icon changes, and it can take a few seconds to update.",
            style = Type.small,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The icon picker bound to the saved choice. */
@Composable
fun AppIconSetting() {
    val context = LocalContext.current
    val current by AppIcon.current.collectAsStateWithLifecycle()
    IconPicker(current) { AppIcon.select(context.applicationContext, it) }
}
