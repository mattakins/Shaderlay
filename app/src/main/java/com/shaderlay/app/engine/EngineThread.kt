package com.shaderlay.app.engine

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * One background thread for engine calls that wait on the render thread (attaching surfaces,
 * starting and stopping). The render thread can be busy compiling a shader for seconds, so
 * these must never run on the main thread. One thread keeps them in order.
 */
object EngineThread {
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "shaderlay-engine-calls") }

    fun post(block: () -> Unit) = executor.execute(block)

    fun postDelayed(delayMs: Long, block: () -> Unit): ScheduledFuture<*> =
        executor.schedule(block, delayMs, TimeUnit.MILLISECONDS)
}
