package com.example.personalassistant

import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

private data class Cell(val key: Any, val row: Int, val x: Int, val y: Int, val w: Int, val h: Int) {
    fun contains(p: Offset) = p.x >= x && p.x < x+w && p.y >= y && p.y < y+h
}

// Within the starting row paint only crossed tiles. Beyond it, paint entire rows.
internal fun dragRange(anchor: Int, first: Int, last: Int, target: Int, left: Int, right: Int): IntRange =
    when {
        target > last -> anchor..right
        target < first -> left..anchor
        else -> minOf(anchor,target)..maxOf(anchor,target)
    }

@Composable
internal fun <T> Modifier.rowSelection(
    state: ScrollableState, scopeKey: Any, ids: List<T>, selected: Set<T>,
    keyOf: (T) -> Any, publish: (Set<T>) -> Unit
): Modifier {
    val feedback = LocalHapticFeedback.current
    val current by rememberUpdatedState(selected)
    val send by rememberUpdatedState(publish)
    val positions = remember(ids) { ids.indices.associateBy { keyOf(ids[it]) } }
    return pointerInput(state, scopeKey, ids) {
        fun cells(): List<Cell> = when (state) {
            is LazyGridState -> state.layoutInfo.visibleItemsInfo.filter { it.key in positions && it.row >= 0 }
                .map { Cell(it.key,it.row,it.offset.x,it.offset.y,it.size.width,it.size.height) }
            is LazyListState -> state.layoutInfo.visibleItemsInfo.filter { it.key in positions }
                .map { Cell(it.key,it.index,0,it.offset,size.width,it.size) }
            else -> emptyList()
        }
        val edge = 52.dp.toPx()
        val speed = 14.dp.toPx()
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                val initial = cells()
                val start = initial.firstOrNull { it.contains(held.position) } ?: return@awaitEachGesture
                val anchor = positions.getValue(start.key)
                val row = initial.filter { it.row == start.row }.map { positions.getValue(it.key) }
                val first = row.min()
                val last = row.max()
                val result = current.toMutableSet()
                val removing = ids[anchor] in result
                var point = held.position
                var moved = false
                var low = anchor + 1
                var high = anchor - 1
                fun paint() {
                    val visible = cells()
                    val p = Offset(point.x.coerceIn(0f, (size.width-1).coerceAtLeast(0).toFloat()),
                        point.y.coerceIn(0f, (size.height-1).coerceAtLeast(0).toFloat()))
                    val hit = visible.firstOrNull { it.contains(p) } ?: visible.firstOrNull {
                        p.y >= it.y && p.y < it.y + it.h && positions.getValue(it.key) !in first..last
                    } ?: return
                    val line = visible.filter { it.row == hit.row }.map { positions.getValue(it.key) }
                    val range = dragRange(anchor,first,last,positions.getValue(hit.key),line.min(),line.max())
                    if (range.first >= low && range.last <= high) return
                    fun mark(i: Int) { if (removing) result.remove(ids[i]) else result.add(ids[i]) }
                    for (i in range.first until low) mark(i)
                    for (i in maxOf(high+1,low)..range.last) mark(i)
                    low = minOf(low,range.first)
                    high = maxOf(high,range.last)
                    send(result.toSet())
                }
                held.consume()
                paint()
                feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                val scroll = launch {
                    while (isActive) {
                        delay(16)
                        if (!moved) continue
                        val dy = when {
                            point.y < edge -> point.y - edge
                            point.y > size.height-edge -> point.y - size.height + edge
                            else -> 0f
                        }
                        if (dy != 0f && state.scrollBy(speed * (dy/edge).coerceIn(-1f,1f)) != 0f) paint()
                    }
                }
                try {
                    do {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == held.id } ?: break
                        if (change.pressed && point != change.position) {
                            point = change.position
                            moved = true
                            paint()
                        }
                        change.consume()
                    } while (change.pressed)
                } finally { scroll.cancel() }
            }
        }
    }
}
