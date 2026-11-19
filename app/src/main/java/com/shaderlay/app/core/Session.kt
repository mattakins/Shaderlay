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

data class EngineStatus(
    val fps: Float = 0f,
    val frameMs: Float = 0f,
    val captureW: Int = 0,
    val captureH: Int = 0,
    val content: IntArray? = null,
    val native: IntArray? = null,
    val outputRect: IntArray? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: String?): EngineStatus? {
            if (json == null) return null
            val o = JSONObject(json)
            fun rect(k: String) = o.optJSONObject(k)?.let {
                intArrayOf(it.getInt("x"), it.getInt("y"), it.getInt("w"), it.getInt("h"))
            }
            val cap = o.optJSONArray("captureSize")
            return EngineStatus(
                fps = o.optDouble("fps", 0.0).toFloat(),
                frameMs = o.optDouble("frameMs", 0.0).toFloat(),
                captureW = cap?.optInt(0) ?: 0,
                captureH = cap?.optInt(1) ?: 0,
                content = rect("content"),
                native = o.optJSONArray("native")?.let { intArrayOf(it.getInt(0), it.getInt(1)) },
                outputRect = rect("outputRect"),
                error = if (o.isNull("error")) null else o.optString("error"),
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
    val status: EngineStatus? = null,
    val startError: String? = null,
    /** Whether the overlay is drawn over the foreground app right now. */
    val shading: Boolean = false,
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
    private var ownUiVisible = true
    private lateinit var motion: MotionSensors
    private lateinit var settings: android.content.SharedPreferences
    private var activeUsesSensors = false

    /** Packages that never change the active profile (shade, keyboards). */
    private val transientPackages = setOf("com.android.systemui", "android")

    fun init(context: Context) {
        store = ProfileStore(context)
        motion = MotionSensors(context)
        settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val mode = NeutralMode.of(settings.getString(KEY_NEUTRAL, null))
        motion.mode = mode
        _state.update { it.copy(neutralMode = mode) }
        appPackage = context.packageName
        edit(ProfileStore.DEFAULT)
    }

    fun profileFor(key: String): Profile =
        store.load(key) ?: store.load(ProfileStore.DEFAULT) ?: Profile()

    fun appProfiles(): List<String> = store.appKeys()

    // ---- Engine lifecycle (called by CaptureService) ----

    fun onStarting() = _state.update { it.copy(starting = true, startError = null) }

    fun onStartFailed(error: String) = _state.update { it.copy(starting = false, startError = error) }

    /** Android 11 and some vendor ROMs can't keep the overlay out of screen capture. */
    val deviceSupported: Boolean get() = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S

    fun onOverlayUnsupported() = _state.update {
        it.copy(
            startError = "This device won't let Shaderlay keep its overlay out of screen capture, " +
                "so the shader can't be drawn without shading itself.",
        )
    }

    fun onEngineStarted() {
        appliedPreset = UNSET
        _state.update { it.copy(running = true, starting = false, startError = null) }
        scope.launch { applyActive() }
        statusJob?.cancel()
        statusJob = scope.launch {
            while (isActive) {
                val s = withContext(Dispatchers.Default) { EngineStatus.parse(NativeEngine.nativeStatus()) }
                _state.update { it.copy(status = s) }
                delay(500)
            }
        }
        updateShading()
    }

    fun onEngineStopped() {
        statusJob?.cancel()
        _state.update { it.copy(running = false, starting = false, status = null, shading = false) }
        activeUsesSensors = false
        motion.stop()
    }

    // ---- Overlay service ----

    fun onOverlayConnected(connected: Boolean) {
        _state.update { it.copy(overlayConnected = connected) }
        updateShading()
    }

    fun onForegroundApp(pkg: String, className: String? = null) {
        Log.d(TAG, "window: $pkg/$className")
        if (pkg in transientPackages || pkg.contains("inputmethod") || pkg.contains("keyboard")) return
        if (pkg == appPackage && className != null && className.startsWith("com.shaderlay.app.")) {
            // Our own settings screen hides the overlay; our test pattern doesn't.
            val settings = className.endsWith(".ui.MainActivity") || className.endsWith(".ui.ProjectionActivity")
            if (settings != ownUiVisible) {
                ownUiVisible = settings
                updateShading()
            }
        }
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
        if (changed) scope.launch { applyActive() }
        updateShading()
    }

    private fun updateShading() {
        val s = _state.value
        val profile = profileFor(s.profileKey)
        val ownUi = s.foregroundPackage == appPackage && ownUiVisible
        val shading = s.running && s.overlayConnected && profile.enabled && !ownUi
        if (shading != s.shading) {
            Log.i(TAG, "shading=$shading app=${s.foregroundPackage} ownUi=$ownUi profile=${s.profileKey}")
            _state.update { it.copy(shading = shading) }
        }
        updateMotion()
    }

    /** Run the motion sensors only while a shader that reads them is on screen. */
    private fun updateMotion() {
        val s = _state.value
        val on = s.shading && activeUsesSensors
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

    private suspend fun applyActive(reloadPreset: Boolean = false) = engineLock.withLock {
        if (!_state.value.running) return
        val profile = profileFor(_state.value.profileKey)
        NativeEngine.nativeSetConfig(profile.config.toJson().toString())
        if (reloadPreset || profile.preset != appliedPreset) {
            _state.update { it.copy(loadingPreset = true, presetError = null) }
            val json = withContext(Dispatchers.IO) { NativeEngine.nativeLoadPreset(profile.preset) }
            appliedPreset = profile.preset
            val o = JSONObject(json)
            val err = o.optString("error").ifEmpty { null }
            if (err != null) Log.w(TAG, "preset failed: $err")
            activeUsesSensors = o.optBoolean("usesSensors", false)
            _state.update { it.copy(loadingPreset = false, presetError = err) }
            updateMotion()
        }
        profile.paramsFor(profile.preset).forEach { (id, v) -> NativeEngine.nativeSetParameter(id, v) }
    }

    // ---- Editing (from the UI) ----

    fun edit(key: String) {
        val profile = profileFor(key)
        _state.update { it.copy(editingKey = key, profile = profile) }
        loadParams(profile)
    }

    private fun loadParams(profile: Profile) {
        val preset = profile.preset
        if (preset == null) {
            _state.update { it.copy(params = emptyList(), paramsError = null, editingUsesSensors = false) }
            return
        }
        scope.launch {
            val json = withContext(Dispatchers.IO) { NativeEngine.nativePresetParams(preset) } ?: return@launch
            val o = JSONObject(json)
            if (_state.value.profile.preset != preset) return@launch
            if (o.has("error")) {
                _state.update { it.copy(params = emptyList(), paramsError = o.getString("error"), editingUsesSensors = false) }
                return@launch
            }
            val overrides = profile.paramsFor(preset)
            val arr = o.getJSONArray("params")
            val params = (0 until arr.length()).map { i ->
                val p = arr.getJSONObject(i)
                val id = p.getString("id")
                ShaderParam(
                    id = id,
                    description = p.getString("description"),
                    initial = p.getDouble("initial").toFloat(),
                    minimum = p.getDouble("minimum").toFloat(),
                    maximum = p.getDouble("maximum").toFloat(),
                    step = p.getDouble("step").toFloat(),
                    value = overrides[id] ?: p.getDouble("initial").toFloat(),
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

    private val editingActive get() = _state.value.editingKey == _state.value.profileKey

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
        if (editingActive && _state.value.running) NativeEngine.nativeSetConfig(config.toJson().toString())
    }

    fun setEnabled(enabled: Boolean) {
        saveEditing { it.copy(enabled = enabled) }
    }

    fun setParam(id: String, value: Float) {
        val p = saveEditing { prof ->
            val preset = prof.preset ?: return@saveEditing prof
            prof.copy(params = prof.params + (preset to (prof.params[preset].orEmpty() + (id to value))))
        }
        _state.update { s -> s.copy(params = s.params.map { if (it.id == id) it.copy(value = value) else it }) }
        if (editingActive && _state.value.running && p.preset != null) NativeEngine.nativeSetParameter(id, value)
    }

    fun resetParams() {
        val preset = _state.value.profile.preset ?: return
        saveEditing { it.copy(params = it.params - preset) }
        _state.update { s -> s.copy(params = s.params.map { it.copy(value = it.initial) }) }
        if (editingActive && _state.value.running) {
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

    private const val UNSET = "\u0000unset"
    private const val KEY_NEUTRAL = "neutral_mode"
}
