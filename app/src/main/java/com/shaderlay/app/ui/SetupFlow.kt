package com.shaderlay.app.ui

import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shaderlay.app.core.AppIcon
import com.shaderlay.app.core.IconColor
import com.shaderlay.app.core.ProfileStore
import com.shaderlay.app.core.Session
import com.shaderlay.app.core.SessionState
import com.shaderlay.app.shaders.FullDownload
import com.shaderlay.app.shaders.ShaderLibrary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** How setup was opened: on first launch, from the Finish setup card, or from "Run setup again". */
enum class SetupMode { First, Finish, Again }

private enum class SetupStep { Welcome, Access, Notify, Apps, Shader, TurnOn, Pause, Tip }

/** Whether first-run setup has been finished or put off. */
object SetupStore {
    private const val KEY_DONE = "setup_done"
    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun isDone(context: Context) = prefs(context).getBoolean(KEY_DONE, false)
    fun markDone(context: Context) = prefs(context).edit().putBoolean(KEY_DONE, true).apply()
}

/** False when the system has animations off; every move then lands on its end state at once. */
private val LocalAnimate = staticCompositionLocalOf { true }

/** Width over height of the wordmark art. */
private const val WORDMARK_RATIO = 1512f / 569f

/**
 * The steps a run of setup shows, worked out once when it opens. First run skips permissions and
 * capture that are already in place, but always asks about apps and the shader.
 */
private fun stepsFor(mode: SetupMode, a11y: Boolean, notifs: Boolean, running: Boolean): List<SetupStep> = when (mode) {
    SetupMode.Again -> SetupStep.entries
    SetupMode.Finish -> listOfNotNull(
        SetupStep.Access.takeIf { !a11y },
        SetupStep.Notify.takeIf { !notifs },
    )
    SetupMode.First -> listOfNotNull(
        SetupStep.Welcome,
        SetupStep.Access.takeIf { !a11y },
        SetupStep.Notify.takeIf { !notifs },
        SetupStep.Apps,
        SetupStep.Shader,
        SetupStep.TurnOn.takeIf { !running },
        SetupStep.Pause,
        SetupStep.Tip,
    )
}

@Composable
fun SetupFlow(
    mode: SetupMode,
    library: ShaderLibrary,
    accessibilityOn: StateFlow<Boolean>,
    notificationsOn: StateFlow<Boolean>,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRequestNotifications: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val state by Session.state.collectAsStateWithLifecycle()
    val a11yFlag by accessibilityOn.collectAsStateWithLifecycle()
    val notifs by notificationsOn.collectAsStateWithLifecycle()
    val a11y = a11yFlag || state.overlayConnected
    val icon by AppIcon.current.collectAsStateWithLifecycle()
    val animate = remember { Motion.enabled(context) }

    // Fixed for the run, so a step finished along the way doesn't reshuffle the ones around it.
    val stepNames = rememberSaveable(mode) { ArrayList(stepsFor(mode, a11y, notifs, state.running).map { it.name }) }
    val steps = remember(stepNames) { stepNames.map { SetupStep.valueOf(it) } }
    var index by rememberSaveable(mode) { mutableIntStateOf(0) }

    fun finish() {
        SetupStore.markDone(context)
        onClose()
    }
    fun next() {
        if (index < steps.lastIndex) index++ else finish()
    }
    fun back() {
        if (index > 0) index-- else onClose()
    }
    // On the first run, Back from Welcome leaves the app, as on any first screen.
    BackHandler(enabled = index > 0 || mode != SetupMode.First) { back() }

    LaunchedEffect(Unit) {
        // Setup picks the shader every app shares, never one app's own.
        if (state.editingKey != ProfileStore.DEFAULT) Session.edit(ProfileStore.DEFAULT)
        if (steps.isEmpty()) onClose()
    }
    if (steps.isEmpty()) return

    CompositionLocalProvider(LocalAnimate provides animate) {
        Box(Modifier.fillMaxSize().background(Ink.ground)) {
            BoxWithConstraints(Modifier.safeDrawingPadding().fillMaxSize()) {
                val wide = maxWidth >= 600.dp && maxWidth > maxHeight
                val height = maxHeight
                Column(Modifier.fillMaxSize()) {
                    SetupHeader(
                        progress = if (steps.size <= 1) 1f else index / steps.lastIndex.toFloat(),
                        showMark = steps[index] != SetupStep.Welcome,
                        icon = icon,
                        compiling = state.loadingPreset,
                    )
                    AnimatedContent(
                        targetState = index,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        transitionSpec = {
                            // Forward slides in from the right; Back reverses it.
                            val dir = if (targetState > initialState) 1 else -1
                            (
                                slideInHorizontally(tween(560, easing = Motion.expo)) { w -> dir * w / 4 } +
                                    fadeIn(tween(320, delayMillis = 60))
                                ).togetherWith(
                                slideOutHorizontally(tween(320, easing = Motion.out)) { w -> -dir * w / 6 } +
                                    fadeOut(tween(180)),
                            ).using(SizeTransform(clip = false))
                        },
                        label = "step",
                    ) { i ->
                        // Only the step on screen moves things on. One sliding away still runs
                        // for a moment, and its timed auto-advance mustn't skip the next step.
                        val go = { if (index == i) next() }
                        val done = { if (index == i) finish() }
                        when (steps[i]) {
                            SetupStep.Welcome -> WelcomeStep(icon, onStart = go, onLater = done)
                            SetupStep.Access -> AccessStep(icon, a11y, onOpenAccessibility, onOpenAppInfo, go, go)
                            SetupStep.Notify -> NotifyStep(icon, notifs, onRequestNotifications, go, go)
                            SetupStep.Apps -> AppsStep(state, wide, go, go)
                            SetupStep.Shader -> ShaderStep(state, library, wide, height, go, go)
                            SetupStep.TurnOn -> TurnOnStep(state, a11y, onOpenAccessibility, go, go)
                            SetupStep.Pause -> PauseStep(a11y, go)
                            SetupStep.Tip -> TipStep(icon, onDone = done)
                        }
                    }
                }
            }
        }
    }
}

// ---- Frame ----

/**
 * The "S" (once past Welcome) and the thin progress bar beside it. While a shader compiles, a
 * segment sweeps along the bar's unfilled part, as the main screen's loading bar does.
 */
@Composable
private fun SetupHeader(progress: Float, showMark: Boolean, icon: IconColor, compiling: Boolean) {
    val f by animateFloatAsState(progress, tween(800, easing = Motion.expo), label = "progress")
    val sweepShown by animateFloatAsState(if (compiling) 1f else 0f, tween(if (compiling) 200 else 320), label = "sweep")
    val x = if (sweepShown > 0f) compileSweep() else 0f
    val mark by animateFloatAsState(if (showMark) 1f else 0f, tween(360, easing = Motion.out), label = "mark")
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.graphicsLayer {
                alpha = mark
                scaleX = 0.8f + 0.2f * mark
                scaleY = scaleX
            },
        ) { LogoMark(icon, 28.dp) }
        Spacer(Modifier.width(16.dp))
        Canvas(Modifier.weight(1f).height(3.dp).clip(Shapes.pill).background(Ink.surface)) {
            // A sliver even at the start, so the bar reads as a bar.
            val w = size.width * f.coerceAtLeast(0.015f)
            if (sweepShown > 0f) {
                val rest = size.width - w
                val seg = rest * 0.3f
                val sx = (w + x * rest).coerceIn(w, size.width)
                drawRoundRect(
                    icon.hue.copy(alpha = 0.7f * sweepShown),
                    topLeft = Offset(sx, 0f),
                    size = Size(seg.coerceAtMost(size.width - sx), size.height),
                    cornerRadius = CornerRadius(size.height / 2),
                )
            }
            drawRoundRect(icon.hue, size = Size(w, size.height), cornerRadius = CornerRadius(size.height / 2))
        }
    }
}

/**
 * One step: a title, a sentence, its content, and the actions pinned at the bottom. The column
 * stays about 480 dp wide, so the near-square Classic and the tall RP5 read the same.
 */
@Composable
private fun StepPage(
    title: String,
    body: String?,
    maxWidth: Dp = 480.dp,
    /** Off for steps whose content is a list that scrolls on its own. */
    scroll: Boolean = true,
    /** The control the D-pad starts on: the step's main button. */
    initialFocus: FocusRequester? = null,
    /**
     * On a landscape screen, the title and sentence sit in a column beside the content rather
     * than above it, so a list keeps its height. For steps whose content is a list.
     */
    beside: Boolean = false,
    /**
     * Shown under the title in the side column when [beside], given all the height left there:
     * the shader preview.
     */
    aside: (@Composable (maxHeight: Dp) -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val header: @Composable ColumnScope.() -> Unit = {
        Crossfade(title, label = "title", modifier = Modifier.rise(0)) {
            Text(it, style = Type.title, modifier = Modifier.semantics { heading() })
        }
        if (body != null) {
            Spacer(Modifier.height(10.dp))
            Text(body, style = Type.body, modifier = Modifier.rise(1))
        }
    }
    Column(
        Modifier.fillMaxSize().focusEntersAt(initialFocus).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (beside) {
            Row(
                Modifier.widthIn(max = maxWidth).fillMaxWidth().weight(1f).padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                if (aside != null) {
                    // The preview gets the whole height of its column; the title goes over the list.
                    BoxWithConstraints(Modifier.weight(0.5f).fillMaxHeight()) { aside(maxHeight) }
                    Column(Modifier.weight(0.5f)) {
                        header()
                        Spacer(Modifier.height(16.dp))
                        content()
                    }
                } else {
                    Column(Modifier.weight(0.38f), content = header)
                    Column(Modifier.weight(0.62f), content = content)
                }
            }
        } else {
            Column(
                Modifier.widthIn(max = maxWidth).fillMaxWidth().weight(1f)
                    .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(top = 6.dp),
            ) {
                header()
                Spacer(Modifier.height(24.dp))
                content()
            }
        }
        Row(
            Modifier.widthIn(max = maxWidth).fillMaxWidth().padding(top = 12.dp, bottom = 18.dp).rise(4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            content = actions,
        )
    }
}

/**
 * Arrives by rising a little and fading in, [order] beats after the step does. With animations
 * off it is simply there; nothing waits hidden.
 */
private fun Modifier.rise(order: Int, base: Long = 110L): Modifier = composed {
    if (!LocalAnimate.current) return@composed this
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(base + order * 70L)
        p.animateTo(1f, tween(620, easing = Motion.expo))
    }
    val dy = with(LocalDensity.current) { 22.dp.toPx() }
    graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * dy
    }
}

/**
 * The first D-pad press lands on [target] rather than on the first control in the layout (which
 * would be "Set up later"). Touch leaves Android with nothing focused, so this is the usual way in.
 */
private fun Modifier.focusEntersAt(target: FocusRequester?): Modifier =
    if (target == null) this else focusProperties { onEnter = { runCatching { target.requestFocus() } } }.focusGroup()

/** Puts controller focus on the step's main button once it arrives, so A presses it. */
@Composable
private fun rememberStepFocus(): FocusRequester {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { focus.requestFocus() }
    }
    return focus
}

@Composable
private fun LaterAction(onLater: () -> Unit) = TextAction("Set up later", onClick = onLater)

// ---- Welcome ----

@Composable
private fun WelcomeStep(icon: IconColor, onStart: () -> Unit, onLater: () -> Unit) {
    val focus = rememberStepFocus()
    Column(
        Modifier.fillMaxSize().focusEntersAt(focus).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.weight(1f).widthIn(max = 480.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
            // As large as the column allows, leaving room for the logo and the line under it.
            val logo = if (maxHeight < 340.dp) 88.dp else 112.dp
            val markWidth = minOf(maxWidth, 440.dp, (maxHeight - logo - 96.dp) * WORDMARK_RATIO).coerceAtLeast(200.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PowerOnWordmark(icon, Modifier.width(markWidth))
                Spacer(Modifier.height(20.dp))
                IconRow(icon, if (logo < 112.dp) 68.dp else 80.dp, Modifier.rise(0, base = 820L))
                Spacer(Modifier.height(22.dp))
                Text(
                    "RetroArch shaders over any app on your handheld.",
                    style = Type.tab,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.rise(1, base = 820L),
                )
            }
        }
        Row(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 12.dp, bottom = 18.dp).rise(3, base = 820L),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            LaterAction(onLater)
            PrimaryPill("Set up", modifier = Modifier.focusRequester(focus), onClick = onStart)
        }
    }
}

/**
 * The four icon colors side by side, each a tilt logo. Picking one sets the launcher icon, and
 * the wordmark above switches to it. The chosen one is larger and ringed; the rest are dimmed.
 */
@Composable
private fun IconRow(selected: IconColor, size: Dp, modifier: Modifier) {
    val context = LocalContext.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconColor.entries.forEach { c ->
            val on = c == selected
            val scale by animateFloatAsState(if (on) 1f else 0.84f, tween(320, easing = Motion.out), label = "scale")
            val dim by animateFloatAsState(if (on) 1f else 0.65f, tween(260), label = "dim")
            val ring by animateColorAsState(if (on) c.hue else Color.Transparent, tween(260), label = "ring")
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(size * 0.26f)
            Box(
                Modifier.size(size)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        alpha = dim
                    }
                    .focusRing(shape)
                    .border(2.dp, ring, shape)
                    .clip(shape)
                    .selectable(selected = on, role = Role.RadioButton) { AppIcon.select(context.applicationContext, c) }
                    .semantics { contentDescription = "${c.label} icon" }
                    .padding(4.dp),
            ) {
                TiltLogo(c, size - 8.dp)
            }
        }
    }
}

/**
 * The wordmark switching on like a CRT: a bright line draws across, opens into the picture,
 * and the picture flickers once as it settles.
 */
@Composable
private fun PowerOnWordmark(icon: IconColor, modifier: Modifier) {
    val animate = LocalAnimate.current
    val t = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!animate) return@LaunchedEffect
        delay(180)
        t.animateTo(1f, tween(1250, easing = LinearEasing))
    }
    val v = t.value
    // 0-0.2: the line draws out. 0.2-0.62: it opens into the picture. 0.62-1: one flicker.
    val line = Motion.out.transform((v / 0.2f).coerceIn(0f, 1f))
    val open = Motion.expo.transform(((v - 0.2f) / 0.42f).coerceIn(0f, 1f))
    val flicker = when {
        v < 0.66f -> 1f
        v < 0.7f -> 0.55f
        v < 0.76f -> 1f
        v < 0.79f -> 0.8f
        else -> 1f
    }
    Box(modifier.aspectRatio(WORDMARK_RATIO).semantics { contentDescription = "Shaderlay" }) {
        Crossfade(icon, label = "wordmark") { c ->
            Image(
                painterResource(c.wordmark),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleY = open.coerceAtLeast(0.01f)
                    scaleX = 0.94f + 0.06f * open
                    alpha = if (v < 0.2f) 0f else flicker
                },
            )
        }
        if (open < 1f) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width * 0.9f * line
                val h = (2.5.dp.toPx() * (1f - open)).coerceAtLeast(0.5f)
                val fade = 1f - open
                val x = (size.width - w) / 2
                val y = size.height / 2
                drawRect(icon.hue.copy(alpha = fade), Offset(x, y - h * 1.5f), Size(w, h * 3))
                drawRect(Color.White.copy(alpha = fade), Offset(x + w * 0.1f, y - h / 2), Size(w * 0.8f, h))
            }
        }
    }
}

// ---- Accessibility ----

@Composable
private fun AccessStep(
    icon: IconColor,
    on: Boolean,
    onOpen: () -> Unit,
    onAppInfo: () -> Unit,
    onNext: () -> Unit,
    onLater: () -> Unit,
) {
    // Moves on by itself once the switch is turned on, but not when arriving with it already on
    // (Back from a later step, or Run setup again).
    val arrivedOn = remember { on }
    LaunchedEffect(on) {
        if (on && !arrivedOn) {
            delay(1000)
            onNext()
        }
    }
    var help by remember { mutableStateOf(false) }
    val focus = rememberStepFocus()
    StepPage(
        title = "Turn on Shaderlay in Accessibility",
        initialFocus = focus,
        body = "It draws the shader above your games and lets touches through. It doesn't read the screen's text or what you type, and only watches buttons for your pause combo.",
        actions = {
            if (!on) LaterAction(onLater)
            PrimaryPill(if (on) "Continue" else "Open Accessibility", modifier = Modifier.focusRequester(focus)) {
                if (on) onNext() else onOpen()
            }
        },
    ) {
        SettingRowMock(icon, on, onOpen, Modifier.rise(2))
        if (Build.VERSION.SDK_INT >= 33) {
            AnimatedVisibility(!on, enter = fadeIn(), exit = shrinkVertically(tween(260)) + fadeOut(tween(160))) {
                Column(Modifier.padding(top = 14.dp).rise(3)) {
                    Box(Modifier.offset(x = (-10).dp)) {
                        TextAction(if (help) "Hide help" else "Switch grayed out?") { help = !help }
                    }
                    AnimatedVisibility(
                        help,
                        enter = expandVertically(tween(340, easing = Motion.out)) + fadeIn(tween(240, delayMillis = 80)),
                        exit = shrinkVertically(tween(240)) + fadeOut(tween(140)),
                    ) {
                        Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(
                                "Android locks it for apps installed outside an app store. In App info, open the ⋮ menu " +
                                    "at the top right, choose Allow restricted settings, then come back here.",
                                style = Type.body.copy(color = Ink.muted),
                            )
                            Box { SecondaryPill("Open App info", onClick = onAppInfo) }
                        }
                    }
                }
            }
        }
    }
}

/** Shaderlay's row in Accessibility settings, with its switch showing the real state. */
@Composable
private fun SettingRowMock(icon: IconColor, on: Boolean, onOpen: () -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // It looks like the real switch, so it acts like one: tapping it opens Accessibility,
        // where the real one is.
        Row(
            Modifier.fillMaxWidth().focusRing(Shapes.card).clip(Shapes.card).background(Ink.surface)
                .clickable(onClickLabel = "Open Accessibility settings", onClick = onOpen)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LogoTile(icon, 40.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Shaderlay", style = Type.bodyMedium)
                Crossfade(on, label = "state") { Text(if (it) "On" else "Off", style = Type.small) }
            }
            MockSwitch(on, icon.hue)
        }
        StatusLine(on, "Accessibility is on", icon.hue)
    }
}

/** A switch drawn to match Android's, moved by the real setting rather than by touch. */
@Composable
private fun MockSwitch(on: Boolean, hue: Color) {
    val track by animateColorAsState(if (on) hue else Ink.ground, tween(260), label = "track")
    val border by animateColorAsState(if (on) hue else Ink.control, tween(260), label = "border")
    val knob by animateColorAsState(if (on) Ink.ground else Ink.faint, tween(260), label = "knob")
    val x by animateDpAsState(if (on) 22.dp else 0.dp, tween(320, easing = Motion.out), label = "x")
    val d by animateDpAsState(if (on) 22.dp else 16.dp, tween(320, easing = Motion.out), label = "d")
    Box(
        Modifier.size(52.dp, 32.dp).clip(Shapes.pill).background(track).border(2.dp, border, Shapes.pill),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.offset(x = 5.dp + x + (22.dp - d) / 2).size(d).clip(CircleShape).background(knob))
    }
}

/** A short confirmation in the icon's color that appears when a step is satisfied. */
@Composable
private fun StatusLine(shown: Boolean, text: String, hue: Color) {
    AnimatedVisibility(
        shown,
        enter = expandVertically(tween(300, easing = Motion.out)) + fadeIn(tween(260, delayMillis = 120)),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(hue))
            Spacer(Modifier.width(10.dp))
            Text(text, style = Type.bodyMedium.copy(color = hue))
        }
    }
}

// ---- Notifications ----

@Composable
private fun NotifyStep(icon: IconColor, on: Boolean, onRequest: () -> Unit, onNext: () -> Unit, onLater: () -> Unit) {
    val arrivedOn = remember { on }
    LaunchedEffect(on) {
        if (on && !arrivedOn) {
            delay(900)
            onNext()
        }
    }
    val focus = rememberStepFocus()
    StepPage(
        title = "Allow notifications",
        initialFocus = focus,
        body = "Shaderlay's notification holds Screenshot, Pause and Stop while you play.",
        actions = {
            if (!on) LaterAction(onLater)
            PrimaryPill(if (on) "Continue" else "Allow notifications", modifier = Modifier.focusRequester(focus)) {
                if (on) onNext() else onRequest()
            }
        },
    ) {
        Column(Modifier.rise(2), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NotificationMock(icon, highlight = null, lit = on)
            StatusLine(on, "Notifications are allowed", icon.hue)
        }
    }
}

/**
 * Shaderlay's notification as it looks while shading, built from the same words. [highlight]
 * rings one of its buttons; [lit] brightens it once it's allowed.
 */
@Composable
private fun NotificationMock(icon: IconColor, highlight: String?, lit: Boolean = true) {
    val animate = LocalAnimate.current
    val pulse = if (highlight != null && animate) {
        rememberInfiniteTransition(label = "pulse").animateFloat(
            0.35f, 1f, infiniteRepeatable(tween(900, easing = Motion.out), RepeatMode.Reverse), label = "p",
        ).value
    } else {
        1f
    }
    val dim by animateFloatAsState(if (lit) 1f else 0.55f, tween(360), label = "dim")
    Column(
        Modifier.fillMaxWidth().clip(Shapes.card).background(Ink.surface).padding(18.dp).graphicsLayer { alpha = dim },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LogoMark(icon, 16.dp)
            Spacer(Modifier.width(8.dp))
            Text("Shaderlay · now", style = Type.small)
        }
        Spacer(Modifier.height(4.dp))
        Text("Shaderlay is on", style = Type.bodyMedium)
        Text("Shading the screen", style = Type.small)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Screenshot", "Pause", "Stop").forEach { action ->
                val on = action == highlight
                Text(
                    action,
                    style = Type.bodyMedium.copy(color = if (on) icon.hue else Ink.text),
                    maxLines = 1,
                    modifier = Modifier
                        .clip(Shapes.pill)
                        .then(
                            if (on) {
                                Modifier.background(lerp(Ink.surface, icon.hue, 0.14f))
                                    .border(2.dp, icon.hue.copy(alpha = pulse), Shapes.pill)
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

// ---- Apps ----

@Composable
private fun AppsStep(state: SessionState, wide: Boolean, onNext: () -> Unit, onLater: () -> Unit) {
    // -1 until the apps are listed.
    var count by remember { mutableIntStateOf(-1) }
    val focus = rememberStepFocus()
    StepPage(
        title = "Pick the apps to shade",
        initialFocus = focus,
        body = "Games and emulators start on. Shaderlay stays off everywhere else.",
        maxWidth = if (wide) 900.dp else 560.dp,
        scroll = false,
        beside = wide,
        actions = {
            Crossfade(count, label = "count", modifier = Modifier.weight(1f)) { n ->
                if (n >= 0) {
                    Text(
                        if (n == 1) "1 app on" else "$n apps on",
                        style = Type.figure.copy(color = if (n == 0) Ink.negative else Ink.muted),
                    )
                }
            }
            LaterAction(onLater)
            PrimaryPill("Continue", enabled = count != 0, modifier = Modifier.focusRequester(focus), onClick = onNext)
        },
    ) {
        Box(Modifier.weight(1f).rise(2)) {
            RulesPane(state, onEditApp = {}, perAppSettings = false) { count = it }
        }
    }
}

// ---- Shader ----

@Composable
private fun ShaderStep(
    state: SessionState,
    library: ShaderLibrary,
    wide: Boolean,
    height: Dp,
    onNext: () -> Unit,
    onLater: () -> Unit,
) {
    val download by library.download.collectAsStateWithLifecycle()
    val presets by library.presets.collectAsStateWithLifecycle()
    val ready = remember(presets, download) { library.hasFullLibrary }
    LaunchedEffect(Unit) {
        if (!library.hasFullLibrary && library.download.value !is FullDownload.Running) library.startFullDownload()
    }
    AnimatedContent(
        ready,
        transitionSpec = {
            (fadeIn(tween(420, delayMillis = 120)) + slideInHorizontally(tween(560, easing = Motion.expo)) { it / 8 })
                .togetherWith(fadeOut(tween(200)))
        },
        label = "library",
    ) { r ->
        if (r) PickShader(state, library, wide, height, onNext, onLater) else GetLibrary(download, library, onLater)
    }
}

@Composable
private fun GetLibrary(download: FullDownload, library: ShaderLibrary, onLater: () -> Unit) {
    val failed = download as? FullDownload.Failed
    val focus = rememberStepFocus()
    StepPage(
        title = if (failed != null) "The download stopped" else "Getting the shader library",
        initialFocus = focus.takeIf { failed != null },
        body = "About 2,700 RetroArch presets from libretro. It downloads once and works offline after.",
        actions = {
            LaterAction(onLater)
            // Focus waits on Retry; while downloading, the disabled button can't take it.
            PrimaryPill(
                if (failed != null) "Retry" else "Continue",
                enabled = failed != null,
                modifier = Modifier.focusRequester(focus),
            ) { library.startFullDownload() }
        },
    ) {
        Column(Modifier.rise(2), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when (download) {
                is FullDownload.Running -> DownloadBar(download, barHeight = 8.dp, large = true)
                is FullDownload.Failed -> Text(
                    download.error,
                    style = Type.small.copy(color = Ink.negative),
                    modifier = Modifier.clip(Shapes.inner).background(Ink.negativeBg).padding(12.dp),
                )
                FullDownload.Idle -> DownloadBar(FullDownload.Running(0, 1, estimated = true), barHeight = 8.dp, large = true)
            }
        }
    }
}

/**
 * The download's bar, filled by bytes received in the icon's color, with a bright edge where it's
 * writing, and the megabytes under it. Shared with the Library page.
 */
@Composable
internal fun DownloadBar(d: FullDownload.Running, barHeight: Dp = 4.dp, large: Boolean = false) {
    val hue = AppIcon.current.collectAsStateWithLifecycle().value.hue
    val f by animateFloatAsState(d.fraction, tween(420, easing = Motion.out), label = "download")
    Column(verticalArrangement = Arrangement.spacedBy(if (large) 12.dp else 6.dp)) {
        Canvas(Modifier.fillMaxWidth().height(barHeight).clip(Shapes.pill).background(Ink.raised)) {
            val w = size.width * f
            drawRect(hue, size = Size(w, size.height))
            if (f > 0.005f && f < 0.999f) {
                val edge = 2.dp.toPx()
                drawRect(Color.White.copy(alpha = 0.9f), Offset(w - edge, 0f), Size(edge, size.height))
            }
        }
        val mb = d.read / 1_000_000
        val total = d.total / 1_000_000
        val size = when {
            d.read == 0L -> "Connecting…"
            d.estimated -> "$mb of about $total MB"
            else -> "$mb of $total MB"
        }
        if (large) {
            // The presets arrive as the archive unpacks; their count is the figure that matters.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(
                        String.format(java.util.Locale.US, "%,d", d.presets),
                        style = Type.title.copy(fontSize = 40.sp, lineHeight = 44.sp, fontFeatureSettings = "tnum"),
                    )
                    Text("presets unpacked", style = Type.small)
                }
                Text(size, style = Type.figure.copy(color = Ink.muted))
            }
        } else {
            Text(size, style = Type.figure.copy(color = Ink.muted))
        }
    }
}

@Composable
private fun PickShader(
    state: SessionState,
    library: ShaderLibrary,
    wide: Boolean,
    height: Dp,
    onNext: () -> Unit,
    onLater: () -> Unit,
) {
    val continueFocus = remember { FocusRequester() }
    val picked = state.profile.preset
    // D-pad right leaves the list for Continue, but only once Continue can take focus.
    val exit = continueFocus.takeIf { picked != null }
    val preview: @Composable (Modifier, Int) -> Unit = { m, max ->
        ShaderPreview(max, m, active = true)
    }
    StepPage(
        title = "Pick a shader",
        body = if (wide) null else "The preview shows it on a test image. You can change it any time.",
        maxWidth = if (wide) 900.dp else 560.dp,
        scroll = false,
        beside = wide,
        aside = if (wide) {
            // As large as the column's width and the height under the title allow.
            { max -> preview(Modifier.rise(2), max.value.toInt()) }
        } else {
            null
        },
        actions = {
            Crossfade(picked?.let { File(it).nameWithoutExtension }, label = "picked", modifier = Modifier.weight(1f)) { name ->
                if (name != null) Text(name, style = Type.bodyMedium.copy(color = Ink.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            LaterAction(onLater)
            PrimaryPill("Continue", enabled = picked != null, modifier = Modifier.focusRequester(continueFocus), onClick = onNext)
        },
    ) {
        if (wide) {
            Box(Modifier.weight(1f).rise(3)) { PresetList(state, library, showNone = false, exitRight = exit) }
        } else {
            preview(Modifier.rise(2), (height.value * 0.38f).toInt())
            Spacer(Modifier.height(14.dp))
            Box(Modifier.weight(1f).rise(3)) { PresetList(state, library, showNone = false, exitRight = exit) }
        }
    }
}

// ---- Turn on ----

@Composable
private fun TurnOnStep(
    state: SessionState,
    a11y: Boolean,
    onOpenAccessibility: () -> Unit,
    onNext: () -> Unit,
    onLater: () -> Unit,
) {
    val context = LocalContext.current
    val running = state.running
    // Let the switch's power-on play out before moving on.
    val arrivedOn = remember { running }
    LaunchedEffect(running) {
        if (running && !arrivedOn) {
            delay(1400)
            onNext()
        }
    }
    val start = { com.shaderlay.app.ui.ProjectionActivity.launch(context) }
    val focus = rememberStepFocus()
    StepPage(
        title = if (running) "Shaderlay is on" else "Switch Shaderlay on",
        initialFocus = focus,
        body = if (running) {
            "It's shading the apps you picked. Open a game to see it."
        } else {
            "Android will ask to record the screen. Shaderlay only uses it to draw the shader, and saves and sends nothing."
        },
        actions = {
            if (!running) LaterAction(onLater)
            PrimaryPill(
                when {
                    running -> "Continue"
                    !a11y -> "Open Accessibility"
                    state.startError != null -> "Try again"
                    else -> "Turn on"
                },
                enabled = !state.starting,
                modifier = Modifier.focusRequester(focus),
            ) {
                when {
                    running -> onNext()
                    !a11y -> onOpenAccessibility()
                    else -> start()
                }
            }
        },
    ) {
        Text(
            if (a11y) "It asks again each time Shaderlay starts." else "Turn on Accessibility first, so Shaderlay can draw over your games.",
            style = Type.body.copy(color = Ink.muted),
            modifier = Modifier.rise(2),
        )
        Box(Modifier.fillMaxWidth().padding(vertical = 40.dp).rise(3), contentAlignment = Alignment.Center) {
            Box(Modifier.graphicsLayer { scaleX = 1.5f; scaleY = 1.5f }) {
                PowerToggle(on = running, starting = state.starting, enabled = a11y && !state.starting, compact = false) {
                    if (!running) start()
                }
            }
        }
        val err = state.startError
        AnimatedVisibility(err != null && !running, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(
                err.orEmpty(),
                style = Type.small.copy(color = Ink.negative),
                modifier = Modifier.fillMaxWidth().clip(Shapes.inner).background(Ink.negativeBg).padding(12.dp),
            )
        }
    }
}

// ---- Pause shortcut ----

@Composable
private fun PauseStep(a11y: Boolean, onNext: () -> Unit) {
    val focus = rememberStepFocus()
    StepPage(
        title = "Pause with a button combo",
        initialFocus = focus,
        body = "Emulator menus and other screens look wrong through a shader. Press these buttons together to pause shading, and again to resume.",
        actions = { PrimaryPill("Continue", modifier = Modifier.focusRequester(focus), onClick = onNext) },
    ) {
        ShortcutEditor(Modifier.rise(2), a11y)
        Spacer(Modifier.height(18.dp))
        Text(
            "It also pauses by itself while the notification shade or keyboard is open. Change it anytime from the logo menu.",
            style = Type.small,
            modifier = Modifier.rise(3),
        )
    }
}

// ---- Screenshots ----

@Composable
private fun TipStep(icon: IconColor, onDone: () -> Unit) {
    val focus = rememberStepFocus()
    StepPage(
        title = "Screenshots with the shader",
        initialFocus = focus,
        body = "Use Screenshot in Shaderlay's notification. The usual screenshot buttons leave the shader out.",
        actions = { PrimaryPill("Done", modifier = Modifier.focusRequester(focus), onClick = onDone) },
    ) {
        Box(Modifier.rise(2)) { NotificationMock(icon, highlight = "Screenshot") }
    }
}
