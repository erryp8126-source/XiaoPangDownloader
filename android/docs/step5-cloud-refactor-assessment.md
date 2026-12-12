# 步骤 5：网盘与解析模块抽象瘦身、依赖统一与多语言策略评估方案

> [!IMPORTANT]
> 本文件为**纯评估与重构设计方案**，不修改任何现有网盘实现、视频解析器、Gradle 依赖版本或多语言资源文件。

---

## 1. 现状与重复度量化（12 个云盘 / 资源平台）

通过对 `yunx/src/main/kotlin/com/yunx/app/` 的全量扫描统计，云析当前包含 **10 个完整网盘平台**（夸克、UC、迅雷、百度、移动云盘 C139、123 云盘、115 网盘、光鸭云盘、蓝奏云优享版、蓝奏云）+ **GitHub 仓库解析** + **磁力/BT（Gopeed 引擎）**。各平台按职责横向复制，平台专属代码合计 **138 个文件 / 37,848 行（LOC）**，另有跨平台胶水代码 **约 6,606 LOC**（`ResolveViewModel.kt` 2,309、`CloudFileSheets.kt` 1,278、`DriveScreen.kt` 1,225、`CloudDriveScreen.kt` 569、`SaveToCloudSheet.kt` 225、`ShareDetailScreen.kt` 1,077 等）。

### 1.1 分平台规模统计（按源码实测行数）

| 平台 | 文件数 | 总行数 | `*CloudViewModel` | `*CloudScreen` | `*AccountSheet` | `*SaveSheet` | `*Api` + 辅助协议 | 登录页 `*LoginScreen` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Quark（夸克） | 13 | 2,944 | `QuarkCloudViewModel` (785) | `CloudDriveScreen` (569) | `QuarkAccountSheet` (272) | `SaveToCloudSheet` (225) | `QuarkApi` (770) + Upload/Cdn/Ex (231) | `QuarkLoginScreen` (303) |
| UC | 12 | 3,567 | `UCCoudViewModel` (829) | `UCCoudScreen` (667) | `UCAccountSheet` (166) | `UCSaveSheet` (222) | `UCApi` (886) + Const (102) | `UCLoginScreen` (251) |
| Xunlei（迅雷） | 18 | 5,332 | `XunleiCloudViewModel` (701) | `XunleiCloudScreen` (648) | `XunleiAccountSheet` (119) | `XunleiSaveSheet` (225) | `XunleiApi` (1,192) + WebCred/FP/KL (548) | 3 个屏 (983) + Policy (34) |
| Baidu（百度） | 13 | 3,540 | `BaiduCloudViewModel` (694) | `BaiduCloudScreen` (708) | `BaiduAccountSheet` (271) | `BaiduSaveSheet` (222) | `BaiduApi` (847) + Const/Ex (73) | `BaiduLoginScreen` (363) |
| C139（移动云盘） | 14 | 4,122 | `C139CloudViewModel` (685) | `C139CloudScreen` (650) | `C139AccountSheet` (271) | `C139SaveSheet` (222) | `C139Api` (1,015) + Const/KL/Dev (566) | `C139LoginScreen` (353) |
| Pan123（123 云盘） | 14 | 3,863 | `Pan123CloudViewModel` (670) | `Pan123CloudScreen` (648) | `Pan123AccountSheet` (267) | `Pan123SaveSheet` (222) | `Pan123Api` (918) + Const/Support/Dev (248) | `Pan123LoginScreen` (503) |
| Pan115（115 网盘） | 13 | 3,862 | `Pan115CloudViewModel` (677) | `Pan115CloudScreen` (653) | `Pan115AccountSheet` (272) | `Pan115SaveSheet` (224) | `Pan115Api` (759) + Const/Crypto (437) | `Pan115LoginScreen` (334) |
| GuangYa（光鸭） | 12 | 3,642 | `GuangYaCloudViewModel` (623) | `GuangYaCloudScreen` (597) | `GuangYaAccountSheet` (253) | `GuangYaSaveSheet` (192) | `GuangYaApi` (897) + Const (107) | `GuangYaLoginScreen` (392) |
| ILanzou（优享版） | 11 | 2,874 | `ILanzouCloudViewModel` (619) | `ILanzouCloudScreen` (585) | `ILanzouAccountSheet` (253) | 无 | `ILanzouApi` (732) + Const (75) | `ILanzouLoginScreen` (223) |
| Lanzou（蓝奏云） | 11 | 3,282 | `LanzouCloudViewModel` (691) | `LanzouCloudScreen` (595) | `LanzouAccountSheet` (269) | 无 | `LanzouApi` (1,096) + Const (68) | `LanzouLoginScreen` (224) |
| GitHub | 7 | 840 | 无独立盘浏览 | 嵌入 `ShareDetailScreen` | Token 弹窗 (`GitHubTokenStore`) | 无 | `GitHubApi` + Cache + Models (655) | Token 输入弹窗 |
| Magnet / BT | — | — | 无个人网盘 | 直接入 Gopeed 引擎 | 无账号 | 无 | `MagnetLink`（纯文本识别） | 无 |

### 1.2 分层重复模式诊断

| 代码层 | 现状与重复度 | 能否抽象 |
| --- | --- | --- |
| `*CloudViewModel`（10 份 ≈ **6,974 LOC**） | 均定义相同的 `Loading / Loaded / Error` sealed interface，以及几乎一致的目录栈 `pathNames / dirFid`、搜索、多选、批量下载/删除/重命名/新建文件夹、单文件直链+预览状态 | **极高**：UI 状态、栈导航、多选、预览/下载分发可 100% 收口进 1 个 `GenericCloudViewModel` |
| `*CloudScreen`（10 份 ≈ **6,320 LOC**） | `CloudDriveScreen` 作为模板被复制为 9 份（`UCCoudScreen` 甚至保留拼写笔误），仅字符串资源、图标和少量开关（是否支持上传/重命名/分享）不同 | **极高**：收口为 1 个由 `CloudCapabilities` 驱动的 `GenericCloudScreen` |
| `*AccountSheet`（10 份 ≈ **2,413 LOC**） | 虽然 `AccountDirectory`（149 LOC）和 `MultiAccountViewModel` 已统一底层增删改查，但 UI 弹窗仍在每个平台各自复制一份 ~260 行的底部弹窗 | **极高**：1 个 `GenericAccountSheet` 即可替代全部 10 份 |
| `*SaveSheet`（8 份 ≈ **1,751 LOC**） | 结构完全一致（仅调用各自 VM 的列表与 `transfer`）：`222` 行 × 6 份 + `SaveToCloudSheet` 225 + `GuangYaSaveSheet` 192 | **极高**：1 个 `GenericSaveSheet`（依赖通用 `CloudProvider` 与通用浏览 VM）替代全部 8 份 |
| `*AccountDao` + `*AccountViewModel`（20 份 ≈ **1,400 LOC**） | 10 个 `*AccountDao` 每个恰好 **52 LOC**、方法签名完全相同；8 个基础 `*AccountViewModel` 几乎逐字重复 | **高**：可抽取泛化凭证存储或代码生成器；暂不动 Room 表名以避免破坏现有 24 个数据库迁移 |
| `*Api` + `*LoginScreen` | 各家签名算法、RSA/AES、Xunlei WebView 风控验证、设备指纹、口令服务差异显著 | **低（应保留独立）**：协议实现和登录方式属于真实业务差异，不应强行泛化 |
| 单元测试覆盖率 | `:yunx` 模块当前 **0 个单元测试文件**（`yunx/src/test` 为空） | 迁移前必须补齐测试底座 |

---

## 2. 7 个国内视频平台解析器（`data/network/video/`）单独评估

视频解析相关共 **23 个文件 / 5,707 LOC**，核心结构已经比较收敛：
- 统一接口：`VideoParser`（47 LOC）、`VideoParsers`（50 LOC）、统一数据模型 `VideoModels`（126 LOC）与统一 HTTP/反爬工具 `VideoHttp`（213 LOC）、`HeadlessWebView`（215 LOC）。
- 统一账户与界面：所有 7 个平台（抖音 826、小红书 468、微博 337、B站 253、Pixiv 206、快手 182、AcFun 134）共用 1 张 `video_account` 表（`VideoAccountDao` 57 LOC）、1 个 `VideoAccountRepository`（90 LOC）、1 个 `VideoLoginScreen`（690 LOC）与 1 个 `VideoResultSection`（778 LOC）。
- **结论：视频解析器不应并入 `CloudProvider`**：
  1. 视频平台没有「个人目录树、文件夹面包屑、配额查询、转存到网盘、重命名、新建目录」模型；
  2. 视频解析的核心难点是**短链重定向跟踪、隐藏 WebView 执行反爬签名（如抖音/小红书）、DASH 音视频分流合轨（B站）、LivePhoto 动图合成（微博/抖音）、图集多资源输出**；
  3. 当前 `VideoParser` + `VideoParsers` 已经是很好的轻量插件接口，只需保持独立，未来可为各 `*Parser.kt` 补充基于离线 HTML/JSON Fixture 的单测即可。

---

## 3. `CloudProvider` 统一抽象草案与通用 Screen 状态模型

### 3.1 `CloudProvider` 能力描述符与核心接口

```kotlin
data class CloudCapabilities(
    val supportsPersonalDrive: Boolean = true,
    val supportsShareResolve: Boolean = true,
    val supportsSaveTransfer: Boolean = false,
    val supportsUpload: Boolean = false,
    val supportsRename: Boolean = false,
    val supportsDelete: Boolean = false,
    val supportsCreateDir: Boolean = false,
    val supportsCreateShare: Boolean = false,
    val supportsQuota: Boolean = false,
    val supportsGuestShareLink: Boolean = false,
    val supportsMultiAccountDownload: Boolean = false
)

enum class CloudLoginMode {
    COOKIE_WEBVIEW,
    QR_CODE,
    PASSWORD_AND_SMS,
    TOKEN_MANUAL
}

data class CloudQuota(
    val usedBytes: Long,
    val totalBytes: Long
)

interface CloudProvider {
    val platformId: String          // 与 DownloadPlatform 常量一致
    val displayNameRes: Int
    val capabilities: CloudCapabilities
    val supportedLoginModes: Set<CloudLoginMode>

    // ---- 账号态 ----
    suspend fun primaryCookieOrToken(): String?
    suspend fun getQuota(): Result<CloudQuota?> = Result.success(null)

    // ---- 个人网盘操作 ----
    suspend fun listDir(dirId: String, page: Int = 1): Result<List<ShareFile>>
    suspend fun getPersonalDownloadLinks(file: ShareFile): Result<List<DownloadSource>>
    suspend fun deleteFiles(files: List<ShareFile>): Result<Unit> = unsupported()
    suspend fun createDir(parentDirId: String, name: String): Result<Unit> = unsupported()
    suspend fun renameFile(file: ShareFile, newName: String): Result<Unit> = unsupported()
    suspend fun createShareLink(files: List<ShareFile>, expireDays: Int): Result<String> = unsupported()

    // ---- 分享解析与转存 ----
    suspend fun createShareSession(link: String, pwd: String?): Result<ShareSession>
    suspend fun listShareFiles(session: ShareSession, dirId: String): Result<List<ShareFile>>
    suspend fun getShareDownloadLink(session: ShareSession, file: ShareFile, asGuest: Boolean): Result<DownloadLink>
    suspend fun saveTransfer(session: ShareSession, files: List<ShareFile>, targetDirId: String): Result<Unit> = unsupported()
}
```

### 3.2 通用状态模型（替换 10 份 `*CloudUiState` / `*CloudViewModel`）

```kotlin
sealed interface CloudDriveUiState {
    data object Loading : CloudDriveUiState
    data class Loaded(
        val files: List<ShareFile>,
        val breadcrumbs: List<Pair<String, String>>, // (dirId, displayName)
        val currentDirId: String,
        val quota: CloudQuota? = null,
        val selectedIds: Set<String> = emptySet(),
        val searchQuery: String = ""
    ) : CloudDriveUiState
    data class Error(val message: String, val requiresLogin: Boolean = false) : CloudDriveUiState
}
```

配合单一的：
- `GenericCloudViewModel(provider: CloudProvider, downloadManager: DownloadManager)`（可由 `MainScreen` 按 `platformId` 缓存成 `Map<String, GenericCloudViewModel>`）；
- `GenericCloudScreen(viewModel, capabilities, onRequestLogin)`；
- `GenericAccountSheet(...)`（直接复用已有 `MultiAccountViewModel` + `AccountDirectory`）；
- `GenericSaveSheet(...)`（仅根据 `capabilities.supportsSaveTransfer` 展示，取代 8 份 `*SaveSheet`）。

---

## 4. 渐进式迁移顺序、测试计划、可删减代码量与回滚策略

### 4.1 迁移前置条件（Wave 0）
1. 在 `yunx/build.gradle.kts` 启用 `testImplementation("junit:junit:4.13.2")`、`kotlinx-coroutines-test` 与 `okhttp3:mockwebserver`。
2. 编写抽象层 `CloudProvider`、`CloudCapabilities`、`GenericCloudViewModel`、`GenericCloudScreen`、`GenericAccountSheet`、`GenericSaveSheet`（**此时不删任何旧代码**）。
3. 使用 `FakeCloudProvider` 为 `GenericCloudViewModel` 的全套逻辑（目录栈、多选、搜索、上传/重命名/删除/转存、错误态、多账号直链轮询）编写完整 JVM 单元测试。

### 4.2 分波次迁移顺序（从最简单、影响面最小开始）

| 波次 | 平台 | 选择原因与复杂度 | 每波必跑验证 |
| --- | --- | --- | --- |
| **Wave 1（试点）** | **ILanzou（优享版）→ Lanzou（蓝奏云）** | 各仅 11 个文件、无 `*SaveSheet`、个人盘操作简单，是最理想的试点 | ① `ILanzouApi`/`LanzouApi` MockWebServer 契约测试<br>② `ProviderAdapterTest` 校验登录态/目录/分享取链<br>③ 真机手动冒烟（登录、浏览、下载） |
| **Wave 2** | **GuangYa → UC → Quark** | 标准 Cookie + `*SaveSheet` 三件套；Quark 已有 `ShareResolveRepository` 与 `CloudDriveScreen` 参考语义，且含游客态 + 免转存优化，需重点回归测试 | ① `QuarkShare`（登录直连/免转存/游客）单测<br>② 临时目录 `cleanupTempDir` 回调单测<br>③ 真机分享转存 + 个人盘上传/删除冒烟 |
| **Wave 3** | **Baidu → Pan123 → Pan115** | 含 `Pan115Crypto` 自定义加解密与 `Pan123DeviceId` 设备头、目录分页逻辑，中等复杂度 | ① `Pan115Crypto` 与分页拼接单测<br>② 真机大目录加载 + 多选批量下载冒烟 |
| **Wave 4（最后）** | **C139 → Xunlei** | 复杂度最高：C139 含 `C139DeviceInfo` + 口令；迅雷 5,332 LOC，含 3 个 WebView 登录/滑块验证页、Web 凭证兜底与设备指纹 | ① Web 凭证回退与设备信息注入单测<br>② 真机多账号登录/风控验证/下载全链路验收 |
| **保留独立** | **GitHub、Magnet/BT** | 无个人云盘模型（仓库 Tree/Release Markdown 与 BT 磁力直达引擎），强行塞入 `CloudProvider` 收益为负 | 保持现有 `GitHubApi` + `ResolveViewModel` 分支 |

### 4.3 预计可删减代码量与风险清单

- **预计可净删减代码量**：约 **13,500 – 16,000 LOC**（占当前 37,848 行平台专属代码的 **36%–42%**）：
  - 9 份冗余 `*CloudViewModel`：约删 **5,800 LOC**
  - 9 份冗余 `*CloudScreen`：约删 **5,300 LOC**
  - 9 份冗余 `*AccountSheet`：约删 **2,000 LOC**
  - 7 份冗余 `*SaveSheet`：约删 **1,500 LOC**
  - `ResolveViewModel` / `MainScreen` / `DriveScreen` 中 10 分支 `when` 收敛：约删 **800–1,200 LOC**
  - 新增通用层（`CloudProvider` + `GenericCloudViewModel/Screen/Sheets` + 10 个轻量 `Provider` 适配器）：约 **+2,000 LOC**，净减少 **13,500+ LOC**。
- **核心风险与缓解**：
  1. **各平台边缘异常语义丢失**（如夸克 412 游客 Cookie、迅雷设备指纹与二次验证、115 加密签名）：通过将 `*Api` 与 `*LoginScreen` 原封保留、仅在 `ProviderAdapter` 内委托调用来规避；
  2. **功能误删回归**：`CloudCapabilities` 显式声明每个平台支持的动作，并在每波次迁移前列出「旧 Screen 所有按钮逐项对照表」；
  3. **跨平台 `Room` 迁移风险**：`AppDatabase` 当前为 `v24`，包含 10 张已上线的凭证表；**不建议在本次瘦身中合并数据库表**，继续复用已有 `AccountDirectory`（149 LOC）即可。
- **可随时回滚策略**：
  - 按平台设置编译期/配置开关 `useGenericCloudUi(platformId)`。
  - 在单个波次迁移并完成真机回归前，**保留旧的 `*CloudViewModel` 与 `*CloudScreen` 文件不删除**；一旦线上或测试发现某平台异常，1 行开关即可切回旧实现；确认整波次稳定后再提交单独的删除清理提交。

---

## 5. 依赖版本统一与多语言策略评估（仅建议，暂不执行修改）

### 5.1 `:app` 与 `:yunx` 依赖版本差异对照（基于实测 Gradle 文件）

| 依赖 / 工具链 | 根工程 / `:app` (`build.gradle` & `app/build.gradle`) | `:yunx` (`yunx/build.gradle.kts` & `gradle/yunx.versions.toml`) | 实际影响与建议 |
| --- | --- | --- | --- |
| **AGP** | `8.13.2`（根 `build.gradle`） | `8.13.0`（`yunx.versions.toml` 未使用条目） | **清理冗余声明**：`yunx` 作为子模块受根工程控制，`yunx.versions.toml` 中的旧插件版本应移除，避免误导 |
| **Kotlin / Compose Plugin / KSP** | Kotlin `2.3.0` / KSP `2.3.4`；`app` 仍保留冗余 `composeOptions { kotlinCompilerExtensionVersion "1.10.1" }` | `yunx.versions.toml` 声明 `kotlin = "2.1.0"`, `ksp = "2.1.0-1.0.29"`（注释称 `markdownRenderer 0.35.0` 仅兼容 2.1.x） | **高注意**：实际上根插件强制用 `2.3.0` 编译全项目；建议把版本统一收口到根 `gradle/libs.versions.toml`，移除 `:app` 过时的 `composeOptions` 块并验证 `markdownRenderer` 在 Kotlin `2.3.0` 下的运行时兼容性（必要时升至 0.39+） |
| **OkHttp** | `com.squareup.okhttp3:okhttp:5.3.2` | `com.squareup.okhttp3:okhttp:4.12.0` | Gradle 在最终 APK 中会将 `:yunx` 的 `4.12.0` **自动解析升级到 `5.3.2`**，存在独立单测与最终包行为不一致的隐患；建议统一对齐 `5.3.2` |
| **Media3 (ExoPlayer)** | `1.9.0`（exoplayer/dash/hls/ui/rtsp） | `1.4.1`（`yunx.versions.toml`） | 相差 5 个次版本，打进 APK 时同样被强升至 `1.9.0`；建议统一对齐 `1.9.0` 并重点回归 `MediaPreviewScreen` 的 HLS/Referer 播放 |
| **Compose / Material3 Expressive** | `ui-android:1.10.1` + `material3-android:1.4.0` + `runtime:1.10.1` | `composeBom:2026.06.01` + `material3:1.5.0-alpha18` | `:app` 极少直接使用 Compose UI，却手写了分散版本；建议统一走同一份 BOM + `material3`（如后续引入 M3 Expressive 到宿主再一起升级） |
| **Lifecycle** | `lifecycle-runtime-ktx` / `livedata-ktx:2.10.0` | `lifecycle-runtime-ktx:2.9.2`（toml）、`viewmodel-ktx/compose:2.8.7`（硬编码） | 建议统一为 `2.10.0` 并在 root catalog 管理 |
| **WebKit** | `androidx.webkit:webkit:1.17.0` | `androidx.webkit:webkit:1.17.1` | 对齐至 `1.17.1` |
| **图片加载库** | `Picasso 2.71828` | `Coil 3.0.4`（`coil-compose` + `coil-network-okhttp`） | **不建议强行统一为同一库但仅可记录规划**：Xml 列表大量依赖 Picasso + `picasso-transformations`，短期保留各自图片库风险最低；长期可将新页面逐步切向 Coil 3 减小体积 |
| **Room & Material XML** | Room `2.8.4`；Material `1.14.0 (strictly)` | Room `2.8.4`；Material `1.14.0` | 已对齐，统一引用同一 catalog key 即可 |

**建议执行方式**：在后续单独一个技术债 PR 中，把 `gradle/yunx.versions.toml` 合并进标准根 `gradle/libs.versions.toml`，双模块共享同一组版本号并跑通 `:link-parser:test`、`:yunx:test`、`:app:testGithubDebugUnitTest` 与全量真机播放/登录回归。

### 5.2 多语言维护策略评估

- **现状差距悬殊**：
  - `:app` 继承了上游 YTDLnis 的 **99 个 `values-*` 语言目录**，但「拾流」新增的 `studio_strings.xml` 目前仅完整覆盖 **英文（默认 `values/`）与简体中文（`values-zh/`）**；
  - `:yunx` 完整维护了 **5 套语言**：简体中文（`values`）、繁体中文（`values-b+zh+Hant`）、英文（`values-en`）、日文（`values-ja`）、法文（`values-fr`）。
- **推荐分级维护策略**：
  1. **Tier-1（核心必全、发版强校验）**：`zh-Hans`（简体中文）、`zh-Hant`（繁体中文，补齐 `app/src/main/res/values-zh-rTW/studio_strings.xml` 与 `values-zh-rCN/studio_strings.xml`）、`en`（英文）。日常改版新增文案只需同步维护这 3 套，大幅降低开发与审校成本。
  2. **Tier-2（按版本节奏随附更新）**：`ja`（日语）、`fr`（法语）保持 `:yunx` 侧不缺失（可在每轮大版本前统一机翻+人工校对补齐 `:app` 的 `studio_strings.xml`）。
  3. **Tier-3（上游 90+ 社区语言降噪与兜底）**：
     - 保持现有 `androidResources { generateLocaleConfig true }` 时，拾流专属新功能在未翻译语言下自动回退至 `values/`（英文），功能与排版不会崩溃；
     - 在设置页语言选择器中标注主推语言（系统默认 / 简体中文 / 繁體中文 / English / 日本語 / Français），或未来考虑用 `localeFilters` / `resConfigs` 仅打包经过验证的完整语言包，进一步缩小安装包体积。
