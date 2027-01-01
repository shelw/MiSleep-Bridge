package com.misleep.bridge.xiaomilogin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.misleep.bridge.core.json.ParseError
import com.misleep.bridge.core.json.ParseResult
import com.misleep.bridge.core.model.SleepSession
import com.misleep.bridge.core.model.SleepStage
import com.misleep.bridge.core.model.SleepStageType
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Converts real Xiaomi sleep rows into the source-independent core model.
 *
 * The segment_details/phone-stream handling follows the public Mi Fitness
 * parser in ilyasaftr/better-mi-fitness-sync (MIT, Copyright (c) 2026 Ilyasa
 * Fathur Rahman). See THIRD_PARTY_NOTICES.md at the repository root.
 *
 * The parser is deliberately conservative:
 *  - unknown sleep states (including state 6) are skipped, never guessed;
 *  - stages outside the reported session are skipped;
 *  - overlapping stages are dropped rather than making the whole session
 *    fail validation;
 *  - phone-inferred streams (`hlth.gen_*`) are dropped when a richer
 *    wearable session overlaps them;
 *  - no value is synthesized when a field is absent.
 */
object XiaomiCloudSleepParser {

    private const val MAX_SESSION_SECONDS = 36L * 3600L

    private data class Candidate(
        val session: SleepSession,
        val phone: Boolean,
        val rich: Boolean
    )

    fun parse(
        rows: List<XiaomiSleepRow>,
        zone: ZoneId,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): ParseResult {
        val candidates = ArrayList<Candidate>()
        val errors = ArrayList<ParseError>()
        rows.forEachIndexed { index, row ->
            try {
                parseRow(row, zone)?.forEach { candidates += it }
            } catch (t: Throwable) {
                errors += ParseError(
                    index = index,
                    code = "XIAOMI_SLEEP_PARSE",
                    message = "sleep row ${index} 解析失败（${t.javaClass.simpleName}）",
                    recordId = row.sid
                )
            }
        }
        return ParseResult(
            source = SOURCE_ID,
            exportedAt = Instant.ofEpochSecond(nowSec),
            sessions = dedupe(candidates),
            errors = errors
        )
    }

    private fun parseRow(row: XiaomiSleepRow, zone: ZoneId): List<Candidate>? {
        val root = parseObject(row.valueJson) ?: return null
        val segments = root.optArray("segment_details")
            ?.mapNotNull { it.takeIf { el -> el.isJsonObject }?.asJsonObject }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(root)
        val out = ArrayList<Candidate>()
        for (segment in segments) {
            val startSec = longField(segment, "bedtime") ?: continue
            val endSec = longField(segment, "wake_up_time")
                ?: longField(segment, "wakeup_time")
                ?: longField(segment, "device_wake_up_time")
                ?: row.timeSec
            if (endSec <= startSec || endSec - startSec > MAX_SESSION_SECONDS) continue
            val start = Instant.ofEpochSecond(startSec)
            val end = Instant.ofEpochSecond(endSec)
            val offset = offsetOf(segment, start, zone)
            val rawStages = segment.optArray("items")?.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val item = el.asJsonObject
                val stageStartSec = longField(item, "start_time")
                    ?: longField(item, "start")
                    ?: return@mapNotNull null
                val stageEndSec = longField(item, "end_time")
                    ?: longField(item, "end")
                    ?: return@mapNotNull null
                val state = intField(item, "state") ?: intField(item, "sleep_state")
                    ?: return@mapNotNull null
                val type = when (state) {
                    2 -> SleepStageType.DEEP
                    3 -> SleepStageType.LIGHT
                    4 -> SleepStageType.REM
                    5 -> SleepStageType.AWAKE
                    else -> return@mapNotNull null
                }
                if (stageStartSec < startSec || stageEndSec > endSec || stageEndSec <= stageStartSec) {
                    return@mapNotNull null
                }
                SleepStage(
                    start = Instant.ofEpochSecond(stageStartSec),
                    end = Instant.ofEpochSecond(stageEndSec),
                    type = type
                )
            }?.sortedBy { it.start }.orEmpty()

            val cleanStages = ArrayList<SleepStage>()
            for (stage in rawStages) {
                val previous = cleanStages.lastOrNull()
                if (previous == null || !previous.end.isAfter(stage.start)) {
                    cleanStages += stage
                }
            }
            val segmentSid = stringField(segment, "sid")
            val sid = segmentSid ?: row.sid
            val phone = isPhoneStream(sid) || isPhoneStream(segmentSid)
            val rich = cleanStages.any { it.type != SleepStageType.AWAKE } ||
                (intField(segment, "sleep_deep_duration") ?: 0) > 0 ||
                (intField(segment, "sleep_light_duration") ?: 0) > 0 ||
                (intField(segment, "sleep_rem_duration") ?: 0) > 0 ||
                intField(segment, "avg_hr") != null
            val recordId = stringField(segment, "id")
                ?: stringField(segment, "session_id")
                ?: listOfNotNull(
                    sid,
                    startSec.toString(),
                    endSec.toString(),
                    intField(segment, "timezone")?.toString()
                ).joinToString(":")
            val session = SleepSession(
                source = SOURCE_ID,
                sourceRecordId = recordId,
                start = start,
                end = end,
                startZoneOffset = offset,
                endZoneOffset = offset,
                stages = cleanStages,
                title = "小米睡眠",
                notes = "小米云端 sleep 接口（非官方）",
                updatedAt = row.updateTimeSec?.let { Instant.ofEpochSecond(it) } ?: end,
                metadata = buildMap {
                    sid?.let { put("sid", it) }
                    put("key", row.key)
                    put("parser", "xiaomi-cloud-sleep-v1")
                }
            )
            out += Candidate(session, phone, rich)
        }
        return out
    }

    private fun dedupe(candidates: List<Candidate>): List<SleepSession> {
        val ranked = candidates.sortedWith(
            compareBy<Candidate> { it.phone }
                .thenBy { !it.rich }
                .thenByDescending { it.session.stages.size }
                .thenBy { it.session.start }
        )
        val kept = ArrayList<Candidate>()
        for (candidate in ranked) {
            val duplicate = kept.any { existing ->
                val overlap = overlapFraction(existing.session, candidate.session)
                overlap > 0.0 && (
                    (candidate.phone && !existing.phone) ||
                        (!candidate.rich && existing.rich) ||
                        overlap >= 0.5
                    )
            }
            if (!duplicate) kept += candidate
        }
        return kept.map { it.session }.sortedBy { it.start }
    }

    private fun overlapFraction(a: SleepSession, b: SleepSession): Double {
        val overlap = minOf(a.end, b.end).epochSecond - maxOf(a.start, b.start).epochSecond
        if (overlap <= 0) return 0.0
        val shorter = minOf(
            a.end.epochSecond - a.start.epochSecond,
            b.end.epochSecond - b.start.epochSecond
        )
        return if (shorter <= 0) 0.0 else overlap.toDouble() / shorter.toDouble()
    }

    private fun offsetOf(segment: JsonObject, start: Instant, zone: ZoneId): ZoneOffset {
        val quarters = intField(segment, "timezone")
        if (quarters != null) {
            runCatching {
                return ZoneOffset.ofTotalSeconds(quarters * 15 * 60)
            }
        }
        return zone.rules.getOffset(start)
    }

    private fun isPhoneStream(sid: String?): Boolean =
        sid != null && (
            sid.startsWith("hlth.gen_") ||
                sid.startsWith("xiaomisports_app")
            )

    private fun parseObject(raw: String): JsonObject? = try {
        val parsed = JsonParser.parseString(raw)
        if (parsed.isJsonObject) parsed.asJsonObject else null
    } catch (_: Throwable) {
        null
    }

    private fun longField(obj: JsonObject, vararg names: String): Long? {
        for (name in names) {
            val value = obj.get(name)?.takeIf { it.isJsonPrimitive } ?: continue
            value.asString.toLongOrNull()?.let { return it }
        }
        return null
    }

    private fun intField(obj: JsonObject, vararg names: String): Int? =
        longField(obj, *names)?.toInt()

    private fun stringField(obj: JsonObject, name: String): String? =
        obj.get(name)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }

    private fun JsonObject.optArray(name: String) =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    const val SOURCE_ID = "xiaomi-cloud-sleep"
}
