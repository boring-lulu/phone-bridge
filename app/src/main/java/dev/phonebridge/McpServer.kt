package dev.phonebridge

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * 极简 HTTP 传输层：只绑 127.0.0.1，只处理 POST /mcp 与 GET /health。
 * 刻意的选择：不引入 Ktor/Netty，减少依赖面与攻击面。
 */
class McpServer(private val port: Int, private val tokenProvider: () -> String) {

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    @Volatile
    private var alive = false

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32)
        server = ss
        alive = true
        Thread({ acceptLoop(ss) }, "mcp-accept").start()
        Audit.record("mcp", "监听 127.0.0.1:$port")
    }

    fun stop() {
        alive = false
        runCatching { server?.close() }
        server = null
        pool.shutdownNow()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (alive) {
            val client = runCatching { ss.accept() }.getOrNull() ?: continue
            pool.execute { runCatching { handle(client) } }
        }
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return respond(output, 400, """{"error":"bad request line"}""")
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }

            val length = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 262_144)
            val body = if (length > 0) readExactly(input, length) else ""

            if (path == "/health") {
                return respond(output, 200, """{"ok":true,"accessibility":${AccessService.ready()}}""")
            }

            if (path != "/mcp") return respond(output, 404, """{"error":"not found"}""")

            val offered = headers["authorization"]?.removePrefix("Bearer ")?.trim()
                ?: headers["x-bridge-token"]
                ?: ""
            if (!Tokens.verify(tokenProvider(), offered)) {
                Audit.record("mcp", "鉴权失败 ${socket.inetAddress?.hostAddress}")
                return respond(output, 401, """{"error":"unauthorized"}""")
            }

            if (method == "GET") {
                return respond(output, 405, """{"error":"SSE 未启用，请用 POST /mcp"}""")
            }
            if (method != "POST") {
                return respond(output, 405, """{"error":"method not allowed"}""")
            }

            val reply = Mcp.handle(body)
            if (reply.isEmpty()) respond(output, 202, "") else respond(output, 200, reply)
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) return sb.toString()
        }
    }

    private fun readExactly(input: InputStream, length: Int): String {
        val buf = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buf, read, length - read)
            if (n <= 0) break
            read += n
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun respond(output: OutputStream, code: Int, json: String) {
        val status = when (code) {
            200 -> "OK"
            202 -> "Accepted"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "OK"
        }
        val bytes = json.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching {
            output.write(head.toByteArray(Charsets.UTF_8))
            output.write(bytes)
            output.flush()
        }
    }
}
