package com.misleep.bridge.core

import com.misleep.bridge.core.model.SleepStageType
import com.misleep.bridge.core.validation.SleepValidator
import com.misleep.bridge.core.validation.ValidationIssueCode
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SleepValidatorTest {
    @Test
    fun `contiguous stages and empty stages are valid`() {
        val contiguous = TestFixtures.session(
            id = "ok",
            start = "2025-03-01T01:00:00+08:00",
            end = "2025-03-01T02:00:00+08:00",
            stages = listOf(
                TestFixtures.stage("2025-03-01T01:00:00+08:00", "2025-03-01T01:30:00+08:00", SleepStageType.LIGHT),
                TestFixtures.stage("2025-03-01T01:30:00+08:00", "2025-03-01T02:00:00+08:00", SleepStageType.DEEP)
            )
        )
        assertTrue(SleepValidator.validate(contiguous).isEmpty())
        assertTrue(
            SleepValidator.validate(
                TestFixtures.session(
                    id = "session-only",
                    start = "2025-03-01T01:00:00+08:00",
                    end = "2025-03-01T02:00:00+08:00"
                )
            ).isEmpty()
        )
    }

    @Test
    fun `reports reversed session bounds`() {
        val issues = SleepValidator.validate(
            TestFixtures.session(
                id = "reversed",
                start = "2025-03-01T02:00:00+08:00",
                end = "2025-03-01T01:00:00+08:00"
            )
        )
        assertTrue(issues.any { it.code == ValidationIssueCode.START_NOT_BEFORE_END })
    }

    @Test
    fun `reports overlapping stages`() {
        val issues = SleepValidator.validate(
            TestFixtures.session(
                id = "overlap",
                start = "2025-03-01T01:00:00+08:00",
                end = "2025-03-01T02:00:00+08:00",
                stages = listOf(
                    TestFixtures.stage("2025-03-01T01:00:00+08:00", "2025-03-01T01:40:00+08:00", SleepStageType.LIGHT),
                    TestFixtures.stage("2025-03-01T01:30:00+08:00", "2025-03-01T02:00:00+08:00", SleepStageType.DEEP)
                )
            )
        )
        assertTrue(issues.any { it.code == ValidationIssueCode.STAGE_OVERLAP })
    }

    @Test
    fun `reports a stage outside the session and a reversed stage`() {
        val issues = SleepValidator.validate(
            TestFixtures.session(
                id = "bad-stage",
                start = "2025-03-01T01:00:00+08:00",
                end = "2025-03-01T02:00:00+08:00",
                stages = listOf(
                    TestFixtures.stage("2025-03-01T01:50:00+08:00", "2025-03-01T01:40:00+08:00", SleepStageType.REM),
                    TestFixtures.stage("2025-03-01T02:10:00+08:00", "2025-03-01T02:20:00+08:00", SleepStageType.AWAKE)
                )
            )
        )
        assertTrue(issues.any { it.code == ValidationIssueCode.STAGE_START_NOT_BEFORE_END })
        assertTrue(issues.any { it.code == ValidationIssueCode.STAGE_OUTSIDE_SESSION })
    }
}
