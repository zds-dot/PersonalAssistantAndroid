# 个人 AI 助手（Android）

这是 Android 原生应用工程，使用 Kotlin、Jetpack Compose 和 Gradle。应用包名为 `com.example.personalassistant`。

## 当前包含

- 聊天主页与 DeepSeek / OpenAI 兼容 API 对话。应用默认不加载本地语言模型；首次使用云端对话需要在设置中填写自己的 API 地址、模型名和密钥。
- 本地统一资源库，可浏览和整理图片、视频、音频、文本及常见文档。
- 可选开启的全局悬浮采集入口。通过 Android 无障碍服务读取来源应用暴露的界面文字，并解析公开网页链接；媒体可用性取决于来源页面是否提供公开地址。
- 打包库目录及固定画布，可混排文本、图片、视频和音乐。

应用数据、聊天和资源索引保存在设备本地。API 密钥不应写入源码或提交到 GitHub。

## 构建

要求：Android Studio、JDK 17、Android SDK Platform 35 与 Build Tools 35.0.0。用 Android Studio 打开项目根目录并完成 Gradle 同步，然后运行 `app`。也可在项目根目录运行：

```powershell
.\gradlew.bat :app:assembleDebug
```

生成的调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。`local.properties`、Gradle 缓存和构建产物属于本机文件，已由 `.gitignore` 排除；在新电脑上打开项目后，让 Android Studio 配置本机 SDK 路径即可。

## 使用边界

- 第三方应用需要先由用户授予无障碍权限。只图标化、加密、登录后可见或反爬的内容，来源应用或网页不公开时无法保证提取。
- 视频及音频是否能下载取决于可访问的媒体地址与来源平台限制；公开网页解析不会绕过登录、加密或平台访问限制。
- 设备上的数据库、原始媒体、API 密钥、截图和日志不包含在此代码仓库内。

## 交接文档（给接手的开发者 / AI）

- `HANDOFF_TXT_EDITOR.md`：TXT 编辑器重写交接表——代码地图、模型不变量、踩过的坑、验证方法与已知限制。
- `TXT_EDITOR_REWRITE_REPORT.md`：TXT 编辑器重写说明报告（现象、根因、改动、验证）。
- `HANDOFF_TO_CODEX.md`、`HANDOFF_INDEXING.md`：更早的语义搜索 / 资源库索引交接记录。

每次推送到 `main` 后，GitHub Actions（`.github/workflows/build-apk.yml`）会自动构建 Debug APK 并发布到 Releases（标签 `apk-build-<运行编号>`，资产 `app-debug.apk`）。
# 个人 AI 助手 · 青账集成预览

底部左侧打开青账，中间保留个人 AI 助手，右侧「更多」预留。安卓应用沿用个人 AI 助手包名和数据目录。青账以 `:ledger` 模块集成，使用自己的数据库、分类和悬浮服务。此前独立青账的账本仍在原应用内，此版没有跨应用迁移。

青账悬浮记账先用本机中文 OCR 显示整页原文。取消时丢弃，确认后将原文存到待整理流水，再由设备上的 GGUF 模型提取和归类。截图流程不调用云端 API。原文不够核验时保留在待整理流水，支持更正后重试。手动粘贴的「文字记账」继续使用助手里选中的文本 API。

本地整理当前支持 ARM64，模型权重通过青账设置导入 Qwen2.5 Instruct GGUF。安装包包含中文 OCR 和 llama.cpp 推理运行库，不包含 GGUF 权重。运行库用 llama.cpp 的 `b80ec40` 源码构建，许可证随包。重新编译时将 `ledger/src/main/cpp` 作为 CMake 项目，设置 `LLAMA_SOURCE` 指向该源码，使用 Android NDK 的 `arm64-v8a` 工具链，再将生成的库放到 `ledger/src/main/jniLibs/arm64-v8a`。

助手和青账分别管理各自的悬浮窗和识屏结果。助手的关键词和已有索引检索继续可用。启动时不会将扫描版 PDF 自动上传。
