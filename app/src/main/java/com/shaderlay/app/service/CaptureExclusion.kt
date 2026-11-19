package com.shaderlay.app.service

import android.os.Build
import android.util.Log
import android.view.SurfaceControl
import android.view.SurfaceView
import android.view.View
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Keeps the overlay out of screen capture so the engine never shades its own output.
 *
 * Uses SurfaceFlinger's skip-screenshot layer flag (Android 12+), which is not public API.
 */
object CaptureExclusion {
    private const val TAG = "CaptureExclusion"

    @Volatile private var unlocked = false

    private fun unlock() {
        if (unlocked) return
        // Only the view and SurfaceControl classes we reflect on.
        unlocked = runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/view/") }.getOrDefault(false)
    }

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** Apply to the window hosting [root] and to [surfaceView]'s own layer. Returns true on success. */
    fun apply(root: View, surfaceView: SurfaceView?, skip: Boolean): Boolean {
        if (!supported) return false
        unlock()
        var ok = false
        runCatching {
            val vri = View::class.java.getMethod("getViewRootImpl").invoke(root)
            val sc = vri?.javaClass?.getMethod("getSurfaceControl")?.invoke(vri) as SurfaceControl?
            if (sc != null && sc.isValid) ok = set(sc, skip)
        }.onFailure { Log.w(TAG, "window layer: $it") }
        surfaceView?.surfaceControl?.takeIf { it.isValid }?.let { ok = set(it, skip) && ok }
        return ok
    }

    private fun set(sc: SurfaceControl, skip: Boolean): Boolean = runCatching {
        val t = SurfaceControl.Transaction()
        t.javaClass.getMethod("setSkipScreenshot", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
            .invoke(t, sc, skip)
        t.apply()
        true
    }.onFailure { Log.w(TAG, "setSkipScreenshot: $it") }.getOrDefault(false)
}
