package com.misleep.bridge.integration

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import com.google.gson.Gson
import com.misleep.bridge.health.AllHealthJsonParser
import com.misleep.bridge.health.AllHealthParseResult
import com.misleep.bridge.health.AllHealthPermissions
import com.misleep.bridge.health.AllHealthType
import com.misleep.bridge.health.HealthConnectAllHealthInspector
import com.misleep.bridge.health.HealthConnectAllHealthWriter
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime

/**
 * UI-triggered TEST sync for the all-health model.
 *
 * It writes one synthetic record for each supported type, performs a second
 * pass that must skip every unchanged record, reads the records back with
 * their Health Connect data origin, then removes every TEST record it created.
 */
class AllHealthSyncRunner(private val context: Context) {

    data class Result(
        val success: Boolean,
        val written: Int,
        val skipped: Int,
        val errors: Int,
        val durationMs: Long,
        val errorMessage: String?,
        val report: String
    )

    private data class StateEntry(val hash: String, val version: Long)
    private class Failure(message: String) : Exception(message)

    private val gson = Gson()

    fun run(): Result {
        val started = SystemClock.elapsedRealtime()
        val stateFile = File(context.filesDir, STATE_FILE)
        val errorFile = File(context.filesDir, ERROR_FILE)
        var written = 0
        var skipped = 0
        var errors = 0
        var errorMessage: String? = null
        var success = false
        val sb = StringBuilder()
        sb.appendLine("=== MiSleep Bridge 0.9.0 all-health UI sync (TEST) ===")
        sb.appendLine("checkedAt=${OffsetDateTime.now()}")

        try {
            val sdkStatus = HealthConnectClient.getSdkStatus(context)
            if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
                throw Failure("Health Connect SDK 不可用 (status=$sdkStatus)")
            }
            val client = HealthConnectClient.getOrCreate(context)
            val granted = runBlocking { client.permissionController.getGrantedPermissions() }
            val missing = AllHealthPermissions.required - granted
            if (missing.isNotEmpty()) {
                throw Failure("缺少全部健康数据权限：${missing.sorted().take(8)}${if (missing.size > 8) " 等 ${missing.size} 项" else ""}")
            }

            val parsed: AllHealthParseResult = AllHealthJsonParser.parse(readAsset(MOCK_ASSET))
            sb.appendLine("format=${parsed.format} version=${parsed.version} source=${parsed.source}")
            sb.appendLine("records=${parsed.records.size} parseErrors=${parsed.errors.size}")
            if (parsed.records.isEmpty() || parsed.errors.isNotEmpty()) {
                parsed.errors.forEach { error ->
                    appendError(errorFile, "PARSE_ERROR", error.recordId, "${error.code}: ${error.message}")
                }
                errors = parsed.errors.size
                errorMessage = parsed.errors.joinToString("; ") { "${it.code}: ${it.message}" }.take(350)
                throw Failure("TEST 全部健康数据解析失败：${errorMessage}")
            }

            val inspector = HealthConnectAllHealthInspector(context)
            val preExisting = inspector.deleteAllHealthTestRecords()
            sb.appendLine("preExistingTestRecordsDeleted=$preExisting")
            stateFile.delete()
            errorFile.delete()

            val state = linkedMapOf<String, StateEntry>()
            val writer = HealthConnectAllHealthWriter(context)
            for (record in parsed.records) {
                val hash = hash(record)
                val previous = state[record.clientRecordId]
                if (previous != null && previous.hash == hash) {
                    skipped++
                    continue
                }
                val version = (previous?.version ?: 0L) + 1L
                try {
                    writer.write(record, version)
                    written++
                    state[record.clientRecordId] = StateEntry(hash, version)
                } catch (t: Throwable) {
                    errors++
                    val message = "${t.javaClass.name}: ${t.message}"
                    errorMessage = errorMessage ?: message
                    appendError(errorFile, "WRITE_ERROR", record.id, message)
                }
            }
            saveState(stateFile, parsed.source ?: "unknown", state)
            sb.appendLine("firstPassWritten=$written firstPassErrors=$errors")

            // Second pass uses the same state map: unchanged records must all be skipped.
            var secondSkipped = 0
            var secondWritten = 0
            for (record in parsed.records) {
                val hash = hash(record)
                val entry = state[record.clientRecordId]
                if (entry != null && entry.hash == hash) {
                    secondSkipped++
                } else {
                    secondWritten++
                    errors++
                }
            }
            skipped = secondSkipped
            sb.appendLine("secondPassSkipped=$secondSkipped secondPassWouldWrite=$secondWritten")

            val expected: Map<AllHealthType, Set<String>> = parsed.records
                .groupBy { it.type }
                .mapValues { (_, values) -> values.map { it.clientRecordId }.toSet() }
            val minStart = parsed.records.minOf { it.start ?: it.time ?: Instant.EPOCH }.minusSeconds(60)
            val maxEnd = parsed.records.maxOf { it.end ?: it.time ?: Instant.EPOCH }.plusSeconds(60)
            val readback = inspector.readByClientRecordIds(expected, minStart, maxEnd)
            val readCount = readback.values.sumOf { it.size }
            val readbackOk = readCount == parsed.records.size &&
                readback.values.flatten().all { it.metadata.dataOrigin.packageName == context.packageName }
            sb.appendLine("readback=$readCount expected=${parsed.records.size} readbackOk=$readbackOk")
            readback.forEach { (type, records) ->
                sb.appendLine("readback.${type.jsonName}=${records.size}")
            }
            if (!readbackOk) {
                errors++
                errorMessage = errorMessage ?: "回读数量或数据来源校验失败"
                appendError(errorFile, "READBACK_ERROR", null, "readback=$readCount expected=${parsed.records.size}")
            }

            val deleted = inspector.deleteAllHealthTestRecords()
            val leftover = inspector.readByClientRecordIds(expected, minStart, maxEnd).values.sumOf { it.size }
            sb.appendLine("cleanupDeleted=$deleted leftover=$leftover")
            if (leftover != 0) {
                errors++
                errorMessage = errorMessage ?: "清理后仍有 $leftover 条 TEST 记录"
                appendError(errorFile, "CLEANUP_ERROR", null, "leftover=$leftover")
            }

            val firstOk = written == parsed.records.size && errors == 0
            val secondOk = secondSkipped == parsed.records.size && secondWritten == 0
            success = firstOk && secondOk && readbackOk && leftover == 0
            sb.appendLine("firstOk=$firstOk secondOk=$secondOk")
            sb.appendLine("SUCCESS=$success")
        } catch (t: Throwable) {
            success = false
            errorMessage = when (t) {
                is Failure -> t.message ?: "全部健康数据 TEST 同步失败"
                else -> "${t.javaClass.simpleName}: ${t.message}"
            }
            if (errors == 0) errors = 1
            sb.appendLine("SUCCESS=false")
            sb.appendLine("ERROR=${t.javaClass.name}: ${t.message}")
            Log.e(TAG, "all-health UI sync failed", t)
        } finally {
            try {
                HealthConnectAllHealthInspector(context).deleteAllHealthTestRecords()
            } catch (t: Throwable) {
                sb.appendLine("FINAL_CLEANUP_ERROR=${t.javaClass.name}: ${t.message}")
            }
            stateFile.delete()
            if (success) errorFile.delete()
        }

        val duration = SystemClock.elapsedRealtime() - started
        sb.appendLine("written=$written skipped=$skipped errors=$errors durationMs=$duration")
        val report = sb.toString()
        Log.i(TAG, report)
        try {
            File(context.filesDir, REPORT_FILE).writeText(report)
        } catch (_: Throwable) {
        }
        return Result(success, written, skipped, errors, duration, errorMessage, report)
    }

    private fun hash(record: com.misleep.bridge.health.AllHealthRecord): String {
        val text = "${record.type.jsonName}|${record.clientRecordId}|${record.notes}|${record.payload}"
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun appendError(file: File, code: String, recordId: String?, message: String) {
        val line = gson.toJson(
            mapOf(
                "time" to OffsetDateTime.now().toString(),
                "code" to code,
                "recordId" to recordId,
                "message" to message
            )
        )
        file.appendText(line + "\n")
    }

    private fun saveState(file: File, source: String, state: Map<String, StateEntry>) {
        file.writeText(gson.toJson(mapOf("source" to source, "records" to state)))
    }

    private fun readAsset(name: String): String =
        context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    companion object {
        private const val TAG = "MiSleepAllHealth"
        private const val MOCK_ASSET = "mock_all_health.json"
        const val STATE_FILE = "phase9_all_health_state.json"
        const val ERROR_FILE = "phase9_all_health_errors.jsonl"
        const val REPORT_FILE = "phase9_all_health_report.txt"
    }
}
