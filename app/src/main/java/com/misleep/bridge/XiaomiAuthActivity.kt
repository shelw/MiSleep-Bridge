package com.misleep.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.misleep.bridge.auth.XiaomiAuthManager
import com.misleep.bridge.auth.XiaomiAuthResult
import com.misleep.bridge.auth.XiaomiAuthState
import com.misleep.bridge.auth.userMessage
import com.misleep.bridge.ui.Palette
import com.misleep.bridge.ui.Motion
import com.misleep.bridge.ui.UiTokens
import com.misleep.bridge.ui.appText
import com.misleep.bridge.ui.card
import com.misleep.bridge.ui.dp
import com.misleep.bridge.ui.iconButton
import com.misleep.bridge.ui.pillButton
import com.misleep.bridge.ui.roundedBg
import com.misleep.bridge.ui.sectionTitle
import com.misleep.bridge.ui.spacer
import com.misleep.bridge.ui.withAlpha

/**
 * Reading-gated Xiaomi authorization explanation screen.
 *
 * The screen deliberately has no account/password fields. It explains the
 * official OAuth/HealthKit prerequisites, shows whether an approved client is
 * configured, and blocks confirmation with a real-time 5 second reading gate
 * plus an explicit, unchecked risk acknowledgement.
 */
class XiaomiAuthActivity : Activity() {

    companion object {
        private const val KEY_DEADLINE = "xiaomi_auth_read_deadline_elapsed"
        private const val READ_TIME_MS = 5000L
        private const val OFFICIAL_DOCS = "https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1708"
    }

    private lateinit var palette: Palette
    private lateinit var manager: XiaomiAuthManager
    private lateinit var countdownView: TextView
    private lateinit var riskCheckbox: CheckBox
    private lateinit var continueButton: LinearLayout
    private val handler = Handler(Looper.getMainLooper())

    private var deadlineElapsedMs: Long = 0L
    private var countdownDone = false
    private var submitting = false

    private val ticker = object : Runnable {
        override fun run() {
            updateCountdown()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Palette(this)
        manager = XiaomiAuthManager(applicationContext)
        deadlineElapsedMs = savedInstanceState?.getLong(KEY_DEADLINE, 0L)
            ?.takeIf { it > 0L }
            ?: (SystemClock.elapsedRealtime() + READ_TIME_MS)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(32))
            setBackgroundColor(palette.background)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val back = iconButton(
            R.drawable.ic_chevron_right,
            40,
            palette.textPrimary,
            palette,
            "取消授权"
        ) { cancelAndFinish() }
        back.rotation = 180f
        header.addView(back)
        val headerText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            }
        }
        headerText.addView(appText("小米账号授权", UiTokens.Type.screenTitle, palette.textPrimary, bold = true))
        headerText.addView(appText("安全授权说明与风险知情确认", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        header.addView(headerText)
        root.addView(header)

        root.addView(disclosureCard())
        root.addView(availabilityCard())
        root.addView(confirmationCard())

        val cancelButton = pillButton(
            "取消授权",
            null,
            palette.secondaryContainer,
            palette.onSecondaryContainer,
            palette
        ) { cancelAndFinish() }
        root.addView(cancelButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(52)
        ).apply { topMargin = dp(4) })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            fitsSystemWindows = true
            addView(root)
        }
        setContentView(scroll)
        Motion.fadeIn(scroll, this, 200L, 0f)

        // Start locked. Never default-check the risk acknowledgement.
        riskCheckbox.isEnabled = false
        riskCheckbox.isChecked = false
        continueButton.isEnabled = false
        continueButton.alpha = 0.5f
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(ticker)
        updateCountdown()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_DEADLINE, deadlineElapsedMs)
    }

    private fun disclosureCard(): LinearLayout {
        val card = card(palette, 26, 18)
        card.addView(sectionTitle("授权前请先阅读", R.drawable.ic_health, palette))
        card.addView(spacer(10))
        card.addView(appText(
            "1. 授权目的\n" +
                "本页面用于为 MiSleep Bridge 尝试获取你本人的小米运动健康数据做准备。只有在你主动授权且后续有可用官方接口时，才可能读取你授权范围内的数据。\n\n" +
                "2. 可能涉及的信息\n" +
                "可能涉及小米账号身份标识，以及你选择授权的健康数据，例如步数、心率、睡眠、血氧、体重等。当前页面不会要求或收集账号密码、短信验证码、Cookie 或其他登录凭据。\n\n" +
                "3. 数据用途与存储\n" +
                "健康数据只用于在本机整理并写入 Android Health Connect；如需上传到其他服务器，必须另行明确告知并取得你的单独同意。当前版本尚未接入真实的小米账号授权接口，因此不会访问任何小米账号或健康数据。\n\n" +
                "4. 潜在风险\n" +
                "授权后，第三方应用可能在授权范围内读取敏感健康数据；任何授权都存在令牌泄露或被滥用风险。你应只在确认应用来源可信时授权，并可随时在小米账号或小米运动健康中撤销授权。\n\n" +
                "5. 非官方声明\n" +
                "MiSleep Bridge 是独立第三方项目，不是小米官方应用，也未获得小米认证、背书或合作授权。本应用不会伪造官方 API，不会模拟小米登录页面。",
            13f,
            palette.textPrimary,
            lineSpacing = 1.35f
        ))
        return card
    }

    private fun availabilityCard(): LinearLayout {
        val availability = manager.availability()
        val session = manager.currentSession()
        val card = card(palette, 26, 18, palette.surfaceContainer)
        card.addView(sectionTitle("当前授权方式与可用性", R.drawable.ic_layers, palette))
        card.addView(spacer(10))
        card.addView(appText(
            "当前会话状态：${session.state.label}\n" +
                "授权接口：${availability.summary}\n\n" +
                "官方依据：小米账号 OAuth 2.0 授权码模式要求已审批应用的 client_id、redirect_uri；授权码换取 access_token 还需要 client_secret，只能保存在服务端。小米运动健康数据平台还要求应用已开通小米运动健康服务并通过权限审批。\n\n" +
                availability.detail + "\n" +
                "MiHealthKit SDK：未集成（当前公开资料未发现个人开发者可用渠道）。\n\n" +
                "当前可发起授权：${if (availability.available) "配置已填写，但仍需完成官方 OAuth 接入" else "否"}。应用不会伪造官方接口，也不会要求你把账号密码交给第三方服务器。\n\n" +
                "已可用的替代方式：在“设置 → 数据导入”中，对本机的小米官方加密导出 ZIP 进行本地解包和解析；该方式不需要小米账号授权。",
            13f,
            palette.textPrimary,
            lineSpacing = 1.35f
        ))
        val docsButton = pillButton(
            "查看小米官方 OAuth 文档",
            R.drawable.ic_health,
            palette.primaryContainer,
            palette.onPrimaryContainer,
            palette
        ) { openOfficialDocs() }
        card.addView(docsButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(14) })
        return card
    }

    private fun confirmationCard(): LinearLayout {
        val card = card(palette, 26, 18)
        card.addView(sectionTitle("强制阅读与风险确认", R.drawable.ic_check, palette))
        card.addView(spacer(10))
        countdownView = appText("", 13f, palette.textPrimary, medium = true, lineSpacing = 1.3f)
        card.addView(countdownView)
        riskCheckbox = CheckBox(this).apply {
            text = "我已知悉并理解：授权可能涉及小米账号身份信息和健康数据；数据仅用于本机 Health Connect 用途；MiSleep Bridge 不是小米官方应用。"
            textSize = 13f
            setTextColor(palette.textPrimary)
            buttonTintList = ColorStateList.valueOf(palette.primary)
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(8), 0, dp(8))
            isEnabled = false
            isChecked = false
            setOnCheckedChangeListener { _, _ -> updateContinueButton() }
        }
        card.addView(riskCheckbox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        card.addView(appText(
            "确认前请确保倒计时已经结束，并由你本人手动勾选。页面不会自动勾选、不会自动跳转，也不会在后台替你确认。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        continueButton = pillButton(
            "确认风险并继续授权",
            R.drawable.ic_health,
            palette.primary,
            palette.onPrimary,
            palette
        ) { onContinue() }
        card.addView(continueButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(54)
        ).apply { topMargin = dp(14) })
        return card
    }

    private fun updateCountdown() {
        val remaining = deadlineElapsedMs - SystemClock.elapsedRealtime()
        if (remaining > 0L) {
            countdownDone = false
            val seconds = ((remaining + 999L) / 1000L).coerceAtLeast(1L)
            countdownView.text = "请先完整阅读以上说明：${seconds} 秒后可进行风险确认。"
            riskCheckbox.isEnabled = false
            riskCheckbox.isChecked = false
            updateContinueButton()
            handler.postDelayed(ticker, 200L)
        } else {
            if (!countdownDone) {
                countdownDone = true
                countdownView.text = "倒计时已结束。请由你本人手动勾选下方“风险知情确认”，确认按钮才会可点击。"
                riskCheckbox.isEnabled = true
                updateContinueButton()
            }
        }
    }

    private fun updateContinueButton() {
        val enabled = countdownDone && riskCheckbox.isChecked && !submitting
        continueButton.isEnabled = enabled
        continueButton.alpha = if (enabled) 1f else 0.5f
    }

    private fun onContinue() {
        if (!countdownDone || !riskCheckbox.isChecked || submitting) return
        submitting = true
        updateContinueButton()
        val result = manager.requestAuthorization()
        submitting = false
        updateContinueButton()
        when (result) {
            is XiaomiAuthResult.Failed -> showUnavailableDialog(result.error.userMessage())
            is XiaomiAuthResult.Authorized -> {
                AlertDialog.Builder(this)
                    .setTitle("授权结果")
                    .setMessage("授权会话已建立。当前构建未实现健康数据读取，请等待后续版本。")
                    .setPositiveButton("知道了", null)
                    .show()
            }
            XiaomiAuthResult.Cancelled -> {
                showShortMessage("已取消授权，未访问小米账号。")
            }
        }
    }

    private fun showUnavailableDialog(message: String) {
        AlertDialog.Builder(this)
            .setTitle("当前无法发起小米账号授权")
            .setMessage(
                "$message\n\n" +
                    "原因：没有可用的已审批小米开放平台 OAuth 客户端；MiHealthKit 也需要企业/组织开发者开通服务并通过审核。本应用不会伪造官方 API、模拟登录页面或收集账号密码、验证码。\n\n" +
                    "你仍可在“设置 → 数据导入”中使用官方加密导出 ZIP 进行本地解包和解析。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun showShortMessage(text: String) {
        AlertDialog.Builder(this)
            .setMessage(text)
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun openOfficialDocs() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OFFICIAL_DOCS)))
        } catch (_: Throwable) {
            showShortMessage("无法打开浏览器。官方文档地址：$OFFICIAL_DOCS")
        }
    }

    private fun cancelAndFinish() {
        if (!submitting) {
            manager.cancelAuthorization()
        }
        finish()
    }

    override fun onBackPressed() {
        cancelAndFinish()
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }
}
