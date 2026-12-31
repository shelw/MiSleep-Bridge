package com.misleep.bridge.classification

import java.security.MessageDigest
import java.time.Instant

/**
 * Pure-JVM classification engine.
 *
 * It has no Android or Health Connect imports so the same rules can be used by
 * unit tests, import readers, Health Connect adapters and future data sources.
 * The engine never drops a record: every input produces a HealthDataRecord,
 * including an explicit fallback for classifier errors.
 */
object HealthDataClassifier {

    private val EARLIEST_PLAUSIBLE = Instant.parse("2000-01-01T00:00:00Z")
    private const val MAX_FUTURE_SECONDS = 86_400L
    private const val MAX_SLEEP_SECONDS = 48L * 3600L

    fun classify(
        input: HealthDataInput,
        duplicateOf: String? = null,
        fingerprint: String = duplicateFingerprint(input)
    ): HealthDataRecord {
        val source = classifySource(input)
        val category = classifyCategory(input)
        val missing = missingFields(input)
        val invalid = invalidReasons(input)

        val reasons = ArrayList<QualityReason>()
        reasons.addAll(invalid)
        if (duplicateOf != null) {
            reasons += QualityReason(
                "DUPLICATE",
                "与 $duplicateOf 的规范化指纹相同（类型、起止时间、值/单位一致）；原始记录仍保留"
            )
        }
        if (missing.isNotEmpty()) {
            reasons += QualityReason(
                "MISSING_FIELD",
                "缺少字段：${missing.joinToString("、")}"
            )
        }
        if (!input.sourceVerified) {
            reasons += QualityReason(
                "UNVERIFIED_SOURCE",
                "该来源没有小米官方导出或 Health Connect 来源验证标记"
            )
        }

        val quality = when {
            invalid.isNotEmpty() -> HealthDataQuality.INVALID
            duplicateOf != null -> HealthDataQuality.DUPLICATE
            missing.isNotEmpty() -> HealthDataQuality.INCOMPLETE
            !input.sourceVerified -> HealthDataQuality.UNVERIFIED
            else -> HealthDataQuality.VALID
        }

        if (quality == HealthDataQuality.VALID) {
            reasons += QualityReason(
                "VALID",
                "已通过类型、时间、必需字段和来源验证检查"
            )
        }

        val evidence = ArrayList<ClassificationEvidence>()
        evidence += source.evidence
        evidence += category.evidence
        evidence += evidenceForQuality(
            invalidReasons = invalid,
            duplicateOf = duplicateOf,
            missing = missing,
            verified = input.sourceVerified,
            quality = quality
        )

        val tags = LinkedHashSet<String>()
        tags += input.userTags
        tags += "type:${input.dataType.name.lowercase()}"
        tags += "source:${source.kind.name.lowercase()}"
        category.categories.forEach { tags += "category:${it.name.lowercase()}" }
        tags += "quality:${quality.name.lowercase()}"

        return HealthDataRecord(
            recordId = input.recordId,
            dataType = input.dataType,
            sourceDevice = input.sourceDevice,
            sourceApplication = input.sourceApplication,
            sourceKind = source.kind,
            startTime = input.startTime,
            endTime = input.endTime,
            startOffset = input.startOffset,
            endOffset = input.endOffset,
            value = input.value,
            rawValue = input.rawValue,
            unit = input.unit,
            categories = category.categories,
            quality = quality,
            tags = tags,
            duplicateOf = duplicateOf,
            fingerprint = fingerprint,
            originalRecord = input.originalRecord,
            importedAt = input.importedAt,
            missingFields = missing,
            qualityReasons = reasons,
            classificationEvidence = evidence,
            sourceVerified = input.sourceVerified
        )
    }

    /**
     * Retains the raw record even when a reader supplied invalid values.
     * Coordinate conversion errors are handled by the repository before this
     * fallback is used.
     */
    fun fallback(input: HealthDataInput, error: String): HealthDataRecord {
        val categories = when (input.dataType) {
            HealthDataType.SLEEP -> setOf(HealthCategory.UNSPECIFIED)
            HealthDataType.HEART_RATE -> setOf(HealthCategory.UNCLASSIFIED)
            HealthDataType.ACTIVITY -> setOf(HealthCategory.OTHER)
            else -> setOf(HealthCategory.OTHER)
        }
        return HealthDataRecord(
            recordId = input.recordId,
            dataType = input.dataType,
            sourceDevice = input.sourceDevice,
            sourceApplication = input.sourceApplication,
            sourceKind = resolveFallbackSource(input),
            startTime = input.startTime,
            endTime = input.endTime,
            startOffset = input.startOffset,
            endOffset = input.endOffset,
            value = input.value,
            rawValue = input.rawValue,
            unit = input.unit,
            categories = categories,
            quality = HealthDataQuality.INVALID,
            tags = input.userTags + setOf(
                "type:${input.dataType.name.lowercase()}",
                "quality:invalid",
                "classification:error"
            ),
            duplicateOf = null,
            fingerprint = duplicateFingerprint(input),
            originalRecord = input.originalRecord,
            importedAt = input.importedAt,
            missingFields = input.requiredMissingFields.toList().sorted(),
            qualityReasons = listOf(
                QualityReason("CLASSIFICATION_ERROR", "分类失败，已保留原始记录：$error")
            ),
            classificationEvidence = listOf(
                ClassificationEvidence(
                    "QUAL-006",
                    "分类过程异常时保留原始记录并标记为 INVALID，不静默丢弃"
                )
            ),
            sourceVerified = input.sourceVerified
        )
    }

    /**
     * Stable cross-source duplicate fingerprint.
     *
     * Device and application are intentionally excluded so the same night
     * exported by Xiaomi and copied into Health Connect is recognized as a
     * duplicate. Sleep stages are excluded too: a staged wearable session and
     * the same interval without stages are still the same night.
     */
    fun duplicateFingerprint(input: HealthDataInput): String {
        val startSeconds = input.startTime?.epochSecond ?: -1L
        val endSeconds = input.endTime?.epochSecond ?: -1L
        val valueText = when {
            input.value != null -> "n:${input.value}"
            !input.rawValue.isNullOrBlank() -> "r:${input.rawValue.trim()}"
            else -> "none"
        }
        val text = buildString {
            append(input.dataType.name).append('|')
            append(startSeconds).append('|')
            append(endSeconds).append('|')
            append(valueText).append('|')
            append(input.unit.trim().lowercase())
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private data class SourceResult(
        val kind: HealthDataSourceKind,
        val evidence: ClassificationEvidence
    )

    private fun classifySource(input: HealthDataInput): SourceResult {
        input.sourceApplicationKindHint?.let { hint ->
            return SourceResult(
                hint,
                ClassificationEvidence(
                    "SOURCE-HINT",
                    "数据适配器根据原始来源字段显式标记为 ${hint.displayName}"
                )
            )
        }

        val app = input.sourceApplication.orEmpty().trim()
        val applicationPackage = app.substringBefore(' ').trim().lowercase()
        val device = input.sourceDevice.orEmpty().lowercase()
        val typeHint = input.deviceTypeHint.orEmpty().uppercase()
        val isXiaomiDevice = listOf(
            "xiaomi", "redmi", "mi watch", "mi band", "小米", "红米"
        ).any { device.contains(it) }
        val looksLikeWatchOrBand =
            typeHint == "WATCH" || typeHint == "FITNESS_BAND" ||
                listOf("watch", "band", "手表", "手环").any { device.contains(it) }

        if (applicationPackage == "com.google.android.apps.healthdata") {
            return SourceResult(
                HealthDataSourceKind.HEALTH_CONNECT,
                ClassificationEvidence(
                    "SOURCE-003",
                    "Health Connect 自身是写入来源；设备仍单独保存于 sourceDevice"
                )
            )
        }
        if ((isXiaomiDevice && looksLikeWatchOrBand) ||
            (applicationPackage == "com.mi.health" && looksLikeWatchOrBand)
        ) {
            return SourceResult(
                HealthDataSourceKind.XIAOMI_WATCH,
                ClassificationEvidence(
                    "SOURCE-001",
                    "设备字段为小米品牌或写入应用为 com.mi.health，且设备类型为 watch/band/手表/手环"
                )
            )
        }
        if (applicationPackage == "com.mi.health" &&
            (typeHint == "PHONE" || typeHint == "SMARTPHONE")
        ) {
            return SourceResult(
                HealthDataSourceKind.XIAOMI_PHONE,
                ClassificationEvidence(
                    "SOURCE-002",
                    "写入包名为 com.mi.health 且设备类型为 PHONE"
                )
            )
        }
        if (isXiaomiDevice && typeHint == "PHONE") {
            return SourceResult(
                HealthDataSourceKind.XIAOMI_PHONE,
                ClassificationEvidence(
                    "SOURCE-002",
                    "设备字段为小米品牌且设备类型为 PHONE"
                )
            )
        }
        if (applicationPackage.isNotEmpty() && applicationPackage != "com.mi.health") {
            return SourceResult(
                HealthDataSourceKind.THIRD_PARTY_APPLICATION,
                ClassificationEvidence(
                    "SOURCE-004",
                    "写入应用为第三方包名 $applicationPackage；不据此推断设备品牌"
                )
            )
        }
        return SourceResult(
            HealthDataSourceKind.UNKNOWN_SOURCE,
            ClassificationEvidence(
                "SOURCE-005",
                "没有足够的设备类型或写入应用信息，按未知来源保留，不猜测"
            )
        )
    }

    private fun resolveFallbackSource(input: HealthDataInput): HealthDataSourceKind =
        input.sourceApplicationKindHint ?: when {
            input.sourceApplication.isNullOrBlank() -> HealthDataSourceKind.UNKNOWN_SOURCE
            input.sourceApplication.startsWith("com.mi.health") ->
                HealthDataSourceKind.XIAOMI_PHONE
            input.sourceApplication == "com.google.android.apps.healthdata" ->
                HealthDataSourceKind.HEALTH_CONNECT
            else -> HealthDataSourceKind.THIRD_PARTY_APPLICATION
        }

    private data class CategoryResult(
        val categories: Set<HealthCategory>,
        val evidence: ClassificationEvidence
    )

    private fun classifyCategory(input: HealthDataInput): CategoryResult {
        return when (input.dataType) {
            HealthDataType.SLEEP -> {
                val stages = input.stageCategories
                    .filter { it in HealthCategory.SLEEP_CATEGORIES }
                    .toSet()
                if (stages.isNotEmpty()) {
                    CategoryResult(
                        stages,
                        ClassificationEvidence(
                            "SLEEP-001",
                            "按原始阶段字段映射为 ${stages.joinToString("、") { it.displayName }}"
                        )
                    )
                } else {
                    CategoryResult(
                        setOf(HealthCategory.UNSPECIFIED),
                        ClassificationEvidence(
                            "SLEEP-002",
                            "原始记录没有阶段明细；只标记未分期，不猜深/浅/REM"
                        )
                    )
                }
            }

            HealthDataType.HEART_RATE -> {
                val category = input.categoryHint
                    ?.takeIf { it in HealthCategory.HEART_RATE_CATEGORIES }
                    ?: HealthCategory.UNCLASSIFIED
                val rule = when (category) {
                    HealthCategory.RESTING -> "HR-001"
                    HealthCategory.ACTIVE -> "HR-002"
                    HealthCategory.CONTINUOUS -> "HR-003"
                    else -> "HR-004"
                }
                val description = when (category) {
                    HealthCategory.RESTING -> "来源显式标记静息心率"
                    HealthCategory.ACTIVE -> "来源显式标记活动期心率；不凭数值推断"
                    HealthCategory.CONTINUOUS -> "来源提供连续心率采样"
                    else -> "来源没有足够的活动状态证据，标记未分类"
                }
                CategoryResult(setOf(category), ClassificationEvidence(rule, description))
            }

            HealthDataType.ACTIVITY -> {
                val category = input.categoryHint
                    ?.takeIf { it in HealthCategory.ACTIVITY_CATEGORIES }
                    ?: HealthCategory.OTHER
                val rule = when (category) {
                    HealthCategory.WALKING -> "ACT-001"
                    HealthCategory.RUNNING -> "ACT-002"
                    HealthCategory.CYCLING -> "ACT-003"
                    else -> "ACT-004"
                }
                val description = when (category) {
                    HealthCategory.WALKING -> "来源运动类型映射为步行"
                    HealthCategory.RUNNING -> "来源运动类型映射为跑步"
                    HealthCategory.CYCLING -> "来源运动类型映射为骑行"
                    else -> "来源运动类型不是步行/跑步/骑行，标记其他"
                }
                CategoryResult(setOf(category), ClassificationEvidence(rule, description))
            }

            else -> CategoryResult(
                setOf(HealthCategory.OTHER),
                ClassificationEvidence(
                    "TYPE-001",
                    "该数据类型没有专属子类，保留类型并标记其他"
                )
            )
        }
    }

    private fun missingFields(input: HealthDataInput): List<String> {
        val missing = LinkedHashSet<String>()
        missing.addAll(input.requiredMissingFields)
        if (input.startTime == null) missing += "startTime"
        if (input.endTime == null) missing += "endTime"
        if (input.dataType == HealthDataType.SLEEP && input.stageCategories.isEmpty()) {
            missing += "stage"
        }
        if (input.value == null && input.rawValue.isNullOrBlank()) missing += "value"
        return missing.sorted()
    }

    private fun invalidReasons(input: HealthDataInput): List<QualityReason> {
        val out = ArrayList<QualityReason>()
        val start = input.startTime
        val end = input.endTime
        if (start == null) {
            out += QualityReason("INVALID_TIMESTAMP", "缺少开始时间，无法进行时间范围查询")
        } else {
            if (start < EARLIEST_PLAUSIBLE) {
                out += QualityReason("INVALID_TIMESTAMP", "开始时间早于 2000-01-01，视为异常时间戳")
            }
            if (start > input.importedAt.plusSeconds(MAX_FUTURE_SECONDS)) {
                out += QualityReason("INVALID_TIMESTAMP", "开始时间晚于导入时间超过 24 小时")
            }
            if (end != null && end < start) {
                out += QualityReason("INVERTED_TIME_RANGE", "结束时间早于开始时间")
            }
            if (input.dataType == HealthDataType.SLEEP && end != null) {
                val seconds = end.epochSecond - start.epochSecond
                if (seconds <= 0L) {
                    out += QualityReason("INVALID_DURATION", "睡眠区间长度不大于 0")
                } else if (seconds > MAX_SLEEP_SECONDS) {
                    out += QualityReason("INVALID_DURATION", "睡眠区间超过 48 小时")
                }
            }
        }
        return out
    }

    private fun evidenceForQuality(
        invalidReasons: List<QualityReason>,
        duplicateOf: String?,
        missing: List<String>,
        verified: Boolean,
        quality: HealthDataQuality
    ): List<ClassificationEvidence> {
        val out = ArrayList<ClassificationEvidence>()
        if (invalidReasons.isNotEmpty()) {
            out += ClassificationEvidence(
                "QUAL-001",
                "必需时间/时长校验失败：${invalidReasons.joinToString("；") { it.message }}"
            )
        }
        if (missing.isNotEmpty()) {
            out += ClassificationEvidence(
                "QUAL-002",
                "必需字段缺失：${missing.joinToString("、")}"
            )
        }
        if (duplicateOf != null) {
            out += ClassificationEvidence(
                "QUAL-003",
                "与其他记录规范化指纹相同，重复对象为 $duplicateOf；记录未删除"
            )
        }
        if (!verified) {
            out += ClassificationEvidence(
                "QUAL-004",
                "来源无官方验证标记，保留并标记 UNVERIFIED"
            )
        }
        if (quality == HealthDataQuality.VALID) {
            out += ClassificationEvidence(
                "QUAL-005",
                "所有基础校验通过且来源已验证"
            )
        }
        return out
    }
}
