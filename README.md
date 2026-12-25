# 小庞下载器（XiaoPangDownloader）

轻量好用的多平台图文原图、实况动图与公开视频下载器，包含 **Windows x64 桌面端** 与 **Android 端** 源码。

## 目录结构

- **[desktop/](desktop/)** — Windows x64 桌面端（`v0.5.0`，C# / .NET 8 / WPF / WebView2）
  - **极简轻量布局与视频分段预览**：首页突出粘贴入口、拖入文本/链接与剪贴板轻提示；结果页以最大面积展示画廊/对比预览舞台，含实况动图支持「并排对比 / 仅看动图 / 仅看静图」、一键导出高画质 GIF、「复制原图」到剪贴板、「仅存当前页」及双击全屏滚轮缩放灯箱；公开视频支持自动推荐画质、多视频勾选批量下载、长分轨 25s 分段预览、片段时段截取（`--download-sections` + 时间轴高亮区间联动「导出片段 GIF」）。
  - **多平台图文、X 纯图回退与 Pixiv 动图**：支持 **抖音（WebView2 直连）**、**小红书 / 微博 / 快手**、**Pixiv（含 Ugoira 动图 FFmpeg 合成 MP4）**、**X / Twitter 视频/GIF 及纯图帖高清原图自动回退**、以及 **公开视频（`yt-dlp` 走可配置本机代理）**；30+ 页大图集采用列表虚拟化与主舞台 LRU 内存控制。
  - **引擎保鲜、登录态与高效送链**：自动探测 JS 运行时（`Deno / Node.js / QuickJS`）并透传 `--js-runtimes` 适配新版 YouTube；内置官方 `SHA2-256SUMS` 校验的 `yt-dlp` 一键更新与内置回退；可选导入 Netscape `cookies.txt` 与独立 WebView2 站点登录窗口（随时一键清除）；支持注册当前用户 `xiaopang://` 协议 + 导出油猴送链脚本、局域网手机浏览器配对投送、以及预设目录归档模板（平铺 / 按平台 / 按平台与作者 / 按月份）。
  - **轻量队列、历史防重与持久化**：后台顺序队列（`↓ 记录` 顶栏实时显示进度百分比/页数，后台全部完成后弹原生 Windows 通知点击直达目录）、最近 200 条脱敏历史、链接收藏夹（多链接粘贴/拖入 `.txt` 一键批量入队或存为收藏）、崩溃/重启未完成任务恢复、扩展名保留重名策略（`文件 (1).ext`）；设置持久化至 `data/settings.json`（支持 `XIAOPANG_DATA_DIR` 覆盖）。
- **[android/](android/)** — Android 客户端（`v1.9.1.32`，Kotlin / Jetpack）
  - 集成云析（`yunx`）国内多平台图文/实况解析（含 SSR/Hook 优选选图、动态照片合成）、拾流 `yt-dlp` 多结果卡片列表与全屏滑页预览（直复用已解析格式零二次回源、GIF 自动循环与安全头白名单、动图卡片一键「存为 GIF」）、X 纯图帖高清原图自动回退（FxTwitter / VxTwitter + 全屏缩放看图 + 存后查看/分享）、局域网「发送到电脑小庞」（含首页与系统分享菜单一键直投）、首页多链接粘贴批量入队/收藏弹窗、链接收藏夹、统一重名保留扩展名命名（MediaStore / SAF / `yt-dlp`）、蓝奏云加密文件夹与挑战回退加固、SponsorBlock 仅网络故障单次降级、R8/并发与横屏自适应修复、API 24+ 多密度小庞与主题变体图标支持。

## 平台能力矩阵

| 平台 / 能力 | Windows 桌面端（`desktop/`） | Android 客户端（`android/`） | 默认网络路径 |
| :--- | :---: | :---: | :--- |
| 抖音图文 / 实况动图 | ✅ WebView2 预览对比 + 导出 GIF | ✅ 无头 WebView + Motion Photo 合成 | 直连 |
| 小红书 / 微博 / 快手图文与实况 | ✅ 预览 + 批量勾选保存 | ✅ 云析多平台解析 | 直连 |
| Pixiv 插画 / 漫画 / 动图 Ugoira | ✅ 原图 + Ugoira FFmpeg 合成 MP4/GIF | ✅ 云析原图下载 | 可配本机代理 |
| X / Twitter 视频 / GIF / 纯图帖 | ✅ 视频/多 GIF 预览 + 纯图原图回退 | ✅ 多结果卡片（含存为 GIF）+ 零回源预览 + 纯图原图回退 | 可配本机代理 |
| YouTube / B站 / `yt-dlp` 站点 | ✅ 分段预览 + 片段截取 + JS 运行时 | ✅ 卡片列表 + 选画质 + SponsorBlock 降级 | 可配本机代理 |
| 蓝奏云 / UC / 夸克公开分享 | — | ✅ 云析网盘目录浏览与下载 | 直连 |
| 快捷送链与防过期 | ✅ `xiaopang://` 油猴脚本 / 局域网二维码收链 / `yt-dlp` 自更新 | ✅ 系统分享菜单 / 原生「发送到电脑小庞」/ 引擎管理 | 本机 / 按需代理 |

## 下载与运行（Windows 绿色便携包）

前往本仓库 **[Releases](https://github.com/erryp8126-source/XiaoPangDownloader/releases)** 下载 `XiaoPangDownloader-win-x64-portable.zip`，解压后直接运行 `XiaoPang.Desktop.exe`。

> **Windows 运行依赖**：Windows 10 / 11 x64 + **Microsoft Edge WebView2 Runtime** + **.NET 8 Desktop Runtime (x64)**（便携压缩包内置 `yt-dlp.exe`、`ffmpeg.exe` 与 `ffprobe.exe`）。

---

## 从源码构建、单测与打包

### 1. Windows 桌面端（`desktop/`）

- **前置环境**：**.NET 8 SDK**（若安装于 `%USERPROFILE%\.dotnet` 而未加入全局 `PATH`，需在当前终端先设置 `$env:DOTNET_ROOT="$env:USERPROFILE\.dotnet"; $env:PATH="$env:DOTNET_ROOT;$env:PATH"`；`package-portable.ps1` 已内建自动探测 `%USERPROFILE%\.dotnet` 能力）。
- **外部工具准备（不提交大二进制到仓库）**：
  - `desktop/tools/` 中的大体积二进制已由 `.gitignore` 忽略，首次打包前请运行可信校验下载脚本获取固定版本与全部许可证文本，并校验 SHA-256：
    - `yt-dlp.exe` `2026.12.12`（源码为 **Unlicense**；PyInstaller 独立 `.exe` 含 GPLv3+ 等第三方组件，组合作品为 **GPL-3.0-or-later / GPLv3+**，来源：`yt-dlp/yt-dlp` GitHub Release）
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
