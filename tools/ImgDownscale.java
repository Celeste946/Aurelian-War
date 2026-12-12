import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * 纯 JDK 的图像缩放/降采样（离线素材处理用，不进游戏）。
 *
 * <p>为什么不用 Python：纯标准库解 4096² PNG 需要逐字节反滤波（6000 万次 Python 循环，
 * 数分钟）；JDK 的 ImageIO + Graphics2D 双线性缩放在毫秒级完成，且 JAR 外的工具不增加
 * 任何运行时依赖。
 *
 * 用法：java tools/ImgDownscale.java in.png out.png 512 [nearest|bilinear]
 */
public final class ImgDownscale {

    private static int grade(int c, double gain, double gamma) {
        double v = Math.min(1.0, c * gain / 255.0);
        return (int) Math.round(255.0 * Math.pow(v, gamma));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("usage: ImgDownscale <in> <out> <size> [nearest|bilinear]");
            return;
        }
        BufferedImage src = ImageIO.read(new File(args[0]));
        int size = Integer.parseInt(args[2]);
        boolean nearest = args.length > 3 && "nearest".equalsIgnoreCase(args[3]);

        // 一律输出 ARGB：本仓库的离线预览/审计工具（tools/upscale_texture.read_png）
        // 只接受 8-bit RGBA，RGB 源图会被判为不支持；游戏端对多一个全 255 的
        // alpha 通道没有额外开销。
        BufferedImage dst = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                nearest ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                        : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, size, size, null);
        g.dispose();

        // 可选：增益 + gamma（深色涂装在实体光照 0.4 的基色系数下会糊成纯黑）。
        // 参数顺序：<gain> <gamma>，缺省 1.0 / 1.0（不变）。
        double gain = args.length > 4 ? Double.parseDouble(args[4]) : 1.0;
        double gamma = args.length > 5 ? Double.parseDouble(args[5]) : 1.0;
        if (gain != 1.0 || gamma != 1.0) {
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    int argb = dst.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    int r = grade((argb >> 16) & 0xFF, gain, gamma);
                    int gg = grade((argb >> 8) & 0xFF, gain, gamma);
                    int b = grade(argb & 0xFF, gain, gamma);
                    dst.setRGB(x, y, (a << 24) | (r << 16) | (gg << 8) | b);
                }
            }
        }
        File out = new File(args[1]);
        if (out.getParentFile() != null) {
            out.getParentFile().mkdirs();
        }
        ImageIO.write(dst, "png", out);
        System.out.println("[ImgDownscale] " + src.getWidth() + "x" + src.getHeight()
                + " -> " + size + "x" + size + "  " + out.length() / 1024 + " KB");
    }
}
