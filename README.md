# RainCheck · 雨课堂多账号扫码签到工具

[![License GPL-3.0-only](https://img.shields.io/badge/license-GPL--3.0--only-075CC9)](LICENSE)

> **使用前请阅读[免责声明](DISCLAIMER.md)。** RainCheck 是非官方工具，禁止代签或伪造出勤记录。关闭演练模式时，手机扫码可能会为所有已选账号自动提交签到请求。

Android 和 iOS 首次打开时会弹出完整声明。点「同意并继续」后才能进入主页、读取账号和启用自动续期。点「暂不同意」后可重新查看声明。应用在本机保存已同意的声明版本，正文更新后会再次请求确认。

一套脱离官方客户端的多端离线协议研究与并发签到工具：**Android（Jetpack Compose Material 3）**、**iOS（SwiftUI · iOS 26/27 Liquid Glass）** 与 **CLI（JVM）** 三端共用同一份协议定义与测试向量，支持一次扫码并发提交多账号签到、同轮自动去重、持久化历史记录与脱敏诊断报告导出。

```text
                ┌──────────── 课堂二维码（动态码 / 静态码 / 相册图片）────────────┐
                │                                                                 │
   Android（Compose M3 · Liquid Glass）                 iOS（SwiftUI · Liquid Glass）
   CameraX + ZXing · Keystore AES-GCM                  AVFoundation · Keychain Vault
   CLI（JVM 命令行，支持 --profile 热切换）              独立原生 Swift 协议引擎
                │                                                                 │
        core（KMP: Android / JVM 共享）                         同协议、同向量对齐
                └──────────────► protocol/profile.json ◄──────────────────────────┘
                                           │
               ┌───────────────────────────┼───────────────────────────┐
      手机号短信验证码登录             两步核验 + 策略链回退              会话自愈回填
   (Web /pc/login/ + 交互式人机验证)  (qr-code/verify → app/scan → 回退) (Set-Auth / Set-Cookie)
```

---

## 1. 三端功能矩阵

Android 端与 iOS 端已完成核心功能、交互状态机与协议引擎全量对齐：

| 模块 | Android（`androidApp/`） | iOS（`iosApp/`） | CLI（`cli/`） |
|---|---|---|---|
| **界面与导航** | Jetpack Compose M3 + [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（签到 / 账号 / 记录，底栏支持点击和拖动） | SwiftUI iOS 26/27 原生 Liquid Glass（`GlassEffectContainer` + 兼容降级） | JVM 命令行 |
| **签到工作流** | 先选账号后扫码，扫到即自动发起并发签到；支持并发数（1–32）、错峰间隔、单策略重试次数（默认 3，动态码限幅 2）与演练模式 | 与 Android 一致 | `signin --qr` / `--dry-run` / `--concurrency` |
| **连续扫码与图片识别** | CameraX + ZXing Core（无 GMS 依赖）：连续会话扫码、双指/快捷变焦、点击对焦、手电筒、相册图片识码、悬浮状态 HUD、同轮已成功账号自动跳过 | AVFoundation：连续会话扫码、双指/快捷变焦、点击对焦、手电筒、相册图片识码、悬浮状态 HUD、同轮已成功账号自动跳过 | `--qr "@qr.txt"` |
| **账号登录与导入** | 手机号短信验证码登录（Web `/pc/login/` + WebView 腾讯防水墙 / hCaptcha 人工验证）；手动导入/编辑（智能粘贴自动提取 `Bearer` / `sessionid` / `csrftoken`）；单账号验证、**一键验证全部凭据**与**凭据自动续期**（前台激活 + 系统 `JobScheduler` 后台保活 + 账号页开关/间隔/一键续期） | 与 Android 一致（WKWebView 人机验证；`scenePhase` 前台激活 + `BGTaskScheduler` 后台续期 + 账号页开关/间隔/一键续期） | `accounts import`（支持 `--token-stdin` / `RAINCHECK_TOKEN`）、扫码登录与 `renew`（支持 `--force` / `--watch` 守护自动续期） |
| **凭据安全存储** | Android Keystore `AES/GCM/NoPadding` 加密仓库 + 原子替换 + 排除云备份 | iOS Keychain（`AfterFirstUnlockThisDeviceOnly`）+ 文件保护 + 排除 iCloud 备份 | `ReentrantLock` + 原子落盘 + `0600` 权限 |
| **历史与脱敏导出** | 本地持久化最近 200 条签到记录；支持单次 / 当前批次 / 全部历史 3 种脱敏 JSON 报告导出（零明文凭据） | 与 Android 一致（`SignResult.CodingKeys` 永久排除 `refreshedAccount`） | `--json report.json` 脱敏轨迹导出 |

### 一键验证全部账号

在 Android 或 iOS 的「账号」页点击右上角的「验证全部凭据」，即可检查本机所有已保存的会话，包括已停用和未勾选的账号。验证不会改变账号开关或签到选择，关闭自动续期后也可以使用。

按钮显示验证进度，列表逐个更新结果。无凭据的账号会跳过。遇到「网络异常」时会保留原凭据，可稍后重试。显示「需重新登录」时，请重新登录该账号。「立即续期」仍只处理已启用的账号。

---

## 2. 签到协议引擎与安全边界

- **多策略自适应链**：
  1. 动态二维码优先执行实网实证两步核验（`QR_VERIFY_CHECKIN`：`POST /api/v3/lesson/check-in/qr-code/verify` → `checkinVerifiedTicket`），以及官方两步扫码（`APP_SCAN_CHECKIN`：`POST /api/v3/app/scan` → `POST /api/v3/lesson/checkin`），并在触发 `50000 UNAUTHENTICATED` 时自动以 `X-Client: web` + 清理失效 Bearer 重试恢复。
  2. 按需自动回退至 `DYN_TICKET_14` → `DYN_TICKET_5` → `LESSON_DESKTOP` → `LESSON_WEB` → `QR_URL_POST` → `QR_URL_GET`。
- **并发与会话自愈**：账号间并发、账号内串行执行；任意响应携带 `set-auth` / `Authorization` / 有效 `Set-Cookie` 时即时合并到当前会话并安全回写账号池（保留启用态，绝不复活并发期间已删除的账号）。
- **防外泄护栏**：
  - `QR_URL_POST` / `QR_URL_GET` 严格校验 Scheme 与域名白名单，拒绝向任意第三方域发送凭据或吸收其响应头。
  - `CredentialSanitizer` 统一对诊断文本、请求 URL 与导出 JSON 做凭据脱敏，确保外发报告**零明文凭据**。
  - 演练模式（`DRY_RUN`）严格**零网络请求**，仅输出策略渲染轨迹。
- **单一协议事实源**：所有站点、端点、模板与状态关键字收敛于 [`protocol/profile.json`](protocol/profile.json)，通过 [`tools/check_artifacts.py`](tools/check_artifacts.py) 在本地和 CI 中强制校验源码、CLI jar 与 APK 内嵌副本的 SHA-256 逐字节一致。

---

## 3. 目录结构

```text
.
├─ core/                       Kotlin Multiplatform 共享协议引擎（Android / JVM）
│  ├─ src/commonMain           Profile / Template / QrParser / RainCheckApi / PhoneLoginClient / SignInEngine / HistoryModels / CredentialSanitizer
│  └─ src/commonTest           基于真实 profile.json 与 qr_cases.json 的 56 项核心单测
├─ cli/                        JVM 命令行客户端（parse / accounts / login / signin / context / probe）
├─ androidApp/                 Android 客户端（Compose M3 + CameraX + Keystore AES-GCM + 状态对齐单测）
├─ iosApp/                     iOS 客户端（SwiftUI Liquid Glass + 独立 Swift 引擎 + RainCheckTests + project.yml）
├─ protocol/
│  ├─ profile.json             协议单一事实来源
│  └─ vectors/qr_cases.json    跨端共享的二维码解析测试向量
├─ tools/
│  ├─ mock_server.py           零依赖严格本地离线演练服务端
│  ├─ demo.py                  跨平台 6 组全场景端到端验收脚本
│  ├─ check_artifacts.py       协议 SHA-256 / JUnit XML / APK 未签名 / iOS 工程结构校验器
│  └─ verify.ps1               Windows 一键离线全量验收脚本
├─ docs/
│  ├─ PROTOCOL.md              协议事实集、IPA 1.3.6 静态逆向证据与风险披露
│  ├─ ARCHITECTURE.md          分层架构、状态机、安全边界与测试体系
│  └─ BUILD.md                 本地与 CI 构建、测试及重签安装指南
└─ .github/workflows/          android-unsigned.yml（ubuntu-latest）与 ios-unsigned.yml（macos-26）
```

---

## 4. 快速开始与离线验收

所有测试与端到端演练均在本地离线 Mock 服务端运行，不访问真实雨课堂接口。

### 一键全量验收（Windows PowerShell）

```powershell
# 依次执行：协议同步 → Core/CLI/Android 单测（--rerun + JUnit XML 断言）→ CLI 发行包 → 6 组 E2E 演练 → 未签名 APK 校验 → iOS 工程校验 → 工作区卫生检查
powershell -NoProfile -File tools\verify.ps1

# 验收通过并同步更新 dist/RainCheck-1.0.0-unsigned.apk
powershell -NoProfile -File tools\verify.ps1 -UpdateDist
```

### 分步运行单测与演练

```powershell
.\gradlew.bat :core:jvmTest --rerun :cli:test --rerun :androidApp:testDebugUnitTest --rerun --console=plain
.\gradlew.bat :cli:installDist --console=plain
python tools\demo.py
```

### CLI 常用示例

```powershell
$cli = "cli\build\install\cli\bin\cli.bat"

# 推荐通过 stdin 或环境变量 RAINCHECK_TOKEN 导入凭据，避免命令行历史留痕
"<YOUR_TOKEN>" | & $cli accounts import --label 张三 --token-stdin --host www.yuketang.cn

# 解析二维码 / 演练模式（零网络请求）/ 并发签到并导出脱敏报告
& $cli parse "c=abc&t=1763900000&s=sig&v=2"
& $cli signin --qr "@qr.txt" --concurrency 8 --dry-run
& $cli signin --qr "@qr.txt" --concurrency 8 --json report.json

# 自动续期全部到期/超间隔账号（--force 强制续期；--watch 进入守护模式定时保活）
& $cli renew --interval-hours 6 --json renew_report.json
& $cli renew --watch --interval-hours 6 --watch-minutes 60
```

---

## 5. 构建、签名与 CI

仓库与 CI 默认全程产出**未签名包**（不包含任何签名证书或描述文件），真机安装前需自行签名：

### Android（本地 / `ubuntu-latest` CI）

```powershell
# 1) 构建未签名 Release APK
.\gradlew.bat :androidApp:assembleRelease --console=plain
# 输出：androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk

# 2) 验证真未签名（V1 + V2/V3 均为未签名）与内嵌协议 SHA-256 一致
python tools\check_artifacts.py apk-unsigned androidApp\build\outputs\apk\release\androidApp-release-unsigned.apk
python tools\check_artifacts.py profile-sync --root . --apk androidApp\build\outputs\apk\release\androidApp-release-unsigned.apk
```

> **关于安装报错 `-103`（`INSTALL_PARSE_FAILED_NO_CERTIFICATES`）**：Android 禁止直接安装未签名 APK。真机安装前请使用自有密钥或本机调试密钥对齐并签名（详见 [`dist/README.md`](dist/README.md)）：
> ```bash
> zipalign -p -f 4 RainCheck-1.0.0-unsigned.apk RainCheck-aligned.apk
> apksigner sign --ks ~/.android/debug.keystore --ks-key-alias androiddebugkey \
>   --ks-pass pass:android --key-pass pass:android \
>   --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
>   --out RainCheck-1.0.0-signed.apk RainCheck-aligned.apk
> ```

- GitHub Actions 流水线：[`.github/workflows/android-unsigned.yml`](.github/workflows/android-unsigned.yml)

### iOS（macOS / `macos-26` CI）

- 源码与 XcodeGen 工程定义位于 [`iosApp/`](iosApp/)，包含 `RainCheckTests` XCTest 单元测试靶标。
- GitHub Actions 流水线：[`.github/workflows/ios-unsigned.yml`](.github/workflows/ios-unsigned.yml) 运行于 `macos-26`（Xcode 26/27 + iOS 26/27 Liquid Glass SDK），依次执行协议逐字节比对、Simulator 单测、未签名 `.app` 构建、零 `_CodeSignature` 断言并打包 `RainCheck-unsigned.ipa`。
- 真机安装需自行使用开发者证书或重签工具（Xcode / AltStore / TrollStore 等），完整构建步骤见 [`docs/BUILD.md`](docs/BUILD.md)。

---

## 6. 协议溯源与边界说明

详细证据矩阵与已知边界请查阅 [`docs/PROTOCOL.md`](docs/PROTOCOL.md) 与 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)：

- **静态逆向实证（官方 IPA 1.3.6）**：生产站点域名（`www` / `pro` / `changjiang` / `huanghe.yuketang.cn`、`www.xuetangx.com`）、双载体鉴权、`Set-Auth` / `Set-Cookie`、`/api/v3/app/scan`、`/api/v3/lesson/checkin`、`/api/lesson/web_check_in`、`/wxapi/lesson_check_in`、`dynamic_qr_error`、`app://yuketang` 等。
- **Web 端协议适配**：统一使用 Web 请求头（`X-Client: web`、`xtbz: ykt`，学堂在线自动切换为 `xt`，动态同源 `Origin` / `Referer`）；Android 与 iOS 手机号验证码登录均采用 Web PC 端 `/pc/login/send_sms_login_code/` 与 `/pc/login/verify_pwd_login/`，人机验证通过内置 WebView/WKWebView 由用户本人交互完成。
- **尚未覆盖范围**：第一方 RSA 加密字段用途、`wss://<host>/wsapp/` 实时长连接、定位签到接口族（协议模板仅作逆向记录保留，客户端未接入）。

---

## 7. 合规声明

- 本项目面向使用本人账号和自有设备开展的离线协议研究与演练。仓库不含任何真实账号、Cookie、Token 或签名证书，也不内置高校私有化子域名。
- 不提供验证码自动识别、风控绕过或批量注册能力。
- 禁止代签、委托他人代签或伪造出勤记录。使用范围、账号隐私及签到风险详见[免责声明](DISCLAIMER.md)。
- 在法律允许的范围内，作者及贡献者对仅因使用者违规操作或第三方擅自修改、分发软件造成的损失不承担责任。详见[作者免责声明](DISCLAIMER.md#作者免责声明)。

## 8. 开源许可

Copyright © 2026 jamesu4bweems6

RainCheck 按 [GNU 通用公共许可证第 3 版](LICENSE)（`GPL-3.0-only`）发布。你可以使用、研究、修改和再分发本项目。分发受该协议约束的修改版时，请按同一协议许可，保留版权和许可声明，注明修改及日期。分发二进制包时，请按协议第 6 条提供对应的完整源代码。

GitHub Actions 每次构建的摘要中都提供对应提交的源码下载链接。构建方法见[构建指南](docs/BUILD.md)。第三方依赖和素材遵循各自的许可。考勤与账号使用提示不增加开源许可条件。
