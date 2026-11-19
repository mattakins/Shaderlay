package com.shaderlay.app.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shaderlay.app.core.AreaConfig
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

    LaunchedEffect(message) {
        if (message != null && !message!!.endsWith("…")) {
            delay(4000)
            messages.value = null
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.safeDrawingPadding().padding(16.dp)) {
            val wide = maxWidth > 720.dp
            val controls: @Composable (Modifier) -> Unit = { m ->
                Column(m.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Header(state)
                    SetupCard(visible = !a11y && !state.overlayConnected, onOpenAccessibility, onOpenAppInfo)
                    PowerCard(state, enabled = a11y || state.overlayConnected)
                    ProfileCard(state)
                    AreaCard(state)
                    ScreenshotCard(state)
                }
            }
            val browser: @Composable (Modifier) -> Unit = { m ->
                BrowserPane(m, state, library, onImportFolder, messages)
            }
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    controls(Modifier.weight(0.42f).fillMaxHeight())
                    browser(Modifier.weight(0.58f).fillMaxHeight())
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    controls(Modifier.weight(0.5f))
                    browser(Modifier.weight(0.5f))
                }
            }
            AnimatedVisibility(
                visible = message != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 6.dp,
                ) {
                    Text(message.orEmpty(), Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                }
            }
        }
    }
}

@Composable
private fun Header(state: SessionState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Shaderlay", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        val on = state.running
        val color by animateColorAsState(if (on) Color(0xFF5BD68A) else MaterialTheme.colorScheme.outline, label = "dot")
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        val s = state.status
        Text(
            when {
                state.starting -> "Starting…"
                on && s != null -> String.format(Locale.US, "On · %.0f fps · %.1f ms", s.fps, s.frameMs)
                on -> "On"
                else -> "Off"
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SetupCard(visible: Boolean, onOpenAccessibility: () -> Unit, onOpenAppInfo: () -> Unit) {
    AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        SectionCard("One-time setup") {
            Text(
                "Turn on Shaderlay under Accessibility. It draws the overlay above games and lets touches pass through.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onOpenAccessibility) { Text("Open Accessibility settings") }
            Text(
                "Toggle grayed out? Open App info, tap ⋮, then Allow restricted settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onOpenAppInfo) { Text("Open App info") }
        }
    }
}

@Composable
private fun PowerCard(state: SessionState, enabled: Boolean) {
    val context = LocalContext.current
    SectionCard("Overlay") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = enabled && !state.starting,
                onClick = {
                    if (state.running) CaptureService.stop(context) else ProjectionActivity.launch(context)
                },
            ) {
                Crossfade(state.running to state.starting, label = "power") { (running, starting) ->
                    Text(
                        when {
                            starting -> "Starting…"
                            running -> "Stop"
                            else -> "Start"
                        },
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            AnimatedVisibility(state.loadingPreset, enter = fadeIn(), exit = fadeOut()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Compiling shader…", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val err = state.startError ?: state.presetError ?: state.status?.error
        AnimatedVisibility(err != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(err.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        val s = state.status
        AnimatedVisibility(state.running && s?.content != null, enter = fadeIn(), exit = fadeOut()) {
            val c = s?.content
            val n = s?.native
            if (c != null && n != null) {
                val kx = if (n[0] > 0) c[2] / n[0] else 1
                val ky = if (n[1] > 0) c[3] / n[1] else 1
                Text(
                    "Game area ${c[2]}×${c[3]} · original ${n[0]}×${n[1]}" +
                        if (kx > 1 || ky > 1) " · ${kx}×$ky scale" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun appLabel(context: Context, pkg: String): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
}.getOrDefault(pkg)

@Composable
private fun ProfileCard(state: SessionState) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val keys = remember(state.editingKey, state.profile) { Session.appProfiles() }
    fun label(key: String) = if (key == ProfileStore.DEFAULT) "All apps" else appLabel(context, key)

    SectionCard("Profile") {
        Box {
            OutlinedButton(onClick = { open = true }) {
                Text(label(state.editingKey), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("  ▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                (listOf(ProfileStore.DEFAULT) + keys).forEach { key ->
                    DropdownMenuItem(text = { Text(label(key)) }, onClick = {
                        open = false
                        Session.edit(key)
                    })
                }
            }
        }
        val last = state.lastAppPackage
        if (last != null && last !in keys && state.editingKey == ProfileStore.DEFAULT) {
            TextButton(onClick = { Session.createAppProfile(last) }) {
                Text("Add profile for ${appLabel(context, last)}")
            }
        }
        if (state.editingKey != ProfileStore.DEFAULT) {
            ToggleRow("Shade this app", state.profile.enabled) { Session.setEnabled(it) }
            TextButton(onClick = { Session.deleteAppProfile(state.editingKey) }) { Text("Delete this profile") }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, (value, text) ->
                SegmentedButton(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(text, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun AreaCard(state: SessionState) {
    val c = state.profile.config
    fun set(f: (AreaConfig) -> AreaConfig) = Session.setConfig(f(c))
    SectionCard("Game area") {
        Choice(
            "Find the game",
            listOf("auto" to "Automatic", "full" to "Whole screen"),
            if (c.area == "manual") "auto" else c.area,
        ) { v -> set { it.copy(area = v) } }
        Choice(
            "Shaded image size",
            listOf("match" to "Same", "integer" to "Integer", "fit" to "Fit", "stretch" to "Stretch"),
            c.output,
        ) { v -> set { it.copy(output = v) } }
        Choice(
            "Outside the game",
            listOf("auto" to "Auto", "black" to "Black", "transparent" to "Show app"),
            c.background,
        ) { v -> set { it.copy(background = v) } }
        ToggleRow("Detect original resolution", c.nativeDetect) { v -> set { it.copy(nativeDetect = v) } }
        ToggleRow("Smooth final scaling", c.smoothOutput) { v -> set { it.copy(smoothOutput = v) } }
    }
}

@Composable
private fun ScreenshotCard(state: SessionState) {
    val context = LocalContext.current
    fun send(action: String) = context.startService(Intent(context, OverlayService::class.java).setAction(action))
    SectionCard("Screenshots") {
        Text(
            "System screenshots don't include the shader. Use these, or the notification button while playing.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(enabled = state.running, onClick = { send(OverlayService.ACTION_SNAPSHOT) }) {
                Text("Save shaded image")
            }
        }
    }
}

// ---- Right pane: presets, parameters, library ----

@Composable
private fun BrowserPane(
    modifier: Modifier,
    state: SessionState,
    library: ShaderLibrary,
    onImportFolder: () -> Unit,
    messages: MutableStateFlow<String?>,
) {
    var tab by remember { mutableStateOf(0) }
    Card(
        modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column {
            TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                listOf("Shaders", "Parameters", "Library").forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
                }
            }
            Crossfade(tab, label = "tab") { t ->
                when (t) {
                    0 -> PresetList(state, library)
                    1 -> ParamList(state)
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
        if (q.isEmpty()) presets
        else presets.filter { q in it.name.lowercase() || q in it.category.lowercase() }
    }
    Column(Modifier.padding(12.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("Search ${presets.size} shaders") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                PresetRow("None", "Show the game unshaded", state.profile.preset == null) { Session.selectPreset(null) }
            }
            var lastHeader: String? = null
            filtered.forEach { p ->
                val header = "${p.source.label} · ${p.category}"
                if (header != lastHeader) {
                    lastHeader = header
                    item(key = "h:$header") {
                        Text(
                            header,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 8.dp),
                        )
                    }
                }
                item(key = p.path) {
                    PresetRow(p.name, null, state.profile.preset == p.path) { Session.selectPreset(p.path) }
                }
            }
        }
    }
}

@Composable
private fun PresetRow(name: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        label = "sel",
    )
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ParamList(state: SessionState) {
    Column(Modifier.padding(12.dp)) {
        when {
            state.profile.preset == null -> Hint("Pick a shader to see its settings.")
            state.paramsError != null -> Text(state.paramsError, color = MaterialTheme.colorScheme.error)
            state.params.isEmpty() -> Hint("This shader has no settings.")
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${state.params.size} settings",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    TextButton(onClick = { Session.resetParams() }) { Text("Reset all") }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.params, key = { it.id }) { ParamRow(it) }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ParamRow(p: ShaderParam) {
    // Parameters whose range is a single value are section labels in many presets.
    if (p.maximum <= p.minimum) {
        Text(
            p.description.trim(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
        )
        return
    }
    var local by remember(p.id, p.value) { mutableFloatStateOf(p.value) }
    val stepCount = if (p.step > 0f) ((p.maximum - p.minimum) / p.step).toInt() - 1 else 0
    Column(Modifier.padding(vertical = 4.dp)) {
        Row {
            Text(
                p.description.trim(),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(formatValue(local, p.step), style = MaterialTheme.typography.labelLarge)
        }
        Slider(
            value = local,
            onValueChange = {
                local = it
                Session.setParam(p.id, it)
            },
            valueRange = p.minimum..p.maximum,
            steps = if (stepCount in 1..200) stepCount else 0,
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

    Column(
        Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Full libretro library", style = MaterialTheme.typography.titleSmall)
        Text(
            if (hasFull) "Installed · ${presets.count { it.source == Source.Full }} presets"
            else "About 2,000 presets from libretro's slang-shaders. Downloads roughly 80 MB.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        AnimatedVisibility(progress != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            val (read, total) = progress ?: (0L to -1L)
            Column {
                if (total > 0) {
                    LinearProgressIndicator(progress = { read.toFloat() / total }, Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Text("${read / 1_000_000} MB", style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(enabled = progress == null, onClick = {
                progress = 0L to -1L
                scope.launch {
                    val err = library.downloadFull { r, t -> progress = r to t }
                    progress = null
                    hasFull = library.hasFullLibrary
                    messages.value = err ?: "Full library installed"
                }
            }) { Text(if (hasFull) "Update" else "Download") }
            if (hasFull) {
                OutlinedButton(enabled = progress == null, onClick = {
                    scope.launch {
                        library.removeFull()
                        hasFull = false
                    }
                }) { Text("Remove") }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text("Your folders", style = MaterialTheme.typography.titleSmall)
        Text(
            "Copy a folder of .slangp presets into Shaderlay, like RetroArch's shaders folder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(onClick = onImportFolder) { Text("Import a folder") }
        imported.forEach { name ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                TextButton(onClick = { scope.launch { library.removeImported(name) } }) { Text("Remove") }
            }
        }
    }
}
