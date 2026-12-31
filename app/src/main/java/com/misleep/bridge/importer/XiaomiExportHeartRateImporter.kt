package com.misleep.bridge.importer

import android.content.Context
import com.google.gson.JsonParser
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalHeartRateSample
import com.misleep.bridge.data.local.LocalSources
import com.misleep.bridge.xiaomilogin.FingerprintUtil
import java.io.BufferedReader
import java.io.File

/**
 * Imports historical heart-rate rows from the already-decrypted Xiaomi export
 * CSV into the local master database (source "xiaomi_export").
 *
 * The raw CSV is only read; it is never modified. Rows are streamed in
 * batches so the multi-hundred-thousand-row table does not need to be held
 * in memory.
 */
class XiaomiExportHeartRateImporter(private val context: Context) {

    data class Result(
        val success: Boolean,
        val scanned: Long,
        val inserted: Int,
        val updated: Int,
        val duplicates: Int,
        val skipped: Long,
        val message: String
    )

    fun import(onProgress: (String) -> Unit = {}): Result {
        val summary = XiaomiImportSummaryStore.load(context)
            ?: return Result(false, 0, 0, 0, 0, 0, "尚未导入小米导出 ZIP")
        val dir = resolveDir(summary)
            ?: return Result(false, 0, 0, 0, 0, 0, "小米导出目录不存在，请重新导入加密 ZIP")
        val main = findMainCsv(dir)
            ?: return Result(false, 0, 0, 0, 0, 0, "未找到小米运动健康主表 CSV")
        val repo = LocalHealthRepository(context)
        var scanned = 0L
        var skipped = 0L
        val stats = arrayOf(0, 0, 0, 0) // inserted, updated, duplicates, revised
        val batch = ArrayList<LocalHeartRateSample>(BATCH_SIZE)
        val nowSec = System.currentTimeMillis() / 1000L
        var lastReport = 0L

        fun flush() {
            if (batch.isEmpty()) return
            val s = repo.upsertHeartRatesFast(batch)
            stats[0] += s.inserted
            stats[1] += s.updated
            stats[2] += s.duplicates
            stats[3] += s.revised
            batch.clear()
        }

        try {
            BufferedReader(main.reader(Charsets.UTF_8), 1 shl 20).use { reader ->
                var header: List<String>? = null
                var sidIdx = -1
                var keyIdx = -1
                var timeIdx = -1
                var valueIdx = -1
                var updateIdx = -1
                while (true) {
                    val raw = reader.readLine() ?: break
                    if (raw.isBlank()) continue
                    val fields = try {
                        XiaomiFitnessCsvParser.splitRow(raw)
                    } catch (_: Throwable) {
                        continue
                    }
                    if (fields.isEmpty()) continue
                    if (header == null) {
                        header = fields.map { it.trim().lowercase() }
                        sidIdx = header.indexOf("sid")
                        keyIdx = header.indexOf("key")
                        timeIdx = header.indexOf("time")
                        valueIdx = header.indexOf("value")
                        updateIdx = header.indexOf("updatetime").let {
                            if (it >= 0) it else header.indexOf("uptimedata")
                        }
                        if (keyIdx < 0 || timeIdx < 0 || valueIdx < 0) {
                            return Result(false, 0, 0, 0, 0, 0, "CSV 表头无法识别")
                        }
                        continue
                    }
                    if (fields.size <= maxOf(keyIdx, timeIdx, valueIdx)) {
                        skipped++
                        continue
                    }
                    val key = fields[keyIdx].trim()
                    if (key != "heart_rate" && key != "single_heart_rate") continue
                    scanned++
                    val time = fields[timeIdx].trim().toLongOrNull()
                    if (time == null || time < MIN_EPOCH || time > nowSec + 86400L) {
                        skipped++
                        continue
                    }
                    val valueText = fields[valueIdx].trim()
                    val bpm = parseBpm(valueText)
                    if (bpm == null || bpm !in 20..260) {
                        skipped++
                        continue
                    }
                    val sid = if (sidIdx >= 0 && fields.size > sidIdx) fields[sidIdx].trim() else ""
                    val update = if (updateIdx >= 0 && fields.size > updateIdx) {
                        fields[updateIdx].trim().toLongOrNull()
                    } else null
                    val sample = LocalHeartRateSample(
                        source = LocalSources.XIAOMI_EXPORT,
                        ts = time,
                        bpm = bpm,
                        sid = sid.takeIf { it.isNotBlank() },
                        tzQuarters = null,
                        updateTime = update,
                        rawJson = valueText,
                        fingerprint = FingerprintUtil.sha256(
                            valueText, time.toString(), bpm.toString(), sid,
                            update?.toString().orEmpty()
                        ),
                        phone = isPhoneStream(sid)
                    )
                    batch += sample
                    if (batch.size >= BATCH_SIZE) {
                        flush()
                        if (scanned - lastReport >= 50_000L) {
                            lastReport = scanned
                            onProgress("已扫描 $scanned 条心率记录")
                        }
                    }
                }
            }
            flush()
            val message = "ZIP 历史心率导入完成：扫描 $scanned 条，新增 ${stats[0]}，更新 ${stats[1]}，重复 ${stats[2]}，跳过 $skipped"
            return Result(true, scanned, stats[0], stats[1], stats[2], skipped, message)
        } catch (t: Throwable) {
            runCatching { flush() }
            return Result(
                false, scanned, stats[0], stats[1], stats[2], skipped,
                "ZIP 心率导入失败：${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    private fun parseBpm(valueText: String): Int? {
        return try {
            val element = JsonParser.parseString(valueText)
            if (!element.isJsonObject) return null
            val obj = element.asJsonObject
            val bpm = obj.get("bpm") ?: obj.get("hr") ?: return null
            if (!bpm.isJsonPrimitive) return null
            bpm.asString.toDoubleOrNull()?.toInt()
        } catch (_: Throwable) {
            null
        }
    }

    private fun isPhoneStream(sid: String): Boolean =
        sid.startsWith("hlth.gen_") || sid.startsWith("xiaomisports_app")

    private fun resolveDir(summary: XiaomiImportSummary): File? {
        val fromSummary = File(summary.exportDirectory)
        if (fromSummary.exists() && fromSummary.isDirectory) return fromSummary
        val current = File(context.filesDir, "mi_exports/current")
        return if (current.exists()) current else null
    }

    private fun findMainCsv(dir: File): File? {
        return dir.walkTopDown().firstOrNull {
            it.isFile && it.name.endsWith("hlth_center_fitness_data.csv")
        }
    }

    companion object {
        private const val BATCH_SIZE = 2000
        private const val MIN_EPOCH = 946_684_800L
    }
}
