# MiSleep Bridge 0.10.0 — 小米账号授权模块报告

日期：2026-12-20  
设备：Redmi K90 Pro Max，Android 17 / HyperOS OS4.0

## 1. 结论

完成了安全的授权说明页、强制阅读倒计时、风险知情勾选、取消入口，以及
`XiaomiAuthManager` / `XiaomiAuthRepository` / `XiaomiSessionManager` 的分层实现。

**当前版本不能发起真实的小米账号授权。** 原因是：

- 小米账号 OAuth 2.0 授权码模式要求已审批应用的 `client_id`、`redirect_uri`，
  换取 `access_token` 还需要 `client_secret` 和后端回调；
- 小米运动健康数据平台还要求应用在开放平台开通小米账号服务与小米运动健康服务，
  并通过权限审批；
- MiHealthKit 客户端 SDK 同样需要应用注册、AppId/包名/签名配置和服务审批，
  目前公开资料未发现个人开发者可用渠道；
- 本调试包没有上述任何官方凭据，因此不应伪造 OAuth 客户端、模拟登录页或要求
  用户输入账号密码/验证码。

## 2. 官方依据

- [小米账号 OAuth 2.0 授权码模式](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1708)：
  授权请求使用 `client_id`、`redirect_uri`、`response_type=code`、`scope`、`state`；
  换取 Token 使用 `client_id`、`client_secret`、`code`、`grant_type=authorization_code`。
- [小米运动健康服务端接入指南](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2333)：
  访问健康数据平台需小米账号 OAuth Access Token；前置条件是开发者已申请账号服务、
  开通小米运动健康服务并完成权限审批。示例中 `scope_provider=healthkit`；
  睡眠数据 scope 为 `200009`。
- [客户端接入指南](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2332)：
  MiHealthKit 客户端接入需要应用注册、服务开通、AppId/包名/签名配置和用户授权。
- [开发者账号注册标准](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1731)：
  小米应用商店暂不接受个人开发者账号申请；服务接入按组织主体审核。

因此，本模块没有接入任何未公开接口；也没有把账号密码、验证码或 Cookie 发送给
任何服务器。

## 3. 实现结构

### `XiaomiAuthConfig`

读取 `res/values/xiaomi_auth.xml` 中默认留空的配置项：

- `xiaomi_oauth_client_id`
- `xiaomi_oauth_redirect_uri`
- `xiaomi_oauth_scope`
- `xiaomi_oauth_token_exchange_url`
- `xiaomi_healthkit_app_id`

当前均未配置。`client_secret` 不在 APK 中，也不允许写入客户端资源。

### `XiaomiAuthRepository`

- 计算授权可用性，报告 OAuth 客户端/回调/scope/兑换后端/HealthKit AppId 的配置状态；
- 只有 `client_id`、`redirect_uri`、`scope` 都配置后，才会构造官方
  `https://account.xiaomi.com/oauth2/authorize` URL；
- 将网络超时、IO 失败归类为 `Timeout` / `NetworkFailure`，供未来 OAuth 实现使用；
- 当前未实现授权码换 Token，因为该步骤必须使用服务端保管的 `client_secret`。

### `XiaomiSessionManager`

- 只保存 `UNAUTHENTICATED` / `AUTHORIZING` / `AUTHORIZED` / `EXPIRED` 会话状态、
  过期时间和更新时间；
- 不保存 access_token、refresh_token、openId、账号密码或验证码；
- 当前没有真实授权，因此状态始终是未授权。

### `XiaomiAuthManager`

- 给 UI 提供 `availability()`、`currentSession()` 和 `requestAuthorization()`；
- 未配置官方客户端时返回 `InterfaceUnavailable`；
- 不打开 WebView 登录页，不要求输入账号密码，不读取 Cookie，也不调用私有接口。

### `XiaomiAuthActivity`

入口：**首页 → 小米账号授权**，或 **设置 → 账号授权 → 小米账号授权说明**。

页面包含：

1. 授权目的；
2. 可能涉及的账号身份信息与健康数据；
3. 数据用途、存储位置和潜在风险；
4. 非官方声明（不是小米官方应用，未获认证或合作授权）；
5. 当前官方授权方式和可用性说明；
6. 5 秒强制阅读倒计时；
7. 倒计时结束后才可手动勾选的风险确认；
8. 取消入口（顶部返回和底部取消按钮）；
9. 官方 OAuth 文档链接。

页面没有账号/密码/验证码输入框。

## 4. 强制阅读机制

- 倒计时使用 `SystemClock.elapsedRealtime()` 作为基准，Activity 重建时保存 deadline；
- 倒计时期间风险确认复选框禁用、未勾选，确认按钮禁用；
- 倒计时结束只解除复选框禁用，不自动勾选；
- 只有复选框由用户手动勾选后，确认按钮才可点击；
- 点击确认后，当前版本会明确弹出“当前无法发起小米账号授权”的说明，不会跳转
  伪造登录页，也不会访问账号或健康数据；
- 取消按钮始终可用。

## 5. 真机测试结果

安装：`com.misleep.bridge` 0.10.0-debug（versionCode 12），保留原有 42/42
Health Connect 权限和解包数据。

已验证：

- 从设置页打开“小米账号授权说明”；
- 打开后立即看到“4 秒后可进行风险确认”，复选框标记为“不可用”，确认按钮为
  “不可用”；
- 等待 5 秒后显示“倒计时已结束……”，复选框变为可勾选但仍为空，确认按钮仍不可用；
- 手动勾选后，确认按钮变为可用；
- 点击确认后弹出“当前无法发起小米账号授权”，显示缺少已审批 OAuth 客户端的原因；
- 点击“取消授权”返回设置页，未访问任何小米账号或健康数据；
- 安装后运行全部健康数据 TEST 同步仍成功：写入 21、跳过 21、耗时 414 ms；
- 设置页仍显示 Health Connect 权限 42/42 已授权。

未验证/不可验证：

- 真实小米 OAuth 授权码回调和 Token 兑换；
- 真实健康数据读取；
- 真实账号撤销授权。

## 6. 异常处理

定义了并可由 UI 显示的错误：

- `UserCancelled`：用户取消；
- `NetworkFailure`：网络连接失败；
- `Timeout`：授权超时；
- `AuthorizationFailed`：授权失败；
- `SessionExpired`：会话过期；
- `InterfaceUnavailable`：授权接口不可用。

当前没有真实网络请求，实际会触发的是 `InterfaceUnavailable`。网络失败、超时等
路径已为后续接入官方 OAuth 准备，但没有伪造网络请求或伪造测试结果。

## 7. 对现有功能的影响

- 未修改 `HealthConnectSleepWriter`、`HealthConnectAllHealthWriter`、
  `SleepWriter`、Phase 6 `core.jar` 或加密导入解析逻辑；
- 原有 Health Connect 全部健康数据 TEST 同步仍通过；
- 原有 42/42 权限和已解包数据保留；
- 新增页面与入口不改变同步、导入、清理和历史逻辑。

## 8. 无法实现的功能及原因

- 无法完成个人开发者的真实小米账号授权：缺少已审批的 OAuth client_id /
  redirect_uri / 后端 Token 兑换服务和 HealthKit 服务权限；
- 无法在客户端安全保存或换取 Token：官方 Token 兑换要求 `client_secret`，
  必须由受控服务端完成，不能放进 APK；
- 无法读取真实小米健康数据：需要上述授权和服务审批，当前只能使用官方导出 ZIP
  本地导入；
- 未实现“登录页面”或账号密码/验证码收集，这是安全约束要求的主动排除。

## 9. 文件清单

新增：

- `app/src/main/java/com/misleep/bridge/auth/XiaomiAuthModels.kt`
- `app/src/main/java/com/misleep/bridge/auth/XiaomiAuthConfig.kt`
- `app/src/main/java/com/misleep/bridge/auth/XiaomiAuthRepository.kt`
- `app/src/main/java/com/misleep/bridge/auth/XiaomiSessionManager.kt`
- `app/src/main/java/com/misleep/bridge/auth/XiaomiAuthManager.kt`
- `app/src/main/java/com/misleep/bridge/XiaomiAuthActivity.kt`
- `app/src/main/res/values/xiaomi_auth.xml`
- `docs/PHASE10-XIAOMI-AUTH-REPORT.md`

修改：

- `app/src/main/AndroidManifest.xml`（版本号、注册 XiaomiAuthActivity）
- `app/src/main/java/com/misleep/bridge/MainActivity.kt`（首页/设置入口）
- `build-apk.sh`（0.10.0 输出）
- `README.md`

未修改：

- 现有 Health Connect 写入/读取/清理逻辑
- Phase 6 core
- 加密 ZIP 解包与 CSV 解析逻辑
