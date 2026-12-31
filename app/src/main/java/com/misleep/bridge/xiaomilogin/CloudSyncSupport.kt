package com.misleep.bridge.xiaomilogin

import java.io.File
import java.io.IOException
import java.time.Instant

internal object CloudSyncSupport {

    /**
     * Retries only transient transport/server failures. Authentication expiry
     * and schema errors are surfaced immediately; a 429 respects Retry-After.
     */
    fun <T> withRetry(
        maxAttempts: Int,
        label: String,
        onRetry: (String) -> Unit = {},
        block: () -> T
    ): T {
        var last: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                return block()
            } catch (t: XiaomiAuthExpiredException) {
                throw t
            } catch (t: XiaomiRateLimitException) {
                last = t
                if (attempt >= maxAttempts) break
                val waitMs = (t.retryAfterSec.coerceIn(1L, 300L)) * 1000L
                onRetry("$label 限流，${waitMs / 1000} 秒后重试")
                sleep(waitMs)
            } catch (t: XiaomiLoginException) {
                last = t
                if (attempt >= maxAttempts || !isTransient(t)) break
                val waitMs = 800L * (1L shl (attempt - 1))
                onRetry("$label 暂不可用，重试中")
                sleep(waitMs)
            } catch (t: IOException) {
                last = t
                if (attempt >= maxAttempts) break
                val waitMs = 800L * (1L shl (attempt - 1))
                onRetry("$label 网络错误，重试中")
                sleep(waitMs)
            }
        }
        throw last ?: XiaomiLoginException("$label 请求失败")
    }

    private fun isTransient(t: Throwable): Boolean {
        val message = t.message.orEmpty()
        return message.contains("HTTP 5") ||
            message.contains("超时") ||
            message.contains("网络") ||
            message.contains("暂不可用")
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    fun appendError(file: File, source: String, message: String) {
        try {
            file.appendText(
                "${Instant.now()} source=$source message=${message.replace('\n', ' ').take(500)}\n"
            )
        } catch (_: Throwable) {
            // The main sync result is still returned; a failed log append must
            // not hide the real sync state.
        }
    }

    fun backoffMs(consecutiveFailures: Int): Long {
        val exponent = consecutiveFailures.coerceIn(0, 6)
        return (60_000L shl exponent).coerceAtMost(3_600_000L)
    }
}
