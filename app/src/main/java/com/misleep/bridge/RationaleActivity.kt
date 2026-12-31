package com.misleep.bridge

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.misleep.bridge.ui.Palette
import com.misleep.bridge.ui.Motion
import com.misleep.bridge.ui.appText
import com.misleep.bridge.ui.dp
import com.misleep.bridge.ui.iconView
import com.misleep.bridge.ui.pillButton
import com.misleep.bridge.ui.roundedBg

class RationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(28))
            setBackgroundColor(palette.background)
        }

        val logo = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
            background = roundedBg(palette.primaryContainer, 18)
        }
        logo.addView(
            iconView(R.drawable.ic_moon, 32, palette.primary),
            FrameLayout.LayoutParams(dp(32), dp(32)).apply {
                gravity = android.view.Gravity.CENTER
            }
        )
        root.addView(logo)
        root.addView(appText("MiSleep Bridge", 24f, palette.textPrimary, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18) }
        })
        root.addView(appText("隐私与权限说明", 14f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = roundedBg(palette.surface, 24, palette.outlineVariant)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(22) }
        }
        card.addView(appText(
            "本应用是一个由个人发起的开源项目：把用户本人有权访问的小米运动健康数据整理到本机主库，并按需写入 Android Health Connect。\n\n" +
                "1. 通过 Health Connect 官方 API 读写健康记录，仅在你主动授予对应权限后操作；写入需手动确认。\n" +
                "2. 所有测试数据都会明确标记 TEST，并在验证完成后自动清理，不会被当作真实健康记录。\n" +
                "3. 真实数据来源包括：你主动导入的小米账号加密导出 ZIP，以及你登录本人小米账号后从官方接口获取的云端数据（睡眠、心率、运动等）。\n" +
                "4. 不读取其他应用的私有数据库，不绕过登录、验证码或系统权限，不向第三方服务器上传健康数据。\n" +
                "5. 在用户主动授权前，应用不会读取或写入 Health Connect 健康记录。\n" +
                "6. 本应用不是小米官方应用，与小米公司无关联。",
            14f,
            palette.textPrimary,
            lineSpacing = 1.45f
        ))
        root.addView(card)

        val back = pillButton(
            "返回",
            null,
            palette.primary,
            palette.onPrimary,
            palette,
            onClick = { finish() }
        )
        root.addView(back, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(52)
        ).apply { topMargin = dp(24) })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.background)
            addView(root)
        }
        setContentView(scroll)
        Motion.fadeIn(scroll, this, 200L, 0f)
    }
}
