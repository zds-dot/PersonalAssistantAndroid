package com.example.personalassistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager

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
    fun open(tab: AssistantTab) {
        if (tab == selected) return
        focus.clearFocus()
        select(tab)
    }
    BackHandler(selected != AssistantTab.Assistant) { open(AssistantTab.Assistant) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected == AssistantTab.Ledger, { open(AssistantTab.Ledger) },
                    icon = { Icon(Icons.Outlined.AccountBalanceWallet, null) }, label = { Text("记账") })
                NavigationBarItem(selected == AssistantTab.Assistant, { open(AssistantTab.Assistant) },
                    icon = { Icon(Icons.Outlined.AutoAwesome, null) }, label = { Text("AI 助手") })
                NavigationBarItem(selected == AssistantTab.More, { open(AssistantTab.More) },
                    icon = { Icon(Icons.Outlined.MoreHoriz, null) }, label = { Text("更多") })
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
            pageState.SaveableStateProvider(selected.name) {
                when (selected) {
                    AssistantTab.Ledger -> ledger()
                    AssistantTab.Assistant -> assistant()
                    AssistantTab.More -> Unit
                }
            }
        }
    }
}
