"""把 sapsan（洲际导弹车）网格里的车轮拆成独立部件，供行驶转动动画使用。

背景：烘焙产物只有 `body` + `canister` 两个部件，车轮是 body 的一部分，渲染时
无法单独绕轴旋转。本脚本按几何把车轮切出来：

  1. **找轮毂种子**：轮胎侧盘是固定在 x=±1.19 的 8 个三角形平面，y∈[0,0.91]；
     把这些「全顶点 |x| 相同且落在轮宽内」的三角形按 z 聚类，得到每个轮子的轮心；
  2. **圆柱切割**：所有顶点都在 (y,z) 平面内距轮心 ≤ R_CUT、且 |x| ≤ X_MAX 的三角形
     归入该轮（轮胎半径 0.455，R_CUT=0.48 只切轮胎，不碰翼子板）；
  3. 输出 JSON 追加 `wheel<i>` 部件：pivot = 轮心，axis = (1,0,0)（左右同轴，方向由
     渲染器按左右侧取反）。

用法：
    python tools/split_tel_wheels.py                    # 就地重写 mesh（先备份 .bak）
    python tools/split_tel_wheels.py --report-only      # 只打印切分结果
    python tools/split_tel_wheels.py --no-spokes        # 不生成轮毂标记条

<h2>为什么还要加“轮毂标记条”</h2>
轮胎是低多边形圆柱 + 迷彩贴图，几乎轴对称：只靠几何自转，**在 60fps 下看不出在转**
（48°/帧 的八边形棱线会变成抖动而不是滚动）。所以每个轮心额外生成一根亮色窄条
（取自贴图里唯一的高光金属 texel），随轮子一起转 —— 这是让滚动方向与速度可读的
最小代价标记，不新增贴图、不影响停放外观（只是轮毂上多一道浅色加强筋）。
"""
import argparse
import json
import math
import os
import shutil
import sys
from collections import defaultdict

MESH = ("src/main/resources/assets/chinas-heavy-duty-steel-vehicles/"
        "entity/sapsan_mesh.json")

# ---- 几何常量（由 sapsan 网格实测）----
R_CUT = 0.48        # 切割半径（轮胎外缘 0.455 + 余量）
X_MIN = 0.70        # 轮宽下限：轮胎内侧盘在 |x| ≈ 0.8，胎面横跨 0.9~1.2；
                    # 更内侧（|x| ≤ 0.2）是桥壳/悬挂，转起来会穿帮，必须排除
X_MAX = 1.30        # 轮宽上限（轮胎侧面在 |x| = 1.19）
Y_MAX = 0.98        # 只有低于这个高度的三角形才可能是轮胎
HUB_X = 1.19        # 侧盘所在 |x|


def tri_verts(data, t):
    vs = []
    for v in range(3):
        o = t * 24 + v * 8
        vs.append((data[o], data[o + 1], data[o + 2]))
    return vs


def find_hubs(tris, data):
    """返回 [(side, hubY, hubZ)]，side=+1/-1。"""
    seeds = defaultdict(list)
    for t in range(tris):
        vs = tri_verts(data, t)
        if max(abs(p[0]) for p in vs) > HUB_X + 0.02:
            continue
        if min(abs(p[0]) for p in vs) < HUB_X - 0.02:
            continue
        if max(p[1] for p in vs) > Y_MAX:
            continue
        side = 1 if vs[0][0] > 0 else -1
        cz = sum(p[2] for p in vs) / 3.0
        seeds[side].append((cz, min(p[1] for p in vs), max(p[1] for p in vs)))

    hubs = []
    for side, pts in seeds.items():
        pts.sort()
        groups = []
        cluster = [pts[0]]
        for item in pts[1:]:
            if item[0] - cluster[-1][0] > 0.30:
                groups.append(cluster)
                cluster = [item]
            else:
                cluster.append(item)
        groups.append(cluster)
        for g in groups:
            # 轮胎侧盘必须「接近整圆」：y 从贴地(≈0)一直到轮顶(≈0.9)。
            # 挡泥板/踏板在同一个 x 平面上，但只有半截高度（y 0.4~0.9），据此剔除。
            ymin = min(p[1] for p in g)
            ymax = max(p[2] for p in g)
            if ymin > 0.15 or ymax < 0.80:
                continue
            hubs.append((side, (ymin + ymax) * 0.5,
                         sum(p[0] for p in g) / len(g)))
    hubs.sort(key=lambda h: (h[2], h[0]))
    return hubs


# 贴图里唯一的高光金属 texel（212,212,212），用作轮毂标记条的颜色
SPOKE_U = 0.7012
SPOKE_V = 0.1113
SPOKE_W = 0.002          # uv 抖动，避免采样到相邻像素
# 轮胎外侧面实测在 |x| = 1.25（不是侧盘的 1.19），标记条必须贴到 1.26，
# 否则会被胎壁整片遮住（实测 1.205 完全看不见）。
SPOKE_X_OFF = 0.070
SPOKE_LEN = 0.20         # 条长（格）：从轮心到轮辋的一半
SPOKE_HALF_W = 0.028     # 条半宽


def spoke(side, hy, hz):
    """生成一根随轮子旋转的亮色标记条（2 个三角形）。"""
    x = side * (HUB_X + SPOKE_X_OFF)
    y0, y1 = hy + 0.03, hy + 0.03 + SPOKE_LEN
    z0, z1 = hz - SPOKE_HALF_W, hz + SPOKE_HALF_W
    nx, ny, nz = side, 0.0, 0.0
    u0, v0 = SPOKE_U, SPOKE_V
    u1, v1 = SPOKE_U + SPOKE_W, SPOKE_V + SPOKE_W
    # 逆时针（从 +x 侧看）：左下、右下、右上、左上
    corners = [
        (x, y0, z0, u0, v1),
        (x, y0, z1, u1, v1),
        (x, y1, z1, u1, v0),
        (x, y1, z0, u0, v0),
    ]
    tri = []
    for idx in (0, 1, 2, 0, 2, 3):
        cx, cy, cz, uu, vv = corners[idx]
        tri.extend([cx, cy, cz, uu, vv, nx, ny, nz])
    return tri


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", default=MESH)
    ap.add_argument("--report-only", action="store_true")
    ap.add_argument("--no-spokes", action="store_true",
                    help="不生成轮毂标记条（纯几何自转，滚动不易读）")
    a = ap.parse_args()

    doc = json.load(open(a.mesh, encoding="utf-8"))
    body = next(p for p in doc["parts"] if p["name"] == "body")
    data, tris = body["data"], body["tris"]
    hubs = find_hubs(tris, data)
    print(f"检测到 {len(hubs)} 个轮毂：")
    for side, hy, hz in hubs:
        print(f"  x{'+' if side > 0 else '-'}  hub=(y={hy:.3f}, z={hz:+.3f})")

    # 每个三角形归属：最近的轮心（且在圆柱内），否则留在 body
    assign = [None] * tris
    for t in range(tris):
        vs = tri_verts(data, t)
        if max(p[1] for p in vs) > Y_MAX:
            continue
        if max(abs(p[0]) for p in vs) > X_MAX or min(abs(p[0]) for p in vs) < X_MIN:
            continue
        best = None
        best_d = 1e9
        for i, (side, hy, hz) in enumerate(hubs):
            if (vs[0][0] > 0) != (side > 0):
                continue
            ok = True
            dmax = 0.0
            for (x, y, z) in vs:
                d = math.hypot(y - hy, z - hz)
                dmax = max(dmax, d)
                if d > R_CUT:
                    ok = False
                    break
            if ok and dmax < best_d:
                best_d = dmax
                best = i
        assign[t] = best

    picked = sum(1 for x in assign if x is not None)
    print(f"车轮三角形 {picked}/{tris}，机体保留 {tris - picked}")

    if a.report_only:
        for i, (side, hy, hz) in enumerate(hubs):
            n = sum(1 for x in assign if x == i)
            print(f"  wheel{i:<2} x{'+' if side > 0 else '-'} z={hz:+.2f} tris={n}")
        return

    # 输出：body（剩余）+ canister + wheel<i>
    def pack(idx_list):
        out = []
        for t in idx_list:
            out.extend(data[t * 24:(t + 1) * 24])
        return out

    parts = []
    remain = [t for t in range(tris) if assign[t] is None]
    parts.append({"name": "body", "tris": len(remain), "data": pack(remain),
                  "pivot": body.get("pivot", [0, 0, 0])})
    for p in doc["parts"]:
        if p["name"] == "canister":
            parts.append(p)
    for i, (side, hy, hz) in enumerate(hubs):
        idx = [t for t in range(tris) if assign[t] == i]
        data_out = pack(idx)
        if not a.no_spokes:
            data_out += spoke(side, hy, hz)
            idx = idx + [None] * (len(data_out) // 24 - len(idx))
        parts.append({
            "name": f"wheel{i}",
            "tris": len(data_out) // 24,
            "data": data_out,
            "pivot": [round(side * HUB_X, 3), round(hy, 3), round(hz, 3)],
            "axis": [1.0, 0.0, 0.0],
        })

    # 备份必须放在 resources 之外：Gradle 的 processResources 会把 .bak 一起打进 JAR
    bak = "tools/mesh_backup/sapsan_mesh.original.json"
    if not os.path.exists(bak):
        os.makedirs(os.path.dirname(bak), exist_ok=True)
        shutil.copy2(a.mesh, bak)
    doc["parts"] = parts
    with open(a.mesh, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
    print(f"写出 {a.mesh}（备份 {bak}），"
          f"部件 {[p['name'] for p in parts]}")


if __name__ == "__main__":
    main()
