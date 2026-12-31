package com.misleep.bridge.integration

import com.misleep.bridge.core.model.SleepSession
import com.misleep.bridge.core.sync.SleepDataSource
import com.misleep.bridge.core.sync.SleepReadBatch

/**
 * Test-only source that deliberately ignores the cursor and replays the same
 * sessions. With a persisted SyncStateStore, the engine must detect and skip
 * all duplicates instead of writing them again.
 */
class ForceReplayDataSource(
    override val sourceId: String,
    private val sessions: List<SleepSession>
) : SleepDataSource {
    override fun readSince(cursor: String?): SleepReadBatch =
        SleepReadBatch(
            sessions = sessions,
            nextCursor = null,
            parseErrors = emptyList()
        )
}
