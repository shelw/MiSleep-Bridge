package com.misleep.bridge.data.local

/**
 * Local-first health records.
 *
 * The raw Xiaomi value is always kept in [rawJson]. Parsed fields are derived
 * views of that value and can be recomputed; the original record is never
 * overwritten by a calibration result.
 */
data class LocalHeartRateSample(
    val source: String,
    val ts: Long,
    val bpm: Int,
    val sid: String?,
    val tzQuarters: Int?,
    val updateTime: Long?,
    val rawJson: String,
    val fingerprint: String,
    val phone: Boolean = false
)

data class LocalWorkout(
    val source: String,
    val startTs: Long,
    val endTs: Long,
    val sportKey: String,
    val category: String,
    val title: String,
    val distanceMeters: Double?,
    val caloriesKcal: Double?,
    val avgHeartRate: Int?,
    val maxHeartRate: Int?,
    val minHeartRate: Int?,
    val steps: Int?,
    val avgPaceSecPerKm: Double?,
    val maxPaceSecPerKm: Double?,
    val minPaceSecPerKm: Double?,
    val avgCadenceSpm: Double?,
    val maxCadenceSpm: Double?,
    val maxSpeedMps: Double?,
    val avgStrideCm: Double?,
    val elevationGainM: Double?,
    val maxElevationM: Double?,
    val minElevationM: Double?,
    val avgElevationM: Double?,
    val tzQuarters: Int?,
    val sid: String?,
    val rawJson: String,
    val fingerprint: String,
    val gpsDeviceSid: String?,
    val gpsTimestampSec: Long?,
    val gpsTzQuarters: Int?,
    val gpsProtoType: Int?,
    val canFetchFds: Boolean,
    val routeStatus: String = "none",
    val routeError: String? = null,
    val rawTrackPath: String? = null
)

data class LocalRoutePoint(
    val seq: Int,
    val timeSec: Long,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    val horizontalAccuracyMeters: Double? = null,
    val speedMps: Double? = null,
    val gpsSource: Int? = null
)

data class LocalTrackConfig(
    val id: Long = 0L,
    val name: String,
    val centerLat: Double?,
    val centerLon: Double?,
    val radiusMeters: Double?,
    val laneCount: Int,
    val laneWidthMeters: Double,
    val orientationDegrees: Double?,
    val lane1LengthMeters: Double,
    val createdAt: Long,
    val updatedAt: Long
)

data class LocalTrackCalibration(
    val id: Long = 0L,
    val workoutSource: String,
    val workoutStartTs: Long,
    val trackId: Long?,
    val lane: Int,
    val startDistanceMeters: Double,
    val endDistanceMeters: Double,
    val actualDistanceMeters: Double?,
    val lapCount: Double?,
    val scale: Double,
    val rmsErrorMeters: Double?,
    val confidence: Double?,
    val parametersJson: String,
    val active: Boolean,
    val createdAt: Long
)

data class LocalSyncCursor(
    val source: String,
    val cursor: String?,
    val lastSuccess: Long?,
    val lastAttempt: Long?,
    val consecutiveFailures: Int,
    val nextRetryAt: Long?,
    val lastError: String?
)

data class LocalHeartRatePoint(
    val ts: Long,
    val bpm: Int,
    val source: String,
    val sid: String?,
    val updateTime: Long?,
    val rawJson: String = ""
)

data class UpsertStats(
    val inserted: Int = 0,
    val updated: Int = 0,
    val duplicates: Int = 0,
    val revised: Int = 0
) {
    operator fun plus(other: UpsertStats): UpsertStats = UpsertStats(
        inserted = inserted + other.inserted,
        updated = updated + other.updated,
        duplicates = duplicates + other.duplicates,
        revised = revised + other.revised
    )
}

object LocalSources {
    const val XIAOMI_CLOUD = "xiaomi_cloud"
    const val XIAOMI_EXPORT = "xiaomi_export"
    const val BLE_HEART_RATE = "ble_heart_rate"
    const val HEART_RATE_SYNC = "xiaomi_cloud_heart_rate"
    const val WORKOUT_SYNC = "xiaomi_cloud_workouts"
}
