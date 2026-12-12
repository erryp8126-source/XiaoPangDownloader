# 小庞下载器 Windows 桌面原型 — 许可证与归属声明

本目录（`XiaoPangDesktop`）为独立开发的 Windows x64 桌面可行性原型，与同工作区的 Android 工程目录保持隔离。

## 复用来源与许可证

- **YunX（云析）** — `Copyright (C) 2026 CYQawa and contributors`
  - 原仓库：https://github.com/CYQawa/YunX（及 Studio 基线 `1.9.1.29`）
  - 许可证：**GNU Affero General Public License v3.0 or later (AGPL-3.0-or-later)**，见同目录 `LICENSE`。
  - 本程序中由 YunX 移植/改写的抖音提取、就绪判定、DOM 容器隔离、`PickImages` 择优、`webPathType` 路由，以及多平台链接识别与小红书 / 微博 / 快手 / Pixiv 图文解析逻辑均保留原始 AGPL-3.0 版权与许可头（位于 `src/XiaoPang.Core/Douyin/*`、`src/XiaoPang.Core/Platforms/*`、`src/XiaoPang.Desktop/Services/DouyinDesktopService.cs` 与 `src/XiaoPang.Desktop/Services/MultiPlatformGalleryService.cs`）。
- **YTDLnis / Studio**
  - 本原型参考其 yt-dlp 格式解析与代理隔离下载设计思路（C# / WPF / WebView2 独立实现）。

## 外部运行时与第三方工具（非本仓库源码产物）

- **Microsoft Edge WebView2 Runtime**：运行时动态调用系统安装组件。
- **yt-dlp**（Unlicense）与 **FFmpeg**（LGPL/GPL）：运行时通过 `tools/` 目录或系统 `PATH` 以独立子进程方式调用。
