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
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.Toast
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
    private var root: FrameLayout? = null
    private var surfaceView: TextureView? = null
    private var params: WindowManager.LayoutParams? = null
    private var excluded = false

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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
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
        runCatching { packageManager.getActivityInfo(android.content.ComponentName(pkg, cls), 0) }
            .map { true }
            // A package we can't see into: views and widgets are framework classes, activities aren't.
            .getOrElse { !cls.startsWith("android.") }
    }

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
        hide(animated = false)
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

    private fun show() {
        if (root != null) return
        val wm = getSystemService(WindowManager::class.java)
        // A TextureView, not a SurfaceView: a SurfaceView gets an input region of its own that
        // Android treats as an untrusted window, which blocks touches to the game underneath.
        // A TextureView draws inside the trusted accessibility window, so touches pass through.
        val sv = TextureView(this)
        sv.isOpaque = false
        var outSurface: Surface? = null
        fun attach(st: SurfaceTexture, width: Int, height: Int) {
            val frame = root ?: return
            excluded = CaptureExclusion.apply(frame, null, true)
            if (!excluded) {
                // Without exclusion the shader would shade its own output in a loop.
                Log.e(TAG, "couldn't exclude overlay from capture; not drawing")
                Session.onOverlayUnsupported()
                return
            }
            st.setDefaultBufferSize(width, height)
            val surface = outSurface ?: Surface(st).also { outSurface = it }
            EngineThread.post { NativeEngine.nativeSetOutput(surface, width, height) }
        }
        sv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) = attach(st, width, height)
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = attach(st, width, height)
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                // A window fading out must not detach a newer window that has taken over.
                val current = surfaceView === sv || root == null
                val surface = outSurface
                outSurface = null
                EngineThread.post {
                    if (current) NativeEngine.nativeSetOutput(null, 0, 0)
                    // Release only after the engine has let go of it.
                    main.post {
                        surface?.release()
                        st.release()
                    }
                }
                return false
            }
        }
        val frame = FrameLayout(this)
        frame.addView(sv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        sv.alpha = 0f
        val lp = layoutParams()
        // The system can tear the window down on its own (seen when opening Settings);
        // put it back as long as it should be showing.
        frame.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) = Unit
            override fun onViewDetachedFromWindow(v: android.view.View) {
                if (root !== frame) return
                Log.w(TAG, "overlay window was removed by the system; restoring")
                root = null
                surfaceView = null
                EngineThread.post { NativeEngine.nativeSetOutput(null, 0, 0) }
                main.postDelayed({ if (Session.state.value.shading && instance === this@OverlayService) show() }, 500)
            }
        })
        if (runCatching { wm.addView(frame, lp) }.onFailure { Log.e(TAG, "couldn't add overlay: $it") }.isFailure) return
        root = frame
        surfaceView = sv
        params = lp
        sv.animate().alpha(1f).setDuration(FADE_MS).start()
    }

    private fun hide(animated: Boolean = true) {
        val frame = root ?: return
        val sv = surfaceView
        root = null
        surfaceView = null
        val remove = {
            runCatching { getSystemService(WindowManager::class.java).removeView(frame) }
        }
        if (animated && sv != null) {
            sv.animate().alpha(0f).setDuration(FADE_MS).withEndAction { remove() }.start()
        } else {
            remove()
        }
    }

    private fun relayout() {
        val frame = root ?: return
        val lp = layoutParams()
        if (lp.width == params?.width && lp.height == params?.height) return
        params = lp
        runCatching { getSystemService(WindowManager::class.java).updateViewLayout(frame, lp) }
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
                val tmp = File.createTempFile("snapshot", ".png", cacheDir)
                try {
                    NativeEngine.nativeSnapshot(tmp.absolutePath)?.let { return@withContext it }
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Shaderlay")
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return@withContext "couldn't create the image file"
                    val out = contentResolver.openOutputStream(uri)
                    if (out == null) {
                        contentResolver.delete(uri, null, null)
                        return@withContext "couldn't write the image file"
                    }
                    out.use { o -> tmp.inputStream().use { it.copyTo(o) } }
                    null
                } finally {
                    tmp.delete()
                }
            }
            toast(err?.let { "Screenshot failed: $it" } ?: "Saved to Pictures/Shaderlay")
        }
    }

    /** Take a normal system screenshot with the shader visible in it. */
    private fun systemScreenshot() {
        val frame = root
        if (frame == null || !NativeEngine.nativeIsRunning()) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            return
        }
        scope?.launch {
            // Freeze the shaded frame, let capture see the overlay, screenshot, then restore.
            NativeEngine.nativeSetPaused(true)
            try {
                CaptureExclusion.apply(frame, null, false)
                delay(120)
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                delay(1500)
            } finally {
                // Always restore, even if cancelled: otherwise the shader would shade itself.
                withContext(NonCancellable) {
                    root?.let { CaptureExclusion.apply(it, null, true) }
                    delay(100)
                    NativeEngine.nativeSetPaused(false)
                }
            }
        }
    }

    private fun toast(msg: String) = main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }

    companion object {
        private const val TAG = "OverlayService"
        private const val FADE_MS = 180L
        const val ACTION_SNAPSHOT = "com.shaderlay.app.SNAPSHOT"
        const val ACTION_SYSTEM_SCREENSHOT = "com.shaderlay.app.SYSTEM_SCREENSHOT"

        @Volatile var instance: OverlayService? = null
            private set
    }
}
