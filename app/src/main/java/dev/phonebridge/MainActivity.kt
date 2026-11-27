package dev.phonebridge

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var stateView: TextView
    private lateinit var connView: TextView
    private lateinit var accessibilityView: TextView
    private lateinit var logView: TextView
    private lateinit var toggle: Switch

    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        Tools.init(this)
        askNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
            setBackgroundColor(Color.WHITE)
        }

        root.addView(TextView(this).apply {
            text = "PhoneBridge"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.BLACK)
        })

        root.addView(TextView(this).apply {
            text = "让授权的 AI 助手读取界面并执行单步动作。只在自有设备上使用。"
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(8), 0, dp(24))
        })

        toggle = Switch(this).apply {
            text = "开启桥接"
            textSize = 16f
            isChecked = BridgeState.running
            setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    startBridgeService(Intent(this@MainActivity, BridgeService::class.java).setAction(BridgeService.ACTION_START))
                } else {
                    startService(Intent(this@MainActivity, BridgeService::class.java).setAction(BridgeService.ACTION_STOP))
                }
                handler.postDelayed({ render() }, 400L)
            }
        }
        root.addView(toggle)

        stateView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.BLACK)
            setPadding(0, dp(16), 0, dp(4))
        }
        root.addView(stateView)

        connView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setTextColor(Color.parseColor("#1A237E"))
            setPadding(0, dp(6), 0, dp(6))
        }
        root.addView(connView)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(16))
        }

        row.addView(Button(this).apply {
            text = "复制连接串"
            setOnClickListener { copyConnection() }
        })

        row.addView(Button(this).apply {
            text = "授予无障碍"
            setOnClickListener {
                runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                Toast.makeText(this@MainActivity, "找到 PhoneBridge 控制服务并打开", Toast.LENGTH_LONG).show()
            }
        })

        row.addView(Button(this).apply {
            text = "清日志"
            setOnClickListener { Audit.clear(); render() }
        })

        root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        accessibilityView = TextView(this).apply {
            textSize = 13f
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(accessibilityView)

        root.addView(TextView(this).apply {
            text = "调用日志"
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(0, dp(8), 0, dp(4))
        })

        logView = TextView(this).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#37474F"))
            setTextIsSelectable(true)
        }
        root.addView(logView)

        return ScrollView(this).apply { addView(root) }
    }

    private fun render() {
        val running = BridgeState.running
        if (toggle.isChecked != running) toggle.isChecked = running

        val lines = StringBuilder()
        lines.append(if (running) "状态：运行中" else "状态：未开启")
        if (running) lines.append(" · 端口 ${BridgeState.port}")
        stateView.text = lines.toString()
        stateView.setTextColor(if (running) Color.parseColor("#1B5E20") else Color.DKGRAY)

        val conn = BridgeState.connectionString()
        connView.text = when {
            conn.isNotEmpty() -> conn
            BridgeState.lastError.isNotEmpty() -> "错误：${BridgeState.lastError}"
            running -> "等待隧道地址…"
            else -> ""
        }

        val accessReady = AccessService.ready()
        accessibilityView.text = if (accessReady) "无障碍：已授权" else "无障碍：未授权（必须先授权，否则无法读取界面）"
        accessibilityView.setTextColor(if (accessReady) Color.parseColor("#1B5E20") else Color.parseColor("#B71C1C"))

        logView.text = Audit.tail(30)
    }

    private fun copyConnection() {
        val conn = BridgeState.connectionString()
        if (conn.isEmpty()) {
            Toast.makeText(this, "还没有可用连接串", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("phonebridge", conn))
        // 不在提示里回显令牌
        Toast.makeText(this, "已复制（含一次性令牌）", Toast.LENGTH_SHORT).show()
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun startBridgeService(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            applicationContext.startForegroundService(intent)
        } else {
            applicationContext.startService(intent)
        }
    }
}
