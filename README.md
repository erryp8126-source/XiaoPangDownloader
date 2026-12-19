# 小庞下载器（XiaoPangDownloader）

轻量好用的多平台图文原图、实况动图与公开视频下载器，包含 **Windows x64 桌面端** 与 **Android 端** 源码。

## 目录结构

- **[desktop/](desktop/)** — Windows x64 桌面端（`v0.4.0`，C# / .NET 8 / WPF / WebView2）
  - **极简轻量布局**：首页突出粘贴入口与剪贴板新链接轻提示；结果页以最大面积展示画廊/对比预览舞台，含实况动图支持「并排对比 / 仅看动图 / 仅看静图」与进度控制；普通视频默认自动推荐画质一键下载。
  - **多平台与大图集加固**：支持 **抖音（WebView2 直连解析）**、**小红书 / 微博 / 快手 / Pixiv 图文** 及 **公开视频（yt-dlp 走可配置本机代理）**；30+ 页大图集采用列表虚拟化、`160px` 缩略图、并发限流与主舞台高清图 LRU 缓存控制内存占用。
  - **轻量队列、历史防重与持久化**：后台顺序队列（`↓ 记录`）、最近 200 条脱敏历史记录、链接收藏夹、崩溃/重启未完成任务恢复、扩展名保留重名策略（`文件 (1).ext`）、本地文件防重与一键重下；保存目录、代理地址、静音/视图偏好与窗口尺寸持久化至 `data/settings.json`（支持 `XIAOPANG_DATA_DIR` 环境变量覆盖）。
- **[android/](android/)** — Android 客户端（`v1.9.1.31`，Kotlin / Jetpack）
  - 集成云析（`yunx`）国内多平台图文/实况解析（含 SSR/Hook 优选选图、动态照片合成）、拾流 `yt-dlp` 多结果卡片列表、链接收藏夹、统一重名保留扩展名命名（MediaStore / SAF / `yt-dlp`）、蓝奏云加密文件夹与挑战回退加固、SponsorBlock 仅网络故障单次降级、R8/并发与横屏自适应修复、API 24+ 多密度小庞与主题变体图标支持。

## 下载与运行（Windows 绿色便携包）

前往本仓库 **[Releases](https://github.com/erryp8126-source/XiaoPangDownloader/releases)** 下载 `XiaoPangDownloader-win-x64-portable.zip`，解压后直接运行 `XiaoPang.Desktop.exe`。

> **Windows 运行依赖**：Windows 10 / 11 x64 + **Microsoft Edge WebView2 Runtime** + **.NET 8 Desktop Runtime (x64)**（便携压缩包内置 `yt-dlp.exe`、`ffmpeg.exe` 与 `ffprobe.exe`）。

---

## 从源码构建、单测与打包

### 1. Windows 桌面端（`desktop/`）

- **前置环境**：**.NET 8 SDK**（若安装于 `%USERPROFILE%\.dotnet` 而未加入全局 `PATH`，需在当前终端先设置 `$env:DOTNET_ROOT="$env:USERPROFILE\.dotnet"; $env:PATH="$env:DOTNET_ROOT;$env:PATH"`；`package-portable.ps1` 已内建自动探测 `%USERPROFILE%\.dotnet` 能力）。
- **外部工具准备（不提交大二进制到仓库）**：
  - `desktop/tools/` 中的大体积二进制已由 `.gitignore` 忽略，首次打包前请运行可信校验下载脚本获取固定版本与全部许可证文本，并校验 SHA-256：
    - `yt-dlp.exe` `2026.12.06`（源码为 **Unlicense**；PyInstaller 独立 `.exe` 含 GPLv3+ 等第三方组件，组合作品为 **GPL-3.0-or-later / GPLv3+**，来源：`yt-dlp/yt-dlp` GitHub Release）
    - `ffmpeg.exe` & `ffprobe.exe` `9.1-essentials_build`（**GPL-3.0-or-later**，来源：`GyanD/codexffmpeg` GitHub Release）
  - 运行时直接启动已发布 `.exe` 时，也支持从系统 `PATH` 查找 `yt-dlp.exe` 与 `ffmpeg.exe`；生成便携压缩包时会强制校验三者 SHA-256，并将 `LICENSE`、`README.md`、`NOTICE.md` 与 `tools/{yt-dlp-LICENSE.txt,yt-dlp-THIRD_PARTY_LICENSES.txt,GPL-3.0.txt,ffmpeg-LICENSE.txt}` 一并打包（缺失或校验失败直接中止）。

```powershell
cd desktop

# 1) 准备并校验外部工具（可加 -SourceDir <本地工具目录> 或 XIAOPANG_TOOLS_DIR 复用本地已有二进制）
powershell -ExecutionPolicy Bypass -File .\scripts\fetch-tools.ps1

# 2) 运行单元测试（默认联网还原标准 NuGet；纯离线请先按缓存 restore 后加 --no-restore）
dotnet restore XiaoPangDesktop.sln -p:NuGetAudit=false
dotnet test XiaoPangDesktop.sln -c Release --no-restore

# 3) 生成绿色便携目录与 zip（默认优先本地 NuGet 缓存并允许回退 nuget.org；显式纯离线加 -Offline；内置运行时加 -SelfContained）
powershell -ExecutionPolicy Bypass -File .\scripts\package-portable.ps1
```

- **离线构建说明**：显式传入 `-Offline` 时，`package-portable.ps1` 仅使用 `$env:NUGET_PACKAGES` 或 `%USERPROFILE%\.nuget\packages` 缓存；若缓存缺失所需包会明确失败提示，不再像旧版那样在空缓存下静默阻塞标准 NuGet 恢复。

### 2. Android 客户端（`android/`）

- **前置环境**：**JDK 17**、Android SDK（API 36，由 `ANDROID_HOME` 指定或写在未追踪的 `android/local.properties` 中；当 `ANDROID_HOME` 有效时**无需**手工创建 `local.properties`）。
- **构建与单测（开箱无需正式签名密钥）**：

```powershell
cd android

# Windows（含中文工作区路径下可直接使用默认 Gradle 配置运行单测与 Debug 包）
.\gradlew.bat :link-parser:test :yunx:testDebugUnitTest :app:testGithubDebugUnitTest :app:assembleGithubDebug --no-daemon

# 已有完整 Gradle 缓存时的离线模式
.\gradlew.bat :link-parser:test :yunx:testDebugUnitTest :app:testGithubDebugUnitTest :app:assembleGithubDebug --offline --no-daemon
```

> **Linux / macOS 注意事项**：仓库内 `android/gradlew` 历史索引权限可能为 `100644`，在提交索引调整前（或首次拉取后）可使用 `bash ./gradlew ...` 或先 `chmod +x gradlew` 执行。`:link-parser` 为纯 JVM 模块，对应测试任务为 `:link-parser:test`。

- **Debug vs Release 签名策略**：
  - `debug`（含 `assembleGithubDebug` 与全部单元测试）：自动使用标准 Android Debug keystore，不依赖且不会读取正式签名凭据。
  - `release`（如 `assembleGithubRelease`）：**必须**通过未追踪的 `android/keystore.properties`（字段：`signingConfig.storeFile`、`signingConfig.storePassword`、`signingConfig.keyAlias`、`signingConfig.keyPassword`）或环境变量 `XIAOPANG_SIGNING_STORE_FILE`、`XIAOPANG_SIGNING_STORE_PASSWORD`、`XIAOPANG_SIGNING_KEY_ALIAS`、`XIAOPANG_SIGNING_KEY_PASSWORD` 提供正式签名；缺失或密钥文件不存在时，Gradle 构建会在执行 Release 任务前明确中止报错，**严禁静默用 Debug 密钥签出 Release 包**。

### 3. 持续集成（`.github/workflows/`）

- [.github/workflows/android-ci.yml](.github/workflows/android-ci.yml)：`contents: read` 只读权限，触发 `:link-parser:test`、`:yunx:testDebugUnitTest`、`:app:testGithubDebugUnitTest`、`:app:assembleGithubDebug` 与 DEX 完整性校验（不触及任何 Release 签名 Secrets）。
- [.github/workflows/desktop-ci.yml](.github/workflows/desktop-ci.yml)：`contents: read` 只读权限，触发 `.NET 8` 单测与 `win-x64` 编译发布检查。

## 网络分流与隐私设计

- 国内图文与短链默认按直连请求；公开视频（`yt-dlp`）及 Pixiv 可按「设置」配置本机 HTTP/SOCKS 代理；日志与历史文件自动隐藏 Cookie、token 与敏感查询参数。

## 许可证

遵循 **AGPL-3.0-or-later**（见 [LICENSE](LICENSE) 与 [NOTICE.md](NOTICE.md)）。
