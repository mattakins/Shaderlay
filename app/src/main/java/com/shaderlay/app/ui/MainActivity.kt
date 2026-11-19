package com.shaderlay.app.ui

import android.Manifest
import android.content.ComponentName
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import com.shaderlay.app.ShaderlayApp
import com.shaderlay.app.service.OverlayService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val accessibilityOn = MutableStateFlow(false)
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) importFolder(uri)
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val messages = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val app = application as ShaderlayApp
        setContent {
            MaterialTheme(colorScheme = Palette) {
                ShaderlayScreen(
                    library = app.library,
                    accessibilityOn = accessibilityOn,
                    messages = messages,
                    onOpenAccessibility = ::openAccessibilitySettings,
                    onOpenAppInfo = ::openAppInfo,
                    onImportFolder = { pickFolder.launch(null) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        accessibilityOn.value = isAccessibilityEnabled()
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (OverlayService.instance != null) return true
        val am = getSystemService(AccessibilityManager::class.java)
        val me = ComponentName(this, OverlayService::class.java)
        return am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.let { s -> s.packageName == me.packageName && s.name == me.className } }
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
}

private val Palette = darkColorScheme(
    primary = Color(0xFF8AB4FF),
    onPrimary = Color(0xFF0B1A33),
    primaryContainer = Color(0xFF1E2A44),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFFB7C4DE),
    background = Color(0xFF0E1015),
    surface = Color(0xFF0E1015),
    surfaceVariant = Color(0xFF1A1D24),
    surfaceContainer = Color(0xFF161920),
    surfaceContainerHigh = Color(0xFF1C2028),
    onSurface = Color(0xFFE4E6EB),
    onSurfaceVariant = Color(0xFFA9AFBC),
    outline = Color(0xFF3A3F4B),
    error = Color(0xFFFF8A80),
)
