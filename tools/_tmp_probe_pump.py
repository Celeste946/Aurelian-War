"""一次性探针：扫描存档里的 m1a2 实体与 fuel_pump / service_pipe 方块实体，输出关键字段。
用法: python tools/_tmp_probe_pump.py "<world dir>"
"""
import gzip
import io
import os
import struct
import sys
import zlib

TAG_END, TAG_BYTE, TAG_SHORT, TAG_INT, TAG_LONG, TAG_FLOAT, TAG_DOUBLE, TAG_BYTE_ARR, \
    TAG_STR, TAG_LIST, TAG_COMPOUND, TAG_INT_ARR, TAG_LONG_ARR = range(13)


class Nbt:
    __slots__ = ("t", "v")

    def __init__(self, t, v):
        self.t = t
        self.v = v

    def __repr__(self):
        return f"<{self.t}:{self.v!r}>"


def read(f, t):
    if t == TAG_BYTE:
        return struct.unpack(">b", f.read(1))[0]
    if t == TAG_SHORT:
        return struct.unpack(">h", f.read(2))[0]
    if t == TAG_INT:
        return struct.unpack(">i", f.read(4))[0]
    if t == TAG_LONG:
        return struct.unpack(">q", f.read(8))[0]
    if t == TAG_FLOAT:
        return struct.unpack(">f", f.read(4))[0]
    if t == TAG_DOUBLE:
        return struct.unpack(">d", f.read(8))[0]
    if t == TAG_BYTE_ARR:
        n = struct.unpack(">i", f.read(4))[0]
        return f.read(n)
    if t == TAG_STR:
        n = struct.unpack(">H", f.read(2))[0]
        return f.read(n).decode("utf-8", "replace")
    if t == TAG_LIST:
        et = f.read(1)[0]
        n = struct.unpack(">i", f.read(4))[0]
        return [read(f, et) for _ in range(max(0, n))]
    if t == TAG_COMPOUND:
        d = {}
        while True:
            tt = f.read(1)[0]
            if tt == TAG_END:
                return d
            name = read(f, TAG_STR)
            d[name] = read(f, tt)
    if t == TAG_INT_ARR:
        n = struct.unpack(">i", f.read(4))[0]
        return list(struct.unpack(f">{n}i", f.read(4 * n)))
    if t == TAG_LONG_ARR:
        n = struct.unpack(">i", f.read(4))[0]
        return list(struct.unpack(f">{n}q", f.read(8 * n)))
    raise ValueError(f"bad tag {t}")


def parse_root(data):
    f = io.BytesIO(data)
    t = f.read(1)[0]
    if t == TAG_END:
        return None
    read(f, TAG_STR)
    return read(f, t)


def iter_chunks(path):
    with open(path, "rb") as fh:
        hdr = fh.read(8192)
        if len(hdr) < 8192:
            return
        for i in range(1024):
            raw = struct.unpack(">I", hdr[i * 4:i * 4 + 4])[0]
            off, cnt = raw >> 8, raw & 0xFF
            if off == 0 or cnt == 0:
                continue
            fh.seek(off * 4096)
            length, ctype = struct.unpack(">IB", fh.read(5))
            payload = fh.read(length - 1)
            if ctype == 1:
                raw = gzip.decompress(payload)
            elif ctype == 2:
                raw = zlib.decompress(payload)
            else:
                continue
            yield parse_root(raw)


def walk(node, out, depth=0):
    if isinstance(node, dict):
        for k, v in node.items():
            if isinstance(v, dict):
                out.append((depth, k, v))
                walk(v, out, depth + 1)
            elif isinstance(v, list):
                for item in v:
                    if isinstance(item, dict):
                        out.append((depth, k, item))
                        walk(item, out, depth + 1)


def main(world):
    for sub in ("region", "entities"):
        d = os.path.join(world, sub)
        if not os.path.isdir(d):
            continue
        for fn in sorted(os.listdir(d)):
            if not fn.endswith(".mca"):
                continue
            p = os.path.join(d, fn)
            try:
                chunks = list(iter_chunks(p))
            except Exception as e:
                print(f"!! {fn}: {e}")
                continue
            for root in chunks:
                if not isinstance(root, dict):
                    continue
                found = []
                walk(root, found)
                for _, key, node in found:
                    if not isinstance(node, dict):
                        continue
                    bid = node.get("id")
                    if not isinstance(bid, str):
                        continue
                    if bid.endswith(":m1a2") or bid.endswith(":icbm_tel"):
                        pos = [node.get("Pos"), node.get("Health"), node.get("Fuel"),
                               node.get("Energy"), node.get("id")]
                        print(f"[{sub}/{fn}] ENTITY {bid} {pos}")
                    elif "fuel_pump" in bid or "service_pipe" in bid or "power_supply" in bid:
                        keys = {k: v for k, v in node.items()
                                if k in ("id", "x", "y", "z", "Fuel", "Dispatch", "TargetId",
                                         "TargetHealth", "Locked", "Working", "Energy")}
                        print(f"[{sub}/{fn}] BE {keys}")


if __name__ == "__main__":
    main(sys.argv[1])
