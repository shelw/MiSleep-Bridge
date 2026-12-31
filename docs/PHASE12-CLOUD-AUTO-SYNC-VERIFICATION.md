# MiSleep Bridge Phase 12 — 路线 B 云端自动同步技术验证

日期：2026-12-20  
设备：Redmi K90 Pro Max，Android 17，HyperOS `OS4.0`  
当前稳定安装版本：MiSleep Bridge `0.10.0-debug`（versionCode 12）  
阶段范围：只读审计、独立接口设计、无真实账号的模拟测试；**不生成 APK、不修改稳定版、不登录真实账号、不写入真实 Health Connect 睡眠记录**。  
路线 C（用户主动导出 → 本机导入）保留为备用方案，但不再是主要产品方向。

## 0. 结论与最终决策

**最终决策：B — 技术可行，但存在需要先解决的安全或兼容性问题。**

具体含义：

- **可行部分**：开源项目已经证明“小米账号二维码登录 + 小米健康云私有接口 + Android Health Connect + 后台同步”可以组合成一条技术路线。Better Mi Fitness Sync 的源码已经包含中国区 `hlth.io.mi.com`、`sid` 过滤、`segment_details[]` 解析和回归测试；HC Bridge/GPTHealth 已经包含原生 Android 二维码登录。四个被审项目都是 MIT 许可。
- **为什么不是 A**：Phase 12 禁止真实账号登录，因此本项目尚未在用户的 Redmi K90 Pro Max / 中国区账号上验证一次真实扫码、数据拉取、会话轮换和后台同步。Better Mi Fitness Sync 的 CN HyperOS 重复步数/手机推断睡眠 issue #62 仍是 OPEN；HC Bridge 与 GPTHealth 没有 `hlth.gen_*` 过滤且没有最新的 `segment_details[]` 处理。现有 0.10.0 的 Health Connect 写入器也没有跨来源睡眠去重能力。
- **为什么不是 C**：C 不能自动同步，不符合本阶段的产品目标。C 已用真实导出数据验证过，继续作为用户主动、无账号凭据的安全备选保留。
- **安全门槛**：`passToken` 是账号级长期凭据，不是“只读睡眠”的窄权限；使用非公开云接口也没有小米官方兼容性承诺。只有用户明确同意扫码后，才允许进入受控的真实账号验证。
- **GitHub 代码不等于产品可用**：本次把“源码/测试存在”“公开用户报告”“本机真实账号验证”严格分开；后者目前全部为“未验证”。

## 1. 路线 B 完整技术架构

### 1.1 分层

```text
UI / 设置
  ├─ CloudAuthActivity（风险说明、二维码、授权状态、退出）
  └─ CloudSyncActivity（首次范围、上次成功、立即同步、停止同步）
        │
        ▼
CloudAuthManager / CloudSyncCoordinator
  ├─ XiaomiQrAuth（account.xiaomi.com 长轮询，用户本人扫码）
  ├─ XiaomiCloudSession（passToken → serviceToken/ssecurity）
  ├─ CloudCredentialStore（Android Keystore + AES-256-GCM）
  └─ CloudSyncScheduler（Android JobScheduler）
        │
        ▼
XiaomiCloudSleepDataSource（实现核心 SleepDataSource）
  ├─ XiaomiCloudApi（仅 Xiaomi CN 主机，签名/加密请求）
  ├─ XiaomiCloudSleepParser（segment_details/flat、SID、阶段）
  ├─ CloudSessionIdentityStore（稳定来源 ID / 修订映射）
  └─ HealthConnectSleepOverlapGuard（读取 HC，跨来源保护）
        │  SleepReadBatch
        ▼
现有 Phase 6 核心（不重写）
  ├─ SleepValidator
  ├─ Fingerprints（contentFingerprint / recordKey / clientRecordId）
  ├─ IncrementalSyncEngine + FileSyncStateStore
  └─ SleepWriter
        │
        ▼
现有写入边界（保持不动）
  HealthConnectSleepWriter → HealthConnectSleepMapper → SleepSessionRecord
```

再向下的数据模型：

```text
小米云 sleep payload
  → XiaomiCloudRawSleep（key、sid、数据时间、value）
  → XiaomiCloudParsedSession（bedtime/wake、阶段、时区、来源 SID）
  → 核心 SleepSession（source="xiaomi-cloud"，sourceRecordId 稳定）
  → 校验 → 去重 → 现有 Health Connect 写入
```

### 1.2 为什么新建独立 Cloud Adapter

- 与官方 OAuth 模块严格隔离：现有 `XiaomiAuthManager` 只报告“没有已审批 OAuth 客户端”，不能伪装成官方授权。新模块使用“非官方云同步（实验）”标记。
- 新模块只实现 `SleepDataSource`，不实现或修改 `SleepWriter`；因此现有 0.10.0 的 Health Connect 写入路径、Phase 6 jar、全部健康数据写入器和本地导入器可以保持字节级不变。
- 认证、存储、网络、调度、UI 都在 `com.misleep.bridge.cloud` 内，关闭实验功能不会影响原有功能。
- 0.10.0 实际已有的是 `SleepDataSource` / `SleepWriter` 边界和 JSON 适配器，并没有一个真正的 `DataSourceManager`。Phase 13 不为此重做全局数据源框架；先让 Cloud Adapter 直接实现现有 `SleepDataSource`，避免在未验证路线 B 时扩大重构范围。

### 1.3 认证状态机

```text
Unauthenticated
  → WaitingForQr（展示二维码，只显示一次/到期即失效）
  → WaitingForApproval（用户本人在小米 App 中确认）
  → Authorized（已取得 userId/passToken，交换 serviceToken）→ Syncing
  → SessionExpired（401/70016 或主动刷新失败）→ 停止任务，提示重新扫码
  → Revoked/Disconnected（用户退出/删除凭据）→ Unauthenticated
```

约束：

- 只走二维码/小米本人确认，不增加账号密码、图片验证码或短信验证码输入框。
- 不自动使用剪贴板、不把登录 URL 分享给别人、不把二维码暴露给日志。
- 首次进入前显示独立风险说明并要求用户主动操作；不会在安装后自动签到/自动授权。

### 1.4 与自动同步的接口

新增 `CloudSyncCoordinator`，不直接改 `IncrementalSyncEngine`：

- 输入：当前账号、扫描/增量模式、窗口起止、取消信号。
- 执行：调用 `XiaomiCloudSleepDataSource.readSince(cursor)`，由现有引擎完成校验/去重/写入。
- 输出：标准 `SyncReport` 加上云同步元数据（窗口、SID 统计、跳过手机流、跨来源跳过、下次重试时间）。
- 持久化：业务游标使用现有 `FileSyncStateStore`；新增的只有云来源身份映射和跨来源清理状态。

### 1.5 Health Connect 写入边界与身份策略

- **原始时间戳**：`bedtime` / `wake_up_time` 等保留为 epoch；映射到 `Instant` 和源 `ZoneOffset`，不做“按本地日期重新拼时间”。阶段保留原始起止，裁剪只用于修复源数据越界/重叠。
- **稳定 `clientRecordId`**：核心的 `Fingerprints.clientRecordId` 以 `source + sourceRecordId` 为输入，因此 `sourceRecordId` 不稳定就会在修订时产生新 HC 记录。云端必须增加 `CloudSessionIdentityStore`：以 `sid` + 首次见到的会话别名做稳定映射；同一晚由于修改 bedtime/wake 发生修订时，尽量复用原 `sourceRecordId`。该映射是 Phase 13 必须新增、并需要在真实修订样本上验证的部分。
- **更新**：同一 `sourceRecordId` 内容变化时，`IncrementalSyncEngine` 使用同一 `recordKey`、递增 `clientRecordVersion`，通过现有 `HealthConnectSleepWriter` upsert。相同内容重放则跳过。
- **删除**：现有 `HealthConnectSleepWriter` 没有删除能力；跨来源保护发现本应用记录已被小米/其他来源覆盖时，只允许用新的 `HealthConnectSleepReconciler` 删除 `dataOrigin.packageName == com.misleep.bridge` 的记录。**不删除其他 App 的来源记录。** 这是新增的、受控的清理路径，不替换写入器。
- **权限撤销**：每次同步前检查 READ_SLEEP/WRITE_SLEEP；任一缺失则暂停，不做部分写入。重新授权后从检查点恢复。
- **阶段约束**：Phase 6 `SleepStageType` 不含 UNKNOWN；云解析必须丢弃 state 6/未知阶段，绝不能为了通过校验而猜一个阶段。

这些是设计边界，不是本阶段已通过的验收结果。现有写入器本身不负责跨来源去重，因此不能只凭“复用了 `HealthConnectSleepWriter`”就宣称不重复。

## 2. 中国大陆账号兼容性分析

### 2.1 认证与主机

已从源码确认、与 Phase 11 官方资料一致的区域节点：

- 小米账号二维码入口：`account.xiaomi.com/longPolling/loginUrl`
- 登录/STS 回调：`account.xiaomi.com/pass/serviceLogin`，健康服务 `sid=miothealth`，回调 `sts-hlth.io.mi.com/healthapp/sts`
- 中国区健康数据主机：`hlth.io.mi.com`
- 中国区 STS：`sts-hlth.io.mi.com`

用于云数据请求的身份材料包括 `serviceToken`、`ssecurity`、`userId`/`cUserId`、轮换后的 `passToken`；请求本身使用小米客户端的签名/RC4 加密协议。四个项目中 HC Bridge 已经用纯 Java `HttpURLConnection` 实现这组流程，Better Mi Fitness Sync 已用 KMP/Ktor `MiDirectApi` 实现并从 `sid` 保留每一条的来源。

**结论**：CN 域名、service id、参数和签名代码有明确实现，不是“只支持海外”的项目。但“代码存在 CN 分支”不等于本机账号已经验证；尤其 passToken 的轮换、STS 同意页和扫码结果会随小米服务端变化。

### 2.2 必须保留的睡眠字段

Better Mi Fitness Sync 当前解析器（commit `0b2a467`）的 CN 兼容要点：

1. **日报信封**：真实数据可能是 `segment_details[]` 包装，一天含夜睡 + 午睡多个 segment；段内才有 `bedtime`、`wake_up_time`、`items`。旧项目只读顶层 `items` 会丢掉整晚数据（issue #52）。
2. **扁平兼容**：没有 `segment_details[]` 的旧行 / `watch_night_sleep` / `watch_daytime_sleep` 仍要按单会话解析。
3. **时间字段**：兼容 `start_time`/`start`、`end_time`/`end`、`wake_up_time`/`wakeup_time`，并处理秒与毫秒。
4. **阶段字段**：`items[]` 中的 `state`（兼容 `sleep_state`）；按当前开源实现，1/5 为清醒、2 为深睡、3 为浅睡、4 为 REM；未知值绝不猜成深/浅/REM。
5. **阶段汇总**：`sleep_deep_duration`、`sleep_light_duration`、`sleep_rem_duration`、`sleep_awake_duration`；这些用于识别手机推断流和摘要，不能代替明细阶段。
6. **时区**：小米 `timezone` 是 15 分钟单位（32 = UTC+8），不是分钟也不是秒。睡眠起止需要各自解析 offset；跨午夜时不拆成两天。
7. **睡眠来源 SID**：`data_list` 的每条 item 和 `segment_details` 中的段都带 `sid`。必须保留，不能在解析成“时间 + 值”时丢弃。

### 2.3 手机推断睡眠 vs 可穿戴睡眠

Better Mi Fitness Sync issue #62 提供了真实中国区 HyperOS 证据（Redmi K50 Pro + 小米手环 9 NFC，Mi Cloud 区域 `cn`）：

- **步数**：同一分钟会存在可穿戴 SID 和 `hlth.gen_*` 手机镜像流，两个流相加会约 2 倍。
- **睡眠**：`hlth.gen_*` 手机推断段可以没有深/浅/REM、没有 HR，且起床区间更长；`getLatest("sleep,...")` 经常先返回手机流，把可穿戴的分期睡眠挤掉。
- **已识别的 SID**：手机流以 `hlth.gen_` 开头；`segment_details[]` 里的段有自己的 `sid`，外层行 SID 可能是 `default`。

因此 MiSleep Bridge 不能只看“有没有阶段”或“哪段更长”：

- 保留 SID，优先可穿戴来源；手机流与可穿戴重叠时丢弃手机流。
- 手机流没有可穿戴重叠时保留，不能因为“手机推断不可靠”就直接丢掉用户真实存在的记录。
- 同一可穿戴来源有连续重复数据时，按来源和重叠去重；不能把不同夜晚的短睡/nap 合并掉。
- 阶段 `state=6` 或未知值不能映射成已知阶段；当前 Phase 6 `SleepStageType` 只有 AWAKE/LIGHT/DEEP/REM，所以只能丢弃该阶段，保留整段区间。

> Phase 12 的判定：HC Bridge 和 GPTHealth 的源码中没有 `hlth.gen_` 过滤；HC Bridge 的 `SleepMerge` 对重叠段“保留更长”，恰好可能保留更长的手机推断段；GPTHealth 直接 `distinctBy(startTime)`。它们不能原样作为本项目实现。

### 2.4 时区和跨午夜

- 睡眠会话用绝对 epoch + 起止 `ZoneOffset` 表达；源数据的 UTC+8 时区映射到 Health Connect 时不需要按日拆分。
- Better Mi Fitness Sync 的 `ZoneOffsetResolver` 优先用源 `timezone`，无效时回退设备 system zone。本项目必须沿用“源时区优先、仅缺失时回退”的策略，并在快速验证中记录是否回退（不能静默把 UTC 当中国时间）。
- `startZoneOffset` 和 `endZoneOffset` 分别按 start/end 时间解析；跨日不是特殊处理分支。
- 现有 Phase 11 对真实导出的验证结果仍有效：1,015 条会话、333 条跨午夜、全部 UTC+8；但那是导出数据，不等于云返回数据已验证。

### 2.5 历史与增量

已验证的第三方经验和本项目的保守方案：

| 范围 | 第三方证据 | 本阶段采用的方案 |
|---|---|---|
| 首次历史 | Better 使用 30 天一个窗口，支持 90 天/1 年/自定义/全部历史；mifit README 称 92 天睡眠、7 天带阶段 | 默认最近 30 天，30 天分块，从上到下，可续传；不先承诺 90 天带阶段可用 |
| 日常增量 | Better 后台只取最近 1 天，手动同步范围可配 | 每次重读最近 3 天（覆盖修订），再向前推进 |
| 全量/旧数据 | 非官方接口没有稳定承诺；协议或保留期可能变 | 只作为用户明确的“回补历史”任务，不默认后台无限扫 |
| Latest 接口 | issue #62 明确说明 `getLatest` 可能被手机流占满 | CN 云客户端以 `get_fitness_data_by_time` 为主，`getLatest` 只作辅助；不能只依赖 Latest |

推荐的数据键：`sleep`、`watch_night_sleep`、`watch_daytime_sleep`，以及小米健康生态的开放睡眠键 `com.xiaomi.sleep.health`（是否返回取决于手表/账号，失败应被隔离，不能让整次同步失败）。后者的实际支持情况必须在用户账号上验证，不能凭已实现的第三方项目就认定本账号有数据。

### 2.6 与小米运动健康自己写入 Health Connect 的数据重复

这是比“同一云端数据重复拉取”更大的风险：

- Better Mi Fitness Sync 的 HC 写入只做自己的 upsert / 版本更新，没有读取其他来源的睡眠；其 `clientRecordId` 是按开始时间计算的。
- GPTHealth 直接 `insertRecords`，更没有跨来源检查。
- HC Bridge 实现了跨来源合并，但会保留“更长”的段，CN 手机流可能被保留。
- 现有 MiSleep 0.10.0 的 `HealthConnectSleepWriter` 只负责按自己的 `clientRecordId` insert/update；`IncrementalSyncEngine` 只处理本应用状态，Cross-app dedupe 不在其中。
- GPTHealth 的 README 也直接提示：如果已有其他工具同步相同指标，可能出现重复。这不是理论担忧，而是该实现自己承认的限制。

因此若小米运动健康 App 已经在写 Health Connect 睡眠，我们必须先读出现有（包括其他 origin 的）`SleepSessionRecord`，以重叠/覆盖规则决定是否写入，而且只删除本应用自己的重复。这个保护不能加到现有写入器里；应放在新的 `HealthConnectSleepOverlapGuard`。该规则参考 HC Bridge 的 `SleepMerge`，并修正其“更长优先”可能留下的手机推断段；它不是对跨来源去重的真机验证，不能在报告阶段宣称完成。

## 3. 四个重点项目的实现差异

审计 commit（2026-12-20 本机浅克隆）：

| 项目 | 许可 | 审计 HEAD / 最近提交 | 星标（Phase 11 抓取） |
|---|---|---|---:|
| Better Mi Fitness Sync | MIT | `0b2a467`，2026-12-20 | 94 |
| HC Bridge | MIT | `9738511`，2026-12-11 | 8 |
| GPTHealth | MIT | `eeaf488`，2026-12-12 | 1 |
| mifit | MIT | `65c984f`，2026-12-17 | 20 |

### 3.1 认证与凭据存储

| 项目 | 认证路径 | 是否密码/验证码 | `passToken` 存储 | 备注 |
|---|---|---|---|---|
| **Better Mi Fitness Sync** | 邮箱+密码为主，也可从浏览器登录后粘贴 STS 回调 URL；**没有看到二维码主流程** | 是（主流程） | app 私有 DataStore，**没有 app 层加密**；密码另行用 Keystore AES-GCM | 源码 `MiAuth.kt` 有 STS 浏览器回调，但需要用户手动复制 URL |
| **HC Bridge** | 原生 App 展示二维码，轮询小米登录 URL | 否 | 普通 `SharedPreferences` 明文（`Prefs.saveCreds`） | 二维码为主路径；`WebLoginActivity` 是备用 |
| **GPTHealth** | 调用 GP 库的二维码登录 URL 并在浏览器打开，长轮询 | 否 | `EncryptedSharedPreferences`（Android Keystore，`vault()`） | 默认把登录页交给浏览器，但凭据不是浏览器 Cookie；token 存在加密容器 |
| **mifit** | 终端二维码；登录后探测账号区域 | 否 | `~/.mifit/session.json`，仅文件权限 0600，**明文 JSON** | Python，不是 Android 原生 |

补充证据：

- HC Bridge `CloudApi.kt` 用 `https://account.xiaomi.com/longPolling/loginUrl`，`sid=miothealth`，回调 `https://sts-hlth.io.mi.com/healthapp/sts`；登录后立即用 `userId + passToken` 调 `serviceLogin` 换取 `ssecurity`/`serviceToken`。
- GPTHealth 是 HC Bridge 云客户端的衍生实现；需要 `EncryptedSharedPreferences` 的 `MasterKey`，token 在 `vault.edit().putString("token", pair.second)` 写入加密容器。
- mifit README 自己说明 `passToken` 可换取其他小米服务 token、等于整个账号的访问权，会保存到本机会话文件并用它续期会话；这不是“只读睡眠”最小权限。
- HC Bridge 源码会把“passToken 已轮换并回写”写进日志，但没有发现打印 token 值。mifit 的 `Session.__repr__` 和 `save_session` 会避免在错误/日志中显示 token；不过 session.json 内容是明文。

### 3.2 中国区与睡眠能力

| 项目 | 中国区 | 睡眠 payload | 手机推断睡眠 | 历史/增量 | Android 原生 | 自动同步 |
|---|---|---|---|---|---|---|
| **Better** | 有 `cn`、CN host 和真实 CN issue；最新源码修了 #62/#52 | `segment_details[]` + 扁平 + items 别名 + 毫秒 + SID；含 `watch_*`/开放睡眠键 | **有**：`hlth.gen_*`、手机/staged 分级、重叠去重 | 30 天历史窗口；后台取最近 1 天；只调用 `getLatest` 的旧问题已修复 | 是，KMP Android | WorkManager，含手动立即同步和每天会话刷新 |
| **HC Bridge** | 固定 CN host；二维码；无多区域探测 | 只读 `items`，**没有 `segment_details[]`**；有阶段映射 | **没有 SID 过滤**；`SleepMerge` 以较长段优先 | 有回补/缺口扫描；睡眠按时间窗抓取 | 是，Kotlin/Java | WorkManager 周期 + 前台/手动入口 |
| **GPTHealth** | 固定 CN host；二维码 | 只读 `items`，同样缺 `segment_details` | **没有 SID 过滤**；`distinctBy(startTime)` 不是重叠去重 | 默认起点为 7 天，可调整；每轮今天 + 前 2 天，最多检查 6 个历史日 | 是，Kotlin | WorkManager 定时，本地加密档案 |
| **mifit** | 作者在一个中国区账号逐项核对；其他区域有真实 issue | 会话、阶段、每日摘要、原始 sleep；支持阶段时间线 | 没有看到与 Better #62 相同的完整 SID 过滤方案 | 声称 92 天睡眠/7 天阶段；由 Python SDK 拉取 | 否，需要 Python 3.12 | 非 Android 后台；可通过本地服务/HTTP |

结论：

- **认证最符合安全要求的参考是 HC Bridge 的 QR 流程；最符合本地加密要求的是 GPTHealth 的 vault；最成熟的中国区睡眠解析是 Better 的 parser；但没有任何一个项目单独满足本项目全部要求。**
- Better 的 WorkManager 设计、会话每日刷新、30 天回补和限流/重试逻辑也值得参考；采用它的 parser 行为和在 MIT 条件下小范围实现，不应直接引入整个 Compose/KMP 依赖。

### 3.3 维护与真实使用证据

- Better 的 issue #62 在 2026-12-13 仍为 **OPEN**：标题即 CN HyperOS / Mi Fitness 重复步数和手机推断睡眠。最新 HEAD 已有对应修复代码和回归测试，但没有看到 issue 关闭或用户在最新版上确认；这是“源码修复可审查，但真实 CN 机器尚未完成验收”的直接证据。
- Better #52（`segment_details[]` 回归）已关闭，当前源码有对应处理；说明该格式确实在小范围内波动过。
- HC Bridge 的 issue #1 仍在请求预编译 APK；仓库更新到 2026-12-11，但缺少公开 CN 实账号验证记录。其源码注释包含多晚真机观察，不能替代独立复测。
- GPTHealth 只有 1 星标，没有找到独立 CN 账号成功报告；README 明确测试（至少部分）使用模拟数据/有限覆盖。
- mifit 的 README 注明“one account in China region”验证范围，并直说其他区域问题真实存在；这是最透明的范围说明，但它不是 Android 原生路线。

## 4. 认证凭据安全方案

### 4.1 威胁与权限边界

1. `passToken` 是账号级长期令牌；泄漏后可换取其他服务 token，风险高于“睡眠数据读权限”。
2. 绝不接受密码、短信/邮箱验证码、Cookie 或用户粘贴的 passToken 进入本 App；只使用用户本人扫码后的 QR 登录结果。
3. 不将任何认证信息或健康数据发送给 AI、分析服务或第三方服务器；网络只允许小米认证/健康域。
4. 二维码本身和登录跳转 URL 有会话时效；只显示必要页面，不写入日志/截图/剪贴板。
5. 这是非官方 API。需要在首次授权页明确显示“非官方、可能违反服务条款、协议变化可能导致同步失败”，用户取消不影响现有本地导入功能。

### 4.2 Android Keystore 存储

新增 `CloudCredentialStore`（不依赖旧的官方 OAuth `XiaomiSessionManager`）：

- Keystore 别名只用于本应用；生成不可导出的 AES-256-GCM key（`KeyGenParameterSpec`，GCM，128-bit tag）。
- 进入加密 blob 的会话字段：`userId`、`passToken`、`serviceToken`、`ssecurity`、`deviceId`、`cUserId`、`region`、凭据版本和最近轮换时间；账号标识用于持久化和匹配，但也要加密。`serviceToken`/`ssecurity` 是短周期会话凭据，加密保存可以避免每次后台同步都重复请求 passport。
- cookies 不单独落盘；每次请求只在内存中根据会话字段构造 `Cookie` 头。
- 密文格式 `[version][IV][ciphertext+tag]`，AES-GCM AAD 固定包含包名/存储版本；密文写在 app 私有 SharedPreferences/文件，启用 `allowBackup=false`。
- 写入原子性：单进程 Mutex + 同一事务/临时文件加 fsync/rename；`passToken` 服务端轮换时必须 `compare-and-swap`，如果当前账号/旧 token 已变，放弃写入。
- 解密失败（Keystore key 被系统失效、密文损坏）视为会话失效：删除密文、取消同步、提示重新扫码。不要回退到明文。
- 退出/断开账号：取消所有 JobScheduler 任务；删除加密 blob；删除凭据后可删除 Keystore alias（使残留密文永久不可解）；是否删除本应用写入 HC 的云来源记录另设用户确认，不默认删除健康数据。
- 不要求锁屏认证来解密（`setUserAuthenticationRequired(false)`），否则背景自动同步无法运行；代价是设备解锁后的本地攻击/root 不在防护范围内，需在风险说明中写清。

### 4.3 日志、网络和异常

- 统一 `SecretRedactor`：绝对不打印 token、cookie、账号 ID、完整请求体/响应体、含查询参数的登录 URL。
- Cloud API 错误：只记录 HTTP 状态、业务 code、重试类别和窗口时间；不打印响应原文。
- 允许的网络主机白名单（精确匹配）：
  - `account.xiaomi.com`
  - `sts-hlth.io.mi.com`
  - `hlth.io.mi.com`
- 重定向只允许上述主机；拒绝任意第三方域名。HTTPS 校验证书；本期不引入证书固定，以免手机系统证书更新导致断连，但主机白名单是强制。
- 禁止向第三方服务器上传健康数据；不上报崩溃时的原始请求；不写健康记录到日志。
- 崩溃/错误提示显示“登录失效/网络失败”，不显示匿名化的 URL 或 token 片段。

## 5. 自动同步实现方案

### 5.1 后台任务机制

两个第三方项目使用 WorkManager，但 **0.10.0 当前不是 Gradle 工程**：`build-apk.sh` 用 kotlinc、d8 和手工 jar 构建，现有运行时只有 Health Connect 等 jar，没有 AndroidX WorkManager/Startup 栈。为了不把 Phase 12 变成构建系统迁移，也不引入大量依赖，本阶段推荐：

**Phase 13 使用 Android 平台 `JobScheduler` + `JobService` 作为第一实现；接口与调度解耦，未来迁移 Gradle 时可以替换为 WorkManager。**

- 平台能力：API 26+ 可用、系统持久化、网络约束、电池约束、退避、重启后保留（需要 job persisted）。
- 限制：最小周期 15 分钟，周期不是精确时间；HyperOS 省电策略仍可能延迟。UI 必须显示“上次成功时间”，不能向用户承诺实时性。
- 若迁移到 Gradle/AndroidX，再评估 WorkManager 的 unique periodic work、expedited manual sync 和更细的 Retry 语义；本次不引入 WorkManager。

### 5.2 调度与生命周期

| 场景 | 设计 |
|---|---|
| 首次授权 | 用户主动点击“开始同步”；默认最近 30 天，按 30 天窗口从新到旧；每窗完成后保存游标 |
| 日常增量 | 每 6 小时尝试一次周期 Job；始终重读最近 3 天以捕获睡眠修订；有网络约束且电量不低 |
| 会话保活 | 单独每天一次刷新 Job；passToken 每次 serviceLogin 都可能轮换，成功后立即原子加密保存 |
| 手动立即同步 | 用户点击时直接在前台协调器运行，或安排一次性 Job；与周期 Job 共享单实例互斥 |
| 网络中断 | 不推进未完成窗口游标；首次退避 15 分钟，逐次指数/分级到 6 小时；尊重服务端 Retry-After |
| 认证失效 | 识别 401、业务认证码或 `SessionExpired` 后**停止重试**；显示“需要重新扫码”，不循环打账号接口 |
| 重复记录 | 同一批、同一账号重放由已有 Fingerprints/IncrementalSyncEngine 处理；跨应用来源由新的 OverlapGuard 处理 |
| 部分失败 | 单条解析失败记录错误并继续；单条写失败由引擎阻止游标前进，保留窗口以便下一轮重试 |
| 用户停止 | 取消周期/一次性 Job，标记 autoSync=false；保留凭据直到用户点击“断开账号”；“断开”才删除凭据 |
| 权限被撤销 | 同步前检查 READ_SLEEP + WRITE_SLEEP；缺失时暂停并提示到 Health Connect 设置恢复，不部分写入 |

实现要点：

- `JobService` 在一次执行中只处理一个有上限的同步窗口；保存检查点后结束，避免长时间占用单个 Job；下一窗口另排或下次继续。
- `onStopJob` 取消网络并返回 `true`，以便系统重新调度。所有写入用幂等 `clientRecordId`，重试不会重复。
- 后台无界面；不要在通知中显示睡眠阶段或账号 ID；最多显示“小米云同步已暂停/需要重新授权”的泛化状态。
- 使用应用级互斥 + 调度器一次只允许一个数据 Job；频繁点“立即同步”不能并发登录或写两次。

### 5.3 会话刷新与撤销

- 初次 QR 登录后：`userId` + `passToken` → `serviceLogin` 换 `ssecurity`/`serviceToken` → 校验账号区域（首版只接受 CN；其他区域明确失败），把它们一起写入 Keystore 保护的会话 blob。
- 普通同步：优先复用加密保存的短周期 `serviceToken`/`ssecurity`；只有超过每日刷新阈值或收到 401 才重新换会话。
- 每日刷新：用加密保存的 `passToken` 重新走 passport 流程；若服务端返回新 `passToken`，在单事务中替换旧值并更新轮换时间。
- 遇到 401/过期：先用当前 `passToken` 尝试一次刷新；若仍被拒绝，停止并标记 `SessionExpired`，不重复刷新。
- 退出或重装：重装后 Keystore key 不在，旧密文不可解（正常）；重新扫码是唯一恢复方式。不要试图从外部备份恢复 token。

## 6. 现有 0.10.0 代码复用清单

| 可复用组件 | 如何用 | 是否改动 |
|---|---|---|
| `core.model.SleepSession` | 云解析后的统一模型；`source="xiaomi-cloud"`；保留原始 offset | 否 |
| `SleepStage` / `SleepStageType` | 映射 AWAKE/LIGHT/DEEP/REM | 否 |
| `SleepValidator` | 阶段越界、重叠、零/负长度校验 | 否 |
| `Fingerprints` | 稳定 `sourceRecordId`、content fingerprint、version 更新、`clientRecordId` | 否 |
| `IncrementalSyncEngine` | 同一来源的增量、跳过与版本更新 | 否；外部补充 ID 映射与跨来源保护 |
| `FileSyncStateStore` / `FileErrorLog` | 云游标、写入状态、错误日志 | 否 |
| `SleepWriter` | 由现有 Android writer 实现；云模块只产生 `SleepWriteRequest` | 否 |
| `HealthConnectSleepMapper` | 阶段和 offset 转换 | 否 |
| `HealthConnectSleepWriter` | 只调用其 `write()`，不改实现 | 否 |
| `HealthConnectSleepInspector` | 现有读取/清理工具，作为输出验证参考 | 否；跨来源读取另行新增 reader，避免改变现有 helper 语义 |
| `XiaomiExportImporter` / `XiaomiFitnessCsvParser` | 路线 C 备用入口 | 否 |
| `XiaomiAuthActivity` | 了解现有官方 OAuth 的风险披露样式和 UI 模式 | 否；新实验入口独立 |
| `MainActivity` | 增加“非官方云同步（实验）”入口 | Phase 13 才改 |
| `AndroidManifest.xml` | 只新增 INTERNET 等必要权限、JobService 和新 Activity | Phase 13 才改 |

必须注意：

- 现有 `IncrementalSyncEngine` 不知道其他 App 的 Health Connect 来源，也不知道 `clientRecordId` 以外的身份变化；**不能把“已复用引擎”等同于“跨来源已去重”**。
- 现有 `HealthConnectSleepInspector.readAllAppRecords` 只返回本 app 记录（设计如此）。Cloud 的跨来源保护需要新的读取器，在 READ_SLEEP 权限下读取所有 origin 的 `SleepSessionRecord`，并仅对本 app 的 record 执行删除。
- `SleepStageType` 不含 UNKNOWN；state 6 必须丢弃该阶段，不能改核心枚举。
- `XiaomiAuthManager` 表示官方 OAuth 未配置的既有状态；云模块不得把它改成“已授权”，也不得复用其 `XiaomiSessionManager` 存放 passToken。

## 7. 预计修改文件清单（Phase 13，未实施）

新增（建议放在独立 `cloud` 包）：

```text
app/src/main/java/com/misleep/bridge/cloud/CloudModels.kt
app/src/main/java/com/misleep/bridge/cloud/CloudAuthManager.kt
app/src/main/java/com/misleep/bridge/cloud/XiaomiQrAuth.kt
app/src/main/java/com/misleep/bridge/cloud/XiaomiCloudSession.kt
app/src/main/java/com/misleep/bridge/cloud/XiaomiCloudApi.kt
app/src/main/java/com/misleep/bridge/cloud/XiaomiCloudRegion.kt
app/src/main/java/com/misleep/bridge/cloud/XiaomiCloudSleepParser.kt
app/src/main/java/com/misleep/bridge/cloud/XiaomiCloudSleepDataSource.kt
app/src/main/java/com/misleep/bridge/cloud/CloudCredentialStore.kt
app/src/main/java/com/misleep/bridge/cloud/CloudSessionIdentityStore.kt
app/src/main/java/com/misleep/bridge/cloud/HealthConnectSleepOverlapGuard.kt
app/src/main/java/com/misleep/bridge/cloud/CloudSyncCoordinator.kt
app/src/main/java/com/misleep/bridge/cloud/CloudSyncJobService.kt
app/src/main/java/com/misleep/bridge/cloud/CloudSyncScheduler.kt
app/src/main/java/com/misleep/bridge/cloud/CloudSyncState.kt
app/src/main/java/com/misleep/bridge/cloud/CloudAuthActivity.kt
app/src/main/java/com/misleep/bridge/cloud/CloudSyncActivity.kt
app/src/main/res/values/strings_cloud.xml
```

预计修改：

```text
app/src/main/AndroidManifest.xml   # INTERNET/ACCESS_NETWORK_STATE；CloudJobService；新 Activity
app/src/main/java/com/misleep/bridge/MainActivity.kt   # 实验入口/状态入口
build-apk.sh                          # 仅在需要打包新资源/版本时改；不引入运行时库
```

需要新增的权限/声明：

- `android.permission.INTERNET`
- `android.permission.ACCESS_NETWORK_STATE`（用于状态展示；JobInfo 的 required network 不替代 UI 检查）
- 若要 persisted jobs 并自行处理重启：`RECEIVE_BOOT_COMPLETED`；JobScheduler 的 `setPersisted(true)` 按 Android 文档需要该权限。
- `CloudSyncJobService` 声明 `android:permission="android.permission.BIND_JOB_SERVICE"`，`exported="false"`。

明确不改：

- `app/libs/misleep-core.jar`（Phase 6 核心）
- `HealthConnectSleepWriter.kt`、`HealthConnectSleepMapper.kt`、`HealthConnectAllHealthWriter.kt`
- `SleepWriter` 接口和 `IncrementalSyncEngine`
- 现有导入器、CSV 解析器、加密 ZIP 解包逻辑
- 官方 OAuth 说明页面的“不可用”状态
- 已安装的 0.10.0 APK

依赖策略：

- 优先用平台 API（`HttpURLConnection`、`org.json`、Keystore、JobScheduler）+ 现有 Gson/coroutines；**不引入 Ktor、Compose/KMP 或 AndroidX WorkManager/Security 整套依赖**。
- Better 的 CN 解析逻辑是 MIT；如需在代码中改写/移植，保留版权和 MIT notice。
- HC Bridge/GPTHealth 是 MIT；如借用 QR/API 片段同样保留 notice。
- 不使用 GPL-3.0 的 MiSDK 存档镜像代码，除非整个 MiSleep Bridge 接受 GPL。

## 8. 无法验证的技术假设

以下都**没有**在真实账号/设备上验证，不能当作已成立的前提：

1. Redmi K90 Pro Max / HyperOS 4 上的 QR 登录是否仍能通过当前小米 passport 页面，以及是否触发额外安全确认。
2. 用户中国区小米账号在 `com.mi.health` 的 `sid` 是否与开源项目的 CN 样本完全一致；是否可能同时存在多个可穿戴 SID、多个区域注册。
3. 当前服务器是否仍返回 `segment_details[]`、`watch_*` 或 `com.xiaomi.sleep.health`；该账号是否有手表开放睡眠键。
4. `passToken` 的实际有效期、STS 同意页、轮换行为，以及在长时间无同步时是否保持可续期。
5. 历史范围能回溯多久；阶段明细是否只保留 7 天；30 天/90 天窗口是否会遇限流、空响应或截断。
6. `sid` 过滤和“手机流 vs 可穿戴流”规则在最新 CN 数据上是否与 Better 的 issue #62 样本一致；Better #62 仍未关闭。
7. 云数据写入后与小米运动健康已有 Health Connect 记录的跨来源去重效果；真实 HC 写入本次被禁止。
8. 时区字段是否始终存在、是否会出现跨时区旅行；当前只有开源代码和 Phase 11 导出样本证据。
9. `JobScheduler` 在 HyperOS 省电/自启限制下的实际调度周期、宽限窗口、重试次数和电量消耗。
10. 用户撤销 Health Connect 权限、关闭小米运动健康后台、更换手表/账号后的行为。
11. 非官方接口的 ToS/账号风险和对账号的实际影响；这不是纯技术问题，需要用户知情。
12. 0.10.0 的定制 `build-apk.sh` 能否在最终实施时无痛加入 JobService 和网络权限；需要真实构建与安装验证。

## 9. 实际测试结果与证据

### 9.1 本次实际执行

- 只读审计了四个项目的当前源码、LICENSE、最近提交和公开 issue；没有登录任何小米账号。
- 对照源码确认了二维码/密码认证、凭据存储、CN host、`segment_details[]`、SID 过滤、HC 写入、WorkManager/JobScheduler 等实现。
- 运行了 Better Mi Fitness Sync 的 **合成数据 host 单元测试**（不涉及真实账号/真实小米网络）：

```text
cd /tmp/p11repos/ilyasaftr_better-mi-fitness-sync
ANDROID_HOME=/root/android-sdk ./gradlew :composeApp:testAndroidHostTest \
  --tests 'com.bettermifitness.sync.data.parse.MiFitnessParsersTest'

BUILD SUCCESSFUL in 22m 38s
MiFitnessParsersTest: tests=50, failures=0, errors=0, skipped=0

ANDROID_HOME=/root/android-sdk ./gradlew :miclient:androidTest \
  --tests 'com.mifitness.miclient.auth.MiRegionTest'

BUILD SUCCESSFUL in 1m 34s
MiRegionTest: tests=6, failures=0, errors=0, skipped=0
```

运行环境：Linux aarch64 主机、JDK 17、Android SDK Platform 37.2 / Build-Tools 36.0.0；这两组测试运行在
host JVM 上，不是 Android 真机 instrumentation，也没有访问小米服务器。

另在隔离的临时目录运行了一个不接入应用、不联网、不访问真实账号和 Health Connect 的
`CloudSleepProbe.java`，使用与 Better #62 相同结构的合成 CN 样本验证本报告提出的过滤/映射规则：

```text
PASS synthetic CN cloud sleep probe
envelope=1 wearable=2100177391 start=1700000000 end=1700029160 tzQuarters=32
phoneOnlyKept=1 unknownStateDropped=1 zeroStageDropped=1 legacyMsParsed=1
crossMidnight=2026-12-19->2026-12-20 offsetSeconds=28800
```

该测试类 `MiFitnessParsersTest` 共 50 个用例；与本路线相关的覆盖包括：
- `segment_details[]` 多段会话；
- `hlth.gen_*` 手机推断流与可穿戴流重叠时只保留可穿戴；
- 纯手机流无重叠时保留；
- 无阶段与有阶段重叠时保留有阶段；
- `watch_night_sleep` / `watch_daytime_sleep` / 开放睡眠键；
- `items` 的 start/end 别名与毫秒时间。

这只能证明 **Better 的开源 parser 对合成样本的行为和测试本身通过**，不能证明当前用户账号的真实云数据或当前服务器协议可用。

### 9.2 本次未执行

- 没有扫码登录、没有向 `account.xiaomi.com` 或 `hlth.io.mi.com` 发起登录/数据请求；
- 没有输入密码、验证码或读取任何 `passToken`；
- 没有修改设备当前安装的 0.10.0，也没有生成 APK；
- 没有向真实 Health Connect 写入或删除任何真实睡眠数据；
- 没有验证真实账号的中国区云端睡眠、真实跨日时区或后台 JobScheduler 执行。

### 9.3 现有 0.10.0 的复用基础

Phase 11 已对真实小米导出数据执行过 `SleepValidator`/`Fingerprints` 验证（1,015 条会话；剔除一个零长度阶段后 1,015/1,015 通过；1,015 个 `clientRecordId` 无重复），Phase 7/8 已对合成睡眠执行过 Health Connect 写入/重放验证。它们说明现有 Phase 6 核心可以承载云适配器的输出，但这两组结果**不是** Phase 12 云同步验证。

## 10. 后续开发工作量评估

| 工作包 | 内容 | 预计 |
|---|---|---:|
| 认证与凭据 | QR 登录、STS 换取、Keystore AES-GCM、原子轮换、退出撤回 | 2–3 人日 |
| CN 云客户端 | 主机/签名/RC4、分页、时间窗、会话刷新与错误分类 | 2–3 人日 |
| 睡眠解析与映射 | segment/flat、SID 过滤、阶段清洗、时区、稳定 ID、修订匹配 | 2–3 人日 |
| 跨来源保护 | 读取已有 HC 睡眠、重叠规则、只清理本应用记录、测试 | 2–3 人日 |
| 自动同步 | JobScheduler、首次回补、增量、重试、权限撤销、用户停止 | 2–3 人日 |
| UI 与风险说明 | 非官方标识、二维码、状态、范围、断开账号 | 1–2 人日 |
| 真机与账号验证 | 经用户明确同意的受控账号测试、连续夜间测试、兼容性修正 | 2–3 人日 + 等待时间 |
| **合计** | 不含协议变更后的持续维护 | **约 13–20 人日** |

对比 Phase 11 的 7–10 人日估算，增加的部分主要是**跨来源 Health Connect 去重、稳定身份/修订映射和真实账号验证**，而不是 UI。

## 11. 进入正式开发前的门槛（从 B 变成 A）

在用户明确同意真实账号验证之前，不实施登录或数据访问。建议的受控门槛：

1. 用户单独确认“允许本应用通过二维码访问我的中国区小米账号健康数据”；确认范围、非官方风险、账号级 passToken 风险、退出方式。
2. 只构建调试版/实验分支的新 Cloud Adapter；不修改正式 0.10.0 安装，不生成对外 APK。
3. 先只扫码并拉取最近 7 天 sleep 到**内存**，显示数量、SID 统计、时区和阶段，不写 HC；与 Mi Fitness App 对照。
4. 确认手机流过滤、`segment_details[]`、跨午夜和旧数据修订；至少验证 7 个夜晚。
5. 用户第二次明确同意后，才写入有限的测试记录并验证：重复同步不增加记录、与小米自己写入的 HC 不重复、删除只影响本应用记录、权限撤销后安全失败。
6. 通过后才把独立 Cloud Adapter 接入正式构建；仍保留路线 C 入口。

## 12. 参考与证据链接

- [Better Mi Fitness Sync](https://github.com/ilyasaftr/better-mi-fitness-sync) — MIT；审计 commit `0b2a4671fc76d9c85f5f8daff7cfcbe24954b180`
- [Better CN issue #62（OPEN）](https://github.com/ilyasaftr/better-mi-fitness-sync/issues/62)
- [Better segment_details issue #52](https://github.com/ilyasaftr/better-mi-fitness-sync/issues/52)
- [Better `MiFitnessParsers.kt`](https://github.com/ilyasaftr/better-mi-fitness-sync/blob/0b2a4671fc76d9c85f5f8daff7cfcbe24954b180/composeApp/src/commonMain/kotlin/com/bettermifitness/sync/data/parse/MiFitnessParsers.kt)
- [Better `HealthRepository.kt`（getLatest + by-time + 过滤）](https://github.com/ilyasaftr/better-mi-fitness-sync/blob/0b2a4671fc76d9c85f5f8daff7cfcbe24954b180/composeApp/src/commonMain/kotlin/com/bettermifitness/sync/data/repository/HealthRepository.kt)
- [Better `MiSyncWorker.kt`](https://github.com/ilyasaftr/better-mi-fitness-sync/blob/0b2a4671fc76d9c85f5f8daff7cfcbe24954b180/composeApp/src/androidMain/kotlin/com/bettermifitness/sync/sync/MiSyncWorker.kt)
- [Xiaomi Health Connect Bridge](https://github.com/OhiyoX/xiaomi-health-connect-bridge) — MIT；审计 commit `9738511c4869d9a4711ccda64e9b2f619a39795b`
- [HC Bridge `CloudApi.kt`](https://github.com/OhiyoX/xiaomi-health-connect-bridge/blob/9738511c4869d9a4711ccda64e9b2f619a39795b/app/src/main/java/id/harness/hcbridge/CloudApi.kt)
- [HC Bridge `SleepMerge.kt`](https://github.com/OhiyoX/xiaomi-health-connect-bridge/blob/9738511c4869d9a4711ccda64e9b2f619a39795b/app/src/main/java/id/harness/hcbridge/logic/SleepMerge.kt)
- [GPTHealth](https://github.com/hanchu0818/GPTHealth) — MIT；审计 commit `eeaf4889b5eec42ef1fdf273f095756da3e2db3c`
- [Jenwein/mifit](https://github.com/Jenwein/mifit) — MIT；审计 commit `65c984f55eaba804824bc3720cdc80e85db7e891`
- [mifit `session.py`（明文 0600 会话文件与脱敏 repr）](https://github.com/Jenwein/mifit/blob/65c984f55eaba804824bc3720cdc80e85db7e891/src/mifit/auth/session.py)
- Phase 11 报告：`docs/PHASE11-THIRD-PARTY-RESEARCH.md`
