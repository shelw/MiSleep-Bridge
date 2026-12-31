package com.misleep.bridge.core.model

/**
 * The only stage types MiSleep Bridge imports in Phase 6.
 *
 * Unknown values must be rejected by a source adapter/parser rather than
 * silently mapped to one of these types.
 */
enum class SleepStageType {
    AWAKE,
    LIGHT,
    DEEP,
    REM
}
