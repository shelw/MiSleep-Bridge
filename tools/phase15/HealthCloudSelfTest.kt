import com.misleep.bridge.data.local.LocalRoutePoint
import com.misleep.bridge.data.local.LocalTrackConfig
import com.misleep.bridge.track.ManualCalibrationInput
import com.misleep.bridge.track.TrackCalibrationEngine
import com.misleep.bridge.track.TrackAutoMatcher
import com.misleep.bridge.track.CoordinateTransform
import com.misleep.bridge.xiaomilogin.XiaomiFitnessRow
import com.misleep.bridge.xiaomilogin.XiaomiHeartRateParser
import com.misleep.bridge.xiaomilogin.XiaomiSportRecordRow
import com.misleep.bridge.xiaomilogin.XiaomiSportGpsParser
import com.misleep.bridge.xiaomilogin.XiaomiWorkoutParser
import com.misleep.bridge.xiaomilogin.FdsKeys
import kotlin.math.abs
import java.security.MessageDigest
import java.util.Base64

private var failures = 0

private fun check(name: String, condition: Boolean, detail: String = "") {
    if (condition) {
        println("PASS $name")
    } else {
        failures++
        println("FAIL $name ${detail}")
    }
}

fun main() {
    heartRateParserTest()
    workoutParserTest()
    exportSportCaloriesTest()
    gpsParserTest()
    calibrationTest()
    autoMatchTest()
    fdsKeyTest()
    coordinateTest()
    println(if (failures == 0) "ALL PASS" else "FAILURES=$failures")
    if (failures != 0) kotlin.system.exitProcess(1)
}

private data class FdsCase(
    val sid: String,
    val timeSec: Long,
    val tzQuarters: Int,
    val protoType: Int,
    val fileType: Int,
    val expected: String
)

private fun fdsKeyTest() {
    // Expected values were generated independently in Python from the
    // reference FdsKeys implementation (struct.pack("<IbB") + url-safe b64).
    val cases = listOf(
        FdsCase("watch-1", 1784279686L, 28, 22, 2, "hvJZahza_eDn-lj8vI9VU1DDMnJL15vXaDw0"),
        FdsCase("watch-1", 1784279686L, 28, 22, 0, "hvJZahzY_eDn-lj8vI9VU1DDMnJL15vXaDw0"),
        FdsCase("abc123DEVICE", 1790000000L, 32, 5, 2, "gDuxaiCW_RpWbi8hCxcb5ZyL6O1AyTsMtWHg")
    )
    val encoder = Base64.getUrlEncoder().withoutPadding()
    for (case in cases) {
        val material = FdsKeys.sportKeyMaterial(case.timeSec, case.tzQuarters, case.protoType, case.fileType)
        check("FDS key material length", material.size == 6)
        val left = encoder.encodeToString(material)
        val sha = MessageDigest.getInstance("SHA-1").digest(case.sid.toByteArray(Charsets.UTF_8))
        val right = encoder.encodeToString(sha)
        val actual = left + "_" + right
        check(
            "FDS suffix matches Python reference (sid=${case.sid}, file=${case.fileType})",
            actual == case.expected,
            "expected=${case.expected} actual=$actual"
        )
    }
    val negativeTz = FdsKeys.sportKeyMaterial(1784279686L, -8, 22, 2)
    check("FDS negative timezone byte", (negativeTz[4].toInt() and 0xFF) == 0xF8)
}

private fun coordinateTest() {
    val (gLat, gLon) = CoordinateTransform.wgs84ToGcj02(39.9087, 116.3975)
    check("GCJ02 Beijing offset", gLat > 39.9087 && gLat < 39.913 && gLon > 116.3975 && gLon < 116.405,
        "got $gLat,$gLon")
    val (wLat, wLon) = CoordinateTransform.gcj02ToWgs84(gLat, gLon)
    check("GCJ02 roundtrip", abs(wLat - 39.9087) < 1e-5 && abs(wLon - 116.3975) < 1e-5,
        "got $wLat,$wLon")
    val (outLat, outLon) = CoordinateTransform.wgs84ToGcj02(48.8566, 2.3522)
    check("out of China unchanged", outLat == 48.8566 && outLon == 2.3522)
}

private fun heartRateParserTest() {
    val now = 1_800_000_000L
    val rows = listOf(
        XiaomiFitnessRow(
            sid = "hlth.gen_phone", key = "heart_rate", timeSec = now,
            updateTimeSec = 100L,
            valueJson = """{"time":$now,"bpm":71,"timezone":32}"""
        ),
        XiaomiFitnessRow(
            sid = "watch-1", key = "heart_rate", timeSec = now,
            updateTimeSec = 101L,
            valueJson = """{"time":$now,"bpm":68,"timezone":32}"""
        ),
        XiaomiFitnessRow(
            sid = "watch-1", key = "heart_rate", timeSec = now + 60,
            updateTimeSec = 102L,
            valueJson = """{"time":${now + 60},"bpm":999}"""
        )
    )
    val result = XiaomiHeartRateParser.parse(rows, nowSec = now + 3600)
    check("heart rate deduplicates timestamp", result.samples.size == 1, "got ${result.samples.size}")
    check("heart rate prefers wearable over phone", result.samples.firstOrNull()?.bpm == 68)
    check("heart rate keeps raw JSON", result.samples.firstOrNull()?.rawJson?.contains("\"bpm\":68") == true)
    check("heart rate timezone decoded", result.samples.firstOrNull()?.tzQuarters == 32)
    check("heart rate rejects implausible bpm", result.errors.isNotEmpty())
}

private fun workoutParserTest() {
    val start = 1_790_000_000L
    val json = """
        {
          "start_time": $start,
          "end_time": ${start + 1800},
          "duration": 1800,
          "distance": 5000.0,
          "calories": 320.0,
          "avg_hrm": 152,
          "max_hrm": 178,
          "min_hrm": 92,
          "steps": 5100,
          "avg_pace": 360.0,
          "avg_cadence": 176.0,
          "max_speed": 4.2,
          "min_height": 10.0,
          "max_height": 45.0,
          "avg_height": 25.0,
          "timezone": 32,
          "sport_type": "running",
          "version": 2,
          "proto_type": 22,
          "did": "watch-1",
          "time": $start
        }
    """.trimIndent()
    val result = XiaomiWorkoutParser.parse(
        listOf(
            XiaomiSportRecordRow(
                key = "sport",
                timeSec = start,
                valueJson = json,
                category = "running",
                sid = "watch-1"
            )
        ),
        nowSec = start + 7200
    )
    val workout = result.workouts.firstOrNull()
    check("workout parses", workout != null)
    check("workout title maps", workout?.title == "跑步", "got ${workout?.title}")
    check("workout distance", workout?.distanceMeters == 5000.0)
    check("workout average heart rate", workout?.avgHeartRate == 152)
    check("workout elevation gain", workout?.elevationGainM == 35.0)
    check("workout FDS metadata", workout?.canFetchFds == true && workout.gpsProtoType == 22)
    check("workout raw preserved", workout?.rawJson?.contains("avg_hrm") == true)
}

private fun exportSportCaloriesTest() {
    // Real CN export sport_record value fields: `calories` may be absent and
    // only `total_cal` / `rise_height` present (see public export samples).
    val start = 1_621_771_238L
    val json = """
        {
          "start_time": $start,
          "end_time": ${start + 1426},
          "proto_type": 1,
          "sport_type": 1,
          "duration": 1426,
          "distance": 3630,
          "total_cal": 297,
          "max_pace": 338,
          "min_pace": 413,
          "max_speed": 14.128215,
          "steps": 3611,
          "max_cadence": 222,
          "avg_hrm": 156,
          "max_hrm": 193,
          "min_hrm": 80,
          "rise_height": 8.400001,
          "fall_height": 6.3,
          "avg_height": -16.225445,
          "max_height": -11.2,
          "min_height": -18.7,
          "timezone": 32
        }
    """.trimIndent()
    val result = XiaomiWorkoutParser.parse(
        listOf(
            XiaomiSportRecordRow(
                key = "outdoor_run_class",
                timeSec = start,
                valueJson = json,
                category = "running",
                sid = "device-1"
            )
        ),
        source = "xiaomi_export",
        nowSec = start + 86_400L
    )
    val workout = result.workouts.firstOrNull()
    check("export sport parses", workout != null)
    check("export sport calories falls back to total_cal", workout?.caloriesKcal == 297.0, "got ${workout?.caloriesKcal}")
    check("export sport elevation gain uses rise_height", workout?.elevationGainM == 8.400001, "got ${workout?.elevationGainM}")
    check("export sport title maps", workout?.title == "户外跑步", "got ${workout?.title}")
    check("export sport raw preserved", workout?.rawJson?.contains("total_cal") == true)
}

private fun gpsParserTest() {
    val time = 1_784_279_686L
    val header = byteArrayOf(
        (time and 0xFF).toByte(),
        ((time ushr 8) and 0xFF).toByte(),
        ((time ushr 16) and 0xFF).toByte(),
        ((time ushr 24) and 0xFF).toByte(),
        28, 1, 22, 0,
        0xE0.toByte()
    )
    val pointTime = time + 10
    val lonBits = 106.8f.toBits()
    val latBits = (-6.2f).toBits()
    val record = byteArrayOf(
        (pointTime and 0xFF).toByte(),
        ((pointTime ushr 8) and 0xFF).toByte(),
        ((pointTime ushr 16) and 0xFF).toByte(),
        ((pointTime ushr 24) and 0xFF).toByte(),
        (lonBits and 0xFF).toByte(),
        ((lonBits ushr 8) and 0xFF).toByte(),
        ((lonBits ushr 16) and 0xFF).toByte(),
        ((lonBits ushr 24) and 0xFF).toByte(),
        (latBits and 0xFF).toByte(),
        ((latBits ushr 8) and 0xFF).toByte(),
        ((latBits ushr 16) and 0xFF).toByte(),
        ((latBits ushr 24) and 0xFF).toByte()
    )
    val points = XiaomiSportGpsParser.parsePoints(header + record)
    check("GPS v1 parses one point", points.size == 1, "got ${points.size}")
    check("GPS longitude", points.firstOrNull()?.longitude?.let { it in 106.7..106.9 } == true)
    check("GPS latitude", points.firstOrNull()?.latitude?.let { it in -6.3..-6.1 } == true)
}

private fun calibrationTest() {
    val lane1 = TrackCalibrationEngine.laneLengthMeters(1)
    val lane2 = TrackCalibrationEngine.laneLengthMeters(2)
    val lane4 = TrackCalibrationEngine.laneLengthMeters(4)
    check("lane1 length 400m", abs(lane1 - 400.0) < 1e-6)
    check("lane2 uses lane width", lane2 > lane1 && abs(lane2 - (400.0 + 2 * Math.PI * 1.22)) < 1e-6)
    check("lane4 is not folded to 400m", lane4 > lane2 + 15.0)

    val cumulative = (0..10).map { it * 50.0 }
    val outcome = TrackCalibrationEngine.compute(
        ManualCalibrationInput(
            cumulativeMeters = cumulative,
            startDistanceMeters = 0.0,
            endDistanceMeters = 500.0,
            lane = 2,
            lapCount = 1.0
        )
    )
    check("manual calibration valid", outcome.valid, outcome.message)
    check("manual calibration uses lane 2 length", abs(outcome.expectedDistanceMeters - lane2) < 1e-6)
    check("manual calibration scale", outcome.valid && outcome.scale > 0.8 && outcome.scale < 0.9)
    check("normal calibration does not over-warn", !outcome.needsConfirmation)
    val uncertain = TrackCalibrationEngine.compute(
        ManualCalibrationInput(
            cumulativeMeters = cumulative,
            startDistanceMeters = 0.0,
            endDistanceMeters = 500.0,
            lane = 1,
            actualDistanceMeters = 700.0
        )
    )
    check("out-of-range calibration asks for confirmation", uncertain.valid && uncertain.needsConfirmation)

    val points = listOf(
        LocalRoutePoint(0, 0L, 31.2300, 121.4700),
        LocalRoutePoint(1, 1L, 31.2310, 121.4700)
    )
    val cumulative2 = TrackCalibrationEngine.cumulativeMeters(points)
    check("haversine cumulative distance", cumulative2.last() in 105.0..118.0, "got ${cumulative2.last()}")
    val invalid = TrackCalibrationEngine.compute(
        ManualCalibrationInput(
            cumulativeMeters = cumulative,
            startDistanceMeters = 500.0,
            endDistanceMeters = 200.0,
            lane = 1,
            actualDistanceMeters = 400.0
        )
    )
    check("inverted segment rejected", !invalid.valid)
}

private fun autoMatchTest() {
    val centerLat = 31.2300
    val centerLon = 121.4700
    val lane2Radius = TrackCalibrationEngine.laneLengthMeters(2) / (2 * Math.PI)
    val metersPerDegLat = 111_320.0
    val metersPerDegLon = metersPerDegLat * Math.cos(Math.toRadians(centerLat))
    val points = (0 until 120).map { i ->
        val theta = 2 * Math.PI * i / 120.0
        LocalRoutePoint(
            seq = i,
            timeSec = 1_790_000_000L + i,
            latitude = centerLat + Math.cos(theta) * lane2Radius / metersPerDegLat,
            longitude = centerLon + Math.sin(theta) * lane2Radius / metersPerDegLon
        )
    }
    val config = LocalTrackConfig(
        id = 1,
        name = "测试跑道",
        centerLat = centerLat,
        centerLon = centerLon,
        radiusMeters = 80.0,
        laneCount = 8,
        laneWidthMeters = 1.22,
        orientationDegrees = 0.0,
        lane1LengthMeters = 400.0,
        createdAt = 0,
        updatedAt = 0
    )
    val result = TrackAutoMatcher.autoMatch(points, config)
    check("auto match succeeds", result.matched, result.message)
    check("auto match picks lane 2", result.lane == 2, "got lane ${result.lane}")
    check("auto match estimates about one lap", result.estimatedLaps in 0.95..1.05, "got ${result.estimatedLaps}")
    check("auto match always asks confirmation", result.needsConfirmation)
    val noCenter = config.copy(centerLat = null, centerLon = null)
    check("auto match requires center", !TrackAutoMatcher.autoMatch(points, noCenter).matched)
    check("auto match rejects short track", !TrackAutoMatcher.autoMatch(points.take(5), config).matched)
}
