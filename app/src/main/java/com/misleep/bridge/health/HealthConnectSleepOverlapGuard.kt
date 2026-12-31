package com.misleep.bridge.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.misleep.bridge.core.model.SleepSession
import com.misleep.bridge.core.sync.SleepWriteRequest
import com.misleep.bridge.core.sync.SleepWriter
import com.misleep.bridge.core.sync.WriteResult
import kotlinx.coroutines.runBlocking
import java.time.Instant

/**
 * Read-only cross-source duplicate guard around the existing sleep writer.
 *
 * Mi Fitness may already write the same sleep to Health Connect. Before a
 * real Xiaomi-cloud session is inserted, this wrapper checks all readable
 * SleepSessionRecords in the surrounding time window. If another application
 * already owns a record covering more than half of the shorter interval, the
 * insert is skipped; no record is deleted or modified.
 */
class HealthConnectSleepOverlapGuard(
    private val context: Context,
    private val delegate: SleepWriter
) : SleepWriter {

    @Volatile
    var skippedForeignCount: Int = 0
        private set

    override fun write(request: SleepWriteRequest): WriteResult {
        val session = request.session
        return try {
            val existing = readOverlapping(session)
            val foreign = existing.any { record ->
                val origin = record.metadata.dataOrigin.packageName
                origin != context.packageName && overlapFraction(session, record) > 0.5
            }
            if (foreign) {
                skippedForeignCount++
                WriteResult.ok("foreign-overlap-skipped")
            } else {
                delegate.write(request)
            }
        } catch (t: Throwable) {
            WriteResult.failure("overlap guard failed: ${t.javaClass.name}: ${t.message}")
        }
    }

    private fun readOverlapping(session: SleepSession): List<SleepSessionRecord> {
        val status = HealthConnectClient.getSdkStatus(context)
        if (status != HealthConnectClient.SDK_AVAILABLE) {
            error("Health Connect SDK unavailable (status=$status)")
        }
        val client = HealthConnectClient.getOrCreate(context)
        val start = session.start.minusSeconds(3600)
        val end = session.end.plusSeconds(3600)
        val filter = TimeRangeFilter.between(start, end)
        val out = ArrayList<SleepSessionRecord>()
        var token: String? = null
        do {
            val response = runBlocking {
                client.readRecords(
                    ReadRecordsRequest(
                        recordType = SleepSessionRecord::class,
                        timeRangeFilter = filter,
                        pageToken = token
                    )
                )
            }
            out += response.records
            token = response.pageToken
        } while (!token.isNullOrEmpty())
        return out
    }

    private fun overlapFraction(a: SleepSession, b: SleepSessionRecord): Double {
        val overlap = minOf(a.end, b.endTime).epochSecond -
            maxOf(a.start, b.startTime).epochSecond
        if (overlap <= 0) return 0.0
        val shorter = minOf(
            a.end.epochSecond - a.start.epochSecond,
            b.endTime.epochSecond - b.startTime.epochSecond
        )
        return if (shorter <= 0) 0.0 else overlap.toDouble() / shorter.toDouble()
    }
}
