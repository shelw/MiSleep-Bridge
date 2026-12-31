package com.misleep.bridge.core

import com.misleep.bridge.core.json.SleepJsonParser
import com.misleep.bridge.core.model.SleepStageType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

class SleepJsonParserTest {
    @Test
    fun `parses the mock export with all four stage types`() {
        val result = SleepJsonParser.parse(TestFixtures.resource("mock_sleep_export.json"))

        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertEquals("mock-test", result.source)
        assertEquals(Instant.parse("2025-03-02T02:00:00Z"), result.exportedAt)
        assertEquals(2, result.sessions.size)

        val session = result.sessions.first()
        assertEquals("mock-sleep-1", session.sourceRecordId)
        assertEquals(Instant.parse("2025-02-28T17:00:00Z"), session.start)
        assertEquals(Instant.parse("2025-02-28T18:30:00Z"), session.end)
        assertEquals(ZoneOffset.ofHours(8), session.startZoneOffset)
        assertEquals(ZoneOffset.ofHours(8), session.endZoneOffset)
        assertEquals(
            listOf(
                SleepStageType.AWAKE,
                SleepStageType.LIGHT,
                SleepStageType.DEEP,
                SleepStageType.REM,
                SleepStageType.AWAKE
            ),
            session.stages.map { it.type }
        )
        assertEquals("TEST - MiSleep Bridge synthetic sleep session", session.title)
        assertTrue(session.notes!!.contains("SYNTHETIC TEST DATA"))
        assertEquals(Instant.parse("2025-03-02T02:00:00Z"), session.updatedAt)
    }

    @Test
    fun `timezone id resolves offsets and supports a DST boundary`() {
        val json = """
            {
              "format": "misleep-sleep-json",
              "version": 1,
              "source": "mock-dst",
              "exportedAt": "2025-03-10T00:00:00Z",
              "sessions": [
                {
                  "id": "dst-1",
                  "start": "2025-03-09T09:30:00Z",
                  "end": "2025-03-09T11:30:00Z",
                  "timezone": "America/Los_Angeles",
                  "title": "TEST - DST boundary fixture",
                  "notes": "SYNTHETIC TEST DATA - NOT REAL SLEEP"
                }
              ]
            }
        """.trimIndent()

        val result = SleepJsonParser.parse(json)

        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val session = result.sessions.single()
        assertEquals(ZoneOffset.ofHours(-8), session.startZoneOffset)
        assertEquals(ZoneOffset.ofHours(-7), session.endZoneOffset)
        assertTrue(session.stages.isEmpty())
    }

    @Test
    fun `rejects timestamps without an explicit offset`() {
        val result = SleepJsonParser.parse(
            """
            {
              "format": "misleep-sleep-json",
              "version": 1,
              "source": "mock-invalid",
              "exportedAt": "2025-03-02T10:00:00+08:00",
              "sessions": [
                {
                  "id": "naive-time",
                  "start": "2025-03-01T01:00:00",
                  "end": "2025-03-01T02:00:00+08:00",
                  "stages": []
                }
              ]
            }
            """.trimIndent()
        )

        assertTrue(result.sessions.isEmpty())
        assertEquals("INVALID_TIMESTAMP", result.errors.single().code)
        assertEquals("naive-time", result.errors.single().recordId)
    }

    @Test
    fun `rejects an unsupported stage type instead of guessing`() {
        val result = SleepJsonParser.parse(
            """
            {
              "format": "misleep-sleep-json",
              "version": 1,
              "source": "mock-invalid",
              "exportedAt": "2025-03-02T10:00:00+08:00",
              "sessions": [
                {
                  "id": "unsupported-stage",
                  "start": "2025-03-01T01:00:00+08:00",
                  "end": "2025-03-01T02:00:00+08:00",
                  "stages": [
                    {
                      "start": "2025-03-01T01:00:00+08:00",
                      "end": "2025-03-01T02:00:00+08:00",
                      "type": "UNKNOWN"
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertTrue(result.sessions.isEmpty())
        assertEquals("UNSUPPORTED_STAGE_TYPE", result.errors.single().code)
    }

    @Test
    fun `invalid timezone is a parse error`() {
        val result = SleepJsonParser.parse(
            """
            {
              "format": "misleep-sleep-json",
              "version": 1,
              "source": "mock-invalid",
              "exportedAt": "2025-03-02T10:00:00+08:00",
              "sessions": [
                {
                  "id": "bad-zone",
                  "start": "2025-03-01T01:00:00+08:00",
                  "end": "2025-03-01T02:00:00+08:00",
                  "timezone": "Mars/Olympus",
                  "stages": []
                }
              ]
            }
            """.trimIndent()
        )

        assertTrue(result.sessions.isEmpty())
        assertEquals("INVALID_TIMEZONE", result.errors.single().code)
    }

    @Test
    fun `rejects an unsupported format version`() {
        val result = SleepJsonParser.parse(
            """
            {
              "format": "misleep-sleep-json",
              "version": 2,
              "source": "mock-invalid",
              "exportedAt": "2025-03-02T10:00:00+08:00",
              "sessions": []
            }
            """.trimIndent()
        )

        assertTrue(result.sessions.isEmpty())
        assertEquals("UNSUPPORTED_VERSION", result.errors.single().code)
    }

    @Test
    fun `keeps valid sessions and reports validation errors for invalid ones`() {
        val result = SleepJsonParser.parse(
            """
            {
              "format": "misleep-sleep-json",
              "version": 1,
              "source": "mock-validation",
              "exportedAt": "2025-03-02T10:00:00+08:00",
              "sessions": [
                {
                  "id": "valid",
                  "start": "2025-03-01T01:00:00+08:00",
                  "end": "2025-03-01T02:00:00+08:00",
                  "stages": [
                    {"start": "2025-03-01T01:00:00+08:00", "end": "2025-03-01T01:30:00+08:00", "type": "AWAKE"},
                    {"start": "2025-03-01T01:30:00+08:00", "end": "2025-03-01T02:00:00+08:00", "type": "LIGHT"}
                  ]
                },
                {
                  "id": "overlap",
                  "start": "2025-03-01T01:00:00+08:00",
                  "end": "2025-03-01T02:00:00+08:00",
                  "stages": [
                    {"start": "2025-03-01T01:00:00+08:00", "end": "2025-03-01T01:40:00+08:00", "type": "DEEP"},
                    {"start": "2025-03-01T01:30:00+08:00", "end": "2025-03-01T02:00:00+08:00", "type": "REM"}
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertEquals(1, result.sessions.size)
        assertEquals("valid", result.sessions.single().sourceRecordId)
        assertFalse(result.errors.isEmpty())
        assertTrue(
            result.errors.any {
                it.recordId == "overlap" && it.code == "VALIDATION_STAGE_OVERLAP"
            }
        )
    }
}
