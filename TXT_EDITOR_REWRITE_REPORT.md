# TXT 编辑器重写说明报告

- 日期：2026-12-19
- 适用版本：`bd01f76 Rewrite TXT editor on Compose lazy list and fix tap-to-edit with IME`
- 涉及文件：
  - `app/src/main/java/com/example/personalassistant/TextAssetEditor.kt`（重写）
  - `app/src/main/java/com/example/personalassistant/TxtEditorModel.kt`（新增）
  - `app/src/main/java/com/example/personalassistant/TxtEditorState.kt`（新增）
  - `app/src/test/java/com/example/personalassistant/TxtEditorModelTest.kt`（新增，留档）

## 一、问题现象

1. 长篇小说在 TXT 编辑页上下滑动时严重卡顿，手指滑半天页面不动，或者往下一滑就自动弹回原位。
2. 改版为 Compose 列表后，轻点段落没有任何反应：不出现光标、不弹输入法，无法输入或修改。
3. 输入法弹出时画面卡成“马赛克”，键盘动画期间掉帧严重。

## 二、根因分析

### 1. 旧实现的滑动卡顿与回弹

旧编辑器是单个 Android `WebView` + `contenteditable`，整本小说（数十万字）是一个巨大的可编辑文本节点。滚动时 WebView 需要对整棵可编辑 DOM 做命中测试与重排，触摸事件被 JS/焦点逻辑干扰，因此既卡又容易在手指抬起后被光标“拉回”原位。

### 2. 新实现轻点无反应

段落手势最初使用 `awaitLongPressOrCancellation` 判断长按，超时前抬手时该函数会消耗掉抬手事件并返回 `null`；之后的逻辑再等待“抬手”就永远等不到，导致轻点事件永远不触发，自然无法进入编辑、也不会弹输入法。

### 3. 输入法弹出时卡顿

- 编辑框的 `onTextLayout` 里每次排版都会调用 `onScrollToKeep`，内部通过 `listState.scrollBy` 滚动列表；键盘弹出引起窗口缩放 → 重新排版 → 再次滚动，形成每帧滚动 + 重排的循环。
- 界面组合阶段直接读取输入法高度（`WindowInsets.ime.getBottom`），键盘滑入动画期间每一帧都会让整个编辑页重组。
- 编辑框的 `value` 以 `block.version` 为 remember key，每输入一个字符都会重建输入框状态，打断输入法组合。

### 4. 模型层缺陷（由纯 JVM 断言测试发现）

- 同段内换行拆分时，后半段段落的 span 偏移没有归零，造成后续删除、格式化错位。
- 跨段选中后直接输入字符时，输入的文字在首尾两段各插入一次。
- 每次输入后待用样式被清空，导致在加粗文字后继续输入时丢失加粗。
- 字数统计没有计入段落间的换行符。
- `mapRange` 拆分 span 时把整段文字复制到每个分片，格式化后段落文本重复。

## 三、改动内容

### 1. 架构：WebView → Compose 原生虚拟化列表

- 文档被拆成段落列表 `List<TxtBlock>`，每个段落自带文本与样式段（`TxtSpan(start, end, text, bold, italic, underline, colorArgb, sizePx)`）。
- 编辑页使用 `LazyColumn` 按段虚拟化渲染，只对屏幕内的段落做排版与绘制；段落的 `version` 变化时才重新组合该行。
- 每个字符的最终样式由 `TxtEditorModel.glyphs(block)` 合并段落默认样式后交给 `AnnotatedString` 绘制。

### 2. 数据模型 `TxtEditorModel`

- 解析旧 WebView 版 sidecar HTML：`<div>/<p>/<h1>/<h2>/<h3..h6>/<br>/<b>/<strong>/<i>/<em>/<u>/<ins>/<span>/<font>/<a>`，`style` 中的 `font-weight / font-style / text-decoration / color / font-size(px|em|rem|%)`、`text-align`、HTML 实体。
- `blocksFromSidecar(html, originalText)`：行结构与纯文本完全一致时采用 sidecar 样式，不一致（TXT 被外部修改）时回退纯文本。
- `toHtml(blocks)`：还原旧格式 HTML，保持阅读页目录解析兼容（`headings` 的 `t` / `l` 字段）。
- 纯文本读写保留 BOM / UTF-16 / UTF-8 / GB18030 检测逻辑。

### 3. 编辑状态机 `TxtEditorState`

- 三种模式：`BROWSE`（浏览）、`SELECT`（长按拖选）、`EDIT`（段落内编辑）。
- 撤销 / 重做栈（最多 60 步），结构变化时递增 `structureVersion`。
- 行内格式：加粗、斜体、下划线、文字颜色、字号；段落格式：正文 / 大目录 / 小目录、左中右对齐、清除格式。
- 待用样式（pending style）粘滞：选中文字时同步，光标处输入沿用刚输入文字的样式。
- 文本编辑：段内替换、跨段替换、拆分段落、合并段落、退格 / 前删、多行粘贴。
- `payload()` 输出与原保存协议一致：`{ text, html, headings }`。

### 4. 界面与交互 `TextAssetEditor.kt`

- **滚动手势**：重写 `blockGestures`——按下后自行监听指针：抬手且在触摸阈值内 → 轻点；移动超过阈值 → 不消费事件，交给 `LazyColumn` 原生滚动；静止超过长按阈值 → 触发选词并跟随拖动。
- **跨段拖选**：拖出起始段落边界时按视口坐标换算目标段落，整段纳入选区。
- **轻点编辑**：轻点段落进入 `EDIT` 模式，该段替换为 `BasicTextField`，请求焦点并弹出输入法；输入框状态只按段落下标 remember，输入法组合不被打断；外部变化（撤销、工具栏、删除）通过 `block.version` 回写。
- **键盘弹出后的可见性**：去掉 `onTextLayout` 内的滚动循环，改为进入编辑后延时一次性把正在编辑的段落滚入可视区域。
- **工具栏**：B/I/U、A−/A+、清除格式、正文/大目录/小目录、左/中/右对齐、撤销/重做、复制/粘贴/全选/光标/删除、11 种文字颜色。
- **保存**：纯文本写回原 TXT（保留原编码与结尾换行），格式写入 `filesDir/txt_formats/<id>.json`，阅读页目录同步。

## 四、验证情况

- 纯 JVM 断言测试（模型 + 状态机，不含 Compose）：覆盖 HTML 往返、旧 sidecar 解析、内容漂移回退、转义、各类格式操作、插入/拆分/合并/删除/跨段替换/多行粘贴、撤销、清除格式、字数统计、payload 结构，以及 2 万段大文档的解析与局部编辑性能（解析+序列化约 0.8s，局部格式化+插入约 12ms）。结果：**ALL OK**。
- Android 工程离线编译通过（`assembleDebug`）。
- 平板（小米平板 6，`24018RPACC`）实测：
  - 434KB / 22 万字 TXT 打开正常，连续上滑流畅、松手后不回弹；
  - 轻点段落出现光标并弹出输入法（`mInputShown=true`）；
  - 测试过程中未点击“确认”，未保存任何修改。
- 尚未确认：键盘滑入动画的流畅度未用肉眼确认；本机 `gfxinfo` 在空闲页面也会给出异常帧耗时，数据不足以作为卡顿证据。

## 五、已知限制与后续建议

- 编辑态下 `BasicTextField` 仅显示纯文本（不显示行内样式），退出编辑后恢复带样式显示。
- 拖选跨段时按整段选中，段内为精确字符偏移。
- 如需进一步优化键盘动画，可考虑把编辑段改为 `AnnotatedString` 输入框、或将输入法弹出后的滚动改为 `BringIntoViewRequester` 的一次性请求。
- 建议在真机用肉眼确认输入法弹出与长文本连续快速滑动的手感。
