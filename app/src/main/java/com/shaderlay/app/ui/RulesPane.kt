package com.shaderlay.app.ui

import android.content.Context
import android.content.Intent
import com.shaderlay.app.core.AppIcon
import com.shaderlay.app.core.AppKind
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.shaderlay.app.core.ProfileStore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.shaderlay.app.core.Session
import com.shaderlay.app.core.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class InstalledApp(val pkg: String, val label: String, val icon: ImageBitmap?, val game: Boolean)

private fun loadApps(context: Context): List<InstalledApp> {
    val pm = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val iconPx = (36 * context.resources.displayMetrics.density).toInt()
    return pm.queryIntentActivities(launcher, 0)
        .map { it.activityInfo.applicationInfo }
        .distinctBy { it.packageName }
        .filter { it.packageName != context.packageName }
        .map { info ->
            val pkg = info.packageName
            InstalledApp(
                pkg = pkg,
                label = info.loadLabel(pm).toString(),
                icon = runCatching { info.loadIcon(pm).toBitmap(iconPx, iconPx).asImageBitmap() }.getOrNull(),
                game = AppKind.isGame(info),
            )
        }
        .sortedBy { it.label.lowercase() }
}

/**
 * Which apps get shaded, and which have their own shader settings. Apps nobody has switched,
 * including ones installed later, are on if they're games or emulators. [onEditApp] leaves
 * the page once an app's settings are chosen for editing, so the shader list shows them.
 */
@Composable
fun RulesPane(
    state: SessionState,
    onEditApp: () -> Unit,
    /** Offer per-app shader settings on each row; setup leaves them out. */
    perAppSettings: Boolean = true,
    /** Told how many installed apps are set to shade, whenever that changes. */
    onShadedCount: ((Int) -> Unit)? = null,
) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { loadApps(context) } }
    var query by remember { mutableStateOf("") }
    val rules = state.rules
    if (onShadedCount != null) {
        LaunchedEffect(apps, rules) {
            apps?.let { list -> onShadedCount(list.count { a -> rules.shades(a.pkg) { _ -> a.game } }) }
        }
    }
    val profiles = state.appProfiles
    val list = apps
    val q = query.trim().lowercase()
    val shown = remember(list, q) {
        when {
            list == null -> emptyList()
            q.isEmpty() -> list
            else -> list.filter { q in it.label.lowercase() || q in it.pkg }
        }
    }

    Column(Modifier.fillMaxSize()) {
        EditingNote(state, list)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Applies to the apps listed, so a search narrows what it selects.
            QuietButton("Select all", enabled = shown.isNotEmpty()) { Session.setAppsShaded(shown.map { it.pkg }, true) }
            QuietButton("Select none", enabled = shown.isNotEmpty()) { Session.setAppsShaded(shown.map { it.pkg }, false) }
        }
        Spacer(Modifier.height(14.dp))
        SearchField(query, "Search apps") { query = it }
        Spacer(Modifier.height(6.dp))
        AnimatedVisibility(list == null, enter = fadeIn(), exit = fadeOut()) {
            Text("Finding your apps…", style = Type.body.copy(color = Ink.muted), modifier = Modifier.padding(vertical = 16.dp))
        }
        if (list == null) return@Column
        val (games, others) = shown.partition { it.game }
        // The list fades in when the apps arrive rather than replacing the line above at once.
        val arrived = remember { MutableTransitionState(false).apply { targetState = true } }
        AnimatedVisibility(arrived, enter = fadeIn(), modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (games.isNotEmpty()) {
                item(key = "h:games") { GroupLabel("Games and emulators") }
                items(games, key = { it.pkg }) { AppRow(it, rules.shades(it.pkg) { _ -> it.game }, it.pkg in profiles, perAppSettings, onEditApp) }
            }
            if (others.isNotEmpty()) {
                item(key = "h:others") { GroupLabel("Other apps") }
                items(others, key = { it.pkg }) { AppRow(it, rules.shades(it.pkg) { _ -> it.game }, it.pkg in profiles, perAppSettings, onEditApp) }
            }
            if (shown.isEmpty()) {
                item { Text("No app matches “$query”.", style = Type.body.copy(color = Ink.muted), modifier = Modifier.padding(vertical = 16.dp)) }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(text, style = Type.small, modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
}

/** While one app's own settings are being edited, says so and offers the way back. */
@Composable
private fun EditingNote(state: SessionState, apps: List<InstalledApp>?) {
    val editing = state.editingKey != ProfileStore.DEFAULT
    AnimatedVisibility(editing, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val name = apps?.firstOrNull { it.pkg == state.editingKey }?.label ?: state.editingKey
        Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Editing $name's own settings", style = Type.body, modifier = Modifier.weight(1f))
            QuietButton("Back to All apps") { Session.edit(ProfileStore.DEFAULT) }
        }
    }
}

@Composable
private fun QuietButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.focusRing().clip(Shapes.pill).background(Ink.surface)
            .clickable(enabled = enabled, onClick = onClick)
            .height(40.dp).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.bodyMedium.copy(color = if (enabled) Ink.nav else Ink.faint), maxLines = 1)
    }
}

@Composable
private fun AppRow(app: InstalledApp, shaded: Boolean, ownSettings: Boolean, perAppSettings: Boolean, onEditApp: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val hue = AppIcon.current.collectAsStateWithLifecycle().value.hue
    Row(
        Modifier.fillMaxWidth().focusRing(Shapes.inner).clip(Shapes.inner)
            .clickable { Session.setAppShaded(app.pkg, !shaded) }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp)) {
            app.icon?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(app.label, style = Type.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            AnimatedVisibility(ownSettings, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Text("Own shader settings", style = Type.small)
            }
        }
        // Per-app shader settings: start, edit or remove them.
        if (perAppSettings) Box {
            Box(
                Modifier.size(40.dp).focusRing().clip(Shapes.pill)
                    .clickable(onClickLabel = "Shader settings for ${app.label}") { menu = true },
                contentAlignment = Alignment.Center,
            ) { Text("⋯", style = Type.section.copy(color = Ink.faint)) }
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                containerColor = Ink.raised,
                shape = RoundedCornerShape(16.dp),
            ) {
                if (ownSettings) {
                    DropdownMenuItem(
                        text = { Text("Edit its shader settings", style = Type.body) },
                        onClick = { menu = false; Session.edit(app.pkg); onEditApp() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete its own settings", style = Type.body.copy(color = Ink.negative)) },
                        onClick = { menu = false; Session.deleteAppProfile(app.pkg) },
                    )
                } else {
                    DropdownMenuItem(
                        text = { Text("Give it its own shader settings", style = Type.body) },
                        onClick = { menu = false; Session.createAppProfile(app.pkg); onEditApp() },
                    )
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        Switch(
            checked = shaded,
            onCheckedChange = { Session.setAppShaded(app.pkg, it) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink.ground,
                checkedTrackColor = hue,
                checkedBorderColor = hue,
                uncheckedThumbColor = Ink.faint,
                uncheckedTrackColor = Ink.ground,
                uncheckedBorderColor = Ink.control,
            ),
        )
    }
}
