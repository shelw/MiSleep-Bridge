package com.misleep.bridge.xiaomilogin

/**
 * One row returned by the Xiaomi fitness by-time endpoint for key "sleep".
 *
 * [valueJson] is retained as text until the parser has validated it. No raw
 * health value is logged or written to the sync report.
 */
data class XiaomiSleepRow(
    val sid: String?,
    val key: String,
    val timeSec: Long,
    val updateTimeSec: Long?,
    val valueJson: String
)

data class XiaomiSleepPage(
    val rows: List<XiaomiSleepRow>,
    val hasMore: Boolean,
    val nextKey: String?
)
