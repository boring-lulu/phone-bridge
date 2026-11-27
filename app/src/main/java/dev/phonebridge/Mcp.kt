package dev.phonebridge

import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON-RPC 2.0 / MCP 协议层。实现 initialize、tools/list、tools/call、ping。
 * 只走 JSON，不实现 SSE：客户端不需要长连接推送。
 */
object Mcp {

    const val PROTOCOL_VERSION = "2025-06-18"
    const val SERVER_NAME = "phone-bridge"

    fun handle(raw: String): String {
        val req = runCatching { JSONObject(raw) }.getOrNull()
            ?: return error(null, -32700, "parse error")

        val id = if (req.has("id")) req.get("id") else null
        val method = req.optString("method")

        if (id == null) {
            // 通知类消息不回包
            return ""
        }

        return when (method) {
            "initialize" -> result(id, JSONObject().apply {
                put("protocolVersion", PROTOCOL_VERSION)
                put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                put("serverInfo", JSONObject().put("name", SERVER_NAME).put("version", versionName()))
            })

            "ping" -> result(id, JSONObject())

            "tools/list" -> result(id, JSONObject().put("tools", Tools.list()))

            "tools/call" -> {
                val params = req.optJSONObject("params")
                    ?: return error(id, -32602, "missing params")
                val name = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                if (!Tools.exists(name)) return error(id, -32602, "unknown tool: $name")
                result(id, Tools.call(name, args))
            }

            else -> error(id, -32601, "method not found: $method")
        }
    }

    private fun result(id: Any?, payload: JSONObject): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", payload).toString()

    private fun error(id: Any?, code: Int, message: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("error", JSONObject().put("code", code).put("message", message))
            .toString()

    private fun versionName(): String = "0.1.0"
}

/** 工具执行结果的统一封装 */
object ToolResult {
    fun text(s: String, isError: Boolean = false): JSONObject {
        val block = JSONObject().put("type", "text").put("text", s)
        return JSONObject()
            .put("content", JSONArray().put(block))
            .put("isError", isError)
    }

    fun image(base64: String, mime: String, meta: JSONObject): JSONObject {
        val block = JSONObject().put("type", "image").put("data", base64).put("mimeType", mime)
        return JSONObject()
            .put("content", JSONArray().put(block).put(JSONObject().put("type", "text").put("text", meta.toString())))
            .put("isError", false)
    }
}
