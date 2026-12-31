package com.misleep.bridge.auth

import android.net.Uri
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Pure preflight/URL builder for Xiaomi's documented OAuth 2.0 code flow.
 * It never creates a token exchange by guessing credentials or faking a backend.
 */
class XiaomiAuthRepository(private val config: XiaomiAuthConfig) {

    fun availability(): XiaomiAuthAvailability {
        val oauthReady = config.officialOAuthFullyConfigured
        val healthKitReady = false // MiHealthKit SDK is not bundled in this app.
        val summary = when {
            oauthReady -> "官方 OAuth 配置已填写，但当前版本尚未接入后端授权码兑换"
            config.officialOAuthRequestConfigured -> "官方 OAuth 配置不完整：缺少授权码兑换后端地址"
            else -> "未配置已审批的小米开放平台 OAuth 客户端"
        }
        val detail = buildString {
            appendLine("小米账号 OAuth 2.0 授权码模式：")
            appendLine("  client_id：${if (config.oauthClientConfigured) "已配置" else "未配置"}")
            appendLine("  redirect_uri：${if (config.oauthCallbackConfigured) "已配置" else "未配置"}")
            appendLine("  scope：${if (config.oauthScopeConfigured) "已配置" else "未配置"}")
            appendLine("  授权码兑换后端：${if (config.tokenExchangeConfigured) "已配置" else "未配置"}")
            append("MiHealthKit AppId：${if (config.healthKitAppIdConfigured) "已配置" else "未配置"}")
        }
        return XiaomiAuthAvailability(
            oauthClientConfigured = config.oauthClientConfigured,
            oauthCallbackConfigured = config.oauthCallbackConfigured,
            oauthScopeConfigured = config.oauthScopeConfigured,
            tokenExchangeConfigured = config.tokenExchangeConfigured,
            healthKitAppIdConfigured = config.healthKitAppIdConfigured,
            available = oauthReady,
            summary = summary,
            detail = detail
        )
    }

    /**
     * Builds the documented official authorization URL. Returns null until a
     * client_id, redirect_uri and scope have been approved and configured.
     */
    fun buildOfficialAuthorizationUrl(state: String): String? {
        if (!config.officialOAuthRequestConfigured) return null
        if (state.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .authority("account.xiaomi.com")
            .appendPath("oauth2")
            .appendPath("authorize")
            .appendQueryParameter("client_id", config.oauthClientId)
            .appendQueryParameter("redirect_uri", config.oauthRedirectUri)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", config.oauthScope)
            .appendQueryParameter("scope_provider", XiaomiAuthConfig.OFFICIAL_OAUTH_SCOPE_PROVIDER)
            .appendQueryParameter("state", state)
            // Default is true; false makes the user see and confirm the grant page.
            .appendQueryParameter("skip_confirm", "false")
            .build()
            .toString()
    }

    /**
     * Maps transport failures to the auth error model. Currently no real
     * network call is made while the approved client is absent; these paths
     * are ready for the future official OAuth implementation.
     */
    fun classifyFailure(t: Throwable): XiaomiAuthError = when (t) {
        is SocketTimeoutException -> XiaomiAuthError.Timeout
        is IOException -> XiaomiAuthError.NetworkFailure
        else -> XiaomiAuthError.AuthorizationFailed(t.message ?: "未知错误")
    }
}
