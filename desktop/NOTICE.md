# 小庞下载器 Windows 桌面端（`desktop/`）— 许可证与归属声明

本目录（`desktop/`）为「小庞下载器」Windows x64 桌面端源码，与同仓库 `android/` 工程共同按 **AGPL-3.0-or-later** 分发。

## 复用来源与许可证

- **YunX（云析）** — `Copyright (C) 2026 CYQawa and contributors`
  - 原仓库：https://github.com/CYQawa/YunX（及 Studio 基线 `1.9.1.29` / `1.9.1.30`）
  - 许可证：**GNU Affero General Public License v3.0 or later (AGPL-3.0-or-later)**，见同目录 `LICENSE`。
  - 本程序中由 YunX 移植/改写的抖音提取、就绪判定、DOM 容器隔离、`PickImages` 择优、`webPathType` 路由，以及多平台链接识别与小红书 / 微博 / 快手 / Pixiv 图文解析逻辑均保留原始 AGPL-3.0 版权与许可头（位于 `src/XiaoPang.Core/Douyin/*`、`src/XiaoPang.Core/Platforms/*`、`src/XiaoPang.Desktop/Services/DouyinDesktopService.cs` 与 `src/XiaoPang.Desktop/Services/MultiPlatformGalleryService.cs`）。
- **YTDLnis / Studio**
  - 参考其 yt-dlp 格式解析与代理隔离下载设计思路（C# / WPF / WebView2 独立实现）。

## 外部运行时与第三方工具（非本仓库源码产物）

- **Microsoft Edge WebView2 Runtime**：运行时动态调用系统安装组件。
- **yt-dlp.exe**（固定校验版本 `2026.12.06`，**Unlicense**，上游 `https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.06`）：以独立子进程方式调用（定位顺序：`tools/` -> 系统 `PATH`）。
- **ffmpeg.exe & ffprobe.exe**（固定校验版本 `9.1-essentials_build`，**GPL-3.0-or-later**，含 `--enable-gpl --enable-version3`，上游 `https://github.com/GyanD/codexffmpeg/releases/tag/9.1`）：由 `scripts/fetch-tools.ps1` 下载校验并随便携包放于 `tools/`（同步保留 `tools/ffmpeg-LICENSE.txt`；直接运行已发布 `.exe` 时也支持系统 `PATH` 中的 `ffmpeg.exe`）。
