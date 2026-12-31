package com.misleep.bridge.auth

enum class XiaomiAuthState(val label: String) {
    UNAUTHENTICATED("未授权"),
    AUTHORIZING("授权中"),
    AUTHORIZED("已授权"),
    EXPIRED("会话已过期")
}

sealed class XiaomiAuthError {
    object UserCancelled : XiaomiAuthError()
    object NetworkFailure : XiaomiAuthError()
    object Timeout : XiaomiAuthError()
    data class AuthorizationFailed(val reason: String) : XiaomiAuthError()
    object SessionExpired : XiaomiAuthError()
    data class InterfaceUnavailable(val reason: String) : XiaomiAuthError()
}

fun XiaomiAuthError.userMessage(): String = when (this) {
    XiaomiAuthError.UserCancelled -> "用户已取消授权，未访问任何小米账号数据。"
    XiaomiAuthError.NetworkFailure -> "网络连接失败，未完成授权。请检查网络后重试。"
    XiaomiAuthError.Timeout -> "授权请求超时，未完成授权。请稍后重试。"
    is XiaomiAuthError.AuthorizationFailed -> "授权失败：$reason"
    XiaomiAuthError.SessionExpired -> "会话已过期，需要重新授权。"
    is XiaomiAuthError.InterfaceUnavailable -> "当前无法发起授权：$reason"
}

data class XiaomiAuthAvailability(
    val oauthClientConfigured: Boolean,
    val oauthCallbackConfigured: Boolean,
    val oauthScopeConfigured: Boolean,
    val tokenExchangeConfigured: Boolean,
    val healthKitAppIdConfigured: Boolean,
    val available: Boolean,
    val summary: String,
    val detail: String
)

data class XiaomiSessionInfo(
    val state: XiaomiAuthState,
    val expiresAtEpochSec: Long?,
    val updatedAtEpochSec: Long
)

sealed class XiaomiAuthResult {
    data class Authorized(val session: XiaomiSessionInfo) : XiaomiAuthResult()
    data class Failed(val error: XiaomiAuthError) : XiaomiAuthResult()
    object Cancelled : XiaomiAuthResult()
}
