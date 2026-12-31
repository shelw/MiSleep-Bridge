package com.misleep.bridge.importer

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedReader
import java.io.File
import java.time.OffsetDateTime
import java.util.Locale

/**
 * Streaming parser for the CSV tables of the official Mi Fitness account copy.
 *
 * The official copy wraps each physical line in an extra pair of quotes and
 * stores the actual CSV line inside. [splitRow] unwraps that form. The parser
 * keeps all keys and all sleep sessions, but only the latest sample per key:
 * a real hlth_center_fitness_data.csv can exceed 100 MB, so the UI shows a
 * complete key/sleep summary instead of loading millions of rows into memory.
 */
object XiaomiFitnessCsvParser {

    const val CURRENT_SUMMARY_VERSION = 2
    private val sleepKeys = setOf("sleep", "watch_night_sleep", "watch_daytime_sleep")

    private data class KeyAccumulator(
        var rows: Long = 0,
        var earliestTime: Long? = null,
        var latestTime: Long? = null,
        var latestValue: String = ""
    )

    private data class SleepEntry(
        val updateTime: Long,
        val session: XiaomiSleepSession
    )

    fun parse(directory: File, sourceName: String): XiaomiImportSummary {
        val started = System.currentTimeMillis()
        val fileList = directory.walkTopDown().filter { it.isFile }.toList()
        val mainFile = fileList
            .filter { it.name.endsWith("hlth_center_fitness_data.csv") }
            .maxByOrNull { it.name }
            ?: error("导出包中未找到 hlth_center_fitness_data.csv")
        val sportFile = fileList
            .filter { it.name.endsWith("hlth_center_sport_record.csv") }
            .maxByOrNull { it.name }
        val sportRows = sportFile?.let { countRows(it) }
        val parsed = parseFitnessData(mainFile)
        val files = fileList
            .map {
                XiaomiImportFile(
                    name = it.relativeTo(directory).path,
                    sizeBytes = it.length()
                )
            }
            .sortedBy { it.name }
        return XiaomiImportSummary(
            summaryVersion = CURRENT_SUMMARY_VERSION,
            sourceName = sourceName,
            exportDirectory = directory.absolutePath,
            files = files,
            mainFitnessFile = mainFile.name,
            totalFitnessRows = parsed.totalRows,
            keyStats = parsed.keyStats,
            sleepSessions = parsed.sleepSessions,
            sleepSummary = summarizeSleep(parsed.sleepSessions),
            dataStartSec = parsed.keyStats.mapNotNull { it.earliestTimeSec }.minOrNull(),
            dataEndSec = parsed.keyStats.mapNotNull { it.latestTimeSec }.maxOrNull(),
            sportRows = sportRows,
            parseDurationMs = System.currentTimeMillis() - started,
            importedAt = OffsetDateTime.now().toString()
        )
    }

    private data class FitnessDataResult(
        val totalRows: Long,
        val keyStats: List<XiaomiKeyStat>,
        val sleepSessions: List<XiaomiSleepSession>
    )

    private fun parseFitnessData(file: File): FitnessDataResult {
        val accumulators = linkedMapOf<String, KeyAccumulator>()
        val sleepEntries = linkedMapOf<String, SleepEntry>()
        var totalRows = 0L
        var header: List<String>? = null
        var keyIndex = -1
        var valueIndex = -1
        var timeIndex = -1
        var updateIndex = -1

        BufferedReader(file.reader(Charsets.UTF_8), 1 shl 20).use { reader ->
            while (true) {
                val raw = reader.readLine() ?: break
                if (raw.isBlank()) continue
                val fields = try {
                    splitRow(raw)
                } catch (_: Throwable) {
                    continue
                }
                if (fields.isEmpty()) continue
                if (header == null) {
                    header = fields.map { normalizeHeader(it) }
                    keyIndex = header!!.indexOf("key")
                    valueIndex = header!!.indexOf("value")
                    timeIndex = header!!.indexOf("time")
                    updateIndex = header!!.indexOf("updatetime").let {
                        if (it >= 0) it else header!!.indexOf("uptimedata")
                    }
                    if (keyIndex < 0 || valueIndex < 0) {
                        error("CSV 表头缺少 Key/Value 列: $header")
                    }
                    continue
                }
                if (fields.size <= maxOf(keyIndex, valueIndex, timeIndex, updateIndex)) continue
                val key = fields[keyIndex].trim()
                if (key.isEmpty()) continue
                totalRows++
                val value = fields[valueIndex].trim()
                val time = fields.getOrNull(timeIndex)?.trim()?.toLongOrNull()
                val update = fields.getOrNull(updateIndex)?.trim()?.toLongOrNull()
                val acc = accumulators.getOrPut(key) { KeyAccumulator() }
                acc.rows++
                val effectiveTime = time ?: update
                if (effectiveTime != null && (acc.earliestTime == null || effectiveTime < acc.earliestTime!!)) {
                    acc.earliestTime = effectiveTime
                }
                if (effectiveTime != null && (acc.latestTime == null || effectiveTime >= acc.latestTime!!)) {
                    acc.latestTime = effectiveTime
                    acc.latestValue = value.take(2000)
                }
                if (key in sleepKeys) {
                    collectSleepSessions(key, value, update ?: 0L, sleepEntries)
                }
            }
        }

        val stats = accumulators.map { (key, acc) ->
            XiaomiKeyStat(
                key = key,
                rows = acc.rows,
                earliestTimeSec = acc.earliestTime,
                latestTimeSec = acc.latestTime,
                latestSummary = summarizeValue(key, acc.latestValue),
                latestValue = acc.latestValue
            )
        }.sortedWith(compareByDescending<XiaomiKeyStat> { it.rows }.thenBy { it.key })

        val sessions = sleepEntries.values
            .map { it.session }
            .sortedByDescending { it.bedtimeSec }
        return FitnessDataResult(totalRows, stats, sessions)
    }

    private fun summarizeSleep(sessions: List<XiaomiSleepSession>): XiaomiSleepSummary {
        if (sessions.isEmpty()) return XiaomiSleepSummary()
        var detailed = 0
        var unclassified = 0
        var withoutItems = 0
        var total = 0.0
        var deep = 0.0
        var light = 0.0
        var rem = 0.0
        var awake = 0.0
        for (session in sessions) {
            val duration = (session.wakeUpSec - session.bedtimeSec).coerceAtLeast(0L) / 60.0
            total += duration
            deep += session.deepMinutes ?: 0.0
            light += session.lightMinutes ?: 0.0
            rem += session.remMinutes ?: 0.0
            awake += session.awakeMinutes ?: 0.0
            val hasDetailedStages = session.stages.any {
                it.type == "DEEP" || it.type == "LIGHT" || it.type == "REM" || it.type == "AWAKE"
            }
            if (hasDetailedStages) {
                detailed++
            } else if (session.stages.isEmpty()) {
                withoutItems++
            } else {
                unclassified++
            }
        }
        return XiaomiSleepSummary(
            sessionCount = sessions.size,
            detailedSessions = detailed,
            unclassifiedSessions = unclassified,
            sessionsWithoutItems = withoutItems,
            totalDurationMinutes = total,
            deepMinutes = deep,
            lightMinutes = light,
            remMinutes = rem,
            awakeMinutes = awake,
            averageDurationMinutes = total / sessions.size,
            firstSessionStartSec = sessions.minOfOrNull { it.bedtimeSec },
            lastSessionEndSec = sessions.maxOfOrNull { it.wakeUpSec }
        )
    }

    private fun collectSleepSessions(
        key: String,
        rawValue: String,
        updateTime: Long,
        sessions: MutableMap<String, SleepEntry>
    ) {
        val root = try {
            JsonParser.parseString(rawValue).asJsonObject
        } catch (_: Throwable) {
            return
        }
        val segments: List<JsonObject> = root.optArray("segment_details")
            ?.mapNotNull { it.takeIf { el -> el.isJsonObject }?.asJsonObject }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(root)
        for (segment in segments) {
            val bedtime = segment.optNumber("bedtime")?.toLong() ?: continue
            val wakeUp = segment.optNumber("wake_up_time")?.toLong() ?: continue
            val timezone = segment.optNumber("timezone")?.toInt() ?: 0
            val stages = segment.optArray("items")
                ?.mapNotNull { el ->
                    if (!el.isJsonObject) return@mapNotNull null
                    val item = el.asJsonObject
                    val start = item.optNumber("start_time")?.toLong() ?: return@mapNotNull null
                    val end = item.optNumber("end_time")?.toLong() ?: return@mapNotNull null
                    val state = item.optNumber("state")?.toInt() ?: return@mapNotNull null
                    XiaomiSleepStage(start, end, stageType(state))
                }
                ?.sortedBy { it.startSec }
                ?: emptyList()
            val session = XiaomiSleepSession(
                bedtimeSec = bedtime,
                wakeUpSec = wakeUp,
                timezoneQuarters = timezone,
                deepMinutes = segment.optNumber("sleep_deep_duration"),
                lightMinutes = segment.optNumber("sleep_light_duration"),
                remMinutes = segment.optNumber("sleep_rem_duration"),
                awakeMinutes = segment.optNumber("sleep_awake_duration"),
                avgHeartRate = segment.optNumber("avg_hr"),
                sleepScore = segment.optNumber("sleep_score"),
                sourceKey = key,
                stages = stages
            )
            val sessionKey = "$bedtime|$wakeUp|$timezone"
            val previous = sessions[sessionKey]
            if (previous == null || updateTime >= previous.updateTime) {
                sessions[sessionKey] = SleepEntry(updateTime, session)
            }
        }
    }

    private fun stageType(state: Int): String = when (state) {
        2 -> "DEEP"
        3 -> "LIGHT"
        4 -> "REM"
        5 -> "AWAKE"
        6 -> "SLEEPING"
        else -> "STATE_$state"
    }

    private fun summarizeValue(key: String, raw: String): String {
        val obj = try {
            JsonParser.parseString(raw).asJsonObject
        } catch (_: Throwable) {
            return raw.take(300).ifBlank { "（空值）" }
        }
        fun n(name: String): String? = obj.optNumber(name)?.let { formatNumber(it) }
        return when (key) {
            "heart_rate", "single_heart_rate" ->
                "心率 ${n("bpm") ?: n("hr") ?: "?"} bpm"
            "resting_heart_rate" -> "静息心率 ${n("bpm") ?: "?"} bpm"
            "spo2" -> "血氧 ${n("spo2") ?: "?"}%"
            "steps" -> "步数 ${n("steps") ?: "?"} · 距离 ${n("distance") ?: "?"} m · 热量 ${n("calories") ?: "?"} kcal"
            "calories" -> "${n("calories") ?: "?"} kcal"
            "weight" -> "体重 ${n("weight") ?: "?"} kg · 体脂 ${n("body_fat_rate") ?: "?"}% · BMI ${n("bmi") ?: "?"}"
            "vo2_max" -> "VO2 max ${n("vo2_max") ?: "?"}"
            "stress" -> "压力 ${n("stress") ?: "?"}"
            "sleep", "watch_night_sleep", "watch_daytime_sleep" -> "睡眠记录"
            else -> raw.take(300)
        }
    }

    private fun formatNumber(value: Double): String =
        if (value == Math.rint(value)) Math.round(value).toString()
        else String.format(Locale.US, "%.1f", value)

    private fun normalizeHeader(raw: String): String =
        raw.removePrefix("\uFEFF").trim().lowercase(Locale.US).replace("_", "")

    private fun countRows(file: File): Long {
        var count = 0L
        BufferedReader(file.reader(Charsets.UTF_8), 1 shl 20).use { reader ->
            var header = true
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                if (header) {
                    header = false
                    continue
                }
                count++
            }
        }
        return count
    }

    /**
     * Official copies wrap every line in an extra pair of quotes, so parse the
     * inner line when the outer form yields only one CSV field.
     */
    internal fun splitRow(raw: String): List<String> {
        val line = raw.removePrefix("\uFEFF").trimEnd('\r', '\n')
        if (line.isEmpty()) return emptyList()
        if (line.length >= 2 && line.first() == '"' && line.last() == '"') {
            val inner = parseCsvLine(line.substring(1, line.length - 1))
            if (inner.size >= 2) return inner
        }
        return parseCsvLine(line)
    }

    private fun parseCsvLine(line: String): List<String> {
        val fields = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    }
                    inQuotes = false
                    i++
                } else {
                    field.append(ch)
                    i++
                }
            } else {
                when (ch) {
                    '"' -> {
                        inQuotes = true
                        i++
                    }
                    ',' -> {
                        fields.add(field.toString())
                        field.setLength(0)
                        i++
                    }
                    else -> {
                        field.append(ch)
                        i++
                    }
                }
            }
        }
        if (inQuotes) throw IllegalArgumentException("未闭合的引号")
        fields.add(field.toString())
        return fields
    }

    private fun JsonObject.optNumber(name: String): Double? =
        get(name)?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isNumber
        }?.asDouble

    private fun JsonObject.optArray(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray
}
