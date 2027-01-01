package com.misleep.bridge.integration

import android.content.Context
import com.misleep.bridge.data.SyncHistoryEntry
import com.misleep.bridge.data.SyncHistoryStore
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalSources
import com.misleep.bridge.xiaomilogin.CloudSyncSupport
import com.misleep.bridge.xiaomilogin.CookieSessionManager
import com.misleep.bridge.xiaomilogin.XiaomiAuthExpiredException
import com.misleep.bridge.xiaomilogin.XiaomiFdsClient
import com.misleep.bridge.xiaomilogin.XiaomiLoginException
import com.misleep.bridge.xiaomilogin.XiaomiPassportClient
import com.misleep.bridge.xiaomilogin.XiaomiSportGpsParser
import com.misleep.bridge.xiaomilogin.XiaomiSportRecordRow
import com.misleep.bridge.xiaomilogin.XiaomiWorkoutParser
import java.io.File
import java.security.MessageDigest
import java.time.Instant

/**
 * Real workout summary sync + optional FDS GPS enrichment into the local DB.
 *
 * Route failures never delete a summary. Raw FDS bytes are written to app
 * private storage before parsing, and the original Xiaomi summary JSON is
 * stored in workouts.raw_json.
 */
class XiaomiWorkoutSyncRunner(private val context: Context) {

    data class Result(
        val success: Boolean,
        val message: String,
        val fetched: Int,
        val inserted: Int,
        val updated: Int,
        val duplicates: Int,
        val revised: Int,
        val routesSaved: Int,
        val routeFailures: Int,
        val parseErrors: Int,
        val errors: List<String>,
        val durationMs: Long
    )

    fun run(
        force: Boolean = false,
        nowSec: () -> Long = { System.currentTimeMillis() / 1000L },
        onProgress: (String) -> Unit = {}
    ): Result {
        val started = System.currentTimeMillis()
        val repo = LocalHealthRepository(context)
        val sourceKey = LocalSources.WORKOUT_SYNC
        val now = nowSec()
        val state = repo.cursor(sourceKey)
        if (!force && state.nextRetryAt != null && state.nextRetryAt > now * 1000L) {
            return failure("运动同步退避中，将在稍后自动重试", started)
        }
        val manager = CookieSessionManager(context)
        val stored = manager.load()
            ?: return failure("没有可用的独立小米会话，请先扫码登录并验证授权", started)
        val client = XiaomiPassportClient()
        val account = try {
            client.validateSession(stored).also { validated ->
                if (!manager.updateAfterValidation(
                        stored, validated.userId, validated.passToken, validated.cookieHeader
                    )
                ) {
                    return failure("会话更新失败：无法保存加密凭证", started)
                }
            }
        } catch (t: XiaomiAuthExpiredException) {
            manager.markExpired(stored)
            return failure("小米会话已过期，请重新验证授权或扫码登录", started)
        } catch (t: Throwable) {
            val message = if (t is XiaomiLoginException) t.message ?: "授权验证失败"
            else "授权验证失败（${t.javaClass.simpleName}）"
            repo.markSyncFailure(sourceKey, message, now * 1000L + CloudSyncSupport.backoffMs(state.consecutiveFailures))
            CloudSyncSupport.appendError(errorFile(), sourceKey, message)
            return failure(message, started)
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
        val errors = ArrayList<String>()
        var parseErrors = 0
        var routesSaved = 0
        var routeFailures = 0
        try {
            onProgress("拉取小米运动记录")
            val rows = fetchAllPages(client, account, startSec, endSec, onProgress)
            val parsed = XiaomiWorkoutParser.parse(rows, nowSec = endSec)
            parseErrors = parsed.errors.size
            errors += parsed.errors.take(3)
            val stats = repo.upsertWorkouts(parsed.workouts)
            onProgress("下载 GPS 轨迹")
            val routeResult = enrichRoutes(client, account, repo, onProgress)
            routesSaved = routeResult.first
            routeFailures = routeResult.second
            val endIso = Instant.ofEpochSecond(endSec).toString()
            repo.markSyncSuccess(sourceKey, endIso)
            val duration = System.currentTimeMillis() - started
            val message = "运动同步完成：拉取 ${rows.size} 条，新增 ${stats.inserted}，更新 ${stats.updated}，轨迹 $routesSaved 条"
            SyncHistoryStore(context).add(
                SyncHistoryEntry(
                    timestamp = Instant.now().toString(),
                    source = "小米云端运动同步（非官方）",
                    written = stats.inserted + stats.updated,
                    skipped = stats.duplicates,
                    errors = parseErrors + routeFailures,
                    durationMs = duration,
                    success = true,
                    errorMessage = if (routeFailures > 0) "有 $routeFailures 条轨迹未下载成功，摘要已保留" else null,
                    id = "xiaomi-cloud-workouts:$started",
                    kind = "xiaomi_cloud_workouts",
                    detail = "拉取 ${rows.size} · 新增 ${stats.inserted} · 更新 ${stats.updated}（修订 ${stats.revised}） · 轨迹成功 $routesSaved · 轨迹失败 $routeFailures"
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
                routesSaved = routesSaved,
                routeFailures = routeFailures,
                parseErrors = parseErrors,
                errors = errors,
                durationMs = duration
            )
        } catch (t: Throwable) {
            val message = when (t) {
                is XiaomiAuthExpiredException -> {
                    manager.markExpired(manager.load() ?: stored)
                    "小米会话已过期，请重新验证授权或扫码登录"
                }
                is XiaomiLoginException -> t.message ?: "运动同步失败"
                else -> "运动同步异常（${t.javaClass.simpleName}）"
            }
            repo.markSyncFailure(
                sourceKey, message,
                now * 1000L + CloudSyncSupport.backoffMs(state.consecutiveFailures)
            )
            CloudSyncSupport.appendError(errorFile(), sourceKey, message)
            SyncHistoryStore(context).add(
                SyncHistoryEntry(
                    timestamp = Instant.now().toString(),
                    source = "小米云端运动同步（非官方）",
                    written = 0, skipped = 0, errors = 1,
                    durationMs = System.currentTimeMillis() - started,
                    success = false, errorMessage = message,
                    id = "xiaomi-cloud-workouts:$started",
                    kind = "xiaomi_cloud_workouts",
                    detail = message
                )
            )
            return failure(message, started)
        }
    }

    private fun fetchAllPages(
        client: XiaomiPassportClient,
        account: XiaomiPassportClient.AccountSession,
        startSec: Long,
        endSec: Long,
        onProgress: (String) -> Unit
    ): List<XiaomiSportRecordRow> {
        val out = ArrayList<XiaomiSportRecordRow>()
        var nextKey: String? = null
        var pages = 0
        while (true) {
            val page = CloudSyncSupport.withRetry(
                maxAttempts = 3,
                label = "运动接口",
                onRetry = onProgress
            ) {
                client.fetchSportPage(account, startSec, endSec, nextKey)
            }
            out += page.rows
            pages++
            if (!page.hasMore) break
            if (pages >= MAX_PAGES) throw XiaomiLoginException("运动接口分页超过 $MAX_PAGES 页")
            val following = page.nextKey
                ?: throw XiaomiLoginException("运动接口声明 has_more 但缺少 next_key")
            if (following == nextKey) throw XiaomiLoginException("运动接口分页游标没有前进")
            nextKey = following
        }
        return out
    }

    private fun enrichRoutes(
        client: XiaomiPassportClient,
        account: XiaomiPassportClient.AccountSession,
        repo: LocalHealthRepository,
        onProgress: (String) -> Unit
    ): Pair<Int, Int> {
        val pending = repo.pendingRouteWorkouts(MAX_ROUTE_FETCH_PER_SYNC)
        if (pending.isEmpty()) return 0 to 0
        val fds = XiaomiFdsClient(client)
        var saved = 0
        var failed = 0
        for (workout in pending) {
            val sid = workout.gpsDeviceSid ?: continue
            val ts = workout.gpsTimestampSec ?: continue
            val tz = workout.gpsTzQuarters ?: workout.tzQuarters ?: continue
            val proto = workout.gpsProtoType ?: continue
            try {
                onProgress("下载运动轨迹 ${workout.title}")
                val bytes = CloudSyncSupport.withRetry(
                    maxAttempts = 2,
                    label = "运动轨迹"
                ) {
                    fds.downloadSportGps(account, sid, ts, tz, proto)
                }
                val rawDir = File(context.filesDir, "raw_tracks")
                if (!rawDir.exists()) rawDir.mkdirs()
                // Content-addressed name: a revised cloud track never
                // overwrites the previously saved raw GNSS bytes.
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                val contentTag = digest.take(4).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                val rawFile = File(rawDir, "gps_${ts}_${proto}_${sid.hashCode()}_$contentTag.bin")
                rawFile.writeBytes(bytes)
                val points = XiaomiSportGpsParser.parsePoints(bytes)
                if (points.isEmpty()) {
                    repo.markRouteStatus(workout.source, workout.startTs, "failed", "轨迹文件解析为空")
                    failed++
                } else {
                    repo.saveRoutePoints(workout.source, workout.startTs, points, rawFile.absolutePath)
                    saved++
                }
            } catch (t: XiaomiAuthExpiredException) {
                throw t
            } catch (t: Throwable) {
                val message = "轨迹下载失败：${t.message ?: t.javaClass.simpleName}"
                repo.markRouteStatus(workout.source, workout.startTs, "failed", message.take(240))
                CloudSyncSupport.appendError(errorFile(), LocalSources.WORKOUT_SYNC, message)
                failed++
            }
        }
        return saved to failed
    }

    private fun failure(message: String, started: Long): Result = Result(
        success = false,
        message = message,
        fetched = 0,
        inserted = 0,
        updated = 0,
        duplicates = 0,
        revised = 0,
        routesSaved = 0,
        routeFailures = 0,
        parseErrors = 0,
        errors = listOf(message),
        durationMs = System.currentTimeMillis() - started
    )

    private fun errorFile(): File = File(context.filesDir, ERROR_FILE)

    companion object {
        private const val INITIAL_LOOKBACK_DAYS = 30L
        private const val OVERLAP_DAYS = 2L
        private const val MAX_PAGES = 50
        private const val MAX_ROUTE_FETCH_PER_SYNC = 20
        private const val ERROR_FILE = "phase16_workout_errors.jsonl"
    }
}
