package com.shaderlay.app.core

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import com.shaderlay.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The launcher icon colors. Each is an `<activity-alias>` in the manifest; one is enabled. */
enum class IconColor(
    val key: String,
    val label: String,
    /** The CRT phosphor it's named after, if any. */
    val phosphor: String?,
    private val alias: String,
    /** The phosphor's own color, for accents that follow the icon (the compile bar). */
    val hue: Color,
    @DrawableRes val logoBackground: Int,
    @DrawableRes val logoForeground: Int,
    /** The "S" alone, cropped to its own bounds. */
    @DrawableRes val logoMark: Int,
    /** The full "Shaderlay" script. */
    @DrawableRes val wordmark: Int,
) {
    Green("green", "Green", "P1", "IconGreen", Color(0xFF5CF08A), R.drawable.logo_green_background, R.drawable.logo_green_foreground, R.drawable.logo_green_mark, R.drawable.logo_green_wordmark),
    Amber("amber", "Amber", "P3", "IconAmber", Color(0xFFFFB347), R.drawable.logo_amber_background, R.drawable.logo_amber_foreground, R.drawable.logo_amber_mark, R.drawable.logo_amber_wordmark),
    White("white", "White", "P4", "IconWhite", Color(0xFFE8ECF2), R.drawable.logo_white_background, R.drawable.logo_white_foreground, R.drawable.logo_white_mark, R.drawable.logo_white_wordmark),
    Cyan("cyan", "Cyan", null, "IconCyan", Color(0xFF5CE1F0), R.drawable.logo_cyan_background, R.drawable.logo_cyan_foreground, R.drawable.logo_cyan_mark, R.drawable.logo_cyan_wordmark);

    fun component(context: Context) = ComponentName(context.packageName, "com.shaderlay.app.$alias")

    companion object {
        val Default = Green
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Default
    }
}

/**
 * Switches the launcher icon by enabling one activity alias and disabling the rest. Launchers
 * pick the change up on their own, sometimes after a few seconds; some drop or move a
 * home-screen shortcut when the alias changes.
 */
object AppIcon {
    private const val KEY = "icon"
    private val _current = MutableStateFlow(IconColor.Default)
    val current: StateFlow<IconColor> = _current.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Load the saved color and make sure its alias is the enabled one (an update or a
     * failed switch can leave a different one on). */
    fun init(context: Context) {
        val saved = IconColor.of(prefs(context).getString(KEY, null))
        _current.value = saved
        apply(context, saved)
    }

    fun select(context: Context, color: IconColor) {
        if (color == _current.value) return
        prefs(context).edit().putString(KEY, color.key).apply()
        _current.value = color
        apply(context, color)
    }

    private fun apply(context: Context, color: IconColor) {
        val pm = context.packageManager
        fun state(c: IconColor) = pm.getComponentEnabledSetting(c.component(context))
        fun enabled(c: IconColor) = when (state(c)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            // Not changed at run time: the manifest decides, and only green starts enabled.
            else -> c == IconColor.Default
        }
        // Enable the new one first, so there's never a moment with no launcher entry.
        if (!enabled(color)) {
            pm.setComponentEnabledSetting(
                color.component(context),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
        for (other in IconColor.entries) {
            if (other != color && enabled(other)) {
                pm.setComponentEnabledSetting(
                    other.component(context),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
    }
}
