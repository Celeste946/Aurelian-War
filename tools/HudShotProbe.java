import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * 实机截图探针：量出 HUD 仪表「绿色环带」的实际厚度与像素值，用于定位
 * 「厚厚一层绿」是纹理本身、还是缩小时的采样问题。
 *
 * 用法：java tools/HudShotProbe.java "D:/截图/QQ截图/QQ20261114-134818.png"
 */
public class HudShotProbe {

    static BufferedImage IMG;
    static int W, H;

    public static void main(String[] args) throws Exception {
        IMG = ImageIO.read(new File(args[0]));
        W = IMG.getWidth();
        H = IMG.getHeight();
        System.out.println("截图尺寸: " + W + "x" + H);

        // ---- 由快捷栏宽度反解 GUI 缩放（快捷栏固定 182 逻辑像素）----
        int[] hotbar = findHotbarRow();
        System.out.println("快捷栏行 y=" + hotbar[0] + " 左=" + hotbar[1] + " 右=" + hotbar[2]);
        if (hotbar[1] >= 0) {
            double scale = (hotbar[2] - hotbar[1] + 1) / 182.0;
            System.out.printf("GUI 缩放 ≈ %.2f → guiWidth ≈ %d%n", scale, (int) Math.round(W / scale));
        }

        // ---- RWR：右上角圆形表盘 ----
        probeDial();

        // ---- 雷达：左下角扇形 ----
        probeFan();
    }

    /** 找最下方一条「灰色长条」= 快捷栏背景。 */
    static int[] findHotbarRow() {
        for (int y = H - 2; y > H - 60; y--) {
            int left = -1, right = -1;
            for (int x = 0; x < W; x++) {
                int rgb = IMG.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                boolean gray = Math.abs(r - g) < 12 && Math.abs(g - b) < 12 && r > 110 && r < 190;
                if (gray) {
                    if (left < 0) left = x;
                    right = x;
                }
            }
            if (left >= 0 && right - left > W / 4) {
                return new int[]{y, left, right};
            }
        }
        return new int[]{-1, -1, -1};
    }

    static boolean isNeonGreen(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        return g > 150 && g > r + 60 && g > b + 40;
    }

    static void probeDial() {
        // 表盘中心：右上角 10px 边距 + 96 逻辑像素；先粗搜绿色圆环的外接框
        int minX = W, maxX = -1, minY = H, maxY = -1;
        for (int y = 0; y < H / 3; y++) {
            for (int x = W * 2 / 3; x < W; x++) {
                if (isNeonGreen(IMG.getRGB(x, y))) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) {
            System.out.println("RWR: 未找到绿色像素");
            return;
        }
        int cx = (minX + maxX) / 2;
        int cy = (minY + maxY) / 2;
        System.out.printf("RWR 外接框 x=%d..%d y=%d..%d → 直径 %d px, 圆心 (%d,%d)%n",
                minX, maxX, minY, maxY, maxX - minX + 1, cx, cy);
        System.out.print("RWR 水平扫描（自圆心向右，每 px 的 RGB 与是否霓虹绿）: ");
        int runStart = -1, runLen = 0;
        StringBuilder sb = new StringBuilder();
        for (int d = 0; d <= (maxX - minX) / 2 + 4; d++) {
            int rgb = IMG.getRGB(cx + d, cy);
            boolean neon = isNeonGreen(rgb);
            if (neon) {
                if (runStart < 0) runStart = d;
                runLen++;
            } else if (runStart >= 0) {
                sb.append(String.format("[%d..%d 宽%d] ", runStart, runStart + runLen - 1, runLen));
                runStart = -1;
                runLen = 0;
            }
            if (d % 4 == 0) {
                sb.append(String.format("%d:%06X ", d, rgb & 0xFFFFFF));
            }
        }
        if (runStart >= 0) {
            sb.append(String.format("[%d..%d 宽%d] ", runStart, runStart + runLen - 1, runLen));
        }
        System.out.println(sb);
    }

    static void probeFan() {
        // 扇形顶点：左下角面板里最靠下的霓虹绿点
        int apexX = -1, apexY = -1;
        for (int y = H - 1; y > H / 2; y--) {
            for (int x = 0; x < W / 2; x++) {
                if (isNeonGreen(IMG.getRGB(x, y))) {
                    apexX = x;
                    apexY = y;
                    break;
                }
            }
            if (apexX >= 0) {
                break;
            }
        }
        if (apexX < 0) {
            System.out.println("雷达: 未找到绿色像素");
            return;
        }
        System.out.printf("雷达顶点 ≈ (%d,%d)%n", apexX, apexY);

        System.out.print("雷达垂直扫描（自顶点向上）霓虹绿区段: ");
        StringBuilder sb = new StringBuilder();
        int runStart = -1, runLen = 0;
        for (int d = 0; d <= 200 && apexY - d > 0; d++) {
            boolean neon = isNeonGreen(IMG.getRGB(apexX, apexY - d));
            if (neon) {
                if (runStart < 0) runStart = d;
                runLen++;
            } else if (runStart >= 0) {
                sb.append(String.format("[%d..%d 宽%d] ", runStart, runStart + runLen - 1, runLen));
                runStart = -1;
                runLen = 0;
            }
        }
        if (runStart >= 0) {
            sb.append(String.format("[%d..%d 宽%d] ", runStart, runStart + runLen - 1, runLen));
        }
        System.out.println(sb);

        // 顶点上方 60% 半径处做水平扫描，看两侧斜边厚度
        int dy = 100;
        System.out.print("雷达水平扫描（顶点上方 " + dy + "px）霓虹绿区段: ");
        sb = new StringBuilder();
        runStart = -1;
        runLen = 0;
        for (int x = 0; x < W / 2; x++) {
            boolean neon = isNeonGreen(IMG.getRGB(x, apexY - dy));
            if (neon) {
                if (runStart < 0) runStart = x;
                runLen++;
            } else if (runStart >= 0) {
                sb.append(String.format("[%d..%d 宽%d] ", runStart, runStart + runLen - 1, runLen));
                runStart = -1;
                runLen = 0;
            }
        }
        if (runStart >= 0) {
            sb.append(String.format("[%d..%d 宽%d] ", runStart, runStart + runLen - 1, runLen));
        }
        System.out.println(sb);
    }
}
