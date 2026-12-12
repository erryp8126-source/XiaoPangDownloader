# 下载工作台 1.9.1.5 界面改动清单

范围为首页、解析中、单项解析结果、保存格式选择和重复任务弹层。

## 验证记录

- 主题、首页、解析与格式、重复任务四组分别通过 `:app:assembleGithubDebug`，最后的整包也通过编译和 APK 签名校验。
- 目标手机已覆盖更新至 1.9.1.5。真机读取到首页的代理与直连选中态，以及「已下载文件」和底部导航的位置。
- 用公开短片 `flower.mp4` 打开分享入口，获取数据时显示「取消」，预览区隐藏。解析完成后出现标题、预览、MP4 / MKV / WEBM 和「更多」。片源未提供分辨率及大小时，清晰度摘要只显示已知的 MP4。
- 按主题色值计算，检查的文字组合在浅色模式下最低为 5.85:1，深色模式下最低为 8.13:1。深绿卡片辅助文字为 9.14:1。
- 重复任务弹层经过编译和展示逻辑检查，本轮未在手机上触发重复任务。

## 主题与公共组件

| 文件 | 改动 |
| --- | --- |
| [studio_result_colors.xml](../app/src/main/res/values/studio_result_colors.xml) | 定义日间主色、表面、文字、描边和状态色。 |
| [studio_result_colors.xml](../app/src/main/res/values-night/studio_result_colors.xml) | 提供深色模式各角色的对应色值。 |
| [studio_widgets.xml](../app/src/main/res/values/studio_widgets.xml) | 统一 24/20/16/14sp 字号、12/20dp 圆角、主次按钮、折叠行、Chip、卡片、标签和弹层样式。 |
| [studio_segment_bg.xml](../app/src/main/res/color/studio_segment_bg.xml) | 分段按钮及格式 Chip 共用选中和未选中背景。 |
| [studio_segment_text.xml](../app/src/main/res/color/studio_segment_text.xml) | 前景色随选中状态切换。 |
| [studio_panel.xml](../app/src/main/res/drawable/studio_panel.xml) | 首页深绿卡片接入主题色与大圆角。 |
| [studio_library.xml](../app/src/main/res/drawable/studio_library.xml) | 列表和弹层共用中性表面与大圆角。 |
| [studio_input.xml](../app/src/main/res/drawable/studio_input.xml) | 输入框和徽标使用中性背景与小圆角。 |
| [studio_player_surface.xml](../app/src/main/res/drawable/studio_player_surface.xml) | 预览区背景和圆角接入主题。 |
| [studio_flow.xml](../app/src/main/res/drawable/studio_flow.xml) | 首页插画使用主题色。 |

## 首页

| 文件 | 改动 |
| --- | --- |
| [fragment_studio.xml](../app/src/main/res/layout/fragment_studio.xml) | 增加摘要与清除控件，调整卡片、按钮、字体和留白。 |
| [StudioFragment.kt](../app/src/main/java/com/deniscerri/ytdl/ui/home/StudioFragment.kt) | 使用实际导航栏高度预留滚动空间，展示选中图标，区分链接摘要与可编辑原文。 |
| [studio_dimens.xml](../app/src/main/res/values/studio_dimens.xml) | 手机水平留白设为 16dp。 |
| [studio_dimens.xml](../app/src/main/res/values-sw600dp/studio_dimens.xml) | 中等宽度屏幕使用 64dp 水平留白。 |
| [studio_strings.xml](../app/src/main/res/values/studio_strings.xml) | 新增清除和摘要回退文案（英文）。 |
| [studio_strings.xml](../app/src/main/res/values-zh/studio_strings.xml) | 新增对应中文文案。 |

## 解析、预览与格式选择

| 文件 | 改动 |
| --- | --- |
| [download_bottom_sheet.xml](../app/src/main/res/layout/download_bottom_sheet.xml) | 添加解析进度和取消按钮，更新标签栏、来源按钮、定时按钮和固定下载按钮。 |
| [DownloadBottomSheetDialog.kt](../app/src/main/java/com/deniscerri/ytdl/ui/downloadcard/DownloadBottomSheetDialog.kt) | 用已有的解析状态控制预览与加载态，取消按钮调用已有回调。 |
| [studio_media_preview.xml](../app/src/main/res/layout/studio_media_preview.xml) | 标题最多两行，提供折叠正文与复制入口；预览区使用统一颜色。 |
| [DownloadMediaPreview.kt](../app/src/main/java/com/deniscerri/ytdl/ui/downloadcard/DownloadMediaPreview.kt) | 去重来源、标题、作者与文案，支持展开正文，获取数据时隐藏预览。 |
| [fragment_download_audio.xml](../app/src/main/res/layout/fragment_download_audio.xml) | 接入格式 Chip、音质卡片和折叠设置行。 |
| [fragment_download_video.xml](../app/src/main/res/layout/fragment_download_video.xml) | 接入格式 Chip、清晰度卡片和折叠设置行。 |
| [DownloadAudioFragment.kt](../app/src/main/java/com/deniscerri/ytdl/ui/downloadcard/DownloadAudioFragment.kt) | 连接音频格式快捷选择与原选择回调。 |
| [DownloadVideoFragment.kt](../app/src/main/java/com/deniscerri/ytdl/ui/downloadcard/DownloadVideoFragment.kt) | 连接视频格式快捷选择与原选择回调，反映兼容模式的锁定状态。 |
| [StudioFormatPicker.kt](../app/src/main/java/com/deniscerri/ytdl/ui/downloadcard/StudioFormatPicker.kt) | 管理常用格式、更多格式底部列表及勾选状态，供音视频共用。 |
| [studio_format_chip.xml](../app/src/main/res/layout/studio_format_chip.xml) | 提供带勾选图标的格式 Chip。 |
| [studio_choice_row.xml](../app/src/main/res/layout/studio_choice_row.xml) | 定义更多格式列表的行高、选中图标位置和文本对齐。 |
| [studio_quality_card.xml](../app/src/main/res/layout/studio_quality_card.xml) | 显示分辨率徽标、格式摘要和格式刷新进度。 |
| [StudioQualityCard.kt](../app/src/main/java/com/deniscerri/ytdl/ui/downloadcard/StudioQualityCard.kt) | 从片源数据生成分辨率、格式、预估大小；隐藏未知项，沿用原空间检查的字节数。 |
| [studio_preview.xml](../app/src/main/res/values/studio_preview.xml) | 增加格式、文案折叠、任务状态及弹窗操作的英文文案。 |
| [studio_preview.xml](../app/src/main/res/values-zh/studio_preview.xml) | 增加相应中文文案。 |

## 任务已存在

| 文件 | 改动 |
| --- | --- |
| [fragment_already_exists_dialog.xml](../app/src/main/res/layout/fragment_already_exists_dialog.xml) | 在任务列表下区分次按钮「查看已有任务」和主按钮「仍要下载」。 |
| [already_exists_item.xml](../app/src/main/res/layout/already_exists_item.xml) | 每行显示缩略图、两行标题、状态和更多操作。 |
| [AlreadyExistsAdapter.kt](../app/src/main/java/com/deniscerri/ytdl/ui/adapter/AlreadyExistsAdapter.kt) | 绑定已有记录的信息，处理缩略图缺失、隐藏和加载失败。 |
| [DownloadsAlreadyExistDialog.kt](../app/src/main/java/com/deniscerri/ytdl/ui/downloadcard/DownloadsAlreadyExistDialog.kt) | 读取已有历史或队列任务用于展示；支持查看单项以及从多个冲突中选择。 |

## 交付

| 文件 | 改动 |
| --- | --- |
| [build.gradle](../app/build.gradle) | 将应用版本升为 1.9.1.5，供覆盖安装。 |
| [studio-ui-1.9.1.5.md](../docs/studio-ui-1.9.1.5.md) | 本次逐文件改动清单。 |
