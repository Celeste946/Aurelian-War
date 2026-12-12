#version 150

in vec4 vColor;
in vec2 vUv;
in vec3 vSeed;
in float vViewDist;

uniform sampler2D Sampler0;
uniform float GameTime;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;

out vec4 fragColor;

/* 核爆蘑菇云烟团：
 *   贴图本身是 512² 的多尺度 fbm 密度图；片元只做两次不同频率/流速的采样，
 *   用它们的差值侵蚀 alpha，再叠加内部白热核心与云内闪光。
 *   相比在片元里跑 8 层 sin/fbm，这样每个像素只有 3 次纹理采样，烟团大面积
 *   叠屏时也不会把低端显卡压垮；细节仍然由贴图 + 顶点级随机旋转/翻转提供。
 */
void main() {
    vec2 uv = vUv;
    float t = GameTime * 2400.0;
    float seed = vSeed.x;
    float heat = vSeed.y;

    // 缓慢的流动/翻涌：两层不同频率的纹理采样，朝相反方向漂移
    vec2 flow = vec2(sin(t * 0.011 + seed * 17.0),
                     cos(t * 0.009 + seed * 23.0)) * 0.045;
    vec4 tex = texture(Sampler0, uv + flow);

    vec2 nuv1 = fract(uv * 2.13 + vec2(seed * 0.37, t * 0.0021));
    vec2 nuv2 = fract(uv * 4.27 - vec2(t * 0.0031, seed * 0.21));
    float n1 = clamp((texture(Sampler0, nuv1).r - 0.66) / 0.34, 0.0, 1.0);
    float n2 = clamp((texture(Sampler0, nuv2).g - 0.66) / 0.34, 0.0, 1.0);
    float density = smoothstep(0.16, 0.84, n1 * 0.60 + n2 * 0.40);

    vec2 c = uv - 0.5;
    float r = length(c) * 2.0;
    float edge = smoothstep(1.04, 0.34, r);
    float alpha = tex.a * vColor.a * edge * (0.30 + 0.70 * density);
    if (alpha < 0.012) {
        discard;
    }

    vec3 hot = vec3(1.0, 0.94, 0.74);
    vec3 orange = vec3(0.98, 0.40, 0.08);
    vec3 col = vColor.rgb;
    col = mix(col, orange, smoothstep(0.16, 0.55, heat) * 0.42);
    col = mix(col, hot, smoothstep(0.68, 1.0, heat) * 0.62);

    // 内部白热核心：中心更亮，边缘保持烟的暗部
    float core = smoothstep(0.88, 0.10, r);
    col += hot * heat * core * 0.30;

    // 云内闪电/爆燃的短促白闪
    float flash = smoothstep(0.90, 1.0, heat) * (0.82 + 0.18 * sin(t * 0.37 + seed * 19.0));
    col += hot * flash * 0.22;

    float fog = 1.0;
    if (FogEnd > FogStart + 0.001) {
        fog = clamp((FogEnd - vViewDist) / (FogEnd - FogStart), 0.0, 1.0);
    }
    fragColor = vec4(col * ColorModulator.rgb, alpha * ColorModulator.a) * fog;
}
