package com.misleep.bridge.auth

import android.content.Context
import com.misleep.bridge.R

/**
 * Configuration for an app that has already been approved by Xiaomi.
 *
 * The APK intentionally ships without a client_id, redirect_uri, or backend
 * token-exchange URL. client_secret must never be embedded in the APK.
 */
data class XiaomiAuthConfig(
    val oauthClientId: String?,
    val oauthRedirectUri: String?,
    val oauthScope: String?,
    val tokenExchangeUrl: String?,
    val healthKitAppId: String?
) {
    val oauthClientConfigured: Boolean get() = !oauthClientId.isNullOrBlank()
    val oauthCallbackConfigured: Boolean get() = !oauthRedirectUri.isNullOrBlank()
    val oauthScopeConfigured: Boolean get() = !oauthScope.isNullOrBlank()
    val tokenExchangeConfigured: Boolean get() = !tokenExchangeUrl.isNullOrBlank()
    val healthKitAppIdConfigured: Boolean get() = !healthKitAppId.isNullOrBlank()

    val officialOAuthRequestConfigured: Boolean
        get() = oauthClientConfigured && oauthCallbackConfigured && oauthScopeConfigured

    val officialOAuthFullyConfigured: Boolean
        get() = officialOAuthRequestConfigured && tokenExchangeConfigured

    companion object {
        const val OFFICIAL_OAUTH_AUTHORIZE_ENDPOINT =
            "https://account.xiaomi.com/oauth2/authorize"
        const val OFFICIAL_OAUTH_SCOPE_PROVIDER = "healthkit"

        fun fromResources(context: Context): XiaomiAuthConfig = XiaomiAuthConfig(
            oauthClientId = context.getString(R.string.xiaomi_oauth_client_id)
                .trim().takeIf { it.isNotEmpty() },
            oauthRedirectUri = context.getString(R.string.xiaomi_oauth_redirect_uri)
                .trim().takeIf { it.isNotEmpty() },
            oauthScope = context.getString(R.string.xiaomi_oauth_scope)
                .trim().takeIf { it.isNotEmpty() },
            tokenExchangeUrl = context.getString(R.string.xiaomi_oauth_token_exchange_url)
                .trim().takeIf { it.isNotEmpty() },
            healthKitAppId = context.getString(R.string.xiaomi_healthkit_app_id)
                .trim().takeIf { it.isNotEmpty() }
        )
    }
}
