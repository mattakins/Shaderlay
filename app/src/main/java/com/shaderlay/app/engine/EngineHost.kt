package com.shaderlay.app.engine

import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.shaderlay.app.core.Session

/**
 * Keeps the engine running while the screen capture or the in-app preview needs it, and stops
 * it when neither does. Every call must run on [EngineThread].
 */
object EngineHost {
    private val main = Handler(Looper.getMainLooper())
    private var capture = false
    private var previewSurface: Surface? = null

    /** Start the engine for the capture. Returns an error message, or null. */
    fun acquireCapture(): String? {
        val error = ensureStarted()
        if (error == null) capture = true
        return error
    }

    /** The capture has stopped; the engine keeps running if the preview is showing. */
    fun releaseCapture() {
        capture = false
        if (previewSurface != null) NativeEngine.nativeStopCapture()
        stopIfUnused()
    }

    fun setPreview(surface: Surface, width: Int, height: Int) {
        if (ensureStarted() != null) return
        previewSurface = surface
        NativeEngine.nativeSetPreview(surface, width, height)
    }

    /** Detach [surface] if it is still the preview; a newer preview may have replaced it. */
    fun clearPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        NativeEngine.nativeSetPreview(null, 0, 0)
        stopIfUnused()
    }

    private fun ensureStarted(): String? {
        if (NativeEngine.nativeIsRunning()) return null
        val error = NativeEngine.nativeStart()
        if (error == null) main.post { Session.onEngineUp(true) }
        return error
    }

    private fun stopIfUnused() {
        if (capture || previewSurface != null || !NativeEngine.nativeIsRunning()) return
        // Joins the render thread, which may be mid-compile.
        NativeEngine.nativeStop()
        main.post { Session.onEngineUp(false) }
    }
}
