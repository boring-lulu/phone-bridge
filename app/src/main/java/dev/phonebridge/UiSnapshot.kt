package dev.phonebridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 把 AccessibilityNodeInfo 树压成 token 友好的结构。
 * 字段名刻意缩短：i 路径 / t 文本 / d 描述 / id 资源 id / c 类名 / b 边界 / k 可点击 / sc 可滚 / ed 可编辑
 */
object UiSnapshot {

    private const val MAX_NODES = 400

    fun dump(maxDepth: Int, includeInvisible: Boolean): JSONArray {
        val svc = AccessService.instance ?: return JSONArray()
        val root = svc.root() ?: return JSONArray()
        val out = JSONArray()
        walk(root, "0", 0, maxDepth, includeInvisible, out)
        return out
    }

    private fun walk(
        node: AccessibilityNodeInfo?,
        path: String,
        depth: Int,
        maxDepth: Int,
        includeInvisible: Boolean,
        out: JSONArray
    ) {
        if (node == null || depth > maxDepth || out.length() >= MAX_NODES) return

        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        if (visible || includeInvisible) {
            val rect = Rect()
            runCatching { node.getBoundsInScreen(rect) }
            val o = JSONObject()
            o.put("i", path)
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let { o.put("t", it.take(120)) }
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { o.put("d", it.take(80)) }
            node.viewIdResourceName?.let { o.put("id", it) }
            o.put("c", node.className?.toString()?.substringAfterLast('.') ?: "")
            o.put("b", JSONArray().put(rect.left).put(rect.top).put(rect.right).put(rect.bottom))
            if (runCatching { node.isClickable }.getOrDefault(false)) o.put("k", true)
            if (runCatching { node.isScrollable }.getOrDefault(false)) o.put("sc", true)
            if (runCatching { node.isEditable }.getOrDefault(false)) o.put("ed", true)
            if (!runCatching { node.isEnabled }.getOrDefault(true)) o.put("dis", true)
            out.put(o)
        }

        for (i in 0 until runCatching { node.childCount }.getOrDefault(0)) {
            walk(node.getChild(i), "$path.$i", depth + 1, maxDepth, includeInvisible, out)
        }
    }

    fun findByText(text: String, exact: Boolean = false): AccessibilityNodeInfo? =
        search(AccessService.instance?.root()) { n ->
            val t = n.text?.toString() ?: n.contentDescription?.toString() ?: ""
            if (exact) t == text else t.contains(text)
        }

    fun findById(id: String): AccessibilityNodeInfo? =
        search(AccessService.instance?.root()) { n -> n.viewIdResourceName?.endsWith(":id/$id") == true || n.viewIdResourceName == id }

    private fun search(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        if (runCatching { predicate(node) }.getOrDefault(false)) return node
        for (i in 0 until runCatching { node.childCount }.getOrDefault(0)) {
            val hit = search(node.getChild(i), predicate)
            if (hit != null) return hit
        }
        return null
    }

    fun center(node: AccessibilityNodeInfo): Pair<Int, Int> {
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }
        return (r.left + r.right) / 2 to (r.top + r.bottom) / 2
    }
}

/** 截图：走 AccessibilityService.takeScreenshot（API 30+），压缩到目标宽度与体积 */
object Screens {

    data class Shot(val bytes: ByteArray, val width: Int, val height: Int)

    fun capture(maxWidth: Int, quality: Int): Shot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val svc = AccessService.instance ?: return null

        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        var failure = 0

        svc.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            svc.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    runCatching {
                        bitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                    }
                    runCatching { buffer.close() }
                    latch.countDown()
                }

                override fun onFailure(errorCode: Int) {
                    failure = errorCode
                    latch.countDown()
                }
            }
        )

        if (!latch.await(6, TimeUnit.SECONDS)) return null
        val src = bitmap ?: run {
            BridgeState.lastError = "截图失败 code=$failure"
            return null
        }

        val scaled = if (src.width > maxWidth) {
            val h = (src.height * (maxWidth.toFloat() / src.width)).toInt()
            Bitmap.createScaledBitmap(src, maxWidth, h, true)
        } else src

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 95), out)
        val shot = Shot(out.toByteArray(), scaled.width, scaled.height)
        if (scaled !== src) scaled.recycle()
        src.recycle()
        return shot
    }
}

/** 动作执行：节点点击优先 performAction，失败回落手势 */
object Actions {

    fun tap(x: Int, y: Int): Boolean {
        val svc = AccessService.instance ?: return false
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        val latch = CountDownLatch(1)
        var ok = false
        svc.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                ok = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) = latch.countDown()
        }, null)
        latch.await(2, TimeUnit.SECONDS)
        return ok
    }

    fun tapNode(node: AccessibilityNodeInfo): Boolean {
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true
        val (x, y) = UiSnapshot.center(node)
        return tap(x, y)
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): Boolean {
        val svc = AccessService.instance ?: return false
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(60, 2000).toLong()))
            .build()
        val latch = CountDownLatch(1)
        var ok = false
        svc.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                ok = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) = latch.countDown()
        }, null)
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    fun input(text: String, targetId: String?, targetText: String?): Boolean {
        val node = when {
            !targetId.isNullOrBlank() -> UiSnapshot.findById(targetId)
            !targetText.isNullOrBlank() -> UiSnapshot.findByText(targetText)
            else -> findEditable(AccessService.instance?.root())
        } ?: return false

        if (!runCatching { node.isEditable }.getOrDefault(false)) return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
    }

    private fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (runCatching { node.isEditable }.getOrDefault(false)) return node
        for (i in 0 until runCatching { node.childCount }.getOrDefault(0)) {
            val hit = findEditable(node.getChild(i))
            if (hit != null) return hit
        }
        return null
    }

    fun global(action: String): Boolean {
        val svc = AccessService.instance ?: return false
        val code = when (action) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        return runCatching { svc.performGlobalAction(code) }.getOrDefault(false)
    }
}
