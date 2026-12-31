# MiSleep Bridge 第七阶段：Android 集成测试报告

日期：2026-12-20 11:19（Asia/Shanghai）  
设备：Redmi K90 Pro Max，Android 17，HyperOS `OS4.0`  
应用：`com.misleep.bridge`，versionName `0.7.0`，versionCode `7`  
APK SHA-256：`592c0432d74aa768036b8bb64646c56dbd3b231c7da315c2cab4f570fc7630f5`

## 1. 集成方式

Phase 3 工程保持未修改，作为已验证的写入路径参考和回退 APK。Phase 7 新建独立
Android 工程：

```text
/root/workspace/misleep-android/
  app/src/main/AndroidManifest.xml
  app/src/main/java/com/misleep/bridge/MainActivity.kt
  app/src/main/java/com/misleep/bridge/health/HealthConnectSleepMapper.kt
  app/src/main/java/com/misleep/bridge/health/HealthConnectSleepWriter.kt
  app/src/main/java/com/misleep/bridge/health/HealthConnectSleepInspector.kt
  app/src/main/java/com/misleep/bridge/integration/IntegrationTestRunner.kt
  app/src/main/java/com/misleep/bridge/integration/ForceReplayDataSource.kt
  app/src/main/assets/mock_sleep_export.json
  app/src/main/assets/mock_sleep_errors.json
  app/libs/misleep-core.jar
  app/libs/gson-2.11.0.jar
  libs/runtime/*.jar
  build-apk.sh
  docs/PHASE7-DEVICE-REPORT.txt
  docs/PHASE7-ERROR-LOG.jsonl
```

依赖完整性：

```text
Phase 6 core.jar SHA-256:
  2b8f4b93e38a8107369c282ebf09aa712c154a801b0ec931b45c29605e82a33f
app/libs/misleep-core.jar SHA-256:
  2b8f4b93e38a8107369c282ebf09aa712c154a801b0ec931b45c29605e82a33f
```

## 2. 统一转换接口

```text
Phase 6 SleepSession
        │
        │  HealthConnectSleepMapper.toHealthConnect(SleepWriteRequest)
        ▼
SleepSessionRecord + Metadata.manualEntry + SleepSessionRecord.Stage
        │
        │  HealthConnectSleepWriter.write()
        ▼
HealthConnectClient.insertRecords()
```

`SleepRecordMapper` 是唯一的 Health Connect 类型转换边界。

阶段映射：

| Phase 6 | Health Connect |
|---|---|
| `SleepStageType.AWAKE` | `STAGE_TYPE_AWAKE` |
| `SleepStageType.LIGHT` | `STAGE_TYPE_LIGHT` |
| `SleepStageType.DEEP` | `STAGE_TYPE_DEEP` |
| `SleepStageType.REM` | `STAGE_TYPE_REM` |

`clientRecordId` 和 `clientRecordVersion` 来自 Phase 6
`IncrementalSyncEngine` 的稳定指纹逻辑。空 `stages` 仍写为空列表，不伪造分期。

`HealthConnectSleepWriter` 沿用 Phase 3 已验证的写入调用：
`SleepSessionRecord`、`Metadata.manualEntry`、`insertRecords`，并在写入前检查
`WRITE_SLEEP`/`READ_SLEEP`。

## 3. 真机测试矩阵

| 项目 | 结果 | 关键证据 |
|---|---|---|
| SDK 可用性 | 通过 | `SDK_AVAILABLE (3)` |
| 权限 | 通过 | `WRITE_SLEEP=true`、`READ_SLEEP=true` |
| 模拟 JSON 解析 | 通过 | 2 sessions，0 parse errors |
| 首次同步 | 通过 | fetched=2，written=2，writeFailed=0 |
| 增量同步（同游标） | 通过 | fetched=0，written=0，final cursor 不变 |
| 强制重放重复检测 | 通过 | fetched=2，written=0，skippedDuplicates=2 |
| 同步状态持久化 | 通过 | 状态记录数 2，版本 `[1, 1]` |
| 回读校验 | 通过 | 2 条记录，origin=`com.misleep.bridge`，阶段数 5/4 |
| 删除 | 通过 | 删除 2 条，删除后计数 0 |
| 错误路径 | 通过 | 2 个解析错误，本地 JSONL 2 行 |
| 总结果 | 通过 | `P7_ALL_OK=true` |

## 4. 完整测试流程

1. App 启动后显示 SDK 和权限状态。
2. 读取 `mock_sleep_export.json`，解析为 2 个 `SleepSession`。
3. 计算稳定 `clientRecordId`：
   - `msb-4f9d6b1134bc52e38b7a47865df16785`
   - `msb-62902c38e48f04fd94fb5c30e0fe55fa`
4. 确认测试前 Health Connect 中这两个 ID 的记录数为 0。
5. 第一次同步：
   - 2 sessions fetched，2 written；
   - `clientRecordVersion=1`；
   - cursor=`2025-03-02T02:00:00Z`。
6. 第二次同步（使用持久化游标）：
   - 1 batch，fetched=0，written=0；
   - 状态记录数仍为 2。
7. 强制重放（忽略游标、重新投递同一批 sessions）：
   - fetched=2，written=0，skippedDuplicates=2；
   - 状态记录仍为 2。
8. 回读：读取 2 条记录，核对会话时间、时区、标题/备注、阶段时间/类型以及
   dataOrigin。读取记录 UID：
   - `57d34df9-2b59-328f-ad64-aa0b09d51d17`（5 个阶段）
   - `1f98653a-a867-3d91-a4b0-969baac25227`（4 个阶段）
9. 删除这 2 条记录，重新读取同一范围，计数为 0。
10. 运行错误 fixture，产生 2 条解析错误，验证 `FileErrorLog` JSONL 写入。
11. 结束后删除主测试同步状态文件，使下一次完整测试可重复执行。

设备生成的完整输出：`docs/PHASE7-DEVICE-REPORT.txt`。

## 5. 构建和集成过程中处理的问题

- 本机 SDK 的 `aapt2` 是 x86_64，不能直接执行；使用 Ubuntu arm64 `aapt`
  配合 API 34 平台 jar 打包 Manifest 和 assets，SDK `d8.jar` 生成 dex，
  SDK `apksigner` 签名。
- D8 生成了 `classes.dex` 和 `classes2.dex`；构建脚本现已同时打入 APK，
  否则运行时会缺少 `kotlinx.coroutines.scheduling.DefaultScheduler`。
- 初次运行时后台线程直接更新 `TextView` 导致
  `CalledFromWrongThreadException`；改为 `runOnUiThread` 后通过。
- Phase 3 的调试 keystore 被复用于相同包名/签名，因此更新安装后 Health
  Connect 权限继续有效；Phase 3 原工程和 APK 均未修改。

## 6. 边界与下一步

- 测试记录全部是 TEST/SYNTHETIC 模拟数据，测试完成后已删除。
- 没有调用小米云 API，没有读取其他应用私有数据库，没有实现后台定时同步。
- 没有假设小米导出格式；`XiaomiExportAdapter` 仍是 Phase 6 核心预留接口。
- 下一步只能在真实小米导出格式被确认后实现小米适配器，并复用当前
  `JsonSleepParser`/`IncrementalSyncEngine`/`SleepWriter` 链路；本阶段暂停。
