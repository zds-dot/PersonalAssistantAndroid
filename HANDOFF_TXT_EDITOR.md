# 交接表 — TXT 编辑器重写（给接手 AI）

> 日期：2026-12-19
> 目的：让下一个接手这个仓库的 AI 快速看懂 **TXT 编辑页为什么重写、改了什么、代码里有哪些不能破坏的约定、哪些坑已经踩过**。
> 用户沟通偏好：讲大白话，少术语；不要再拿平板做没验证过的操作，用户对"改了却不好用"很敏感。

---

## 一、当前仓库状态

| 项目 | 值 |
|---|---|
| 仓库 | `zds-dot/PersonalAssistantAndroid`（私有），分支 `main` |
| 编辑器核心提交 | `bd01f76` Rewrite TXT editor on Compose lazy list and fix tap-to-edit with IME |
| 报告 / 文档提交 | `71a8919` Add TXT editor rewrite report；本文件所在提交为最新 |
| 之前的相关提交 | `ef434bd`（首版 TXT 编辑器，WebView）、`84b7e72`、`83a1e4d`、`05c8968` |
| APK 同步方式 | 推送到 `main` 后 GitHub Actions（`.github/workflows/build-apk.yml`）自动 `assembleDebug` 并发布 Release：`apk-build-<run_number>`，资产名 `app-debug.apk`。**不需要把 APK 提交进 git**（单文件 164MB，超过 GitHub 100MB 限制）。 |

相关文档：
- `TXT_EDITOR_REWRITE_REPORT.md` —— 面向人的说明报告（现象、根因、改动、验证）。
- 本文件 `HANDOFF_TXT_EDITOR.md` —— 面向接手 AI 的交接表（代码地图 + 约定 + 踩坑记录）。

---

## 二、用户诉求（原话意思）

1. TXT 编辑页上下滑动"往下一滑就自动弹回去"，长篇小说滑半天不动，非常卡。
2. 后来改版后："连个输入法都弹不出来，什么修改都不行"。
3. 再后来："弹输入法的时候都卡成马赛克了"。
4. 用户最后要求：把改动写成说明，并让 **源码 + APK + 交接文档** 都同步到 GitHub，方便其他 AI 看懂改了什么。

---

## 三、改了什么（文件级地图）

### 1. `app/src/main/java/com/example/personalassistant/TxtEditorModel.kt`（新增，无 Android 依赖）

纯数据模型 + 旧格式互转，是整个编辑器的地基。

| 类型 / 函数 | 作用 |
|---|---|
| `TxtSpan(start, end, text, bold, italic, underline, colorArgb, sizePx)` | 一段同样式文字。**`text` 直接存在 span 上**（长度必须等于 `end - start`），段落文本 = 各 span 文本拼接。 |
| `TxtBlock(kind, spans, align, newline, version)` | 一个段落。`kind` 为 `div`(正文) / `h1`(大目录) / `h2`(小目录)；`newline=true` 表示空行且 `spans` 必须为空；`version` 每次修改递增，用于让 Compose 只重组改动的行。 |
| `plain` / `isHeading` / `textLength()` | 段落的纯文本（`spans.joinToString("") { it.text }`）、是否目录、字符数。 |
| `TxtEditorModel.parseHtml(html)` | 解析旧 WebView 版 sidecar HTML（`div/p/h1/h2/h3..h6/br/b/strong/i/em/u/ins/span/font/a`、`style` 里的 `font-weight/font-style/text-decoration/color/font-size(px|em|rem|%)`、`text-align`、HTML 实体）。 |
| `blocksFromText(text)` | 纯文本按 `\n` 切段，空行 → `newline=true` 块。 |
| `blocksFromSidecar(html, originalText)` | 行结构完全一致才用 sidecar 样式，不一致（TXT 被外部改过）回退纯文本。 |
| `toHtml(blocks)` | 还原旧格式 HTML，保证阅读页目录解析兼容（`headings` 的 `t`/`l`）。 |
| `fullText(blocks)` / `glyphs(block)` | 拼回整篇纯文本（`\n` 连接）；把段落展开成逐字符 glyph（合并目录加粗、应用默认字号）。 |
| `naturalSize(kind)` / `FONT_SIZES` | 正文 18 / 小目录 24 / 大目录 30（px）；可选字号 `12,15,18,21,25,30,36`。 |

### 2. `app/src/main/java/com/example/personalassistant/TxtEditorState.kt`（新增，只依赖 Compose runtime 状态委托）

编辑状态机：段落列表、选择/光标、撤销重做、格式、文本编辑、保存载荷。

- 模式：`EditorMode.BROWSE / SELECT / EDIT`；光标/选区用 `DocPos(block, offset)`。
- 关键字段：`blocks`、`mode`、`dirty`、`charCount`（含段落间换行）、`structureVersion`（段落增删时递增）、`canUndo/canRedo`、`anchor/head`、`pendingBold/Italic/Underline/Color/SizePx`（待用样式，粘滞）。
- 格式：`toggleBold/Italic/Underline`、`setColor`、`setSize`、`setBlockKind`（正文/大目录/小目录）、`setAlign`、`clearFormat`。
- 文本：`replaceSelection(text)`（段内替换、跨段替换、多行粘贴/换行拆分）、`deleteBackward()`、`deleteForward()`、`undo()`、`redo()`。
- 输出：`payload()` 生成与原保存协议一致的 `{ text, html, headings }` JSON（`org.json` 只在 `payload()` 里用到）。
- 内部 span 运算：`normalize / mapRange / cutSpans / removeRange / insertRun / allSelected`。

### 3. `app/src/main/java/com/example/personalassistant/TextAssetEditor.kt`（重写）

UI + 文件读写，已完全移除 WebView。

- `TxtEditorScreen`：加载/保存/错误处理、进入编辑 `enterEdit`、退出 `leaveEdit`、`BackHandler`（返回顺序：关弹窗 → 保存中忽略 → 退出编辑 → 取消选择 → 关页面）、IME 弹出后一次性保持段落可见的 `LaunchedEffect(editFocusTick)`。
- `TxtEditorDocument`：`LazyColumn` + `items(count = blocks.size, key = { it }, contentType = { "txt-block" })`，按段虚拟化。
- `TxtBlockRow`：显示模式 `Text(annotated)`；编辑模式 `BasicTextField`（仅该段）。`value` 用 `remember(index)`（**不要按 `block.version` 做 key**，否则每打一个字就重建输入框、打断输入法组合），外部变化靠 `LaunchedEffect(block.version)` 回写。
- `Modifier.blockGestures`：**自己用 `withTimeoutOrNull(longPressTimeoutMillis)` 监听指针**——抬手且在 slop 内 → `onTap`；移动超 slop → 不消费、交给 `LazyColumn` 原生滚动；超时未动 → `onLongPress` + `drag` 拖选。
- 跨段拖选：`TxtEditorDocument` 里 `onDrag` 用 `listState.layoutInfo.visibleItemsInfo` 把手指视口坐标换算到目标段落，拖出起始段时整段纳入。
- 工具栏 `TxtEditorToolbar`：B/I/U、A−/A+、清除格式、正文/大目录/小目录、左/中/右对齐、撤销/重做、复制/粘贴/全选/光标/删除、11 色。
- 文件工具：`loadTxtEditorContent`、`decodeTxtBytes`（BOM / UTF-16 / UTF-8 严格校验 / GB18030）、`normalizeEditedText`、`sidecarFile`（`filesDir/txt_formats/<id>.json`）、`textHash`（MD5）、`saveEditorSidecar`。
- `TxtEditorActivity`：独立 Activity，Room 数据库 + `TxtEditorScreen`，`adjustResize`。

### 4. `app/src/test/java/com/example/personalassistant/TxtEditorModelTest.kt`（新增，留档）

JUnit 形式的模型/状态测试（离线环境没接上 Gradle 的 junit 依赖，仅作参考与后续接入）。实际跑通的是临时目录 `_edcheck/` 里的纯 JVM 断言程序（未提交）。

---

## 四、不能破坏的约定（模型不变量）

接手后改 `TxtEditorState` / `TxtEditorModel` 必须保持：

1. 每个非空段落：`spans` 连续、从 0 开始、`spans[k].start == 上一个 span 的 end`、最后一个 `end == plain.length`；`span.text.length == end - start`；`plain == spans.joinToString("") { it.text }`。
2. `newline = true` 的段落 `spans` 必须为空、`plain` 为空；`newline = false` 且文本非空。
3. `spans` 的 `start/end` 是**段内绝对偏移**（不是相对上一个 span）。`cutSpans` 的 `shift` 参数决定结果从 0 开始还是保留原偏移，用错就会出现"样式整体错位 / 文字重复"。
4. 拆分/合并段落时，样式随文字走（`mergeUp` 会把后段 span 平移 `prevLen`）。
5. 改段落结构（增删段）用 `commitStructural`（递增 `structureVersion`），只改段内用 `commitSameShape`。
6. `payload()` 的 `text` 是 `fullText(blocks)`（`\n` 连接），`html` 必须能被 `parseHtml` 往返，`headings` 只收 `isHeading` 且 `plain.trim()` 非空的段落，`l` 字段为 `h1`/`h2`。

---

## 五、已经踩过的坑（别再犯）

1. **`awaitLongPressOrCancellation` 之后不要再等抬手**：它会在抬手时消耗事件并返回 `null`，后续 `awaitFirstUp...` 永远等不到 → 轻点永远不触发、输入法永远弹不出来。当前 `blockGestures` 自己用 `withTimeoutOrNull` 轮询指针事件，同时拿到"抬手位置（轻点）"和"超时（长按）"。
2. **不要在 `onTextLayout` 里滚动列表**：键盘弹出 → 窗口缩放 → 重排 → 又滚动，形成每帧滚动循环，就是"卡成马赛克"的来源之一。现在是 `BringIntoViewRequester` + `TxtEditorScreen` 里 `LaunchedEffect(editFocusTick)` 延时一次性滚动。
3. **不要在组合期读输入法高度**（`WindowInsets.ime.getBottom`）：键盘动画期间每一帧都会重组整页。需要感知 IME 时用 `snapshotFlow`/回调，不要直接在 composable 里读。
4. **`BasicTextField` 的 `value` 不要以 `block.version` 为 remember key**：每次输入 version 都变，输入框被重建，中文输入法组合被打断。当前 `remember(index)`，自己的输入保留 `newValue`（含 composition），只有外部变化才通过 `LaunchedEffect(block.version)` 回写。
5. **跨段替换时首尾都会拼输入的文字**：`replaceSelection` 里 `pieces.size == 1`（跨段替换但输入不含换行）时，尾部段落不能再前置一次 `lastPiece`，否则文字出现两次。已修，改这段时先跑测试。
6. **`mapRange` 切 span 必须同时切 `text`**：曾经只切 start/end 没切文本，导致格式化后整段文字重复。
7. **输入后的待用样式**：`replaceSelection` 结尾会把 pending 设为"刚输入文字（或光标前一个字符）的样式"，这样加粗后面继续输入仍是加粗；不要改回 `clearPending()`。
8. **`TxtSpan.text` 的默认值是空串**：手动构造 `TxtSpan` 必须传文本，否则 `plain` 会少字。测试里已加 `valid(st)` 不变量检查函数，改状态层后建议先跑。
9. **`clearFormat` 只在选区覆盖整段时清段落级属性**（目录级别、对齐），局部清格式只清行内样式。

---

## 六、怎么验证

### 纯 JVM 断言测试（不依赖设备，改模型/状态后先跑）

`_edcheck/` 是临时目录（未提交），里面 `Model.kt`/`State.kt` 是从源码去掉 Compose/Android import 的副本（`sync.py` 生成），`Main.kt` 是断言程序。没有 `kotlinc` 时用 Gradle 缓存里的 `kotlin-compiler-embeddable-2.0.21.jar` 直接跑 `org.jetbrains.kotlin.cli.jvm.K2JVMCompiler`，classpath 需要补：`kotlin-stdlib`、`kotlinx-coroutines-core-jvm`、`org.jetbrains:annotations`（13.0 即可）。`Json.kt` 是 `org.json` 的测试替身。

覆盖点：HTML 往返、旧 sidecar 解析、内容漂移回退、转义、B/I/U/颜色/字号/对齐/目录级别、清除格式、插入/拆分/合并/退格/前删/跨段替换/多行粘贴、撤销、字数统计、payload 结构、2 万段大文档（解析+序列化约 0.8s，局部格式化+插入约 12ms）。

### 构建与装机

```powershell
# JDK 17 不在 PATH，需先设 JAVA_HOME
$env:JAVA_HOME = "C:\Users\Zhang\.gradle\codex-toolchains\temurin17\jdk-17.0.21.1+2"
.\gradlew.bat :app:assembleDebug --offline
# 平板：Xiaomi 24018RPACC，serial 5a6ca3e4
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

### 已做过的真机验证

- 434KB / 22 万字 TXT 打开正常，连续上滑流畅、松手不回弹。
- 轻点段落出现光标并弹出输入法（`adb shell dumpsys input_method | grep mInputShown` → `true`）。
- 测试期间未点"确认"，没有改动用户书籍内容。

### 没验证到位的

- 键盘滑入动画的流畅度没有用肉眼确认（用户在真机上反馈过卡）。本机 `gfxinfo` 空闲页面也会报 1s 级帧耗时，数据不可信，别拿它当结论。
- 中文输入法组合输入（拼音选词）在真机上没有完整走过一遍，只用 `adb input text` 验证了 ASCII 输入与退格。

---

## 七、已知限制 / 下一步建议

1. 编辑态下 `BasicTextField` 只显示纯文本（不显示行内样式），退出编辑后恢复带样式显示。要所见即所得可改成 `TextFieldValue(AnnotatedString)`，但要注意光标偏移映射。
2. 跨段拖选按"整段纳入"，段内才是精确字符偏移。
3. 键盘弹出后保持段落可见用的是 `delay(320)` 的延时一次性滚动，机型键盘动画时长不同可能需要微调；更稳的方案是监听 IME 可见性回调而不是在组合期读 inset。
4. 大段删除/粘贴会重建 `blocks` 列表（O(段落数) 拷贝），对几十万字的书仍是毫秒级；如果以后要编辑超长单段文本，需要再优化。
5. 用户对平板被自动化操作比较反感：除非用户明确要求，不要长时间用 `adb input` 占用设备；测试后记得把应用恢复到前台或退出。
