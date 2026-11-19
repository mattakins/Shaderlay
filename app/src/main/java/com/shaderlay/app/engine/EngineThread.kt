package com.shaderlay.app.engine

import java.util.concurrent.Executors

/**
 * One background thread for engine calls that wait on the render thread (attaching surfaces,
 * starting and stopping). The render thread can be busy compiling a shader for seconds, so
 * these must never run on the main thread. One thread keeps them in order.
 */
object EngineThread {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "shaderlay-engine-calls") }

    fun post(block: () -> Unit) = executor.execute(block)
}
