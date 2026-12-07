package com.shaderlay.app

import android.app.Application
import com.shaderlay.app.core.AppIcon
import com.shaderlay.app.core.Session
import com.shaderlay.app.engine.NativeEngine
import com.shaderlay.app.shaders.ShaderLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ShaderlayApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var library: ShaderLibrary
        private set

    override fun onCreate() {
        super.onCreate()
        NativeEngine.nativeInit(cacheDir.absolutePath)
        Session.init(this)
        AppIcon.init(this)
        library = ShaderLibrary(this)
        appScope.launch { library.prepare() }
    }
}
