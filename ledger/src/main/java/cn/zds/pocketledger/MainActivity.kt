package cn.zds.pocketledger

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

internal val IncomeColor = Color(0xFF176842)
internal val ExpenseColor = Color(0xFFB3262E)
private val Accent = Color(0xFF4C4197)
private val Teal = Color(0xFF14666C)
private val Ink = Color(0xFF222A34)
private val Paper = Color(0xFFF6F5FB)

@Composable
fun LedgerPage(model: LedgerViewModel) {
    MaterialTheme(colorScheme = lightColorScheme(
        primary = Accent, background = Paper, surface = Color.White,
        onSurface = Ink, onBackground = Ink, secondary = Teal,
        secondaryContainer = Color(0xFFE4F4F3), tertiary = Color(0xFF865421),
        outline = Color(0xFF8276A5)
    )) { LedgerScreen(model) }
}

@Composable
private fun LedgerScreen(model: LedgerViewModel) {
    val context = LocalContext.current
    val entries by model.entries.collectAsState()
    val categoryContext = LocalContext.current
    val categoryBook = remember(categoryContext) { CategoryBook(categoryContext) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<Kind?>(null) }
    val today = LocalDate.now()
    var year by rememberSaveable { mutableIntStateOf(today.year) }
    var monthNumber by rememberSaveable { mutableIntStateOf(today.monthValue) }
    var day by rememberSaveable { mutableIntStateOf(0) }
    val period = LedgerPeriod(year, monthNumber, day)
    val periodEntries = remember(entries, period) { entries.filter { period.matches(it.date) } }
    var summaryDetail by rememberSaveable { mutableStateOf<SummaryDetail?>(null) }
    val month = YearMonth.of(year, if (monthNumber == 0) today.monthValue else monthNumber)
    val previewDay = when {
        day != 0 -> month.atDay(day)
        YearMonth.from(today) == month -> today
        else -> month.atDay(1)
    }
    fun changePeriod(value: LedgerPeriod) {
        year = value.year
        monthNumber = value.month
        day = value.day
        selectedCategory = null
    }
    BackHandler(settings || selectedCategory != null || query.isNotEmpty() || filter != null) {
        when {
            settings -> settings = false
            query.isNotEmpty() -> query = ""
            selectedCategory != null -> {
                selectedCategory = null
                expanded = true
            }
            else -> filter = null
        }
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingItems by model.captures.collectAsState()
    val activeCaptures by CaptureProcessor.active.collectAsState()
    val pendingCapture = pendingItems.firstOrNull { it.id == pendingId }
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun notice(message: String) { scope.launch { snackbar.showSnackbar(message) } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!settings) Column(Modifier.imePadding().navigationBarsPadding()) {
                QuickPad(model, categoryBook, previewDay, saved = { date ->
                    notice("已记入 ${date.monthValue} 月 ${date.dayOfMonth} 日")
                }, failed = { notice("保存失败") })
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 780.dp).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (settings) "设置" else "青账", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 6.dp), maxLines = 1, softWrap = false)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            if (!settings) {
                                TextButton(onClick = { pendingId = null; creating = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("文字记账") }
                                pendingItems.firstOrNull()?.let { latest ->
                                    TextButton(onClick = { pendingId = latest.id; creating = true }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                        Text("待整理 ${pendingItems.size}")
                                    }
                                }
                                TextButton(onClick = {
                                val current = LocalDate.now()
                                changePeriod(LedgerPeriod(current.year, current.monthValue, current.dayOfMonth))
                                }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("今天") }
                            }
                            TextButton(onClick = { settings = !settings }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(if (settings) "返回账本" else "设置") }
                        }
                        }
                    }
                }
                if (!settings) {
                    item { PeriodHeader(period, expanded, { expanded = !expanded }, ::changePeriod) }
                    item { Summary(totals(periodEntries)) { summaryDetail = it } }
                    if (expanded) {
                        item {
                            SwipeCalendar(month, entries, day, today, moveMonth = { offset ->
                                val next = month.plusMonths(offset.toLong())
                                if (next.year in 1..9999) changePeriod(LedgerPeriod(next.year, next.monthValue, 0))
                            }) { chosen ->
                                changePeriod(LedgerPeriod(year, month.monthValue, chosen))
                            }
                            Text("分类净支出", style = MaterialTheme.typography.titleMedium)
                        }
                        val groups = periodEntries.filter { it.kind == Kind.EXPENSE || it.kind == Kind.REFUND }
                            .groupBy(Entry::category).mapValues { totals(it.value).expense }
                            .entries.sortedWith(compareBy { item ->
                                categoryBook.list(Kind.EXPENSE).indexOf(item.key).takeIf { it >= 0 } ?: Int.MAX_VALUE
                            })
                        if (groups.isEmpty()) item { Text("该时段暂无支出。") } else item { ExpensePie(groups) }
                        items(groups, key = { "category:" + it.key }) { group ->
                            Card(onClick = { selectedCategory = group.key; filter = null; expanded = false }, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    val chartIndex = groups.filter { it.value > 0 }.indexOf(group)
                                    Text(group.key, color = if (chartIndex >= 0) chartColors[chartIndex % chartColors.size] else Ink)
                                    Text(money(group.value))
                                }
                            }
                        }
                    }

                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(query, { query = it }, Modifier.weight(1f),
                                placeholder = { Text("搜索流水") }, singleLine = true)
                            val searchKinds = filter?.let { listOf(it) } ?: listOf(Kind.EXPENSE, Kind.INCOME, Kind.TRANSFER)
                            val used = entries.filter { entry ->
                                filter == null || filter == entry.kind ||
                                    (filter == Kind.EXPENSE && entry.kind == Kind.REFUND)
                            }.map(Entry::category)
                            var categorySearch by remember { mutableStateOf(false) }
                            Box {
                                OutlinedButton(onClick = { categorySearch = true }, modifier = Modifier.widthIn(max = 144.dp)) {
                                    Text(selectedCategory ?: "分类", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }
                                CategorySearchMenu(categoryBook, searchKinds, used, selectedCategory, categorySearch, {
                                    categorySearch = false
                                }) { choice ->
                                    selectedCategory = choice
                                    categorySearch = false
                                }
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(null, Kind.EXPENSE, Kind.INCOME).forEach { kind ->
                                FilterChip(filter == kind, { if (kind != filter) selectedCategory = null; filter = kind }, { Text(kind?.label ?: "全部") })
                            }
                        }
                    }
                    if (selectedCategory != null) item {
                        FilterChip(true, { selectedCategory = null }, { Text("${selectedCategory} ×") })
                    }
                    item {
                        Text("全部流水", style = MaterialTheme.typography.titleMedium)
                    }
                    val visible = entries.filter { entry ->
                            (selectedCategory == null || entry.category == selectedCategory) &&
                            (filter == null || filter == entry.kind || (filter == Kind.EXPENSE && entry.kind == Kind.REFUND)) &&
                            listOf(entry.title, entry.category, entry.note).any { it.contains(query.trim(), ignoreCase = true) }
                    }
                    if (pendingItems.isNotEmpty()) item {
                        Text("待整理流水 · ${pendingItems.size}", style = MaterialTheme.typography.titleMedium)
                    }
                    items(pendingItems, key = { "capture-${it.id}" }) { capture ->
                        Card(onClick = { pendingId = capture.id; creating = true }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        if (capture.id in activeCaptures) "AI 整理中…" else if (capture.draft == null) "待整理的截图" else "待确认账目",
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        enabled = capture.id !in activeCaptures,
                                        onClick = { model.retryCapture(capture.id, capture.text) },
                                    ) { Text("AI 整理") }
                                }
                                Text(capture.reason, style = MaterialTheme.typography.bodySmall)
                                capture.draft?.let { data ->
                                    val draft = remember(data) { ReceiptDraft.decode(data) }
                                    Text(capture.text.take(120).ifBlank { "未读到原文" }, maxLines = 2, style = MaterialTheme.typography.bodySmall)
                                    Text(listOf(draft.title, draft.amount.takeIf { it.isNotBlank() }?.let { "¥$it" }.orEmpty(),
                                        draft.direction?.label.orEmpty(), draft.category, draft.date)
                                        .filter(String::isNotBlank).joinToString(" · ").ifBlank { "点开手动填写" },
                                        fontWeight = FontWeight.SemiBold)
                                    if (draft.warning.isNotBlank()) Text(draft.warning, color = MaterialTheme.colorScheme.error)
                                }
                                CapturePicture(capture.id)
                            }
                        }
                    }
                    if (visible.isEmpty() && pendingItems.isEmpty()) item { Text(if (periodEntries.isEmpty()) "该时段暂无流水。" else "没有符合条件的流水。") }
                    items(visible, key = Entry::id) { entry ->
                        EntryCard(entry) { editorId = entry.id }
                    }
                } else {
                    item {
                        Text("青账 0.2.16", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(12.dp))
                        Text("确认悬浮记账后，整屏截图和 OCR 原文会一起发给助手当前的图片模型。")
                        Spacer(Modifier.height(8.dp))
                        Text("此版本暂无备份与还原功能。卸载应用或清除应用数据会删除本机流水。")
                        HistoricalBillImport(model, categoryBook, period, previewDay)
                    }
                }
            }
        }
    }
    if (creating && (pendingId == null || pendingCapture != null)) {
        key(pendingId ?: "create") {
            val pending = pendingCapture
            val captureBusy = pending?.id in activeCaptures
            TextLedgerDialog(
                pending = pending, defaultDate = previewDay, book = categoryBook,
                close = { creating = false },
                captureBusy = captureBusy,
                retry = pending?.let { capture -> { corrected -> model.retryCapture(capture.id, corrected) } },
                discard = pending?.let { { model.discardCapture(it.id); creating = false } },
            ) { rows, done ->
                val afterSave: (Int?) -> Unit = { count ->
                    val ok = count != null
                    done(ok)
                    if (ok) {
                        val firstDate = LocalDate.parse(rows.first().date)
                        if (rows.none { period.matches(it.date) }) {
                            val singleDay = rows.all { it.date == firstDate.toString() }
                            changePeriod(LedgerPeriod(firstDate.year, firstDate.monthValue, if (singleDay) firstDate.dayOfMonth else 0))
                        }
                        creating = false
                        notice(if (count == 0) "已有相同流水，已跳过" else "新增 " + count + " 笔")
                        settings = false
                        filter = null
                        query = ""
                    }
                }
                if (pending == null) model.import(rows, afterSave)
                else model.confirmCapture(pending.id, rows.single()) { count ->
                    if (count == -1) done(false) else afterSave(count)
                }
            }
        }
    }
    summaryDetail?.let { detail ->
        val matching = remember(periodEntries, detail) { periodEntries.filter { detail.includes(it.kind) } }
        AlertDialog(
            onDismissRequest = { summaryDetail = null },
            title = { Text("${detail.label}明细") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${period.label} · ${matching.size} 笔")
                    if (matching.isEmpty()) Text("该时段没有对应的流水")
                    else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(matching, key = { it.id }) { entry ->
                            EntryCard(entry) {
                                summaryDetail = null
                                editorId = entry.id
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { summaryDetail = null }) { Text("关闭") } }
        )
    }
    val editing = entries.firstOrNull { it.id == editorId }
    if (editing != null && deleting == null) key(editing.id) {
        EntryDialog(editing, categoryBook, { editorId = null }, { rows, done ->
            model.save(rows) { ok -> done(ok); if (ok) editorId = null }
        }, { deleting = editing })
    }
    deleting?.let { target ->
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) deleting = null },
            title = { Text("删除这笔流水？") },
            text = { Text(target.title) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    model.delete(target) { ok ->
                        busy = false
                        deleting = null
                        if (ok) {
                            editorId = null
                            scope.launch {
                                if (snackbar.showSnackbar("流水已删除", "撤销", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                                    model.save(listOf(target)) { restored -> notice(if (restored) "已恢复流水" else "恢复失败") }
                                } else {
                                    target.captureId?.let { id ->
                                        withContext(Dispatchers.IO) { CaptureProcessor.photo(context, id).delete() }
                                    }
                                }
                            }
                        } else notice("删除失败")
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton({ deleting = null }, enabled = !busy) { Text("取消") } }
        )
    }
}

private enum class SummaryDetail(val label: String) {
    INCOME("收入"), EXPENSE("净支出"), BALANCE("结余");

    fun includes(kind: Kind): Boolean = when (this) {
        INCOME -> kind == Kind.INCOME
        EXPENSE -> kind == Kind.EXPENSE || kind == Kind.REFUND
        BALANCE -> kind != Kind.TRANSFER
    }
}

@Composable
private fun Summary(total: Totals, showDetail: (SummaryDetail) -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SummaryValue(SummaryDetail.INCOME.label, money(total.income), IncomeColor, Modifier.weight(1f)) { showDetail(SummaryDetail.INCOME) }
            SummaryValue(SummaryDetail.EXPENSE.label, money(total.expense), ExpenseColor, Modifier.weight(1f)) { showDetail(SummaryDetail.EXPENSE) }
            SummaryValue(SummaryDetail.BALANCE.label, money(total.balance), Ink, Modifier.weight(1f)) { showDetail(SummaryDetail.BALANCE) }
        }
    }
}

@Composable
private fun SummaryValue(label: String, value: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.medium,
        color = color.copy(alpha = 0.08f), border = BorderStroke(1.dp, color.copy(alpha = 0.32f))) {
    Column(Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
        Text(value, style = MaterialTheme.typography.titleMedium, color = color, fontWeight = FontWeight.SemiBold)
    }
    }
}

private fun Entry.contentTitle(): String {
    val content = title.trim()
    val details = note.trim()
    return if (details.isBlank() || content.contains(details)) content
    else listOf(content, details).filter(String::isNotBlank).joinToString(" · ")
}

@Composable
private fun CapturePicture(id: String) {
    val context = LocalContext.current
    var open by remember(id) { mutableStateOf(false) }
    val bitmap by produceState<android.graphics.Bitmap?>(null, id, open) {
        value = withContext(Dispatchers.IO) {
            val path = CaptureProcessor.photo(context, id).path
            android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply {
                inSampleSize = if (open) 1 else 8
            })
        }
    }
    val picture = bitmap ?: return
    OutlinedButton(onClick = { open = true }) {
        Image(picture.asImageBitmap(), null, Modifier.size(32.dp))
        Spacer(Modifier.width(8.dp))
        Text("查看截图")
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("记账原图") },
        text = { Image(picture.asImageBitmap(), "记账原图", Modifier.fillMaxWidth().heightIn(max = 620.dp)) },
        confirmButton = { TextButton(onClick = { open = false }) { Text("关闭") } }
    )
}

@Composable
private fun EntryCard(entry: Entry, onEdit: () -> Unit) {
    val edge = if (entry.kind == Kind.EXPENSE) ExpenseColor else if (entry.kind == Kind.TRANSFER) Teal else IncomeColor
    OutlinedCard(onClick = onEdit, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, edge.copy(alpha = 0.35f))) {
        Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(entry.contentTitle(), fontWeight = FontWeight.SemiBold)
                Text("${entry.date} · ${entry.category} · ${entry.kind.label}", style = MaterialTheme.typography.bodySmall)
            }
            val sign = when (entry.kind) { Kind.EXPENSE -> "−"; Kind.INCOME, Kind.REFUND -> "+"; Kind.TRANSFER -> "" }
            val color = when (entry.kind) {
                Kind.EXPENSE -> ExpenseColor
                Kind.INCOME, Kind.REFUND -> IncomeColor
                Kind.TRANSFER -> Ink
            }
            Text(sign + money(entry.cents), color = color, fontWeight = FontWeight.SemiBold)
        }
        entry.captureId?.let { id -> Box(Modifier.padding(horizontal = 16.dp)) { CapturePicture(id) } }
        }
    }
}

@Composable
private fun TextLedgerDialog(
    pending: PendingCapture?, defaultDate: LocalDate, book: CategoryBook, close: () -> Unit,
    captureBusy: Boolean, retry: ((String) -> Unit)?, discard: (() -> Unit)?,
    save: (List<Entry>, (Boolean) -> Unit) -> Unit
) {
    val recognition = LocalContext.current.ledgerRecognition()
    val scope = rememberCoroutineScope()
    var input by rememberSaveable(pending?.id, pending?.text) { mutableStateOf(pending?.text.orEmpty()) }
    var preview by remember(pending?.text) { mutableStateOf<List<Entry>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val draft = remember(pending?.draft) { ReceiptDraft.decode(pending?.draft) }
    var title by rememberSaveable(pending?.draft) { mutableStateOf(draft.title) }
    var amount by rememberSaveable(pending?.draft) { mutableStateOf(draft.amount) }
    var kind by rememberSaveable(pending?.draft) { mutableStateOf(draft.direction) }
    var category by rememberSaveable(pending?.draft) { mutableStateOf(draft.category) }
    var date by rememberSaveable(pending?.draft) { mutableStateOf(draft.date) }
    var menu by remember { mutableStateOf(false) }
    val editing = !busy && !captureBusy
    AlertDialog(
        onDismissRequest = {
            if (!busy) {
                if (preview != null) preview = null else close()
            }
        },
        title = { Text(if (pending == null) "文字记账" else "核对账目") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pending?.let {
                    CapturePicture(it.id)
                    Text(if (captureBusy) "正在调用助手的 API 整理…" else if (it.draft == null) it.reason else "核对原图和五项内容后确认入账", color = MaterialTheme.colorScheme.primary)
                    Row {
                        retry?.let { action -> TextButton(onClick = { action(input) }, enabled = !captureBusy && !busy) { Text("AI 整理") } }
                        discard?.let { action -> TextButton(onClick = action, enabled = !captureBusy && !busy) { Text("丢弃截图") } }
                    }
                }
                Text(
                    if (pending == null) "识别时将文字发送到助手当前选中的 API。"
                    else "「AI 整理」会发送原文和该记录已有的截图。只有原文的旧记录会按文字整理。",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (pending == null) Text("未写日期时记入 $defaultDate", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(input, { input = it; preview = null; error = "" }, Modifier.fillMaxWidth(),
                    label = { Text(if (pending == null) "输入或粘贴一笔、多笔账单" else "OCR 原文") },
                    placeholder = { Text(if (pending == null) "早餐 12 元\n打车 18 元" else "可补充或更正原文") }, minLines = 2, maxLines = if (pending == null) 9 else 4, enabled = !busy && !captureBusy)
                if (pending != null) {
                    if (draft.warning.isNotBlank()) Text(draft.warning, color = MaterialTheme.colorScheme.error)
                    if (input.trim() != pending.text.trim()) Text("原文已修改，请核对下方内容或重新整理。")
                    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), enabled = editing,
                        label = { Text("账目内容") }, maxLines = 3)
                    OutlinedTextField(amount, { amount = it }, Modifier.fillMaxWidth(), enabled = editing,
                        label = { Text("金额（元）") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(Kind.EXPENSE, Kind.INCOME).forEach { option ->
                            FilterChip(kind == option, {
                                kind = option
                                if (category !in book.list(option)) category = ""
                            }, { Text(option.label) }, enabled = editing)
                        }
                        Box {
                            OutlinedButton({ menu = true }, enabled = editing && kind != null) {
                                Text(category.ifBlank { "选择分类" })
                            }
                            kind?.let { direction ->
                                CategoryPicker(book, direction, book.suggest(title, direction),
                                    category.ifBlank { null }, menu, { menu = false }) {
                                    category = it ?: book.suggest(title, direction)
                                }
                            }
                        }
                    }
                    OutlinedTextField(date, { date = it }, Modifier.fillMaxWidth(), enabled = editing,
                        label = { Text("交易日期（YYYY-MM-DD）") }, singleLine = true)
                }
                preview?.let { rows ->
                    Text("识别到 ${rows.size} 笔")
                    rows.forEach { row -> Text("${row.date} · ${row.title} · ${row.kind.label} ${money(row.cents)}") }
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (pending == null) TextButton(enabled = !busy && input.isNotBlank(), onClick = {
                val rows = preview
                if (rows == null) {
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            preview = recognition.parseText(input, defaultDate)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = "API 未返回可用账单，请检查渠道、网络和每笔金额后重试。"
                        } finally {
                            busy = false
                        }
                    }
                } else {
                    busy = true
                    save(rows) { ok ->
                        busy = false
                        if (!ok) error = "保存失败，请重试。"
                    }
                }
            }) { Text(if (busy && preview == null) "识别中…" else if (preview == null) "识别" else "入账") }
            else TextButton(enabled = editing, onClick = {
                val fields = draft.copy(title = title, amount = amount, direction = kind, category = category, date = date)
                val direction = kind
                val day = receiptDate(date)
                val value = cents(amount)
                if (fields.missing.isNotEmpty() || day == null || value == null || direction == null) {
                    error = "请补全或检查" + fields.missing.joinToString("、")
                } else if (category !in book.list(direction)) {
                    error = "请重新选择分类"
                } else {
                    error = ""
                    busy = true
                    val row = Entry(id = draft.entryId.ifBlank { pending.id }, title = title.trim(), cents = value,
                        kind = direction, category = category, date = day)
                    save(listOf(row)) { ok ->
                        busy = false
                        if (!ok) error = "保存未完成，请稍后重试。"
                    }
                }
            }) { Text("确认入账") }
        },
        dismissButton = {
            TextButton(onClick = { if (preview != null) preview = null else close() }, enabled = !busy) {
                Text(if (preview != null) "返回原文" else "取消")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntryDialog(
    entry: Entry, book: CategoryBook, close: () -> Unit,
    save: (List<Entry>, (Boolean) -> Unit) -> Unit, remove: (() -> Unit)? = null
) {
    var title by rememberSaveable { mutableStateOf(entry.contentTitle()) }
    var amount by rememberSaveable { mutableStateOf(BigDecimal.valueOf(entry.cents, 2).toPlainString()) }
    var date by rememberSaveable { mutableStateOf(entry.date) }
    var kind by rememberSaveable { mutableStateOf(entry.kind) }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(entry.category) }
    var categoryMenu by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun submit(rows: List<Entry>) {
        busy = true
        save(rows) { ok ->
            busy = false
            if (!ok) error = "保存失败，请重试。"
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("编辑流水") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                entry.captureId?.let { CapturePicture(it) }
                OutlinedTextField(title, { title = it }, label = { Text("账目内容") }, maxLines = 3)
                OutlinedTextField(amount, { amount = it }, label = { Text("金额（元）") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(Kind.EXPENSE, Kind.INCOME).forEach { option ->
                        FilterChip(kind == option, { if (kind != option) { kind = option; selectedCategory = null } },
                            { Text(option.label, color = if (option == Kind.INCOME) IncomeColor else ExpenseColor) })
                    }
                }
                Box {
                    val suggested = book.suggest(title, kind)
                    OutlinedButton({ categoryMenu = true }) { Text("分类　" + (selectedCategory ?: suggested)) }
                    CategoryPicker(book, kind, suggested, selectedCategory, categoryMenu, { categoryMenu = false }) {
                        selectedCategory = it
                    }
                }
                OutlinedTextField(date, { date = it }, label = { Text("日期（YYYY-MM-DD）") }, singleLine = true)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                error = ""
                val value = cents(amount)
                val day = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
                if (title.isBlank() || value == null || day == null || day.year !in 1..9999) {
                    error = "请输入内容、有效日期和大于零的金额，金额最多两位小数。"
                } else {
                    val row = Entry(title = title.trim(), cents = value, kind = kind,
                        category = selectedCategory ?: book.suggest(title, kind), date = day.toString())
                    submit(listOf(row.copy(id = entry.id, zone = entry.zone, captureId = entry.captureId)))
                }
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (remove != null) TextButton(remove, enabled = !busy) { Text("删除") }
                TextButton(close, enabled = !busy) { Text("取消") }
            }
        }
    )
}

@Composable
private fun QuickPad(
    model: LedgerViewModel, book: CategoryBook, date: LocalDate, saved: (LocalDate) -> Unit, failed: () -> Unit
) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val keyHeight = 42.dp + 24.dp * (fontScale - 1f)
    var content by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(Kind.EXPENSE) }
    var busy by remember { mutableStateOf(false) }
    var assigned by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val suggested = book.suggest(content, kind)
    val value = cents(amount)
    fun press(key: String) {
        amount = when {
            key == "⌫" -> amount.dropLast(1)
            key == "." && '.' !in amount -> if (amount.isEmpty()) "0." else "$amount."
            key == "." -> amount
            '.' in amount && amount.substringAfter('.').length >= 2 -> amount
            '.' !in amount && amount.length >= 9 -> amount
            amount == "0" -> key
            else -> amount + key
        }
    }
    Surface(color = Color(0xFFFAF8FF), border = BorderStroke(1.dp, Accent.copy(alpha = 0.22f))) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 780.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(Kind.EXPENSE, Kind.INCOME).forEach { choice ->
                        FilterChip(kind == choice, { if (kind != choice) assigned = null; kind = choice }, { Text(choice.label, color = if (choice == Kind.INCOME) IncomeColor else ExpenseColor) })
                    }
                    ScreenLedgerButton()
                    Spacer(Modifier.weight(1f))
                    Text(date.toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        content, { content = it }, Modifier.weight(1f),
                        placeholder = { Text("账目内容") },
                        singleLine = true, enabled = !busy
                    )
                    Box {
                        OutlinedButton(onClick = { choosing = true }, enabled = !busy,
                            modifier = Modifier.widthIn(max = 136.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                            Text(assigned ?: "分类", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        CategoryPicker(book, kind, suggested, assigned, choosing, { choosing = false }) { assigned = it }
                    }
                    Text("¥" + amount.ifEmpty { "0" }, modifier = Modifier.widthIn(max = 120.dp),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"),
                            listOf("7", "8", "9"), listOf(".", "0", "⌫")).forEach { keys ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                keys.forEach { key ->
                                    val keyColor = when (key) {
                                        "⌫" -> ExpenseColor
                                        "." -> Teal
                                        else -> Accent
                                    }
                                    OutlinedButton(
                                        { press(key) }, Modifier.weight(1f).height(keyHeight),
                                        enabled = !busy, contentPadding = PaddingValues(0.dp),
                                        border = BorderStroke(1.dp, keyColor.copy(alpha = 0.48f)),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = keyColor.copy(alpha = 0.08f), contentColor = keyColor
                                        )
                                    ) { Text(key, style = MaterialTheme.typography.titleLarge) }
                                }
                            }
                        }
                    }
                    Button(
                        onClick = {
                            val confirmed = cents(amount) ?: return@Button
                            busy = true
                            val title = content.trim().ifBlank { if (kind == Kind.INCOME) "日常收入" else "日常支出" }
                            model.save(listOf(Entry(title = title, cents = confirmed, kind = kind,
                                category = assigned ?: suggested, date = date.toString()))) { ok ->
                                busy = false
                                if (ok) {
                                    content = ""
                                    amount = ""
                                    assigned = null
                                    saved(date)
                                } else failed()
                            }
                        },
                        modifier = Modifier.weight(1f).height(keyHeight * 4 + 9.dp),
                        enabled = value != null && !busy,
                        border = BorderStroke(1.dp, Accent.copy(alpha = 0.45f)),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) { Text("确认", style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}

@Composable
private fun ScreenLedgerButton() {
    val context = LocalContext.current
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            context.startForegroundService(Intent(context, ScreenLedgerService::class.java).putExtra("projection", data))
        } else {
            android.widget.Toast.makeText(context, "未启动悬浮记账：没有授权全屏共享。", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    OutlinedButton(onClick = {
        if (Settings.canDrawOverlays(context)) {
            val manager = context.getSystemService(android.media.projection.MediaProjectionManager::class.java)
            val intent = if (android.os.Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            } else manager.createScreenCaptureIntent()
            capture.launch(intent)
            android.widget.Toast.makeText(context, "点青账红点先预览整屏和 OCR，确认后一起交给 AI。", android.widget.Toast.LENGTH_LONG).show()
        } else {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + context.packageName)))
            android.widget.Toast.makeText(context, "允许青账显示在其他应用上层后，返回再点一次。", android.widget.Toast.LENGTH_LONG).show()
        }
    }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("悬浮记账") }
}

@Composable
private fun HistoricalBillImport(model: LedgerViewModel, book: CategoryBook, period: LedgerPeriod, selectedDay: LocalDate) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<BillPreview?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var useApi by rememberSaveable { mutableStateOf(true) }
    var previewPeriod by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            val targetPeriod = period
            val targetDay = selectedDay
            val analyze = useApi
            scope.launch {
                try {
                    message = "正在读取账单…"
                    val parsed = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { readBillBytes(it) }
                            ?: throw java.io.IOException()
                        parseBill(bytes)
                    }
                    val categorized = if (analyze && parsed.rows.isNotEmpty()) {
                        message = "正在用助手当前模型分析账单…"
                        categorizeBill(parsed, book, context.ledgerRecognition()) { done, total ->
                            message = "AI 已分类 $done / $total 笔"
                        }
                    } else parsed
                    val selected = targetDay.toString()
                    preview = categorized.copy(rows = categorized.rows.map {
                        if (targetPeriod.matches(it.date)) it else it.copy(date = selected)
                    })
                    previewPeriod = "${targetPeriod.label}。超出所选范围的交易记到 $selected。"
                    message = ""
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: IllegalArgumentException) {
                    message = e.message ?: "无法识别账单，可关闭 AI 分类后重新选择文件。"
                } catch (_: java.io.IOException) {
                    message = "无法打开账单。"
                } catch (e: Exception) {
                    message = "AI 分类未完成。可以关闭 AI 分类重新导入。 ${e.message.orEmpty().take(120)}"
                } finally {
                    busy = false
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text("历史账单", style = MaterialTheme.typography.titleMedium)
    Text("导入范围：${period.label}")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Switch(checked = useApi, onCheckedChange = { useApi = it }, enabled = !busy)
        Text("用当前 AI 模型分类")
    }
    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) {
        Text("导入微信／支付宝 CSV")
    }
    if (message.isNotBlank()) Text(message)
    preview?.let { bill ->
        AlertDialog(
            onDismissRequest = { if (!busy) preview = null },
            title = { Text("核对账单") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(previewPeriod)
                    Text("可识别 ${bill.rows.size} 笔，跳过 ${bill.skipped} 笔。导入时按交易编号去重。")
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(bill.rows, key = { it.id }) { row ->
                            Text("${row.date} · ${row.title} · ${row.category} · ${row.kind.label} ${money(row.cents)}",
                                modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && bill.rows.isNotEmpty(), onClick = {
                    busy = true
                    model.import(bill.rows) { count ->
                        busy = false
                        preview = null
                        message = if (count == null) "导入失败，请重试。" else "已新增 ${count} 笔，${bill.rows.size - count} 笔已存在。"
                    }
                }) { Text("继续导入") }
            },
            dismissButton = { TextButton(onClick = { preview = null }, enabled = !busy) { Text("取消") } }
        )
    }
}
