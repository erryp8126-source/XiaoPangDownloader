# 小庞下载器 (XiaoPangDownloader) — 许可证与归属声明

本仓库包含「小庞下载器」Windows 桌面端（`desktop/`）与 Android 端（`android/`）源码，整体遵循 **GNU Affero General Public License v3.0 or later (AGPL-3.0-or-later)**，完整协议文本见根目录 [LICENSE](LICENSE)。

## 开源致谢与源码归属

- **YunX（云析）** — `Copyright (C) 2026 CYQawa and contributors`
  - 原项目：https://github.com/CYQawa/YunX（AGPL-3.0-or-later）
  - Android 端 `android/yunx/` 模块记录于 `android/yunx/UPSTREAM.md`；Windows 桌面端 `desktop/src/` 中移植/改写的多平台图文/实况提取与路由逻辑均保留原始 AGPL-3.0 版权与许可头。
- **YTDLnis** — `Copyright (C) deniscerri and contributors`（GPL-3.0）
  - Android 端 `android/app/` 工程及桌面端 `yt-dlp` 清晰度解析/混流设计参考上游架构，详细变更见 `android/CHANGELOG.md` 与 `desktop/NOTICE.md`。

## 外部运行时与第三方工具（仓库源码中不含大体积二进制）

- **Microsoft Edge WebView2 Runtime**：Windows 桌面端运行时动态调用系统安装组件。
- **yt-dlp**（`2026.12.06`，**Unlicense**，来源：`yt-dlp/yt-dlp` GitHub Releases）：Windows 桌面端通过 `desktop/tools/yt-dlp.exe` 或系统 `PATH` 以独立子进程方式调用。
- **FFmpeg & ffprobe**（`9.1-essentials_build`，**GPL-3.0-or-later**，构建配置含 `--enable-gpl --enable-version3`，来源：`GyanD/codexffmpeg` GitHub Releases）：Windows 桌面端在便携包 `desktop/tools/` 中包含（运行期优先定位 `tools/ffmpeg.exe` 或系统 `PATH`，便携打包脚本通过 `desktop/scripts/fetch-tools.ps1` 下载并校验三者 SHA-256 及保留 `ffmpeg-LICENSE.txt`）。
- **隐私与签名排除说明**：为保护开发者隐私与构建安全，Android 签名配置（`keystore.properties`、`app/*.jks`）、本机 SDK 路径（`local.properties`）、桌面端 `desktop/tools/*.exe` 以及测试日志/下载缓存均已从本公共仓库中排除。
