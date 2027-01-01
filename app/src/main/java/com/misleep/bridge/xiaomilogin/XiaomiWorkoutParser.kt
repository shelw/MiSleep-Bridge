package com.misleep.bridge.xiaomilogin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.misleep.bridge.data.local.LocalSources
import com.misleep.bridge.data.local.LocalWorkout

data class WorkoutParseResult(
    val workouts: List<LocalWorkout>,
    val errors: List<String>
)

/**
 * Parser for the real sport summaries returned by
 * /app/v1/data/get_sport_records_by_time.
 *
 * Field aliases and the FDS eligibility rule follow the public Mi Fitness
 * parser in ilyasaftr/better-mi-fitness-sync (MIT, Copyright (c) 2026 Ilyasa
 * Fathur Rahman). See THIRD_PARTY_NOTICES.md at the repository root.
 *
 * It accepts the verified field names used by the CN cloud client:
 * start_time, end_time, duration, distance, calories, avg_hrm / max_hrm /
 * min_hrm, steps, avg_pace, avg_cadence, elevation fields, timezone, did,
 * proto_type and version. GPS bytes are fetched separately from FDS.
 */
object XiaomiWorkoutParser {

    fun parse(
        rows: List<XiaomiSportRecordRow>,
        source: String = LocalSources.XIAOMI_CLOUD,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): WorkoutParseResult {
        val errors = ArrayList<String>()
        val byStart = LinkedHashMap<Long, LocalWorkout>()
        for (row in rows) {
            val workout = parseOne(row, source, nowSec)
            if (workout == null) {
                errors += "运动记录字段不完整或时间非法"
                continue
            }
            val previous = byStart[workout.startTs]
            if (previous == null || prefer(workout, previous)) {
                byStart[workout.startTs] = workout
            }
        }
        return WorkoutParseResult(
            workouts = byStart.values.sortedBy { it.startTs },
            errors = errors
        )
    }

    private fun parseOne(
        row: XiaomiSportRecordRow,
        source: String,
        nowSec: Long
    ): LocalWorkout? {
        val obj = parseObject(row.valueJson) ?: return null
        val start = obj.epochField("start_time") ?: row.timeSec
        val duration = obj.long("duration") ?: 0L
        val end = obj.epochField("end_time")
            ?: (start + duration).takeIf { duration > 0L }
            ?: return null
        if (start < MIN_EPOCH_SEC || start > nowSec + 86400L) return null
        if (end <= start || end - start > MAX_WORKOUT_SECONDS) return null

        val sportType = obj.string("sport_type")
        val activity = row.category.takeIf { it.isNotBlank() }
            ?: row.key.takeIf { it.isNotBlank() && it != "sport" }
            ?: sportType?.takeIf { it.toIntOrNull() == null }
            ?: obj.string("type")
            ?: obj.string("sport_name")
            ?: "workout"
        val version = obj.int("version") ?: 0
        val protoType = obj.int("proto_type") ?: obj.int("sport_type")
        val did = obj.string("did")?.takeIf { it.isNotBlank() }
            ?: row.sid?.takeIf { it.isNotBlank() && !isPhoneStream(it) }
        val tz = obj.number("timezone")?.toInt()
        val gpsTime = obj.epochField("time") ?: start
        val maxHeight = obj.number("max_height")
        val minHeight = obj.number("min_height")
        val avgHeight = obj.number("avg_height")
        val canFetchFds = version > 0 && !did.isNullOrBlank() && protoType != null && tz != null
        return LocalWorkout(
            source = source,
            startTs = start,
            endTs = end,
            sportKey = obj.string("sport_type")?.takeIf { it.toIntOrNull() == null }
                ?: row.key,
            category = row.category,
            title = titleFor(row.key, row.category, activity),
            distanceMeters = obj.number("distance") ?: obj.number("corrected_distance"),
            // Real CN sport payloads carry `total_cal` (e.g. "total_cal":297);
            // some rows use `calories` / `calorie`. Keep all known aliases.
            caloriesKcal = obj.number("calories")
                ?: obj.number("total_cal")
                ?: obj.number("calorie"),
            avgHeartRate = obj.int("avg_hrm"),
            maxHeartRate = obj.int("max_hrm"),
            minHeartRate = obj.int("min_hrm"),
            steps = obj.int("steps") ?: obj.int("total_steps"),
            avgPaceSecPerKm = obj.number("avg_pace"),
            maxPaceSecPerKm = obj.number("max_pace"),
            minPaceSecPerKm = obj.number("min_pace"),
            avgCadenceSpm = obj.number("avg_cadence"),
            maxCadenceSpm = obj.number("max_cadence"),
            maxSpeedMps = obj.number("max_speed"),
            avgStrideCm = obj.number("avg_stride"),
            // Real CN sport payloads carry `rise_height` (m) directly; fall
            // back to max-min only when the explicit gain is missing.
            elevationGainM = obj.number("rise_height")?.takeIf { it >= 0.0 }
                ?: if (minHeight != null && maxHeight != null && maxHeight > minHeight && maxHeight != 0.0) {
                    maxHeight - minHeight
                } else {
                    obj.number("total_climb") ?: obj.number("elevation_gain")
                },
            maxElevationM = maxHeight?.takeIf { it != 0.0 },
            minElevationM = minHeight?.takeIf { it != 0.0 },
            avgElevationM = avgHeight?.takeIf { it != 0.0 },
            tzQuarters = tz,
            sid = did,
            rawJson = row.valueJson,
            fingerprint = FingerprintUtil.sha256(
                row.valueJson, row.key, row.category, row.sid.orEmpty()
            ),
            gpsDeviceSid = did.takeIf { canFetchFds },
            gpsTimestampSec = gpsTime.takeIf { canFetchFds },
            gpsTzQuarters = tz.takeIf { canFetchFds },
            gpsProtoType = protoType.takeIf { canFetchFds },
            canFetchFds = canFetchFds
        )
    }

    private fun prefer(candidate: LocalWorkout, previous: LocalWorkout): Boolean {
        val candidatePhone = isPhoneStream(candidate.sid)
        val previousPhone = isPhoneStream(previous.sid)
        if (candidatePhone != previousPhone) return !candidatePhone
        // Prefer the richer record when two devices recorded the same start.
        val candidateScore = listOf(
            candidate.avgHeartRate, candidate.distanceMeters?.toInt(),
            candidate.caloriesKcal?.toInt(), candidate.steps
        ).count { it != null }
        val previousScore = listOf(
            previous.avgHeartRate, previous.distanceMeters?.toInt(),
            previous.caloriesKcal?.toInt(), previous.steps
        ).count { it != null }
        return candidateScore >= previousScore
    }

    private fun titleFor(key: String, category: String, activity: String): String {
        val k = "$key $category $activity".lowercase()
        return when {
            k.contains("running") && k.contains("outdoor") -> "户外跑步"
            k.contains("running") || k.contains("run") -> "跑步"
            k.contains("walk") -> "步行"
            k.contains("cycl") || k.contains("bike") -> "骑行"
            k.contains("swim") -> "游泳"
            k.contains("badminton") -> "羽毛球"
            k.contains("basketball") -> "篮球"
            k.contains("football") || k.contains("soccer") -> "足球"
            k.contains("yoga") -> "瑜伽"
            k.contains("strength") || k.contains("weight") -> "力量训练"
            k.contains("hiking") -> "徒步"
            else -> activity.replace('_', ' ').ifBlank { key.replace('_', ' ') }.ifBlank { "运动" }
        }
    }

    private fun parseObject(text: String): JsonObject? = try {
        val element = JsonParser.parseString(text)
        if (element.isJsonObject) element.asJsonObject else null
    } catch (_: Throwable) {
        try {
            val inner = JsonParser.parseString(text).asString
            val element = JsonParser.parseString(inner)
            if (element.isJsonObject) element.asJsonObject else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun isPhoneStream(sid: String?): Boolean =
        sid?.startsWith("hlth.gen_") == true || sid?.startsWith("xiaomisports_app") == true

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.number(name: String): Double? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.toDoubleOrNull()

    private fun JsonObject.int(name: String): Int? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.let { text ->
            text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
        }

    private fun JsonObject.long(name: String): Long? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.let { text ->
            text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong()
        }

    private fun JsonObject.epochField(name: String): Long? {
        val raw = long(name) ?: return null
        return if (raw > MAX_EPOCH_SECONDS) raw / 1000L else raw
    }

    private const val MIN_EPOCH_SEC = 946_684_800L
    private const val MAX_EPOCH_SECONDS = 4_102_444_800L // 2100-01-01
    private const val MAX_WORKOUT_SECONDS = 24L * 3600L
}
