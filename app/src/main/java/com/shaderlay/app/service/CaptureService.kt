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
        if (projection != null) return START_NOT_STICKY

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

        NativeEngine.nativeStart()?.let {
            fail("Renderer failed to start: $it")
            return START_NOT_STICKY
        }
        val (w, h) = displaySize()
        val surface = NativeEngine.nativeCaptureSurface(w, h)
        if (surface == null) {
            fail("Couldn't create the capture buffer")
            return START_NOT_STICKY
        }
        size = w to h
        display = mp.createVirtualDisplay(
            "Shaderlay", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main,
        )
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
        running = true
        Session.onEngineStarted()
        // While a tilt shader is on screen, Recenter takes the place of Save image
        // (notifications show three actions).
        notificationJob = CoroutineScope(Dispatchers.Main).launch {
            Session.state.map { it.tiltActive }.distinctUntilChanged().collect { tilt ->
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(tilt))
            }
        }
        return START_NOT_STICKY
    }

    private fun displaySize(): Pair<Int, Int> {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun resizeIfNeeded() {
        val vd = display ?: return
        val (w, h) = displaySize()
        if (w to h == size) return
        Log.i(TAG, "display resized to ${w}x$h")
        val surface = NativeEngine.nativeCaptureSurface(w, h) ?: return
        vd.resize(w, h, resources.displayMetrics.densityDpi)
        vd.surface = surface
        size = w to h
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        Session.onStartFailed(message)
        stopSelf()
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        notificationJob?.cancel()
        running = false
        Session.onEngineStopped()
        display?.release()
        display = null
        OverlayService.instance?.detachOutput()
        NativeEngine.nativeStop()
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
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "com.shaderlay.app.STOP"
        const val ACTION_RECENTER = "com.shaderlay.app.RECENTER"

        @Volatile var running = false
            private set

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
