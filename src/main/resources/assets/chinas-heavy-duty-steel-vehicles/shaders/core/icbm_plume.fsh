#version 150

in vec4 vColor;
in vec2 vUv;
in vec4 vData;
in vec3 vNView;
in vec3 vVView;
in vec3 vWorldPos;
in vec3 vAxis;

uniform sampler2D Sampler0;
uniform float GameTime;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
/* 世界空间太阳方向（每帧由 IcbmPlumeFx.render 按当天时间写入） */
uniform vec3 SunDir;
/* 单调帧时钟（tick，含 tickDelta）：见 icbm_plume.vsh 里对 GameTime 的说明 */
uniform float PlumeClock;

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
 * layer 6 喷口常亮强光：加色光晕 billboard，核心白热、外圈橙黄（2026-12-13 新增）。
 * layer 7 核爆火球（加色）/ 8 核爆烟团（半透明灰褐）：由 IcbmBurstFx 复用同一程序 ——
 *   尾羽与蘑菇云因此共享一套 fbm 侵蚀 + 体积光影 + 逆光银边，不必再维护第二份片元。
 * layer 9 冲击波壳（加色）：strength 通道当「环半径」用，一块 billboard 演完整条激波外扩。
 *
 * ⭐ 2026-12-13 消散方式（用户反馈「要从尾部开始消散，不要整体一起慢慢散」）：
 *   顶点 age 通道改传**侵蚀进度**（浓密段恒为 0，侵蚀带里 0→1），所以烟团在浓密段保持完整，
 *   进入侵蚀带后才被噪声撕开；侵蚀进度按烟团年龄算 ⇒ 最老的远端先散，前沿向导弹推进，
 *   再叠加每团随机进入侵蚀带的偏移 ⇒ 前沿不规则。
 *   冷却后的烟改为冷灰白（0.40, 0.42, 0.46），高温段仍是暖白。
 *
 * ⭐ 2026-12-13（二）观感三处硬伤：
 *   1. 马赫钻石由「环」改「胞格」：乘 axisCore=(1-|N·V|)^1.7 后只在视线穿过
 *      轴心处发亮，斜视角下不再是一排均匀横带；
 *   2. 烟层加逆光银边（前向散射）与内部火光，白天逆光时烟柱有了亮边和厚度；
 *   3. 时间基从 GameTime*2400 换成 PlumeClock 单调帧时钟，发射途中跨天不再整条抖动。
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
    float time = PlumeClock;

    vec3 col;
    float alpha;

    } else if (layer == 9) {
        // ------------------------------------------------ 冲击波壳（加色，IcbmBurstFx）
        // strength 通道携带「归一化环半径」：同一块 billboard 不动，环从 0.06 扩到 1.0，
        // 于是几何每帧不变、冲击波自己外扩 —— 比每帧重建一圈几何便宜且不会抖动。
        float r = length(vUv - 0.5) * 2.0;
        float d = (r - strength) / 0.10;
        float band = exp(-d * d);
        // 壳层内侧的压缩空气：极薄的青白雾，只用来让环不是一根孤立的线。
        // 系数不能大：整块 billboard 是 2.4 倍爆半径的大圆盘，内侧浓一点就变成
        // 罩在爆点上的一口灰锅（用户第一眼读成脏镜头）。
        float inner = exp(-max(strength - r, 0.0) * 4.2) * 0.07;
        col = mix(vec3(0.74, 0.84, 1.00), vec3(1.00, 0.99, 0.95), band);
        alpha = (band * 0.90 + inner) * vColor.a;
    } else if (layer == 7) {
        // ------------------------------------------------ 核爆火球（加色，IcbmBurstFx）
        // 火球没有轴，不能复用锥壳那套「沿 t 分段」的色带；它靠三件套：
        // 低频菜花把圆盘边缘撕成瓣、径向白热核心、细频翻滚。
        float r = length(vUv - 0.5) * 2.0;
        float lobe = texture(Sampler0,
                fract(vUv * 1.70 + vec2(seed * 3.10, -time * 0.010))).r;
        float fine = texture(Sampler0,
                fract(vUv * 3.90 - vec2(time * 0.020, seed * 2.30))).g;
        float shape = 1.0 - smoothstep(0.42, 0.98, r + (lobe - 0.5) * 0.60);
        float core = pow(max(1.0 - r, 0.0), 1.8);
        // 温度梯度：刚起爆是白热，冷却转橙红（strength = 当前温度 0..1）
        vec3 hot = mix(vec3(1.00, 0.96, 0.88), vec3(1.00, 0.74, 0.34), strength);
        vec3 cool = mix(vec3(1.00, 0.44, 0.12), vec3(0.58, 0.16, 0.06), strength);
        col = mix(cool, hot, core) * (0.70 + 0.55 * lobe + 0.16 * fine);
        col += vec3(1.00, 0.95, 0.85) * core * core * 0.85 * (0.35 + 0.65 * strength);
        alpha = clamp(shape * (0.30 + 0.70 * core) * vColor.a, 0.0, 1.0);
    } else if (layer == 6) {
        // ------------------------------------------------ 喷口常亮强光（加色光晕）
        // 独立于锥壳 bloom 的光源体量：核心白热、外圈橙黄，亮度恒定（由顶点 alpha 给出）
        float radial = length(vUv - 0.5) * 2.0;
        float core = exp(-radial * radial * 9.0);
        float halo = pow(max(1.0 - radial, 0.0), 2.2);
        col = mix(vec3(1.00, 0.62, 0.20), vec3(1.00, 0.98, 0.92), core);
        alpha = (core * 0.95 + halo * 0.55) * vColor.a;
    } else if (layer <= 1 || layer == 4) {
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
        // ⭐ 2026-12-13 把「环」改成「胞格」：旧实现只依赖轴向 t，同一环上整圈
        //   一起亮，斜视角下读成一根根均匀横带（像灯管贴片，不像激波）。
        //   真实的马赫胞格是沿轴排列的离散菱形亮斑，只在视线**穿过轴心**处可见：
        //   axisCore = (1-|N·V|)^1.7 —— 正对轴心的面片 |N·V| 小 ⇒ 亮，锥壳轮廓
        //   处 |N·V|→1 ⇒ 熄灭。再叠一层周向碎裂，避免同环完全同相。
        float axisCore = pow(max(1.0 - facing, 0.0), 1.7);
        float cellLobe = 0.80 + 0.20 * sin(ang * 18.8496 + time * 1.10 + seed * 9.0);
        float diamond = (layer == 0 ? 1.00 : (layer == 1 ? 0.18 : 0.10))
                        * pow(max(sin(phase), 0.0), 7.0)
                        * smoothstep(0.04, 0.16, t) * exp(-t * 1.9)
                        * (0.45 + 0.55 * strength) * 1.30
                        * axisCore * cellLobe;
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
        // ------------------------------------------------ 烟 / 尘 / 凝结尾（体积 impostor 光影）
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

        // ⭐ 2026-12-13「要真实硬核」：从「均匀圆盘 + 顶部提亮」升级为体积光影
        // 1) 密度梯度 → 假法线（2 次额外采样，只用低频通道：大团起伏）
        float d1x = texture(Sampler0, fract(q1 + vec2(0.128, 0.0))).r;
        float d1y = texture(Sampler0, fract(q1 + vec2(0.0, 0.128))).r;
        vec2 grad = vec2(d1x - d1, d1y - d1);
        // 2) billboard 标架（世界空间）：up 由顶点法线给出，view 指向相机
        vec3 viewDir = normalize(vWorldPos);
        vec3 up = normalize(vAxis);
        vec3 right = normalize(cross(up, viewDir));
        vec3 L = normalize(SunDir);
        // 3) 自阴影：朝光源方向再采一次密度，被更浓的烟挡住就压暗
        //    （UV 的 +v 是 billboard 的「下」，所以 up 分量要取反）
        vec2 luv = vec2(dot(L, right), -dot(L, up));
        float dl = texture(Sampler0, fract(q1 + luv * 0.21)).r;
        float occl = smoothstep(0.02, 0.30, dl - d1);
        // 4) 半球底 + 梯度合成法线：qUp = (右, 上) 坐标下的 UV 向量
        vec2 q = (vUv - 0.5) * 2.0;
        vec2 qUp = vec2(q.x, -q.y);
        float zBase = sqrt(max(1.0 - dot(q, q), 0.0));
        vec3 nLocal = normalize(vec3(qUp * 0.75, zBase) + vec3(-grad.x, grad.y, 0.0) * 3.2);
        vec3 N = normalize(right * nLocal.x + up * nLocal.y + viewDir * nLocal.z);
        float lit = smoothstep(-0.30, 0.80, dot(N, L)) * (1.0 - 0.62 * occl);

        // 湍流侵蚀：阈值随侵蚀进度上升，烟先破边、再整体消散（过渡带收窄 ⇒ 菜花状硬边）
        float erosion = 0.14 + 0.50 * age;
        float shape = smoothstep(erosion, erosion + 0.15, density);
        float radial = length(vUv - 0.5) * 2.0;
        float edge = 1.0 - smoothstep(0.30, 1.02, radial);
        // 大团遮罩：让烟团有「瓣」而不是均匀圆盘
        float lobeMask = smoothstep(0.28, 0.86, d1);
        // 贴地扩散的环形锋面（只对尘云有意义，先算好，末尾按层取用）
        float ring = smoothstep(0.34, 0.58, radial) * (1.0 - smoothstep(0.74, 1.04, radial));

        vec3 baseCol;
        if (layer == 5) {
            baseCol = vec3(0.82, 0.88, 0.97) * (0.82 + 0.18 * density);
        } else if (layer == 8) {
            // 核爆烟团（IcbmBurstFx）：新鲜段暖褐、冷却转冷灰；下沿（v→1）压暗成雨云底。
            // 用「1.0 - 正向 smoothstep」做反向斜坡 —— GLSL 要求 edge0 < edge1。
            baseCol = mix(vec3(0.29, 0.28, 0.27), vec3(0.72, 0.67, 0.61),
                          smoothstep(0.05, 0.85, strength));
            baseCol *= mix(0.58, 1.0, 1.0 - smoothstep(0.30, 1.0, vUv.y));
        } else if (layer == 3) {
            // 发射台尘云：底部被火光照亮的暖褐烟，上部冷灰
            baseCol = mix(vec3(0.19, 0.19, 0.20), vec3(0.64, 0.42, 0.27), strength * 0.72);
            baseCol += vec3(0.30, 0.10, 0.03) * strength * smoothstep(0.15, 0.85, 1.0 - vUv.y);
            baseCol *= 0.84 + 0.30 * ring;
        } else {
            // 助推烟柱：高温段暖白，冷却后冷灰白
            baseCol = mix(vec3(0.40, 0.42, 0.46), vec3(0.90, 0.78, 0.64),
                          smoothstep(0.05, 0.78, strength));
            baseCol = mix(baseCol, vec3(1.00, 0.96, 0.88), smoothstep(0.74, 1.0, strength) * 0.62);
        }
        // 明暗：受光面暖白、背光面冷蓝灰；缝隙（低密度）压暗当环境遮蔽
        col = baseCol * mix(vec3(0.34, 0.42, 0.56) * 0.60, vec3(1.00, 0.96, 0.88), lit);
        col *= mix(0.52, 1.0, smoothstep(0.18, 0.62, density));
        // 火光：靠近喷口的高温烟被火焰映成橙黄。
        // 核爆云（layer 8）减半：整朵云都被火球照亮会读成土黄，实拍里只有下沿和
        // 伞盖内侧带暖调，外层是冷灰。
        float fireAmt = (layer == 8 ? 0.26 : 0.50);
        col += vec3(1.00, 0.48, 0.14) * strength * fireAmt * (0.35 + 0.65 * lit);

        // ⭐ 2026-12-13 逆光银边（单次前向散射）：太阳在烟团背后时，光从边缘
        //   稀薄处绕射出去形成亮边 —— 白天看细长烟柱最抓眼的一条实拍特征，
        //   旧实现只有「顶部受光提亮」，逆光时整根柱子反而更暗更平。
        //   fwd = 视线与太阳同向（光沿视线射来），rim = billboard 轮廓处 |N·V|→0。
        float rim = pow(max(1.0 - abs(dot(N, viewDir)), 0.0), 2.0);
        float fwd = max(dot(viewDir, L), 0.0);
        float silver = pow(fwd, 2.2) * rim;
        col += (baseCol * 0.55 + vec3(0.42, 0.40, 0.36)) * silver * 1.15;
        // 内部火光：高温段视线穿过烟团中心时透出的暖色（zBase=1 为球心）
        col += vec3(1.00, 0.42, 0.12) * strength * strength * 0.42 * zBase;

        // ⚠️ alpha 必须在这一层统一给出：分层里各自赋值时，
        //    layer 5（凝结尾）会漏掉 ⇒ 片元 alpha 未定义（编译能过、画面随机）。
        alpha = tex.a * edge * shape * vColor.a;
        alpha *= 0.86 + 0.26 * lobeMask;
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
