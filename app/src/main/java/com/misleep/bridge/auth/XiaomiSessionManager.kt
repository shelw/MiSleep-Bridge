package com.misleep.bridge.auth

import android.content.Context

/**
 * Stores only non-sensitive authorization session metadata.
 *
 * No access token, refresh token, account password, verification code or
 * openId is written to preferences. If a token flow is approved later, tokens
 * must be stored with Android Keystore-backed encryption instead of this
 * preference file.
 */
class XiaomiSessionManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun current(): XiaomiSessionInfo {
        val stateName = prefs.getString(KEY_STATE, XiaomiAuthState.UNAUTHENTICATED.name)
        val state = try {
            XiaomiAuthState.valueOf(stateName ?: XiaomiAuthState.UNAUTHENTICATED.name)
        } catch (_: Throwable) {
            XiaomiAuthState.UNAUTHENTICATED
        }
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L).takeIf { it > 0L }
        val updatedAt = prefs.getLong(KEY_UPDATED_AT, 0L)
        if (state == XiaomiAuthState.AUTHORIZED &&
            expiresAt != null &&
            nowSec() >= expiresAt
        ) {
            markExpired()
            return XiaomiSessionInfo(XiaomiAuthState.EXPIRED, expiresAt, nowSec())
        }
        return XiaomiSessionInfo(state, expiresAt, updatedAt)
    }

    fun markAuthorizing() {
        write(XiaomiAuthState.AUTHORIZING, null)
    }

    fun markAuthorized(expiresAtEpochSec: Long?) {
        write(XiaomiAuthState.AUTHORIZED, expiresAtEpochSec)
    }

    fun markExpired() {
        write(XiaomiAuthState.EXPIRED, prefs.getLong(KEY_EXPIRES_AT, 0L).takeIf { it > 0L })
    }

    fun cancelAuthorization() {
        write(XiaomiAuthState.UNAUTHENTICATED, null)
    }

    private fun write(state: XiaomiAuthState, expiresAt: Long?) {
        prefs.edit()
            .putString(KEY_STATE, state.name)
            .putLong(KEY_EXPIRES_AT, expiresAt ?: 0L)
            .putLong(KEY_UPDATED_AT, nowSec())
            .apply()
    }

    private fun nowSec(): Long = System.currentTimeMillis() / 1000L

    companion object {
        private const val PREFS = "xiaomi_auth_session"
        private const val KEY_STATE = "state"
        private const val KEY_EXPIRES_AT = "expires_at_epoch_sec"
        private const val KEY_UPDATED_AT = "updated_at_epoch_sec"
    }
}
