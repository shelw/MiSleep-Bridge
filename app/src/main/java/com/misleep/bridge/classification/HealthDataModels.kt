package com.misleep.bridge.classification

import java.time.Instant
import java.time.ZoneOffset

/**
 * Stable public data types for the Phase 13 data center.
 *
 * Adding a new transport or record type should normally require only a new
 * enum entry plus a mapping in the source reader. The classifier and UI are
 * deliberately type-agnostic after mapping.
 */
enum class HealthDataType(val displayName: String) {
    SLEEP("睡眠"),
    HEART_RATE("心率"),
    BLOOD_OXYGEN("血氧"),
    STEPS("步数"),
    ACTIVITY("运动"),
    BODY_TEMPERATURE("体温"),
    OTHER("其他");

    companion object {
        fun fromExportKey(key: String): HealthDataType {
            val k = key.lowercase()
            return when {
                k in setOf(
                    "sleep",
                    "watch_night_sleep",
                    "watch_daytime_sleep",
                    "com.xiaomi.sleep.health"
                ) -> SLEEP
                k.contains("resting_heart") || k.contains("heart_rate") ||
                    k == "heartrate" || k.contains("heart") -> HEART_RATE
                k.contains("oxygen") || k.contains("spo2") || k.contains("blood_po2") ->
                    BLOOD_OXYGEN
                k.contains("step") -> STEPS
                k.contains("sport") || k.contains("exercise") || k.contains("activity") ->
                    ACTIVITY
                k.contains("temperature") || k == "temp" -> BODY_TEMPERATURE
                else -> OTHER
            }
        }
    }
}

/** Source classification. Device source and writing application are separate fields. */
enum class HealthDataSourceKind(val displayName: String) {
    XIAOMI_WATCH("小米手表/手环"),
    XIAOMI_PHONE("小米手机"),
    HEALTH_CONNECT("Health Connect"),
    THIRD_PARTY_APPLICATION("第三方应用"),
    UNKNOWN_SOURCE("未知来源")
}

enum class HealthDataQuality(val displayName: String) {
    VALID("有效"),
    INCOMPLETE("不完整"),
    DUPLICATE("重复"),
    INVALID("无效"),
    UNVERIFIED("未验证")
}

/**
 * Multi-label categories. A record may carry e.g. both DEEP and REM when a
 * sleep session contains several stages. No category is a medical diagnosis.
 */
enum class HealthCategory(val displayName: String) {
    DEEP("深睡"),
    LIGHT("浅睡"),
    REM("REM"),
    AWAKE("清醒"),
    UNSPECIFIED("未分期"),
    RESTING("静息心率"),
    ACTIVE("活动期心率"),
    CONTINUOUS("连续心率"),
    UNCLASSIFIED("未分类"),
    WALKING("步行"),
    RUNNING("跑步"),
    CYCLING("骑行"),
    OTHER("其他");

    companion object {
        val SLEEP_CATEGORIES: Set<HealthCategory> =
            setOf(DEEP, LIGHT, REM, AWAKE, UNSPECIFIED)
        val HEART_RATE_CATEGORIES: Set<HealthCategory> =
            setOf(RESTING, ACTIVE, CONTINUOUS, UNCLASSIFIED)
        val ACTIVITY_CATEGORIES: Set<HealthCategory> =
            setOf(WALKING, RUNNING, CYCLING, OTHER)
    }
}

/* -------------------------------------------------------------------------
 * Unified record
 * ------------------------------------------------------------------------- */

data class QualityReason(
    val code: String,
    val message: String
)

data class ClassificationEvidence(
    val ruleId: String,
    val description: String
)

/**
 * One read-only projection of an original health record.
 *
 * [originalRecord] is retained exactly as supplied by the source reader. The
 * repository never writes this model back to Health Connect, Xiaomi exports or
 * any other source, so user actions cannot alter original data.
 */
data class HealthDataRecord(
    val recordId: String,
    val dataType: HealthDataType,
    val sourceDevice: String?,
    val sourceApplication: String?,
    val sourceKind: HealthDataSourceKind,
    val startTime: Instant?,
    val endTime: Instant?,
    val startOffset: ZoneOffset?,
    val endOffset: ZoneOffset?,
    val value: Double?,
    val rawValue: String?,
    val unit: String,
    val categories: Set<HealthCategory>,
    val quality: HealthDataQuality,
    val tags: Set<String>,
    val duplicateOf: String?,
    val fingerprint: String,
    val originalRecord: String,
    val importedAt: Instant,
    val missingFields: List<String>,
    val qualityReasons: List<QualityReason>,
    val classificationEvidence: List<ClassificationEvidence>,
    val sourceVerified: Boolean
) {
    val isDuplicate: Boolean get() = quality == HealthDataQuality.DUPLICATE
    val isAnomaly: Boolean
        get() = quality == HealthDataQuality.INVALID || quality == HealthDataQuality.INCOMPLETE
    val hasMissingFields: Boolean get() = missingFields.isNotEmpty()
}

data class HealthDataInput(
    val recordId: String,
    val dataType: HealthDataType,
    val sourceDevice: String?,
    val sourceApplication: String?,
    val startTime: Instant?,
    val endTime: Instant?,
    val startOffset: ZoneOffset? = null,
    val endOffset: ZoneOffset? = null,
    val value: Double? = null,
    val rawValue: String? = null,
    val unit: String = "",
    /** Actual stage labels parsed from the source. Never guessed. */
    val stageCategories: Set<HealthCategory> = emptySet(),
    /** Explicit source-provided category hint for HR / exercise, not a diagnosis. */
    val categoryHint: HealthCategory? = null,
    val originalRecord: String,
    val importedAt: Instant,
    val requiredMissingFields: Set<String> = emptySet(),
    val sourceVerified: Boolean = true,
    val deviceTypeHint: String? = null,
    val sourceApplicationKindHint: HealthDataSourceKind? = null,
    val userTags: Set<String> = emptySet()
)

data class HealthDataFilter(
    val dataType: HealthDataType? = null,
    val sourceKind: HealthDataSourceKind? = null,
    val quality: HealthDataQuality? = null,
    val category: HealthCategory? = null,
    val from: Instant? = null,
    val to: Instant? = null,
    val search: String? = null
) {
    fun matches(record: HealthDataRecord): Boolean {
        if (dataType != null && record.dataType != dataType) return false
        if (sourceKind != null && record.sourceKind != sourceKind) return false
        if (quality != null && record.quality != quality) return false
        if (category != null && category !in record.categories) return false
        if (from != null || to != null) {
            val start = record.startTime ?: return false
            if (from != null && start < from) return false
            if (to != null && start > to) return false
        }
        val needle = search?.trim()?.lowercase()
        if (!needle.isNullOrEmpty()) {
            val haystack = buildString {
                append(record.recordId).append(' ')
                append(record.sourceDevice.orEmpty()).append(' ')
                append(record.sourceApplication.orEmpty()).append(' ')
                append(record.rawValue.orEmpty()).append(' ')
                append(record.tags.joinToString(" "))
            }.lowercase()
            if (!haystack.contains(needle)) return false
        }
        return true
    }
}

data class HealthDataStats(
    val total: Int,
    val byType: Map<HealthDataType, Int>,
    val bySourceKind: Map<HealthDataSourceKind, Int>,
    val byQuality: Map<HealthDataQuality, Int>,
    val duplicateCount: Int,
    val anomalyCount: Int,
    val missingFieldCount: Int
)
