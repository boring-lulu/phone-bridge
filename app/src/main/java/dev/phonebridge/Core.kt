package dev.phonebridge

import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Base64
import java.util.Date
import java.util.Locale

/**
 * 全局运行状态。刻意只放内存：进程结束即清空，不落盘、不进日志。
 */
object BridgeState {
    @Volatile var running: Boolean = false
    @Volatile var token: String = ""
    @Volatile var tunnelUrl: String = ""
    @Volatile var startedAt: Long = 0L
    @Volatile var lastError: String = ""
    @Volatile var port: Int = 8765

    val connected: Boolean get() = running && tunnelUrl.isNotEmpty()

    /** 给用户一键复制：地址与令牌合并成一串 */
    fun connectionString(): String = if (tunnelUrl.isEmpty()) "" else "$tunnelUrl#$token"

    fun clear() {
        running = false
        token = ""
        tunnelUrl = ""
        startedAt = 0L
        lastError = ""
    }
}

object Tokens {
    private val rnd = SecureRandom()

    fun issue(): String {
        val bytes = ByteArray(24)
        rnd.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** 恒定时间比较，避免时序侧信道 */
    fun verify(expected: String, offered: String): Boolean {
        if (expected.isEmpty() || offered.isEmpty()) return false
        if (expected.length != offered.length) return false
        var diff = 0
        for (i in expected.indices) diff = diff or (expected[i].code xor offered[i].code)
        return diff == 0
    }
}

object Audit {
    private const val CAP = 500
    private val buf = ArrayDeque<String>(CAP)
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun record(op: String, detail: String) {
        buf.addLast("${fmt.format(Date())} $op ${detail.take(160)}")
        while (buf.size > CAP) buf.removeFirst()
    }

    @Synchronized
    fun tail(n: Int = 40): String {
        if (buf.isEmpty()) return "(无记录)"
        val take = minOf(n, buf.size)
        return buf.toList().takeLast(take).joinToString("\n")
    }

    @Synchronized
    fun clear() = buf.clear()
}
