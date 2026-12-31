package com.misleep.bridge.core.model

import java.time.Instant

data class SleepStage(
    val start: Instant,
    val end: Instant,
    val type: SleepStageType
)
