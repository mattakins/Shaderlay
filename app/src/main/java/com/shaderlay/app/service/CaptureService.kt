package com.shaderlay.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import com.shaderlay.app.R
import com.shaderlay.app.core.Session
import com.shaderlay.app.engine.EngineHost
import com.shaderlay.app.engine.EngineThread
import com.shaderlay.app.engine.NativeEngine
import com.shaderlay.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Holds the screen capture and mirrors the display into the engine. */
class CaptureService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var size = 0 to 0
    private var notificationJob: Job? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) resizeIfNeeded()
        }
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RECENTER) {
            Session.recenterTilt()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (projection != null) {
            // Already running (e.g. a second Start); clear the starting state.
            Session.onAlreadyRunning()
            return START_NOT_STICKY
        }

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null) {
            fail("Missing screen capture permission")
            return START_NOT_STICKY
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
        if (mp == null) {
            fail("Screen capture was not granted")
            return START_NOT_STICKY
        }
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "projection stopped")
                main.post { stopSelf() }
            }
        }, main)
        projection = mp
        instance = this

        val (w, h) = displaySize()
        size = w to h
        // Start on the engine thread so it's ordered after any stop still in progress.
        EngineThread.post {
            val startError = EngineHost.acquireCapture()
            val surface = if (startError == null) NativeEngine.nativeCaptureSurface(w, h) else null
            main.post {
                if (projection !== mp) {
                    surface?.release()
                    return@post
                }
                when {
                    startError != null -> fail("Renderer failed to start: $startError")
                    surface == null -> fail("Couldn't create the capture buffer")
                    else -> onEngineReady(mp, surface, w, h)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun onEngineReady(mp: MediaProjection, surface: android.view.Surface, w: Int, h: Int) {
        // The projection can be revoked between consent and here (the screen locks, another
        // app starts capturing); that throws or returns null rather than giving a display.
        val vd = runCatching {
            mp.createVirtualDisplay(
                "Shaderlay", w, h, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main,
            )
        }.onFailure { Log.e(TAG, "createVirtualDisplay", it) }.getOrNull()
        if (vd == null) {
            surface.release()
            fail("Screen capture stopped before it started. Try again.")
            return
        }
        display = vd
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
        running = true
        Session.onEngineStarted()
        // While a tilt shader is on screen, Recenter takes the place of Save image
        // (notifications show three actions).
        notificationJob = CoroutineScope(Dispatchers.Main).launch {
            launch {
                Session.state.map { it.tiltActive }.distinctUntilChanged().collect { tilt ->
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(tilt))
                }
            }
            // The engine pauses shading while the screen and Android disagree on the rotation;
            // say why, and take the alert away once they agree again.
            Session.state.map { it.status?.rotationMismatch == true }.distinctUntilChanged().collect { out ->
                val nm = getSystemService(NotificationManager::class.java)
                if (out) nm.notify(ROTATION_ID, rotationNotification()) else nm.cancel(ROTATION_ID)
            }
        }
    }

    private fun rotationNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(ALERTS, "Shading paused", NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            this, 5, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("Shading paused")
            .setContentText("Screen rotation is out of sync. Rotate the device to fix it.")
            .setStyle(Notification.BigTextStyle().bigText("Screen rotation is out of sync. Rotate the device to fix it."))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun displaySize(): Pair<Int, Int> {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun resizeIfNeeded(swapped: Boolean = false) {
        val vd = display ?: return
        val (w, h) = displaySize().let { if (swapped) it.second to it.first else it }
        if (w to h == size) return
        Log.i(TAG, "display resized to ${w}x$h")
        EngineThread.post {
            // If the new buffer can't be made, the engine keeps the old one and `size` stays,
            // so the next display change tries again.
            val surface = NativeEngine.nativeCaptureSurface(w, h) ?: return@post
            main.post {
                if (display !== vd) {
                    surface.release()
                    return@post
                }
                size = w to h
                vd.resize(w, h, resources.displayMetrics.densityDpi)
                val old = vd.surface
                vd.surface = surface
                old?.release()
            }
        }
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        Session.onStartFailed(message)
        stopSelf()
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        notificationJob?.cancel()
        getSystemService(NotificationManager::class.java).cancel(ROTATION_ID)
        if (instance === this) instance = null
        running = false
        Session.onEngineStopped()
        display?.release()
        display = null
        OverlayService.instance?.detachOutput()
        // Stopping joins the render thread, which may be mid-compile; never on the main thread.
        EngineThread.post { EngineHost.releaseCapture() }
        projection?.stop()
        projection = null
        super.onDestroy()
    }

    private fun notification(tilt: Boolean = false): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Shader overlay", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val save = PendingIntent.getService(
            this, 2, Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SNAPSHOT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val shot = PendingIntent.getService(
            this, 3, Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SYSTEM_SCREENSHOT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("Shaderlay is on")
            .setContentText("Shading the screen")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Screenshot", shot).build())
            .addAction(
                if (tilt) {
                    val recenter = PendingIntent.getService(
                        this, 4, Intent(this, CaptureService::class.java).setAction(ACTION_RECENTER),
                        PendingIntent.FLAG_IMMUTABLE,
                    )
                    Notification.Action.Builder(null, "Recenter tilt", recenter).build()
                } else {
                    Notification.Action.Builder(null, "Save image", save).build()
                },
            )
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "CaptureService"
        private const val CHANNEL = "overlay"
        private const val NOTIFICATION_ID = 1
        private const val ALERTS = "alerts"
        private const val ROTATION_ID = 2
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "com.shaderlay.app.STOP"
        const val ACTION_RECENTER = "com.shaderlay.app.RECENTER"

        @Volatile var running = false
            private set

        @Volatile private var instance: CaptureService? = null

        /**
         * Testing only: record at the screen's size turned sideways (or back), which is what
         * the capture looks like when Android and the screen disagree on the rotation.
         */
        fun debugSwapCapture(swapped: Boolean) {
            val s = instance ?: return
            s.main.post { s.resizeIfNeeded(swapped) }
        }

        fun start(context: Context, code: Int, data: Intent) {
            Session.onStarting()
            context.startForegroundService(
                Intent(context, CaptureService::class.java).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data),
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}
