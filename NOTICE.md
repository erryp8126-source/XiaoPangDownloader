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
- **yt-dlp**（`2026.12.12`，来源：`https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12`，对应源码：`https://github.com/yt-dlp/yt-dlp/tree/2026.12.12`）：Windows 桌面端通过 `desktop/tools/yt-dlp.exe` 或系统 `PATH` 以独立子进程方式调用。需区分：`yt-dlp` 源码及 PyPI 发行版为 **Unlicense**，而独立 PyInstaller 发行包 `yt-dlp.exe` 因内置 GPLv3+ 等第三方依赖（详见 `desktop/licenses/yt-dlp-THIRD_PARTY_LICENSES.txt`），作为组合作品整体遵循 **GPL-3.0-or-later (GPLv3+)**（见上游 [`README.md#licensing`](https://github.com/yt-dlp/yt-dlp/blob/2026.12.12/README.md#licensing)；若无法从上游项目获取所捆绑第三方组件源码，可依上游说明联系 `maintainers@yt-dlp.org`）。
- **FFmpeg & ffprobe**（`9.1-essentials_build`，**GPL-3.0-or-later**，构建配置含 `--enable-gpl --enable-version3`，来源：`https://github.com/GyanD/codexffmpeg/releases/tag/9.1`，上游源码：`https://ffmpeg.org/`）：Windows 桌面端在便携包 `desktop/tools/` 中包含（运行期优先定位 `tools/ffmpeg.exe` 或系统 `PATH`）。`desktop/scripts/fetch-tools.ps1` 与 `package-portable.ps1` 会校验三项二进制 SHA-256 并随包附带 `LICENSE`、`NOTICE.md`、`README.md` 及 `tools/{yt-dlp-LICENSE.txt,yt-dlp-THIRD_PARTY_LICENSES.txt,GPL-3.0.txt,ffmpeg-LICENSE.txt}`。
- **隐私与签名排除说明**：为保护开发者隐私与构建安全，Android 签名配置（`keystore.properties`、`app/*.jks`）、本机 SDK 路径（`local.properties`）、桌面端 `desktop/tools/*.exe`（及临时复制的 `desktop/tools/*.txt`）与测试日志/下载缓存均已从本公共仓库中排除。
