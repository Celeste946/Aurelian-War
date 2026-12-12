#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_icbm_plume.py —— 洲际导弹尾羽着色器的离线回归检查（零第三方依赖）。

检查项：
  1. core shader JSON 的 attributes / uniforms / samplers 与 GLSL 声明一致；
  2. 顶点着色器 out 与片元着色器 in 的名称、类型逐项对应；
  3. Java 顶点写入严格按 NEW_ENTITY 的 Position→Color→UV0→UV1→UV2→Normal
     （顺序错位会在运行时抛 "Not filled all elements of the vertex"）；
  4. 原版粒子尾迹已移除、客户端初始化链路已接入；
  5. 产物 JAR 内含全部 shader / 贴图 / class，PNG IDAT 未截断。

运行：python tools/verify_icbm_plume.py
"""
import json
import os
import re
import struct
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
NS = "chinas-heavy-duty-steel-vehicles"
SHADER_DIR = os.path.join(ROOT, "src", "main", "resources", "assets", NS, "shaders", "core")
TEX_DIR = os.path.join(ROOT, "src", "main", "resources", "assets", NS, "textures", "entity")
CLIENT = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com", "client")
JAR = os.path.join(ROOT, "build", "libs", NS + "-1.0.0.jar")

FAILURES = []


def check(cond, label, detail=""):
    status = "PASS" if cond else "FAIL"
    print("[%s] %s%s" % (status, label, ("  -- " + detail) if detail and not cond else ""))
    if not cond:
        FAILURES.append(label)


def read(path):
    with open(path, "r", encoding="utf-8") as f:
        return f.read()


def parse_decl(text, keyword):
    """返回 [(type, name)]，例如 'uniform float GameTime;' → ('float','GameTime')。"""
    out = []
    for m in re.finditer(r"^\s*%s\s+(\w+)\s+(\w+)\s*;" % keyword, text, re.M):
        out.append((m.group(1), m.group(2)))
    return out


def png_decode_check(path):
    with open(path, "rb") as f:
        blob = f.read()
    assert blob[:8] == b"\x89PNG\r\n\x1a\n"
    pos = 8
    idat = bytearray()
    w = h = None
    while pos < len(blob):
        ln = struct.unpack(">I", blob[pos:pos + 4])[0]
        tag = blob[pos + 4:pos + 8]
        data = blob[pos + 8:pos + 8 + ln]
        crc = struct.unpack(">I", blob[pos + 8 + ln:pos + 12 + ln])[0]
        assert crc == (zlib_crc32(tag + data)), "CRC mismatch"
        if tag == b"IHDR":
            w, h, depth, color = struct.unpack(">IIBB", data[:10])
            assert (depth, color) == (8, 6)
        if tag == b"IDAT":
            idat += data
        pos += 12 + ln
    import zlib
    decoded = zlib.decompress(bytes(idat))
    return w, h, len(decoded) == (1 + 4 * w) * h


def zlib_crc32(data):
    import zlib
    return zlib.crc32(data) & 0xFFFFFFFF


def main():
    print("== ICBM plume shader regression ==")
    cfg = json.loads(read(os.path.join(SHADER_DIR, "icbm_plume.json")))
    vsh = read(os.path.join(SHADER_DIR, "icbm_plume.vsh"))
    fsh = read(os.path.join(SHADER_DIR, "icbm_plume.fsh"))

    # 1. 顶点格式顺序
    expected_attrs = ["Position", "Color", "UV0", "UV1", "UV2", "Normal"]
    check(cfg["attributes"] == expected_attrs,
          "JSON attributes == NEW_ENTITY 顺序", str(cfg["attributes"]))
    vsh_ins = [n for _, n in parse_decl(vsh, "in")]
    check(vsh_ins == expected_attrs,
          "VS in == JSON attributes", str(vsh_ins))

    # 2. 顶点/片元 varying 对接
    v_outs = dict((n, t) for t, n in parse_decl(vsh, "out"))
    f_ins = dict((n, t) for t, n in parse_decl(fsh, "in"))
    check(v_outs == f_ins, "VS out == FS in (名称+类型)",
          "vs=%s fs=%s" % (v_outs, f_ins))
    check("fragColor" in v_outs or "fragColor" in [n for _, n in parse_decl(fsh, "out")],
          "FS 声明 fragColor")

    # 3. uniform / sampler 覆盖
    used = set()
    for t in (vsh, fsh):
        used |= set(n for _, n in parse_decl(t, "uniform"))
    # sampler2D 也是 uniform
    for t in (vsh, fsh):
        for m in re.finditer(r"^\s*uniform\s+sampler2D\s+(\w+)\s*;", t, re.M):
            used.add(m.group(1))
    json_uniforms = set(u["name"] for u in cfg["uniforms"])
    json_uniforms |= set(s["name"] for s in cfg.get("samplers", []))
    check(used <= json_uniforms, "GLSL uniform/sampler 全部在 JSON 声明",
          "missing=%s" % sorted(used - json_uniforms))
    check(json_uniforms >= {"ModelViewMat", "ProjMat", "GameTime",
                            "ColorModulator", "FogStart", "FogEnd", "Sampler0"},
          "JSON 含 MC 标准 uniform 集合")
    check(vsh.startswith("#version 150") and fsh.startswith("#version 150"),
          "GLSL #version 150 (MC 1.20.1)")
    reverse = []
    for m in re.finditer(r"smoothstep\(\s*([0-9.]+)\s*,\s*([0-9.]+)\s*,", fsh):
        if float(m.group(1)) > float(m.group(2)):
            reverse.append(m.group(0))
    check(not reverse, "smoothstep 无反向边界（GLSL 未定义行为）", str(reverse))

    # 4. Java 顶点写入顺序
    fx = read(os.path.join(CLIENT, "fx", "IcbmPlumeFx.java"))
    body = fx[fx.find("private static void vertex("):]
    body = body[:body.find("\n    }")]
    order = [".vertex(", ".color(", ".uv(", ".overlayCoords(", ".uv2(",
             ".normal(", ".endVertex()"]
    positions = [body.find(tok) for tok in order]
    check(all(p >= 0 for p in positions) and positions == sorted(positions),
          "Java 顶点写入顺序 == NEW_ENTITY", str(positions))
    check("compat ? alpha * COMPAT_ALPHA : alpha" in body
          and "overlayCoords(0, 0).uv2(LightTexture.FULL_BRIGHT)" in body,
          "兼容路径写满亮 UV2")
    check("overlayCoords(layer, 0)" in body, "自研路径用 UV1.x 传 layer")

    # 5. 旧粒子移除 / 初始化接入
    renderer = read(os.path.join(CLIENT, "render", "IcbmMissileRenderer.java"))
    check("addParticle" not in renderer and "ParticleTypes" not in renderer,
          "IcbmMissileRenderer 已移除原版粒子尾迹")
    client = read(os.path.join(CLIENT, "IcbmClient.java"))
    check("IcbmPlumeFx.init()" in client and "IcbmPlumeFx.tick(mc)" in client,
          "IcbmClient 已接入 init/tick")

    # 6. 贴图完整性
    for name in ("icbm_plume.png", "icbm_plume_compat.png"):
        p = os.path.join(TEX_DIR, name)
        ok = os.path.isfile(p)
        if ok:
            w, h, valid = png_decode_check(p)
            check(valid and (w, h) == (256, 256),
                  "贴图 %s 256² IDAT 完整" % name,
                  "%sx%s valid=%s" % (w, h, valid))
        else:
            check(False, "贴图 %s 存在" % name)

    # 7. 产物 JAR
    if os.path.isfile(JAR):
        with zipfile.ZipFile(JAR) as z:
            names = set(z.namelist())
        needed = [
            "assets/%s/shaders/core/icbm_plume.json" % NS,
            "assets/%s/shaders/core/icbm_plume.vsh" % NS,
            "assets/%s/shaders/core/icbm_plume.fsh" % NS,
            "assets/%s/textures/entity/icbm_plume.png" % NS,
            "assets/%s/textures/entity/icbm_plume_compat.png" % NS,
            "chinese/steel/com/client/fx/IcbmPlumeFx.class",
            "chinese/steel/com/client/fx/IcbmPlumeShaders.class",
            "chinese/steel/com/client/fx/IcbmPlumeRenderTypes.class",
        ]
        missing = [n for n in needed if n not in names]
        check(not missing, "JAR 含 8 项新资源/类", "missing=%s" % missing)
    else:
        check(False, "产物 JAR 存在", JAR)

    print("== %d failure(s) ==" % len(FAILURES))
    return 1 if FAILURES else 0


def _reverse_smoothstep(text):
    return text


if __name__ == "__main__":
    sys.exit(main())
