# MiSleep Bridge 0.15.0 — 全面升级第一轮

MiSleep Bridge 在 0.14.0 的真实睡眠同步基础上，新增小米云端心率/运动同步、
FDS GPS 轨迹、手动跑道校准、本地健康主库、五入口 Liquid Glass Dock、
统一动效与 App 内 Live Island。详见 `docs/PHASE15-FULL-UPGRADE-ROUND1.md`。

- Package: `com.misleep.bridge`
- Version: `0.15.0-debug` (versionCode 18)
- Target device: Redmi K90 Pro Max, Android 17 / HyperOS `OS4.0`
- Signing: same debug keystore as Phase 3/7/8; updating preserves existing Health Connect grants.

## 0.15.0 新增能力

- 小米云端心率同步（`heart_rate` / `single_heart_rate`）与实时面板、前台每 60 秒轮询、
  JobScheduler 后台周期同步（≥15 分钟，系统调度）。
- 小米云端运动记录与 FDS GPS 轨迹解析、运动详情页海拔/配速/心率图表联动。
- 本地 SQLite 健康主库（心率、运动、原始轨迹点、游标、跑道配置、校准），JSON 导出与合并恢复。
- 手动跑道校准与基于跑道配置的自动匹配（结果必须用户确认）；不同道次周长分别计算。
- 五入口导航“首页｜健康｜运动｜数据｜我的”，仅底部 Dock 使用 Liquid Glass，统一深浅主题。
- 统一动效与 App 内 Live Island；Live Island 状态同步为系统通知，点击回到对应页面。
- 标准 BLE 心率广播读取（Heart Rate Service `0x180D` / `0x2A37`）：扫描并连接用户选择的设备，
  数据写入本地主库（来源 `ble_heart_rate`），不上传云端，不自动写入 Health Connect。
- ZIP 历史心率导入：把已解包导出主表里的 `heart_rate` / `single_heart_rate` 行流式导入本地主库。
- 权限：`INTERNET` + `POST_NOTIFICATIONS` + 蓝牙相关（`BLUETOOTH_SCAN`（neverForLocation）、
  `BLUETOOTH_CONNECT`；Android 11 及以下 `BLUETOOTH`、`BLUETOOTH_ADMIN`、`ACCESS_FINE_LOCATION`）
  + 42 项 Health Connect。蓝牙与通知权限均为可选，拒绝后不影响云端同步与其他功能。
- 高德地图 SDK 暂缓接入（未配置 API Key，未启用 GCJ-02 转换）；轨迹按原始坐标保存与离线预览。

## 支持的 21 类数据

步数、心率、静息心率、活动热量、总热量、距离、血氧、呼吸频率、体温、体重、身高、
体脂率、基础代谢、运动、饮水、血压、血糖、爬楼、速度、功率、睡眠。

每类都可读写；睡眠仍保留 AWAKE / LIGHT / DEEP / REM 阶段明细。
这是一个可在后续继续扩展的清单，不代表 Health Connect 的所有记录类型；也不代表
已经解析了小米官方导出格式。

## 主要变化

### 0.14.0：独立小米账号登录（非官方接入探索）

入口：**设置 → 账号授权 → 小米账号独立登录**。

- 进入登录页前必须经过 5 秒强制阅读倒计时并手动勾选风险确认。
- 采用小米账号扫码授权；本 App 不输入密码/验证码，不使用 WebView，
  不读取其他 App 的 Cookie 或小米运动健康 App 的登录态。
- `userId`、`passToken`、健康侧 Cookie 只存储在 Android Keystore
  AES-256-GCM 保护的加密会话中；不写日志、不上传开发者服务器。
- 只允许访问 `account.xiaomi.com`、`sts-hlth.io.mi.com`、`hlth.io.mi.com`。
- 扫码成功只代表登录成功；之后需要分别点击“验证授权”和
  “验证睡眠接口（只读）”。睡眠探测只请求最近 72 小时的一页 `sleep` 数据，
  只显示数量/字段名/时间范围，不保存原始值。
- **仍不实现自动同步，不写入 Health Connect**；需在真实账号上验证接口后再评估。
- 本次仅新增 `INTERNET` 权限；Health Connect 权限仍为 42 项。

- 新增 `AllHealthJsonParser` / `AllHealthRecord` / `AllHealthType` / `AllHealthPermissions`。
- 新增 `HealthConnectAllHealthMapper`、`HealthConnectAllHealthWriter` 和
  `HealthConnectAllHealthInspector`。
- 新增 `AllHealthSyncRunner`：写入 21 条 TEST 数据 → 第二次同步跳过 21 条重复 →
  按 21 类回读并校验数据来源 → 删除 TEST 记录并确认 0 条。
- 首页、来源卡片、设置页和“健康数据”页改为全部健康数据表述。
- “健康数据”页按类型列出本应用在 Health Connect 中的记录；睡眠仍展示阶段条和明细；
  没有真实数据时显示明确空状态。
- Manifest 声明 21 类数据的全部 42 项读写权限；设置页显示 `42 / 42 已授权`。
- 原有 `HealthConnectSleepWriter`、Phase 6 `core.jar`、SleepWriter 业务逻辑、
  Phase 7 完整诊断逻辑未修改。

## 小米账号授权模块（0.10.0）

入口：**首页 → 小米账号授权**，或 **设置 → 账号授权 → 小米账号授权说明**。

当前版本只提供安全授权说明和状态检查，**不能发起真实的小米账号授权**：

- 官方 OAuth 2.0 授权码模式需要已审批应用的 `client_id`、`redirect_uri`，
  Token 兑换还需要服务端 `client_secret`；
- 小米运动健康服务端/HealthKit 需要开通服务并通过权限审批；当前个人调试包
  没有这些凭据；
- 页面没有账号密码/验证码输入框，不模拟登录，不访问任何小米账号或健康数据。

授权页提供 5 秒强制阅读倒计时、倒计时结束后手动勾选风险知情确认、始终可用的取消
按钮、官方文档链接和当前不可用原因。详细说明见
`docs/PHASE10-XIAOMI-AUTH-REPORT.md`。

## 数据源边界

- 内置数据源仍只有 `assets/mock_all_health.json`，每条记录包含 `test=true` 和
  `notes` 中的 `TEST` 标记。
- 真实小米健康数据仍未接入；首页明确显示“小米运动健康 · 待接入”。
- “立即同步”运行的是 21 类 TEST 数据验证，不是自动同步。
- 没有后台定时同步，没有小米私有数据库、Cookie、隐藏接口或未授权组件访问。
- 不向第三方服务器上传健康数据。
- 本次没有生成新的截图；前次截图问题后不再采集屏幕截图。
- 新增小米加密导出 ZIP 本地导入入口：选择 ZIP、输入密码、解包并显示全部文件和
  全部健康 Key、全部睡眠会话/阶段。

## 小米加密导出导入

入口：**首页 → 导入小米导出**，或 **设置 → 数据导入 → 导入小米加密导出**。

1. 用系统文件选择器选择小米账号隐私中心下载的 `*_MiFitness_*_data_copy.zip`。
2. 在应用内输入该 ZIP 的密码，点击“解包并显示全部数据”。
3. 应用用 zip4j 在本机按密码解包 ZipCrypto ZIP，解包到
   `filesDir/mi_exports/current`，随后流式解析
   `*_MiFitness_hlth_center_fitness_data.csv`。
4. 解包后显示：
   - 全部文件清单和大小（当前真实包为 35 个文件）；
   - 主表全部 Key 的行数、时间范围、最新记录；
   - 全部睡眠会话和每条睡眠记录的阶段时间线；
   - 总行数、Key 数量、睡眠总览统计和解析耗时。

密码只保存在本次点击到解包结束期间的内存中，不写入 SharedPreferences、不写日志、
不上传。ZIP 路径穿越条目会被拒绝。应用没有申请文件存储权限，只通过 SAF 读取用户
主动选择的文件。

解析格式：

- 官方 CSV 行可能整行被外层引号包裹；解析器会先拆外层引号，再按标准 CSV 解析。
- 主表字段为 `Uid,Sid,Key,Time,Value,UpdateTime`；`Value` 是 JSON 字符串。
- 睡眠阶段 state：`2=DEEP`、`3=LIGHT`、`4=REM`、`5=AWAKE`、`6=睡眠未分期`。
- 睡眠 `timezone` 按“15 分钟单位”处理，例如 `32` → UTC+08:00。
- 未知 Key 不会丢弃，仍会显示原始最新值；完整原始 CSV 保留在应用私有目录。

当前界面是“全量解析后的摘要”：显示全部文件、全部 Key 和全部睡眠记录；不会把
1,097,040 行健康明细逐行塞进界面。若后续需要逐行分页查看或写入 Health Connect，
可在这个模型上继续做。

## 构建

```bash
./build-apk.sh
```

输出：`build/MiSleepBridge-0.15.0-debug.apk`，并复制到
`/sdcard/Download/DSH-Go/MiSleepBridge-0.15.0-debug.apk`。

构建脚本使用 JDK 17 的 `kotlinc`、Android SDK 的 `d8`/`apksigner` 和 arm64 `aapt`；
本机 SDK 自带 `aapt2` 为 x86_64，无法在 aarch64 运行。

`core/` 目录是独立的 Gradle 项目（纯 Kotlin/JVM 睡眠同步核心与 22 项 JVM 测试），
`app/libs/misleep-core.jar` 由它构建；在 `core/` 下运行 `./gradlew test` 可复跑核心测试。

## 安装/更新

```bash
cp /sdcard/Download/DSH-Go/MiSleepBridge-0.15.0-debug.apk /data/local/tmp/misleep-0.15.0.apk
pm install -r /data/local/tmp/misleep-0.15.0.apk
```

包名和调试签名与 0.8.0/0.9.0 一致，更新后原有 Health Connect 权限和解包摘要保留；
本机已授予 42/42。

## 使用

1. 打开 **MiSleep Bridge → 首页 → 立即同步**，确认后运行 21 类 TEST 验证。
2. 成功后首页显示“写入 21 条记录 · 跳过 21 条重复”，数据源为
   `TEST 全部健康数据（21 类）`，并在验证后清理测试记录。
3. **健康数据**页在没有记录时显示“暂无真实健康数据”，支持刷新和授权入口。
4. **同步历史**保留写入/跳过/错误/耗时和错误信息。
5. **导入小米导出**：选择加密 ZIP → 输入密码 → 解包并显示全部文件、Key 和睡眠记录。
   已解包数据可用“重新解析已解包文件（无需密码）”重新生成总结。
6. **设置**可查看 42 项权限、主题、同步确认、清理 TEST 健康记录、查看错误日志、
   重置同步状态、运行 Phase 7 睡眠完整诊断和查看报告。
7. 清理逻辑只删除本应用写入且客户端 ID 以 `misleep-all-test-` 开头的记录；
   Phase 7 睡眠诊断使用独立的 `misleep-test-` 前缀。

## 已验证结果

- Phase 6 JVM 核心测试：22 tests，0 failures，0 errors，0 skipped。
- Android 0.9.0 真机：设置显示 `全部健康数据权限 42 / 42 已授权`。
- UI 立即同步：`firstPassWritten=21`，`secondPassSkipped=21`，`readback=21`，
  `cleanupDeleted=21`，`leftover=0`，`SUCCESS=true`，耗时 417ms。
- 21 类 readback 各 1 条，全部 `dataOrigin=com.misleep.bridge`。
- Phase 7 完整诊断仍为 `P7_ALL_OK=true`。
- 0.10.0 真机：授权页 5 秒倒计时、复选框禁用、手动勾选、确认按钮启用、
  不可用提示和取消均通过；Health Connect TEST 同步仍写入 21、跳过 21、耗时 414ms。
- 本次未使用截图。

## 已知边界

- 真实小米数据仍需官方导出副本或经审批的 MiHealthKit 服务；本更新只完成多类型
  测试数据链路和界面。
- 加密导入解析的是官方 Mi Fitness 账号数据副本，不会自动写入 Health Connect；
  导入后的 CSV 解析结果目前只在导入页本地显示。
- 已实际解包用户提供的 10.03 MB ZIP：35 个文件、主表 1,097,040 行、23 个 Key、
  1,015 条睡眠记录；完整 CSV 和解析摘要保存在应用私有目录。
- 健康数据页当前为空，直到真实数据源接入或测试数据被保留；自动清理是刻意设计。
- 21 类之外的 Health Connect 记录类型尚未映射。
- 小米账号授权当前不可发起：没有已审批的 OAuth client_id/redirect_uri 和后端
  Token 兑换服务，MiHealthKit 也未对个人开发者开放。当前只能使用官方导出 ZIP
  本地导入。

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

本项目采用 [MIT License](LICENSE) 开源。
