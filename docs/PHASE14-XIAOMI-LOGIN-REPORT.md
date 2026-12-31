# MiSleep Bridge 0.14.0 — 独立小米账号登录与 Cookie 接入验证报告

日期：2026-12-25  
基线：`0.13.3-debug`（versionCode 16）  
目标版本：`0.14.0-debug`（versionCode 17）  
包名：`com.misleep.bridge`  
状态：**完成静态实现与构建；未安装 APK，未登录真实账号，未验证真实睡眠接口。**

## 1. 结论先行

本次没有绕过小米账号安全流程，也没有使用 WebView、密码输入、验证码拦截、
其他 App 的 Cookie 或已退出登录的 MiHealthKit 通道。实现路径是：

1. 强制阅读 5 秒 + 手动勾选风险确认；
2. 用户使用小米运动健康 / 小米账号 App 扫描本 App 获取的二维码，
   在官方 App 内完成账号确认；
3. 本 App 保存会话（`userId`、`passToken`、健康侧 Cookie）到 Android Keystore
   保护的加密存储；
4. 用户另行点击“验证授权”，用 `serviceLogin` 换取短期 `ssecurity`；
5. 用户另行点击“验证睡眠接口”，只读请求最近 72 小时 `sleep` 一页数据，
   只显示数量、字段名和时间范围；
6. **不实现自动同步，不写入 Health Connect，不展示原始睡眠值。**

**没有官方 OAuth 客户端时，Custom Tabs / 系统浏览器不能把 HttpOnly Cookie
交回本 App；因此本版本没有把浏览器 OAuth 作为可用登录方式。**
小米开放平台 OAuth 需要已审批的 `client_id` 与服务端 `client_secret`，
当前项目没有这两项资质。二维码登录也不是小米公开文档承诺的第三方 API；
它是独立会话探索，随时可能变化，界面会明确提示。

**不能宣称 Cookie 绝对安全，也不能宣称睡眠接口已经可用。**
本次没有在真实账号上验证登录、授权和睡眠接口；本阶段停在“用户自行验证”
的边界，自动同步未实现。

## 2. 登录方式及授权流程

### 2.1 为什么不是 Custom Tabs / WebView

- Custom Tabs / 系统浏览器：`passToken` 是 `account.xiaomi.com` 的 HttpOnly
  Cookie，浏览器进程不会把它返回给调用方 App；在没有已审批 OAuth client
  的情况下，没有合法的 code exchange 回调可用。
- WebView：小米没有明确支持本用途的嵌入式登录，且本任务明确要求不要注入 JS、
  拦截密码/验证码或复制凭证，因此没有引入 WebView。
- 因此使用**小米账号二维码授权**：二维码由 `account.xiaomi.com` 生成，
  用户必须在小米官方 App 内确认；本 App 没有密码/验证码输入框。

### 2.2 流程

1. 设置 → 账号授权 → **小米账号独立登录**。
2. 首次进入必须阅读警告并等待真实 5 秒倒计时；复选框禁用且不自动勾选。
3. 倒计时结束后勾选风险确认，“继续登录”才启用；取消随时可用。
4. 从 `https://account.xiaomi.com/longPolling/loginUrl` 获取二维码，
   下载二维码图片并在本机显示；只轮询返回的小米账号域名 `lp` 地址。
5. 手机上的小米 App 扫码确认后，获得 `userId` 和 `passToken`，
   立即保存到加密存储；**此时只代表登录成功，不代表授权或睡眠接口可用。**
6. 点击“验证授权”：向 `account.xiaomi.com/pass/serviceLogin?_json=true&sid=miothealth`
   发送 Cookie，获取 `ssecurity`、轮换后的 `passToken`、短期 Cookie；
   将新 `passToken` 与 Cookie 更新到加密存储。
7. 点击“验证睡眠接口”：经第二次确认后，只读请求
   `https://hlth.io.mi.com/app/v1/data/get_fitness_data_by_time`，
   key 为 `sleep`，时间范围最近 72 小时，只展示数量/字段/时间范围。
8. 退出登录清除本机密文和 Keystore key；不声称已撤销小米服务端会话。

## 3. Cookie 管理机制

实现：`com.misleep.bridge.xiaomilogin.CookieSessionManager`

存储字段（`XiaomiCookieSession`）：

- `userId`：只显示尾号；
- `passToken`：小米 passport 长期 Cookie，等同敏感登录凭证；
- `cookieHeader`（可为空）：验证后用于健康接口的短期 Cookie；
- `createdAtEpochSec`、`lastValidatedEpochSec`、`expiresAtEpochSec`；
- `expired`、`source`。

安全措施：

- Android Keystore 内生成不可导出的 AES-256-GCM key；
- SharedPreferences 仅保存 `Base64(iv).Base64(ciphertext)`；
- Keystore 不可用时不降级明文，保存失败；
- 不输出 Cookie、`passToken`、`ssecurity` 到日志或界面；
- `toString()` 对会话和 AccountSession 脱敏；
- 所有请求使用 HTTPS，显式 `Proxy.NO_PROXY`；
- 域名白名单：
  - `account.xiaomi.com` 及 `*.account.xiaomi.com`；
  - `sts-hlth.io.mi.com`；
  - `hlth.io.mi.com`；
- 非白名单、非 HTTPS、非预期重定向会拒绝，且不会携带 Cookie 访问；
- 本地“30 天未验证”视为需要重新验证；HTTP 401/403、业务码 401/403/
  -6/-10001/70016 会标记会话可能过期；
- 用户可以清除本机凭证；没有实现小米服务端 logout（没有已验证的官方
  logout 接口，因此明确说明需在小米账号安全设置中撤销服务端会话）。

## 4. 睡眠接口可行性

### 4.1 公开依据

只使用已公开的第三方实现作为协议研究参考，不把这些项目宣称支持中国区
等同于本 App 已验证：

- [Better Mi Fitness Sync](https://github.com/ilyasaftr/better-mi-fitness-sync):
  `MiDirectApi` 使用 `/app/v1/data/get_fitness_data_by_time`，
  数据经 `ssecurity`/nonce/RC4 签名请求，响应解密后读取 `result.data_list`；
- [Xiaomi Health Connect Bridge](https://github.com/OhiyoX/xiaomi-health-connect-bridge):
  使用相同的 `miothealth` sid、`get_fitness_data_by_time` 路径、
  `hlth.io.mi.com` 主机和 `passToken` 会话；
- `miothealth` 登录 sid 与 `callback=https://sts-hlth.io.mi.com/healthapp/sts`
  来自上述公开实现。

### 4.2 本次探测范围

`XiaomiPassportClient.probeSleep` 只请求：

```json
{
  "key": "sleep",
  "start_time": "<now-72h seconds>",
  "end_time": "<now seconds>",
  "reverse": true
}
```

只取第一页，读取 `result.data_list`、`has_more`、`next_key`，
并向界面展示记录数、字段名、最小/最大时间；不展示、不保存、不写入原始值。

### 4.3 结果

**真实账号结果：尚未验证。**

本阶段没有登录真实账号（也没有要求用户提供密码、验证码或 Cookie）。
因此无法确认：

- `sleep` 在当前账号/地区是否返回有效记录；
- 当前 User-Agent 和协议是否仍被接口接受；
- 分页、增量、限流和账号风控的实际表现；
- 接口返回字段是否与第三方项目当前版本一致。

在未验证前不得对外宣称“睡眠接口可用”，也不得把模拟数据当作真实同步。
验证入口保留给用户自行完成。

## 5. 数据字段映射（候选）

以下为公开项目和既有 0.13.3 解析器中已有证据支持、但尚未在本账号上复核的
字段映射，供后续验证：

| 接口/导出字段 | 预期含义 | 后续映射 |
|---|---|---|
| `bedtime` | 睡眠开始 Unix 秒 | `Instant` 开始时间 |
| `wake_up_time` / `device_wake_up_time` | 醒来 Unix 秒 | `Instant` 结束时间 |
| `timezone` | 15 分钟为一单位的时区 | `ZoneOffset` |
| `sleep_deep_duration` | 深睡分钟 | `SleepStageType.DEEP` |
| `sleep_light_duration` | 浅睡分钟 | `SleepStageType.LIGHT` |
| `sleep_rem_duration` | REM 分钟 | `SleepStageType.REM` |
| `sleep_awake_duration` | 清醒分钟 | `SleepStageType.AWAKE` |
| `avg_hr` / `avg_hrv` | 平均心率 / HRV | 仅保留原值，暂不写 HC |
| `segment_details[]` | 多段睡眠的包裹 | 逐段解析，不做顶层猜测 |
| `items[].state` | 阶段枚举 | 2/3/4/5 → 深/浅/REM/清醒；6/未知不猜 |
| `sid` | 来源流 | 区分手表设备流与 `hlth.gen_*` 手机推断流 |
| `UpdateTime` | 记录更新时间 | 修订/去重依据之一 |

### 去重和同步未实现说明

本次没有实现自动同步。现有 0.13.3 的“镜像优先过滤 + 睡眠重叠去重”
继续用于本地 ZIP 展示；如果后续进入自动同步，必须继续保留：

- 同一天有非 `hlth.gen_*` 手表流时不叠加镜像流；
- 同晚重叠 >50% 的会话只保留更完整/更长的一条；
- 不把电话推断睡眠伪装成手表完整睡眠；
- 不修改 0.13.3 的 Health Connect 写入器。

## 6. 修改文件清单

新增：

```text
app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiCookieSession.kt
app/src/main/java/com/misleep/bridge/xiaomilogin/CookieSessionManager.kt
app/src/main/java/com/misleep/bridge/xiaomilogin/XiaomiPassportClient.kt
app/src/main/java/com/misleep/bridge/XiaomiLoginActivity.kt
docs/PHASE14-XIAOMI-LOGIN-REPORT.md
```

修改：

```text
app/src/main/AndroidManifest.xml   # versionCode 17 / 0.14.0；INTERNET；注册登录页
app/src/main/java/com/misleep/bridge/MainActivity.kt   # 设置→账号授权新增登录入口
build-apk.sh   # 输出 0.14.0
README.md
```

未修改：

```text
HealthConnectSleepWriter / HealthConnectAllHealthWriter / SleepWriter
Phase 6 core.jar
小米加密 ZIP 导入与解析
XiaomiAuthActivity（官方 OAuth 说明页）
0.13.3 的 7 天详情与数据中心业务逻辑
```

## 7. 测试结果

- 全项目 `kotlinc` 静态编译：**通过**（202 个 class 文件）。
- APK 资源、Manifest、d8、v2/v3 签名：**构建通过**。
- 无账号二维码端点验证：使用 `XiaomiPassportClient.fetchQr()` 在开发环境
  实际请求公开端点，返回 `qrHost=account.xiaomi.com`、
  `pollHost=c3.lp.account.xiaomi.com`、均为 HTTPS、timeout=300 秒，
  二维码图片可下载（测试时 14,801 字节）。**未扫码、未登录、未换取会话。**
- 真实登录、`serviceLogin`、睡眠接口、Cookie 持久化、Keystore 解密和 UI 行为：
  **未执行**（需用户主动扫码和明确同意）。
- 没有在手机上安装 0.14.0，没有进行设备 UI 测试，没有操作真实账号。

## 8. APK 构建结果

- 文件：`build/MiSleepBridge-0.14.0-debug.apk`
- 手机存储副本：`/sdcard/Download/DSH-Go/MiSleepBridge-0.14.0-debug.apk`
- versionCode：`17`
- versionName：`0.14.0-debug`
- SHA-256：`941b74eb09defb5f4d15c99189f3cb05aa9f2fdafd5a52d65447beec333e513c`
- 新增权限：仅 `android.permission.INTERNET`；Health Connect 权限仍为 42 项。
- **未安装**，当前手机仍保留 0.13.3。

## 9. 已知限制

1. 二维码登录依赖非公开/非承诺接口，可能变化；不是官方 OAuth。
2. 睡眠接口尚未在真实账号上验证，不能据此进入自动同步。
3. `ssecurity` 在内存中保留，退出活动页面即丢；重新进入需再次验证授权。
4. 没有服务端 logout 接口；清除本机凭证不等于服务端会话撤销。
5. Custom Tabs/浏览器 OAuth 需要审批客户端，本版本不可用。
6. 没有进行真机 UI/键盘/二维码解码/Keystore 运行测试；均标记待用户验证。
7. 若接下来的真实测试返回异常，应先停在可行性报告，不把接口探测结果
   直接写入 Health Connect。
