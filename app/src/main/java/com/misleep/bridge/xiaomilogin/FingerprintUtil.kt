package com.misleep.bridge.xiaomilogin

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

internal object FingerprintUtil {
    fun sha256(vararg parts: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEachIndexed { index, part ->
            if (index > 0) digest.update(0x1f)
            digest.update(part.toByteArray(StandardCharsets.UTF_8))
        }
        return digest.digest().joinToString("") { byte ->
            "%02x".format(byte.toInt() and 0xFF)
        }
    }
}
