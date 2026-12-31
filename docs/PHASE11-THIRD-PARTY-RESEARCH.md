# MiSleep Bridge Phase 11 — 第三方小米健康数据接入技术调研

日期：2026-12-20  
设备：Redmi K90 Pro Max，Android 17，HyperOS `OS4.0`  
当前安装版本：MiSleep Bridge `0.10.0-debug`（本次只调研与验证，没有发布 0.11.0 APK）  
调研目标：核实第三方小米运动健康项目能否在不依赖小米官方开发者审批的情况下，把真实睡眠数据接入现有 Health Connect 写入层。

> 结论先行：**存在不需要小米开放平台审批的可行路线，但“自动云同步”和“可信、可长期维护”不能同时保证。**
>
> 最短、最安全、且已用真实数据验证过的路线是 **路线 C：用户主动从小米隐私中心导出数据副本 → App 本地解析 → 现有 Phase 6 校验/去重 → 现有 Health Connect 写入器**。当前 0.10.0 已具备前两步，主要缺口只是“把解析结果转换为统一 SleepSession 并写入 Health Connect”，预计 1–2 个工作日。
>
> 路线 B 有真实 Android 开源先例（扫码登录 + 非官方小米健康云 + Health Connect），因此技术上可行；但这些项目依赖非公开接口、需要保存账号级 `passToken`，且部分项目用账号密码登录或在 CN HyperOS 上存在重复步数/手机推断睡眠问题。本次没有在用户账号上登录这些项目，不能把它们称为“已在本机验证可用”。

## 1. 调研方法与证据边界

本次做了以下工作：

- 在 GitHub 搜索并浅克隆 9 个相关仓库，读取源码、提交时间、许可证、权限声明和依赖。
- 查看公开 issue，寻找真实用户反馈、CN 区域问题和睡眠同步故障。
- 用现有真实小米导出摘要调用项目 Phase 6 的真实 `SleepValidator` 与指纹逻辑，验证睡眠会话、阶段、时区和去重。
- **没有做**：没有让任何第三方 App 使用用户小米账号登录；没有输入账号密码、验证码或导入 `passToken`；没有把真实睡眠写入 Health Connect 进行“真机云同步”验收。

因此，本报告把“源码存在”“有用户报告”“本机真实数据验证”和“本机实网登录验证”明确分开。没有实网验证的地方不会写成成功。

## 2. 调研项目与仓库清单

截至 2026-12-20 的 GitHub 数据：

| 项目 | 仓库 | 星标 | 最近提交 | License | 语言/形态 |
|---|---|---:|---|---|---|
| mifit | [Jenwein/mifit](https://github.com/Jenwein/mifit) | 20 | 2026-12-17 | MIT | Python 3.12，CLI/SDK/MCP |
| mihealth-api | [Aaron-gx/mihealth-api](https://github.com/Aaron-gx/mihealth-api) | 23 | 2026-12-03 | MIT | Python + Flask + SQLite |
| MiFitnessHass（上游） | [batareya16/MiFitnessHass](https://github.com/batareya16/MiFitnessHass) | 4 | 2026-06-20 | MIT | Home Assistant 集成，Python |
| MiFitnessHass（CN/SMS fork） | [riyuexingchennnn/MiFitnessHass](https://github.com/riyuexingchennnn/MiFitnessHass) | 2 | 2026-12-11 | MIT | Home Assistant 集成，Python |
| Better Mi Fitness Sync | [ilyasaftr/better-mi-fitness-sync](https://github.com/ilyasaftr/better-mi-fitness-sync) | 94 | 2026-12-20 | MIT | Kotlin Multiplatform，Android/iOS |
| Xiaomi Health Connect Bridge | [OhiyoX/xiaomi-health-connect-bridge](https://github.com/OhiyoX/xiaomi-health-connect-bridge) | 8 | 2026-12-11 | MIT | Kotlin/Java Android |
| GPTHealth | [hanchu0818/GPTHealth](https://github.com/hanchu0818/GPTHealth) | 1 | 2026-12-12 | MIT | Kotlin Android |
| MiSDK 存档镜像 | [wenxixixi-miao/mi-fitness](https://github.com/wenxixixi-miao/mi-fitness) | 27 | 2026-09-08 | GPL-3.0 | Python SDK，原仓库已删除 |
| PulseBridge | [Artikone/PulseBridge](https://github.com/Artikone/PulseBridge) | 0 | 2026-12-18 | 无 | 只有 README，无可运行代码 |

补充：

- `MistEO/MiSDK` 原仓库已删除；`wenxixixi-miao/mi-fitness` 是存档镜像，不建议作为长期依赖。
- `Artikone/PulseBridge` 只有一行 README，没有源码、没有 License，不能凭项目名判断“已实现”，本次不列入可用方案。
- 搜索结果中还有若干 iOS-only、旧版 Mi Fit/Zepp 导出器或广告清理模块；它们不直接解决“在 Android 上读取 Mi Fitness 睡眠并写 Health Connect”，未作为候选实现。

## 3. 各项目的实际能力

### 3.1 Jenwein/mifit

- **真实功能**：Python SDK/CLI/MCP，按日期读取步数、心率、睡眠、运动、血氧、压力、体重等；睡眠有“每日摘要 + 会话 + 阶段时间线”。
- **认证**：`account.xiaomi.com` 扫码登录，不接触密码；保存 `passToken` 到本机会话文件。README 明确称 `passToken` 是账号级凭据，等于整个小米账号访问权，文件权限 0600，但不是加密存储。
- **中国大陆**：README 称在一个中国区账号上逐项与 App 对比过；登录后自动探测六个区域服务器。注意开放 issue #2 是英国区用户“能登录但导出 0 条”，说明“其他区域未验证”，不是 CN 失败。
- **睡眠**：支持会话、阶段（deep/light/rem/awake/unknown）和原始 `sleep` 数据；睡眠评分没有可靠核对。
- **Android 本地**：Python 3.12；必须通过 Termux、proot/Ubuntu 或本机服务运行，不能直接嵌入 APK。可通过本地 HTTP 与 Kotlin/Java 通信，但多一个运行时，后台驻留、电量和维护成本都高。
- **真实使用证据**：作者有中国区真实账号核对记录；用户 issue 说明登录路径可跑，但区域数据问题真实存在。
- **结论**：作为调研/参考很好，不是纯 Android 实现；若移植到 Kotlin，需要重写认证与云端协议。

### 3.2 Aaron-gx/mihealth-api

- **真实功能**：Python 客户端 + Flask 网关 + 看板，本地 SQLite，覆盖 17 个健康 Key，包含睡眠分期时间轴、运动、医疗/项目等；支持增量与水印。
- **认证**：
  1. 账号密码 + 图片验证码/+短信或邮箱 2FA；
  2. 用 `passToken` 免密续期；
  3. 从已登录的 rooted 设备/模拟器中提取 `serviceToken`、`cUserId`、`ssecurity`。
- **凭据存储**：`config.json` 保存 `ssecurity/service_token/pass_token` 等，权限 600，但属于明文本地凭据。
- **中国大陆**：项目针对 `com.mi.health` 中国区数据，README 提到中国区账号实际查询；代码仍依赖非公开接口。
- **睡眠**：支持睡眠键、阶段 `items[].state`（2 深、3 浅、4 REM）和去重。
- **Android 本地**：否原生；需 Python/Flask，且 root 提权/读取其他 App 私有数据的方式不满足本项目“不读取其他 App 私有数据”的安全要求。
- **真实使用/故障证据**：issue #1 有用户在本人账号上跑通完整链路，同时报告 3 个服务端接口缺陷；README 也承认线上探测曾超时、部分接口待验证。
- **结论**：能力强，但密码、2FA、root 提取和明文凭据都不适合作为 MiSleep Bridge 的内置方案。

### 3.3 batareya16/MiFitnessHass 与 CN/SMS fork

- **真实功能**：Home Assistant 自定义集成，暴露步数、心率、睡眠、血氧、体重等传感器，以及睡眠/活动 Lovelace 卡片。
- **认证**：上游主要有“邮箱/手机号 + 密码 + 2FA”和手动填写 `passToken/serviceToken` 两种方式；`passToken` 存在 Home Assistant 配置中。账号密码方式不推荐。
- **区域**：上游代码支持 `us/de/sg/cn/ru/i2`。但上游 issue #3 有 CN 用户“输入正确凭据，邮箱验证码后仍登录失败”的记录，不能认定下游中国区开箱即用。
- **睡眠**：有睡眠时长、阶段和质量传感器，支持 48 小时窗口读取；fork 增加 48 小时重读、去重区间与可配置历史回填。
- **Android 本地**：否，运行在 Home Assistant/Python；可作为家庭服务器数据源，不是手机离线路线。
- **fork 的情况**：`riyuexingchennnn/MiFitnessHass` 声明“大陆账号 + 短信验证码修复”，2026-12-11 仍在更新，MIT；但它仍是 Home Assistant 集成，CN 修复的独立实网报告不足。
- **结论**：适合已有 Home Assistant 的用户，不是 MiSleep Bridge 的最短实现路径；上游 CN 登录风险仍在。

### 3.4 ilyasaftr/better-mi-fitness-sync

- **真实功能**：Kotlin Multiplatform，Android App 最小 `minSdk 28`、`targetSdk 36`，已有 Release APK；将步数、距离、热量、心率、HRV、睡眠（含阶段）、SpO₂、体重、运动写入 Android Health Connect（iOS 写 Apple Health）。
- **认证**：登录页以邮箱 + 密码为主，支持图片验证码/验证码/OTP；没有看到无密码扫码主路径。密码由 Android Keystore 管理的加密 SecretStore 保存，会话 token 存在 DataStore；README 称不会发送到小米以外的服务器。
- **中国大陆**：`MiRegion` 明确支持 `cn/sg/us/de/ru/i2`，CN 的数据 host 是 `hlth.io.mi.com`；有 CN HyperOS 用户报告真实数据问题。
- **睡眠**：支持 sleep、stage、deep/light/rem/awake，且源码已经处理：
  - `segment_details[]` 包装结构（issue #52）；
  - `hlth.gen_*` 手机镜像流过滤（issue #62）；
  - 睡眠会话按 SID 和阶段丰富度去重；
  - 对应的单元测试。
- **当前风险和证据**：
  - issue #62 仍 OPEN，标题明确是“CN HyperOS / Mi Fitness 重复步数和手机推断的假睡眠”；最新源码已有 `sid` 过滤修复和测试，但 issue 未关闭，说明仍需 CN 真机确认。
  - issue #52/#56 已关闭，源码也有回归测试，但不能替代真实账号的持续验证。
  - README 明确说明：密码由加密 SecretStore 保存，但小米会话 token 只存在本机 data store，**没有 app 层加密**。
  - 当前有 94 星、长期 issue/PR 活动和 1.3.1 发布，是目前“Android 原生 + 中国大陆 + Health Connect”证据最充分的候选。
- **Android 兼容**：Kotlin/Java 可直接通信；有后台 WorkManager 自动同步；但 system 35/36 编译环境和 Compose/KMP 依赖多，移植到 MiSleep Bridge 不能照搬，需要抽取 `miclient` 模块并按现有架构适配。
- **安全限制**：会处理用户密码，和本项目“不提交账号密码”的硬约束冲突。即使加密保存，也不建议作为 MiSleep Bridge 的默认授权方式。
- **结论**：自动云同步的最强技术参考，**不是直接采用的实现**。

### 3.5 OhiyoX/xiaomi-health-connect-bridge

- **真实功能**：Kotlin/Java Android App，`minSdk 28`、`targetSdk 34`；云数据读入 Health Connect，支持睡眠、心率、步数、血氧、体重等，并提供可选 MCP 服务。README 说明可直接构建，但 issue #1 仍在请求预编译 APK。
- **认证**：原生扫码二维码或网页登录小米账号，随后使用 `passToken` 换取会话；没有账号密码输入。`passToken` 在登录成功后回写。
- **区域**：代码固定使用 `hlth.io.mi.com` 和 `sts-hlth.io.mi.com`，面向中国大陆；未建立海外多区域发现逻辑。
- **睡眠**：从 `sleep` 云端 payload 读取 `bedtime`、`device_wake_up_time`、`items[].state`；实现 `SleepStages` 映射（2→DEEP、3→LIGHT、4→REM、5→AWAKE，未知→UNKNOWN），并写入 `SleepSessionRecord.Stage`。还有针对已有 Health Connect 记录的去重/合并逻辑，避免与 Mi Fitness 自己写入的 HC 记录重复。
- **Android 本地**：是原生 Android，无独立服务器时可在手机上运行；云同步仍需联网；有周期 Worker 和前台服务类型声明。
- **安全缺陷**：
  - `Prefs.kt` 会把小米账号 `passToken` 存在普通应用的 SharedPreferences；`Secure.kt` 的加密容器主要用于远端/MCP token，不是该登录凭据。本项目要求“凭据加密存储”，因此直接采用不合格。
  - 源码中没有看到 CN `hlth.gen_*` 手机镜像睡眠的来源过滤；`SleepMerge` 只按重叠和时长去重，可能保留较长的手机推断睡眠。需要补充过滤后再评估。
  - 手机端全程使用账号级 passToken，风险与 mifit 相同。
- **真实使用证据**：源码注释包含多晚真机排查记录（2026-10-21 等）和“与小米 App 对照”的说明；但公开 issue 很少，本次未能独立复测。README 展示的截图来自 emulator + synthetic Health Connect 数据。
- **结论**：路线 B 的最佳“无密码扫码 + Android 原生”参考，但不能原样复用；必须改加密存储、补 CN SID 过滤并做真机验证。

### 3.6 hanchu0818/GPTHealth

- **真实功能**：MIT Kotlin Android App，基于上面的 HC Bridge 云客户端和睡眠分期逻辑，专注手机端同步和本地归档；支持睡眠、心率、步数、活动热量等，提供本地加密档案和 `.gpth` 备份。
- **认证**：扫码登录小米账号，无账号密码输入；`passToken` 存在 `EncryptedSharedPreferences`（Android Keystore 保护）。
- **区域**：同样固定 CN host `hlth.io.mi.com`、`sts-hlth.io.mi.com`。
- **睡眠**：写入 `SleepSessionRecord`，含睡眠分期；README 说明跨午夜睡眠归到醒来当天，最长一段作为主睡眠；测试与备份有明确限制说明（测试使用模拟数据，未覆盖真实云端、设备密钥和系统权限）。
- **Android 本地**：原生 Android 9+，Release 2.1.0（2026-12-12）；可在手机运行，无需服务器。
- **风险**：
  - 仓库只有 1 个星标、issue 很少；没有找到独立真实 CN 账号的成功报告。
  - 同一套云客户端也未看到 CN 手机镜像流过滤，仍存在重复/伪睡眠风险。
  - 其“本地加密”和“云端账号级 token”是两层独立风险；即使本地加密，passToken 仍可访问整个账号服务。
- **结论**：比 HC Bridge 更符合本项目的本地加密偏好，但缺少独立实网验证和 SID 过滤；可以作为路线 B 的备选参考，不建议直接合并。

### 3.7 MiSDK 存档镜像 / PulseBridge

- **MiSDK**：QR 登录，Python；数据包含睡眠、心率、步数、亲友共享；GPL-3.0；原仓库删除，镜像最后提交 2026-09-08；未看到 Health Connect 支持。代码许可和长期维护都不适合复制进当前项目。
- **PulseBridge**：仅 README，无源码、无 License；不能验证，不列入候选。

## 4. 中国大陆账号、睡眠支持和 Android 运行可行性汇总

| 项目 | 中国大陆账号 | 睡眠会话/阶段 | 云依赖 | Android 本地原生 | 账号密码/Cookie 风险 |
|---|---|---|---|---|---|
| mifit | 作者实测中国区；其他区域待验证 | 会话 + 阶段 | 必须 | 否，需 Python | 扫码，但保存账号级 passToken |
| mihealth-api | 中国区实网使用记录 | 会话 + 阶段 + 去重 | 必须 | 否，需 Python/Flask | 密码/2FA 或 root 提取 |
| MiFitnessHass 上游 | 代码有 cn，但 CN issue 登录失败 | 睡眠传感器/阶段 | 必须 | 否，HA | 密码/2FA 或 token |
| MiFitnessHass CN fork | 声称支持 CN/SMS | 睡眠传感器/阶段 | 必须 | 否，HA | 密码/SMS |
| Better Mi Fitness Sync | 支持 cn；CN 真机 issue #62 未关闭但源码有修复 | 会话 + 阶段 | 必须 | 是，Kotlin | 密码为主；Keystore 加密 |
| HC Bridge | CN 专用 host | 会话 + 阶段 | 必须 | 是，Kotlin | 扫码；passToken 明文存储 |
| GPTHealth | CN 专用 host | 会话 + 阶段 | 必须 | 是，Kotlin | 扫码；passToken 加密存储 |
| MiSDK 镜像 | CN host；未独立验证 | 会话 + 阶段 | 必须 | 否，Python | 扫码；GPL/存档 |
| PulseBridge | 无代码 | 未知 | 未知 | 未知 | 无证据 |

判断“能否在 Redmi K90 Pro Max 上运行”只看本地代码还不够，还要满足本项目的安全边界。按这一标准：

- **可运行但安全不达标**：HC Bridge（明文 passToken、未过滤 CN 手机睡眠）、Better Mi Fitness Sync（账号密码路径）、mihealth-api（密码/root）、MiFitnessHass（密码）。
- **无独立实网证据**：GPTHealth、MiSDK 镜像。
- **路线 C 已具备真实数据验证**：官方导出 ZIP 已在用户手机上成功解包、解析。

## 5. 三条技术路线对比

### 路线 A：第三方云端 API

- **是否存在可用的公共托管 API**：没有发现。现有项目都是本机 CLI、Home Assistant 集成、本机 HTTP 网关或 Android App；不存在一家可被信任的公共“小米健康 API 服务”。
- **实际 API 来源**：非公开的 Mi Fitness 云接口，例如：
  - 登录：`https://account.xiaomi.com/pass/serviceLogin?sid=miothealth`
  - 健康数据：`hlth.io.mi.com/app/v1/data/get_fitness_data_by_time`、`get_fitness_data_by_watermark` 等（具体路径随实现变化）。
- **认证**：账号密码/2FA，或 QR 登录 → `passToken` → `serviceToken`/`ssecurity`/Cookie。没有发现不依赖这些的公开 API。
- **数据范围**：睡眠、心率、步数、血氧等，但字段和区域随 App 版本变化。
- **稳定性**：私有协议、需要请求签名/RC4 等客户端逻辑；服务端可能随时改，项目 issue 已出现解析和同步回归。
- **隐私风险**：
  - `passToken` 是账号级、长期有效，泄露后可换取其他小米服务 token。
  - 如果把 token 发送到第三方服务器，风险比放本机高一个数量级。
  - 当前没有可信第三方供应商；自建服务仍要保存 token。
- **建议**：不采用“把凭据提交到第三方服务器”的路线；如自建，只应在用户设备或用户完全控制的服务器上，且 token 加密存储。

### 路线 B：Android 本地适配器

- **Kotlin/Java 可行性**：可行。HC Bridge 和 GPTHealth 已是纯 Android Kotlin；Better Mi Fitness Sync 的 `miclient` 是 KMP 模块，可抽取认证/协议代码。
- **无密码扫码**：HC Bridge 和 GPTHealth 走小米账号二维码/网页授权，不输入密码。**这是比密码登录更符合本项目约束的方式**。
- **Python 项目移植**：mifit/mihealth-api/MiFitnessHass 依赖 Python 3.9/3.12；要嵌入 APK 必须移植（成本高）或引入 Termux/proot 运行时（后台稳定性、电量、权限和维护不可接受），因此不作为主路线。
- **后台运行**：Android WorkManager/Worker 可定时同步；但 HyperOS 的后台限制、电池优化、网络等待、小米云同步延迟都会影响“新数据何时出现”，必须如实提示。
- **稳定性/安全条件**：
  1. 只能用 QR/网页授权，且不得把密码/验证码写入日志；
  2. `passToken` 必须使用 Android Keystore + AES-GCM 加密；不得存普通 SharedPreferences；
  3. 必须对 CN 的 `hlth.gen_*` 手机镜像流按 SID 过滤，优先可穿戴设备，并优先带分期的睡眠记录；
  4. 需要同时处理 `items[]` 和 `segment_details[]` 两种 payload；
  5. 需要避免与 Mi Fitness 已经写入 Health Connect 的睡眠重复；
  6. 必须提供用户明确同意、退出登录/撤销授权、网络失败/接口不可用时的安全失败状态。
- **代价**：代码量明显大于路线 C；非官方接口随时可失效；需要真机长时间验证和账号级凭据管理。

### 路线 C：本地数据提取与导入

- **入口**：小米账号隐私中心 → “管理你的数据” → “MI Fitness” → “下载”，由用户本人确认后下载账号数据副本（官方帮助页：[How to download/export data from Mi Fitness App?](https://www.mi.com/sg/support/article/KA-11566/)）。不需要小米开放平台 OAuth 审批，也不需要把密码交给 App。
- **格式**：当前真实导出为加密 ZIP（ZipCrypto），35 个文件；主表为 `hlth_center_fitness_data.csv`，表头 `Uid,Sid,Key,Time,Value,UpdateTime`；真实主表 114,809,583 字节、1,097,040 行、23 个 Key。
- **睡眠字段**：`sleep` 的 `value` JSON 中，会话有 `bedtime`、`wake_up_time`、`timezone`、汇总阶段分钟数和 `avg_hr`；阶段在 `items[]` 或 `segment_details[]` 中，`state` 语义为 2=深睡、3=浅睡、4=REM、5=清醒、6=有睡眠段但未细分；`timezone` 以 15 分钟为单位，32 = UTC+8。
- **历史范围**：主表最早 2001-01-06，睡眠会话范围 2025-08-07 至 2026-12-20（当前导出中）。
- **自动解析**：现有 `XiaomiFitnessCsvParser` 已流式解析；当前真实导出解析耗时约 6.5 秒；不把 1,097,040 行全部放入界面。
- **增量导入**：可以从整份快照重复导入，由 Phase 6 的指纹逻辑跳过相同会话；但原生导出没有稳定的“会话 ID”，且“修订后的起床时间”可能形成新会话，必须补充稳定的来源 ID 和更新策略。详见第 7 节。
- **是否完全自动**：**不是**。用户需要重新下载导出副本并手动导入。它是“无审批、可实际运行、安全优先”的路线，不是后台自动云同步。

## 6. 安全风险分析

1. **passToken 等于账号级钥匙**：mifit 自己的 README 明确说明它可以换取其他小米服务 token，比“只读健康数据”的授权宽得多。任何二维码登录项目都必须告知用户这一点。
2. **明文存储**：HC Bridge 的登录 passToken 存普通 SharedPreferences；mihealth-api 和 MiFitnessHass 也把 token 存在本地配置文件。均不满足“安全存储”目标，不能直接集成。
3. **密码/2FA 路径**：Better Mi Fitness Sync、mihealth-api、MiFitnessHass 都要求密码。即使只发给 `account.xiaomi.com`，也违反本项目“不提交账号密码/验证码”的约束；不建议作为产品默认授权方式。
4. **读取其他 App 私有数据**：mihealth-api 支持从 rooted 设备读取 `com.mi.health` 的 Cookie，这不在本项目允许范围内。
5. **非官方接口的稳定性**：issue #52/#56/#62 已展示睡眠解析和 CN 重复问题；协议一变，同步可能静默漏数据。
6. **重复/错误健康数据**：CN 手机上，云端可能同时存在可穿戴设备和 `hlth.gen_*` 手机推断流；若不过滤 SID，步数翻倍、手机推断睡眠替代真实分期。
7. **与 Mi Fitness 自己写入 HC 的记录重复**：小米运动健康本身可能已经向 Health Connect 写入睡眠；桥接 App 必须检查已有记录，不能只做本地去重。
8. **日志/备份/截图**：凭据、健康数据、睡眠阶段和账号 ID 不得落入日志、公开文件夹或 issue。本次验证只输出聚合数量，不输出逐条真实健康记录。
9. **条款风险**：使用非官方接口可能违反 Xiaomi 服务条款；即使技术上能工作，也不等于被官方允许。
10. **撤销授权**：用户必须能够清除本地 token、停止同步和删除本应用写入的 HC 记录；不得把 token 写到日志或导出文件。

## 7. 最小化验证结果

### 7.1 输入材料

本次没有在用户账号上登录任何第三方项目。验证材料是已有的真实小米导出副本（10.03 MB，35 个文件，加密 ZIP），以及 App 在 2026-12-20 14:10 生成并保存的解析摘要 `mi_import_summary.json`。本次没有重新输入 ZIP 密码，只读取已经由现有解析器生成的真实摘要。

### 7.2 真实数据统计

| 项目 | 结果 |
|---|---|
| 主表行数 | 1,097,040 |
| Key 数 | 23 |
| 睡眠会话 | 1,015 |
| 有详细分期 | 677 |
| 有睡眠段但未细分（state 6） | 49 |
| 无 `items` / `segment_details` | 289 |
| 跨午夜会话 | 333 |
| 有记录的醒来日数量 | 490 |
| 单日多段睡眠（最多） | 4 段 |
| 所有会话的 `timezone` | 32（UTC+8），1,015/1,015 |
| 睡眠会话时间范围（Asia/Shanghai） | 2025-08-07 01:01 至 2026-12-20 09:08 |
| 相同 `bedtime\|wake\|timezone` 重复键 | 0 |
| 完全相同边界+阶段的重复会话 | 0 |

### 7.3 用真实 Phase 6 校验器验证

用 `app/libs/misleep-core.jar` 中的真实 `SleepValidator` 和 `Fingerprints`，对 1,015 条真实会话执行离线验证：

```text
total=1015
validRaw=1014
validAfterZeroLengthClean=1015
detailedOrStaged=677
skippedState6OrUnknown=261
duplicateClientRecordIds=0
```

解释：

- state 6（未细分睡眠）在现有核心模型中没有对应的 `SleepStageType`，必须丢弃该阶段，不能猜成 LIGHT/DEEP/REM；因此 49 条未细分会话会变成“只有会话区间、无阶段”，这是允许的。
- 原始阶段中有一个零长度的 REM 段，导致 1 条会话被现有校验器拒绝；丢弃零长度段后 1,015/1,015 通过。
- 还有 64 个零长度 state 6 段、1 个零长度 REM 段，以及 63 处涉及 state 6 的重叠（61 处 AWAKE→state 6、2 处 state 6→state 6）；这些 state 6 段在适配时先被丢弃，故不再构成重叠。若未来保留 state 6，需要先做重叠裁剪。
- 用 `sourceKey:bedtime:timezone` 作为来源记录 ID，生成的 1,015 个 `clientRecordId` 全部唯一。

### 7.4 区间、阶段、时区和跨日

- 现有解析器把“睡眠区间”和“阶段列表”分开保存，能识别 289 条没有阶段明细的记录，不会伪造阶段。
- 1,015 条会话全部使用 UTC+8；333 条跨午夜。Health Connect 的 `SleepSessionRecord` 使用绝对 Instant + 起止 offset，因此跨午夜不需要拆分，现有 `HealthConnectSleepMapper` 能保留起止时间与 offset。
- 若未来数据跨越时区变更，解析器只有每会话一个 `timezone` 字段；适配层应根据实际记录生成起止 offset，必要时拆分，当前真实数据无需处理。

### 7.5 为什么还不能称为“已做 HC 真机云同步”

- Phase 7 的真机写入测试已经验证：`HealthConnectSleepMapper` 能把 AWAKE/LIGHT/DEEP/REM 映射为 `SleepSessionRecord.Stage`，写入 2 条合成会话，回读 5/4 个阶段，重放同一批数据时跳过 2 条重复；Phase 6 核心测试 22 项通过。但这些测试使用的是明确标记的合成数据，**不能当作真实小米睡眠同步成功**。
- 本次没有把 1,015 条真实睡眠写入 Health Connect。因此“映射器可写 HC”与“真实数据已同步”要分开描述。
- 需要补一个适配器把 `XiaomiSleepSession` 转为 `SleepSession`，然后走现有校验/去重/写入器，才能在真机上完成真实数据的最终验证。

## 8. 推荐方案与最短实施路径

### 推荐：路线 C 作为第一阶段方案

理由：

1. **满足所有安全约束**：不需要账号密码、Cookie、passToken，不访问其他 App 私有数据，不上传健康数据；ZIP 和密码只在本机处理。
2. **已在真实数据上验证**：1,015 条真实睡眠、333 条跨午夜、时区一致，核心校验只需处理 1 个零长度阶段即可 100% 通过。
3. **与现有架构吻合**：0.10.0 已有 `XiaomiFitnessCsvParser`、Phase 6 核心校验/去重和 Health Connect 写入器；不要重写 HC 写入层。
4. **不依赖任何第三方云端服务**，也不受小米协议变化影响（只受官方导出格式变化影响）。
5. **工作量最小**：主要是转换与 UI，不需要引入 Ktor、二维码登录或长生命周期 token。

局限：

- 不是自动同步；用户要手动重新导出并导入。
- 导出文件可能达到 100 MB 以上，需要保留现有流式解析。
- 官方导出格式仍可能变化，需要后续真实样本回归。

### 最短实施路径（1–2 个工作日）

1. 在 `app` 层新增 `XiaomiExportSleepAdapter`（只做格式转换，不碰 HC writer）：
   - `XiaomiSleepSession` → 核心 `SleepSession`
   - `source = "xiaomi-export"`
   - `sourceRecordId = sourceKey + bedtime + timezoneQuarters`（或更稳定的来源标识）
   - `start/end = Instant.ofEpochSecond(...)`
   - `startZoneOffset/endZoneOffset = ZoneOffset.ofTotalSeconds(timezoneQuarters * 900)`
   - state 2/3/4/5 → DEEP/LIGHT/REM/AWAKE；state 6/未知 → 不生成阶段
   - 丢弃零长度阶段；必要时裁剪重叠；不伪造任何阶段
2. 复用 `SleepValidator` 和 `IncrementalSyncEngine`/现有去重状态；**不要修改** `HealthConnectSleepWriter`、`HealthConnectAllHealthWriter`、`SleepWriter` 或 Phase 6 核心。
3. 增加一个明确的手动入口，例如“将导入的小米睡眠写入 Health Connect”：
   - 显示将写入的会话数、含阶段数、跳过数和时间范围；
   - 用户再次确认后执行；
   - 说明这是本地导入，不是自动同步。
4. 首次真机验证建议先只使用真实数据中的 10–20 条会话（保留客户端 ID 前缀或可删除标记），回读确认阶段、时区、来源、重复重放无误，再扩大到全部 1,015 条。
5. 真机验收：
   - 首次写入数量符合预期；
   - 第二次导入更新数为 0（相同内容被跳过）；
   - 跨午夜记录起止正确；
   - 阶段总数与解析摘要一致；
   - 能识别并处理修订后的记录，不产生重复；
   - 不出现系统崩溃、权限失败或循环重试。

### 可选第二阶段：路线 B（仅在明确需要“自动云同步”时）

不建议现在直接实现。若用户之后明确要求，建议走“**扫码 + 无账号密码 + 加密 passToken + CN SID 过滤**”的路线：

- 参考 MIT 许可的 HC Bridge/GPTHealth 的二维码登录与 Health Connect 写入逻辑；
- 参考 Better Mi Fitness Sync 的 `sid` 过滤、`segment_details` 解析与重复处理测试（MIT）；
- 不使用 GPL-3.0 的 MiSDK 代码，除非整个项目接受 GPL；
- 凭据使用 Android Keystore AES-GCM；禁止普通 SharedPreferences；禁止日志；
- 首次必须在用户明确同意下扫码，完成一个受控账号的真机验证；验证前不得宣称可用；
- 必须处理小米账号级 passToken 的风险、非官方接口变更风险和服务条款风险。

## 9. 后续开发工作量评估

| 方案 | 范围 | 预计工作量 | 风险/前置条件 |
|---|---|---:|---|
| C：真实导出 → HC | 适配器、阶段清洗、UI、真机验收；不新增依赖 | 1–2 个工作日 | 低；需真实样本回归和固定来源 ID |
| B：Android 扫码云同步（实验） | 二维码登录、passToken 加密、CN host、SID 过滤、阶段解析、HC 去重、后台 Worker、失败/撤销流程 | 约 7–10 个工作日 | 高；非官方 API、账号级凭据、需要长期真机验证；不建议默认启用 |
| A：自建 Python 网关 | Python/Flask 服务、SQLite、token 管理、Android 调用 | 约 3–5 个工作日搭环境，另加运维/安全 | 很高；不能嵌入 APK，运行时和后端凭据暴露面更大；不推荐 |

工作量不含“等待小米产品或协议变化后的维护”。路线 B 的维护风险应单独计入：非公开接口没有兼容性承诺。

## 10. 最终结论

**问题：是否存在一条不需要小米官方开发者审批、能够在 Redmi K90 Pro Max 上实际运行，并将小米睡眠数据同步到 Health Connect 的可行路线？**

**是。最短、可验证且符合安全约束的路线是路线 C：使用用户主动导出的官方 Mi Fitness 数据副本，在手机本地解析并写入 Health Connect。** 它不需要小米开放平台审批，不需要输入密码或保存 passToken，已有真实导出数据验证基础；当前缺口是转换适配器和用户确认入口，预计 1–2 个工作日。

**若要求全自动云同步：** 技术上有开源 Android 先例，路线 B 可行（扫码登录 + 非官方云接口 + 现有 Health Connect 写入器），但没有任何项目已经在本机账号上完成验证；而且这些项目存在账号级 passToken、明文存储或 CN 数据重复/手机推断睡眠风险。应标记为“实验性、非官方、需用户明确授权”，不应作为当前版本的默认路线。

**路线 A 没有可信的公共第三方 API，不推荐。**

本次调研没有修改 Health Connect 核心写入逻辑，也没有删除或改变已有的读取、同步、加密导入、CSV 解析、去重或小米账号授权说明页面；当前安装版本仍为 0.10.0。

## 参考链接

- [Jenwein/mifit](https://github.com/Jenwein/mifit)（MIT；QR 登录、CN 实测说明、睡眠阶段）
- [Aaron-gx/mihealth-api](https://github.com/Aaron-gx/mihealth-api)（MIT；密码/2FA、SQLite、睡眠分期、issue #1）
- [batareya16/MiFitnessHass](https://github.com/batareya16/MiFitnessHass)（MIT；Home Assistant；CN 登录 issue #3）
- [riyuexingchennnn/MiFitnessHass](https://github.com/riyuexingchennnn/MiFitnessHass)（MIT；CN/SMS fork）
- [ilyasaftr/better-mi-fitness-sync](https://github.com/ilyasaftr/better-mi-fitness-sync)（MIT；Kotlin Android + Health Connect；issue #62、#52）
- [OhiyoX/xiaomi-health-connect-bridge](https://github.com/OhiyoX/xiaomi-health-connect-bridge)（MIT；QR 登录 + Android Health Connect；issue #1）
- [hanchu0818/GPTHealth](https://github.com/hanchu0818/GPTHealth)（MIT；HC Bridge 衍生，本地加密档案）
- [wenxixixi-miao/mi-fitness](https://github.com/wenxixixi-miao/mi-fitness)（GPL-3.0 存档镜像）
- [Artikone/PulseBridge](https://github.com/Artikone/PulseBridge)（无许可证、仅 README）
- [Xiaomi Support — How to download/export data from Mi Fitness App?](https://www.mi.com/sg/support/article/KA-11566/)
