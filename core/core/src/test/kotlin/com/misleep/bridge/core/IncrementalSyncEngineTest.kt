package com.misleep.bridge.core

import com.misleep.bridge.core.json.JsonSleepDataSource
import com.misleep.bridge.core.json.SleepJsonParser
import com.misleep.bridge.core.model.SleepSession
import com.misleep.bridge.core.model.SleepStageType
import com.misleep.bridge.core.sync.ErrorLog
import com.misleep.bridge.core.sync.InMemoryErrorLog
import com.misleep.bridge.core.sync.InMemorySyncStateStore
import com.misleep.bridge.core.sync.IncrementalSyncEngine
import com.misleep.bridge.core.sync.SleepDataSource
import com.misleep.bridge.core.sync.SleepReadBatch
import com.misleep.bridge.core.sync.SleepWriteRequest
import com.misleep.bridge.core.sync.SleepWriter
import com.misleep.bridge.core.sync.SyncErrorCode
import com.misleep.bridge.core.sync.WriteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class IncrementalSyncEngineTest {
    private class RecordingWriter(var failFirst: Boolean = false) : SleepWriter {
        val requests = mutableListOf<SleepWriteRequest>()
        private var failedOnce = false

        override fun write(request: SleepWriteRequest): WriteResult {
            requests += request
            if (failFirst && !failedOnce) {
                failedOnce = true
                return WriteResult.failure("simulated write failure")
            }
            return WriteResult.ok("writer-${requests.size}")
        }
    }

    private class OneShotSource(
        override val sourceId: String,
        private val sessions: List<SleepSession>
    ) : SleepDataSource {
        override fun readSince(cursor: String?): SleepReadBatch =
            SleepReadBatch(sessions, nextCursor = null)
    }

    private fun sampleResult() =
        SleepJsonParser.parse(TestFixtures.resource("mock_sleep_export.json"))

    private fun engine(
        writer: SleepWriter,
        stateStore: InMemorySyncStateStore,
        errorLog: InMemoryErrorLog
    ) = IncrementalSyncEngine(
        writer = writer,
        stateStore = stateStore,
        errorLog = errorLog,
        clock = { Instant.parse("2025-03-02T03:00:00Z") }
    )

    @Test
    fun `initial sync writes both mock sessions and stores a cursor`() {
        val parsed = sampleResult()
        val writer = RecordingWriter()
        val stateStore = InMemorySyncStateStore()
        val errorLog = InMemoryErrorLog()

        val report = engine(writer, stateStore, errorLog).sync(JsonSleepDataSource(parsed))

        assertTrue(report.success, report.errors.toString())
        assertEquals(2, report.fetched)
        assertEquals(2, report.written)
        assertEquals(0, report.skippedDuplicates)
        assertEquals(2, report.batches)
        assertEquals("2025-03-02T02:00:00Z", report.finalCursor)
        assertEquals(2, writer.requests.size)
        assertEquals(1L, writer.requests.first().clientRecordVersion)
        assertTrue(writer.requests.first().clientRecordId.startsWith("msb-"))
        assertEquals(2, stateStore.load("mock-test").records.size)
        assertTrue(errorLog.errors().isEmpty())
    }

    @Test
    fun `second sync with the same source cursor does not rewrite records`() {
        val parsed = sampleResult()
        val writer = RecordingWriter()
        val stateStore = InMemorySyncStateStore()
        val errorLog = InMemoryErrorLog()
        val engine = engine(writer, stateStore, errorLog)

        engine.sync(JsonSleepDataSource(parsed))
        val report = engine.sync(JsonSleepDataSource(parsed))

        assertTrue(report.success, report.errors.toString())
        assertEquals(0, report.fetched)
        assertEquals(0, report.written)
        assertEquals(0, report.skippedDuplicates)
        assertEquals(2, writer.requests.size)
    }

    @Test
    fun `a later export only processes the new session`() {
        val writer = RecordingWriter()
        val stateStore = InMemorySyncStateStore()
        val errorLog = InMemoryErrorLog()
        val engine = engine(writer, stateStore, errorLog)
        engine.sync(JsonSleepDataSource(sampleResult()))

        val laterJson = """
            {
              "format": "misleep-sleep-json",
              "version": 1,
              "source": "mock-test",
              "exportedAt": "2025-03-03T10:00:00+08:00",
              "sessions": [
                {
                  "id": "mock-sleep-3",
                  "start": "2025-03-03T01:00:00+08:00",
                  "end": "2025-03-03T02:00:00+08:00",
                  "timezone": "Asia/Shanghai",
                  "updatedAt": "2025-03-03T10:00:00+08:00",
                  "title": "TEST - third synthetic sleep session",
                  "notes": "SYNTHETIC TEST DATA - NOT REAL SLEEP",
                  "stages": [
                    {"start": "2025-03-03T01:00:00+08:00", "end": "2025-03-03T02:00:00+08:00", "type": "LIGHT"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val later = SleepJsonParser.parse(laterJson)
        val report = engine.sync(JsonSleepDataSource(later))

        assertTrue(report.success, report.errors.toString())
        assertEquals(1, report.fetched)
        assertEquals(1, report.written)
        assertEquals("2025-03-03T02:00:00Z", report.finalCursor)
        assertEquals(3, writer.requests.size)
    }

    @Test
    fun `duplicate content with a different source ID is skipped`() {
        val first = sampleResult().sessions.first()
        val duplicateWithDifferentId = first.copy(sourceRecordId = "mock-sleep-1-copy")
        val writer = RecordingWriter()
        val stateStore = InMemorySyncStateStore()
        val errorLog = InMemoryErrorLog()

        val report = engine(writer, stateStore, errorLog).sync(
            OneShotSource("mock-test", listOf(first, duplicateWithDifferentId))
        )

        assertTrue(report.success, report.errors.toString())
        assertEquals(2, report.fetched)
        assertEquals(1, report.written)
        assertEquals(1, report.skippedDuplicates)
        assertEquals(1, writer.requests.size)
    }

    @Test
    fun `changed content with the same source ID updates with version two and a stable clientRecordId`() {
        val writer = RecordingWriter()
        val stateStore = InMemorySyncStateStore()
        val errorLog = InMemoryErrorLog()
        val engine = engine(writer, stateStore, errorLog)
        val parsed = sampleResult()
        engine.sync(JsonSleepDataSource(parsed))

        val original = parsed.sessions.first()
        val originalRequest = writer.requests.first { it.session.sourceRecordId == original.sourceRecordId }
        val updated = original.copy(
            stages = original.stages.map { stage ->
                if (stage.type == SleepStageType.REM) stage.copy(type = SleepStageType.AWAKE) else stage
            }
        )

        val report = engine.sync(OneShotSource("mock-test", listOf(updated)))

        assertTrue(report.success, report.errors.toString())
        assertEquals(0, report.written)
        assertEquals(1, report.updated)
        val request = writer.requests.last()
        assertEquals(2L, request.clientRecordVersion)
        assertEquals(originalRequest.clientRecordId, request.clientRecordId)
        assertFalse(originalRequest.fingerprint == request.fingerprint)

        val repeat = engine.sync(OneShotSource("mock-test", listOf(updated)))
        assertEquals(0, repeat.updated)
        assertEquals(1, repeat.skippedDuplicates)
    }

    @Test
    fun `write failure is logged and retried without duplicating the successful record`() {
        val writer = RecordingWriter(failFirst = true)
        val stateStore = InMemorySyncStateStore()
        val errorLog = InMemoryErrorLog()
        val engine = engine(writer, stateStore, errorLog)
        val sessions = sampleResult().sessions

        val first = engine.sync(OneShotSource("mock-test", sessions))
        assertEquals(2, first.fetched)
        assertEquals(1, first.written)
        assertEquals(1, first.writeFailed)
        assertFalse(first.success)
        assertTrue(first.errors.any { it.code == SyncErrorCode.WRITE_ERROR && it.retryable })
        assertEquals(1, stateStore.load("mock-test").records.size)
        assertEquals(1, errorLog.errors().size)

        val retry = engine.sync(OneShotSource("mock-test", sessions))
        assertTrue(retry.success, retry.errors.toString())
        assertEquals(1, retry.written)
        assertEquals(1, retry.skippedDuplicates)
        assertEquals(0, retry.writeFailed)
        assertEquals(2, stateStore.load("mock-test").records.size)
        assertEquals(3, writer.requests.size)
    }
}
