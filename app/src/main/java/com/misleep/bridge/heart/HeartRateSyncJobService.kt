package com.misleep.bridge.heart

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.misleep.bridge.integration.XiaomiHeartRateSyncRunner
import com.misleep.bridge.ui.LiveNotification
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * System-scheduled heart-rate sync. Android owns the minimum 15-minute
 * periodic interval and may defer execution for Doze, battery or network
 * policy. This is not a per-minute promise.
 */
class HeartRateSyncJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        if (!running.compareAndSet(false, true)) return false
        Thread {
            val result = try {
                XiaomiHeartRateSyncRunner(applicationContext).run(force = false)
            } catch (_: Throwable) {
                null
            }
            try {
                val notification = LiveNotification(applicationContext)
                if (result?.success == true && result.lastBpm != null) {
                    val time = result.lastTs?.let {
                        Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("HH:mm"))
                    } ?: "刚刚"
                    notification.update(
                        title = "心率 ${result.lastBpm} bpm",
                        detail = "$time 更新 · 后台同步 · 小米云端",
                        ongoing = false,
                        tab = 1
                    )
                } else if (result != null && !result.success) {
                    // Backoff and missing-session states are normal, not
                    // errors the user needs a notification for.
                    val quiet = result.message.contains("退避") ||
                        result.message.contains("没有可用的独立小米会话")
                    if (!quiet) {
                        notification.update(
                            title = "心率后台同步异常",
                            detail = result.message,
                            ongoing = false,
                            tab = 1,
                            error = true
                        )
                    }
                }
            } catch (_: Throwable) {
                // Notification failure must never break the background sync.
            }
            running.set(false)
            // Retry is left to the next system period; the runner already
            // persisted a backoff timestamp and an error log entry.
            jobFinished(params, result == null)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // Returning true requests a retry; the next run still checks the
        // persisted backoff state before contacting the cloud.
        return true
    }

    companion object {
        internal val running = AtomicBoolean(false)
    }
}

class HeartRateSyncScheduler(private val context: Context) {
    private val scheduler: JobScheduler? =
        context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler

    fun schedule(): Boolean {
        val service = scheduler ?: return false
        val component = ComponentName(context, HeartRateSyncJobService::class.java)
        val job = JobInfo.Builder(JOB_ID, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(MIN_INTERVAL_MS)
            .setPersisted(false)
            .build()
        return runCatching {
            service.schedule(job) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
    }

    fun cancel() {
        runCatching { scheduler?.cancel(JOB_ID) }
    }

    fun isScheduled(): Boolean =
        runCatching { scheduler?.getPendingJob(JOB_ID) != null }.getOrDefault(false)

    companion object {
        const val JOB_ID = 1501
        const val MIN_INTERVAL_MS = 15L * 60L * 1000L
    }
}
