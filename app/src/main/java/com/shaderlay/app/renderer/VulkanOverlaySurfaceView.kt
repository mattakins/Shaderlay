package com.shaderlay.app.renderer

import android.content.Context
import android.content.res.AssetManager
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.preference.PreferenceManager
import java.util.concurrent.atomic.AtomicBoolean

class VulkanOverlaySurfaceView(
    context: Context,
    private val onRendererFailure: (String) -> Unit
) : SurfaceView(context), SurfaceHolder.Callback {

    companion object {
        private const val TAG = "VulkanOverlayView"
        private const val KEY_SHADER_SELECTION = "shader_selection"
        private const val KEY_OVERLAY_OPACITY = "overlay_opacity"
        private const val DEFAULT_OPACITY = 50
        private const val PERCENT_SCALE = 100.0F
        private const val THREAD_JOIN_TIMEOUT_MILLIS = 2_000L
        private const val NANOSECONDS_PER_SECOND = 1_000_000_000.0F

        private const val EFFECT_NONE = 0
        private const val EFFECT_CRT = 1
        private const val EFFECT_SCANLINES = 2
        private const val EFFECT_LCD = 3

        private val SUPPORTED_SHADERS = setOf(
            "none",
            "crt",
            "scanlines",
            "lcd"
        )

        fun supportsShader(shaderName: String?): Boolean = shaderName in SUPPORTED_SHADERS

        fun effectForShader(shaderName: String?): Int = when (shaderName) {
            "none" -> EFFECT_NONE
            "crt" -> EFFECT_CRT
            "scanlines" -> EFFECT_SCANLINES
            "lcd" -> EFFECT_LCD
            else -> EFFECT_NONE
        }
    }

    @Volatile
    private var currentEffect: Int

    @Volatile
    private var currentOpacity: Float

    private var renderThread: VulkanRenderThread? = null
    private var destroyed = false
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        currentEffect = effectForShader(preferences.getString(KEY_SHADER_SELECTION, "crt"))
        currentOpacity = preferences.getInt(KEY_OVERLAY_OPACITY, DEFAULT_OPACITY) / PERCENT_SCALE

        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
        Log.d(TAG, "Vulkan overlay view initialized")
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (destroyed) return

        stopRenderThread()
        renderThread = VulkanRenderThread(
            context.assets,
            holder.surface,
            currentEffect,
            currentOpacity
        ) { message ->
            mainHandler.post {
                if (!destroyed) {
                    onRendererFailure(message)
                }
            }
        }.also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        renderThread?.requestResize()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopRenderThread()
    }

    fun updateShader(shaderName: String) {
        currentEffect = effectForShader(shaderName)
        renderThread?.updateEffect(currentEffect)
    }

    fun updateOpacity(opacity: Float) {
        currentOpacity = opacity.coerceIn(0.0F, 1.0F)
        renderThread?.updateOpacity(currentOpacity)
    }

    fun onDestroy() {
        if (destroyed) return

        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        holder.removeCallback(this)
        stopRenderThread()
    }

    private fun stopRenderThread() {
        val thread = renderThread ?: return
        renderThread = null
        thread.requestStop()
        try {
            thread.join(THREAD_JOIN_TIMEOUT_MILLIS)
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
            Log.w(TAG, "Interrupted while stopping Vulkan render thread", exception)
        }
    }

    private class VulkanRenderThread(
        private val assetManager: AssetManager,
        private val surface: Surface,
        initialEffect: Int,
        initialOpacity: Float,
        private val reportFailure: (String) -> Unit
    ) : Thread("VulkanRenderThread") {

        @Volatile
        private var running = true

        @Volatile
        private var effect = initialEffect

        @Volatile
        private var opacity = initialOpacity

        private val resizeRequested = AtomicBoolean(false)

        fun requestStop() {
            running = false
            interrupt()
        }

        fun requestResize() {
            resizeRequested.set(true)
        }

        fun updateEffect(newEffect: Int) {
            effect = newEffect
        }

        fun updateOpacity(newOpacity: Float) {
            opacity = newOpacity
        }

        override fun run() {
            var renderer = 0L
            try {
                renderer = VulkanNative.createRenderer(assetManager, surface)
                if (renderer == 0L) {
                    reportFailure("Vulkan renderer initialization failed")
                } else {
                    renderFrames(renderer)
                }
            } catch (error: LinkageError) {
                Log.e(TAG, "Vulkan native bridge failed", error)
                reportFailure("Vulkan native bridge is unavailable")
            } finally {
                if (renderer != 0L) {
                    VulkanNative.destroyRenderer(renderer)
                }
                Log.i(TAG, "Vulkan render thread stopped")
            }
        }

        private fun renderFrames(renderer: Long) {
            Log.i(TAG, "Vulkan render thread started")
            val startTime = System.nanoTime()
            var failure: String? = null
            while (running && failure == null) {
                if (resizeRequested.getAndSet(false) && !VulkanNative.resize(renderer)) {
                    failure = "Vulkan swapchain resize failed"
                } else {
                    val elapsedSeconds = (System.nanoTime() - startTime) / NANOSECONDS_PER_SECOND
                    if (!VulkanNative.drawFrame(renderer, effect, opacity, elapsedSeconds)) {
                        failure = "Vulkan frame rendering failed"
                    }
                }
            }
            failure?.let(reportFailure)
        }
    }
}
