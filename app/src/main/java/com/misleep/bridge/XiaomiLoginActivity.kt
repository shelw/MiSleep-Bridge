package com.misleep.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.misleep.bridge.ui.Palette
import com.misleep.bridge.ui.UiTokens
import com.misleep.bridge.ui.Motion
import com.misleep.bridge.ui.appText
import com.misleep.bridge.ui.card
import com.misleep.bridge.ui.chip
import com.misleep.bridge.ui.dp
import com.misleep.bridge.ui.divider
import com.misleep.bridge.ui.iconButton
import com.misleep.bridge.ui.pillButton
import com.misleep.bridge.ui.roundedBg
import com.misleep.bridge.ui.sectionTitle
import com.misleep.bridge.ui.spacer
import com.misleep.bridge.xiaomilogin.XiaomiAuthExpiredException
import com.misleep.bridge.xiaomilogin.XiaomiCookieSession
import com.misleep.bridge.xiaomilogin.CookieSessionManager
import com.misleep.bridge.xiaomilogin.XiaomiLoginException
import com.misleep.bridge.xiaomilogin.XiaomiPassportClient
import com.misleep.bridge.xiaomilogin.XiaomiSleepProbeResult
import com.misleep.bridge.integration.XiaomiSleepSyncRunner
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Independent Xiaomi account QR login and read-only sleep-interface probe.
 *
 * Security boundaries:
 *  - the five-second risk gate and manual checkbox are mandatory;
 *  - no password/CAPTCHA fields and no WebView;
 *  - credentials are only sent to allowlisted Xiaomi HTTPS hosts;
 *  - the cookie is encrypted with Android Keystore and never displayed/logged;
 *  - no Health Connect write, no automatic sync, no upload to a developer server;
 *  - the sleep probe needs an explicit second confirmation.
 */
class XiaomiLoginActivity : Activity() {

    private lateinit var palette: Palette
    private lateinit var manager: CookieSessionManager
    private lateinit var client: XiaomiPassportClient
    private lateinit var body: FrameLayout
    private val handler = Handler(Looper.getMainLooper())

    private var gateDeadlineElapsedMs: Long = 0L
    private var gateAcknowledged = false
    private var showGate = true

    private var countdownView: TextView? = null
    private var riskCheckbox: CheckBox? = null
    private var continueButton: LinearLayout? = null

    private var session: XiaomiCookieSession? = null
    private var validated: XiaomiPassportClient.AccountSession? = null
    private var probeResult: XiaomiSleepProbeResult? = null
    private var syncResult: XiaomiSleepSyncRunner.Result? = null
    private var validationMessage: String? = null
    private var probeError: String? = null
    private var busy = false

    @Volatile
    private var generation = 0
    private var qrTicket: XiaomiPassportClient.QrTicket? = null
    private var qrBitmap: Bitmap? = null
    private var qrLoading = false
    private var qrPolling = false
    private var qrStatus: String = ""

    private val ticker = object : Runnable {
        override fun run() = updateGate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Palette(this)
        manager = CookieSessionManager(applicationContext)
        client = XiaomiPassportClient()
        session = manager.load()
        gateDeadlineElapsedMs = savedInstanceState?.getLong(KEY_GATE_DEADLINE, 0L) ?: 0L

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(UiTokens.Space.screenH), dp(UiTokens.Space.screenTop), dp(UiTokens.Space.screenH), 0)
        }
        root.addView(buildHeader())
        body = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(body)
        setContentView(root)
        Motion.fadeIn(root, this, 200L, 0f)

        if (session != null) {
            gateAcknowledged = true
            showGate = false
            renderManagement()
        } else {
            showGate = true
            showRiskGate()
        }
    }

    private fun buildHeader(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(12))
        }
        val back = iconButton(
            R.drawable.ic_chevron_right,
            40,
            palette.textPrimary,
            palette,
            "返回"
        ) { finish() }
        back.rotation = 180f
        row.addView(back)
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(8) }
        }
        text.addView(appText("小米账号独立登录", UiTokens.Type.screenTitle, palette.textPrimary, bold = true))
        text.addView(appText("非官方数据接入探索 · 独立会话", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        row.addView(text)
        return row
    }

    // ---------------------------------------------------------------------
    // Mandatory five-second risk gate
    // ---------------------------------------------------------------------

    private fun showRiskGate() {
        showGate = true
        gateAcknowledged = false
        generation++
        qrLoading = false
        qrPolling = false
        qrTicket = null
        qrBitmap = null
        gateDeadlineElapsedMs = SystemClock.elapsedRealtime() + GATE_MS
        body.removeAllViews()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(28))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(column)
        }

        val intro = card(palette, 24, 18, palette.primaryContainer).apply { layoutParams = cardParams() }
        intro.addView(appText("开始前必须阅读", 17f, palette.onPrimaryContainer, bold = true))
        intro.addView(appText(
            "本功能会尝试通过小米账号扫码获得一个独立的会话凭证，并用于研究睡眠数据接口。扫码和接口验证本身不会写入 Health Connect；之后真实睡眠同步必须在独立按钮中再次明确确认。",
            12.5f,
            palette.onPrimaryContainer,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        column.addView(intro)

        val risk = card(palette, 24, 18).apply { layoutParams = cardParams() }
        risk.addView(sectionTitle("风险与隐私说明", R.drawable.ic_health, palette))
        risk.addView(spacer(10))
        risk.addView(bullet("Cookie 是敏感登录凭证；passToken 可能长期有效，泄露可能导致账号安全风险。"))
        risk.addView(bullet("本功能属于非官方数据接入探索；接口可能随时变化或失效，不代表小米官方授权。"))
        risk.addView(bullet("当前没有已审批的小米开放平台 OAuth client_id；Custom Tabs 无法把 HttpOnly Cookie 交回本应用，因此采用小米账号扫码授权，不使用 WebView，也不读取其他 App 的登录态。"))
        risk.addView(bullet("本应用不要求输入账号密码或验证码，不注入 JavaScript，不绕过验证码、设备验证或访问控制。"))
        risk.addView(bullet("登录后可分别验证会话授权与睡眠接口；在验证前不会自动拉取或同步健康数据。"))
        risk.addView(bullet("不保证 Cookie 绝对安全；你可以清除本机凭证，但清除本机凭证不会自动撤销小米服务端会话。"))
        val sentence = appText(
            "开发者不会利用你的cookies去盗取账号，开发者本人也没有服务器收集你的cookies🥲",
            13f,
            palette.textPrimary,
            medium = true,
            lineSpacing = 1.3f
        ).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = roundedBg(palette.surfaceContainer, 16)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        risk.addView(sentence)
        risk.addView(appText(
            "会话凭证使用 Android Keystore AES-256-GCM 加密保存在本机；不上传开发者服务器，不经过未知第三方代理。",
            11.5f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        column.addView(risk)

        val network = card(palette, 24, 18, palette.warningContainer).apply {
            layoutParams = cardParams()
        }
        network.addView(appText("网络环境提醒", 15f, palette.onWarningContainer, bold = true))
        network.addView(appText(
            "检测到当前设备可能正在使用 VPN、代理或其他网络转发服务。\n\n" +
                "此类网络环境可能影响小米接口的正常访问，导致授权失败、数据获取异常或同步中断。\n\n" +
                "如遇到上述问题，请自行检查并调整网络环境，建议关闭 VPN 或代理后重试。\n\n" +
                "MiSleep Bridge 不负责提供 VPN、代理或网络环境配置支持。",
            12.5f,
            palette.onWarningContainer,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        column.addView(network)

        val gate = card(palette, 24, 18).apply { layoutParams = cardParams() }
        countdownView = appText("", 13f, palette.textPrimary, medium = true)
        gate.addView(countdownView)
        val check = CheckBox(this).apply {
            text = "我已阅读并理解上述风险，愿意继续"
            setTextColor(palette.textPrimary)
            textSize = 13f
            buttonTintList = ColorStateList.valueOf(palette.primary)
            isEnabled = false
            isChecked = false
        }
        riskCheckbox = check
        check.setOnCheckedChangeListener { _, _ -> updateGate() }
        gate.addView(check, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val continueView = pillButton(
            "我已了解，继续登录",
            R.drawable.ic_health,
            palette.primary,
            palette.onPrimary,
            palette
        ) {
            if (gateAcknowledged) {
                stopTicker()
                gateAcknowledged = true
                showGate = false
                renderManagement()
                startQrFetch()
            }
        }.apply {
            isEnabled = false
            alpha = 0.5f
        }
        continueButton = continueView
        gate.addView(continueView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(12) })
        gate.addView(pillButton(
            "取消",
            null,
            palette.secondaryContainer,
            palette.onSecondaryContainer,
            palette
        ) { finish() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(8) })
        column.addView(gate)
        body.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        updateGate()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun updateGate() {
        val check = riskCheckbox ?: return
        val button = continueButton ?: return
        val text = countdownView ?: return
        val remainingMs = (gateDeadlineElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val done = remainingMs == 0L
        text.text = if (done) "倒计时已结束，请手动勾选风险确认" else "${(remainingMs + 999) / 1000} 秒后可进行风险确认"
        check.isEnabled = done
        if (!done && check.isChecked) check.isChecked = false
        gateAcknowledged = done && check.isChecked
        button.isEnabled = gateAcknowledged
        button.alpha = if (gateAcknowledged) 1f else 0.5f
        if (!done) handler.postDelayed(ticker, 250L)
    }

    private fun stopTicker() {
        handler.removeCallbacks(ticker)
    }

    // ---------------------------------------------------------------------
    // QR login
    // ---------------------------------------------------------------------

    private fun startQrFetch() {
        if (session != null || qrLoading || qrPolling) return
        val gen = ++generation
        qrLoading = true
        qrTicket = null
        qrBitmap = null
        qrStatus = ""
        validationMessage = null
        probeError = null
        probeResult = null
        syncResult = null
        renderManagement()
        Thread {
            try {
                val ticket = client.fetchQr()
                val image = client.downloadQrImage(ticket)
                val bitmap = BitmapFactory.decodeByteArray(image, 0, image.size)
                    ?: throw XiaomiLoginException("二维码图片无法解析")
                runOnUiThread {
                    if (isFinishing || isDestroyed || gen != generation) return@runOnUiThread
                    qrTicket = ticket
                    qrBitmap = bitmap
                    qrLoading = false
                    qrPolling = true
                    renderManagement()
                    startQrPolling(ticket, gen)
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed || gen != generation) return@runOnUiThread
                    qrLoading = false
                    qrPolling = false
                    qrStatus = "获取二维码失败，请检查网络后重试"
                    renderManagement()
                }
            }
        }.start()
    }

    private fun startQrPolling(ticket: XiaomiPassportClient.QrTicket, gen: Int) {
        Thread {
            val result = try {
                client.pollQr(ticket) {
                    gen != generation || isFinishing || isDestroyed
                }
            } catch (t: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || gen != generation) return@runOnUiThread
                qrPolling = false
                if (result == null) {
                    qrStatus = "二维码已过期或已取消，请重新获取"
                    qrTicket = null
                    qrBitmap = null
                    renderManagement()
                } else if (manager.saveLogin(result.first, result.second)) {
                    session = manager.load()
                    validated = null
                    probeResult = null
                    syncResult = null
                    validationMessage = null
                    qrStatus = ""
                    qrTicket = null
                    qrBitmap = null
                    gateAcknowledged = true
                    showGate = false
                    renderManagement()
                    toast("扫码成功，会话已加密保存，请继续验证授权")
                } else {
                    qrStatus = "会话保存失败（Keystore 不可用）"
                    renderManagement()
                }
            }
        }.start()
    }

    private fun cancelQr() {
        generation++
        qrLoading = false
        qrPolling = false
        qrTicket = null
        qrBitmap = null
        qrStatus = "已取消扫码"
        renderManagement()
    }

    private fun renderManagement() {
        if (showGate) return
        body.removeAllViews()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(30))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(column)
        }
        val current = session
        if (current == null) {
            column.addView(loginMethodCard())
            column.addView(qrCard())
        } else {
            column.addView(sessionCard(current))
            column.addView(actionCard(current))
            probeResult?.let { column.addView(probeResultCard(it)) }
            syncResult?.let { column.addView(syncResultCard(it)) }
            probeError?.let { column.addView(errorCard(it)) }
            validationMessage?.let { column.addView(infoCard(it)) }
            column.addView(bottomNotes())
        }
        body.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun loginMethodCard(): LinearLayout {
        val box = card(palette, 24, 18).apply { layoutParams = cardParams() }
        box.addView(sectionTitle("独立登录方式", R.drawable.ic_health, palette))
        box.addView(spacer(8))
        box.addView(appText(
            "为什么不是自定义浏览器：小米开放平台 OAuth 需要已审批的 client_id 和服务端 client_secret；Custom Tabs 中的 HttpOnly Cookie 不能返回本应用。本页改用小米账号二维码授权；不使用 WebView，不读取小米运动健康 App 的登录态。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ))
        box.addView(appText(
            "扫码成功后只保存会话；必须再分别验证授权和睡眠接口，不自动同步。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(7) }
        })
        return box
    }

    private fun qrCard(): LinearLayout {
        val box = card(palette, 24, 18).apply { layoutParams = cardParams() }
        box.addView(sectionTitle("小米账号扫码授权", R.drawable.ic_sync, palette))
        box.addView(spacer(8))
        box.addView(appText(
            "请用小米运动健康 App 或小米账号 App 扫描二维码，并在手机上确认登录。本应用不会看到账号密码或验证码。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ))
        if (qrLoading) {
            box.addView(appText("正在获取登录二维码…", 13f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(14)
                }
            })
        } else if (qrBitmap != null) {
            val image = ImageView(this).apply {
                setImageBitmap(qrBitmap)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "小米账号登录二维码"
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = roundedBg(palette.surfaceContainerHigh, 18)
            }
            box.addView(image, LinearLayout.LayoutParams(dp(230), dp(230)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            })
            box.addView(appText(
                if (qrPolling) "等待扫码并确认…" else "二维码已生成",
                12f,
                palette.textPrimary,
                medium = true
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(8)
                }
            })
        }
        qrTicket?.let {
            box.addView(appText(
                "二维码约 ${it.timeoutSec} 秒内有效；过期后需要重新获取。",
                11f,
                palette.textSecondary
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            })
        }
        if (qrStatus.isNotBlank()) {
            box.addView(appText(qrStatus, 12f, palette.error).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        if (qrPolling) {
            actions.addView(pillButton(
                "取消扫码",
                null,
                palette.secondaryContainer,
                palette.onSecondaryContainer,
                palette
            ) { cancelQr() }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            ))
        } else if (!qrLoading) {
            actions.addView(pillButton(
                "重新获取二维码",
                R.drawable.ic_sync,
                palette.primary,
                palette.onPrimary,
                palette
            ) { startQrFetch() }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            ))
        }
        actions.addView(pillButton(
            "返回阅读风险说明",
            null,
            palette.chipNeutral,
            palette.onChipNeutral,
            palette
        ) { showRiskGate() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(46)
        ).apply { topMargin = dp(8) })
        box.addView(actions)
        return box
    }

    private fun sessionCard(current: XiaomiCookieSession): LinearLayout {
        val box = card(palette, 24, 18).apply { layoutParams = cardParams() }
        box.addView(sectionTitle("当前会话", R.drawable.ic_check, palette))
        box.addView(spacer(8))
        box.addView(row("登录方式", "小米账号扫码授权（独立会话）"))
        box.addView(divider(palette))
        box.addView(row("小米账号", maskAccount(current.userId)))
        box.addView(divider(palette))
        val status = when {
            current.expired -> "可能已过期，需要重新验证或扫码登录"
            manager.isUnvalidated(current) -> "已登录，授权待验证"
            manager.isExpired(current) -> "本地有效期已过，需要重新验证"
            else -> "授权已验证"
        }
        box.addView(row("会话状态", status))
        box.addView(divider(palette))
        box.addView(row("本地凭证", "Android Keystore 加密保存，不在界面显示"))
        if (current.lastValidatedEpochSec != null && current.expiresAtEpochSec != null) {
            box.addView(divider(palette))
            box.addView(row(
                "上次验证 / 本地有效期",
                "${formatEpoch(current.lastValidatedEpochSec)} / ${formatEpoch(current.expiresAtEpochSec)}"
            ))
        }
        return box
    }

    private fun actionCard(current: XiaomiCookieSession): LinearLayout {
        val box = card(palette, 24, 18).apply { layoutParams = cardParams() }
        box.addView(appText("分步验证", 16f, palette.textPrimary, medium = true))
        box.addView(appText(
            "1 登录成功不代表能访问睡眠数据；先验证会话授权，再验证只读接口；真实写入还需第 3 次确认。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        val validate = pillButton(
            if (validated == null) "验证授权（serviceLogin）" else "重新验证授权",
            R.drawable.ic_check,
            palette.primary,
            palette.onPrimary,
            palette
        ) { validateSession() }.apply {
            isEnabled = !busy
            alpha = if (busy) 0.5f else 1f
        }
        box.addView(validate, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(12) })

        val probe = pillButton(
            if (validated == null) "验证睡眠接口（先验证授权）" else "验证睡眠接口（只读）",
            R.drawable.ic_health,
            if (validated == null) palette.chipNeutral else palette.secondaryContainer,
            if (validated == null) palette.onChipNeutral else palette.onSecondaryContainer,
            palette
        ) { confirmSleepProbe() }.apply {
            isEnabled = validated != null && !busy
            alpha = if (validated == null || busy) 0.55f else 1f
        }
        box.addView(probe, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(8) })

        val canSync = validated != null && probeResult != null && !busy
        val sync = pillButton(
            "同步真实睡眠到 Health Connect",
            R.drawable.ic_sync,
            if (canSync) palette.successContainer else palette.chipNeutral,
            if (canSync) palette.onSuccessContainer else palette.onChipNeutral,
            palette
        ) { confirmRealSleepSync() }.apply {
            isEnabled = canSync
            alpha = if (canSync) 1f else 0.55f
        }
        box.addView(sync, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(8) })

        box.addView(pillButton(
            "退出登录并清除本机凭证",
            null,
            palette.secondaryContainer,
            palette.onSecondaryContainer,
            palette
        ) { confirmClear() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(8) })
        return box
    }

    private fun probeResultCard(result: XiaomiSleepProbeResult): LinearLayout {
        val box = card(palette, 24, 18, palette.successContainer).apply { layoutParams = cardParams() }
        box.addView(appText("睡眠接口只读验证", 16f, palette.onSuccessContainer, bold = true))
        box.addView(appText(
            "接口可访问；近 72 小时 key=${result.key} 返回 ${result.recordCount} 条，has_more=${result.hasMore}。",
            12.5f,
            palette.onSuccessContainer,
            medium = true,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        if (result.fields.isNotEmpty()) {
            box.addView(appText(
                "返回字段：${result.fields.joinToString("、")}",
                12f,
                palette.onSuccessContainer,
                lineSpacing = 1.3f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        if (result.firstTimeSec != null && result.lastTimeSec != null) {
            box.addView(appText(
                "时间覆盖：${formatEpoch(result.firstTimeSec)} → ${formatEpoch(result.lastTimeSec)}",
                12f,
                palette.onSuccessContainer
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            })
        }
        box.addView(appText(
            "这只是接口可行性验证；原始健康值没有写入 Health Connect。真实同步需要再点击上方按钮并确认，不会自动运行。",
            11.5f,
            palette.onSuccessContainer,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        return box
    }

    private fun syncResultCard(result: XiaomiSleepSyncRunner.Result): LinearLayout {
        val bg = if (result.success) palette.successContainer else palette.errorContainer
        val fg = if (result.success) palette.onSuccessContainer else palette.onErrorContainer
        val box = card(palette, 24, 18, bg).apply { layoutParams = cardParams() }
        box.addView(appText("真实睡眠同步结果", 16f, fg, bold = true))
        box.addView(appText(result.message, 12.5f, fg, medium = true, lineSpacing = 1.3f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        box.addView(appText(
            "拉取 ${result.fetched} · 写入 ${result.written} · 更新 ${result.updated} · " +
                "跳过重复 ${result.skippedDuplicates} · 跳过外部重叠 ${result.skippedForeign}",
            11.5f,
            fg,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        if (result.errors.isNotEmpty()) {
            box.addView(appText(
                result.errors.joinToString("\n") { "• $it" },
                11f,
                fg,
                lineSpacing = 1.25f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        box.addView(appText(
            "只写入 sleep；没有删除或覆盖其他应用的睡眠记录。",
            11f,
            fg,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        return box
    }

    private fun errorCard(message: String): LinearLayout =
        card(palette, 22, 16, palette.errorContainer).apply {
            layoutParams = cardParams()
            addView(appText(message, 12.5f, palette.onErrorContainer, lineSpacing = 1.3f))
        }

    private fun infoCard(message: String): LinearLayout =
        card(palette, 22, 16, palette.primaryContainer).apply {
            layoutParams = cardParams()
            addView(appText(message, 12f, palette.onPrimaryContainer, lineSpacing = 1.3f))
        }

    private fun bottomNotes(): LinearLayout =
        card(palette, 22, 16, palette.surfaceContainer).apply {
            layoutParams = cardParams()
            addView(appText(
                "会话凭证仅保存在本机应用私有目录，使用 Android Keystore 保护的加密存储。只访问 account.xiaomi.com、sts-hlth.io.mi.com、hlth.io.mi.com；拒绝向其他域名发送凭证。",
                11.5f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ))
            addView(appText(
                "清除本机凭证不会自动撤销小米服务端会话；如需服务端撤销，请在小米账号安全设置中操作。",
                11.5f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(7) }
            })
        }

    private fun validateSession() {
        val current = session ?: return
        if (busy) return
        busy = true
        validationMessage = "正在验证 miothealth 会话授权…"
        probeError = null
        probeResult = null
        syncResult = null
        renderManagement()
        Thread {
            var message: String
            var newSession: XiaomiCookieSession? = session
            var account: XiaomiPassportClient.AccountSession? = null
            try {
                val validatedSession = client.validateSession(current)
                if (!manager.updateAfterValidation(
                        current,
                        validatedSession.userId,
                        validatedSession.passToken,
                        validatedSession.cookieHeader
                    )
                ) {
                    throw XiaomiLoginException("加密存储不可用")
                }
                account = validatedSession
                newSession = manager.load()
                message = "授权验证成功。已获得 miothealth 会话，下一步可以单独验证睡眠接口。"
            } catch (t: XiaomiAuthExpiredException) {
                manager.markExpired(current)
                newSession = manager.load()
                message = "会话已过期或无效，请重新扫码登录。"
            } catch (t: Throwable) {
                message = if (t is XiaomiLoginException) t.message ?: "授权验证失败" else "授权验证失败（${t.javaClass.simpleName}）"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                session = newSession
                validated = account
                validationMessage = message
                probeResult = null
                syncResult = null
                renderManagement()
            }
        }.start()
    }

    private fun confirmSleepProbe() {
        val current = validated
        if (current == null) {
            toast("请先验证授权")
            return
        }
        if (busy) return
        AlertDialog.Builder(this)
            .setTitle("验证睡眠接口？")
            .setMessage(
                "将向 hlth.io.mi.com 请求最近 72 小时的 sleep 数据，只显示记录数量、字段名和时间范围。\n\n" +
                    "不会写入 Health Connect，不会保存睡眠原始值，不会启动自动同步，也不会向其他服务器上传。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("只读验证") { _, _ -> runSleepProbe(current) }
            .show()
    }

    private fun confirmRealSleepSync() {
        if (validated == null) {
            toast("请先验证授权")
            return
        }
        if (probeResult == null) {
            toast("请先完成只读睡眠接口验证")
            return
        }
        if (busy) return
        AlertDialog.Builder(this)
            .setTitle("同步真实睡眠到 Health Connect？")
            .setMessage(
                "将使用已验证的独立小米会话，请求最近 30 天的真实 sleep 数据，并通过现有 Health Connect 睡眠写入器写入。\n\n" +
                    "只处理 sleep；不会删除或覆盖其他应用的睡眠记录。若检测到其他应用已写入重叠睡眠，该条会跳过。\n\n" +
                    "这是真实健康数据写入，可能产生新的 Health Connect 睡眠记录。确认继续？"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("确认同步") { _, _ -> runRealSleepSync() }
            .show()
    }

    private fun runRealSleepSync() {
        if (busy) return
        busy = true
        syncResult = null
        probeError = null
        validationMessage = "正在读取并同步真实睡眠到 Health Connect…"
        renderManagement()
        Thread {
            val result = try {
                XiaomiSleepSyncRunner(applicationContext).run()
            } catch (t: Throwable) {
                XiaomiSleepSyncRunner.Result(
                    success = false,
                    message = "同步失败（${t.javaClass.simpleName}）",
                    fetched = 0,
                    written = 0,
                    updated = 0,
                    skippedDuplicates = 0,
                    skippedForeign = 0,
                    validationFailed = 0,
                    writeFailed = 0,
                    parseErrors = 0,
                    errors = listOf("同步失败（${t.javaClass.simpleName}）"),
                    durationMs = 0L,
                    reportPath = null
                )
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                syncResult = result
                session = manager.load()
                validated = null
                probeResult = null
                validationMessage = null
                probeError = null
                renderManagement()
            }
        }.start()
    }

    private fun runSleepProbe(current: XiaomiPassportClient.AccountSession) {
        if (busy) return
        busy = true
        probeError = null
        probeResult = null
        validationMessage = "正在只读验证 sleep 接口…"
        syncResult = null
        renderManagement()
        Thread {
            try {
                val result = client.probeSleep(current)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    busy = false
                    probeResult = result
                    probeError = null
                    validationMessage = null
                    renderManagement()
                }
            } catch (t: XiaomiAuthExpiredException) {
                val oldSession = session
                if (oldSession != null) manager.markExpired(oldSession)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    busy = false
                    session = manager.load()
                    validated = null
                    probeResult = null
                    syncResult = null
                    probeError = null
                    validationMessage = "接口返回会话失效；请重新验证授权或重新扫码。"
                    renderManagement()
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    busy = false
                    probeError = if (t is XiaomiLoginException) {
                        t.message ?: "睡眠接口验证失败"
                    } else {
                        "睡眠接口验证失败（${t.javaClass.simpleName}）"
                    }
                    validationMessage = null
                    renderManagement()
                }
            }
        }.start()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("清除本机登录凭证？")
            .setMessage(
                "将从 Android Keystore 移除该会话密钥并删除本机加密会话。不会删除小米账号、ZIP 导入数据或 Health Connect 记录；如需服务端撤销，请在小米账号安全设置中操作。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("清除") { _, _ ->
                generation++
                qrLoading = false
                qrPolling = false
                qrTicket = null
                qrBitmap = null
                qrStatus = ""
                manager.clear()
                session = null
                validated = null
                probeResult = null
                syncResult = null
                probeError = null
                validationMessage = null
                gateAcknowledged = false
                showGate = true
                showRiskGate()
                toast("本机凭证已清除")
            }
            .show()
    }

    private fun bullet(text: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5), 0, dp(5))
            addView(appText("•", 12.5f, palette.primary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(16), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(appText(text, 12.5f, palette.textPrimary, lineSpacing = 1.3f).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }

    private fun row(label: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            addView(appText(label, 13f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(appText(value, 12f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f)
                gravity = Gravity.END
            })
        }

    private fun cardParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }

    private fun maskAccount(userId: String): String =
        if (userId.length <= 4) "已登录" else "尾号 ${userId.takeLast(4)}"

    private fun formatEpoch(epochSec: Long): String =
        Instant.ofEpochSecond(epochSec)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_GATE_DEADLINE, gateDeadlineElapsedMs)
    }

    override fun onDestroy() {
        generation++
        stopTicker()
        super.onDestroy()
    }

    companion object {
        private const val GATE_MS = 5000L
        private const val KEY_GATE_DEADLINE = "xiaomi_login_gate_deadline_elapsed"
    }
}
