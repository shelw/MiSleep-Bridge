package com.misleep.bridge.core.sync

import com.misleep.bridge.core.util.Fingerprints
import com.misleep.bridge.core.validation.SleepValidator
import java.time.Instant

data class SyncReport(
    val sourceId: String,
    val batches: Int,
    val fetched: Int,
    val written: Int,
    val updated: Int,
    val skippedDuplicates: Int,
    val validationFailed: Int,
    val writeFailed: Int,
    val parseErrors: Int,
    val finalCursor: String?,
    val errors: List<SyncError>
) {
    val success: Boolean get() = errors.isEmpty()
}

/**
 * Deduplicating incremental sync:
 *  - skips identical sessions already written (by key or content fingerprint);
 *  - updates a known source record ID with a higher clientRecordVersion;
 *  - advances the source cursor only when a batch has no write failures.
 */
class IncrementalSyncEngine(
    private val writer: SleepWriter,
    private val stateStore: SyncStateStore,
    private val errorLog: ErrorLog,
    private val clock: () -> Instant = { Instant.now() }
) {
    companion object {
        private const val MAX_BATCHES = 1000
    }

    fun sync(source: SleepDataSource): SyncReport {
        val sourceId = source.sourceId
        val errors = mutableListOf<SyncError>()

        fun logError(
            code: SyncErrorCode,
            message: String,
            recordId: String? = null,
            sessionStart: Instant? = null,
            retryable: Boolean = false
        ) {
            val error = SyncError(
                code = code,
                message = message,
                sourceId = sourceId,
                recordId = recordId,
                sessionStart = sessionStart,
                retryable = retryable,
                occurredAt = clock()
            )
            errors += error
            try {
                errorLog.log(error)
            } catch (_: Throwable) {
                // Logging must never break the sync pipeline.
            }
        }

        val loadedState = try {
            stateStore.load(sourceId)
        } catch (t: Throwable) {
            logError(
                SyncErrorCode.STATE_ERROR,
                "failed to load sync state: ${t.javaClass.name}: ${t.message}",
                retryable = true
            )
            return SyncReport(
                sourceId = sourceId,
                batches = 0,
                fetched = 0,
                written = 0,
                updated = 0,
                skippedDuplicates = 0,
                validationFailed = 0,
                writeFailed = 0,
                parseErrors = 0,
                finalCursor = null,
                errors = errors.toList()
            )
        }

        var state = loadedState
        var cursor = state.cursor
        var batches = 0
        var fetched = 0
        var written = 0
        var updated = 0
        var skippedDuplicates = 0
        var validationFailed = 0
        var writeFailed = 0
        var parseErrors = 0
        var stop = false

        while (!stop && batches < MAX_BATCHES) {
            val previousCursor = cursor
            val batch = try {
                source.readSince(cursor)
            } catch (t: Throwable) {
                logError(
                    SyncErrorCode.SOURCE_ERROR,
                    "source read failed at cursor '$cursor': ${t.javaClass.name}: ${t.message}",
                    retryable = true
                )
                break
            }
            batches++

            for (parseError in batch.parseErrors) {
                parseErrors++
                logError(
                    code = SyncErrorCode.PARSE_ERROR,
                    message = parseError.message,
                    recordId = parseError.recordId,
                    retryable = false
                )
            }

            fetched += batch.sessions.size
            val writeFailuresBeforeBatch = writeFailed

            for (session in batch.sessions) {
                val issues = SleepValidator.validate(session)
                if (issues.isNotEmpty()) {
                    validationFailed++
                    logError(
                        code = SyncErrorCode.VALIDATION_ERROR,
                        message = issues.joinToString("; ") {
                            "${it.code.name}: ${it.message}"
                        },
                        recordId = session.sourceRecordId,
                        sessionStart = session.start,
                        retryable = false
                    )
                    continue
                }

                val fingerprint = Fingerprints.contentFingerprint(session)
                val key = Fingerprints.recordKey(session, fingerprint)
                val existing = state.records[key]

                if (existing != null && existing.fingerprint == fingerprint) {
                    skippedDuplicates++
                    continue
                }
                if (state.records.values.any { it.fingerprint == fingerprint }) {
                    skippedDuplicates++
                    continue
                }

                val version = existing?.version?.plus(1) ?: 1L
                val clientRecordId =
                    existing?.clientRecordId
                        ?: Fingerprints.clientRecordId(session, fingerprint)
                val result = try {
                    writer.write(
                        SleepWriteRequest(
                            session = session,
                            clientRecordId = clientRecordId,
                            clientRecordVersion = version,
                            fingerprint = fingerprint
                        )
                    )
                } catch (t: Throwable) {
                    WriteResult.failure("writer exception: ${t.javaClass.name}: ${t.message}")
                }

                if (result.success) {
                    state = state.copy(
                        records = state.records + (
                            key to SyncedRecord(
                                key = key,
                                fingerprint = fingerprint,
                                clientRecordId = clientRecordId,
                                version = version
                            )
                            )
                    )
                    if (existing == null) written++ else updated++
                } else {
                    writeFailed++
                    logError(
                        code = SyncErrorCode.WRITE_ERROR,
                        message = result.error ?: "writer returned failure",
                        recordId = session.sourceRecordId,
                        sessionStart = session.start,
                        retryable = true
                    )
                }
            }

            val batchWriteFailures = writeFailed - writeFailuresBeforeBatch
            if (batchWriteFailures > 0) {
                // Keep the previous cursor so a later sync retries failed writes.
                stop = true
            } else {
                val next = batch.nextCursor
                if (next == null) {
                    stop = true
                } else {
                    cursor = next
                    if (next == previousCursor) {
                        stop = true
                    }
                }
            }
        }

        if (!stop && batches >= MAX_BATCHES) {
            logError(
                SyncErrorCode.SOURCE_ERROR,
                "batch limit $MAX_BATCHES reached; stopping to avoid an infinite source loop",
                retryable = true
            )
        }

        state = state.copy(cursor = cursor)
        try {
            stateStore.save(state)
        } catch (t: Throwable) {
            logError(
                SyncErrorCode.STATE_ERROR,
                "failed to save sync state: ${t.javaClass.name}: ${t.message}",
                retryable = true
            )
        }

        return SyncReport(
            sourceId = sourceId,
            batches = batches,
            fetched = fetched,
            written = written,
            updated = updated,
            skippedDuplicates = skippedDuplicates,
            validationFailed = validationFailed,
            writeFailed = writeFailed,
            parseErrors = parseErrors,
            finalCursor = cursor,
            errors = errors.toList()
        )
    }
}
