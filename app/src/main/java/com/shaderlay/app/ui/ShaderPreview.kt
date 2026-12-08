package com.shaderlay.app.ui

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shaderlay.app.engine.EngineHost
import com.shaderlay.app.engine.EngineThread

/** Size of the engine's test scene; the preview keeps its shape. */
private const val SCENE_W = 160f
private const val SCENE_H = 144f

/** A live test scene drawn through the current shader. Runs only while the screen is started. */
@Composable
fun ShaderPreview(
    maxHeightDp: Int,
    modifier: Modifier = Modifier,
    /** False while something covers the preview; the engine stops drawing it then. */
    active: Boolean = true,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val link = remember { PreviewLink() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> link.setStarted(true)
                Lifecycle.Event.ON_STOP -> link.setStarted(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            link.setStarted(false)
        }
    }
    LaunchedEffect(active) { link.setActive(active) }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Box(
            Modifier
                .heightIn(max = maxHeightDp.dp)
                .aspectRatio(SCENE_W / SCENE_H)
                .clip(Shapes.inner)
                .background(Ink.ground),
        ) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = false
                        alpha = 0f
                        surfaceTextureListener = link.listener(this)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            overlay()
        }
    }
}

/** Connects one TextureView to the engine's preview while it has a surface and the screen is started. */
private class PreviewLink {
    private val main = Handler(Looper.getMainLooper())
    private var texture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var size = 0 to 0
    private var started = false
    private var attached = false
    private var view: TextureView? = null

    private var active = true

    fun setStarted(on: Boolean) {
        started = on
        sync()
    }

    fun setActive(on: Boolean) {
        active = on
        sync()
    }

    private fun sync() {
        val s = surface
        val want = started && active && s != null
        if (want && !attached) {
            attached = true
            val (w, h) = size
            EngineThread.post { EngineHost.setPreview(s!!, w, h) }
        } else if (!want && attached) {
            attached = false
            view?.animate()?.cancel()
            view?.alpha = 0f
            val old = s ?: return
            EngineThread.post { EngineHost.clearPreview(old) }
        }
    }

    fun listener(tv: TextureView) = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
            view = tv
            texture = st
            surface = Surface(st)
            size = width to height
            sync()
        }

        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
            size = width to height
            val s = surface ?: return
            if (attached) EngineThread.post { EngineHost.setPreview(s, width, height) }
        }

        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
            // Fade in on the first frame rather than flashing an empty surface.
            if (tv.alpha == 0f && attached) tv.animate().alpha(1f).setDuration(220).start()
        }

        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            val s = surface
            val wasAttached = attached
            attached = false
            surface = null
            texture = null
            view = null
            EngineThread.post {
                if (wasAttached && s != null) EngineHost.clearPreview(s)
                // Release only after the engine has let go of it.
                main.post {
                    s?.release()
                    st.release()
                }
            }
            return false
        }
    }
}
