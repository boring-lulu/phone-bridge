# 工具参考

所有工具通过 `POST /mcp` 的 `tools/call` 调用：

```json
{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"ui_dump","arguments":{"maxDepth":8}}}
```

返回统一为 `{"content":[{...}],"isError":false}`。

## bridge_status

无参数。返回一段 JSON 文本：

```json
{"running":true,"tunnelUrl":"https://xxx.trycloudflare.com","hasToken":true,"port":8765,
 "accessibility":true,"foregroundPackage":"com.android.chrome","lastError":"","uptimeSec":128}
```

## screen_snapshot

| 参数 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `maxWidth` | int | 720 | 超过则等比缩放，省 token |
| `quality` | int | 60 | JPEG 质量，限制 30~95 |

返回 `image` 块 + 一个文本块 `{"width":..,"height":..,"bytes":..}`。需要 Android 11+。

## ui_dump

| 参数 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `maxDepth` | int | 12 | 树深度上限 |
| `includeInvisible` | boolean | false | 是否包含不可见节点 |

返回 `{"package":"...","nodes":[...]}`，节点字段：

| 字段 | 含义 |
|---|---|
| `i` | 路径，如 `0.1.3`，可用于稳定引用 |
| `t` | 文本（截断 120 字） |
| `d` | contentDescription（截断 80 字） |
| `id` | 资源 id，如 `com.app:id/search` |
| `c` | 类名（去掉包前缀） |
| `b` | 屏幕边界 `[left, top, right, bottom]` |
| `k` | 可点击 |
| `sc` | 可滚动 |
| `ed` | 可编辑 |
| `dis` | 禁用 |

上限 400 节点，防止大列表把上下文打爆。

## act_tap

优先级：`text` > `id` > 坐标。命中控件时先 `ACTION_CLICK`，失败才退回手势点击控件中心。

```json
{"text":"搜索"}
{"id":"search"}
{"x":540,"y":1200}
```

## act_swipe

`x1,y1,x2,y2` 必填，`durationMs` 默认 300（限制 60~2000）。

## act_input

向可编辑控件写入文本，走 `ACTION_SET_TEXT`（不依赖输入法）。目标选择顺序：`id` > `targetText` > 当前界面第一个可编辑节点。

```json
{"text":"今天天气","targetText":"搜索"}
```

## app_start / app_list / sys_key

- `app_start {"package":"com.tencent.mm"}`
- `app_list {"limit":30}` → `{"count":..,"apps":[{"package":..,"label":..}]}`
- `sys_key {"key":"back"}`，可选 `back/home/recents/notifications`

## 错误约定

`isError=true` 时 `content[0].text` 为中文原因，常见值：

- `无障碍服务未启用，请先在设置中开启 PhoneBridge 控制服务`
- `该界面属于敏感应用（<pkg>），已拒绝执行写操作`
- `未找到目标控件，请先 ui_dump`
- `截图失败：...`
