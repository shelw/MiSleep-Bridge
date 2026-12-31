package com.misleep.bridge.classification

import android.content.Context
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.time.Instant

data class HealthDataLoadResult(
    val records: List<HealthDataRecord>,
    val stats: HealthDataStats,
    val warnings: List<String>,
    val truncated: Boolean,
    val loadedAt: Instant
)

/**
 * Unified read layer for the data center.
 *
 * Source records stay in their original stores. This class only builds an
 * in-memory projection and classification; it never persists a second copy of
 * raw Health Connect or Xiaomi export data and never writes to either source.
 */
class HealthDataRepository(private val context: Context) {

    private val lock = Any()
    private var sourceInputs: List<HealthDataInput> = emptyList()
    private var cachedRecords: List<HealthDataRecord> = emptyList()
    private var cachedWarnings: List<String> = emptyList()
    private var cachedTruncated: Boolean = false
    private var loadedAt: Instant = Instant.EPOCH
    private var loaded: Boolean = false

    /**
     * Reads both local adapters. Health Connect reads only already-granted
     * permissions and is optional; failure of one source does not discard the
     * other source.
     */
    fun load(includeHealthConnect: Boolean = true): HealthDataLoadResult {
        val readers = buildList {
            add(XiaomiExportHealthDataReader(context))
            add(LocalHealthDataReader(context))
            if (includeHealthConnect) add(HealthConnectHealthDataReader(context))
        }
        val warnings = ArrayList<String>()
        val inputs = ArrayList<HealthDataInput>()
        var truncated = false
        for (reader in readers) {
            try {
                val result = reader.read()
                inputs += result.inputs
                warnings += result.warnings
                truncated = truncated || result.truncated
            } catch (t: Throwable) {
                warnings += "${reader.javaClass.simpleName} 读取失败（${t.javaClass.simpleName}），其他来源仍保留"
            }
        }
        val records = classifySnapshot(inputs)
        val at = Instant.now()
        synchronized(lock) {
            sourceInputs = inputs
            cachedRecords = records
            cachedWarnings = warnings
            cachedTruncated = truncated
            loadedAt = at
            loaded = true
        }
        return HealthDataLoadResult(records, statsOf(records), warnings, truncated, at)
    }

    /**
     * Recomputes classification and duplicate flags from the already-loaded
     * source snapshot. No source file/Health Connect record is rewritten.
     */
    fun reclassify(): HealthDataLoadResult {
        val inputs: List<HealthDataInput>
        synchronized(lock) {
            if (!loaded) return HealthDataLoadResult(
                emptyList(),
                statsOf(emptyList()),
                listOf("尚未加载数据，无法重新分类"),
                false,
                Instant.now()
            )
            inputs = sourceInputs.toList()
        }
        val records = classifySnapshot(inputs)
        val at = Instant.now()
        synchronized(lock) {
            cachedRecords = records
            loadedAt = at
            return HealthDataLoadResult(
                records,
                statsOf(records),
                cachedWarnings,
                cachedTruncated,
                at
            )
        }
    }

    fun records(): List<HealthDataRecord> = synchronized(lock) { cachedRecords.toList() }

    fun query(filter: HealthDataFilter = HealthDataFilter()): List<HealthDataRecord> {
        val source = synchronized(lock) { cachedRecords.toList() }
        return source.filter { filter.matches(it) }
    }

    fun stats(): HealthDataStats = statsOf(records())

    fun duplicateRecords(): List<HealthDataRecord> {
        val source = records()
        val duplicatedFingerprints = source
            .filter { it.duplicateOf != null }
            .map { it.fingerprint }
            .toSet()
        return source.filter { it.fingerprint in duplicatedFingerprints }
    }

    fun anomalyRecords(): List<HealthDataRecord> =
        records().filter { it.isAnomaly }

    fun missingFieldRecords(): List<HealthDataRecord> =
        records().filter { it.hasMissingFields }

    fun warningList(): List<String> = synchronized(lock) { cachedWarnings.toList() }

    fun lastLoadedAt(): Instant = synchronized(lock) { loadedAt }

    /**
     * JSON export for the classification result. This is only triggered by an
     * explicit user action and the caller chooses the file destination via SAF.
     * No network path exists in this API.
     */
    fun exportClassificationJson(records: List<HealthDataRecord>): String {
        val root = JsonObject()
        root.addProperty("format", "misleep.health_data_classification")
        root.addProperty("version", 1)
        root.addProperty("exportedAt", Instant.now().toString())
        root.addProperty("recordCount", records.size)
        root.addProperty(
            "note",
            "分类结果导出；原始健康数据未被修改。包含原始记录文本，请妥善保管本地文件。"
        )
        val array = JsonArray()
        for (record in records) {
            array.add(recordJson(record))
        }
        root.add("records", array)
        return prettyGson.toJson(root)
    }

    private fun recordJson(record: HealthDataRecord): JsonObject {
        val obj = JsonObject()
        obj.addProperty("recordId", record.recordId)
        obj.addProperty("dataType", record.dataType.name)
        obj.addProperty("dataTypeDisplayName", record.dataType.displayName)
        obj.addProperty("sourceDevice", record.sourceDevice)
        obj.addProperty("sourceApplication", record.sourceApplication)
        obj.addProperty("sourceKind", record.sourceKind.name)
        obj.addProperty("sourceKindDisplayName", record.sourceKind.displayName)
        obj.addProperty("startTime", record.startTime?.toString())
        obj.addProperty("endTime", record.endTime?.toString())
        obj.addProperty("startOffset", record.startOffset?.toString())
        obj.addProperty("endOffset", record.endOffset?.toString())
        obj.addProperty("value", record.value)
        obj.addProperty("rawValue", record.rawValue)
        obj.addProperty("unit", record.unit)
        obj.add("categories", JsonArray().apply {
            record.categories.forEach { add(it.name) }
        })
        obj.addProperty("quality", record.quality.name)
        obj.addProperty("qualityDisplayName", record.quality.displayName)
        obj.addProperty("duplicateOf", record.duplicateOf)
        obj.addProperty("fingerprint", record.fingerprint)
        obj.add("tags", JsonArray().apply { record.tags.forEach { add(it) } })
        obj.add("missingFields", JsonArray().apply { record.missingFields.forEach { add(it) } })
        obj.add("qualityReasons", JsonArray().apply {
            record.qualityReasons.forEach { reason ->
                add(JsonObject().apply {
                    addProperty("code", reason.code)
                    addProperty("message", reason.message)
                })
            }
        })
        obj.add("classificationEvidence", JsonArray().apply {
            record.classificationEvidence.forEach { evidence ->
                add(JsonObject().apply {
                    addProperty("ruleId", evidence.ruleId)
                    addProperty("description", evidence.description)
                })
            }
        })
        obj.add("originalRecord", originalJson(record.originalRecord))
        obj.addProperty("importedAt", record.importedAt.toString())
        obj.addProperty("sourceVerified", record.sourceVerified)
        return obj
    }

    private fun originalJson(raw: String) = try {
        com.google.gson.JsonParser.parseString(raw)
    } catch (_: Throwable) {
        JsonPrimitive(raw)
    }

    private fun classifySnapshot(inputs: List<HealthDataInput>): List<HealthDataRecord> {
        val base = inputs.map { input ->
            try {
                if ("conversion_error" in input.userTags) {
                    HealthDataClassifier.fallback(input, "source conversion failed")
                } else {
                    HealthDataClassifier.classify(input)
                }
            } catch (t: Throwable) {
                HealthDataClassifier.fallback(input, t.javaClass.simpleName)
            }
        }.toMutableList()

        val groups = base.withIndex()
            .filter { it.value.quality != HealthDataQuality.INVALID }
            .groupBy { it.value.fingerprint }

        for ((_, group) in groups) {
            if (group.size <= 1) continue
            val ordered = group.sortedWith(
                compareBy<IndexedValue<HealthDataRecord>> {
                    if (it.value.quality == HealthDataQuality.VALID) 0 else 1
                }.thenByDescending { it.value.categories.size }
                    .thenBy { sourcePriority(it.value.sourceKind) }
                    .thenBy { it.value.recordId }
            )
            val primary = ordered.first()
            for (duplicate in ordered.drop(1)) {
                val input = inputs[duplicate.index]
                base[duplicate.index] = try {
                    HealthDataClassifier.classify(
                        input = input,
                        duplicateOf = primary.value.recordId,
                        fingerprint = primary.value.fingerprint
                    )
                } catch (t: Throwable) {
                    HealthDataClassifier.fallback(input, t.javaClass.simpleName)
                }
            }
        }

        return base.sortedWith(
            compareBy<HealthDataRecord> { it.startTime == null }
                .thenByDescending { it.startTime }
                .thenBy { it.recordId }
        )
    }

    private fun sourcePriority(kind: HealthDataSourceKind): Int = when (kind) {
        HealthDataSourceKind.XIAOMI_WATCH -> 0
        HealthDataSourceKind.XIAOMI_PHONE -> 1
        HealthDataSourceKind.HEALTH_CONNECT -> 2
        HealthDataSourceKind.THIRD_PARTY_APPLICATION -> 3
        HealthDataSourceKind.UNKNOWN_SOURCE -> 4
    }

    private companion object {
        val prettyGson = GsonBuilder().setPrettyPrinting().create()

        fun statsOf(records: List<HealthDataRecord>): HealthDataStats {
            val byType = HealthDataType.entries.associateWith { type ->
                records.count { it.dataType == type }
            }
            val bySource = HealthDataSourceKind.entries.associateWith { source ->
                records.count { it.sourceKind == source }
            }
            val byQuality = HealthDataQuality.entries.associateWith { quality ->
                records.count { it.quality == quality }
            }
            return HealthDataStats(
                total = records.size,
                byType = byType,
                bySourceKind = bySource,
                byQuality = byQuality,
                duplicateCount = records.count { it.quality == HealthDataQuality.DUPLICATE },
                anomalyCount = records.count {
                    it.quality == HealthDataQuality.INVALID ||
                        it.quality == HealthDataQuality.INCOMPLETE
                },
                missingFieldCount = records.count { it.hasMissingFields }
            )
        }
    }
}
