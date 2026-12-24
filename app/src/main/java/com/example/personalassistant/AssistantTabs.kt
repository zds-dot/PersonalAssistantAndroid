package com.example.personalassistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class AssistantTab { Ledger, Assistant, More }

@Composable
internal fun AssistantTabs(
    selected: AssistantTab,
    select: (AssistantTab) -> Unit,
    ledger: @Composable () -> Unit,
    assistant: @Composable () -> Unit,
) {
    val pageState = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    var history by rememberSaveable { mutableStateOf(emptyList<String>()) }
    fun open(tab: AssistantTab) {
        if (tab == selected) return
        focus.clearFocus()
        history = history.filterNot { it == tab.name } + selected.name
        select(tab)
    }
    // Register before page handlers so nested screens get the first back event.
    BackHandler(history.isNotEmpty()) {
        val previous = history.last()
        history = history.dropLast(1)
        focus.clearFocus()
        select(AssistantTab.valueOf(previous))
    }
    val imeShown = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (imeShown) Modifier else Modifier.navigationBarsPadding())
                        .height(54.dp).selectableGroup()
                ) {
                    CompactTab("记账", Icons.Outlined.AccountBalanceWallet, selected == AssistantTab.Ledger, Modifier.weight(1f)) {
                        open(AssistantTab.Ledger)
                    }
                    CompactTab("AI 助手", Icons.Outlined.AutoAwesome, selected == AssistantTab.Assistant, Modifier.weight(1f)) {
                        open(AssistantTab.Assistant)
                    }
                    CompactTab("提醒", Icons.Outlined.MoreHoriz, selected == AssistantTab.More, Modifier.weight(1f)) {
                        open(AssistantTab.More)
                    }
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
            pageState.SaveableStateProvider(selected.name) {
                when (selected) {
                    AssistantTab.Ledger -> ledger()
                    AssistantTab.Assistant -> assistant()
                    AssistantTab.More -> ReminderPage()
                }
            }
        }
    }
}

@Composable
private fun CompactTab(label: String, icon: ImageVector, selected: Boolean, modifier: Modifier, open: () -> Unit) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier.fillMaxHeight().selectable(selected, role = Role.Tab, onClick = open),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = color)
        Text(label, color = color, style = MaterialTheme.typography.labelSmall)
    }
}
