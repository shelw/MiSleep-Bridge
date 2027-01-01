package com.misleep.bridge.xiaomilogin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.misleep.bridge.data.local.LocalHeartRateSample
import com.misleep.bridge.data.local.LocalSources

data class HeartRateParseResult(
    val samples: List<LocalHeartRateSample>,
    val errors: List<String>
)

/**
 * Real heart_rate / single_heart_rate parser.
 *
 * The phone-mirror SID preference follows the public Mi Fitness parser in
 * ilyasaftr/better-mi-fitness-sync (MIT, Copyright (c) 2026 Ilyasa Fathur
 * Rahman). See THIRD_PARTY_NOTICES.md at the repository root.
 *
 * Mi stores `bpm` (older rows may use `hr`) and an optional timezone in
 * 15-minute units. Only physically plausible values are accepted; the raw
 * value JSON is retained for every accepted row. Phone mirror rows are kept
 * in the raw store but lose a same-timestamp tie to a wearable row.
 */
object XiaomiHeartRateParser {

    fun parse(
        rows: List<XiaomiFitnessRow>,
        source: String = LocalSources.XIAOMI_CLOUD,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): HeartRateParseResult {
        val errors = ArrayList<String>()
        val byTimestamp = LinkedHashMap<Long, LocalHeartRateSample>()
        for (row in rows) {
            val json = parseObject(row.valueJson)
            if (json == null) {
                errors += "心率记录 JSON 无法解析"
                continue
            }
            val ts = json.optLong("time") ?: row.timeSec
            if (ts < MIN_EPOCH_SEC || ts > nowSec + 86400L) {
                errors += "心率记录时间超出范围"
                continue
            }
            val bpm = (json.optNumber("bpm") ?: json.optNumber("hr"))?.toInt()
            if (bpm == null || bpm !in MIN_BPM..MAX_BPM) {
                errors += "心率数值超出范围"
                continue
            }
            val sid = row.sid ?: json.string("sid")
            val phone = isPhoneStream(sid)
            val tz = json.optNumber("timezone")?.toInt()
            val update = row.updateTimeSec ?: json.optLong("update_time")
            val sample = LocalHeartRateSample(
                source = source,
                ts = ts,
                bpm = bpm,
                sid = sid,
                tzQuarters = tz,
                updateTime = update,
                rawJson = row.valueJson,
                fingerprint = FingerprintUtil.sha256(
                    row.valueJson, ts.toString(), bpm.toString(), sid.orEmpty(),
                    tz?.toString().orEmpty(), update?.toString().orEmpty()
                ),
                phone = phone
            )
            val previous = byTimestamp[ts]
            if (previous == null || prefer(sample, previous)) {
                byTimestamp[ts] = sample
            }
        }
        return HeartRateParseResult(
            samples = byTimestamp.values.sortedBy { it.ts },
            errors = errors
        )
    }

    private fun prefer(candidate: LocalHeartRateSample, previous: LocalHeartRateSample): Boolean {
        if (candidate.phone != previous.phone) return !candidate.phone
        val candidateUpdate = candidate.updateTime ?: 0L
        val previousUpdate = previous.updateTime ?: 0L
        if (candidateUpdate != previousUpdate) return candidateUpdate > previousUpdate
        // Same timestamp, same tier: keep the later row in the fetch order.
        return true
    }

    private fun parseObject(text: String): JsonObject? = try {
        val element = JsonParser.parseString(text)
        if (element.isJsonObject) element.asJsonObject else null
    } catch (_: Throwable) {
        // Some rows are double-encoded JSON strings.
        try {
            val inner = JsonParser.parseString(text).asString
            val element = JsonParser.parseString(inner)
            if (element.isJsonObject) element.asJsonObject else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun isPhoneStream(sid: String?): Boolean =
        sid?.startsWith("hlth.gen_") == true || sid?.startsWith("xiaomisports_app") == true

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.optNumber(name: String): Double? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.toDoubleOrNull()

    private fun JsonObject.optLong(name: String): Long? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.toLongOrNull()

    private const val MIN_EPOCH_SEC = 946_684_800L       // 2000-01-01
    private const val MIN_BPM = 20
    private const val MAX_BPM = 260
}
