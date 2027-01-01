package com.misleep.bridge

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.misleep.bridge.importer.RecentDaySummary
import com.misleep.bridge.importer.RecentSevenDaySummary
import com.misleep.bridge.importer.RecentSleepSession
import com.misleep.bridge.importer.RecentSportSession
import com.misleep.bridge.importer.XiaomiImportSummary
import com.misleep.bridge.importer.XiaomiImportSummaryStore
import com.misleep.bridge.importer.XiaomiRecentDetailsParser
import com.misleep.bridge.importer.XiaomiRecentDetailsStore
import com.misleep.bridge.ui.HealthBarChartView
import com.misleep.bridge.ui.Motion
import com.misleep.bridge.ui.HealthChartPoint
import com.misleep.bridge.ui.HealthLineChartView
import com.misleep.bridge.ui.Palette
import com.misleep.bridge.ui.UiTokens
import com.misleep.bridge.ui.appText
import com.misleep.bridge.ui.card
import com.misleep.bridge.ui.chip
import com.misleep.bridge.ui.dp
import com.misleep.bridge.ui.divider
import com.misleep.bridge.ui.gradientBg
import com.misleep.bridge.ui.iconButton
import com.misleep.bridge.ui.roundedBg
import com.misleep.bridge.ui.sectionTitle
import com.misleep.bridge.ui.spacer
import com.misleep.bridge.ui.withAlpha
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * In-app seven-day detail screen backed by the real Xiaomi export.
 *
 * The screen is read-only. It aggregates the raw export on a worker thread,
 * caches a small seven-day summary, and never writes/deletes Health Connect
 * records or uploads health data.
 */
class RecentDetailsActivity : Activity() {

    private lateinit var palette: Palette
    private lateinit var tabRow: LinearLayout
    private lateinit var dateStrip: LinearLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var subtitle: TextView
    private val tabViews = mutableListOf<TextView>()

    private var recent: RecentSevenDaySummary? = null
    private var selectedTab = TAB_OVERVIEW
    private var selectedDayIndex = 6
    private var loading = true
    private var errorMessage: String? = null
    private var refreshing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Palette(this)
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.surface

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(UiTokens.Space.screenH), dp(UiTokens.Space.screenTop), dp(UiTokens.Space.screenH), 0)
        }
        root.addView(buildHeader())
        tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(8))
        }
        listOf("概览", "睡眠", "心率", "活动", "身体").forEachIndexed { index, label ->
            val tab = appText(label, 12.5f, palette.onChipNeutral, medium = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = if (index < 4) dp(6) else 0 }
                background = roundedBg(palette.chipNeutral, 16)
                isClickable = true
                isFocusable = true
                contentDescription = "查看$label"
                setOnClickListener {
                    if (selectedTab != index) {
                        selectedTab = index
                        render()
                    }
                }
            }
            tabViews += tab
            tabRow.addView(tab)
        }
        root.addView(tabRow)
        dateStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }
        root.addView(dateStrip)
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
        loadData(force = false)
    }

    private fun buildHeader(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(10))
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
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(8) }
        }
        column.addView(appText("近7天数据详情", UiTokens.Type.screenTitle, palette.textPrimary, bold = true))
        subtitle = appText("读取本地小米导出", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        column.addView(subtitle)
        row.addView(column)
        row.addView(iconButton(
            R.drawable.ic_sync,
            40,
            palette.textPrimary,
            palette,
            "重新读取近7天数据"
        ) {
            if (!loading) loadData(force = true)
        })
        return row
    }

    private fun loadData(force: Boolean) {
        if (loading && refreshing) return
        refreshing = force
        loading = true
        errorMessage = null
        render()
        Thread {
            val pair: Pair<RecentSevenDaySummary?, String?> = try {
                val summary = XiaomiImportSummaryStore.load(applicationContext)
                if (summary == null) {
                    null to "尚未找到已解包的小米导出，请先导入 ZIP"
                } else {
                    val cached = if (force) {
                        null
                    } else {
                        XiaomiRecentDetailsStore.load(applicationContext, summary)
                    }
                    val result = cached ?: XiaomiRecentDetailsParser.parse(applicationContext, summary).also {
                        XiaomiRecentDetailsStore.save(applicationContext, it)
                    }
                    result to null
                }
            } catch (t: Throwable) {
                null to "读取近7天数据失败：${t.javaClass.simpleName}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading = false
                refreshing = false
                if (pair.first != null) {
                    recent = pair.first
                    selectedDayIndex = (recent?.days?.lastIndex ?: 0).coerceAtLeast(0)
                    errorMessage = null
                } else {
                    errorMessage = pair.second ?: "读取数据失败"
                }
                render()
                if (force && pair.first != null) toast("已重新读取原始导出")
            }
        }.start()
    }

    private fun render() {
        tabViews.forEachIndexed { index, view ->
            val active = index == selectedTab
            view.background = roundedBg(
                if (active) palette.primary else palette.chipNeutral,
                16
            )
            view.setTextColor(if (active) palette.onPrimary else palette.onChipNeutral)
        }
        dateStrip.removeAllViews()
        val days = recent?.days.orEmpty()
        if (days.isNotEmpty()) {
            if (selectedDayIndex !in days.indices) selectedDayIndex = days.lastIndex
            days.forEachIndexed { index, day ->
                dateStrip.addView(dateChip(day, index))
            }
        }
        contentContainer.removeAllViews()
        val view: View = when {
            loading -> loadingView()
            errorMessage != null -> errorView(errorMessage!!)
            recent == null -> errorView("没有可显示的近7天数据")
            else -> {
                subtitle.text = "${formatDateRange(recent!!)} · ${zoneLabel(recent!!)}"
                when (selectedTab) {
                    TAB_OVERVIEW -> buildOverview()
                    TAB_SLEEP -> buildSleep()
                    TAB_HEART -> buildHeart()
                    TAB_ACTIVITY -> buildActivity()
                    else -> buildBody()
                }
            }
        }
        contentContainer.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun pageShell(): Pair<ScrollView, LinearLayout> {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(30))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(column)
        }
        return scroll to column
    }

    private fun loadingView(): View {
        val (scroll, root) = pageShell()
        val box = card(palette, 24, 20).apply {
            layoutParams = cardParams()
        }
        box.addView(appText("正在生成近7天详情…", 16f, palette.textPrimary, medium = true))
        box.addView(appText(
            "首次打开会读取已解包的小米 CSV 主表，之后使用本地缓存。只解析最近有数据的 7 天，不会修改原始文件。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        root.addView(box)
        return scroll
    }

    private fun errorView(message: String): View {
        val (scroll, root) = pageShell()
        val box = card(palette, 22, 18, palette.errorContainer).apply {
            layoutParams = cardParams()
        }
        box.addView(appText(message, 14f, palette.onErrorContainer, medium = true))
        box.addView(appText(
            "请先在“导入小米加密导出”选择已下载的 ZIP 并完成解包。",
            12f,
            palette.onErrorContainer,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        root.addView(box)
        return scroll
    }

    private fun dateChip(day: RecentDaySummary, index: Int): LinearLayout {
        val active = index == selectedDayIndex
        val date = LocalDate.parse(day.date)
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(7), dp(2), dp(5))
            background = roundedBg(
                if (active) palette.primary else palette.chipNeutral,
                if (active) 16 else 14
            )
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                marginEnd = if (index < 6) dp(4) else 0
            }
            isClickable = true
            isFocusable = true
            contentDescription = "${formatDayDate(date)}，查看当天数据"
            setOnClickListener {
                selectedDayIndex = index
                render()
            }
        }
        chip.addView(appText(weekdayShort(date), 10.5f, if (active) palette.onPrimary else palette.textSecondary, medium = true))
        chip.addView(appText(date.format(DateTimeFormatter.ofPattern("MM/dd")), 11f, if (active) palette.onPrimary else palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        })
        val hasData = day.steps > 0 || day.heartRateCount > 0 || day.sleepCount > 0 || day.sportsCount > 0
        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(4), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(3)
            }
            background = roundedBg(
                if (active) palette.onPrimary else if (hasData) palette.primary else palette.outlineVariant,
                2
            )
        }
        chip.addView(dot)
        return chip
    }

    // ---------------------------------------------------------------------
    // Overview
    // ---------------------------------------------------------------------

    private fun buildOverview(): View {
        val (scroll, root) = pageShell()
        val r = recent ?: return scroll
        val day = selectedDay(r)

        root.addView(heroCard(r))
        root.addView(metricGrid(listOf(
            Metric("平均主睡眠", averageMainSleep(r), "${r.days.count { it.sleepCount > 0 }} 晚有记录"),
            Metric("平均心率", averageHeartRate(r), "${r.days.count { it.heartRateCount > 0 }} 天有采样"),
            Metric("近7天总步数", formatCount(r.days.sumOf { it.steps }), "日均 ${formatCount(averageSteps(r))}"),
            Metric("最近体重", latestWeight(r), "近7天最新记录")
        )))

        root.addView(chartCard(
            "主睡眠趋势",
            "按醒来日期 · 每天最长一段",
            barChart(
                r.days.map { d ->
                    HealthChartPoint(
                        label = weekdayShort(LocalDate.parse(d.date)),
                        value = if (d.sleepCount == 0) null else d.mainSleepMinutes / 60.0,
                        display = if (d.sleepCount == 0) "—" else String.format(Locale.US, "%.1fh", d.mainSleepMinutes / 60.0)
                    )
                },
                palette.primary
            )
        ))

        root.addView(chartCard(
            "平均心率趋势",
            "每日心率采样平均值 · bpm",
            lineChart(
                r.days.map { d ->
                    HealthChartPoint(
                        label = weekdayShort(LocalDate.parse(d.date)),
                        value = d.heartRateAverage,
                        display = d.heartRateAverage?.let { "${it.roundToInt()}" } ?: ""
                    )
                },
                palette.error,
                labelEvery = 1
            )
        ))

        if (day != null) {
            root.addView(selectedDayCard(day))
        }
        root.addView(dailyOverviewCard(r))
        root.addView(warningsCard(r))
        return scroll
    }

    private fun heroCard(r: RecentSevenDaySummary): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = gradientBg(palette.bannerStart, palette.bannerEnd, 26)
            layoutParams = cardParams()
        }
        card.addView(appText("近7天健康概览", 22f, palette.bannerText, bold = true))
        card.addView(appText(
            "${formatDateRange(r)} · ${zoneLabel(r)}",
            12f,
            palette.bannerTextSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        card.addView(appText(
            "只汇总已解包导出文件中的真实记录；没有数据的指标留空，不估算。",
            11.5f,
            palette.bannerTextSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        })
        return card
    }

    private fun buildSleep(): View {
        val (scroll, root) = pageShell()
        val r = recent ?: return scroll
        val day = selectedDay(r) ?: return scroll
        val totalStage = r.sleepSessions.sumOf { (it.deepMinutes ?: 0.0) + (it.lightMinutes ?: 0.0) + (it.remMinutes ?: 0.0) + (it.awakeMinutes ?: 0.0) }
        val deep = r.sleepSessions.sumOf { it.deepMinutes ?: 0.0 }
        val light = r.sleepSessions.sumOf { it.lightMinutes ?: 0.0 }
        val rem = r.sleepSessions.sumOf { it.remMinutes ?: 0.0 }
        val awake = r.sleepSessions.sumOf { it.awakeMinutes ?: 0.0 }

        root.addView(metricGrid(listOf(
            Metric("平均主睡眠", averageMainSleep(r), "${r.days.count { it.sleepCount > 0 }} 晚有记录"),
            Metric("最长主睡眠", longestSleep(r), "7 天内"),
            Metric("深睡占比", percent(deep, totalStage), "所有会话合计"),
            Metric("浅睡占比", percent(light, totalStage), "所有会话合计")
        )))
        if (totalStage > 0) {
            val stageBox = card(palette, 22, 16).apply { layoutParams = cardParams() }
            stageBox.addView(sectionTitle("睡眠阶段分布", R.drawable.ic_bed, palette))
            stageBox.addView(spacer(10))
            stageBox.addView(stageSummaryBar(deep, light, rem, awake))
            stageBox.addView(stageLegend(deep, light, rem, awake).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
            root.addView(stageBox)
        }
        root.addView(chartCard(
            "主睡眠时长",
            "小时 · 每天最长一段",
            barChart(
                r.days.map { d ->
                    HealthChartPoint(
                        label = weekdayShort(LocalDate.parse(d.date)),
                        value = if (d.sleepCount == 0) null else d.mainSleepMinutes / 60.0,
                        display = if (d.sleepCount == 0) "—" else String.format(Locale.US, "%.1fh", d.mainSleepMinutes / 60.0)
                    )
                },
                palette.primary
            )
        ))

        val sessions = sessionsFor(r, day.date)
        val header = sectionTitle("${formatDayDate(LocalDate.parse(day.date))} 睡眠记录", R.drawable.ic_bed, palette).apply {
            setPadding(dp(4), dp(8), dp(4), dp(10))
        }
        root.addView(header)
        if (sessions.isEmpty()) {
            root.addView(emptyCard("当天没有睡眠记录。", "没有睡眠数据时不生成空图表，也不显示估算时长。"))
        } else {
            val main = sessions.maxByOrNull { it.wakeUpSec - it.bedtimeSec }
            sessions.sortedBy { it.bedtimeSec }.forEach { session ->
                root.addView(sleepSessionCard(session, session === main), cardParams())
            }
        }
        root.addView(noteCard("睡眠按醒来日期归档；同一天的多段睡眠全部列出，概览中的“主睡眠”只是当天最长的一段。"))
        return scroll
    }

    private fun buildHeart(): View {
        val (scroll, root) = pageShell()
        val r = recent ?: return scroll
        val day = selectedDay(r) ?: return scroll
        root.addView(metricGrid(listOf(
            Metric("平均心率", day.heartRateAverage?.let { "${it.roundToInt()} bpm" } ?: "—", "当天 ${day.heartRateCount} 个采样"),
            Metric("最低 / 最高", if (day.heartRateMin != null) "${day.heartRateMin.roundToInt()} / ${day.heartRateMax?.roundToInt() ?: "—"}" else "—", "当天范围"),
            Metric("静息心率", day.restingHeartRate?.let { "${it.roundToInt()} bpm" } ?: "—", "来自 resting_heart_rate"),
            Metric("近7天平均", averageHeartRate(r), "按样本加权")
        )))
        if (day.heartRateCount == 0) {
            root.addView(emptyCard("当天没有心率采样。", "心率图表只使用导出中的真实采样，不做补值。"))
        } else {
            root.addView(chartCard(
                "24 小时心率",
                "每小时平均值 · bpm",
                lineChart(
                    day.heartRateHourly.mapIndexed { hour, value ->
                        HealthChartPoint(
                            label = if (hour % 3 == 0) "${hour}时" else "",
                            value = value,
                            display = value?.let { it.roundToInt().toString() } ?: ""
                        )
                    },
                    palette.error,
                    labelEvery = 3
                )
            ))
        }
        root.addView(chartCard(
            "近7天平均心率",
            "每日采样平均 · bpm",
            lineChart(
                r.days.map { d ->
                    HealthChartPoint(
                        label = weekdayShort(LocalDate.parse(d.date)),
                        value = d.heartRateAverage,
                        display = d.heartRateAverage?.let { it.roundToInt().toString() } ?: ""
                    )
                },
                palette.error,
                labelEvery = 1
            )
        ))
        root.addView(noteCard("心率是导出记录中原始采样的统计值，不是医疗诊断；没有采样的小时点会断开，不会填成 0。"))
        return scroll
    }

    private fun buildActivity(): View {
        val (scroll, root) = pageShell()
        val r = recent ?: return scroll
        val day = selectedDay(r) ?: return scroll
        root.addView(metricGrid(listOf(
            Metric("当天步数", formatCount(day.steps), "${day.stepRows} 条分钟样本"),
            Metric("活动距离", String.format(Locale.US, "%.2f km", day.distanceMeters / 1000.0), "来自 steps 样本"),
            Metric("活动热量", "${day.caloriesKcal.roundToInt()} kcal", "来自 steps 样本"),
            Metric("当天运动", "${day.sportsCount} 次", "来自 sport_record.csv")
        )))
        root.addView(chartCard(
            "近7天步数",
            "步 · 按本地日期汇总",
            barChart(
                r.days.map { d ->
                    HealthChartPoint(
                        label = weekdayShort(LocalDate.parse(d.date)),
                        value = if (d.stepRows == 0) null else d.steps.toDouble(),
                        display = if (d.stepRows == 0) "—" else formatCompactCount(d.steps)
                    )
                },
                palette.success
            )
        ))
        if (day.stepRows == 0) {
            root.addView(emptyCard("当天没有步数记录。", "不会把缺失步数显示成 0 步的数据点。"))
        } else {
            root.addView(chartCard(
                "当天小时步数",
                "24 小时步数分布",
                barChart(
                    day.stepsHourly.mapIndexed { hour, steps ->
                        HealthChartPoint(
                            label = if (hour % 3 == 0) "${hour}时" else "",
                            value = steps.toDouble(),
                            display = steps.toString()
                        )
                    },
                    palette.success,
                    showValueLabels = false,
                    labelEvery = 3
                )
            ))
        }
        root.addView(sectionTitle("近7天运动记录", R.drawable.ic_health, palette).apply {
            setPadding(dp(4), dp(8), dp(4), dp(10))
        })
        if (r.sports.isEmpty()) {
            root.addView(emptyCard("最近 7 天没有运动记录。", "步数仍然来自日常步数样本；没有运动文件记录时不会虚构运动项目。"))
        } else {
            r.sports.forEach { root.addView(sportCard(it), cardParams()) }
        }
        root.addView(noteCard("步数按本地日期汇总并优先使用手表 SID；运动明细来自独立的 sport_record.csv，两者不会互相重复相加。"))
        return scroll
    }

    private fun buildBody(): View {
        val (scroll, root) = pageShell()
        val r = recent ?: return scroll
        val day = selectedDay(r) ?: return scroll
        root.addView(metricGrid(listOf(
            Metric("压力均值", day.stressAverage?.let { "${it.roundToInt()}" } ?: "—", if (day.stressCount > 0) "当天最高 ${day.stressMax?.roundToInt() ?: "—"}" else "当日无记录"),
            Metric("血氧", day.spo2Average?.let { "${it.roundToInt()}%" } ?: "—", if (day.spo2Count > 0) "${day.spo2Count} 次记录" else "近7天无记录"),
            Metric("体重", day.weightKg?.let { String.format(Locale.US, "%.1f kg", it) } ?: "—", "当天最新一次"),
            Metric("体温", day.temperatureC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "—", "最近导出无体温字段"),
            Metric("站立时段", "${day.standCount} 段", "来自 valid_stand"),
            Metric("睡眠", if (day.sleepCount > 0) formatMinutes(day.mainSleepMinutes) else "—", if (day.sleepCount > 0) "${day.sleepCount} 段记录" else "当日无记录")
        )))
        if (day.stressCount > 0) {
            root.addView(chartCard(
                "当天压力",
                "每小时平均",
                lineChart(
                    day.stressHourly.mapIndexed { hour, value ->
                        HealthChartPoint(
                            label = if (hour % 3 == 0) "${hour}时" else "",
                            value = value,
                            display = value?.let { it.roundToInt().toString() } ?: ""
                        )
                    },
                    palette.secondary,
                    labelEvery = 3
                )
            ))
        }
        root.addView(bodyTable(r))
        root.addView(noteCard("血氧、体温、体重、压力只展示导出中实际存在的记录；没有数据的字段显示 —，不生成猜测值。"))
        return scroll
    }

    private fun selectedDayCard(day: RecentDaySummary, r: RecentSevenDaySummary? = recent): View {
        val box = card(palette, 24, 16).apply { layoutParams = cardParams() }
        val title = "${formatDayDate(LocalDate.parse(day.date))} · 当日概况"
        box.addView(sectionTitle(title, R.drawable.ic_health, palette))
        box.addView(spacer(6))
        box.addView(rowLine("主睡眠", if (day.sleepCount > 0) formatMinutes(day.mainSleepMinutes) else "—"))
        box.addView(divider(palette))
        box.addView(rowLine("步数", if (day.stepRows > 0) "${formatCount(day.steps)} 步" else "—"))
        box.addView(divider(palette))
        box.addView(rowLine("平均心率", day.heartRateAverage?.let { "${it.roundToInt()} bpm" } ?: "—"))
        box.addView(divider(palette))
        box.addView(rowLine("压力均值", day.stressAverage?.let { it.roundToInt().toString() } ?: "—"))
        return box
    }

    private fun dailyOverviewCard(r: RecentSevenDaySummary): View {
        val box = card(palette, 24, 16).apply { layoutParams = cardParams() }
        box.addView(sectionTitle("每日概览", R.drawable.ic_layers, palette))
        box.addView(spacer(6))
        r.days.forEachIndexed { index, d ->
            if (index > 0) box.addView(divider(palette))
            val date = LocalDate.parse(d.date)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            row.addView(appText(date.format(DateTimeFormatter.ofPattern("MM/dd")), 12f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            row.addView(appText(formatStepCompact(d), 11.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(appText(formatSleepCompact(d), 11.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(appText(d.heartRateAverage?.let { "${it.roundToInt()}" } ?: "—", 11.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            box.addView(row)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        header.addView(labelFixed("日期", 48f))
        header.addView(labelWeight("步数", 1f))
        header.addView(labelWeight("主睡眠", 1f))
        header.addView(labelFixed("心率", 42f))
        box.addView(divider(palette))
        box.addView(header)
        return box
    }

    private fun bodyTable(r: RecentSevenDaySummary): View {
        val box = card(palette, 24, 16).apply { layoutParams = cardParams() }
        box.addView(sectionTitle("近7天身体指标", R.drawable.ic_health, palette))
        box.addView(spacer(4))
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
        }
        header.addView(fixedHeader("日期", 44))
        header.addView(weightHeader("压力"))
        header.addView(weightHeader("血氧"))
        header.addView(weightHeader("体重"))
        header.addView(weightHeader("体温"))
        box.addView(header)
        for (d in r.days) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
            }
            row.addView(appText(LocalDate.parse(d.date).format(DateTimeFormatter.ofPattern("MM/dd")), 11f, palette.textPrimary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            row.addView(appText(d.stressAverage?.let { it.roundToInt().toString() } ?: "—", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(appText(d.spo2Average?.let { "${it.roundToInt()}%" } ?: "—", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(appText(d.weightKg?.let { String.format(Locale.US, "%.1f", it) } ?: "—", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(appText(d.temperatureC?.let { String.format(Locale.US, "%.1f", it) } ?: "—", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            box.addView(row)
        }
        return box
    }

    private fun fixedHeader(text: String, widthDp: Int): TextView =
        appText(text, 10.5f, palette.textSecondary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    private fun weightHeader(text: String): TextView =
        appText(text, 10.5f, palette.textSecondary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

    private fun labelFixed(text: String, widthDp: Float): TextView =
        appText(text, 10.5f, palette.textSecondary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(widthDp.toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    private fun labelWeight(text: String, weight: Float): TextView =
        appText(text, 10.5f, palette.textSecondary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        }

    private fun formatStepCompact(d: RecentDaySummary): String =
        if (d.stepRows == 0) "—" else formatCompactCount(d.steps)

    private fun formatSleepCompact(d: RecentDaySummary): String =
        if (d.sleepCount == 0) "—" else String.format(Locale.US, "%.1fh", d.mainSleepMinutes / 60.0)

    private fun selectedDay(r: RecentSevenDaySummary): RecentDaySummary? =
        r.days.getOrNull(selectedDayIndex)

    private fun sessionsFor(r: RecentSevenDaySummary, date: String): List<RecentSleepSession> {
        val zone = ZoneId.of(r.zoneId)
        return r.sleepSessions.filter {
            Instant.ofEpochSecond(it.wakeUpSec).atZone(zone).toLocalDate().toString() == date
        }
    }

    private fun sleepSessionCard(session: RecentSleepSession, main: Boolean): View {
        val box = card(palette, 22, 16).apply {
            layoutParams = cardParams()
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(appText(
            if (main) "主睡眠" else "睡眠记录",
            14f,
            palette.textPrimary,
            medium = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (main) top.addView(chip("当天最长", palette.primaryContainer, palette.onPrimaryContainer))
        box.addView(top)
        box.addView(appText(
            "${formatTimeWithOffset(session.bedtimeSec, session.timezoneQuarters)} → " +
                "${formatTimeWithOffset(session.wakeUpSec, session.timezoneQuarters)}",
            12f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        val total = ((session.wakeUpSec - session.bedtimeSec).coerceAtLeast(0) / 60).toInt()
        box.addView(appText(formatMinutes(total), 18f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        val stageTotal = (session.deepMinutes ?: 0.0) + (session.lightMinutes ?: 0.0) +
            (session.remMinutes ?: 0.0) + (session.awakeMinutes ?: 0.0)
        if (stageTotal > 0) {
            box.addView(stageSummaryBar(
                session.deepMinutes ?: 0.0,
                session.lightMinutes ?: 0.0,
                session.remMinutes ?: 0.0,
                session.awakeMinutes ?: 0.0
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(10)
                ).apply { topMargin = dp(10) }
            })
            box.addView(stageLegend(
                session.deepMinutes ?: 0.0,
                session.lightMinutes ?: 0.0,
                session.remMinutes ?: 0.0,
                session.awakeMinutes ?: 0.0
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
        } else {
            box.addView(appText("这条记录没有睡眠阶段明细。", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        session.sleepScore?.let { score ->
            box.addView(appText("睡眠评分 ${score.roundToInt()}（导出原值）", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        session.avgHeartRate?.let { hr ->
            box.addView(appText("平均心率 ${hr.roundToInt()} bpm（导出原值）", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        return box
    }

    private fun sportCard(session: RecentSportSession): View {
        val box = card(palette, 22, 16).apply { layoutParams = cardParams() }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(appText(session.title, 14f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(chip(formatSportDate(session.startSec), palette.successContainer, palette.onSuccessContainer))
        box.addView(top)
        box.addView(appText(
            "${formatTimeWithOffset(session.startSec, session.timezoneQuarters)} → " +
                "${formatTimeWithOffset(session.endSec, session.timezoneQuarters)}",
            12f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        val details = listOfNotNull(
            session.durationSec.takeIf { it > 0 }?.let { "时长 ${formatSeconds(it)}" },
            session.distanceMeters.takeIf { it > 0 }?.let { String.format(Locale.US, "距离 %.2f km", it / 1000.0) },
            session.caloriesKcal.takeIf { it > 0 }?.let { "热量 ${it.roundToInt()} kcal" },
            session.avgHeartRate?.let { "平均心率 ${it.roundToInt()} bpm" },
            session.maxHeartRate?.let { "最高心率 ${it.roundToInt()} bpm" },
            session.steps.takeIf { it > 0 }?.let { "步数 ${formatCount(it)}" }
        )
        if (details.isNotEmpty()) {
            box.addView(appText(details.joinToString(" · "), 11.5f, palette.textSecondary, lineSpacing = 1.3f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        return box
    }

    private fun stageSummaryBar(deep: Double, light: Double, rem: Double, awake: Double): View {
        val total = deep + light + rem + awake
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg(palette.surfaceContainerHigh, 5)
            clipToOutline = true
        }
        if (total <= 0.0) {
            bar.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(10), 1f)
                background = roundedBg(palette.outlineVariant, 5)
            })
            return bar
        }
        val segments = listOf(
            deep to palette.stageDeep,
            light to palette.stageLight,
            rem to palette.stageRem,
            awake to palette.stageAwake
        )
        for ((minutes, color) in segments) {
            if (minutes <= 0.0) continue
            bar.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(10), minutes.toFloat())
                background = roundedBg(color, 5)
            })
        }
        return bar
    }

    private fun stageLegend(deep: Double, light: Double, rem: Double, awake: Double): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val entries = listOf(
            "深睡" to (deep to palette.stageDeep),
            "浅睡" to (light to palette.stageLight),
            "REM" to (rem to palette.stageRem),
            "清醒" to (awake to palette.stageAwake)
        )
        for ((label, pair) in entries) {
            val (minutes, color) = pair
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            top.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    topMargin = dp(2)
                }
                background = roundedBg(color, 4)
            })
            top.addView(appText(label, 10.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(5) }
            })
            item.addView(top)
            item.addView(appText(formatMinutes(minutes.toInt()), 11.5f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
            row.addView(item)
        }
        return row
    }

    private fun chartCard(title: String, subtitle: String, chart: View): View {
        val box = card(palette, 24, 16).apply { layoutParams = cardParams() }
        box.addView(appText(title, 16f, palette.textPrimary, medium = true))
        box.addView(appText(subtitle, 11.5f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        box.addView(chart, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(186)
        ).apply { topMargin = dp(8) })
        return box
    }

    private fun barChart(
        points: List<HealthChartPoint>,
        color: Int,
        showValueLabels: Boolean = true,
        labelEvery: Int = 1
    ): View = HealthBarChartView(
        this,
        points,
        color,
        withAlpha(palette.outlineVariant, 0x55),
        palette.textSecondary,
        showValueLabels,
        labelEvery
    )

    private fun lineChart(
        points: List<HealthChartPoint>,
        color: Int,
        labelEvery: Int = 1
    ): View = HealthLineChartView(
        this,
        points,
        color,
        palette.outlineVariant,
        palette.textSecondary,
        labelEvery = labelEvery
    )

    private fun metricGrid(items: List<Metric>): LinearLayout {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        var index = 0
        while (index < items.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            for (col in 0..1) {
                if (index + col >= items.size) {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                } else {
                    row.addView(metricTile(items[index + col], col))
                }
            }
            grid.addView(row)
            index += 2
        }
        return grid
    }

    private fun metricTile(metric: Metric, column: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = roundedBg(palette.surfaceContainer, 18)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = if (column == 0) 0 else dp(4)
                marginEnd = if (column == 0) dp(4) else 0
            }
            addView(appText(metric.label, 11f, palette.textSecondary, medium = true))
            addView(appText(metric.value, 18f, palette.textPrimary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            })
            addView(appText(metric.caption, 10.5f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
        }

    private fun rowLine(label: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(11), 0, dp(11))
            addView(appText(label, 13f, palette.textPrimary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(appText(value, 13f, palette.textSecondary, medium = true))
        }

    private fun emptyCard(title: String, text: String): View =
        card(palette, 22, 16, palette.surfaceContainer).apply {
            layoutParams = cardParams()
            addView(appText(title, 13f, palette.textPrimary, medium = true))
            addView(appText(text, 11.5f, palette.textSecondary, lineSpacing = 1.3f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            })
        }

    private fun noteCard(text: String): View =
        card(palette, 20, 14, palette.primaryContainer).apply {
            layoutParams = cardParams()
            addView(appText(text, 11.5f, palette.onPrimaryContainer, lineSpacing = 1.3f))
        }

    private fun warningsCard(r: RecentSevenDaySummary): View {
        val box = card(palette, 22, 16, palette.warningContainer).apply { layoutParams = cardParams() }
        box.addView(appText("读取说明", 14f, palette.onWarningContainer, medium = true))
        r.warnings.forEach { warning ->
            box.addView(appText("• $warning", 11f, palette.onWarningContainer, lineSpacing = 1.25f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            })
        }
        return box
    }

    // ---------------------------------------------------------------------
    // Formatting and metrics
    // ---------------------------------------------------------------------

    private fun averageMainSleep(r: RecentSevenDaySummary): String {
        val days = r.days.filter { it.sleepCount > 0 && it.mainSleepMinutes > 0 }
        if (days.isEmpty()) return "—"
        val avg = days.sumOf { it.mainSleepMinutes } / days.size.toDouble()
        return formatHoursDecimal(avg / 60.0)
    }

    private fun longestSleep(r: RecentSevenDaySummary): String {
        val minutes = r.days.filter { it.sleepCount > 0 }.maxOfOrNull { it.mainSleepMinutes } ?: 0
        return if (minutes > 0) formatMinutes(minutes) else "—"
    }

    private fun averageHeartRate(r: RecentSevenDaySummary): String {
        val totalSamples = r.days.sumOf { it.heartRateCount }
        if (totalSamples == 0) return "—"
        val weighted = r.days.sumOf { (it.heartRateAverage ?: 0.0) * it.heartRateCount }
        return "${(weighted / totalSamples).roundToInt()} bpm"
    }

    private fun averageSteps(r: RecentSevenDaySummary): Int {
        val daysWith = r.days.filter { it.stepRows > 0 }
        if (daysWith.isEmpty()) return 0
        return daysWith.sumOf { it.steps } / daysWith.size
    }

    private fun latestWeight(r: RecentSevenDaySummary): String {
        val pair = r.days.filter { it.weightKg != null }.maxByOrNull { it.date } ?: return "—"
        return String.format(Locale.US, "%.1f kg", pair.weightKg!!)
    }

    private fun percent(part: Double, total: Double): String =
        if (total <= 0) "—" else "${(part / total * 100).roundToInt()}%"

    private fun formatDateRange(r: RecentSevenDaySummary): String {
        val from = LocalDate.parse(r.fromDate)
        val to = LocalDate.parse(r.toDate)
        return "${from.format(DateTimeFormatter.ofPattern("M月d日"))} - ${to.format(DateTimeFormatter.ofPattern("M月d日"))}"
    }

    private fun zoneLabel(r: RecentSevenDaySummary): String =
        "${r.zoneId.replace('_', ' ')}（近7个完整数据日）"

    private fun formatDayDate(date: LocalDate): String =
        date.format(DateTimeFormatter.ofPattern("M月d日")) + " " + weekdayShort(date)

    private fun weekdayShort(date: LocalDate): String = when (date.dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }

    private fun formatSportDate(epochSec: Long): String =
        Instant.ofEpochSecond(epochSec)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))

    private fun formatTimeWithOffset(epochSec: Long, quarters: Int): String {
        val offset = runCatching { ZoneOffset.ofTotalSeconds(quarters * 15 * 60) }
            .getOrElse { ZoneOffset.ofHours(8) }
        return Instant.ofEpochSecond(epochSec).atOffset(offset)
            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }

    private fun formatMinutes(minutes: Int): String {
        if (minutes <= 0) return "—"
        val hours = minutes / 60
        val rem = minutes % 60
        return if (hours > 0) "${hours}小时${rem}分钟" else "${rem}分钟"
    }

    private fun formatHoursDecimal(hours: Double): String =
        if (hours >= 10) String.format(Locale.US, "%.1f 小时", hours)
        else String.format(Locale.US, "%.1f 小时", hours)

    private fun formatSeconds(seconds: Long): String {
        val m = seconds / 60
        val h = m / 60
        return if (h > 0) "${h}小时${m % 60}分钟" else "${m}分钟"
    }

    private fun formatCount(value: Long): String =
        String.format(Locale.US, "%,d", value)

    private fun formatCount(value: Int): String = formatCount(value.toLong())

    private fun formatCompactCount(value: Int): String =
        if (value >= 10_000) String.format(Locale.US, "%.1fk", value / 1000.0)
        else formatCount(value)

    private fun formatCardParams(): LinearLayout.LayoutParams = cardParams()

    private fun cardParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    private data class Metric(val label: String, val value: String, val caption: String)

    companion object {
        private const val TAB_OVERVIEW = 0
        private const val TAB_SLEEP = 1
        private const val TAB_HEART = 2
        private const val TAB_ACTIVITY = 3
        private const val TAB_BODY = 4
    }
}
