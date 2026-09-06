package com.shaderlay.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.preference.PreferenceManager
import com.shaderlay.app.R
import com.shaderlay.app.renderer.GLOverlaySurfaceView
import com.shaderlay.app.renderer.VulkanCapabilities
import com.shaderlay.app.renderer.VulkanOverlaySurfaceView
import com.shaderlay.app.ui.MainActivity

@Suppress("TooManyFunctions")
class OverlayService : Service(), SharedPreferences.OnSharedPreferenceChangeListener {

    companion object {
        private const val TAG = "OverlayService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "overlay_service_channel"
        private const val KEY_USE_VULKAN = "use_vulkan"
        private const val KEY_SHADER_SELECTION = "shader_selection"
        private const val KEY_SELECTED_SHADER_URI = "selected_shader_uri"
        private const val KEY_OVERLAY_OPACITY = "overlay_opacity"
        private const val DEFAULT_OVERLAY_OPACITY = 50
        private const val PERCENT_SCALE = 100.0F

        const val ACTION_START_OVERLAY = "com.shaderlay.app.START_OVERLAY"
        const val ACTION_STOP_OVERLAY = "com.shaderlay.app.STOP_OVERLAY"
        const val ACTION_TOGGLE_OVERLAY = "com.shaderlay.app.TOGGLE_OVERLAY"
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var isOverlayActive = false
    private lateinit var preferences: SharedPreferences
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "OverlayService created")

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        preferences = PreferenceManager.getDefaultSharedPreferences(this)
        preferences.registerOnSharedPreferenceChangeListener(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand: ${intent?.action}")

        when (intent?.action) {
            ACTION_START_OVERLAY -> startOverlay()
            ACTION_STOP_OVERLAY -> stopOverlay()
            ACTION_TOGGLE_OVERLAY -> toggleOverlay()
            else -> startOverlay()
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onSharedPreferenceChanged(
        sharedPreferences: SharedPreferences?,
        key: String?
    ) {
        when (key) {
            KEY_USE_VULKAN -> {
                if (isOverlayActive) {
                    mainHandler.post { replaceOverlayView() }
                }
            }

            KEY_SHADER_SELECTION,
            KEY_SELECTED_SHADER_URI -> applyShaderSelection(sharedPreferences ?: preferences)

            KEY_OVERLAY_OPACITY -> {
                val opacity = sharedPreferences
                    ?.getInt(KEY_OVERLAY_OPACITY, DEFAULT_OVERLAY_OPACITY)
                    ?: DEFAULT_OVERLAY_OPACITY
                when (val view = overlayView) {
                    is VulkanOverlaySurfaceView -> view.updateOpacity(opacity / PERCENT_SCALE)
                    is GLOverlaySurfaceView -> view.updateOpacity(opacity / PERCENT_SCALE)
                }
            }
        }
    }

    private fun applyShaderSelection(sharedPreferences: SharedPreferences) {
        val shaderName = sharedPreferences.getString(KEY_SHADER_SELECTION, "crt") ?: "crt"
        val externalShaderUri = sharedPreferences.getString(KEY_SELECTED_SHADER_URI, null)

        mainHandler.post {
            if (!isOverlayActive) return@post

            val useVulkan = shouldUseVulkan(shaderName)
            when (val view = overlayView) {
                is VulkanOverlaySurfaceView -> {
                    if (useVulkan) {
                        view.updateShader(shaderName)
                    } else {
                        replaceOverlayView(forceOpenGl = true)
                    }
                }

                is GLOverlaySurfaceView -> {
                    if (useVulkan) {
                        replaceOverlayView()
                    } else {
                        view.updateShader(shaderName, externalShaderUri)
                    }
                }
            }
        }
    }

    private fun startOverlay() {
        if (isOverlayActive) {
            Log.d(TAG, "Overlay already active")
            return
        }

        try {
            val view = createOverlayView()
            overlayView = view

            // Add overlay to window manager
            windowManager?.addView(view, createLayoutParams())
            isOverlayActive = true

            // Start foreground service
            startForeground(NOTIFICATION_ID, createNotification())

            Log.d(TAG, "Overlay started successfully")
        } catch (e: Exception) {
            overlayView?.let { view ->
                destroyOverlayView(view)
                runCatching { windowManager?.removeView(view) }
            }
            overlayView = null
            isOverlayActive = false
            Log.e(TAG, "Failed to start overlay", e)
            stopSelf()
        }
    }

    private fun createOverlayView(forceOpenGl: Boolean = false): View {
        val shaderName = preferences.getString(KEY_SHADER_SELECTION, "crt") ?: "crt"
        val useVulkan = !forceOpenGl && shouldUseVulkan(shaderName)

        if (!forceOpenGl &&
            preferences.getBoolean(KEY_USE_VULKAN, false) &&
            !VulkanOverlaySurfaceView.supportsShader(shaderName)
        ) {
            Log.i(TAG, "Shader '$shaderName' requires the OpenGL ES backend")
        }

        return if (useVulkan) {
            Log.i(TAG, "Creating Vulkan overlay backend")
            VulkanOverlaySurfaceView(this) { reason -> handleVulkanFailure(reason) }
        } else {
            Log.i(TAG, "Creating OpenGL ES overlay backend")
            GLOverlaySurfaceView(this)
        }
    }

    private fun shouldUseVulkan(shaderName: String): Boolean {
        return preferences.getBoolean(KEY_USE_VULKAN, false) &&
            VulkanOverlaySurfaceView.supportsShader(shaderName) &&
            VulkanCapabilities.isSupported(this)
    }

    private fun createLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams().apply {
            type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            format = PixelFormat.TRANSLUCENT

            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
    }

    private fun handleVulkanFailure(reason: String) {
        mainHandler.post {
            if (!isOverlayActive || overlayView !is VulkanOverlaySurfaceView) {
                return@post
            }

            Log.e(TAG, "$reason; falling back to OpenGL ES")
            replaceOverlayView(forceOpenGl = true)
        }
    }

    private fun replaceOverlayView(forceOpenGl: Boolean = false) {
        if (!isOverlayActive) return

        val previousView = overlayView
        if (previousView != null) {
            destroyOverlayView(previousView)
            runCatching { windowManager?.removeView(previousView) }
                .onFailure { Log.w(TAG, "Could not remove previous overlay backend", it) }
            overlayView = null
        }

        var replacement: View? = null
        runCatching {
            val newView = createOverlayView(forceOpenGl)
            replacement = newView
            windowManager?.addView(newView, createLayoutParams())
            overlayView = newView
            Log.i(
                TAG,
                "Overlay backend changed to ${if (newView is VulkanOverlaySurfaceView) "Vulkan" else "OpenGL ES"}"
            )
        }.onFailure { exception ->
            replacement?.let { view ->
                destroyOverlayView(view)
                runCatching { windowManager?.removeView(view) }
            }
            overlayView = null
            isOverlayActive = false
            Log.e(TAG, "Failed to replace overlay renderer", exception)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun destroyOverlayView(view: View) {
        when (view) {
            is VulkanOverlaySurfaceView -> view.onDestroy()
            is GLOverlaySurfaceView -> view.onDestroy()
        }
    }

    private fun stopOverlay() {
        if (!isOverlayActive) {
            Log.d(TAG, "Overlay not active")
            return
        }

        try {
            overlayView?.let { view ->
                destroyOverlayView(view)
                windowManager?.removeView(view)
            }
            overlayView = null
            isOverlayActive = false

            Log.d(TAG, "Overlay stopped successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop overlay", e)
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun toggleOverlay() {
        if (isOverlayActive) {
            stopOverlay()
        } else {
            startOverlay()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_service_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.overlay_service_description)
                enableLights(false)
                enableVibration(false)
                setShowBadge(false)
            }

            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val mainPendingIntent = PendingIntent.getActivity(
            this,
            0,
            mainIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, OverlayService::class.java).apply {
            action = ACTION_TOGGLE_OVERLAY
        }

        val togglePendingIntent = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(mainPendingIntent)
            .addAction(
                R.drawable.ic_toggle,
                if (isOverlayActive) "Stop" else "Start",
                togglePendingIntent
            )
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        Log.d(TAG, "OverlayService destroyed")
        if (::preferences.isInitialized) {
            preferences.unregisterOnSharedPreferenceChangeListener(this)
        }
        mainHandler.removeCallbacksAndMessages(null)
        stopOverlay()
        super.onDestroy()
    }
}
