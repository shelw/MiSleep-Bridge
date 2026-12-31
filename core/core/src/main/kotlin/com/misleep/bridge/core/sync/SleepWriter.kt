package com.misleep.bridge.core.sync

import com.misleep.bridge.core.json.ParseError
import com.misleep.bridge.core.model.SleepSession

data class SleepWriteRequest(
    val session: SleepSession,
    val clientRecordId: String,
    val clientRecordVersion: Long,
    val fingerprint: String
)

data class WriteResult(
    val success: Boolean,
    val writerRecordId: String? = null,
    val error: String? = null
) {
    companion object {
        fun ok(writerRecordId: String? = null): WriteResult =
            WriteResult(success = true, writerRecordId = writerRecordId)

        fun failure(error: String): WriteResult =
            WriteResult(success = false, error = error)
    }
}

/**
 * Boundary to the already-tested Health Connect writer.
 *
 * Phase 6 does not modify that writer. A future adapter can implement this
 * interface by calling the existing insertRecords path and translating the
 * SleepSession in SleepWriteRequest into SleepSessionRecord/Stage.
 */
interface SleepWriter {
    fun write(request: SleepWriteRequest): WriteResult
}

data class SleepReadBatch(
    val sessions: List<SleepSession>,
    val nextCursor: String?,
    val parseErrors: List<ParseError> = emptyList()
)

/**
 * Generic incremental source. The cursor is opaque to the engine; source
 * implementations decide how to resume (for example, by updatedAt or a
 * backend page token).
 */
interface SleepDataSource {
    val sourceId: String
    fun readSince(cursor: String?): SleepReadBatch
}
