package com.misleep.bridge.core

import com.misleep.bridge.core.adapter.AdapterInput
import com.misleep.bridge.core.adapter.AdapterProbeResult
import com.misleep.bridge.core.adapter.AdapterRegistry
import com.misleep.bridge.core.adapter.GenericJsonSleepAdapter
import com.misleep.bridge.core.adapter.XiaomiExportAdapter
import com.misleep.bridge.core.json.SleepJsonParser
import com.misleep.bridge.core.sync.FileErrorLog
import com.misleep.bridge.core.sync.FileSyncStateStore
import com.misleep.bridge.core.sync.SleepReadBatch
import com.misleep.bridge.core.sync.SyncError
import com.misleep.bridge.core.sync.SyncErrorCode
import com.misleep.bridge.core.sync.SyncState
import com.misleep.bridge.core.sync.SyncedRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Instant

class AdapterAndStoresTest {
    private class FutureXiaomiAdapter : XiaomiExportAdapter {
        override val adapterId: String = "xiaomi-export-future"

        override fun probe(input: AdapterInput): AdapterProbeResult =
            AdapterProbeResult(input.fileName?.endsWith(".mifit", ignoreCase = true) == true)

        override fun read(input: AdapterInput): SleepReadBatch =
            SleepReadBatch(emptyList(), nextCursor = null)
    }

    @Test
    fun `generic JSON adapter reads the mock sessions and the registry selects it`() {
        val json = TestFixtures.resource("mock_sleep_export.json")
        val adapter = GenericJsonSleepAdapter()
        val registry = AdapterRegistry(listOf(adapter))

        val selected = registry.select(AdapterInput(fileName = "mock_sleep_export.json", json = json))
        assertNotNull(selected)
        assertEquals("generic-sleep-json", selected!!.adapterId)
        val batch = selected.read(AdapterInput(json = json))
        assertEquals(2, batch.sessions.size)
        assertEquals("2025-03-02T02:00:00Z", batch.nextCursor)
    }

    @Test
    fun `future Xiaomi adapter can be registered without changing the engine`() {
        val registry = AdapterRegistry(listOf(GenericJsonSleepAdapter(), FutureXiaomiAdapter()))
        val selected = registry.select(AdapterInput(fileName = "some-future-export.mifit"))
        assertEquals("xiaomi-export-future", selected?.adapterId)
        assertTrue(
            registry.probeAll(AdapterInput(fileName = "some-future-export.mifit"))
                .getValue("xiaomi-export-future")
                .supported
        )
    }

    @Test
    fun `file state store round-trips cursor and records`() {
        val dir = Files.createTempDirectory("misleep-state-test")
        val file = dir.resolve("sync-state.json").toFile()
        val store = FileSyncStateStore(file)

        val state = SyncState(
            sourceId = "mock-test",
            cursor = "2025-03-02T02:00:00Z",
            records = mapOf(
                "key-1" to SyncedRecord(
                    key = "key-1",
                    fingerprint = "fingerprint-1",
                    clientRecordId = "msb-abc",
                    version = 2
                )
            )
        )
        store.save(state)
        val loaded = store.load("mock-test")
        assertEquals("2025-03-02T02:00:00Z", loaded.cursor)
        assertEquals("fingerprint-1", loaded.records["key-1"]?.fingerprint)
        assertEquals(2L, loaded.records["key-1"]?.version)
        assertEquals("msb-abc", loaded.records["key-1"]?.clientRecordId)
    }

    @Test
    fun `file error log writes one JSON object per line`() {
        val dir = Files.createTempDirectory("misleep-error-test")
        val file = dir.resolve("sync-errors.jsonl").toFile()
        val log = FileErrorLog(file)
        log.log(
            SyncError(
                code = SyncErrorCode.WRITE_ERROR,
                message = "simulated failure",
                sourceId = "mock-test",
                recordId = "mock-sleep-1",
                sessionStart = Instant.parse("2025-02-28T17:00:00Z"),
                retryable = true,
                occurredAt = Instant.parse("2025-03-02T03:00:00Z")
            )
        )
        val lines = file.readLines()
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("\"code\":\"WRITE_ERROR\""))
        assertTrue(lines.single().contains("\"retryable\":true"))
    }

    @Test
    fun `fingerprints are stable for identical content`() {
        val parsed = SleepJsonParser.parse(TestFixtures.resource("mock_sleep_export.json"))
        val first = parsed.sessions.first()
        val same = first.copy()
        assertEquals(
            com.misleep.bridge.core.util.Fingerprints.contentFingerprint(first),
            com.misleep.bridge.core.util.Fingerprints.contentFingerprint(same)
        )
        assertEquals(
            com.misleep.bridge.core.util.Fingerprints.clientRecordId(first),
            com.misleep.bridge.core.util.Fingerprints.clientRecordId(same)
        )
    }
}
