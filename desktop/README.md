# 小庞下载器 Windows x64 桌面版

独立目录：`XiaoPangDesktop`（基于 C# / .NET 8 / WPF / WebView2）。不改动 Android 工程 `YTDLnis-Studio-1.9.1.17`。

## 运行条件

1. Windows 10 / 11 x64 + **Microsoft Edge WebView2 Runtime** + **.NET 8 Desktop Runtime (x64)**（默认便携包为轻量 `framework-dependent` 绿色目录；在可访问 NuGet 的环境下传入 `-SelfContained` 可打出内置 .NET 8 运行时的独立包）。
2. `tools/yt-dlp.exe` 与 `tools/ffmpeg.exe`（构建和打包时自动复制到输出目录的 `tools/` 下，也可放在系统 `PATH` 中）。

## 启动与绿色打包

直接运行绿色便携版：

```powershell
& "d:\Antigravity-Projects\解析\XiaoPangDesktop\dist\XiaoPangDownloader-win-x64-portable\XiaoPang.Desktop.exe"
```

一键生成绿色便携目录及 zip 压缩包（默认轻量包；如需自带运行时加 `-SelfContained`）：

```powershell
powershell -ExecutionPolicy Bypass -File d:\Antigravity-Projects\解析\XiaoPangDesktop\scripts\package-portable.ps1
```

从源码运行单元测试：

```powershell
$env:DOTNET_ROOT = "$env:USERPROFILE\.dotnet"
$env:PATH = "$env:DOTNET_ROOT;$env:PATH"
dotnet test d:\Antigravity-Projects\解析\XiaoPangDesktop\XiaoPangDesktop.sln
```

## 界面、设置持久化与分流设计

- **极简轻量布局**：首页仅保留小金龙图标、大圆角粘贴入口与剪贴板轻提示；抖音 / 小红书 / 微博 / 快手 / Pixiv 图文结果页以最大面积展示预览舞台（含动图支持并排对比 / 仅看动图 / 仅看静图；30+ 页大图集启用列表虚拟化、160px 低分辨率缩略图与舞台大图 LRU 内存控制）；右侧直接勾选与保存（`保存所选 N 个文件`）；普通视频默认自动推荐画质一键下载，按需切换其它画质；引擎自检、代理配置、一键创建桌面快捷方式与脱敏日志统一收进右上角「设置」。
- **轻量后台队列与防重**：点击保存或下载后任务在后台排队执行，不阻塞继续粘贴新链接；顶部 `↓ 记录` 可查看本次队列与自动脱敏的最近 200 条历史；同一页或同一清晰度文件仍在本地时提前防重提示并支持「仍重新保存 / 全部重下」。
- **设置持久化**：自动将上次保存目录、`yt-dlp` 代理开关与地址、动图静音与预览视图偏好、窗口尺寸保存至程序目录 `data/settings.json`，下次启动自动恢复。
- **网络分流与实测结论**：系统代理模式下，已观测的抖音业务连接直连；WebView2 主进程有 4 次系统代理连接，用途未确认；TUN 未验证。小红书 / 微博 / 快手同样按直连请求；Pixiv 与 `yt-dlp` 沿用「设置」中的同一本机代理（并固定传 `--encoding utf-8` 兼容中文保存路径）。
