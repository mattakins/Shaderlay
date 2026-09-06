package com.shaderlay.app.renderer

import android.content.res.AssetManager
import android.view.Surface

internal object VulkanNative {

    init {
        System.loadLibrary("shaderlaynative")
    }

    external fun isSupported(): Boolean

    external fun createRenderer(assetManager: AssetManager, surface: Surface): Long

    external fun drawFrame(
        renderer: Long,
        effect: Int,
        opacity: Float,
        timeSeconds: Float
    ): Boolean

    external fun resize(renderer: Long): Boolean

    external fun destroyRenderer(renderer: Long)
}
