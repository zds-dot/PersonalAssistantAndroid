package com.example.personalassistant.capture

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class PageCaptureAccessibilityService : AccessibilityService() {
    private var shareDeadline = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        captureAction = { openShareOrReadPage() }
        foregroundApp = {
            windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
                ?.root?.packageName?.toString()
                ?: rootInActiveWindow?.packageName?.toString()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val window = windows.firstOrNull { it.id == event.windowId }
            if (window?.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                event.packageName?.toString()?.let { onAppWindowChanged?.invoke(it) }
            }
        }
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() == packageName) return
        val parts = mutableListOf<String>()
        collectText(root, parts)
        FloatingAssistantService.currentPageText = parts.distinct().joinToString("\n").take(12000)
        FloatingAssistantService.currentPageLink = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE)
            .find(FloatingAssistantService.currentPageText)?.value?.trimEnd('.', ',', ')', '，', '。').orEmpty()
        FloatingAssistantService.onPageUpdated?.invoke()
        if (android.os.SystemClock.uptimeMillis() < shareDeadline) {
            val copy = findControl(root, setOf("复制链接", "copy link", "拷贝链接"))
            if (copy != null) {
                shareDeadline = 0
                copy.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
    }

    private fun openShareOrReadPage() {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() == packageName) return
        val share = findControl(root, setOf("分享", "share", "分享按钮", "分享此页面")) ?: return
        shareDeadline = android.os.SystemClock.uptimeMillis() + 2500
        if (!share.performAction(AccessibilityNodeInfo.ACTION_CLICK)) shareDeadline = 0
    }

    private fun findControl(node: AccessibilityNodeInfo, names: Set<String>): AccessibilityNodeInfo? {
        val labels = listOf(node.text, node.contentDescription)
        if (node.isVisibleToUser && labels.any { it?.toString()?.trim()?.lowercase() in names }) {
            var target: AccessibilityNodeInfo? = node
            while (target != null) {
                if (target.isClickable && target.isEnabled) return target
                target = target.parent
            }
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findControl(child, names)
            if (found != null) return found
            child.recycle()
        }
        return null
    }

    private fun collectText(node: AccessibilityNodeInfo, output: MutableList<String>) {
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(output::add)
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(output::add)
        for (index in 0 until node.childCount) node.getChild(index)?.let { child ->
            collectText(child, output)
            child.recycle()
        }
    }

    override fun onInterrupt() = Unit
    override fun onDestroy() {
        captureAction = null
        foregroundApp = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_CAPTURE = "com.example.personalassistant.capture.PAGE_TEXT"
        @Volatile var captureAction: (() -> Unit)? = null
        var foregroundApp: (() -> String?)? = null
        var onAppWindowChanged: ((String) -> Unit)? = null
    }
}


