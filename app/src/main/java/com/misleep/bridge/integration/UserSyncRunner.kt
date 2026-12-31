package com.misleep.bridge.integration

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import com.misleep.bridge.core.json.JsonSleepDataSource
import com.misleep.bridge.core.json.SleepJsonParser
import com.misleep.bridge.core.sync.FileErrorLog
import com.misleep.bridge.core.sync.FileSyncStateStore
import com.misleep.bridge.core.sync.IncrementalSyncEngine
import com.misleep.bridge.core.util.Fingerprints
import com.misleep.bridge.health.HealthConnectSleepInspector
import com.misleep.bridge.health.HealthConnectSleepWriter
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime

/**
 * UI-triggered TEST data validation sync.
 *
 * It intentionally uses only the bundled synthetic fixture. It writes the
 * fixture through the real Phase 6 core and Health Connect writer, verifies an
 * incremental second pass and a forced duplicate replay, then removes every
 * TEST record it created. No synthetic record is left in Health Connect.
 */
class UserSyncRunner(private val context: Context) {

    data class Result(
        val success: Boolean,
        val written: Int,
        val skipped: Int,
        val errors: Int,
        val durationMs: Long,
        val errorMessage: String?,
        val report: String
    )

    private class Failure(message: String) : Exception(message)

    fun run(): Result {
        val started = SystemClock.elapsedRealtime()
        val stateFile = File(context.filesDir, DEMO_STATE_FILE)
        val errorFile = File(context.filesDir, DEMO_ERROR_FILE)
        var written = 0
        var skipped = 0
        var errors = 0
        var errorMessage: String? = null
        var success = false
        var expectedIds: Set<String> = emptySet()
        var minStart: Instant? = null
        var maxEnd: Instant? = null
        val sb = StringBuilder()
        sb.appendLine("=== MiSleep Bridge 0.8.0 UI sync (TEST) ===")
        sb.appendLine("checkedAt=${OffsetDateTime.now()}")

        try {
            val sdkStatus = HealthConnectClient.getSdkStatus(context)
            if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
                throw Failure("Health Connect SDK 不可用 (status=$sdkStatus)")
            }
            val client = HealthConnectClient.getOrCreate(context)
            val granted = runBlocking { client.permissionController.getGrantedPermissions() }
            val missing = HealthConnectSleepWriter.REQUIRED_PERMISSIONS - granted
            if (missing.isNotEmpty()) {
                throw Failure("缺少 Health Connect 权限：${missing.sorted()}")
            }

            val parsed = SleepJsonParser.parse(readAsset(MOCK_ASSET))
            sb.appendLine("source=${parsed.source}")
            sb.appendLine("parseSessions=${parsed.sessions.size}")
            sb.appendLine("parseErrors=${parsed.errors.size}")
            if (parsed.sessions.isEmpty() || parsed.errors.isNotEmpty()) {
                val message = parsed.errors.joinToString("; ") { "${it.code}: ${it.message}" }
                throw Failure("TEST 数据解析失败：$message")
            }

            val sessions = parsed.sessions
            val sourceId = parsed.source ?: "mock-test"
            expectedIds = sessions.map { Fingerprints.clientRecordId(it) }.toSet()
            minStart = sessions.minOf { it.start }.minusSeconds(60)
            maxEnd = sessions.maxOf { it.end }.plusSeconds(60)
            val rangeStart = minStart!!
            val rangeEnd = maxEnd!!

            val inspector = HealthConnectSleepInspector(context)
            val preExisting = inspector.readByClientRecordIds(expectedIds, rangeStart, rangeEnd)
            if (preExisting.isNotEmpty()) {
                inspector.deleteByRecordUids(preExisting.mapNotNull { it.metadata.id }.distinct())
            }
            stateFile.delete()
            errorFile.delete()

            val writer = HealthConnectSleepWriter(context)
            val stateStore = FileSyncStateStore(stateFile)
            val errorLog = FileErrorLog(errorFile)
            val engine = IncrementalSyncEngine(writer, stateStore, errorLog)

            val first = engine.sync(JsonSleepDataSource(parsed))
            sb.appendLine("first fetched=${first.fetched} written=${first.written} updated=${first.updated} skipped=${first.skippedDuplicates} errors=${first.errors.size}")

            val second = engine.sync(JsonSleepDataSource(parsed))
            sb.appendLine("second fetched=${second.fetched} written=${second.written} errors=${second.errors.size}")

            val replay = engine.sync(ForceReplayDataSource(sourceId, sessions))
            sb.appendLine("replay fetched=${replay.fetched} written=${replay.written} skipped=${replay.skippedDuplicates} errors=${replay.errors.size}")

            written = first.written
            skipped = replay.skippedDuplicates
            val allErrors = first.errors + second.errors + replay.errors
            errors = allErrors.size
            if (allErrors.isNotEmpty()) {
                errorMessage = allErrors.joinToString("; ") { "${it.code}: ${it.message}" }.take(350)
            }

            val readback = inspector.readByClientRecordIds(expectedIds, rangeStart, rangeEnd)
            sb.appendLine("readback=${readback.size}")
            val firstOk = first.success &&
                first.fetched == sessions.size &&
                first.written == sessions.size &&
                first.skippedDuplicates == 0 &&
                first.writeFailed == 0
            val secondOk = second.success &&
                second.fetched == 0 &&
                second.written == 0 &&
                second.writeFailed == 0
            val replayOk = replay.success &&
                replay.fetched == sessions.size &&
                replay.written == 0 &&
                replay.updated == 0 &&
                replay.skippedDuplicates == sessions.size &&
                replay.writeFailed == 0
            val readbackOk = readback.size == sessions.size &&
                readback.all { it.metadata.dataOrigin.packageName == context.packageName }
            if (!firstOk || !secondOk || !replayOk || !readbackOk) {
                val message = errorMessage ?: "TEST 同步验证失败（写入/增量/重复跳过/回读未全部通过）"
                sb.appendLine("firstOk=$firstOk secondOk=$secondOk replayOk=$replayOk readbackOk=$readbackOk")
                throw Failure(message)
            }

            val uids = readback.mapNotNull { it.metadata.id }.distinct()
            if (uids.isNotEmpty()) {
                inspector.deleteByRecordUids(uids)
            }
            val leftover = inspector.readByClientRecordIds(expectedIds, rangeStart, rangeEnd)
            if (leftover.isNotEmpty()) {
                throw Failure("清理 TEST 记录失败：仍有 ${leftover.size} 条")
            }
            success = true
            sb.appendLine("SUCCESS=true")
        } catch (t: Throwable) {
            success = false
            errorMessage = when (t) {
                is Failure -> t.message ?: "TEST 同步失败"
                else -> "${t.javaClass.simpleName}: ${t.message}"
            }
            sb.appendLine("SUCCESS=false")
            sb.appendLine("ERROR=${t.javaClass.name}: ${t.message}")
            Log.e(TAG, "UI sync failed", t)
        } finally {
            try {
                if (expectedIds.isNotEmpty() && minStart != null && maxEnd != null) {
                    val inspector = HealthConnectSleepInspector(context)
                    val left = inspector.readByClientRecordIds(expectedIds, minStart!!, maxEnd!!)
                    if (left.isNotEmpty()) {
                        inspector.deleteByRecordUids(left.mapNotNull { it.metadata.id }.distinct())
                        sb.appendLine("FINAL_CLEANUP_REMOVED=${left.size}")
                    }
                }
            } catch (t: Throwable) {
                sb.appendLine("FINAL_CLEANUP_ERROR=${t.javaClass.name}: ${t.message}")
            }
            try {
                stateFile.delete()
            } catch (_: Throwable) {
            }
            try {
                if (success && errorFile.exists()) errorFile.delete()
            } catch (_: Throwable) {
            }
        }

        val duration = SystemClock.elapsedRealtime() - started
        sb.appendLine("written=$written skipped=$skipped errors=$errors durationMs=$duration")
        val report = sb.toString()
        Log.i(TAG, report)
        try {
            File(context.filesDir, DEMO_REPORT_FILE).writeText(report)
        } catch (_: Throwable) {
        }
        return Result(success, written, skipped, errors, duration, errorMessage, report)
    }

    private fun readAsset(name: String): String =
        context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    companion object {
        private const val TAG = "MiSleepUI"
        private const val MOCK_ASSET = "mock_sleep_export.json"
        const val DEMO_STATE_FILE = "phase8_demo_state.json"
        const val DEMO_ERROR_FILE = "phase8_demo_errors.jsonl"
        const val DEMO_REPORT_FILE = "phase8_demo_report.txt"
    }
}
