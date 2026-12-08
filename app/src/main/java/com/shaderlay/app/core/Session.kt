package com.shaderlay.app.core

import android.content.Context
import android.util.Log
import com.shaderlay.app.engine.NativeEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class ShaderParam(
    val id: String,
    val description: String,
    val initial: Float,
    val minimum: Float,
    val maximum: Float,
    val step: Float,
    val value: Float,
)

/** Lists rather than arrays so equal statuses compare equal and don't redraw the UI. */
data class EngineStatus(
    val running: Boolean = true,
    val fps: Float = 0f,
    val frameMs: Float = 0f,
    val captureW: Int = 0,
    val captureH: Int = 0,
    val content: List<Int>? = null,
    val native: List<Int>? = null,
    val outputRect: List<Int>? = null,
    val error: String? = null,
    val compiling: Boolean = false,
    /** The original size couldn't be measured; [native] is an estimate. */
    val nativeEstimated: Boolean = false,
    /** The screen shows a different rotation than Android reports; shading is paused. */
    val rotationMismatch: Boolean = false,
) {
    companion object {
        fun parse(json: String?): EngineStatus? {
            if (json == null) return null
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            fun rect(k: String) = o.optJSONObject(k)?.let {
                listOf(it.optInt("x"), it.optInt("y"), it.optInt("w"), it.optInt("h"))
            }
            val cap = o.optJSONArray("captureSize")
            return EngineStatus(
                running = o.optBoolean("running", true),
                fps = (o.optDouble("fps", 0.0).takeIf { it.isFinite() } ?: 0.0).toFloat(),
                frameMs = (o.optDouble("frameMs", 0.0).takeIf { it.isFinite() } ?: 0.0).toFloat(),
                captureW = cap?.optInt(0) ?: 0,
                captureH = cap?.optInt(1) ?: 0,
                content = rect("content"),
                native = o.optJSONArray("native")?.let { listOf(it.optInt(0), it.optInt(1)) },
                outputRect = rect("outputRect"),
                error = if (o.isNull("error")) null else o.optString("error"),
                compiling = !o.isNull("compiling") && o.has("compiling"),
                nativeEstimated = o.optBoolean("nativeEstimated", false),
                rotationMismatch = o.optBoolean("rotationMismatch", false),
            )
        }
    }
}

data class SessionState(
    val running: Boolean = false,
    val starting: Boolean = false,
    val overlayConnected: Boolean = false,
    val foregroundPackage: String? = null,
    /** Most recent app other than Shaderlay, used to offer a per-app profile. */
    val lastAppPackage: String? = null,
    /** "default" or the package whose profile is applied. */
    val profileKey: String = ProfileStore.DEFAULT,
    /** Key of the profile shown in the editor. */
    val editingKey: String = ProfileStore.DEFAULT,
    val profile: Profile = Profile(),
    val params: List<ShaderParam> = emptyList(),
    /** Whether the edited profile's shader reacts to tilt. */
    val editingUsesSensors: Boolean = false,
    /** Whether the shader on screen now is reading tilt. */
    val tiltActive: Boolean = false,
    val neutralMode: NeutralMode = NeutralMode.Auto,
    val paramsError: String? = null,
    val presetError: String? = null,
    val loadingPreset: Boolean = false,
    /** Shader passes being compiled, for the loading bar; 0 when unknown. */
    val compilingPasses: Int = 0,
    /** When the current compile started (elapsedRealtime), for the loading bar. */
    val compileStartedAt: Long = 0L,
    val status: EngineStatus? = null,
    val startError: String? = null,
    /** Whether the overlay is drawn over the foreground app right now. */
    val shading: Boolean = false,
    /** Shaderlay's own screen is showing; the overlay hides and the preview shows the shader. */
    val uiVisible: Boolean = false,
    val rules: Rules = Rules(),
    /** The engine's status the last time it measured a shaded game. */
    val lastGame: EngineStatus? = null,
)

/** App-wide controller: owns the engine lifecycle and which profile is applied. */
object Session {
    private const val TAG = "Session"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engineLock = Mutex()
    private lateinit var store: ProfileStore
    private lateinit var appPackage: String
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()
    private var statusJob: Job? = null
    private var appliedPreset: String? = UNSET
    private lateinit var motion: MotionSensors
    private lateinit var settings: android.content.SharedPreferences
    private var activeUsesSensors = false
    private lateinit var appContext: Context
    /** The engine is running, for the capture, the preview, or both. */
    private var engineUp = false

    /** Packages that never change the active profile (shade, keyboards). */
    private val transientPackages = setOf("com.android.systemui", "android")

    fun init(context: Context) {
        appContext = context.applicationContext
        store = ProfileStore(context)
        motion = MotionSensors(context)
        settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val mode = NeutralMode.of(settings.getString(KEY_NEUTRAL, null))
        motion.mode = mode
        // Carry apps switched off in older per-app profiles over to the rules, once.
        val rules = Rules.load(settings) ?: Rules(
            skipped = store.appKeys().filter { store.load(it)?.enabled == false }.toSet(),
        ).also { it.save(settings) }
        _state.update { it.copy(neutralMode = mode, rules = rules) }
        appPackage = context.packageName
        edit(ProfileStore.DEFAULT)
    }

    fun profileFor(key: String): Profile =
        store.load(key) ?: store.load(ProfileStore.DEFAULT) ?: Profile()

    fun appProfiles(): List<String> = store.appKeys()

    // ---- Engine lifecycle (called by CaptureService) ----

    fun onStarting() = _state.update { it.copy(starting = true, startError = null) }

    fun onStartFailed(error: String) = _state.update { it.copy(starting = false, startError = error) }

    fun onAlreadyRunning() = _state.update { it.copy(starting = false) }

    /** Android 11 and some vendor ROMs can't keep the overlay out of screen capture. */
    val deviceSupported: Boolean get() = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S

    fun onOverlayUnsupported() = _state.update {
        it.copy(
            startError = "This device won't let Shaderlay keep its overlay out of screen capture, " +
                "so the shader can't be drawn without shading itself.",
        )
    }

    /** From [com.shaderlay.app.engine.EngineHost] when the engine starts or stops. */
    fun onEngineUp(up: Boolean) {
        engineUp = up
        if (up) {
            appliedPreset = UNSET
            scope.launch { applyActive() }
        } else {
            activeUsesSensors = false
            updateMotion()
        }
    }

    fun onEngineStarted() {
        _state.update { it.copy(running = true, starting = false, startError = null) }
        scope.launch { applyActive() }
        statusJob?.cancel()
        statusJob = scope.launch {
            while (isActive) {
                val s = withContext(Dispatchers.Default) { EngineStatus.parse(NativeEngine.nativeStatus()) }
                _state.update {
                    // Remember what was measured over a game; on Shaderlay's own screen there is none.
                    val game = s != null && it.shading && s.content != null && s.native != null && !s.rotationMismatch
                    it.copy(status = s, lastGame = if (game) s else it.lastGame)
                }
                if (s != null && !s.running) {
                    // The render thread died; don't leave a frozen frame over the game.
                    Log.e(TAG, "renderer stopped: ${s.error}")
                    com.shaderlay.app.service.CaptureService.stop(appContext)
                    _state.update { it.copy(startError = s.error ?: "The renderer stopped unexpectedly.") }
                    break
                }
                delay(500)
            }
        }
        updateShading()
    }

    fun onEngineStopped() {
        statusJob?.cancel()
        _state.update { it.copy(running = false, starting = false, status = null, shading = false) }
        updateMotion()
    }

    /** Shaderlay's own screen started or stopped showing. */
    fun onUiVisible(visible: Boolean) {
        if (visible == _state.value.uiVisible) return
        val before = targetKey
        _state.update { it.copy(uiVisible = visible) }
        if (targetKey != before) scope.launch { applyActive() }
        updateShading()
    }

    // ---- Overlay service ----

    fun onOverlayConnected(connected: Boolean) {
        _state.update { it.copy(overlayConnected = connected) }
        updateShading()
    }

    fun onForegroundApp(pkg: String, className: String? = null) {
        Log.d(TAG, "window: $pkg/$className")
        if (pkg in transientPackages || pkg.contains("inputmethod") || pkg.contains("keyboard")) return
        if (pkg == _state.value.foregroundPackage) return
        val key = if (store.load(pkg) != null) pkg else ProfileStore.DEFAULT
        val changed = key != _state.value.profileKey
        _state.update {
            it.copy(
                foregroundPackage = pkg,
                profileKey = key,
                lastAppPackage = if (pkg != appPackage) pkg else it.lastAppPackage,
            )
        }
        if (_state.value.running) NativeEngine.nativeResetDetection()
        if (changed && !_state.value.uiVisible) scope.launch { applyActive() }
        updateShading()
    }

    private fun updateShading() {
        val s = _state.value
        // Shaderlay's own screen is never shaded; its preview shows the shader instead.
        val shading = s.running && s.overlayConnected && s.rules.shades(s.foregroundPackage) && !s.uiVisible
        if (shading != s.shading) {
            Log.i(TAG, "shading=$shading app=${s.foregroundPackage} profile=${s.profileKey}")
            _state.update { it.copy(shading = shading) }
        }
        updateMotion()
    }

    /** Run the motion sensors only while a shader that reads them is on screen. */
    private fun updateMotion() {
        val s = _state.value
        val on = (s.shading || (s.uiVisible && engineUp)) && activeUsesSensors
        if (on) motion.start() else motion.stop()
        if (on != s.tiltActive) _state.update { it.copy(tiltActive = on) }
    }

    fun recenterTilt() = motion.recenter()

    fun setNeutralMode(mode: NeutralMode) {
        motion.mode = mode
        settings.edit().putString(KEY_NEUTRAL, mode.key).apply()
        _state.update { it.copy(neutralMode = mode) }
    }

    // ---- Applying profiles to the engine ----

    /** The profile the engine draws: the one being edited while the preview shows, else the foreground app's. */
    private val targetKey: String
        get() = _state.value.let { if (it.uiVisible) it.editingKey else it.profileKey }

    private suspend fun applyActive(reloadPreset: Boolean = false) = engineLock.withLock {
        if (!engineUp) return
        val profile = profileFor(targetKey)
        val preset = profile.preset
        NativeEngine.nativeSetConfig(profile.config.toJson().toString())
        if (reloadPreset || preset != appliedPreset) {
            val passes = preset?.let { withContext(Dispatchers.IO) { countPasses(it) } } ?: 0
            _state.update {
                it.copy(
                    loadingPreset = preset != null,
                    compilingPasses = passes,
                    compileStartedAt = android.os.SystemClock.elapsedRealtime(),
                    presetError = null,
                )
            }
            val json = withContext(Dispatchers.IO) { NativeEngine.nativeLoadPreset(preset) }
            appliedPreset = preset
            val o = runCatching { JSONObject(json) }.getOrElse { JSONObject().put("error", "bad reply") }
            val err = o.optString("error").ifEmpty { null }
            if (err != null) Log.w(TAG, "preset failed: $err")
            activeUsesSensors = o.optBoolean("usesSensors", false)
            _state.update { it.copy(loadingPreset = false, presetError = err) }
            updateMotion()
        }
        if (preset != null) profile.paramsFor(preset).forEach { (id, v) -> NativeEngine.nativeSetParameter(id, v) }
    }

    // ---- Editing (from the UI) ----

    fun edit(key: String) {
        val profile = profileFor(key)
        val before = targetKey
        _state.update { it.copy(editingKey = key, profile = profile) }
        loadParams(profile)
        if (targetKey != before) scope.launch { applyActive() }
    }

    private fun loadParams(profile: Profile) {
        val preset = profile.preset
        if (preset == null) {
            _state.update { it.copy(params = emptyList(), paramsError = null, editingUsesSensors = false) }
            return
        }
        scope.launch {
            val json = withContext(Dispatchers.IO) { NativeEngine.nativePresetParams(preset) } ?: return@launch
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@launch
            if (_state.value.profile.preset != preset) return@launch
            if (o.has("error")) {
                _state.update { it.copy(params = emptyList(), paramsError = o.getString("error"), editingUsesSensors = false) }
                return@launch
            }
            val overrides = profile.paramsFor(preset)
            val arr = o.optJSONArray("params") ?: return@launch
            // Values can be missing or not finite in odd presets; fall back rather than crash.
            fun num(p: JSONObject, k: String, fallback: Double) =
                p.optDouble(k, fallback).takeIf { it.isFinite() }?.toFloat() ?: fallback.toFloat()
            val params = (0 until arr.length()).mapNotNull { i ->
                val p = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = p.optString("id").ifEmpty { return@mapNotNull null }
                val initial = num(p, "initial", 0.0)
                ShaderParam(
                    id = id,
                    description = p.optString("description", id),
                    initial = initial,
                    minimum = num(p, "minimum", 0.0),
                    maximum = num(p, "maximum", 0.0),
                    step = num(p, "step", 0.0),
                    value = overrides[id] ?: initial,
                )
            }
            _state.update {
                it.copy(params = params, paramsError = null, editingUsesSensors = o.optBoolean("usesSensors", false))
            }
        }
    }

    private fun saveEditing(update: (Profile) -> Profile): Profile {
        val key = _state.value.editingKey
        val updated = update(profileFor(key))
        store.save(key, updated)
        _state.update { it.copy(profile = updated) }
        updateShading()
        return updated
    }

    private val editingActive get() = _state.value.editingKey == targetKey

    fun selectPreset(path: String?) {
        val p = saveEditing { it.copy(preset = path) }
        loadParams(p)
        if (editingActive) scope.launch { applyActive() }
    }

    fun reloadPreset() {
        if (editingActive) scope.launch { applyActive(reloadPreset = true) }
    }

    fun setConfig(config: AreaConfig) {
        saveEditing { it.copy(config = config) }
        if (editingActive && engineUp) NativeEngine.nativeSetConfig(config.toJson().toString())
    }

    // ---- Rules ----

    fun setOnlyPicked(only: Boolean) = updateRules { it.copy(onlyPicked = only) }

    fun setAppShaded(pkg: String, shaded: Boolean) = updateRules { it.with(pkg, shaded) }

    /** Select all or none of these apps, in one save. */
    fun setAppsShaded(pkgs: Collection<String>, shaded: Boolean) =
        updateRules { r -> pkgs.fold(r) { acc, pkg -> acc.with(pkg, shaded) } }

    private fun updateRules(change: (Rules) -> Rules) {
        val rules = change(_state.value.rules)
        rules.save(settings)
        _state.update { it.copy(rules = rules) }
        updateShading()
    }

    fun setParam(id: String, value: Float) {
        val p = saveEditing { prof ->
            val preset = prof.preset ?: return@saveEditing prof
            prof.copy(params = prof.params + (preset to (prof.params[preset].orEmpty() + (id to value))))
        }
        _state.update { s -> s.copy(params = s.params.map { if (it.id == id) it.copy(value = value) else it }) }
        if (editingActive && engineUp && p.preset != null) NativeEngine.nativeSetParameter(id, value)
    }

    fun resetParams() {
        val preset = _state.value.profile.preset ?: return
        saveEditing { it.copy(params = it.params - preset) }
        _state.update { s -> s.copy(params = s.params.map { it.copy(value = it.initial) }) }
        if (editingActive && engineUp) {
            _state.value.params.forEach { NativeEngine.nativeSetParameter(it.id, it.initial) }
        }
    }

    /** Create a profile for [pkg], starting from the default one. */
    fun createAppProfile(pkg: String) {
        if (store.load(pkg) == null) store.save(pkg, profileFor(ProfileStore.DEFAULT))
        if (_state.value.foregroundPackage == pkg) {
            _state.update { it.copy(profileKey = pkg) }
            scope.launch { applyActive() }
        }
        edit(pkg)
    }

    fun deleteAppProfile(pkg: String) {
        store.remove(pkg)
        if (_state.value.profileKey == pkg) {
            _state.update { it.copy(profileKey = ProfileStore.DEFAULT) }
            scope.launch { applyActive() }
        }
        edit(ProfileStore.DEFAULT)
    }

    /** The `shaders = N` count from a .slangp, for the loading bar; 0 if it can't be read. */
    private fun countPasses(path: String): Int = runCatching {
        java.io.File(path).useLines { lines ->
            lines.map { it.substringBefore('#').trim() }
                .firstOrNull { it.startsWith("shaders") && it.contains('=') }
                ?.substringAfter('=')?.trim()?.trim('"')?.toIntOrNull()
        } ?: 0
    }.getOrDefault(0)

    private const val UNSET = "\u0000unset"
    private const val KEY_NEUTRAL = "neutral_mode"
}
