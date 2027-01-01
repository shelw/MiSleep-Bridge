# Phase 15 — 稳定性修复与 Liquid Glass 专项修复

> 历史记录：本文描述 0.15.0 的 Liquid Glass Dock 实现。0.15.1-local 已按用户决定移除
> Liquid Glass（模糊、折射、半透明快照），改为不透明的原生底部导航；以下内容仅用于追溯。

版本：`0.15.0-debug`（versionCode 18，未新增权限，未新增功能）
范围：全项目 Bug 排查与修复、Dock Liquid Glass 修复、动画与生命周期修复。高德地图按此前要求继续暂缓。

## 一、审计方式

先阅读现有代码与历史报告，重点检查：Dock 玻璃实现、Activity 生命周期与线程、本地 SQLite 主库、
云端心率/运动同步、BLE 心率广播、通知与 Live Island、Health Connect 权限与写入、主题与动效。
只修复能定位到原因的确定问题，未重写正常模块，未改动睡眠同步主链路、ZIP 解析、分类与
Health Connect 读写逻辑。

## 二、修复的问题与原因

### Liquid Glass（`ui/GlassDock.kt`、`MainActivity.kt`）

| # | 问题 | 原因 | 修复 |
|---|------|------|------|
| 1 | 模糊不可见，看起来只是普通半透明底 | Dock 根背景 alpha 0xE8/0xD8（约 91%/85% 不透明）位于 backdrop ImageView 之下，而 backdrop alpha 只有 0.20/0.28，模糊被不透明底色完全盖住 | Android 12+ 新增半透明 `glassTint` 材质层（alpha 0x9E–0xB8）叠在**全不透明**的模糊快照之上；根背景改为接近不透明的兜底底色（0xF0/0xE6），模糊真正可见且文字仍清晰 |
| 2 | Android 8–11 出现内容重影 | API < 31 无 `RenderEffect`，原实现仍以 0.20/0.28 alpha 显示**未模糊**的截图，叠在底色上形成残影 | API < 31 不再添加 backdrop / glassTint，只使用半透明兜底底色（不再有未模糊截图） |
| 3 | 滚动时掉帧、GC 抖动 | `captureDockBackdrop()` 每次滚动/切页都 `Bitmap.createBitmap` 一张整宽新图，旧图不回收 | 复用单个 Bitmap，仅尺寸变化时重建并回收旧图；绘制前 CLEAR |
| 4 | 切页时残影、截图错位 | 切页后旧快照保留到 120ms 后才刷新；且 220ms 淡入动画期间截图会带上 8dp 位移 | 切页立即 `clearBackdrop()`；截图延迟到淡入结束（280ms）之后 |
| 5 | 玻璃只覆盖内边距区域、内外双描边 | GlassDock 自身有 8/5dp padding，backdrop/glassTint 只铺内部，外圈露出兜底底色并出现两条圆角描边 | Dock 自身 padding 设为 0，padding 移到图标行；玻璃层铺满整个圆角范围；选中胶囊按行 padding 居中计算 |
| 6 | Activity 销毁后仍可能截图 | `dockBackdropHandler` 未在 onDestroy 清理 | onDestroy 移除全部回调、清空 backdrop、释放 bitmap 引用，并停止心率轮询 monitor |

修复前后差异（视觉）：
- 修复前：Dock 是 91% 不透明的白/深色圆角条，几乎看不到底层内容；Android 11 及以下有一层淡淡的重影；切页时短暂残留上一页内容。
- 修复后：Android 12+ 为「模糊快照 + 半透明材质 + 1dp 高光描边 + 移动选中胶囊」；底层内容透出并被模糊；Android 8–11 为干净的半透明底色；切页无残影；滚动只复用一张位图。
- 玻璃范围仍仅限底部 Dock，未扩展到其他组件。

### 生命周期 / 线程 / 动画

| # | 问题 | 原因 | 修复 |
|---|------|------|------|
| 7 | 前后台切换泄漏线程 | `HeartRateLiveMonitor.stop()` 只 cancel future，不关闭 ScheduledExecutorService；每次 onResume 都新建 monitor，线程永不退出 | `stop()` 调用 `shutdownNow()`；`start()` 在已关闭时直接返回 |
| 8 | Live Island 偶发刚显示就消失 | `hide()` 的 `withEndAction { GONE }` 可能在新的 `show()` 之后执行 | `show()` 先 `animate().cancel()`；end action 仅在 `alpha <= 0.01` 时设 GONE |
| 9 | Snackbar 新消息被旧动画隐藏 | 同上（隐藏动画 end action 无 alpha 判断） | 显示前 cancel 动画，end action 检查 alpha |
| 10 | 数字动画/展开动画叠加、状态错乱 | `Motion.animateNumber` 每次新建 ValueAnimator 不取消旧的；`toggleExpand` 用 visibility 判断是否已展开，动画被打断后状态不一致 | WeakHashMap 记录并取消旧动画；`toggleExpand` 记录目标状态，结束回调校验目标后再改布局 |
| 11 | Activity 销毁后后台回调更新 UI | 20 处 `runOnUiThread` 未检查生命周期 | 统一 `uiThread {}` 封装，`isFinishing || isDestroyed` 时忽略 |

### BLE 心率广播（`ble/BleHeartRateManager.kt`）

| # | 问题 | 原因 | 修复 |
|---|------|------|------|
| 12 | 重连时新连接被旧回调清掉 | `onConnectionStateChange` 不校验 `g === gatt`，旧 GATT 的断开回调晚到会把新 gatt/connectedDevice 置空 | 校验 gatt 身份；旧回调直接关闭并忽略；`onServicesDiscovered`、`onCharacteristicChanged` 同样校验 |
| 13 | 手动停止/重扫后旧超时提前结束新扫描 | 10 秒扫描超时 runnable 未保存、未取消 | 保存 `scanTimeout`，`stopScan()` 时移除 |
| 14 | 权限被撤销时连接崩溃 | `connect()` 未检查权限、`connectGatt` 未包 try/catch，返回 null 未处理 | 连接前检查权限；runCatching；null 回报错误 |
| 15 | Binder 线程直接写 SQLite | `onCharacteristicChanged` 在 Binder 线程调用 `LocalHealthRepository(...)` 写库，且每条新建实例 | 单线程 IO executor 写库，共享一个 Repository；`release()` 关闭 executor |

### 数据库与同步

| # | 问题 | 原因 | 修复 |
|---|------|------|------|
| 16 | 多个 SQLiteOpenHelper 竞争同一数据库 | 每个 `LocalHealthRepository` 都新建 helper（云端同步、BLE、恢复等并发写入） | `LocalHealthDatabase.getInstance()` 进程内单例 |
| 17 | 云端心率同步慢 | `upsertHeartRates` 每条样本先 SELECT（30 天窗口可达数万条） | 改用已有的 `upsertHeartRatesFast`（INSERT OR IGNORE + 仅冲突时查指纹，语义相同） |
| 18 | 后台心率任务在退避/无会话时发「异常」通知 | 把正常退避状态当作错误通知 | 退避、无会话不通知；`schedule()` 忽略返回值 → 改为判断 `JobScheduler.RESULT_SUCCESS` |

### 页面稳定性

| # | 问题 | 原因 | 修复 |
|---|------|------|------|
| 19 | 单个页面构建异常导致整个 Activity 崩溃/空白 | `selectTab` 直接构建页面，无异常兜底 | try/catch 显示「页面加载失败」卡片 + 重试按钮，Dock 仍可用 |

## 三、修改文件清单

- `app/src/main/java/com/misleep/bridge/ui/GlassDock.kt`
- `app/src/main/java/com/misleep/bridge/MainActivity.kt`
- `app/src/main/java/com/misleep/bridge/ui/LiveIslandView.kt`
- `app/src/main/java/com/misleep/bridge/ui/Motion.kt`
- `app/src/main/java/com/misleep/bridge/heart/HeartRateLiveMonitor.kt`
- `app/src/main/java/com/misleep/bridge/heart/HeartRateSyncJobService.kt`
- `app/src/main/java/com/misleep/bridge/ble/BleHeartRateManager.kt`
- `app/src/main/java/com/misleep/bridge/data/local/LocalHealthDatabase.kt`
- `app/src/main/java/com/misleep/bridge/data/local/LocalHealthRepository.kt`
- `app/src/main/java/com/misleep/bridge/integration/XiaomiHeartRateSyncRunner.kt`
- `docs/PHASE15-STABILITY-LIQUID-GLASS.md`（本文件）

未改动：睡眠同步主链路、`XiaomiPassportClient` 协议、Health Connect 写入器、ZIP 解析/导入、
数据分类与数据中心、增量去重机制（除心率同步改用语义相同的 fast upsert）。

## 四、性能与兼容性检查

- 模糊：仅在 Android 12+ 对 Dock 一条静态快照应用 `RenderEffect`（半径 16dp，按密度换算），
  不再随滚动每帧做模糊；截图复用一张位图并 120ms 防抖。
- 内存：切页/尺寸变化时回收旧 Bitmap；onDestroy 释放引用与 Handler 回调。
- 线程：心率轮询线程在 onPause 关闭；BLE 数据库写入移出 Binder 线程；后台回调统一生命周期保护。
- 兼容性：`RenderEffect` 仅 API 31+，低版本走纯色半透明兜底；`POST_PROMOTED_NOTIFICATIONS` /
  `POST_NOTIFICATIONS` 与蓝牙权限申请逻辑未变；未新增权限（仍为 50 项声明）。
- 未做真机/模拟器运行验证（按任务要求不操作手机、不截图），以下为静态与构建验证。

## 五、构建与测试结果

- 构建：`./build-apk.sh` 成功，v2 + v3 签名验证通过。
- 产物：`build/MiSleepBridge-0.15.0-debug.apk`，已复制到 `/sdcard/Download/DSH-Go/`。
- SHA-256：`88017b365b1324a56c38fdf4f7cf4f774c25c4183f612b33e488f1c30843a321`
- JVM 自测：41 项全部 PASS（心率/运动/GPS/校准/自动匹配/FDS/坐标转换）。

## 六、未解决的问题与原因

1. **高德地图 SDK**：按用户要求暂缓，未接入。
2. **Live Island「正在运动」场景**：App 没有实时运动录制数据源，未实现，不伪造时长/距离/配速。
3. **旧 Activity 样式统一 / 逐页页面瘦身**：未完成（此前遗留，非本阶段重点）。
4. **主线程数据库读取**：健康页、运动详情在主线程读取本地主库（数据量小，未崩溃风险）；
   为不改动结构暂未迁移到后台线程，记录为后续优化项。
5. **FDS 轨迹下载域名白名单、真实账号同步、BLE 真机连接**：仍需真机验证。

## 补充修复：运动记录导入与卡路里数据

### 问题 1：ZIP 导入后“运动”页没有记录

- 原因：`XiaomiFitnessCsvParser.parse` 只统计 `hlth_center_sport_record.csv` 的行数（`sportRows`），
  从未把运动摘要写入本地主库；`MainActivity` 的“运动”页只读取 `LocalHealthRepository.recentWorkouts()`，
  而本地主库里的运动记录只来自云端同步。因此导入 ZIP 后运动页仍为空。
- 修复：新增 `importer/XiaomiExportSportImporter.kt`，读取已解包目录中的 `hlth_center_sport_record.csv`
  （按表头定位 sid/key/time/category/value），复用 `XiaomiWorkoutParser` 映射为 `LocalWorkout`
  （source=`xiaomi_export`），写入本地主库；导出记录禁用 FDS 轨迹抓取。
- `ImportActivity`：解包完成、重新解析、以及打开导入页加载已有解包摘要时都会触发运动导入
  （按 `(source, start_ts)` + 指纹去重，可重复执行）。

### 问题 2：卡路里没有数据

- 原因 A：真实导出 `sport_record.csv` 的运动 JSON 同时含 `calories` 与 `total_cal`（如 268 / 297），
  部分记录只有 `total_cal`；`XiaomiRecentDetails.parseSports` 只读 `calories`，导致最近 7 天运动卡无热量。
- 原因 B：主表 `hlth_center_fitness_data.csv` 中热量是独立的 `calories` Key，`XiaomiRecentDetails.parse`
  没有处理该 Key，只从 `steps` 行的 `calories` 字段取值；steps 行没有该字段时“活动热量”恒为 0。
- 原因 C：`XiaomiWorkoutParser` 读取 `calories` / `total_cal`，未兼容 `calorie`；爬升只按
  `max_height - min_height` 估算，真实字段是 `rise_height`。
- 修复：
  - `XiaomiRecentDetails` 支持 `calories` / `calorie` 主表 Key，并在 steps 无热量时使用；
  - `XiaomiRecentDetails.parseSports` 与 `XiaomiWorkoutParser` 增加 `total_cal` / `calorie` 回退；
  - `XiaomiWorkoutParser` 爬升优先使用 `rise_height`，缺失时再回退 max-min / total_climb。
- 自测：新增 `export sport calories falls back to total_cal`、`export sport elevation gain uses rise_height` 等用例。

### 构建

- `MiSleepBridge-0.15.0-debug.apk`，SHA-256 `54f3c1a0f50ffadea88248908df55c7e8529c0744534de209434d61abc0daadf`
- 46 项 JVM 自测全部 PASS；无新增权限。

## 运动写入 Health Connect 的路线权限修复（真机验证）

### 问题

真机点击“写入 Health Connect（手动确认）”时写入失败：

```
android.health.connect.HealthConnectException: java.lang.SecurityException:
Caller requires android.permission.health.WRITE_EXERCISE_ROUTE to write record type
class android.health.connect.datatypes.ExerciseSessionRecord
```

Android 15+ / SDK 37 要求：写入带 GPS 轨迹的 ExerciseSessionRecord 必须额外持有
`android.permission.health.WRITE_EXERCISE_ROUTE`，它不在 21 类读写的 42 项权限中。

### 修复

- `AndroidManifest.xml`：新增 `<uses-permission android:name="android.permission.health.WRITE_EXERCISE_ROUTE" />`。
- `AllHealthPermissions.ROUTE_WRITE`：独立常量，不改变 21 类 42 项权限集合。
- `HealthConnectLocalWriter.writeWorkouts`：
  - 查询 `WRITE_EXERCISE_ROUTE` 是否已授予；未授予时不附带轨迹，只写运动摘要/距离/热量，并在结果文案注明“未授予运动路线权限，轨迹未写入”。
  - 若系统仍以 SecurityException 拒绝路线，自动降级重试一次不含轨迹的摘要，避免整条运动写入失败。
- `MainActivity`：点击“写入 Health Connect（手动确认）”时若缺少路线权限，弹窗说明用途与“只写摘要”选项；
  选择“去授权”后走系统 Health Connect 权限对话框（`REQUEST_CODE_ROUTE`），授权成功返回后继续确认写入，
  拒绝则只写摘要。

### 真机验证（Redmi K90 Pro Max，Android 17 / SDK 37）

1. 安装 `MiSleepBridge-0.15.0-debug.apk`（versionCode 18）。
2. 运动页显示 238 条运动记录、26311 轨迹点、37013 心率样本，卡片显示距离/时长/配速/平均心率/卡路里。
3. 点击“写入 Health Connect（手动确认）”→ 弹出“需要运动路线写入权限”→ 去授权 → 系统 Health Connect
   对话框勾选“锻炼路线”→ 允许（`dumpsys package` 确认 `WRITE_EXERCISE_ROUTE: granted=true`）。
4. 返回 App 后确认写入，Health Connect 中可见来源 `MiSleep Bridge` 的运动相关记录：
   距离 5010 m / 20266 m / 4179 m / 10069 m / 8078 m …、总热量 323 / 115 / 140 / 178 / 279 / 288 kcal …
   （与本地运动卡片 5.01 km、20.27 km、4.18 km 等一一对应），不再出现 SecurityException。

### 构建

- `MiSleepBridge-0.15.0-debug.apk`，SHA-256
  `c3e723bca3a15fa63b9e82b1661e043f13d2d20df5d89144fdfa603bf6771177`。
- 权限声明 51 项：INTERNET、POST_NOTIFICATIONS、POST_PROMOTED_NOTIFICATIONS、蓝牙 5 项、
  42 项 Health Connect 读写、`WRITE_EXERCISE_ROUTE`。
