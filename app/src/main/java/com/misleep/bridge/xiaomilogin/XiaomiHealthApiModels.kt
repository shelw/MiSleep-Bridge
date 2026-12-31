package com.misleep.bridge.xiaomilogin

/**
 * One row from the real fitness by-time endpoint. [valueJson] is retained
 * verbatim so local storage can keep the original cloud record.
 */
data class XiaomiFitnessRow(
    val sid: String?,
    val key: String,
    val timeSec: Long,
    val updateTimeSec: Long?,
    val valueJson: String
)

data class XiaomiFitnessPage(
    val rows: List<XiaomiFitnessRow>,
    val hasMore: Boolean,
    val nextKey: String?
)

/** One real sport record from /app/v1/data/get_sport_records_by_time. */
data class XiaomiSportRecordRow(
    val key: String,
    val timeSec: Long,
    val valueJson: String,
    val category: String,
    val sid: String?
)

data class XiaomiSportPage(
    val rows: List<XiaomiSportRecordRow>,
    val hasMore: Boolean,
    val nextKey: String?
)

class XiaomiRateLimitException(val retryAfterSec: Long) :
    Exception("小米健康接口限流，请稍后重试")
