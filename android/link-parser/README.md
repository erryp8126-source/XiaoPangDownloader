# 公共链接识别模块

生产代码位于 `src/main/kotlin/com/yunx/linkparser`（`VideoPlatformId`、`VideoLinkRules`、`DeepLinkRules`、`ShareLinkHostRules`），已由 `:app`（`LinkRouter`）和 `:yunx`（`VideoLinkParser`、`DeepLinks`、`MagnetLink`）共同复用。

- `src/test`：独立纯 Kotlin JVM 单元测试（`:link-parser:test`）。
- `src/snapshots/app`：跨模块回归行为快照，由 `:app:testGithubDebugUnitTest` 执行。
- `src/snapshots/yunx`：跨模块回归行为快照，由 `:yunx:testDebugUnitTest` 执行。

## 后续核对

- `ShareLinkParser.findAtHost` 只校验正则的首个命中。如果首个候选未通过边界检查，后面的候选不会继续尝试。后续确认存在可复现的合法链接后再处理，并保留对路径和查询参数的拒绝用例。
