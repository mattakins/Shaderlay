package com.shaderlay.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import com.shaderlay.app.core.Session
import com.shaderlay.app.service.CaptureService

/** Invisible activity that asks for screen capture permission and starts the capture service. */
class ProjectionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // Android 14 offers "a single app" too; shading needs the whole screen, and picking an
        // app would leave every other shaded app with a stale picture.
        val intent = if (android.os.Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST) {
            if (resultCode == RESULT_OK && data != null) {
                CaptureService.start(this, resultCode, data)
            } else {
                Session.onStartFailed("Screen capture permission was declined")
            }
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val REQUEST = 1

        fun launch(context: Context) {
            context.startActivity(
                Intent(context, ProjectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
