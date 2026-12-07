package com.shaderlay.app.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shaderlay.app.core.AppIcon
import com.shaderlay.app.core.AreaConfig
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
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAB_NOW = "Now"
private const val TAB_SHADERS = "Shaders"
private const val TAB_PARAMS = "Parameters"

/** Views opened from the logo menu, each with its own page and a way back. */
internal enum class Page(val title: String) {
    Apps("Apps"),
    Placement("Placement"),
    Tilt("Tilt"),
    Screenshots("Screenshots"),
    Library("Library"),
    About("Shaderlay"),
}

@Composable
fun ShaderlayScreen(
    library: ShaderLibrary,
    accessibilityOn: MutableStateFlow<Boolean>,
    messages: MutableStateFlow<String?>,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onImportFolder: () -> Unit,
) {
    val state by Session.state.collectAsStateWithLifecycle()
    val a11y by accessibilityOn.collectAsStateWithLifecycle()
    val message by messages.collectAsStateWithLifecycle()
    val presets by library.presets.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(TAB_SHADERS) }
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    BackHandler(enabled = page != null) { page = null }

    LaunchedEffect(message) {
        if (message != null && !message!!.endsWith("…")) {
            delay(4000)
            messages.value = null
        }
    }

    Box(Modifier.fillMaxSize().background(Ink.ground)) {
        BoxWithConstraints(Modifier.safeDrawingPadding()) {
            // Two columns on landscape screens (RP5, Odin, 4:3 landscape handhelds); tabs on
            // portrait ones (Pocket Classic, Pocket Vert), where columns would be too narrow.
            val wide = maxWidth >= 600.dp && maxWidth >= maxHeight
            val small = maxWidth < 480.dp
            val gutter = if (wide) 28.dp else 18.dp
            val previewMax = (maxHeight.value * if (wide) 0.8f else 0.6f).roundToInt()
            val ready = Session.deviceSupported && (a11y || state.overlayConnected)
            val overview: @Composable (Modifier) -> Unit = { m ->
                Overview(m, state, presets, a11y, previewMax, onOpenAccessibility, onOpenAppInfo)
            }
            // A tilt page left open after switching to a shader without tilt has nothing to show.
            if (page == Page.Tilt && !state.editingUsesSensors) page = null
            // The tabs, or a page opened from the logo menu in their place.
            val browser: @Composable (Modifier, List<String>, (@Composable (Modifier) -> Unit)?) -> Unit = { m, tabs, first ->
                AnimatedContent(
                    page,
                    transitionSpec = {
                        val forward = targetState != null
                        (fadeIn(tween(220)) + slideInHorizontally(tween(220)) { w -> if (forward) w / 12 else -w / 12 })
                            .togetherWith(fadeOut(tween(160)))
                    },
                    label = "page",
                    modifier = m,
                ) { p ->
                    if (p == null) {
                        BrowserPane(Modifier.fillMaxSize(), tabs, tab, { tab = it }, state, library, first)
                    } else {
                        PageView(p, onBack = { page = null }) {
                            when (p) {
                                Page.Apps -> RulesPane(state)
                                Page.Placement -> SettingsPage { PlacementSection(state) }
                                Page.Tilt -> SettingsPage { TiltSection(state) }
                                Page.Screenshots -> SettingsPage { ScreenshotSection(state) }
                                Page.Library -> LibraryPane(library, onImportFolder, messages)
                                Page.About -> AboutPane()
                            }
                        }
                    }
                }
            }
            Column(Modifier.padding(horizontal = gutter)) {
                TopBar(state, ready, compact = small, page = page) { page = it }
                if (wide) {
                    if (tab == TAB_NOW) tab = TAB_SHADERS
                    // A menu page is a view of its own and takes the whole width.
                    Crossfade(page != null, label = "wide") { paged ->
                        if (paged) {
                            browser(Modifier.fillMaxSize(), listOf(TAB_SHADERS, TAB_PARAMS), null)
                        } else {
                            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                                // The preview gets the larger share: it's what the screen is for.
                                overview(Modifier.weight(0.56f).fillMaxHeight())
                                browser(Modifier.weight(0.44f).fillMaxHeight(), listOf(TAB_SHADERS, TAB_PARAMS), null)
                            }
                        }
                    }
                } else {
                    browser(Modifier.fillMaxSize(), listOf(TAB_NOW, TAB_SHADERS, TAB_PARAMS), overview)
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
private fun TopBar(state: SessionState, ready: Boolean, compact: Boolean, page: Page?, onPage: (Page) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().height(if (compact) 60.dp else 68.dp), verticalAlignment = Alignment.CenterVertically) {
        LogoMenu(showName = !compact, current = page, showTilt = state.editingUsesSensors, onPage = onPage)
        Spacer(Modifier.width(if (compact) 6.dp else 16.dp))
        Box(Modifier.widthIn(max = if (compact) 150.dp else 280.dp)) { ProfileSwitcher(state) }
        Spacer(Modifier.weight(1f))
        PowerToggle(on = state.running, starting = state.starting, enabled = ready && !state.starting, compact = compact) {
            if (state.running) CaptureService.stop(context) else ProjectionActivity.launch(context)
        }
    }
}

/** A view opened from the logo menu: its title, a way back, and its content. */
@Composable
private fun PageView(page: Page, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(44.dp).focusRing().clip(Shapes.pill).clickable(onClickLabel = "Back", onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Text("←", style = Type.section.copy(color = Ink.nav))
            }
            Spacer(Modifier.width(6.dp))
            Text(page.title, style = Type.title, modifier = Modifier.semantics { heading() })
        }
        // Full width on wide screens, but kept to a readable measure.
        Box(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth()) { content() }
    }
}

/** The scrolling body of a settings page opened from the logo menu. */
@Composable
private fun SettingsPage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        // A readable measure on wide screens, where the page has the whole width.
        Modifier.widthIn(max = 560.dp).padding(horizontal = 12.dp).verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
        content = content,
    )
}

/** The logo's page: the tilt logo, the version, and the launcher icon color. */
@Composable
private fun AboutPane() {
    val context = LocalContext.current
    val icon by AppIcon.current.collectAsStateWithLifecycle()
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }
    Column(
        Modifier.padding(horizontal = 12.dp).verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            TiltLogo(icon, 112.dp)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("RetroArch shaders over any app", style = Type.body)
                if (version != null) Text("Version $version", style = Type.small)
            }
        }
        Section("App icon") { AppIconSetting() }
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
            Modifier.focusRing().clip(Shapes.pill).background(Ink.surface).clickable { open = true }
                .height(40.dp).padding(horizontal = 16.dp),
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
                    text = { Text("Own settings for ${appLabel(context, last)}", style = Type.body) },
                    onClick = { open = false; Session.createAppProfile(last) },
                )
            }
            if (state.editingKey != ProfileStore.DEFAULT) {
                DropdownMenuItem(
                    text = {
                        Text(
                            "Delete settings for ${label(state.editingKey)}",
                            style = Type.body.copy(color = Ink.negative),
                        )
                    },
                    onClick = { open = false; Session.deleteAppProfile(state.editingKey) },
                )
            }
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
            .height(42.dp).padding(horizontal = 22.dp),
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
            .height(42.dp).padding(horizontal = 20.dp),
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
        modifier = Modifier.focusRing().clip(Shapes.pill).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
    )
}

/** A titled group of controls. No box around it: space and the title do the separating. */
@Composable
private fun Section(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (title != null) Text(title, style = Type.section)
        content()
    }
}

// ---- Left column ----

@Composable
private fun Overview(
    modifier: Modifier,
    state: SessionState,
    presets: List<Preset>,
    a11y: Boolean,
    previewMax: Int,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(40.dp),
    ) {
        if (!Session.deviceSupported) {
            Section("Needs Android 12 or newer") {
                Text(
                    "Shaderlay keeps its overlay out of screen capture with a feature Android 11 doesn't have. " +
                        "Without it, the shader would shade its own output.",
                    style = Type.body.copy(color = Ink.muted),
                )
            }
        }
        SetupSection(Session.deviceSupported && !a11y && !state.overlayConnected, onOpenAccessibility, onOpenAppInfo)
        NowShading(state, presets, previewMax)
    }
}

@Composable
private fun SetupSection(visible: Boolean, onOpenAccessibility: () -> Unit, onOpenAppInfo: () -> Unit) {
    AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val icon by AppIcon.current.collectAsStateWithLifecycle()
        Section(null) {
            TiltLogo(icon, 132.dp)
        }
    }
    AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Section("Turn on Shaderlay in Accessibility") {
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

private fun prettySegment(part: String): String = when (part) {
    "crt" -> "CRT"
    "ntsc" -> "NTSC"
    "pal" -> "PAL"
    "vhs" -> "VHS"
    "hdr" -> "HDR"
    "." -> "Basic"
    else -> part.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
}

private fun prettyCategory(p: Preset): String {
    val c = p.category.split('/').joinToString(" · ") { prettySegment(it) }
    return if (p.source == Source.Bundled) c else "${p.source.label} · $c"
}

/**
 * Laid over the preview while a shader compiles: the preview dims and a bar in the icon's color
 * sweeps across it. It sits on top rather than taking space, so nothing around it moves.
 * Compiling has no measurable progress, so the bar sweeps; the line under it says how much work
 * it is and how long it's taken.
 */
@Composable
private fun CompileOverlay(state: SessionState) {
    val icon by AppIcon.current.collectAsStateWithLifecycle()
    val shown by animateFloatAsState(if (state.loadingPreset) 1f else 0f, tween(260), label = "compiling")
    if (shown == 0f) return
    var seconds by remember(state.compileStartedAt) { mutableIntStateOf(0) }
    LaunchedEffect(state.compileStartedAt, state.loadingPreset) {
        while (state.loadingPreset) {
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
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = shown }.background(Ink.ground.copy(alpha = 0.62f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Canvas(Modifier.fillMaxWidth().height(5.dp).clip(Shapes.pill).background(Ink.raised)) {
                val w = size.width * 0.35f
                drawRoundRect(
                    icon.hue,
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
                },
                style = Type.small.copy(color = Ink.text),
            )
        }
    }
}

/** The screen's question: what is shading my games, and what does it look like? */
@Composable
private fun NowShading(state: SessionState, presets: List<Preset>, previewMax: Int) {
    val preset = presets.firstOrNull { it.path == state.profile.preset }
    val name = preset?.name ?: state.profile.preset?.let { File(it).nameWithoutExtension } ?: "No shader"
    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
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
        ShaderPreview(previewMax) { CompileOverlay(state) }
        GameFacts(state, stacked = false)
        val err = state.startError ?: state.presetError ?: state.status?.error
        AnimatedVisibility(err != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(
                err.orEmpty(),
                style = Type.small.copy(color = Ink.negative),
                modifier = Modifier.clip(Shapes.inner).background(Ink.negativeBg).padding(12.dp),
            )
        }
    }
}

/** "7×" for a whole-number scale, "7.5×" or "6.75×" otherwise. */
private fun scaleText(onScreen: Int, original: Int): String {
    if (original <= 0) return "—"
    val k = onScreen.toFloat() / original
    if (abs(k - k.roundToInt()) < 0.02f) return "${k.roundToInt()}×"
    return String.format(Locale.US, "%.2f", k).trimEnd('0').trimEnd('.') + "×"
}

/** What the engine found on screen: the game's size, its original size and the scale between. */
@Composable
private fun GameFacts(state: SessionState, stacked: Boolean) {
    // On this screen the overlay is hidden and no game is visible, so show the last one measured.
    val past = state.uiVisible && state.lastGame != null
    val s = if (past) state.lastGame else state.status
    val c = s?.content
    val n = s?.native
    val measured = (state.running || past) && c != null && n != null
    val game = if (measured) "${c!![2]} × ${c[3]}" else "—"
    val original = if (measured) (if (s!!.nativeEstimated) "~" else "") + "${n!![0]} × ${n[1]}" else "—"
    val scale = if (measured && !s!!.nativeEstimated) {
        val sx = scaleText(c!![2], n!![0])
        val sy = scaleText(c[3], n[1])
        if (sx == sy) sx else "$sx $sy"
    } else {
        "—"
    }
    @Composable
    fun Fact(modifier: Modifier, label: String, value: String) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = Type.small)
            Crossfade(value, label = label) { Text(it, style = Type.stat.copy(color = if (it == "—") Ink.faint else Ink.text), maxLines = 1) }
        }
    }
    /** Label and value on one line, for columns too narrow to put three values side by side. */
    @Composable
    fun FactLine(label: String, value: String) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = Type.small, modifier = Modifier.weight(1f))
            Crossfade(value, label = label) { Text(it, style = Type.stat.copy(color = if (it == "—") Ink.faint else Ink.text), maxLines = 1) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(if (stacked) 14.dp else 8.dp)) {
        if (stacked) {
            Fact(Modifier, "Game on screen", game)
            Fact(Modifier, "Original", original)
            Fact(Modifier, "Scale", scale)
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Three sizes like "1200 × 1080" side by side need about 360dp; below that
                // they were cut to "1200 ×" (a landscape Retroid Pocket Classic).
                if (maxWidth >= 360.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Fact(Modifier.weight(1.2f), "Game on screen", game)
                        Fact(Modifier.weight(1.2f), "Original", original)
                        Fact(Modifier.weight(0.8f), "Scale", scale)
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FactLine("Game on screen", game)
                        FactLine("Original", original)
                        FactLine("Scale", scale)
                    }
                }
            }
        }
        val note = when {
            state.running && state.status?.rotationMismatch == true ->
                "Paused: screen rotation is out of sync. Rotate the device to fix it."
            past && s!!.nativeEstimated -> "From the last game. Its size couldn't be measured, so the shader got a retro-sized estimate."
            past -> "From the last game you played."
            !state.running -> "Switch Shaderlay on and open a game to measure it."
            state.uiVisible -> "Measured once a game is on screen."
            c == null || n == null -> "Looking for the game…"
            s.nativeEstimated -> "Couldn't measure this image, so the shader gets a retro-sized estimate."
            else -> null
        }
        AnimatedVisibility(note != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(note.orEmpty(), style = Type.small)
        }
    }
}

/** How a tilt shader finds level. Only offered while the shader reads the motion sensors. */
@Composable
private fun TiltSection(state: SessionState) {
    Section(null) {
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

/** Says which settings a page changes when an app has its own. */
@Composable
private fun ProfileNote(state: SessionState) {
    val context = LocalContext.current
    AnimatedVisibility(
        state.editingKey != ProfileStore.DEFAULT,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Text(
            "These apply only in ${appLabel(context, state.editingKey)}.",
            style = Type.body.copy(color = Ink.muted),
        )
    }
}

@Composable
internal fun Segments(label: String?, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (label != null) Text(label, style = Type.bodyMedium)
        Row(
            Modifier.fillMaxWidth().clip(Shapes.pill).background(Ink.surface).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { (value, text) ->
                val on = value == selected
                val bg by animateColorAsState(if (on) Ink.raised else Color.Transparent, label = "seg")
                val fg by animateColorAsState(if (on) Ink.text else Ink.nav, label = "segfg")
                Box(
                    Modifier.weight(1f).focusRing().clip(Shapes.pill).background(bg)
                        .clickable { onSelect(value) }.height(38.dp),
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
        Spacer(Modifier.width(12.dp))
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
private fun PlacementSection(state: SessionState) {
    val c = state.profile.config
    fun set(f: (AreaConfig) -> AreaConfig) = Session.setConfig(f(c))
    ProfileNote(state)
    Section(null) {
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
                Modifier.focusRing().clip(Shapes.pill).background(Ink.surface).clickable { open = true }
                    .height(40.dp).padding(horizontal = 16.dp),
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
private fun ScreenshotSection(state: SessionState) {
    val context = LocalContext.current
    fun send(action: String) = context.startService(Intent(context, OverlayService::class.java).setAction(action))
    Section(null) {
        Text(
            "The usual screenshot buttons skip the shader. While playing, use the notification's Screenshot button.",
            style = Type.body.copy(color = Ink.muted),
        )
        Row { SecondaryPill("Save the shaded image", enabled = state.running) { send(OverlayService.ACTION_SNAPSHOT) } }
    }
}

// ---- Right column ----

@Composable
private fun BrowserPane(
    modifier: Modifier,
    tabs: List<String>,
    tab: String,
    onTab: (String) -> Unit,
    state: SessionState,
    library: ShaderLibrary,
    /** On portrait screens the left column becomes the first tab. */
    overview: (@Composable (Modifier) -> Unit)?,
) {
    val current = if (tab in tabs) tab else tabs.first()
    Column(modifier) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            tabs.forEach { t ->
                val on = t == current
                val fg by animateColorAsState(if (on) Ink.text else Ink.faint, label = "tab")
                val bar by animateColorAsState(if (on) Ink.text else Color.Transparent, label = "bar")
                val count = state.params.count { it.maximum > it.minimum }
                Column(
                    Modifier.focusRing(Shapes.inner).clip(Shapes.inner).clickable { onTab(t) }
                        .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(t, style = Type.tab.copy(color = fg), maxLines = 1)
                        if (t == TAB_PARAMS && count > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text("$count", style = Type.small.copy(color = Ink.faint))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.height(2.dp).width(24.dp).background(bar))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Crossfade(current, label = "pane") { t ->
                when (t) {
                    TAB_NOW -> overview?.invoke(Modifier.fillMaxSize())
                    TAB_PARAMS -> ParamList(state)
                    else -> PresetList(state, library)
                }
            }
        }
    }
}

/** A row of folder choices that scrolls sideways; null is "all". */
@Composable
private fun FolderChips(options: List<Triple<String?, String, Int>>, selected: String?, onSelect: (String?) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        items(options, key = { it.first ?: "\u0000" }) { (value, text, count) ->
            val on = value == selected
            val bg by animateColorAsState(if (on) Ink.text else Ink.surface, label = "chip")
            val fg by animateColorAsState(if (on) Ink.ground else Ink.nav, label = "chipfg")
            Row(
                Modifier.focusRing().clip(Shapes.pill).background(bg).clickable { onSelect(value) }
                    .height(40.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text, style = Type.bodyMedium.copy(color = fg), maxLines = 1)
                Spacer(Modifier.width(7.dp))
                Text("$count", style = Type.small.copy(color = fg.copy(alpha = 0.6f)), maxLines = 1)
            }
        }
    }
}

private fun topFolder(p: Preset) = p.category.substringBefore('/')

private fun subFolder(p: Preset) = p.category.substringAfter('/', "").substringBefore('/')

@Composable
private fun PresetList(state: SessionState, library: ShaderLibrary) {
    val presets by library.presets.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var sub by rememberSaveable { mutableStateOf<String?>(null) }
    val tops = remember(presets) {
        val counts = presets.groupingBy { topFolder(it) }.eachCount()
        listOf(Triple<String?, String, Int>(null, "All", presets.size)) +
            // Basic first, then the biggest folders (CRT, handheld) ahead of one-preset ones.
            counts.keys.sortedWith(compareBy({ it != "." }, { -counts.getValue(it) }, { prettySegment(it).lowercase() }))
                .map { Triple(it, prettySegment(it), counts.getValue(it)) }
    }
    val subs = remember(presets, folder) {
        val f = folder ?: return@remember emptyList()
        val inside = presets.filter { topFolder(it) == f }
        val counts = inside.filter { subFolder(it).isNotEmpty() }.groupingBy { subFolder(it) }.eachCount()
        if (counts.size < 2) {
            emptyList()
        } else {
            listOf(Triple<String?, String, Int>(null, "All ${prettySegment(f)}", inside.size)) +
                counts.keys.sortedBy { prettySegment(it).lowercase() }.map { Triple(it, prettySegment(it), counts.getValue(it)) }
        }
    }
    val filtered = remember(presets, query, folder, sub) {
        val q = query.trim().lowercase()
        presets.filter { p ->
            (folder == null || topFolder(p) == folder) &&
                (sub == null || subFolder(p) == sub) &&
                (q.isEmpty() || q in p.name.lowercase() || q in p.category.lowercase())
        }
    }
    // Category headers interleaved with presets, worked out once per list rather than on every
    // recomposition: thousands of presets make this slow.
    val rows: List<Any> = remember(filtered) {
        buildList {
            var lastHeader: String? = null
            for (p in filtered) {
                val header = prettyCategory(p)
                if (header != lastHeader) {
                    lastHeader = header
                    add(header)
                }
                add(p)
            }
        }
    }
    val selected = state.profile.preset
    Box {
    Column {
        FolderChips(tops, folder) { folder = it; sub = null }
        AnimatedVisibility(subs.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Box(Modifier.padding(top = 8.dp)) { FolderChips(subs, sub) { sub = it } }
        }
        Spacer(Modifier.height(12.dp))
        SearchField(query, "Search ${filtered.size} shaders") { query = it }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            item(key = "none") {
                PresetRow("None", "The game as it is", selected == null) { Session.selectPreset(null) }
            }
            items(
                rows,
                key = { if (it is Preset) it.path else "h:$it" },
                contentType = { if (it is Preset) 1 else 0 },
            ) { row ->
                if (row is Preset) {
                    PresetRow(row.name, null, selected == row.path) { Session.selectPreset(row.path) }
                } else {
                    Text(row as String, style = Type.small, modifier = Modifier.padding(start = 12.dp, top = 18.dp, bottom = 4.dp))
                }
            }
            if (filtered.isEmpty()) {
                item { Text("No shader matches “$query” here.", style = Type.body.copy(color = Ink.muted), modifier = Modifier.padding(12.dp)) }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
    // Over the top edge rather than above the list, so the list doesn't move while it compiles.
    ThinCompileBar(state.loadingPreset, Modifier.align(Alignment.TopCenter).offset(y = (-6).dp))
    }
}

/** A thin sweeping bar in the icon's color, faded in while a shader compiles. Takes no space. */
@Composable
private fun ThinCompileBar(loading: Boolean, modifier: Modifier) {
    val icon by AppIcon.current.collectAsStateWithLifecycle()
    val shown by animateFloatAsState(if (loading) 1f else 0f, tween(260), label = "thin")
    if (shown == 0f) return
    val sweep = androidx.compose.animation.core.rememberInfiniteTransition(label = "thin")
    val x by sweep.animateFloat(
        initialValue = -0.35f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable<Float>(
            tween(1100, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        ),
        label = "x",
    )
    Canvas(modifier.fillMaxWidth().height(3.dp).graphicsLayer { alpha = shown }.clip(Shapes.pill)) {
        drawRoundRect(
            icon.hue,
            topLeft = Offset(x * size.width, 0f),
            size = Size(size.width * 0.35f, size.height),
            cornerRadius = CornerRadius(size.height / 2),
        )
    }
}

@Composable
internal fun SearchField(value: String, placeholder: String, onChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = Type.body,
        cursorBrush = SolidColor(Ink.text),
        modifier = Modifier.fillMaxWidth().focusRing().clip(Shapes.pill).background(Ink.surface).height(44.dp),
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = 18.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = Type.body.copy(color = Ink.faint))
                inner()
            }
        },
    )
}

@Composable
private fun PresetRow(name: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) Ink.surface else Color.Transparent, label = "row")
    Row(
        Modifier.fillMaxWidth().focusRing(Shapes.inner).clip(Shapes.inner).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.bodyMedium.copy(color = if (selected) Ink.text else Ink.nav))
            if (detail != null) Text(detail, style = Type.small)
        }
        AnimatedVisibility(selected, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Ink.phosphor))
        }
    }
}

@Composable
private fun ParamList(state: SessionState) {
    Column(Modifier.padding(horizontal = 12.dp)) {
        when {
            state.profile.preset == null -> Hint("Pick a shader to see its settings.")
            state.paramsError != null -> Hint(state.paramsError)
            state.params.isEmpty() -> Hint("This shader has no settings.")
            else -> {
                val changed = state.params.count { it.value != it.initial }
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                    item { Spacer(Modifier.height(16.dp)) }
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
        Text(label, style = Type.small.copy(color = Ink.faint), modifier = Modifier.padding(top = 20.dp, bottom = 2.dp))
        return
    }
    val name = p.description.trim().removePrefix(prefix).trim().replaceFirstChar { it.uppercase() }
    var local by remember(p.id, p.value) { mutableFloatStateOf(p.value) }

    // On/off parameters read better as a switch.
    if (p.minimum == 0f && p.maximum == 1f && p.step == 1f) {
        Box(Modifier.padding(top = 8.dp)) {
            ToggleRow(name, null, local >= 0.5f) { on ->
                local = if (on) 1f else 0f
                Session.setParam(p.id, local)
            }
        }
        return
    }

    val stepCount = if (p.step > 0f) ((p.maximum - p.minimum) / p.step).toInt() - 1 else 0
    Column(Modifier.padding(top = 12.dp)) {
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
            thumb = { Box(Modifier.size(20.dp).clip(CircleShape).background(Ink.text)) },
            track = { st ->
                SliderDefaults.Track(
                    sliderState = st,
                    colors = colors,
                    modifier = Modifier.height(4.dp),
                    drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp,
                )
            },
            modifier = Modifier.height(36.dp).focusRing(),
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
    val presets by library.presets.collectAsStateWithLifecycle()
    LaunchedEffect(presets) { imported = library.importedFolders() }
    val counts = presets.groupingBy { it.source }.eachCount()

    Column(
        Modifier.padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        LibraryRow("Included", "${counts[Source.Bundled] ?: 0} presets picked for handhelds")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryRow(
                "Your folders",
                if (imported.isEmpty()) {
                    "Copy in a folder of .slangp presets, like RetroArch's shaders"
                } else {
                    "${counts[Source.Imported] ?: 0} presets from ${imported.size} folder${if (imported.size == 1) "" else "s"}"
                },
            ) {
                SecondaryPill("Import", onClick = onImportFolder)
            }
            imported.forEach { name ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = Type.body, modifier = Modifier.weight(1f))
                    TextAction("Remove") { scope.launch { library.removeImported(name) } }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun LibraryRow(title: String, detail: String, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.section)
            Text(detail, style = Type.body.copy(color = Ink.muted))
        }
        Spacer(Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}
