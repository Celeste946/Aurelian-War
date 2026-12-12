#version 150

/* 残骸燃烧烟柱 —— 全程序化烟团片元程序。
 *
 * 每个 billboard 是一团烟：中心浓、边缘柔，内部噪声沿 y 向上滚动（翻滚）。
 * 颜色随年龄从「被火光映亮的暖橙」过渡到「暗灰余烟」，
 * alpha 随年龄淡入淡出，配合 CPU 侧的循环上升 → 烟团不断升起、扩散、消散。
 *
 * 与火焰不同，烟使用普通 alpha 混合（遮挡式），不能用加法 —— 否则黑烟会变成亮雾。
 *
 * 顶点约定（WreckSmokeFx 生成）：
 *   UV0       (0,0) 左下 → (1,1) 右上（整张 billboard）
 *   Color.r   每团烟的随机种子（0..1）
 *   Color.g   年龄（0 = 刚冒出，1 = 消散）
 */

uniform float Time;
uniform float FogStart;
uniform float FogEnd;

in vec4 vertexColor;
in vec2 texCoord0;
in float vertexDistance;

out vec4 fragColor;

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float fbm(vec2 p) {
    float v = 0.0;
    float a = 0.50;
    for (int i = 0; i < 3; i++) {
        v += a * vnoise(p);
        p = p * 2.03 + vec2(11.7, 7.3);
        a *= 0.5;
    }
    return v / 0.875;
}

void main() {
    float seed = vertexColor.r * 131.0;
    float age = clamp(vertexColor.g, 0.0, 1.0);
    // 烟浓度：余烬阶段（火收小）由 CPU 抬高，让烟柱接管主视觉
    float density = clamp(vertexColor.b, 0.0, 1.0);
    vec2 p = texCoord0 * 2.0 - 1.0;
    float t = Time;

    // 每团烟有自己的噪声朝向：同一个滚动噪声被旋转后，轮廓与翻滚方向各不相同，
    // 不会出现「整根烟柱由同一种絮状图案拼成」的重复感
    float ang = fract(vertexColor.r * 7.31) * 6.2831853;
    float ca = cos(ang);
    float sa = sin(ang);
    vec2 q = vec2(p.x * ca - p.y * sa, p.x * sa + p.y * ca);

    // 翻滚：两层不同速度的噪声沿 y 向上滚动（烟往上翻卷）
    float n = fbm(vec2(q.x * 1.45 + seed, q.y * 1.45 - t * 0.55));
    float n2 = vnoise(vec2(q.x * 3.5 - seed * 2.3, q.y * 3.5 - t * 1.25));
    float puff = n * 0.68 + n2 * 0.32;

    // 圆团轮廓：随年龄向外扩散，边缘被噪声撕开成絮状（越老撕得越碎）
    float radius = length(p);
    float spread = mix(0.60, 1.04, age);
    float erode = 0.55 + 0.45 * age;
    float body = 1.0 - smoothstep(spread * 0.34, spread, radius + (puff - 0.5) * erode);
    // 下密上疏：烟从下方升上来，底部更实
    body *= 0.78 + 0.22 * (1.0 - clamp(texCoord0.y, 0.0, 1.0));

    // 生命周期：出生淡入 → 老化淡出；浓度乘在 alpha 上（不参与颜色计算）
    float fade = smoothstep(0.0, 0.05, age) * (1.0 - smoothstep(0.58, 1.0, age));
    float alpha = body * fade * (0.46 + 0.42 * puff) * (0.55 + 0.75 * density);
    if (alpha < 0.004) {
        discard;
    }

    // 颜色：刚升起时被火光照成暖橙，很快冷却成黑灰，末段随扩散被空气稀释成浅灰
    vec3 warm = vec3(0.72, 0.34, 0.12);
    vec3 ash = vec3(0.11, 0.105, 0.10);
    vec3 grey = vec3(0.27, 0.26, 0.25);
    vec3 col = mix(warm, ash, smoothstep(0.02, 0.34, age));
    col = mix(col, grey, smoothstep(0.45, 1.0, age) * 0.60);
    // 受光面略亮，增加体积感
    col = mix(col, col * 1.45, smoothstep(0.42, 0.86, puff));

    float fog = FogEnd > FogStart
            ? 1.0 - smoothstep(FogStart, FogEnd, vertexDistance) : 1.0;
    fragColor = vec4(col, alpha * fog);
}
