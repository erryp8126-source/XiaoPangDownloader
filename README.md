# 小庞下载器（XiaoPangDownloader）

轻量好用的多平台图文原图、实况动图与公开视频下载器，包含 **Windows x64 桌面端** 与 **Android 端** 源码。

## 目录结构

- **[desktop/](desktop/)** — Windows x64 桌面端（`v0.3.0`，C# / .NET 8 / WPF / WebView2）
  - **极简轻量布局**：首页突出粘贴入口与剪贴板新链接轻提示；结果页以最大面积展示画廊/对比预览舞台，含实况动图支持「并排对比 / 仅看动图 / 仅看静图」与进度控制；普通视频默认自动推荐画质一键下载。
  - **多平台与大图集加固**：支持 **抖音（WebView2 直连解析）**、**小红书 / 微博 / 快手 / Pixiv 图文** 及 **公开视频（yt-dlp 走可配置本机代理）**；30+ 页大图集采用列表虚拟化、`160px` 缩略图、并发限流与主舞台高清图 LRU 缓存控制内存占用。
  - **轻量队列、历史防重与持久化**：后台顺序队列（`↓ 记录`）、最近 200 条脱敏历史记录、链接收藏夹、崩溃/重启未完成任务恢复、扩展名保留重名策略（`文件 (1).ext`）、本地文件防重与一键重下；保存目录、代理地址、静音/视图偏好与窗口尺寸持久化至 `data/settings.json`，支持设置页一键创建桌面快捷方式。
- **[android/](android/)** — Android 客户端（`v1.9.1.30`，Kotlin / Jetpack）
  - 集成云析（`yunx`）国内多平台图文/实况解析（含 SSR/Hook 优选选图、动态照片合成）、拾流 `yt-dlp` 多结果卡片列表、链接收藏夹、统一重名保留扩展名命名（MediaStore / SAF / `yt-dlp`）、蓝奏云加密文件夹与挑战回退加固、SponsorBlock 仅网络故障单次降级、R8/并发与异步刷新修复及定制版「小金龙」品牌图标。

## 下载与运行（Windows 绿色便携包）

前往本仓库 **[Releases](https://github.com/erryp8126-source/XiaoPangDownloader/releases)** 下载最新 `XiaoPangDownloader-win-x64-portable.zip`，解压后直接运行 `XiaoPang.Desktop.exe`。

> **Windows 运行依赖**：Windows 10 / 11 x64 + **Microsoft Edge WebView2 Runtime** + **.NET 8 Desktop Runtime (x64)**（便携压缩包已内置 `yt-dlp.exe` 与 `ffmpeg.exe`）。

### 从源码构建与打包

```powershell
# 单元测试与 Release 构建（desktop/）
cd desktop
dotnet test XiaoPangDesktop.sln
powershell -ExecutionPolicy Bypass -File .\scripts\package-portable.ps1
```

- 如需构建 Android APK，请在 `android/` 自行配置 `local.properties` 与签名后运行 `./gradlew assembleRelease`。

## 网络分流与隐私设计

- 国内图文与短链默认按直连请求；公开视频（`yt-dlp`）及 Pixiv 可按「设置」配置本机 HTTP/SOCKS 代理；日志与历史文件自动隐藏 Cookie、token 与敏感查询参数。

## 许可证

遵循 **AGPL-3.0-or-later**（见 [LICENSE](LICENSE) 与 [NOTICE.md](NOTICE.md)）。
