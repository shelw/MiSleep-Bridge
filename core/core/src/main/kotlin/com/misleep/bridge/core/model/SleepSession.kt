package com.misleep.bridge.core.model

import java.time.Instant
import java.time.ZoneOffset

/**
 * Source-independent sleep session model.
 *
 * The model deliberately does not mention Health Connect, Xiaomi fields or
 * any export-file layout. Adapters produce this model; the Health Connect
 * writer consumes it through SleepWriter.
 */
data class SleepSession(
    val source: String,
    val sourceRecordId: String? = null,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset,
    val endZoneOffset: ZoneOffset,
    val stages: List<SleepStage> = emptyList(),
    val title: String? = null,
    val notes: String? = null,
    val updatedAt: Instant? = null,
    val metadata: Map<String, String> = emptyMap()
)
