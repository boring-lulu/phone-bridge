# PhoneBridge

让**你授权的 AI 助手**通过标准 MCP 协议，读取你手机上的界面并执行单步动作：截图、导出控件树、点击、滑动、输入、启动应用、系统按键。

App 完全运行在手机本机，无需 root、无需 adb、无需电脑中转。点开开关即建立 Cloudflare 隧道，把本地 MCP 服务映射成一个临时 HTTPS 地址；关掉开关即断开。

> **这不是远程控制木马，也不为任何第三方控制设计。** 只在你自己的设备上、由你亲手开启、由你主动把地址交给你的 AI 助手。默认强制令牌鉴权，敏感应用默认拒绝写操作。

## 它是什么

- 一个安卓 App（Kotlin，零第三方依赖）
- 一个 **MCP Server**（Streamable HTTP，JSON-RPC 2.0，`initialize` / `tools/list` / `tools/call` 标准实现）
- 一个 **cloudflared 子进程封装**（非 root，二进制以 `libcloudflared.so` 形式随包分发）
- 一个 **无障碍执行端**（读控件树 + 派发点击/手势/文本）

## 它不是什么

- 不是常驻监听服务：不打开就什么都不跑
- 不做录屏、不做键盘监听、不读其他应用私有数据
- 不提供远程唤醒、开机自启、后台静默连接等服务端能力
- 不上架应用商店，不涉及任何商业分发

## 架构

```
┌──────────────────────┐        HTTPS        ┌───────────────────────────┐
│  你的 AI 助手 / MCP 宿主 │ ───────────────────▶ │  Cloudflare 边缘            │
└──────────────────────┘                      └─────────────┬─────────────┘
                                                            │ QUIC / HTTP2 隧道
┌───────────────────────────────────────────────────────────▼─────────────┐
│ 手机（Android）                                                          │
│                                                                         │
│  cloudflared 子进程（libcloudflared.so，非 root）                         │
│         │                                                               │
│         ▼                                                               │
│  127.0.0.1:8765  McpServer（ServerSocket，仅回环）                        │
│         │  鉴权：Bearer token（每次开启重新生成，关闭即失效）                │
│         ▼                                                               │
│  Tools → AccessService（无障碍）→ 控件树 / 手势 / ACTION_SET_TEXT         │
└─────────────────────────────────────────────────────────────────────────┘
```

## 快速开始

1. **构建**（需要 JDK 17、Android SDK 34、Gradle 8.7+；用 Android Studio 打开则自动匹配）：

```bash
bash scripts/fetch-cloudflared.sh     # 拉取并打补丁，产出 jniLibs/arm64-v8a/libcloudflared.so
gradle assembleDebug                 # 或直接用 Android Studio 的 Build 菜单
```

2. **安装后**：打开 App → 点「授予无障碍」→ 在系统列表里启用 *PhoneBridge 控制服务* → 回到 App 打开「开启桥接」。

3. **连接串**：开关打开后，界面会显示形如 `https://xxx.trycloudflare.com#<token>` 的一串，点「复制连接串」。**地址与令牌是同一条口令，等于手机的操作权限，不要贴到公开场合。**

4. **接入 AI 助手**：用仓库里的 stdio 代理即可让任何 MCP 宿主使用：

```jsonc
{
  "mcpServers": {
    "phone": {
      "command": "python3",
      "args": ["mcp-client/bridge_proxy.py", "https://xxx.trycloudflare.com#<token>"]
    }
  }
}
```

## 工具一览

| 工具 | 作用 | 类型 |
|---|---|---|
| `bridge_status` | 隧道地址、端口、无障碍状态、前台包名、错误信息 | 只读 |
| `screen_snapshot` | 截图，JPEG(base64)，默认压到 720px 宽 | 只读 |
| `ui_dump` | 精简控件树（`i/t/id/d/c/b/k/ed`），默认深度 12、上限 400 节点 | 只读 |
| `act_tap` | 按 `text` / `id` / 坐标点击，控件优先 `performAction` | 写 |
| `act_swipe` | 滑动手势 | 写 |
| `act_input` | `ACTION_SET_TEXT` 写入可编辑控件 | 写 |
| `app_start` | 按包名启动 | 写 |
| `app_list` | 列出可启动应用 | 只读 |
| `sys_key` | `back` / `home` / `recents` / `notifications` | 写 |

完整参数与返回结构见 [docs/TOOLS.md](docs/TOOLS.md)。

## 安全模型（必读）

1. **令牌即权限**。每次开启重新生成，关闭即销毁，不写日志、不落盘、不进剪贴板历史（由系统决定）。
2. **只绑回环**。HTTP 服务只监听 `127.0.0.1`，公网入口只有隧道这一条路。
3. **敏感应用默认拒绝**。支付、银行、系统设置类包名命中 `Guard.kt` 黑名单时，写操作直接返回错误。
4. **单步执行**。不提供批量脚本、不提供长任务队列，每一步都可解释、可中断。
5. **TLS 在 Cloudflare 终止**。隧道方（Cloudflare）在协议层面能看到明文内容——这是 quick tunnel 的固有性质。若你的屏幕内容敏感，请改用自建中转 + 端到端加密（见路线图）。

## 已知限制

- 仅 `arm64-v8a`；cloudflared 二进制约 28MB，APK 体积主要成本在此
- `screen_snapshot` 依赖 `AccessibilityService.takeScreenshot`，需 Android 11+；更低版本只能用 `ui_dump`
- 部分应用（带风控、自绘界面、游戏）无法通过控件树定位，只能靠坐标点击或截图
- quick tunnel 地址每次开启都变，需要重新粘贴
- 国产 ROM 可能清理后台：请把 App 加入电池优化白名单，并允许自启动

## 路线图

- [ ] 自建中转（WebSocket 反连）方案，支持端到端加密
- [ ] `ui_dump` 增加「可点击元素编号」与截图标注，进一步省 token
- [ ] 多步脚本执行器（带中断与逐步确认）
- [ ] 前台服务掉线自恢复的更强保活策略

## 支持作者

项目永久免费，也不打算上架收费，所有代码都在这个仓库里。如果它真的帮你省下了时间，可以这样支持它继续更新：

- **请作者喝杯咖啡**：<https://github.com/sponsors/boring-lulu>（GitHub 官方赞助入口，金额随意，可随时取消）
- **微信 / 支付宝赞赏**：见下方赞赏码
- **点个 Star**：不花钱，但能让更多人看到这个项目

<!-- 赞赏码：把两张图放到 assets/donate-wechat.png 与 assets/donate-alipay.png 后，取消下面这段注释 -->
<!--
| 微信 | 支付宝 |
|:---:|:---:|
| ![微信赞赏码](assets/donate-wechat.png) | ![支付宝赞赏码](assets/donate-alipay.png) |
-->

## 许可证

Apache-2.0，见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。

## 免责

本项目仅供在你**自有设备**上做个人自动化与研究使用。使用者需自行确保其行为合法合规；作者不对任何滥用行为负责。
