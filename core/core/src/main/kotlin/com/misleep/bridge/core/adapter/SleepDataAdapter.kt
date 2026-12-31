package com.misleep.bridge.core.adapter

import com.misleep.bridge.core.json.JsonSleepDataSource
import com.misleep.bridge.core.json.SleepJsonParser
import com.misleep.bridge.core.sync.SleepReadBatch

data class AdapterInput(
    val fileName: String? = null,
    val mimeType: String? = null,
    val path: String? = null,
    val json: String? = null
)

data class AdapterProbeResult(
    val supported: Boolean,
    val reason: String? = null
)

/**
 * Extension point for future export formats.
 *
 * Phase 6 implements only the generic JSON adapter. No Xiaomi export format
 * is assumed: XiaomiExportAdapter is a reserved marker for an adapter that
 * will be implemented after a real official export file is inspected.
 */
interface SleepDataAdapter {
    val adapterId: String
    fun probe(input: AdapterInput): AdapterProbeResult
    fun read(input: AdapterInput): SleepReadBatch
}

/**
 * Reserved interface for the future Xiaomi official export adapter.
 * There is intentionally no implementation in Phase 6.
 */
interface XiaomiExportAdapter : SleepDataAdapter

class AdapterRegistry(initialAdapters: List<SleepDataAdapter> = emptyList()) {
    private val adapters = initialAdapters.toMutableList()

    fun register(adapter: SleepDataAdapter) {
        adapters += adapter
    }

    fun adapters(): List<SleepDataAdapter> = adapters.toList()

    fun probeAll(input: AdapterInput): Map<String, AdapterProbeResult> =
        adapters.associate { adapter ->
            adapter.adapterId to try {
                adapter.probe(input)
            } catch (t: Throwable) {
                AdapterProbeResult(false, "probe failed: ${t.javaClass.name}: ${t.message}")
            }
        }

    fun select(input: AdapterInput): SleepDataAdapter? =
        adapters.firstOrNull { adapter ->
            try {
                adapter.probe(input).supported
            } catch (_: Throwable) {
                false
            }
        }
}

class GenericJsonSleepAdapter : SleepDataAdapter {
    override val adapterId: String = "generic-sleep-json"

    override fun probe(input: AdapterInput): AdapterProbeResult {
        val supported = input.json != null ||
            input.fileName?.endsWith(".json", ignoreCase = true) == true ||
            input.mimeType?.contains("json", ignoreCase = true) == true
        return AdapterProbeResult(
            supported = supported,
            reason = if (supported) {
                "generic MiSleep JSON input"
            } else {
                "not a JSON input"
            }
        )
    }

    override fun read(input: AdapterInput): SleepReadBatch {
        val json = input.json
            ?: throw IllegalArgumentException("GenericJsonSleepAdapter requires input.json")
        val parsed = SleepJsonParser.parse(json)
        return JsonSleepDataSource(parsed).readSince(null)
    }
}
