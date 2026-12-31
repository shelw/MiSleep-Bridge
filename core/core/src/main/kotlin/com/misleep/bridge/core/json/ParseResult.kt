package com.misleep.bridge.core.json

import com.misleep.bridge.core.model.SleepSession
import java.time.Instant

data class ParseError(
    val index: Int?,
    val code: String,
    val message: String,
    val recordId: String? = null
)

data class ParseResult(
    val source: String?,
    val exportedAt: Instant?,
    val sessions: List<SleepSession>,
    val errors: List<ParseError>
) {
    val hasErrors: Boolean get() = errors.isNotEmpty()
}
