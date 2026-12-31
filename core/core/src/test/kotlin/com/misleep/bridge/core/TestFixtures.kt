package com.misleep.bridge.core

import com.misleep.bridge.core.model.SleepSession
import com.misleep.bridge.core.model.SleepStage
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

object TestFixtures {
    fun resource(name: String): String =
        TestFixtures::class.java.getResource("/$name")?.readText()
            ?: error("missing test resource $name")

    fun instant(text: String): Instant = OffsetDateTime.parse(text).toInstant()

    fun session(
        id: String?,
        start: String,
        end: String,
        stages: List<SleepStage> = emptyList(),
        title: String? = "TEST - fixture",
        notes: String? = "SYNTHETIC TEST DATA - NOT REAL SLEEP",
        updatedAt: String? = "2025-03-02T10:00:00+08:00",
        source: String = "mock-test"
    ): SleepSession = SleepSession(
        source = source,
        sourceRecordId = id,
        start = instant(start),
        end = instant(end),
        startZoneOffset = ZoneOffset.ofHours(8),
        endZoneOffset = ZoneOffset.ofHours(8),
        stages = stages,
        title = title,
        notes = notes,
        updatedAt = updatedAt?.let { instant(it) }
    )

    fun stage(start: String, end: String, type: com.misleep.bridge.core.model.SleepStageType) =
        SleepStage(instant(start), instant(end), type)
}
