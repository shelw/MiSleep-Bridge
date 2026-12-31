# MiSleep Bridge 0.9.0 — 全部健康数据测试桥接报告

日期：2026-12-20  
包名：`com.misleep.bridge`  
版本：`0.9.0-debug`（versionCode 9）

## 目标

将原本只处理睡眠记录的 TEST 数据流程扩成 21 类健康数据的桥接验证，保留已验证的
Health Connect 睡眠写入器与 Phase 6 核心逻辑，并提供可在手机上测试的 APK。

## 实现范围

新增数据模型和解析器：

- `AllHealthType`：21 类数据的 JSON 名称、显示名称、Health Connect `Record` 类型和权限。
- `AllHealthRecord`、`AllHealthSample`、`AllSleepStage`。
- `AllHealthJsonParser`：解析 `misleep-health-json` v1 fixture，强制 `testOnly=true`、
  每条 `test=true`、notes 包含 TEST；校验时间、阶段不重叠、采样点和数值范围。
- `AllHealthPermissions`：21 类数据的 42 项读写权限集合。

新增 Health Connect 接入：

- `HealthConnectAllHealthMapper`：把 21 类数据映射为对应的 Health Connect Record。
- `HealthConnectAllHealthWriter`：逐条写入，沿用 `Metadata.manualEntry` 和 `insertRecords`。
- `HealthConnectAllHealthInspector`：按类型回读本应用数据、按 UID 删除、按
  `misleep-all-test-` 前缀清理 TEST 记录。
- `AllHealthFormatter`：健康数据页的紧凑摘要。

新增同步运行器：

- `AllHealthSyncRunner`：读取 fixture，先清理旧 TEST 记录，写入 21 条，记录状态哈希，
  第二次通过同一状态跳过全部 21 条，回读 21 类并校验来源，最后删除并确认 0 条。
- 错误写入 `phase9_all_health_errors.jsonl`，报告写入
  `phase9_all_health_report.txt`。

界面更新：

- 底部第二个标签改为“健康数据”，页面读取本应用在 Health Connect 的全部支持类型。
- 首页、数据源卡片、设置页、关于页和清理入口改用“全部健康数据”表述。
- 权限管理改为请求 42 项 Health Connect 健康数据权限。
- Phase 7 睡眠完整诊断仍保留，单独只要求睡眠权限。

Manifest 更新：

- versionCode 9 / versionName `0.9.0-debug`。
- 增加 21 类数据对应的 42 项 `android.permission.health.*` 权限。

## 真机验证

设备：Redmi K90 Pro Max，Android 17，HyperOS `OS4.0`。

### 1. 权限

App 设置页显示：

```text
SDK 状态  可用
全部健康数据权限  42 / 42 已授权
睡眠写入权限  已授权
睡眠读取权限  已授权
```

### 2. 全部健康数据 TEST 同步

通过 App 首页“立即同步”确认后执行，真机原始日志摘要：

```text
format=misleep-health-json version=1 source=TEST-all-health-fixture
records=21 parseErrors=0
preExistingTestRecordsDeleted=0
firstPassWritten=21 firstPassErrors=0
secondPassSkipped=21 secondPassWouldWrite=0
readback=21 expected=21 readbackOk=true
readback.steps=1
... 21 类各 1 条 ...
cleanupDeleted=21 leftover=0
firstOk=true secondOk=true
SUCCESS=true
written=21 skipped=21 errors=0 durationMs=417
```

首页同步历史随后显示：

```text
同步成功
写入 21 条记录 · 跳过 21 条重复
数据源：TEST 全部健康数据（21 类） · 耗时 417ms
```

### 3. 健康数据页

点击“健康数据”后成功打开，当前没有保留记录，显示：

```text
暂无真实健康数据
小米运动健康尚未接入 Health Connect。完成真实数据源后，各类健康记录会显示在这里；
TEST 数据验证后会自动删除。
```

页面提供“刷新”按钮。此为空状态设计；TEST 同步按原约定自动清理，因此不会留下模拟记录。

### 4. 保留的 Phase 7 睡眠诊断

设置页运行“Phase 7 完整诊断（TEST）”后：

```text
P7_SDK_STATUS=SDK_AVAILABLE (3)
P7_PERMISSIONS_OK=true
P7_FIRST_SYNC_OK=true
P7_SECOND_INCREMENTAL_SYNC_OK=true
P7_DUPLICATE_REPLAY_OK=true
P7_READBACK_OK=true
P7_DELETE_OK=true
P7_ERROR_PATH_OK=true
P7_ALL_OK=true
```

### 5. Phase 6 核心测试

```text
tests=22 failures=0 errors=0 skipped=0
BUILD SUCCESSFUL
```

## 风险与限制

- 当前“全部健康数据”指已映射的 21 类，并非 Health Connect 的全部记录类型。
- 真实小米健康数据源仍未接入；内置源是 21 类 TEST fixture。
- 无后台定时同步。
- 未修改 `HealthConnectSleepWriter`、`HealthConnectSleepMapper` 和 Phase 6 `core.jar`。
- 健康数据页在自动清理模式下没有 TEST 记录可展示；如要在页面上查看模拟记录，需要
  另外开发“保留 TEST 记录”的调试开关，不能把它当作真实数据。
- 因 42 项权限较多，若系统授权页被拆分或用户未全部允许，同步会明确报告缺失权限，
  不会写入部分数据后声称成功。
- 本次按要求未生成截图。
