package com.shaderlay.app.core

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The controller buttons that pause and resume shading, held together. Menus, overlays and
 * other non-game screens look wrong through a shader, so players need a quick way out.
 */
object PauseShortcut {
    private const val KEY = "pause_keys"

    private val _keys = MutableStateFlow<Set<Int>>(emptySet())
    val keys: StateFlow<Set<Int>> = _keys.asStateFlow()

    /** While the shortcut is being changed, presses are for the recorder, not for pausing. */
    @Volatile var recording = false

    private val _presses = MutableStateFlow(0)

    /** Counts shortcut presses, so a screen can show that one landed even with shading off. */
    val presses: StateFlow<Int> = _presses.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun init(context: Context) {
        val saved = prefs(context).getString(KEY, null)
            ?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.toSet()
        _keys.value = saved?.takeIf { it.isNotEmpty() } ?: default()
    }

    fun set(context: Context, keys: Set<Int>) {
        if (keys.isEmpty()) return
        _keys.value = keys
        prefs(context).edit().putString(KEY, keys.sorted().joinToString(",")).apply()
    }

    /**
     * Both stick clicks where the controller has sticks: games rarely use them together, and
     * neither is a RetroArch hotkey. Without sticks (the Pocket Classic), both lower triggers.
     */
    fun default(): Set<Int> {
        val sticks = intArrayOf(KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR)
        val hasSticks = InputDevice.getDeviceIds().asSequence()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { it.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD }
            .any { d -> d.hasKeys(*sticks).all { it } }
        return if (hasSticks) sticks.toSet() else setOf(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2)
    }

    /** Buttons a shortcut can use: controller buttons, the D-pad, and the controller's extra keys. */
    fun usable(keyCode: Int): Boolean =
        KeyEvent.isGamepadButton(keyCode) || keyCode in DPAD

    private val DPAD = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    )

    /** A short name for a button, as printed on handhelds. */
    fun label(keyCode: Int): String = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> "A"
        KeyEvent.KEYCODE_BUTTON_B -> "B"
        KeyEvent.KEYCODE_BUTTON_X -> "X"
        KeyEvent.KEYCODE_BUTTON_Y -> "Y"
        KeyEvent.KEYCODE_BUTTON_L1 -> "L1"
        KeyEvent.KEYCODE_BUTTON_R1 -> "R1"
        KeyEvent.KEYCODE_BUTTON_L2 -> "L2"
        KeyEvent.KEYCODE_BUTTON_R2 -> "R2"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "Select"
        KeyEvent.KEYCODE_BUTTON_START -> "Start"
        KeyEvent.KEYCODE_BUTTON_MODE -> "Home"
        KeyEvent.KEYCODE_DPAD_UP -> "Up"
        KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
        KeyEvent.KEYCODE_DPAD_LEFT -> "Left"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
        else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_").removePrefix("BUTTON_")
            .lowercase().replaceFirstChar { it.uppercase() }
    }

    /** Keys held right now, from the accessibility service's view of every controller. */
    private val held = mutableSetOf<Int>()

    /**
     * Fed every key event Shaderlay can see. Returns true for the press that completes the
     * shortcut (and its release), which pauses or resumes and goes no further; every other
     * press passes on to the game untouched.
     */
    private var swallowUp: Int? = null

    fun onKey(event: KeyEvent, toggle: () -> Unit): Boolean {
        val code = event.keyCode
        if (!usable(code)) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0) return code == swallowUp
                held += code
                val keys = _keys.value
                if (!recording && keys.isNotEmpty() && code in keys && held.containsAll(keys)) {
                    swallowUp = code
                    _presses.value++
                    toggle()
                    return true
                }
            }
            KeyEvent.ACTION_UP -> {
                held -= code
                if (code == swallowUp) {
                    swallowUp = null
                    return true
                }
            }
        }
        return false
    }
}
