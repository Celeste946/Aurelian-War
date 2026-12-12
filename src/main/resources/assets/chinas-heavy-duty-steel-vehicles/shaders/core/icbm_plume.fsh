#version 150

in vec4 vColor;
in vec2 vUv;
in vec4 vData;
in vec3 vNView;
in vec3 vVView;

uniform sampler2D Sampler0;
uniform float GameTime;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;

out vec4 fragColor;

/* 洲际导弹尾羽（自研核心程序）。
 *
 * 数据贴图通道：R=低频 fbm 大团结构，G=中频可平铺噪声，B=细频噪声，
 * A=软圆盘 alpha。片元只做 4~5 次纹理采样，把 fbm 成本留在离线烘焙里。
 *
 * layer 0 白热核心焰 / 1 橙黄外焰：
 *   圆锥壳正反两面同时绘制（加色、不写深度），用 1/|N·V| 近似视线穿透
 *   厚度；欠膨胀射流的马赫钻石用驻波亮斑表现 —— 节距沿轴递增、幅度按
 *   exp(-t) 衰减（2026-12-06：「写实化」重标，见下）。喷口 bloom 只贴近场。
 * layer 2 高温烟柱 / 3 地面尘云 / 5 高空凝结尾：
 *   软圆盘 + 三层不同频率/流速的噪声侵蚀，erosion 阈值随烟团年龄上升，
 *   边缘先碎、内部后散；顶部受光提亮、底部压暗，形成体积感。
 * layer 4 再入等离子：橙红→紫白，随再入加热值上浮。
 *
 * ⭐ 2026-12-06 写实化重标（用户反馈「要写实感」）：
 *   1. 白热段只占前 1/4：旧实现 smoothstep(0.28,0.95) 让整根射流保持白热，
 *      叠加 diamond 2.10 + bloom 0.34 后近场过曝成一整条白带，看不出温度梯度。
 *      现在 白热 → 橙 → 暗红余烬 三段过渡，尾端 alpha 额外衰减。
 *   2. 马赫环：节距 t*26 + t²*12（越远越疏）、幅度 exp(-1.9t)、增益 1.30
 *      （旧为常数 30 行波 + 2.10 增益 ⇒ 近场糊死、远端反而亮）。
 *   3. 大团翻卷：新增低频 lobe（1.15×0.55 采样）调制亮度 ±46% 与 alpha ±35%，
 *      中/细频条纹配比从 0.62/0.38 改成 0.80/0.20 —— 旧的细频占比重，缩略后
 *      读成「颗粒噪点」而不是烟。
 *   4. 烟层：低频 d1 作为域扭曲去扰动中频 d2（伪卷曲，零额外采样开销），
 *      并用 d1 生成大团遮罩调制 alpha。
 *   5. 地面尘云：按径向加环带（贴地扩散的环形锋面），下缘暖、上缘冷。
 */
void main() {
    float seed = vData.x;
    float strength = vData.y;
    float age = vData.z;
    int layer = int(vData.w + 0.5);
    float time = GameTime * 2400.0;

    vec3 col;
    float alpha;

    if (layer <= 1 || layer == 4) {
        // ------------------------------------------------ 近场火焰 / 等离子
        float t = clamp(vUv.y, 0.0, 1.0);
        float ang = vUv.x;

        // 低频大团：火焰的大尺度翻卷（不是均匀亮柱）
        float lobe = texture(Sampler0,
                fract(vUv * vec2(1.15, 0.55) + vec2(seed * 2.70, -time * 0.006))).r;
        vec2 f1 = fract(vUv * vec2(2.5, 1.4)
                        + vec2(seed * 5.3, -time * (0.010 + 0.014 * strength)));
        vec2 f2 = fract(vUv * vec2(5.5, 3.1)
                        - vec2(time * (0.018 + 0.020 * strength), seed * 1.7));
        float n1 = texture(Sampler0, f1).g;
        float n2 = texture(Sampler0, f2).b;
        float streak = n1 * 0.80 + n2 * 0.20;

        vec3 n = normalize(vNView);
        vec3 v = normalize(vVView);
        float facing = abs(dot(n, -v));
        float density = clamp((1.0 / max(facing, 0.32) - 0.80) * 0.90, 0.0, 1.45);
        float env = pow(1.0 - t, 1.15);

        // 马赫钻石：节距沿轴递增、幅度按距离衰减；相位随 seed 错开，缓慢后掠
        float phase = t * 26.0 + t * t * 12.0 - time * 0.030 + seed * 6.0;
        float diamond = (layer == 0 ? 1.00 : (layer == 1 ? 0.18 : 0.10))
                        * pow(max(sin(phase), 0.0), 7.0)
                        * smoothstep(0.04, 0.16, t) * exp(-t * 1.9)
                        * (0.45 + 0.55 * strength) * 1.30;
        // 喷口白热 bloom：只贴在喷口 1/6 段，不再一路铺到焰尖
        float bloom = exp(-t * 16.0) * (0.36 + 0.64 * strength);

        if (layer == 4) {
            // 再入等离子：温度越高越偏紫白
            vec3 hot = mix(vec3(1.00, 0.36, 0.10), vec3(0.94, 0.80, 1.00), strength);
            col = mix(hot, vec3(0.30, 0.05, 0.09), smoothstep(0.55, 1.0, t));
        } else if (layer == 0) {
            // 白热 → 橙 → 暗红余烬：温度梯度三段式
            vec3 whiteHot = mix(vec3(0.78, 0.88, 1.00), vec3(1.00, 0.99, 0.94), strength);
            vec3 orange = mix(vec3(1.00, 0.52, 0.12), vec3(1.00, 0.74, 0.30), strength);
            col = mix(whiteHot, orange, smoothstep(0.12, 0.52, t));
            col = mix(col, vec3(0.36, 0.09, 0.03), smoothstep(0.62, 1.00, t));
        } else {
            vec3 outer = mix(vec3(1.00, 0.44, 0.08), vec3(1.00, 0.70, 0.26), strength);
            col = mix(outer, vec3(0.26, 0.06, 0.02), smoothstep(0.30, 0.92, t));
        }
        col *= 0.72 + 0.46 * lobe;
        col += vec3(1.00, 0.90, 0.66) * diamond;
        col += vec3(0.92, 0.96, 1.00) * bloom;
        col *= 0.90 + 0.10 * sin(time * 0.90 + seed * 37.0 + ang * 6.0);

        alpha = density * env * (0.46 + 0.54 * streak) * vColor.a;
        alpha *= 0.85 + 0.35 * lobe;
        alpha = clamp(alpha + diamond * 0.26 + bloom * 0.30, 0.0, 1.0);
        // 尾端余烬：末尾快速稀薄，避免整根射流被读成一根白雾
        alpha *= 1.0 - 0.45 * smoothstep(0.70, 1.00, t);
    } else {
        // ------------------------------------------------ 烟 / 尘 / 凝结尾
        vec2 flow = vec2(sin(time * 0.010 + seed * 17.0),
                         cos(time * 0.008 + seed * 23.0)) * 0.030;
        vec4 tex = texture(Sampler0, clamp(vUv + flow, 0.0, 1.0));
        vec2 q1 = fract(vUv * 2.13 + vec2(seed * 0.37, -time * 0.0019));
        vec2 q2 = fract(vUv * 4.27 - vec2(time * 0.0027, seed * 0.21));
        vec2 q3 = fract(vUv * 8.11 + vec2(seed * 0.71, time * 0.0033));
        float d1 = texture(Sampler0, q1).r;
        // 低频作为域扭曲去扰动中频：伪卷曲，零额外采样成本
        vec2 q2w = fract(q2 + vec2(d1 - 0.5, (d1 - 0.5) * 0.6));
        float d2 = texture(Sampler0, q2w).g;
        float d3 = texture(Sampler0, q3).b;
        float density = d1 * 0.56 + d2 * 0.30 + d3 * 0.14;

        // 湍流侵蚀：年龄越大阈值越高，烟先破边、再整体消散
        float erosion = 0.10 + 0.46 * age;
        float erode = smoothstep(erosion, erosion + 0.32, density);
        float radial = length(vUv - 0.5) * 2.0;
        float edge = 1.0 - smoothstep(0.30, 1.02, radial);
        float topLight = 0.72 + 0.34 * (1.0 - clamp(vUv.y, 0.0, 1.0));
        // 大团遮罩：让烟团有「瓣」而不是均匀圆盘
        float lobeMask = smoothstep(0.28, 0.86, d1);
        // 贴地扩散的环形锋面（只对尘云有意义，先算好，末尾按层取用）
        float ring = smoothstep(0.34, 0.58, radial) * (1.0 - smoothstep(0.74, 1.04, radial));

        if (layer == 5) {
            col = vec3(0.82, 0.88, 0.97) * (0.82 + 0.18 * density);
        } else if (layer == 3) {
            // 发射台尘云：底部被火光照亮的暖褐烟，上部冷灰
            col = mix(vec3(0.19, 0.19, 0.20), vec3(0.64, 0.42, 0.27), strength * 0.72);
            col += vec3(0.30, 0.10, 0.03) * strength * smoothstep(0.15, 0.85, 1.0 - vUv.y);
            col *= 0.84 + 0.30 * ring;
            col *= topLight * (0.82 + 0.18 * density);
        } else {
            // 助推烟柱：高温段暖白，冷却后灰白；朝上一侧受光
            float heat = strength;
            col = mix(vec3(0.27, 0.28, 0.30), vec3(0.90, 0.78, 0.64),
                      smoothstep(0.05, 0.78, heat));
            col = mix(col, vec3(1.00, 0.96, 0.88), smoothstep(0.74, 1.0, heat) * 0.62);
            col *= topLight * (0.78 + 0.26 * lobeMask);
        }

        // ⚠️ alpha 必须在这一层统一给出：分层里各自赋值时，
        //    layer 5（凝结尾）会漏掉 ⇒ 片元 alpha 未定义（编译能过、画面随机）。
        alpha = tex.a * edge * (0.18 + 0.82 * erode) * vColor.a;
        alpha *= (0.80 + 0.34 * lobeMask) * (1.0 - 0.30 * age);
        if (layer == 3) {
            alpha *= 0.88 + 0.26 * ring;
        }
    }


    if (alpha < 0.008) {
        discard;
    }
    float fog = 1.0;
    if (FogEnd > FogStart + 0.001) {
        fog = clamp((FogEnd - length(vVView)) / (FogEnd - FogStart), 0.0, 1.0);
    }
    fragColor = vec4(col * ColorModulator.rgb, clamp(alpha, 0.0, 1.0) * ColorModulator.a) * fog;
}
