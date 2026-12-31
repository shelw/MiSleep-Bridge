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
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.BloodGlucose
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Power
import androidx.health.connect.client.units.Pressure
import androidx.health.connect.client.units.Temperature
import androidx.health.connect.client.units.Velocity
import androidx.health.connect.client.units.Volume
import com.google.gson.JsonObject
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Maps the source-independent all-health model into Health Connect records.
 * The existing sleep mapper remains untouched; this mapper additionally
 * supports the other Health Connect record types.
 */
object HealthConnectAllHealthMapper {

    fun toHealthConnect(record: AllHealthRecord, version: Long): Record {
        val metadata = Metadata.manualEntry(
            clientRecordId = record.clientRecordId,
            clientRecordVersion = version
        )
        // The parser validates that interval records have start/end and
        // instantaneous records have time. Keep EPOCH fallbacks here so this
        // mapper never invokes an interval value for an instantaneous record.
        val start = record.start ?: Instant.EPOCH
        val end = record.end ?: start
        val startOffset = record.startOffset ?: ZoneOffset.UTC
        val endOffset = record.endOffset ?: startOffset
        val time = record.time ?: Instant.EPOCH
        val offset = record.offset ?: ZoneOffset.UTC
        val p = record.payload

        return when (record.type) {
            AllHealthType.STEPS -> StepsRecord(
                start, startOffset, end, endOffset,
                p.requiredDouble("count").toLong(), metadata
            )
            AllHealthType.HEART_RATE -> HeartRateRecord(
                start, startOffset, end, endOffset,
                p.array("samples").map { el ->
                    val o = el.asJsonObject
                    HeartRateRecord.Sample(
                        instant(o.string("time") ?: error("sample.time missing")),
                        o.requiredDouble("bpm").toLong()
                    )
                },
                metadata
            )
            AllHealthType.RESTING_HEART_RATE -> RestingHeartRateRecord(
                time, offset, p.requiredDouble("bpm").toLong(), metadata
            )
            AllHealthType.ACTIVE_CALORIES -> ActiveCaloriesBurnedRecord(
                start, startOffset, end, endOffset,
                Energy.kilocalories(p.requiredDouble("kcal")), metadata
            )
            AllHealthType.TOTAL_CALORIES -> TotalCaloriesBurnedRecord(
                start, startOffset, end, endOffset,
                Energy.kilocalories(p.requiredDouble("kcal")), metadata
            )
            AllHealthType.DISTANCE -> DistanceRecord(
                start, startOffset, end, endOffset,
                Length.meters(p.requiredDouble("meters")), metadata
            )
            AllHealthType.OXYGEN_SATURATION -> OxygenSaturationRecord(
                time, offset,
                Percentage(p.requiredDouble("percent")), metadata
            )
            AllHealthType.RESPIRATORY_RATE -> RespiratoryRateRecord(
                time, offset, p.requiredDouble("breathsPerMinute"), metadata
            )
            AllHealthType.BODY_TEMPERATURE -> BodyTemperatureRecord(
                time = time,
                zoneOffset = offset,
                metadata = metadata,
                temperature = Temperature.celsius(p.requiredDouble("celsius"))
            )
            AllHealthType.WEIGHT -> WeightRecord(
                time, offset, Mass.kilograms(p.requiredDouble("kg")), metadata
            )
            AllHealthType.HEIGHT -> HeightRecord(
                time, offset, Length.meters(p.requiredDouble("meters")), metadata
            )
            AllHealthType.BODY_FAT -> BodyFatRecord(
                time, offset, Percentage(p.requiredDouble("percent")), metadata
            )
            AllHealthType.BASAL_METABOLIC_RATE -> BasalMetabolicRateRecord(
                time, offset, Power.watts(p.requiredDouble("watts")), metadata
            )
            AllHealthType.EXERCISE -> ExerciseSessionRecord(
                startTime = start,
                startZoneOffset = startOffset,
                endTime = end,
                endZoneOffset = endOffset,
                metadata = metadata,
                exerciseType = exerciseType(p.string("exerciseType") ?: "other"),
                title = p.string("title"),
                notes = record.notes
            )
            AllHealthType.HYDRATION -> HydrationRecord(
                start, startOffset, end, endOffset,
                Volume.liters(p.requiredDouble("liters")), metadata
            )
            AllHealthType.BLOOD_PRESSURE -> BloodPressureRecord(
                time = time,
                zoneOffset = offset,
                metadata = metadata,
                systolic = Pressure.millimetersOfMercury(p.requiredDouble("systolic")),
                diastolic = Pressure.millimetersOfMercury(p.requiredDouble("diastolic"))
            )
            AllHealthType.BLOOD_GLUCOSE -> BloodGlucoseRecord(
                time = time,
                zoneOffset = offset,
                metadata = metadata,
                level = BloodGlucose.millimolesPerLiter(p.requiredDouble("mmolPerLiter"))
            )
            AllHealthType.FLOORS -> FloorsClimbedRecord(
                start, startOffset, end, endOffset,
                p.requiredDouble("floors"), metadata
            )
            AllHealthType.SPEED -> SpeedRecord(
                start, startOffset, end, endOffset,
                p.array("samples").map { el ->
                    val o = el.asJsonObject
                    SpeedRecord.Sample(
                        instant(o.string("time") ?: error("sample.time missing")),
                        Velocity.metersPerSecond(o.requiredDouble("metersPerSecond"))
                    )
                },
                metadata
            )
            AllHealthType.POWER -> PowerRecord(
                start, startOffset, end, endOffset,
                p.array("samples").map { el ->
                    val o = el.asJsonObject
                    PowerRecord.Sample(
                        instant(o.string("time") ?: error("sample.time missing")),
                        Power.watts(o.requiredDouble("watts"))
                    )
                },
                metadata
            )
            AllHealthType.SLEEP -> SleepSessionRecord(
                startTime = start,
                startZoneOffset = startOffset,
                endTime = end,
                endZoneOffset = endOffset,
                metadata = metadata,
                title = p.string("title"),
                notes = record.notes,
                stages = p.array("stages").map { el ->
                    val o = el.asJsonObject
                    SleepSessionRecord.Stage(
                        instant(o.string("start") ?: error("stage.start missing")),
                        instant(o.string("end") ?: error("stage.end missing")),
                        sleepStageType(o.string("type") ?: error("stage.type missing"))
                    )
                }
            )
        }
    }

    private fun exerciseType(name: String): Int = when (name.lowercase()) {
        "running" -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
        "running_treadmill" -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL
        "walking" -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
        "hiking" -> ExerciseSessionRecord.EXERCISE_TYPE_HIKING
        "biking" -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
        "biking_stationary" -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY
        "swimming" -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
        "swimming_open_water" -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER
        "strength_training" -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
        "yoga" -> ExerciseSessionRecord.EXERCISE_TYPE_YOGA
        else -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
    }

    private fun sleepStageType(name: String): Int = when (name.uppercase()) {
        "AWAKE" -> SleepSessionRecord.STAGE_TYPE_AWAKE
        "LIGHT" -> SleepSessionRecord.STAGE_TYPE_LIGHT
        "DEEP" -> SleepSessionRecord.STAGE_TYPE_DEEP
        "REM" -> SleepSessionRecord.STAGE_TYPE_REM
        else -> error("unsupported sleep stage: $name")
    }

    private fun instant(text: String) = OffsetDateTime.parse(text).toInstant()

    private fun JsonObject.requiredDouble(name: String): Double =
        get(name)?.asDouble ?: error("missing number field $name")

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.array(name: String) =
        get(name)?.asJsonArray ?: error("missing array field $name")
}
