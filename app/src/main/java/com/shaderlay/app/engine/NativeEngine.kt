package com.shaderlay.app.engine

import android.view.Surface

/** Bridge to the Rust render engine (libshaderlay.so). All calls are thread-safe. */
object NativeEngine {
    init {
        System.loadLibrary("shaderlay")
    }

    external fun nativeInit(cacheDir: String)

    /** Starts the render thread. Returns an error message, or null on success. */
    external fun nativeStart(): String?

    external fun nativeStop()

    external fun nativeIsRunning(): Boolean

    /** (Re)creates the capture buffer queue and returns the surface the screen is mirrored into. */
    external fun nativeCaptureSurface(width: Int, height: Int): Surface?

    /** Sets the overlay surface to draw into, or null to detach. */
    external fun nativeSetOutput(surface: Surface?, width: Int, height: Int)

    /** Sets the in-app preview surface, or null to detach. It animates while the overlay is detached. */
    external fun nativeSetPreview(surface: Surface?, width: Int, height: Int)

    /** Drops the capture buffers; the engine keeps running for the preview. */
    external fun nativeStopCapture()

    /** Loads a .slangp preset (null clears it). Returns JSON: {"params":[...]} or {"error":"..."}. */
    external fun nativeLoadPreset(path: String?): String

    /** Parameter metadata for a preset without the renderer. Same JSON shape as [nativeLoadPreset]. */
    external fun nativePresetParams(path: String): String?

    external fun nativeSetParameter(id: String, value: Float)

    /** Screen-space accelerometer xyz, gyroscope xyz, resting accelerometer xyz. */
    external fun nativeSetSensors(values: FloatArray)

    external fun nativeSetConfig(json: String)

    external fun nativeResetDetection()

    external fun nativeSetPaused(paused: Boolean)
    /** Writes the current shaded frame as PNG. Returns an error message, or null on success. */
    external fun nativeSnapshot(path: String): String?

    /** JSON status, or null when not running. */
    external fun nativeStatus(): String?
}
