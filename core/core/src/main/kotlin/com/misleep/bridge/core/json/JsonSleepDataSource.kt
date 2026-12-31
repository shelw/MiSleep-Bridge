package com.misleep.bridge.core.json

import com.misleep.bridge.core.sync.SleepDataSource
import com.misleep.bridge.core.sync.SleepReadBatch
import java.time.Instant

/**
 * Incremental view over one parsed generic JSON snapshot.
 *
 * Sessions are returned when updatedAt is strictly later than the cursor.
 * The next cursor is the greatest of cursor/exportedAt/session updatedAt.
 * Parse errors are surfaced on the initial (cursor == null) read only, so an
 * engine can log them without logging the same errors on every page.
 */
class JsonSleepDataSource(
    private val parseResult: ParseResult,
    override val sourceId: String = parseResult.source ?: "json"
) : SleepDataSource {
    override fun readSince(cursor: String?): SleepReadBatch {
        val since = cursor?.let {
            try {
                Instant.parse(it)
            } catch (t: Throwable) {
                throw IllegalArgumentException("invalid cursor '$cursor'; expected ISO-8601 instant", t)
            }
        }
        val exportedAt = parseResult.exportedAt
        val sessions = if (since == null) {
            parseResult.sessions
        } else {
            parseResult.sessions.filter { session ->
                val updated = session.updatedAt ?: exportedAt
                updated != null && updated.isAfter(since)
            }
        }
        val maxSessionUpdated = parseResult.sessions
            .mapNotNull { it.updatedAt ?: exportedAt }
            .maxOrNull()
        val next = listOfNotNull(since, exportedAt, maxSessionUpdated).maxOrNull()
        return SleepReadBatch(
            sessions = sessions,
            nextCursor = next?.toString(),
            parseErrors = if (cursor == null) parseResult.errors else emptyList()
        )
    }
}
