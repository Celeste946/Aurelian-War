#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 座舱内饰：把 Blockbench 工程产出的几何与贴图接进模组。

来源（Blockbench 工程 `制作模型/f14_cockpit/f14_cockpit.bbmodel`）：
    f14_cockpit_atlas.png   2048² 图集，内饰图块固定落在 (1280,1152)+512²
    f14_cockpit_tris.json   {"texW","texH","count","data":[x,y,z,u,v,nx,ny,nz]*3*count}

三步（顺序不能变）：
    1) `--paint`  把图块贴进 **源贴图** `assets/f-14/f-14wl.png` 与 `f-14.gltf` 内嵌图
                  —— 必须走源贴图：bake 的 `copy_texture` 从 gltf 内嵌图复制，
                  直接改 `textures/entity/f14.png` 会被下一次烘焙冲掉。
    2) 烘焙：      python -c "import sys;sys.path.insert(0,'tools');import bake_aircraft as b;
                              b.bake([s for s in b.SPECS if s['id']=='f14'][0])"
    3) `--mesh`   把内饰三角形并进 `entity/f14_mesh.json` 的 `body` 部件
                  （body 静态无动画，并进去零 Java 改动、同批次绘制）

⚠️ 每次重新烘焙后都要再跑一次 `--mesh`（烘焙会重写 f14_mesh.json）。
   脚本幂等：`_cockpit_interior` 记录已并入的三角形数，重跑先剥离再追加。

为什么并进 body 而不是单独部件：
    F14Renderer 只按名字取 body / seat / wingL… 这几个部件，新增部件要改 Java；
    内饰是纯静态几何，跟着 body 一趟画完最省事，且包围盒仍在 body 内部（不影响剔除）。

为什么删掉 `seat` 部件：
    旧座椅是 gltf 里 `cokpit` 节点的两块棕色方块（z −4.07..−2.20、头顶到 y 2.5），
    新内饰自带前后两张座椅，留着会与新座椅互相穿插。烘焙配置里它仍在 —— 所以本脚本
    每次都要再删一遍。

用法：
    python tools/gen_f14_cockpit_interior.py --paint
    python tools/gen_f14_cockpit_interior.py --mesh
    python tools/gen_f14_cockpit_interior.py --preview   # 只写 build/reports 下的临时件
"""
import argparse
import base64
import json
import os
import shutil

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(ROOT, "src/main/resources/assets")
MOD = os.path.join(ASSETS, "chinas-heavy-duty-steel-vehicles")

WS = r"E:/实战项目/3D模型/模组开发/制作模型/f14_cockpit"
TRIS = os.path.join(WS, "f14_cockpit_tris.json")
ATLAS = os.path.join(WS, "f14_cockpit_atlas.png")

TEX_SRC = os.path.join(ASSETS, "f-14", "f-14wl.png")
GLTF = os.path.join(ASSETS, "f-14", "f-14.gltf")
MESH = os.path.join(MOD, "entity", "f14_mesh.json")
ENTITY_TEX = os.path.join(MOD, "textures/entity/f14.png")

PLATE = (1280, 1152, 512, 512)   # 图块区在 2048² 图集里的位置（与 bbmodel 一致）
MARK = "_cockpit_interior"

# 座舱开口裁切盒（最终模型空间，Y 上 / 机头 −Z）。
# 源模型是**封死**的：甲板在 y 2.0~2.3 之间连续铺过座舱段，不裁的话第一人称
# 看到的就是一层深色蒙皮，内饰全被闷在下面。裁掉盒内三角形后，槽体外沿 ±0.37
# 正好压住裁口锯齿，露出真正的座舱井。
CARVE = (-0.37, 1.22, -4.70, 0.37, 2.62, -1.76)


def _in_carve(cx, cy, cz):
    return (CARVE[0] <= cx <= CARVE[3] and CARVE[1] <= cy <= CARVE[4]
            and CARVE[2] <= cz <= CARVE[5])


def carve_body(part):
    """删除座舱开口范围内的三角形（按重心判定），返回删除数量。"""
    d = part["data"]
    out = []
    removed = 0
    for t in range(part["tris"]):
        o = t * 24
        cx = (d[o] + d[o + 8] + d[o + 16]) / 3.0
        cy = (d[o + 1] + d[o + 9] + d[o + 17]) / 3.0
        cz = (d[o + 2] + d[o + 10] + d[o + 18]) / 3.0
        if _in_carve(cx, cy, cz):
            removed += 1
            continue
        out.extend(d[o:o + 24])
    part["data"] = out
    part["tris"] = len(out) // 24
    return removed


def _load_tris():
    doc = json.load(open(TRIS, encoding="utf-8"))
    if doc.get("texW") != 2048 or doc.get("texH") != 2048:
        raise SystemExit(f"三角形文件的图集尺寸不是 2048²：{doc.get('texW')}x{doc.get('texH')}")
    data = doc["data"]
    if len(data) % 24:
        raise SystemExit("顶点数据长度不是 24 的整数倍（每三角形 3 顶点 × 8 float）")
    tris = len(data) // 24
    if tris != doc.get("count"):
        raise SystemExit(f"三角形计数不一致：data={tris} count={doc.get('count')}")
    return data, tris


def _plate_image():
    im = Image.open(ATLAS).convert("RGBA")
    if im.size != (2048, 2048):
        raise SystemExit(f"Blockbench 导出的图集尺寸应为 2048²，实际 {im.size}")
    x, y, w, h = PLATE
    plate = im.crop((x, y, x + w, y + h))
    alpha = plate.getchannel("A")
    hist = alpha.histogram()
    opaque = hist[255]
    if opaque < w * h:
        print(f"[warn] 图块区有 {w*h-opaque} 个非全不透明像素（烘焙 fill_transparent 会覆盖它们）")
    return plate


def cmd_paint(_a):
    plate = _plate_image()
    x, y, _w, _h = PLATE

    # 1) 源贴图
    src = Image.open(TEX_SRC).convert("RGBA")
    src.paste(plate, (x, y))
    src.save(TEX_SRC)
    print(f"[paint] {os.path.relpath(TEX_SRC, ROOT)} <- 图块 {PLATE}")

    # 2) gltf 内嵌贴图（bake 的 copy_texture 读这里）
    doc = json.load(open(GLTF, encoding="utf-8"))
    img = doc["images"][0]
    old = img["uri"].split(",", 1)[1]
    new = base64.b64encode(open(TEX_SRC, "rb").read()).decode("ascii")
    if new != old:
        img["uri"] = "data:image/png;base64," + new
        with open(GLTF, "w", encoding="utf-8") as fh:
            json.dump(doc, fh, separators=(",", ":"))
        print(f"[paint] {os.path.relpath(GLTF, ROOT)} 内嵌贴图已更新")
    else:
        print("[paint] gltf 内嵌贴图已是最新")


def cmd_mesh(_a):
    data, tris = _load_tris()
    doc = json.load(open(MESH, encoding="utf-8"))
    parts = doc["parts"]

    body = next((p for p in parts if p["name"] == "body"), None)
    if body is None:
        raise SystemExit("f14_mesh.json 里没有 body 部件")

    # 幂等：先剥掉上一次并入的数据
    if doc.get(MARK):
        body["data"] = body["data"][: -doc[MARK] * 24]
        body["tris"] = len(body["data"]) // 24
        print(f"[mesh] 剥离上次并入的 {doc[MARK]} tris")

    # 旧棕色座椅退场
    before = len(parts)
    parts[:] = [p for p in parts if p["name"] != "seat"]
    if len(parts) != before:
        print("[mesh] 移除烘焙产物里的 seat 部件（旧低模座椅）")

    cut = carve_body(body)
    print(f"[mesh] 裁开座舱甲板：移除 {cut} tris（盒 {CARVE}）")

    body["data"].extend(data)
    body["tris"] = len(body["data"]) // 24
    doc[MARK] = tris

    with open(MESH, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, separators=(",", ":"))
    print(f"[mesh] body += {tris} tris（合计 {body['tris']}），parts={[p['name'] for p in parts]}")
    print("[mesh] 完成。若之后重新烘焙，必须再跑一次 --mesh。")


def cmd_preview(_a):
    """写一份临时网格 + 贴图到 build/reports，供 tools/f14_cockpit_closeup.py 使用。"""
    data, tris = _load_tris()
    doc = json.load(open(MESH, encoding="utf-8"))
    parts = doc["parts"]
    body = next(p for p in parts if p["name"] == "body")
    if doc.get(MARK):
        body["data"] = body["data"][: -doc[MARK] * 24]
        body["tris"] = len(body["data"]) // 24
    parts[:] = [p for p in parts if p["name"] not in ("seat", "interior")]
    carve_body(body)
    body["data"].extend(data)
    body["tris"] = len(body["data"]) // 24
    doc[MARK] = tris

    out = os.path.join(ROOT, "build/reports/cockpit_preview")
    os.makedirs(out, exist_ok=True)
    mesh_out = os.path.join(out, "f14_mesh_cockpit.json")
    tex_out = os.path.join(out, "f14_cockpit_preview.png")
    json.dump(doc, open(mesh_out, "w", encoding="utf-8"), separators=(",", ":"))
    tex = Image.open(ENTITY_TEX).convert("RGBA")
    x, y, _w, _h = PLATE
    tex.paste(_plate_image(), (x, y))
    tex.save(tex_out)
    print(f"[preview] {mesh_out}\n[preview] {tex_out}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--paint", action="store_true")
    ap.add_argument("--mesh", action="store_true")
    ap.add_argument("--preview", action="store_true")
    a = ap.parse_args()
    if not (a.paint or a.mesh or a.preview):
        ap.error("至少给一个动作：--paint / --mesh / --preview")
    if a.paint:
        cmd_paint(a)
    if a.mesh:
        cmd_mesh(a)
    if a.preview:
        cmd_preview(a)


if __name__ == "__main__":
    main()
