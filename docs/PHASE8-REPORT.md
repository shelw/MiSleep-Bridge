# MiSleep Bridge 0.8.0 — UI 重构报告

## 1. 目标与范围

本阶段把 Phase 7 的测试型界面升级为正式消费级 Android 应用，同时保留：

- Phase 3 验证过的 Health Connect 写入链路；
- Phase 6 的睡眠中间模型、解析器、校验器、增量同步和去重逻辑；
- Phase 7 的 `HealthConnectSleepWriter`、`HealthConnectSleepMapper` 和完整
  Android 集成诊断。

版本：`0.8.0-debug`（`com.misleep.bridge`，versionCode 8）。

## 2. Material 3 设计实现

### 2.1 视觉与主题

- 浅色主题以白色、浅紫色为主：背景 `#F8F5FF`，卡片 `#FFFFFF`，主色
  `#6750A4`，主色容器 `#EADDFF`，辅助容器 `#E8DEF8`。
- 深色主题使用 `values-night/colors.xml`：背景 `#141218`，卡片 `#1D1B20`，
  主色 `#D0BCFF`。
- 卡片圆角 24–28dp，按钮 28dp 胶囊形，卡片边框 1dp、低对比度描边。
- 统一间距：页面左右 20dp，卡片内边距 16–24dp，区块间距 12–20dp。
- 统一字体层级：页面标题 26sp、卡片标题 17–21sp、正文 13–15sp、
  辅助信息 11–12sp。
- 统一使用内置矢量图标（首页、床、历史、设置、月亮、勾选、同步、图层、
  心形、箭头等）。
- 使用自定义 `RippleDrawable` 提供触控反馈。
- 浅色/深色、启动器图标、状态栏与导航栏颜色均由资源管理器按当前
  configuration 解析。

### 2.2 实现说明

受 arm64 开发环境限制（SDK 自带 `aapt2` 为 x86_64 无法执行），本工程沿用
arm64 Ubuntu `aapt` 编译资源，并以平台控件 + Material 3 设计 token 实现视觉
体系；没有引入 `com.google.android.material` 组件库。颜色角色、形状、
层级、排版、触控反馈和深色模式均按 Material 3 规范组织。

## 3. 页面与功能

### 3.1 首页

- 应用名称、Logo、设置入口。
- 渐变状态横幅：显示 Health Connect 是否可用/已授权，以及当前是否已连接。
  小米运动健康明确显示“待接入”。
- “最近一次同步”卡片：显示状态、时间、写入数、跳过数、错误数、数据源、耗时。
- “数据来源”卡片：小米运动健康（待接入）和 Health Connect（已验证/待授权/
  不可用）。
- **立即同步**：首次弹出确认对话框，说明当前只有 TEST 数据；确认后通过
  `UserSyncRunner` 执行写入、增量同步、重复重放校验、回读和自动清理。
- **同步历史**快捷入口及最近同步记录列表。
- 底部显式提示：当前仅内置 TEST 模拟数据源，真实小米睡眠数据尚未接入。

### 3.2 睡眠数据

- 从 Health Connect 读取 **仅本应用来源** 的 `SleepSessionRecord`（分页读取）。
- 有记录时显示：
  - 日期、标题、TEST 标识；
  - 起止时间、时长、数据来源 `MiSleep Bridge`；
  - 按时间比例着色的睡眠阶段条；
  - 每个阶段的类型、开始时间、时长。
- 无真实数据时显示明确空状态：“暂无真实睡眠数据”，并说明 TEST 数据会在验证
  后清理。
- 当前数据源仍显示“小米运动健康（待接入）”。

### 3.3 同步历史

- 每条记录显示状态（成功/失败）、时间、数据源、耗时、写入数、跳过数、
  错误数；存在错误时显示错误文本。
- 历史保存在本机 `SharedPreferences`，只包含 UI 摘要，不包含原始健康数据。
- 最多保留 50 条。

### 3.4 设置

- **Health Connect**：SDK 状态、写入权限、读取权限；“管理 Health Connect
  权限/打开 Health Connect 设置”按钮会按当前状态请求权限或打开系统页面。
- **外观**：跟随系统 / 浅色 / 深色；默认首次安装为浅色主题。
- **数据同步**：当前数据源（TEST JSON 内置模拟）、同步前确认开关、重复检测和
  自动清理状态说明。
- **数据清理**：
  - 清理 TEST 睡眠记录（仅本应用且标题/备注/clientRecordId 含 TEST 的记录）；
  - 清除同步历史；
  - 重置同步状态与错误日志；
  - 查看错误日志。
- **关于应用**：版本、包名、说明、运行 Phase 7 完整诊断（TEST）、查看最近
  诊断报告、隐私与权限说明。

### 3.5 深色模式

- 默认主题为浅色（首次启动时写入 `theme_mode=1`）。
- 设置中可切换“跟随系统 / 浅色 / 深色”。
- MIUI 的应用级夜间模式异步生效，因此切换后延迟 450ms 重建 Activity，
  实测浅色↔深色可立即切换且资源正确。

## 4. 核心逻辑保持

未修改：

- `/root/workspace/misleep-bridge` 的 Phase 6 核心与 22 项测试；
- `HealthConnectSleepWriter`；
- `HealthConnectSleepMapper`；
- `IntegrationTestRunner.runFullTest()` 及其诊断流程；
- Phase 3 原始工程与 APK。

新增/调整：

- `HealthConnectSleepInspector` 新增只读的 `readAllAppRecords()` 和
  `isTestRecord()`、`deleteTestRecords()`；原有按 clientRecordId 读取/删除行为
  保留。
- 新增 `UserSyncRunner`：独立的 UI TEST 同步运行器，复用 Phase 6 core 与
  Phase 7 writer/inspector，不改变原集成诊断。
- 新增 UI 历史存储、页面构建和主题资源。

## 5. 真机验证

设备：Redmi K90 Pro Max，Android 17，HyperOS `OS4.0`，小米运动健康 3.62.0。

### 5.1 构建与安装

- `./build-apk.sh` 成功；
- APK：`build/MiSleepBridge-0.8.0-debug.apk`；
- 安装版本：`versionCode=8`、`versionName=0.8.0-debug`；
- 保留原有 Health Connect 读写权限（已授权）。

### 5.2 立即同步（TEST JSON）

设备日志 `MiSleepUI`：

```text
first fetched=2 written=2 updated=0 skipped=0 errors=0
second fetched=0 written=0 errors=0
replay fetched=2 written=0 skipped=2 errors=0
readback=2
SUCCESS=true
written=2 skipped=2 errors=0 durationMs=64
```

UI 显示“同步成功 / 写入 2 条记录 · 跳过 2 条重复”，并在完成后清理所有 TEST
记录。重复同步验证结果正确：第二次增量 fetched=0，强制重放的重复记录被跳过。

### 5.3 Android 完整集成诊断

在设置页的“运行 Phase 7 完整诊断（TEST）”中运行，结果：

```text
P7_READBACK_OK=true
P7_DELETE_OK=true
P7_ERROR_PATH_OK=true
P7_SECOND_INCREMENTAL_SYNC_OK=true
P7_DUPLICATE_REPLAY_OK=true
P7_ALL_OK=true
```

原始报告见 `docs/PHASE8-DEVICE-REPORT.txt`。

### 5.4 睡眠记录与分期 UI

真实小米数据尚未接入，最终 APK 的睡眠数据页验证了“暂无真实睡眠数据”空状态。
另外使用临时测试构建保留了两条明确标记 TEST 的模拟记录，实际打开了睡眠数据
页，确认列表、TEST 标识、来源、阶段条和阶段明细都能渲染；随后重新安装最终
APK，并通过设置中的“清理 TEST 睡眠记录”删除 2 条记录，再次确认空状态。

### 5.5 其他 UI 操作

- 浅色/深色立即切换：通过；
- 打开 Health Connect 设置：通过；
- 查看错误日志：通过（显示 2 条 TEST 解析错误）；
- 查看最近诊断报告：通过（显示完整 P7 报告）；
- 隐私与权限说明：通过；
- 清理 TEST 睡眠记录：通过（临时测试遗留的 2 条记录已清除）；
- 清理同步历史、重置状态与错误日志：按钮已实现，清理逻辑只操作本应用本地
  UI 摘要/状态文件，不触碰 Health Connect 真实记录。

## 6. 交付物

- `build/MiSleepBridge-0.8.0-debug.apk`
- `README.md`
- `docs/PHASE8-REPORT.md`
- `docs/PHASE8-TEST-RESULTS.md`
- `docs/PHASE8-DEVICE-REPORT.txt`
- `docs/PHASE8-USER-SYNC-REPORT.txt`
- `docs/PHASE8-ERROR-LOG.jsonl`
- `docs/screenshots/01_home_light.png` … `10_home_lower_light.png`

## 7. 当前限制

- 小米运动健康真实数据源尚未接入；“立即同步”当前是 TEST JSON 校验。
- 不实现后台定时同步。
- 不读取小米账号 Cookie、私有数据库、隐藏接口或未授权 ContentProvider。
- 不向第三方上传健康数据。
- 所有模拟记录明确标记 TEST，并在 TEST 同步/完整诊断后自动清理。
