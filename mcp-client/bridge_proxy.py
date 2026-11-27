#!/usr/bin/env python3
"""bridge_proxy：把远端 PhoneBridge 的 MCP 服务包装成本地 stdio MCP 服务器。

任何支持 stdio 传输的 MCP 宿主（Claude Desktop / Cursor / Cherry Studio ...）都能用：

  "command": "python3",
  "args": ["mcp-client/bridge_proxy.py", "https://xxx.trycloudflare.com", "<token>"]

也支持直接传合并串：bridge_proxy.py "https://xxx.trycloudflare.com#<token>"
"""
import json
import sys
import urllib.error
import urllib.request


def parse_endpoint(argv):
    if len(argv) >= 3:
        return argv[1].rstrip("/"), argv[2]
    if len(argv) == 2 and "#" in argv[1]:
        url, token = argv[1].split("#", 1)
        return url.rstrip("/"), token
    print("usage: bridge_proxy.py <url> <token>  |  bridge_proxy.py <url>#<token>", file=sys.stderr)
    sys.exit(2)


def rpc(url, token, payload, timeout=30):
    body = json.dumps(payload).encode()
    req = urllib.request.Request(
        url + "/mcp",
        data=body,
        headers={
            "Content-Type": "application/json",
            "Authorization": "Bearer " + token,
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode()


def main():
    url, token = parse_endpoint(sys.argv)

    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except json.JSONDecodeError:
            continue

        # 通知类消息没有 id，转发后不必回包
        has_id = "id" in msg
        try:
            reply = rpc(url, token, msg)
        except urllib.error.HTTPError as e:
            reply = json.dumps({
                "jsonrpc": "2.0",
                "id": msg.get("id"),
                "error": {"code": -32000, "message": f"bridge http {e.code}"},
            })
        except Exception as e:  # noqa: BLE001
            reply = json.dumps({
                "jsonrpc": "2.0",
                "id": msg.get("id"),
                "error": {"code": -32000, "message": f"bridge unreachable: {e}"},
            })

        if has_id and reply:
            sys.stdout.write(reply.strip() + "\n")
            sys.stdout.flush()


if __name__ == "__main__":
    main()
