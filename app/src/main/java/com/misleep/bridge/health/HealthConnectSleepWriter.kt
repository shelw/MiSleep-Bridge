package com.misleep.bridge.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import com.misleep.bridge.core.sync.SleepWriteRequest
import com.misleep.bridge.core.sync.SleepWriter
import com.misleep.bridge.core.sync.WriteResult
import kotlinx.coroutines.runBlocking

/**
 * Android implementation of the Phase 6 SleepWriter boundary.
 *
 * It keeps the Phase 3 Health Connect write path:
 * SleepSessionRecord + Metadata.manualEntry + insertRecords, with the
 * already-tested WRITE_SLEEP/READ_SLEEP permission checks.
 */
class HealthConnectSleepWriter(
    private val context: Context,
    private val mapper: SleepRecordMapper = HealthConnectSleepMapper
) : SleepWriter {

    companion object {
        val REQUIRED_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getWritePermission(SleepSessionRecord::class),
            HealthPermission.getReadPermission(SleepSessionRecord::class)
        )
    }

    override fun write(request: SleepWriteRequest): WriteResult {
        return try {
            val sdkStatus = HealthConnectClient.getSdkStatus(context)
            if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
                return WriteResult.failure("Health Connect SDK unavailable: status=$sdkStatus")
            }

            val client = HealthConnectClient.getOrCreate(context)
            val granted = runBlocking { client.permissionController.getGrantedPermissions() }
            val missing = REQUIRED_PERMISSIONS - granted
            if (missing.isNotEmpty()) {
                return WriteResult.failure("missing Health Connect permissions: ${missing.sorted()}")
            }

            val record = mapper.toHealthConnect(request)
            val ids = runBlocking { client.insertRecords(listOf(record)).recordIdsList }
            if (ids.isEmpty()) {
                WriteResult.failure("insertRecords returned no record IDs")
            } else {
                WriteResult.ok(ids.first())
            }
        } catch (t: Throwable) {
            WriteResult.failure("${t.javaClass.name}: ${t.message}")
        }
    }
}
