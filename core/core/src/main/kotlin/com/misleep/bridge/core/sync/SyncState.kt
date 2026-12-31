package com.misleep.bridge.core.sync

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

data class SyncedRecord(
    val key: String,
    val fingerprint: String,
    val clientRecordId: String,
    val version: Long
)

data class SyncState(
    val sourceId: String,
    val cursor: String? = null,
    val records: Map<String, SyncedRecord> = emptyMap()
)

interface SyncStateStore {
    fun load(sourceId: String): SyncState
    fun save(state: SyncState)
}

class InMemorySyncStateStore : SyncStateStore {
    private val states = mutableMapOf<String, SyncState>()

    override fun load(sourceId: String): SyncState =
        synchronized(states) { states[sourceId] ?: SyncState(sourceId) }

    override fun save(state: SyncState) {
        synchronized(states) { states[state.sourceId] = state }
    }
}

/**
 * Small JSON state file for local incremental sync. A single file is used per
 * app installation; it contains only sync metadata, never health records.
 */
class FileSyncStateStore(private val file: File) : SyncStateStore {
    override fun load(sourceId: String): SyncState {
        if (!file.exists()) return SyncState(sourceId)
        val root = try {
            JsonParser.parseString(file.readText()).asJsonObject
        } catch (t: Throwable) {
            throw IllegalStateException("sync state is not valid JSON: ${file.path}", t)
        }
        val storedSource = root.get("sourceId")?.takeIf { it.isJsonPrimitive }?.asString ?: sourceId
        if (storedSource != sourceId) return SyncState(sourceId)

        val cursor = root.get("cursor")
            ?.takeIf { !it.isJsonNull && it.isJsonPrimitive }
            ?.asString
        val records = linkedMapOf<String, SyncedRecord>()
        val recordsElement = root.get("records")
        if (recordsElement != null && recordsElement.isJsonObject) {
            for ((key, element) in recordsElement.asJsonObject.entrySet()) {
                if (!element.isJsonObject) continue
                val obj = element.asJsonObject
                val fingerprint = obj.get("fingerprint")?.asString ?: continue
                val clientRecordId = obj.get("clientRecordId")?.asString ?: continue
                val version = obj.get("version")?.asLong ?: 1L
                records[key] = SyncedRecord(
                    key = key,
                    fingerprint = fingerprint,
                    clientRecordId = clientRecordId,
                    version = version
                )
            }
        }
        return SyncState(sourceId = sourceId, cursor = cursor, records = records)
    }

    override fun save(state: SyncState) {
        val parent = file.absoluteFile.parentFile
        parent?.mkdirs()
        val root = JsonObject().apply {
            addProperty("sourceId", state.sourceId)
            state.cursor?.let { addProperty("cursor", it) }
            val records = JsonObject()
            for ((key, record) in state.records) {
                records.add(key, JsonObject().apply {
                    addProperty("fingerprint", record.fingerprint)
                    addProperty("clientRecordId", record.clientRecordId)
                    addProperty("version", record.version)
                })
            }
            add("records", records)
        }
        val temp = File(parent, "${file.name}.tmp")
        temp.writeText(root.toString())
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }
}
