package com.misleep.bridge.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalWorkout
import kotlinx.coroutines.runBlocking
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Optional downstream write of real local records to Health Connect.
 *
 * Only called after an explicit user confirmation. It inserts records with a
 * stable `misleep-xiaomi-...` clientRecordId and never deletes or replaces
 * records from other applications. The local database remains the master.
 */
class HealthConnectLocalWriter(private val context: Context) {

    data class Result(
        val success: Boolean,
        val written: Int,
        val samples: Int,
        val skipped: Int,
        val message: String
    )

    fun writeHeartRates(days: Int = 7): Result {
        val client = clientOrNull() ?: return Result(false, 0, 0, 0, "Health Connect 当前不可用")
        val missing = missingPermissions(setOf(HeartRateRecord::class))
        if (missing.isNotEmpty()) return Result(false, 0, 0, 0, "缺少 Health Connect 权限：${missing.joinToString()}")
        val repo = LocalHealthRepository(context)
        val now = System.currentTimeMillis() / 1000L
        val samples = repo.heartRateSeries(now - days * 86400L, now, 20000)
        if (samples.isEmpty()) return Result(false, 0, 0, 0, "本地主库暂无心率样本")
        val zone = ZoneId.systemDefault()
        val grouped = samples.groupBy {
            Instant.ofEpochSecond(it.ts).atZone(zone).toLocalDate().toString()
        }
        var written = 0
        var skipped = 0
        var writtenSamples = 0
        val errors = ArrayList<String>()
        for ((date, daySamples) in grouped) {
            if (daySamples.isEmpty()) continue
            try {
                val offset = ZoneOffset.ofTotalSeconds(
                    zone.rules.getOffset(Instant.ofEpochSecond(daySamples.first().ts)).totalSeconds
                )
                val first = daySamples.minOf { it.ts }
                val last = daySamples.maxOf { it.ts }
                val version = versionOf(daySamples.joinToString("|") { "${it.ts}:${it.bpm}:${it.rawJson}" })
                val record = HeartRateRecord(
                    startTime = Instant.ofEpochSecond(first),
                    startZoneOffset = offset,
                    endTime = Instant.ofEpochSecond(last),
                    endZoneOffset = offset,
                    samples = daySamples.map {
                        HeartRateRecord.Sample(Instant.ofEpochSecond(it.ts), it.bpm.toLong())
                    },
                    metadata = Metadata.manualEntry(
                        clientRecordId = "misleep-xiaomi-heart-rate-$date",
                        clientRecordVersion = version
                    )
                )
                val ids = runBlocking { client.insertRecords(listOf(record)).recordIdsList }
                if (ids.isEmpty()) skipped++ else {
                    written++
                    writtenSamples += daySamples.size
                }
            } catch (t: Throwable) {
                skipped++
                errors += t.message ?: t.javaClass.simpleName
            }
        }
        val ok = written > 0 && errors.isEmpty()
        return Result(
            ok, written, writtenSamples, skipped,
            if (ok) "已写入 Health Connect：$written 天 / $writtenSamples 个心率样本"
            else "写入未完全成功：${errors.firstOrNull() ?: "部分日期未写入"}；本地主库不受影响"
        )
    }

    fun writeWorkouts(limit: Int = 50): Result {
        val client = clientOrNull() ?: return Result(false, 0, 0, 0, "Health Connect 当前不可用")
        val missing = missingPermissions(
            setOf(ExerciseSessionRecord::class, DistanceRecord::class, TotalCaloriesBurnedRecord::class)
        )
        if (missing.isNotEmpty()) return Result(false, 0, 0, 0, "缺少 Health Connect 权限：${missing.joinToString()}")
        val routeGranted = hasPermission(client, AllHealthPermissions.ROUTE_WRITE)
        val repo = LocalHealthRepository(context)
        val workouts = repo.recentWorkouts(limit)
        if (workouts.isEmpty()) return Result(false, 0, 0, 0, "本地主库暂无运动记录")
        var written = 0
        var skipped = 0
        val errors = ArrayList<String>()
        for (workout in workouts) {
            try {
                val records = buildWorkoutRecords(repo, workout, includeRoute = routeGranted)
                val ids = runBlocking { client.insertRecords(records).recordIdsList }
                if (ids.isEmpty()) skipped++ else written++
            } catch (t: Throwable) {
                val message = t.message ?: t.javaClass.simpleName
                if (routeGranted && message.contains("WRITE_EXERCISE_ROUTE")) {
                    // The device may still reject routes for this record type; keep the
                    // summary rather than losing the whole workout.
                    try {
                        val fallback = buildWorkoutRecords(repo, workout, includeRoute = false)
                        val ids = runBlocking { client.insertRecords(fallback).recordIdsList }
                        if (ids.isEmpty()) skipped++ else written++
                    } catch (fallbackError: Throwable) {
                        skipped++
                        errors += fallbackError.message ?: fallbackError.javaClass.simpleName
                    }
                } else {
                    skipped++
                    errors += message
                }
            }
        }
        val ok = written > 0 && errors.isEmpty()
        val routeNote = if (!routeGranted) "（未授予运动路线权限，轨迹未写入）" else ""
        return Result(
            ok, written, 0, skipped,
            if (ok) "已写入 Health Connect：$written 条运动摘要$routeNote"
            else "写入未完全成功：${errors.firstOrNull() ?: "部分运动未写入"}；本地主库不受影响"
        )
    }

    private fun buildWorkoutRecords(
        repo: LocalHealthRepository,
        workout: LocalWorkout,
        includeRoute: Boolean
    ): List<androidx.health.connect.client.records.Record> {
        val offset = workout.tzQuarters?.let {
            ZoneOffset.ofTotalSeconds(it * 15 * 60)
        } ?: ZoneOffset.UTC
        val start = Instant.ofEpochSecond(workout.startTs)
        val end = Instant.ofEpochSecond(workout.endTs)
        val version = versionOf(workout.fingerprint)
        val points = repo.routePoints(workout.source, workout.startTs)
        val route = if (includeRoute && points.size >= 2) {
            ExerciseRoute(
                points.map { p ->
                    ExerciseRoute.Location(
                        time = Instant.ofEpochSecond(p.timeSec),
                        latitude = p.latitude,
                        longitude = p.longitude,
                        horizontalAccuracy = p.horizontalAccuracyMeters?.let { Length.meters(it) },
                        verticalAccuracy = null,
                        altitude = p.altitudeMeters?.let { Length.meters(it) }
                    )
                }
            )
        } else {
            null
        }
        val records = ArrayList<androidx.health.connect.client.records.Record>()
        records += ExerciseSessionRecord(
            startTime = start,
            startZoneOffset = offset,
            endTime = end,
            endZoneOffset = offset,
            metadata = Metadata.manualEntry(
                clientRecordId = "misleep-xiaomi-workout-${workout.source}-${workout.startTs}",
                clientRecordVersion = version
            ),
            exerciseType = exerciseType(workout),
            title = workout.title,
            notes = "小米云端运动记录；来源 ${workout.sid ?: "未知设备"}",
            exerciseRoute = route
        )
        workout.distanceMeters?.takeIf { it > 0.0 }?.let { distance ->
            records += DistanceRecord(
                startTime = start,
                startZoneOffset = offset,
                endTime = end,
                endZoneOffset = offset,
                distance = Length.meters(distance),
                metadata = Metadata.manualEntry(
                    clientRecordId = "misleep-xiaomi-workout-distance-${workout.source}-${workout.startTs}",
                    clientRecordVersion = version
                )
            )
        }
        workout.caloriesKcal?.takeIf { it > 0.0 }?.let { kcal ->
            records += TotalCaloriesBurnedRecord(
                startTime = start,
                startZoneOffset = offset,
                endTime = end,
                endZoneOffset = offset,
                energy = Energy.kilocalories(kcal),
                metadata = Metadata.manualEntry(
                    clientRecordId = "misleep-xiaomi-workout-calories-${workout.source}-${workout.startTs}",
                    clientRecordVersion = version
                )
            )
        }
        return records
    }

    private fun exerciseType(workout: LocalWorkout): Int {
        val text = "${workout.title} ${workout.category} ${workout.sportKey}".lowercase()
        return when {
            text.contains("跑步") || text.contains("running") -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
            text.contains("骑行") || text.contains("cycl") || text.contains("bike") ->
                ExerciseSessionRecord.EXERCISE_TYPE_BIKING
            text.contains("游泳") || text.contains("swim") ->
                ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
            text.contains("徒步") || text.contains("hiking") -> ExerciseSessionRecord.EXERCISE_TYPE_HIKING
            text.contains("步行") || text.contains("walk") -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
            text.contains("篮球") || text.contains("basketball") -> ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL
            text.contains("足球") || text.contains("football") || text.contains("soccer") ->
                ExerciseSessionRecord.EXERCISE_TYPE_SOCCER
            text.contains("瑜伽") || text.contains("yoga") -> ExerciseSessionRecord.EXERCISE_TYPE_YOGA
            text.contains("力量") || text.contains("strength") ->
                ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
            else -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
        }
    }

    private fun clientOrNull(): HealthConnectClient? {
        if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return null
        return runCatching { HealthConnectClient.getOrCreate(context) }.getOrNull()
    }

    private fun missingPermissions(classes: Set<kotlin.reflect.KClass<out androidx.health.connect.client.records.Record>>): Set<String> {
        val client = clientOrNull() ?: return setOf("Health Connect")
        val granted = runBlocking { client.permissionController.getGrantedPermissions() }
        return classes.map { HealthPermission.getWritePermission(it) }.filterNot { it in granted }.toSet()
    }

    private fun hasPermission(client: HealthConnectClient, permission: String): Boolean {
        val granted = runBlocking { client.permissionController.getGrantedPermissions() }
        return permission in granted
    }

    private fun versionOf(text: String): Long {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (digest[i].toLong() and 0xFF)
        return value and Long.MAX_VALUE
    }
}
