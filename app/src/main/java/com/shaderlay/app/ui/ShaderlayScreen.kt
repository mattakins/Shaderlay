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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.DpOffset
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.input.pointer.pointerInput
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
import com.shaderlay.app.shaders.FullDownload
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
    Shortcut("Pause shortcut"),
    Tilt("Tilt"),
    Library("Library"),
    About("Shaderlay"),
}

@Composable
fun ShaderlayScreen(
    library: ShaderLibrary,
    accessibilityOn: StateFlow<Boolean>,
    notificationsOn: StateFlow<Boolean>,
    messages: MutableStateFlow<String?>,
    onImportFolder: () -> Unit,
    onRunSetup: (SetupMode) -> Unit,
) {
    val state by Session.state.collectAsStateWithLifecycle()
    val a11y by accessibilityOn.collectAsStateWithLifecycle()
    val notifs by notificationsOn.collectAsStateWithLifecycle()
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
            val gutter = if (wide) 22.dp else 18.dp
            val previewMax = (maxHeight.value * if (wide) 0.8f else 0.68f).roundToInt()
            val ready = Session.deviceSupported && (a11y || state.overlayConnected)
            // The preview pauses while a page covers it.
            val overview: @Composable (Modifier) -> Unit = { m ->
                Overview(m, state, presets, a11y, notifs, previewMax, page == null) { onRunSetup(SetupMode.Finish) }
            }
            // A tilt page left open after switching to a shader without tilt has nothing to show.
            if (page == Page.Tilt && !state.editingUsesSensors) page = null
            // The last page shown, so it can slide away after `page` is cleared.
            var shownPage by remember { mutableStateOf(page) }
            if (page != null) shownPage = page
            Column(Modifier.padding(horizontal = gutter)) {
                TopBar(state, ready, compact = small, page = page, onHome = { page = null }) { page = it }
                // Home stays composed under the pages, so going back doesn't rebuild it (that
                // was a 400 ms frame); a page slides over it on the ground color.
                Box(Modifier.fillMaxSize()) {
                    if (wide) {
                        if (tab == TAB_NOW) tab = TAB_SHADERS
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            // A little more for the preview; the shader and parameter lists still
                            // need room for long names and sliders.
                            overview(Modifier.weight(0.52f).fillMaxHeight())
                            BrowserPane(Modifier.weight(0.48f).fillMaxHeight(), listOf(TAB_SHADERS, TAB_PARAMS), tab, { tab = it }, state, library, null)
                        }
                    } else {
                        BrowserPane(Modifier.fillMaxSize(), listOf(TAB_NOW, TAB_SHADERS, TAB_PARAMS), tab, { tab = it }, state, library, overview)
                    }
                    // Not the Column-scoped overload: this sits in a Box.
                    androidx.compose.animation.AnimatedVisibility(
                        visible = page != null,
                        enter = fadeIn(tween(200)) + slideInHorizontally(tween(220)) { w -> w / 12 },
                        exit = fadeOut(tween(160)) + slideOutHorizontally(tween(180)) { w -> w / 12 },
                    ) {
                        val p = shownPage ?: return@AnimatedVisibility
                        // Covers home completely and takes the touches.
                        Box(Modifier.fillMaxSize().background(Ink.ground).pointerInput(Unit) {}) {
                            PageView(p, onBack = { page = null }) {
                                when (p) {
                                    Page.Apps -> RulesPane(state, onEditApp = { page = null })
                                    Page.Placement -> SettingsPage { PlacementSection(state) }
                                    Page.Shortcut -> SettingsPage {
                                        Text(
                                            "Emulator menus and other screens look wrong through a shader. Press these buttons together to pause shading, and again to resume. It also pauses by itself while the notification shade or the keyboard is open.",
                                            style = Type.body.copy(color = Ink.muted),
                                        )
                                        ShortcutEditor(a11y = a11y || state.overlayConnected)
                                    }
                                    Page.Tilt -> SettingsPage { TiltSection(state) }
                                    Page.Library -> LibraryPane(library, onImportFolder, messages)
                                    // Setup replaces this screen; it comes back home, not to this page.
                                    Page.About -> AboutPane { onRunSetup(SetupMode.Again) }
                                }
                            }
                        }
                    }
                    // Under the top bar, over everything else, so it shows on pages too.
                    TopLoadBar(state.loadingPreset, Modifier.align(Alignment.TopCenter))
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
private fun TopBar(state: SessionState, ready: Boolean, compact: Boolean, page: Page?, onHome: () -> Unit, onPage: (Page) -> Unit) {
    val context = LocalContext.current
    val appsDetail = if (state.editingKey == ProfileStore.DEFAULT) {
        "Where it shades"
    } else {
        "Editing ${rememberAppLabel(state.editingKey)}"
    }
    Row(Modifier.fillMaxWidth().height(if (compact) 60.dp else 68.dp), verticalAlignment = Alignment.CenterVertically) {
        LogoMenu(
            showName = !compact,
            current = page,
            showTilt = state.editingUsesSensors,
            appsDetail = appsDetail,
            onHome = onHome,
            onPage = onPage,
        )
        Spacer(Modifier.weight(1f))
        PowerToggle(on = state.running, starting = state.starting, enabled = ready && !state.starting, compact = compact, paused = state.paused) {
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
private fun AboutPane(onRunSetup: () -> Unit) {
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
        Section("Setup") {
            Text("Walk through permissions, apps and the shader library again.", style = Type.body.copy(color = Ink.muted))
            Box { SecondaryPill("Run setup again", onClick = onRunSetup) }
        }
    }
}

private fun appLabel(context: Context, pkg: String): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
}.getOrDefault(pkg)

/** A count with thousands separators: "2,662". */
private fun count(n: Int?): String = String.format(Locale.US, "%,d", n ?: 0)

/** An app's name, looked up once per package rather than on every recomposition. */
@Composable
private fun rememberAppLabel(pkg: String): String {
    val context = LocalContext.current
    return remember(pkg) { appLabel(context, pkg) }
}


/** Scales down a little under the finger or the A button, and springs back on release. */
@Composable
private fun Modifier.pressable(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, tween(if (pressed) 100 else 220, easing = Motion.out), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
internal fun PrimaryPill(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bg by animateColorAsState(if (enabled) Ink.text else Ink.raised, label = "pbg")
    val fg by animateColorAsState(if (enabled) Ink.ground else Ink.faint, label = "pfg")
    val interaction = remember { MutableInteractionSource() }
    Box(
        // The press scale and the focus ring are the feedback; a ripple would gray the white pill.
        modifier.pressable(interaction).focusRing().clip(Shapes.pill).background(bg)
            .clickable(interaction, null, enabled = enabled, onClick = onClick)
            .height(44.dp).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(text, label = "ptext") { Text(it, style = Type.bodyMedium.copy(color = fg), maxLines = 1) }
    }
}

@Composable
internal fun SecondaryPill(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.pressable(interaction).focusRing().clip(Shapes.pill).background(Ink.raised)
            .clickable(interaction, LocalIndication.current, enabled = enabled, onClick = onClick)
            .height(42.dp).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.bodyMedium.copy(color = if (enabled) Ink.text else Ink.faint), maxLines = 1)
    }
}

@Composable
internal fun TextAction(text: String, color: Color = Ink.muted, onClick: () -> Unit) {
    Text(
        text,
        style = Type.bodyMedium.copy(color = color),
        maxLines = 1,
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
    notifs: Boolean,
    previewMax: Int,
    previewActive: Boolean,
    onFinishSetup: () -> Unit,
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
        val missing = listOfNotNull(
            if (!a11y && !state.overlayConnected) "Accessibility is off, so Shaderlay can't draw over games." else null,
            if (!notifs) "Notifications are off, so there's no Screenshot or Stop while you play." else null,
        )
        FinishSetupCard(Session.deviceSupported && missing.isNotEmpty(), missing, onFinishSetup)
        NowShading(state, presets, previewMax, previewActive)
    }
}

/** Steps that came undone after setup (an update or force-stop turns Accessibility off). */
@Composable
private fun FinishSetupCard(visible: Boolean, missing: List<String>, onFinish: () -> Unit) {
    AnimatedVisibility(visible, enter = expandVertically(tween(360, easing = Motion.expo)) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(
            Modifier.fillMaxWidth().clip(Shapes.card).background(Ink.surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Finish setup", style = Type.section)
            missing.forEach { Text(it, style = Type.body.copy(color = Ink.muted)) }
            Spacer(Modifier.height(4.dp))
            Box { PrimaryPill("Finish setup", onClick = onFinish) }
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

/** The screen's question: what is shading my games, and what does it look like? */
@Composable
private fun NowShading(state: SessionState, presets: List<Preset>, previewMax: Int, previewActive: Boolean) {
    val preset = presets.firstOrNull { it.path == state.profile.preset }
    val name = preset?.name ?: state.profile.preset?.let { File(it).nameWithoutExtension } ?: "No shader"
    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Crossfade(name, label = "name") { Text(it, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            val context = LocalContext.current
            // While it compiles, the line says how much work it is and how long it's taken; the
            // bar across the top shows that it's happening.
            val line = compileText(state) ?: listOfNotNull(
                when {
                    preset != null -> prettyCategory(preset)
                    state.profile.preset == null -> "Pick one from the list"
                    else -> "Preset file missing"
                },
                // With the All apps button gone, say here when one app's own settings are on show.
                if (state.editingKey != ProfileStore.DEFAULT) "${rememberAppLabel(state.editingKey)} only" else null,
            ).joinToString(" · ")
            Crossfade(line.startsWith("Compiling"), label = "line") { compiling ->
                Text(line, style = Type.small.copy(color = if (compiling) Ink.text else Ink.muted), maxLines = 1)
            }
        }
        ShaderPreview(previewMax, active = previewActive)
        GameFacts(state)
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
private fun GameFacts(state: SessionState) {
    // Only when something needs the player: the full readout lives on the Placement page.
    val m = measurement(state)
    val note = when {
        state.running && state.status?.rotationMismatch == true ->
            "Paused: screen rotation is out of sync. Rotate the device to fix it."
        m != null && m.estimated ->
            "Couldn't measure this game's pixels, so the shader is using an estimate. Set it in Placement."
        else -> null
    }
    AnimatedVisibility(note != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Text(note.orEmpty(), style = Type.small)
    }
}

/** What detection found: the game's size on screen, its original size and the scale. */
private class Measurement(val game: String, val original: String, val scale: String?, val estimated: Boolean, val past: Boolean) {
    override fun toString() = buildString {
        append("$game on screen · $original original")
        if (scale != null) append(" · $scale")
        if (estimated) append(" (estimated)")
        if (past) append(" · last game")
    }
}

/** The current game's measurement, or on Shaderlay's own screen the last game's; null if none. */
private fun measurement(state: SessionState): Measurement? {
    val past = state.uiVisible && state.lastGame != null
    val s = (if (past) state.lastGame else state.status) ?: return null
    val c = s.content ?: return null
    val n = s.native ?: return null
    if (!state.running && !past) return null
    val scale = if (s.nativeEstimated) {
        null
    } else {
        val sx = scaleText(c[2], n[0])
        val sy = scaleText(c[3], n[1])
        if (sx == sy) sx else "$sx $sy"
    }
    return Measurement("${c[2]} × ${c[3]}", "${n[0]} × ${n[1]}", scale, s.nativeEstimated, past)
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
            "These apply only in ${rememberAppLabel(state.editingKey)}.",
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
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OriginalSizePicker(c.nativeOverride) { size -> set { it.copy(nativeOverride = size) } }
                // What detection found, so a wrong guess is easy to spot and override.
                Text(
                    measurement(state)?.let { "Measured: $it" } ?: "Measured once a game is on screen.",
                    style = Type.small.copy(fontFeatureSettings = "tnum"),
                )
            }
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
    BoxWithConstraints(modifier) {
    // In the narrow landscape column the parameter count would run off the edge.
    val showCount = maxWidth >= 250.dp
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            tabs.forEach { t ->
                val on = t == current
                val fg by animateColorAsState(if (on) Ink.text else Ink.faint, label = "tab")
                val bar by animateColorAsState(if (on) Ink.text else Color.Transparent, label = "bar")
                val count = state.params.count { it.maximum > it.minimum }
                Column(
                    Modifier.focusRing(Shapes.inner).clip(Shapes.inner).clickable { onTab(t) }
                        .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(t, style = Type.tab.copy(color = fg), maxLines = 1)
                        if (t == TAB_PARAMS && count > 0 && showCount) {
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

/** A group heading in the shader list: a unique [key] and the [label] shown. */
private class Header(val key: String, val label: String)

private fun topFolder(p: Preset) = p.category.substringBefore('/')

private fun subFolder(p: Preset) = p.category.substringAfter('/', "").substringBefore('/')

@Composable
internal fun PresetList(
    state: SessionState,
    library: ShaderLibrary,
    /** The "None" row; setup leaves it out, since it asks for a shader. */
    showNone: Boolean = true,
    /** Where D-pad right goes from a shader row, so the list can be left without crossing it. */
    exitRight: FocusRequester? = null,
) {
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
            // Grouped by the raw source and folder, which are sorted together and so unique;
            // pretty names aren't ("my-shaders" and "my_shaders" read the same).
            var lastKey: String? = null
            for (p in filtered) {
                val key = "${p.source}/${p.category}"
                if (key != lastKey) {
                    lastKey = key
                    add(Header(key, prettyCategory(p)))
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
            if (showNone) {
                item(key = "none") {
                    PresetRow("None", "The game as it is", selected == null, exitRight) { Session.selectPreset(null) }
                }
            }
            items(
                rows,
                key = { if (it is Preset) it.path else "h:${(it as Header).key}" },
                contentType = { if (it is Preset) 1 else 0 },
            ) { row ->
                if (row is Preset) {
                    PresetRow(row.name, null, selected == row.path, exitRight) { Session.selectPreset(row.path) }
                } else {
                    Text((row as Header).label, style = Type.small, modifier = Modifier.padding(start = 12.dp, top = 18.dp, bottom = 4.dp))
                }
            }
            if (filtered.isEmpty()) {
                item { Text("No shader matches “$query” here.", style = Type.body.copy(color = Ink.muted), modifier = Modifier.padding(12.dp)) }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
    }
}

/** Where the compile sweep is, 0..1 across the bar; shared so every bar on screen moves together. */
@Composable
internal fun compileSweep(): Float {
    val sweep = androidx.compose.animation.core.rememberInfiniteTransition(label = "sweep")
    val x by sweep.animateFloat(
        initialValue = -0.3f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable<Float>(tween(1100, easing = Motion.out)),
        label = "x",
    )
    return x
}

/**
 * The loading bar across the top of the screen: a thin track with a segment in the icon's color
 * sweeping along it while a shader compiles. Compiling reports no progress, so it sweeps rather
 * than fills. It lies over the content and takes no space, so nothing moves when it appears.
 */
@Composable
private fun TopLoadBar(loading: Boolean, modifier: Modifier) {
    val icon by AppIcon.current.collectAsStateWithLifecycle()
    val shown by animateFloatAsState(if (loading) 1f else 0f, tween(if (loading) 200 else 320), label = "load")
    if (shown == 0f) return
    val x = compileSweep()
    Canvas(modifier.fillMaxWidth().height(3.dp).graphicsLayer { alpha = shown }.clip(Shapes.pill).background(Ink.surface)) {
        val w = size.width * 0.3f
        drawRoundRect(
            icon.hue,
            topLeft = Offset(x * size.width, 0f),
            size = Size(w, size.height),
            cornerRadius = CornerRadius(size.height / 2),
        )
    }
}

/** "Compiling 12 passes · 3s" while a shader compiles, for the line under its name. */
@Composable
private fun compileText(state: SessionState): String? {
    if (!state.loadingPreset) return null
    var seconds by remember(state.compileStartedAt) { mutableIntStateOf(0) }
    LaunchedEffect(state.compileStartedAt) {
        while (true) {
            seconds = ((android.os.SystemClock.elapsedRealtime() - state.compileStartedAt) / 1000).toInt()
            delay(250)
        }
    }
    val passes = state.compilingPasses
    return buildString {
        append(if (passes > 0) "Compiling $passes pass${if (passes == 1) "" else "es"}" else "Compiling")
        if (seconds > 0) append(" · ${seconds}s")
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
private fun PresetRow(name: String, detail: String?, selected: Boolean, exitRight: FocusRequester?, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) Ink.surface else Color.Transparent, label = "row")
    val hue = AppIcon.current.collectAsStateWithLifecycle().value.hue
    Row(
        Modifier.fillMaxWidth()
            .then(if (exitRight != null) Modifier.focusProperties { right = exitRight } else Modifier)
            .focusRing(Shapes.inner).clip(Shapes.inner).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.bodyMedium.copy(color = if (selected) Ink.text else Ink.nav))
            if (detail != null) Text(detail, style = Type.small)
        }
        AnimatedVisibility(selected, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(hue))
        }
    }
}

@Composable
private fun ParamList(state: SessionState) {
    // Fades between "no shader", an error, "no settings" and the list rather than swapping.
    val mode = when {
        state.profile.preset == null -> 0
        state.paramsError != null -> 1
        state.params.isEmpty() -> 2
        else -> 3
    }
    Crossfade(mode, label = "params", modifier = Modifier.padding(horizontal = 12.dp)) { m ->
    Column {
        when (m) {
            0 -> Hint("Pick a shader to see its settings.")
            1 -> Hint(state.paramsError.orEmpty())
            2 -> Hint("This shader has no settings.")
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
                // Keyed on the preset, not the values, which change on every slider step.
                val prefix = remember(state.profile.preset, state.params.size) { commonPrefix(state.params) }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.params, key = { it.id }) { ParamRow(it, prefix) }
                    item { Spacer(Modifier.height(16.dp)) }
                }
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

    // Rounded, not truncated: 1.0 / 0.1 is 9.999… in floats.
    val stepCount = if (p.step > 0f) ((p.maximum - p.minimum) / p.step).roundToInt() - 1 else 0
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
    val download by library.download.collectAsStateWithLifecycle()
    val running = download is FullDownload.Running
    var imported by remember { mutableStateOf(library.importedFolders()) }
    val presets by library.presets.collectAsStateWithLifecycle()
    var hasFull by remember { mutableStateOf(library.hasFullLibrary) }
    LaunchedEffect(presets, download) {
        imported = library.importedFolders()
        hasFull = library.hasFullLibrary
    }
    val counts = presets.groupingBy { it.source }.eachCount()

    Column(
        Modifier.padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        LibraryRow("Included", "${count(counts[Source.Bundled])} presets picked for handhelds")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            LibraryRow(
                "Full libretro library",
                if (hasFull) "${count(counts[Source.Full])} presets installed" else "About 2,700 presets · 55 MB download",
            ) {
                AnimatedVisibility(hasFull && !running, enter = fadeIn(), exit = fadeOut()) {
                    TextAction("Remove") { scope.launch { library.removeFull(); hasFull = false } }
                }
                SecondaryPill(if (hasFull) "Update" else "Download", enabled = !running) {
                    library.startFullDownload { err -> messages.value = err ?: "Full library installed" }
                }
            }
            AnimatedVisibility(running, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                (download as? FullDownload.Running)?.let { DownloadBar(it) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryRow(
                "Your folders",
                if (imported.isEmpty()) {
                    "Copy in a folder of .slangp presets, like RetroArch's shaders"
                } else {
                    "${count(counts[Source.Imported])} presets from ${imported.size} folder${if (imported.size == 1) "" else "s"}"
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
