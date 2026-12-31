package com.misleep.bridge

import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import com.misleep.bridge.data.SyncHistoryEntry
import com.misleep.bridge.data.SyncHistoryStore
import com.misleep.bridge.ble.BleHeartRateManager
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalRoutePoint
import com.misleep.bridge.data.local.LocalSources
import com.misleep.bridge.data.local.LocalTrackConfig
import com.misleep.bridge.data.local.LocalTrackCalibration
import com.misleep.bridge.data.local.LocalWorkout
import com.misleep.bridge.heart.HeartRateLiveMonitor
import com.misleep.bridge.heart.HeartRateSyncScheduler
import com.misleep.bridge.health.AllHealthFormatter
import com.misleep.bridge.health.AllHealthPermissions
import com.misleep.bridge.health.AllHealthType
import com.misleep.bridge.health.HealthConnectAllHealthInspector
import com.misleep.bridge.health.HealthConnectLocalWriter
import com.misleep.bridge.health.HealthConnectSleepInspector
import com.misleep.bridge.importer.XiaomiImportSummary
import com.misleep.bridge.importer.XiaomiImportSummaryStore
import com.misleep.bridge.importer.XiaomiRecentDetailsStore
import com.misleep.bridge.importer.XiaomiExportHeartRateImporter
import com.misleep.bridge.importer.XiaomiKeyStat
import com.misleep.bridge.importer.XiaomiSleepSession
import com.misleep.bridge.integration.AllHealthSyncRunner
import com.misleep.bridge.integration.IntegrationTestRunner
import com.misleep.bridge.integration.XiaomiHeartRateSyncRunner
import com.misleep.bridge.integration.XiaomiSleepSyncRunner
import com.misleep.bridge.integration.XiaomiWorkoutSyncRunner
import com.misleep.bridge.xiaomilogin.CookieSessionManager
import com.misleep.bridge.ui.Palette
import com.misleep.bridge.ui.GlassDock
import com.misleep.bridge.ui.HealthChartPoint
import com.misleep.bridge.ui.HealthLineChartView
import com.misleep.bridge.ui.LiveIslandView
import com.misleep.bridge.ui.LiveNotification
import com.misleep.bridge.ui.Motion
import com.misleep.bridge.ui.RoutePreviewView
import com.misleep.bridge.track.ManualCalibrationInput
import com.misleep.bridge.track.TrackAutoMatcher
import com.misleep.bridge.track.TrackCalibrationEngine
import com.misleep.bridge.ui.appText
import com.misleep.bridge.ui.card
import com.misleep.bridge.ui.chip
import com.misleep.bridge.ui.divider
import com.misleep.bridge.ui.dp
import com.misleep.bridge.ui.gradientBg
import com.misleep.bridge.ui.iconButton
import com.misleep.bridge.ui.iconView
import com.misleep.bridge.ui.pillButton
import com.misleep.bridge.ui.rippleBg
import com.misleep.bridge.ui.roundedBg
import com.misleep.bridge.ui.sectionTitle
import com.misleep.bridge.ui.spacer
import com.misleep.bridge.ui.statCell
import com.misleep.bridge.ui.topRoundedBg
import com.misleep.bridge.ui.withAlpha
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        private const val TAG = "MiSleepUI"
        private const val REQUEST_CODE = 8101
        private const val PREFS = "misleep_ui"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_CONFIRM_SYNC = "confirm_before_sync"
        private const val KEY_TAB = "selected_tab"
        private const val KEY_NAV_VERSION = "nav_version"
        private const val KEY_HR_POLLING = "heart_rate_foreground_polling"
        private const val KEY_BACKGROUND_HR = "heart_rate_background_job"
        private const val REQUEST_CODE_EXPORT = 8102
        private const val REQUEST_CODE_RESTORE = 8103
        private const val REQUEST_CODE_NOTIFICATION = 8104
        private const val REQUEST_CODE_BLE = 8105
        private const val REQUEST_CODE_ROUTE = 8106
        private const val MAX_XIAOMI_SLEEP_CARDS = 12
        private const val MAX_XIAOMI_KEY_CARDS = 8
        private const val WRITE_SLEEP = "android.permission.health.WRITE_SLEEP"
        private const val READ_SLEEP = "android.permission.health.READ_SLEEP"
        private val ALL_PERMISSIONS = AllHealthPermissions.required
        private val SLEEP_PERMISSIONS = AllHealthPermissions.sleepOnly
    }

    private enum class PendingAction { NONE, RUN_SYNC, MANAGE_PERMISSIONS, FULL_DIAGNOSTIC, WRITE_WORKOUTS }

    private data class NavItem(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
        val indicator: View
    )

    private lateinit var prefs: SharedPreferences
    private lateinit var palette: Palette
    private lateinit var historyStore: SyncHistoryStore
    private lateinit var contentContainer: FrameLayout
    private lateinit var dock: GlassDock
    private lateinit var liveIsland: LiveIslandView
    private lateinit var liveNotification: LiveNotification
    private lateinit var snackbar: TextView

    private var currentTab = 0
    private var pendingAction = PendingAction.NONE
    private var pendingPermissions: Set<String> = ALL_PERMISSIONS
    private var syncInProgress = false
    private var diagnosticInProgress = false
    private var runningDialog: AlertDialog? = null
    private var sleepListContainer: LinearLayout? = null
    private var snackbarHideRunnable: Runnable? = null
    private var heartRateMonitor: HeartRateLiveMonitor? = null
    private var heartRatePolling = false
    private var heartRateSyncInProgress = false
    private var workoutSyncInProgress = false
    private var allSyncInProgress = false
    private var liveIslandTab = 1
    private var heartRateValueText: TextView? = null
    private var heartRateMetaText: TextView? = null
    private var heartRateStatusText: TextView? = null
    private var heartRateChartContainer: LinearLayout? = null
    private var lastHeartRateBpm: Int? = null
    private val dockBackdropHandler = Handler(Looper.getMainLooper())
    private var dockBackdropRunnable: Runnable? = null
    private var dockBackdropBitmap: Bitmap? = null
    private var activityResumed = false
    private var pendingExportJson: String? = null
    private var bleManager: BleHeartRateManager? = null
    private var bleStatusText: TextView? = null
    private var bleScanStatus: TextView? = null
    private var bleScanList: LinearLayout? = null
    private var bleDevices: List<BleHeartRateManager.DeviceInfo> = emptyList()
    private var bleDialog: AlertDialog? = null
    private var bleConnected = false
    private var zipHeartRateImportRunning = false
    private var heartRateChartExpanded = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        applyFirstLaunchTheme()
        palette = Palette(this)
        historyStore = SyncHistoryStore(this)
        applySystemBars()

        val root = FrameLayout(this).apply {
            setBackgroundColor(palette.background)
            fitsSystemWindows = true
        }

        contentContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(contentContainer)

        dock = buildBottomNav()
        root.addView(
            dock,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(76)
            ).apply {
                gravity = Gravity.BOTTOM
                leftMargin = dp(12)
                rightMargin = dp(12)
                bottomMargin = dp(10)
            }
        )

        val inverseBg = if (palette.isNight) Color.parseColor("#E6E0E9") else Color.parseColor("#322F35")
        val inverseFg = if (palette.isNight) Color.parseColor("#322F35") else Color.parseColor("#F5EFF7")
        snackbar = appText("", 13f, inverseFg).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = roundedBg(inverseBg, 16)
            visibility = View.GONE
        }
        root.addView(
            snackbar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(96)
                leftMargin = dp(20)
                rightMargin = dp(20)
            }
        )

        liveIsland = LiveIslandView(this, palette) {
            if (currentTab != liveIslandTab) selectTab(liveIslandTab)
        }
        liveNotification = LiveNotification(this)
        liveIsland.onShown = { title, detail, tone, autoHide ->
            val tab = when {
                title.contains("运动") -> 2
                title.contains("心率") -> 1
                title.contains("备份") || title.contains("恢复") -> 3
                title.contains("同步") || title.contains("导入") -> 3
                else -> currentTab
            }
            liveIslandTab = tab
            liveNotification.update(
                title = title,
                detail = detail.ifBlank { title },
                ongoing = autoHide == null,
                tab = tab,
                error = tone == palette.error
            )
        }
        liveIsland.onHidden = { liveNotification.cancel() }
        root.addView(
            liveIsland,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
        )

        setContentView(root)
        migrateTabIfNeeded()
        heartRatePolling = prefs.getBoolean(KEY_HR_POLLING, false)
        currentTab = prefs.getInt(KEY_TAB, 0).coerceIn(0, 4)
        openTabFromIntent(intent)
        selectTab(currentTab, save = false)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (openTabFromIntent(intent)) {
            selectTab(currentTab, save = false)
        }
    }

    private fun openTabFromIntent(intent: Intent?): Boolean {
        val requested = intent?.getIntExtra(LiveNotification.EXTRA_TAB, -1) ?: -1
        if (requested in 0..4) {
            currentTab = requested
            intent?.removeExtra(LiveNotification.EXTRA_TAB)
            return true
        }
        return false
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (liveNotification.canPost()) return
        requestPermissions(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_CODE_NOTIFICATION
        )
    }

    private fun migrateTabIfNeeded() {
        if (prefs.getInt(KEY_NAV_VERSION, 0) >= 2) return
        val old = prefs.getInt(KEY_TAB, 0)
        val mapped = when (old) {
            0 -> 0
            1 -> 1
            2 -> 3
            3 -> 4
            else -> 0
        }
        prefs.edit().putInt(KEY_TAB, mapped).putInt(KEY_NAV_VERSION, 2).apply()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (heartRatePolling) startHeartRateMonitor()
        scheduleDockBackdrop()
    }

    override fun onPause() {
        activityResumed = false
        stopHeartRateMonitor()
        if (!isAnySyncRunning()) {
            liveIsland.hide()
        }
        super.onPause()
    }

    private fun isAnySyncRunning(): Boolean =
        allSyncInProgress || heartRateSyncInProgress || workoutSyncInProgress ||
            zipHeartRateImportRunning

    override fun onDestroy() {
        bleDialog?.dismiss()
        bleDialog = null
        bleManager?.release()
        bleManager = null
        heartRateMonitor?.stop()
        heartRateMonitor = null
        dockBackdropHandler.removeCallbacksAndMessages(null)
        dockBackdropRunnable = null
        dock.clearBackdrop()
        dockBackdropBitmap = null
        super.onDestroy()
    }

    private fun startHeartRateMonitor() {
        if (!heartRatePolling || !activityResumed) return
        if (heartRateMonitor != null) return
        val monitor = HeartRateLiveMonitor(this, object : HeartRateLiveMonitor.Listener {
            override fun onPollingState(message: String) {
                heartRateStatusText?.text = message
                liveIsland.show("心率监测", message, palette.primary)
            }

            override fun onPollingResult(result: XiaomiHeartRateSyncRunner.Result) {
                applyHeartRateResult(result)
            }

            override fun onPollingError(message: String) {
                heartRateStatusText?.text = message
                liveIsland.show("心率同步异常", message, palette.error, autoHideAfterMs = 6000L)
            }
        })
        heartRateMonitor = monitor
        monitor.start()
        liveIsland.show("心率监测", "前台每分钟轮询", palette.primary)
    }

    private fun stopHeartRateMonitor() {
        heartRateMonitor?.stop()
        heartRateMonitor = null
    }

    private fun scheduleDockBackdrop(delayMs: Long = 120L) {
        if (Build.VERSION.SDK_INT < 31 || Motion.reducedMotion(this)) return
        dockBackdropRunnable?.let { dockBackdropHandler.removeCallbacks(it) }
        val runnable = Runnable {
            dockBackdropRunnable = null
            captureDockBackdrop()
        }
        dockBackdropRunnable = runnable
        dockBackdropHandler.postDelayed(runnable, delayMs)
    }

    private fun captureDockBackdrop() {
        if (Build.VERSION.SDK_INT < 31) return
        val width = contentContainer.width
        val height = dock.height
        val top = dock.top
        if (width <= 0 || height <= 0 || top < 0) return
        // Reuse one bitmap across scroll/tab updates: allocating a full-width
        // bitmap on every scroll settle caused GC churn and dropped frames.
        val existing = dockBackdropBitmap
        val bitmap = if (existing != null && !existing.isRecycled &&
            existing.width == width && existing.height == height
        ) {
            existing
        } else {
            val fresh = runCatching {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            }.getOrNull() ?: return
            if (existing != null && !existing.isRecycled) runCatching { existing.recycle() }
            dockBackdropBitmap = fresh
            fresh
        }
        val drawn = runCatching {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            canvas.save()
            canvas.translate(0f, -top.toFloat())
            contentContainer.draw(canvas)
            canvas.restore()
            true
        }.getOrDefault(false)
        if (drawn) dock.setBackdrop(bitmap)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_EXPORT && resultCode == RESULT_OK) {
            val uri = data?.data
            val json = pendingExportJson
            if (uri == null || json == null) {
                showSnackbar("导出未完成：没有可写入的数据", true)
                return
            }
            Thread {
                val ok = runCatching {
                    contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("无法打开目标文件")
                }.isSuccess
                uiThread {
                    pendingExportJson = null
                    showSnackbar(if (ok) "本地备份已导出" else "导出写入失败", !ok)
                }
            }.start()
        }
        if (requestCode == REQUEST_CODE_RESTORE && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri == null) {
                showSnackbar("恢复未完成：没有选择备份文件", true)
                return
            }
            liveIsland.show("正在恢复备份", "读取 JSON 并合并到本地主库", palette.primary)
            Thread {
                val text = runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
                val result = if (text == null) {
                    LocalHealthRepository.RestoreResult(false, "无法读取备份文件")
                } else {
                    LocalHealthRepository(applicationContext).restoreFromJson(text)
                }
                uiThread {
                    liveIsland.show(
                        if (result.success) "备份已恢复" else "恢复失败",
                        result.message,
                        if (result.success) palette.success else palette.error,
                        autoHideAfterMs = 6000L
                    )
                    showSnackbar(result.message, !result.success)
                    if (result.success && currentTab == 3) selectTab(3, save = false)
                }
            }.start()
        }
    }

    // ---------------------------------------------------------------------
    // Theme / window shell
    // ---------------------------------------------------------------------

    private fun applyFirstLaunchTheme() {
        if (prefs.contains(KEY_THEME_MODE)) return
        // The product default is the light white/light-purple theme. The
        // Settings page still offers follow-system and dark choices.
        prefs.edit().putInt(KEY_THEME_MODE, 1).apply()
        if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(UiModeManager::class.java)
                .setApplicationNightMode(UiModeManager.MODE_NIGHT_NO)
            val currentlyNight = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            if (currentlyNight) {
                window.decorView.postDelayed({
                    if (!isFinishing && !isDestroyed) recreate()
                }, 450)
            }
        }
    }

    private fun applySystemBars() {
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.surface
        var flags = window.decorView.systemUiVisibility
        flags = if (palette.isNight) {
            flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        } else {
            flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (Build.VERSION.SDK_INT >= 27) {
            flags = if (palette.isNight) {
                flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            } else {
                flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
        window.decorView.systemUiVisibility = flags
    }

    private fun buildBottomNav(): GlassDock {
        val labels = listOf("首页", "健康", "运动", "数据", "我的")
        val icons = listOf(
            R.drawable.ic_home,
            R.drawable.ic_health,
            R.drawable.ic_run,
            R.drawable.ic_layers,
            R.drawable.ic_settings
        )
        return GlassDock(this, palette, labels, icons) { index ->
            selectTab(index)
        }
    }

    private fun selectTab(index: Int, save: Boolean = true) {
        val tab = index.coerceIn(0, 4)
        currentTab = tab
        if (save) prefs.edit().putInt(KEY_TAB, tab).apply()
        sleepListContainer = null
        dock.setSelected(tab, true)
        // Drop the old snapshot immediately so the Dock cannot show the
        // previous page's blurred content during the fade-in (ghosting).
        dock.clearBackdrop()

        val page: View = try {
            when (tab) {
                0 -> buildHomePage()
                1 -> buildHealthDataPage()
                2 -> buildWorkoutsPage()
                3 -> buildHistoryPage()
                else -> buildSettingsPage()
            }
        } catch (t: Throwable) {
            // A broken page must not take the whole Activity down. Keep the
            // Dock usable and offer a retry instead of a blank screen.
            Log.e(TAG, "build page $tab failed", t)
            buildPageErrorPage(tab, t)
        }
        contentContainer.removeAllViews()
        contentContainer.addView(page, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        Motion.fadeIn(page, this, 220L, dp(8).toFloat())
        if (page is ScrollView) {
            page.setOnScrollChangeListener { _, _, _, _, _ -> scheduleDockBackdrop() }
        }
        // Capture after the 220 ms fade-in so the snapshot is not taken from
        // a translated (mid-animation) page.
        scheduleDockBackdrop(280L)
        // Foreground heart-rate polling is tied to the Activity lifecycle, not
        // to one tab, so switching pages never interrupts it.
        if (activityResumed && heartRatePolling) startHeartRateMonitor()
    }

    private fun buildPageErrorPage(tab: Int, error: Throwable): View {
        val (scroll, root) = pageShell()
        root.addView(pageHeader("页面加载失败", "其他页面仍可使用"))
        val errorCard = card(palette, 24, 18)
        errorCard.addView(appText("无法显示该页面", 16f, palette.textPrimary, medium = true))
        errorCard.addView(appText(
            "${error.javaClass.simpleName}: ${error.message ?: "未知错误"}",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        errorCard.addView(compactPill("重试", palette.primary, palette.onPrimary) {
            selectTab(tab, save = false)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })
        addCard(root, errorCard)
        return scroll
    }

    private fun pageShell(): Pair<ScrollView, LinearLayout> {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(122))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(root)
        }
        return scroll to root
    }

    private fun addCard(parent: LinearLayout, view: View, bottomMarginDp: Int = 16) {
        parent.addView(
            view,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(bottomMarginDp) }
        )
    }

    private fun pageHeader(
        title: String,
        subtitle: String,
        actionIcon: Int? = null,
        actionDescription: String = "",
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(20))
        }
        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textColumn.addView(appText(title, 26f, palette.textPrimary, bold = true))
        textColumn.addView(appText(subtitle, 13f, palette.textSecondary, lineSpacing = 1.25f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        row.addView(textColumn)
        if (actionIcon != null && onAction != null) {
            row.addView(iconButton(
                actionIcon,
                40,
                palette.textPrimary,
                palette,
                actionDescription,
                onAction
            ))
        }
        return row
    }

    // ---------------------------------------------------------------------
    // Home
    // ---------------------------------------------------------------------

    private fun buildHomePage(): View {
        val (scroll, root) = pageShell()
        root.addView(buildHomeHeader())
        root.addView(buildBanner())
        val entries = historyStore.entries()
        addCard(root, buildRecentSyncCard(entries.firstOrNull()))

        addCard(root, buildDataSourceCard())

        val sync = pillButton(
            when {
                allSyncInProgress -> "正在同步云端数据…"
                syncInProgress -> "正在验证…"
                else -> "同步小米云端数据"
            },
            R.drawable.ic_sync,
            palette.primary,
            palette.onPrimary,
            palette,
            onClick = { confirmCloudSyncAll() }
        )
        sync.isEnabled = !syncInProgress && !allSyncInProgress
        if (syncInProgress || allSyncInProgress) sync.alpha = 0.6f
        root.addView(
            sync,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(56)
            ).apply { bottomMargin = dp(12) }
        )
        val testSync = compactPill(
            "运行 TEST 数据验证（模拟，验证后清理）",
            palette.surfaceContainerHigh,
            palette.textPrimary
        ) { onSyncNow() }
        root.addView(
            testSync,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        )

        addCard(root, buildHistoryShortcut())
        addCard(root, buildImportShortcut())
        addCard(root, buildXiaomiAuthShortcut())
        root.addView(appText(
            "小米云端心率/运动与历史导出均保存在本地主库；Health Connect 写入需在“健康”或“运动”页手动确认。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.35f
        ).apply {
            setPadding(dp(4), 0, dp(4), dp(8))
        })

        root.addView(appText(
            "最近同步记录",
            16f,
            palette.textPrimary,
            medium = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(10)
            }
        })

        if (entries.isEmpty()) {
            val empty = card(palette, 20, 16, palette.surfaceContainer)
            empty.addView(appText("暂无同步记录。可在“健康”或“运动”页同步小米云端数据，或先导入小米导出。", 13f, palette.textSecondary, lineSpacing = 1.3f))
            addCard(root, empty)
        } else {
            entries.take(3).forEach { entry ->
                addCard(root, buildCompactHistoryRow(entry), 10)
            }
        }
        return scroll
    }

    private fun buildHomeHeader(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(18))
        }
        val logo = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
            background = roundedBg(palette.primaryContainer, 16)
        }
        logo.addView(
            iconView(R.drawable.ic_moon, 30, palette.primary),
            FrameLayout.LayoutParams(dp(30), dp(30)).apply { gravity = Gravity.CENTER }
        )
        row.addView(logo)

        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        }
        textColumn.addView(appText("MiSleep Bridge", 22f, palette.textPrimary, bold = true))
        textColumn.addView(appText("桥接小米健康数据与 Health Connect", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        row.addView(textColumn)
        row.addView(iconButton(
            R.drawable.ic_settings,
            44,
            palette.textPrimary,
            palette,
            "打开设置"
        ) { selectTab(4) })
        return row
    }

    private fun buildBanner(): FrameLayout {
        val sdk = sdkAvailable()
        val granted = hasPermissions()
        val title: String
        val subtitle: String
        val caption: String
        val iconRes: Int
        val circleColor: Int
        when {
            !sdk -> {
                title = "Health Connect 不可用"
                subtitle = "请安装或更新“健康数据共享”"
                caption = "当前无法写入或读取健康数据"
                iconRes = R.drawable.ic_health
                circleColor = palette.warning
            }
            !granted -> {
                title = "尚未授权"
                subtitle = "需要 Health Connect 全部健康数据读写权限"
                caption = "点击此处完成授权（${AllHealthType.entries.size} 类）"
                iconRes = R.drawable.ic_health
                circleColor = palette.warning
            }
            else -> {
                title = "已连接"
                subtitle = "Health Connect 已就绪 · 已授权全部健康数据"
                caption = "云端心率/运动可同步 · Health Connect 手动写入"
                iconRes = R.drawable.ic_check
                circleColor = palette.checkGreen
            }
        }

        val banner = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(170)
            ).apply { bottomMargin = dp(16) }
            background = gradientBg(palette.bannerStart, palette.bannerEnd, 28)
            isClickable = true
            isFocusable = true
            contentDescription = "Health Connect 状态：$title"
            setOnClickListener { onBannerClick() }
        }
        val moon = ImageView(this).apply {
            setImageResource(R.drawable.ic_moon)
            imageTintList = ColorStateList.valueOf(palette.bannerMoon)
            alpha = 0.55f
            layoutParams = FrameLayout.LayoutParams(dp(132), dp(132)).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = dp(4)
            }
        }
        banner.addView(moon)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(92), dp(18))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            background = roundedBg(circleColor, 16)
        }
        circle.addView(
            iconView(iconRes, 18, palette.white),
            FrameLayout.LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.CENTER }
        )
        titleRow.addView(circle)
        titleRow.addView(appText(title, 21f, palette.bannerText, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(10) }
        })
        content.addView(titleRow)
        content.addView(appText(subtitle, 13f, palette.bannerTextSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        })
        content.addView(appText(caption, 12f, withAlpha(palette.bannerText, 0xE6)).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        banner.addView(content)
        return banner
    }

    private fun onBannerClick() {
        when {
            !sdkAvailable() -> showSnackbar("Health Connect 当前不可用", true)
            !hasPermissions() -> {
                pendingAction = PendingAction.NONE
                pendingPermissions = ALL_PERMISSIONS
                requestPermissions(ALL_PERMISSIONS.toTypedArray(), REQUEST_CODE)
            }
            else -> selectTab(4)
        }
    }

    private fun buildRecentSyncCard(latest: SyncHistoryEntry?): LinearLayout {
        val card = card(palette, 28, 20)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = sectionTitle("最近一次操作", R.drawable.ic_sync, palette)
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(chip(
            latest?.let { formatDateTime(it.timestamp) } ?: "暂无",
            palette.chipNeutral,
            palette.onChipNeutral
        ))
        card.addView(header)
        card.addView(spacer(18))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val success = latest?.success == true
        val isImport = latest?.kind == "import"
        val statusColor = when {
            latest == null -> palette.surfaceContainerHigh
            success -> palette.primary
            else -> palette.error
        }
        val statusIcon = when {
            latest == null -> R.drawable.ic_sync
            success -> R.drawable.ic_check
            else -> R.drawable.ic_health
        }
        val statusTint = when {
            latest == null -> palette.primary
            success -> palette.onPrimary
            else -> palette.onErrorContainer
        }
        val statusCircle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
            background = roundedBg(statusColor, 28)
        }
        statusCircle.addView(
            iconView(statusIcon, 28, statusTint),
            FrameLayout.LayoutParams(dp(28), dp(28)).apply { gravity = Gravity.CENTER }
        )
        body.addView(statusCircle)

        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
            }
        }
        val statusTitle: String
        val statusSubtitle: String
        when {
            latest == null -> {
                statusTitle = "尚未同步"
                statusSubtitle = "在“健康”或“运动”页同步小米云端数据，或先导入小米导出"
            }
            isImport -> {
                statusTitle = "导入成功"
                statusSubtitle = latest.detail?.take(64)
                    ?: "小米导出摘要已保存，可在数据中心查看"
            }
            success -> {
                statusTitle = "同步成功"
                statusSubtitle = "写入 ${latest?.written ?: 0} 条记录 · 跳过 ${latest?.skipped ?: 0} 条重复"
            }
            else -> {
                statusTitle = "同步失败"
                statusSubtitle = latest.errorMessage?.take(56) ?: "查看同步历史了解详情"
            }
        }
        textColumn.addView(appText(statusTitle, 21f, palette.textPrimary, bold = true))
        textColumn.addView(appText(statusSubtitle, 13f, palette.textSecondary, lineSpacing = 1.25f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        body.addView(textColumn)
        card.addView(body)
        card.addView(divider(palette))

        if (isImport) {
            card.addView(appText(
                "本地解包和解析完成，原始导出文件仍保存在导入目录；不会修改 Health Connect 记录。",
                12f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
        } else {
            val stats = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val cells = listOf(
                Triple("${latest?.written ?: 0} 条", "同步记录", 1f),
                Triple("${latest?.skipped ?: 0} 条", "跳过记录", 1f),
                Triple("${latest?.errors ?: 0} 条", "错误", 1f)
            )
            cells.forEach { (value, label, weight) ->
                val cell = statCell(value, label, palette)
                stats.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight))
            }
            card.addView(stats)
        }
        latest?.let {
            card.addView(appText("数据源：${it.source} · 耗时 ${formatDuration(it.durationMs)}", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(14) }
            })
        }
        return card
    }

    private fun buildDataSourceCard(): LinearLayout {
        val card = card(palette, 28, 20)
        card.addView(sectionTitle("数据来源", R.drawable.ic_layers, palette))
        card.addView(spacer(16))
        card.addView(sourceRow(
            title = "小米运动健康",
            subtitle = "本地导出摘要 + 小米云端心率/运动/睡眠",
            chipText = "本地可用",
            chipBg = palette.successContainer,
            chipFg = palette.onSuccessContainer,
            icon = sourceIconMi()
        ))
        card.addView(divider(palette))
        val healthChip = when {
            !sdkAvailable() -> Triple("不可用", palette.errorContainer, palette.onErrorContainer)
            hasPermissions() -> Triple("已验证", palette.successContainer, palette.onSuccessContainer)
            else -> Triple("待授权", palette.warningContainer, palette.onWarningContainer)
        }
        card.addView(sourceRow(
            title = "Health Connect",
            subtitle = "Android 健康数据平台",
            chipText = healthChip.first,
            chipBg = healthChip.second,
            chipFg = healthChip.third,
            icon = sourceIconHealth()
        ))
        return card
    }

    private fun sourceRow(
        title: String,
        subtitle: String,
        chipText: String,
        chipBg: Int,
        chipFg: Int,
        icon: View
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(icon)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        }
        column.addView(appText(title, 15f, palette.textPrimary, medium = true))
        column.addView(appText(subtitle, 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        row.addView(column)
        row.addView(chip(chipText, chipBg, chipFg))
        return row
    }

    private fun sourceIconMi(): FrameLayout {
        val tile = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            background = roundedBg(palette.miOrange, 12)
        }
        val text = appText("MI", 14f, palette.white, bold = true)
        tile.addView(text, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER })
        return tile
    }

    private fun sourceIconHealth(): FrameLayout {
        val tile = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            background = roundedBg(palette.hcBlue, 12)
        }
        tile.addView(
            iconView(R.drawable.ic_health, 22, palette.white),
            FrameLayout.LayoutParams(dp(22), dp(22)).apply { gravity = Gravity.CENTER }
        )
        return tile
    }

    private fun buildHistoryShortcut(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(14), 0)
            minimumHeight = dp(56)
            background = rippleBg(
                roundedBg(palette.surface, 28, withAlpha(palette.outlineVariant, 0x66)),
                withAlpha(palette.primary, 32)
            )
            isClickable = true
            isFocusable = true
            contentDescription = "打开同步历史"
            setOnClickListener { selectTab(3) }
        }
        row.addView(iconView(R.drawable.ic_history, 20, palette.primary))
        row.addView(appText("同步历史", 15f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        })
        row.addView(iconView(R.drawable.ic_chevron_right, 20, palette.textSecondary))
        return row
    }

    private fun buildImportShortcut(): LinearLayout {
        val card = card(palette, 24, 14)
        card.addView(settingActionRow(
            "导入小米导出",
            "加密 ZIP · 本地解包并显示全部健康数据",
            null
        ) {
            startActivity(Intent(this, ImportActivity::class.java))
        })
        return card
    }

    private fun buildXiaomiAuthShortcut(): LinearLayout {
        val card = card(palette, 24, 14)
        card.addView(settingActionRow(
            "小米账号独立登录",
            "扫码会话 · Keystore 加密 · 心率/运动/睡眠云端同步",
            null
        ) {
            startActivity(Intent(this, XiaomiLoginActivity::class.java))
        })
        return card
    }

    private fun buildCompactHistoryRow(entry: SyncHistoryEntry): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(12), dp(12))
            background = rippleBg(
                roundedBg(palette.surface, 22, withAlpha(palette.outlineVariant, 0x66)),
                withAlpha(palette.primary, 32)
            )
            isClickable = true
            isFocusable = true
            contentDescription = "查看同步历史"
            setOnClickListener { selectTab(3) }
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            background = roundedBg(if (entry.success) palette.primary else palette.error, 15)
        }
        circle.addView(
            iconView(if (entry.success) R.drawable.ic_check else R.drawable.ic_health, 16, if (entry.success) palette.onPrimary else palette.onErrorContainer),
            FrameLayout.LayoutParams(dp(16), dp(16)).apply { gravity = Gravity.CENTER }
        )
        row.addView(circle)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        val isImport = entry.kind == "import"
        column.addView(appText(
            when {
                isImport -> "小米导出导入"
                entry.success && entry.kind == "xiaomi_cloud_heart_rate" -> "心率同步成功"
                entry.success && entry.kind == "xiaomi_cloud_workouts" -> "运动同步成功"
                entry.success && entry.kind == "xiaomi_cloud_sleep" -> "睡眠同步成功"
                entry.success -> "TEST 验证成功"
                else -> "同步失败"
            },
            13f,
            palette.textPrimary,
            medium = true
        ))
        val subtitle = if (isImport) {
            entry.detail ?: "${formatDateTime(entry.timestamp)} · 本地解包"
        } else {
            "${formatDateTime(entry.timestamp)} · 写入 ${entry.written} · 跳过 ${entry.skipped} · 错误 ${entry.errors}"
        }
        column.addView(appText(
            subtitle,
            11f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        row.addView(column)
        row.addView(iconView(R.drawable.ic_chevron_right, 18, palette.textSecondary))
        return row
    }

    // ---------------------------------------------------------------------
    // All health data
    // ---------------------------------------------------------------------

    private fun buildHealthDataPage(): View {
        val (scroll, root) = pageShell()
        root.addView(pageHeader(
            "健康数据",
            "小米导出真实数据 + Health Connect 本应用记录",
            R.drawable.ic_sync,
            "刷新健康数据"
        ) { selectTab(1, save = false) })

        addCard(root, buildHeartRatePanel(), 16)

        val note = card(palette, 20, 16, palette.surfaceContainer)
        note.addView(appText(
            "数据来源：小米运动健康本地导出（已解包）+ Health Connect",
            13f,
            palette.textPrimary,
            medium = true
        ))
        note.addView(appText(
            "下方显示实际保存的小米导出摘要：全部睡眠会话与健康 Key 最新样本。主表全量不会在本页展开，也不会被修改或自动写入 Health Connect。",
            12f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        note.addView(pillButton(
            "打开数据中心",
            R.drawable.ic_layers,
            palette.primary,
            palette.onPrimary,
            palette
        ) {
            startActivity(Intent(this, DataCenterActivity::class.java))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(46)
        ).apply { topMargin = dp(12) })
        note.addView(pillButton(
            "近7天详细数据",
            R.drawable.ic_history,
            palette.primaryContainer,
            palette.onPrimaryContainer,
            palette
        ) {
            startActivity(Intent(this, RecentDetailsActivity::class.java))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(46)
        ).apply { topMargin = dp(8) })
        addCard(root, note, 16)

        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(container, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        sleepListContainer = container
        loadAllHealthRecords(container)
        return scroll
    }

    private fun buildHeartRatePanel(): View {
        val repo = LocalHealthRepository(this)
        val latest = repo.latestHeartRate()
        lastHeartRateBpm = latest?.bpm
        val card = card(palette, 24, 18, palette.surfaceContainer)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(sectionTitle("实时心率", R.drawable.ic_health, palette), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        header.addView(compactPill(
            if (heartRatePolling) "轮询中" else "开启轮询",
            if (heartRatePolling) palette.primary else palette.primaryContainer,
            if (heartRatePolling) palette.onPrimary else palette.onPrimaryContainer
        ) { toggleHeartRatePolling() })
        card.addView(header)

        val valueRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val value = appText(latest?.bpm?.toString() ?: "--", 54f, palette.textPrimary, bold = true)
        valueRow.addView(value)
        valueRow.addView(appText("bpm", 15f, palette.textSecondary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6); bottomMargin = dp(8) }
        })
        card.addView(valueRow)
        heartRateValueText = value

        val meta = appText(
            if (latest == null) "暂无云端心率数据"
            else "更新 ${formatEpoch(latest.ts)} · 来源 ${heartRateSourceLabel(latest.source)}",
            12f,
            palette.textSecondary
        )
        meta.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) }
        card.addView(meta)
        heartRateMetaText = meta

        val status = appText(
            if (heartRatePolling) "前台轮询已开启：每分钟读取一次小米云端心率"
            else "前台轮询未开启；可手动同步一次",
            12f,
            palette.textSecondary,
            lineSpacing = 1.25f
        )
        status.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }
        card.addView(status)
        heartRateStatusText = status

        val chartContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        card.addView(chartContainer)
        heartRateChartContainer = chartContainer
        if (!heartRateChartExpanded) chartContainer.visibility = View.GONE
        val chartToggle = compactPill(
            if (heartRateChartExpanded) "收起心率曲线" else "展开心率曲线",
            palette.surfaceContainerHigh,
            palette.textPrimary
        ) { }
        chartToggle.setOnClickListener {
            heartRateChartExpanded = !heartRateChartExpanded
            Motion.toggleExpand(chartContainer, heartRateChartExpanded, this)
            chartToggle.text = if (heartRateChartExpanded) "收起心率曲线" else "展开心率曲线"
        }
        card.addView(chartToggle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        renderHeartRateChart()

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        actions.addView(compactPill("同步一次", palette.primary, palette.onPrimary) {
            runHeartRateSyncNow()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(compactPill("小米账号", palette.secondaryContainer, palette.onSecondaryContainer) {
            startActivity(Intent(this, XiaomiLoginActivity::class.java))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
        })
        card.addView(actions)
        card.addView(compactPill(
            "写入 Health Connect（手动确认）",
            palette.primaryContainer,
            palette.onPrimaryContainer
        ) { confirmHeartRateWriteToHealthConnect() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        card.addView(compactPill(
            "导入 ZIP 历史心率",
            palette.secondaryContainer,
            palette.onSecondaryContainer
        ) { runZipHeartRateImport() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        card.addView(appText(
            "蓝牙心率广播（标准 BLE Heart Rate 0x180D）",
            12f,
            palette.textPrimary,
            medium = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        })
        val bleStatus = appText(
            if (bleConnected) "蓝牙已连接" else "未连接；点击扫描并选择设备",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        )
        card.addView(bleStatus)
        bleStatusText = bleStatus
        val bleActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        bleActions.addView(compactPill(
            "扫描蓝牙心率",
            palette.primaryContainer,
            palette.onPrimaryContainer
        ) { requestBlePermissionsAndScan() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bleActions.addView(compactPill(
            "断开",
            palette.surfaceContainerHigh,
            palette.textPrimary
        ) { disconnectBle() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
        })
        card.addView(bleActions)
        card.addView(appText(
            "仅读取支持标准 BLE 心率广播的设备；数据写入本地主库（来源 ble_heart_rate），不上传云端，也不会自动写入 Health Connect。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        card.addView(appText(
            "历史曲线优先使用本地云端样本；没有云端样本时读取已解包 ZIP 的最近 7 天小时均值。不会修改原始导出或 Health Connect。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        return card
    }

    private fun renderHeartRateChart() {
        val container = heartRateChartContainer ?: return
        container.removeAllViews()
        val repo = LocalHealthRepository(this)
        val now = System.currentTimeMillis() / 1000L
        val cloud = repo.heartRateSeries(now - 86400L, now, 60)
        val chartPoints: List<HealthChartPoint> = if (cloud.size >= 2) {
            cloud.map {
                HealthChartPoint(
                    label = formatEpoch(it.ts),
                    value = it.bpm.toDouble(),
                    display = "${it.bpm} bpm"
                )
            }
        } else {
            val summary = runCatching { XiaomiImportSummaryStore.load(this) }.getOrNull()
            val recent = summary?.let { runCatching { XiaomiRecentDetailsStore.load(this, it) }.getOrNull() }
            val hourly = recent?.days?.flatMap { day ->
                day.heartRateHourly.mapIndexed { hour, value ->
                    HealthChartPoint(
                        label = "${day.date.takeLast(5)} ${"%02d".format(hour)}",
                        value = value,
                        display = value?.let { String.format(Locale.US, "%.0f bpm", it) } ?: ""
                    )
                }
            }.orEmpty()
            if (hourly.size <= 56) hourly else downsampleChartPoints(hourly, 56)
        }
        val chart = HealthLineChartView(
            this,
            chartPoints,
            palette.primary,
            palette.outlineVariant,
            palette.textSecondary,
            " bpm",
            labelEvery = (chartPoints.size / 6).coerceAtLeast(1)
        )
        chart.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(190)
        )
        container.addView(chart)
        container.addView(appText(
            if (cloud.size >= 2) "近 24 小时云端心率" else "最近 7 天 ZIP 小时均值（若已生成缓存）",
            11f,
            palette.textSecondary
        ))
    }

    private fun downsampleChartPoints(
        points: List<HealthChartPoint>,
        max: Int
    ): List<HealthChartPoint> {
        if (points.size <= max) return points
        val step = (points.size - 1).toDouble() / (max - 1).toDouble()
        return (0 until max).map { points[(it * step).toInt().coerceIn(0, points.lastIndex)] }
    }

    private fun applyHeartRateResult(result: XiaomiHeartRateSyncRunner.Result) {
        val bpm = result.lastBpm
        val previous = lastHeartRateBpm
        val valueView = heartRateValueText
        if (bpm != null && valueView != null) {
            Motion.animateNumber(valueView, previous ?: bpm, bpm, this)
            lastHeartRateBpm = bpm
        }
        heartRateMetaText?.text = if (bpm == null) {
            "暂无云端心率数据"
        } else {
            "更新 ${formatEpoch(result.lastTs ?: (System.currentTimeMillis() / 1000L))} · 来源 小米云端 heart_rate"
        }
        heartRateStatusText?.text = result.message
        if (result.success) {
            if (result.inserted + result.updated > 0 || heartRateChartContainer?.childCount == 0) {
                renderHeartRateChart()
            }
            if (heartRatePolling) {
                liveIsland.show(
                    "心率 ${bpm ?: "--"} bpm",
                    "${formatEpoch(result.lastTs ?: (System.currentTimeMillis() / 1000L))} 更新 · 小米云端",
                    palette.primary
                )
            } else {
                liveIsland.show(
                    "心率 ${bpm ?: "--"} bpm",
                    result.message,
                    palette.primary,
                    autoHideAfterMs = 5000L
                )
            }
        } else {
            liveIsland.show("心率同步异常", result.message, palette.error, autoHideAfterMs = 6000L)
        }
    }

    private fun runHeartRateSyncNow() {
        if (heartRateSyncInProgress) return
        heartRateSyncInProgress = true
        heartRateStatusText?.text = "正在同步小米云端心率…"
        liveIsland.show("正在同步心率", "连接小米云端", palette.primary)
        Thread {
            val result = XiaomiHeartRateSyncRunner(applicationContext).run(
                force = true,
                onProgress = { message ->
                    uiThread {
                        heartRateStatusText?.text = message
                        liveIsland.show("正在同步心率", message, palette.primary)
                    }
                }
            )
            uiThread {
                heartRateSyncInProgress = false
                applyHeartRateResult(result)
                showSnackbar(
                    if (result.success) result.message else "心率同步失败：${result.message}",
                    !result.success
                )
            }
        }.start()
    }

    private fun confirmCloudSyncAll() {
        if (allSyncInProgress || syncInProgress) return
        if (CookieSessionManager(this).load() == null) {
            showSnackbar("请先完成小米账号独立登录并验证授权", true)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("同步小米云端数据？")
            .setMessage(
                "将依次同步：\n" +
                    "• 心率 → 本地主库\n" +
                    "• 运动摘要与 GPS 轨迹 → 本地主库\n" +
                    "• 睡眠 → Health Connect（真实写入，需已授权）\n\n" +
                    "需要已登录的小米账号会话。同步时可切换页面，进度显示在顶部胶囊和系统通知中。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("开始同步") { _, _ -> runCloudSyncAll() }
            .show()
    }

    private fun runCloudSyncAll() {
        if (allSyncInProgress) return
        allSyncInProgress = true
        liveIsland.show("同步小米云端", "准备中…", palette.primary)
        Thread {
            val steps = ArrayList<String>()
            var failed = false
            try {
                val hr = XiaomiHeartRateSyncRunner(applicationContext).run(
                    force = true,
                    onProgress = { msg ->
                        uiThread { liveIsland.show("同步心率", msg, palette.primary) }
                    }
                )
                steps += if (hr.success) {
                    "心率 新增${hr.inserted}/更新${hr.updated}"
                } else {
                    "心率失败：${hr.message}"
                }
                if (!hr.success) failed = true
            } catch (t: Throwable) {
                failed = true
                steps += "心率异常：${t.message ?: t.javaClass.simpleName}"
            }
            try {
                val w = XiaomiWorkoutSyncRunner(applicationContext).run(
                    force = true,
                    onProgress = { msg ->
                        uiThread { liveIsland.show("同步运动", msg, palette.primary) }
                    }
                )
                steps += if (w.success) {
                    "运动 新增${w.inserted}/更新${w.updated} · 轨迹${w.routesSaved}"
                } else {
                    "运动失败：${w.message}"
                }
                if (!w.success) failed = true
            } catch (t: Throwable) {
                failed = true
                steps += "运动异常：${t.message ?: t.javaClass.simpleName}"
            }
            try {
                val s = XiaomiSleepSyncRunner(applicationContext).run()
                steps += if (s.success) {
                    "睡眠 写入/更新${s.written + s.updated}"
                } else {
                    "睡眠失败：${s.message}"
                }
                if (!s.success) failed = true
            } catch (t: Throwable) {
                failed = true
                steps += "睡眠异常：${t.message ?: t.javaClass.simpleName}"
            }
            uiThread {
                allSyncInProgress = false
                val summary = steps.joinToString(" · ")
                liveIsland.show(
                    if (failed) "同步完成（部分失败）" else "云端同步完成",
                    summary,
                    if (failed) palette.error else palette.success,
                    autoHideAfterMs = 8000L
                )
                showSnackbar(summary, failed)
                selectTab(currentTab, save = false)
            }
        }.start()
    }

    private fun toggleHeartRatePolling() {
        val turningOn = !heartRatePolling
        if (turningOn && CookieSessionManager(this).load() == null) {
            showSnackbar("请先完成小米账号独立登录并验证授权", true)
            return
        }
        if (turningOn) requestNotificationPermissionIfNeeded()
        heartRatePolling = turningOn
        prefs.edit().putBoolean(KEY_HR_POLLING, heartRatePolling).apply()
        if (heartRatePolling) {
            startHeartRateMonitor()
        } else {
            stopHeartRateMonitor()
            if (!isAnySyncRunning()) liveIsland.hide()
        }
        if (currentTab == 1) selectTab(1, save = false)
    }

    private fun heartRateSourceLabel(source: String): String = when (source) {
        LocalSources.XIAOMI_CLOUD -> "小米云端 heart_rate"
        LocalSources.XIAOMI_EXPORT -> "小米导出 ZIP"
        LocalSources.BLE_HEART_RATE -> "蓝牙心率广播"
        else -> source
    }

    private fun requestBlePermissionsAndScan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) {
                requestPermissions(needed.toTypedArray(), REQUEST_CODE_BLE)
                return
            }
        } else {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                    REQUEST_CODE_BLE
                )
                return
            }
        }
        beginBleScan()
    }

    private fun ensureBleManager(): BleHeartRateManager {
        val existing = bleManager
        if (existing != null) return existing
        val manager = BleHeartRateManager(this)
        manager.setListener(object : BleHeartRateManager.Listener {
            override fun onScanState(scanning: Boolean) {
                bleScanStatus?.text = if (scanning) "正在扫描附近的 BLE 心率广播设备…" else "扫描已停止"
            }

            override fun onDevicesChanged(devices: List<BleHeartRateManager.DeviceInfo>) {
                bleDevices = devices
                refreshBleDeviceList()
            }

            override fun onConnectionState(state: String) {
                bleConnected = state.startsWith("已连接")
                bleStatusText?.text = state
                bleScanStatus?.text = state
            }

            override fun onHeartRate(bpm: Int, timeSec: Long, deviceName: String) {
                val valueView = heartRateValueText
                if (valueView != null) {
                    Motion.animateNumber(valueView, lastHeartRateBpm ?: bpm, bpm, this@MainActivity)
                }
                lastHeartRateBpm = bpm
                heartRateMetaText?.text =
                    "更新 ${formatEpoch(timeSec)} · 来源 蓝牙心率广播 · $deviceName"
                liveIsland.show(
                    "心率 $bpm bpm",
                    "${formatEpoch(timeSec)} · 蓝牙广播 · $deviceName",
                    palette.primary
                )
                renderHeartRateChart()
            }

            override fun onError(message: String) {
                bleStatusText?.text = message
                bleScanStatus?.text = message
                showSnackbar(message, true)
            }
        })
        bleManager = manager
        return manager
    }

    private fun beginBleScan() {
        val manager = ensureBleManager()
        if (!manager.isBluetoothEnabled()) {
            showSnackbar("请先开启系统蓝牙", true)
            return
        }
        showBleScanDialog()
        manager.startScan()
    }

    private fun showBleScanDialog() {
        bleDialog?.dismiss()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val status = appText("正在扫描附近的 BLE 心率广播设备…", 12f, palette.textSecondary)
        content.addView(status)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        content.addView(list)
        bleScanStatus = status
        bleScanList = list
        val dialog = AlertDialog.Builder(this)
            .setTitle("选择蓝牙心率设备")
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton("停止扫描", null)
            .setOnDismissListener { bleManager?.stopScan() }
            .create()
        bleDialog = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            bleManager?.stopScan()
            dialog.dismiss()
        }
        refreshBleDeviceList()
    }

    private fun refreshBleDeviceList() {
        val list = bleScanList ?: return
        list.removeAllViews()
        if (bleDevices.isEmpty()) {
            list.addView(appText(
                "暂未发现设备。请确认手表/手环已开启“心率广播”或“广播心率”，并保持在附近。",
                12f,
                palette.textSecondary,
                lineSpacing = 1.25f
            ))
            return
        }
        for (device in bleDevices) {
            list.addView(compactPill(
                "${device.name}  ${device.address.takeLast(5)}",
                palette.surfaceContainerHigh,
                palette.textPrimary
            ) {
                bleDialog?.dismiss()
                bleManager?.connect(device.address)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }
    }

    private fun disconnectBle() {
        bleManager?.disconnect()
        bleConnected = false
        bleStatusText?.text = "未连接；点击扫描并选择设备"
        showSnackbar("蓝牙心率已断开")
    }

    private fun runZipHeartRateImport() {
        if (zipHeartRateImportRunning) return
        val summary = XiaomiImportSummaryStore.load(this)
        if (summary == null) {
            showSnackbar("尚未导入小米导出 ZIP，请先导入", true)
            return
        }
        zipHeartRateImportRunning = true
        liveIsland.show("正在导入 ZIP 心率", "读取已解包主表 CSV", palette.primary)
        Thread {
            val result = XiaomiExportHeartRateImporter(applicationContext).import { message ->
                uiThread {
                    liveIsland.show("正在导入 ZIP 心率", message, palette.primary)
                }
            }
            uiThread {
                zipHeartRateImportRunning = false
                liveIsland.show(
                    if (result.success) "ZIP 心率已导入" else "ZIP 心率导入失败",
                    result.message,
                    if (result.success) palette.success else palette.error,
                    autoHideAfterMs = 6000L
                )
                showSnackbar(result.message, !result.success)
                if (result.success && currentTab == 1) selectTab(1, save = false)
            }
        }.start()
    }

    private fun formatEpoch(sec: Long): String {
        val time = Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault())
        val now = Instant.now().atZone(ZoneId.systemDefault())
        return if (time.toLocalDate() == now.toLocalDate()) {
            time.format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            time.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        }
    }

    private fun loadAllHealthRecords(container: LinearLayout) {
        Thread {
            val summary = runCatching {
                XiaomiImportSummaryStore.load(applicationContext)
            }.getOrNull()
            runCatching {
                summary?.let { historyStore.recordImport(it) }
            }
            val hcResult: Any = try {
                if (!sdkAvailable()) throw IllegalStateException("Health Connect 当前不可用")
                if (!hasPermissions()) throw SecurityException("需要 Health Connect 全部健康数据读取权限")
                HealthConnectAllHealthInspector(applicationContext).readAllAppRecords()
            } catch (t: Throwable) {
                t
            }
            uiThread {
                if (container.parent == null) return@uiThread
                container.removeAllViews()
                renderXiaomiImport(container, summary)
                renderHealthConnectSection(container, hcResult)
            }
        }.start()
    }

    private fun renderXiaomiImport(container: LinearLayout, summary: XiaomiImportSummary?) {
        if (summary == null) {
            addCard(container, emptyStateCard(
                "尚未找到小米导出数据",
                "已解包的 ZIP 摘要还未生成。请进入“导入小米加密导出”重新选择 ZIP 并完成解包；已有数据不会被删除。",
                "导入小米导出"
            ) {
                startActivity(Intent(this, ImportActivity::class.java))
            }, 14)
            return
        }

        val header = card(palette, 26, 18)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val checkRound = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            background = roundedBg(palette.successContainer, 17)
        }
        checkRound.addView(
            iconView(R.drawable.ic_check, 18, palette.success),
            FrameLayout.LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.CENTER }
        )
        top.addView(checkRound)
        top.addView(appText("小米运动健康 · 本地导出", 15f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        })
        top.addView(chip("已解包", palette.successContainer, palette.onSuccessContainer))
        header.addView(top)
        header.addView(appText(
            summary.sourceName,
            11f,
            palette.textSecondary,
            lineSpacing = 1.2f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        header.addView(appText(
            "导入于 ${formatDateTime(summary.importedAt)} · ${summary.files.size} 个文件 · 主表 ${formatCount(summary.totalFitnessRows)} 行",
            12f,
            palette.textSecondary,
            lineSpacing = 1.2f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val cells = listOf(
            formatCount(summary.totalFitnessRows) to "主表行",
            summary.keyStats.size.toString() to "健康 Key",
            summary.sleepSessions.size.toString() to "睡眠会话"
        )
        cells.forEachIndexed { index, (value, label) ->
            val cell = statCell(value, label, palette)
            cell.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
            stats.addView(cell)
        }
        header.addView(stats)
        header.addView(divider(palette))
        if (summary.dataStartSec != null || summary.dataEndSec != null) {
            header.addView(settingInfoRow(
                "数据时间范围",
                "${summary.dataStartSec?.let { formatEpochSec(it) } ?: "未知"} → ${summary.dataEndSec?.let { formatEpochSec(it) } ?: "未知"}"
            ))
        }
        val sleepSummary = summary.sleepSummary
        if (sleepSummary != null) {
            header.addView(settingInfoRow(
                "睡眠分期",
                "${sleepSummary.detailedSessions} 条有分期 · " +
                    "${sleepSummary.unclassifiedSessions + sleepSummary.sessionsWithoutItems} 条未分期"
            ))
            header.addView(settingInfoRow(
                "睡眠总时长",
                formatMinutes(sleepSummary.totalDurationMinutes)
            ))
        }
        summary.sportRows?.takeIf { it > 0 }?.let { rows ->
            header.addView(settingInfoRow("运动记录行数", formatCount(rows)))
        }
        header.addView(appText(
            "本页只读展示已保存的摘要；完整主表不会复制到数据中心或自动写入 Health Connect。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        addCard(container, header, 14)

        val sessions = summary.sleepSessions.sortedByDescending { it.bedtimeSec }
        container.addView(sectionTitle("最近睡眠", R.drawable.ic_bed, palette).apply {
            setPadding(dp(4), dp(8), dp(4), dp(10))
        })
        if (sessions.isEmpty()) {
            val empty = card(palette, 22, 16, palette.surfaceContainer)
            empty.addView(appText(
                "导出摘要中没有睡眠会话；其他健康 Key 仍显示在下方。",
                12f,
                palette.textSecondary
            ))
            addCard(container, empty, 14)
        } else {
            sessions.take(MAX_XIAOMI_SLEEP_CARDS).forEach {
                addCard(container, xiaomiSleepCard(it), 12)
            }
            if (sessions.size > MAX_XIAOMI_SLEEP_CARDS) {
                container.addView(appText(
                    "仅显示最近 $MAX_XIAOMI_SLEEP_CARDS 条，共 ${sessions.size} 条。打开导入页或数据中心可查看完整摘要/分类。",
                    11f,
                    palette.textSecondary,
                    lineSpacing = 1.25f
                ).apply { setPadding(dp(4), 0, dp(4), dp(12)) })
            }
        }

        val keys = summary.keyStats.sortedWith(
            compareByDescending<XiaomiKeyStat> { it.rows }.thenBy { it.key }
        )
        if (keys.isNotEmpty()) {
            container.addView(sectionTitle("健康 Key · 最新样本", R.drawable.ic_layers, palette).apply {
                setPadding(dp(4), dp(8), dp(4), dp(10))
            })
            val keyCard = card(palette, 24, 16)
            keyCard.addView(appText(
                "共 ${keys.size} 个 Key；按主表行数显示前 ${keys.take(MAX_XIAOMI_KEY_CARDS).size} 个。非睡眠 Key 只保存最新样本。",
                11f,
                palette.textSecondary,
                lineSpacing = 1.25f
            ))
            keys.take(MAX_XIAOMI_KEY_CARDS).forEachIndexed { index, stat ->
                if (index > 0) keyCard.addView(divider(palette))
                keyCard.addView(xiaomiKeyRow(stat))
            }
            addCard(container, keyCard, 14)
        }
    }

    private fun xiaomiKeyRow(stat: XiaomiKeyStat): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(appText(stat.key, 13f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(appText("${formatCount(stat.rows)} 行", 11f, palette.textSecondary))
        row.addView(top)
        stat.latestTimeSec?.let {
            row.addView(appText("最新：${formatEpochSec(it)}", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            })
        }
        val value = stat.latestSummary.ifBlank { stat.latestValue }
        if (value.isNotBlank()) {
            row.addView(appText(
                value.replace('\n', ' ').take(180),
                11f,
                palette.textSecondary,
                lineSpacing = 1.2f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            })
        }
        return row
    }

    private fun renderHealthConnectSection(container: LinearLayout, hcResult: Any) {
        container.addView(sectionTitle("Health Connect 本应用记录", R.drawable.ic_health, palette).apply {
            setPadding(dp(4), dp(8), dp(4), dp(10))
        })
        if (hcResult is Throwable) {
            val message = when (hcResult) {
                is SecurityException -> "需要 Health Connect 全部健康数据读取权限"
                else -> hcResult.message ?: "读取失败"
            }
            val card = card(palette, 22, 16, palette.warningContainer)
            card.addView(appText("Health Connect 暂不可读", 14f, palette.onWarningContainer, medium = true))
            card.addView(appText(message, 12f, palette.onWarningContainer, lineSpacing = 1.25f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            })
            val action = if (!hasPermissions() && sdkAvailable()) "授权全部健康数据" else "刷新"
            card.addView(pillButton(
                action,
                null,
                palette.secondaryContainer,
                palette.onSecondaryContainer,
                palette
            ) {
                if (!hasPermissions() && sdkAvailable()) {
                    pendingAction = PendingAction.NONE
                    pendingPermissions = ALL_PERMISSIONS
                    requestPermissions(ALL_PERMISSIONS.toTypedArray(), REQUEST_CODE)
                } else {
                    selectTab(1, save = false)
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(12) })
            addCard(container, card, 14)
            return
        }

        @Suppress("UNCHECKED_CAST")
        val map = hcResult as Map<AllHealthType, List<Record>>
        val total = map.values.sumOf { it.size }
        if (total == 0) {
            val empty = card(palette, 22, 16, palette.surfaceContainer)
            empty.addView(appText("Health Connect 中暂无本应用写入的记录", 13f, palette.textPrimary, medium = true))
            empty.addView(appText(
                "上方的小米导出数据是本机只读摘要，不会自动写入 Health Connect。TEST 数据验证后会自动清理。",
                12f,
                palette.textSecondary,
                lineSpacing = 1.25f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            })
            addCard(container, empty, 14)
            return
        }

        val typeCount = map.values.count { it.isNotEmpty() }
        val summary = card(palette, 22, 14, palette.surfaceContainer)
        summary.addView(appText(
            "共 $total 条记录 · $typeCount 类数据",
            13f,
            palette.textPrimary,
            medium = true
        ))
        addCard(container, summary, 14)
        for ((type, records) in map) {
            if (records.isEmpty()) continue
            if (type == AllHealthType.SLEEP) {
                records.filterIsInstance<SleepSessionRecord>()
                    .sortedByDescending { it.startTime }
                    .forEach { addCard(container, sleepRecordCard(it), 14) }
            } else {
                records.sortedByDescending { recordTime(it) ?: Instant.EPOCH }
                    .forEach { addCard(container, allHealthRecordCard(type, it), 14) }
            }
        }
    }

    private fun xiaomiSleepCard(session: XiaomiSleepSession): LinearLayout {
        val offset = runCatching {
            ZoneOffset.ofTotalSeconds(session.timezoneQuarters * 15 * 60)
        }.getOrElse { ZoneOffset.UTC }
        val start = Instant.ofEpochSecond(session.bedtimeSec).atOffset(offset)
        val end = Instant.ofEpochSecond(session.wakeUpSec).atOffset(offset)
        val card = card(palette, 24, 16)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(appText(
            start.format(DateTimeFormatter.ofPattern("M月d日 EEE", Locale.SIMPLIFIED_CHINESE)),
            12f,
            palette.textSecondary,
            medium = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val hasKnownStage = session.stages.any {
            it.type.uppercase() in setOf("DEEP", "LIGHT", "REM", "AWAKE")
        }
        top.addView(chip(
            if (hasKnownStage) "有分期" else if (session.stages.isEmpty()) "未分期" else "分期未分类",
            if (hasKnownStage) palette.successContainer else palette.chipNeutral,
            if (hasKnownStage) palette.onSuccessContainer else palette.onChipNeutral
        ))
        card.addView(top)
        card.addView(appText("小米睡眠记录", 15f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        card.addView(appText(
            "${formatClock(start.toLocalDateTime())} – ${formatClock(end.toLocalDateTime())} · " +
                formatSleepDuration((session.wakeUpSec - session.bedtimeSec).coerceAtLeast(0L)),
            13f,
            palette.textPrimary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })

        val deep = session.deepMinutes ?: xiaomiStageMinutes(session, "DEEP")
        val light = session.lightMinutes ?: xiaomiStageMinutes(session, "LIGHT")
        val rem = session.remMinutes ?: xiaomiStageMinutes(session, "REM")
        val awake = session.awakeMinutes ?: xiaomiStageMinutes(session, "AWAKE")
        val total = deep + light + rem + awake
        if (total > 0) {
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(10)
                ).apply { topMargin = dp(12) }
                clipToOutline = true
                background = roundedBg(palette.surfaceContainerHigh, 5)
            }
            listOf(
                deep to palette.stageDeep,
                light to palette.stageLight,
                rem to palette.stageRem,
                awake to palette.stageAwake
            ).filter { it.first > 0.0 }.forEach { (minutes, color) ->
                bar.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        minutes.toFloat()
                    )
                    setBackgroundColor(color)
                })
            }
            card.addView(bar)
            val legend = listOf(
                "深睡" to deep,
                "浅睡" to light,
                "REM" to rem,
                "清醒" to awake
            ).filter { it.second > 0.0 }.joinToString(" · ") { "${it.first} ${formatMinutes(it.second)}" }
            card.addView(appText(legend, 11f, palette.textSecondary, lineSpacing = 1.25f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(7) }
            })
        } else {
            card.addView(appText("无分期数据", 11f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
        }
        val extras = ArrayList<String>()
        session.sleepScore?.let { extras += "睡眠评分 ${Math.round(it)}" }
        session.avgHeartRate?.let { extras += "平均心率 ${formatDecimal(it)} bpm" }
        extras += "时区 ${offset.id}"
        card.addView(appText(
            extras.joinToString(" · "),
            11f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(7) }
        })
        card.addView(appText(
            "来源：小米运动健康本地导出 · ${xiaomiSourceKeyLabel(session.sourceKey)}",
            11f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        return card
    }

    private fun xiaomiStageMinutes(session: XiaomiSleepSession, type: String): Double =
        session.stages.filter { it.type.equals(type, ignoreCase = true) }
            .sumOf { (it.endSec - it.startSec).coerceAtLeast(0L) / 60.0 }

    private fun xiaomiSourceKeyLabel(key: String): String = when (key) {
        "watch_night_sleep" -> "手表夜间睡眠"
        "watch_daytime_sleep" -> "手表日间小睡"
        "sleep" -> "睡眠"
        else -> key
    }

    private fun formatCount(value: Long): String =
        String.format(Locale.US, "%,d", value)

    private fun formatDecimal(value: Double): String =
        if (value == Math.rint(value)) Math.round(value).toString()
        else String.format(Locale.US, "%.1f", value)

    private fun formatMinutes(minutes: Double): String {
        val total = Math.round(minutes).coerceAtLeast(0L)
        val hours = total / 60
        val remain = total % 60
        return if (hours > 0) "${hours}小时${remain}分钟" else "${remain}分钟"
    }

    private fun formatEpochSec(sec: Long): String =
        Instant.ofEpochSecond(sec)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE))

    private fun recordTime(record: Record): java.time.Instant? = AllHealthFormatter.time(record)

    private fun allHealthRecordCard(type: AllHealthType, record: Record): LinearLayout {
        val card = card(palette, 24, 16)
        val testRecord = record.metadata.clientRecordId?.contains("TEST", ignoreCase = true) == true
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(appText(type.displayName, 15f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (testRecord) {
            top.addView(chip("TEST", palette.warningContainer, palette.onWarningContainer))
        }
        card.addView(top)
        card.addView(appText(AllHealthFormatter.summary(record), 20f, palette.textPrimary, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        recordTime(record)?.let { time ->
            card.addView(appText(formatDateTime(time.toString()), 12f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            })
        }
        card.addView(appText("数据来源：MiSleep Bridge", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        return card
    }

    private fun loadSleepRecords(container: LinearLayout) {
        Thread {
            val result: Any = try {
                if (!sdkAvailable()) throw IllegalStateException("Health Connect 当前不可用")
                if (!hasSleepPermissions()) throw SecurityException("需要 Health Connect 睡眠读取权限")
                HealthConnectSleepInspector(applicationContext).readAllAppRecords()
            } catch (t: Throwable) {
                t
            }
            uiThread {
                if (container.parent == null) return@uiThread
                container.removeAllViews()
                if (result is Throwable) {
                    val message = when (result) {
                        is SecurityException -> "需要 Health Connect 的睡眠读取权限"
                        else -> result.message ?: "读取失败"
                    }
                    val card = emptyStateCard(
                        "无法读取睡眠数据",
                        message,
                        if (hasSleepPermissions() || !sdkAvailable()) "刷新" else "授权 Health Connect"
                    ) {
                        if (!hasSleepPermissions()) {
                            pendingAction = PendingAction.NONE
                            pendingPermissions = SLEEP_PERMISSIONS
                            requestPermissions(SLEEP_PERMISSIONS.toTypedArray(), REQUEST_CODE)
                        } else {
                            selectTab(1, save = false)
                        }
                    }
                    addCard(container, card)
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val records = (result as List<SleepSessionRecord>).sortedByDescending { it.startTime }
                    if (records.isEmpty()) {
                        addCard(container, emptyStateCard(
                            "暂无本应用睡眠记录",
                            "Health Connect 中暂无本应用写入的睡眠记录。小米导出数据在“健康数据”页只读展示；TEST 数据验证后会自动删除。",
                            "刷新"
                        ) { selectTab(1, save = false) })
                    } else {
                        for (record in records) {
                            addCard(container, sleepRecordCard(record), 14)
                        }
                    }
                }
            }
        }.start()
    }

    private fun emptyStateCard(
        title: String,
        body: String,
        actionText: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        val card = card(palette, 28, 24)
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            background = roundedBg(palette.primaryContainer, 34)
        }
        circle.addView(
            iconView(R.drawable.ic_moon, 34, palette.primary),
            FrameLayout.LayoutParams(dp(34), dp(34)).apply { gravity = Gravity.CENTER }
        )
        card.addView(circle)
        card.addView(appText(title, 18f, palette.textPrimary, medium = true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        })
        card.addView(appText(body, 13f, palette.textSecondary, lineSpacing = 1.3f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        if (actionText != null && onAction != null) {
            val button = pillButton(
                actionText,
                null,
                palette.secondaryContainer,
                palette.onSecondaryContainer,
                palette,
                onClick = onAction
            )
            card.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(18)
            })
        }
        return card
    }

    private fun sleepRecordCard(record: SleepSessionRecord): LinearLayout {
        val card = card(palette, 26, 18)
        val offset = record.startZoneOffset ?: ZoneOffset.UTC
        val endOffset = record.endZoneOffset ?: offset
        val start = record.startTime.atOffset(offset).toLocalDateTime()
        val end = record.endTime.atOffset(endOffset).toLocalDateTime()
        val date = start.format(DateTimeFormatter.ofPattern("M月d日 EEE", Locale.SIMPLIFIED_CHINESE))
        val testRecord = HealthConnectSleepInspector(this).isTestRecord(record)

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(appText(date, 13f, palette.textSecondary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (testRecord) {
            top.addView(chip("TEST", palette.warningContainer, palette.onWarningContainer))
        }
        card.addView(top)
        card.addView(appText(record.title ?: "睡眠记录", 16f, palette.textPrimary, medium = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        card.addView(appText(
            "${formatClock(start)} – ${formatClock(end)} · ${formatSleepDuration(Duration.between(record.startTime, record.endTime).seconds)}",
            13f,
            palette.textPrimary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        card.addView(appText("数据来源：MiSleep Bridge", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })

        val stages = record.stages.sortedBy { it.startTime }
        if (stages.isEmpty()) {
            card.addView(appText("无分期数据", 12f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(14) }
            })
        } else {
            val total = stages.sumOf {
                Duration.between(it.startTime, it.endTime).seconds.coerceAtLeast(1L)
            }.coerceAtLeast(1L)
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = roundedBg(palette.surfaceContainerHigh, 7)
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(14)
                ).apply { topMargin = dp(16) }
            }
            for (stage in stages) {
                val weight = Duration.between(stage.startTime, stage.endTime).seconds.coerceAtLeast(1L)
                bar.addView(View(this).apply {
                    setBackgroundColor(stageColor(stage.stage))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight.toFloat() / total))
            }
            card.addView(bar)

            for (stage in stages) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(10) }
                }
                val dot = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(9), dp(9))
                    background = roundedBg(stageColor(stage.stage), 5)
                }
                row.addView(dot)
                row.addView(appText(stageLabel(stage.stage), 12f, palette.textPrimary, medium = true).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(8)
                    }
                })
                row.addView(appText(
                    "${formatClock(stage.startTime.atOffset(offset).toLocalDateTime())} · ${formatSleepDuration(Duration.between(stage.startTime, stage.endTime).seconds)}",
                    11f,
                    palette.textSecondary
                ))
                card.addView(row)
            }
        }
        return card
    }

    // ---------------------------------------------------------------------
    // Sync history
    // ---------------------------------------------------------------------

    // ---------------------------------------------------------------------
    // Workouts
    // ---------------------------------------------------------------------

    private fun buildWorkoutsPage(): View {
        val (scroll, root) = pageShell()
        root.addView(pageHeader(
            "运动",
            "小米云端运动记录 · GPS 轨迹 · 跑道校准",
            R.drawable.ic_sync,
            "刷新运动页"
        ) { selectTab(2, save = false) })
        val repo = LocalHealthRepository(this)
        val workouts = repo.recentWorkouts(40)
        val stats = repo.stats()
        val overview = card(palette, 24, 18, palette.surfaceContainer)
        overview.addView(sectionTitle("运动概览", R.drawable.ic_run, palette))
        val statRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        statRow.addView(statCell("${stats["workouts"] ?: 0}", "运动记录", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell("${stats["route_points"] ?: 0}", "轨迹点", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell("${stats["heart_rate"] ?: 0}", "心率样本", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        overview.addView(statRow)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        actions.addView(compactPill(
            if (workoutSyncInProgress) "正在同步…" else "同步运动",
            palette.primary,
            palette.onPrimary
        ) { runWorkoutSyncNow() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(compactPill("小米账号", palette.secondaryContainer, palette.onSecondaryContainer) {
            startActivity(Intent(this, XiaomiLoginActivity::class.java))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        overview.addView(actions)
        overview.addView(compactPill(
            "跑道配置（${repo.trackConfigs().size}）",
            palette.surfaceContainerHigh,
            palette.textPrimary
        ) { showTrackConfigDialog() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        overview.addView(compactPill(
            "写入 Health Connect（手动确认）",
            palette.primaryContainer,
            palette.onPrimaryContainer
        ) { confirmWorkoutWriteToHealthConnect() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        overview.addView(appText(
            "运动摘要来自真实 get_sport_records_by_time；GPS 轨迹来自 FDS 对象。原始摘要 JSON 与原始轨迹文件保存在本机，页面只读展示。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        addCard(root, overview, 16)

        if (workouts.isEmpty()) {
            addCard(root, emptyStateCard(
                "暂无运动记录",
                "登录小米账号后点击“同步运动”。本地数据库为空时不会用模拟轨迹填充。",
                "同步运动"
            ) { runWorkoutSyncNow() })
        } else {
            for (workout in workouts) {
                addCard(root, workoutCard(workout), 12)
            }
            if (workouts.size >= 40) {
                root.addView(appText("仅显示最近 40 条运动记录。", 11f, palette.textSecondary))
            }
        }
        return scroll
    }

    private fun workoutCard(workout: LocalWorkout): View {
        val card = card(palette, 22, 16)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            background = roundedBg(palette.primaryContainer, 18)
        }
        circle.addView(iconView(R.drawable.ic_run, 20, palette.onPrimaryContainer), FrameLayout.LayoutParams(dp(20), dp(20)).apply {
            gravity = Gravity.CENTER
        })
        top.addView(circle)
        val titleColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        titleColumn.addView(appText(workout.title, 15f, palette.textPrimary, medium = true))
        titleColumn.addView(appText(formatEpoch(workout.startTs), 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        top.addView(titleColumn)
        top.addView(chip(
            when (workout.routeStatus) {
                "ok" -> "有轨迹"
                "failed" -> "轨迹失败"
                "pending" -> "待取轨迹"
                else -> "无轨迹"
            },
            if (workout.routeStatus == "ok") palette.successContainer else palette.chipNeutral,
            if (workout.routeStatus == "ok") palette.onSuccessContainer else palette.onChipNeutral
        ))
        card.addView(top)
        val statRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        statRow.addView(statCell(formatWorkoutDistance(workout.distanceMeters), "距离", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell(formatWorkoutDuration(workout.endTs - workout.startTs), "时长", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell(formatWorkoutPace(workout.avgPaceSecPerKm), "配速", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell(workout.avgHeartRate?.let { "$it" } ?: "—", "平均心率", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(statRow)
        card.addView(appText(
            "卡路里 ${workout.caloriesKcal?.let { String.format(Locale.US, "%.0f", it) } ?: "—"} kcal · 步数 ${workout.steps ?: "—"} · 来源 ${workout.sid ?: "小米云端"}",
            11f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        card.isClickable = true
        card.isFocusable = true
        Motion.pressFeedback(card, this)
        card.setOnClickListener { showWorkoutDetail(workout) }
        return card
    }

    private fun showWorkoutDetail(workout: LocalWorkout) {
        val repo = LocalHealthRepository(this)
        val points = repo.routePoints(workout.source, workout.startTs)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        content.addView(appText(workout.title, 20f, palette.textPrimary, bold = true))
        content.addView(appText(
            "${formatEpoch(workout.startTs)} – ${formatEpoch(workout.endTs)}",
            12f,
            palette.textSecondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        val summary = appText(
            "距离 ${formatWorkoutDistance(workout.distanceMeters)}\n" +
                "时长 ${formatWorkoutDuration(workout.endTs - workout.startTs)}\n" +
                "配速 ${formatWorkoutPace(workout.avgPaceSecPerKm)}\n" +
                "心率 ${workout.avgHeartRate ?: "—"} bpm（最高 ${workout.maxHeartRate ?: "—"}）\n" +
                "卡路里 ${workout.caloriesKcal?.let { String.format(Locale.US, "%.0f", it) } ?: "—"} kcal\n" +
                "步频 ${workout.avgCadenceSpm?.let { String.format(Locale.US, "%.0f", it) } ?: "—"} spm · 步数 ${workout.steps ?: "—"}\n" +
                "轨迹点 ${points.size} · 原始轨迹文件 ${workout.rawTrackPath?.let { File(it).name } ?: "未保存"}\n" +
                "数据来源：小米云端 · ${workout.sid ?: "未知设备"}",
            13f,
            palette.textPrimary,
            lineSpacing = 1.35f
        )
        summary.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) }
        content.addView(summary)
        val preview = RoutePreviewView(this)
        preview.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(220)
        ).apply { topMargin = dp(12) }
        preview.setPoints(points)
        content.addView(preview)
        addWorkoutCharts(content, workout, points)
        if (points.isNotEmpty()) {
            content.addView(appText(
                "离线轨迹预览（使用原始坐标；高德底图与 GCJ-02 转换尚未启用）",
                11f,
                palette.textSecondary
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            })
        }
        if (!workout.routeError.isNullOrBlank()) {
            content.addView(appText(
                "轨迹状态：${workout.routeError}",
                12f,
                palette.error
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
        }
        val calibrations = repo.calibrations(workout.source, workout.startTs)
        val active = calibrations.firstOrNull { it.active }
        if (active != null) {
            content.addView(appText(
                "已保存校准：道次 ${active.lane} · 比例 ${String.format(Locale.US, "%.5f", active.scale)} · 置信度 ${active.confidence?.let { String.format(Locale.US, "%.2f", it) } ?: "—"}",
                12f,
                palette.success
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
        }
        val calibrationActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        calibrationActions.addView(compactPill(
            if (active == null) "手动校准跑道" else "重新校准",
            palette.primary,
            palette.onPrimary
        ) {
            showManualCalibrationDialog(workout, points)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (active != null) {
            calibrationActions.addView(compactPill(
                "撤销校准",
                palette.errorContainer,
                palette.onErrorContainer
            ) {
                repo.setCalibrationActive(workout.source, workout.startTs, -1L)
                showSnackbar("已撤销校准；原始轨迹仍保留")
                showWorkoutDetail(workout)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            })
        }
        content.addView(calibrationActions)
        content.addView(appText(
            "校准结果独立保存，原始轨迹和原始摘要不会被修改。不同道次按道宽 1.22 米分别计算，不把所有道次当作 400 米。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        val scroll = ScrollView(this).apply { addView(content) }
        AlertDialog.Builder(this)
            .setTitle("运动详情")
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun addWorkoutCharts(
        content: LinearLayout,
        workout: LocalWorkout,
        points: List<LocalRoutePoint>
    ) {
        if (points.size < 2) return
        val repo = LocalHealthRepository(this)
        val cumulative = TrackCalibrationEngine.cumulativeMeters(points)
        fun chart(title: String, points: List<HealthChartPoint>, unit: String, color: Int) {
            if (points.isEmpty()) return
            content.addView(appText(title, 12f, palette.textSecondary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
            val view = HealthLineChartView(
                this, points, color, palette.outlineVariant, palette.textSecondary,
                unit, labelEvery = (points.size / 5).coerceAtLeast(1)
            )
            view.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150)
            )
            content.addView(view)
        }
        // Elevation from GPS points.
        val elevationPoints = points.mapNotNull { point ->
            point.altitudeMeters?.let {
                HealthChartPoint(
                    label = formatClockShort(point.timeSec),
                    value = it,
                    display = String.format(Locale.US, "%.0f m", it)
                )
            }
        }.let { if (it.size > 80) downsampleChartPoints(it, 80) else it }
        chart("海拔", elevationPoints, " m", palette.miOrange)

        // Pace derived from GPS time + cumulative distance (per km).
        val pacePoints = ArrayList<HealthChartPoint>()
        var lastIndex = 0
        for (i in 1 until points.size) {
            val dt = points[i].timeSec - points[lastIndex].timeSec
            val dd = cumulative[i] - cumulative[lastIndex]
            if (dt >= 5 && dd >= 3.0) {
                val pace = dt / (dd / 1000.0)
                if (pace in 120.0..1800.0) {
                    pacePoints += HealthChartPoint(
                        label = formatClockShort(points[i].timeSec),
                        value = pace,
                        display = formatWorkoutPace(pace)
                    )
                }
                lastIndex = i
            }
        }
        val sampledPace = if (pacePoints.size > 80) downsampleChartPoints(pacePoints, 80) else pacePoints
        chart("配速", sampledPace, " /km", palette.primary)

        // Heart rate from the local cloud samples inside the workout window.
        val hr = repo.heartRateSeries(workout.startTs, workout.endTs, 80)
        val hrPoints = hr.map {
            HealthChartPoint(
                label = formatClockShort(it.ts),
                value = it.bpm.toDouble(),
                display = "${it.bpm} bpm"
            )
        }
        chart("运动心率", hrPoints, " bpm", palette.dataTypeHeart)
    }

    private fun formatClockShort(sec: Long): String =
        Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm:ss"))

    private fun showManualCalibrationDialog(workout: LocalWorkout, points: List<com.misleep.bridge.data.local.LocalRoutePoint>) {
        if (points.size < 2) {
            showSnackbar("没有可用轨迹，无法校准", true)
            return
        }
        val cumulative = TrackCalibrationEngine.cumulativeMeters(points)
        val total = cumulative.last()
        val configs = LocalHealthRepository(this).trackConfigs()
        val selectedConfig = configs.firstOrNull()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        fun field(label: String, hint: String, inputType: Int = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL): EditText {
            content.addView(appText(label, 12f, palette.textSecondary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
            return EditText(this).apply {
                this.inputType = inputType
                this.hint = hint
                setTextColor(palette.textPrimary)
                setHintTextColor(palette.textSecondary)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = roundedBg(palette.surfaceContainer, 14, palette.outlineVariant, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                content.addView(this)
                this
            }
        }
        val startField = field("GPS 起始距离（米）", "0")
        startField.setText("0")
        val endField = field("GPS 结束距离（米）", String.format(Locale.US, "%.1f", total))
        endField.setText(String.format(Locale.US, "%.1f", total))
        val laneField = field("实际跑道道次", "1", InputType.TYPE_CLASS_NUMBER)
        laneField.setText("1")
        val actualField = field("实际距离（米，可填）", "例如 400")
        val lapsField = field("实际圈数（可填）", "例如 1")
        content.addView(appText(
            if (selectedConfig == null) {
                "当前没有跑道配置；使用默认 400 米 / 道宽 1.22 米。可在运动页保存跑道配置后复用。"
            } else {
                "使用跑道配置：${selectedConfig.name} · 第1道 ${selectedConfig.lane1LengthMeters} 米 · 道宽 ${selectedConfig.laneWidthMeters} 米"
            },
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        content.addView(appText(
            "总 GPS 距离 ${String.format(Locale.US, "%.1f", total)} 米。至少填写“实际距离”或“圈数”之一；同时填写时会校核两者是否一致。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        if (selectedConfig != null && selectedConfig.centerLat != null && selectedConfig.centerLon != null) {
            content.addView(compactPill(
                "自动匹配跑道（结果需确认）",
                palette.secondaryContainer,
                palette.onSecondaryContainer
            ) {
                val outcome = TrackAutoMatcher.autoMatch(points, selectedConfig)
                if (!outcome.matched) {
                    showSnackbar(outcome.message, true)
                    return@compactPill
                }
                startField.setText("0")
                endField.setText(String.format(Locale.US, "%.1f", total))
                laneField.setText(outcome.lane.toString())
                lapsField.setText(String.format(Locale.US, "%.2f", outcome.estimatedLaps))
                actualField.setText("")
                AlertDialog.Builder(this)
                    .setTitle("自动匹配结果（请确认）")
                    .setMessage(
                        outcome.message + "\n\n" +
                            "已把建议值填入下方输入框。请核对道次、圈数后点击“计算并确认”。" +
                            "\n\n注意：高德地图未启用，当前仅用本地跑道配置与 GPS 半径匹配；" +
                            "坐标系偏差和 GPS 误差可能导致误判。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("手动校准跑道")
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton("取消", null)
            .setPositiveButton("计算并确认", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val start = startField.text.toString().toDoubleOrNull()
            val end = endField.text.toString().toDoubleOrNull()
            val lane = laneField.text.toString().toIntOrNull()
            val actual = actualField.text.toString().toDoubleOrNull()
            val laps = lapsField.text.toString().toDoubleOrNull()
            if (start == null || end == null || lane == null) {
                showSnackbar("请填写起始距离、结束距离和道次", true)
                return@setOnClickListener
            }
            val outcome = TrackCalibrationEngine.compute(
                ManualCalibrationInput(
                    cumulativeMeters = cumulative,
                    startDistanceMeters = start,
                    endDistanceMeters = end,
                    lane = lane,
                    lapCount = laps,
                    actualDistanceMeters = actual,
                    lane1LengthMeters = selectedConfig?.lane1LengthMeters ?: 400.0,
                    laneWidthMeters = selectedConfig?.laneWidthMeters ?: 1.22
                )
            )
            if (!outcome.valid) {
                showSnackbar(outcome.message, true)
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("确认保存校准？")
                .setMessage(
                    outcome.message + "\n\n" +
                        "置信度 ${String.format(Locale.US, "%.2f", outcome.confidence)}" +
                        (if (outcome.needsConfirmation) "（该结果需要确认）" else "") +
                        "\n\n原始轨迹不会修改，校准结果会单独保存。"
                )
                .setNegativeButton("取消", null)
                .setPositiveButton("保存") { _, _ ->
                    val repo = LocalHealthRepository(applicationContext)
                    val id = repo.insertCalibration(
                        LocalTrackCalibration(
                            workoutSource = workout.source,
                            workoutStartTs = workout.startTs,
                            trackId = selectedConfig?.id,
                            lane = lane,
                            startDistanceMeters = start,
                            endDistanceMeters = end,
                            actualDistanceMeters = actual,
                            lapCount = laps,
                            scale = outcome.scale,
                            rmsErrorMeters = null,
                            confidence = outcome.confidence,
                            parametersJson = outcome.parametersJson,
                            active = true,
                            createdAt = System.currentTimeMillis()
                        )
                    )
                    repo.setCalibrationActive(workout.source, workout.startTs, id)
                    dialog.dismiss()
                    showSnackbar("校准已保存；原始轨迹未修改")
                    showWorkoutDetail(workout)
                }
                .show()
        }
    }

    private fun showTrackConfigDialog() {
        val repo = LocalHealthRepository(this)
        val existing = repo.trackConfigs()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        content.addView(appText(
            if (existing.isEmpty()) "尚无跑道配置。可手动输入区域中心与几何参数；高德地图选点将在配置 API Key 后接入。"
            else "已保存 ${existing.size} 个配置。当前使用最近更新的：${existing.first().name}",
            12f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ))
        fun field(label: String, hint: String, inputType: Int = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL): EditText {
            content.addView(appText(label, 12f, palette.textSecondary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
            return EditText(this).apply {
                this.inputType = inputType
                this.hint = hint
                setTextColor(palette.textPrimary)
                setHintTextColor(palette.textSecondary)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = roundedBg(palette.surfaceContainer, 14, palette.outlineVariant, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                content.addView(this)
                this
            }
        }
        val nameField = field("跑道名称", "例如 学校田径场", InputType.TYPE_CLASS_TEXT)
        nameField.setText(existing.firstOrNull()?.name ?: "")
        val latField = field("区域中心纬度（可填）", "例如 31.2304")
        latField.setText(existing.firstOrNull()?.centerLat?.let { it.toString() } ?: "")
        val lonField = field("区域中心经度（可填）", "例如 121.4737")
        lonField.setText(existing.firstOrNull()?.centerLon?.let { it.toString() } ?: "")
        val radiusField = field("区域半径（米，可填）", "例如 80")
        radiusField.setText(existing.firstOrNull()?.radiusMeters?.let { it.toString() } ?: "")
        val lanesField = field("道数", "8", InputType.TYPE_CLASS_NUMBER)
        lanesField.setText((existing.firstOrNull()?.laneCount ?: 8).toString())
        val widthField = field("道宽（米）", "1.22")
        widthField.setText((existing.firstOrNull()?.laneWidthMeters ?: 1.22).toString())
        val lane1Field = field("第 1 道长度（米）", "400")
        lane1Field.setText((existing.firstOrNull()?.lane1LengthMeters ?: 400.0).toString())
        val orientationField = field("方向角（度，可填）", "例如 0")
        orientationField.setText(existing.firstOrNull()?.orientationDegrees?.let { it.toString() } ?: "")
        val dialog = AlertDialog.Builder(this)
            .setTitle("跑道配置")
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameField.text.toString().trim()
            val laneCount = lanesField.text.toString().toIntOrNull()
            val width = widthField.text.toString().toDoubleOrNull()
            val lane1 = lane1Field.text.toString().toDoubleOrNull()
            if (name.isBlank()) {
                showSnackbar("请输入跑道名称", true)
                return@setOnClickListener
            }
            if (laneCount == null || laneCount !in 1..12) {
                showSnackbar("道数必须在 1–12 之间", true)
                return@setOnClickListener
            }
            if (width == null || width <= 0.5) {
                showSnackbar("道宽必须大于 0.5 米", true)
                return@setOnClickListener
            }
            if (lane1 == null || lane1 < 50.0) {
                showSnackbar("第 1 道长度必须至少 50 米", true)
                return@setOnClickListener
            }
            val now = System.currentTimeMillis()
            repo.insertTrackConfig(
                LocalTrackConfig(
                    name = name,
                    centerLat = latField.text.toString().toDoubleOrNull(),
                    centerLon = lonField.text.toString().toDoubleOrNull(),
                    radiusMeters = radiusField.text.toString().toDoubleOrNull(),
                    laneCount = laneCount,
                    laneWidthMeters = width,
                    orientationDegrees = orientationField.text.toString().toDoubleOrNull(),
                    lane1LengthMeters = lane1,
                    createdAt = now,
                    updatedAt = now
                )
            )
            dialog.dismiss()
            showSnackbar("跑道配置已保存")
            if (currentTab == 2) selectTab(2, save = false)
        }
    }

    private fun runWorkoutSyncNow() {
        if (workoutSyncInProgress) return
        workoutSyncInProgress = true
        liveIsland.show("正在同步运动", "连接小米云端", palette.primary)
        Thread {
            val result = XiaomiWorkoutSyncRunner(applicationContext).run(
                force = true,
                onProgress = { message ->
                    uiThread { liveIsland.show("正在同步运动", message, palette.primary) }
                }
            )
            uiThread {
                workoutSyncInProgress = false
                if (result.success) {
                    liveIsland.show("运动同步完成", result.message, palette.success, autoHideAfterMs = 5000L)
                    showSnackbar(result.message)
                    if (currentTab == 2) selectTab(2, save = false)
                } else {
                    liveIsland.show("运动同步异常", result.message, palette.error, autoHideAfterMs = 6000L)
                    showSnackbar("运动同步失败：${result.message}", true)
                }
            }
        }.start()
    }

    private fun formatWorkoutDistance(meters: Double?): String =
        if (meters == null || meters <= 0.0) "—" else String.format(Locale.US, "%.2f km", meters / 1000.0)

    private fun formatWorkoutDuration(seconds: Long): String {
        if (seconds <= 0) return "—"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun formatWorkoutPace(secondsPerKm: Double?): String {
        if (secondsPerKm == null || secondsPerKm <= 0.0) return "—"
        val total = secondsPerKm.toLong()
        return String.format(Locale.US, "%d'%02d\"", total / 60, total % 60)
    }

    private fun buildHistoryPage(): View {
        val (scroll, root) = pageShell()
        root.addView(pageHeader(
            "数据",
            "本地主库 · 同步历史 · 导出与迁移",
            R.drawable.ic_history,
            "刷新数据页"
        ) { selectTab(3, save = false) })
        val repo = LocalHealthRepository(this)
        val stats = repo.stats()
        val hub = card(palette, 24, 18, palette.surfaceContainer)
        hub.addView(sectionTitle("本地健康主库", R.drawable.ic_layers, palette))
        val statRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        statRow.addView(statCell("${stats["heart_rate"] ?: 0}", "心率", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell("${stats["workouts"] ?: 0}", "运动", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell("${stats["route_points"] ?: 0}", "轨迹点", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(statCell("${stats["calibrations"] ?: 0}", "校准", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hub.addView(statRow)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        actions.addView(compactPill("数据中心", palette.primary, palette.onPrimary) {
            startActivity(Intent(this, DataCenterActivity::class.java))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(compactPill("导入 ZIP", palette.primaryContainer, palette.onPrimaryContainer) {
            startActivity(Intent(this, ImportActivity::class.java))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        actions.addView(compactPill("导出备份", palette.secondaryContainer, palette.onSecondaryContainer) {
            beginExportLocalData()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        hub.addView(actions)
        hub.addView(compactPill(
            "恢复备份（合并导入 JSON）",
            palette.surfaceContainerHigh,
            palette.textPrimary
        ) { beginRestoreLocalData() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        hub.addView(appText(
            "本地主库包含云端心率、运动摘要、原始轨迹文件索引、跑道配置和校准记录。导出为 JSON 备份，不修改 Health Connect，也不会删除原数据。",
            11f,
            palette.textSecondary,
            lineSpacing = 1.25f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        addCard(root, hub, 16)

        val entries = historyStore.entries()
        if (entries.isEmpty()) {
            addCard(root, emptyStateCard(
                "暂无同步历史",
                "点击首页的“立即同步”运行一次 TEST 数据验证，或导入小米导出；结果会保存在这里。",
                "去首页"
            ) { selectTab(0) })
        } else {
            for (entry in entries) {
                addCard(root, historyCard(entry), 12)
            }
        }
        return scroll
    }

    private fun beginExportLocalData() {
        val repo = LocalHealthRepository(this)
        liveIsland.show("正在准备备份", "导出本地健康主库", palette.primary)
        Thread {
            val json = runCatching { repo.exportJson() }.getOrNull()
            uiThread {
                if (json == null) {
                    liveIsland.show("备份导出失败", "无法读取本地主库", palette.error, autoHideAfterMs = 5000L)
                    showSnackbar("本地备份导出失败", true)
                    return@uiThread
                }
                pendingExportJson = json
                val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(java.time.LocalDateTime.now())
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "misleep-local-backup-$stamp.json")
                }
                startActivityForResult(intent, REQUEST_CODE_EXPORT)
            }
        }.start()
    }

    private fun beginRestoreLocalData() {
        AlertDialog.Builder(this)
            .setTitle("恢复本地备份？")
            .setMessage(
                "选择一个由本应用导出的 JSON 备份。恢复会合并到本地主库：缺失的记录会补回，" +
                    "已有且更新的本地记录不会被覆盖；不会删除任何现有数据，也不会写入 Health Connect。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("选择备份") { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                }
                startActivityForResult(intent, REQUEST_CODE_RESTORE)
            }
            .show()
    }

    private fun historyCard(entry: SyncHistoryEntry): LinearLayout {
        val isImport = entry.kind == "import"
        val card = card(palette, 24, 16)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            background = roundedBg(if (entry.success) palette.primary else palette.error, 17)
        }
        circle.addView(
            iconView(
                if (entry.success) R.drawable.ic_check else R.drawable.ic_health,
                18,
                if (entry.success) palette.onPrimary else palette.onErrorContainer
            ),
            FrameLayout.LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.CENTER }
        )
        top.addView(circle)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        column.addView(appText(
            when {
                isImport -> "小米导出导入"
                entry.success && entry.kind == "xiaomi_cloud_heart_rate" -> "心率同步成功"
                entry.success && entry.kind == "xiaomi_cloud_workouts" -> "运动同步成功"
                entry.success && entry.kind == "xiaomi_cloud_sleep" -> "睡眠同步成功"
                entry.success -> "TEST 验证成功"
                else -> "同步失败"
            },
            14f,
            palette.textPrimary,
            medium = true
        ))
        column.addView(appText(formatDateTime(entry.timestamp), 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        top.addView(column)
        top.addView(chip(
            when {
                isImport -> "已导入"
                entry.success -> "成功"
                else -> "失败"
            },
            if (entry.success) palette.successContainer else palette.errorContainer,
            if (entry.success) palette.onSuccessContainer else palette.onErrorContainer
        ))
        card.addView(top)
        if (isImport) {
            card.addView(appText(
                "本地解包与解析 · 耗时 ${formatDuration(entry.durationMs)}",
                12f,
                palette.textSecondary
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
            card.addView(appText(
                entry.detail ?: "小米导出摘要已保存在应用私有目录，未修改 Health Connect。",
                12f,
                palette.textSecondary,
                lineSpacing = 1.3f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        } else {
            card.addView(appText("数据源：${entry.source} · 耗时 ${formatDuration(entry.durationMs)}", 12f, palette.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
            val stats = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            }
            stats.addView(statCell("${entry.written} 条", "写入", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            stats.addView(statCell("${entry.skipped} 条", "跳过", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            stats.addView(statCell("${entry.errors} 条", "错误", palette), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(stats)
        }
        if (!isImport && !entry.errorMessage.isNullOrBlank()) {
            val errorBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = roundedBg(palette.errorContainer, 14)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            }
            errorBox.addView(appText(entry.errorMessage, 12f, palette.onErrorContainer, lineSpacing = 1.3f))
            card.addView(errorBox)
        }
        return card
    }

    // ---------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------

    private fun buildSettingsPage(): View {
        val (scroll, root) = pageShell()
        root.addView(pageHeader("设置", "权限、同步、外观与数据管理"))

        // Health Connect
        val healthCard = card(palette, 28, 20)
        healthCard.addView(sectionTitle("Health Connect", R.drawable.ic_health, palette))
        healthCard.addView(spacer(12))
        healthCard.addView(settingInfoRow("SDK 状态", if (sdkAvailable()) "可用" else "不可用"))
        healthCard.addView(divider(palette))
        healthCard.addView(settingInfoRow(
            "全部健康数据权限",
            "${ALL_PERMISSIONS.count { checkPermission(it) }} / ${ALL_PERMISSIONS.size} 已授权"
        ))
        healthCard.addView(divider(palette))
        healthCard.addView(settingInfoRow("睡眠写入权限", if (checkPermission(WRITE_SLEEP)) "已授权" else "未授权"))
        healthCard.addView(divider(palette))
        healthCard.addView(settingInfoRow("睡眠读取权限", if (checkPermission(READ_SLEEP)) "已授权" else "未授权"))
        val permissionButton = pillButton(
            if (hasPermissions()) "打开 Health Connect 设置" else "管理 Health Connect 权限",
            R.drawable.ic_health,
            palette.primaryContainer,
            palette.onPrimaryContainer,
            palette,
            onClick = { manageHealthConnect() }
        )
        healthCard.addView(permissionButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(16) })
        addCard(root, healthCard)

        // Import
        val importCard = card(palette, 28, 20)
        importCard.addView(sectionTitle("数据导入", R.drawable.ic_layers, palette))
        importCard.addView(divider(palette))
        importCard.addView(settingActionRow(
            "导入小米加密导出",
            "需要 ZIP 密码；本地解包并显示全部文件与数据",
            null
        ) {
            startActivity(Intent(this, ImportActivity::class.java))
        })
        addCard(root, importCard)

        // Xiaomi account authorization
        val authCard = card(palette, 28, 20)
        authCard.addView(sectionTitle("账号授权", R.drawable.ic_health, palette))
        authCard.addView(divider(palette))
        authCard.addView(settingActionRow(
            "小米账号独立登录",
            "扫码会话 · Keystore 加密 · 心率/运动/睡眠云端同步",
            null
        ) {
            startActivity(Intent(this, XiaomiLoginActivity::class.java))
        })
        addCard(root, authCard)

        // Appearance
        val appearanceCard = card(palette, 28, 20)
        appearanceCard.addView(sectionTitle("外观", R.drawable.ic_moon, palette))
        appearanceCard.addView(divider(palette))
        appearanceCard.addView(settingActionRow(
            "主题",
            "跟随系统 / 浅色 / 深色",
            themeModeLabel(prefs.getInt(KEY_THEME_MODE, 0))
        ) { showThemeDialog() })
        addCard(root, appearanceCard)

        // Sync settings
        val syncCard = card(palette, 28, 20)
        syncCard.addView(sectionTitle("数据同步", R.drawable.ic_sync, palette))
        syncCard.addView(spacer(12))
        syncCard.addView(settingInfoRow("TEST 验证数据源", "内置模拟（验证后清理）"))
        syncCard.addView(divider(palette))
        syncCard.addView(settingInfoRow("支持类型", "${AllHealthType.entries.size} 类"))
        syncCard.addView(divider(palette))
        syncCard.addView(appText("真实心率/运动保存在本地主库，可在“健康”或“运动”页手动确认写入 Health Connect；TEST 验证仍使用内置模拟数据并在验证后清理。", 12f, palette.textSecondary, lineSpacing = 1.3f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
        syncCard.addView(divider(palette))
        val confirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val confirmText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        confirmText.addView(appText("同步前确认", 14f, palette.textPrimary, medium = true))
        confirmText.addView(appText("每次写入 TEST 数据前先询问", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        confirmRow.addView(confirmText)
        val confirmSwitch = Switch(this).apply {
            isChecked = prefs.getBoolean(KEY_CONFIRM_SYNC, true)
            buttonTintList = ColorStateList.valueOf(palette.primary)
            trackTintList = ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_checked),
                    intArrayOf(android.R.attr.state_checked)
                ),
                intArrayOf(
                    withAlpha(palette.outline, 0x66),
                    withAlpha(palette.primary, 0x88)
                )
            )
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(KEY_CONFIRM_SYNC, checked).apply()
            }
        }
        confirmRow.addView(confirmSwitch)
        syncCard.addView(confirmRow)
        syncCard.addView(divider(palette))
        val bgRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val bgText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bgText.addView(appText("后台心率同步", 14f, palette.textPrimary, medium = true))
        bgText.addView(appText("JobScheduler 周期任务，最短 15 分钟，系统可能延后", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        bgRow.addView(bgText)
        val bgSwitch = Switch(this).apply {
            isChecked = prefs.getBoolean(KEY_BACKGROUND_HR, false)
            buttonTintList = ColorStateList.valueOf(palette.primary)
            trackTintList = ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_checked),
                    intArrayOf(android.R.attr.state_checked)
                ),
                intArrayOf(
                    withAlpha(palette.outline, 0x66),
                    withAlpha(palette.primary, 0x88)
                )
            )
            setOnCheckedChangeListener { _, checked ->
                if (checked && CookieSessionManager(this@MainActivity).load() == null) {
                    isChecked = false
                    showSnackbar("请先完成小米账号独立登录并验证授权", true)
                    return@setOnCheckedChangeListener
                }
                if (checked) requestNotificationPermissionIfNeeded()
                prefs.edit().putBoolean(KEY_BACKGROUND_HR, checked).apply()
                val scheduler = HeartRateSyncScheduler(applicationContext)
                val ok = if (checked) scheduler.schedule() else {
                    scheduler.cancel()
                    true
                }
                if (!ok) {
                    isChecked = false
                    prefs.edit().putBoolean(KEY_BACKGROUND_HR, false).apply()
                    showSnackbar("后台调度注册失败", true)
                } else {
                    showSnackbar(if (checked) "已开启后台心率同步（≥15 分钟）" else "已关闭后台心率同步")
                }
            }
        }
        bgRow.addView(bgSwitch)
        syncCard.addView(bgRow)
        syncCard.addView(divider(palette))
        syncCard.addView(settingInfoRow("重复记录检测", "已启用"))
        syncCard.addView(divider(palette))
        syncCard.addView(settingInfoRow("验证后自动清理", "已启用"))
        addCard(root, syncCard)

        // Data center
        val dataCenterCard = card(palette, 28, 20)
        dataCenterCard.addView(sectionTitle("数据分类与管理", R.drawable.ic_layers, palette))
        dataCenterCard.addView(divider(palette))
        dataCenterCard.addView(settingActionRow(
            "数据中心",
            "查看分类、来源、质量、重复与异常记录；只读，不修改原始数据",
            null
        ) {
            startActivity(Intent(this, DataCenterActivity::class.java))
        })
        addCard(root, dataCenterCard)

        // Data cleanup
        val cleanupCard = card(palette, 28, 20)
        cleanupCard.addView(sectionTitle("数据清理", R.drawable.ic_layers, palette))
        cleanupCard.addView(spacer(8))
        cleanupCard.addView(settingActionRow("清理 TEST 健康记录", "只删除本应用写入且客户端 ID 标记 TEST 的记录", null) { confirmCleanupTestRecords() })
        cleanupCard.addView(divider(palette))
        cleanupCard.addView(settingActionRow("清除同步历史", "不影响 Health Connect 中的任何记录", null) { confirmClearHistory() })
        cleanupCard.addView(divider(palette))
        cleanupCard.addView(settingActionRow("重置同步状态与错误日志", "删除本地增量游标和错误日志", null) { confirmResetState() })
        cleanupCard.addView(divider(palette))
        cleanupCard.addView(settingActionRow("查看错误日志", "最近本地错误记录", null) { showErrorLogDialog() })
        addCard(root, cleanupCard)

        // About
        val aboutCard = card(palette, 28, 20)
        aboutCard.addView(sectionTitle("关于应用", R.drawable.ic_moon, palette))
        aboutCard.addView(spacer(12))
        aboutCard.addView(appText("MiSleep Bridge", 18f, palette.textPrimary, bold = true))
        aboutCard.addView(appText("版本 ${versionName()}", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        aboutCard.addView(appText(
            "把经过验证的健康数据写入 Android Health Connect。当前支持 ${AllHealthType.entries.size} 类健康数据；小米云端心率/运动/睡眠保存在本地主库，Health Connect 写入需手动确认；TEST 验证使用内置模拟数据并在验证后清理。",
            13f,
            palette.textSecondary,
            lineSpacing = 1.3f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        aboutCard.addView(divider(palette))
        aboutCard.addView(appText("包名：${packageName}", 12f, palette.textSecondary))
        val diagnosticButton = pillButton(
            "运行 Phase 7 完整诊断（TEST）",
            R.drawable.ic_check,
            palette.secondaryContainer,
            palette.onSecondaryContainer,
            palette,
            onClick = { requestFullDiagnostic() }
        )
        aboutCard.addView(diagnosticButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(50)
        ).apply { topMargin = dp(14) })
        aboutCard.addView(settingActionRow("查看最近诊断报告", "上次完整诊断的原始结果", null) { showLatestDiagnosticReport() })
        aboutCard.addView(divider(palette))
        aboutCard.addView(settingActionRow("隐私与权限说明", "Health Connect 的使用边界", null) {
            startActivity(Intent(this, RationaleActivity::class.java))
        })
        aboutCard.addView(divider(palette))
        aboutCard.addView(settingActionRow("支持开发者", "赞赏码、Bug 反馈与维护者在线时间", null) {
            showSupportDeveloperDialog()
        })
        addCard(root, aboutCard)

        return scroll
    }

    private fun showSupportDeveloperDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
            background = roundedBg(
                palette.surface,
                28,
                withAlpha(palette.outlineVariant, 0x66),
                1f
            )
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headerIcon = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            background = roundedBg(palette.primaryContainer, 22)
        }
        headerIcon.addView(
            iconView(R.drawable.ic_health, 22, palette.onPrimaryContainer),
            FrameLayout.LayoutParams(dp(22), dp(22)).apply { gravity = Gravity.CENTER }
        )
        header.addView(headerIcon)
        val headerText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { marginStart = dp(12) }
        }
        headerText.addView(appText("支持开发者", 20f, palette.textPrimary, bold = true))
        headerText.addView(appText("感谢每一份鼓励", 12f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        })
        header.addView(headerText)
        container.addView(header)

        // Reward image card (original image, not modified)
        val imageCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(10))
            background = roundedBg(
                palette.surfaceContainer,
                22,
                withAlpha(palette.outlineVariant, 0x55),
                1f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        }
        val bitmap = runCatching {
            assets.open("wechat_reward_qr.png").use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
        if (bitmap != null) {
            val image = ImageView(this).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                contentDescription = "微信赞赏码"
            }
            imageCard.addView(image, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        } else {
            imageCard.addView(appText("赞赏码图片未找到", 13f, palette.error))
        }
        imageCard.addView(appText("微信赞赏码 · 原图展示，未调整档位", 11f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            gravity = Gravity.CENTER
        })
        container.addView(imageCard)

        fun sectionCard(title: String, iconRes: Int, body: String): LinearLayout {
            val cardView = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = roundedBg(
                    palette.surfaceContainer,
                    20,
                    withAlpha(palette.outlineVariant, 0x55),
                    1f
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            }
            cardView.addView(sectionTitle(title, iconRes, palette))
            cardView.addView(appText(body, 12.5f, palette.textSecondary, lineSpacing = 1.35f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
            return cardView
        }

        // 赞赏说明
        val rewardCard = sectionCard(
            "赞赏说明",
            R.drawable.ic_health,
            "MiSleep Bridge 是一个由个人发起、AI 辅助开发的开源项目。\n\n" +
                "如果你认可这个项目，欢迎通过微信赞赏支持后续开发与维护。赞赏完全自愿，不影响任何功能。"
        )
        val tierRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        tierRow.addView(chip(
            "1 元档 × 1",
            palette.primaryContainer,
            palette.onPrimaryContainer
        ))
        tierRow.addView(chip(
            "0.01 元档 × 5",
            palette.secondaryContainer,
            palette.onSecondaryContainer
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        })
        rewardCard.addView(tierRow)
        container.addView(rewardCard)

        // Bug 反馈
        val bugCard = sectionCard(
            "Bug 反馈",
            R.drawable.ic_info,
            "如果使用过程中发现 Bug，请优先通过 GitHub Issues 提交反馈，并尽可能附上："
        )
        val items = listOf("App 版本号", "设备型号及系统版本", "问题描述", "必要的脱敏日志")
        for (item in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }
            row.addView(appText("•", 13f, palette.primary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(16), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            row.addView(appText(item, 12.5f, palette.textPrimary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            })
            bugCard.addView(row)
        }
        bugCard.addView(appText(
            "若提交后长时间未得到回复，可选择微信赞赏码中的 0.01 元档位，并在赞赏留言中附上 GitHub Issue 编号及问题简述，作为备用提醒渠道。\n\n" +
                "赞赏属于自愿支持，并非问题处理费用，也不影响问题处理优先级。\n\n" +
                "请勿在赞赏留言中提交账号、密码、Token 或个人健康数据。",
            12.5f,
            palette.textSecondary,
            lineSpacing = 1.35f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        container.addView(bugCard)

        // 维护者在线时间
        container.addView(sectionCard(
            "维护者在线时间",
            R.drawable.ic_history,
            "本项目由个人维护，开发者目前仍在校就读，无法保证全天在线。\n\n" +
                "反馈通常会在有空闲时间时集中处理，可能出现数日甚至更长时间的回复延迟。\n\n" +
                "考试期间、学校管理期间及其他特殊情况可能暂停维护，敬请谅解。"
        ))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(container)
        }
        var dialog: AlertDialog? = null
        val closeButton = pillButton(
            "关闭",
            null,
            palette.primary,
            palette.onPrimary,
            palette
        ) { dialog?.dismiss() }
        container.addView(closeButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(14) })
        val created = AlertDialog.Builder(this)
            .setView(scroll)
            .create()
        dialog = created
        created.show()
        created.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun settingInfoRow(title: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            addView(appText(title, 14f, palette.textPrimary).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(appText(value, 13f, palette.textSecondary, medium = true))
        }

    private fun settingActionRow(
        title: String,
        subtitle: String,
        value: String? = null,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10), 0, dp(10))
        background = rippleBg(
            roundedBg(Color.TRANSPARENT, 14),
            withAlpha(palette.primary, 32)
        )
        isClickable = true
        isFocusable = true
        contentDescription = title
        setOnClickListener { onClick() }
        val column = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        column.addView(appText(title, 14f, palette.textPrimary, medium = true))
        if (subtitle.isNotEmpty()) {
            column.addView(appText(subtitle, 12f, palette.textSecondary, lineSpacing = 1.2f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            })
        }
        addView(column)
        if (value != null) {
            addView(appText(value, 13f, palette.textSecondary, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
            })
        }
        addView(iconView(R.drawable.ic_chevron_right, 18, palette.textSecondary))
    }

    private fun themeModeLabel(mode: Int): String = when (mode) {
        1 -> "浅色"
        2 -> "深色"
        else -> "跟随系统"
    }

    private fun showThemeDialog() {
        val modes = arrayOf("跟随系统", "浅色", "深色")
        val current = prefs.getInt(KEY_THEME_MODE, 0).coerceIn(0, 2)
        AlertDialog.Builder(this)
            .setTitle("外观")
            .setSingleChoiceItems(modes, current) { dialog, which ->
                dialog.dismiss()
                setThemeMode(which)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun setThemeMode(mode: Int) {
        prefs.edit().putInt(KEY_THEME_MODE, mode).apply()
        if (Build.VERSION.SDK_INT >= 31) {
            val manager = getSystemService(UiModeManager::class.java)
            manager.setApplicationNightMode(
                when (mode) {
                    1 -> UiModeManager.MODE_NIGHT_NO
                    2 -> UiModeManager.MODE_NIGHT_YES
                    else -> UiModeManager.MODE_NIGHT_AUTO
                }
            )
            // MIUI applies the app-specific night mode asynchronously. Give it
            // a short moment before rebuilding the Activity so the recreated
            // Activity resolves values-night instead of the old day resource.
            window.decorView.postDelayed({
                if (!isFinishing && !isDestroyed) recreate()
            }, 450)
        } else {
            showSnackbar("当前系统版本仅支持跟随系统深色模式", true)
        }
    }

    // ---------------------------------------------------------------------
    // Permission / sync actions
    // ---------------------------------------------------------------------

    private fun sdkAvailable(): Boolean =
        HealthConnectClient.getSdkStatus(applicationContext) == HealthConnectClient.SDK_AVAILABLE

    private fun checkPermission(permission: String): Boolean =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun hasPermissions(): Boolean =
        ALL_PERMISSIONS.all { checkPermission(it) }

    private fun hasSleepPermissions(): Boolean =
        SLEEP_PERMISSIONS.all { checkPermission(it) }

    private fun confirmHeartRateWriteToHealthConnect() {
        if (!sdkAvailable()) {
            showSnackbar("Health Connect 当前不可用", true)
            return
        }
        if (!hasPermissions()) {
            showSnackbar("请先授予全部 Health Connect 权限", true)
            return
        }
        val latest = LocalHealthRepository(this).latestHeartRate()
        if (latest == null) {
            showSnackbar("本地主库暂无心率样本", true)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("写入真实心率到 Health Connect？")
            .setMessage(
                "将把本地主库最近 7 天的心率写入 Health Connect，记录来源为本应用（misleep-xiaomi-*）。\n\n" +
                    "不会删除其他应用的心率记录；本地主库保持不变。重复写入会更新本应用自己的同一日期记录。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("确认写入") { _, _ -> writeHeartRatesToHealthConnect() }
            .show()
    }

    private fun writeHeartRatesToHealthConnect() {
        liveIsland.show("正在写入心率", "Health Connect", palette.primary)
        Thread {
            val result = HealthConnectLocalWriter(applicationContext).writeHeartRates(7)
            uiThread {
                liveIsland.show(
                    if (result.success) "心率已写入" else "心率写入未完成",
                    result.message,
                    if (result.success) palette.success else palette.error,
                    autoHideAfterMs = 6000L
                )
                showSnackbar(result.message, !result.success)
            }
        }.start()
    }

    private fun confirmWorkoutWriteToHealthConnect() {
        if (!sdkAvailable()) {
            showSnackbar("Health Connect 当前不可用", true)
            return
        }
        if (!hasPermissions()) {
            showSnackbar("请先授予全部 Health Connect 权限", true)
            return
        }
        if (!checkPermission(AllHealthPermissions.ROUTE_WRITE)) {
            AlertDialog.Builder(this)
                .setTitle("需要运动路线写入权限")
                .setMessage(
                    "把 GPS 轨迹写入 Health Connect 还需要额外授权“运动路线”（android.permission.health.WRITE_EXERCISE_ROUTE）。\n\n" +
                        "不授权也可以只写入运动摘要、距离和热量，轨迹仅保留在本地主库。"
                )
                .setNegativeButton("只写摘要") { _, _ -> writeWorkoutsToHealthConnect() }
                .setPositiveButton("去授权") { _, _ ->
                    pendingAction = PendingAction.WRITE_WORKOUTS
                    pendingPermissions = setOf(AllHealthPermissions.ROUTE_WRITE)
                    requestPermissions(
                        arrayOf(AllHealthPermissions.ROUTE_WRITE),
                        REQUEST_CODE_ROUTE
                    )
                }
                .show()
            return
        }
        val repo = LocalHealthRepository(this)
        if (repo.recentWorkouts(1).isEmpty()) {
            showSnackbar("本地主库暂无运动记录", true)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("写入真实运动到 Health Connect？")
            .setMessage(
                "将把本地主库最近的运动摘要、距离、热量和可用 GPS 轨迹写入 Health Connect，记录来源为本应用（misleep-xiaomi-*）。\n\n" +
                    "不会删除其他应用的运动记录；原始轨迹和本地主库不会被修改。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("确认写入") { _, _ -> writeWorkoutsToHealthConnect() }
            .show()
    }

    private fun writeWorkoutsToHealthConnect() {
        liveIsland.show("正在写入运动", "Health Connect", palette.primary)
        Thread {
            val result = HealthConnectLocalWriter(applicationContext).writeWorkouts(50)
            uiThread {
                liveIsland.show(
                    if (result.success) "运动已写入" else "运动写入未完成",
                    result.message,
                    if (result.success) palette.success else palette.error,
                    autoHideAfterMs = 6000L
                )
                showSnackbar(result.message, !result.success)
            }
        }.start()
    }

    private fun onSyncNow() {
        if (syncInProgress) return
        if (!sdkAvailable()) {
            showSnackbar("Health Connect 当前不可用，无法同步", true)
            return
        }
        if (!hasPermissions()) {
            pendingAction = PendingAction.RUN_SYNC
            pendingPermissions = ALL_PERMISSIONS
            requestPermissions(ALL_PERMISSIONS.toTypedArray(), REQUEST_CODE)
            return
        }
        if (prefs.getBoolean(KEY_CONFIRM_SYNC, true)) {
            AlertDialog.Builder(this)
                .setTitle("开始 TEST 数据验证？")
                .setMessage(
                    "当前 Health Connect 写入源为 TEST 全部健康数据（内置模拟）。已解包的小米导出数据只读展示，不会在本次操作中写入。\n\n" +
                        "本次会写入 ${AllHealthType.entries.size} 类明确标记为 TEST 的健康记录，验证增量同步、重复跳过和回读，完成后自动删除。不会把 TEST 数据当作真实健康记录。"
                )
                .setNegativeButton("取消", null)
                .setPositiveButton("开始") { _, _ -> beginUserSync() }
                .show()
        } else {
            beginUserSync()
        }
    }

    private fun beginUserSync() {
        if (syncInProgress) return
        syncInProgress = true
        selectTab(0, save = false)
        Thread {
            val result = AllHealthSyncRunner(applicationContext).run()
            uiThread {
                syncInProgress = false
                val entry = SyncHistoryEntry(
                    timestamp = OffsetDateTime.now().toString(),
                    source = "TEST 全部健康数据（${AllHealthType.entries.size} 类）",
                    written = result.written,
                    skipped = result.skipped,
                    errors = result.errors,
                    durationMs = result.durationMs,
                    success = result.success,
                    errorMessage = result.errorMessage
                )
                historyStore.add(entry)
                selectTab(0, save = false)
                if (result.success) {
                    showSnackbar("TEST 数据验证完成：写入 ${result.written} 条，跳过 ${result.skipped} 条重复，已清理")
                } else {
                    showSnackbar("同步失败：${result.errorMessage ?: "未知错误"}", true)
                }
            }
        }.start()
    }

    private fun requestFullDiagnostic() {
        if (diagnosticInProgress) return
        if (!sdkAvailable()) {
            showSnackbar("Health Connect 当前不可用", true)
            return
        }
        if (!hasSleepPermissions()) {
            pendingAction = PendingAction.FULL_DIAGNOSTIC
            pendingPermissions = SLEEP_PERMISSIONS
            requestPermissions(SLEEP_PERMISSIONS.toTypedArray(), REQUEST_CODE)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("运行 Phase 7 完整诊断？")
            .setMessage("诊断会短暂写入明确标记 TEST 的模拟睡眠记录，验证写入、回读、删除和错误路径，完成后自动清理。不会影响真实记录。")
            .setNegativeButton("取消", null)
            .setPositiveButton("运行") { _, _ -> beginFullDiagnostic() }
            .show()
    }

    private fun beginFullDiagnostic() {
        if (diagnosticInProgress) return
        diagnosticInProgress = true
        runningDialog = AlertDialog.Builder(this)
            .setTitle("正在运行完整诊断")
            .setMessage("正在验证 Phase 6 core、Health Connect 写入、回读、删除和错误路径…")
            .setCancelable(false)
            .create()
        runningDialog?.show()
        Thread {
            val report = try {
                IntegrationTestRunner(applicationContext).runFullTest()
            } catch (t: Throwable) {
                "P7_FATAL=${t.javaClass.name}: ${t.message}"
            }
            uiThread {
                diagnosticInProgress = false
                runningDialog?.dismiss()
                runningDialog = null
                showTextDialog("Phase 7 完整诊断结果", report)
            }
        }.start()
    }

    private fun manageHealthConnect() {
        if (!sdkAvailable()) {
            showSnackbar("Health Connect 当前不可用", true)
            return
        }
        if (!hasPermissions()) {
            pendingAction = PendingAction.MANAGE_PERMISSIONS
            pendingPermissions = ALL_PERMISSIONS
            requestPermissions(ALL_PERMISSIONS.toTypedArray(), REQUEST_CODE)
            return
        }
        openHealthConnectSettings()
    }

    private fun openHealthConnectSettings() {
        try {
            startActivity(HealthConnectClient.getHealthConnectManageDataIntent(this))
        } catch (t: Throwable) {
            try {
                startActivity(Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                ))
            } catch (_: Throwable) {
                showSnackbar("无法打开 Health Connect 设置：${t.message}", true)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_BLE) {
            val granted = grantResults.isNotEmpty() && grantResults.all {
                it == PackageManager.PERMISSION_GRANTED
            }
            if (granted) {
                beginBleScan()
            } else {
                showSnackbar("未授予蓝牙权限，无法扫描心率广播", true)
            }
            return
        }
        if (requestCode == REQUEST_CODE_ROUTE) {
            val granted = checkPermission(AllHealthPermissions.ROUTE_WRITE)
            if (granted) {
                confirmWorkoutWriteToHealthConnect()
            } else {
                showSnackbar("未授予运动路线权限，将只写入运动摘要", true)
                writeWorkoutsToHealthConnect()
            }
            return
        }
        if (requestCode != REQUEST_CODE) return
        val missing = pendingPermissions.filter { !checkPermission(it) }
        if (missing.isNotEmpty()) {
            pendingAction = PendingAction.NONE
            showSnackbar("授权未完成，仍缺少：${missing.joinToString("、")}", true)
            selectTab(currentTab, save = false)
            return
        }
        when (pendingAction) {
            PendingAction.RUN_SYNC -> {
                pendingAction = PendingAction.NONE
                onSyncNow()
            }
            PendingAction.MANAGE_PERMISSIONS -> {
                pendingAction = PendingAction.NONE
                openHealthConnectSettings()
            }
            PendingAction.FULL_DIAGNOSTIC -> {
                pendingAction = PendingAction.NONE
                requestFullDiagnostic()
            }
            PendingAction.WRITE_WORKOUTS -> {
                pendingAction = PendingAction.NONE
                confirmWorkoutWriteToHealthConnect()
            }
            PendingAction.NONE -> {
                selectTab(currentTab, save = false)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Cleanup / dialogs
    // ---------------------------------------------------------------------

    private fun confirmCleanupTestRecords() {
        if (!sdkAvailable()) {
            showSnackbar("Health Connect 当前不可用", true)
            return
        }
        if (!hasPermissions()) {
            pendingAction = PendingAction.NONE
            pendingPermissions = ALL_PERMISSIONS
            requestPermissions(ALL_PERMISSIONS.toTypedArray(), REQUEST_CODE)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清理 TEST 健康记录？")
            .setMessage("只删除 Health Connect 中来源为本应用且客户端 ID 含 TEST 的全部健康记录，不会触碰真实记录或其他应用的数据。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清理") { _, _ ->
                Thread {
                    try {
                        val count = HealthConnectAllHealthInspector(applicationContext).deleteAllHealthTestRecords()
                        uiThread {
                            showSnackbar("已清理 $count 条 TEST 健康记录")
                            selectTab(currentTab, save = false)
                        }
                    } catch (t: Throwable) {
                        uiThread { showSnackbar("清理失败：${t.message}", true) }
                    }
                }.start()
            }
            .show()
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle("清除同步历史？")
            .setMessage("只会清除本机 UI 中保存的同步摘要，不会影响 Health Connect 里的任何健康记录。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清除") { _, _ ->
                historyStore.clear()
                showSnackbar("同步历史已清除")
                selectTab(currentTab, save = false)
            }
            .show()
    }

    private fun confirmResetState() {
        AlertDialog.Builder(this)
            .setTitle("重置同步状态与错误日志？")
            .setMessage("会删除本地增量游标、演示同步状态和错误日志，不删除 Health Connect 里的健康记录，也不清除同步历史。")
            .setNegativeButton("取消", null)
            .setPositiveButton("重置") { _, _ ->
                val files = listOf(
                    "phase7_sync_state.json",
                    "phase7_error_state.json",
                    "phase7_errors.jsonl",
                    "phase8_demo_state.json",
                    "phase8_demo_errors.jsonl",
                    "phase9_all_health_state.json",
                    "phase9_all_health_errors.jsonl",
                    "phase9_all_health_report.txt"
                )
                files.forEach { File(filesDir, it).delete() }
                showSnackbar("同步状态与错误日志已重置")
                selectTab(currentTab, save = false)
            }
            .show()
    }

    private fun showErrorLogDialog() {
        val names = listOf(
            "phase7_errors.jsonl",
            "phase8_demo_errors.jsonl",
            "phase9_all_health_errors.jsonl",
            "phase14_xiaomi_cloud_errors.jsonl",
            "phase15_heart_rate_errors.jsonl",
            "phase16_workout_errors.jsonl"
        )
        val sb = StringBuilder()
        for (name in names) {
            val file = File(filesDir, name)
            if (file.exists()) {
                val lines = file.readLines().filter { it.isNotBlank() }
                if (lines.isNotEmpty()) {
                    sb.appendLine("== $name (${lines.size} 条) ==")
                    lines.takeLast(30).forEach { sb.appendLine(it) }
                    sb.appendLine()
                }
            }
        }
        if (sb.isBlank()) sb.appendLine("暂无错误日志。")
        showTextDialog("错误日志", sb.toString())
    }

    private fun showLatestDiagnosticReport() {
        val file = File(filesDir, "phase7_integration_report.txt")
        if (!file.exists()) {
            showSnackbar("还没有诊断报告，请先运行完整诊断")
            return
        }
        showTextDialog("最近诊断报告", file.readText())
    }

    private fun showTextDialog(title: String, text: String) {
        val view = TextView(this).apply {
            this.text = text
            setTextColor(palette.textPrimary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(view) }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    // ---------------------------------------------------------------------
    // Small helpers
    // ---------------------------------------------------------------------

    private fun compactPill(
        text: String,
        bg: Int,
        fg: Int,
        onClick: () -> Unit
    ): TextView = appText(text, 12f, fg, medium = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = rippleBg(roundedBg(bg, 22), withAlpha(fg, 44))
        isClickable = true
        isFocusable = true
        contentDescription = text
        setOnClickListener { onClick() }
        Motion.pressFeedback(this, context)
    }

    /** UI-thread post that is ignored after the Activity has been destroyed. */
    private fun uiThread(block: () -> Unit) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            block()
        }
    }

    private fun showSnackbar(message: String, error: Boolean = false) {
        snackbar.text = message
        snackbar.background = roundedBg(
            if (error) palette.error else if (palette.isNight) Color.parseColor("#E6E0E9") else Color.parseColor("#322F35"),
            16
        )
        snackbar.setTextColor(
            if (error) palette.onErrorContainer else if (palette.isNight) Color.parseColor("#322F35") else Color.parseColor("#F5EFF7")
        )
        snackbar.visibility = View.VISIBLE
        // Cancel a previous hide animation so its end action cannot hide the
        // new message after this call.
        snackbar.animate().cancel()
        if (!Motion.reducedMotion(this)) {
            snackbar.alpha = 0f
            snackbar.translationY = dp(12).toFloat()
            snackbar.animate().alpha(1f).translationY(0f).setDuration(180L).start()
        } else {
            snackbar.alpha = 1f
            snackbar.translationY = 0f
        }
        snackbarHideRunnable?.let { snackbar.removeCallbacks(it) }
        val runnable = Runnable {
            if (Motion.reducedMotion(this)) {
                snackbar.visibility = View.GONE
            } else {
                snackbar.animate().alpha(0f).translationY(dp(8).toFloat()).setDuration(160L)
                    .withEndAction {
                        if (snackbar.alpha <= 0.01f) snackbar.visibility = View.GONE
                    }.start()
            }
        }
        snackbarHideRunnable = runnable
        snackbar.postDelayed(runnable, 3200)
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "0.8.0-debug"
    } catch (_: Throwable) {
        "0.8.0-debug"
    }

    private fun formatDateTime(iso: String): String = try {
        val zoned = OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
        val time = zoned.format(DateTimeFormatter.ofPattern("HH:mm"))
        if (zoned.toLocalDate() == java.time.LocalDate.now()) "今天 $time"
        else "${zoned.monthValue}月${zoned.dayOfMonth}日 $time"
    } catch (_: Throwable) {
        iso
    }

    private fun formatDuration(ms: Long): String =
        if (ms < 1000) "${ms}ms" else String.format(Locale.US, "%.1fs", ms / 1000.0)

    private fun formatClock(time: java.time.LocalDateTime): String =
        time.format(DateTimeFormatter.ofPattern("HH:mm"))

    private fun formatSleepDuration(seconds: Long): String {
        if (seconds <= 0) return "0 分钟"
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return if (hours > 0) "${hours}小时${minutes}分钟" else "${minutes}分钟"
    }

    private fun stageLabel(stage: Int): String = when (stage) {
        SleepSessionRecord.STAGE_TYPE_AWAKE -> "清醒"
        SleepSessionRecord.STAGE_TYPE_LIGHT -> "浅睡"
        SleepSessionRecord.STAGE_TYPE_DEEP -> "深睡"
        SleepSessionRecord.STAGE_TYPE_REM -> "快速眼动"
        SleepSessionRecord.STAGE_TYPE_SLEEPING -> "睡眠"
        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "离床"
        SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> "卧床清醒"
        else -> "未知"
    }

    private fun stageColor(stage: Int): Int = when (stage) {
        SleepSessionRecord.STAGE_TYPE_AWAKE -> palette.stageAwake
        SleepSessionRecord.STAGE_TYPE_LIGHT -> palette.stageLight
        SleepSessionRecord.STAGE_TYPE_DEEP -> palette.stageDeep
        SleepSessionRecord.STAGE_TYPE_REM -> palette.stageRem
        else -> palette.outline
    }
}
