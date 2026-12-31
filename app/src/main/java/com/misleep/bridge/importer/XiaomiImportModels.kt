package com.misleep.bridge.importer

data class XiaomiImportFile(
    val name: String,
    val sizeBytes: Long
)

data class XiaomiKeyStat(
    val key: String,
    val rows: Long,
    val earliestTimeSec: Long? = null,
    val latestTimeSec: Long?,
    val latestSummary: String,
    val latestValue: String
)

data class XiaomiSleepStage(
    val startSec: Long,
    val endSec: Long,
    val type: String
)

data class XiaomiSleepSession(
    val bedtimeSec: Long,
    val wakeUpSec: Long,
    val timezoneQuarters: Int,
    val deepMinutes: Double? = null,
    val lightMinutes: Double? = null,
    val remMinutes: Double? = null,
    val awakeMinutes: Double? = null,
    val avgHeartRate: Double? = null,
    val sleepScore: Double? = null,
    val sourceKey: String,
    val stages: List<XiaomiSleepStage> = emptyList()
)

data class XiaomiSleepSummary(
    val sessionCount: Int = 0,
    val detailedSessions: Int = 0,
    val unclassifiedSessions: Int = 0,
    val sessionsWithoutItems: Int = 0,
    val totalDurationMinutes: Double = 0.0,
    val deepMinutes: Double = 0.0,
    val lightMinutes: Double = 0.0,
    val remMinutes: Double = 0.0,
    val awakeMinutes: Double = 0.0,
    val averageDurationMinutes: Double = 0.0,
    val firstSessionStartSec: Long? = null,
    val lastSessionEndSec: Long? = null
)

data class XiaomiImportSummary(
    val summaryVersion: Int = 1,
    val sourceName: String,
    val exportDirectory: String,
    val files: List<XiaomiImportFile>,
    val mainFitnessFile: String?,
    val totalFitnessRows: Long,
    val keyStats: List<XiaomiKeyStat>,
    val sleepSessions: List<XiaomiSleepSession>,
    val sleepSummary: XiaomiSleepSummary? = null,
    val dataStartSec: Long? = null,
    val dataEndSec: Long? = null,
    val sportRows: Long?,
    val parseDurationMs: Long,
    val importedAt: String
)
