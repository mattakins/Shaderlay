package com.shaderlay.app.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.shaderlay.app.ShaderlayApp
import com.shaderlay.app.core.ProfileStore
import com.shaderlay.app.core.Session
import com.shaderlay.app.service.OverlayService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val accessibilityOn = MutableStateFlow(false)
    private val notificationsOn = MutableStateFlow(true)
    /** Setup on screen, and how it was opened; null shows the main screen. */
    private val setupMode = MutableStateFlow<SetupMode?>(null)
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) importFolder(uri)
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsOn.value = notificationsEnabled()
    }
    val messages = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        accessibilityOn.value = isAccessibilityEnabled()
        notificationsOn.value = notificationsEnabled()
        if (!SetupStore.isDone(this)) {
            // Installs from before setup existed already have a shader; don't walk them through it.
            if (Session.profileFor(ProfileStore.DEFAULT).preset != null) {
                SetupStore.markDone(this)
            } else {
                setupMode.value = SetupMode.First
            }
        }
        val app = application as ShaderlayApp
        setContent {
            ShaderlayTheme {
                val mode by setupMode.collectAsStateWithLifecycle()
                AnimatedContent(
                    mode,
                    contentKey = { it != null },
                    transitionSpec = {
                        if (targetState == null) {
                            // Setup hands over to the main screen, which settles into place.
                            (fadeIn(tween(420, delayMillis = 100)) + scaleIn(tween(620, easing = Motion.expo), initialScale = 0.96f))
                                .togetherWith(fadeOut(tween(220)))
                        } else {
                            fadeIn(tween(360, delayMillis = 80)).togetherWith(fadeOut(tween(200)))
                        }
                    },
                    label = "root",
                ) { m ->
                    if (m != null) {
                        SetupFlow(
                            mode = m,
                            library = app.library,
                            accessibilityOn = accessibilityOn,
                            notificationsOn = notificationsOn,
                            onOpenAccessibility = ::openAccessibilitySettings,
                            onOpenAppInfo = ::openAppInfo,
                            onRequestNotifications = ::requestNotifications,
                            onClose = { setupMode.value = null },
                        )
                    } else {
                        ShaderlayScreen(
                            library = app.library,
                            accessibilityOn = accessibilityOn,
                            notificationsOn = notificationsOn,
                            messages = messages,
                            onImportFolder = { pickFolder.launch(null) },
                            onRunSetup = { setupMode.value = it },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Session.onUiVisible(true)
    }

    override fun onStop() {
        Session.onUiVisible(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        accessibilityOn.value = isAccessibilityEnabled()
        notificationsOn.value = notificationsEnabled()
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (OverlayService.instance != null) return true
        val am = getSystemService(AccessibilityManager::class.java)
        val me = ComponentName(this, OverlayService::class.java)
        return am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.let { s -> s.packageName == me.packageName && s.name == me.className } }
    }

    private fun notificationsEnabled(): Boolean = getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    /**
     * Ask for notifications. Android shows its dialog at most twice; after that, or when they're
     * blocked in settings, the app's notification settings open instead.
     */
    private fun requestNotifications() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val canAsk = Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED &&
            (!prefs.getBoolean(KEY_NOTIFICATIONS_ASKED, false) || shouldShowRequestPermissionRationale(permission))
        if (canAsk) {
            prefs.edit().putBoolean(KEY_NOTIFICATIONS_ASKED, true).apply()
            notifPermission.launch(permission)
        } else {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openAppInfo() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun importFolder(uri: Uri) {
        val app = application as ShaderlayApp
        messages.value = "Importing…"
        lifecycleScope.launch {
            messages.value = app.library.importFolder(uri) ?: "Folder imported"
        }
    }

    private companion object {
        const val KEY_NOTIFICATIONS_ASKED = "notifications_asked"
    }
}
