package com.misleep.bridge.classification

import android.content.Context
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalSources
import java.time.Instant
import java.time.ZoneOffset

/**
 * Read-only projection of the local cloud master tables into the data center.
 * It never modifies the local database or raw JSON.
 */
class LocalHealthDataReader(private val context: Context) : HealthDataReader {
    override fun read(): SourceReadResult {
        val repo = LocalHealthRepository(context)
        val inputs = ArrayList<HealthDataInput>()
        val warnings = ArrayList<String>()
        val now = System.currentTimeMillis() / 1000L
        val heartRates = repo.heartRateSeries(now - 7L * 86400L, now, MAX_HEART_RATES)
        heartRates.forEach { sample ->
            inputs += HealthDataInput(
                recordId = "local:xiaomi_cloud:heart_rate:${sample.source}:${sample.ts}",
                dataType = HealthDataType.HEART_RATE,
                sourceDevice = sample.sid,
                sourceApplication = "MiSleep Bridge 本地主库（小米云端）",
                startTime = Instant.ofEpochSecond(sample.ts),
                endTime = Instant.ofEpochSecond(sample.ts),
                value = sample.bpm.toDouble(),
                rawValue = "${sample.bpm} bpm",
                unit = "bpm",
                categoryHint = HealthCategory.CONTINUOUS,
                originalRecord = sample.rawJson.ifBlank { "{\"bpm\":${sample.bpm},\"time\":${sample.ts}}" },
                importedAt = Instant.now(),
                sourceVerified = true,
                sourceApplicationKindHint = HealthDataSourceKind.XIAOMI_WATCH,
                userTags = setOf("origin:xiaomi_cloud", "type:heart_rate")
            )
        }
        val workouts = repo.recentWorkouts(MAX_WORKOUTS)
        workouts.forEach { workout ->
            val offset = runCatching {
                workout.tzQuarters?.let { ZoneOffset.ofTotalSeconds(it * 15 * 60) }
            }.getOrNull()
            inputs += HealthDataInput(
                recordId = "local:xiaomi_cloud:workout:${workout.source}:${workout.startTs}",
                dataType = HealthDataType.ACTIVITY,
                sourceDevice = workout.sid,
                sourceApplication = "MiSleep Bridge 本地主库（小米云端）",
                startTime = Instant.ofEpochSecond(workout.startTs),
                endTime = Instant.ofEpochSecond(workout.endTs),
                startOffset = offset,
                endOffset = offset,
                value = workout.distanceMeters,
                rawValue = workout.title,
                unit = "m",
                categoryHint = when {
                    workout.title.contains("跑") -> HealthCategory.RUNNING
                    workout.title.contains("骑") -> HealthCategory.CYCLING
                    workout.title.contains("走") || workout.title.contains("步") -> HealthCategory.WALKING
                    else -> HealthCategory.OTHER
                },
                originalRecord = workout.rawJson,
                importedAt = Instant.now(),
                sourceVerified = true,
                sourceApplicationKindHint = HealthDataSourceKind.XIAOMI_WATCH,
                userTags = setOf("origin:xiaomi_cloud", "type:workout", "source:${workout.source}")
            )
        }
        if (heartRates.size >= MAX_HEART_RATES) {
            warnings += "本地心率主库仅向数据中心显示最近 $MAX_HEART_RATES 个样本；完整数据仍保留在本地主库"
        }
        if (workouts.size >= MAX_WORKOUTS) {
            warnings += "本地运动主库仅向数据中心显示最近 $MAX_WORKOUTS 条记录；完整数据仍保留在本地主库"
        }
        if (inputs.isEmpty()) {
            warnings += "本地健康主库尚无云端心率或运动记录"
        }
        return SourceReadResult(inputs, warnings, heartRates.size >= MAX_HEART_RATES)
    }

    companion object {
        private const val MAX_HEART_RATES = 2000
        private const val MAX_WORKOUTS = 200
    }
}
