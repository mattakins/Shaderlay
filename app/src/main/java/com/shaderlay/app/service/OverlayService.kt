package com.shaderlay.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ContentValues
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.app.Dialog
import android.view.ContextThemeWrapper
import android.view.SurfaceHolder
import android.view.WindowManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.shaderlay.app.core.PauseShortcut
import com.shaderlay.app.core.Session
import com.shaderlay.app.engine.EngineThread
import com.shaderlay.app.engine.NativeEngine
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hosts the overlay window. An accessibility overlay draws at full opacity and still lets
 * touches through, which a regular app overlay can't do on Android 12+.
 */
class OverlayService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope? = null
    /** Read on the engine thread too, to skip a detach once a newer overlay has attached. */
    @Volatile private var overlay: Dialog? = null
    private var params: WindowManager.LayoutParams? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) relayout()
        }
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
    }

    override fun onServiceConnected() {
        instance = this
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        Session.onOverlayConnected(true)
        s.launch {
            Session.state.map { it.shading }.distinctUntilChanged().collect { shading ->
                if (shading) show() else hide()
            }
        }
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
        checkCovered()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            checkCovered()
            return
        }
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // Only activities change the foreground app; popups, toasts and our own overlay
        // window also send this event.
        if (!isActivity(pkg, cls)) return
        Session.onForegroundApp(pkg, cls)
    }

    private val activityCache = HashMap<String, Boolean>()

    private fun isActivity(pkg: String, cls: String): Boolean = activityCache.getOrPut("$pkg/$cls") {
        val pm = packageManager
        runCatching { pm.getActivityInfo(android.content.ComponentName(pkg, cls), 0) }
            .map { true }
            .getOrElse {
                // A package we can see but no such activity: a dialog or floating window, not an
                // app switch. A package hidden from us: guess, as views and widgets are framework
                // classes and activities aren't.
                val visible = runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
                !visible && !cls.startsWith("android.")
            }
    }

    /**
     * Pauses shading while an Android screen covers the app: the notification shade or Quick
     * Settings (a system window over a quarter of the screen or more; the status and navigation
     * bars are thin) or the keyboard. Only window types and sizes are read, never their content.
     */
    private fun checkCovered() {
        val (sw, sh) = realSize()
        val quarter = sw.toLong() * sh / 4
        val bounds = android.graphics.Rect()
        val covered = runCatching { windows }.getOrDefault(emptyList()).any { w ->
            when (w.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> true
                AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    w.getBoundsInScreen(bounds)
                    bounds.width().toLong() * bounds.height() >= quarter
                }
                else -> false
            }
        }
        Session.onCovered(covered)
    }

    /** Every key press passes through here; only the pause shortcut is kept from the game. */
    override fun onKeyEvent(event: KeyEvent): Boolean = PauseShortcut.onKey(event) { Session.togglePause() }

    override fun onInterrupt() = Unit

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SNAPSHOT -> saveSnapshot()
            ACTION_SYSTEM_SCREENSHOT -> systemScreenshot()
        }
        // Don't stay "started": the service should live and die with its accessibility binding.
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return false
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        if (instance !== this) return
        instance = null
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        hide()
        scope?.cancel()
        scope = null
        Session.onOverlayConnected(false)
    }

    private fun realSize(): Pair<Int, Int> {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun layoutParams(): WindowManager.LayoutParams {
        val (w, h) = realSize()
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "Shaderlay"
        }
    }

    /**
     * The engine draws straight into the overlay window's own surface. No view draws into it, so
     * a shaded frame reaches the screen without waiting on this app's main thread or an extra
     * GPU copy. It is still the one trusted accessibility window, so touches pass through; a
     * SurfaceView would add a child layer that Android treats as untrusted and blocks touches.
     */
    private fun show() {
        if (overlay != null) return
        val dialog = Dialog(ContextThemeWrapper(this, android.R.style.Theme_Translucent_NoTitleBar))
        val win = dialog.window ?: return
        val decor = win.decorView
        win.takeSurface(object : SurfaceHolder.Callback2 {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (overlay !== dialog) return
                if (!CaptureExclusion.apply(decor, true)) {
                    // Without exclusion the shader would shade its own output in a loop.
                    Log.e(TAG, "couldn't exclude overlay from capture; not drawing")
                    Session.onOverlayUnsupported()
                    return
                }
                val surface = holder.surface
                EngineThread.post { NativeEngine.nativeSetOutput(surface, width, height) }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                // The surface is gone once this returns, so wait (briefly) for the engine to let
                // go. A newer overlay may already have attached; only detach our own.
                val done = java.util.concurrent.CountDownLatch(1)
                val current = overlay === dialog || overlay == null
                EngineThread.post {
                    if (current) NativeEngine.nativeSetOutput(null, 0, 0)
                    done.countDown()
                }
                done.await(DETACH_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            }

            override fun surfaceRedrawNeeded(holder: SurfaceHolder) = Unit
        })
        win.setFormat(PixelFormat.TRANSLUCENT)
        win.setBackgroundDrawable(null)
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        win.attributes = layoutParams().also { params = it }
        // The system fades the window in and out.
        win.setWindowAnimations(android.R.style.Animation_Toast)
        dialog.setCancelable(false)
        // The system can tear the window down on its own (seen when opening Settings);
        // put it back as long as it should be showing.
        decor.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) = Unit
            override fun onViewDetachedFromWindow(v: android.view.View) {
                if (overlay !== dialog) return
                Log.w(TAG, "overlay window was removed by the system; restoring")
                overlay = null
                EngineThread.post { if (overlay == null) NativeEngine.nativeSetOutput(null, 0, 0) }
                main.postDelayed({ if (Session.state.value.shading && instance === this@OverlayService) show() }, 500)
            }
        })
        overlay = dialog
        if (runCatching { dialog.show() }.onFailure { Log.e(TAG, "couldn't add overlay: $it") }.isFailure) {
            overlay = null
        }
    }

    private fun hide() {
        val dialog = overlay ?: return
        overlay = null
        // Removing a window doesn't report a taken surface as destroyed, so let the engine go
        // first; the window then fades out on its last frame. Always detach: an overlay shown
        // again right away attaches its own surface after this on the same thread.
        EngineThread.post {
            NativeEngine.nativeSetOutput(null, 0, 0)
            main.post { runCatching { dialog.dismiss() } }
        }
    }

    private fun relayout() {
        val win = overlay?.window ?: return
        val lp = layoutParams()
        if (lp.width == params?.width && lp.height == params?.height) return
        params = lp
        runCatching { win.attributes = lp }
    }

    /** Detach the engine from the overlay before the engine stops. */
    fun detachOutput() {
        EngineThread.post { NativeEngine.nativeSetOutput(null, 0, 0) }
    }

    // ---- Screenshots ----

    /** Save the shaded image straight from the renderer. */
    private fun saveSnapshot() {
        if (!NativeEngine.nativeIsRunning()) {
            toast("Start Shaderlay first")
            return
        }
        scope?.launch {
            val name = "Shaderlay_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".png"
            val err = withContext(Dispatchers.IO) {
                runCatching { writeSnapshot(name) }.getOrElse { it.message ?: "couldn't save the image" }
            }
            toast(err?.let { "Screenshot failed: $it" } ?: "Saved to Pictures/Shaderlay")
        }
    }

    /** Saves the shaded frame to Pictures/Shaderlay; an error message, or null. Throws on IO failure. */
    private fun writeSnapshot(name: String): String? {
        val tmp = File.createTempFile("snapshot", ".png", cacheDir)
        try {
            NativeEngine.nativeSnapshot(tmp.absolutePath)?.let { return it }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Shaderlay")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return "couldn't create the image file"
            try {
                val out = contentResolver.openOutputStream(uri) ?: return "couldn't write the image file".also {
                    contentResolver.delete(uri, null, null)
                }
                out.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            } catch (e: Exception) {
                // Don't leave an empty image behind in the gallery.
                runCatching { contentResolver.delete(uri, null, null) }
                throw e
            }
            return null
        } finally {
            tmp.delete()
        }
    }

    /** Take a normal system screenshot with the shader visible in it. */
    private fun systemScreenshot() {
        val frame = overlay?.window?.decorView
        if (frame == null || !NativeEngine.nativeIsRunning()) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            return
        }
        scope?.launch {
            // Freeze the shaded frame, let capture see the overlay, screenshot, then restore.
            NativeEngine.nativeSetPaused(true)
            try {
                CaptureExclusion.apply(frame, false)
                delay(120)
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                delay(1500)
            } finally {
                // Always restore, even if cancelled: otherwise the shader would shade itself.
                withContext(NonCancellable) {
                    overlay?.window?.decorView?.let { CaptureExclusion.apply(it, true) }
                    delay(100)
                    NativeEngine.nativeSetPaused(false)
                }
            }
        }
    }

    private fun toast(msg: String) = main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }

    companion object {
        private const val TAG = "OverlayService"
        /** How long the main thread waits for the engine to let go of a closing overlay. */
        private const val DETACH_WAIT_MS = 1000L
        const val ACTION_SNAPSHOT = "com.shaderlay.app.SNAPSHOT"
        const val ACTION_SYSTEM_SCREENSHOT = "com.shaderlay.app.SYSTEM_SCREENSHOT"

        @Volatile var instance: OverlayService? = null
            private set
    }
}
