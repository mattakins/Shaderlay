package com.shaderlay.app

import android.app.Application
import com.shaderlay.app.core.AppIcon
import com.shaderlay.app.core.PauseShortcut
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
        // The debug test pattern runs in its own process and needs none of this; starting it
        // there would also have two processes installing the bundled shaders at once.
        if (getProcessName() != packageName) return
        NativeEngine.nativeInit(cacheDir.absolutePath)
        Session.init(this)
        AppIcon.init(this)
        PauseShortcut.init(this)
        library = ShaderLibrary(this)
        appScope.launch { library.prepare() }
    }
}
