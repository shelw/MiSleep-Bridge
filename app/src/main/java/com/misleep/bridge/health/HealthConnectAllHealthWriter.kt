package com.misleep.bridge.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.runBlocking

/**
 * Writes one all-health record through the same Health Connect client used by
 * the already-verified sleep path. The existing SleepWriter is untouched.
 */
class HealthConnectAllHealthWriter(private val context: Context) {
    fun write(record: AllHealthRecord, version: Long): String {
        val client = HealthConnectClient.getOrCreate(context)
        val healthRecord = HealthConnectAllHealthMapper.toHealthConnect(record, version)
        val ids = runBlocking {
            client.insertRecords(listOf(healthRecord)).recordIdsList
        }
        if (ids.isEmpty()) {
            error("insertRecords returned no record IDs for ${record.clientRecordId}")
        }
        return ids.first()
    }
}
