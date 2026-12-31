package com.misleep.bridge.importer

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedReader
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Cached, aggregated seven-day view over the already-decrypted Xiaomi export.
 *
 * The parser reads the raw CSV files read-only. It never updates Health Connect
 * and never copies the million-row source table into the cache: only small
 * daily aggregates, sleep sessions and sport summaries are stored locally.
 */
data class RecentSevenDaySummary(
    val version: Int = RECENT_DETAILS_VERSION,
    val sourceName: String,
    val importedAt: String,
    val generatedAt: String,
    val zoneId: String,
    val fromDate: String,
    val toDate: String,
    val fromEpochSec: Long,
    val toEpochExclusiveSec: Long,
    val days: List<RecentDaySummary>,
    val sleepSessions: List<RecentSleepSession>,
    val sports: List<RecentSportSession>,
    val warnings: List<String>
)

data class RecentDaySummary(
    val date: String,
    val heartRateAverage: Double? = null,
    val heartRateMin: Double? = null,
    val heartRateMax: Double? = null,
    val heartRateCount: Int = 0,
    val restingHeartRate: Double? = null,
    val heartRateHourly: List<Double?> = emptyList(),
    val steps: Int = 0,
    val distanceMeters: Double = 0.0,
    val caloriesKcal: Double = 0.0,
    val stepRows: Int = 0,
    val stepsHourly: List<Int> = emptyList(),
    val stressAverage: Double? = null,
    val stressMax: Double? = null,
    val stressCount: Int = 0,
    val stressHourly: List<Double?> = emptyList(),
    val spo2Average: Double? = null,
    val spo2Count: Int = 0,
    val weightKg: Double? = null,
    val temperatureC: Double? = null,
    val standCount: Int = 0,
    val mainSleepMinutes: Int = 0,
    val sleepDeepMinutes: Double = 0.0,
    val sleepLightMinutes: Double = 0.0,
    val sleepRemMinutes: Double = 0.0,
    val sleepAwakeMinutes: Double = 0.0,
    val sleepCount: Int = 0,
    val sportsCount: Int = 0
)

data class RecentSleepStage(
    val startSec: Long,
    val endSec: Long,
    val type: String
)

data class RecentSleepSession(
    val sessionId: String,
    val bedtimeSec: Long,
    val wakeUpSec: Long,
    val timezoneQuarters: Int,
    val deepMinutes: Double? = null,
    val lightMinutes: Double? = null,
    val remMinutes: Double? = null,
    val awakeMinutes: Double? = null,
    val avgHeartRate: Double? = null,
    val sleepScore: Double? = null,
    val sourceKey: String,
    val sid: String,
    val stages: List<RecentSleepStage> = emptyList()
)

data class RecentSportSession(
    val startSec: Long,
    val endSec: Long,
    val durationSec: Long,
    val distanceMeters: Double = 0.0,
    val caloriesKcal: Double = 0.0,
    val avgHeartRate: Double? = null,
    val maxHeartRate: Double? = null,
    val steps: Int = 0,
    val title: String,
    val category: String,
    val sourceKey: String,
    val sid: String,
    val timezoneQuarters: Int
)

data class RecentWindow(
    val zoneId: ZoneId,
    val fromDate: LocalDate,
    val toDate: LocalDate,
    val fromEpochSec: Long,
    val toEpochExclusiveSec: Long
)

const val RECENT_DETAILS_VERSION = 2

object XiaomiRecentDetailsStore {
    private const val FILE_NAME = "mi_recent7_details.json"
    private val gson: Gson = GsonBuilder().create()

    fun load(context: Context, summary: XiaomiImportSummary): RecentSevenDaySummary? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        val cached = runCatching {
            gson.fromJson(file.readText(), RecentSevenDaySummary::class.java)
        }.getOrNull() ?: return null
        val window = XiaomiRecentDetailsParser.window(summary)
        val from = window.fromDate.toString()
        val to = window.toDate.toString()
        if (cached.version != RECENT_DETAILS_VERSION ||
            cached.sourceName != summary.sourceName ||
            cached.importedAt != summary.importedAt ||
            cached.fromDate != from ||
            cached.toDate != to
        ) {
            return null
        }
        return cached
    }

    fun save(context: Context, summary: RecentSevenDaySummary) {
        File(context.filesDir, FILE_NAME).writeText(gson.toJson(summary))
    }

    fun clear(context: Context) {
        File(context.filesDir, FILE_NAME).delete()
    }
}

object XiaomiRecentDetailsParser {

    private val isoDate: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private const val MAX_SLEEP_REASONABLE_SECONDS = 36L * 3600L

    private data class StepRow(
        val sid: String,
        val timeSec: Long,
        val steps: Int,
        val distance: Double,
        val calories: Double
    )

    private data class RateRow(val sid: String, val timeSec: Long, val value: Double)

    private data class WeightRow(val sid: String, val timeSec: Long, val kg: Double)

    private data class SleepRow(
        val sid: String,
        val key: String,
        val updateSec: Long,
        val session: RecentSleepSession
    )

    private data class Accumulator(
        val date: LocalDate,
        val hrSum: Double = 0.0,
        val hrCount: Int = 0,
        val hrMin: Double? = null,
        val hrMax: Double? = null,
        val hrHourlySum: DoubleArray = DoubleArray(24),
        val hrHourlyCount: IntArray = IntArray(24),
        val stepTotal: Int = 0,
        val stepDistance: Double = 0.0,
        val stepCalories: Double = 0.0,
        val stepRows: Int = 0,
        val stepHourly: IntArray = IntArray(24),
        val stressSum: Double = 0.0,
        val stressCount: Int = 0,
        val stressMax: Double? = null,
        val stressHourlySum: DoubleArray = DoubleArray(24),
        val stressHourlyCount: IntArray = IntArray(24),
        val spo2Sum: Double = 0.0,
        val spo2Count: Int = 0,
        val standHours: MutableSet<Int> = LinkedHashSet(),
        val sportsCount: Int = 0
    ) {
        fun hrAverage(): Double? = if (hrCount == 0) null else hrSum / hrCount
        fun stressAverage(): Double? = if (stressCount == 0) null else stressSum / stressCount
        fun spo2Average(): Double? = if (spo2Count == 0) null else spo2Sum / spo2Count
        fun hrHourly(): List<Double?> =
            (0..23).map { if (hrHourlyCount[it] == 0) null else hrHourlySum[it] / hrHourlyCount[it] }
        fun stressHourly(): List<Double?> =
            (0..23).map { if (stressHourlyCount[it] == 0) null else stressHourlySum[it] / stressHourlyCount[it] }
    }

    /**
     * The seven-day window ends on the latest data date in the export (not
     * necessarily today), so an export made yesterday does not become empty.
     */
    fun window(summary: XiaomiImportSummary, zoneOverride: ZoneId? = null): RecentWindow {
        val zone = zoneOverride ?: ZoneId.systemDefault()
        val latest = summary.dataEndSec
            ?: summary.sleepSessions.map { it.wakeUpSec }.maxOrNull()
            ?: summary.keyStats.mapNotNull { it.latestTimeSec }.maxOrNull()
            ?: Instant.now().epochSecond
        val anchor = Instant.ofEpochSecond(latest).atZone(zone).toLocalDate()
        val from = anchor.minusDays(6)
        return RecentWindow(
            zoneId = zone,
            fromDate = from,
            toDate = anchor,
            fromEpochSec = from.atStartOfDay(zone).toEpochSecond(),
            toEpochExclusiveSec = anchor.plusDays(1).atStartOfDay(zone).toEpochSecond()
        )
    }

    fun parse(
        context: Context,
        summary: XiaomiImportSummary,
        zoneOverride: ZoneId? = null
    ): RecentSevenDaySummary {
        val zone = zoneOverride ?: ZoneId.systemDefault()
        val window = window(summary, zone)
        val dir = resolveExportDirectory(context, summary)
        val main = findFile(dir, summary.mainFitnessFile)
            ?: dir.walkTopDown().firstOrNull { it.isFile && it.name.endsWith("hlth_center_fitness_data.csv") }
            ?: error("未找到小米运动健康主表 CSV")

        val steps = ArrayList<StepRow>()
        val calorieRows = ArrayList<RateRow>()
        val heartRates = ArrayList<RateRow>()
        val stress = ArrayList<RateRow>()
        val spo2 = ArrayList<RateRow>()
        val weights = ArrayList<WeightRow>()
        val resting = ArrayList<RateRow>()
        val stand = ArrayList<RateRow>()
        val temperature = ArrayList<RateRow>()
        val sleepRows = ArrayList<SleepRow>()

        readRows(main) { key, sid, time, update, valueText ->
            if (time < window.fromEpochSec || time >= window.toEpochExclusiveSec) return@readRows
            val json = parseObject(valueText) ?: return@readRows
            when (key) {
                "steps" -> {
                    val n = json.optNumber("steps") ?: return@readRows
                    steps += StepRow(
                        sid = sid,
                        timeSec = time,
                        steps = max(0, n.roundToInt()),
                        distance = json.optNumber("distance") ?: 0.0,
                        calories = json.optNumber("calories")
                            ?: json.optNumber("total_cal")
                            ?: 0.0
                    )
                }
                "calories", "calorie" -> {
                    // Dedicated calorie stream present in the real export.
                    // Used only when steps rows carry no calorie field.
                    val v = json.optNumber("calories")
                        ?: json.optNumber("calorie")
                        ?: json.optNumber("value")
                        ?: return@readRows
                    if (v >= 0.0) calorieRows += RateRow(sid, time, v)
                }
                "heart_rate", "single_heart_rate" -> {
                    val bpm = json.optNumber("bpm") ?: json.optNumber("hr") ?: return@readRows
                    if (bpm in 20.0..260.0) heartRates += RateRow(sid, time, bpm)
                }
                "resting_heart_rate" -> {
                    val bpm = json.optNumber("bpm") ?: return@readRows
                    resting += RateRow(sid, time, bpm)
                }
                "stress" -> {
                    val v = json.optNumber("stress") ?: return@readRows
                    stress += RateRow(sid, time, v)
                }
                "spo2", "single_spo2" -> {
                    val v = json.optNumber("spo2") ?: return@readRows
                    if (v in 50.0..100.0) spo2 += RateRow(sid, time, v)
                }
                "weight" -> {
                    val v = json.optNumber("weight") ?: return@readRows
                    weights += WeightRow(sid, time, v)
                }
                "temperature", "body_temperature" -> {
                    val v = json.optNumber("temperature")
                        ?: json.optNumber("body_temperature")
                        ?: json.optNumber("temp")
                        ?: return@readRows
                    temperature += RateRow(sid, time, v)
                }
                "valid_stand" -> stand += RateRow(sid, time, 1.0)
                "sleep", "watch_night_sleep", "watch_daytime_sleep" -> {
                    for (session in parseSleepSegments(json, key, sid, update, time)) {
                        if (session.wakeUpSec in window.fromEpochSec until window.toEpochExclusiveSec) {
                            sleepRows += SleepRow(sid, key, update, session)
                        }
                    }
                }
            }
        }

        val sports = parseSports(dir, window, zone)
        val sleep = dedupeOverlappingSleep(
            dedupeSleep(
                selectNonMirrorPerDay(
                    sleepRows,
                    zone,
                    dayOf = { it.session.wakeUpSec },
                    sidOf = { it.sid }
                )
            ).map { it.session }
        ).sortedByDescending { it.wakeUpSec }

        val stepsByDay = groupByDay(selectNonMirrorPerDay(steps, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val caloriesByDay = groupByDay(selectNonMirrorPerDay(calorieRows, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val hrByDay = groupByDay(selectNonMirrorPerDay(heartRates, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val stressByDay = groupByDay(selectNonMirrorPerDay(stress, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val spo2ByDay = groupByDay(selectNonMirrorPerDay(spo2, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val weightByDay = groupByDay(selectNonMirrorPerDay(weights, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val restingByDay = groupByDay(selectNonMirrorPerDay(resting, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val standByDay = groupByDay(selectNonMirrorPerDay(stand, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val temperatureByDay = groupByDay(selectNonMirrorPerDay(temperature, zone, { it.timeSec }, { it.sid }), zone, { it.timeSec })
        val sportsByDay = groupByDay(sports, zone, { it.startSec })
        val sleepByDay = groupByDay(sleep, zone, { it.wakeUpSec })

        val warnings = ArrayList<String>()
        val mirrorRows = steps.count { isMirrorSid(it.sid) } +
            heartRates.count { isMirrorSid(it.sid) } +
            stress.count { isMirrorSid(it.sid) } +
            spo2.count { isMirrorSid(it.sid) } +
            weights.count { isMirrorSid(it.sid) } +
            resting.count { isMirrorSid(it.sid) } +
            stand.count { isMirrorSid(it.sid) } +
            temperature.count { isMirrorSid(it.sid) } +
            sleepRows.count { isMirrorSid(it.sid) }
        if (mirrorRows > 0) {
            warnings += "检测到 $mirrorRows 条 hlth.gen_* 手机镜像记录；同一天有手表记录时优先使用手表记录，避免重复统计"
        }
        val days = ArrayList<RecentDaySummary>(7)
        for (i in 0..6) {
            val date = window.fromDate.plusDays(i.toLong())
            val daySteps = dedupeStepsByTime(stepsByDay[date].orEmpty())
            val dayCalories = dedupeRatesByTime(caloriesByDay[date].orEmpty())
            val dayHr = dedupeRatesByTime(hrByDay[date].orEmpty())
            val dayStress = dedupeRatesByTime(stressByDay[date].orEmpty())
            val daySpo2 = dedupeRatesByTime(spo2ByDay[date].orEmpty())
            val dayResting = dedupeRatesByTime(restingByDay[date].orEmpty())
            val dayWeights = dedupeWeightsByTime(weightByDay[date].orEmpty())
            val dayStand = dedupeRatesByTime(standByDay[date].orEmpty())
            val dayTemp = dedupeRatesByTime(temperatureByDay[date].orEmpty())
            val daySleep = sleepByDay[date].orEmpty()

            val acc = Accumulator(date)
            val stepTotal = daySteps.sumOf { it.steps }
            val stepDist = daySteps.sumOf { it.distance }
            val stepCal = daySteps.sumOf { it.calories }.let { fromSteps ->
                if (fromSteps > 0.0) fromSteps else dayCalories.sumOf { it.value }
            }
            for (row in daySteps) {
                acc.stepHourly[localDateTime(row.timeSec, zone).hour] += row.steps
            }
            for (row in dayHr) {
                acc.hrHourlySum[localDateTime(row.timeSec, zone).hour] += row.value
                acc.hrHourlyCount[localDateTime(row.timeSec, zone).hour]++
            }
            for (row in dayStress) {
                acc.stressHourlySum[localDateTime(row.timeSec, zone).hour] += row.value
                acc.stressHourlyCount[localDateTime(row.timeSec, zone).hour]++
            }
            for (row in dayStand) {
                acc.standHours += localDateTime(row.timeSec, zone).hour
            }
            val hrSum = dayHr.sumOf { it.value }
            val hrMin = dayHr.minOfOrNull { it.value }
            val hrMax = dayHr.maxOfOrNull { it.value }
            val stressSum = dayStress.sumOf { it.value }
            val stressMax = dayStress.maxOfOrNull { it.value }
            val spo2Sum = daySpo2.sumOf { it.value }
            val mainSleep = daySleep.maxByOrNull { it.wakeUpSec - it.bedtimeSec }

            days += RecentDaySummary(
                date = date.format(isoDate),
                heartRateAverage = if (dayHr.isEmpty()) null else hrSum / dayHr.size,
                heartRateMin = hrMin,
                heartRateMax = hrMax,
                heartRateCount = dayHr.size,
                restingHeartRate = dayResting.maxByOrNull { it.timeSec }?.value,
                heartRateHourly = (0..23).map { hour ->
                    val c = acc.hrHourlyCount[hour]
                    if (c == 0) null else acc.hrHourlySum[hour] / c
                },
                steps = stepTotal,
                distanceMeters = stepDist,
                caloriesKcal = stepCal,
                stepRows = daySteps.size,
                stepsHourly = acc.stepHourly.toList(),
                stressAverage = if (dayStress.isEmpty()) null else stressSum / dayStress.size,
                stressMax = stressMax,
                stressCount = dayStress.size,
                stressHourly = (0..23).map { hour ->
                    val c = acc.stressHourlyCount[hour]
                    if (c == 0) null else acc.stressHourlySum[hour] / c
                },
                spo2Average = if (daySpo2.isEmpty()) null else spo2Sum / daySpo2.size,
                spo2Count = daySpo2.size,
                weightKg = dayWeights.maxByOrNull { it.timeSec }?.kg,
                temperatureC = dayTemp.maxByOrNull { it.timeSec }?.value,
                standCount = acc.standHours.size,
                mainSleepMinutes = mainSleep?.let {
                    ((it.wakeUpSec - it.bedtimeSec).coerceAtLeast(0) / 60).toInt()
                } ?: 0,
                sleepDeepMinutes = daySleep.sumOf { it.deepMinutes ?: 0.0 },
                sleepLightMinutes = daySleep.sumOf { it.lightMinutes ?: 0.0 },
                sleepRemMinutes = daySleep.sumOf { it.remMinutes ?: 0.0 },
                sleepAwakeMinutes = daySleep.sumOf { it.awakeMinutes ?: 0.0 },
                sleepCount = daySleep.size,
                sportsCount = sportsByDay[date].orEmpty().size
            )
        }

        if (spo2ByDay.values.flatten().isEmpty()) warnings += "最近 7 天导出没有血氧记录，页面保留空状态，不估算"
        if (temperatureByDay.values.flatten().isEmpty()) warnings += "最近 7 天导出没有体温记录，页面保留空状态，不估算"
        warnings += "睡眠按醒来日期分组；同一天多段睡眠全部保留，概览中的睡眠时长取当天最长一段"
        warnings += "步数、心率、压力优先使用非 hlth.gen_* 记录；缺失血氧/体温时不显示虚构数值"

        return RecentSevenDaySummary(
            sourceName = summary.sourceName,
            importedAt = summary.importedAt,
            generatedAt = Instant.now().toString(),
            zoneId = zone.id,
            fromDate = window.fromDate.format(isoDate),
            toDate = window.toDate.format(isoDate),
            fromEpochSec = window.fromEpochSec,
            toEpochExclusiveSec = window.toEpochExclusiveSec,
            days = days,
            sleepSessions = sleep,
            sports = sports,
            warnings = warnings
        )
    }

    private fun resolveExportDirectory(context: Context, summary: XiaomiImportSummary): File {
        val fromSummary = File(summary.exportDirectory)
        if (fromSummary.exists() && fromSummary.isDirectory) return fromSummary
        val current = File(context.filesDir, "mi_exports/current")
        if (current.exists()) return current
        error("小米导出目录不存在，请重新导入加密 ZIP")
    }

    private fun findFile(dir: File, name: String?): File? {
        if (!name.isNullOrBlank()) {
            val exact = File(dir, name)
            if (exact.exists()) return exact
        }
        return null
    }

    private fun readRows(
        file: File,
        onRow: (
            key: String,
            sid: String,
            time: Long,
            update: Long,
            valueText: String
        ) -> Unit
    ) {
        BufferedReader(file.reader(Charsets.UTF_8), 1 shl 20).use { reader ->
            var header: List<String>? = null
            var sidIdx = -1
            var keyIdx = -1
            var timeIdx = -1
            var valueIdx = -1
            var updateIdx = -1
            while (true) {
                val raw = reader.readLine() ?: break
                if (raw.isBlank()) continue
                val fields = try {
                    XiaomiFitnessCsvParser.splitRow(raw)
                } catch (_: Throwable) {
                    continue
                }
                if (header == null) {
                    header = fields.map { normalize(it) }
                    sidIdx = header.indexOf("sid")
                    keyIdx = header.indexOf("key")
                    timeIdx = header.indexOf("time")
                    valueIdx = header.indexOf("value")
                    updateIdx = header.indexOf("updatetime").let {
                        if (it >= 0) it else header.indexOf("uptimedata")
                    }
                    if (keyIdx < 0 || timeIdx < 0 || valueIdx < 0) {
                        error("CSV 表头无法识别: $header")
                    }
                    continue
                }
                if (fields.size <= maxOf(keyIdx, timeIdx, valueIdx)) continue
                val key = fields[keyIdx].trim()
                if (key.isEmpty()) continue
                val time = fields[timeIdx].trim().toLongOrNull() ?: continue
                val sid = if (sidIdx >= 0 && fields.size > sidIdx) fields[sidIdx].trim() else ""
                val update = if (updateIdx >= 0 && fields.size > updateIdx) {
                    fields[updateIdx].trim().toLongOrNull() ?: 0L
                } else 0L
                val valueText = fields[valueIdx].trim()
                onRow(key, sid, time, update, valueText)
            }
        }
    }

    private data class SportCsvRow(
        val sid: String,
        val key: String,
        val start: Long,
        val category: String,
        val value: String
    )

    private fun parseSports(dir: File, window: RecentWindow, zone: ZoneId): List<RecentSportSession> {
        val file = dir.walkTopDown().firstOrNull {
            it.isFile && it.name.endsWith("hlth_center_sport_record.csv")
        } ?: return emptyList()
        val rows = ArrayList<SportCsvRow>()
        BufferedReader(file.reader(Charsets.UTF_8), 1 shl 20).use { reader ->
            var header: List<String>? = null
            var sidIdx = -1
            var keyIdx = -1
            var timeIdx = -1
            var catIdx = -1
            var valIdx = -1
            while (true) {
                val raw = reader.readLine() ?: break
                if (raw.isBlank()) continue
                val fields = try {
                    XiaomiFitnessCsvParser.splitRow(raw)
                } catch (_: Throwable) {
                    continue
                }
                if (header == null) {
                    header = fields.map { normalize(it) }
                    sidIdx = header.indexOf("sid")
                    keyIdx = header.indexOf("key")
                    timeIdx = header.indexOf("time")
                    catIdx = header.indexOf("category")
                    valIdx = header.indexOf("value")
                    if (keyIdx < 0 || timeIdx < 0 || valIdx < 0) return emptyList()
                    continue
                }
                if (fields.size <= maxOf(keyIdx, timeIdx, valIdx)) continue
                val time = fields[timeIdx].trim().toLongOrNull() ?: continue
                if (time < window.fromEpochSec || time >= window.toEpochExclusiveSec) continue
                rows += SportCsvRow(
                    sid = if (sidIdx >= 0 && fields.size > sidIdx) fields[sidIdx].trim() else "",
                    key = fields[keyIdx].trim(),
                    start = time,
                    category = if (catIdx >= 0 && fields.size > catIdx) fields[catIdx].trim() else "",
                    value = fields[valIdx].trim()
                )
            }
        }
        val nonMirror = rows.filter { !isMirrorSid(it.sid) }
        val selected = if (nonMirror.isNotEmpty()) nonMirror else rows
        return selected.mapNotNull { row ->
            val json = parseObject(row.value) ?: return@mapNotNull null
            val start = json.optNumber("start_time")?.toLong() ?: row.start
            val end = json.optNumber("end_time")?.toLong()
                ?: (start + (json.optNumber("duration")?.toLong() ?: 0L))
            val duration = json.optNumber("duration")?.toLong() ?: (end - start)
            if (end <= start) return@mapNotNull null
            RecentSportSession(
                startSec = start,
                endSec = end,
                durationSec = duration.coerceAtLeast(0),
                distanceMeters = json.optNumber("distance") ?: 0.0,
                // Real sport_record.csv rows carry `total_cal`; accept both.
                caloriesKcal = json.optNumber("calories")
                    ?: json.optNumber("total_cal")
                    ?: json.optNumber("calorie")
                    ?: 0.0,
                avgHeartRate = json.optNumber("avg_hrm"),
                maxHeartRate = json.optNumber("max_hrm"),
                steps = (json.optNumber("steps") ?: 0.0).roundToInt(),
                title = sportTitle(row.key, row.category),
                category = row.category,
                sourceKey = row.key,
                sid = row.sid,
                timezoneQuarters = json.optNumber("timezone")?.toInt() ?: 32
            )
        }.sortedByDescending { it.startSec }
    }

    private fun sportTitle(key: String, category: String): String {
        val k = key.lowercase()
        return when {
            k.contains("running") && (k.contains("outdoor") || category == "running") -> "户外跑步"
            k.contains("running") -> "跑步"
            k.contains("walk") -> "步行"
            k.contains("cycl") || k.contains("bike") -> "骑行"
            k.contains("badminton") -> "羽毛球"
            k.contains("swim") -> "游泳"
            k.contains("basketball") -> "篮球"
            k.contains("football") || k.contains("soccer") -> "足球"
            k.contains("yoga") -> "瑜伽"
            k.contains("strength") -> "力量训练"
            category.isNotBlank() -> category.replace('_', ' ')
            key.isNotBlank() -> key.replace('_', ' ')
            else -> "运动"
        }
    }

    private fun parseSleepSegments(
        root: JsonObject,
        key: String,
        sid: String,
        updateSec: Long,
        rowTime: Long
    ): List<RecentSleepSession> {
        val segments = root.optArray("segment_details")
            ?.mapNotNull { it.takeIf { el -> el.isJsonObject }?.asJsonObject }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(root)
        val out = ArrayList<RecentSleepSession>()
        for (segment in segments) {
            val bedtime = segment.optNumber("bedtime")?.toLong() ?: continue
            val wake = segment.optNumber("wake_up_time")?.toLong()
                ?: segment.optNumber("device_wake_up_time")?.toLong()
                ?: rowTime
            if (wake <= bedtime || wake - bedtime > MAX_SLEEP_REASONABLE_SECONDS) continue
            val stages = segment.optArray("items")?.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val item = el.asJsonObject
                val start = item.optNumber("start_time")?.toLong() ?: return@mapNotNull null
                val end = item.optNumber("end_time")?.toLong() ?: return@mapNotNull null
                val state = item.optNumber("state")?.toInt() ?: return@mapNotNull null
                if (end <= start) null else RecentSleepStage(start, end, stageType(state))
            }?.sortedBy { it.startSec } ?: emptyList()
            val deepStage = stages.filter { it.type == "DEEP" }.sumOf { it.endSec - it.startSec } / 60.0
            val lightStage = stages.filter { it.type == "LIGHT" }.sumOf { it.endSec - it.startSec } / 60.0
            val remStage = stages.filter { it.type == "REM" }.sumOf { it.endSec - it.startSec } / 60.0
            val awakeStage = stages.filter { it.type == "AWAKE" }.sumOf { it.endSec - it.startSec } / 60.0
            out += RecentSleepSession(
                sessionId = "$sid|$key|$bedtime|$wake|$updateSec",
                bedtimeSec = bedtime,
                wakeUpSec = wake,
                timezoneQuarters = segment.optNumber("timezone")?.toInt() ?: 32,
                deepMinutes = segment.optNumber("sleep_deep_duration") ?: deepStage,
                lightMinutes = segment.optNumber("sleep_light_duration") ?: lightStage,
                remMinutes = segment.optNumber("sleep_rem_duration") ?: remStage,
                awakeMinutes = segment.optNumber("sleep_awake_duration") ?: awakeStage,
                avgHeartRate = segment.optNumber("avg_hr"),
                sleepScore = segment.optNumber("sleep_score"),
                sourceKey = key,
                sid = sid,
                stages = stages
            )
        }
        return out
    }

    private fun stageType(state: Int): String = when (state) {
        2 -> "DEEP"
        3 -> "LIGHT"
        4 -> "REM"
        5 -> "AWAKE"
        6 -> "SLEEPING"
        else -> "STATE_$state"
    }

    private fun dedupeSleep(rows: List<SleepRow>): List<SleepRow> {
        val byKey = LinkedHashMap<String, SleepRow>()
        for (row in rows.sortedBy { it.updateSec }) {
            val key = "${row.session.bedtimeSec}|${row.session.wakeUpSec}|${row.session.timezoneQuarters}|${row.sid}"
            byKey[key] = row
        }
        return byKey.values.toList()
    }

    /**
     * One night can be reported by several SIDs (watch + phone mirror + app)
     * with almost identical intervals. Keep the richest session when two
     * sessions overlap by more than half of the shorter one; never delete
     * anything from the source, this only affects the aggregated view.
     */
    private fun dedupeOverlappingSleep(sessions: List<RecentSleepSession>): List<RecentSleepSession> {
        val ordered = sessions.sortedWith(
            compareByDescending<RecentSleepSession> { if (it.stages.isNotEmpty()) 1 else 0 }
                .thenByDescending { it.wakeUpSec - it.bedtimeSec }
        )
        val kept = ArrayList<RecentSleepSession>(ordered.size)
        for (session in ordered) {
            val duplicate = kept.any { existing -> overlapRatio(existing, session) > 0.5 }
            if (!duplicate) kept.add(session)
        }
        return kept
    }

    private fun overlapRatio(a: RecentSleepSession, b: RecentSleepSession): Double {
        val overlap = minOf(a.wakeUpSec, b.wakeUpSec) - maxOf(a.bedtimeSec, b.bedtimeSec)
        if (overlap <= 0) return 0.0
        val shorter = minOf(a.wakeUpSec - a.bedtimeSec, b.wakeUpSec - b.bedtimeSec)
        return if (shorter <= 0L) 0.0 else overlap.toDouble() / shorter.toDouble()
    }

    private inline fun <T> selectNonMirrorPerDay(
        rows: List<T>,
        zone: ZoneId,
        dayOf: (T) -> Long,
        sidOf: (T) -> String
    ): List<T> {
        val byDay = rows.groupBy { localDateTime(dayOf(it), zone).toLocalDate() }
        val out = ArrayList<T>()
        for ((_, dayRows) in byDay) {
            val nonMirror = dayRows.filter { !isMirrorSid(sidOf(it)) }
            out += if (nonMirror.isNotEmpty()) nonMirror else dayRows
        }
        return out
    }

    private inline fun <T> groupByDay(
        rows: List<T>,
        zone: ZoneId,
        timeOf: (T) -> Long
    ): Map<LocalDate, List<T>> =
        rows.groupBy { localDateTime(timeOf(it), zone).toLocalDate() }

    private fun dedupeStepsByTime(rows: List<StepRow>): List<StepRow> {
        // The source can contain the same minute in multiple streams; retain
        // one value per timestamp after mirror filtering.
        val map = LinkedHashMap<Long, StepRow>()
        for (row in rows) if (!map.containsKey(row.timeSec)) map[row.timeSec] = row
        return map.values.toList()
    }

    private fun dedupeRatesByTime(rows: List<RateRow>): List<RateRow> {
        val map = LinkedHashMap<Long, RateRow>()
        for (row in rows) if (!map.containsKey(row.timeSec)) map[row.timeSec] = row
        return map.values.toList()
    }

    private fun dedupeWeightsByTime(rows: List<WeightRow>): List<WeightRow> {
        val map = LinkedHashMap<Long, WeightRow>()
        for (row in rows) if (!map.containsKey(row.timeSec)) map[row.timeSec] = row
        return map.values.toList()
    }

    private fun isMirrorSid(sid: String): Boolean =
        sid.startsWith("hlth.gen_") || sid.startsWith("xiaomisports_app")

    private fun normalize(raw: String): String =
        raw.removePrefix("\uFEFF").trim().lowercase()

    private fun parseObject(raw: String): JsonObject? = try {
        val parsed = JsonParser.parseString(raw)
        if (parsed.isJsonObject) parsed.asJsonObject else null
    } catch (_: Throwable) {
        null
    }

    private fun JsonObject.optNumber(name: String): Double? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble

    private fun JsonObject.optArray(name: String) =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun localDateTime(epochSec: Long, zone: ZoneId): ZonedDateTime =
        Instant.ofEpochSecond(epochSec).atZone(zone)
}
