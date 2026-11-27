# 架构说明

## 分层

| 层 | 文件 | 职责 |
|---|---|---|
| 传输 | `McpServer.kt` | `ServerSocket` 手写 HTTP/1.1，只处理 `POST /mcp` 与 `GET /health` |
| 协议 | `Mcp.kt` | JSON-RPC 2.0：`initialize` / `tools/list` / `tools/call` / `ping` |
| 工具 | `Tools.kt` | 九个工具的参数校验、调度与结果封装 |
| 执行 | `UiSnapshot.kt` | 控件树压缩、截图、点击/手势/输入 |
| 授权 | `AccessService.kt` | 无障碍服务生命周期与根节点获取 |
| 隧道 | `TunnelManager.kt` | cloudflared 子进程、重启退避、URL 解析 |
| 状态 | `Core.kt` | 内存态、令牌、审计环形缓冲 |
| 守卫 | `Guard.kt` | 敏感包名黑名单 |

## 为什么不用 Ktor / Netty

服务只在回环上一个端口上跑 JSON-RPC，无 SSE、无并发长连接、无中间件需求。手写 `ServerSocket` 换来的是：

- 零第三方依赖，构建不依赖任何网络仓库（除 SDK 本身）
- 攻击面可控：只有两条路由、请求体上限 256KB、超时 15s
- 二进制体积与冷启动都更好

代价是 HTTP 实现比较朴素：不支持 chunked、不支持 keep-alive（每题一连接）。对本场景足够。

## cloudflared 集成的三个关键技术点

### 1. 在 Android 上执行第三方二进制

Android 10+ 禁止从应用可写目录 `exec` 文件（W^X）。可用路径是 `nativeLibraryDir`：

- 二进制命名为 `libcloudflared.so`，放在 `jniLibs/arm64-v8a/`
- `packaging { jniLibs { useLegacyPackaging = true } }`，确保解压落盘
- 运行时用 `applicationInfo.nativeLibraryDir` 拼路径，`ProcessBuilder` 启动

### 2. 没有 /etc/resolv.conf

Go 的纯 Go 解析器会读 `/etc/resolv.conf`，Android 上没有这个文件。

解法是**等长字节替换**：把二进制里的 `/etc/resolv.conf`（16 字节）换成 `//proc/self/fd/0`（16 字节）。因为长度相同，ELF 内所有偏移保持不变，字符串引用依然有效。运行时把 `nameserver ...` 内容写进子进程 stdin，补丁后的路径正好指向它。

`scripts/patch_resolv.py` 做替换，`TunnelManager` 负责喂 stdin。

### 3. 不解析 JSON，只抓 stdout

`cloudflared tunnel --url` 会把公开地址打印到 stdout。我们只在输出行里做正则匹配 `https://*.trycloudflare.com`，不依赖任何内部状态文件。进程退出时清空地址，重启走指数退避（500ms → 8s，最多 5 次）。

## 保活

- 前台服务：`foregroundServiceType="dataSync"`，常驻低优先级通知，带「断开」按钮
- `PARTIAL_WAKE_LOCK`：仅在桥接开启期间持有，上限 6 小时自动释放
- 通知内容随隧道状态刷新（等待中 / 已连接 / 错误）

未做开机自启：这是有意的。桥接必须由用户亲手开启。

## 令牌与鉴权

- 开启时 `SecureRandom` 生成 24 字节 → base64url（32 字符）
- 只存在内存与 `BridgeState`，进程结束即消失
- 请求头接受 `Authorization: Bearer <token>` 或 `X-Bridge-Token`
- 比较使用恒定时间实现，长度不同直接返回 false
- `GET /health` 不需要令牌，且只暴露「服务活着 / 无障碍是否可用」
