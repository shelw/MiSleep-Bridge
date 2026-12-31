package com.misleep.bridge.auth

import android.content.Context

/**
 * Decoupled authorization state manager used by the auth screen.
 *
 * It only reports availability and a safe failure while no approved Xiaomi
 * client exists. It does not open a fake login page, ask for a password,
 * read cookies, or store tokens.
 */
class XiaomiAuthManager(context: Context) {

    private val appContext = context.applicationContext
    private val config = XiaomiAuthConfig.fromResources(appContext)
    private val repository = XiaomiAuthRepository(config)
    private val session = XiaomiSessionManager(appContext)

    fun availability(): XiaomiAuthAvailability = repository.availability()

    fun currentSession(): XiaomiSessionInfo = session.current()

    fun officialAuthorizationUrlForTest(state: String): String? =
        repository.buildOfficialAuthorizationUrl(state)

    fun requestAuthorization(): XiaomiAuthResult {
        val availability = repository.availability()
        if (!availability.available) {
            return XiaomiAuthResult.Failed(
                XiaomiAuthError.InterfaceUnavailable(availability.summary)
            )
        }
        // Approved OAuth configuration exists, but this build deliberately
        // does not implement client_secret/token exchange or account access.
        return XiaomiAuthResult.Failed(
            XiaomiAuthError.AuthorizationFailed(
                "官方 OAuth 授权码兑换后端尚未接入；本应用不会在客户端保存 client_secret"
            )
        )
    }

    fun cancelAuthorization(): XiaomiAuthResult {
        session.cancelAuthorization()
        return XiaomiAuthResult.Cancelled
    }

    fun expireSessionIfNeeded(): XiaomiSessionInfo = session.current()
}
