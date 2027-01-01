package com.misleep.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.misleep.bridge.classification.HealthCategory
import com.misleep.bridge.classification.HealthConnectHealthDataReader
import com.misleep.bridge.classification.HealthDataFilter
import com.misleep.bridge.classification.HealthDataLoadResult
import com.misleep.bridge.classification.HealthDataQuality
import com.misleep.bridge.classification.HealthDataRecord
import com.misleep.bridge.classification.HealthDataRepository
import com.misleep.bridge.classification.HealthDataStats
import com.misleep.bridge.classification.HealthDataSourceKind
import com.misleep.bridge.classification.HealthDataType
import com.misleep.bridge.data.SyncHistoryEntry
import com.misleep.bridge.data.SyncHistoryStore
import com.misleep.bridge.importer.XiaomiImportSummaryStore
import com.misleep.bridge.ui.Palette
import com.misleep.bridge.ui.Motion
import com.misleep.bridge.ui.UiTokens
import com.misleep.bridge.ui.appText
import com.misleep.bridge.ui.card
import com.misleep.bridge.ui.chip
import com.misleep.bridge.ui.dp
import com.misleep.bridge.ui.divider
import com.misleep.bridge.ui.gradientBg
import com.misleep.bridge.ui.iconButton
import com.misleep.bridge.ui.iconView
import com.misleep.bridge.ui.roundedBg
import com.misleep.bridge.ui.spacer
import com.misleep.bridge.ui.withAlpha
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale

/**
 * Phase 13 data center.
 *
 * It is a read-only projection over source records:
 *  - the local Xiaomi export summary (sleep sessions + latest key samples);
 *  - already-granted Health Connect records inside the adapter window.
 *
 * There is no write, delete, upload or permission-request path in this screen.
 * User actions only change the in-memory classification projection or export a
 * JSON copy to a user-selected storage location.
 */
class DataCenterActivity : Activity() {

    private lateinit var palette: Palette
    private lateinit var repository: HealthDataRepository
    private lateinit var historyStore: SyncHistoryStore
    private lateinit var readPrefs: android.content.SharedPreferences

    private lateinit var contentContainer: FrameLayout
    private val tabViews = mutableListOf<TextView>()

    private var selectedTab = TAB_OVERVIEW
    private var records: List<HealthDataRecord> = emptyList()
    private var stats: HealthDataStats = HealthDataStats(
        0, emptyMap(), emptyMap(), emptyMap(), 0, 0, 0
    )
    private var warnings: List<String> = emptyList()
    private var loadedAt: Instant? = null
    private var loading = false
    private var errorMessage: String? = null

    private var filterType: HealthDataType? = null
    private var filterSource: HealthDataSourceKind? = null
    private var filterQuality: HealthDataQuality? = null
    private var filterCategory: HealthCategory? = null
    private var filterDays: Long? = null
    private var customList: List<HealthDataRecord>? = null
    private var customTitle: String? = null

    private var exportPayload: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Palette(this)
        repository = HealthDataRepository(applicationContext)
        historyStore = SyncHistoryStore(applicationContext)
        readPrefs = getSharedPreferences("misleep_ui", MODE_PRIVATE)
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.surface

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(UiTokens.Space.screenH), dp(UiTokens.Space.screenTop), dp(UiTokens.Space.screenH), 0)
        }
        root.addView(buildHeader())
        root.addView(buildTabs())
        contentContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(contentContainer)
        setContentView(root)
        Motion.fadeIn(root, this, 200L, 0f)

        if (readPrefs.getBoolean(KEY_READ_CONSENT, false)) {
            beginLoad()
        } else {
            render()
            showConsentDialog()
        }
    }

    private fun showConsentDialog() {
        AlertDialog.Builder(this)
            .setTitle("数据中心读取确认")
            .setMessage(
                "数据中心会在本机读取：\n" +
                    "• 已完成的小米运动健康导出摘要（睡眠会话与键摘要）；\n" +
                    "• Health Connect 中已授权、近 ${HealthConnectHealthDataReader.READ_WINDOW_DAYS} 天的数据。\n\n" +
                    "读取只用于本地分类、去重、同步历史和展示；不上传健康数据，不写回或删除原始记录，不申请新的 Health Connect 权限。"
            )
            .setCancelable(false)
            .setNegativeButton("不读取，关闭") { _, _ -> finish() }
            .setPositiveButton("同意并查看") { _, _ ->
                readPrefs.edit().putBoolean(KEY_READ_CONSENT, true).apply()
                beginLoad()
            }
            .show()
    }

    private fun buildHeader(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(12))
        }
        val back = iconButton(
            R.drawable.ic_chevron_right,
            38,
            palette.textPrimary,
            palette,
            "返回"
        ) { finish() }
        back.rotation = 180f
        row.addView(back)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(8) }
        }
        column.addView(appText("数据中心", UiTokens.Type.screenTitle, palette.textPrimary, bold = true))
        column.addView(appText("小米运动健康 · Health Connect", 11.5f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        row.addView(column)
        row.addView(iconButton(
            R.drawable.ic_sync,
            38,
            accentColor(),
            palette,
            "重新读取数据"
        ) {
            if (!loading) beginLoad()
        })
        return row
    }

    private fun buildTabs(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(12))
        }
        listOf("概览", "分类", "来源", "管理").forEachIndexed { index, label ->
            val tab = appText(
                label,
                12.5f,
                palette.textSecondary,
                medium = true
            ).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = if (index < 3) dp(6) else 0 }
                isClickable = true
                isFocusable = true
                contentDescription = "切换到$label"
                background = roundedBg(palette.surface, 18)
                setOnClickListener {
                    if (selectedTab != index) {
                        selectedTab = index
                        render()
                    }
                }
            }
            tabViews += tab
            row.addView(tab)
        }
        return row
    }

    private fun beginLoad() {
        if (loading) return
        loading = true
        errorMessage = null
        render()
        Thread {
            // Record the already-persisted import summary once, so older imports
            // appear in the existing sync-history list too.
            runCatching {
                XiaomiImportSummaryStore.load(applicationContext)?.let {
                    historyStore.recordImport(it)
                }
            }
            val result = try {
                repository.load(includeHealthConnect = true)
            } catch (t: Throwable) {
                errorMessage = "加载失败：${t.javaClass.simpleName}"
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading = false
                if (result != null) applyResult(result)
                render()
            }
        }.start()
    }

    private fun applyResult(result: HealthDataLoadResult) {
        records = result.records
        stats = result.stats
        warnings = result.warnings
        loadedAt = result.loadedAt
        errorMessage = null
        customList = null
        customTitle = null
    }

    private fun render() {
        tabViews.forEachIndexed { index, view ->
            val active = index == selectedTab
            view.background = roundedBg(
                if (active) accentColor() else palette.surface,
                18
            )
            view.setTextColor(if (active) palette.onPrimary else palette.textSecondary)
        }
        val page: View = when (selectedTab) {
            TAB_OVERVIEW -> buildOverview()
            TAB_CLASSIFY -> buildClassify()
            TAB_SOURCE -> buildSources()
            else -> buildManagement()
        }
        contentContainer.removeAllViews()
        contentContainer.addView(
            page,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun pageShell(): Pair<ScrollView, LinearLayout> {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(32))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(column)
        }
        return scroll to column
    }

    // ---------------------------------------------------------------------
    // Visual helpers
    // ---------------------------------------------------------------------

    private fun accentColor(): Int = getColor(R.color.data_hero_start)

    private fun designCard(
        radius: Int = 22,
        padding: Int = 16,
        color: Int = palette.surface
    ): LinearLayout = card(palette, radius, padding, color).apply {
        elevation = dp(1).toFloat()
    }

    private fun cardParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }

    private fun iconTile(icon: Int, tint: Int, size: Int = 36): FrameLayout =
        FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            background = roundedBg(withAlpha(tint, 0x20), (size * 0.34f).toInt())
            addView(
                iconView(icon, (size * 0.56f).toInt(), tint),
                FrameLayout.LayoutParams(
                    dp((size * 0.56f).toInt()),
                    dp((size * 0.56f).toInt())
                ).apply { gravity = Gravity.CENTER }
            )
        }

    private fun typeIcon(type: HealthDataType): Int = when (type) {
        HealthDataType.SLEEP -> R.drawable.ic_moon
        HealthDataType.HEART_RATE -> R.drawable.ic_health
        HealthDataType.BLOOD_OXYGEN -> R.drawable.ic_drop
        HealthDataType.STEPS -> R.drawable.ic_steps
        HealthDataType.ACTIVITY -> R.drawable.ic_run
        HealthDataType.BODY_TEMPERATURE -> R.drawable.ic_temperature
        HealthDataType.OTHER -> R.drawable.ic_more
    }

    private fun typeColor(type: HealthDataType): Int = when (type) {
        HealthDataType.SLEEP -> getColor(R.color.data_type_sleep)
        HealthDataType.HEART_RATE -> getColor(R.color.data_type_heart)
        HealthDataType.BLOOD_OXYGEN -> getColor(R.color.data_type_oxygen)
        HealthDataType.STEPS -> getColor(R.color.data_type_steps)
        HealthDataType.ACTIVITY -> getColor(R.color.data_type_activity)
        HealthDataType.BODY_TEMPERATURE -> getColor(R.color.data_type_temperature)
        HealthDataType.OTHER -> getColor(R.color.data_type_other)
    }

    private fun sourceIcon(source: HealthDataSourceKind): Int = when (source) {
        HealthDataSourceKind.XIAOMI_WATCH -> R.drawable.ic_watch
        HealthDataSourceKind.XIAOMI_PHONE -> R.drawable.ic_phone
        HealthDataSourceKind.HEALTH_CONNECT -> R.drawable.ic_health
        HealthDataSourceKind.THIRD_PARTY_APPLICATION -> R.drawable.ic_apps
        HealthDataSourceKind.UNKNOWN_SOURCE -> R.drawable.ic_info
    }

    private fun sourceColor(source: HealthDataSourceKind): Int = when (source) {
        HealthDataSourceKind.XIAOMI_WATCH -> getColor(R.color.data_type_sleep)
        HealthDataSourceKind.XIAOMI_PHONE -> getColor(R.color.data_type_oxygen)
        HealthDataSourceKind.HEALTH_CONNECT -> getColor(R.color.data_positive)
        HealthDataSourceKind.THIRD_PARTY_APPLICATION -> getColor(R.color.data_type_activity)
        HealthDataSourceKind.UNKNOWN_SOURCE -> getColor(R.color.data_type_other)
    }

    private fun fmtCount(value: Int): String = String.format(Locale.US, "%,d", value)

    private fun percent(count: Int, total: Int): String =
        if (total <= 0) "0.0%" else String.format(Locale.US, "%.1f%%", count * 100.0 / total)

    private fun qualityColors(quality: HealthDataQuality): Triple<Int, Int, Int> =
        when (quality) {
            HealthDataQuality.VALID -> Triple(
                getColor(R.color.data_positive),
                getColor(R.color.data_positive_container),
                getColor(R.color.data_positive_text)
            )
            HealthDataQuality.INCOMPLETE -> Triple(
                palette.warning, palette.warningContainer, palette.onWarningContainer
            )
            HealthDataQuality.DUPLICATE -> Triple(
                palette.warning, palette.warningContainer, palette.onWarningContainer
            )
            HealthDataQuality.INVALID -> Triple(
                palette.error, palette.errorContainer, palette.onErrorContainer
            )
            HealthDataQuality.UNVERIFIED -> Triple(
                palette.secondary, palette.chipNeutral, palette.onChipNeutral
            )
        }

    private fun qualityChip(quality: HealthDataQuality): TextView {
        val colors = qualityColors(quality)
        return chip(quality.displayName, colors.second, colors.third)
    }

    private fun loadingCard(): LinearLayout {
        val box = designCard(24, 22).apply { layoutParams = cardParams() }
        box.addView(appText("正在读取并分类…", 16f, palette.textPrimary, medium = true))
        box.addView(appText(
            "仅在本机读取已授权的 Health Connect 记录和小米导出摘要，不上传、不修改原始记录。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        return box
    }

    private fun iconBanner(
        icon: Int,
        text: String,
        bg: Int,
        fg: Int
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = roundedBg(bg, 18)
        layoutParams = cardParams()
        addView(iconView(icon, 20, fg))
        addView(appText(text, 12f, fg, lineSpacing = 1.3f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(10) }
        })
    }

    private fun warningsCard(): LinearLayout {
        val box = designCard(
            22,
            14,
            palette.warningContainer
        ).apply { layoutParams = cardParams() }
        box.addView(appText("读取说明与限制", 14f, palette.onWarningContainer, medium = true))
        warnings.forEach { warning ->
            box.addView(appText("• $warning", 11.5f, palette.onWarningContainer, lineSpacing = 1.3f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(7) }
            })
        }
        return box
    }

    // ---------------------------------------------------------------------
    // Overview
    // ---------------------------------------------------------------------

    private fun buildOverview(): View {
        val (scroll, root) = pageShell()
        if (loading) {
            root.addView(loadingCard())
            return scroll
        }
        errorMessage?.let {
            root.addView(iconBanner(
                R.drawable.ic_warning, it, palette.errorContainer, palette.onErrorContainer
            ))
        }
        root.addView(heroCard())
        if (stats.total == 0) {
            root.addView(iconBanner(
                R.drawable.ic_info,
                "尚未读取到可分类记录。请先导入小米导出，或检查 Health Connect 读取权限。",
                palette.surfaceContainer,
                palette.textSecondary
            ))
        } else {
            root.addView(metricsRow())
        }
        root.addView(typeListCard(
            title = "数据分类分布",
            actionLabel = "查看分类",
            action = {
                selectedTab = TAB_CLASSIFY
                render()
            }
        ))
        root.addView(syncHistoryCard(3, showViewAll = true))
        if (warnings.isNotEmpty()) root.addView(warningsCard())
        return scroll
    }

    private fun heroCard(): LinearLayout {
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(18), dp(18))
            background = gradientBg(
                getColor(R.color.data_hero_start),
                getColor(R.color.data_hero_end),
                26
            )
            elevation = dp(2).toFloat()
            layoutParams = cardParams()
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        column.addView(appText("总记录数", 12f, withAlpha(Color.WHITE, 0xCC), medium = true))
        val countRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        countRow.addView(appText(fmtCount(stats.total), 31f, Color.WHITE, bold = true))
        countRow.addView(appText("  条记录", 12f, withAlpha(Color.WHITE, 0xCC)).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        })
        column.addView(countRow)
        val valid = stats.byQuality[HealthDataQuality.VALID] ?: 0
        val activeSources = stats.bySourceKind.count { it.value > 0 }
        column.addView(appText(
            "有效数据 ${percent(valid, stats.total)} · 来自 $activeSources 个来源",
            11.5f,
            withAlpha(Color.WHITE, 0xD9)
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        column.addView(appText(
            "本地读取 · 不上传 · 不修改原始记录",
            10.5f,
            withAlpha(Color.WHITE, 0xB8)
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        hero.addView(column)
        hero.addView(iconView(
            R.drawable.ic_layers,
            58,
            withAlpha(Color.WHITE, 0x66)
        ))
        return hero
    }

    private data class Metric(
        val icon: Int,
        val color: Int,
        val value: String,
        val label: String,
        val sub: String
    )

    private fun metricsRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val valid = stats.byQuality[HealthDataQuality.VALID] ?: 0
        val invalid = stats.byQuality[HealthDataQuality.INVALID] ?: 0
        val incomplete = stats.byQuality[HealthDataQuality.INCOMPLETE] ?: 0
        val unverified = stats.byQuality[HealthDataQuality.UNVERIFIED] ?: 0
        val items = listOf(
            Metric(
                R.drawable.ic_check, getColor(R.color.data_positive),
                percent(valid, stats.total), "有效数据", fmtCount(valid)
            ),
            Metric(
                R.drawable.ic_warning, palette.warning,
                percent(invalid + incomplete + unverified, stats.total),
                "异常/未验证", fmtCount(invalid + incomplete + unverified)
            ),
            Metric(
                R.drawable.ic_copy, palette.warning,
                percent(stats.duplicateCount, stats.total),
                "重复记录", fmtCount(stats.duplicateCount)
            ),
            Metric(
                R.drawable.ic_document, palette.secondary,
                percent(stats.missingFieldCount, stats.total),
                "缺失字段", fmtCount(stats.missingFieldCount)
            )
        )
        items.forEachIndexed { index, item ->
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(10), dp(9), dp(10))
                background = roundedBg(palette.surface, 18, withAlpha(palette.outlineVariant, 0x55))
                elevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = if (index < 3) dp(6) else 0 }
            }
            tile.addView(iconView(item.icon, 19, item.color))
            tile.addView(appText(item.value, 16f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(7) }
            })
            tile.addView(appText(item.label, 10f, palette.textPrimary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            })
            tile.addView(appText("${item.sub} 条", 9.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(1) }
            })
            row.addView(tile)
        }
        return row
    }

    private fun typeListCard(title: String, actionLabel: String?, action: (() -> Unit)?): LinearLayout {
        val box = designCard(24, 16).apply { layoutParams = cardParams() }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(appText(title, 16f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (actionLabel != null && action != null) {
            header.addView(appText("$actionLabel  ›", 11.5f, accentColor(), medium = true).apply {
                setPadding(dp(6), dp(4), 0, dp(4))
                isClickable = true
                isFocusable = true
                contentDescription = actionLabel
                setOnClickListener { action() }
            })
        }
        box.addView(header)
        box.addView(stackedBar(
            HealthDataType.entries.map { type -> typeColor(type) to (stats.byType[type] ?: 0) },
            stats.total
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(10)
            ).apply { topMargin = dp(12) }
        })
        HealthDataType.entries.forEachIndexed { index, type ->
            if (index > 0) box.addView(divider(palette))
            box.addView(typeRow(type, stats.byType[type] ?: 0, stats.total))
        }
        return box
    }

    private fun stackedBar(segments: List<Pair<Int, Int>>, total: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg(palette.chipNeutral, 5)
            clipToOutline = true
            if (total <= 0) {
                addView(View(this@DataCenterActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                })
            } else {
                segments.filter { it.second > 0 }.forEach { (color, count) ->
                    addView(View(this@DataCenterActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, count.toFloat())
                        setBackgroundColor(color)
                    })
                }
            }
        }

    private fun typeRow(type: HealthDataType, count: Int, total: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(11), 0, dp(11))
            isClickable = true
            isFocusable = true
            contentDescription = "查看${type.displayName}记录"
            setOnClickListener { openType(type) }
        }.also { row ->
            row.addView(iconTile(typeIcon(type), typeColor(type), 36))
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(11) }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(appText(type.displayName, 13.5f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            top.addView(appText("${fmtCount(count)} 条", 11.5f, palette.textSecondary))
            top.addView(appText("  ${percent(count, total)}", 10.5f, palette.textSecondary))
            column.addView(top)
            column.addView(thinProgress(count, total, typeColor(type)))
            row.addView(column)
            row.addView(iconView(R.drawable.ic_chevron_right, 17, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(17), dp(17)).apply { marginStart = dp(6) }
            })
        }

    private fun thinProgress(count: Int, total: Int, color: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg(palette.chipNeutral, 3)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(5)
            ).apply { topMargin = dp(7) }
            if (count > 0 && total > 0) {
                addView(View(this@DataCenterActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        count.toFloat()
                    )
                    background = roundedBg(color, 3)
                })
                val rest = (total - count).coerceAtLeast(0)
                if (rest > 0) {
                    addView(View(this@DataCenterActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            rest.toFloat()
                        )
                    })
                }
            }
        }

    // ---------------------------------------------------------------------
    // Sources
    // ---------------------------------------------------------------------

    private fun buildSources(): View {
        val (scroll, root) = pageShell()
        if (loading) {
            root.addView(loadingCard())
            return scroll
        }
        root.addView(iconBanner(
            R.drawable.ic_info,
            "来源类别按设备和写入应用分别识别；来源分布来自当前实际加载的数据。",
            palette.primaryContainer,
            palette.onPrimaryContainer
        ))
        root.addView(sourceListCard())
        root.addView(syncHistoryCard(15, showViewAll = false))
        if (warnings.isNotEmpty()) root.addView(warningsCard())
        return scroll
    }

    private fun sourceListCard(): LinearLayout {
        val box = designCard(24, 16).apply { layoutParams = cardParams() }
        box.addView(appText("数据来源分布", 16f, palette.textPrimary, medium = true))
        box.addView(appText(
            "点击来源类别查看对应记录；设备来源和写入应用不会混为一谈。",
            11.5f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        box.addView(stackedBar(
            HealthDataSourceKind.entries.map { source ->
                sourceColor(source) to (stats.bySourceKind[source] ?: 0)
            },
            stats.total
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(10)
            ).apply { topMargin = dp(12) }
        })
        HealthDataSourceKind.entries.forEachIndexed { index, source ->
            if (index > 0) box.addView(divider(palette))
            box.addView(sourceRow(source, stats.bySourceKind[source] ?: 0, stats.total))
        }
        return box
    }

    private fun sourceRow(source: HealthDataSourceKind, count: Int, total: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(11), 0, dp(11))
            isClickable = true
            isFocusable = true
            contentDescription = "查看${source.displayName}来源记录"
            setOnClickListener {
                openCustom(
                    repository.query(HealthDataFilter(sourceKind = source)),
                    "${source.displayName}来源记录"
                )
            }
        }.also { row ->
            row.addView(iconTile(sourceIcon(source), sourceColor(source), 36))
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(11) }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(appText(source.displayName, 13.5f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            top.addView(appText("${fmtCount(count)} 条", 11.5f, palette.textSecondary))
            top.addView(appText("  ${percent(count, total)}", 10.5f, palette.textSecondary))
            column.addView(top)
            val description = when (source) {
                HealthDataSourceKind.XIAOMI_WATCH -> "设备来源：手表/手环；写入应用单独记录"
                HealthDataSourceKind.XIAOMI_PHONE -> "设备来源：手机；写入应用单独记录"
                HealthDataSourceKind.HEALTH_CONNECT -> "来源：Android Health Connect"
                HealthDataSourceKind.THIRD_PARTY_APPLICATION -> "写入应用：非小米健康应用"
                HealthDataSourceKind.UNKNOWN_SOURCE -> "设备或应用信息不足，未做猜测"
            }
            column.addView(appText(description, 10.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
            row.addView(column)
            row.addView(iconView(R.drawable.ic_chevron_right, 17, palette.textSecondary))
        }

    private fun syncHistoryCard(maxRows: Int, showViewAll: Boolean): LinearLayout {
        val box = designCard(24, 16).apply { layoutParams = cardParams() }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(appText("同步历史", 16f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (showViewAll) {
            header.addView(appText("全部  ›", 11.5f, accentColor(), medium = true).apply {
                setPadding(dp(6), dp(4), 0, dp(4))
                isClickable = true
                isFocusable = true
                contentDescription = "查看全部同步历史"
                setOnClickListener {
                    selectedTab = TAB_SOURCE
                    render()
                }
            })
        }
        box.addView(header)
        val entries = historyStore.entries()
        if (entries.isEmpty()) {
            box.addView(appText(
                "暂无同步记录；导入小米导出或运行 TEST 同步后，会在这里保留操作记录。",
                11.5f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(9) }
            })
        } else {
            entries.take(maxRows).forEachIndexed { index, entry ->
                if (index > 0) box.addView(divider(palette))
                box.addView(historyEntryRow(entry))
            }
        }
        return box
    }

    private fun historyEntryRow(entry: SyncHistoryEntry): LinearLayout {
        val isImport = entry.kind == "import"
        val title = when {
            isImport -> "小米导出导入"
            entry.success -> "TEST 数据验证成功"
            else -> "TEST 数据验证失败"
        }
        val color = when {
            isImport -> getColor(R.color.data_type_oxygen)
            entry.success -> getColor(R.color.data_positive)
            else -> palette.error
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }.also { row ->
            row.addView(iconTile(
                if (isImport) R.drawable.ic_export else if (entry.success) R.drawable.ic_check else R.drawable.ic_warning,
                color,
                34
            ))
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(10) }
            }
            column.addView(appText(title, 12.5f, palette.textPrimary, medium = true))
            column.addView(appText(historyTime(entry.timestamp), 10.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            })
            val detail = if (isImport) {
                entry.detail ?: "小米导出摘要已保存在应用私有目录"
            } else {
                "写入 ${entry.written} · 跳过 ${entry.skipped} · 错误 ${entry.errors}"
            }
            column.addView(appText(detail.take(120), 10.5f, palette.textSecondary, lineSpacing = 1.2f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            })
            row.addView(column)
        }
    }

    // ---------------------------------------------------------------------
    // Classification list
    // ---------------------------------------------------------------------

    private fun buildClassify(): View {
        val (scroll, root) = pageShell()
        if (loading) {
            root.addView(loadingCard())
            return scroll
        }
        if (customList != null) {
            root.addView(customRecordsHeader(customTitle ?: "筛选结果", customList!!.size))
            appendRecordList(root, customList!!)
            return scroll
        }
        if (filterType == null) {
            root.addView(appText(
                "按数据类型查看实际读取到的记录。记录只做分类和统计，不改动原始数据。",
                11.5f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ).apply { setPadding(dp(2), dp(2), dp(2), dp(8)) })
            root.addView(typeListCard("全部类型", null, null))
            return scroll
        }
        val type = filterType!!
        root.addView(backHeader("全部分类", "${type.displayName}记录"))
        root.addView(filterCard())
        val list = repository.query(buildFilter())
        root.addView(appText(
            "${fmtCount(list.size)} 条记录 · 点击查看来源、时区、质量和规则依据",
            11.5f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(8)
            }
        })
        appendRecordList(root, list)
        return scroll
    }

    private fun customRecordsHeader(title: String, count: Int): LinearLayout {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        column.addView(backHeader("返回分类", title))
        column.addView(appText(
            "${fmtCount(count)} 条记录",
            11.5f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(-6)
                bottomMargin = dp(4)
            }
        })
        return column
    }

    private fun backHeader(backLabel: String, title: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(10))
        }.also { row ->
            val back = iconButton(
                R.drawable.ic_chevron_right,
                34,
                palette.textPrimary,
                palette,
                backLabel
            ) {
                if (customList != null) {
                    clearCustom()
                } else {
                    goToTypeOverview()
                }
                render()
            }
            back.rotation = 180f
            row.addView(back)
            row.addView(appText(title, 18f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(4) }
            })
        }

    private fun appendRecordList(root: LinearLayout, list: List<HealthDataRecord>) {
        if (list.isEmpty()) {
            val empty = designCard(22, 18, palette.surfaceContainer).apply {
                layoutParams = cardParams()
            }
            empty.addView(appText(
                "当前条件下没有记录。可切换筛选条件，或先导入小米导出并检查 Health Connect 权限。",
                12.5f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ))
            root.addView(empty)
            return
        }
        list.take(MAX_UI_ROWS).forEach { record ->
            root.addView(recordRow(record), cardParams())
        }
        if (list.size > MAX_UI_ROWS) {
            root.addView(appText(
                "列表仅显示最近 $MAX_UI_ROWS 条；完整结果可在“管理”导出。",
                11.5f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ).apply { setPadding(dp(2), dp(4), dp(2), dp(16)) })
        }
    }

    private fun filterCard(): LinearLayout {
        val box = designCard(20, 12).apply { layoutParams = cardParams() }
        val row = horizontalChipRow()
        row.addView(filterChip("来源：${filterSource?.displayName ?: "全部"}") {
            selectChoice("数据来源",
                listOf("全部") + HealthDataSourceKind.entries.map { it.displayName },
                (filterSource?.let { HealthDataSourceKind.entries.indexOf(it) } ?: -1) + 1
            ) { selected ->
                filterSource = if (selected == 0) null else HealthDataSourceKind.entries[selected - 1]
                render()
            }
        })
        row.addView(filterChip("质量：${filterQuality?.displayName ?: "全部"}") {
            selectChoice("数据质量",
                listOf("全部") + HealthDataQuality.entries.map { it.displayName },
                (filterQuality?.let { HealthDataQuality.entries.indexOf(it) } ?: -1) + 1
            ) { selected ->
                filterQuality = if (selected == 0) null else HealthDataQuality.entries[selected - 1]
                render()
            }
        })
        row.addView(filterChip("分类：${filterCategory?.displayName ?: "全部"}") {
            selectChoice("分类标签",
                listOf("全部") + HealthCategory.entries.map { it.displayName },
                (filterCategory?.let { HealthCategory.entries.indexOf(it) } ?: -1) + 1
            ) { selected ->
                filterCategory = if (selected == 0) null else HealthCategory.entries[selected - 1]
                render()
            }
        })
        row.addView(filterChip("时间：${timeWindowLabel(filterDays)}") {
            selectChoice("时间范围", TIME_OPTIONS.map { it.first }, timeOptionIndex()) { selected ->
                filterDays = TIME_OPTIONS[selected].second
                render()
            }
        })
        row.addView(filterChip("清除筛选") {
            clearTypeFilters()
            render()
        })
        box.addView(wrapHorizontal(row))
        return box
    }

    private fun horizontalChipRow(): LinearLayout =
        LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun wrapHorizontal(row: LinearLayout): HorizontalScrollView =
        HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }

    private fun filterChip(label: String, onClick: () -> Unit): TextView =
        appText("$label  ▾", 11.5f, palette.textPrimary, medium = true).apply {
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = roundedBg(palette.surfaceContainer, 18)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(7) }
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }

    private fun buildFilter(): HealthDataFilter {
        val from = filterDays?.let { Instant.now().minus(it, ChronoUnit.DAYS) }
        return HealthDataFilter(
            dataType = filterType,
            sourceKind = filterSource,
            quality = filterQuality,
            category = filterCategory,
            from = from,
            to = null
        )
    }

    private fun clearTypeFilters() {
        filterSource = null
        filterQuality = null
        filterCategory = null
        filterDays = null
    }

    private fun clearCustom() {
        customList = null
        customTitle = null
        clearTypeFilters()
        filterType = null
    }

    private fun goToTypeOverview() {
        filterType = null
        clearTypeFilters()
        customList = null
        customTitle = null
    }

    private fun openType(type: HealthDataType) {
        customList = null
        customTitle = null
        filterType = type
        clearTypeFilters()
        selectedTab = TAB_CLASSIFY
        render()
    }

    private fun openCustom(list: List<HealthDataRecord>, title: String) {
        filterType = null
        clearTypeFilters()
        customList = list
        customTitle = title
        selectedTab = TAB_CLASSIFY
        render()
    }

    private fun timeWindowLabel(days: Long?): String =
        TIME_OPTIONS.firstOrNull { it.second == days }?.first ?: "全部"

    private fun timeOptionIndex(): Int =
        TIME_OPTIONS.indexOfFirst { it.second == filterDays }.coerceAtLeast(0)

    private fun recordRow(record: HealthDataRecord): LinearLayout {
        val color = typeColor(record.dataType)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = roundedBg(palette.surface, 20, withAlpha(palette.outlineVariant, 0x55))
            elevation = dp(1).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = "查看${record.dataType.displayName}记录详情"
            setOnClickListener { showRecordDetail(record) }
        }.also { row ->
            row.addView(iconTile(typeIcon(record.dataType), color, 38).apply {
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                    topMargin = dp(2)
                }
            })
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(10) }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(appText(record.dataType.displayName, 13.5f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            top.addView(qualityChip(record.quality))
            column.addView(top)
            column.addView(appText(
                "${record.categories.joinToString(" / ") { it.displayName }} · ${(record.rawValue ?: record.value?.toString() ?: "无值").take(80)}${record.unit.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()}",
                11.5f,
                palette.textSecondary
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            })
            column.addView(appText(timeRangeText(record), 10.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
            column.addView(appText(
                "${record.sourceKind.displayName} · ${record.sourceDevice ?: "设备未记录"}",
                10.5f,
                palette.textSecondary
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            })
            row.addView(column)
        }
    }

    // ---------------------------------------------------------------------
    // Management
    // ---------------------------------------------------------------------

    private fun buildManagement(): View {
        val (scroll, root) = pageShell()
        if (loading) {
            root.addView(loadingCard())
            return scroll
        }
        root.addView(iconBanner(
            R.drawable.ic_info,
            "数据管理功能：查看质量、异常、重复、缺失字段，重新分类并导出 JSON。不会修改或删除原始健康数据。",
            palette.primaryContainer,
            palette.onPrimaryContainer
        ))
        root.addView(qualityCard())
        root.addView(managementActionsCard())
        root.addView(iconBanner(
            R.drawable.ic_warning,
            "本应用不会修改或删除你的健康数据。异常、重复记录只做标记，重新分类仅作用于当前页面的分类投影。",
            palette.errorContainer,
            palette.onErrorContainer
        ))
        return scroll
    }

    private fun qualityCard(): LinearLayout {
        val box = designCard(24, 16).apply { layoutParams = cardParams() }
        val valid = stats.byQuality[HealthDataQuality.VALID] ?: 0
        box.addView(appText("数据质量统计", 16f, palette.textPrimary, medium = true))
        box.addView(appText(
            "有效 ${percent(valid, stats.total)} · 共 ${fmtCount(stats.total)} 条",
            11.5f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        box.addView(stackedBar(
            HealthDataQuality.entries.map { quality ->
                qualityColors(quality).first to (stats.byQuality[quality] ?: 0)
            },
            stats.total
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(10)
            ).apply { topMargin = dp(12) }
        })
        HealthDataQuality.entries.forEachIndexed { index, quality ->
            val count = stats.byQuality[quality] ?: 0
            if (index > 0) box.addView(divider(palette))
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
                addView(View(this@DataCenterActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(8), dp(8))
                    background = roundedBg(qualityColors(quality).first, 4)
                })
                addView(appText(quality.displayName, 12.5f, palette.textPrimary).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = dp(9) }
                })
                addView(appText(
                    "${fmtCount(count)} 条  ${percent(count, stats.total)}",
                    11.5f,
                    palette.textSecondary
                ))
            })
        }
        return box
    }

    private fun managementActionsCard(): LinearLayout {
        val box = designCard(24, 8).apply { layoutParams = cardParams() }
        box.addView(managementActionRow(
            R.drawable.ic_warning,
            palette.warning,
            "异常数据",
            "查看无效、不完整或未验证记录 · ${fmtCount(stats.anomalyCount + (stats.byQuality[HealthDataQuality.UNVERIFIED] ?: 0))} 条"
        ) {
            val list = repository.anomalyRecords() +
                repository.query(HealthDataFilter(quality = HealthDataQuality.UNVERIFIED))
            if (list.isEmpty()) {
                toast("没有检测到异常或未验证记录")
            } else {
                openCustom(list.distinctBy { it.recordId }, "异常 / 未验证记录")
            }
        })
        box.addView(divider(palette))
        box.addView(managementActionRow(
            R.drawable.ic_copy,
            palette.warning,
            "重复数据",
            "查看同一指纹的原始记录与副本 · ${fmtCount(stats.duplicateCount)} 个副本"
        ) {
            val list = repository.duplicateRecords()
            if (list.isEmpty()) {
                toast("没有检测到重复记录")
            } else {
                openCustom(list, "重复记录（含原始记录与副本）")
            }
        })
        box.addView(divider(palette))
        box.addView(managementActionRow(
            R.drawable.ic_document,
            palette.secondary,
            "缺失字段",
            "查看缺失必需字段的记录 · ${fmtCount(stats.missingFieldCount)} 条"
        ) {
            val list = repository.missingFieldRecords()
            if (list.isEmpty()) {
                toast("没有记录缺少字段")
            } else {
                openCustom(list, "缺失字段记录")
            }
        })
        box.addView(divider(palette))
        box.addView(managementActionRow(
            R.drawable.ic_sync,
            accentColor(),
            "重新分类",
            "按当前规则重新计算分类和重复标记"
        ) {
            runReclassify()
        })
        box.addView(divider(palette))
        box.addView(managementActionRow(
            R.drawable.ic_export,
            getColor(R.color.data_positive),
            "导出数据",
            "导出分类结果为 JSON 文件，保存到本机"
        ) {
            confirmExport()
        })
        return box
    }

    private fun managementActionRow(
        icon: Int,
        tint: Int,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10), 0, dp(10))
        isClickable = true
        isFocusable = true
        contentDescription = title
        setOnClickListener { onClick() }
    }.also { row ->
        row.addView(iconTile(icon, tint, 38))
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(11) }
        }
        column.addView(appText(title, 13.5f, palette.textPrimary, medium = true))
        column.addView(appText(subtitle, 10.5f, palette.textSecondary, lineSpacing = 1.2f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        row.addView(column)
        row.addView(iconView(R.drawable.ic_chevron_right, 18, palette.textSecondary))
    }

    private fun runReclassify() {
        if (loading) return
        loading = true
        render()
        Thread {
            val result = try {
                repository.reclassify()
            } catch (t: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading = false
                if (result != null) {
                    records = result.records
                    stats = result.stats
                    warnings = result.warnings
                    loadedAt = result.loadedAt
                    clearCustom()
                    toast("重新分类完成，原始数据未修改")
                } else {
                    toast("重新分类失败")
                }
                render()
            }
        }.start()
    }

    private fun confirmExport() {
        if (records.isEmpty()) {
            toast("没有可导出的记录")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("导出分类结果？")
            .setMessage(
                "JSON 将包含分类字段、质量依据以及每条记录的原始数据文本，共 ${records.size} 条。\n\n" +
                    "文件会保存到你选择的本地位置。请妥善保管；本应用不会上传。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("选择保存位置") { _, _ -> prepareExport() }
            .show()
    }

    private fun prepareExport() {
        if (loading) return
        loading = true
        render()
        Thread {
            val payload = try {
                repository.exportClassificationJson(records)
            } catch (t: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading = false
                if (payload == null) {
                    toast("导出内容生成失败")
                    render()
                    return@runOnUiThread
                }
                exportPayload = payload
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "misleep-classification-${exportStamp()}.json")
                }
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, REQUEST_EXPORT)
                } catch (t: Throwable) {
                    exportPayload = null
                    toast("无法打开文件选择器")
                    render()
                }
            }
        }.start()
    }

    private fun exportStamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    @Deprecated("Uses the platform Activity result API to avoid extra dependencies")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT) return
        val payload = exportPayload
        exportPayload = null
        if (resultCode != RESULT_OK || data?.data == null || payload == null) {
            toast("已取消导出")
            return
        }
        val uri: Uri = data.data!!
        try {
            contentResolver.openOutputStream(uri)?.use { output ->
                output.write(payload.toByteArray(Charsets.UTF_8))
            } ?: error("无法打开目标文件")
            toast("分类结果已导出到本地文件")
        } catch (t: Throwable) {
            toast("写入文件失败")
        }
    }

    // ---------------------------------------------------------------------
    // Record detail
    // ---------------------------------------------------------------------

    private fun showRecordDetail(record: HealthDataRecord) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(10))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(iconTile(typeIcon(record.dataType), typeColor(record.dataType), 46))
        val titleColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply {
                    marginStart = dp(12)
                    marginEnd = dp(8)
                }
        }
        titleColumn.addView(appText("${record.dataType.displayName}记录", 20f, palette.textPrimary, bold = true))
        titleColumn.addView(appText(
            record.categories.joinToString(" · ") { it.displayName },
            11.5f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        header.addView(titleColumn)
        header.addView(qualityChip(record.quality))
        root.addView(header)

        root.addView(appText(
            (record.rawValue ?: record.value?.toString() ?: "无值") +
                if (record.unit.isNotBlank()) " ${record.unit}" else "",
            23f,
            palette.textPrimary,
            bold = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        })
        root.addView(appText(
            "${instantDetail(record.startTime, record.startOffset)}  →  ${instantDetail(record.endTime, record.endOffset)}",
            11.5f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })

        val info = designCard(20, 14).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        info.addView(detailRow(R.drawable.ic_watch, "设备来源", record.sourceDevice ?: "未记录"))
        info.addView(divider(palette))
        info.addView(detailRow(R.drawable.ic_phone, "写入应用", record.sourceApplication ?: "未记录"))
        info.addView(divider(palette))
        info.addView(detailRow(R.drawable.ic_info, "来源类别", record.sourceKind.displayName))
        info.addView(divider(palette))
        info.addView(detailRow(
            R.drawable.ic_check,
            "来源验证",
            if (record.sourceVerified) "有官方/系统验证标记" else "未验证来源"
        ))
        info.addView(divider(palette))
        info.addView(detailRow(R.drawable.ic_history, "时区", timeZoneLabel(record)))
        info.addView(divider(palette))
        info.addView(detailRow(R.drawable.ic_sync, "跨午夜", crossMidnightText(record)))
        root.addView(info)

        val labels = linkedSetOf<String>()
        record.categories.forEach { labels += it.displayName }
        record.tags
            .filterNot {
                it.startsWith("type:") || it.startsWith("source:") ||
                    it.startsWith("quality:") || it.startsWith("category:")
            }
            .take(6)
            .forEach { labels += it }
        root.addView(sectionLabel("标签"))
        root.addView(tagRow(labels.map { it }))

        root.addView(sectionLabel("质量判断"))
        root.addView(reasonList(record.qualityReasons.map {
            "[${it.code}] ${it.message}"
        }))

        root.addView(sectionLabel("分类依据"))
        root.addView(reasonList(record.classificationEvidence.map {
            "[${it.ruleId}] ${it.description}"
        }))

        if (record.missingFields.isNotEmpty()) {
            root.addView(sectionLabel("缺失字段"))
            root.addView(appText(record.missingFields.joinToString("、"), 12f, palette.onWarningContainer).apply {
                background = roundedBg(palette.warningContainer, 12)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
        }

        if (record.duplicateOf != null) {
            root.addView(sectionLabel("重复对象"))
            root.addView(appText(record.duplicateOf, 12f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
        }

        val rawLabel = appText("查看原始记录  ›", 13f, accentColor(), medium = true).apply {
            setPadding(0, dp(14), 0, dp(10))
            isClickable = true
            isFocusable = true
            contentDescription = "展开原始记录"
        }
        root.addView(rawLabel)
        val rawView = TextView(this).apply {
            val raw = record.originalRecord
            text = if (raw.length > MAX_DETAIL_CHARS) {
                raw.take(MAX_DETAIL_CHARS) + "\n\n…原文共 ${raw.length} 字符，此处截断；完整文本见导出结果。"
            } else {
                raw
            }
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = roundedBg(palette.surfaceContainer, 14)
            visibility = View.GONE
        }
        rawLabel.setOnClickListener {
            val opening = rawView.visibility != View.VISIBLE
            rawView.visibility = if (opening) View.VISIBLE else View.GONE
            rawLabel.text = if (opening) "收起原始记录  ›" else "查看原始记录  ›"
        }
        root.addView(rawView)

        val scroll = ScrollView(this).apply { addView(root) }
        AlertDialog.Builder(this)
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun detailRow(icon: Int, label: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
        }.also { row ->
            row.addView(iconView(icon, 17, accentColor()))
            row.addView(appText(label, 12f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(94), ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginStart = dp(8) }
            })
            row.addView(appText(value, 12.5f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }

    private fun sectionLabel(text: String): TextView =
        appText(text, 12.5f, palette.textSecondary, medium = true).apply {
            setPadding(0, dp(14), 0, dp(6))
        }

    private fun tagRow(tags: List<String>): HorizontalScrollView {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tags.forEach { tag ->
            row.addView(chip(
                tag,
                palette.primaryContainer,
                palette.onPrimaryContainer
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
            })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun reasonList(lines: List<String>): LinearLayout {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(palette.surfaceContainer, 14)
            setPadding(dp(11), dp(10), dp(11), dp(10))
        }
        lines.forEach { line ->
            column.addView(appText("• $line", 12f, palette.textSecondary, lineSpacing = 1.3f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            })
        }
        return column
    }

    private fun instantDetail(instant: Instant?, offset: ZoneOffset?): String {
        if (instant == null) return "缺失"
        return if (offset != null) {
            instant.atOffset(offset).format(
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            )
        } else {
            instant.atOffset(ZoneOffset.UTC).format(
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            ) + " UTC"
        }
    }

    private fun timeZoneLabel(record: HealthDataRecord): String {
        val start = record.startOffset?.let { "UTC${if (it == ZoneOffset.UTC) "+00:00" else it.id}" }
        val end = record.endOffset?.let { "UTC${if (it == ZoneOffset.UTC) "+00:00" else it.id}" }
        return when {
            start == null && end == null -> "源时区未提供"
            end == null || start == end -> start ?: "源时区未提供"
            start == null -> end
            else -> "开始 $start · 结束 $end"
        }
    }

    private fun crossMidnightText(record: HealthDataRecord): String {
        val start = record.startTime ?: return "无法判断（开始时间缺失）"
        val end = record.endTime ?: return "无法判断（结束时间缺失）"
        val offset = record.startOffset
            ?: return "无法判断（源时区未提供）"
        return if (start.atOffset(offset).toLocalDate() != end.atOffset(offset).toLocalDate()) {
            "是（源时区）"
        } else {
            "否（源时区）"
        }
    }

    private fun timeRangeText(record: HealthDataRecord): String {
        val start = record.startTime
        val end = record.endTime
        val formatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
        if (start == null) return "开始时间缺失"
        val startText = start.atOffset(record.startOffset ?: ZoneOffset.UTC).format(formatter) +
            if (record.startOffset == null) " UTC" else ""
        if (end == null || end == start) return startText
        val endText = end.atOffset(record.endOffset ?: ZoneOffset.UTC).format(formatter) +
            if (record.endOffset == null) " UTC" else ""
        return "$startText → $endText"
    }

    private fun historyTime(raw: String): String =
        runCatching {
            OffsetDateTime.parse(raw).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        }.getOrElse { raw.take(16) }

    // ---------------------------------------------------------------------
    // Generic helpers
    // ---------------------------------------------------------------------

    private fun selectChoice(
        title: String,
        labels: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(
                labels.toTypedArray(),
                selectedIndex.coerceIn(0, labels.lastIndex)
            ) { dialog, which ->
                dialog.dismiss()
                onSelected(which)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val KEY_READ_CONSENT = "data_center_read_consent_v1"
        private const val TAB_OVERVIEW = 0
        private const val TAB_CLASSIFY = 1
        private const val TAB_SOURCE = 2
        private const val TAB_MANAGE = 3
        private const val REQUEST_EXPORT = 1301
        private const val MAX_UI_ROWS = 200
        private const val MAX_DETAIL_CHARS = 12000
        private val TIME_OPTIONS = listOf(
            "全部" to null,
            "最近 7 天" to 7L,
            "最近 30 天" to 30L,
            "最近 90 天" to 90L
        )
    }
}
