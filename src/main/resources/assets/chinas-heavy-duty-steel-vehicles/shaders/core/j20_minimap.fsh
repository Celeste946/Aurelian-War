#version 150

in vec2 vUv;
in vec4 vColor;

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float GameTime;

out vec4 fragColor;

/* J-20 座舱小地图（圆形雷达盘）
 *
 * 全部几何都在这一张 100×100 的四边形里用 UV 算出来，Java 侧不需要生成任何
 * 圆形网格/遮罩贴图：
 *   r = |uv − 0.5| × 2   → 0 圆心、1 边缘
 *   mask：r ≥ 1 直接丢弃，边缘 1.5 texel 抗锯齿
 *   sweep：一条以 GameTime 旋转的扇形亮带（雷达扫掠），带拖尾
 *   rings：0.33 / 0.66 两道距离环
 *   vignette：靠近边缘压暗，让外圈那道亮环更清楚
 *
 * 注：Iris 启用光影时 Java 侧改走「贴图自带圆形 alpha + 原版 blit」的兼容路径，
 * 观感一致（只是没有扫掠带），因此这里不需要处理光影分支。
 */
void main() {
    vec2 p = vUv - vec2(0.5);
    float r = length(p) * 2.0;
    // 1.5 texel 的抗锯齿带（贴图 100px → 0.03）
    float aa = 0.030;
    float mask = 1.0 - smoothstep(1.0 - aa, 1.0, r);
    if (mask <= 0.002) {
        discard;
    }

    vec3 col = texture(Sampler0, vUv).rgb;

    // 轻微去饱和 + 冷绿偏移：让照片级的方特色与座舱 HUD 同一色温
    float lum = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(vec3(lum), col, 0.82);
    col *= vec3(0.94, 1.00, 0.94);

    float t = GameTime * 0.05;                 // 约 6.3 s 转一圈
    float ang = atan(p.y, p.x);                // −π..π
    float d = ang - t;
    d = mod(d + 3.14159265, 6.2831853) - 3.14159265;

    // 主扫掠带 + 长拖尾（拖尾在扫描方向的反侧）。
    // ⚠️ 不要写 pow(x, 2.0)：GLSL 对负数底的 pow 是未定义行为，d<0 时各驱动结果不一。
    float q = d / 0.42;
    float band = exp(-q * q);
    float trail = exp(-mod(-d + 6.2831853, 6.2831853) / 2.60);
    float sweep = band * 0.55 + trail * 0.13;
    col += vec3(0.22, 0.62, 0.30) * sweep * (1.0 - 0.45 * r);

    // 距离环（0.33 / 0.66）：只画很细的暗线，不抢目标点
    for (int i = 1; i <= 2; i++) {
        float rr = 0.3333 * float(i);
        float line = 1.0 - smoothstep(0.0, 0.016, abs(r - rr));
        col = mix(col, col * 0.72 + vec3(0.10, 0.22, 0.12), line * 0.55);
    }

    // 外圈暗角 + 内环亮边（Java 侧还会再画一圈更锐的环）
    col *= 1.0 - 0.30 * smoothstep(0.78, 1.0, r);
    float inner = smoothstep(0.905, 0.925, r) * (1.0 - smoothstep(0.955, 0.995, r));
    col = mix(col, vec3(0.46, 0.78, 0.50), inner * 0.55);

    // 极轻的扫描线，给「仪表屏」一点质感（2px 周期）
    float scan = 0.94 + 0.06 * sin(vUv.y * 300.0);
    col *= scan;

    fragColor = vec4(col, mask * vColor.a) * ColorModulator;
}
