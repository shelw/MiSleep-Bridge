package com.misleep.bridge.health

import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import com.misleep.bridge.core.model.SleepStageType
import com.misleep.bridge.core.sync.SleepWriteRequest

/**
 * Unified conversion boundary between the source-independent Phase 6 model
 * and Health Connect records. Only this mapper knows Health Connect types.
 */
interface SleepRecordMapper {
    fun toHealthConnect(request: SleepWriteRequest): SleepSessionRecord
}

object HealthConnectSleepMapper : SleepRecordMapper {
    override fun toHealthConnect(request: SleepWriteRequest): SleepSessionRecord {
        val session = request.session
        val sortedStages = session.stages.sortedWith(
            compareBy<com.misleep.bridge.core.model.SleepStage> { it.start }
                .thenBy { it.end }
        )
        return SleepSessionRecord(
            startTime = session.start,
            startZoneOffset = session.startZoneOffset,
            endTime = session.end,
            endZoneOffset = session.endZoneOffset,
            metadata = Metadata.manualEntry(
                clientRecordId = request.clientRecordId,
                clientRecordVersion = request.clientRecordVersion
            ),
            title = session.title,
            notes = session.notes,
            stages = sortedStages.map { stage ->
                SleepSessionRecord.Stage(
                    stage.start,
                    stage.end,
                    toHealthConnectStage(stage.type)
                )
            }
        )
    }

    fun toHealthConnectStage(type: SleepStageType): Int =
        when (type) {
            SleepStageType.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
            SleepStageType.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
            SleepStageType.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
            SleepStageType.REM -> SleepSessionRecord.STAGE_TYPE_REM
        }
}
