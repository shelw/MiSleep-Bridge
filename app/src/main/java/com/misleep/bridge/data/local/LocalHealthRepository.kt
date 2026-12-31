package com.misleep.bridge.data.local

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.time.Instant

/**
 * Local-first reads/writes for cloud heart-rate and workout records.
 *
 * Every upsert keeps the original Xiaomi JSON. A fingerprint change is treated
 * as a revision, never as a silent overwrite of the old evidence: the updated
 * row grows revised=1 while raw_json and all parsed fields remain available.
 */
class LocalHealthRepository(context: Context) {

    private val appContext = context.applicationContext
    private val helper = LocalHealthDatabase.getInstance(appContext)

    fun databaseFile(): File = appContext.getDatabasePath("misleep_local.db")

    fun upsertHeartRates(samples: List<LocalHeartRateSample>, fetchedAt: Long = nowMs()): UpsertStats {
        if (samples.isEmpty()) return UpsertStats()
        val db = helper.writableDatabase
        var stats = UpsertStats()
        db.beginTransaction()
        try {
            for (sample in samples) {
                val existing = db.query(
                    "heart_rate_samples",
                    arrayOf("fingerprint"),
                    "source=? AND ts=?",
                    arrayOf(sample.source, sample.ts.toString()),
                    null, null, null
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
                if (existing == null) {
                    val values = ContentValues().apply {
                        put("source", sample.source)
                        put("ts", sample.ts)
                        put("bpm", sample.bpm)
                        put("sid", sample.sid)
                        put("tz_quarters", sample.tzQuarters)
                        put("update_time", sample.updateTime)
                        put("raw_json", sample.rawJson)
                        put("fingerprint", sample.fingerprint)
                        put("fetched_at", fetchedAt)
                        put("revised", 0)
                        put("phone", if (sample.phone) 1 else 0)
                    }
                    db.insertOrThrow("heart_rate_samples", null, values)
                    stats = stats.copy(inserted = stats.inserted + 1)
                } else if (existing == sample.fingerprint) {
                    stats = stats.copy(duplicates = stats.duplicates + 1)
                } else {
                    val values = ContentValues().apply {
                        put("bpm", sample.bpm)
                        put("sid", sample.sid)
                        put("tz_quarters", sample.tzQuarters)
                        put("update_time", sample.updateTime)
                        put("raw_json", sample.rawJson)
                        put("fingerprint", sample.fingerprint)
                        put("fetched_at", fetchedAt)
                        put("revised", 1)
                        put("phone", if (sample.phone) 1 else 0)
                    }
                    db.update(
                        "heart_rate_samples", values, "source=? AND ts=?",
                        arrayOf(sample.source, sample.ts.toString())
                    )
                    stats = stats.copy(
                        updated = stats.updated + 1,
                        revised = stats.revised + 1
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return stats
    }

    /**
     * Fast bulk path for large ZIP imports. New rows use INSERT OR IGNORE
     * instead of a SELECT first; only a conflicting row triggers a read of
     * the existing fingerprint and, when different, a revision update.
     */
    fun upsertHeartRatesFast(
        samples: List<LocalHeartRateSample>,
        fetchedAt: Long = nowMs()
    ): UpsertStats {
        if (samples.isEmpty()) return UpsertStats()
        val db = helper.writableDatabase
        var stats = UpsertStats()
        db.beginTransaction()
        try {
            for (sample in samples) {
                val values = ContentValues().apply {
                    put("source", sample.source)
                    put("ts", sample.ts)
                    put("bpm", sample.bpm)
                    put("sid", sample.sid)
                    put("tz_quarters", sample.tzQuarters)
                    put("update_time", sample.updateTime)
                    put("raw_json", sample.rawJson)
                    put("fingerprint", sample.fingerprint)
                    put("fetched_at", fetchedAt)
                    put("revised", 0)
                    put("phone", if (sample.phone) 1 else 0)
                }
                val rowId = db.insertWithOnConflict(
                    "heart_rate_samples", null, values, SQLiteDatabase.CONFLICT_IGNORE
                )
                if (rowId != -1L) {
                    stats = stats.copy(inserted = stats.inserted + 1)
                    continue
                }
                val existing = db.query(
                    "heart_rate_samples",
                    arrayOf("fingerprint"),
                    "source=? AND ts=?",
                    arrayOf(sample.source, sample.ts.toString()),
                    null, null, null
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
                if (existing == sample.fingerprint) {
                    stats = stats.copy(duplicates = stats.duplicates + 1)
                } else {
                    val update = ContentValues().apply {
                        put("bpm", sample.bpm)
                        put("sid", sample.sid)
                        put("tz_quarters", sample.tzQuarters)
                        put("update_time", sample.updateTime)
                        put("raw_json", sample.rawJson)
                        put("fingerprint", sample.fingerprint)
                        put("fetched_at", fetchedAt)
                        put("revised", 1)
                        put("phone", if (sample.phone) 1 else 0)
                    }
                    db.update(
                        "heart_rate_samples", update, "source=? AND ts=?",
                        arrayOf(sample.source, sample.ts.toString())
                    )
                    stats = stats.copy(updated = stats.updated + 1, revised = stats.revised + 1)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return stats
    }

    fun upsertWorkouts(workouts: List<LocalWorkout>, fetchedAt: Long = nowMs()): UpsertStats {
        if (workouts.isEmpty()) return UpsertStats()
        val db = helper.writableDatabase
        var stats = UpsertStats()
        db.beginTransaction()
        try {
            for (workout in workouts) {
                val existing = db.query(
                    "workouts",
                    arrayOf("fingerprint", "route_status"),
                    "source=? AND start_ts=?",
                    arrayOf(workout.source, workout.startTs.toString()),
                    null, null, null
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) to cursor.getString(1) else null
                }
                if (existing == null) {
                    val values = workoutValues(workout).apply {
                        put("fetched_at", fetchedAt)
                        put("revised", 0)
                        put("route_status", if (workout.canFetchFds) "pending" else "none")
                    }
                    db.insertOrThrow("workouts", null, values)
                    stats = stats.copy(inserted = stats.inserted + 1)
                } else if (existing.first == workout.fingerprint) {
                    stats = stats.copy(duplicates = stats.duplicates + 1)
                } else {
                    val values = workoutValues(workout).apply {
                        put("fetched_at", fetchedAt)
                        put("revised", 1)
                        if (workout.canFetchFds) {
                            put("route_status", "pending")
                            put("route_error", null as String?)
                        } else {
                            put("route_status", "none")
                        }
                    }
                    db.update(
                        "workouts", values, "source=? AND start_ts=?",
                        arrayOf(workout.source, workout.startTs.toString())
                    )
                    stats = stats.copy(
                        updated = stats.updated + 1,
                        revised = stats.revised + 1
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return stats
    }

    fun latestHeartRate(source: String? = null): LocalHeartRatePoint? {
        val db = helper.readableDatabase
        val where = if (source == null) null else "source=?"
        val args = if (source == null) null else arrayOf(source)
        return db.query(
            "heart_rate_samples",
            arrayOf("ts", "bpm", "source", "sid", "update_time", "raw_json"),
            where, args, null, null, "ts DESC", "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            LocalHeartRatePoint(
                ts = cursor.getLong(0),
                bpm = cursor.getInt(1),
                source = cursor.getString(2),
                sid = cursor.getString(3),
                updateTime = cursor.getNullableLong(4),
                rawJson = cursor.getString(5)
            )
        }
    }

    fun heartRateSeries(fromTs: Long, toTs: Long, maxPoints: Int = 120): List<LocalHeartRatePoint> {
        if (toTs <= fromTs || maxPoints <= 0) return emptyList()
        val db = helper.readableDatabase
        val points = ArrayList<LocalHeartRatePoint>()
        db.query(
            "heart_rate_samples",
            arrayOf("ts", "bpm", "source", "sid", "update_time", "raw_json"),
            "ts>=? AND ts<=?",
            arrayOf(fromTs.toString(), toTs.toString()),
            null, null, "ts ASC", "20000"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                points += LocalHeartRatePoint(
                    ts = cursor.getLong(0),
                    bpm = cursor.getInt(1),
                    source = cursor.getString(2),
                    sid = cursor.getString(3),
                    updateTime = cursor.getNullableLong(4),
                    rawJson = cursor.getString(5)
                )
            }
        }
        if (points.size <= maxPoints) return points
        // Keep first/last and an even sample in between; never synthesize a
        // missing value. The chart can therefore show the real trend shape.
        val step = (points.size - 1).toDouble() / (maxPoints - 1).toDouble()
        return (0 until maxPoints).map { index ->
            points[(index * step).toInt().coerceIn(0, points.lastIndex)]
        }
    }

    fun recentWorkouts(limit: Int = 60): List<LocalWorkout> {
        val out = ArrayList<LocalWorkout>()
        helper.readableDatabase.query(
            "workouts", null, null, null, null, null, "start_ts DESC", limit.toString()
        ).use { cursor ->
            while (cursor.moveToNext()) out += readWorkout(cursor)
        }
        return out
    }

    fun routePoints(source: String, startTs: Long): List<LocalRoutePoint> {
        val out = ArrayList<LocalRoutePoint>()
        helper.readableDatabase.query(
            "workout_route_points",
            arrayOf(
                "seq", "time_sec", "latitude", "longitude", "altitude",
                "accuracy", "speed", "gps_source"
            ),
            "source=? AND start_ts=?",
            arrayOf(source, startTs.toString()),
            null, null, "seq ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += LocalRoutePoint(
                    seq = cursor.getInt(0),
                    timeSec = cursor.getLong(1),
                    latitude = cursor.getDouble(2),
                    longitude = cursor.getDouble(3),
                    altitudeMeters = cursor.getNullableDouble(4),
                    horizontalAccuracyMeters = cursor.getNullableDouble(5),
                    speedMps = cursor.getNullableDouble(6),
                    gpsSource = cursor.getNullableInt(7)
                )
            }
        }
        return out
    }

    fun pendingRouteWorkouts(limit: Int = 20): List<LocalWorkout> {
        val out = ArrayList<LocalWorkout>()
        helper.readableDatabase.query(
            "workouts", null,
            "can_fetch_fds=1 AND route_status IN ('pending','failed') AND gps_device_sid IS NOT NULL",
            null, null, null, "start_ts DESC", limit.toString()
        ).use { cursor ->
            while (cursor.moveToNext()) out += readWorkout(cursor)
        }
        return out
    }

    fun saveRoutePoints(
        source: String,
        startTs: Long,
        points: List<LocalRoutePoint>,
        rawTrackPath: String?
    ) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete(
                "workout_route_points", "source=? AND start_ts=?",
                arrayOf(source, startTs.toString())
            )
            points.forEachIndexed { index, point ->
                val values = ContentValues().apply {
                    put("source", source)
                    put("start_ts", startTs)
                    put("seq", index)
                    put("time_sec", point.timeSec)
                    put("latitude", point.latitude)
                    put("longitude", point.longitude)
                    put("altitude", point.altitudeMeters)
                    put("accuracy", point.horizontalAccuracyMeters)
                    put("speed", point.speedMps)
                    put("gps_source", point.gpsSource)
                }
                db.insertOrThrow("workout_route_points", null, values)
            }
            val values = ContentValues().apply {
                put("route_status", "ok")
                put("route_error", null as String?)
                put("raw_track_path", rawTrackPath)
            }
            db.update(
                "workouts", values, "source=? AND start_ts=?",
                arrayOf(source, startTs.toString())
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun markRouteStatus(source: String, startTs: Long, status: String, error: String?) {
        val values = ContentValues().apply {
            put("route_status", status)
            put("route_error", error)
        }
        helper.writableDatabase.update(
            "workouts", values, "source=? AND start_ts=?",
            arrayOf(source, startTs.toString())
        )
    }

    fun cursor(source: String): LocalSyncCursor {
        helper.readableDatabase.query(
            "sync_cursors",
            arrayOf("cursor", "last_success", "last_attempt", "consecutive_failures", "next_retry_at", "last_error"),
            "source=?", arrayOf(source), null, null, null
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return LocalSyncCursor(
                    source = source,
                    cursor = cursor.getString(0),
                    lastSuccess = cursor.getNullableLong(1),
                    lastAttempt = cursor.getNullableLong(2),
                    consecutiveFailures = cursor.getInt(3),
                    nextRetryAt = cursor.getNullableLong(4),
                    lastError = cursor.getString(5)
                )
            }
        }
        return LocalSyncCursor(source, null, null, null, 0, null, null)
    }

    fun markSyncSuccess(source: String, cursor: String) {
        val values = ContentValues().apply {
            put("source", source)
            put("cursor", cursor)
            put("last_success", nowMs())
            put("last_attempt", nowMs())
            put("consecutive_failures", 0)
            put("next_retry_at", null as Long?)
            put("last_error", null as String?)
        }
        helper.writableDatabase.insertWithOnConflict(
            "sync_cursors", null, values, SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun markSyncFailure(source: String, error: String, nextRetryAt: Long) {
        val current = cursor(source)
        val values = ContentValues().apply {
            put("source", source)
            put("cursor", current.cursor)
            put("last_success", current.lastSuccess)
            put("last_attempt", nowMs())
            put("consecutive_failures", current.consecutiveFailures + 1)
            put("next_retry_at", nextRetryAt)
            put("last_error", error.take(300))
        }
        helper.writableDatabase.insertWithOnConflict(
            "sync_cursors", null, values, SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun insertTrackConfig(config: LocalTrackConfig): Long {
        val values = ContentValues().apply {
            put("name", config.name)
            put("center_lat", config.centerLat)
            put("center_lon", config.centerLon)
            put("radius_m", config.radiusMeters)
            put("lane_count", config.laneCount)
            put("lane_width_m", config.laneWidthMeters)
            put("orientation_deg", config.orientationDegrees)
            put("lane1_length_m", config.lane1LengthMeters)
            put("created_at", config.createdAt)
            put("updated_at", config.updatedAt)
        }
        return helper.writableDatabase.insertOrThrow("track_configs", null, values)
    }

    fun trackConfigs(): List<LocalTrackConfig> {
        val out = ArrayList<LocalTrackConfig>()
        helper.readableDatabase.query("track_configs", null, null, null, null, null, "updated_at DESC")
            .use { cursor ->
                while (cursor.moveToNext()) {
                    out += LocalTrackConfig(
                        id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                        name = cursor.getString(cursor.getColumnIndexOrThrow("name")),
                        centerLat = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("center_lat")),
                        centerLon = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("center_lon")),
                        radiusMeters = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("radius_m")),
                        laneCount = cursor.getInt(cursor.getColumnIndexOrThrow("lane_count")),
                        laneWidthMeters = cursor.getDouble(cursor.getColumnIndexOrThrow("lane_width_m")),
                        orientationDegrees = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("orientation_deg")),
                        lane1LengthMeters = cursor.getDouble(cursor.getColumnIndexOrThrow("lane1_length_m")),
                        createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                        updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                    )
                }
            }
        return out
    }

    fun insertCalibration(calibration: LocalTrackCalibration): Long {
        val values = ContentValues().apply {
            put("workout_source", calibration.workoutSource)
            put("workout_start_ts", calibration.workoutStartTs)
            put("track_id", calibration.trackId)
            put("lane", calibration.lane)
            put("start_distance_m", calibration.startDistanceMeters)
            put("end_distance_m", calibration.endDistanceMeters)
            put("actual_distance_m", calibration.actualDistanceMeters)
            put("lap_count", calibration.lapCount)
            put("scale", calibration.scale)
            put("rms_error_m", calibration.rmsErrorMeters)
            put("confidence", calibration.confidence)
            put("parameters_json", calibration.parametersJson)
            put("active", if (calibration.active) 1 else 0)
            put("created_at", calibration.createdAt)
        }
        return helper.writableDatabase.insertOrThrow("track_calibrations", null, values)
    }

    fun calibrations(workoutSource: String, workoutStartTs: Long): List<LocalTrackCalibration> {
        val out = ArrayList<LocalTrackCalibration>()
        helper.readableDatabase.query(
            "track_calibrations", null,
            "workout_source=? AND workout_start_ts=?",
            arrayOf(workoutSource, workoutStartTs.toString()),
            null, null, "created_at DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += LocalTrackCalibration(
                    id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                    workoutSource = cursor.getString(cursor.getColumnIndexOrThrow("workout_source")),
                    workoutStartTs = cursor.getLong(cursor.getColumnIndexOrThrow("workout_start_ts")),
                    trackId = cursor.getNullableLong(cursor.getColumnIndexOrThrow("track_id")),
                    lane = cursor.getInt(cursor.getColumnIndexOrThrow("lane")),
                    startDistanceMeters = cursor.getDouble(cursor.getColumnIndexOrThrow("start_distance_m")),
                    endDistanceMeters = cursor.getDouble(cursor.getColumnIndexOrThrow("end_distance_m")),
                    actualDistanceMeters = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("actual_distance_m")),
                    lapCount = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("lap_count")),
                    scale = cursor.getDouble(cursor.getColumnIndexOrThrow("scale")),
                    rmsErrorMeters = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("rms_error_m")),
                    confidence = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("confidence")),
                    parametersJson = cursor.getString(cursor.getColumnIndexOrThrow("parameters_json")),
                    active = cursor.getInt(cursor.getColumnIndexOrThrow("active")) != 0,
                    createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"))
                )
            }
        }
        return out
    }

    fun setCalibrationActive(workoutSource: String, workoutStartTs: Long, activeId: Long) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val inactive = ContentValues().apply { put("active", 0) }
            db.update(
                "track_calibrations", inactive,
                "workout_source=? AND workout_start_ts=?",
                arrayOf(workoutSource, workoutStartTs.toString())
            )
            val active = ContentValues().apply { put("active", 1) }
            db.update("track_calibrations", active, "id=?", arrayOf(activeId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun stats(): Map<String, Int> {
        val db = helper.readableDatabase
        fun count(table: String): Int = db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
        return mapOf(
            "heart_rate" to count("heart_rate_samples"),
            "workouts" to count("workouts"),
            "route_points" to count("workout_route_points"),
            "track_configs" to count("track_configs"),
            "calibrations" to count("track_calibrations")
        )
    }

    /**
     * Complete, self-describing JSON backup. Raw Xiaomi JSON and route points
     * are included; no network or Health Connect data is touched.
     */
    fun exportJson(exportedAt: Long = nowMs()): String {
        val root = JsonObject().apply {
            addProperty("schema", "misleep-local-backup-v1")
            addProperty("exportedAt", Instant.ofEpochMilli(exportedAt).toString())
            addProperty("note", "Raw Xiaomi values are preserved; calibration rows are separate from original tracks.")
            add("heartRates", exportTable("heart_rate_samples", "source,ts,bpm,sid,tz_quarters,update_time,raw_json,fingerprint,fetched_at,revised,phone"))
            add("workouts", exportTable("workouts", "*"))
            add("routes", exportTable("workout_route_points", "*"))
            add("trackConfigs", exportTable("track_configs", "*"))
            add("calibrations", exportTable("track_calibrations", "*"))
            add("syncCursors", exportTable("sync_cursors", "*"))
        }
        return GsonBuilder().setPrettyPrinting().create().toJson(root)
    }

    private fun exportTable(table: String, columns: String): JsonArray {
        val out = JsonArray()
        helper.readableDatabase.rawQuery("SELECT $columns FROM $table", null).use { cursor ->
            while (cursor.moveToNext()) {
                val row = JsonObject()
                for (i in 0 until cursor.columnCount) {
                    val name = cursor.getColumnName(i)
                    when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> row.add(name, com.google.gson.JsonNull.INSTANCE)
                        Cursor.FIELD_TYPE_INTEGER -> row.addProperty(name, cursor.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> row.addProperty(name, cursor.getDouble(i))
                        else -> row.addProperty(name, cursor.getString(i))
                    }
                }
                out.add(row)
            }
        }
        return out
    }

    data class RestoreStats(
        val heartRates: Int = 0,
        val heartRatesSkipped: Int = 0,
        val workouts: Int = 0,
        val workoutsSkipped: Int = 0,
        val routePoints: Int = 0,
        val trackConfigs: Int = 0,
        val calibrations: Int = 0,
        val cursors: Int = 0,
        val invalidRows: Int = 0
    )

    data class RestoreResult(
        val success: Boolean,
        val message: String,
        val stats: RestoreStats = RestoreStats()
    )

    /**
     * Merge-restore from a JSON backup produced by [exportJson].
     *
     * Restore never deletes or truncates existing rows. A row absent locally
     * is inserted; an existing row is kept unless the backup carries a newer
     * fetched_at (then parsed fields and raw JSON are updated and the row is
     * marked revised). Route points are added only for existing workouts and
     * only for missing (source, start_ts, seq) keys.
     */
    fun restoreFromJson(json: String): RestoreResult {
        val root = try {
            JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
        } catch (_: Throwable) {
            null
        } ?: return RestoreResult(false, "备份文件不是有效的 JSON")
        val schema = root.get("schema")?.takeIf { it.isJsonPrimitive }?.asString
        if (schema != BACKUP_SCHEMA) {
            return RestoreResult(false, "不支持的备份格式：${schema ?: "缺少 schema"}")
        }
        val db = helper.writableDatabase
        var stats = RestoreStats()
        db.beginTransaction()
        try {
            root.getAsJsonArray("heartRates")?.forEach { el ->
                if (!el.isJsonObject) { stats = stats.copy(invalidRows = stats.invalidRows + 1); return@forEach }
                val o = el.asJsonObject
                val source = o.str("source")
                val ts = o.lng("ts")
                val bpm = o.intv("bpm")
                val raw = o.str("raw_json")
                val fp = o.str("fingerprint")
                if (source == null || ts == null || bpm == null || raw == null || fp == null) {
                    stats = stats.copy(invalidRows = stats.invalidRows + 1)
                    return@forEach
                }
                val values = ContentValues().apply {
                    put("source", source); put("ts", ts); put("bpm", bpm)
                    put("sid", o.str("sid")); put("tz_quarters", o.intv("tz_quarters"))
                    put("update_time", o.lng("update_time")); put("raw_json", raw)
                    put("fingerprint", fp); put("fetched_at", o.lng("fetched_at") ?: 0L)
                    put("revised", o.intv("revised") ?: 0); put("phone", o.intv("phone") ?: 0)
                }
                val existingFetched = fetchedAt(db, "heart_rate_samples", "source=? AND ts=?", arrayOf(source, ts.toString()))
                if (existingFetched == null) {
                    db.insertOrThrow("heart_rate_samples", null, values)
                    stats = stats.copy(heartRates = stats.heartRates + 1)
                } else if ((o.lng("fetched_at") ?: 0L) > existingFetched) {
                    values.put("revised", 1)
                    db.update("heart_rate_samples", values, "source=? AND ts=?", arrayOf(source, ts.toString()))
                    stats = stats.copy(heartRates = stats.heartRates + 1)
                } else {
                    stats = stats.copy(heartRatesSkipped = stats.heartRatesSkipped + 1)
                }
            }
            root.getAsJsonArray("workouts")?.forEach { el ->
                if (!el.isJsonObject) { stats = stats.copy(invalidRows = stats.invalidRows + 1); return@forEach }
                val o = el.asJsonObject
                val source = o.str("source")
                val startTs = o.lng("start_ts")
                val raw = o.str("raw_json")
                val fp = o.str("fingerprint")
                if (source == null || startTs == null || raw == null || fp == null) {
                    stats = stats.copy(invalidRows = stats.invalidRows + 1)
                    return@forEach
                }
                val values = ContentValues().apply {
                    put("source", source); put("start_ts", startTs)
                    put("end_ts", o.lng("end_ts") ?: startTs); put("sport_key", o.str("sport_key") ?: "")
                    put("category", o.str("category") ?: ""); put("title", o.str("title") ?: "运动")
                    put("distance_m", o.dbl("distance_m")); put("calories", o.dbl("calories"))
                    put("avg_hr", o.intv("avg_hr")); put("max_hr", o.intv("max_hr")); put("min_hr", o.intv("min_hr"))
                    put("steps", o.intv("steps")); put("avg_pace", o.dbl("avg_pace"))
                    put("max_pace", o.dbl("max_pace")); put("min_pace", o.dbl("min_pace"))
                    put("avg_cadence", o.dbl("avg_cadence")); put("max_cadence", o.dbl("max_cadence"))
                    put("max_speed", o.dbl("max_speed")); put("avg_stride", o.dbl("avg_stride"))
                    put("elevation_gain", o.dbl("elevation_gain")); put("max_elevation", o.dbl("max_elevation"))
                    put("min_elevation", o.dbl("min_elevation")); put("avg_elevation", o.dbl("avg_elevation"))
                    put("tz_quarters", o.intv("tz_quarters")); put("sid", o.str("sid"))
                    put("raw_json", raw); put("fingerprint", fp)
                    put("fetched_at", o.lng("fetched_at") ?: 0L); put("revised", o.intv("revised") ?: 0)
                    put("gps_device_sid", o.str("gps_device_sid"))
                    put("gps_timestamp", o.lng("gps_timestamp")); put("gps_tz_quarters", o.intv("gps_tz_quarters"))
                    put("gps_proto_type", o.intv("gps_proto_type")); put("can_fetch_fds", o.intv("can_fetch_fds") ?: 0)
                    put("route_status", o.str("route_status") ?: "none")
                    put("route_error", o.str("route_error")); put("raw_track_path", o.str("raw_track_path"))
                }
                val existingFetched = fetchedAt(db, "workouts", "source=? AND start_ts=?", arrayOf(source, startTs.toString()))
                if (existingFetched == null) {
                    db.insertOrThrow("workouts", null, values)
                    stats = stats.copy(workouts = stats.workouts + 1)
                } else if ((o.lng("fetched_at") ?: 0L) > existingFetched) {
                    values.put("revised", 1)
                    db.update("workouts", values, "source=? AND start_ts=?", arrayOf(source, startTs.toString()))
                    stats = stats.copy(workouts = stats.workouts + 1)
                } else {
                    stats = stats.copy(workoutsSkipped = stats.workoutsSkipped + 1)
                }
            }
            root.getAsJsonArray("routes")?.forEach { el ->
                if (!el.isJsonObject) { stats = stats.copy(invalidRows = stats.invalidRows + 1); return@forEach }
                val o = el.asJsonObject
                val source = o.str("source"); val startTs = o.lng("start_ts"); val seq = o.intv("seq")
                val timeSec = o.lng("time_sec"); val lat = o.dbl("latitude"); val lon = o.dbl("longitude")
                if (source == null || startTs == null || seq == null || timeSec == null || lat == null || lon == null) {
                    stats = stats.copy(invalidRows = stats.invalidRows + 1)
                    return@forEach
                }
                val exists = db.query(
                    "workout_route_points", arrayOf("1"),
                    "source=? AND start_ts=? AND seq=?",
                    arrayOf(source, startTs.toString(), seq.toString()), null, null, null
                ).use { it.moveToFirst() }
                val workoutExists = db.query(
                    "workouts", arrayOf("1"), "source=? AND start_ts=?",
                    arrayOf(source, startTs.toString()), null, null, null
                ).use { it.moveToFirst() }
                if (!exists && workoutExists) {
                    db.insertOrThrow("workout_route_points", null, ContentValues().apply {
                        put("source", source); put("start_ts", startTs); put("seq", seq)
                        put("time_sec", timeSec); put("latitude", lat); put("longitude", lon)
                        put("altitude", o.dbl("altitude")); put("accuracy", o.dbl("accuracy"))
                        put("speed", o.dbl("speed")); put("gps_source", o.intv("gps_source"))
                    })
                    stats = stats.copy(routePoints = stats.routePoints + 1)
                }
            }
            root.getAsJsonArray("trackConfigs")?.forEach { el ->
                if (!el.isJsonObject) return@forEach
                val o = el.asJsonObject
                val name = o.str("name") ?: return@forEach
                val lane1 = o.dbl("lane1_length_m") ?: return@forEach
                val exists = db.query(
                    "track_configs", arrayOf("1"),
                    "name=? AND lane1_length_m=? AND lane_width_m=? AND lane_count=?",
                    arrayOf(name, lane1.toString(), (o.dbl("lane_width_m") ?: 1.22).toString(), (o.intv("lane_count") ?: 8).toString()),
                    null, null, null
                ).use { it.moveToFirst() }
                if (!exists) {
                    db.insertOrThrow("track_configs", null, ContentValues().apply {
                        put("name", name)
                        put("center_lat", o.dbl("center_lat")); put("center_lon", o.dbl("center_lon"))
                        put("radius_m", o.dbl("radius_m")); put("lane_count", o.intv("lane_count") ?: 8)
                        put("lane_width_m", o.dbl("lane_width_m") ?: 1.22)
                        put("orientation_deg", o.dbl("orientation_deg"))
                        put("lane1_length_m", lane1)
                        put("created_at", o.lng("created_at") ?: nowMs())
                        put("updated_at", o.lng("updated_at") ?: nowMs())
                    })
                    stats = stats.copy(trackConfigs = stats.trackConfigs + 1)
                }
            }
            root.getAsJsonArray("calibrations")?.forEach { el ->
                if (!el.isJsonObject) return@forEach
                val o = el.asJsonObject
                val ws = o.str("workout_source") ?: return@forEach
                val wt = o.lng("workout_start_ts") ?: return@forEach
                val lane = o.intv("lane") ?: return@forEach
                val start = o.dbl("start_distance_m") ?: return@forEach
                val end = o.dbl("end_distance_m") ?: return@forEach
                val scale = o.dbl("scale") ?: return@forEach
                val createdAt = o.lng("created_at") ?: return@forEach
                val exists = db.query(
                    "track_calibrations", arrayOf("1"),
                    "workout_source=? AND workout_start_ts=? AND lane=? AND start_distance_m=? AND end_distance_m=? AND scale=? AND created_at=?",
                    arrayOf(ws, wt.toString(), lane.toString(), start.toString(), end.toString(), scale.toString(), createdAt.toString()),
                    null, null, null
                ).use { it.moveToFirst() }
                if (!exists) {
                    db.insertOrThrow("track_calibrations", null, ContentValues().apply {
                        put("workout_source", ws); put("workout_start_ts", wt)
                        put("track_id", o.lng("track_id")); put("lane", lane)
                        put("start_distance_m", start); put("end_distance_m", end)
                        put("actual_distance_m", o.dbl("actual_distance_m"))
                        put("lap_count", o.dbl("lap_count")); put("scale", scale)
                        put("rms_error_m", o.dbl("rms_error_m")); put("confidence", o.dbl("confidence"))
                        put("parameters_json", o.str("parameters_json") ?: "{}")
                        put("active", o.intv("active") ?: 0); put("created_at", createdAt)
                    })
                    stats = stats.copy(calibrations = stats.calibrations + 1)
                }
            }
            root.getAsJsonArray("syncCursors")?.forEach { el ->
                if (!el.isJsonObject) return@forEach
                val o = el.asJsonObject
                val source = o.str("source") ?: return@forEach
                val exists = db.query(
                    "sync_cursors", arrayOf("1"), "source=?", arrayOf(source), null, null, null
                ).use { it.moveToFirst() }
                if (!exists) {
                    db.insertOrThrow("sync_cursors", null, ContentValues().apply {
                        put("source", source); put("cursor", o.str("cursor"))
                        put("last_success", o.lng("last_success")); put("last_attempt", o.lng("last_attempt"))
                        put("consecutive_failures", o.intv("consecutive_failures") ?: 0)
                        put("next_retry_at", o.lng("next_retry_at")); put("last_error", o.str("last_error"))
                    })
                    stats = stats.copy(cursors = stats.cursors + 1)
                }
            }
            db.setTransactionSuccessful()
        } catch (t: Throwable) {
            return RestoreResult(false, "恢复失败：${t.message ?: t.javaClass.simpleName}", stats)
        } finally {
            db.endTransaction()
        }
        val message = "备份恢复完成：心率 +${stats.heartRates}（跳过 ${stats.heartRatesSkipped}），运动 +${stats.workouts}（跳过 ${stats.workoutsSkipped}），轨迹点 +${stats.routePoints}，跑道配置 +${stats.trackConfigs}，校准 +${stats.calibrations}"
        return RestoreResult(true, message, stats)
    }

    private fun fetchedAt(db: SQLiteDatabase, table: String, where: String, args: Array<String>): Long? {
        return db.query(table, arrayOf("fetched_at"), where, args, null, null, null).use { cursor ->
            if (!cursor.moveToFirst()) null
            else if (cursor.isNull(0)) 0L else cursor.getLong(0)
        }
    }

    private fun JsonObject.str(name: String): String? =
        get(name)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }

    private fun JsonObject.lng(name: String): Long? =
        get(name)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asLong }.getOrNull() }

    private fun JsonObject.intv(name: String): Int? =
        get(name)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() }

    private fun JsonObject.dbl(name: String): Double? =
        get(name)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asDouble }.getOrNull() }

    companion object {
        private const val BACKUP_SCHEMA = "misleep-local-backup-v1"
    }

    private fun workoutValues(workout: LocalWorkout) = ContentValues().apply {
        put("source", workout.source)
        put("start_ts", workout.startTs)
        put("end_ts", workout.endTs)
        put("sport_key", workout.sportKey)
        put("category", workout.category)
        put("title", workout.title)
        put("distance_m", workout.distanceMeters)
        put("calories", workout.caloriesKcal)
        put("avg_hr", workout.avgHeartRate)
        put("max_hr", workout.maxHeartRate)
        put("min_hr", workout.minHeartRate)
        put("steps", workout.steps)
        put("avg_pace", workout.avgPaceSecPerKm)
        put("max_pace", workout.maxPaceSecPerKm)
        put("min_pace", workout.minPaceSecPerKm)
        put("avg_cadence", workout.avgCadenceSpm)
        put("max_cadence", workout.maxCadenceSpm)
        put("max_speed", workout.maxSpeedMps)
        put("avg_stride", workout.avgStrideCm)
        put("elevation_gain", workout.elevationGainM)
        put("max_elevation", workout.maxElevationM)
        put("min_elevation", workout.minElevationM)
        put("avg_elevation", workout.avgElevationM)
        put("tz_quarters", workout.tzQuarters)
        put("sid", workout.sid)
        put("raw_json", workout.rawJson)
        put("fingerprint", workout.fingerprint)
        put("gps_device_sid", workout.gpsDeviceSid)
        put("gps_timestamp", workout.gpsTimestampSec)
        put("gps_tz_quarters", workout.gpsTzQuarters)
        put("gps_proto_type", workout.gpsProtoType)
        put("can_fetch_fds", if (workout.canFetchFds) 1 else 0)
    }

    private fun readWorkout(cursor: Cursor): LocalWorkout = LocalWorkout(
        source = cursor.getString(cursor.getColumnIndexOrThrow("source")),
        startTs = cursor.getLong(cursor.getColumnIndexOrThrow("start_ts")),
        endTs = cursor.getLong(cursor.getColumnIndexOrThrow("end_ts")),
        sportKey = cursor.getString(cursor.getColumnIndexOrThrow("sport_key")),
        category = cursor.getString(cursor.getColumnIndexOrThrow("category")),
        title = cursor.getString(cursor.getColumnIndexOrThrow("title")),
        distanceMeters = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("distance_m")),
        caloriesKcal = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("calories")),
        avgHeartRate = cursor.getNullableInt(cursor.getColumnIndexOrThrow("avg_hr")),
        maxHeartRate = cursor.getNullableInt(cursor.getColumnIndexOrThrow("max_hr")),
        minHeartRate = cursor.getNullableInt(cursor.getColumnIndexOrThrow("min_hr")),
        steps = cursor.getNullableInt(cursor.getColumnIndexOrThrow("steps")),
        avgPaceSecPerKm = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("avg_pace")),
        maxPaceSecPerKm = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("max_pace")),
        minPaceSecPerKm = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("min_pace")),
        avgCadenceSpm = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("avg_cadence")),
        maxCadenceSpm = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("max_cadence")),
        maxSpeedMps = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("max_speed")),
        avgStrideCm = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("avg_stride")),
        elevationGainM = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("elevation_gain")),
        maxElevationM = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("max_elevation")),
        minElevationM = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("min_elevation")),
        avgElevationM = cursor.getNullableDouble(cursor.getColumnIndexOrThrow("avg_elevation")),
        tzQuarters = cursor.getNullableInt(cursor.getColumnIndexOrThrow("tz_quarters")),
        sid = cursor.getString(cursor.getColumnIndexOrThrow("sid")),
        rawJson = cursor.getString(cursor.getColumnIndexOrThrow("raw_json")),
        fingerprint = cursor.getString(cursor.getColumnIndexOrThrow("fingerprint")),
        gpsDeviceSid = cursor.getString(cursor.getColumnIndexOrThrow("gps_device_sid")),
        gpsTimestampSec = cursor.getNullableLong(cursor.getColumnIndexOrThrow("gps_timestamp")),
        gpsTzQuarters = cursor.getNullableInt(cursor.getColumnIndexOrThrow("gps_tz_quarters")),
        gpsProtoType = cursor.getNullableInt(cursor.getColumnIndexOrThrow("gps_proto_type")),
        canFetchFds = cursor.getInt(cursor.getColumnIndexOrThrow("can_fetch_fds")) != 0,
        routeStatus = cursor.getString(cursor.getColumnIndexOrThrow("route_status")),
        routeError = cursor.getString(cursor.getColumnIndexOrThrow("route_error")),
        rawTrackPath = cursor.getString(cursor.getColumnIndexOrThrow("raw_track_path"))
    )

    private fun Cursor.getNullableLong(index: Int): Long? =
        if (isNull(index)) null else getLong(index)

    private fun Cursor.getNullableInt(index: Int): Int? =
        if (isNull(index)) null else getInt(index)

    private fun Cursor.getNullableDouble(index: Int): Double? =
        if (isNull(index)) null else getDouble(index)

    private fun nowMs(): Long = System.currentTimeMillis()
}
