package com.misleep.bridge.integration

import android.content.Context
import com.misleep.bridge.data.SyncHistoryEntry
import com.misleep.bridge.data.SyncHistoryStore
import com.misleep.bridge.health.HealthConnectSleepOverlapGuard
import com.misleep.bridge.health.HealthConnectSleepWriter
import com.misleep.bridge.xiaomilogin.CookieSessionManager
import com.misleep.bridge.xiaomilogin.XiaomiAuthExpiredException
import com.misleep.bridge.xiaomilogin.XiaomiCloudSleepDataSource
import com.misleep.bridge.xiaomilogin.XiaomiLoginException
import com.misleep.bridge.xiaomilogin.XiaomiPassportClient
import com.misleep.bridge.core.sync.FileErrorLog
import com.misleep.bridge.core.sync.FileSyncStateStore
import com.misleep.bridge.core.sync.IncrementalSyncEngine
import java.io.File
import java.time.Instant

/**
 * Real Xiaomi-cloud sleep sync into the existing Health Connect pipeline.
 *
 * This class only runs after an explicit user confirmation in
 * XiaomiLoginActivity. It re-validates the encrypted session, fetches real
 * sleep rows, parses them into the core SleepSession model, and hands them to
 * the existing IncrementalSyncEngine + HealthConnectSleepWriter. The overlap
 * guard is a read-only wrapper that skips sessions already covered by another
 * Health Connect application; it never deletes or rewrites foreign records.
 */
class XiaomiSleepSyncRunner(private val context: Context) {

    data class Result(
        val success: Boolean,
        val message: String,
        val fetched: Int,
        val written: Int,
        val updated: Int,
        val skippedDuplicates: Int,
        val skippedForeign: Int,
        val validationFailed: Int,
        val writeFailed: Int,
        val parseErrors: Int,
        val errors: List<String>,
        val durationMs: Long,
        val reportPath: String?
    )

    fun run(): Result {
        val started = System.currentTimeMillis()
        val manager = CookieSessionManager(context)
        val stored = manager.load() ?: return failure(
            "没有可用的独立小米会话，请先扫码登录并验证授权",
            started
        )
        val client = XiaomiPassportClient()
        val account = try {
            client.validateSession(stored).also { validated ->
                if (!manager.updateAfterValidation(
                        stored,
                        validated.userId,
                        validated.passToken,
                        validated.cookieHeader
                    )
                ) {
                    return failure("会话更新失败：无法保存加密凭证", started)
                }
            }
        } catch (t: XiaomiAuthExpiredException) {
            manager.markExpired(stored)
            return failure("小米会话已过期，请重新验证授权或扫码登录", started)
        } catch (t: Throwable) {
            return failure(
                if (t is XiaomiLoginException) t.message ?: "授权验证失败"
                else "授权验证失败（${t.javaClass.simpleName}）",
                started
            )
        }

        val stateFile = File(context.filesDir, STATE_FILE)
        val errorFile = File(context.filesDir, ERROR_FILE)
        val guard = HealthConnectSleepOverlapGuard(
            context = context,
            delegate = HealthConnectSleepWriter(context)
        )
        val source = XiaomiCloudSleepDataSource(
            client = client,
            session = account
        )
        val engine = IncrementalSyncEngine(
            writer = guard,
            stateStore = FileSyncStateStore(stateFile),
            errorLog = FileErrorLog(errorFile)
        )

        val report = try {
            engine.sync(source)
        } catch (t: Throwable) {
            return failure(
                "同步引擎异常（${t.javaClass.simpleName}）",
                started,
                guard.skippedForeignCount
            )
        }
        val errors = report.errors.map { it.message }.take(5)
        val authExpired = report.errors.any { error ->
            val message = error.message
            message.contains("会话") ||
                message.contains("过期") ||
                message.contains("HTTP 401") ||
                message.contains("HTTP 403")
        }
        if (authExpired) {
            manager.markExpired(manager.load() ?: stored)
        }
        val success = report.success && report.writeFailed == 0
        val duration = System.currentTimeMillis() - started
        val message = if (success) {
            "真实睡眠同步完成：拉取 ${report.fetched} 条，写入/更新 ${report.written + report.updated} 条，跳过外部重叠 ${guard.skippedForeignCount} 条"
        } else {
            val first = errors.firstOrNull() ?: "写入或读取存在错误"
            "同步未完全成功：$first"
        }
        val reportPath = writeReport(
            fetched = report.fetched,
            written = report.written,
            updated = report.updated,
            skippedDuplicates = report.skippedDuplicates,
            skippedForeign = guard.skippedForeignCount,
            validationFailed = report.validationFailed,
            writeFailed = report.writeFailed,
            parseErrors = report.parseErrors,
            success = success,
            message = message,
            errors = errors
        )
        SyncHistoryStore(context).add(
            SyncHistoryEntry(
                timestamp = Instant.now().toString(),
                source = "小米云端睡眠同步（非官方）",
                written = report.written + report.updated,
                skipped = report.skippedDuplicates + guard.skippedForeignCount,
                errors = report.errors.size,
                durationMs = duration,
                success = success,
                errorMessage = if (success) null else errors.firstOrNull(),
                id = "xiaomi-cloud-sleep:${started}",
                kind = "xiaomi_cloud_sleep",
                detail = "拉取 ${report.fetched} · 写入/更新 ${report.written + report.updated} · 跳过外部重叠 ${guard.skippedForeignCount} · 重复 ${report.skippedDuplicates}"
            )
        )
        return Result(
            success = success,
            message = message,
            fetched = report.fetched,
            written = report.written,
            updated = report.updated,
            skippedDuplicates = report.skippedDuplicates,
            skippedForeign = guard.skippedForeignCount,
            validationFailed = report.validationFailed,
            writeFailed = report.writeFailed,
            parseErrors = report.parseErrors,
            errors = errors,
            durationMs = duration,
            reportPath = reportPath
        )
    }

    private fun writeReport(
        fetched: Int,
        written: Int,
        updated: Int,
        skippedDuplicates: Int,
        skippedForeign: Int,
        validationFailed: Int,
        writeFailed: Int,
        parseErrors: Int,
        success: Boolean,
        message: String,
        errors: List<String>
    ): String? = try {
        val file = File(context.filesDir, REPORT_FILE)
        file.writeText(
            buildString {
                appendLine("=== MiSleep Bridge Xiaomi cloud sleep sync ===")
                appendLine("time=${Instant.now()}")
                appendLine("success=$success")
                appendLine("fetched=$fetched")
                appendLine("written=$written")
                appendLine("updated=$updated")
                appendLine("skippedDuplicates=$skippedDuplicates")
                appendLine("skippedForeignOverlap=$skippedForeign")
                appendLine("validationFailed=$validationFailed")
                appendLine("writeFailed=$writeFailed")
                appendLine("parseErrors=$parseErrors")
                appendLine("message=$message")
                errors.forEach { appendLine("error=$it") }
            }
        )
        file.absolutePath
    } catch (_: Throwable) {
        null
    }

    private fun failure(
        message: String,
        started: Long,
        skippedForeign: Int = 0
    ): Result = Result(
        success = false,
        message = message,
        fetched = 0,
        written = 0,
        updated = 0,
        skippedDuplicates = 0,
        skippedForeign = skippedForeign,
        validationFailed = 0,
        writeFailed = 0,
        parseErrors = 0,
        errors = listOf(message),
        durationMs = System.currentTimeMillis() - started,
        reportPath = null
    )

    companion object {
        private const val STATE_FILE = "phase14_xiaomi_cloud_sync_state.json"
        private const val ERROR_FILE = "phase14_xiaomi_cloud_errors.jsonl"
        private const val REPORT_FILE = "phase14_xiaomi_cloud_sync_report.txt"
    }
}
