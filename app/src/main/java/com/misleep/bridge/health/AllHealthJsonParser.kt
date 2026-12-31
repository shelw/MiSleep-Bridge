package com.misleep.bridge.health

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class AllHealthParseError(
    val code: String,
    val message: String,
    val recordId: String? = null
)

data class AllHealthParseResult(
    val format: String?,
    val version: Int?,
    val source: String?,
    val records: List<AllHealthRecord>,
    val errors: List<AllHealthParseError>
)

/**
 * Parser for MiSleep Bridge's own synthetic all-health JSON fixture.
 *
 * It deliberately requires testOnly/test markers. It does not claim to parse
 * any Xiaomi export format; future official formats must be adapted into this
 * model by a separate adapter.
 */
object AllHealthJsonParser {
    const val FORMAT_NAME = "misleep-health-json"
    const val FORMAT_VERSION = 1

    private data class Times(
        val start: Instant?,
        val end: Instant?,
        val startOffset: ZoneOffset?,
        val endOffset: ZoneOffset?,
        val time: Instant?,
        val offset: ZoneOffset?
    )

    fun parse(json: String): AllHealthParseResult {
        val errors = mutableListOf<AllHealthParseError>()
        val records = mutableListOf<AllHealthRecord>()
        val root: JsonObject = try {
            JsonParser.parseString(json).asJsonObject
        } catch (t: Throwable) {
            return AllHealthParseResult(
                null,
                null,
                null,
                emptyList(),
                listOf(AllHealthParseError("FORMAT_ERROR", "JSON 根节点不是对象: ${t.message}"))
            )
        }

        val format = root.string("format")
        val version = root.number("version")?.toInt()
        if (format != FORMAT_NAME) {
            errors += AllHealthParseError("FORMAT_ERROR", "不支持的 format: $format")
        }
        if (version != FORMAT_VERSION) {
            errors += AllHealthParseError("FORMAT_ERROR", "不支持的 version: $version")
        }
        if (root.bool("testOnly") != true) {
            errors += AllHealthParseError("TEST_MARKER_REQUIRED", "全健康测试解析器只接受 testOnly=true")
        }
        val source = root.string("source")?.takeIf { it.isNotBlank() }
        if (source == null) {
            errors += AllHealthParseError("SOURCE_MISSING", "缺少 source")
        }
        val array = root.array("records")
        if (array == null) {
            errors += AllHealthParseError("RECORDS_MISSING", "缺少 records 数组")
        }

        val seen = mutableSetOf<String>()
        if (array != null) {
            for (index in 0 until array.size()) {
                val element = array[index]
                val obj = element.takeIf { it.isJsonObject }?.asJsonObject
                if (obj == null) {
                    errors += AllHealthParseError("RECORD_FORMAT", "第 ${index + 1} 条不是对象")
                    continue
                }
                val fallbackId = "#${index + 1}"
                val id = obj.string("id")?.takeIf { it.isNotBlank() } ?: fallbackId
                try {
                    if (id == fallbackId) throw IllegalArgumentException("缺少 id")
                    if (obj.bool("test") != true) throw IllegalArgumentException("测试记录必须包含 test=true")
                    val typeName = obj.string("type")
                        ?: throw IllegalArgumentException("缺少 type")
                    val type = AllHealthType.fromJsonName(typeName)
                        ?: throw IllegalArgumentException("不支持的类型: $typeName")
                    val notes = obj.string("notes")
                        ?: throw IllegalArgumentException("缺少 notes")
                    if (!notes.contains("TEST", ignoreCase = true)) {
                        throw IllegalArgumentException("notes 必须明确包含 TEST 标记")
                    }
                    val times = parseTimes(type, obj)
                    validatePayload(type, obj, times)
                    val key = "${type.jsonName}:$id"
                    if (!seen.add(key)) {
                        throw IllegalArgumentException("重复的记录 id: $id")
                    }
                    records += AllHealthRecord(
                        id = id,
                        type = type,
                        start = times.start,
                        end = times.end,
                        startOffset = times.startOffset,
                        endOffset = times.endOffset,
                        time = times.time,
                        offset = times.offset,
                        notes = notes,
                        payload = obj
                    )
                } catch (t: Throwable) {
                    errors += AllHealthParseError(
                        "RECORD_ERROR",
                        t.message ?: t.javaClass.simpleName,
                        id
                    )
                }
            }
        }
        if (array != null && array.size() == 0) {
            errors += AllHealthParseError("RECORDS_EMPTY", "records 不能为空")
        }
        return AllHealthParseResult(format, version, source, records, errors)
    }

    private fun parseTimes(type: AllHealthType, obj: JsonObject): Times {
        if (type.interval) {
            val startOdt = OffsetDateTime.parse(
                obj.string("start") ?: throw IllegalArgumentException("缺少 start")
            )
            val endOdt = OffsetDateTime.parse(
                obj.string("end") ?: throw IllegalArgumentException("缺少 end")
            )
            val start = startOdt.toInstant()
            val end = endOdt.toInstant()
            if (!start.isBefore(end)) {
                throw IllegalArgumentException("start 必须早于 end")
            }
            return Times(
                start, end,
                startOdt.offset, endOdt.offset,
                null, null
            )
        }
        val timeOdt = OffsetDateTime.parse(
            obj.string("time") ?: throw IllegalArgumentException("缺少 time")
        )
        return Times(
            null, null, null, null,
            timeOdt.toInstant(), timeOdt.offset
        )
    }

    private fun validatePayload(type: AllHealthType, obj: JsonObject, times: Times) {
        fun needNumber(name: String, min: Double? = null, max: Double? = null): Double {
            val value = obj.number(name)
                ?: throw IllegalArgumentException("缺少数字字段 $name")
            if (min != null && value < min) throw IllegalArgumentException("$name 不能小于 $min")
            if (max != null && value > max) throw IllegalArgumentException("$name 不能大于 $max")
            return value
        }

        fun validateSamples(valueName: String, min: Double, max: Double) {
            val samples = obj.array("samples")
                ?: throw IllegalArgumentException("缺少 samples 数组")
            if (samples.size() == 0) throw IllegalArgumentException("samples 不能为空")
            val start = times.start ?: throw IllegalArgumentException("缺少 start")
            val end = times.end ?: throw IllegalArgumentException("缺少 end")
            for (element in samples) {
                val sample = element.takeIf { it.isJsonObject }?.asJsonObject
                    ?: throw IllegalArgumentException("sample 不是对象")
                val time = OffsetDateTime.parse(
                    sample.string("time") ?: throw IllegalArgumentException("sample 缺少 time")
                ).toInstant()
                if (time.isBefore(start) || time.isAfter(end)) {
                    throw IllegalArgumentException("sample 时间超出会话范围")
                }
                val value = sample.number(valueName)
                    ?: throw IllegalArgumentException("sample 缺少 $valueName")
                if (value < min || value > max) {
                    throw IllegalArgumentException("sample.$valueName 超出范围")
                }
            }
        }

        when (type) {
            AllHealthType.STEPS -> needNumber("count", 0.0, 1_000_000.0)
            AllHealthType.HEART_RATE -> validateSamples("bpm", 1.0, 300.0)
            AllHealthType.RESTING_HEART_RATE -> needNumber("bpm", 1.0, 300.0)
            AllHealthType.ACTIVE_CALORIES, AllHealthType.TOTAL_CALORIES ->
                needNumber("kcal", 0.0, 100_000.0)
            AllHealthType.DISTANCE -> needNumber("meters", 0.0, 1_000_000.0)
            AllHealthType.OXYGEN_SATURATION -> needNumber("percent", 0.0, 100.0)
            AllHealthType.RESPIRATORY_RATE -> needNumber("breathsPerMinute", 0.0, 100.0)
            AllHealthType.BODY_TEMPERATURE -> needNumber("celsius", 25.0, 45.0)
            AllHealthType.WEIGHT -> needNumber("kg", 1.0, 500.0)
            AllHealthType.HEIGHT -> needNumber("meters", 0.3, 3.0)
            AllHealthType.BODY_FAT -> needNumber("percent", 0.0, 100.0)
            AllHealthType.BASAL_METABOLIC_RATE -> needNumber("watts", 0.0, 10_000.0)
            AllHealthType.EXERCISE -> {
                if (obj.string("exerciseType").isNullOrBlank()) {
                    throw IllegalArgumentException("缺少 exerciseType")
                }
            }
            AllHealthType.HYDRATION -> needNumber("liters", 0.0, 20.0)
            AllHealthType.BLOOD_PRESSURE -> {
                val systolic = needNumber("systolic", 20.0, 200.0)
                val diastolic = needNumber("diastolic", 10.0, 180.0)
                if (systolic <= diastolic) {
                    throw IllegalArgumentException("systolic 必须大于 diastolic")
                }
            }
            AllHealthType.BLOOD_GLUCOSE -> needNumber("mmolPerLiter", 0.0, 50.0)
            AllHealthType.FLOORS -> needNumber("floors", 0.0, 1_000.0)
            AllHealthType.SPEED -> validateSamples("metersPerSecond", 0.0, 500.0)
            AllHealthType.POWER -> validateSamples("watts", 0.0, 5_000.0)
            AllHealthType.SLEEP -> validateSleepStages(obj, times)
        }
    }

    private fun validateSleepStages(obj: JsonObject, times: Times) {
        val stages = obj.array("stages")
            ?: throw IllegalArgumentException("睡眠记录缺少 stages")
        if (stages.size() == 0) throw IllegalArgumentException("睡眠 stages 不能为空")
        val start = times.start ?: throw IllegalArgumentException("缺少 start")
        val end = times.end ?: throw IllegalArgumentException("缺少 end")
        val parsed = mutableListOf<Triple<Instant, Instant, String>>()
        for (element in stages) {
            val stage = element.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw IllegalArgumentException("stage 不是对象")
            val stageStart = OffsetDateTime.parse(
                stage.string("start") ?: throw IllegalArgumentException("stage 缺少 start")
            ).toInstant()
            val stageEnd = OffsetDateTime.parse(
                stage.string("end") ?: throw IllegalArgumentException("stage 缺少 end")
            ).toInstant()
            if (!stageStart.isBefore(stageEnd)) {
                throw IllegalArgumentException("stage start 必须早于 end")
            }
            if (stageStart.isBefore(start) || stageEnd.isAfter(end)) {
                throw IllegalArgumentException("stage 超出睡眠会话范围")
            }
            val stageType = stage.string("type")
                ?: throw IllegalArgumentException("stage 缺少 type")
            val normalized = stageType.uppercase()
            if (normalized !in setOf("AWAKE", "LIGHT", "DEEP", "REM")) {
                throw IllegalArgumentException("不支持的睡眠阶段: $stageType")
            }
            parsed += Triple(stageStart, stageEnd, normalized)
        }
        val sorted = parsed.sortedBy { it.first }
        for (i in 0 until sorted.lastIndex) {
            if (sorted[i].second.isAfter(sorted[i + 1].first)) {
                throw IllegalArgumentException("睡眠阶段时间重叠")
            }
        }
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.number(name: String): Double? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble

    private fun JsonObject.bool(name: String): Boolean? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun JsonObject.array(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray
}
