# MiSleep Bridge — Phase 13 技术报告

## Unified Health Data Classification & Management

日期：2026-12-20  
基线：0.10.0（versionCode 12）  
状态：**代码完成，静态编译通过；未进行任何真机验证、未生成 APK、未采集截图**

本报告按用户补充约束执行：只进行静态代码开发、代码审查和静态编译检查；
不操作手机，不启动模拟器/真机，不安装、打包或部署 APK，不访问真实 Health
Connect 数据、小米账号或第三方健康服务，不启动长时间后台任务。

---

## 1. 架构设计

```
Settings → 数据分类与管理 → 数据中心
                                │
                                ▼
                      DataCenterActivity
                  ┌─────────────┴─────────────┐
                  ▼                           ▼
        HealthDataRepository              SyncHistoryStore
                  │                     （只读最近同步摘要）
        ┌─────────┴─────────┐
        ▼                   ▼
XiaomiExportHealthDataReader   HealthConnectHealthDataReader
        │                           │
        └─────────┬─────────────────┘
                  ▼
          HealthDataInput（统一输入）
                  │
                  ▼
       HealthDataClassifier（纯 JVM）
                  │
                  ▼
          HealthDataRecord
                  │
      ┌───────────┼────────────┐
      ▼           ▼            ▼
   统计查询   去重分组/质量    JSON 导出（SAF）
```

设计约束：

- 分类器为独立纯 JVM Kotlin 模块，无 Android、Health Connect、Gson 依赖。
- 数据仓库只构建内存投影，不把 Health Connect 或小米导出原始数据再次持久化；
  重新读取会从原始来源重建分类结果。
- 数据仓库没有写入、删除、上传、后台同步接口。导出只能由用户主动触发并选择
  本地文件位置（SAF）。
- 所有过滤、去重、分类质量规则都在统一模型中表达，新增数据类型主要增加枚举和
  来源映射，不需要重写分类核心。
- 复用现有 `SyncHistoryStore` 作为“最近同步状态”的只读来源，不改变同步历史格式。
- 没有修改 `HealthConnectSleepWriter`、`HealthConnectAllHealthWriter`、Phase 6
  core JAR、`SleepWriter`、加密导入解析器或已有小米授权说明页。

### 数据读取边界

| 来源 | 读取内容 | 限制 | 是否写入来源 |
| --- | --- | --- | --- |
| 小米导出摘要 `mi_import_summary.json` | 全部睡眠会话；每个键的最新样本；文件/行数元数据 | 摘要不含完整逐行 CSV；非睡眠键仅最新样本，缺少 `history_rows` | 否 |
| Health Connect 已授权数据 | 近 180 天、每类最多 2000 条、每页 500 条的分页读取 | 无新权限；权限不足/某类读取失败只产生警告，不中断其他类型 | 否 |
| 本机同步历史 | 最近同步摘要（时间、写入/跳过/错误数量） | 只读 | 否 |

Health Connect 读取会保留 `sourceDevice`（metadata.device）和
`sourceApplication`（metadata.dataOrigin.packageName）两个独立字段，不用设备品牌
代替写入应用，也不把写入 App 猜成设备来源。

---

## 2. 统一数据模型

`com.misleep.bridge.classification.HealthDataRecord`：

| 字段 | 含义 |
| --- | --- |
| `recordId` | 本应用稳定的来源记录投影 ID，不用于回写 |
| `dataType` | 7 个公开大类，`OTHER` 可扩展 |
| `sourceDevice` | 设备来源（可为空，绝不以写入 App 冒充设备） |
| `sourceApplication` | 写入应用/来源文件（如 `com.mi.health`、`com.google.android.apps.healthdata`） |
| `sourceKind` | 小米手表/手环、小米手机、Health Connect、第三方应用、未知来源 |
| `startTime` / `endTime` | 保留的原始 Instant；缺失时仍保留记录 |
| `startOffset` / `endOffset` | 来源时区偏移；睡眠跨日判断使用源偏移，不静默改用设备时区 |
| `value` / `rawValue` / `unit` | 数值与原始文本都保留，无法数值化时 `value=null` |
| `categories` | 多标签集合（睡眠可同时 DEEP、REM 等） |
| `quality` | `VALID` / `INCOMPLETE` / `DUPLICATE` / `INVALID` / `UNVERIFIED` |
| `tags` | `type:*`、`source:*`、`category:*`、`quality:*`、来源附加标签 |
| `duplicateOf` | 触发重复判断的主记录 ID；重复记录不会删除 |
| `fingerprint` | 跨来源规范化 SHA-256 指纹 |
| `originalRecord` | 来源读者提供的原始记录文本；分类器和 UI 不修改它 |
| `importedAt` | 读取/导入参考时间 |
| `missingFields` | 缺失字段列表 |
| `qualityReasons` | 可追溯的质量原因（代码 + 中文说明） |
| `classificationEvidence` | 分类依据（规则 ID + 说明） |
| `sourceVerified` | 是否有官方导出/系统来源验证标记；与来源类别正交 |

原始数据保护：

- `HealthDataRecord` 是只读值对象；没有把模型写回 Health Connect 或导出文件的路径。
- Health Connect 读取采用 `health_connect_reference` 投影，完整原始记录留在
  Health Connect；小米睡眠保留 `gson.toJson(XiaomiSleepSession)` 原始会话文本。
- 分类失败时 `HealthDataClassifier.fallback()` 仍返回带 `originalRecord` 的记录，
  标记 `INVALID` 和 `CLASSIFICATION_ERROR`，不静默丢弃。

---

## 3. 分类规则清单

### 3.1 数据类型

| 原始来源类型 | 统一类型 |
| --- | --- |
| 小米 `sleep` / `watch_night_sleep` / `watch_daytime_sleep` / `com.xiaomi.sleep.health` | `SLEEP` |
| 心率、静息心率、heart/heart_rate 键 | `HEART_RATE` |
| 血氧、SpO2、oxygen 键 | `BLOOD_OXYGEN` |
| 步数、step 键 | `STEPS` |
| 运动、sport/exercise/activity 键、Health Connect ExerciseSession | `ACTIVITY` |
| 体温、temperature/temp 键 | `BODY_TEMPERATURE` |
| 其他 21 类 Health Connect 记录、未知键 | `OTHER` |

Health Connect 的体重、身高、体脂、热量、距离、饮水、血压、血糖等保留为 `OTHER`
大类；详情仍展示原始类型名称和值。新增类型时扩展 `HealthDataType` 及来源映射即可，
核心质量规则与 UI 不依赖具体类型。

### 3.2 数据来源（SOURCE）

| 规则 ID | 条件 | 结果 |
| --- | --- | --- |
| `SOURCE-001` | 小米设备字段或 `com.mi.health` + watch/fitness band 提示 | XIAOMI_WATCH |
| `SOURCE-002` | `com.mi.health` + PHONE 提示，或小米设备 + PHONE 提示 | XIAOMI_PHONE |
| `SOURCE-003` | 写入包名 `com.google.android.apps.healthdata` | HEALTH_CONNECT |
| `SOURCE-004` | 非小米/非 Health Connect 的非空第三方包名 | THIRD_PARTY_APPLICATION |
| `SOURCE-005` | 无足够设备/应用证据 | UNKNOWN_SOURCE |
| `SOURCE-HINT` | 适配器显式来源分类提示（例如小米导出摘要无法确定设备） | 提示值；仍保留证据 |

小米导出摘要没有完整 SID/设备元数据，因此睡眠记录按 `UNKNOWN_SOURCE` 保留，而不是
臆测为手表或手机；详情会同时显示写入来源为“小米运动健康导出文件”。

### 3.3 睡眠分类（SLEEP）

| 规则 ID | 条件 | 结果 |
| --- | --- | --- |
| `SLEEP-001` | 原始阶段含 DEEP/LIGHT/REM/AWAKE | 对应标签；可多标签 |
| `SLEEP-002` | 没有阶段明细，或只有未细分阶段 | UNSPECIFIED，不猜测 |

`STAGE_TYPE_SLEEPING` 不强行判为 LIGHT；`AWAKE_IN_BED` 归 AWAKE；`OUT_OF_BED` 和
其他未定义阶段归 UNSPECIFIED。跨午夜通过源时区偏移分别判断开始/结束本地日期。

### 3.4 心率分类（HR）

| 规则 ID | 条件 | 结果 |
| --- | --- | --- |
| `HR-001` | 来源为 RestingHeartRateRecord 或显式 RESTING 提示 | RESTING |
| `HR-002` | 来源提供活动期证据 | ACTIVE |
| `HR-003` | 连续 HeartRateRecord 或显式 CONTINUOUS 提示 | CONTINUOUS |
| `HR-004` | 没有足够活动状态证据 | UNCLASSIFIED |

心率 ACTIVE **只接受来源证据**，不根据心率数值、年龄、运动时间自行推断，不产生
医学诊断。当前 Health Connect 读者会输出 RESTING/CONTINUOUS；ACTIVE 已由分类器
和测试支持，但尚无实际来源在无设备验证的情况下自动产生。

### 3.5 运动分类（ACT）

| 规则 ID | 条件 | 结果 |
| --- | --- | --- |
| `ACT-001` | WALKING/HIKING | WALKING |
| `ACT-002` | RUNNING/RUNNING_TREADMILL | RUNNING |
| `ACT-003` | BIKING/BIKING_STATIONARY | CYCLING |
| `ACT-004` | 其他运动类型 | OTHER |

小米加密导出摘要目前只保存运动行数，没有逐条运动记录；导入摘要中的 sport 键最多
会作为 `ACTIVITY/OTHER/INCOMPLETE` 键摘要呈现，不能被当作完整运动明细。

### 3.6 质量规则（QUAL）

优先级：**INVALID > DUPLICATE > INCOMPLETE > UNVERIFIED > VALID**。

| 规则/原因 | 条件 |
| --- | --- |
| `INVALID_TIMESTAMP` | 缺少开始时间、早于 2000-01-01、晚于导入时间 24 小时以上 |
| `INVERTED_TIME_RANGE` | 结束时间早于开始时间 |
| `INVALID_DURATION` | 睡眠时长 ≤ 0 或 > 48 小时 |
| `MISSING_FIELD` | 缺 startTime/endTime、缺睡眠阶段、缺 value（数值和 raw 都为空），或读者显式标记的 `history_rows` / `payload` |
| `DUPLICATE` | 同指纹记录组中的非主记录；保留且填 `duplicateOf` |
| `UNVERIFIED_SOURCE` | `sourceVerified=false`（如第三方应用来源或转换失败） |
| `CLASSIFICATION_ERROR` | 分类过程异常，回退保留原文并标 INVALID |
| `QUAL-002` | 缺少必需字段 |
| `QUAL-003` | 重复证据不是删除证据 |
| `QUAL-004` | 来源未验证 |
| `QUAL-005` | 全部基础检查通过 |
| `QUAL-006` | 分类异常仍保留原始记录 |

去重指纹为 SHA-256：`dataType | startEpochSecond | endEpochSecond | value/raw | unit`。
指纹刻意不包含设备、写入 App 和睡眠阶段，使小米导出与 Health Connect 中同一晚的
睡眠可以被识别为重复。重复只标记并保留；数据中心不自动删除任何一条。

---

## 4. 数据中心 UI

入口：**设置 → 数据分类与管理 → 数据中心**。

首次打开会显示读取范围确认：

- 小米运动健康导出摘要；
- Health Connect 已授权且近 180 天的数据；
- 仅本地分类，不上传、不写回、不删除、不申请新权限。

页面结构：

1. **概览**
   - 数据总量、数据类型数、来源类别数、待处理数量；
   - 数据类型分布；
   - 数据来源分布（小米手表/小米手机/Health Connect/第三方/未知）；
   - 数据质量分布；
   - 最近同步状态（复用 `SyncHistoryStore`）；
   - 读取限制、跳过权限、截断说明。
2. **分类**
   - 类型、来源、质量、分类标签、时间范围五类筛选；
   - 列表最多显示最近 300 条，完整结果可导出；
   - 每条显示类型、类别多标签、质量、值/单位、时间、来源三字段。
3. **记录详情**
   - 记录 ID、数据类型、多标签、质量、标签；
   - 来源类别、设备来源、写入应用、来源验证；
   - 源时区开始/结束、跨午夜判断；
   - 缺失字段、质量原因、分类依据规则 ID；
   - 原始记录只读文本（超长时仅显示前 12000 字符，完整内容在导出中）。
4. **管理**
   - 手动重新分类：仅重算已加载来源快照，不重读/不写原始记录；
   - 查看重复记录：同时列出主记录与重复副本及其 `duplicateOf`；
   - 查看异常记录：INVALID / INCOMPLETE；
   - 查看缺失字段：所有 `missingFields` 非空记录；
   - 导出分类结果：再次确认后通过 SAF 保存 JSON，包含分类、依据和原始记录文本。

### UI 截图

**未采集。** 本阶段明确禁止截图、录屏和设备操作，因此没有生成 UI 截图。
页面需要在用户主动允许后用真机/模拟器做视觉验收；本报告不声称 UI 已真机验证。

---

## 5. 修改文件清单

新增：

```text
app/src/main/java/com/misleep/bridge/classification/HealthDataModels.kt
app/src/main/java/com/misleep/bridge/classification/HealthDataClassifier.kt
app/src/main/java/com/misleep/bridge/classification/HealthDataSourceReaders.kt
app/src/main/java/com/misleep/bridge/classification/HealthDataRepository.kt
app/src/main/java/com/misleep/bridge/DataCenterActivity.kt
tools/phase13/ClassificationSelfTest.kt
docs/PHASE13-HEALTH-DATA-CLASSIFICATION.md
```

修改：

```text
app/src/main/java/com/misleep/bridge/MainActivity.kt   （仅设置页新增入口）
app/src/main/AndroidManifest.xml                       （仅注册非导出 DataCenterActivity）
```

未修改：

```text
HealthConnectSleepWriter.kt
HealthConnectAllHealthWriter.kt
HealthConnectSleepMapper.kt
HealthConnectAllHealthMapper.kt
HealthConnectSleepInspector.kt
HealthConnectAllHealthInspector.kt
Phase 6 core / misleep-core.jar
加密 ZIP 导入与 CSV 解析
小米账号授权说明页面
README.md
```

Manifest 权限声明仍为原有 42 项，没有新增任何 Health Connect 权限或网络权限。
没有修改版本号、签名、安装包或现有 APK。

---

## 6. 自动化测试报告

### 已执行（静态检查）

| 检查 | 命令/方法 | 结果 |
| --- | --- | --- |
| 分类模型/分类器独立编译 | `kotlinc` 仅编译两个纯 JVM Kotlin 文件，输出 `/tmp` | **通过，exit 0** |
| 全项目 Kotlin 静态编译 | `R.java` + 全部 `app/src/main/java/**/*.kt`，使用项目已有 Android/Health Connect JAR，输出 `/tmp/phase13-classes` | **通过，exit 0，154 个 .class** |
| 测试源码编译 | 分类器 + `tools/phase13/ClassificationSelfTest.kt`，输出 `/tmp` | **通过，exit 0** |
| APK 生成检查 | 对比 `build/MiSleepBridge-*.apk` 时间 | **未生成新 APK；0.10.0 debug 包时间仍为 2026-12-20 14:44** |
| 设备操作检查 | 本阶段全文未调用 phone MCP、adb、模拟器或截图工具 | **未执行** |

编译警告仅为已有代码的系统栏 API 弃用提示，以及现有授权 Activity 的
`onBackPressed` 弃用提示；没有 Phase 13 编译错误。

### 自动化用例（已编写、按约束未运行）

测试文件：`tools/phase13/ClassificationSelfTest.kt`，纯 JVM、合成数据，
不访问 Android、Health Connect、小米账号或真实健康数据。共定义 23 个检查点：

- 7 个公开数据类型识别；
- 睡眠多标签、原始记录完整性、跨午夜与源时区保留；
- 小米手表/小米手机/Health Connect/第三方/未知来源；
- 心率 RESTING/CONTINUOUS/UNCLASSIFIED 分类规则与运动 RUNNING；
- 重复标记、缺失字段、异常时间戳、分类失败回退保留原文；
- 类型/来源/质量/分类/时间范围组合筛选；
- 50,000 条合成记录的查询路径与耗时输出。

**执行状态：未运行。** 用户在本阶段明确要求只做静态开发/静态检查。测试源码
已通过静态编译，但测试断言结果和性能数字尚未取得，不能作为已通过的报告。

用户后续可自行运行：

```bash
cd /root/workspace/misleep-android
/opt/kotlinc/bin/kotlinc -jvm-target 1.8 \
  app/src/main/java/com/misleep/bridge/classification/HealthDataModels.kt \
  app/src/main/java/com/misleep/bridge/classification/HealthDataClassifier.kt \
  tools/phase13/ClassificationSelfTest.kt \
  -include-runtime -d /tmp/phase13-test.jar
java -jar /tmp/phase13-test.jar
```

---

## 7. 性能测试

**未执行。** 本阶段不允许耗时测试和长时间后台任务，未采集真机内存、帧率、冷启动
时间或 Health Connect 实际读取耗时。

静态设计上的边界：

- Health Connect 分页 500 条/页，每类上限 2000 条，整体读取窗口 180 天，避免一次
  加载无限历史；
- 读取在 `Thread` 中执行，UI 不阻塞；
- 单次分类为线性遍历；去重为分组加排序；筛选为内存线性过滤；
- 列表最多渲染 300 条，导出才处理完整结果；
- 读取限制会作为 warning 展示，不静默假装完整。

`ClassificationSelfTest.kt` 内置 50,000 条合成数据筛选基准，但**本次未运行**，
真实设备性能按用户要求标记为“待用户自行验证”。

---

## 8. 已知问题与限制

1. **小米导出只到摘要层**
   - 现有导入器从大 CSV 只保留全部睡眠会话和每个键的最新样本/行数；数据中心不会
     重新读取原始百万行 CSV。
   - 非睡眠键摘要标记 `history_rows`，质量会是 INCOMPLETE，不能代表完整时序。
   - 运动行只保存总行数，没有逐条运动记录。
2. **小米导出无法区分手表/手机来源**
   - 摘要缺少 SID/设备元数据，来源标记为 UNKNOWN_SOURCE；仅凭导出文件不推断。
3. **Health Connect 不是全历史**
   - 仅近 180 天、每类最多 2000 条，截断会在概览 warning 显示；不是全量镜像。
4. **Health Connect 权限未授予**
   - 未授予的类型会跳过并显示 warning；不会请求新权限，也不会因某类失败中断全部。
5. **心率 ACTIVE 不自动推断**
   - 只有来源证据才会输出 ACTIVE；当前 HC 读取器输出 RESTING/CONTINUOUS，导出摘要
     可能 UNCLASSIFIED。这是为避免医疗推断的保守选择。
6. **睡眠阶段映射**
   - `STAGE_TYPE_SLEEPING`/`UNKNOWN`/`OUT_OF_BED` 归 UNSPECIFIED，不猜成 LIGHT/DEEP。
7. **重复检测是规范化启发式**
   - 同类型、同起止秒、同值/单位会判重复；不同设备在完全相同区间报告相同数值可能
     被标为重复，但只标记、不删除，详情可查 `duplicateOf`。
8. **UI 未真机验证**
   - 大字体、不同屏幕密度、横屏、深色模式、SAF 选择器和 Health Connect 实际读取
     均待用户自行验证；本阶段未采集截图。
9. **无自动调度**
   - 数据中心只手动加载/重新分类；没有后台同步任务。Phase 12 的路线 B 自动同步
     未在本阶段接入。
10. **导出含健康数据**
    - JSON 导出包含原始记录文本，用户需自行保管本地文件；本应用无上传路径，但仍
      建议不要分享给不可信应用。
11. **原始记录文本格式因来源而异**
    - 小米睡眠是原始会话 JSON；Health Connect 是保留原生记录 ID、时间、来源和值
      的读取投影，完整原记录仍在 Health Connect。UI 和导出不会修改这些文本。

---

## 9. 完成标准核对

| 完成标准 | 代码层面 | 运行验证 |
| --- | --- | --- |
| 分类引擎可独立工作 | 纯 Kotlin 模块，已静态编译 | 待用户运行测试/真机 |
| 数据中心 UI 可独立打开 | Activity + 入口 + 首次读取确认 | 待用户自行验证 |
| 新数据类型不需重写核心分类器 | 枚举映射 + `TYPE-001` 通用规则 | 待后续新增类型时验证 |
| 分类结果可追溯 | 规则 ID、质量原因、指纹、原始文本均保留 | 待用户查看详情/导出 |
| 原始数据受保护 | 无写入/删除路径，只读投影，重复只标记 | 待真机核对 |

**结论：Phase 13 代码实现完成，静态编译通过；所有真机运行、UI 截图、性能数字和
真实 Health Connect 写入/读取验证均按用户指令标记为「待用户自行验证」，本次未执行。**
