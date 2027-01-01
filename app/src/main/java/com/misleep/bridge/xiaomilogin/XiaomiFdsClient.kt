package com.misleep.bridge.xiaomilogin

import android.util.Base64
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * FDS presigned download support for Xiaomi sport GPS/record objects.
 *
 * The FDS key-material layout and AES-CBC object decryption follow the public
 * Mi Fitness parser in ilyasaftr/better-mi-fitness-sync (MIT, Copyright (c)
 * 2026 Ilyasa Fathur Rahman). See THIRD_PARTY_NOTICES.md at the repository root.
 *
 * The Xiaomi health API only returns a short-lived HTTPS URL. This client
 * accepts the URL only when its host is still under the existing Xiaomi health
 * domain allowlist. If a regional/OSS host is observed later, it must be
 * added explicitly after review rather than silently contacting any host.
 */
class XiaomiFdsClient(private val passport: XiaomiPassportClient) {

    data class Meta(
        val url: String,
        val objectKey: String,
        val method: String,
        val expiresTime: Long?,
        val serverKey: String
    )

    fun genDownloadUrl(
        session: XiaomiPassportClient.AccountSession,
        sid: String,
        timeSec: Long,
        suffix: String
    ): Meta {
        val payload = JsonObject().apply {
            addProperty("did", sid)
            add("items", com.google.gson.JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("timestamp", timeSec)
                    addProperty("suffix", suffix)
                })
            })
        }.toString()
        val response = passport.apiPost(
            session = session,
            path = "/healthapp/service/gen_download_url",
            payload = payload,
            signPath = "/service/gen_download_url"
        )
        val code = response.optInt("code", 0)
        if (code != 0) {
            if (code == 401 || code == 403) throw XiaomiAuthExpiredException("FDS 会话失效")
            throw XiaomiLoginException("FDS 下载地址接口返回错误（代码 $code）")
        }
        val result = response.obj("result") ?: throw XiaomiLoginException("FDS 响应缺少 result")
        val serverKey = suffix + "_" + timeSec
        val entry = result.obj(serverKey)
            ?: result.entrySet().firstOrNull()?.value?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw XiaomiLoginException("FDS 响应缺少下载条目")
        val url = entry.optStringValue("url")
        val objectKey = entry.optStringValue("obj_key")
        if (url.isBlank() || objectKey.isBlank()) {
            throw XiaomiLoginException("FDS 下载条目缺少 url 或 obj_key")
        }
        validateFdsUrl(url)
        return Meta(
            url = url,
            objectKey = objectKey,
            method = entry.optStringValue("method").ifBlank { "GET" }.uppercase(),
            expiresTime = entry.get("expires_time")?.takeIf { it.isJsonPrimitive }?.asLong,
            serverKey = serverKey
        )
    }

    fun downloadSportGps(
        session: XiaomiPassportClient.AccountSession,
        sid: String,
        timeSec: Long,
        tzQuarters: Int,
        protoType: Int
    ): ByteArray {
        val suffix = FdsKeys.sportSuffix(
            sid = sid,
            timeSec = timeSec,
            tzQuarters = tzQuarters,
            protoType = protoType,
            fileType = FdsKeys.FILE_TYPE_GPS
        )
        val meta = genDownloadUrl(session, sid, timeSec, suffix)
        return downloadDecrypted(meta)
    }

    fun downloadDecrypted(meta: Meta): ByteArray {
        if (meta.method != "GET") {
            throw XiaomiLoginException("FDS 只允许下载 GET 对象")
        }
        validateFdsUrl(meta.url)
        var currentUrl = meta.url
        var redirects = 0
        while (true) {
            val conn = open(currentUrl)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: throw XiaomiLoginException("FDS 重定向缺少地址")
                    validateFdsUrl(location)
                    if (++redirects > 3) throw XiaomiLoginException("FDS 重定向次数过多")
                    currentUrl = location
                    continue
                }
                if (code != 200) throw XiaomiLoginException("FDS 下载失败（HTTP $code）")
                val text = readLimited(conn.inputStream, MAX_FDS_BYTES)
                    .toString(StandardCharsets.UTF_8)
                    .trim()
                if (text.isEmpty()) throw XiaomiLoginException("FDS 下载内容为空")
                return FdsAes.decryptBase64(meta.objectKey, text)
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15_000
        conn.readTimeout = 45_000
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.setRequestProperty("Accept-Encoding", "identity")
        conn.setRequestProperty("Connection", "close")
        return conn
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > limit) throw XiaomiLoginException("FDS 对象过大")
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun validateFdsUrl(url: String) {
        val uri = try {
            URI(url)
        } catch (_: Throwable) {
            throw XiaomiLoginException("FDS 地址格式异常")
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) {
            throw XiaomiLoginException("FDS 只允许 HTTPS")
        }
        // The URL is a short-lived presigned object URL returned by the
        // authenticated Xiaomi health API. It may point at Xiaomi's FDS object
        // storage rather than hlth.io.mi.com, so allow only Xiaomi-owned FDS
        // hosts. No cookies or account headers are sent on this download.
        val host = uri.host.orEmpty().lowercase(java.util.Locale.US)
        val allowed = host == "hlth.io.mi.com" ||
            host.endsWith(".hlth.io.mi.com") ||
            host == "fds.api.xiaomi.com" ||
            host.endsWith(".fds.api.xiaomi.com") ||
            host == "fds.api.mi.com" ||
            host.endsWith(".fds.api.mi.com")
        if (host.isBlank() || !allowed) {
            throw XiaomiLoginException("FDS 地址不在允许的小米域名内")
        }
    }

    private fun JsonObject.optStringValue(name: String): String =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString ?: ""

    private fun JsonObject.optInt(name: String, default: Int): Int =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull() ?: default

    private fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    companion object {
        private const val MAX_FDS_BYTES = 24 * 1024 * 1024
    }
}

/**
 * FDS sport addressing keys. The suffix is:
 * URL-safe-base64(key material) + "_" + URL-safe-base64(SHA1(sid)).
 */
object FdsKeys {
    const val FILE_TYPE_RECORD = 0
    const val FILE_TYPE_GPS = 2
    const val FILE_TYPE_RECOVER_RATE = 3
    private const val DATA_TYPE_SPORT = 1

    fun sportSuffix(
        sid: String,
        timeSec: Long,
        tzQuarters: Int,
        protoType: Int,
        fileType: Int
    ): String {
        val material = sportKeyMaterial(timeSec, tzQuarters, protoType, fileType)
        val left = Base64.encodeToString(material, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val sha = MessageDigest.getInstance("SHA-1").digest(sid.toByteArray(StandardCharsets.UTF_8))
        val right = Base64.encodeToString(sha, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return left + "_" + right
    }

    /**
     * 6-byte FDS key material: int32 little-endian time + timezone quarters +
     * type byte. Extracted as a pure function so it can be cross-checked
     * against the reference implementation without Android Base64.
     */
    fun sportKeyMaterial(
        timeSec: Long,
        tzQuarters: Int,
        protoType: Int,
        fileType: Int
    ): ByteArray {
        val typeByte = ((DATA_TYPE_SPORT shl 7) + (protoType shl 2) + fileType) and 0xFF
        val t = timeSec.toInt()
        return byteArrayOf(
            (t and 0xFF).toByte(),
            ((t ushr 8) and 0xFF).toByte(),
            ((t ushr 16) and 0xFF).toByte(),
            ((t ushr 24) and 0xFF).toByte(),
            (tzQuarters and 0xFF).toByte(),
            typeByte.toByte()
        )
    }
}

/** AES-128-CBC/PKCS5 with the fixed Xiaomi FDS IV. */
object FdsAes {
    private val fixedIv = "1234567887654321".toByteArray(StandardCharsets.US_ASCII)

    fun decryptBase64(objectKey: String, text: String): ByteArray {
        val decodedKey = Base64.decode(objectKey, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        require(decodedKey.size == 16) { "FDS AES key must be 16 bytes" }
        val cleaned = text.trim().removeSurrounding("\"")
        val ciphertext = Base64.decode(cleaned, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        require(ciphertext.isNotEmpty() && ciphertext.size % 16 == 0) { "FDS ciphertext length invalid" }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(decodedKey, "AES"),
            IvParameterSpec(fixedIv)
        )
        return cipher.doFinal(ciphertext)
    }
}
