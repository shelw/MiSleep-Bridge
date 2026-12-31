@file:OptIn(androidx.health.connect.client.ExperimentalDeduplicationApi::class)

package com.misleep.bridge.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import java.time.Instant
import kotlin.reflect.KClass

/**
 * Readback and cleanup for all supported Health Connect types.
 * Only records whose dataOrigin is this application are returned or deleted.
 */
class HealthConnectAllHealthInspector(private val context: Context) {
    private val client: HealthConnectClient
        get() = HealthConnectClient.getOrCreate(context)

    fun readAllAppRecords(
        start: Instant = Instant.parse("2014-01-01T00:00:00Z"),
        end: Instant = Instant.now().plusSeconds(86400)
    ): Map<AllHealthType, List<Record>> {
        val result = linkedMapOf<AllHealthType, List<Record>>()
        for (type in AllHealthType.entries) {
            @Suppress("UNCHECKED_CAST")
            val clazz = type.recordClass as KClass<Record>
            val response = runBlocking {
                client.readRecords(
                    ReadRecordsRequest<Record>(
                        recordType = clazz,
                        timeRangeFilter = TimeRangeFilter.between(start, end)
                    )
                )
            }
            result[type] = response.records.filter {
                it.metadata.dataOrigin.packageName == context.packageName
            }
        }
        return result
    }

    fun readByClientRecordIds(
        expected: Map<AllHealthType, Set<String>>,
        start: Instant,
        end: Instant
    ): Map<AllHealthType, List<Record>> {
        val all = readAllAppRecords(start, end)
        return all.mapValues { (type, records) ->
            val ids = expected[type].orEmpty()
            records.filter { it.metadata.clientRecordId in ids }
        }
    }

    fun deleteByRecordUids(type: AllHealthType, uids: List<String>) {
        if (uids.isEmpty()) return
        runBlocking {
            client.deleteRecords(
                recordType = type.recordClass,
                recordIdsList = uids,
                clientRecordIdsList = emptyList()
            )
        }
    }

    fun isTestRecord(record: Record): Boolean =
        record.metadata.clientRecordId?.startsWith("misleep-all-test-") == true

    /** Deletes only app-owned records whose client id explicitly marks TEST. */
    fun deleteAllHealthTestRecords(): Int {
        val all = readAllAppRecords()
        var count = 0
        for ((type, records) in all) {
            val testRecords = records.filter { isTestRecord(it) }
            if (testRecords.isEmpty()) continue
            deleteByRecordUids(type, testRecords.mapNotNull { it.metadata.id }.distinct())
            count += testRecords.size
        }
        return count
    }
}
