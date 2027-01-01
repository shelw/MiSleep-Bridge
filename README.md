# MiSleep Bridge

Xiaomi Health Data Bridge for Android & Health Connect

MiSleep Bridge 是一个由个人发起、AI 辅助开发的开源项目（**非小米官方应用**），定位为
**本地优先的小米健康数据桥接与管理工具**：把用户本人有权访问的小米运动健康数据整理到本机主库，
并在用户明确确认后写入 Android Health Connect。它不是医疗器械，不提供诊断或治疗建议，也不使用
付费地图/AI 服务或云端推理。

- Package: `com.misleep.bridge`
- Version: `0.15.1-local` (versionCode 19) — 本地整改构建，**未发布正式 Release**
- Platform: Android 8.0+ (minSdk 26), targetSdk 34
- License: [MIT](LICENSE)
- Third-party notices: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)

> **非官方接入说明**：小米账号扫码登录与云端健康接口来自社区逆向经验，不是小米官方开放 API，
> 可能随时变更或失效；请仅用于导出和整理**你本人账号**的数据。账号级 `passToken` 的风险见
> [本地审计报告](docs/LOCAL-AUDIT-0.15.1.md)。

## 项目定位与边界

- **本地优先**：历史导出 ZIP、云端同步结果、校准结果都保存在本机；不上传健康数据到本项目服务器。
- **用户确认**：Health Connect 写入是手动确认的下游步骤，不是自动后台推送。
- **数据最小化**：不读取其他 App 的登录态或私有数据，不要求账号密码，不使用 WebView 注入。
- **不夸大**：没有实现的实时推送、地图截图识别、全量历史同步不会写成“已完成”。

## 状态定义

| 标记 | 含义 |
| --- | --- |
| 已完成 | 代码存在，并有构建/单元自测或历史真机验证记录；具体范围见说明 |
| 实验性 | 已在本人设备/账号测试，但依赖非官方接口，或未覆盖其他账号、区域、设备 |
| 计划中 | 尚未实现，只有设计或需求 |
| 暂缓 | 明确暂不接入 |

## 功能状态

| 功能 | 状态 | 说明 |
| --- | --- | --- |
| 小米加密导出 ZIP 本地导入（睡眠、心率、运动等） | 已完成（本人真机验证） | 本地解包；保留上一份导入目录作为回滚副本；不自动写 Health Connect |
| 小米账号独立扫码登录（非官方） | 已完成（本人真机验证） | 扫码授权、Keystore 加密会话；已在本人中国区账号验证；其他账号/区域未覆盖 |
| 云端睡眠同步 → Health Connect（手动确认） | 已完成（本人真机验证） | 初始最近 30 天、增量回看 2 天；跨来源重叠保护；不删除其他应用记录；已在本人账号验证 |
| 云端心率同步（历史/增量） | 已完成（本人真机验证） | `heart_rate` / `single_heart_rate`；初始 30 天、增量回看 2 天；写入 Health Connect 需手动确认；已在本人账号验证 |
| 云端运动记录 + FDS GPS 轨迹 | 已完成（本人真机验证） | 摘要、FDS 对象下载与 v1/v2/v3 解析；轨迹域名白名单；已在本人账号验证 |
| 手动跑道校准、道次周长分别计算、配置保存复用 | 已完成（算法自测） | 仅一维比例校准；原始轨迹不修改 |
| 基于跑道配置的本地自动匹配（结果需确认） | 实验性 | 依赖中心坐标与理论半径；始终要求用户确认 |
| 地图截图轮廓识别 + 2D 相似变换校准 | 计划中 | **未实现**；方案与约束见 [跑道校准架构](docs/TRACK-CALIBRATION-ARCHITECTURE.md) |
| BLE 心率读取（Heart Rate Service `0x180D` / `0x2A37`） | 已完成（本人真机验证） | 连接用户选择的设备；写本地主库；不自动写 Health Connect |
| 本地 SQLite 健康主库、JSON 导出与合并恢复 | 已完成（本人真机验证） | 事务合并；不删除或截断现有行；恢复包含原始健康数据 |
| 21 类 Health Connect 读写 + TEST 验证链路 | 已完成（真机验证） | 42 项读写权限；已在本人设备验证写入/读取；本轮整改未改动写入器 |
| 五入口导航 + 原生底部导航 + 深浅主题 | 已完成（构建通过 + 真机页面核对） | 已移除 Liquid Glass/模糊/折射 Dock，改为不透明原生风格 |
| 统一动效、App 内 Live Island + 原生通知联动 | 部分完成 | Android 16+ Live Updates；小米超级岛需厂商白名单 |
| 高德地图 SDK / GCJ-02 转换 | 暂缓 | 未配置 API Key；GCJ-02 工具未接入任何展示或导出路径 |
| Live Island“正在运动”实时录制场景 | 计划中 | 没有实时运动录制数据源，不伪造数据 |
| 云端全量历史同步 | 未实现 | 初始 30 天 + 增量 2 天；更早历史请用导出 ZIP |
| 0–3 秒端到端实时心率桥接 | 计划中 | 当前是云端分钟级轮询；Health Connect 不是实时推送总线 |
| 旧 Activity（数据中心/导入/近 7 天/登录）样式统一 | 部分完成 | 使用共享主题/卡片规范，但未逐页重排 |

## 数据来源

- **历史数据**：小米账号个人数据导出 ZIP（加密 ZIP，在 App 内输入密码本地解包，不上传）。
- **新增数据**：小米账号扫码登录后从云端接口获取（`hlth.io.mi.com`，非官方接口）。
- **下游**：Android Health Connect（写入需要手动确认）。

## 实时心率边界

当前链路是：**手表 → 小米运动健康 → 小米云端 → App 轮询 → 本地主库 → 手动写入 Health Connect**。
前台轮询间隔 60 秒，JobScheduler 后台周期最短 15 分钟且受系统调度影响；因此当前**不满足 0–3 秒**
端到端目标，也没有分阶段的延迟统计。BLE 心率路径是设备 → App 本地主库，延迟更低，但同样不会自动
写入 Health Connect。Health Connect 是系统健康数据存储，不是推送总线；本项目不承诺毫秒级实时性。

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 小米账号登录与云端数据接口 |
| `POST_NOTIFICATIONS` | Live Island 状态同步为系统通知（Android 13+ 运行时申请，可拒绝） |
| `POST_PROMOTED_NOTIFICATIONS` | Android 16+ 实时动态通知（普通权限，可在系统设置关闭） |
| `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` | BLE 心率扫描与连接（Android 12+ 运行时申请，可拒绝；SCAN 声明 neverForLocation） |
| `BLUETOOTH` / `BLUETOOTH_ADMIN` / `ACCESS_FINE_LOCATION` (maxSdk 30) | Android 11 及以下的 BLE 扫描兼容 |
| 42 项 `android.permission.health.*` | 21 类 Health Connect 数据读写 |
| `android.permission.health.WRITE_EXERCISE_ROUTE` | 写入带 GPS 轨迹的运动记录（Android 15+） |

未申请：存储权限（使用 SAF）、Android 12+ 定位、悬浮窗、后台定位等。

## 构建

要求：JDK 17、Android SDK（`platforms/android-35` 与 `android-34`、`build-tools/35.0.0`）、
可在 aarch64 运行的 `aapt`（SDK 自带 `aapt2` 为 x86_64，无法在本机运行）。

```bash
./build-apk.sh
```

输出：`build/MiSleepBridge-0.15.1-local.apk`，并复制到 `/sdcard/Download/DSH-Go/`（若存在）。

> `keystore/misleep-debug.keystore` 是**公开的调试签名密钥**（store/key 密码均为 `android`），
> 仅用于 debug/local 构建，不是发布密钥。任何人都能用它签出同包名 APK，请不要用它做正式发布，
> 也不要在其上存放真实账号或健康数据。`.gitignore` 已忽略 `*.jks`、`*.p12`、`keystore/*.keystore`
> （仅显式保留 `keystore/misleep-debug.keystore`）。

`core/` 目录是独立的 Gradle 项目（纯 Kotlin/JVM 睡眠同步核心 + 22 项 JVM 测试），
`app/libs/misleep-core.jar` 由它构建：

```bash
cd core && ./gradlew test
```

## 安装 / 更新

```bash
adb install -r build/MiSleepBridge-0.15.1-local.apk
```

或把 APK 传到手机后用系统安装器安装。与旧版本同包名、同调试签名，覆盖安装会保留原有
Health Connect 授权与加密会话。

## 使用

1. **导入历史数据**：首页 / 数据 → 导入小米导出 → 选择加密 ZIP → 输入密码 → 解包并解析。
   ZIP 中的心率与运动记录会写入本地主库；睡眠等数据在导入页与数据中心只读展示，
   **不会自动写入 Health Connect**。新的导入成功后保留上一份导入目录用于回滚。
2. **登录小米账号（非官方）**：我的 → 账号授权 → 小米账号独立登录 → 扫码 → 验证授权 → 只读接口验证。
3. **同步云端数据**：首页“同步小米云端数据”依次同步心率 → 运动 / GPS → 睡眠；
   健康页可单独“同步一次”心率或开启前台轮询。
4. **写入 Health Connect**：健康页“写入 Health Connect（手动确认）”写心率；运动页同样入口
   写运动摘要、距离、热量和轨迹。需要已授予 Health Connect 权限；写入运动轨迹还需额外授权
   “锻炼路线”（`WRITE_EXERCISE_ROUTE`），拒绝时只写摘要。
5. **健康**：最近心率面板（数值、更新时间、来源、历史曲线；非实时推送）、健康记录、近 7 天详情。
6. **运动**：运动列表与详情（距离、时长、配速、心率、卡路里、海拔、轨迹预览）、跑道配置、
   手动校准与自动匹配。
7. **数据**：本地主库统计、导出 JSON 备份、恢复备份（合并导入）、同步历史、数据中心。
8. **我的**：权限状态、主题、导入、账号授权、同步设置、错误日志、关于、支持开发者。

## 本地主库与数据安全

- 本地 SQLite 主库 `misleep_local.db` 保存心率样本、运动摘要、原始轨迹点、同步游标、跑道配置和校准记录；
  原始小米 JSON 与原始轨迹文件保留；校准结果单独保存，不覆盖原始轨迹。
- 小米账号会话保存在 Android Keystore AES-256-GCM 加密存储中，不写日志、不上传。
- 不向任何第三方服务器上传健康数据。
- Health Connect 写入使用 `misleep-*` 客户端记录 ID，不删除其他应用记录。
- 应用内可导出 JSON 备份（SAF 选择保存位置）并合并恢复；备份含原始健康数据，请妥善保管。
- ZIP 导入先解包到临时目录，解析成功后再切换为当前目录，并保留上一份导入作为回滚副本；
  密码错误或 ZIP 损坏不会删除上一份导入。

## 跑道校准

当前实现是**手动一维比例校准**：指定 GPS 起止距离、道次、实际距离或圈数，按
`lane1Length + 2π × laneWidth × (lane − 1)` 计算该道理论长度，得到比例并单独保存；原始轨迹不修改。
基于跑道配置的自动匹配只给出建议，必须由用户确认。

“从小米运动健康地图截图识别跑道轮廓/轨迹线，再用 OpenCV + 2D 相似变换校正原始 GNSS”的方案
**尚未实现**。该方案依赖截图轮廓定形、截图轨迹线定向，不能把截图轨迹与原始 GNSS 当作独立位置
参考；缺少比例尺/跑道长度等独立约束时只能给出相对形状校正，不能宣称绝对定位精度。详见
[docs/TRACK-CALIBRATION-ARCHITECTURE.md](docs/TRACK-CALIBRATION-ARCHITECTURE.md)。

## 文档

- [CHANGELOG.md](CHANGELOG.md) — 版本历史
- [docs/README.md](docs/README.md) — 文档索引（当前版本 + 历史记录）
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — 架构与数据流
- [docs/LOCAL-AUDIT-0.15.1.md](docs/LOCAL-AUDIT-0.15.1.md) — 本轮本地审计与整改报告
- [docs/TRACK-CALIBRATION-ARCHITECTURE.md](docs/TRACK-CALIBRATION-ARCHITECTURE.md) — 跑道校准目标架构与限制
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) — 第三方代码与依赖许可证

## 已知限制

- 小米账号登录与云端接口为非官方实现，接口可能随时变更；`watch_*` 与开放睡眠键已在本人中国区账号验证，其他账号/区域未覆盖。
- 云端心率/运动初始同步窗口为最近 30 天，增量回看 2 天；更早历史请使用导出 ZIP。
- FDS 预签名下载地址只允许 HTTPS 且主机必须属于小米健康/FDS 域名
  （`hlth.io.mi.com` 及子域、`*.fds.api.xiaomi.com`、`*.fds.api.mi.com`）；实际主机已在本人账号验证，其他账号/区域未覆盖，
  不在白名单时会被拒绝并记为轨迹失败。
- 高德地图 SDK 未接入；轨迹使用原始坐标的离线预览，未启用 GCJ-02 转换。
- 当前没有 0–3 秒实时心率桥接；Health Connect 写入需手动确认。
- 地图截图轮廓识别/2D 相似变换校准尚未实现。
- Live Island 的“正在运动”场景未实现。
- 旧 Activity 样式尚未全部统一到新主题。
- 真机验证环境：Redmi K90 Pro Max，Android 17 / HyperOS 4.0；0.15.1-local 已安装并核对页面，其他设备未覆盖。

## 支持开发者

<img src="docs/wechat_reward_qr.png" alt="微信赞赏码" width="320">

### 赞赏说明

MiSleep Bridge 是一个由个人发起、AI 辅助开发的开源项目。

如果你认可这个项目，欢迎通过微信赞赏支持后续开发与维护。赞赏完全自愿，不影响任何功能。

赞赏码为原图展示，档位未做调整：1 元档 1 个，0.01 元档 5 个。

### Bug 反馈

如果使用过程中发现 Bug，请优先通过 GitHub Issues 提交反馈，并尽可能附上：

- App 版本号
- 设备型号及系统版本
- 问题描述
- 必要的脱敏日志

若提交后长时间未得到回复，可选择微信赞赏码中的 0.01 元档位，并在赞赏留言中附上 GitHub Issue 编号及问题简述，作为备用提醒渠道。

赞赏属于自愿支持，并非问题处理费用，也不影响问题处理优先级。

请勿在赞赏留言中提交账号、密码、Token 或个人健康数据。

### 维护者在线时间

本项目由个人维护，开发者目前仍在校就读，无法保证全天在线。

反馈通常会在有空闲时间时集中处理，可能出现数日甚至更长时间的回复延迟。

考试期间、学校管理期间及其他特殊情况可能暂停维护，敬请谅解。

## 许可证

本项目采用 [MIT License](LICENSE) 开源；第三方代码与依赖声明见
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
