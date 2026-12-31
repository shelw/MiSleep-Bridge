package com.misleep.bridge.track

import com.google.gson.JsonObject
import com.misleep.bridge.data.local.LocalRoutePoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class ManualCalibrationInput(
    val cumulativeMeters: List<Double>,
    val startDistanceMeters: Double,
    val endDistanceMeters: Double,
    val lane: Int,
    val lapCount: Double? = null,
    val actualDistanceMeters: Double? = null,
    val lane1LengthMeters: Double = 400.0,
    val laneWidthMeters: Double = 1.22
)

data class CalibrationOutcome(
    val valid: Boolean,
    val message: String,
    val gpsSegmentMeters: Double = 0.0,
    val expectedDistanceMeters: Double = 0.0,
    val laneLengthMeters: Double = 0.0,
    val scale: Double = 1.0,
    val confidence: Double = 0.0,
    val needsConfirmation: Boolean = true,
    val sampleCount: Int = 0,
    val parametersJson: String = "{}"
)

/**
 * Lane-aware manual calibration.
 *
 * This is deliberately only a scale between a user-confirmed GPS segment and
 * a user-confirmed real distance. It does not pretend to know the true track
 * geometry from a map and it never rewrites the original route. Different
 * lanes use the standard 1.22 m lane-width progression from the configured
 * lane-1 length (default 400 m).
 */
object TrackCalibrationEngine {

    fun laneLengthMeters(
        lane: Int,
        lane1LengthMeters: Double = 400.0,
        laneWidthMeters: Double = 1.22
    ): Double = lane1LengthMeters + 2.0 * PI * laneWidthMeters * (lane - 1).coerceAtLeast(0)

    fun cumulativeMeters(points: List<LocalRoutePoint>): List<Double> {
        if (points.isEmpty()) return emptyList()
        val out = ArrayList<Double>(points.size)
        var total = 0.0
        out += 0.0
        for (i in 1 until points.size) {
            total += haversineMeters(
                points[i - 1].latitude, points[i - 1].longitude,
                points[i].latitude, points[i].longitude
            )
            out += total
        }
        return out
    }

    fun compute(input: ManualCalibrationInput): CalibrationOutcome {
        val cumulative = input.cumulativeMeters
        if (cumulative.size < 2) {
            return CalibrationOutcome(false, "轨迹点不足，无法校准")
        }
        val total = cumulative.last()
        val start = input.startDistanceMeters
        val end = input.endDistanceMeters
        if (!start.isFinite() || !end.isFinite()) {
            return CalibrationOutcome(false, "起始/结束距离必须是有效数字")
        }
        if (start < 0.0 || end <= start || end > total + 0.01) {
            return CalibrationOutcome(false, "校准区间必须落在 0–${"%.1f".format(total)} 米范围内")
        }
        if (input.lane !in 1..12) {
            return CalibrationOutcome(false, "道次必须在 1–12 之间")
        }
        val gpsSegment = end - start
        if (gpsSegment < MIN_SEGMENT_METERS) {
            return CalibrationOutcome(false, "校准区段太短，至少需要 ${MIN_SEGMENT_METERS.toInt()} 米")
        }
        val laneLength = laneLengthMeters(
            input.lane, input.lane1LengthMeters, input.laneWidthMeters
        )
        val expected = when {
            input.actualDistanceMeters != null -> input.actualDistanceMeters
            input.lapCount != null -> input.lapCount * laneLength
            else -> null
        }
        if (expected == null || !expected.isFinite() || expected <= 0.0) {
            return CalibrationOutcome(false, "请输入实际距离或圈数")
        }
        val scale = expected / gpsSegment
        if (!scale.isFinite() || scale <= 0.0) {
            return CalibrationOutcome(false, "校准比例无效")
        }
        val sampleCount = cumulative.count { it in start..end }
        val consistency = when {
            input.actualDistanceMeters != null && input.lapCount != null -> {
                val byLaps = input.lapCount * laneLength
                abs(byLaps - input.actualDistanceMeters) / max(byLaps, input.actualDistanceMeters)
            }
            else -> 0.0
        }
        val confidence = confidence(scale, gpsSegment, sampleCount, consistency)
        val parameters = JsonObject().apply {
            addProperty("method", "manual_scale")
            addProperty("lane", input.lane)
            addProperty("laneLengthMeters", laneLength)
            addProperty("lane1LengthMeters", input.lane1LengthMeters)
            addProperty("laneWidthMeters", input.laneWidthMeters)
            addProperty("startDistanceMeters", start)
            addProperty("endDistanceMeters", end)
            addProperty("gpsSegmentMeters", gpsSegment)
            addProperty("expectedDistanceMeters", expected)
            addProperty("scale", scale)
            addProperty("lapCount", input.lapCount)
            addProperty("actualDistanceMeters", input.actualDistanceMeters)
            addProperty("sampleCount", sampleCount)
            addProperty("confidence", confidence)
        }.toString()
        val notes = buildString {
            append("道次 ${input.lane} 理论长度 ${"%.2f".format(laneLength)} 米；")
            append("GPS 区段 ${"%.1f".format(gpsSegment)} 米，实际 ${"%.1f".format(expected)} 米，比例 ${"%.5f".format(scale)}")
            if (consistency > 0.05) append("；实际距离与圈数换算差异较大，请确认")
        }
        return CalibrationOutcome(
            valid = true,
            message = notes,
            gpsSegmentMeters = gpsSegment,
            expectedDistanceMeters = expected,
            laneLengthMeters = laneLength,
            scale = scale,
            confidence = confidence,
            needsConfirmation = confidence < 0.8 || consistency > 0.05,
            sampleCount = sampleCount,
            parametersJson = parameters
        )
    }

    fun scaledCumulative(cumulative: List<Double>, scale: Double): List<Double> =
        cumulative.map { it * scale }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_008.8
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * asin(min(1.0, sqrt(a)))
    }

    private fun confidence(
        scale: Double,
        gpsSegment: Double,
        samples: Int,
        consistency: Double
    ): Double {
        var score = when {
            scale in 0.8..1.2 -> 0.9
            scale in 0.6..1.5 -> 0.6
            else -> 0.3
        }
        if (gpsSegment < 200.0) score *= 0.75
        if (samples < 8) score *= 0.7
        if (consistency > 0.05) score *= 0.6
        return score.coerceIn(0.0, 1.0)
    }

    private const val MIN_SEGMENT_METERS = 50.0
}
