# 小庞下载器 Windows x64 桌面端（`desktop/`）

独立 .NET 8 WPF 桌面客户端（基于 C# / .NET 8 / WPF / WebView2），与 `android/` 工程共同维护在同一仓库中。

## 0.5.3 更新要点

- **图集保存方式、背景音乐与 `audio/` 防护加固**：支持图集/混合内容「静图 / 实况 / 视频」三选一保存、结果页背景音乐卡片与下载取消协调、真实音频容器魔数/ISO-BMFF 轨道核验与跨平台 `audio/` 拦截；修补切页/关闭窗口未取消在途背景音乐、HTTP 超时静默吞错、CTS 提前释放竞态、`//` 协议相对音乐链接与数字字符串时长兼容、空壳 `#RENDER_DATA` 回退 Pace RSC、Pixiv Ugoira 合成校验与原子发布，以及 Windows 保留设备名/非法文件名防护。

## 0.5.0 视频预览与多视频下载

粘贴视频链接后，点击封面开始播放。右侧清晰度选项采用简洁展示（如 `1080p · MP4 · 约 24 MB`），编码、格式 ID 与混流方式收纳于「更多信息」与悬浮提示中；预览清晰度与下载选择相互独立。多视频作品列表展示按需限并发缩略图、时长、所选格式与大小，清晰区分「当前播放」与「勾选下载」状态：未勾选时主按钮下载当前视频；勾选任意条目后主按钮切换为「下载已选 N 项」，同时提供「仅下载当前视频」次要入口。

- 按 `F` 切换全屏，按 `M` 静音，左右键跳转 5 秒，`Esc` 退出全屏或取消缓冲。GIF / 明确识别的动图视频预览默认自动循环（可随时点击播放条「循环」关闭），普通视频默认不循环。
- **原生直播放与长分轨分段预览**：有兼容单流 MP4 时保持原生直播放；音视频分轨且已知时长超过 35 秒时，自动启用按需分段加载（每段约 25 秒、沿用同一代理、支持完整时间轴跳转至中后段并后台预取下一段衔接，单会话磁盘缓存上限 160 MB / 最多保留 4 段，切换、取消或退出时自动终止子进程并清理临时目录，不下载整部长片）。
- **降级边界**：音视频分轨但站点未返回总时长时，明确降级为「未知总时长，仅预览前 60 秒」；HLS、WebM 等非原生流沿用旧兼容缓冲模式（受 160 MB、30 分钟时长与 90 秒超时限制）。预览失败或下载失败时按 `DownloadFeedback` 分类提供可点击下一步（重试、检查代理、重新解析、检查工具、更换目录）与脱敏详情；直连任务绝不提示检查代理。
- **引擎保鲜、登录与快捷工具**：
  - 自动探测 `Deno / Node.js / QuickJS` 并透传 `--js-runtimes` 适配 YouTube 新版 EJS 挑战；设置页内置 `yt-dlp` 稳定版/每夜版一键更新（严格校验受信任 GitHub HTTPS 域名与官方 `SHA2-256SUMS` 后原子替换至用户数据目录，并支持随时恢复内置版）。
  - 支持导入 Netscape `cookies.txt`（绝不写入日志）及内置 WebView2 站点登录窗口（共享独立用户目录，可按站点或一键清除全部登录态）。
  - 支持 FFmpeg 两遍调色板导出高画质标准 `GIF89a`（抖音实况动图与视频片段）、视频时间段截取（`--download-sections` + 起点/终点快捷拾取）、多链接粘贴/拖入 `.txt` 一键批量入队或存入收藏夹、X 纯图帖高清原图自动回退、Pixiv Ugoira 动图 FFmpeg 合成 MP4、4 种目录归档模板、注册当前用户 `xiaopang://` 协议与油猴送链脚本导出，以及默认关闭的局域网配对收链服务（设置页本地离网生成二维码，支持手机扫码/Android 客户端直投链接到电脑）。
- 视频预览、缩略图与下载沿用同一代理设置。账号限制、站点验证或媒体链接过期可能导致预览失败，仍可直接尝试下载。

## 运行条件

1. Windows 10 / 11 x64 + **Microsoft Edge WebView2 Runtime** + **.NET 8 Desktop Runtime (x64)**（默认便携包为轻量 `framework-dependent` 绿色目录；传入 `-SelfContained` 可打出内置 .NET 8 运行时的独立包）。
2. 外部子进程工具：`yt-dlp.exe`（`2026.12.12`，源码 **Unlicense**，PyInstaller 独立发行包组合作品 **GPL-3.0-or-later / GPLv3+**）、`ffmpeg.exe` 与 `ffprobe.exe`（`9.1-essentials_build`，**GPL-3.0-or-later**）。详情见 [desktop/NOTICE.md](NOTICE.md) 与 `desktop/licenses/`。
   - 直接运行已发布 `XiaoPang.Desktop.exe` 时，支持放置于程序旁 `tools/` 目录或配置系统 `PATH`（`ffprobe.exe` 为可选诊断/打包校验组件）。
   - 构建便携发布包时，必须先将三个工具置于 `desktop/tools/`（或通过 `-ToolsDir` 指定目录），脚本会同步校验并打包 `LICENSE`、`README.md`、`NOTICE.md` 及 `tools/{yt-dlp-LICENSE.txt,yt-dlp-THIRD_PARTY_LICENSES.txt,GPL-3.0.txt,ffmpeg-LICENSE.txt}`；缺失或哈希不匹配时均明确报错中止。

## 准备工具、单元测试与便携打包

在仓库根目录下的 `desktop/` 目录执行：

```powershell
cd desktop

# 若系统全局 PATH 中的 dotnet 不含 .NET 8 SDK（例如装在 %USERPROFILE%\.dotnet），可先显式加入 PATH：
$env:DOTNET_ROOT = "$env:USERPROFILE\.dotnet"
$env:PATH = "$env:DOTNET_ROOT;$env:PATH"

# 1. 下载并 SHA-256 校验官方工具到 desktop\tools\（若已在别处准备好可传 -SourceDir <目录>）
powershell -ExecutionPolicy Bypass -File .\scripts\fetch-tools.ps1

# 2. 运行全部桌面端单元测试
dotnet restore XiaoPangDesktop.sln -p:NuGetAudit=false
dotnet test XiaoPangDesktop.sln -c Release --no-restore

# 3. 打包绿色便携版至 desktop\dist\XiaoPangDownloader-win-x64-portable\ 与 .zip
#    - 默认：优先使用本地 NuGet 缓存并允许回退官方源 api.nuget.org
#    - 纯离线：加 -Offline（仅使用 $env:NUGET_PACKAGES 或 %USERPROFILE%\.nuget\packages）
#    - 一键拉取并校验工具：加 -FetchTools
#    - 包含 .NET 运行时：加 -SelfContained
powershell -ExecutionPolicy Bypass -File .\scripts\package-portable.ps1
```

## 界面、设置持久化与分流设计

- **极简轻量布局**：首页仅保留小金龙图标、大圆角粘贴入口与剪贴板轻提示；抖音 / 小红书 / 微博 / 快手 / Pixiv 图文结果页以最大面积展示预览舞台（含动图支持并排对比 / 仅看动图 / 仅看静图；30+ 页大图集启用列表虚拟化、`160px` 低分辨率缩略图与舞台大图 LRU 内存控制）；右侧直接勾选与保存（`保存所选 N 个文件`）；普通视频默认自动推荐画质一键下载，按需切换其它画质；引擎自检、代理配置、一键创建桌面快捷方式与脱敏日志统一收进右上角「设置」。
- **轻量后台队列与防重**：点击保存或下载后任务在后台排队执行，不阻塞继续粘贴新链接；顶部 `↓ 记录` 可查看本次队列与自动脱敏的最近 200 条历史；同一页或同一清晰度文件仍在本地时提前防重提示并支持「仍重新保存 / 全部重下」。
- **设置持久化与数据隔离**：自动将保存目录、`yt-dlp` 代理开关与地址、动图静音与预览视图偏好、窗口尺寸保存至数据目录 `data/settings.json`（默认位于 `%LocalAppData%\XiaoPangDownloader\data`，可通过环境变量 `XIAOPANG_DATA_DIR` 指定独立路径）。
- **网络分流与隐私设计**：国内图文/短链直连请求；Pixiv 与 `yt-dlp` 沿用「设置」中的同一本机代理（固定传 `--encoding utf-8` 兼容中文保存路径）；日志与历史自动隐藏 Cookie、token 与敏感查询参数。
