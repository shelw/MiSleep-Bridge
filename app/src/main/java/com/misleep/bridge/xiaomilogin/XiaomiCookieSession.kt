package com.misleep.bridge.xiaomilogin

/**
 * A user-authorized Xiaomi session obtained through the independent scan-QR
 * login. Values are encrypted at rest and are never printed or uploaded.
 */
data class XiaomiCookieSession(
    val version: Int = 1,
    val userId: String,
    /** Long-lived Xiaomi passport cookie. Never show or log this value. */
    val passToken: String,
    /** Refreshable cookie header for the health host; empty until validated. */
    val cookieHeader: String = "",
    val createdAtEpochSec: Long,
    val lastValidatedEpochSec: Long? = null,
    val expiresAtEpochSec: Long? = null,
    val expired: Boolean = false,
    val source: String = "xiaomi-account-qr"
) {
    override fun toString(): String =
        "XiaomiCookieSession(version=$version, userId=${userId.takeLast(4)}, " +
            "passToken=<redacted>, cookieHeader=<redacted>, source=$source)"
}

data class XiaomiSleepProbeResult(
    val recordCount: Int,
    val hasMore: Boolean,
    val fields: List<String>,
    val firstTimeSec: Long?,
    val lastTimeSec: Long?,
    val key: String
)

class XiaomiLoginException(message: String) : Exception(message)

class XiaomiAuthExpiredException(message: String) : Exception(message)
