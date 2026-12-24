package cn.zds.pocketledger

import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

internal data class ReceiptDraft(
    val title: String = "",
    val amount: String = "",
    val direction: Kind? = null,
    val category: String = "",
    val date: String = "",
    val warning: String = "",
    val entryId: String = "",
) {
    val missing get() = listOfNotNull(
        "账目内容".takeIf { title.isBlank() },
        "金额".takeIf { cents(amount) == null },
        "收支".takeIf { direction == null },
        "分类".takeIf { category.isBlank() },
        "日期".takeIf { receiptDate(date) == null },
    )

    fun encode(): String = JSONObject().put("title", title).put("amount", amount)
        .put("direction", direction?.name.orEmpty()).put("category", category)
        .put("date", date).put("warning", warning).put("entryId", entryId).toString()

    companion object {
        fun decode(data: String?): ReceiptDraft = runCatching {
            val obj = JSONObject(data ?: return ReceiptDraft())
            ReceiptDraft(obj.optString("title"), obj.optString("amount"), receiptKind(obj.optString("direction")),
                obj.optString("category"), obj.optString("date"), obj.optString("warning"), obj.optString("entryId"))
        }.getOrDefault(ReceiptDraft())
    }
}

private fun receiptKind(value: String) = when (value.trim().lowercase()) {
    "income", "收入", "收款" -> Kind.INCOME
    "expense", "支出", "付款" -> Kind.EXPENSE
    else -> null
}

internal fun receiptDate(value: String): String? {
    val day = value.trim().substringBefore('T').substringBefore(' ').replace('年', '-')
        .replace('月', '-').removeSuffix("日").replace('/', '-').replace('.', '-')
    if (!Regex("""\d{4}-\d{1,2}-\d{1,2}""").matches(day)) return null
    val parts = day.split('-').map(String::toInt)
    return runCatching { LocalDate.of(parts[0], parts[1], parts[2]) }.getOrNull()
        ?.takeIf { it.year in 1..9999 }?.toString()
}

internal fun extractReceiptDraft(
    result: String, source: String, today: LocalDate, expenses: List<String>, incomes: List<String>
): ReceiptDraft {
    val local = readScreen(source, today)
    val screen = (local as? ScreenRead.Ready)?.draft
    val json = runCatching {
        JSONObject(result.substring(result.indexOf('{'), result.lastIndexOf('}') + 1))
    }.getOrNull() ?: JSONObject()
    fun field(key: String) = if (json.isNull(key)) "" else json.optString(key).trim().take(120)
    val name = field("title").ifEmpty {
        listOf(field("platform"), field("product")).filter(String::isNotBlank).distinct().joinToString(" · ")
    }.ifEmpty { listOfNotNull(screen?.orderPlatform, screen?.product).joinToString(" · ") }
    val amount = field("amount").replace(",", "").trim('¥', '￥', '元', '+', '-', '−', ' ')
    val modelCents = cents(amount)
    val statedAmounts = Regex("""(?m)^\s*(?:实付金额|实付|实收金额|到账金额|实际扣款|付款金额|转账金额)\s*[:：]?\s*[¥￥]?\s*(\d{1,9}(?:\.\d{1,2})?)\s*元?\s*$""")
        .findAll(source).mapNotNull { cents(it.groupValues[1]) }.distinct().toList()
    val value = modelCents ?: screen?.entry?.cents ?: statedAmounts.singleOrNull()
    val localKind = screen?.let { if (it.flow == ScreenFlow.PAY) Kind.EXPENSE else Kind.INCOME }
    val direction = receiptKind(field("direction")) ?: localKind
    val localDay = screen?.transactionTime?.let(::receiptDate) ?: Regex("""(?:支付时间|付款时间|收款时间|交易日期|到账时间|交易时间)\s*[:：]?\s*(\d{4}[-年/.]\d{1,2}[-月/.]\d{1,2}日?)""")
        .findAll(source).mapNotNull { receiptDate(it.groupValues[1]) }.distinct().singleOrNull()
    val modelDay = receiptDate(field("date").ifEmpty { field("time") })
    val options = when (direction) {
        Kind.EXPENSE -> expenses
        Kind.INCOME -> incomes
        else -> expenses + incomes
    }
    val category = field("category").takeIf { it in options }.orEmpty()
    val warnings = buildList {
        if (json.length() == 0) add("未收到有效的 AI 结果，请对照原文填写")
        if (local is ScreenRead.Uncertain && local.blocked) add(local.reason)
        if (json.has("completed") && !json.optBoolean("completed")) add("交易状态待确认")
        if (field("reason").isNotBlank()) add(field("reason"))
        if (statedAmounts.size > 1) add("原文有多个金额，请核对本笔实付或到账金额")
        if (modelCents != null && screen == null && statedAmounts.size == 1 && modelCents != statedAmounts.first())
            add("原文金额为 ${money(statedAmounts.first())}，请核对")
        if (modelCents != null && screen != null && modelCents != screen.entry.cents)
            add("原文金额为 ${money(screen.entry.cents)}，请核对实付")
        if (localKind != null && direction != localKind) add("原文收支方向为${localKind.label}，请核对")
        if (localDay != null && modelDay != null && modelDay != localDay) add("原文交易日期为 $localDay，请核对")
        val unsure = json.optJSONArray("uncertain")
        val labels = mapOf("title" to "内容", "amount" to "金额", "direction" to "收支", "category" to "分类", "date" to "日期")
        if (unsure != null) {
            val fields = (0 until unsure.length()).mapNotNull { labels[unsure.optString(it)] }.distinct()
            if (fields.isNotEmpty()) add("请核对" + fields.joinToString("、"))
        }
    }
    val identity = screen?.let(::captureKey) ?: source.filterNot(Char::isWhitespace).takeIf(String::isNotEmpty)?.let {
        UUID.nameUUIDFromBytes(("ledger-receipt|" + it).encodeToByteArray()).toString()
    }
    return ReceiptDraft(name, value?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty(), direction,
        category, modelDay ?: localDay.orEmpty(), warnings.distinct().joinToString("。"), identity.orEmpty())
}
