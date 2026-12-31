package com.misleep.bridge.core.validation

import com.misleep.bridge.core.model.SleepSession

enum class ValidationIssueCode {
    START_NOT_BEFORE_END,
    STAGE_START_NOT_BEFORE_END,
    STAGE_OUTSIDE_SESSION,
    STAGE_OVERLAP
}

data class ValidationIssue(
    val code: ValidationIssueCode,
    val message: String
)

object SleepValidator {
    /**
     * Validates the invariants required for a sleep session to be safely
     * written to Health Connect. An empty stage list is allowed: a session
     * with only summary data is valid, but no stages will be fabricated.
     */
    fun validate(session: SleepSession): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()

        if (!session.start.isBefore(session.end)) {
            issues += ValidationIssue(
                ValidationIssueCode.START_NOT_BEFORE_END,
                "session start ${session.start} must be before end ${session.end}"
            )
        }

        val sorted = session.stages.sortedWith(
            compareBy<com.misleep.bridge.core.model.SleepStage> { it.start }
                .thenBy { it.end }
        )
        var previous: com.misleep.bridge.core.model.SleepStage? = null

        for (stage in sorted) {
            if (!stage.start.isBefore(stage.end)) {
                issues += ValidationIssue(
                    ValidationIssueCode.STAGE_START_NOT_BEFORE_END,
                    "stage ${stage.type} start ${stage.start} must be before end ${stage.end}"
                )
            }

            if (stage.start.isBefore(session.start) || stage.end.isAfter(session.end)) {
                issues += ValidationIssue(
                    ValidationIssueCode.STAGE_OUTSIDE_SESSION,
                    "stage ${stage.type} ${stage.start}..${stage.end} is outside session ${session.start}..${session.end}"
                )
            }

            val prev = previous
            if (prev != null && prev.end.isAfter(stage.start)) {
                issues += ValidationIssue(
                    ValidationIssueCode.STAGE_OVERLAP,
                    "stage ${prev.type} ends at ${prev.end} after next stage ${stage.type} starts at ${stage.start}"
                )
            }
            previous = stage
        }

        return issues
    }
}
