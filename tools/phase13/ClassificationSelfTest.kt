import com.misleep.bridge.classification.HealthCategory
import com.misleep.bridge.classification.HealthDataClassifier
import com.misleep.bridge.classification.HealthDataFilter
import com.misleep.bridge.classification.HealthDataInput
import com.misleep.bridge.classification.HealthDataQuality
import com.misleep.bridge.classification.HealthDataSourceKind
import com.misleep.bridge.classification.HealthDataType
import java.time.Instant
import java.time.ZoneOffset

/**
 * Pure-JVM Phase 13 self-test.
 *
 * Build and run manually (never during the Phase 13 no-device constraint):
 *   /opt/kotlinc/bin/kotlinc -jvm-target 1.8 \
 *     app/src/main/java/com/misleep/bridge/classification/HealthDataModels.kt \
 *     app/src/main/java/com/misleep/bridge/classification/HealthDataClassifier.kt \
 *     tools/phase13/ClassificationSelfTest.kt -include-runtime -d /tmp/p13test.jar
 *   java -jar /tmp/p13test.jar
 *
 * It uses only synthetic values and no Android/Health Connect/SDK access.
 */
fun main() {
    val at = Instant.parse("2026-12-20T08:00:00Z")
    // 23:30 -> 07:00 local time at UTC+08:00: the session must cross the
    // local midnight boundary. The previous UTC-based fixture (23:30Z ->
    // 07:00Z) actually mapped to 07:30 -> 15:00 on the same local day.
    val baseStart = Instant.parse("2026-12-19T15:30:00Z")
    val baseEnd = Instant.parse("2026-12-19T23:00:00Z")
    val origin = """{"synthetic":true,"raw":"must-not-change"}"""

    fun input(
        type: HealthDataType = HealthDataType.SLEEP,
        app: String? = "com.mi.health",
        device: String? = "Xiaomi Watch S4",
        hint: String? = "WATCH",
        start: Instant? = baseStart,
        end: Instant? = baseEnd,
        value: Double? = 450.0,
        raw: String? = "450",
        unit: String = "min",
        stages: Set<HealthCategory> = setOf(HealthCategory.DEEP, HealthCategory.REM),
        categoryHint: HealthCategory? = null,
        verified: Boolean = true,
        missing: Set<String> = emptySet()
    ) = HealthDataInput(
        recordId = "test-${type.name}-${start?.epochSecond}",
        dataType = type,
        sourceDevice = device,
        sourceApplication = app,
        startTime = start,
        endTime = end,
        startOffset = ZoneOffset.ofHours(8),
        endOffset = ZoneOffset.ofHours(8),
        value = value,
        rawValue = raw,
        unit = unit,
        stageCategories = stages,
        categoryHint = categoryHint,
        originalRecord = origin,
        importedAt = at,
        requiredMissingFields = missing,
        sourceVerified = verified,
        deviceTypeHint = hint
    )

    var passed = 0
    fun check(name: String, condition: Boolean) {
        check(condition) { "FAILED: $name" }
        passed++
        println("PASS $name")
    }

    // 1-2. Data type recognition for every public type, including extensible OTHER.
    for (type in HealthDataType.entries) {
        val record = HealthDataClassifier.classify(input(type = type))
        check("type-${type.name}", record.dataType == type && record.categories.isNotEmpty())
    }

    // 3. Multiple categories in one sleep session.
    val sleep = HealthDataClassifier.classify(input())
    check("sleep-multilabel", sleep.categories == setOf(
        HealthCategory.DEEP, HealthCategory.REM
    ))
    check("original-integrity", sleep.originalRecord == origin)
    check("cross-midnight-preserved",
        sleep.startTime == baseStart && sleep.endTime == baseEnd &&
            sleep.startOffset == ZoneOffset.ofHours(8) &&
            sleep.startTime!!.atOffset(sleep.startOffset).toLocalDate() !=
            sleep.endTime!!.atOffset(sleep.endOffset).toLocalDate()
    )

    // 4-8. Source classes.
    val watch = HealthDataClassifier.classify(input())
    check("source-watch", watch.sourceKind == HealthDataSourceKind.XIAOMI_WATCH)
    val phone = HealthDataClassifier.classify(input(
        type = HealthDataType.STEPS,
        device = "Xiaomi 15",
        hint = "PHONE",
        value = 1000.0,
        raw = "1000 步",
        unit = "步",
        stages = emptySet()
    ))
    check("source-phone", phone.sourceKind == HealthDataSourceKind.XIAOMI_PHONE)
    val healthConnect = HealthDataClassifier.classify(input(
        type = HealthDataType.HEART_RATE,
        app = "com.google.android.apps.healthdata",
        device = null,
        hint = null,
        value = 64.0,
        raw = "64 bpm",
        unit = "bpm",
        stages = emptySet(),
        categoryHint = HealthCategory.CONTINUOUS
    ))
    check("source-health-connect",
        healthConnect.sourceKind == HealthDataSourceKind.HEALTH_CONNECT &&
            healthConnect.categories == setOf(HealthCategory.CONTINUOUS)
    )
    val thirdParty = HealthDataClassifier.classify(input(
        type = HealthDataType.BLOOD_OXYGEN,
        app = "com.example.tracker",
        device = null,
        hint = null,
        value = 98.0,
        raw = "98%",
        unit = "%",
        stages = emptySet(),
        verified = false
    ))
    check("source-third-party",
        thirdParty.sourceKind == HealthDataSourceKind.THIRD_PARTY_APPLICATION &&
            thirdParty.quality == HealthDataQuality.UNVERIFIED
    )
    val unknown = HealthDataClassifier.classify(input(
        type = HealthDataType.BODY_TEMPERATURE,
        app = null,
        device = null,
        hint = null,
        value = 36.5,
        raw = "36.5 °C",
        unit = "°C",
        stages = emptySet()
    ))
    check("source-unknown", unknown.sourceKind == HealthDataSourceKind.UNKNOWN_SOURCE)

    // 9. Heart-rate and activity hints are preserved, never diagnosed.
    val resting = HealthDataClassifier.classify(input(
        type = HealthDataType.HEART_RATE,
        value = 55.0,
        raw = "55 bpm",
        unit = "bpm",
        stages = emptySet(),
        categoryHint = HealthCategory.RESTING
    ))
    check("heart-rate-resting", resting.categories == setOf(HealthCategory.RESTING))
    val running = HealthDataClassifier.classify(input(
        type = HealthDataType.ACTIVITY,
        value = 30.0,
        raw = "30 分钟",
        unit = "min",
        stages = emptySet(),
        categoryHint = HealthCategory.RUNNING
    ))
    check("activity-running", running.categories == setOf(HealthCategory.RUNNING))
    val unclassified = HealthDataClassifier.classify(input(
        type = HealthDataType.HEART_RATE,
        value = 70.0,
        raw = "70 bpm",
        unit = "bpm",
        stages = emptySet(),
        categoryHint = null
    ))
    check("heart-rate-unclassified",
        unclassified.categories == setOf(HealthCategory.UNCLASSIFIED)
    )

    // 10. Duplicate marker, missing fields, anomaly timestamp.
    val master = HealthDataClassifier.classify(input())
    val duplicate = HealthDataClassifier.classify(
        input(app = "com.example.other", device = null, hint = null),
        duplicateOf = master.recordId,
        fingerprint = master.fingerprint
    )
    check("duplicate-marked",
        duplicate.quality == HealthDataQuality.DUPLICATE &&
            duplicate.duplicateOf == master.recordId &&
            duplicate.originalRecord == origin
    )
    val incomplete = HealthDataClassifier.classify(input(
        value = null,
        raw = null,
        stages = emptySet()
    ))
    check("missing-incomplete",
        incomplete.quality == HealthDataQuality.INCOMPLETE &&
            "stage" in incomplete.missingFields &&
            "value" in incomplete.missingFields
    )
    val invalid = HealthDataClassifier.classify(input(
        start = Instant.parse("1990-01-01T00:00:00Z"),
        end = Instant.parse("1990-01-01T00:01:00Z")
    ))
    check("invalid-timestamp", invalid.quality == HealthDataQuality.INVALID)
    val fallback = HealthDataClassifier.fallback(input(type = HealthDataType.OTHER), "synthetic failure")
    check("fallback-retains-original",
        fallback.quality == HealthDataQuality.INVALID &&
            fallback.originalRecord == origin
    )

    // 11-12. Pure filter query and 50k-record projection performance.
    val records = (0 until 50_000).map { i ->
        HealthDataClassifier.classify(input(
            type = if (i % 2 == 0) HealthDataType.HEART_RATE else HealthDataType.STEPS,
            value = (i % 100 + 50).toDouble(),
            raw = "${i % 100 + 50}",
            unit = if (i % 2 == 0) "bpm" else "步",
            stages = emptySet(),
            categoryHint = if (i % 2 == 0) HealthCategory.CONTINUOUS else null,
            start = baseStart.plusSeconds(i.toLong()),
            end = baseStart.plusSeconds(i.toLong() + 60)
        ))
    }
    val started = System.nanoTime()
    val matched = records.filter {
        HealthDataFilter(
            dataType = HealthDataType.HEART_RATE,
            sourceKind = HealthDataSourceKind.XIAOMI_WATCH,
            quality = HealthDataQuality.VALID,
            category = HealthCategory.CONTINUOUS,
            from = baseStart,
            to = baseStart.plusSeconds(60_000)
        ).matches(it)
    }
    val elapsedMs = (System.nanoTime() - started) / 1_000_000
    check("filter-query",
        matched.isNotEmpty() && matched.all {
            it.dataType == HealthDataType.HEART_RATE &&
                it.sourceKind == HealthDataSourceKind.XIAOMI_WATCH
        }
    )
    println("PERF records=${records.size} filterMatches=${matched.size} queryMs=$elapsedMs")

    println("ALL_PASS count=$passed")
}
