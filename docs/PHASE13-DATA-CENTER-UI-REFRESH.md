# Phase 13 数据中心界面优化（澎湃 OS × Health Connect）

本次只调整界面和同步历史展示，不改动 Phase 13 分类模型、分类规则、数据仓库的读取/去重语义，也不增加 Health Connect 写入、删除或上传路径。没有在本阶段操作设备、运行测试、截图或生成 APK。

## 1. 界面结构

### 顶部

- 浅色背景，蓝紫渐变数据总览卡（`data_hero_start` → `data_hero_end`）。
- 四个分段标签：**概览 / 分类 / 来源 / 管理**。
- 右上角刷新按钮重新读取本地摘要和已授权 Health Connect 数据。
- 首次进入仍需读取确认；不新增权限、不请求新的 Health Connect 权限。

### 概览

- 总记录数、有效数据占比、来源类别数（全部由实际数据计算）。
- 四张质量指标卡：有效、异常/未验证、重复、缺失字段。
- 数据分类分布：7 类（睡眠、心率、血氧、步数、运动、体温、其他）的实际数量、占比、进度条；点击进入对应分类。
- 同步历史：显示现有 `SyncHistoryStore` 记录和实际导入摘要事件，不含虚构的“趋势/环比”数字。
- 读取限制和警告卡片。

### 分类

- 默认展示 7 类数据卡片列表，每类显示实际数量、占比、进度条。
- 点击类型进入记录列表；可按来源、质量、分类标签、时间筛选。
- 返回后回到 7 类列表。
- 管理/来源页的“查看记录”通过同一列表展示，但使用明确的筛选标题和返回入口。

### 记录详情

- 数据类型图标、类型名称、分类标签和质量状态。
- 实际记录值、开始/结束时间。
- 设备来源、写入应用、来源类别、来源验证、源时区、跨午夜判断。
- 标签（分类标签 + 非系统标签）。
- 质量判断规则、分类依据规则。
- 缺失字段、重复对象。
- 原始记录默认折叠，可展开；超长时显示截断提示。详情仍是只读文本。

### 数据管理

- 数据质量统计卡：5 个质量状态的实际数量与占比。
- 操作列表：异常数据、重复数据、缺失字段、重新分类、导出 JSON。
- 异常列表包含 INVALID / INCOMPLETE，并另列 UNVERIFIED；重复列表包含原始记录与副本，副本只标记不删除。
- 底部明确提示：不会修改或删除健康数据。

### 来源

- 5 类来源：小米手表/手环、小米手机、Health Connect、第三方应用、未知来源。
- 点击来源类别查看该来源对应的记录。
- 同步历史完整列表（最多 15 条）。

## 2. 同步历史补充

### 目标

之前已完成的小米导出导入也应出现在同步历史中，而不是只记录 TEST 同步。

### 实现

1. `SyncHistoryEntry` 新增可选字段 `id`、`kind`、`detail`。旧历史 JSON 缺少字段时按 `null` 处理，不要求迁移。
2. `SyncHistoryStore.recordImport(summary)` 从已保存的 `XiaomiImportSummary` 生成真实事件：
   - `id = import:${importedAt}:${sourceName}`，防止重复；
   - 显示文件数、主表行数、Key 数、睡眠会话数；
   - 不保存健康字段值，只保存摘要计数。
3. `SyncHistoryStore.add` 按稳定 id 去重，并按时间倒序排序。
4. 现有入口：
   - 打开数据中心并完成读取时，会为已存在的导入摘要补记一次历史；
   - 打开导入页时，也会为已保存摘要补记一次历史；
   - 新导入成功后立即记录。
5. 首页、同步历史页和数据中心均兼容 `kind=import`：
   - 导入事件显示“小米导出导入”，不显示“写入/跳过/错误”这类 TEST 标签；
   - TEST 事件保持原有展示。

### 边界

- 同步历史只保存摘要和操作统计，不保存健康数据内容。
- 如果历史上既没有导入摘要，也没有 TEST 记录，则历史仍为空；不会补造。
- 事件时间取 `summary.importedAt`，不取打开页面的时间。
- 旧导出摘要的 `sourceName` 可能包含原文件名，只在本地显示。

## 3. 修改文件

新增/修改：

- `app/src/main/java/com/misleep/bridge/DataCenterActivity.kt` — 界面重构。
- `app/src/main/java/com/misleep/bridge/data/SyncHistoryStore.kt` — 导入历史与排序、去重。
- `app/src/main/java/com/misleep/bridge/ImportActivity.kt` — 导入成功后/打开已保存摘要时记录历史。
- `app/src/main/java/com/misleep/bridge/MainActivity.kt` — 首页和同步历史页兼容导入事件。
- `app/src/main/res/drawable/ic_*.xml` — 统一 24dp 矢量图标（心率沿用 `ic_health`，睡眠沿用 `ic_moon`）。
- `app/src/main/res/values/colors.xml`、`values-night/colors.xml` — 数据中心蓝紫色与类型色。

未修改：

- `classification/HealthDataModels.kt`、`HealthDataClassifier.kt`、`HealthDataSourceReaders.kt`、`HealthDataRepository.kt`。
- `HealthConnectSleepWriter`、`HealthConnectAllHealthWriter`、`HealthConnectAllHealthInspector`、Phase 6 core、授权模块。
- Manifest 权限数量仍为 42；仅已有 `DataCenterActivity` 注册保留。

## 4. 静态检查结果

- 全项目 Kotlin 静态编译：`kotlinc_exit=0`，154 个 class。
- 资源已通过临时 aapt 编译验证（仅 R.java/资源中间文件，不生成 APK）。
- 未运行真机、模拟器、截图、性能测试或应用运行。
- 现有 0.10.0 APK 时间未变化；本次未生成 APK。

## 5. 待用户自行验证

- 真机浅色/深色渲染和不同屏幕宽度下的卡片换行、滚动与点击区域。
- 真实 Health Connect 数据下的类型分布、来源识别、重复检测和详情展开。
- 真实导入摘要是否在首次打开数据中心/同步历史页后出现；若已有 `import:` 事件则不会重复。
- SAF 导出的 JSON 文件与系统文件选择器交互。
- 历史页旧数据的 Gson 反序列化兼容性（字段均为可选并已按 null 处理）。

