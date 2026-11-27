package dev.phonebridge

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * cloudflared 子进程管理。
 *
 * 依赖三个前提，缺一不可：
 * 1. 二进制以 libcloudflared.so 命名放在 jniLibs/arm64-v8a，且 useLegacyPackaging=true，
 *    这样 Android 10+ 的 W^X 限制下仍可从 nativeLibraryDir exec。
 * 2. 二进制内的 "/etc/resolv.conf" 已被脚本字节级替换为 "//proc/self/fd/0"（等长替换，不改偏移）。
 * 3. 启动后把 DNS 配置写进子进程 stdin，供上一步的补丁读取。
 */
class TunnelManager(private val ctx: Context, private val onUrl: (String) -> Unit) {

    private var process: Process? = null
    @Volatile private var stopped = false

    private val urlRegex = Regex("""https://[a-zA-Z0-9-]+\.trycloudflare\.com""")

    companion object {
        /** 仅排障用：证书链异常时可临时置 true，等于放弃校验，不推荐长期开启 */
        private const val INSECURE_TLS = false
        private const val MAX_ATTEMPTS = 5
    }

    fun start() {
        stopped = false
        Thread(::loop, "phonebridge-tunnel").start()
    }

    fun stop() {
        stopped = true
        runCatching { process?.destroy() }
        process = null
        BridgeState.tunnelUrl = ""
    }

    private fun loop() {
        var attempt = 0
        while (!stopped && attempt < MAX_ATTEMPTS) {
            attempt++
            try {
                runOnce()
            } catch (t: Throwable) {
                BridgeState.lastError = t.message ?: "隧道异常"
                Audit.record("tunnel", "第 $attempt 次失败: ${t.message}")
            }
            if (stopped) break
            Thread.sleep((500L * (1 shl (attempt - 1))).coerceAtMost(8000L))
        }
        if (!stopped) {
            BridgeState.lastError = "隧道多次重试失败，请手动关闭后重开"
            Audit.record("tunnel", "放弃重试")
        }
    }

    private fun runOnce() {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libcloudflared.so")
        if (!bin.exists()) {
            BridgeState.lastError = "缺少 libcloudflared.so，请先运行 scripts/fetch-cloudflared.sh 再打包"
            throw IllegalStateException("cloudflared binary missing")
        }

        val args = mutableListOf(
            bin.absolutePath, "tunnel",
            "--url", "http://127.0.0.1:${BridgeState.port}",
            "--no-autoupdate",
            "--protocol", "http2"
        )
        if (INSECURE_TLS) args += "--no-tls-verify"

        val pb = ProcessBuilder(args)
        pb.environment().apply {
            put("GODEBUG", "netdns=go")
            put("HOME", ctx.filesDir.absolutePath)
            put("TMPDIR", ctx.cacheDir.absolutePath)
        }
        pb.redirectErrorStream(true)

        val p = pb.start()
        process = p

        // 补丁后的二进制从 fd/0 读 DNS 配置；保持流不关闭
        runCatching {
            p.outputStream.write("nameserver 1.1.1.1\nnameserver 8.8.8.8\n".toByteArray())
            p.outputStream.flush()
        }

        BufferedReader(InputStreamReader(p.inputStream)).use { reader ->
            while (!stopped) {
                val line = reader.readLine() ?: break
                val hit = urlRegex.find(line)
                if (hit != null && BridgeState.tunnelUrl != hit.value) {
                    BridgeState.tunnelUrl = hit.value
                    BridgeState.lastError = ""
                    Audit.record("tunnel", "公开地址 ${hit.value}")
                    onUrl(hit.value)
                }
                if (line.contains("ERR ") || line.contains("error")) Audit.record("cloudflared", line)
            }
        }

        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        Audit.record("tunnel", "进程退出 code=$code")
        process = null
        BridgeState.tunnelUrl = ""
    }
}
