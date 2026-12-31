# Changelog

MiSleep Bridge 的版本变更记录。更详细的技术报告见 `docs/`。

## 0.15.0 (versionCode 18)

全面升级第一轮 + 稳定性修复。

### 新增

- **小米云端心率同步**：`heart_rate` / `single_heart_rate` 分页、增量游标（回看 2 天）、
  指纹去重与修订检测、指数退避与 429 处理、本地主库；健康页实时心率面板（数值、更新时间、
  来源、历史曲线）；前台每 60 秒轮询；JobScheduler 后台周期同步（≥15 分钟，系统调度）。
- **小米云端运动记录**：`get_sport_records_by_time` 摘要解析（距离、时长、卡路里、配速、
  步频、心率、海拔等）；FDS GPS 轨迹下载与 v1/v2/v3 二进制解析；原始摘要 JSON 与原始轨迹文件保留；
  运动详情页海拔/配速/心率图表与轨迹预览。
- **本地 SQLite 健康主库**（`misleep_local.db`）：心率、运动、轨迹点、同步游标、跑道配置、校准；
  完整 JSON 导出与合并式恢复。
- **手动跑道校准**：指定 GPS 起止距离、道次、实际距离或圈数；道次周长按第 1 道长度 + 2π×道宽×(道次−1)
  分别计算；置信度评估与确认；校准保存/撤销；跑道配置保存复用；基于配置的本地自动匹配（必须用户确认）。
- **标准 BLE 心率广播**：Heart Rate Service `0x180D` / `0x2A37`，扫描并连接用户选择的设备，
  写入本地主库（来源 `ble_heart_rate`）。
- **ZIP 历史心率/运动导入**：已解包导出主表的 `heart_rate` / `single_heart_rate` 行与
  `hlth_center_sport_record.csv` 写入本地主库。
- **UI**：五入口导航“首页｜健康｜运动｜数据｜我的”；仅底部 Dock 使用 Liquid Glass
  （Android 12+ 模糊快照 + 半透明材质，低版本半透明底色）；统一深浅主题；统一动效并尊重系统
  “减少动态效果”。
- **Live Island**：App 内动态胶囊 + 原生通知联动；Android 16+ Live Updates（实时动态）；
  小米超级岛客户端参数（`miui.focus.param`）；点击通知回到对应页面。
- **关于 → 支持开发者**：微信赞赏码原图、赞赏说明、Bug 反馈、维护者在线时间。

### 修复

- 运动写入 Health Connect 缺少 `WRITE_EXERCISE_ROUTE` 导致 `SecurityException`；新增权限申请与
  无路线摘要降级写入。
- ZIP 导入运动记录未写入本地主库；卡路里字段 `total_cal` / `calories` key / `rise_height` 兼容。
- Dock Liquid Glass 模糊不可见、低版本重影、滚动重复建 Bitmap、切页残影。
- 生命周期/线程问题：心率轮询线程泄漏、Live Island 动画竞争、后台回调更新已销毁界面等。

### 权限

- 新增：`POST_NOTIFICATIONS`、`POST_PROMOTED_NOTIFICATIONS`、`BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT`、
  `BLUETOOTH` / `BLUETOOTH_ADMIN` / `ACCESS_FINE_LOCATION`（maxSdk 30）、
  `android.permission.health.WRITE_EXERCISE_ROUTE`。
- 仍为 21 类 Health Connect 数据 42 项读写权限 + `INTERNET`。

## 0.14.0 (versionCode 17)

- 独立小米账号扫码登录（非官方）：5 秒强制阅读 + 手动风险确认；`userId` / `passToken` /
  健康侧 Cookie 存储在 Android Keystore AES-256-GCM 加密会话中；不输入密码、不使用 WebView。
- 只允许访问 `account.xiaomi.com`、`sts-hlth.io.mi.com`、`hlth.io.mi.com`。
- 真实云端 `sleep` 接口只读探测（最近 72 小时一页）与显式确认后的睡眠同步到 Health Connect；
  跨来源重叠保护（不覆盖其他应用记录）。

## 0.13.x

- Phase 13 健康数据分类与数据中心：统一分类模型、来源/设备区分、质量与重复标记、筛选检索、JSON 导出。
- 数据中心 UI 优化、近 7 天详细数据（导出 ZIP 的每日汇总、睡眠会话、运动摘要）。
- 加密 ZIP 导入（zip4j，ZipCrypto）、全量文件与 Key 摘要（0.9.2 起）。

## 0.10.0 (versionCode 12)

- 小米账号授权模块：安全授权说明、5 秒倒计时、风险知情确认；当时不能发起真实授权。

## 0.9.x

- 0.9.0：支持 21 类 Health Connect 数据读写、TEST 数据全链路验证（写入/跳过/回读/清理）、
  “健康数据”页、42 项权限声明。
- 0.9.1 / 0.9.2：小米加密导出 ZIP 本地导入与解析摘要（睡眠会话与阶段时间线、全部 Key 统计）。

## 0.8.0 (versionCode 8)

- UI 重构（浅色/深色主题）、同步历史、错误日志、设置页。

## 0.7.0 (versionCode 7)

- Android 集成：Health Connect 睡眠写入、回读校验、增量同步与去重、错误记录。

## Phase 6 Core

- 纯 Kotlin/JVM 睡眠同步核心（`core/`）：`SleepSession` 模型、校验、内容指纹、增量同步引擎、
  游标状态、错误日志、写入器边界；22 项 JVM 测试。

## Phase 1–5

- 小米运动健康导出数据调研、读取可行性与导出 ZIP 结构分析（历史记录见 `docs/`）。
