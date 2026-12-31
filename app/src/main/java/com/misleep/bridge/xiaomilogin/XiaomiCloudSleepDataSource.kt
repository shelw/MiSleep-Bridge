package com.misleep.bridge.xiaomilogin

import com.misleep.bridge.core.sync.SleepDataSource
import com.misleep.bridge.core.sync.SleepReadBatch
import java.time.Instant
import java.time.ZoneId

/**
 * Incremental source over the real Xiaomi sleep API.
 *
 * The source fetches a bounded window, follows next_key pagination, parses the
 * rows locally, and returns one validated batch to IncrementalSyncEngine.
 * The engine's state cursor is an ISO-8601 end timestamp; the next run uses a
 * small overlap window so late revisions are re-read and deduplicated by the
 * existing engine.
 */
class XiaomiCloudSleepDataSource(
    private val client: XiaomiPassportClient,
    private val session: XiaomiPassportClient.AccountSession,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000L },
    private val initialLookbackDays: Long = 30L,
    private val incrementalOverlapDays: Long = 2L,
    private val maxPages: Int = 30
) : SleepDataSource {

    override val sourceId: String = SOURCE_ID

    private var lastEndCursor: String? = null

    override fun readSince(cursor: String?): SleepReadBatch {
        if (cursor != null && cursor == lastEndCursor) {
            return SleepReadBatch(sessions = emptyList(), nextCursor = null)
        }
        val endSec = nowSec()
        val startSec = if (cursor.isNullOrBlank()) {
            endSec - initialLookbackDays * 86400L
        } else {
            val cursorSec = try {
                Instant.parse(cursor).epochSecond
            } catch (t: Throwable) {
                throw IllegalArgumentException("invalid Xiaomi sleep cursor", t)
            }
            (cursorSec - incrementalOverlapDays * 86400L).coerceAtMost(endSec - 1L)
        }
        if (startSec >= endSec) {
            val endIso = Instant.ofEpochSecond(endSec).toString()
            lastEndCursor = endIso
            return SleepReadBatch(emptyList(), endIso)
        }

        val rows = ArrayList<XiaomiSleepRow>()
        var nextKey: String? = null
        var pageCount = 0
        while (true) {
            val page = client.fetchSleepPage(
                session = session,
                startSec = startSec,
                endSec = endSec,
                nextKey = nextKey
            )
            rows += page.rows
            pageCount++
            if (!page.hasMore) break
            if (pageCount >= maxPages) {
                throw XiaomiLoginException("睡眠接口分页超过 $maxPages 页，未完成本轮同步")
            }
            val following = page.nextKey
                ?: throw XiaomiLoginException("睡眠接口声明 has_more 但缺少 next_key")
            if (following == nextKey) {
                throw XiaomiLoginException("睡眠接口分页游标没有前进")
            }
            nextKey = following
        }

        val parsed = XiaomiCloudSleepParser.parse(rows, zone, endSec)
        val endIso = Instant.ofEpochSecond(endSec).toString()
        lastEndCursor = endIso
        return SleepReadBatch(
            sessions = parsed.sessions,
            nextCursor = endIso,
            parseErrors = parsed.errors
        )
    }

    companion object {
        const val SOURCE_ID = "xiaomi-cloud-sleep"
    }
}
