package com.misleep.bridge.health

import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

/** Compact UI summary for one Health Connect record. */
object AllHealthFormatter {
    fun summary(record: Record): String = when (record) {
        is StepsRecord -> "${record.count} 步"
        is HeartRateRecord -> "${record.samples.lastOrNull()?.beatsPerMinute ?: "—"} bpm"
        is RestingHeartRateRecord -> "${record.beatsPerMinute} bpm"
        is ActiveCaloriesBurnedRecord -> "${number(record.energy.inKilocalories)} kcal"
        is TotalCaloriesBurnedRecord -> "${number(record.energy.inKilocalories)} kcal"
        is DistanceRecord -> "${number(record.distance.inMeters)} m"
        is OxygenSaturationRecord -> "${number(record.percentage.value)}%"
        is RespiratoryRateRecord -> "${number(record.rate)} 次/分"
        is BodyTemperatureRecord -> "${number(record.temperature.inCelsius)} °C"
        is WeightRecord -> "${number(record.weight.inKilograms)} kg"
        is HeightRecord -> "${number(record.height.inMeters * 100)} cm"
        is BodyFatRecord -> "${number(record.percentage.value)}%"
        is BasalMetabolicRateRecord -> "${number(record.basalMetabolicRate.inWatts)} W"
        is ExerciseSessionRecord -> record.title?.takeIf { it.isNotBlank() } ?: "运动"
        is HydrationRecord -> "${number(record.volume.inLiters)} L"
        is BloodPressureRecord ->
            "${number(record.systolic.inMillimetersOfMercury)}/${number(record.diastolic.inMillimetersOfMercury)} mmHg"
        is BloodGlucoseRecord -> "${number(record.level.inMillimolesPerLiter)} mmol/L"
        is FloorsClimbedRecord -> "${number(record.floors)} 层"
        is SpeedRecord -> "${number(record.samples.lastOrNull()?.speed?.inMetersPerSecond ?: 0.0)} m/s"
        is PowerRecord -> "${number(record.samples.lastOrNull()?.power?.inWatts ?: 0.0)} W"
        is SleepSessionRecord -> {
            val minutes = Duration.between(record.startTime, record.endTime).toMinutes()
            "${minutes} 分钟 · ${record.stages.size} 段"
        }
        else -> "已写入"
    }

    fun time(record: Record): Instant? = when (record) {
        is StepsRecord -> record.startTime
        is HeartRateRecord -> record.startTime
        is RestingHeartRateRecord -> record.time
        is ActiveCaloriesBurnedRecord -> record.startTime
        is TotalCaloriesBurnedRecord -> record.startTime
        is DistanceRecord -> record.startTime
        is OxygenSaturationRecord -> record.time
        is RespiratoryRateRecord -> record.time
        is BodyTemperatureRecord -> record.time
        is WeightRecord -> record.time
        is HeightRecord -> record.time
        is BodyFatRecord -> record.time
        is BasalMetabolicRateRecord -> record.time
        is ExerciseSessionRecord -> record.startTime
        is HydrationRecord -> record.startTime
        is BloodPressureRecord -> record.time
        is BloodGlucoseRecord -> record.time
        is FloorsClimbedRecord -> record.startTime
        is SpeedRecord -> record.startTime
        is PowerRecord -> record.startTime
        is SleepSessionRecord -> record.startTime
        else -> null
    }

    private fun number(value: Double): String =
        if (abs(value - Math.round(value)) < 0.01) Math.round(value).toString()
        else String.format(Locale.US, "%.1f", value)
}
