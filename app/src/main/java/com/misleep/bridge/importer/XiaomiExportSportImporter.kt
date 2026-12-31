package com.misleep.bridge.importer

import android.content.Context
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalSources
import com.misleep.bridge.xiaomilogin.XiaomiSportRecordRow
import com.misleep.bridge.xiaomilogin.XiaomiWorkoutParser
import java.io.BufferedReader
import java.io.File

/**
 * Imports the sports summary rows of an already-unpacked Mi Fitness export
 * (`hlth_center_sport_record.csv`) into the local workouts master table.
 *
 * This reuses [XiaomiWorkoutParser] so the ZIP and cloud paths share the same
 * field mapping (including `total_cal` / `rise_height`). The raw Xiaomi value
 * JSON is preserved in `raw_json`; the CSV itself stays untouched.
 *
 * No network access: FDS route fetching is disabled for export-sourced rows.
 */
object XiaomiExportSportImporter {

    data class Result(
        val found: Boolean,
        val rows: Int,
        val imported: Int,
        val duplicates: Int,
        val message: String
    )

    fun importFromDirectory(context: Context, directory: File): Result {
        val file = findSportFile(directory)
            ?: return Result(false, 0, 0, 0, "未找到 hlth_center_sport_record.csv")
        val rows = try {
            readRows(file)
        } catch (t: Throwable) {
            return Result(true, 0, 0, 0, "运动记录解析失败：${t.message ?: t.javaClass.simpleName}")
        }
        if (rows.isEmpty()) {
            return Result(true, 0, 0, 0, "运动记录 CSV 中没有可导入的行")
        }
        val parsed = XiaomiWorkoutParser.parse(rows, source = LocalSources.XIAOMI_EXPORT)
        val workouts = parsed.workouts.map {
            // Export rows carry no FDS coordinates; never attempt a cloud fetch.
            it.copy(
                canFetchFds = false,
                gpsDeviceSid = null,
                gpsTimestampSec = null,
                gpsTzQuarters = null,
                gpsProtoType = null
            )
        }
        if (workouts.isEmpty()) {
            return Result(
                true, rows.size, 0, 0,
                "运动记录 CSV 有 ${rows.size} 行，但没有可识别的运动摘要（${parsed.errors.size} 行被跳过）"
            )
        }
        val stats = LocalHealthRepository(context).upsertWorkouts(workouts)
        val imported = stats.inserted + stats.updated
        return Result(
            found = true,
            rows = rows.size,
            imported = imported,
            duplicates = stats.duplicates,
            message = "已导入运动记录 $imported 条（新增 ${stats.inserted}，更新 ${stats.updated}，重复 ${stats.duplicates}）"
        )
    }

    private fun findSportFile(directory: File): File? {
        if (!directory.exists() || !directory.isDirectory) return null
        return directory.walkTopDown()
            .filter { it.isFile && it.name.endsWith("hlth_center_sport_record.csv") }
            .maxByOrNull { it.name }
    }

    private fun readRows(file: File): List<XiaomiSportRecordRow> {
        val out = ArrayList<XiaomiSportRecordRow>()
        BufferedReader(file.reader(Charsets.UTF_8), 1 shl 20).use { reader ->
            var header: List<String>? = null
            var sidIdx = -1
            var keyIdx = -1
            var timeIdx = -1
            var catIdx = -1
            var valIdx = -1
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
                    header = fields.map { normalize(it) }
                    sidIdx = header.indexOf("sid")
                    keyIdx = header.indexOf("key")
                    timeIdx = header.indexOf("time")
                    catIdx = header.indexOf("category")
                    valIdx = header.indexOf("value")
                    if (keyIdx < 0 || timeIdx < 0 || valIdx < 0) return emptyList()
                    continue
                }
                if (fields.size <= maxOf(keyIdx, timeIdx, valIdx)) continue
                val time = fields[timeIdx].trim().toLongOrNull() ?: continue
                val value = fields[valIdx].trim()
                if (value.isEmpty()) continue
                out += XiaomiSportRecordRow(
                    key = fields[keyIdx].trim(),
                    timeSec = time,
                    valueJson = value,
                    category = if (catIdx >= 0 && fields.size > catIdx) fields[catIdx].trim() else "",
                    sid = if (sidIdx >= 0 && fields.size > sidIdx) fields[sidIdx].trim() else null
                )
            }
        }
        return out
    }

    private fun normalize(raw: String): String =
        raw.replace("\uFEFF", "").trim().trim('"').lowercase()
}
