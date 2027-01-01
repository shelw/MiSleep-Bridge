# MiSleep Bridge 0.15.1-local 本地审计与整改报告

日期：2027-01-01  
范围：本地工作区审计、竞品调研、代码原创性/许可证检查、UI 清理、数据安全修复、
文档更新与构建/测试记录。  
边界：**未推送 GitHub、未创建远程分支/PR/Release、未提交 Git、未修改用户数据或数据库、
未引入付费 API/云端推理、未删除原始轨迹**。

> 说明：本报告区分“源码/文档已核对”“历史验证记录”“当前环境实际执行”。没有执行的
> 构建、真机测试不会写成通过。

## 1. 竞品列表与功能重合度

### 1.1 调研方法与证据边界

- 通过 GitHub 仓库主页/README 核对项目定位、功能、许可证与最近更新时间。
- 直接读取了 OhiyoX `CloudApi.kt`、Better `MiFitnessParsers.kt`、各自 `LICENSE`；
  其余 Python 项目本次以 README 为主，**未做逐行源码比对**。
- 没有登录任何第三方项目，没有上传用户账号/健康数据。
- 功能表中的“实现/声称/未验证/未实现/规划”按证据标记，不把 README 声称当作已实测。

### 1.2 项目清单

| 项目 | 仓库 | 语言/形态 | License | 本次证据 |
| --- | --- | --- | --- | --- |
| MiSleep Bridge | 本项目 | Kotlin/Android 原生，手动构建 | MIT | 源码 + 历史文档 + 本轮静态审计 |
| Xiaomi Health Connect Bridge | [OhiyoX/xiaomi-health-connect-bridge](https://github.com/OhiyoX/xiaomi-health-connect-bridge) | Kotlin/Android + 本机 MCP + 可选 Docker | MIT | README + `CloudApi.kt` + LICENSE |
| Better Mi Fitness Sync | [ilyasaftr/better-mi-fitness-sync](https://github.com/ilyasaftr/better-mi-fitness-sync) | Kotlin Multiplatform（Android/iOS） | MIT | README + `MiFitnessParsers.kt` + LICENSE |
| Mi Fitness Data Bridge | [shkyyy18/mi_fitness_data_bridge](https://github.com/shkyyy18/mi_fitness_data_bridge) | Python CLI/SDK + SQLite + stdio MCP | AGPL-3.0-only（旧版本 MIT） | README |
| mifit | [Jenwein/mifit](https://github.com/Jenwein/mifit) | Python SDK/CLI + MCP | MIT | README |
| mi-health-mcp | [lyizhuo/mi-health-mcp](https://github.com/lyizhuo/mi-health-mcp) | Python REST + MCP + SQLite + React 管理台 | MIT | README |
| mihealth-api | [Aaron-gx/mihealth-api](https://github.com/Aaron-gx/mihealth-api) | Python Flask + SQLite + 看板 | MIT | 历史调研文档 + 本次检索摘要 |
| MiFitnessHass / CN fork | [batareya16/MiFitnessHass](https://github.com/batareya16/MiFitnessHass) / [riyuexingchennnn/MiFitnessHass](https://github.com/riyuexingchennnn/MiFitnessHass) | Home Assistant 集成 | MIT | 历史调研文档 + 本次检索摘要 |
| GPTHealth | [hanchu0818/GPTHealth](https://github.com/hanchu0818/GPTHealth) | Kotlin/Android | MIT | 历史调研文档 |
| Gadgetbridge / band-health-sync | [moshangssh/band-health-sync](https://github.com/moshangssh/band-health-sync) 等 | Java/Android，BLE 直连 | AGPLv3（上游/ fork） | 本次检索摘要 |
| PulseBridge | [Artikone/PulseBridge](https://github.com/Artikone/PulseBridge) | 仅 README | 无 | 历史调研文档；无源码可验证 |

### 1.3 功能对照表

图例：**实现** = 代码存在且有项目自身测试/发布证据；**声称** = README 声称但本次未实测；
**未验证** = 代码存在但缺少本次可核对证据；**未实现** = 明确没有；**规划** = 仅计划。
竞品列以 README 为主，因此多数标为“声称/未验证”。

| 维度 | MiSleep Bridge 0.15.1-local | OhiyoX HC Bridge | Better Mi Fitness Sync | shkyyy18 Mi Fitness Data Bridge | Jenwein mifit | lyizhuo mi-health-mcp |
| --- | --- | --- | --- | --- | --- | --- |
| 数据源/小米账号接入 | 扫码登录（非官方）；ZIP 导出；Keystore 加密会话（实现；未全账号验证） | 扫码/网页登录 + passToken；v0.9.4 起 Keystore 加密（声称） | 邮箱+密码+验证码/OTP；Keystore SecretStore（声称） | `setup` 填 user_id/passToken，无扫码（声称） | 终端扫码；passToken 明文 session 文件（声称） | QR 登录或填 userId/passToken；主密钥加密（声称） |
| 同步/历史回补 | 云端心率/运动/睡眠增量，初始 30 天 + 2 天回看；ZIP 全量导入（实现；未真机全验证） | 后台同步 + 历史回补（声称） | 可配置同步范围/自动同步（声称） | 按日期范围同步、幂等（声称） | 分块读取，92 天需 `--long`（声称） | 定时同步（30 分钟/12 小时默认）（声称） |
| Android Health Connect | 21 类读写；真实写入心率/运动/睡眠需手动确认（实现；历史 TEST 真机） | 写入 HC（声称） | 写 HC（Android）/Apple Health（iOS）（声称） | ❌ 无 HC | ❌ 无 HC | ❌ 无 HC |
| 睡眠 | 云端 `sleep` + 阶段映射；ZIP 睡眠只读展示；不把阶段简单相加当总时长（实现） | 睡眠+阶段+跨来源去重（声称/旧源码有 SleepMerge） | 睡眠+阶段、`segment_details`、`sid` 去重（源码已核对） | 睡眠会话/阶段（声称） | 睡眠会话/阶段（声称） | 睡眠（声称；HRV 仅聚合） |
| 心率 | 云端历史/增量 + 最近心率面板；BLE 读取（实现；非实时推送） | 心率/血氧/睡眠等 HC（声称） | 心率/静息心率/HRV（声称） | 心率样本/静息心率（声称） | 原始心率 + 每日摘要（声称） | 心率（声称） |
| 血氧/步数/身体指标 | 步数/血氧等 21 类 HC 读写（TEST 链路）；云端只拉心率/睡眠/运动（实现/部分） | 血氧、步数、体重等（声称） | 血氧、步数、体重、HRV 等（声称） | 步数/血氧/体重/压力/异常心跳（声称） | 步数/血氧/压力/体重/活动（声称） | 步数/HR/血氧/压力/睡眠/身体（声称） |
| 本地数据库/数据管理 | SQLite 主库：心率/运动/轨迹/游标/跑道/校准；原始 JSON 保留（实现） | SQLite + 本地 MCP（声称） | 本地数据存储（声称） | SQLite + JSON/CSV 导出（声称） | 无本地 SQLite（CLI 输出） | SQLite WAL + 批量事务（声称） |
| 实时心率桥接 | ❌ 当前为 60 秒前台/≥15 分钟后台云端轮询；不自动写 HC；0–3 秒为规划 | 未声称 0–3 秒；后台同步（声称） | 未声称 0–3 秒；自动同步（声称） | ❌ | ❌ | 定时同步（声称） |
| BLE 数据接入 | 标准 HR Service 0x180D/0x2A37 读取（实现；未真机本轮验证） | 未见 BLE 直连（README 未声称） | 未见 BLE 直连（以小米云为主） | ❌ | ❌ | ❌ |
| GNSS 运动轨迹 | FDS GPS 下载 + v1/v2/v3 解析 + 离线预览（实现；域名/账号未全验证） | 未见轨迹处理（README 未声称） | GPS 轨迹（声称） | `workout_gps` 导出（声称） | `workout_detail` GPS 轨迹（声称） | 未见（声称范围未提） |
| 跑道轨迹校准 | 手动一维比例 + 道次周长 + 自动匹配（实现/自测）；截图轮廓+2D 相似变换为规划 | ❌ 未见 | ❌ 未见 | ❌ | ❌ | ❌ |
| 数据导出/备份恢复 | JSON 备份/事务合并恢复；原始 ZIP 解包保留；上一份导入回滚副本（实现） | 应用备份（声称） | 未见专门导出（以 HC 为主） | JSON/CSV 导出（声称） | CLI JSON 导出（声称） | REST/看板/数据库（声称） |
| UI/用户交互 | Android 原生 UI；五入口 + 原生底部导航 + 深浅主题 + Live Island（实现；本轮改动待真机） | Android App + MCP 管理界面（声称） | Android/iOS App（声称） | CLI + 静态演示页（声称） | CLI + MCP（声称） | React 管理台 + REST/MCP（声称） |
| 许可证 | MIT | MIT | MIT | AGPL-3.0-only（旧 MIT） | MIT | MIT |

### 1.4 结论：重合与差异

- **最接近的 Android 竞品**：OhiyoX（Android + HC + 扫码 + 本地服务）与 Better
  （Android/iOS + HC + 云同步 + 睡眠/心率/运动）。本项目在“小米云 → HC”方向与两者高度重合。
- **本项目差异**：ZIP 历史导出导入与本地 SQLite 主库、原始数据保留、手动 HC 写入确认、
  一维跑道比例校准/道次周长、BLE 标准心率读取、中文界面、无 MCP/无账号密码登录。
- **竞品更强项**：OhiyoX 有本机 MCP + 可选 Docker + 更完整的 HC 类型；Better 有 iOS、
  自动同步、更成熟的睡眠 `sid`/`segment_details` 处理与发布 APK；shkyyy18/mifit/lyizhuo 在
  Python/CLI/MCP 与历史分页上更成熟。
- **不是抄袭结论**：功能相似不等于抄袭；代码级风险见第 2 节。

## 2. 代码原创性风险

### 2.1 可进行代码级比对的范围

- 已获取并核对：OhiyoX `CloudApi.kt`（MIT）、Better `MiFitnessParsers.kt`（MIT）、两者 LICENSE。
- 未获取/未逐行比对：shkyyy18、Jenwein/mifit、lyizhuo/mi-health-mcp 的 Python 源码。
  因此对这些项目**不能给出代码级相似度结论**，只能确认其 README 功能与本项目存在重合。

### 2.2 已发现的高度相似点

| 本项目文件 | 位置/内容 | 相似对象 | 类型与判断 | 处理建议 |
| --- | --- | --- | --- | --- |
| `xiaomilogin/XiaomiPassportClient.kt` | `rc4()`、`nonce()`、`signedNonce()`、`signature()`、`apiPost()`、`fetchQr()`、`downloadQrImage()`、`pollQr()`、`validateSession()`、`LOGIN_UA`/`HEALTH_UA` | OhiyoX `CloudApi.kt`（MIT） | 结构、变量名、常量和实现顺序高度相似，超出“仅协议相同”的常见实现模式；属于未署名改编的高风险 | 已补 MIT 归属到 `THIRD_PARTY_NOTICES.md` 和文件头；建议发布前做一次人工 diff，确认是否还有未标注片段；不要直接删除，先保留可回溯 |
| `xiaomilogin/XiaomiCloudSleepParser.kt` | `segment_details[]` 展开、`hlth.gen_*` 过滤、`compareBy { phone }.thenBy { !rich }...`、重叠 ≥0.5 去重 | Better `MiFitnessParsers.kt`（MIT） | 算法结构和注释语义高度相似；睡眠字段来自公开逆向，但去重排序/阈值与 Better 几乎一致 | 已补 MIT 归属；建议后续把去重逻辑抽成有测试的独立函数并标注来源 |
| `xiaomilogin/XiaomiHeartRateParser.kt` | 手机流 `hlth.gen_*` 优先 wearable、按 timestamp 去重 | Better `MiFitnessParsers.kt`（MIT） | 局部模式相似，可属常见去重模式；仍需标注 | 已补文件头归属 |
| `xiaomilogin/XiaomiWorkoutParser.kt` | `row.category ?: row.key ?: sport_type ?: type ?: sport_name`、`canFetchFds` 条件、海拔回退 | Better `MiFitnessParsers.kt`（MIT） | 字段别名与分支顺序相似，可能为同协议常见实现，但组合高度接近 | 已补文件头归属；建议保留字段兼容性测试 |
| `xiaomilogin/XiaomiFdsClient.kt` | `FdsKeys.sportSuffix`/`sportKeyMaterial`、AES-128-CBC 固定 IV、`gen_download_url` 路径 | Better `MiFitnessParsers.kt`/FDS 实现（MIT） | FDS 键布局与 AES 解密是协议常量，但“reference implementation”注释表明有参考实现 | 已补文件头归属；建议核对参考实现来源并写入 notices |
| `track/CoordinateTransform.kt` | GCJ-02 正反变换 | 公开通用公式 | 常见实现模式；未发现特定上游文件 | 保留；在 notices 说明为公开公式，暂不用于数据 |
| `ui/GlassDock.kt`（已删除） | 玻璃 Dock | 未见上游 | 本项目自写；本次按要求移除 | 已删除，新增原生 `BottomNavDock.kt` |

### 2.3 结论

- **未发现从 GPL/AGPL/无许可证项目复制代码的证据**；未使用 shkyyy18（AGPL-3.0-only）
  的代码。
- 发现与两个 MIT 项目的**高度相似/改编片段**，且原项目版权声明此前未保留。现已通过
  `THIRD_PARTY_NOTICES.md` 和源文件头补充归属；这是许可证合规修复，不代表已排除全部风险。
- 是否构成“抄袭”属于法律/学术判断；本报告只给出代码相似事实与整改建议，不擅自下结论。
- 发布前建议：对上述 5 个 Kotlin 文件做逐段 diff 与来源确认；无法确认来源的片段保留并标注，
  不要直接重写未经确认的代码。

## 3. 许可证风险

| 项目/依赖 | 许可证 | 与本项目 MIT 的兼容性 | 当前处理 |
| --- | --- | --- | --- |
| 本项目 | MIT | — | `LICENSE` 保留 Copyright (c) 2026 shelw |
| OhiyoX HC Bridge | MIT | 兼容 | 已在 `THIRD_PARTY_NOTICES.md` 附完整 MIT 文本，文件头标注 |
| Better Mi Fitness Sync | MIT | 兼容 | 已附完整 MIT 文本，文件头标注 |
| shkyyy18 Mi Fitness Data Bridge | AGPL-3.0-only | **不兼容直接复制进 MIT 项目** | 未复制其源码；仅 README 功能对照 |
| mifit / mi-health-mcp / mihealth-api / MiFitnessHass / GPTHealth | MIT | 兼容（如未来复制需署名） | 本次未复制；如后续复用需补充 notices |
| Gson / zip4j / AndroidX / Kotlin / Guava / coroutines | Apache-2.0 | 兼容 | `THIRD_PARTY_NOTICES.md` 汇总；jar 内保留原许可头 |
| JUnit Jupiter | EPL-2.0 | 仅测试依赖，不随 APK 分发 | notices 标注 |
| 公开 GCJ-02 公式 | 无明确单一版权 | 低风险，但非本项目原创 | notices 说明为公开公式；未启用 |

**风险等级**：修复前“高”（缺少 MIT 归属）；修复后“中/待复核”（归属已补，但需人工确认
相似片段范围与是否还有其他来源）。**未发现**把 AGPL 代码或真实 release key 带入本项目的证据。

## 4. 当前架构问题

| 级别 | 问题 | 影响 | 本轮处理 |
| --- | --- | --- | --- |
| 高 | 公开调试签名密钥被 Git 跟踪 | 任何人可签同包名更新包；不能用于正式发布 | 未改（需用户决定是否轮换/放弃旧安装升级）；文档已说明 |
| 高 | 与 MIT 项目代码高度相似但此前无署名 | 许可证合规/原创性风险 | 已补 notices 与文件头；待人工 diff |
| 高 | 0–3 秒实时心率桥接未实现；当前 60 秒/≥15 分钟云端轮询 | 无法满足实时目标；HC 写入仍需手动 | 文档明确标为未实现/规划；不改数据逻辑 |
| 中 | 42 项 HC 读写权限偏宽 | 权限最小化不足 | 未裁剪（21 类 TEST 链路依赖）；记入技术债 |
| 中 | `HealthConnectSleepOverlapGuard` 以成功结果跳过外部重叠，引擎会记入已同步状态 | 外部记录删除后可能不再补写；统计口径重复 | 未改核心语义；记入技术债 |
| 中 | 跑道截图识别/2D 相似变换未实现；现有仅一维比例 | 特色功能未落地 | 新增目标架构文档；不引入未验证算法 |
| 中 | FDS 预签名 URL 主机此前只校验 HTTPS+任意主机，与 README 白名单不一致 | 安全边界与文档不符 | 已收紧为小米域名白名单；README 同步 |
| 中 | ZIP 导入此前先删当前目录再解包 | 密码错误/损坏 ZIP 会丢失上一份导入 | 已改为 staging + 成功后再切换 + previous 回滚 |
| 中 | 原始轨迹文件名固定，云端修订可能覆盖旧 raw 文件 | 原始 GNSS 字节可能被覆盖 | 已改为内容哈希文件名，保留旧 raw 文件 |
| 中 | 旧 Activity 样式未完全统一 | UI 一致性不足 | 统一主题/卡片/标题/间距；未逐页重排 |
| 低 | SQLite schema v1，`onUpgrade` 为空 | 未来迁移需先设计备份 | 未改 schema；文档说明 |
| 低 | 大量历史文档含旧版本“当前状态”与 Liquid Glass 描述 | 容易误导 | 索引标为历史；README 以当前代码为准 |
| 低 | 测试覆盖以 JVM 自测/历史真机为主，缺 Android instrumentation | 云/BLE/HC 行为依赖真机 | 记录待真机清单；不把编译当功能通过 |

## 5. UI 整改内容

1. **移除 Liquid Glass**：删除 `ui/GlassDock.kt` 的 `RenderEffect` 模糊、backdrop 截图、
   半透明材质层、高光描边和 `setBackdrop/clearBackdrop`。
2. **原生底部导航**：新增 `ui/BottomNavDock.kt`：不透明 `surface` 背景、顶部 1dp 分隔线、
   选中指示器、图标/文字选中态、按压缩放与 220ms 指示器平移动画；尊重系统“减少动态效果”。
3. **移除不再使用的区块**：删除 MainActivity 中 `NavItem`、`dockBackdropHandler`、
   `dockBackdropRunnable`、`dockBackdropBitmap`、`scheduleDockBackdrop`、`captureDockBackdrop`
   及滚动监听；移除 `Canvas`/`Handler`/`Looper` 无用导入。
4. **统一规范**：新增 `UiTokens`（屏幕水平 20dp/顶部 16dp、卡片间距 14dp、卡片圆角 24dp、
   标题 24sp、正文 13sp 等）；`card()` 统一圆角为 24dp，内边距限制 14–18dp；
   主页面与数据中心/近 7 天/登录/导入/授权页标题与根间距统一。
5. **页面切换**：主页面切换改为旧页 140ms 淡出 + 新页 220ms 淡入并上移 6dp；减少动态效果时
   直接切换。旧页在淡出期间禁用点击。
6. **未改变**：数据加载、同步、HC 写入、校准计算、权限申请逻辑均未改动。

## 6. 功能整改内容

### 已安全实施

- **ZIP 导入数据保护**：`XiaomiExportImporter` 改为 staging 解包/解析，成功后轮换
  `current`/`previous`；失败只清理 staging，不删除上一份导入；摘要 JSON 改为临时文件替换。
- **原始轨迹保护**：FDS raw 文件按内容 SHA-256 前 4 字节命名，修订轨迹不会覆盖旧 raw 字节。
- **FDS 域名白名单**：仅允许 `hlth.io.mi.com` 及子域、`*.fds.api.xiaomi.com`、
  `*.fds.api.mi.com`；每次重定向校验；仍不发送 Cookie。
- **第三方许可证**：新增 `THIRD_PARTY_NOTICES.md`，补充 5 个 Kotlin 文件头归属。
- **版本状态**：`0.15.1-local` / versionCode 19；构建脚本与 README 输出路径同步。

### 未实施（明确标记）

- 0–3 秒实时心率桥接（需重新设计数据源/前台服务/延迟测量，当前云端轮询无法达到）。
- 地图截图 OpenCV 轮廓识别与 2D 相似变换（仅新增设计文档，未引入 OpenCV/算法）。
- 云端全量历史同步（仍 30 天初始 + 2 天回看；更早用 ZIP）。
- Health Connect 自动后台写入（仍手动确认）。
- 权限裁剪（42 项 HC 读写仍保留）。
- 正式 release key/发布流程（本次禁止发布）。

## 7. 修改文件清单

新增：

- `THIRD_PARTY_NOTICES.md`
- `docs/ARCHITECTURE.md`
- `docs/LOCAL-AUDIT-0.15.1.md`
- `docs/TRACK-CALIBRATION-ARCHITECTURE.md`
- `app/src/main/java/com/misleep/bridge/ui/BottomNavDock.kt`

删除：

- `app/src/main/java/com/misleep/bridge/ui/GlassDock.kt`

修改：

- `README.md`、`CHANGELOG.md`、`build-apk.sh`
- `docs/README.md`、`docs/PHASE15-FULL-UPGRADE-ROUND1.md`、
  `docs/PHASE15-STABILITY-LIQUID-GLASS.md`、`docs/RELEASE-0.15.0.md`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/misleep/bridge/MainActivity.kt`
- `app/src/main/java/com/misleep/bridge/DataCenterActivity.kt`
- `app/src/main/java/com/misleep/bridge/RecentDetailsActivity.kt`
- `app/src/main/java/com/misleep/bridge/XiaomiLoginActivity.kt`
- `app/src/main/java/com/misleep/bridge/ImportActivity.kt`
- `app/src/main/java/com/misleep/bridge/XiaomiAuthActivity.kt`
- `app/src/main/java/com/misleep/bridge/ui/Ui.kt`
- `app/src/main/java/com/misleep/bridge/importer/XiaomiExportImporter.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiFdsClient.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiPassportClient.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiCloudSleepParser.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiHeartRateParser.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiWorkoutParser.kt`
- `app/src/main/java/com/misleep/bridge/integration/XiaomiWorkoutSyncRunner.kt`

未修改：`core/`、SQLite schema/迁移、Health Connect writer/mapper、Keystore 认证存储、
`keystore/`、`app/libs/`、`libs/runtime/`、用户数据/数据库/备份。

## 8. 测试结果

执行时间：2027-01-01 23:16–23:20（用户恢复授权后）。
真机安装与页面核对见本节后半部分；本节仍不把“编译成功”当成全部功能正常。

已完成的静态检查（只读/文本检索）：

- 源码/当前文档中已无 `GlassDock`、`RenderEffect`、`dockBackdrop` 引用；Liquid Glass 仅保留在
  标注为历史的 0.15.0 文档与 CHANGELOG 说明中。
- `AndroidManifest.xml` 为 versionCode 19 / `0.15.1-local`；`build-apk.sh` 与 README 输出文件名一致。
- FDS 白名单代码与 README 描述一致（`hlth.io.mi.com` 及子域、`*.fds.api.xiaomi.com`、
  `*.fds.api.mi.com`）。
- 新文件 `THIRD_PARTY_NOTICES.md`、`docs/ARCHITECTURE.md`、
  `docs/TRACK-CALIBRATION-ARCHITECTURE.md`、`docs/LOCAL-AUDIT-0.15.1.md` 已被 README/docs 索引引用。
- 未修改 `core/`、SQLite schema、Health Connect writer/mapper、Keystore 存储、keystore 文件。

已执行的测试与构建：

| 项目 | 命令 | 结果 |
| --- | --- | --- |
| 核心 JVM 测试 | `cd core && ./gradlew --no-daemon test` | **BUILD SUCCESSFUL**；4 个测试类共 **22 项，0 失败，0 错误** |
| Phase 15 云端/解析/校准自测 | 手动 kotlinc 编译 `tools/phase15/HealthCloudSelfTest.kt` + Gson 运行 | **46 项 PASS，ALL PASS** |
| Phase 13 分类自测 | 手动 kotlinc 编译 `tools/phase13/ClassificationSelfTest.kt` | 首次运行 1 项失败（测试夹具时区错误，见下）；修正后 **23 项 PASS，ALL_PASS**；50,000 条合成数据筛选 15ms |
| APK 构建 | `./build-apk.sh` | **exit 0**；4.2MB；SHA-256 `aeceb115792cbb2ac4f2c0b976365298fc441b1e573a97f902427443d54e8835` |
| APK 元数据 | `aapt dump badging` | versionCode 19 / versionName `0.15.1-local`；minSdk 26 / targetSdk 34；51 项权限（42 HC + 9 其他） |
| 签名 | `apksigner verify --verbose` | v2、v3 通过；1 个签名者；证书 CN=MiSleep Bridge Test（公开调试密钥） |
| 权限/清单 | `aapt dump xmltree` | debuggable=true；allowBackup=false；无新增权限 |
| 资源/依赖 | 构建过程 | Kotlin 编译、资源打包、D8、aapt、签名全部成功；无资源引用错误；D8 仅提示 coroutines 自带类的本地变量信息（非失败） |
| Liquid Glass 残留 | `unzip -p ... classes.dex \| grep -a` | `GlassDock`、`dockBackdrop`、`RenderEffect`、`createBlurEffect` 均为 0 处 |

测试修正说明：

- Phase 13 自测原夹具用 `2026-12-19T23:30Z → 2026-12-20T07:00Z` 并断言“跨本地午夜”，但在 UTC+8
  下实际是 `07:30 → 15:00` 同一天，断言与夹具自相矛盾。已把夹具改为
  `2026-12-19T15:30Z → 2026-12-19T23:00Z`（UTC+8 的 23:30 → 次日 07:00），未改分类器逻辑。
- 未修改 `core/`、SQLite schema、Health Connect writer/mapper、Keystore 存储、keystore 文件。

真机操作（2027-01-01，用户安装 `MiSleepBridge-0.15.1-local.apk` 后由屏幕操控完成）：

- 「我的 → 关于」显示版本 `0.15.1-local`；App 正常启动，未出现崩溃或白屏。
- 五入口底部导航逐一打开：首页、健康、运动、数据、我的均正常渲染，选中态随切换变化。
- 首页显示 Health Connect 已连接、本地可用、同步历史（最近一次 23:30，写入 0 / 跳过 2 / 错误 0）。
- 健康页显示最近心率 62 bpm（来源小米云端 `heart_rate`）、趋势图、蓝牙心率入口。
- 运动页显示 238 条运动、26311 轨迹点、38562 心率样本；打开运动详情，海拔/配速/心率趋势与离线轨迹预览正常；打开「跑道配置」和「手动校准跑道」对话框正常（未保存修改）。
- 数据页显示本地主库统计、同步历史；打开「数据中心」成功加载 4,189 条记录与分类统计；「导入小米导出」页面正常显示上次导入摘要（未执行解包）。
- 我的 → 小米账号独立登录页显示当前会话已授权、Keystore 加密保存、上次验证 2027-01-01 23:30、本地有效期 2027-01-31 23:30；未执行退出登录或重新登录。
- 支持开发者、隐私与权限说明页面正常打开。
- 权限状态：Health Connect 42 / 42 已授权。

真实数据链路已由用户在本人账号/Redmi K90 Pro Max 上测试通过：云端睡眠/心率/运动同步、FDS 轨迹、
Health Connect 写入、BLE 心率、ZIP 历史导入、备份/恢复等。本轮只复核安装后的页面与导航，为避免重复
写入或改动真实数据，没有再次触发云端同步、写入、解包和恢复操作。

本轮未重复执行的边界项：错误密码回滚、权限拒绝/撤销、主题切换与减少动态效果、系统返回键与进程重建；
视觉像素级检查（是否仍有玻璃观感）仅由源码删除与 dex 残留检查确认，未做截图比对。

## 9. 未解决的问题

1. 公开调试签名密钥是否轮换（需用户决定；轮换会使旧安装无法覆盖升级）。
2. 0–3 秒实时心率桥接、延迟分段统计未实现。
3. 地图截图轮廓识别 + 2D 相似变换校准未实现。
4. 42 项 HC 权限未裁剪；与最小权限目标的差距仍在。
5. `HealthConnectSleepOverlapGuard` 的跳过语义/统计口径待后续修复。
6. 5 个 Kotlin 文件的来源相似片段需人工逐段复核。
7. 旧 Activity 未完全按新设计语言重排。
8. 真实数据链路已由用户在本人账号/设备验证；本轮只做页面与导航核对，未重复触发云端同步、写入、解包和恢复；其他账号、区域、设备未覆盖。

## 10. 真机验证清单

- [x] 安装 `MiSleepBridge-0.15.1-local.apk`，覆盖旧版本后会话/授权是否保留。（版本与会话均保留，已核对）
- [ ] 五入口底部导航：选中态、切换动画、减少动态效果、系统返回键。（已核对选中态与切换；动画/减少动态效果/返回键未专项验证）
- [x] 首页/健康/运动/数据/我的：无崩溃、无空白页、文字不截断。（本轮逐页打开正常）
- [x] ZIP 导入：正确密码成功；错误密码失败且 `mi_exports/current` 仍可用。（用户已真机验证；本轮未重复解包）
- [x] 小米扫码登录、Keystore 加密、会话验证/过期提示。（用户已真机验证；当前会话已授权并显示 Keystore 加密）
- [x] 云端睡眠/心率/运动同步：分页、去重、增量、退避、错误日志。（用户已真机验证；首页显示最近同步成功）
- [x] FDS GPS 下载：真实主机是否在白名单；失败时摘要保留。（用户已真机验证；运动页显示 238 条运动、26311 轨迹点）
- [x] Health Connect 写入：心率/运动/睡眠，权限拒绝/撤销行为，跨来源重叠。（用户已真机验证；权限 42/42 已授权）
- [x] BLE 心率：扫描/连接/断开/数值范围/本地库写入。（用户已真机验证）
- [ ] 手动跑道校准、自动匹配、原始轨迹与 raw 文件保留。（校准与配置对话框可打开，未执行保存/自动匹配）
- [x] 备份导出/合并恢复：不删除现有数据，重复恢复幂等。（用户已真机验证）
- [ ] 大数据量 ZIP/心率导入的内存、耗时、ANR。

## 11. Git 工作区状态

- 审计与整改阶段**未执行 Git commit、push、分支/PR 操作**。
- 所有源码改动仍为本地工作区修改；`GlassDock.kt` 删除和新增文件尚未提交。
- 后续经用户明确授权，已通过 Chrome 在 GitHub 发布 **Pre-release** `v0.15.1-local` 并上传 APK；
  但源码改动仍未 commit/push，标签指向 `main` 的 `d3fee51`（0.15.0 源码），详见第 13 节。
- 需在最终交付时由开发者审查 `git diff` 后决定是否提交/推送源码。

## 12. 结论问答

**Q1：本项目是否存在已确认的抄袭问题？**  
A：未发现从 GPL/AGPL/无许可证项目复制的证据；但发现与两个 MIT 项目高度相似的未署名改编片段，
已补归属与许可证声明。是否构成“抄袭”需人工/法务判断，不能仅凭相似度定论；代码级复核仍待完成。

**Q2：与最接近竞品的实际差异是什么？**  
A：与 OhiyoX/Better 同属“小米云 → HC”方向，但本项目更强调本地优先：ZIP 历史导入 + 本地
SQLite 主库 + 原始 JSON/轨迹保留 + 手动 HC 写入确认 + 一维跑道校准 + BLE 心率 + 中文界面；
没有 MCP、Docker、iOS、账号密码登录和自动 HC 写入。

**Q3：哪些功能是真正的差异化竞争力？**  
A：本地主库与可回滚导入、原始数据/校准隔离、跑道道次比例校准与自动匹配、
BLE 标准心率读取、无密码扫码 + Keystore 会话、中文 UI；真实数据链路已在本人设备验证，
可作为当前版本的卖点；其他账号/区域/设备未覆盖。

**Q4：当前还有哪些技术债务？**  
A：见第 4/9 节：公开调试签名、实时心率缺失、截图校准缺失、权限过宽、睡眠重叠跳过语义、
来源复核、旧页面样式、schema 迁移、其他账号/区域/设备覆盖。

**Q5：是否具备进入下一阶段开发的条件？**  
A：**具备“继续开发/测试”的条件，但不具备“正式发布”的条件**。构建、自测和真实数据链路验证
已完成；仍需确认代码归属、决定签名与实时/校准范围，并解决发布源码与 APK 不同步的问题。
实时心率 0–3 秒、截图校准、全量历史仍是计划中，不应对外宣称已可用。

## 13. 发布记录（后续用户授权）

- Release: <https://github.com/shelw/MiSleep-Bridge/releases/tag/v0.15.1-local>
- 类型：Pre-release（非正式发布）
- 资产：`MiSleepBridge-0.15.1-local.apk`，4,385,410 bytes
- SHA-256：`aeceb115792cbb2ac4f2c0b976365298fc441b1e573a97f902427443d54e8835`
- 标签：`v0.15.1-local`，当前指向 `main` 的 `d3fee51`（0.15.0 源码）
- **注意**：APK 基于本地未提交的 0.15.1-local 工作区构建，源码尚未推送到 GitHub；
  Release 页面已注明该限制。发布前请确认是否提交并推送源码，必要时重新打标签。
