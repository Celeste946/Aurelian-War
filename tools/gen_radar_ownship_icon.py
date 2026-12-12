"""
生成雷达「本机图标」美术纹理 + 表盘预览（纯标准库，无 Pillow/numpy 依赖）。

产物：
  - chinese-steel-template-1.20.1/src/client/resources/assets/chinese-steel/textures/icon/fighter.png
  - chinas-heavy-duty-steel-vehicles-template-1.20.1/src/main/resources/assets/.../textures/gui/j20_ownship.png
  - 本目录 ownship_icon_preview.png（雷达盘效果预览，供视觉核查）

设计：128x128 RGBA，3x 超采样抗锯齿；俯视隐身战斗机（尖机头 / 后掠三角翼 /
鸭翼 / 双垂尾 / 双发喷口），冰白机体 + 青绿发光描边 + 座舱/翼面线稿 + 暖白核心。
机头朝上（-Y），便于 HUD 按航向旋转。主包 icon 着色器是 uColor.rgb * tex.rgb，
因此主体用高明度色，纯白 tint 下仍能完整显示。
"""
from pathlib import Path
import math
import struct
import zlib

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)

ROOT = Path("E:/实战项目/3D模型/模组开发")
MAIN_ICON = ROOT / "chinese-steel-template-1.20.1/src/client/resources/assets/chinese-steel/textures/icon/fighter.png"
EXP_ICON = ROOT / "chinas-heavy-duty-steel-vehicles-template-1.20.1/src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/gui/j20_ownship.png"
PREVIEW = Path(artifact_path("previews", "ownship_icon_preview.png", subdir="hud"))

SIZE = 128
SS = 3  # 超采样倍率

# ---------------------------------------------------------------- 多边形（归一化 [-1,1]，y 向下，机头 -Y）
def mirror(poly):
    return [(-x, y) for x, y in reversed(poly)]

FUSELAGE = [(0.0, -0.94), (0.075, -0.70), (0.088, -0.34), (0.100, 0.10),
            (0.135, 0.55), (0.150, 0.80), (-0.150, 0.80), (-0.135, 0.55),
            (-0.100, 0.10), (-0.088, -0.34), (-0.075, -0.70)]
WING_R = [(0.085, -0.10), (0.84, 0.42), (0.84, 0.50), (0.16, 0.62)]
CANARD_R = [(0.070, -0.50), (0.38, -0.30), (0.37, -0.24), (0.085, -0.40)]
FIN_R = [(0.090, 0.42), (0.27, 0.74), (0.31, 0.70), (0.17, 0.38)]
NOZZLE_R = [(0.045, 0.70), (0.145, 0.70), (0.145, 0.82), (0.045, 0.82)]
BODY = [FUSELAGE, WING_R, mirror(WING_R), CANARD_R, mirror(CANARD_R),
        FIN_R, mirror(FIN_R), NOZZLE_R, mirror(NOZZLE_R)]
CANOPY = [(0.0, -0.64), (0.052, -0.44), (0.0, -0.31), (-0.052, -0.44)]
CORE = [(0.0, -0.075), (0.040, 0.0), (0.0, 0.075), (-0.040, 0.0)]

# 线稿（线段端点，归一化）
LINES = [
    ((0.0, -0.86), (0.0, 0.66)),          # 机身中线
    ((0.10, -0.08), (0.78, 0.45)),        # 右翼前缘分界
    ((-0.10, -0.08), (-0.78, 0.45)),
    ((0.075, -0.46), (0.34, -0.29)),      # 右鸭翼分界
    ((-0.075, -0.46), (-0.34, -0.29)),
    ((0.10, 0.44), (0.26, 0.70)),         # 右垂尾分界
    ((-0.10, 0.44), (-0.26, 0.70)),
]


def point_in_poly(x, y, poly):
    inside = False
    n = len(poly)
    for i in range(n):
        x1, y1 = poly[i]
        x2, y2 = poly[(i + 1) % n]
        if (y1 > y) != (y2 > y):
            xi = x1 + (y - y1) * (x2 - x1) / (y2 - y1)
            if x < xi:
                inside = not inside
    return inside


def dist_to_segment(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    t = ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)
    t = max(0.0, min(1.0, t))
    return math.hypot(px - (ax + t * dx), py - (ay + t * dy))


def dist_to_poly(x, y, poly):
    best = 1e9
    n = len(poly)
    for i in range(n):
        x1, y1 = poly[i]
        x2, y2 = poly[(i + 1) % n]
        d = dist_to_segment(x, y, x1, y1, x2, y2)
        if d < best:
            best = d
    return best


def on_line(x, y, ax, ay, bx, by, width):
    return dist_to_segment(x, y, ax, ay, bx, by) < width


def on_poly(x, y, poly):
    return point_in_poly(x, y, poly)


def lerp(a, b, t):
    return a + (b - a) * max(0.0, min(1.0, t))


def mix(c1, c2, t):
    return tuple(lerp(c1[i], c2[i], t) for i in range(4))


BODY_HEAD = (244, 252, 255, 255)
BODY_TAIL = (168, 207, 224, 255)
EDGE = (111, 240, 200, 255)
GLOW = (63, 216, 168, 0)
CANOPY_C = (24, 78, 96, 255)
LINE_C = (78, 127, 140, 255)
CORE_C = (255, 233, 168, 255)


def sample(nx, ny):
    """返回单个超采样点的 RGBA（未预乘）。"""
    inside = any(on_poly(nx, ny, p) for p in BODY)
    d = min(dist_to_poly(nx, ny, p) for p in BODY)

    if inside:
        # 机体纵向渐变 + 横向高光
        t = (ny + 0.94) / 1.76
        col = mix(BODY_HEAD, BODY_TAIL, t * 0.85)
        hi = 1.0 - min(1.0, abs(nx) / 0.16)
        col = (min(255, col[0] + 12 * hi), min(255, col[1] + 10 * hi),
               min(255, col[2] + 8 * hi), 255)
        # 亮青描边（3px @128 → 归一化 0.024）
        if d < 0.024:
            col = mix(EDGE, col, d / 0.024)
        # 座舱盖
        if on_poly(nx, ny, CANOPY):
            col = mix(CANOPY_C, col, 0.18)
        # 翼面 / 机身线稿
        for (ax, ay), (bx, by) in LINES:
            if on_line(nx, ny, ax, ay, bx, by, 0.010):
                col = mix(LINE_C, col, 0.30)
        # 中心暖白核心
        if on_poly(nx, ny, CORE):
            col = mix(CORE_C, col, 0.25)
        return col

    # 外发光：距轮廓 0..0.105，平方衰减
    if d < 0.105:
        f = (1.0 - d / 0.105) ** 2
        return (GLOW[0], GLOW[1], GLOW[2], 0.58 * f * 255)
    return (0, 0, 0, 0)


def render_icon():
    n = SIZE * SS
    acc = [[0.0] * 4 for _ in range(SIZE * SIZE)]
    for sy in range(n):
        ny = (sy + 0.5) / (n * 0.5) - 1.0
        for sx in range(n):
            nx = (sx + 0.5) / (n * 0.5) - 1.0
            # 包围盒外直接跳过（发光半径 0.105）
            if abs(nx) > 0.97 or ny < -1.02 or ny > 0.94:
                continue
            r, g, b, a = sample(nx, ny)
            idx = (sy // SS) * SIZE + (sx // SS)
            row = acc[idx]
            row[0] += r * a / 255.0
            row[1] += g * a / 255.0
            row[2] += b * a / 255.0
            row[3] += a
    k = SS * SS
    out = []
    for row in acc:
        a = row[3] / k
        if a <= 0.0:
            out.append((0, 0, 0, 0))
        else:
            # acc[0..2] 是 sum(color * alpha / 255)；acc[3] 是 sum(alpha)。
            # 反解预乘：color = 255 * sum(c*a/255) / sum(a)（按 alpha 加权平均）。
            s = row[3]
            out.append((int(min(255, row[0] * 255.0 / s)),
                        int(min(255, row[1] * 255.0 / s)),
                        int(min(255, row[2] * 255.0 / s)),
                        int(min(255, a))))
    return out


def write_png(path, w, h, pixels):
    raw = bytearray()
    for y in range(h):
        raw.append(0)  # filter None
        for x in range(w):
            r, g, b, a = pixels[y * w + x]
            raw += bytes((r & 255, g & 255, b & 255, a & 255))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(png)
    return len(png)


def render_preview(icon):
    """512x512 雷达盘预览：深色地形底 + 距离环 + 扫描带 + 放大的本机图标。"""
    W = H = 512
    cx = cy = 256.0
    R = 232.0
    icon_scale = 3  # 128 → 384 里的实际绘制尺寸用 96px（表盘中心 18px 的放大示意）
    draw_size = 112
    buf = [(0, 0, 0, 0)] * (W * H)
    for y in range(H):
        for x in range(W):
            dx, dy = x - cx, y - cy
            r = math.hypot(dx, dy) / R
            if r > 1.0:
                continue
            # 地形底：低饱和冷色 + 网格纹理
            grid = 0.06 * (math.sin(x * 0.09) * math.cos(y * 0.11))
            base = 0.14 + grid + 0.05 * (1.0 - r)
            col = (int(255 * base * 0.80), int(255 * base), int(255 * base * 0.88), 255)
            # 距离环
            for rr in (0.33, 0.66):
                if abs(r - rr) < 0.004:
                    col = (70, 130, 92, 255)
            # 扫描带
            ang = math.atan2(dy, dx)
            sweep = math.exp(-((ang - 0.7) ** 2) / 0.10)
            col = tuple(min(255, int(col[i] + (55, 150, 78)[i] * sweep)) for i in range(3)) + (255,)
            # 暗角
            v = 1.0 - 0.35 * max(0.0, (r - 0.75) / 0.25)
            col = tuple(int(col[i] * v) for i in range(3)) + (255,)
            # 图标（最近邻放大，保持美术纹理原貌）
            ix = int((x - cx) / draw_size * SIZE + SIZE / 2)
            iy = int((y - cy) / draw_size * SIZE + SIZE / 2)
            if 0 <= ix < SIZE and 0 <= iy < SIZE:
                ir, ig, ib, ia = icon[iy * SIZE + ix]
                if ia > 0:
                    t = ia / 255.0
                    col = (int(lerp(col[0], ir, t)), int(lerp(col[1], ig, t)),
                           int(lerp(col[2], ib, t)), 255)
            buf[y * W + x] = col
    return buf


def main():
    icon = render_icon()
    for p in (MAIN_ICON, EXP_ICON):
        n = write_png(p, SIZE, SIZE, icon)
        print(f"icon  {p}  {SIZE}x{SIZE} RGBA  {n:,}B")
    prev = render_preview(icon)
    n = write_png(PREVIEW, 512, 512, prev)
    print(f"preview {PREVIEW}  512x512 RGBA  {n:,}B")
    opaque = sum(1 for c in icon if c[3] > 8)
    print(f"coverage: {opaque}/{len(icon)} px ({opaque/len(icon)*100:.1f}%)")


if __name__ == "__main__":
    main()
