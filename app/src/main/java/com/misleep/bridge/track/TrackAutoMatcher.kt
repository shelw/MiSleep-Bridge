package com.misleep.bridge.track

import com.misleep.bridge.data.local.LocalRoutePoint
import com.misleep.bridge.data.local.LocalTrackConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

data class AutoMatchOutcome(
    val matched: Boolean,
    val message: String,
    val lane: Int = 1,
    val laneLengthMeters: Double = 0.0,
    val estimatedLaps: Double = 0.0,
    val estimatedDistanceMeters: Double = 0.0,
    val confidence: Double = 0.0,
    val needsConfirmation: Boolean = true,
    val radiusErrorMeters: Double = 0.0,
    val pointCount: Int = 0
)

/**
 * Local geometric auto-match against a user-saved track configuration.
 *
 * It compares GPS point distance-from-center with the theoretical lane radii
 * (lane 1 radius = lane1Length / 2π, plus lane width per lane). The result is
 * only a suggestion: the caller must always show it to the user for
 * confirmation before saving, because map geometry and GPS error cannot be
 * assumed accurate to centimetres.
 */
object TrackAutoMatcher {

    fun autoMatch(
        points: List<LocalRoutePoint>,
        config: LocalTrackConfig
    ): AutoMatchOutcome {
        val centerLat = config.centerLat
        val centerLon = config.centerLon
        if (centerLat == null || centerLon == null) {
            return AutoMatchOutcome(false, "跑道配置缺少中心坐标，无法自动匹配；请先完善配置或手动校准")
        }
        if (points.size < 20) {
            return AutoMatchOutcome(false, "轨迹点不足，无法自动匹配")
        }
        val distances = points.map { p ->
            TrackCalibrationEngine.haversineMeters(centerLat, centerLon, p.latitude, p.longitude)
        }.filter { it.isFinite() && it > 0.0 }
        if (distances.size < 20) {
            return AutoMatchOutcome(false, "轨迹点距离无效，无法自动匹配")
        }
        val cumulative = TrackCalibrationEngine.cumulativeMeters(points)
        val totalGps = cumulative.last()
        if (totalGps < 50.0) {
            return AutoMatchOutcome(false, "轨迹总距离太短，无法自动匹配")
        }
        val laneCount = config.laneCount.coerceIn(1, 12)
        val lane1Radius = config.lane1LengthMeters / (2.0 * PI)
        var bestLane = 1
        var bestError = Double.MAX_VALUE
        var bestRadius = lane1Radius
        for (lane in 1..laneCount) {
            val radius = lane1Radius + config.laneWidthMeters * (lane - 1)
            val error = medianAbsoluteDeviation(distances, radius)
            if (error < bestError) {
                bestError = error
                bestLane = lane
                bestRadius = radius
            }
        }
        val laneLength = TrackCalibrationEngine.laneLengthMeters(
            bestLane, config.lane1LengthMeters, config.laneWidthMeters
        )
        val laps = totalGps / laneLength
        val normalizedError = bestError / bestRadius
        val confidence = when {
            normalizedError <= 0.02 -> 0.85
            normalizedError <= 0.05 -> 0.65
            normalizedError <= 0.10 -> 0.45
            else -> 0.25
        }.let { base ->
            if (distances.size >= 60) base else base * 0.8
        }.coerceIn(0.0, 1.0)
        val message = buildString {
            append("自动匹配建议：道次 $bestLane（理论 ${"%.1f".format(laneLength)} 米），")
            append("GPS 总距离 ${"%.1f".format(totalGps)} 米，约 ${"%.2f".format(laps)} 圈，")
            append("平均半径偏差 ${"%.1f".format(bestError)} 米，置信度 ${"%.2f".format(confidence)}。")
            if (confidence < 0.8) append("结果不确定，请核对后手动确认。")
        }
        return AutoMatchOutcome(
            matched = true,
            message = message,
            lane = bestLane,
            laneLengthMeters = laneLength,
            estimatedLaps = laps,
            estimatedDistanceMeters = totalGps,
            confidence = confidence,
            needsConfirmation = true,
            radiusErrorMeters = bestError,
            pointCount = distances.size
        )
    }

    private fun medianAbsoluteDeviation(values: List<Double>, target: Double): Double {
        val deviations = values.map { abs(it - target) }.sorted()
        val median = deviations[deviations.size / 2]
        // Root-mean-square error gives more weight to outlier points than the
        // median alone; use RMS for a more conservative lane choice.
        val rms = sqrt(values.sumOf { (it - target) * (it - target) } / values.size)
        return (median + rms) / 2.0
    }
}
