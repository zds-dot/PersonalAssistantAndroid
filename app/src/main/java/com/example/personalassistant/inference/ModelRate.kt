package com.example.personalassistant.inference

import org.json.JSONObject
import java.time.ZoneId
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class ModelRate(val group: Int = 3, val cost: Double = Double.MAX_VALUE,
                     val label: String = "价格未知", val note: String = "")

val rateOrder = compareBy<ApiModelInfo>({ it.rate.group }, { it.rate.cost }, { it.id })

private fun reset(zone: String): String {
    val z = ZoneId.of(zone)
    return LocalDate.now(z).plusDays(1).atStartOfDay(z).withZoneSameInstant(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) + " 重置"
}

internal fun modelRate(host: String, id: String, item: JSONObject): ModelRate {
    fun rate(input: Double, output: Double, quota: String = "", extra: String = ""): ModelRate {
        if (!input.isFinite() || !output.isFinite() || input < 0 || output < 0) return ModelRate()
        fun num(n: Double) = java.math.BigDecimal.valueOf(n).stripTrailingZeros().toPlainString()
        val free = input == 0.0 && output == 0.0
        val group = when { quota.isNotEmpty() -> 1; free -> 0; else -> 2 }
        val tag = listOf("免费", "限免档", "收费")[group]
        val pair = num(input) + " / " + num(output)
        return ModelRate(group, input + output, tag + " · " + (if (group == 1) "付费价 " else "") + pair + extra, quota)
    }
    return when (host.lowercase()) {
        "api.inferway.ai" -> {
            val p = item.optJSONObject("effective_pricing")?.takeIf { it.optString("currency") == "USD" && it.has("input") && it.has("output") }
                ?: item.optJSONObject("pricing") ?: return ModelRate()
            val quota = if (id == "qwen/qwen4-35b-a3b-uncensored")
                "免费账户 150万等效词元/日 · 账户共享\n" + reset("UTC") + " · 剩余未知" else ""
            rate(p.optDouble("input"), p.optDouble("output"), quota)
        }
        "api.deepseek.com" -> when (id) {
            "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp" ->
                rate(0.15, 0.6, extra = " 低峰\n高峰 0.3 / 1.2")
            "deepseek-v4-pro" -> rate(0.66, 1.98, extra = " 低峰\n高峰 1.32 / 3.96")
            else -> ModelRate()
        }
        "generativelanguage.googleapis.com" -> {
            val quota = "按项目限额 · 剩余未知\n" + reset("America/Los_Angeles")
            when (id) {
                "gemini-4-carbon" -> rate(4.0, 20.0)
                "gemini-4-neon" -> rate(3.0, 15.0)
                "gemini-4-helium", "gemini-helium", "gemini-4-hydrogen" -> rate(1.5, 7.5, quota)
                "gemini-3.5-flash-lite" -> rate(0.3, 2.5, quota)
                "gemini-3.6-flash", "gemini-3.8-flash" ->
                    if (LocalDate.now(ZoneId.of("America/Los_Angeles")).year <= 2026) rate(0.75, 3.75, quota)
                    else rate(1.5, 7.5, quota)
                else -> ModelRate()
            }
        }
        else -> ModelRate()
    }
}
