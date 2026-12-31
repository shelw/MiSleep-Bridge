package com.misleep.bridge.core.json

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.misleep.bridge.core.model.SleepSession
import com.misleep.bridge.core.model.SleepStage
import com.misleep.bridge.core.model.SleepStageType
import com.misleep.bridge.core.validation.SleepValidator
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Parser for MiSleep Bridge's generic JSON sleep interchange format.
 *
 * This is deliberately NOT a Xiaomi Mi Fitness export parser. Xiaomi and
 * other future export formats must first be translated by an adapter that
 * implements SleepDataAdapter; the adapter can then use this parser or emit
 * SleepSession directly.
 */
object SleepJsonParser {
    const val FORMAT_NAME = "misleep-sleep-json"
    const val FORMAT_VERSION = 1

    private class ParseException(
        val code: String,
        message: String
    ) : Exception(message)

    fun parse(json: String): ParseResult {
        val rootElement = try {
            JsonParser.parseString(json)
        } catch (t: Throwable) {
            return ParseResult(
                source = null,
                exportedAt = null,
                sessions = emptyList(),
                errors = listOf(
                    ParseError(
                        index = null,
                        code = "ROOT_JSON_SYNTAX",
                        message = "root is not valid JSON: ${t.message}"
                    )
                )
            )
        }

        if (!rootElement.isJsonObject) {
            return rootFailure("ROOT_NOT_OBJECT", "JSON root must be an object")
        }
        val root = rootElement.asJsonObject

        val format: String
        val version: Int
        val source: String
        val exportedAt: Instant
        val sessionsArray: JsonArray
        try {
            format = root.requiredString("format")
            version = root.requiredInt("version")
            source = root.requiredString("source")
            exportedAt = parseTimestamp(root.requiredString("exportedAt"), "exportedAt")
            if (format != FORMAT_NAME) {
                return rootFailure(
                    "UNSUPPORTED_FORMAT",
                    "unsupported format '$format'; expected '$FORMAT_NAME'"
                )
            }
            if (version != FORMAT_VERSION) {
                return rootFailure(
                    "UNSUPPORTED_VERSION",
                    "unsupported format version $version; expected $FORMAT_VERSION"
                )
            }
            if (source.isBlank()) {
                return rootFailure("MISSING_SOURCE", "root source must not be blank")
            }
        } catch (e: ParseException) {
            return rootFailure(e.code, e.message ?: "invalid root")
        }

        val sessionsElement = root.get("sessions")
            ?: return ParseResult(
                source = source,
                exportedAt = exportedAt,
                sessions = emptyList(),
                errors = listOf(
                    ParseError(null, "MISSING_SESSIONS", "root field 'sessions' is required")
                )
            )
        if (!sessionsElement.isJsonArray) {
            return ParseResult(
                source = source,
                exportedAt = exportedAt,
                sessions = emptyList(),
                errors = listOf(
                    ParseError(null, "INVALID_FIELD_TYPE", "root field 'sessions' must be an array")
                )
            )
        }
        sessionsArray = sessionsElement.asJsonArray

        val sessions = mutableListOf<SleepSession>()
        val errors = mutableListOf<ParseError>()

        for ((index, element) in sessionsArray.withIndex()) {
            val rawId = element.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.get("id")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString
                ?.takeIf { it.isNotBlank() }
            if (!element.isJsonObject) {
                errors += ParseError(index, "SESSION_NOT_OBJECT", "session must be an object", rawId)
                continue
            }
            try {
                val session = parseSession(element.asJsonObject, source, exportedAt)
                val issues = SleepValidator.validate(session)
                if (issues.isEmpty()) {
                    sessions += session
                } else {
                    for (issue in issues) {
                        errors += ParseError(
                            index = index,
                            code = "VALIDATION_${issue.code.name}",
                            message = issue.message,
                            recordId = session.sourceRecordId
                        )
                    }
                }
            } catch (e: ParseException) {
                errors += ParseError(index, e.code, e.message ?: "invalid session", rawId)
            }
        }

        return ParseResult(
            source = source,
            exportedAt = exportedAt,
            sessions = sessions,
            errors = errors
        )
    }

    private fun parseSession(
        obj: JsonObject,
        rootSource: String,
        exportedAt: Instant
    ): SleepSession {
        val id = obj.optionalString("id")?.takeIf { it.isNotBlank() }
        val sessionSource = obj.optionalString("source")?.let {
            if (it.isBlank()) throw ParseException("INVALID_SOURCE", "session source must not be blank")
            it
        } ?: rootSource

        val startText = obj.requiredString("start")
        val endText = obj.requiredString("end")
        val startOdt = parseOffsetDateTime(startText, "start")
        val endOdt = parseOffsetDateTime(endText, "end")
        val start = startOdt.toInstant()
        val end = endOdt.toInstant()

        val timezone = obj.optionalString("timezone")?.let {
            if (it.isBlank()) throw ParseException("INVALID_TIMEZONE", "timezone must not be blank")
            it
        }
        val (startOffset, endOffset) = if (timezone == null) {
            startOdt.offset to endOdt.offset
        } else {
            val zone = try {
                ZoneId.of(timezone)
            } catch (t: Exception) {
                throw ParseException("INVALID_TIMEZONE", "invalid timezone '$timezone'")
            }
            zone.rules.getOffset(start) to zone.rules.getOffset(end)
        }

        val updatedAt = obj.optionalString("updatedAt")?.let {
            parseTimestamp(it, "updatedAt")
        } ?: exportedAt

        val stages = parseStages(obj)

        return SleepSession(
            source = sessionSource,
            sourceRecordId = id,
            start = start,
            end = end,
            startZoneOffset = startOffset,
            endZoneOffset = endOffset,
            stages = stages,
            title = obj.optionalString("title"),
            notes = obj.optionalString("notes"),
            updatedAt = updatedAt,
            metadata = parseMetadata(obj)
        )
    }

    private fun parseStages(obj: JsonObject): List<SleepStage> {
        val stagesElement = obj.get("stages") ?: return emptyList()
        if (stagesElement.isJsonNull) return emptyList()
        if (!stagesElement.isJsonArray) {
            throw ParseException("INVALID_FIELD_TYPE", "field 'stages' must be an array")
        }
        val stages = mutableListOf<SleepStage>()
        for ((index, element) in stagesElement.asJsonArray.withIndex()) {
            if (!element.isJsonObject) {
                throw ParseException("STAGE_NOT_OBJECT", "stages[$index] must be an object")
            }
            val stageObj = element.asJsonObject
            val start = parseTimestamp(stageObj.requiredString("start"), "stages[$index].start")
            val end = parseTimestamp(stageObj.requiredString("end"), "stages[$index].end")
            val rawType = stageObj.requiredString("type")
            val type = try {
                SleepStageType.valueOf(rawType.trim().uppercase(Locale.ROOT))
            } catch (t: IllegalArgumentException) {
                throw ParseException(
                    "UNSUPPORTED_STAGE_TYPE",
                    "stages[$index].type '$rawType' must be one of AWAKE, LIGHT, DEEP, REM"
                )
            }
            stages += SleepStage(start = start, end = end, type = type)
        }
        return stages
    }

    private fun parseMetadata(obj: JsonObject): Map<String, String> {
        val metadataElement = obj.get("metadata") ?: return emptyMap()
        if (metadataElement.isJsonNull) return emptyMap()
        if (!metadataElement.isJsonObject) {
            throw ParseException("INVALID_FIELD_TYPE", "field 'metadata' must be an object")
        }
        val result = linkedMapOf<String, String>()
        for ((key, value) in metadataElement.asJsonObject.entrySet()) {
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) {
                throw ParseException(
                    "INVALID_FIELD_TYPE",
                    "metadata.$key must be a string"
                )
            }
            result[key] = value.asString
        }
        return result
    }

    private fun rootFailure(code: String, message: String): ParseResult =
        ParseResult(
            source = null,
            exportedAt = null,
            sessions = emptyList(),
            errors = listOf(ParseError(null, code, message))
        )

    private fun parseTimestamp(text: String, field: String): Instant =
        parseOffsetDateTime(text, field).toInstant()

    private fun parseOffsetDateTime(text: String, field: String): OffsetDateTime {
        return try {
            OffsetDateTime.parse(text)
        } catch (t: DateTimeParseException) {
            throw ParseException(
                "INVALID_TIMESTAMP",
                "$field must be ISO-8601 with an explicit offset, e.g. 2025-03-01T01:00:00+08:00: '$text'"
            )
        }
    }

    private fun JsonObject.requiredString(name: String): String {
        val element = get(name)
            ?: throw ParseException("MISSING_FIELD", "missing required field '$name'")
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) {
            throw ParseException("INVALID_FIELD_TYPE", "field '$name' must be a string")
        }
        return element.asString
    }

    private fun JsonObject.optionalString(name: String): String? {
        val element = get(name) ?: return null
        if (element.isJsonNull) return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) {
            throw ParseException("INVALID_FIELD_TYPE", "field '$name' must be a string")
        }
        return element.asString
    }

    private fun JsonObject.requiredInt(name: String): Int {
        val element = get(name)
            ?: throw ParseException("MISSING_FIELD", "missing required field '$name'")
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) {
            throw ParseException("INVALID_FIELD_TYPE", "field '$name' must be a number")
        }
        return try {
            element.asInt
        } catch (t: Throwable) {
            throw ParseException("INVALID_FIELD_TYPE", "field '$name' must be an integer")
        }
    }
}
