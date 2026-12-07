package com.shaderlay.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.shaderlay.app.ShaderlayApp
import com.shaderlay.app.core.AreaConfig
import com.shaderlay.app.engine.NativeEngine
import com.shaderlay.app.shaders.ShaderLibrary
import kotlinx.coroutines.launch
import com.shaderlay.app.core.Session
import com.shaderlay.app.service.OverlayService
import org.json.JSONObject

/**
 * Debug-only hooks for driving the app over adb, e.g.
 * `adb shell am broadcast -p com.shaderlay.app.debug -a shaderlay.debug.SNAPSHOT`.
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "shaderlay.debug.SNAPSHOT" -> forward(context, OverlayService.ACTION_SNAPSHOT)
            "shaderlay.debug.SYSTEM_SCREENSHOT" -> forward(context, OverlayService.ACTION_SYSTEM_SCREENSHOT)
            // `am broadcast` prints the result data, so this reads the engine status over adb.
            "shaderlay.debug.STATUS" -> resultData = NativeEngine.nativeStatus() ?: "{}"
            // What each way of reading the screen size reports, to check them after a rotation.
            "shaderlay.debug.SIZES" -> resultData = sizes(context)
            // Imitate a rotation desync: `--ez swapped true` records at the turned size.
            "shaderlay.debug.SWAP_CAPTURE" ->
                com.shaderlay.app.service.CaptureService.debugSwapCapture(intent.getBooleanExtra("swapped", true))
            "shaderlay.debug.PRESET" -> Session.selectPreset(intent.getStringExtra("path"))
            "shaderlay.debug.CONFIG" -> intent.getStringExtra("json")?.let {
                Session.setConfig(AreaConfig.fromJson(JSONObject(it)))
            }
            "shaderlay.debug.DOWNLOAD" -> {
                val app = context.applicationContext as ShaderlayApp
                val url = intent.getStringExtra("url") ?: ShaderLibrary.REPO_ZIP
                val pending = goAsync()
                app.appScope.launch {
                    val err = app.library.downloadFull(url) { _, _ -> }
                    Log.i("DebugReceiver", "download: ${err ?: "ok"}, ${app.library.presets.value.size} presets")
                    pending.finish()
                }
            }
        }
    }

    private fun sizes(context: Context): String {
        fun describe(c: Context): String {
            val d = c.getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            d.getRealMetrics(m)
            val max = runCatching {
                c.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds.let { "${it.width()}x${it.height()}" }
            }.getOrElse { "n/a" }
            return "real ${m.widthPixels}x${m.heightPixels} rot ${d.rotation} mode ${d.mode.physicalWidth}x${d.mode.physicalHeight} maxWindow $max"
        }
        val overlay = OverlayService.instance?.let { describe(it) } ?: "none"
        return "app: ${describe(context.applicationContext)} | overlay: $overlay"
    }

    private fun forward(context: Context, action: String) {
        context.startService(Intent(context, OverlayService::class.java).setAction(action))
    }
}
