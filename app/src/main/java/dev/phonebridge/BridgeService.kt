package dev.phonebridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class BridgeService : Service() {

    private var server: McpServer? = null
    private var tunnel: TunnelManager? = null
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        const val ACTION_START = "dev.phonebridge.START"
        const val ACTION_STOP = "dev.phonebridge.STOP"
        private const val CHANNEL_ID = "phonebridge"
        private const val NOTIF_ID = 1001
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Tools.init(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBridge()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startBridge()
        }
        return START_STICKY
    }

    private fun startBridge() {
        if (BridgeState.running) return

        startForegroundCompat()

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonebridge:tunnel").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }

        BridgeState.token = Tokens.issue()
        BridgeState.startedAt = System.currentTimeMillis()
        BridgeState.lastError = ""
        BridgeState.running = true

        server = McpServer(BridgeState.port) { BridgeState.token }.also {
            runCatching { it.start() }.onFailure { e ->
                BridgeState.lastError = "本地服务启动失败: ${e.message}"
                Audit.record("mcp", "启动失败 ${e.message}")
            }
        }

        tunnel = TunnelManager(this) {
            refreshNotification()
        }.also { it.start() }

        refreshNotification()
        Audit.record("service", "桥接已开启")
    }

    private fun stopBridge() {
        BridgeState.running = false
        runCatching { tunnel?.stop() }
        tunnel = null
        runCatching { server?.stop() }
        server = null
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        BridgeState.clear()
        Audit.record("service", "桥接已关闭")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    override fun onDestroy() {
        stopBridge()
        super.onDestroy()
    }

    // ---------------------------------------------------------- 通知

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "PhoneBridge 连接", NotificationManager.IMPORTANCE_LOW).apply {
            description = "保持桥接服务运行"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val text = when {
            BridgeState.tunnelUrl.isNotEmpty() -> "已连接 · ${BridgeState.tunnelUrl}"
            BridgeState.lastError.isNotEmpty() -> BridgeState.lastError
            else -> "正在建立隧道…"
        }

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("PhoneBridge")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "断开", stop).build())
            .build()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun refreshNotification() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification())
        }
    }
}
