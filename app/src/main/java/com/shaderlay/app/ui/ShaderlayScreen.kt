package com.shaderlay.app.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shaderlay.app.core.AreaConfig
import com.shaderlay.app.core.EngineStatus
import com.shaderlay.app.core.NeutralMode
import com.shaderlay.app.core.ProfileStore
import com.shaderlay.app.core.Session
import com.shaderlay.app.core.SessionState
import com.shaderlay.app.core.ShaderParam
import com.shaderlay.app.service.CaptureService
import com.shaderlay.app.service.OverlayService
import com.shaderlay.app.shaders.Preset
import com.shaderlay.app.shaders.ShaderLibrary
import com.shaderlay.app.shaders.Source
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
fun ShaderlayScreen(
    library: ShaderLibrary,
    accessibilityOn: MutableStateFlow<Boolean>,
    messages: MutableStateFlow<String?>,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onImportFolder: () -> Unit,
) {
    val state by Session.state.collectAsState()
    val a11y by accessibilityOn.collectAsState()
    val message by messages.collectAsState()
    val presets by library.presets.collectAsState()

    LaunchedEffect(message) {
        if (message != null && !message!!.endsWith("…")) {
            delay(4000)
            messages.value = null
        }
    }

    Box(Modifier.fillMaxSize().background(Ink.ground)) {
        BoxWithConstraints(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
            // Two panes on wide screens (RP5, Odin); one pane with tabs on small or 4:3 ones
            // (Pocket Classic, Pocket Vert), where two panes would each be too narrow to use.
            val wide = maxWidth >= 720.dp && maxHeight >= 340.dp
            val compactBar = maxWidth < 480.dp
            val overview: @Composable (Modifier) -> Unit = { m ->
                Column(m.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (!Session.deviceSupported) {
                        Panel {
                            Text("Needs Android 12 or newer", style = Type.section)
                            Text(
                                "Shaderlay keeps its overlay out of screen capture with a feature Android 11 doesn't have. " +
                                    "Without it, the shader would shade its own output.",
                                style = Type.body.copy(color = Ink.muted),
                            )
                        }
                    }
                    SetupCard(Session.deviceSupported && !a11y && !state.overlayConnected, onOpenAccessibility, onOpenAppInfo)
                    NowShading(state, presets, compact = !wide)
                    AppProfileCard(state)
                    PlacementCard(state.profile.config)
                    ScreenshotCard(state)
                    Spacer(Modifier.height(2.dp))
                }
            }
            Column {
                TopBar(state, ready = Session.deviceSupported && (a11y || state.overlayConnected), compact = compactBar)
                if (wide) {
                    Row(Modifier.fillMaxSize().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        overview(Modifier.weight(0.45f).fillMaxHeight())
                        BrowserPane(Modifier.weight(0.55f).fillMaxHeight(), state, library, onImportFolder, messages, null)
                    }
                } else {
                    BrowserPane(Modifier.fillMaxSize().padding(bottom = 12.dp), state, library, onImportFolder, messages, overview)
                }
            }
        }
        AnimatedVisibility(
            visible = message != null,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
        ) {
            Text(
                message.orEmpty(),
                style = Type.bodyMedium,
                modifier = Modifier.clip(Shapes.pill).background(Ink.raised).padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
    }
}

// ---- Shell ----

@Composable
private fun TopBar(state: SessionState, ready: Boolean, compact: Boolean) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().height(if (compact) 52.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark()
        if (!compact) {
            Spacer(Modifier.width(10.dp))
            Text("Shaderlay", style = Type.section.copy(fontWeight = androidx.compose.ui.text.font.FontWeight(600)))
        }
        Spacer(Modifier.width(if (compact) 4.dp else 18.dp))
        Box(Modifier.widthIn(max = if (compact) 150.dp else 260.dp)) { ProfileSwitcher(state) }
        Spacer(Modifier.weight(1f))
        LiveStatus(state)
        Spacer(Modifier.width(if (compact) 10.dp else 14.dp))
        PrimaryPill(
            text = when {
                state.starting -> "Starting…"
                state.running -> "Stop"
                else -> "Start"
            },
            enabled = ready && !state.starting,
        ) {
            if (state.running) CaptureService.stop(context) else ProjectionActivity.launch(context)
        }
    }
}

/** The product mark: a screen with three scanlines in phosphor. */
@Composable
private fun Mark() {
    // A small CRT: a rounded 4:3 screen outlined in phosphor with faint scanlines inside.
    // Drawn as an outline so it doesn't read as a menu button.
    Canvas(Modifier.size(width = 24.dp, height = 20.dp)) {
        val stroke = 1.6.dp.toPx()
        val inset = stroke / 2
        val screen = Size(size.width - stroke, size.height - stroke)
        val r = CornerRadius(5.dp.toPx())
        drawRoundRect(Ink.phosphorDim, Offset(inset, inset), screen, r)
        val step = 3.dp.toPx()
        var y = inset + step
        while (y < size.height - step) {
            drawRect(Ink.phosphor.copy(alpha = 0.35f), Offset(inset + 3.dp.toPx(), y), Size(screen.width - 6.dp.toPx(), 1f))
            y += step
        }
        drawRoundRect(Ink.phosphor, Offset(inset, inset), screen, r, style = Stroke(stroke))
    }
}

private fun appLabel(context: Context, pkg: String): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
}.getOrDefault(pkg)

private fun isLaunchable(context: Context, pkg: String): Boolean =
    context.packageManager.getLaunchIntentForPackage(pkg) != null &&
        !pkg.contains("launcher") && pkg != context.packageName

@Composable
private fun ProfileSwitcher(state: SessionState) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val keys = remember(state.editingKey, state.profile, open) { Session.appProfiles() }
    fun label(key: String) = if (key == ProfileStore.DEFAULT) "All apps" else appLabel(context, key)
    Box {
        Row(
            Modifier.focusRing().clip(Shapes.pill).clickable { open = true }.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label(state.editingKey), style = Type.bodyMedium.copy(color = Ink.nav), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("  ▾", style = Type.small)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Ink.raised) {
            (listOf(ProfileStore.DEFAULT) + keys).forEach { key ->
                DropdownMenuItem(
                    text = { Text(label(key), style = Type.body.copy(color = if (key == state.editingKey) Ink.text else Ink.nav)) },
                    onClick = { open = false; Session.edit(key) },
                )
            }
            val last = state.lastAppPackage
            if (last != null && last !in keys && isLaunchable(context, last)) {
                DropdownMenuItem(
                    text = { Text("New profile for ${appLabel(context, last)}", style = Type.body) },
                    onClick = { open = false; Session.createAppProfile(last) },
                )
            }
        }
    }
}

@Composable
private fun LiveStatus(state: SessionState) {
    val dot by animateColorAsState(if (state.running) Ink.phosphor else Ink.control, label = "dot")
    val s = state.status
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Crossfade(state.running to (s != null), label = "status") { (on, hasStatus) ->
            Text(
                when {
                    on && hasStatus -> String.format(Locale.US, "%.0f fps", s?.fps ?: 0f)
                    on -> "On"
                    else -> "Off"
                },
                style = Type.figure.copy(color = Ink.muted),
            )
        }
    }
}

@Composable
private fun PrimaryPill(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val bg by animateColorAsState(if (enabled) Ink.text else Ink.raised, label = "pbg")
    val fg by animateColorAsState(if (enabled) Ink.ground else Ink.faint, label = "pfg")
    Box(
        Modifier.focusRing().clip(Shapes.pill).background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .height(36.dp).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(text, label = "ptext") { Text(it, style = Type.bodyMedium.copy(color = fg)) }
    }
}

@Composable
private fun SecondaryPill(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.focusRing().clip(Shapes.pill).background(Ink.raised)
            .clickable(enabled = enabled, onClick = onClick)
            .height(36.dp).padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.bodyMedium.copy(color = if (enabled) Ink.text else Ink.faint))
    }
}

@Composable
private fun TextAction(text: String, color: Color = Ink.muted, onClick: () -> Unit) {
    Text(
        text,
        style = Type.bodyMedium.copy(color = color),
        modifier = Modifier.focusRing().clip(Shapes.pill).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(Shapes.card).background(Ink.surface).animateContentSize().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

// ---- Left column ----

@Composable
private fun SetupCard(visible: Boolean, onOpenAccessibility: () -> Unit, onOpenAppInfo: () -> Unit) {
    AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Panel {
            Text("Turn on Shaderlay in Accessibility", style = Type.section)
            Text(
                "It draws the shader above your games and lets touches through. Shaderlay doesn't read the screen's text or your input.",
                style = Type.body.copy(color = Ink.muted),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PrimaryPill("Open Accessibility", onClick = onOpenAccessibility)
                TextAction("Toggle grayed out?", onClick = onOpenAppInfo)
            }
        }
    }
}

private fun prettyCategory(p: Preset): String {
    val c = p.category.split('/').joinToString(" · ") { part ->
        when (part) {
            "crt" -> "CRT"
            "ntsc" -> "NTSC"
            "." -> "Basic"
            else -> part.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }
    return if (p.source == Source.Bundled) c else "${p.source.label} · $c"
}

/**
 * Shown while a shader compiles. Compiling has no measurable progress, so the bar sweeps;
 * the line under it says how much work it is and how long it's taken.
 */
@Composable
private fun CompileBar(state: SessionState) {
    AnimatedVisibility(
        state.loadingPreset,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        var seconds by remember(state.compileStartedAt) { mutableIntStateOf(0) }
        LaunchedEffect(state.compileStartedAt) {
            while (true) {
                seconds = ((android.os.SystemClock.elapsedRealtime() - state.compileStartedAt) / 1000).toInt()
                delay(250)
            }
        }
        val sweep = androidx.compose.animation.core.rememberInfiniteTransition(label = "compile")
        val x by sweep.animateFloat(
            initialValue = -0.35f,
            targetValue = 1f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable<Float>(
                tween(1100, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            ),
            label = "x",
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(4.dp).clip(Shapes.pill).background(Ink.raised)) {
                val w = size.width * 0.35f
                drawRoundRect(
                    Ink.text,
                    topLeft = Offset(x * size.width, 0f),
                    size = Size(w, size.height),
                    cornerRadius = CornerRadius(size.height / 2),
                )
            }
            val passes = state.compilingPasses
            Text(
                buildString {
                    append(if (passes > 0) "Compiling $passes pass${if (passes == 1) "" else "es"}" else "Compiling shader")
                    if (seconds > 0) append(" · ${seconds}s")
                    if (seconds >= 4) append(" · the game shows unshaded meanwhile")
                },
                style = Type.small,
            )
        }
    }
}

/** The screen's question: what is shading my game, and where is the game? */
@Composable
private fun NowShading(state: SessionState, presets: List<Preset>, compact: Boolean) {
    val preset = presets.firstOrNull { it.path == state.profile.preset }
    val name = preset?.name ?: state.profile.preset?.let { File(it).nameWithoutExtension } ?: "No shader"
    Panel {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Crossfade(name, label = "name") { Text(it, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Text(
                    when {
                        preset != null -> prettyCategory(preset)
                        state.profile.preset == null -> "Pick one from the list"
                        else -> "Preset file missing"
                    },
                    style = Type.small,
                )
            }
        }
        CompileBar(state)
        if (compact) {
            // Side by side, so the diagram doesn't push everything else off a small screen.
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(0.5f)) { GameAreaDiagram(state.status, state.running, state.profile.config, 140) }
                Box(Modifier.weight(0.5f)) { AreaFacts(state) }
            }
        } else {
            GameAreaDiagram(state.status, state.running, state.profile.config, 220)
            AreaFacts(state)
        }
        AnimatedVisibility(state.editingUsesSensors, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Reacts to tilt", style = Type.bodyMedium)
                        Text(
                            when (state.neutralMode) {
                                NeutralMode.Auto -> "Level resets when you settle into a new position."
                                NeutralMode.Fixed -> "Level only changes when you press Recenter."
                                NeutralMode.Follow -> "Level slowly follows how you hold the device."
                            },
                            style = Type.small,
                        )
                    }
                    TextAction("Recenter") { Session.recenterTilt() }
                }
                Segments(
                    "Level position",
                    NeutralMode.entries.map { it.key to it.label },
                    state.neutralMode.key,
                ) { Session.setNeutralMode(NeutralMode.of(it)) }
            }
        }
        val err = state.startError ?: state.presetError ?: state.status?.error
        AnimatedVisibility(err != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(
                err.orEmpty(),
                style = Type.small.copy(color = Ink.negative),
                modifier = Modifier.clip(Shapes.inner).background(Ink.negativeBg).padding(10.dp),
            )
        }
    }
}

/** A miniature of the screen: the game it found in phosphor, the shaded image in white when it differs. */
@Composable
private fun GameAreaDiagram(status: EngineStatus?, running: Boolean, config: AreaConfig, maxHeightDp: Int) {
    val cw = status?.captureW?.takeIf { it > 0 } ?: 1920
    val ch = status?.captureH?.takeIf { it > 0 } ?: 1080
    val c = status?.content
    val o = status?.outputRect
    @Composable
    fun anim(v: Float, label: String) = animateFloatAsState(v, tween(320), label = label)
    val gx by anim(c?.get(0)?.toFloat()?.div(cw) ?: 0.21f, "gx")
    val gy by anim(c?.get(1)?.toFloat()?.div(ch) ?: 0.04f, "gy")
    val gw by anim(c?.get(2)?.toFloat()?.div(cw) ?: 0.58f, "gw")
    val gh by anim(c?.get(3)?.toFloat()?.div(ch) ?: 0.92f, "gh")
    val ox by anim(o?.get(0)?.toFloat()?.div(cw) ?: gx, "ox")
    val oy by anim(o?.get(1)?.toFloat()?.div(ch) ?: gy, "oy")
    val ow by anim(o?.get(2)?.toFloat()?.div(cw) ?: gw, "ow")
    val oh by anim(o?.get(3)?.toFloat()?.div(ch) ?: gh, "oh")
    val alpha by animateFloatAsState(if (running && c != null) 1f else 0.35f, tween(320), label = "a")
    val showOutput = running && o != null && c != null && (o[0] != c[0] || o[1] != c[1] || o[2] != c[2] || o[3] != c[3])

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Canvas(Modifier.heightIn(max = maxHeightDp.dp).aspectRatio(cw.toFloat() / ch).clip(Shapes.inner).background(Ink.ground)) {
        val w = size.width
        val h = size.height
        // Scanlines inside the game area, so it reads as the shaded image.
        val left = gx * w
        val top = gy * h
        val gwPx = gw * w
        val ghPx = gh * h
        drawRect(Ink.phosphorDim.copy(alpha = alpha), Offset(left, top), Size(gwPx, ghPx))
        val step = 3.dp.toPx()
        var y = top + step / 2
        while (y < top + ghPx) {
            drawRect(Ink.phosphor.copy(alpha = 0.18f * alpha), Offset(left, y), Size(gwPx, 1f))
            y += step
        }
        drawRect(Ink.phosphor.copy(alpha = alpha), Offset(left, top), Size(gwPx, ghPx), style = Stroke(1.5.dp.toPx()))
        if (showOutput) {
            drawRect(Ink.text, Offset(ox * w, oy * h), Size(ow * w, oh * h), style = Stroke(1.dp.toPx()))
        }
    }
    }
}

@Composable
private fun AreaFacts(state: SessionState) {
    val s = state.status
    val c = s?.content
    val n = s?.native
    val o = s?.outputRect
    @Composable
    fun fact(label: String, value: String) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, style = Type.body.copy(color = Ink.muted), modifier = Modifier.weight(1f))
            Text(value, style = Type.figure)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!state.running || c == null || n == null) {
            fact("Game", "—")
            fact("Original", "—")
            Text(
                if (state.running) "Looking for the game…" else "Start Shaderlay and open a game to find it.",
                style = Type.small,
            )
        } else {
            val kx = if (n[0] > 0) c[2] / n[0] else 1
            val ky = if (n[1] > 0) c[3] / n[1] else 1
            fact("Game", "${c[2]} × ${c[3]}")
            fact("Original", "${n[0]} × ${n[1]}" + if (kx > 1 || ky > 1) "  ·  ${if (kx == ky) "$kx×" else "$kx×$ky"}" else "")
            if (o != null && (o[2] != c[2] || o[3] != c[3])) fact("Shaded", "${o[2]} × ${o[3]}")
        }
    }
}

@Composable
private fun AppProfileCard(state: SessionState) {
    val context = LocalContext.current
    AnimatedVisibility(
        state.editingKey != ProfileStore.DEFAULT,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Panel {
            Text(appLabel(context, state.editingKey), style = Type.section)
            ToggleRow("Shade this app", "Off leaves this app untouched.", state.profile.enabled) { Session.setEnabled(it) }
            Row {
                TextAction("Back to All apps") { Session.edit(ProfileStore.DEFAULT) }
                Spacer(Modifier.weight(1f))
                TextAction("Delete profile", Ink.negative) { Session.deleteAppProfile(state.editingKey) }
            }
        }
    }
}

@Composable
private fun Segments(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = Type.bodyMedium)
        Row(
            Modifier.fillMaxWidth().clip(Shapes.pill).background(Ink.ground).padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            options.forEach { (value, text) ->
                val on = value == selected
                val bg by animateColorAsState(if (on) Ink.raised else Color.Transparent, label = "seg")
                val fg by animateColorAsState(if (on) Ink.text else Ink.nav, label = "segfg")
                Box(
                    Modifier.weight(1f).focusRing().clip(Shapes.pill).background(bg)
                        .clickable { onSelect(value) }.height(32.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(text, style = Type.bodyMedium.copy(color = fg), maxLines = 1) }
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, description: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().focusRing(Shapes.inner).clip(Shapes.inner).clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.bodyMedium)
            if (description != null) Text(description, style = Type.small)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink.ground,
                checkedTrackColor = Ink.text,
                checkedBorderColor = Ink.text,
                uncheckedThumbColor = Ink.faint,
                uncheckedTrackColor = Ink.ground,
                uncheckedBorderColor = Ink.control,
            ),
        )
    }
}

@Composable
private fun PlacementCard(c: AreaConfig) {
    fun set(f: (AreaConfig) -> AreaConfig) = Session.setConfig(f(c))
    Panel {
        Text("Placement", style = Type.section)
        Segments(
            "Shaded image",
            listOf("match" to "Same", "integer" to "Integer", "fit" to "Fit", "stretch" to "Stretch"),
            c.output,
        ) { v -> set { it.copy(output = v) } }
        Segments(
            "Find the game",
            listOf("auto" to "Automatic", "full" to "Whole screen"),
            if (c.area == "manual") "auto" else c.area,
        ) { v -> set { it.copy(area = v) } }
        Segments(
            "Around the game",
            listOf("auto" to "Auto", "black" to "Black", "transparent" to "Show app"),
            c.background,
        ) { v -> set { it.copy(background = v) } }
        ToggleRow(
            "Use the original resolution",
            "Feeds the shader the game's real pixels, like RetroArch does.",
            c.nativeDetect,
        ) { v -> set { it.copy(nativeDetect = v) } }
        AnimatedVisibility(c.nativeDetect, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            OriginalSizePicker(c.nativeOverride) { size -> set { it.copy(nativeOverride = size) } }
        }
        ToggleRow("Smooth final scaling", "Softens edges in Fit and Stretch.", c.smoothOutput) { v -> set { it.copy(smoothOutput = v) } }
    }
}

private val ORIGINAL_SIZES = listOf(
    "Game Boy, Game Boy Color" to intArrayOf(160, 144),
    "Game Boy Advance" to intArrayOf(240, 160),
    "NES, SNES" to intArrayOf(256, 224),
    "NES (full)" to intArrayOf(256, 240),
    "Genesis, Neo Geo" to intArrayOf(320, 224),
    "PlayStation, Saturn" to intArrayOf(320, 240),
    "DS (one screen)" to intArrayOf(256, 192),
    "PSP" to intArrayOf(480, 272),
)

/** Lets the player pin the original size when detection guesses wrong. */
@Composable
private fun OriginalSizePicker(current: IntArray?, onPick: (IntArray?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = current?.let { c ->
        ORIGINAL_SIZES.firstOrNull { it.second.contentEquals(c) }?.first?.let { "$it · ${c[0]} × ${c[1]}" } ?: "${c[0]} × ${c[1]}"
    } ?: "Detect automatically"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Original size", style = Type.bodyMedium, modifier = Modifier.weight(1f))
        Box {
            Row(
                Modifier.focusRing().clip(Shapes.pill).background(Ink.ground).clickable { open = true }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = Type.body.copy(color = Ink.nav), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("  ▾", style = Type.small)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Ink.raised) {
                DropdownMenuItem(text = { Text("Detect automatically", style = Type.body) }, onClick = { open = false; onPick(null) })
                ORIGINAL_SIZES.forEach { (name, size) ->
                    DropdownMenuItem(
                        text = { Text("$name · ${size[0]} × ${size[1]}", style = Type.body) },
                        onClick = { open = false; onPick(size) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ScreenshotCard(state: SessionState) {
    val context = LocalContext.current
    fun send(action: String) = context.startService(Intent(context, OverlayService::class.java).setAction(action))
    Panel {
        Text("Screenshots", style = Type.section)
        Text(
            "The usual screenshot buttons skip the shader. While playing, use the notification's Screenshot button.",
            style = Type.body.copy(color = Ink.muted),
        )
        SecondaryPill("Save the shaded image", enabled = state.running) { send(OverlayService.ACTION_SNAPSHOT) }
    }
}

// ---- Right column ----

@Composable
private fun BrowserPane(
    modifier: Modifier,
    state: SessionState,
    library: ShaderLibrary,
    onImportFolder: () -> Unit,
    messages: MutableStateFlow<String?>,
    /** On small screens the overview becomes the first tab. */
    overview: (@Composable (Modifier) -> Unit)?,
) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = buildList {
        if (overview != null) add("Game")
        add("Shaders"); add("Parameters"); add("Library")
    }
    val compact = overview != null
    // The overview's cards sit on the page ground; the lists sit on one panel.
    val onPanel = !(compact && tab == 0)
    val panelBg by animateColorAsState(
        if (!compact) Color.Transparent else if (onPanel) Ink.surface else Ink.ground,
        label = "panel",
    )
    Column(if (compact) modifier else modifier.clip(Shapes.card).background(Ink.surface)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = if (compact) 0.dp else 10.dp, vertical = 6.dp),
        ) {
            tabs.forEachIndexed { i, t ->
                val on = tab == i
                val fg by animateColorAsState(if (on) Ink.text else Ink.nav, label = "tab")
                val bar by animateColorAsState(if (on) Ink.text else Color.Transparent, label = "bar")
                val count = state.params.count { it.maximum > it.minimum }
                Column(
                    Modifier.focusRing(Shapes.inner).clip(Shapes.inner).clickable { tab = i }
                        .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (t == "Parameters" && count > 0 && !compact) "$t  $count" else t,
                        style = Type.bodyMedium.copy(color = fg),
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.height(2.dp).width(28.dp).background(bar))
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(Shapes.card).background(panelBg)) {
            Crossfade(tabs[tab.coerceIn(tabs.indices)], label = "pane") { t ->
                when (t) {
                    "Game" -> overview?.invoke(Modifier.fillMaxSize())
                    "Shaders" -> PresetList(state, library)
                    "Parameters" -> ParamList(state)
                    else -> LibraryPane(library, onImportFolder, messages)
                }
            }
        }
    }
}

@Composable
private fun PresetList(state: SessionState, library: ShaderLibrary) {
    val presets by library.presets.collectAsState()
    var query by remember { mutableStateOf("") }
    val filtered = remember(presets, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) presets else presets.filter { q in it.name.lowercase() || q in it.category.lowercase() }
    }
    Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
        CompileBar(state)
        SearchField(query, "Search ${presets.size} shaders") { query = it }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            item(key = "none") {
                PresetRow("None", "The game as it is", state.profile.preset == null) { Session.selectPreset(null) }
            }
            var lastHeader: String? = null
            filtered.forEach { p ->
                val header = prettyCategory(p)
                if (header != lastHeader) {
                    lastHeader = header
                    item(key = "h:$header") {
                        Text(header, style = Type.small, modifier = Modifier.padding(start = 12.dp, top = 16.dp, bottom = 4.dp))
                    }
                }
                item(key = p.path) {
                    PresetRow(p.name, null, state.profile.preset == p.path) { Session.selectPreset(p.path) }
                }
            }
            if (filtered.isEmpty()) {
                item { Text("No shader matches “$query”.", style = Type.body.copy(color = Ink.muted), modifier = Modifier.padding(12.dp)) }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun SearchField(value: String, placeholder: String, onChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = Type.body,
        cursorBrush = SolidColor(Ink.text),
        modifier = Modifier.fillMaxWidth().focusRing().clip(Shapes.pill).background(Ink.ground).height(40.dp),
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = Type.body.copy(color = Ink.faint))
                inner()
            }
        },
    )
}

@Composable
private fun PresetRow(name: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) Ink.raised else Color.Transparent, label = "row")
    Row(
        Modifier.fillMaxWidth().focusRing(Shapes.inner).clip(Shapes.inner).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.bodyMedium.copy(color = if (selected) Ink.text else Ink.nav))
            if (detail != null) Text(detail, style = Type.small)
        }
        AnimatedVisibility(selected, enter = fadeIn(), exit = fadeOut()) {
            Text("In use", style = Type.small)
        }
    }
}

@Composable
private fun ParamList(state: SessionState) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        when {
            state.profile.preset == null -> Hint("Pick a shader to see its settings.")
            state.paramsError != null -> Hint(state.paramsError)
            state.params.isEmpty() -> Hint("This shader has no settings.")
            else -> {
                val changed = state.params.count { it.value != it.initial }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 14.dp)) {
                    Text(
                        if (changed == 0) "All at the shader's defaults" else "$changed changed from the defaults",
                        style = Type.small,
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedVisibility(changed > 0, enter = fadeIn(), exit = fadeOut()) {
                        TextAction("Reset all") { Session.resetParams() }
                    }
                }
                val prefix = remember(state.params) { commonPrefix(state.params) }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.params, key = { it.id }) { ParamRow(it, prefix) }
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = Type.body.copy(color = Ink.muted), modifier = Modifier.padding(vertical = 16.dp))
}

/** A word most parameter names start with (e.g. "CRTGeom"), dropped from the labels. */
private fun commonPrefix(params: List<ShaderParam>): String {
    val words = params.filter { it.maximum > it.minimum }.map { it.description.trim().substringBefore(' ', "") }
    if (words.size < 3) return ""
    val (word, count) = words.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return ""
    return if (count >= words.size * 0.6) "$word " else ""
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ParamRow(p: ShaderParam, prefix: String) {
    // A parameter whose range is a single value is a section label in many presets.
    if (p.maximum <= p.minimum) {
        val label = p.description.trim().trim('-', '=', ' ', '[', ']', '*', '#', ':').ifEmpty { return }
        Text(label, style = Type.small.copy(color = Ink.faint), modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
        return
    }
    val name = p.description.trim().removePrefix(prefix).trim().replaceFirstChar { it.uppercase() }
    var local by remember(p.id, p.value) { mutableFloatStateOf(p.value) }

    // On/off parameters read better as a switch.
    if (p.minimum == 0f && p.maximum == 1f && p.step == 1f) {
        Box(Modifier.padding(top = 6.dp)) {
            ToggleRow(name, null, local >= 0.5f) { on ->
                local = if (on) 1f else 0f
                Session.setParam(p.id, local)
            }
        }
        return
    }

    val stepCount = if (p.step > 0f) ((p.maximum - p.minimum) / p.step).toInt() - 1 else 0
    Column(Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = Type.body, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Text(formatValue(local, p.step), style = Type.figure.copy(color = if (local != p.initial) Ink.text else Ink.muted))
        }
        val colors = SliderDefaults.colors(
            thumbColor = Ink.text,
            activeTrackColor = Ink.text,
            inactiveTrackColor = Ink.raised,
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
        )
        Slider(
            value = local,
            onValueChange = { local = it; Session.setParam(p.id, it) },
            valueRange = p.minimum..p.maximum,
            steps = if (stepCount in 1..100) stepCount else 0,
            colors = colors,
            thumb = { Box(Modifier.size(18.dp).clip(CircleShape).background(Ink.text)) },
            track = { st ->
                SliderDefaults.Track(
                    sliderState = st,
                    colors = colors,
                    modifier = Modifier.height(4.dp),
                    drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp,
                )
            },
            modifier = Modifier.height(32.dp).focusRing(),
        )
    }
}

private fun formatValue(v: Float, step: Float): String {
    val decimals = when {
        step >= 1f -> 0
        step >= 0.1f -> 1
        step >= 0.01f -> 2
        else -> 3
    }
    return String.format(Locale.US, "%.${decimals}f", v)
}

@Composable
private fun LibraryPane(library: ShaderLibrary, onImportFolder: () -> Unit, messages: MutableStateFlow<String?>) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var hasFull by remember { mutableStateOf(library.hasFullLibrary) }
    var imported by remember { mutableStateOf(library.importedFolders()) }
    val presets by library.presets.collectAsState()
    LaunchedEffect(presets) { imported = library.importedFolders() }
    val counts = presets.groupingBy { it.source }.eachCount()

    Column(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LibraryRow("Included", "${counts[Source.Bundled] ?: 0} presets picked for handhelds")
        LibraryRow(
            "Full libretro library",
            if (hasFull) "${counts[Source.Full] ?: 0} presets installed" else "About 2,600 presets · 55 MB download",
        ) {
            if (hasFull && progress == null) TextAction("Remove") { scope.launch { library.removeFull(); hasFull = false } }
            SecondaryPill(if (hasFull) "Update" else "Download", enabled = progress == null) {
                progress = 0L to -1L
                scope.launch {
                    val err = library.downloadFull { r, t -> progress = r to t }
                    progress = null
                    hasFull = library.hasFullLibrary
                    messages.value = err ?: "Full library installed"
                }
            }
        }
        AnimatedVisibility(progress != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            val (read, total) = progress ?: (0L to -1L)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val frac by animateFloatAsState(if (total > 0) read.toFloat() / total else 0f, label = "dl")
                Box(Modifier.fillMaxWidth().height(4.dp).clip(Shapes.pill).background(Ink.raised)) {
                    Box(Modifier.fillMaxWidth(if (total > 0) frac else 0.08f).height(4.dp).background(Ink.text))
                }
                Text(
                    if (total > 0) "${read / 1_000_000} of ${total / 1_000_000} MB" else "${read / 1_000_000} MB downloaded",
                    style = Type.figure.copy(color = Ink.muted),
                )
            }
        }
        LibraryRow("Your folders", if (imported.isEmpty()) "Copy in a folder of .slangp presets, like RetroArch's shaders" else "${counts[Source.Imported] ?: 0} presets from ${imported.size} folder${if (imported.size == 1) "" else "s"}") {
            SecondaryPill("Import", onClick = onImportFolder)
        }
        imported.forEach { name ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                Text(name, style = Type.body, modifier = Modifier.weight(1f))
                TextAction("Remove") { scope.launch { library.removeImported(name) } }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun LibraryRow(title: String, detail: String, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().clip(Shapes.inner).background(Ink.ground).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.bodyMedium)
            Text(detail, style = Type.small)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}
