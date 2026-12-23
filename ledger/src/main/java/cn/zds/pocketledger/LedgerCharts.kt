package cn.zds.pocketledger

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.runtime.remember

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

internal val chartColors = listOf(
    Color(0xFF11664E), Color(0xFF4678A1), Color(0xFFBF6A36), Color(0xFF8067A2),
    Color(0xFF728A38), Color(0xFFB84D70), Color(0xFF987A48), Color(0xFF387E80)
)

@Composable
internal fun SwipeCalendar(
    month: YearMonth, entries: List<Entry>, selected: Int,
    today: LocalDate, moveMonth: (Int) -> Unit,
    select: (Int) -> Unit
) {
    val move by rememberUpdatedState(moveMonth)
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.fillMaxWidth().clipToBounds().pointerInput(Unit) {
                    awaitEachGesture {
                        val start = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var vertical = false
                        while (true) {
                            val pointer = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == start.id }
                                ?: break
                            val delta = pointer.position - start.position
                            if (!pointer.pressed) {
                                if (vertical && abs(delta.y) >= 36.dp.toPx()) {
                                    pointer.consume()
                                    move(if (delta.y < 0) 1 else -1)
                                }
                                break
                            }
                            if (!vertical && abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) break
                            if (abs(delta.y) > viewConfiguration.touchSlop) vertical = true
                            if (vertical) pointer.consume()
                        }
                    }
                }) {
                    AnimatedContent(targetState = month, transitionSpec = {
                        val direction = if (targetState > initialState) 1 else -1
                        slideInVertically(tween(240)) { it * direction } togetherWith
                            slideOutVertically(tween(240)) { -it * direction }
                    }, label = "月份切换") { shown ->
                        val monthEntries = remember(entries, shown) {
                            val prefix = "$shown-"
                            entries.filter { it.date.startsWith(prefix) }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${shown.year} 年 ${shown.monthValue} 月日历", style = MaterialTheme.typography.titleSmall)
                            LedgerCalendar(shown, monthEntries, if (shown == month) selected else 0, today) {
                                if (shown == month) select(it)
                            }
                        }
                    }
                }
        }
    }
}

@Composable
private fun LedgerCalendar(month: YearMonth, entries: List<Entry>, day: Int, today: LocalDate, select: (Int) -> Unit) {
    val first = month.atDay(1).dayOfWeek.value - 1
    val count = (first + month.lengthOfMonth() + 6) / 7
    val byDay = entries.groupBy(Entry::date).mapValues { totals(it.value) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(it) }
            }
        }
        repeat(count) { week ->
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { weekday ->
                    val n = week * 7 + weekday - first + 1
                    Box(Modifier.weight(1f).height(38.dp), contentAlignment = Alignment.Center) {
                        if (n in 1..month.lengthOfMonth()) {
                            val date = month.atDay(n)
                            val isToday = date == today
                            val future = date > today
                            val selected = day == n
                            val daily = byDay[date.toString()]
                            val hasEntries = daily != null
                            val netBorder = when {
                                daily == null -> null
                                daily.income > daily.expense -> IncomeColor
                                daily.income < daily.expense -> ExpenseColor
                                else -> null
                            }
                            val shape = RoundedCornerShape(12.dp)
                            val background = when {
                                selected -> MaterialTheme.colorScheme.secondaryContainer
                                future -> Color(0xFFEBEDF0)
                                else -> Color.Transparent
                            }
                            val status = when {
                                isToday -> "今天"
                                future -> "未来"
                                else -> "过去"
                            }
                            Box(
                                Modifier.fillMaxSize().padding(horizontal = 1.dp, vertical = 2.dp)
                                    .clip(shape).background(background)
                                    .then(
                                        if (netBorder != null || isToday)
                                            Modifier.border(2.dp, netBorder ?: MaterialTheme.colorScheme.primary, shape)
                                        else Modifier
                                    )
                                    .selectable(selected, role = Role.Button, onClick = { select(n) })
                                    .semantics { contentDescription = "$date，$status" + if (hasEntries) "，有流水" else "" },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    n.toString() + if (hasEntries) "·" else "",
                                    color = if (future && !selected) Color(0xFF5D6671) else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExpensePie(groups: List<Map.Entry<String, Long>>) {
    val positive = groups.filter { it.value > 0L }
    val sum = positive.sumOf { it.value }
    if (sum <= 0L) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Canvas(Modifier.size(144.dp)) {
            var start = -90f
            positive.forEachIndexed { i, entry ->
                // Percent-to-angle conversion is only for drawing. Financial totals use integer cents.
                val sweep = (360.0 * entry.value / sum).toFloat()
                drawArc(chartColors[i % chartColors.size], start, sweep, useCenter = true)
                start += sweep
            }
        }
    }
}
