package com.shaderlay.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shaderlay.app.core.AppIcon
import com.shaderlay.app.core.PauseShortcut
import com.shaderlay.app.core.Session

/**
 * The pause shortcut as keycaps, a live "try it" readout, and a way to change it: press Change,
 * hold the new buttons, let go. Used by setup and by the Pause shortcut page.
 */
@Composable
internal fun ShortcutEditor(modifier: Modifier = Modifier, a11y: Boolean) {
    val context = LocalContext.current
    val hue = AppIcon.current.collectAsStateWithLifecycle().value.hue
    val keys by PauseShortcut.keys.collectAsStateWithLifecycle()
    val presses by PauseShortcut.presses.collectAsStateWithLifecycle()
    val state by Session.state.collectAsStateWithLifecycle()

    var recording by remember { mutableStateOf(false) }
    // Buttons down right now, and every button held during this attempt.
    var down by remember { mutableStateOf(emptySet<Int>()) }
    var caught by remember { mutableStateOf(emptySet<Int>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    val recorder = remember { FocusRequester() }

    DisposableEffect(recording) {
        PauseShortcut.recording = recording
        onDispose { PauseShortcut.recording = false }
    }
    LaunchedEffect(recording) {
        if (recording) runCatching { recorder.requestFocus() }
    }

    // A press of the shortcut lights the keycaps, so it shows it landed.
    val flash = remember { Animatable(0f) }
    LaunchedEffect(presses) {
        if (presses == 0) return@LaunchedEffect
        flash.snapTo(1f)
        // Held lit for a moment first, so it shows even with animations off.
        kotlinx.coroutines.delay(450)
        flash.animateTo(0f, tween(500, easing = Motion.out))
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // The keycaps, or the live recording in their place.
        val pulse = if (recording) {
            rememberInfiniteTransition(label = "listen").animateFloat(
                0.35f, 1f, infiniteRepeatable(tween(800, easing = Motion.out), RepeatMode.Reverse), label = "p",
            ).value
        } else {
            0f
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 96.dp)
                .clip(Shapes.card).background(Ink.surface)
                .border(2.dp, hue.copy(alpha = pulse), Shapes.card)
                .focusRequester(recorder)
                .onPreviewKeyEvent { e ->
                    if (!recording) return@onPreviewKeyEvent false
                    val code = e.nativeKeyEvent.keyCode
                    if (!PauseShortcut.usable(code)) return@onPreviewKeyEvent true
                    when (e.type) {
                        KeyEventType.KeyDown -> {
                            down = down + code
                            caught = caught + code
                        }
                        KeyEventType.KeyUp -> {
                            down = down - code
                            if (down.isEmpty() && caught.isNotEmpty()) {
                                if (caught.size < 2) {
                                    problem = "Use two or more buttons, so a game's own presses can't pause it."
                                } else {
                                    PauseShortcut.set(context, caught)
                                    problem = null
                                    recording = false
                                }
                                caught = emptySet()
                            }
                        }
                    }
                    true
                }
                .focusable(recording)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            val shown = if (recording) caught else keys
            AnimatedContent(
                targetState = recording to shown,
                transitionSpec = { (fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.96f)).togetherWith(fadeOut(tween(140))) },
                label = "keys",
            ) { (rec, set) ->
                if (rec && set.isEmpty()) {
                    Text("Hold the buttons you want, then let go", style = Type.tab.copy(color = Ink.muted))
                } else {
                    Keycaps(set, lit = if (rec) 1f else flash.value, hue = hue)
                }
            }
        }

        AnimatedVisibility(problem != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(problem.orEmpty(), style = Type.small.copy(color = Ink.negative))
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            // Live readout: press the shortcut here to see it work.
            Box(Modifier.weight(1f)) {
                Crossfade(
                    when {
                        !a11y -> 0
                        !state.running -> 1
                        state.paused -> 2
                        else -> 3
                    },
                    label = "readout",
                ) { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (s >= 2) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(if (s == 2) Ink.faint else hue))
                            Spacer(Modifier.padding(start = 10.dp))
                        }
                        Text(
                            when (s) {
                                0 -> "Works once Shaderlay is on in Accessibility."
                                1 -> "Press them now to try it."
                                2 -> "Paused. Press again to resume."
                                else -> "Shading. Press to pause."
                            },
                            style = Type.body.copy(color = if (s >= 2) Ink.text else Ink.muted),
                        )
                    }
                }
            }
            Spacer(Modifier.padding(start = 12.dp))
            if (recording) {
                TextAction("Cancel") {
                    recording = false
                    caught = emptySet()
                    down = emptySet()
                    problem = null
                }
            } else {
                SecondaryPill("Change") {
                    problem = null
                    caught = emptySet()
                    down = emptySet()
                    recording = true
                }
            }
        }
    }
}

/** The buttons as keycaps joined by "+", lit in the icon color by [lit] (0..1). */
@Composable
private fun Keycaps(keys: Set<Int>, lit: Float, hue: Color) {
    val names = keys.sortedBy { order(it) }.map { PauseShortcut.label(it) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.semantics { contentDescription = names.joinToString(" plus ") },
    ) {
        names.forEachIndexed { i, name ->
            if (i > 0) Text("+", style = Type.section.copy(color = Ink.faint))
            val bg by animateColorAsState(lerp(Ink.raised, lerp(Ink.raised, hue, 0.35f), lit), label = "cap")
            val edge by animateColorAsState(lerp(Ink.control, hue, lit), label = "edge")
            Box(
                Modifier.widthIn(min = 64.dp).height(56.dp)
                    .graphicsLayer { val s = 1f + 0.06f * lit; scaleX = s; scaleY = s }
                    .clip(Shapes.inner).background(bg)
                    .border(1.5.dp, edge, Shapes.inner)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(name, style = Type.section)
            }
        }
    }
}

/** Shoulder and system buttons first, the way people say them: "Select + R1", "L3 + R3". */
private fun order(code: Int): Int = when (code) {
    android.view.KeyEvent.KEYCODE_BUTTON_SELECT -> 0
    android.view.KeyEvent.KEYCODE_BUTTON_START -> 1
    android.view.KeyEvent.KEYCODE_BUTTON_L1, android.view.KeyEvent.KEYCODE_BUTTON_L2, android.view.KeyEvent.KEYCODE_BUTTON_THUMBL -> 2
    android.view.KeyEvent.KEYCODE_BUTTON_R1, android.view.KeyEvent.KEYCODE_BUTTON_R2, android.view.KeyEvent.KEYCODE_BUTTON_THUMBR -> 3
    else -> 4
}
