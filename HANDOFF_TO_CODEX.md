# 交接表 — 给 Codex 接手（2026-12-16）

> 背景：用户之前用 Codex 开发本项目，额度用尽前同步到 GitHub。现在由另一 AI 继续开发，
> 修改了代码并已推送。本表说明**已经做了什么**、**当前卡住的 bug**、**下一步该做什么**。
> 用户沟通偏好：**讲大白话，少用专业术语**（用户多次表示"听不懂"）。

---

## 一、当前仓库状态

| 项目 | 值 |
|---|---|
| 仓库 | `zds-dot/PersonalAssistantAndroid`（私有） |
| 分支 | `main`，已与 `origin/main` 同步 |
| 最新提交 | `7b59848` Add offline OCR so screenshots become semantically searchable |
| 上一个提交 | `201a333` Add local semantic search (embedding + vector DB) |
| 基线提交 | `9653bea`（Codex 额度用尽时同步的版本，平板原 APK 就是这版） |

两个新提交都是本次新增的语义搜索 + 图片识别功能，代码已经编译通过、安装到平板验证无崩溃。

---

## 二、用户需求（一句话）

资源库里有 18311 项（图片 7273、视频 2389、音频 1622、文本 327 等）。用户想要：
**在聊天框用一个"模糊印象"去搜，即使印象里的用词和原文完全不同（例：搜"出轨"找到写着"老公养小三"的内容），也能按意思找出来。重点是图片（其中 5427 张是截图）。**
用户原本打算用 DeepSeek API 做，但改成**端侧离线方案**（不联网、不花钱、图片不上传）。

---

## 三、已完成的功能

| 功能 | 实现 | 文件 |
|---|---|---|
| 端侧语义向量 | Qwen3-Embedding-0.6B ONNX（int8，613MB）+ 纯 Kotlin BPE 分词器 | `semantic/OnnxEmbeddingEngine.kt`、`semantic/QwenBpeTokenizer.kt` |
| 模型导入 | 用户选 zip 安装；本次已直接用 adb 把模型灌进平板 App 私有目录 | `semantic/EmbeddingModelInstaller.kt` |
| 向量存储 | Room 新表 `asset_chunks`（float32 BLOB），DB 版本 9→10 | `data/SemanticDao.kt`、`data/AssistantDatabase.kt` |
| 语义检索 | 余弦相似度，每张资源取最佳 chunk，聊天证据合并关键词+语义结果 | `data/SemanticSearchEngine.kt`、`MainActivity.sendMessage()` |
| 语义搜索页 | 搜索框 + 更新索引 + 结果卡片 | `MainActivity.kt`（`page == "semantic"`） |
| 图片离线 OCR | ML Kit `text-recognition-chinese:16.0.1`（bundled 模型，完全离线）；分批 Worker + App 启动时自动触发 | `semantic/ImageTextRecognizer.kt`、`data/ImageOcrWorker.kt` |

**已验证的效果（关键证据）**：用真实 OCR 出的截图文字 + Qwen3 做检索测试，模糊查询全部命中：
- "不要审查的模型 下载量很高" → "Qwen4 无审查版，4天428万下载" 截图（54%）
- "供孩子上学是骗局" → "BBC：砸锅卖铁供孩子上学是庞氏骗局" 推文（60%）
- "白娘子传奇 许仙" → 对应抖音截图（51%）
说明**语义理解本身没问题**，模型选对了。

---

## 四、当前卡住的 BUG（最重要，优先修）

### 现象
用户在 App 里搜，**一张图片都出不来**。

### 我查到的数据（平板数据库快照，2026-12-16 17:5x）
| 指标 | 数值 |
|---|---|
| 已 OCR 出文字的图片（imageDescription 非空） | **134 张**（持续增长中） |
| `asset_chunks` 总行数 | **57** |
| 其中属于图片的 chunk | **0** |
| 已建向量的图片数 | **0** |

**结论：OCR 把文字读出来并存进了 `imageDescription`，但这些文字从未被转成语义向量写进 `asset_chunks`。所以搜索时图片根本不在候选池里。**

### 疑似根因（需 Codex 验证）
1. `ImageOcrWorker` 结束时会 `SemanticIndexWorker.enqueue()`，但 enqueue 用的是 `ExistingWorkPolicy.KEEP`；
   如果之前手动点过"更新语义索引/后台建索引"，队列里已有同名旧任务，新的 enqueue 会被丢弃。
2. `SemanticSearchEngine.indexPending()` 的图片候选来自 `SemanticDao.imagesWithDescription(limit)`，
   它按 `modifiedAt DESC LIMIT :limit` 取；`limit=400`。需确认该查询是否真的返回了 OCR 后的图片。
3. OCR 与语义索引两个 Worker 都各自 `Room.databaseBuilder(...).build()` 独立打开数据库，
   可能有 WAL 竞争/时序问题；OCR 写完 description 时索引任务可能已经跑完。
4. App 被 adb `force-stop` 过多次，WorkManager 排队任务可能被取消。

### 建议修复方向
- 把 OCR 完成后"喂给语义索引"从 WorkManager enqueue 改为**直接同步调用** `semanticSearch.indexPending()`，
  或在 `ImageOcrWorker` 内处理完一批后，对刚写入的 asset id 逐个 `indexAsset()`，确保文字立刻变成向量。
- 把 `SemanticIndexWorker.enqueue()` 的策略从 `KEEP` 改为 `APPEND` 或 `APPEND_OR_REPLACE`。
- 修复后用 adb 查 `asset_chunks` 里图片的 chunk 数，确认 > 0，再在 App 里搜一个已知词的模糊说法验证。

---

## 五、环境与操作备忘

| 项 | 值 / 说明 |
|---|---|
| JDK | `C:\Users\Zhang\.gradle\codex-toolchains\temurin17\jdk-17.0.21.1+2`（PATH 里没有 java，需手动设 JAVA_HOME） |
| Android SDK | `C:\Users\Zhang\AppData\Local\Android\Sdk`，platform 35、build-tools 35.0.0；**无 NDK、无 CMake** |
| 编译 | `.\gradlew.bat :app:assembleDebug`（联网一次下载 ML Kit 依赖后，可 `--offline`） |
| 平板 | Xiaomi `24018RPACC`，serial `5a6ca3e4`，Android 16，arm64，12GB |
| adb | `C:\Users\Zhang\AppData\Local\Android\Sdk\platform-tools\adb.exe` |
| adb 路径坑 | Git Bash 下推文件到设备用双斜杠 `//data/local/tmp/`，单斜杠会被当成本地路径 |
| 读平板数据库 | `adb exec-out run-as com.example.personalassistant cat databases/assistant-assets.db` 再连 `-wal` 一起读，python 里 `pragma journal_mode=delete` |
| 模型位置 | 平板 App 私有目录 `files/embedding/model.onnx`（613MB）+ `tokenizer.json`；电脑上副本在 `C:\Users\Zhang\WorkBuddy AI\2026-12-16-16-09-03\semantic_work\` |
| X 注意 | OCR 引擎依赖已加入 `app/build.gradle.kts`（mlkit + kotlinx-coroutines-play-services） |

---

## 六、待办清单（按优先级）

- [ ] **P0 修 bug**：让 OCR 读出的图片文字真正进入 `asset_chunks` 向量表，搜出图片（见第四节）。
- [ ] P1 验证：adb 安装 → 打开 App 触发 OCR → 搜"白娘子 许仙"等已知内容，确认图片结果出现。
- [ ] P1 处理失效 URI：约 1598 张图片是旧 MediaStore 地址（大 ID），文件已删/变更，OCR 会 FileNotFound；代码已标记跳过不重试，可考虑用 displayName 重新匹配现有媒体库或提示用户重扫。
- [ ] P2 发热策略：OCR 每次最多跑 6 分钟，App 启动时自动触发；如用户反馈发烫，改为仅在充电+空闲时跑。
- [ ] P2 图片纯画面：无文字的照片目前只能靠文件夹名（如"A4古装汉服"）做描述，无本地视觉模型；如需"看图识物"另议。
- [ ] P3 更新 README 说明语义搜索与图片 OCR 用法。

---

## 七、关键结论（别重复踩坑）

1. **语义模型和方案是对的**，实测模糊查询能跨字面命中（见第三节证据），问题只在"图片文字没进向量索引"这一环。
2. **API 与本方案是结合关系**：本地负责"找资料"，把命中片段塞进提示词，再交给用户配的 DeepSeek API 回答。API 配置没动过。
3. 用户的 DeepSeek 渠道：`api.deepseek.com` / `deepseek-flash`（OpenAI 兼容协议），密钥加密存在 App 私有 SharedPreferences，不在仓库里。
