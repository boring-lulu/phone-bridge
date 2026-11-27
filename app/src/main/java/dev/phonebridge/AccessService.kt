package dev.phonebridge

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AccessService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AccessService? = null
            private set

        fun ready(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Audit.record("access", "无障碍服务已连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 事件只用于维持连接，不做录制
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        Audit.record("access", "无障碍服务已断开")
        super.onDestroy()
    }

    fun root(): AccessibilityNodeInfo? = runCatching { rootInActiveWindow }.getOrNull()
}
