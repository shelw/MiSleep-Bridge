package com.misleep.bridge.classification

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.misleep.bridge.health.AllHealthFormatter
import com.misleep.bridge.health.AllHealthType
import com.misleep.bridge.importer.XiaomiImportSummaryStore
import com.misleep.bridge.importer.XiaomiSleepSession
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

data class SourceReadResult(
    val inputs: List<HealthDataInput>,
    val warnings: List<String> = emptyList(),
    val truncated: Boolean = false
)

interface HealthDataReader {
    fun read(): SourceReadResult
}

/**
 * Projection of the already-imported Xiaomi account export.
 *
 * The export summary intentionally contains only the latest sample for each
 * non-sleep key, while all sleep sessions are retained. The reader reports
 * that limitation instead of pretending to re-read the multi-million-row CSV.
 * It never modifies the imported files or summary.
 */
class XiaomiExportHealthDataReader(private val context: Context) : HealthDataReader {

    private val gson = Gson()
    private val sleepKeys = setOf("sleep", "watch_night_sleep", "watch_daytime_sleep")

    override fun read(): SourceReadResult {
        val summary = XiaomiImportSummaryStore.load(context) ?: return SourceReadResult(
            inputs = emptyList(),
            warnings = listOf("尚无小米运动健康导出摘要；请先在“导入小米导出”完成本地解包")
        )
        val importedAt = runCatching {
            OffsetDateTime.parse(summary.importedAt).toInstant()
        }.getOrElse { Instant.now() }
        val inputs = ArrayList<HealthDataInput>()
        val warnings = ArrayList<String>()

        for (session in summary.sleepSessions) {
            inputs += sleepInput(session, importedAt)
        }
        var keySummaryCount = 0
        for (key in summary.keyStats) {
            if (key.key in sleepKeys) continue
            inputs += keyInput(key, importedAt)
            keySummaryCount++
        }

        warnings += "小米导出摘要包含 ${summary.sleepSessions.size} 条睡眠会话和 $keySummaryCount 个非睡眠键的最新样本；原始主表 ${summary.totalFitnessRows} 行未被复制到数据中心"
        if (summary.sportRows != null && summary.sportRows > 0) {
            warnings += "导出包含 ${summary.sportRows} 行运动记录，但当前导入摘要只保存行数，数据中心没有可用的逐条运动明细"
        }
        return SourceReadResult(inputs, warnings)
    }

    private fun sleepInput(session: XiaomiSleepSession, importedAt: Instant): HealthDataInput {
        val stages = LinkedHashSet<HealthCategory>()
        for (stage in session.stages) {
            when (stage.type.uppercase()) {
                "DEEP" -> stages += HealthCategory.DEEP
                "LIGHT" -> stages += HealthCategory.LIGHT
                "REM" -> stages += HealthCategory.REM
                "AWAKE" -> stages += HealthCategory.AWAKE
            }
        }
        val start = Instant.ofEpochSecond(session.bedtimeSec)
        val end = Instant.ofEpochSecond(session.wakeUpSec)
        val offset = runCatching {
            ZoneOffset.ofTotalSeconds(session.timezoneQuarters * 15 * 60)
        }.getOrNull()
        val minutes = (session.wakeUpSec - session.bedtimeSec).coerceAtLeast(0L) / 60.0
        return HealthDataInput(
            recordId = "xiaomi:sleep:${session.sourceKey}:${session.bedtimeSec}:${session.wakeUpSec}",
            dataType = HealthDataType.SLEEP,
            sourceDevice = null,
            sourceApplication = "小米运动健康导出文件",
            startTime = start,
            endTime = end,
            startOffset = offset,
            endOffset = offset,
            value = minutes,
            rawValue = "${minutes.toLong()} 分钟",
            unit = "min",
            stageCategories = stages,
            originalRecord = gson.toJson(session),
            importedAt = importedAt,
            sourceVerified = true,
            sourceApplicationKindHint = HealthDataSourceKind.UNKNOWN_SOURCE,
            userTags = setOf("origin:xiaomi_export", "type:sleep")
        )
    }

    private fun keyInput(
        key: com.misleep.bridge.importer.XiaomiKeyStat,
        importedAt: Instant
    ): HealthDataInput {
        val dataType = HealthDataType.fromExportKey(key.key)
        val start = (key.earliestTimeSec ?: key.latestTimeSec)?.let { Instant.ofEpochSecond(it) }
        val end = key.latestTimeSec?.let { Instant.ofEpochSecond(it) } ?: start
        val raw = key.latestValue.takeIf { it.isNotBlank() } ?: key.latestSummary
        return HealthDataInput(
            recordId = "xiaomi:key:${key.key}",
            dataType = dataType,
            sourceDevice = null,
            sourceApplication = "小米运动健康导出摘要（仅最新样本）",
            startTime = start,
            endTime = end,
            value = null,
            rawValue = raw,
            unit = unitForKey(key.key),
            originalRecord = gson.toJson(key),
            importedAt = importedAt,
            requiredMissingFields = setOf("history_rows"),
            sourceVerified = true,
            sourceApplicationKindHint = HealthDataSourceKind.UNKNOWN_SOURCE,
            userTags = setOf("origin:xiaomi_export", "summary_only", "export_key:${key.key}")
        )
    }

    private fun unitForKey(key: String): String {
        val k = key.lowercase()
        return when {
            k.contains("heart") -> "bpm"
            k.contains("oxygen") || k.contains("spo2") -> "%"
            k.contains("step") -> "步"
            k.contains("temperature") || k == "temp" -> "°C"
            k.contains("calorie") -> "kcal"
            k.contains("distance") -> "m"
            k.contains("weight") -> "kg"
            k.contains("sleep") -> "min"
            else -> ""
        }
    }
}

/**
 * Reads only Health Connect records the user has already granted permission
 * for. It never asks for new permissions, requests a larger scope, writes or
 * deletes anything. Results are capped and paginated to keep the phone UI
 * predictable; truncation is surfaced in the data center warnings.
 */
class HealthConnectHealthDataReader(private val context: Context) : HealthDataReader {

    private val gson = Gson()
    private val numberRegex = Regex("^-?\\d+(?:\\.\\d+)?")

    override fun read(): SourceReadResult {
        val warnings = ArrayList<String>()
        val sdkStatus = HealthConnectClient.getSdkStatus(context)
        if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
            return SourceReadResult(
                emptyList(),
                listOf("Health Connect SDK 当前不可用（status=$sdkStatus），跳过设备写入来源")
            )
        }

        val client = HealthConnectClient.getOrCreate(context)
        val granted = runCatching {
            runBlocking { client.permissionController.getGrantedPermissions() }
        }.getOrElse {
            warnings += "无法读取已授权权限，跳过 Health Connect 来源"
            emptySet()
        }
        if (granted.isEmpty()) return SourceReadResult(emptyList(), warnings)

        val start = Instant.now().minus(READ_WINDOW_DAYS, ChronoUnit.DAYS)
        val end = Instant.now().plusSeconds(60)
        val range = TimeRangeFilter.between(start, end)
        val inputs = ArrayList<HealthDataInput>()
        var truncated = false
        var skippedPermissions = 0
        val importTime = Instant.now()

        for (type in AllHealthType.entries) {
            if (type.readPermission !in granted) {
                skippedPermissions++
                continue
            }
            try {
                val page = readPaged(client, type, range)
                if (page.truncated) {
                    truncated = true
                    warnings += "${type.displayName} 记录超过每类 $MAX_RECORDS_PER_TYPE 条上限，数据中心仅显示最近部分"
                }
                for (record in page.records) {
                    val input = runCatching {
                        fromHealthConnect(record, type, importTime)
                    }.getOrElse { error ->
                        fallbackInput(record, type, importTime, error)
                    }
                    inputs += input
                }
            } catch (_: SecurityException) {
                warnings += "${type.displayName} 读取权限不可用，已跳过"
            } catch (t: Throwable) {
                warnings += "${type.displayName} 读取失败（${t.javaClass.simpleName}），不影响其他类型"
            }
        }

        if (skippedPermissions > 0) {
            warnings += "有 $skippedPermissions 类 Health Connect 权限未授予，已跳过；数据中不包含这些类型"
        }
        warnings += "Health Connect 仅投影近 $READ_WINDOW_DAYS 天、每类最多 $MAX_RECORDS_PER_TYPE 条；原始记录保留在 Health Connect，本页不会修改"
        return SourceReadResult(inputs, warnings, truncated)
    }

    private data class Page(
        val records: List<Record>,
        val truncated: Boolean
    )

    private fun readPaged(
        client: HealthConnectClient,
        type: AllHealthType,
        range: TimeRangeFilter
    ): Page {
        @Suppress("UNCHECKED_CAST")
        val clazz = type.recordClass as KClass<Record>
        val out = ArrayList<Record>()
        var token: String? = null
        var truncated = false
        do {
            val request = ReadRecordsRequest<Record>(
                recordType = clazz,
                timeRangeFilter = range,
                dataOriginFilter = emptySet(),
                ascendingOrder = true,
                pageSize = PAGE_SIZE,
                pageToken = token
            )
            val response = runBlocking { client.readRecords(request) }
            out += response.records
            token = response.pageToken
            if (out.size >= MAX_RECORDS_PER_TYPE) {
                if (out.size > MAX_RECORDS_PER_TYPE) {
                    out.subList(MAX_RECORDS_PER_TYPE, out.size).clear()
                }
                truncated = out.size == MAX_RECORDS_PER_TYPE && token != null
                break
            }
        } while (token != null)
        return Page(out, truncated)
    }

    private fun fromHealthConnect(
        record: Record,
        type: AllHealthType,
        importedAt: Instant
    ): HealthDataInput {
        val metadata = record.metadata
        val dataType = mapType(type)
        val bounds = timeBounds(record)
        val start = bounds.start
        val end = bounds.end
        val device = metadata.device
        val deviceLabel = deviceLabel(device)
        val dataOrigin = metadata.dataOrigin.packageName
        val summary = AllHealthFormatter.summary(record)
        val number = runCatching {
            numberRegex.find(summary)?.value?.toDoubleOrNull()
        }.getOrNull()
        val stages = if (record is SleepSessionRecord) sleepCategories(record) else emptySet()
        val hint = categoryHint(type, record)
        val payload = JsonObject().apply {
            addProperty("kind", "health_connect_reference")
            addProperty("nativeStore", "Health Connect")
            addProperty("recordClass", record.javaClass.name)
            addProperty("recordId", metadata.id)
            addProperty("clientRecordId", metadata.clientRecordId)
            addProperty("dataOrigin", dataOrigin)
            addProperty("sourceDevice", deviceLabel)
            addProperty("startTime", start?.toString())
            addProperty("endTime", end?.toString())
            addProperty("startOffset", bounds.startOffset?.toString())
            addProperty("endOffset", bounds.endOffset?.toString())
            addProperty("summary", summary)
            addProperty("title", (record as? ExerciseSessionRecord)?.title)
            addProperty("notes", (record as? ExerciseSessionRecord)?.notes)
            addProperty("exerciseType", (record as? ExerciseSessionRecord)?.exerciseType)
            addProperty("sleepStageCount", (record as? SleepSessionRecord)?.stages?.size)
            addProperty("rawRetention", "原始记录仍在 Health Connect，未被复制或修改")
        }
        val recordId = metadata.id.ifBlank {
            metadata.clientRecordId ?: "${type.jsonName}:${start?.toEpochMilli() ?: 0}:${summary.hashCode()}"
        }
        val verified = dataOrigin == context.packageName ||
            dataOrigin == "com.mi.health" ||
            dataOrigin == "com.google.android.apps.healthdata"
        return HealthDataInput(
            recordId = "hc:${type.jsonName}:$recordId",
            dataType = dataType,
            sourceDevice = deviceLabel,
            sourceApplication = dataOrigin.ifBlank { null },
            startTime = start,
            endTime = end,
            startOffset = bounds.startOffset,
            endOffset = bounds.endOffset,
            value = number,
            rawValue = summary,
            unit = unitFor(type),
            stageCategories = stages,
            categoryHint = hint,
            originalRecord = payload.toString(),
            importedAt = importedAt,
            sourceVerified = verified,
            deviceTypeHint = deviceTypeHint(device?.type),
            userTags = setOf("origin:health_connect_reader")
        )
    }

    private data class TimeBounds(
        val start: Instant?,
        val end: Instant?,
        val startOffset: ZoneOffset?,
        val endOffset: ZoneOffset?
    )

    private fun timeBounds(record: Record): TimeBounds {
        val interval = when (record) {
            is SleepSessionRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is ExerciseSessionRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is HeartRateRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is StepsRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is ActiveCaloriesBurnedRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is TotalCaloriesBurnedRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is DistanceRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is HydrationRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is FloorsClimbedRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is SpeedRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            is PowerRecord -> TimeBounds(
                record.startTime, record.endTime, record.startZoneOffset, record.endZoneOffset
            )
            else -> null
        }
        if (interval != null) return interval
        val instant = AllHealthFormatter.time(record)
        return TimeBounds(instant, instant, null, null)
    }

    private fun fallbackInput(
        record: Record,
        type: AllHealthType,
        importedAt: Instant,
        error: Throwable
    ): HealthDataInput {
        val metadata = record.metadata
        val start = runCatching { AllHealthFormatter.time(record) }.getOrNull()
        val summary = runCatching { AllHealthFormatter.summary(record) }.getOrNull()
        val raw = runCatching { record.toString() }.getOrElse { "record.toString unavailable" }
        return HealthDataInput(
            recordId = "hc:${type.jsonName}:${metadata.id.ifBlank { "unconverted-${record.hashCode()}" }}",
            dataType = mapType(type),
            sourceDevice = runCatching { deviceLabel(metadata.device) }.getOrNull(),
            sourceApplication = metadata.dataOrigin.packageName.ifBlank { null },
            startTime = start,
            endTime = start,
            value = null,
            rawValue = summary,
            unit = unitFor(type),
            originalRecord = buildString {
                appendLine("HEALTH_CONNECT_RECORD ${metadata.id}")
                appendLine("conversionError=${error.javaClass.name}")
                append(raw)
            },
            importedAt = importedAt,
            requiredMissingFields = setOf("payload"),
            sourceVerified = false,
            userTags = setOf("origin:health_connect_reader", "conversion_error")
        )
    }

    private fun mapType(type: AllHealthType): HealthDataType = when (type) {
        AllHealthType.SLEEP -> HealthDataType.SLEEP
        AllHealthType.HEART_RATE, AllHealthType.RESTING_HEART_RATE -> HealthDataType.HEART_RATE
        AllHealthType.OXYGEN_SATURATION -> HealthDataType.BLOOD_OXYGEN
        AllHealthType.STEPS -> HealthDataType.STEPS
        AllHealthType.EXERCISE -> HealthDataType.ACTIVITY
        AllHealthType.BODY_TEMPERATURE -> HealthDataType.BODY_TEMPERATURE
        else -> HealthDataType.OTHER
    }

    private fun unitFor(type: AllHealthType): String = when (type) {
        AllHealthType.STEPS -> "步"
        AllHealthType.HEART_RATE, AllHealthType.RESTING_HEART_RATE -> "bpm"
        AllHealthType.OXYGEN_SATURATION, AllHealthType.BODY_FAT -> "%"
        AllHealthType.BODY_TEMPERATURE -> "°C"
        AllHealthType.WEIGHT -> "kg"
        AllHealthType.HEIGHT -> "cm"
        AllHealthType.DISTANCE -> "m"
        AllHealthType.ACTIVE_CALORIES, AllHealthType.TOTAL_CALORIES -> "kcal"
        AllHealthType.RESPIRATORY_RATE -> "次/分"
        AllHealthType.HYDRATION -> "L"
        AllHealthType.BLOOD_PRESSURE -> "mmHg"
        AllHealthType.BLOOD_GLUCOSE -> "mmol/L"
        AllHealthType.FLOORS -> "层"
        AllHealthType.SPEED -> "m/s"
        AllHealthType.POWER, AllHealthType.BASAL_METABOLIC_RATE -> "W"
        AllHealthType.SLEEP -> "min"
        else -> ""
    }

    private fun categoryHint(type: AllHealthType, record: Record): HealthCategory? = when {
        type == AllHealthType.RESTING_HEART_RATE -> HealthCategory.RESTING
        type == AllHealthType.HEART_RATE -> HealthCategory.CONTINUOUS
        record is ExerciseSessionRecord -> when (record.exerciseType) {
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
            ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> HealthCategory.WALKING
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> HealthCategory.RUNNING
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> HealthCategory.CYCLING
            else -> HealthCategory.OTHER
        }
        else -> null
    }

    private fun sleepCategories(record: SleepSessionRecord): Set<HealthCategory> {
        val out = LinkedHashSet<HealthCategory>()
        for (stage in record.stages) {
            when (stage.stage) {
                SleepSessionRecord.STAGE_TYPE_DEEP -> out += HealthCategory.DEEP
                SleepSessionRecord.STAGE_TYPE_LIGHT -> out += HealthCategory.LIGHT
                SleepSessionRecord.STAGE_TYPE_REM -> out += HealthCategory.REM
                SleepSessionRecord.STAGE_TYPE_AWAKE,
                SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> out += HealthCategory.AWAKE
                else -> out += HealthCategory.UNSPECIFIED
            }
        }
        if (out.isEmpty()) out += HealthCategory.UNSPECIFIED
        return out
    }

    private fun deviceLabel(device: Device?): String? {
        if (device == null) return null
        val parts = listOfNotNull(
            device.manufacturer?.takeIf { it.isNotBlank() },
            device.model?.takeIf { it.isNotBlank() }
        )
        if (parts.isNotEmpty()) return parts.joinToString(" ")
        return when (device.type) {
            Device.TYPE_WATCH -> "Watch"
            Device.TYPE_FITNESS_BAND -> "Fitness Band"
            Device.TYPE_PHONE -> "Phone"
            Device.TYPE_SCALE -> "Scale"
            Device.TYPE_RING -> "Ring"
            Device.TYPE_CHEST_STRAP -> "Chest Strap"
            Device.TYPE_HEAD_MOUNTED -> "Head Mounted"
            Device.TYPE_SMART_DISPLAY -> "Smart Display"
            else -> "Unknown device"
        }
    }

    private fun deviceTypeHint(type: Int?): String? = when (type) {
        Device.TYPE_WATCH -> "WATCH"
        Device.TYPE_FITNESS_BAND -> "FITNESS_BAND"
        Device.TYPE_PHONE -> "PHONE"
        Device.TYPE_SCALE -> "SCALE"
        Device.TYPE_RING -> "RING"
        Device.TYPE_CHEST_STRAP -> "CHEST_STRAP"
        else -> null
    }

    companion object {
        const val READ_WINDOW_DAYS = 180L
        const val MAX_RECORDS_PER_TYPE = 2000
        private const val PAGE_SIZE = 500
    }
}
