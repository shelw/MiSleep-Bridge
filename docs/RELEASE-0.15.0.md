# MiSleep Bridge 0.15.0

> 历史发布说明草稿（0.15.0）。当前本地整改构建为 `0.15.1-local`（versionCode 19），
> 尚未发布；0.15.1-local 已移除 Liquid Glass Dock 并调整 FDS 域名策略。

`versionCode 18` · `0.15.0-debug` · 2026-12-31

> 这是首个公开的 0.15.0 构建，使用**公开的调试签名**（`keystore/misleep-debug.keystore`）。
> 仅用于个人测试与自用，不是商店发布版本。

## 亮点

- **小米云端心率同步**：`heart_rate` / `single_heart_rate`，增量游标、去重、修订检测、退避重试；
  实时心率面板（数值、更新时间、来源、历史曲线）；前台每 60 秒轮询；JobScheduler 后台同步（≥15 分钟）。
- **小米云端运动记录 + FDS GPS 轨迹**：距离、时长、卡路里、配速、步频、心率、海拔、轨迹点；
  运动详情页海拔/配速/心率图表与轨迹预览。
- **本地 SQLite 健康主库**：心率、运动、轨迹点、同步游标、跑道配置、校准；JSON 导出与合并恢复。
- **手动跑道校准**：指定 GPS 起止距离、道次、实际距离或圈数；不同道次周长分别计算；
  校准结果独立保存，原始轨迹永久保留；基于跑道配置的本地自动匹配（必须用户确认）。
- **BLE 心率广播**：标准 Heart Rate Service（`0x180D` / `0x2A37`），扫描并连接用户选择的设备。
- **ZIP 历史数据导入**：加密导出 ZIP 本地解包解析；心率与运动记录写入本地主库。
- **UI**：五入口导航（首页｜健康｜运动｜数据｜我的）、仅底部 Dock 使用 Liquid Glass、深浅主题、统一动效。
- **Live Island**：App 内动态胶囊 + 原生通知联动；Android 16+ 实时动态；小米超级岛客户端参数。
- **关于 → 支持开发者**：微信赞赏码原图、赞赏说明、Bug 反馈与维护者在线时间。

## 权限

- `INTERNET`
- `POST_NOTIFICATIONS`、`POST_PROMOTED_NOTIFICATIONS`
- `BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT`（Android 12+ 运行时申请）；Android 11 及以下 `BLUETOOTH`、
  `BLUETOOTH_ADMIN`、`ACCESS_FINE_LOCATION`（maxSdk 30）
- 21 类 Health Connect 数据 42 项读写权限 + `android.permission.health.WRITE_EXERCISE_ROUTE`

## 已知限制

- 小米账号登录与云端接口为非官方实现，可能随时变更。
- 高德地图 SDK 暂缓接入，轨迹为离线预览（原始坐标）。
- Live Island “正在运动”场景未实现（无实时运动录制）。
- FDS GPS 轨迹下载仅允许 `hlth.io.mi.com` 及其子域。
- 云端心率/运动初始窗口最近 30 天，增量回看 2 天。
- 真机验证环境：Redmi K90 Pro Max / Android 17 (HyperOS 4.0)。

## 安装

```bash
adb install -r MiSleepBridge-0.15.0-debug.apk
```

覆盖安装会保留原有 Health Connect 授权与加密会话（需与旧版本同签名，即同一个 debug keystore）。

## 校验

APK SHA-256：见 Release 附件或构建输出 `sha256sum build/MiSleepBridge-0.15.0-debug.apk`。
