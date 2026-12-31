package com.misleep.bridge.integration

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import com.misleep.bridge.core.json.JsonSleepDataSource
import com.misleep.bridge.core.json.ParseResult
import com.misleep.bridge.core.json.SleepJsonParser
import com.misleep.bridge.core.sync.FileErrorLog
import com.misleep.bridge.core.sync.FileSyncStateStore
import com.misleep.bridge.core.sync.IncrementalSyncEngine
import com.misleep.bridge.core.sync.SyncReport
import com.misleep.bridge.core.sync.SyncState
import com.misleep.bridge.core.util.Fingerprints
import com.misleep.bridge.health.HealthConnectSleepInspector
import com.misleep.bridge.health.HealthConnectSleepMapper
import com.misleep.bridge.health.HealthConnectSleepWriter
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.OffsetDateTime

/**
 * End-to-end Android integration test for the Phase 6 core and the existing
 * Health Connect write path. All data in this test is explicitly marked TEST.
 */
class IntegrationTestRunner(private val context: Context) {

    companion object {
        const val TAG = "MiSleepPhase7"
        private const val MOCK_ASSET = "mock_sleep_export.json"
        private const val ERROR_ASSET = "mock_sleep_errors.json"
        private const val STATE_FILE = "phase7_sync_state.json"
        private const val ERROR_STATE_FILE = "phase7_error_state.json"
        private const val ERROR_LOG_FILE = "phase7_errors.jsonl"
        private const val REPORT_FILE = "phase7_integration_report.txt"
    }

    fun runFullTest(): String {
        val sb = StringBuilder()
        sb.appendLine("=== MiSleep Bridge Phase 7 - ANDROID INTEGRATION TEST ===")
        sb.appendLine("checkedAt=${OffsetDateTime.now()}")
        try {
            runFullTestInto(sb)
        } catch (t: Throwable) {
            sb.appendLine("P7_FATAL=${t.javaClass.name}: ${t.message}")
            sb.appendLine(t.stackTraceToString())
        }
        return publish(sb.toString())
    }

    fun buildStateSummary(): String {
        val sb = StringBuilder()
        sb.appendLine("=== Phase 7 sync state / error log ===")
        val stateFile = File(context.filesDir, STATE_FILE)
        if (stateFile.exists()) {
            sb.appendLine("STATE_FILE=${stateFile.absolutePath}")
            sb.appendLine("STATE_CONTENT=${stateFile.readText()}")
        } else {
            sb.appendLine("STATE_FILE=absent (full integration test resets it after cleanup)")
        }

        val errorFile = File(context.filesDir, ERROR_LOG_FILE)
        if (errorFile.exists()) {
            val lines = errorFile.readLines().filter { it.isNotBlank() }
            sb.appendLine("ERROR_LOG_FILE=${errorFile.absolutePath}")
            sb.appendLine("ERROR_LOG_LINES=${lines.size}")
            lines.takeLast(10).forEach { sb.appendLine("ERROR_LOG=$it") }
        } else {
            sb.appendLine("ERROR_LOG_FILE=absent")
        }

        val reportFile = File(context.filesDir, REPORT_FILE)
        sb.appendLine("LAST_REPORT_FILE=${reportFile.absolutePath}")
        for (line in sb.toString().lines()) {
            Log.i(TAG, "STATE: $line")
        }
        return sb.toString()
    }

    private fun runFullTestInto(sb: StringBuilder) {
        val sdkStatus = HealthConnectClient.getSdkStatus(context)
        sb.appendLine("P7_SDK_STATUS=${sdkName(sdkStatus)} ($sdkStatus)")
        sb.appendLine("P7_APP_PACKAGE=${context.packageName}")
        sb.appendLine("P7_APP_LABEL=${context.applicationInfo.loadLabel(context.packageManager)}")
        if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
            sb.appendLine("P7_PERMISSIONS_OK=false")
            sb.appendLine("P7_ALL_OK=false")
            return
        }

        val client = HealthConnectClient.getOrCreate(context)
        val granted = runBlocking { client.permissionController.getGrantedPermissions() }
        val required = HealthConnectSleepWriter.REQUIRED_PERMISSIONS
        sb.appendLine("P7_GRANTED_PERMISSIONS=${granted.sorted()}")
        sb.appendLine("P7_WRITE_SLEEP_GRANTED=${granted.contains("android.permission.health.WRITE_SLEEP")}")
        sb.appendLine("P7_READ_SLEEP_GRANTED=${granted.contains("android.permission.health.READ_SLEEP")}")
        if (!granted.containsAll(required)) {
            sb.appendLine("P7_PERMISSIONS_OK=false")
            sb.appendLine("P7_MISSING_PERMISSIONS=${(required - granted).sorted()}")
            sb.appendLine("P7_ALL_OK=false")
            return
        }
        sb.appendLine("P7_PERMISSIONS_OK=true")

        val parsed = SleepJsonParser.parse(readAsset(MOCK_ASSET))
        sb.appendLine("P7_MOCK_FORMAT=${SleepJsonParser.FORMAT_NAME}")
        sb.appendLine("P7_MOCK_PARSE_SESSIONS=${parsed.sessions.size}")
        sb.appendLine("P7_MOCK_PARSE_ERRORS=${parsed.errors.size}")
        parsed.errors.forEach { sb.appendLine("P7_MOCK_PARSE_ERROR=${it.code}: ${it.message}") }
        if (parsed.sessions.isEmpty() || parsed.errors.isNotEmpty()) {
            sb.appendLine("P7_MOCK_FIXTURE_OK=false")
            sb.appendLine("P7_ALL_OK=false")
            return
        }
        sb.appendLine("P7_MOCK_FIXTURE_OK=true")

        val sessions = parsed.sessions
        val sourceId = parsed.source ?: "mock-test"
        val expectedIds = sessions.map { Fingerprints.clientRecordId(it) }.toSet()
        val minStart = sessions.minOf { it.start }.minusSeconds(60)
        val maxEnd = sessions.maxOf { it.end }.plusSeconds(60)
        sb.appendLine("P7_SOURCE_ID=$sourceId")
        sb.appendLine("P7_EXPECTED_CLIENT_RECORD_IDS=${expectedIds.sorted()}")

        val stateFile = File(context.filesDir, STATE_FILE)
        val errorLogFile = File(context.filesDir, ERROR_LOG_FILE)
        val errorStateFile = File(context.filesDir, ERROR_STATE_FILE)
        listOf(stateFile, errorLogFile, errorStateFile).forEach { it.delete() }

        val inspector = HealthConnectSleepInspector(context)
        val existingBefore = inspector.readByClientRecordIds(expectedIds, minStart, maxEnd)
        sb.appendLine("P7_PRE_TEST_RECORDS=${existingBefore.size}")
        if (existingBefore.isNotEmpty()) {
            inspector.deleteByRecordUids(existingBefore.mapNotNull { it.metadata.id }.distinct())
        }
        val existingAfterCleanup = inspector.readByClientRecordIds(expectedIds, minStart, maxEnd)
        sb.appendLine("P7_PRE_TEST_RECORDS_AFTER_CLEANUP=${existingAfterCleanup.size}")

        val writer = HealthConnectSleepWriter(context)
        val stateStore = FileSyncStateStore(stateFile)
        val errorLog = FileErrorLog(errorLogFile)
        val engine = IncrementalSyncEngine(writer, stateStore, errorLog)

        val first = engine.sync(JsonSleepDataSource(parsed))
        appendSyncReport(sb, "FIRST_SYNC", first)
        val stateAfterFirst = stateStore.load(sourceId)
        appendState(sb, "AFTER_FIRST", stateAfterFirst)

        val second = engine.sync(JsonSleepDataSource(parsed))
        appendSyncReport(sb, "SECOND_INCREMENTAL_SYNC", second)
        val stateAfterSecond = stateStore.load(sourceId)
        appendState(sb, "AFTER_SECOND", stateAfterSecond)

        val replay = engine.sync(ForceReplayDataSource(sourceId, sessions))
        appendSyncReport(sb, "FORCE_REPLAY_DUPLICATE_CHECK", replay)
        val stateAfterReplay = stateStore.load(sourceId)
        appendState(sb, "AFTER_REPLAY", stateAfterReplay)

        val readRecords = inspector.readByClientRecordIds(expectedIds, minStart, maxEnd)
        sb.appendLine("P7_READBACK_COUNT=${readRecords.size}")
        for (record in readRecords) {
            sb.appendLine(
                "P7_READBACK_RECORD clientRecordId=${record.metadata.clientRecordId} " +
                    "uid=${record.metadata.id} origin=${record.metadata.dataOrigin.packageName} " +
                    "stages=${record.stages.size}"
            )
        }
        val readbackOk = verifyReadback(parsed, readRecords)
        sb.appendLine("P7_READBACK_OK=$readbackOk")

        val uids = readRecords.mapNotNull { it.metadata.id }.distinct()
        var deleteError: String? = null
        try {
            inspector.deleteByRecordUids(uids)
        } catch (t: Throwable) {
            deleteError = "${t.javaClass.name}: ${t.message}"
        }
        val afterDelete = inspector.readByClientRecordIds(expectedIds, minStart, maxEnd)
        sb.appendLine("P7_DELETE_UID_COUNT=${uids.size}")
        sb.appendLine("P7_AFTER_DELETE_COUNT=${afterDelete.size}")
        if (deleteError != null) sb.appendLine("P7_DELETE_ERROR=$deleteError")
        val deleteOk = uids.isNotEmpty() && afterDelete.isEmpty() && deleteError == null
        sb.appendLine("P7_DELETE_OK=$deleteOk")

        stateFile.delete()
        sb.appendLine("P7_SYNC_STATE_RESET_AFTER_TEST=true")

        val errorParsed = SleepJsonParser.parse(readAsset(ERROR_ASSET))
        sb.appendLine("P7_ERROR_FIXTURE_SESSIONS=${errorParsed.sessions.size}")
        sb.appendLine("P7_ERROR_FIXTURE_PARSE_ERRORS=${errorParsed.errors.size}")
        errorParsed.errors.forEach { sb.appendLine("P7_ERROR_FIXTURE_ERROR=${it.code}: ${it.message}") }
        val errorEngine = IncrementalSyncEngine(
            writer = writer,
            stateStore = FileSyncStateStore(errorStateFile),
            errorLog = errorLog
        )
        val errorReport = errorEngine.sync(JsonSleepDataSource(errorParsed))
        appendSyncReport(sb, "ERROR_PATH", errorReport)
        val errorLines = if (errorLogFile.exists()) {
            errorLogFile.readLines().filter { it.isNotBlank() }
        } else {
            emptyList()
        }
        sb.appendLine("P7_ERROR_LOG_LINES=${errorLines.size}")
        errorLines.take(5).forEach { sb.appendLine("P7_ERROR_LOG_ENTRY=$it") }
        val errorPathOk = errorParsed.sessions.isEmpty() &&
            errorParsed.errors.isNotEmpty() &&
            errorReport.parseErrors == errorParsed.errors.size &&
            errorReport.written == 0 &&
            errorReport.errors.isNotEmpty() &&
            errorLines.size >= errorParsed.errors.size
        sb.appendLine("P7_ERROR_PATH_OK=$errorPathOk")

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
        val stateOk = stateAfterFirst.records.size == sessions.size &&
            stateAfterSecond.records.size == sessions.size &&
            stateAfterReplay.records.size == sessions.size
        val allOk = firstOk && secondOk && replayOk && stateOk &&
            readbackOk && deleteOk && errorPathOk

        sb.appendLine("P7_FIRST_SYNC_OK=$firstOk")
        sb.appendLine("P7_SECOND_INCREMENTAL_SYNC_OK=$secondOk")
        sb.appendLine("P7_DUPLICATE_REPLAY_OK=$replayOk")
        sb.appendLine("P7_SYNC_STATE_OK=$stateOk")
        sb.appendLine("P7_READBACK_OK=$readbackOk")
        sb.appendLine("P7_DELETE_OK=$deleteOk")
        sb.appendLine("P7_ERROR_PATH_OK=$errorPathOk")
        sb.appendLine("P7_ALL_OK=$allOk")
    }

    private fun appendSyncReport(sb: StringBuilder, label: String, report: SyncReport) {
        sb.appendLine("P7_${label}_SUCCESS=${report.success}")
        sb.appendLine("P7_${label}_BATCHES=${report.batches}")
        sb.appendLine("P7_${label}_FETCHED=${report.fetched}")
        sb.appendLine("P7_${label}_WRITTEN=${report.written}")
        sb.appendLine("P7_${label}_UPDATED=${report.updated}")
        sb.appendLine("P7_${label}_SKIPPED_DUPLICATES=${report.skippedDuplicates}")
        sb.appendLine("P7_${label}_VALIDATION_FAILED=${report.validationFailed}")
        sb.appendLine("P7_${label}_WRITE_FAILED=${report.writeFailed}")
        sb.appendLine("P7_${label}_PARSE_ERRORS=${report.parseErrors}")
        sb.appendLine("P7_${label}_FINAL_CURSOR=${report.finalCursor}")
        for (error in report.errors) {
            sb.appendLine(
                "P7_${label}_ERROR=${error.code}: ${error.message}" +
                    (error.recordId?.let { " recordId=$it" } ?: "")
            )
        }
    }

    private fun appendState(sb: StringBuilder, label: String, state: SyncState) {
        sb.appendLine("P7_STATE_${label}_RECORDS=${state.records.size}")
        sb.appendLine("P7_STATE_${label}_CURSOR=${state.cursor}")
        sb.appendLine("P7_STATE_${label}_CLIENT_IDS=${state.records.values.map { it.clientRecordId }.sorted()}")
        sb.appendLine("P7_STATE_${label}_VERSIONS=${state.records.values.map { it.version }.sorted()}")
    }

    private fun verifyReadback(parsed: ParseResult, records: List<androidx.health.connect.client.records.SleepSessionRecord>): Boolean {
        val expected = parsed.sessions.associateBy { Fingerprints.clientRecordId(it) }
        if (records.size != expected.size) return false
        val seen = mutableSetOf<String>()
        for (record in records) {
            val id = record.metadata.clientRecordId ?: return false
            if (!seen.add(id)) return false
            val session = expected[id] ?: return false

            if (record.startTime != session.start || record.endTime != session.end) return false
            if (record.startZoneOffset != session.startZoneOffset || record.endZoneOffset != session.endZoneOffset) return false
            if (record.title != session.title || record.notes != session.notes) return false
            if (record.metadata.dataOrigin.packageName != context.packageName) return false

            val expectedStages = session.stages.sortedWith(
                compareBy<com.misleep.bridge.core.model.SleepStage> { it.start }.thenBy { it.end }
            )
            val actualStages = record.stages.sortedBy { it.startTime }
            if (actualStages.size != expectedStages.size) return false
            for (index in expectedStages.indices) {
                val actual = actualStages[index]
                val expectedStage = expectedStages[index]
                if (actual.startTime != expectedStage.start) return false
                if (actual.endTime != expectedStage.end) return false
                if (actual.stage != HealthConnectSleepMapper.toHealthConnectStage(expectedStage.type)) return false
            }
        }
        return seen == expected.keys
    }

    private fun readAsset(name: String): String =
        context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun publish(text: String): String {
        try {
            val file = File(context.filesDir, REPORT_FILE)
            file.writeText(text)
            Log.i(TAG, "REPORT_FILE=${file.absolutePath}")
        } catch (t: Throwable) {
            Log.e(TAG, "failed to save report file", t)
        }
        for (line in text.lines()) {
            Log.i(TAG, "REPORT: $line")
        }
        return text
    }

    private fun sdkName(status: Int): String =
        when (status) {
            HealthConnectClient.SDK_AVAILABLE -> "SDK_AVAILABLE"
            HealthConnectClient.SDK_UNAVAILABLE -> "SDK_UNAVAILABLE"
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                "SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED"
            else -> "UNKNOWN"
        }
}
