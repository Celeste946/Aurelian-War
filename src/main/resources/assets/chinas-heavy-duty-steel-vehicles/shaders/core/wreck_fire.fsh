#version 150

/* 残骸机身着火 —— 全程序化火焰片元程序（2026-12-11 增加三种几何模式）。
 *
 * 顶点约定（WreckFireFx 生成）：
 *   UV0        竖直火舌：(0,0) 底部 → (1,1) 焰尖；火床/暖光：(0,0)-(1,1) 平面坐标
 *   Color.r    每团火焰的随机种子（0..1）
 *   Color.g    强度系数（0..1）
 *   Color.b    几何模式：0 = 竖直火舌 / 64 = 水平火床 / 128 = 地面暖光
 *
 * 竖直火舌的形状构成（这决定了「像不像火」）：
 *   ① 整体蛇形摆动 sway：整团火焰随热流左右飘移，越高摆幅越大；
 *   ② 三条子火舌：各自摆动、独立烧尽高度，底部融合成一片、往上分叉；
 *   ③ 湍流侵蚀：FBM 噪声把锥形轮廓撕成不规则火苗，越靠外撕得越碎；
 *   ④ 顶部收尖：焰尖高度由噪声决定，被高频噪声削出细丝状尾迹。
 *
 * 颜色按「核心度 + 高度」的温度场着色：白黄核心 → 橙 → 暗红 → 烟底，
 * 而不是整片均匀橙色（均匀色是「橙色叶子」而不是火的原因）。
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

/* 温度场 → 火光渐变色（暗红 → 橙红 → 橙黄 → 白热）。 */
vec3 fireColor(float temp) {
    vec3 col = vec3(0.42, 0.055, 0.008);
    col = mix(col, vec3(1.00, 0.22, 0.016), smoothstep(0.05, 0.30, temp));
    col = mix(col, vec3(1.00, 0.52, 0.065), smoothstep(0.30, 0.58, temp));
    col = mix(col, vec3(1.00, 0.90, 0.62), smoothstep(0.70, 0.94, temp));
    return col;
}

float fogFade() {
    return FogEnd > FogStart
            ? 1.0 - smoothstep(FogStart, FogEnd, vertexDistance) : 1.0;
}

/* ---------------- 模式 0：竖直火舌（保留旧版的质感） ---------------- */
vec4 verticalFire(float seed, float gain, float t) {
    vec2 uv = texCoord0;
    float y = clamp(uv.y, 0.0, 1.0);
    float x = uv.x * 2.0 - 1.0;

    // ① 整体蛇形摆动：火焰不是直上直下，而是被热流推得左右飘
    float sway = (vnoise(vec2(seed * 5.3, t * 1.15)) - 0.5) * 0.80
               + (vnoise(vec2(seed * 2.1 + 17.0, t * 2.40)) - 0.5) * 0.32;
    float xx = x - sway * pow(y, 1.5);

    // ② 三条子火舌：各自摆动 / 各自烧尽，底部叠加融合、上部自然分叉
    float spread = 0.26 + 0.30 * fract(seed * 1.37);
    float fuse = 0.0;
    float peak = 0.0;
    float hot = 0.0;
    for (int i = 0; i < 3; i++) {
        float fi = float(i);
        float phase = seed * 9.0 + fi * 4.19;
        float lean = (fract(seed * 7.31 + fi * 1.73) - 0.5) * 0.55;
        float wb = 0.72 + 0.56 * fract(seed * 2.71 + fi * 0.37);
        float cx = (fi - 1.0) * spread * (1.0 - 0.25 * y)
                 + (sin(t * 1.9 + phase + y * 3.1) * 0.16 + lean) * y;
        float ragged = 0.52 + 0.92
                * vnoise(vec2(xx * 4.2 + seed * 2.3 + fi * 3.71, y * 5.5 - t * 3.4));
        float hw = mix(0.58, 0.075, pow(y, 1.35)) * wb * ragged;
        float d = abs(xx - cx) / max(hw, 0.001);
        float core = 1.0 - smoothstep(0.22, 1.0, d);
        float top = 0.52 + 0.26 * sin(t * 1.30 + phase)
                         + 0.16 * sin(t * 2.70 + phase * 2.1 + y * 3.0);
        core *= 1.0 - smoothstep(top, top + 0.26, y + (d - 0.5) * 0.10);
        core *= smoothstep(0.0, 0.14, y);
        fuse += core;
        peak = max(peak, core);
        hot = max(hot, core * (1.0 - smoothstep(0.15, 0.85, d)));
    }
    float tongues = max(peak, fuse * 0.62);

    // ③ 湍流侵蚀
    float n = fbm(vec2(xx * 2.4 + seed * 1.7, y * 3.2 - t * 2.6));
    float n2 = vnoise(vec2(xx * 6.0 - seed * 3.1, y * 7.5 - t * 4.4));
    float erode = (n - 0.5) * 0.66 + (n2 - 0.5) * 0.40;
    float shape = clamp(tongues * (1.0 + erode * 1.45), 0.0, 1.0);

    // ④ 顶部收尖 + 高频碎裂 + 上部断裂
    shape *= 1.0 - smoothstep(0.55, 1.0, y) * (0.50 + 0.50 * n2);
    shape = pow(shape, 1.30);
    float shred = vnoise(vec2(xx * 7.5 + seed * 4.3, y * 9.0 - t * 5.5));
    shape *= 0.70 + 0.55 * shred;
    float breakUp = smoothstep(0.42, 0.78, y);
    float gate = smoothstep(0.20, 0.62, n2 * 0.72 + shred * 0.52);
    shape *= mix(1.0, gate, breakUp * 0.85);

    // ⑤ 升腾火团：亮斑沿 y 向上推进
    float rise = vnoise(vec2(xx * 3.4 + seed * 2.7, y * 4.2 - t * 4.6));
    shape *= 0.82 + 0.30 * rise;
    if (shape < 0.015) {
        discard;
    }

    float temp = clamp(hot * 0.42 + (1.0 - y) * 0.20 + (n - 0.5) * 0.34
            + (rise - 0.5) * 0.20, 0.0, 1.0);
    return vec4(fireColor(temp), shape * gain * mix(0.55, 0.95, temp) * fogFade());
}

/* ---------------- 模式 1：贴地火床（水平面片） ---------------- */
vec4 fireBed(float seed, float gain, float t) {
    vec2 p = texCoord0 * 2.0 - 1.0;
    float r = length(p);

    // 平面上的火：两层不同速度的噪声滚动，把面片撕成不连续的火斑
    float n = fbm(vec2(p.x * 2.1 + seed * 1.7, p.y * 2.1 - t * 0.85));
    float n2 = vnoise(vec2(p.x * 5.4 - seed * 2.3, p.y * 5.4 - t * 1.9));
    float flick = vnoise(vec2(seed * 3.7, t * 3.1));

    // 椭圆轮廓：边缘被噪声啃掉，形成不规则的燃烧边界
    float body = 1.0 - smoothstep(0.30, 1.02, r + (n - 0.5) * 0.42);
    body *= 0.45 + 0.75 * (n2 * 0.6 + flick * 0.4);
    body = pow(max(body, 0.0), 1.15);
    if (body < 0.012) {
        discard;
    }

    float temp = clamp(n * 0.85 - r * 0.30 + (flick - 0.5) * 0.35, 0.0, 1.0);
    float edge = 1.0 - smoothstep(0.55, 1.0, r);
    return vec4(fireColor(temp), body * gain * edge * fogFade());
}

/* ---------------- 模式 2：地面暖光（加色盘，让地形像被火照亮） ---------------- */
vec4 groundGlow(float gain, float t) {
    vec2 p = texCoord0 * 2.0 - 1.0;
    float r = length(p);
    float fall = pow(max(0.0, 1.0 - r), 2.4);
    // 火光闪烁：低频扰动，避免均匀的实心圆盘
    float flick = 0.82 + 0.18 * vnoise(vec2(t * 2.2, 4.7));
    float shape = fall * flick;
    if (shape < 0.004) {
        discard;
    }
    vec3 col = vec3(1.00, 0.46, 0.16);
    return vec4(col, shape * gain * 0.85 * fogFade());
}

void main() {
    float seed = vertexColor.r * 137.0;
    float gain = mix(0.55, 1.0, vertexColor.g);
    int mode = int(vertexColor.b * 255.0 + 0.5) / 64;
    float t = Time;

    vec4 outColor;
    if (mode >= 2) {
        outColor = groundGlow(gain, t);
    } else if (mode == 1) {
        outColor = fireBed(seed, gain, t);
    } else {
        outColor = verticalFire(seed, gain, t);
    }
    fragColor = outColor;
}
