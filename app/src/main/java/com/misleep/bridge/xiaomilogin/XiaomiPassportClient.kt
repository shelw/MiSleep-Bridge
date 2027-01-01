package com.misleep.bridge.xiaomilogin

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/**
 * Independent Xiaomi Passport QR login and read-only data feasibility probe.
 *
 * Portions of the QR-login, RC4 request-signing and health API request flow
 * are adapted from OhiyoX/xiaomi-health-connect-bridge (MIT, Copyright (c)
 * 2026 OhiyoX). See THIRD_PARTY_NOTICES.md at the repository root.
 *
 * All endpoints are HTTPS and host-allowlisted. The client never reads cookies
 * from another app, never injects JavaScript, never asks for a password or
 * verification code, and never sends credentials to an unknown domain.
 *
 * This is an independent, non-official integration path. The protocols follow
 * public reverse-engineering work, not a Xiaomi-published third-party API.
 */
class XiaomiPassportClient {

    data class QrTicket(
        val qrUrl: String,
        val loginUrl: String,
        val pollUrl: String,
        val timeoutSec: Int
    )

    data class AccountSession(
        val userId: String,
        val passToken: String,
        val ssecurity: ByteArray,
        val cookieHeader: String
    ) {
        override fun toString(): String =
            "AccountSession(userId=${userId.takeLast(4)}, passToken=<redacted>, cookieHeader=<redacted>)"
    }

    private data class HttpResult(
        val code: Int,
        val body: String,
        val setCookies: List<String>,
        val retryAfterSec: Long? = null
    )

    private data class LoginResponse(
        val userId: String,
        val passToken: String,
        val ssecurityBase64: String,
        val cUserId: String?
    )

    fun fetchQr(): QrTicket {
        val qs = urlEnc("?sid=$SID&_json=true")
        val url = "$ACCOUNT_BASE/longPolling/loginUrl?" + listOf(
            "_qrsize" to "480",
            "qs" to qs,
            "callback" to STS_CALLBACK,
            "_hasLogo" to "false",
            "sid" to SID,
            "serviceParam" to "",
            "_locale" to "zh_CN",
            "_dc" to System.currentTimeMillis().toString()
        ).joinToString("&") { (key, value) -> "$key=${urlEnc(value)}" }
        requireAccountUrl(url)
        val result = request(url, headers = mapOf("User-Agent" to LOGIN_UA))
        if (result.code != 200) throw XiaomiLoginException("获取登录二维码失败（HTTP ${result.code}）")
        val json = parseMiJson(result.body) ?: throw XiaomiLoginException("登录二维码响应格式异常")
        if (json.optInt("code") != 0) {
            throw XiaomiLoginException("获取登录二维码失败（代码 ${json.optInt("code")}）")
        }
        val qr = json.optString("qr")
        val login = json.optString("loginUrl")
        val lp = json.optString("lp")
        if (qr.isBlank() || lp.isBlank()) throw XiaomiLoginException("登录二维码缺少必要字段")
        requireAccountUrl(qr)
        requireAccountUrl(lp)
        if (login.isNotBlank()) requireAccountUrl(login)
        return QrTicket(
            qrUrl = qr,
            loginUrl = login,
            pollUrl = lp,
            timeoutSec = json.optInt("timeout").takeIf { it in 10..900 } ?: 300
        )
    }

    fun downloadQrImage(ticket: QrTicket): ByteArray {
        requireAccountUrl(ticket.qrUrl)
        val conn = open(ticket.qrUrl, headers = mapOf("User-Agent" to LOGIN_UA))
        return try {
            val code = conn.responseCode
            if (code != 200) throw XiaomiLoginException("下载登录二维码失败（HTTP $code）")
            val contentType = conn.contentType.orEmpty()
            if (!contentType.startsWith("image/", ignoreCase = true)) {
                throw XiaomiLoginException("登录二维码响应不是图片")
            }
            readLimited(conn.inputStream, MAX_QR_IMAGE_BYTES)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Polls the QR ticket. Returns null on timeout or when [isCancelled] turns
     * true. It does not follow redirects or send account credentials.
     */
    fun pollQr(
        ticket: QrTicket,
        isCancelled: () -> Boolean = { false }
    ): Pair<String, String>? {
        requireAccountUrl(ticket.pollUrl)
        val deadline = System.currentTimeMillis() + ticket.timeoutSec * 1000L
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            try {
                val result = request(ticket.pollUrl, headers = mapOf("User-Agent" to LOGIN_UA))
                if (result.code == 200) {
                    val json = parseMiJson(result.body)
                    if (json != null) {
                        val cookies = parseSetCookies(result.setCookies)
                        val uid = json.optString("userId").ifEmpty { cookies["userId"].orEmpty() }
                        val pass = json.optString("passToken").ifEmpty { cookies["passToken"].orEmpty() }
                        if (uid.isNotBlank() && pass.isNotBlank()) return uid to pass
                    }
                }
            } catch (_: XiaomiLoginException) {
                // A transient poll failure is retried until the QR expires.
            } catch (_: Throwable) {
                // No credential data is included in errors or retried blindly.
            }
            try {
                Thread.sleep(2000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
        return null
    }

    /**
     * Exchanges userId/passToken for the short-lived miothealth session and
     * returns the rotated passToken that must be written back.
     */
    fun validateSession(session: XiaomiCookieSession): AccountSession {
        if (session.userId.isBlank() || session.passToken.isBlank()) {
            throw XiaomiLoginException("缺少小米登录会话，请重新扫码")
        }
        val result = request(
            "$ACCOUNT_BASE/pass/serviceLogin?_json=true&sid=$SID",
            headers = mapOf(
                "User-Agent" to LOGIN_UA,
                "Cookie" to "userId=${session.userId}; passToken=${session.passToken}"
            )
        )
        if (result.code != 200) throw XiaomiLoginException("验证授权失败（HTTP ${result.code}）")
        val json = parseMiJson(result.body) ?: throw XiaomiLoginException("授权验证响应格式异常")
        val code = json.optInt("code")
        if (code != 0) {
            if (isAuthCode(code)) throw XiaomiAuthExpiredException("会话可能已过期，请重新扫码登录")
            throw XiaomiLoginException("验证授权失败（代码 $code）")
        }
        val ssecurity = json.optString("ssecurity")
        if (ssecurity.isBlank()) throw XiaomiLoginException("授权服务没有返回可用会话")
        val uid = json.optString("userId").ifEmpty { session.userId }
        val pass = json.optString("passToken").ifEmpty { session.passToken }
        val cUserId = json.optString("cUserId").ifBlank { null }
        val cookies = LinkedHashMap<String, String>()
        cookies.putAll(parseSetCookies(result.setCookies))
        cookies["userId"] = uid
        cookies["passToken"] = pass
        cUserId?.let { cookies["cUserId"] = it }

        val location = json.optString("location")
        if (location.isNotBlank()) {
            requireStsUrl(location)
            val follow = request(location, headers = mapOf("User-Agent" to LOGIN_UA))
            if (follow.code !in 200..399) {
                throw XiaomiLoginException("授权会话兑换失败（HTTP ${follow.code}）")
            }
            cookies.putAll(parseSetCookies(follow.setCookies))
        }
        val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return AccountSession(
            userId = uid,
            passToken = pass,
            ssecurity = Base64.getDecoder().decode(ssecurity),
            cookieHeader = cookieHeader
        )
    }

    /**
     * Read-only interface check. Requests one page of 'sleep' data for the
     * most recent 72 hours and reports only metadata (count/field names/time
     * bounds). It never displays, stores or syncs raw health values.
     */
    fun probeSleep(session: AccountSession, nowSec: Long = System.currentTimeMillis() / 1000L): XiaomiSleepProbeResult {
        val start = nowSec - 72L * 3600L
        val payload = JsonObject().apply {
            addProperty("key", "sleep")
            addProperty("start_time", start)
            addProperty("end_time", nowSec)
            addProperty("reverse", true)
        }.toString()
        val result = apiPost(session, FITNESS_PATH, payload)
        val code = result.optInt("code", 0)
        if (code != 0) {
            if (isAuthCode(code)) throw XiaomiAuthExpiredException("接口返回会话失效，请重新验证或登录")
            throw XiaomiLoginException("睡眠接口返回错误（代码 $code）")
        }
        val resultObj = result.obj("result") ?: throw XiaomiLoginException("睡眠接口缺少结果对象")
        val list = resultObj.arr("data_list") ?: JsonArray()
        val fields = LinkedHashSet<String>()
        var firstTime: Long? = null
        var lastTime: Long? = null
        for (item in list) {
            if (!item.isJsonObject) continue
            val row = item.asJsonObject
            val time = row.optLong("time").takeIf { it > 0 }
            if (time != null) {
                firstTime = firstTime?.let { minOf(it, time) } ?: time
                lastTime = lastTime?.let { maxOf(it, time) } ?: time
            }
            val value = row.get("value")
            val valueObject = when {
                value == null || value.isJsonNull -> null
                value.isJsonObject -> value.asJsonObject
                value.isJsonPrimitive -> runCatching {
                    JsonParser.parseString(value.asString).takeIf { it.isJsonObject }?.asJsonObject
                }.getOrNull()
                else -> null
            }
            valueObject?.keySet()?.forEach { fields += it }
        }
        return XiaomiSleepProbeResult(
            recordCount = list.size(),
            hasMore = resultObj.optBoolean("has_more"),
            fields = fields.sorted(),
            firstTimeSec = firstTime,
            lastTimeSec = lastTime,
            key = "sleep"
        )
    }

    /**
     * Fetches one page of the real 'sleep' rows for the incremental sync.
     *
     * Only the already verified account session is used, and only the
     * allowlisted health host is contacted. The raw value is returned to the
     * caller for local parsing; this class never logs or persists it.
     */
    fun fetchSleepPage(
        session: AccountSession,
        startSec: Long,
        endSec: Long,
        nextKey: String? = null
    ): XiaomiSleepPage {
        require(startSec < endSec) { "sleep query start must be before end" }
        val payload = JsonObject().apply {
            addProperty("key", "sleep")
            addProperty("start_time", startSec)
            addProperty("end_time", endSec)
            addProperty("reverse", true)
            if (!nextKey.isNullOrBlank()) addProperty("next_key", nextKey)
        }.toString()
        val response = apiPost(session, FITNESS_PATH, payload)
        val code = response.optInt("code", 0)
        if (code != 0) {
            if (isAuthCode(code)) throw XiaomiAuthExpiredException("睡眠接口会话失效")
            throw XiaomiLoginException("睡眠接口返回错误（代码 $code）")
        }
        val result = response.obj("result") ?: throw XiaomiLoginException("睡眠接口缺少结果对象")
        val list = result.arr("data_list") ?: JsonArray()
        val rows = ArrayList<XiaomiSleepRow>(list.size())
        for (element in list) {
            if (!element.isJsonObject) continue
            val row = element.asJsonObject
            val time = row.optLong("time")
            if (time <= 0L) continue
            val valueElement = row.get("value")
            val valueText = when {
                valueElement == null || valueElement.isJsonNull -> ""
                valueElement.isJsonPrimitive && valueElement.asJsonPrimitive.isString ->
                    valueElement.asString
                else -> valueElement.toString()
            }
            if (valueText.isBlank()) continue
            rows += XiaomiSleepRow(
                sid = row.optString("sid").takeIf { it.isNotBlank() },
                key = row.optString("key").ifBlank { "sleep" },
                timeSec = time,
                updateTimeSec = row.optLong("update_time")
                    .takeIf { it > 0L }
                    ?: row.optLong("updatetime").takeIf { it > 0L },
                valueJson = valueText
            )
        }
        return XiaomiSleepPage(
            rows = rows,
            hasMore = result.optBoolean("has_more"),
            nextKey = result.optString("next_key").takeIf { it.isNotBlank() }
        )
    }

    /**
     * Generic by-time fitness page. Sleep keeps its own wrapper for clarity;
     * heart rate uses this same real endpoint with key=heart_rate.
     */
    fun fetchFitnessPage(
        session: AccountSession,
        key: String,
        startSec: Long,
        endSec: Long,
        nextKey: String? = null
    ): XiaomiFitnessPage {
        require(key.isNotBlank()) { "fitness key is required" }
        require(startSec < endSec) { "fitness query start must be before end" }
        val payload = JsonObject().apply {
            addProperty("key", key)
            addProperty("start_time", startSec)
            addProperty("end_time", endSec)
            addProperty("reverse", true)
            if (!nextKey.isNullOrBlank()) addProperty("next_key", nextKey)
        }.toString()
        val response = apiPost(session, FITNESS_PATH, payload)
        val code = response.optInt("code", 0)
        if (code != 0) {
            if (isAuthCode(code)) throw XiaomiAuthExpiredException("健康数据接口会话失效")
            throw XiaomiLoginException("健康数据接口返回错误（代码 $code）")
        }
        val result = response.obj("result") ?: throw XiaomiLoginException("健康数据接口缺少结果对象")
        val list = result.arr("data_list") ?: JsonArray()
        val rows = ArrayList<XiaomiFitnessRow>(list.size())
        for (element in list) {
            if (!element.isJsonObject) continue
            val row = element.asJsonObject
            val time = row.optLong("time")
            if (time <= 0L) continue
            val valueElement = row.get("value")
            val valueText = when {
                valueElement == null || valueElement.isJsonNull -> ""
                valueElement.isJsonPrimitive && valueElement.asJsonPrimitive.isString ->
                    valueElement.asString
                else -> valueElement.toString()
            }
            if (valueText.isBlank()) continue
            rows += XiaomiFitnessRow(
                sid = row.optString("sid").takeIf { it.isNotBlank() },
                key = row.optString("key").ifBlank { key },
                timeSec = time,
                updateTimeSec = row.optLong("update_time")
                    .takeIf { it > 0L }
                    ?: row.optLong("updatetime").takeIf { it > 0L },
                valueJson = valueText
            )
        }
        return XiaomiFitnessPage(
            rows = rows,
            hasMore = result.optBoolean("has_more"),
            nextKey = result.optString("next_key").takeIf { it.isNotBlank() }
        )
    }

    /**
     * Real sport summaries. GPS/record details are separate FDS objects and
     * are fetched only through the allowlisted Xiaomi FDS helper.
     */
    fun fetchSportPage(
        session: AccountSession,
        startSec: Long,
        endSec: Long,
        nextKey: String? = null,
        limit: Int = 50
    ): XiaomiSportPage {
        require(startSec < endSec) { "sport query start must be before end" }
        val payload = JsonObject().apply {
            addProperty("start_time", startSec)
            addProperty("end_time", endSec)
            addProperty("limit", limit.coerceIn(1, 50))
            if (!nextKey.isNullOrBlank()) addProperty("next_key", nextKey)
        }.toString()
        val response = apiPost(session, SPORT_PATH, payload)
        val code = response.optInt("code", 0)
        if (code != 0) {
            if (isAuthCode(code)) throw XiaomiAuthExpiredException("运动接口会话失效")
            throw XiaomiLoginException("运动接口返回错误（代码 $code）")
        }
        val result = response.obj("result") ?: throw XiaomiLoginException("运动接口缺少结果对象")
        val list = result.arr("sport_records") ?: JsonArray()
        val rows = ArrayList<XiaomiSportRecordRow>(list.size())
        for (element in list) {
            if (!element.isJsonObject) continue
            val row = element.asJsonObject
            val time = row.optLong("time")
            val valueElement = row.get("value")
            val valueText = when {
                valueElement == null || valueElement.isJsonNull -> ""
                valueElement.isJsonPrimitive && valueElement.asJsonPrimitive.isString ->
                    valueElement.asString
                else -> valueElement.toString()
            }
            if (valueText.isBlank()) continue
            rows += XiaomiSportRecordRow(
                key = row.optString("key").ifBlank { "sport" },
                timeSec = time,
                valueJson = valueText,
                category = row.optString("category"),
                sid = row.optString("sid").takeIf { it.isNotBlank() }
            )
        }
        return XiaomiSportPage(
            rows = rows,
            hasMore = result.optBoolean("has_more"),
            nextKey = result.optString("next_key").takeIf { it.isNotBlank() }
        )
    }

    /**
     * Signed request used by the FDS helper. [path] is the real URL path and
     * [signPath] is the path used in the Xiaomi signature.
     */
    internal fun apiPost(
        session: AccountSession,
        path: String,
        payload: String,
        signPath: String = path
    ): JsonObject {
        val nonce = nonce()
        val signedNonce = signedNonce(session.ssecurity, nonce)
        val form = LinkedHashMap<String, String>()
        form["data"] = payload
        form["rc4_hash__"] = signature("POST", signPath, form, signedNonce)
        val encrypted = LinkedHashMap<String, String>()
        for ((key, value) in form) {
            encrypted[key] = Base64.getEncoder().encodeToString(rc4(signedNonce, value.toByteArray(StandardCharsets.UTF_8)))
        }
        encrypted["signature"] = signature("POST", signPath, encrypted, signedNonce)
        encrypted["_nonce"] = Base64.getEncoder().encodeToString(nonce)
        val body = encrypted.entries.joinToString("&") {
            "${urlEnc(it.key)}=${urlEnc(it.value)}"
        }.toByteArray(StandardCharsets.UTF_8)

        val url = HEALTH_BASE + path
        requireHealthUrl(url)
        val result = request(
            url = url,
            method = "POST",
            body = body,
            headers = mapOf(
                "User-Agent" to HEALTH_UA,
                "Cookie" to session.cookieHeader,
                "Content-Type" to "application/x-www-form-urlencoded"
            )
        )
        if (result.code == 401 || result.code == 403) {
            throw XiaomiAuthExpiredException("健康接口返回 HTTP ${result.code}")
        }
        if (result.code == 429) {
            throw XiaomiRateLimitException(result.retryAfterSec ?: 30L)
        }
        if (result.code != 200) throw XiaomiLoginException("健康接口 HTTP ${result.code}")
        val responseText = result.body.trim()
        if (responseText.startsWith("<")) {
            throw XiaomiAuthExpiredException("健康接口返回登录页，会话可能已过期")
        }
        val cipherText = runCatching { Base64.getDecoder().decode(responseText) }.getOrElse {
            throw XiaomiLoginException("健康接口响应无法解码")
        }
        val plain = String(rc4(signedNonce, cipherText), StandardCharsets.UTF_8)
        val json = runCatching { JsonParser.parseString(plain).asJsonObject }.getOrNull()
            ?: throw XiaomiLoginException("健康接口响应格式异常")
        val code = json.optInt("code", -1)
        if (code != 0 && (isAuthCode(code) || looksLikeAuth(json.optString("message")))) {
            throw XiaomiAuthExpiredException("健康接口会话失效")
        }
        return json
    }

    private fun request(
        url: String,
        method: String = "GET",
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap()
    ): HttpResult {
        val conn = open(url, method, body, headers)
        return try {
            val code = conn.responseCode
            val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
            HttpResult(
                code, text, responseCookies(conn),
                conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun open(
        url: String,
        method: String = "GET",
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        val connection = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Connection", "close")
        for ((key, value) in headers) connection.setRequestProperty(key, value)
        if (body != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
        }
        return connection
    }

    private fun responseCookies(conn: HttpURLConnection): List<String> {
        val out = ArrayList<String>()
        for ((key, values) in conn.headerFields) {
            if (key != null && key.equals("Set-Cookie", ignoreCase = true)) {
                out += values
            }
        }
        return out
    }

    private fun parseSetCookies(lines: List<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (line in lines) {
            val first = line.substringBefore(';')
            val idx = first.indexOf('=')
            if (idx > 0) out[first.substring(0, idx).trim()] = first.substring(idx + 1).trim()
        }
        return out
    }

    private fun parseMiJson(body: String): JsonObject? = try {
        val text = body.removePrefix("&&&START&&&").trim()
        JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Throwable) {
        null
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
                if (total > limit) throw XiaomiLoginException("登录二维码文件过大")
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun requireAccountUrl(url: String) {
        val uri = parseHttps(url)
        val host = uri.host.orEmpty().lowercase(Locale.US)
        if (!(host == "account.xiaomi.com" || host.endsWith(".account.xiaomi.com"))) {
            throw XiaomiLoginException("拒绝访问非小米账号域名")
        }
    }

    private fun requireStsUrl(url: String) {
        val host = parseHttps(url).host.orEmpty().lowercase(Locale.US)
        if (host != "sts-hlth.io.mi.com") {
            throw XiaomiLoginException("拒绝访问非小米授权域名")
        }
    }

    private fun requireHealthUrl(url: String) {
        val host = parseHttps(url).host.orEmpty().lowercase(Locale.US)
        if (host != "hlth.io.mi.com") {
            throw XiaomiLoginException("拒绝访问非小米健康数据域名")
        }
    }

    private fun parseHttps(url: String): URI {
        val uri = runCatching { URI(url) }.getOrElse { throw XiaomiLoginException("地址格式异常") }
        if (!"https".equals(uri.scheme, ignoreCase = true)) {
            throw XiaomiLoginException("拒绝使用非 HTTPS 地址")
        }
        return uri
    }

    private fun isAuthCode(code: Int): Boolean =
        code == 401 || code == 403 || code == -6 || code == -10001 || code == 70016

    private fun looksLikeAuth(message: String?): Boolean =
        message != null && (
            message.contains("auth", ignoreCase = true) ||
                message.contains("token", ignoreCase = true) ||
                message.contains("登录", ignoreCase = true) ||
                message.contains("过期", ignoreCase = true)
            )

    private fun nonce(): ByteArray {
        val random = ByteArray(8)
        SecureRandom().nextBytes(random)
        val minute = (System.currentTimeMillis() / 60000L).toInt()
        return random + byteArrayOf(
            ((minute ushr 24) and 0xFF).toByte(),
            ((minute ushr 16) and 0xFF).toByte(),
            ((minute ushr 8) and 0xFF).toByte(),
            (minute and 0xFF).toByte()
        )
    }

    private fun signedNonce(ssecurity: ByteArray, nonce: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ssecurity)
        digest.update(nonce)
        return digest.digest()
    }

    private fun signature(
        method: String,
        path: String,
        values: Map<String, String>,
        signedNonce: ByteArray
    ): String {
        var base = "$method&$path&data=${values["data"]}"
        values["rc4_hash__"]?.let { base += "&rc4_hash__=$it" }
        base += "&" + Base64.getEncoder().encodeToString(signedNonce)
        val sha1 = MessageDigest.getInstance("SHA-1").digest(base.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(sha1)
    }

    private fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        var i = 0
        j = 0
        fun next(): Int {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
            return s[(s[i] + s[j]) and 0xFF]
        }
        repeat(1024) { next() }
        val out = ByteArray(data.size)
        for (k in data.indices) out[k] = (data[k].toInt() xor next()).toByte()
        return out
    }

    private fun urlEnc(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    private fun JsonObject.optString(name: String): String =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString ?: ""

    private fun JsonObject.optInt(name: String, default: Int = 0): Int =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull() ?: default

    private fun JsonObject.optLong(name: String): Long =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.toLongOrNull() ?: 0L

    private fun JsonObject.optBoolean(name: String): Boolean =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString
            ?.toBooleanStrictOrNull() ?: false

    private fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arr(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    companion object {
        private const val ACCOUNT_BASE = "https://account.xiaomi.com"
        private const val STS_CALLBACK = "https://sts-hlth.io.mi.com/healthapp/sts"
        private const val HEALTH_BASE = "https://hlth.io.mi.com"
        private const val FITNESS_PATH = "/app/v1/data/get_fitness_data_by_time"
        private const val SPORT_PATH = "/app/v1/data/get_sport_records_by_time"
        private const val SID = "miothealth"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_QR_IMAGE_BYTES = 2 * 1024 * 1024

        private const val LOGIN_UA =
            "Dalvik/2.1.0 (Linux; U; Android 12; PJZ110 Build/ab8c0d1.1) " +
                "APP/mi.health APPV/359001 MK/U0FKMQ SDKV/5.3.0.release.68 " +
                "CPN/com.mi.health PassportSDK/"
        private const val HEALTH_UA =
            "Android-12-3.59.1-OnePlus-PJZ110"
    }
}
