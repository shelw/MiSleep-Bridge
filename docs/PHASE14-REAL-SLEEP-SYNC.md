# Phase 14 — Real Xiaomi Sleep → Health Connect

## Status

代码已接入真实小米云端 sleep 接口，**未执行真实写入**。  
同步必须由用户在 XiaomiLoginActivity 中先完成扫码、授权验证、只读接口验证，再手动点击并确认“同步真实睡眠到 Health Connect”。

## Data path

1. `CookieSessionManager` 读取 Android Keystore 加密的独立会话。
2. `XiaomiPassportClient.validateSession()` 重新验证会话，并写回轮换后的 `passToken`/cookie header。
3. `XiaomiCloudSleepDataSource` 请求 `hlth.io.mi.com` 的 `sleep` by-time 接口，跟随 `next_key` 分页。
4. `XiaomiCloudSleepParser` 将 `segment_details[]` / `items[]` 转成核心 `SleepSession`。
5. `IncrementalSyncEngine` 做现有校验、内容指纹去重、状态保存和写入。
6. `HealthConnectSleepOverlapGuard` 只读检查已有 Health Connect 睡眠；其他应用已覆盖超过 50% 的会话跳过写入。
7. 原有 `HealthConnectSleepWriter` 完成写入；没有修改 writer。

## Parser rules

- state 2/3/4/5 → DEEP / LIGHT / REM / AWAKE；
- state 6 和未知 state 丢弃，不猜测；
- 超出会话边界的 stage 丢弃；重叠 stage 丢弃，避免写入非法阶段；
- `timezone` 按 15 分钟单位换算；缺失时回退设备时区，不默认 UTC；
- `hlth.gen_*` / `xiaomisports_app` 手机流在重叠时优先让位于可穿戴记录；
- 只处理 `sleep` key；初始窗口最近 30 天，后续增量游标使用 ISO 时间并重叠回看 2 天。

## Safety boundaries

- 只访问既有 allowlist：`account.xiaomi.com`、`sts-hlth.io.mi.com`、`hlth.io.mi.com`；
- 不输出 Cookie、passToken、ssecurity 或原始睡眠值到日志；
- 不新增 Health Connect 权限；仍使用已有 READ_SLEEP / WRITE_SLEEP；
- 不删除或覆盖其他应用的 Health Connect 睡眠记录；
- 手动同步按钮必须显式确认；没有后台自动同步；
- 真实写入、安装或真机启动仍未执行，等待用户确认。

## Files

- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiSleepApiModels.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiCloudSleepParser.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiCloudSleepDataSource.kt`
- `app/src/main/java/com/misleep/bridge/health/HealthConnectSleepOverlapGuard.kt`
- `app/src/main/java/com/misleep/bridge/integration/XiaomiSleepSyncRunner.kt`
- `app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiPassportClient.kt`（新增 `fetchSleepPage`）
- `app/src/main/java/com/misleep/bridge/XiaomiLoginActivity.kt`（新增显式同步确认与结果展示）

## Not yet done

- 真实账号的 sleep 拉取与写入验证；
- 真实 Health Connect 跨来源重叠样本验证；
- 后台自动同步与 WorkManager/JobScheduler；
- APK 重新构建、安装与真机 UI 验证（本轮未执行）。
