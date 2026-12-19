# 小庞下载器 Windows x64 桌面端（`desktop/`）

独立 .NET 8 WPF 桌面客户端（基于 C# / .NET 8 / WPF / WebView2），与 `android/` 工程共同维护在同一仓库中。

## 运行条件

1. Windows 10 / 11 x64 + **Microsoft Edge WebView2 Runtime** + **.NET 8 Desktop Runtime (x64)**（默认便携包为轻量 `framework-dependent` 绿色目录；传入 `-SelfContained` 可打出内置 .NET 8 运行时的独立包）。
2. 外部子进程工具：`yt-dlp.exe`（`2026.12.06`，源码 **Unlicense**，PyInstaller 独立发行包组合作品 **GPL-3.0-or-later / GPLv3+**）、`ffmpeg.exe` 与 `ffprobe.exe`（`9.1-essentials_build`，**GPL-3.0-or-later**）。详情见 [desktop/NOTICE.md](NOTICE.md) 与 `desktop/licenses/`。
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

# 2. 运行全部桌面端单元测试（87 项核心用例）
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
