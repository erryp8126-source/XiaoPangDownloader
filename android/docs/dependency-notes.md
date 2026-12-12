# 依赖版本记录

以下版本以拾流 1.9.1.24 的 Gradle 解析结果为准。GitHub Debug 和 GitHub Release 在表中各项的运行时版本一致。

| 依赖 | GitHub APK 运行时 | 云析 Debug 单测运行时 |
| --- | --- | --- |
| Compose UI 和 Runtime | 1.11.4 | 1.11.4 |
| Compose Material3 | 1.5.0-alpha18 | 1.5.0-alpha18 |
| OkHttp | Android 5.3.2 | Android 5.3.2 |
| Okio | 3.16.4 | 3.16.4 |
| Coil Compose 和 Network OkHttp | 3.0.4 | 3.0.4 |
| Picasso | 2.71828 | 无 |

云析使用 Material3 Expressive API，包括主题、加载指示器和多选工具栏。保留 1.5.0-alpha18，待稳定版覆盖所用 API 后再评估。

拾流用 Picasso 加载预览封面和重复任务等界面的图片。云析用 Coil 加载解析结果、分享详情和媒体预览。两个库都在 APK 的运行时依赖图中。

## 版本声明位置

- 拾流和云析通过根项目的 `gradle/yunx.versions.toml` 共用 Compose BOM 2026.06.01、Material3 Expressive 1.5.0-alpha18 和 OkHttp 5.3.2 的版本声明。
- Compose UI 和 Runtime 的版本由 BOM 管理。两个模块沿用各自的 Material3 构件坐标，由同一个版本键管理。

## 为什么 APK 运行时版本保持一致

在 1.9.1.23，云析已把同一个 Compose BOM 和 Material3 Expressive 版本带入拾流的依赖图，拾流直接声明的 OkHttp 5.3.2 也已覆盖云析请求的 4.12.0。1.9.1.24 把这些已经选中的版本写入共享声明。GitHub Debug 和 GitHub Release 的运行时模块版本因此与 1.9.1.23 一致。

云析自己的 Debug 运行时及单测类路径会随声明对齐而更新。OkHttp 从 4.12.0 变为 Android 5.3.2，Okio 从 3.9.1 变为 3.16.4，AndroidX Startup 从 1.1.1 变为 1.2.0。原来的 Kotlin `kotlin-stdlib-jdk7` 和 `kotlin-stdlib-jdk8` 1.8.22 兼容构件退出，Kotlin 标准库仍为 2.3.0。
