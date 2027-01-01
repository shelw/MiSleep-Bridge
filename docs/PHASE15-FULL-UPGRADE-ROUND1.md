# Phase 15 — 全面升级第一轮（0.15.0）

> 历史记录：0.15.1-local 已移除本文中的 Liquid Glass Dock；FDS 下载域名策略也已在
> 0.15.1-local 改为小米域名白名单。其余数据链路描述仍可作为 0.15.0 实现参考。

## 范围

在 0.14.0 基础上分阶段扩展：心率云端同步、运动记录与 FDS 轨迹、手动跑道校准、
五入口导航与 Liquid Glass Dock、统一动效与 Live Island、本地数据中心整合。
本轮只写代码并完成构建与 JVM 自测；未操作手机、未安装、未做真实云端写入。

## 新增文件

- `data/local/LocalHealthModels.kt` `LocalHealthDatabase.kt` `LocalHealthRepository.kt`
  — 本地主库（心率/运动/轨迹点/游标/跑道配置/校准），原始 JSON 永久保留，指纹变更记为修订。
- `xiaomilogin/XiaomiHealthApiModels.kt` — 通用 fitness 行与运动行模型；限流异常。
- `xiaomilogin/FingerprintUtil.kt` — SHA-256 指纹。
- `xiaomilogin/XiaomiHeartRateParser.kt` — bpm/hr、时区（15 分钟单位）、镜像 SID 降权、范围校验。
- `xiaomilogin/XiaomiWorkoutParser.kt` — 真实运动字段解析（start/end/duration/distance/calories/
  avg_hrm/steps/pace/cadence/elevation/did/proto_type/version），手机流降权。
- `xiaomilogin/XiaomiFdsClient.kt` — gen_download_url + AES-128-CBC 解密； presigned URL 仅允许
  `hlth.io.mi.com` 及子域，重定向逐跳校验，24MB 上限。
- `xiaomilogin/XiaomiSportGpsParser.kt` — FDS GPS 二进制 v1/v2/v3 与 best-effort，坐标原样保留。
- `xiaomilogin/CloudSyncSupport.kt` — 指数退避、429 Retry-After、错误日志追加。
- `integration/XiaomiHeartRateSyncRunner.kt` `XiaomiWorkoutSyncRunner.kt` — 增量游标 + 2 天回看、
  分页上限、同步历史写入、退避状态持久化。
- `heart/HeartRateLiveMonitor.kt` — 前台每 60 秒轮询，由 Activity onResume/onPause 控制。
- `heart/HeartRateSyncJobService.kt` — JobScheduler 周期 ≥15 分钟，系统调度不承诺每分钟。
- `track/TrackCalibrationEngine.kt` — 手动区段校准：比例 = 实际距离 / GPS 区段；道次周长按
  第 1 道长度 + 2π×道宽×(道次-1) 分别计算；置信度评估；不修改原始轨迹。
- `health/HealthConnectLocalWriter.kt` — 手动确认后把本地真实心率/运动（含 ExerciseRoute）写入
  Health Connect，clientRecordId `misleep-xiaomi-*`，不删其他应用数据。
- `classification/LocalHealthDataReader.kt` — 数据中心只读投影本地主库。
- `ui/GlassDock.kt` — 仅 Dock 使用半透明材质 + 模糊快照 + 高光描边 + 滑动选中胶囊。
- `ui/LiveIslandView.kt` — App 内动态胶囊，展开/收起，无悬浮窗权限。
- `ui/RoutePreviewView.kt` — 无依赖轨迹预览，逐步绘制动画。
- `ui/Motion.kt` — 统一动效工具，尊重系统减少动态效果。
- `tools/phase15/HealthCloudSelfTest.kt` — JVM 自测。

## 修改文件

- `xiaomilogin/XiaomiPassportClient.kt` — 新增通用 `fetchFitnessPage`、`fetchSportPage`；
  `apiPost` 支持独立签名路径（healthapp 前缀剥离）与 429 处理。原有 sleep 路径未变。
- `MainActivity.kt` — 五入口导航（首页/健康/运动/数据/我的）、实时心率面板、运动列表与详情、
  数据页汇总与 JSON 导出、手动校准对话框、跑道配置对话框、Health Connect 手动写入确认、
  Live Island 接入、Dock 模糊快照、同步历史标题按 kind 显示。
- `ui/HealthCharts.kt` — 柱状/折线展开动画。
- `classification/HealthDataRepository.kt` — 数据中心并入本地主库读取。
- `res/values*/colors.xml` — 统一蓝色系深浅主题。
- `AndroidManifest.xml` — versionCode 18 / 0.15.0；新增 HeartRateSyncJobService 声明
  （BIND_JOB_SERVICE 是 service 权限，不是新 uses-permission）。

## 接口与数据来源

- 心率：`POST /app/v1/data/get_fitness_data_by_time`，key=heart_rate / single_heart_rate，
  字段 bpm、timezone，与已验证的 sleep 同端点同签名。
- 运动：`POST /app/v1/data/get_sport_records_by_time`（start_time/end_time/limit/next_key），
  与第三方 CN 云客户端实现一致。
- 轨迹：`POST /healthapp/service/gen_download_url`（签名路径 /service/gen_download_url）+
  FDS 预签名 HTTPS 下载 + AES-128-CBC（固定 IV）。
- 以上接口本轮仅完成代码接入与解析自测，未在真实账号上执行。

## 构建与测试

- JVM 自测：25 项全部 PASS（心率去重/镜像降权/时区、运动字段/FDS 元数据、GPS v1 解析、
  道次周长独立、校准比例与确认策略、haversine、非法区段拒绝）。
- 构建：`MiSleepBridge-0.15.0-debug.apk`，versionCode 18，4.0MB，
  SHA-256 `8569bf0273a1db5cb9402af02893912fc9790849d3974e312c5301c67dfde02b`，
  v2+v3 签名验证通过，已复制到 `/sdcard/Download/DSH-Go/`。

## 未完成 / 已知问题

1. 高德地图：未接入 SDK；需要高德 Android Key（包名 com.misleep.bridge + 签名 SHA-1），
   且手工构建需手动合并 SDK 所需权限（ACCESS_NETWORK_STATE 等），须先获用户授权。
   坐标系：轨迹按 WGS-84 原样保存；GCJ-02 转换待真实小米轨迹与高德底图对照后再启用。
2. Live Island 通知联动：未实现，需要 POST_NOTIFICATIONS（API 33+）授权。
3. 真实验证：心率/运动/FDS 拉取、Health Connect 写入、前台轮询与后台任务均未在真机执行。
4. FDS presigned URL 实际主机名未经真实验证；若返回 OSS/CDN 域名会被当前白名单拒绝并
   记为“轨迹下载失败”，不会静默放行。
5. 旧页面（导入/数据中心/登录等 Activity）样式未全部统一到新主题。
6. 数据库恢复/迁移与全量分类中心整合留待下一轮。

## 权限变化

无新增 uses-permission。Health Connect 权限仍为 42 项（写入复用已有
READ/WRITE_HEART_RATE、EXERCISE、DISTANCE、TOTAL_CALORIES）。

---

## 第二轮收尾（同版本 0.15.0 / versionCode 18，未新增权限）

### 新增/修改

- `data/local/LocalHealthRepository.kt` — 新增 `restoreFromJson()` 与 `RestoreResult`：
  读取 `misleep-local-backup-v1` JSON，按事务合并恢复。缺失行插入；已存在行仅在备份
  `fetched_at` 更新时更新解析字段与原始 JSON 并标记 `revised=1`；不会删除或清空现有数据。
  轨迹点只在对应运动存在且主键缺失时补入；跑道配置/校准/游标按内容去重插入。
- `MainActivity.kt` — 数据页新增“恢复备份（合并导入 JSON）”入口（SAF 选择 JSON）；
  修复首页“同步历史”快捷入口在新 5 入口下的跳转索引（2 → 3）；
  修复首页最近同步卡片对小米云端心率/运动/睡眠记录仍显示“TEST 验证成功”的问题；
  设置页与首页移除已过时的“小米账号授权说明（官方 OAuth 不可用）”入口，统一指向
  “小米账号独立登录”；`XiaomiAuthActivity` 类与 Manifest 声明保留以兼容旧入口。
- `track/CoordinateTransform.kt` — WGS-84 ↔ GCJ-02 转换工具（含迭代逆变换、中国境外直返）。
  **尚未接入任何展示或导出路径**：小米轨迹坐标系需在真机与高德底图对照确认后再启用。
- `xiaomilogin/XiaomiFdsClient.kt` — 仅抽出纯函数 `FdsKeys.sportKeyMaterial()` 供 JVM
  交叉验证，字节布局与行为未变。
- `tools/phase15/HealthCloudSelfTest.kt` — 新增 FDS 寻址与坐标转换测试。

### 测试与构建

- JVM 自测：34 项全部 PASS。新增：FDS 6 字节键材料长度、3 组与独立 Python 参考实现
  生成的 suffix 完全一致、负时区字节 0xF8；GCJ-02 北京偏移、往返误差 < 1e-5°、
  中国境外不偏移。
- 构建：`MiSleepBridge-0.15.0-debug.apk`，4.0MB，
  SHA-256 `71b8c39f927dc5a0b991d5b8a78651de6e4d9d517b91a0309341b2c8b9d086a4`，
  v2+v3 签名验证通过，已复制到 `/sdcard/Download/DSH-Go/`。
- 权限：仍为 1 项 `INTERNET` + 42 项 Health Connect，无新增。

### 仍待授权/真机

- 高德 Android SDK、API Key、SDK 所需权限（如 ACCESS_NETWORK_STATE）、真机坐标系确认。
- Live Island 原生通知联动（POST_NOTIFICATIONS）。
- 真实账号的心率/运动/FDS/Health Connect 写入验证，安装 APK。

---

## 第三轮收尾（同版本 0.15.0 / versionCode 18，未新增权限）

### 修复

- `MainActivity.kt` — 修正首页右上角“设置”按钮与 Health Connect 横幅点击跳转：
  5 入口改版后仍指向旧索引 3（数据页），改为 4（我的/设置）。
- 首页与设置页过时文案统一为当前真实状态：小米云端心率/运动/睡眠已接入本地主库，
  Health Connect 写入需手动确认；首页按钮“立即同步”改为“运行 TEST 验证”，
  避免把内置模拟验证误认为真实同步。
- 首页数据来源卡片副标题由“云端未接入”更新为“本地导出摘要 + 小米云端心率/运动/睡眠”。

### 统一动效

- `DataCenterActivity` `ImportActivity` `RecentDetailsActivity` `XiaomiLoginActivity`
  `XiaomiAuthActivity` `RationaleActivity` — 进入页面时统一使用 `Motion.fadeIn`
  淡入，同样遵循系统“减少动态效果”设置。

### 测试与构建

- JVM 自测：34 项全部 PASS。
- 构建：`MiSleepBridge-0.15.0-debug.apk`，4.0MB，
  SHA-256 `98823c93b4cd997e587b7462714816526635a478a8c7e482ac31f524b9c50f50`，
  已复制到 `/sdcard/Download/DSH-Go/`。
- 权限：仍为 1 项 `INTERNET` + 42 项 Health Connect，无新增。

### 仍待授权/真机

- 高德 Android SDK、API Key、SDK 所需权限（如 ACCESS_NETWORK_STATE）、真机坐标系确认。
- Live Island 原生通知联动（POST_NOTIFICATIONS）。
- 真实账号的心率/运动/FDS/Health Connect 写入验证，安装 APK。

## 第四轮：通知联动、图表联动与自动匹配（同版本 0.15.0 / versionCode 18）

### 新增权限

- 新增 `android.permission.POST_NOTIFICATIONS`（Android 13+ 运行时申请），
  仅用于把 App 内 Live Island 状态同步为系统通知；不申请悬浮窗、定位或后台定位权限。
  这是经用户明确授权后新增的唯一权限；其余仍为 1 项 `INTERNET` + 42 项 Health Connect。

### Live Island 原生通知联动

- 新增 `ui/LiveNotification.kt`：低重要性通知渠道 `misleep_live`、单条通知复用
  （`setOnlyAlertOnce`）、点击通知携带 `misleep_open_tab` 回到对应页面（心率→健康、运动→运动、
  同步/备份→数据）、未授权时静默跳过、失败不影响主流程。
- `LiveIslandView` 增加 `onShown`/`onHidden` 回调，App 内胶囊每次显示/隐藏都会同步更新或取消
  系统通知，避免两处状态不一致。
- 开启前台心率轮询或后台心率同步时申请通知权限；`HeartRateSyncJobService` 后台完成后也会
  更新通知（成功显示最新 bpm 与时间，失败显示错误）。
- 场景覆盖：心率监测、数据同步进度/完成、同步异常。**“正在运动”场景未实现**：App 没有
  实时运动录制数据源（只导入已完成的小米云端运动记录），不会伪造时长/距离/配速。

### 运动详情图表联动

- `showWorkoutDetail` 新增三张图表，与轨迹同页展示：
  - 海拔：来自 GPS 轨迹点的 `altitudeMeters`；
  - 配速：由轨迹点时间差与 haversine 累计距离推导（120–1800 秒/公里范围过滤）；
  - 运动心率：读取本地主库在运动时间窗内的心率样本。
- 数据不足时对应图表不显示，不做插值或伪造。

### 跑道自动匹配（本地几何，高德暂缓）

- 新增 `track/TrackAutoMatcher.kt`：按用户保存的跑道配置（中心坐标、第 1 道长度、道宽、道数）
  计算每个 GPS 点到中心的距离，与各道理论半径比较，给出建议道次、圈数与置信度。
- 结果**始终标记 `needsConfirmation = true`**，UI 弹出确认框后只把建议值填入输入框，仍需用户
  点击“计算并确认”才会保存；缺中心坐标或轨迹过短时直接拒绝。
- 高德地图 SDK 按用户要求暂缓：不接入 API Key、不新增网络状态权限、不启用 GCJ-02 转换；
  现有离线轨迹预览继续使用原始坐标。

### 测试与构建

- JVM 自测：**41 项全部 PASS**（原 34 项 + 自动匹配 6 项 + 补充）。
- 构建：`MiSleepBridge-0.15.0-debug.apk`，4.0MB，
  SHA-256 `cd2a0d675d8a4224817f733b7296fbb6730abadc0f594fa56ab1e54bbf351ea7`，
  v2+v3 签名验证通过，已复制到 `/sdcard/Download/DSH-Go/`。
- 权限：1 项 `INTERNET` + 1 项 `POST_NOTIFICATIONS` + 42 项 Health Connect。
- 未做真机安装、登录或真实云端验证（本轮只交付安装包供用户自行测试）。

---

## 第五轮：BLE 心率广播、ZIP 历史心率导入与缺口补齐

用户明确授权新增蓝牙权限并补齐此前列出的未完成项（高德地图继续暂缓）。

### 新增权限

- `BLUETOOTH_SCAN`（`usesPermissionFlags="neverForLocation"`）、`BLUETOOTH_CONNECT`（Android 12+ 运行时申请）
- Android 11 及以下：`BLUETOOTH`、`BLUETOOTH_ADMIN`（安装时）、`ACCESS_FINE_LOCATION`（运行时，BLE 扫描所需）
- `POST_NOTIFICATIONS`（上一轮已加）
- 以上均为可选权限，拒绝后不影响云端同步、本地主库与其他功能。
- 未新增 `ACCESS_NETWORK_STATE`、悬浮窗、后台定位等权限。

### 蓝牙心率广播（标准 BLE Heart Rate）

- 新增 `ble/BleHeartRateManager.kt`：扫描带 Heart Rate Service `0x180D` 广播的设备；
  用户从扫描结果中明确选择设备后才发起 GATT 连接；订阅 `0x2A37` 通知，解析
  8/16 位心率测量值（flags bit0），心率范围 20–260 过滤。
- 样本写入本地 SQLite 主库，来源 `ble_heart_rate`，保留设备名/地址与原始 JSON。
  不上传云端，不自动写入 Health Connect。
- 健康页实时心率面板新增“蓝牙心率广播”区：扫描、设备选择列表、连接状态、断开；
  收到心率时更新面板数值、更新时间、来源与 Live Island/系统通知。
- 权限在点击“扫描蓝牙心率”时按系统版本申请；拒绝时给出提示，不崩溃。

### ZIP 历史心率导入

- 新增 `importer/XiaomiExportHeartRateImporter.kt`：流式读取已解包的
  `hlth_center_fitness_data.csv`，筛选 `heart_rate` / `single_heart_rate` 行，
  分批（2000 条/批）写入本地主库，来源 `xiaomi_export`，原始 CSV 只读不修改。
- `LocalHealthRepository.upsertHeartRatesFast()`：`INSERT OR IGNORE` 快速批量写入，
  指纹变化时标记 `revised=1`，重复样本计数。
- 健康页新增“导入 ZIP 历史心率”按钮，进度通过 Live Island 与状态文字显示。

### 其他补齐

- 错误日志对话框现在也会显示 `phase14_xiaomi_cloud_errors.jsonl`、
  `phase15_heart_rate_errors.jsonl`、`phase16_workout_errors.jsonl`。
- 新增 `Motion.toggleExpand()` 高度展开/收起动效，健康页心率曲线可展开/收起，
  同样遵循系统“减少动态效果”。
- 心率来源标签新增“蓝牙心率广播”。

### 仍保留的已知缺口

- 高德地图 SDK、API Key、坐标系转换（按用户要求暂缓）。
- Live Island“正在运动”场景：没有实时运动录制数据源，不伪造数据。
- 旧 Activity（数据中心/导入/近 7 天/登录/授权）只做了主题色与淡入，未整体重排为
  新设计语言；页面瘦身为增量处理，未逐页删除历史区块。
- 真机验证（安装、登录、真实云端拉取、BLE 连接）需用户自行安装测试。

### 构建与测试

- JVM 自测：41 项全部 PASS。
- 构建：`MiSleepBridge-0.15.0-debug.apk`，4.0MB，v2+v3 签名验证通过。
- SHA-256：`a738371663563e4e86c23d2262a82866b23479ef015060bc49884aac36eadcd7`
- 权限：`INTERNET` + `POST_NOTIFICATIONS` + 5 项蓝牙/定位（旧系统） + 42 项 Health Connect = 49 项声明。

## 第五轮：同步与 Live Island 修复（同版本 0.15.0 / versionCode 18）

### 同步修复

- 首页主按钮改为“同步小米云端数据”，依次执行：心率 → 运动摘要/GPS 轨迹 → 睡眠（Health Connect），
  带确认对话框；TEST 模拟验证降为次要按钮。
- 心率同步按 1 天窗口分段拉取，避免 30 天心率数据超出单页上限被截断（单日最多 200 页）。
- 心率前台轮询改为跟随 Activity 生命周期（onResume 启动、onPause 停止），不再因切换页面而中断。
- FDS 预签名下载地址不再强制限定 hlth.io.mi.com：地址由已认证的小米接口返回，只要求 HTTPS + 有效主机名；
  下载不带 Cookie 或账号头。修复真实轨迹可能因对象存储域名不同而全部失败的问题。

### Live Island 修复

- 点击胶囊：第一次点击展开详情，再次点击进入对应页面（心率→健康、运动→运动、同步/备份→数据）。
- 胶囊不再因切换页面而消失；同步进行中切到后台也保留通知。
- 瞬时状态自动收起时不立即取消系统通知，由通知自身超时控制。

## 第六轮：小米超级岛客户端适配（同版本 0.15.0 / versionCode 18，无新增权限）

- 新增 `ui/XiaomiSuperIsland.kt`：按小米澎湃 OS 官方《开发指南》客户端实现方式，在原生通知上附加
  `miui.focus.param`（`param_v2` JSON）和 `miui.focus.pics` 图片 Bundle。
  - 能力探测：`persist.sys.feature.island`、`Settings.System.notification_focus_protocol >= 3`、
    `content://miui.statusbar.notification.public` 的 `canShowFocus` 查询（60 秒缓存）。
  - 摘要态：大岛 A 区图文组件（心率显示为「心率 / 数字 / bpm」）+ 小岛图标组件；
    展开态：`baseInfo` 文本组件 type=1；ticker/aod 文案同步。
  - 未获得小米超级岛权限或系统不支持时自动退回普通通知（`filterWhenNoPermission` 默认 false），
    不隐藏通知、不申请额外权限。
- 注意：小米超级岛正式展示需要开发者在小米澎湃 OS 开发者平台为「在架应用」开通超级岛服务，
  调试阶段需把设备加入设备白名单；当前调试包未上架，若系统未放行则仍显示普通通知。

## 第七轮：走 Android 16+ 实时动态（Live Updates）

按用户要求，把 Live Island 的系统通知从“依赖小米超级岛白名单”改为走 Android 16+ 原生
实时动态（promoted ongoing notification），无需 root 或厂商白名单。

- 新增权限 `android.permission.POST_PROMOTED_NOTIFICATIONS`（normal，安装即授予，用户可在系统设置关闭）。
- `LiveNotification`：
  - 新增 `misleep_live_updates` 渠道（IMPORTANCE_DEFAULT、无声、无振动、不显示角标）。
  - 仅对常驻（ongoing）状态请求提升；瞬时状态仍用普通通知。
  - 按平台分支：API 36.0 旧模型用 `android.colorized=true`；API 36.1+ / 17 新模型用
    `android.requestPromotedOngoing=true` 且 `colorized=false`（通过反射判断是否存在
    `setRequestPromotedOngoing`）。
  - 添加 `android.shortCriticalText` 状态栏胶囊短文本（心率 / 同步中 / 同步异常 / 已完成）。
  - 通过反射查询 `NotificationManager.canPostPromotedNotifications()`，关闭时退回普通通知。
  - 原小米超级岛 `miui.focus.param` 参数保留，两套机制可共存，由系统决定展示哪种。
- 构建：`MiSleepBridge-0.15.0-debug.apk`，SHA-256
  `0549b32f1980457c5f1009dba7fb985be0caac88c4cc250520c69255a075c4dd`，已复制到共享目录。
