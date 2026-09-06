package com.shaderlay.app.renderer

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

object VulkanCapabilities {

    private const val TAG = "VulkanCapabilities"

    @Volatile
    private var cachedSupport: Boolean? = null

    fun isSupported(context: Context): Boolean {
        cachedSupport?.let { return it }

        return synchronized(this) {
            cachedSupport ?: detectSupport(context.applicationContext).also {
                cachedSupport = it
            }
        }
    }

    private fun detectSupport(context: Context): Boolean {
        val packageManager = context.packageManager
        val declaresVulkan = packageManager.hasSystemFeature(
            PackageManager.FEATURE_VULKAN_HARDWARE_VERSION
        ) && packageManager.hasSystemFeature(
            PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL
        )

        if (!declaresVulkan) {
            Log.i(TAG, "Android reports no Vulkan hardware support")
            return false
        }

        val nativeSupport = try {
            VulkanNative.isSupported()
        } catch (error: LinkageError) {
            Log.w(TAG, "The Vulkan loader is unavailable", error)
            false
        }

        Log.i(TAG, "Vulkan support: declared=$declaresVulkan native=$nativeSupport")
        return nativeSupport
    }
}
