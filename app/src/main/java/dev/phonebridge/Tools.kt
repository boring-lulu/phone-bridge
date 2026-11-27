package dev.phonebridge

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * 九个工具，刻意不做大而全：每个工具都是一次可解释的单步动作。
 */
object Tools {

    private lateinit var app: Context

    fun init(ctx: Context) {
        app = ctx.applicationContext
    }

    // ---------------------------------------------------------------- 声明

    private fun spec(name: String, desc: String, props: JSONObject, required: List<String>): JSONObject =
        JSONObject().put("name", name).put("description", desc).put(
            "inputSchema", JSONObject()
                .put("type", "object")
                .put("properties", props)
                .put("required", JSONArray(required))
        )

    private val defs: JSONArray by lazy {
        JSONArray().apply {
            put(spec("bridge_status", "查询桥接状态：隧道地址、端口、无障碍是否可用、当前前台应用", JSONObject(), emptyList()))
            put(
                spec(
                    "screen_snapshot", "截取当前屏幕，返回 JPEG(base64)。默认压缩到 720px 宽以省 token",
                    JSONObject()
                        .put("maxWidth", JSONObject().put("type", "integer").put("default", 720))
                        .put("quality", JSONObject().put("type", "integer").put("default", 60)),
                    emptyList()
                )
            )
            put(
                spec(
                    "ui_dump", "导出当前界面的精简控件树，字段：i 路径/t 文本/id/d 描述/c 类名/b 边界/k 可点击/ed 可编辑",
                    JSONObject()
                        .put("maxDepth", JSONObject().put("type", "integer").put("default", 12))
                        .put("includeInvisible", JSONObject().put("type", "boolean").put("default", false)),
                    emptyList()
                )
            )
            put(
                spec(
                    "act_tap", "点击。优先级：text/id > 坐标。命中控件时优先 performAction",
                    JSONObject()
                        .put("x", JSONObject().put("type", "integer"))
                        .put("y", JSONObject().put("type", "integer"))
                        .put("text", JSONObject().put("type", "string"))
                        .put("id", JSONObject().put("type", "string")),
                    emptyList()
                )
            )
            put(
                spec(
                    "act_swipe", "滑动手势",
                    JSONObject()
                        .put("x1", JSONObject().put("type", "integer"))
                        .put("y1", JSONObject().put("type", "integer"))
                        .put("x2", JSONObject().put("type", "integer"))
                        .put("y2", JSONObject().put("type", "integer"))
                        .put("durationMs", JSONObject().put("type", "integer").put("default", 300)),
                    listOf("x1", "y1", "x2", "y2")
                )
            )
            put(
                spec(
                    "act_input", "向可编辑控件写入文本。不指定目标时写当前可编辑控件",
                    JSONObject()
                        .put("text", JSONObject().put("type", "string"))
                        .put("id", JSONObject().put("type", "string"))
                        .put("targetText", JSONObject().put("type", "string")),
                    listOf("text")
                )
            )
            put(
                spec(
                    "app_start", "按包名启动应用",
                    JSONObject().put("package", JSONObject().put("type", "string")),
                    listOf("package")
                )
            )
            put(
                spec(
                    "app_list", "列出可启动的应用（包名 + 名称）",
                    JSONObject().put("limit", JSONObject().put("type", "integer").put("default", 30)),
                    emptyList()
                )
            )
            put(
                spec(
                    "sys_key", "系统按键：back / home / recents / notifications",
                    JSONObject().put("key", JSONObject().put("type", "string")),
                    listOf("key")
                )
            )
        }
    }

    fun list(): JSONArray = defs

    fun exists(name: String): Boolean = defs.any { it.optString("name") == name }

    // ---------------------------------------------------------------- 执行

    fun call(name: String, args: JSONObject): JSONObject {
        if (!AccessService.ready() && name != "bridge_status") {
            return ToolResult.text("无障碍服务未启用，请先在设置中开启 PhoneBridge 控制服务", true)
        }
        return try {
            Audit.record("tool", name)
            when (name) {
                "bridge_status" -> status()
                "screen_snapshot" -> snapshot(args)
                "ui_dump" -> dump(args)
                "act_tap" -> tap(args)
                "act_swipe" -> swipe(args)
                "act_input" -> input(args)
                "app_start" -> startApp(args)
                "app_list" -> listApps(args)
                "sys_key" -> sysKey(args)
                else -> ToolResult.text("unknown tool", true)
            }
        } catch (t: Throwable) {
            Audit.record("tool", "$name 异常 ${t.message}")
            ToolResult.text("执行失败：${t.message}", true)
        }
    }

    private fun status(): JSONObject {
        val pkg = foregroundPackage()
        val info = JSONObject()
            .put("running", BridgeState.running)
            .put("tunnelUrl", BridgeState.tunnelUrl)
            .put("hasToken", BridgeState.token.isNotEmpty())
            .put("port", BridgeState.port)
            .put("accessibility", AccessService.ready())
            .put("foregroundPackage", pkg)
            .put("lastError", BridgeState.lastError)
            .put("uptimeSec", if (BridgeState.startedAt == 0L) 0 else (System.currentTimeMillis() - BridgeState.startedAt) / 1000)
        return ToolResult.text(info.toString())
    }

    private fun snapshot(args: JSONObject): JSONObject {
        val maxWidth = args.optInt("maxWidth", 720)
        val quality = args.optInt("quality", 60)
        val shot = Screens.capture(maxWidth, quality)
            ?: return ToolResult.text("截图失败：${BridgeState.lastError}", true)
        val b64 = Base64.getEncoder().encodeToString(shot.bytes)
        val meta = JSONObject().put("width", shot.width).put("height", shot.height).put("bytes", shot.bytes.size)
        return ToolResult.image(b64, "image/jpeg", meta)
    }

    private fun dump(args: JSONObject): JSONObject {
        val maxDepth = args.optInt("maxDepth", 12)
        val includeInvisible = args.optBoolean("includeInvisible", false)
        val pkg = foregroundPackage()
        Guard.check(pkg)?.let { return ToolResult.text(it, true) }
        val tree = UiSnapshot.dump(maxDepth, includeInvisible)
        val payload = JSONObject().put("package", pkg).put("nodes", tree)
        return ToolResult.text(payload.toString())
    }

    private fun tap(args: JSONObject): JSONObject {
        Guard.check(foregroundPackage())?.let { return ToolResult.text(it, true) }

        val text = args.optString("text")
        val id = args.optString("id")
        val x = if (args.has("x")) args.optInt("x") else -1
        val y = if (args.has("y")) args.optInt("y") else -1

        val node = when {
            text.isNotEmpty() -> UiSnapshot.findByText(text)
            id.isNotEmpty() -> UiSnapshot.findById(id)
            else -> null
        }

        if (node != null) return ToolResult.text(if (Actions.tapNode(node)) "ok" else "点击未生效")
        if (x >= 0 && y >= 0) return ToolResult.text(if (Actions.tap(x, y)) "ok" else "手势未生效")
        return ToolResult.text("未找到目标控件，请先 ui_dump", true)
    }

    private fun swipe(args: JSONObject): JSONObject {
        Guard.check(foregroundPackage())?.let { return ToolResult.text(it, true) }
        val ok = Actions.swipe(
            args.optInt("x1"), args.optInt("y1"),
            args.optInt("x2"), args.optInt("y2"),
            args.optInt("durationMs", 300)
        )
        return ToolResult.text(if (ok) "ok" else "手势未生效", !ok)
    }

    private fun input(args: JSONObject): JSONObject {
        Guard.check(foregroundPackage())?.let { return ToolResult.text(it, true) }
        val text = args.optString("text")
        if (text.isEmpty()) return ToolResult.text("text 不能为空", true)
        val ok = Actions.input(
            text,
            args.optString("id").ifEmpty { null },
            args.optString("targetText").ifEmpty { null }
        )
        return ToolResult.text(if (ok) "ok" else "写入失败：目标不是可编辑控件", !ok)
    }

    private fun startApp(args: JSONObject): JSONObject {
        Guard.check(foregroundPackage())?.let { return ToolResult.text(it, true) }
        val pkg = args.optString("package")
        if (pkg.isEmpty()) return ToolResult.text("package 不能为空", true)
        if (Guard.isBlocked(pkg)) return ToolResult.text("该应用在敏感名单内，已拒绝启动", true)
        val intent = app.packageManager.getLaunchIntentForPackage(pkg)
            ?: return ToolResult.text("应用不存在或无法启动：$pkg", true)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(intent)
        return ToolResult.text("ok")
    }

    private fun listApps(args: JSONObject): JSONObject {
        val limit = args.optInt("limit", 30)
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = app.packageManager.queryIntentActivities(intent, 0)
        val map = LinkedHashMap<String, String>()
        for (r in resolved) {
            val pkg = r.activityInfo.packageName
            if (!map.containsKey(pkg)) map[pkg] = r.loadLabel(app.packageManager).toString()
        }
        val arr = JSONArray()
        map.entries.take(limit).forEach { (pkg, label) ->
            arr.put(JSONObject().put("package", pkg).put("label", label))
        }
        return ToolResult.text(JSONObject().put("count", map.size).put("apps", arr).toString())
    }

    private fun sysKey(args: JSONObject): JSONObject {
        Guard.check(foregroundPackage())?.let { return ToolResult.text(it, true) }
        val key = args.optString("key")
        val ok = Actions.global(key)
        return ToolResult.text(if (ok) "ok" else "不支持的按键：$key", !ok)
    }

    private fun foregroundPackage(): String =
        runCatching { AccessService.instance?.root()?.packageName?.toString() ?: "" }.getOrDefault("")
}
