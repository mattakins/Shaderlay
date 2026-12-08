package com.shaderlay.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shaderlay.app.core.AppIcon

/** Share of the power-on animation spent drawing the bright line before the picture opens. */
private const val LINE = 0.3f

/**
 * The on/off switch for shading. Its knob is a small CRT: switching on, it slides over, draws a
 * bright line and opens into a lit screen; switching off, the picture collapses back to a line
 * and a dot, like an old set powering down.
 */
@Composable
fun PowerToggle(
    on: Boolean,
    starting: Boolean,
    enabled: Boolean,
    compact: Boolean,
    /** Shading is on but paused by the shortcut or the notification: the picture dims. */
    paused: Boolean = false,
    onToggle: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val lit = on || starting
    val slide by animateFloatAsState(
        if (lit) 1f else 0f,
        spring(dampingRatio = 0.55f, stiffness = 380f),
        label = "slide",
    )
    // 0 = dark, LINE = the bright line, 1 = the full picture.
    val tube = remember { Animatable(if (on) 1f else 0f) }
    LaunchedEffect(on, starting) {
        when {
            on -> tube.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
            starting -> tube.animateTo(LINE, tween(240))
            else -> tube.animateTo(0f, tween(360, easing = FastOutLinearInEasing))
        }
    }
    val flicker = if (starting) {
        rememberInfiniteTransition(label = "flicker").animateFloat(
            0.35f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "f",
        ).value
    } else {
        1f
    }
    // Lit in the launcher icon's color.
    val hue = AppIcon.current.collectAsStateWithLifecycle().value.hue
    val hueDim = lerp(Ink.ground, hue, 0.16f)
    // The gray track stays in both states, so the switch keeps its size and place. Off, the
    // whole switch is outlined in the icon's color, asking to be turned on; on, the lit screen
    // inside says it all.
    val outline by animateColorAsState(if (lit) hue.copy(alpha = 0f) else hue.copy(alpha = 0.8f), label = "outline")
    val rim by animateColorAsState(if (lit) hue.copy(alpha = 0.55f) else Ink.control, label = "rim")
    val dim by animateFloatAsState(if (enabled) 1f else 0.4f, label = "dim")
    val label = when {
        starting -> "Starting"
        on && paused -> "Paused"
        on -> "On"
        else -> "Off"
    }
    // Paused, the little screen stays on but dims, like a set left on with nothing playing.
    val glow by animateFloatAsState(if (on && paused) 0.35f else 1f, tween(300), label = "glow")
    val labelStyle = Type.bodyMedium
    Row(Modifier.alpha(dim), verticalAlignment = Alignment.CenterVertically) {
        // Sized to the longest label and aligned to the switch, so changing it moves nothing.
        Box(contentAlignment = Alignment.CenterEnd) {
            Text("Starting", style = labelStyle, modifier = Modifier.alpha(0f))
            Crossfade(label, label = "power label") {
                Text(it, style = labelStyle.copy(color = if (it == "Off") Ink.muted else Ink.text))
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier
                .size(if (compact) 64.dp else 78.dp, if (compact) 36.dp else 42.dp)
                .focusRing()
                .clip(Shapes.pill)
                .background(Ink.raised)
                .border(1.5.dp, outline, Shapes.pill)
                .toggleable(value = lit, enabled = enabled, role = Role.Switch) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onToggle()
                }
                .semantics { contentDescription = "Shade games" },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val pad = 4.dp.toPx()
                val kh = size.height - pad * 2
                val kw = kh * 1.25f
                val x = pad + slide * (size.width - pad * 2 - kw)
                // The set: a dark body with a rounded screen inside it.
                drawRoundRect(Color(0xFF0B0B0B), Offset(x, pad), Size(kw, kh), CornerRadius(kh * 0.32f))
                val inset = 3.dp.toPx()
                val sx = x + inset
                val sy = pad + inset
                val sw = kw - inset * 2
                val sh = kh - inset * 2
                val t = tube.value
                if (t > 0.001f) {
                    val line = (t / LINE).coerceAtMost(1f)
                    val open = ((t - LINE) / (1f - LINE)).coerceIn(0f, 1f)
                    val w = sw * line.coerceAtLeast(0.08f)
                    val h = (sh * open).coerceAtLeast(1.5.dp.toPx())
                    val alpha = flicker * glow * (0.5f + 0.5f * line)
                    drawRoundRect(
                        hue.copy(alpha = alpha),
                        Offset(sx + (sw - w) / 2, sy + (sh - h) / 2),
                        Size(w, h),
                        CornerRadius(minOf(h / 2, 4.dp.toPx())),
                    )
                    if (open > 0f) {
                        // Scanlines across the picture as it opens.
                        val step = 2.5.dp.toPx()
                        var ly = sy + (sh - h) / 2 + step / 2
                        while (ly < sy + (sh + h) / 2) {
                            drawRect(hueDim.copy(alpha = 0.6f * open), Offset(sx + (sw - w) / 2, ly), Size(w, 1f))
                            ly += step
                        }
                    }
                }
                drawRoundRect(rim, Offset(x, pad), Size(kw, kh), CornerRadius(kh * 0.32f), style = Stroke(1.dp.toPx()))
            }
        }
    }
}
