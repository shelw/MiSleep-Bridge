package com.misleep.bridge.integration

import android.content.Context
import com.misleep.bridge.data.SyncHistoryEntry
import com.misleep.bridge.data.SyncHistoryStore
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalSources
import com.misleep.bridge.data.local.UpsertStats
import com.misleep.bridge.xiaomilogin.CloudSyncSupport
import com.misleep.bridge.xiaomilogin.CookieSessionManager
import com.misleep.bridge.xiaomilogin.XiaomiAuthExpiredException
import com.misleep.bridge.xiaomilogin.XiaomiHeartRateParser
import com.misleep.bridge.xiaomilogin.XiaomiLoginException
import com.misleep.bridge.xiaomilogin.XiaomiPassportClient
import com.misleep.bridge.xiaomilogin.XiaomiFitnessRow
import java.io.File
import java.time.Instant

/**
 * Real heart-rate sync from the Xiaomi cloud into the local master database.
 *
 * It does not write Health Connect automatically. The local DB is the primary
 * store and Health Connect is an explicit, later downstream step.
 */
class XiaomiHeartRateSyncRunner(private val context: Context) {

    data class Result(
        val success: Boolean,
        val message: String,
        val fetched: Int,
        val inserted: Int,
        val updated: Int,
        val duplicates: Int,
        val revised: Int,
        val parseErrors: Int,
        val errors: List<String>,
        val durationMs: Long,
        val lastBpm: Int?,
        val lastTs: Long?
    )

    fun run(
        force: Boolean = false,
        nowSec: () -> Long = { System.currentTimeMillis() / 1000L },
        onProgress: (String) -> Unit = {}
    ): Result {
        val started = System.currentTimeMillis()
        val repo = LocalHealthRepository(context)
        val sourceKey = LocalSources.HEART_RATE_SYNC
        val now = nowSec()
        val state = repo.cursor(sourceKey)
        if (!force && state.nextRetryAt != null && state.nextRetryAt > now * 1000L) {
            return failure("心率同步退避中，将在稍后自动重试", started, repo)
        }
        val stored = CookieSessionManager(context).load()
            ?: return failure("没有可用的独立小米会话，请先扫码登录并验证授权", started, repo)
        val manager = CookieSessionManager(context)
        val client = XiaomiPassportClient()
        onProgress("验证小米会话")
        val account = try {
            client.validateSession(stored).also { validated ->
                if (!manager.updateAfterValidation(
                        stored, validated.userId, validated.passToken, validated.cookieHeader
                    )
                ) {
                    return failure("会话更新失败：无法保存加密凭证", started, repo)
                }
            }
        } catch (t: XiaomiAuthExpiredException) {
            manager.markExpired(stored)
            return failure("小米会话已过期，请重新验证授权或扫码登录", started, repo)
        } catch (t: Throwable) {
            val message = if (t is XiaomiLoginException) t.message ?: "授权验证失败"
            else "授权验证失败（${t.javaClass.simpleName}）"
            repo.markSyncFailure(sourceKey, message, now * 1000L + CloudSyncSupport.backoffMs(state.consecutiveFailures))
            CloudSyncSupport.appendError(errorFile(), sourceKey, message)
            return failure(message, started, repo)
        }

        val cursorSec = state.cursor?.let { text ->
            runCatching { Instant.parse(text).epochSecond }.getOrNull()
        }
        val endSec = now
        val startSec = if (cursorSec == null) {
            endSec - INITIAL_LOOKBACK_DAYS * 86400L
        } else {
            (cursorSec - OVERLAP_DAYS * 86400L).coerceAtMost(endSec - 1L)
        }
        if (startSec >= endSec) {
            val endIso = Instant.ofEpochSecond(endSec).toString()
            repo.markSyncSuccess(sourceKey, endIso)
            return Result(true, "心率已是最新", 0, 0, 0, 0, 0, 0, emptyList(), 0, null, null)
        }

        val rows = ArrayList<XiaomiFitnessRow>()
        val errors = ArrayList<String>()
        var parseErrors = 0
        try {
            for (key in KEYS) {
                onProgress("拉取心率：$key")
                val keyRows = fetchAllPages(client, account, key, startSec, endSec, onProgress)
                rows += keyRows
            }
            val parsed = XiaomiHeartRateParser.parse(rows, nowSec = endSec)
            parseErrors = parsed.errors.size
            errors += parsed.errors.take(3)
            // Bulk path avoids one SELECT per sample inside the transaction;
            // a 30-day heart-rate window can contain tens of thousands of rows.
            val stats: UpsertStats = repo.upsertHeartRatesFast(parsed.samples)
            val endIso = Instant.ofEpochSecond(endSec).toString()
            repo.markSyncSuccess(sourceKey, endIso)
            val latest = repo.latestHeartRate(LocalSources.XIAOMI_CLOUD)
            val duration = System.currentTimeMillis() - started
            val message = "心率同步完成：拉取 ${rows.size} 条，新增 ${stats.inserted}，更新 ${stats.updated}，跳过重复 ${stats.duplicates}"
            SyncHistoryStore(context).add(
                SyncHistoryEntry(
                    timestamp = Instant.now().toString(),
                    source = "小米云端心率同步（非官方）",
                    written = stats.inserted + stats.updated,
                    skipped = stats.duplicates,
                    errors = parseErrors,
                    durationMs = duration,
                    success = true,
                    errorMessage = errors.firstOrNull(),
                    id = "xiaomi-cloud-heart-rate:$started",
                    kind = "xiaomi_cloud_heart_rate",
                    detail = "拉取 ${rows.size} · 新增 ${stats.inserted} · 更新 ${stats.updated}（修订 ${stats.revised}） · 重复 ${stats.duplicates}"
                )
            )
            return Result(
                success = true,
                message = message,
                fetched = rows.size,
                inserted = stats.inserted,
                updated = stats.updated,
                duplicates = stats.duplicates,
                revised = stats.revised,
                parseErrors = parseErrors,
                errors = errors,
                durationMs = duration,
                lastBpm = latest?.bpm,
                lastTs = latest?.ts
            )
        } catch (t: Throwable) {
            val message = when (t) {
                is XiaomiAuthExpiredException -> {
                    manager.markExpired(manager.load() ?: stored)
                    "小米会话已过期，请重新验证授权或扫码登录"
                }
                is XiaomiLoginException -> t.message ?: "心率同步失败"
                else -> "心率同步异常（${t.javaClass.simpleName}）"
            }
            repo.markSyncFailure(
                sourceKey,
                message,
                now * 1000L + CloudSyncSupport.backoffMs(state.consecutiveFailures)
            )
            CloudSyncSupport.appendError(errorFile(), sourceKey, message)
            SyncHistoryStore(context).add(
                SyncHistoryEntry(
                    timestamp = Instant.now().toString(),
                    source = "小米云端心率同步（非官方）",
                    written = 0,
                    skipped = 0,
                    errors = 1,
                    durationMs = System.currentTimeMillis() - started,
                    success = false,
                    errorMessage = message,
                    id = "xiaomi-cloud-heart-rate:$started",
                    kind = "xiaomi_cloud_heart_rate",
                    detail = message
                )
            )
            return failure(message, started, repo)
        }
    }

    private fun fetchAllPages(
        client: XiaomiPassportClient,
        account: XiaomiPassportClient.AccountSession,
        key: String,
        startSec: Long,
        endSec: Long,
        onProgress: (String) -> Unit
    ): List<XiaomiFitnessRow> {
        val out = ArrayList<XiaomiFitnessRow>()
        // The by-time endpoint has no documented page size; a 30-day heart-rate
        // window can exceed a small fixed page cap. Split the range into
        // one-day windows and page within each, so a long window can never be
        // silently truncated.
        var windowStart = startSec
        while (windowStart < endSec) {
            val windowEnd = minOf(windowStart + WINDOW_SECONDS, endSec)
            fetchWindow(client, account, key, windowStart, windowEnd, onProgress, out)
            windowStart = windowEnd
        }
        return out
    }

    private fun fetchWindow(
        client: XiaomiPassportClient,
        account: XiaomiPassportClient.AccountSession,
        key: String,
        startSec: Long,
        endSec: Long,
        onProgress: (String) -> Unit,
        out: MutableList<XiaomiFitnessRow>
    ) {
        var nextKey: String? = null
        var pages = 0
        while (true) {
            val page = CloudSyncSupport.withRetry(
                maxAttempts = 3,
                label = "心率 $key",
                onRetry = onProgress
            ) {
                client.fetchFitnessPage(account, key, startSec, endSec, nextKey)
            }
            out += page.rows
            pages++
            if (!page.hasMore) break
            if (pages >= MAX_PAGES_PER_WINDOW) {
                throw XiaomiLoginException("心率接口单日分页超过 $MAX_PAGES_PER_WINDOW 页，未完成本轮同步")
            }
            val following = page.nextKey
                ?: throw XiaomiLoginException("心率接口声明 has_more 但缺少 next_key")
            if (following == nextKey) throw XiaomiLoginException("心率接口分页游标没有前进")
            nextKey = following
        }
    }

    private fun failure(message: String, started: Long, repo: LocalHealthRepository): Result {
        val latest = runCatching { repo.latestHeartRate(LocalSources.XIAOMI_CLOUD) }.getOrNull()
        return Result(
            success = false,
            message = message,
            fetched = 0,
            inserted = 0,
            updated = 0,
            duplicates = 0,
            revised = 0,
            parseErrors = 0,
            errors = listOf(message),
            durationMs = System.currentTimeMillis() - started,
            lastBpm = latest?.bpm,
            lastTs = latest?.ts
        )
    }

    private fun errorFile(): File = File(context.filesDir, ERROR_FILE)

    companion object {
        private val KEYS = listOf("heart_rate", "single_heart_rate")
        private const val INITIAL_LOOKBACK_DAYS = 30L
        private const val OVERLAP_DAYS = 2L
        private const val WINDOW_SECONDS = 86_400L
        private const val MAX_PAGES_PER_WINDOW = 200
        private const val ERROR_FILE = "phase15_heart_rate_errors.jsonl"
    }
}
