package com.misleep.bridge.health

import androidx.health.connect.client.permission.HealthPermission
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
import kotlin.reflect.KClass

/**
 * The first broad set of health data types supported by MiSleep Bridge.
 *
 * This is an explicit list, not a claim about any Xiaomi export format.
 * New types can be added here and in the mapper without changing the UI.
 */
enum class AllHealthType(
    val jsonName: String,
    val displayName: String,
    val recordClass: KClass<out Record>,
    val interval: Boolean
) {
    STEPS("steps", "步数", StepsRecord::class, true),
    HEART_RATE("heart_rate", "心率", HeartRateRecord::class, true),
    RESTING_HEART_RATE("resting_heart_rate", "静息心率", RestingHeartRateRecord::class, false),
    ACTIVE_CALORIES("active_calories", "活动热量", ActiveCaloriesBurnedRecord::class, true),
    TOTAL_CALORIES("total_calories", "总热量", TotalCaloriesBurnedRecord::class, true),
    DISTANCE("distance", "距离", DistanceRecord::class, true),
    OXYGEN_SATURATION("oxygen_saturation", "血氧", OxygenSaturationRecord::class, false),
    RESPIRATORY_RATE("respiratory_rate", "呼吸频率", RespiratoryRateRecord::class, false),
    BODY_TEMPERATURE("body_temperature", "体温", BodyTemperatureRecord::class, false),
    WEIGHT("weight", "体重", WeightRecord::class, false),
    HEIGHT("height", "身高", HeightRecord::class, false),
    BODY_FAT("body_fat", "体脂率", BodyFatRecord::class, false),
    BASAL_METABOLIC_RATE("basal_metabolic_rate", "基础代谢", BasalMetabolicRateRecord::class, false),
    EXERCISE("exercise", "运动", ExerciseSessionRecord::class, true),
    HYDRATION("hydration", "饮水", HydrationRecord::class, true),
    BLOOD_PRESSURE("blood_pressure", "血压", BloodPressureRecord::class, false),
    BLOOD_GLUCOSE("blood_glucose", "血糖", BloodGlucoseRecord::class, false),
    FLOORS("floors", "爬楼", FloorsClimbedRecord::class, true),
    SPEED("speed", "速度", SpeedRecord::class, true),
    POWER("power", "功率", PowerRecord::class, true),
    SLEEP("sleep", "睡眠", SleepSessionRecord::class, true);

    val readPermission: String
        get() = HealthPermission.getReadPermission(recordClass)

    val writePermission: String
        get() = HealthPermission.getWritePermission(recordClass)

    companion object {
        private val byJsonName: Map<String, AllHealthType> =
            entries.associateBy { it.jsonName }

        fun fromJsonName(name: String): AllHealthType? = byJsonName[name]
    }
}
