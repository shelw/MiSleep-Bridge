package com.misleep.bridge.core.sync

import com.google.gson.JsonObject
import java.io.File
import java.time.Instant

enum class SyncErrorCode {
    PARSE_ERROR,
    VALIDATION_ERROR,
    WRITE_ERROR,
    SOURCE_ERROR,
    STATE_ERROR
}

data class SyncError(
    val code: SyncErrorCode,
    val message: String,
    val sourceId: String,
    val recordId: String? = null,
    val sessionStart: Instant? = null,
    val retryable: Boolean = false,
    val occurredAt: Instant = Instant.now()
)

interface ErrorLog {
    fun log(error: SyncError)
}

class InMemoryErrorLog : ErrorLog {
    private val entries = mutableListOf<SyncError>()

    override fun log(error: SyncError) {
        synchronized(entries) {
            entries += error
        }
    }

    fun errors(): List<SyncError> = synchronized(entries) { entries.toList() }
}

/**
 * Local JSON-lines error log. It never sends data anywhere.
 */
class FileErrorLog(private val file: File) : ErrorLog {
    override fun log(error: SyncError) {
        synchronized(this) {
            file.parentFile?.mkdirs()
            val json = JsonObject().apply {
                addProperty("time", error.occurredAt.toString())
                addProperty("code", error.code.name)
                addProperty("sourceId", error.sourceId)
                error.recordId?.let { addProperty("recordId", it) }
                error.sessionStart?.let { addProperty("sessionStart", it.toString()) }
                addProperty("retryable", error.retryable)
                addProperty("message", error.message)
            }
            file.appendText(json.toString() + "\n")
        }
    }
}
