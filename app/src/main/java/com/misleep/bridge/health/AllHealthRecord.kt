package com.misleep.bridge.health

import com.google.gson.JsonObject
import java.time.Instant
import java.time.ZoneOffset

/**
 * Test/import model for one health record.
 *
 * The JSON payload is retained so a future Xiaomi export adapter can supply
 * its own typed record without changing the Health Connect mapping boundary.
 */
data class AllHealthRecord(
    val id: String,
    val type: AllHealthType,
    val start: Instant? = null,
    val end: Instant? = null,
    val startOffset: ZoneOffset? = null,
    val endOffset: ZoneOffset? = null,
    val time: Instant? = null,
    val offset: ZoneOffset? = null,
    val notes: String,
    val payload: JsonObject
) {
    val clientRecordId: String
        get() = "misleep-all-test-${type.jsonName}-$id"
}

data class AllHealthSample(
    val time: Instant,
    val value: Double
)

data class AllSleepStage(
    val start: Instant,
    val end: Instant,
    val type: String
)
