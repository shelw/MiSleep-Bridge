@file:OptIn(androidx.health.connect.client.ExperimentalDeduplicationApi::class)

package com.misleep.bridge.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import java.time.Instant

/**
 * Readback and cleanup helper for the Phase 7 integration test.
 *
 * Reads only records owned by this application and matching the TEST
 * clientRecordIds supplied by the caller. It never reads other applications'
 * private storage or data.
 */
class HealthConnectSleepInspector(private val context: Context) {

    private val client: HealthConnectClient
        get() = HealthConnectClient.getOrCreate(context)

    fun readByClientRecordIds(
        clientRecordIds: Set<String>,
        start: Instant,
        end: Instant
    ): List<SleepSessionRecord> {
        if (clientRecordIds.isEmpty()) return emptyList()
        val response = runBlocking {
            client.readRecords(
                ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(start, end)
                )
            )
        }
        return response.records.filter { record ->
            val id = record.metadata.clientRecordId
            id != null &&
                id in clientRecordIds &&
                record.metadata.dataOrigin.packageName == context.packageName
        }
    }

    fun deleteByRecordUids(uids: List<String>) {
        if (uids.isEmpty()) return
        runBlocking {
            client.deleteRecords(
                recordType = SleepSessionRecord::class,
                recordIdsList = uids,
                clientRecordIdsList = emptyList()
            )
        }
    }

    /**
     * Reads all SleepSessionRecords owned by this application, with simple
     * paging. Other applications' records are never returned.
     */
    fun readAllAppRecords(
        start: Instant = Instant.parse("2014-01-01T00:00:00Z"),
        end: Instant = Instant.now().plusSeconds(86400)
    ): List<SleepSessionRecord> {
        val records = mutableListOf<SleepSessionRecord>()
        var pageToken: String? = null
        do {
            val response = runBlocking {
                client.readRecords(
                    ReadRecordsRequest(
                        recordType = SleepSessionRecord::class,
                        timeRangeFilter = TimeRangeFilter.between(start, end),
                        pageToken = pageToken
                    )
                )
            }
            records += response.records.filter {
                it.metadata.dataOrigin.packageName == context.packageName
            }
            pageToken = response.pageToken
        } while (!pageToken.isNullOrEmpty())
        return records
    }

    fun isTestRecord(record: SleepSessionRecord): Boolean {
        val marker = listOfNotNull(
            record.title,
            record.notes,
            record.metadata.clientRecordId
        ).joinToString(" ")
        return marker.contains("TEST", ignoreCase = true)
    }

    /**
     * Deletes only records written by this app whose title/notes/client id
     * explicitly say TEST. Real records are not touched.
     */
    fun deleteTestRecords(): Int {
        val testRecords = readAllAppRecords().filter { isTestRecord(it) }
        if (testRecords.isEmpty()) return 0
        deleteByRecordUids(testRecords.mapNotNull { it.metadata.id }.distinct())
        return testRecords.size
    }
}
