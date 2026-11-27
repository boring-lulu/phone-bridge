#!/usr/bin/env bash
# 拉取 cloudflared(aarch64/Android) 并打补丁，产出 app/src/main/jniLibs/arm64-v8a/libcloudflared.so
#
# 为什么要这一步：Android 上没有 /etc/resolv.conf，Go 的解析器会失败。
# 做法是把二进制里的 "/etc/resolv.conf"（16 字节）等长替换成 "//proc/self/fd/0"（16 字节），
# 运行时再把 DNS 配置写进子进程 stdin。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="$ROOT/app/src/main/jniLibs/arm64-v8a/libcloudflared.so"
WORK="$(mktemp -d)"
REPO="https://packages.termux.dev/apt/termux-main"

mkdir -p "$(dirname "$DEST")"

echo "==> 获取包索引"
curl -fsSL -o "$WORK/Packages.gz" "$REPO/dists/stable/main/binary-aarch64/Packages.gz"
# 注意：awk 不能提前 exit，否则 gunzip 收到 SIGPIPE，配合 pipefail 会让脚本静默中断
FILE_PATH="$(gunzip -c "$WORK/Packages.gz" | awk '
  /^Package: cloudflared$/ {found=1; next}
  found && /^Filename:/ && !done {print $2; done=1}
')"
if [ -z "${FILE_PATH:-}" ]; then
  echo "未在索引中找到 cloudflared" >&2
  exit 1
fi
echo "==> 包路径: $FILE_PATH"

echo "==> 下载 deb"
curl -fsSL -o "$WORK/cf.deb" "$REPO/$FILE_PATH"

echo "==> 解包"
cd "$WORK"
ar x cf.deb
tar -xf data.tar.xz
SRC="$WORK/data/data/com.termux/files/usr/bin/cloudflared"
if [ ! -f "$SRC" ]; then
  echo "解包后未找到二进制" >&2
  exit 1
fi

echo "==> 打 resolv.conf 补丁"
python3 "$ROOT/scripts/patch_resolv.py" "$SRC" "$DEST"

chmod 755 "$DEST"
echo "==> 完成: $DEST"
ls -lh "$DEST"
echo
echo "提示："
echo "  1) 该文件已被 .gitignore 忽略，不随仓库分发"
echo "  2) cloudflared 上游为 Apache-2.0，分发 APK 时请保留 NOTICE 与许可证"
