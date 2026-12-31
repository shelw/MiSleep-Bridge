package com.misleep.bridge.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.misleep.bridge.importer.XiaomiImportSummary
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Local sync history shown in the UI.
 *
 * The store keeps only UI-facing summaries (counts, timestamp, error text).
 * It never stores raw health records and never leaves the device.
 */
data class SyncHistoryEntry(
    val timestamp: String,
    val source: String,
    val written: Int,
    val skipped: Int,
    val errors: Int,
    val durationMs: Long,
    val success: Boolean,
    val errorMessage: String? = null,
    val id: String? = null,
    val kind: String? = null,
    val detail: String? = null
)

class SyncHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("misleep_ui", Context.MODE_PRIVATE)
    private val gson = Gson()

    @Synchronized
    fun entries(): List<SyncHistoryEntry> {
        val json = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<SyncHistoryEntry>>() {}.type
            gson.fromJson<List<SyncHistoryEntry>>(json, type) ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Synchronized
    fun add(entry: SyncHistoryEntry) {
        val current = entries()
        if (!entry.id.isNullOrBlank() && current.any { it.id == entry.id }) return
        val next = (listOf(entry) + current)
            .distinctBy { it.id ?: "${it.timestamp}|${it.source}|${it.written}|${it.skipped}" }
            .sortedWith(
                compareByDescending<SyncHistoryEntry> {
                    runCatching { OffsetDateTime.parse(it.timestamp).toInstant() }
                        .getOrElse { Instant.EPOCH }
                }.thenByDescending { it.id ?: it.timestamp }
            )
            .take(MAX_ENTRIES)
        prefs.edit().putString(KEY, gson.toJson(next)).apply()
    }

    /**
     * Adds one local-import history item derived from the persisted Xiaomi
     * import summary. No health values are copied into the history store.
     * The stable id prevents duplicates when the summary is loaded again.
     */
    @Synchronized
    fun recordImport(summary: XiaomiImportSummary) {
        val id = "import:${summary.importedAt}:${summary.sourceName}"
        if (entries().any { it.id == id }) return
        val detail = buildString {
            append("文件 ${summary.files.size} 个")
            append(" · 主表 ${summary.totalFitnessRows} 行")
            append(" · Key ${summary.keyStats.size} 个")
            append(" · 睡眠 ${summary.sleepSessions.size} 条")
        }
        add(
            SyncHistoryEntry(
                timestamp = summary.importedAt,
                source = "小米导出 · ${summary.sourceName}",
                written = summary.sleepSessions.size,
                skipped = 0,
                errors = 0,
                durationMs = summary.parseDurationMs,
                success = true,
                id = id,
                kind = "import",
                detail = detail
            )
        )
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        private const val KEY = "sync_history_v1"
        private const val MAX_ENTRIES = 50
    }
}
