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

// Within the starting row paint only crossed tiles. New rows can be selected in full. On return the endpoint is the tile under the finger.
internal fun dragRange(anchor: Int, first: Int, last: Int, target: Int, left: Int, right: Int, wholeRow: Boolean = true): IntRange =
    when {
        target > last -> anchor..(if (wholeRow) right else target)
        target < first -> (if (wholeRow) left else target)..anchor
        else -> minOf(anchor,target)..maxOf(anchor,target)
    }

internal fun <T> applyDragRange(
    ids: List<T>, original: Set<T>, range: IntRange, removing: Boolean
): Set<T> {
    val affected = ids.subList(range.first, range.last + 1).toSet()
    return if (removing) original - affected else original + affected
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
                val original = current.toSet()
                val removing = ids[anchor] in original
                var point = held.position
                var moved = false
                var previousRange: IntRange? = null
                var previousTarget = anchor
                var furthestBefore = first
                var furthestAfter = last
                var wholeRow = false
                fun paint() {
                    val visible = cells()
                    val p = Offset(point.x.coerceIn(0f, (size.width-1).coerceAtLeast(0).toFloat()),
                        point.y.coerceIn(0f, (size.height-1).coerceAtLeast(0).toFloat()))
                    val hit = visible.firstOrNull { it.contains(p) } ?: visible.firstOrNull {
                        p.y >= it.y && p.y < it.y + it.h && positions.getValue(it.key) !in first..last
                    } ?: return
                    val line = visible.filter { it.row == hit.row }.map { positions.getValue(it.key) }
                    val target = positions.getValue(hit.key)
                    val rowStart = line.min()
                    val rowEnd = line.max()
                    if (target != previousTarget) {
                        wholeRow = when {
                            rowStart > furthestAfter -> true
                            rowEnd < furthestBefore -> true
                            previousTarget !in rowStart..rowEnd -> false
                            target > last && target < previousTarget -> false
                            target < first && target > previousTarget -> false
                            else -> wholeRow
                        }
                        furthestBefore = minOf(furthestBefore, rowStart)
                        furthestAfter = maxOf(furthestAfter, rowEnd)
                        previousTarget = target
                    }
                    val range = dragRange(anchor, first, last, target, rowStart, rowEnd, wholeRow)
                    if (range == previousRange) return
                    previousRange = range
                    send(applyDragRange(ids, original, range, removing))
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
