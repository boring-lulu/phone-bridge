#!/usr/bin/env python3
"""把 cloudflared 二进制里的 /etc/resolv.conf 等长替换为 //proc/self/fd/0。

等长替换是关键：不改变 ELF 内任何偏移，字符串表的引用仍然有效。
"""
import sys


def patch(src_path: str, dst_path: str) -> int:
    with open(src_path, "rb") as f:
        data = f.read()

    old = b"/etc/resolv.conf"
    new = b"//proc/self/fd/0"
    assert len(old) == len(new), "替换必须等长"

    count = data.count(old)
    data = data.replace(old, new)

    with open(dst_path, "wb") as f:
        f.write(data)

    print(f"patched {count} occurrence(s) of {old!r} -> {new!r}")
    if count == 0:
        print("警告：未找到待替换字符串，该二进制可能已自带 Android 适配", file=sys.stderr)
    return count


if __name__ == "__main__":
    if len(sys.argv) != 3:
        print("usage: patch_resolv.py <src> <dst>", file=sys.stderr)
        sys.exit(2)
    patch(sys.argv[1], sys.argv[2])
