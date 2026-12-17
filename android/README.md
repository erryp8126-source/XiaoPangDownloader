# 小庞下载器 Android 客户端（`android/`）

基于 [YTDLnis](https://github.com/deniscerri/ytdlnis)（GPL-3.0）与 [YunX（云析）](https://github.com/CYQawa/YunX)（AGPL-3.0-or-later）整合与二开的 Android 下载器客户端（当前版本 `1.9.1.31`，包名 `com.deniscerri.ytdl.studio.xiaopang`，最低支持 **Android 7.0 / API 24**，目标 **API 36**）。

## 主要定制与修复特性

- **双引擎协作**：内置 `yt-dlp`（拾流，`app`）与国内网盘/图文/实况动图直连解析模块（云析，`yunx` + `link-parser`）。
- **拾流体验优化**：多条结果卡片列表（`≤ 20` 项）、首页剪贴板历史与链接收藏夹、统一重名保留扩展名策略（MediaStore / SAF / `yt-dlp`）、SponsorBlock 仅网络故障单次降级、横屏历史列表自适应高度修复。
- **云析增强与兼容**：抖音图集 SSR/Hook 优选选图与动态照片合成、蓝奏云加密目录独立密码与挑战会话隔离、游客权限识别加固，以及面向 Android 7.0–7.1（API 24/25）的全套多密度回退图标与动态颜色/主题切换支持。

## 从源码构建与单测

- **环境要求**：JDK 17、Android SDK Platform 36 & Build-Tools 36（通过 `ANDROID_HOME` 指定，或写入未追踪的 `android/local.properties`）。有效 `ANDROID_HOME` 环境下**无需**手工创建 `local.properties`。
- **仓库有效模块**：`:app`、`:yunx`、`:link-parser`（已从 `settings.gradle` 清理上游遗留的无效空模块引用）。

```bash
cd android

# Windows（包括含中文的目录路径）：直接用默认配置跑通三模块单测与 Debug 构建
.\gradlew.bat :link-parser:test :yunx:testDebugUnitTest :app:testGithubDebugUnitTest :app:assembleGithubDebug --no-daemon

# Linux / macOS（若未对 android/gradlew 赋索引可执行位，请先用 bash 或 chmod +x）
bash ./gradlew :link-parser:test :yunx:testDebugUnitTest :app:testGithubDebugUnitTest :app:assembleGithubDebug --no-daemon

# 可选：离线复用已有 Gradle 缓存时添加 --offline
```

## 签名与发布包安全策略

- **Debug 构建（无需任何密钥）**：`assembleGithubDebug` 与单元测试使用标准 Android Debug keystore，不依赖 `keystore.properties`。
- **Release 构建（拒绝无凭据静默签发）**：执行 `assembleGithubRelease` 等 Release 打包任务时，必须通过未追踪文件 `android/keystore.properties` 或以下环境变量提供正式签名信息，否则构建会主动报错失败，绝不以 Debug 密钥签发 Release APK：
  - `android/keystore.properties` 键名：`signingConfig.storeFile`、`signingConfig.storePassword`、`signingConfig.keyAlias`、`signingConfig.keyPassword`
  - 对应环境变量：`XIAOPANG_SIGNING_STORE_FILE`、`XIAOPANG_SIGNING_STORE_PASSWORD`、`XIAOPANG_SIGNING_KEY_ALIAS`、`XIAOPANG_SIGNING_KEY_PASSWORD`
- **APK 完整性验证（可脱离私钥独立执行）**：

```bash
python scripts/verify_yunx_apk.py
```

## 许可证与版权归属

- 本项目 Android 端整体按 **AGPL-3.0-or-later** 分发（见仓库根目录 [LICENSE](../LICENSE) 与 [NOTICE.md](../NOTICE.md)）。
- 原作者声明与上游历史：见 [android/LICENSE](LICENSE)、[android/yunx/LICENSE](yunx/LICENSE)、[android/yunx/UPSTREAM.md](yunx/UPSTREAM.md) 与 [android/CHANGELOG.md](CHANGELOG.md)。
- **商标与品牌边界**：上游原作者要求非官方衍生构建不得使用 `"YTDLnis"` 名称冒充原版；本工程包名为 `com.deniscerri.ytdl.studio.xiaopang`、应用名为「小庞下载器」。
