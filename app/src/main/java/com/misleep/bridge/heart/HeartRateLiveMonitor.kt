package com.misleep.bridge.heart

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.misleep.bridge.integration.XiaomiHeartRateSyncRunner
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground-only heart-rate polling.
 *
 * The host Activity controls start/stop in onResume/onPause. There is no
 * background daemon and no alarm; a future WorkManager/JobScheduler path is a
 * separate, system-constrained feature.
 */
class HeartRateLiveMonitor(
    context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onPollingState(message: String)
        fun onPollingResult(result: XiaomiHeartRateSyncRunner.Result)
        fun onPollingError(message: String)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "misleep-hr-foreground").apply { isDaemon = true }
    }
    private val running = AtomicBoolean(false)
    private var future: ScheduledFuture<*>? = null

    fun start() {
        if (executor.isShutdown) return
        if (!running.compareAndSet(false, true)) return
        future = executor.scheduleWithFixedDelay(
            { pollOnce() },
            0L,
            POLL_INTERVAL_SECONDS,
            TimeUnit.SECONDS
        )
    }

    fun stop() {
        running.set(false)
        future?.cancel(false)
        future = null
        // Release the worker thread: MainActivity creates a new monitor on
        // every resume, and a ScheduledThreadPoolExecutor thread would
        // otherwise stay alive forever after stop().
        executor.shutdownNow()
    }

    private fun pollOnce() {
        if (!running.get()) return
        dispatch { listener.onPollingState("正在前台轮询心率…") }
        try {
            val result = XiaomiHeartRateSyncRunner(appContext).run(
                force = false,
                onProgress = { message -> dispatch { listener.onPollingState(message) } }
            )
            dispatch {
                if (result.success) listener.onPollingResult(result)
                else listener.onPollingError(result.message)
            }
        } catch (t: Throwable) {
            dispatch {
                listener.onPollingError("心率轮询异常（${t.javaClass.simpleName}）")
            }
        }
    }

    private fun dispatch(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    companion object {
        const val POLL_INTERVAL_SECONDS = 60L
    }
}
