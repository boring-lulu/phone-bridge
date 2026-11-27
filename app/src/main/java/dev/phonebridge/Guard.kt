package dev.phonebridge

/**
 * 敏感应用黑名单：命中时拒绝写操作。按包名前缀匹配，随时可自行增删。
 * 默认只拦支付与银行，不拦聊天类应用。
 */
object Guard {
    private val BLOCKED = listOf(
        "com.eg.android.AlipayGphone",   // 支付宝
        "com.unionpay",                  // 云闪付
        "com.icbc",                      // 工行
        "com.cmbchina",                  // 招行
        "com.chinamworld.main",          // 建行
        "com.bankcomm",                  // 交行
        "com.android.settings"           // 系统设置（避免误改无障碍授权）
    )

    fun isBlocked(pkg: String): Boolean = pkg.isNotEmpty() && BLOCKED.any { pkg.startsWith(it) }

    fun check(pkg: String): String? =
        if (isBlocked(pkg)) "该界面属于敏感应用（$pkg），已拒绝执行写操作" else null
}
