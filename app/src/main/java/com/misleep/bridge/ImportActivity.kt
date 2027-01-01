package com.misleep.bridge

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.misleep.bridge.importer.XiaomiImportSummary
import com.misleep.bridge.importer.XiaomiImportSummaryStore
import com.misleep.bridge.importer.XiaomiFitnessCsvParser
import com.misleep.bridge.importer.XiaomiSleepSession
import com.misleep.bridge.importer.XiaomiExportImporter
import com.misleep.bridge.importer.XiaomiExportSportImporter
import com.misleep.bridge.data.SyncHistoryStore
import com.misleep.bridge.ui.Palette
import com.misleep.bridge.ui.Motion
import com.misleep.bridge.ui.UiTokens
import com.misleep.bridge.ui.appText
import com.misleep.bridge.ui.card
import com.misleep.bridge.ui.dp
import com.misleep.bridge.ui.iconButton
import com.misleep.bridge.ui.iconView
import com.misleep.bridge.ui.pillButton
import com.misleep.bridge.ui.roundedBg
import com.misleep.bridge.ui.withAlpha
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * Local-only importer for the encrypted Mi Fitness account copy.
 *
 * The password is held only while the user taps unpack and is never written
 * to preferences or logs. Files and the parsed summary stay in app-private
 * storage; nothing is uploaded.
 */
class ImportActivity : Activity() {

    companion object {
        private const val REQUEST_PICK_ZIP = 9201
    }

    private lateinit var palette: Palette
    private lateinit var selectedFileView: TextView
    private lateinit var passwordInput: EditText
    private lateinit var pickButton: LinearLayout
    private lateinit var unpackButton: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var resultsContainer: LinearLayout
    private var selectedUri: Uri? = null
    private var selectedName: String = ""
    private var importing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Palette(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(32))
            setBackgroundColor(palette.background)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }
        val back = iconButton(
            R.drawable.ic_chevron_right,
            40,
            palette.textPrimary,
            palette,
            "返回"
        ) { finish() }
        back.rotation = 180f
        header.addView(back)
        val headerText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            }
        }
        headerText.addView(appText("导入小米导出", UiTokens.Type.screenTitle, palette.textPrimary, bold = true))
        headerText.addView(appText("本地解包并显示全部文件与健康数据", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        header.addView(headerText)
        root.addView(header)

        val pickCard = card(palette, 26, 18)
        pickCard.addView(appText("1. 选择小米加密导出 ZIP", 16f, palette.textPrimary, medium = true))
        pickCard.addView(appText(
            "从小米账号隐私中心下载的 MiFitness ZIP；本应用只在本机读取所选文件。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        selectedFileView = appText("尚未选择文件", 13f, palette.textSecondary, lineSpacing = 1.3f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        pickCard.addView(selectedFileView)
        pickButton = pillButton(
            "选择加密的 Mi Fitness ZIP",
            R.drawable.ic_layers,
            palette.primaryContainer,
            palette.onPrimaryContainer,
            palette
        ) { pickZip() }
        pickCard.addView(pickButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(52)
        ).apply { topMargin = dp(14) })
        root.addView(pickCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        val passwordCard = card(palette, 26, 18)
        passwordCard.addView(appText("2. 输入小米提供的导出密码", 16f, palette.textPrimary, medium = true))
        passwordCard.addView(appText(
            "密码只用于本次解包，不保存、不记录、不上传。",
            12f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        passwordInput = EditText(this).apply {
            hint = "导出 ZIP 密码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            textSize = 15f
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBg(palette.surfaceContainer, 18, palette.outlineVariant)
        }
        passwordCard.addView(passwordInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })
        unpackButton = pillButton(
            "解包并显示全部数据",
            R.drawable.ic_check,
            palette.primary,
            palette.onPrimary,
            palette
        ) { unpack() }
        passwordCard.addView(unpackButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(54)
        ).apply { topMargin = dp(14) })
        passwordCard.addView(appText(
            "小米导出 ZIP 的加密方式由 ZIP 决定；解包后的文件保留在应用私有目录，不会发送到任何服务器。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        root.addView(passwordCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        statusView = appText(
            "选择一个 Mi Fitness 导出 ZIP，输入密码后在本机解包。",
            13f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            setPadding(dp(4), 0, dp(4), dp(12))
        }
        root.addView(statusView)

        resultsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(resultsContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            fitsSystemWindows = true
            addView(root)
        }
        setContentView(scroll)
        Motion.fadeIn(scroll, this, 200L, 0f)

        XiaomiImportSummaryStore.load(applicationContext)?.let { saved ->
            SyncHistoryStore(applicationContext).recordImport(saved)
            statusView.text = "显示上次解包结果（${saved.sourceName}）"
            renderSummary(saved)
            // 补齐历史版本只统计行数、未写入本地主库的运动记录。
            val savedDir = java.io.File(saved.exportDirectory)
            if (savedDir.exists()) {
                Thread {
                    runCatching {
                        XiaomiExportSportImporter.importFromDirectory(applicationContext, savedDir)
                    }
                }.start()
            }
            if (saved.summaryVersion < XiaomiFitnessCsvParser.CURRENT_SUMMARY_VERSION &&
                savedDir.exists()
            ) {
                reparseExisting(saved, automatic = true)
            }
        }
    }

    private fun pickZip() {
        if (importing) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/octet-stream"
                )
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_PICK_ZIP)
    }

    @Deprecated("Activity result API is used for the system file picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK_ZIP || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        selectedUri = uri
        selectedName = queryDisplayName(uri)
        selectedFileView.text = "已选择：$selectedName"
        selectedFileView.setTextColor(palette.primary)
        statusView.text = "文件已选择。请输入小米提供的 ZIP 密码，然后点击“解包并显示全部数据”。"
    }

    private fun unpack() {
        if (importing) return
        val uri = selectedUri
        if (uri == null) {
            statusView.text = "请先选择一个 Mi Fitness 导出 ZIP。"
            statusView.setTextColor(palette.error)
            return
        }
        val password = passwordInput.text?.toString().orEmpty()
        if (password.isEmpty()) {
            statusView.text = "请输入导出 ZIP 密码。"
            statusView.setTextColor(palette.error)
            return
        }
        importing = true
        passwordInput.clearFocus()
        passwordInput.isEnabled = false
        pickButton.isEnabled = false
        unpackButton.isEnabled = false
        pickButton.alpha = 0.6f
        unpackButton.alpha = 0.6f
        statusView.setTextColor(palette.textSecondary)
        statusView.text = "正在解包并解析全部文件…（主表可能较大，请稍候）"
        resultsContainer.removeAllViews()
        Thread {
            try {
                val summary = XiaomiExportImporter(applicationContext).importArchive(uri, password, selectedName)
                SyncHistoryStore(applicationContext).recordImport(summary)
                val sportResult = XiaomiExportSportImporter.importFromDirectory(
                    applicationContext,
                    java.io.File(summary.exportDirectory)
                )
                runOnUiThread {
                    finishImporting()
                    statusView.setTextColor(palette.primary)
                    statusView.text = "解包并解析完成：${summary.files.size} 个文件 · ${summary.totalFitnessRows} 行主表 · ${summary.keyStats.size} 个 Key · ${summary.sleepSessions.size} 条睡眠记录\n${sportResult.message}"
                    renderSummary(summary)
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    finishImporting()
                    statusView.setTextColor(palette.error)
                    statusView.text = "解包失败：${t.message ?: "请检查密码和文件"}"
                }
            }
        }.start()
    }

    private fun finishImporting() {
        importing = false
        passwordInput.setText("")
        passwordInput.isEnabled = true
        pickButton.isEnabled = true
        unpackButton.isEnabled = true
        pickButton.alpha = 1f
        unpackButton.alpha = 1f
    }

    private fun renderSummary(summary: XiaomiImportSummary) {
        resultsContainer.removeAllViews()

        val overview = card(palette, 24, 16)
        overview.addView(appText("数据总结", 18f, palette.textPrimary, bold = true))
        val sleep = summary.sleepSummary
        overview.addView(appText(
            "文件：${summary.files.size} 个\n" +
                "主表：${summary.mainFitnessFile ?: "未找到"}\n" +
                "主表行数：${summary.totalFitnessRows}\n" +
                "Key 类型：${summary.keyStats.size}\n" +
                "睡眠会话：${summary.sleepSessions.size}\n" +
                "运动记录行数：${summary.sportRows ?: "未找到 sport_record.csv"}\n" +
                "数据时间范围：${summary.dataStartSec?.let { formatEpoch(it) } ?: "未知"} → ${summary.dataEndSec?.let { formatEpoch(it) } ?: "未知"}\n" +
                (sleep?.let {
                    "睡眠总览：${it.sessionCount} 次 · 有详细分期 ${it.detailedSessions} 次 · 未分期 ${it.unclassifiedSessions} 次 · 无 items ${it.sessionsWithoutItems} 次\n" +
                        "睡眠累计：深睡 ${formatDurationMinutes(it.deepMinutes)} · 浅睡 ${formatDurationMinutes(it.lightMinutes)} · REM ${formatDurationMinutes(it.remMinutes)} · 清醒 ${formatDurationMinutes(it.awakeMinutes)}\n" +
                        "平均睡眠时长：${formatDurationMinutes(it.averageDurationMinutes)}\n"
                } ?: "") +
                "解析耗时：${summary.parseDurationMs} ms\n" +
                "导入时间：${summary.importedAt}",
            13f,
            palette.textPrimary,
            lineSpacing = 1.35f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        overview.addView(appText(
            "完整文件已解包在应用私有目录：${summary.exportDirectory}",
            11f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        val reparse = pillButton(
            "重新解析已解包文件（无需密码）",
            R.drawable.ic_sync,
            palette.secondaryContainer,
            palette.onSecondaryContainer,
            palette
        ) { reparseExisting(summary, automatic = false) }
        overview.addView(reparse, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(12) })
        resultsContainer.addView(overview, cardParams())

        val filesCard = card(palette, 24, 16)
        filesCard.addView(appText("全部文件（${summary.files.size}）", 16f, palette.textPrimary, medium = true))
        filesCard.addView(monoText(
            summary.files.joinToString("\n") { "${it.name}  ·  ${formatBytes(it.sizeBytes)}" }
        ))
        resultsContainer.addView(filesCard, cardParams())

        val keysCard = card(palette, 24, 16)
        keysCard.addView(appText("全部 Key（${summary.keyStats.size}）", 16f, palette.textPrimary, medium = true))
        keysCard.addView(monoText(
            summary.keyStats.joinToString("\n\n") { stat ->
                "• ${stat.key}：${stat.rows} 行" +
                    (stat.earliestTimeSec?.let { "\n  时间范围：${formatEpoch(it)} → ${stat.latestTimeSec?.let { t -> formatEpoch(t) } ?: "?"}" }
                        ?: (stat.latestTimeSec?.let { "\n  最新时间：${formatEpoch(it)}" } ?: "")) +
                    "\n  最新值：${stat.latestSummary}"
            }
        ))
        resultsContainer.addView(keysCard, cardParams())

        val sleepCard = card(palette, 24, 16)
        sleepCard.addView(appText("睡眠记录（${summary.sleepSessions.size}）", 16f, palette.textPrimary, medium = true))
        if (summary.sleepSessions.isEmpty()) {
            sleepCard.addView(appText(
                "没有找到 sleep / watch_night_sleep / watch_daytime_sleep 记录。",
                13f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
        } else {
            sleepCard.addView(monoText(summary.sleepSessions.joinToString("\n\n") { sleepText(it) }))
        }
        sleepCard.addView(appText(
            "阶段映射：2 深睡 / 3 浅睡 / 4 REM / 5 清醒 / 6 睡眠未分期。界面显示全部文件、全部 Key 的最新记录和全部睡眠会话/阶段；完整 CSV 仍保存在应用私有目录。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        })
        resultsContainer.addView(sleepCard, cardParams())
    }

    private fun monoText(text: String): TextView =
        appText(text, 11f, palette.textPrimary, lineSpacing = 1.35f).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, dp(10), 0, 0)
        }

    private fun reparseExisting(summary: XiaomiImportSummary, automatic: Boolean) {
        if (importing) return
        val dir = java.io.File(summary.exportDirectory)
        if (!dir.exists()) {
            statusView.setTextColor(palette.error)
            statusView.text = "找不到已解包目录，请重新选择 ZIP 并输入密码。"
            return
        }
        importing = true
        passwordInput.isEnabled = false
        pickButton.isEnabled = false
        unpackButton.isEnabled = false
        pickButton.alpha = 0.6f
        unpackButton.alpha = 0.6f
        statusView.setTextColor(palette.textSecondary)
        statusView.text = if (automatic) "正在重新解析已解包数据（升级阶段映射）…" else "正在重新解析已解包文件…"
        Thread {
            try {
                val refreshed = XiaomiFitnessCsvParser.parse(dir, summary.sourceName)
                XiaomiImportSummaryStore.save(applicationContext, refreshed)
                val sportResult = XiaomiExportSportImporter.importFromDirectory(applicationContext, dir)
                runOnUiThread {
                    finishImporting()
                    statusView.setTextColor(palette.primary)
                    statusView.text = "已重新解析：${refreshed.totalFitnessRows} 行主表 · ${refreshed.keyStats.size} 个 Key · ${refreshed.sleepSessions.size} 条睡眠记录\n${sportResult.message}"
                    renderSummary(refreshed)
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    finishImporting()
                    statusView.setTextColor(palette.error)
                    statusView.text = "重新解析失败：${t.message ?: "未知错误"}"
                }
            }
        }.start()
    }

    private fun cardParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }

    private fun sleepText(session: XiaomiSleepSession): String {
        val offsetSeconds = session.timezoneQuarters * 15 * 60
        val offset = ZoneOffset.ofTotalSeconds(offsetSeconds)
        val sb = StringBuilder()
        sb.appendLine("${formatSleepDateTime(session.bedtimeSec, offset)} – ${formatSleepTime(session.wakeUpSec, offset)}  (${offsetLabel(offset)})")
        sb.appendLine(
            "深睡 ${minutes(session.deepMinutes)} · 浅睡 ${minutes(session.lightMinutes)} · " +
                "REM ${minutes(session.remMinutes)} · 清醒 ${minutes(session.awakeMinutes)}" +
                (session.avgHeartRate?.let { " · 平均心率 ${formatNumber(it)} bpm" } ?: "") +
                (session.sleepScore?.let { " · 评分 ${formatNumber(it)}" } ?: "")
        )
        if (session.stages.isEmpty()) {
            sb.appendLine("分期阶段：无 items 阶段数据（只有汇总时长）")
        } else {
            for (stage in session.stages) {
                sb.appendLine(
                    "  ${formatSleepTime(stage.startSec, offset)}–${formatSleepTime(stage.endSec, offset)}  " +
                        "${stageLabel(stage.type)}  ${stageMinutes(stage.endSec - stage.startSec)}"
                )
            }
        }
        return sb.toString().trimEnd()
    }

    private fun stageLabel(type: String): String = when (type) {
        "DEEP" -> "深睡"
        "LIGHT" -> "浅睡"
        "REM" -> "快速眼动"
        "AWAKE" -> "清醒"
        "SLEEPING" -> "睡眠未分期"
        "STATE_6" -> "睡眠未分期"
        else -> type
    }

    private fun stageMinutes(seconds: Long): String = "${seconds / 60} 分钟"

    private fun minutes(value: Double?): String =
        if (value == null) "—" else "${formatNumber(value)} 分钟"

    private fun formatNumber(value: Double): String =
        if (value == Math.rint(value)) Math.round(value).toString()
        else String.format(Locale.US, "%.1f", value)

    private fun formatDurationMinutes(totalMinutes: Double): String {
        val minutes = Math.round(totalMinutes)
        val hours = minutes / 60
        val remainder = minutes % 60
        return if (hours > 0) "${hours}小时${remainder}分钟" else "${minutes}分钟"
    }

    private fun formatSleepDateTime(epochSec: Long, offset: ZoneOffset): String =
        LocalDateTime.ofEpochSecond(epochSec, 0, offset)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE))

    private fun formatSleepTime(epochSec: Long, offset: ZoneOffset): String =
        LocalDateTime.ofEpochSecond(epochSec, 0, offset)
            .format(DateTimeFormatter.ofPattern("HH:mm", Locale.SIMPLIFIED_CHINESE))

    private fun offsetLabel(offset: ZoneOffset): String =
        "UTC${if (offset.id == "Z") "±00:00" else offset.id}"

    private fun formatEpoch(sec: Long): String =
        Instant.ofEpochSecond(sec)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE))

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1 shl 30 -> String.format(Locale.US, "%.2f GB", bytes / (1 shl 30).toDouble())
        bytes >= 1 shl 20 -> String.format(Locale.US, "%.2f MB", bytes / (1 shl 20).toDouble())
        bytes >= 1 shl 10 -> String.format(Locale.US, "%.1f KB", bytes / (1 shl 10).toDouble())
        else -> "$bytes B"
    }

    private fun queryDisplayName(uri: Uri): String {
        try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) {
                        cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return uri.lastPathSegment ?: "MiFitness_export.zip"
    }
}
