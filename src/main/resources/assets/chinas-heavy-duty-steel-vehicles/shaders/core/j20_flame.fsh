#version 150

in vec4 vColor;
in vec2 vUv;
in vec4 vFlame;
in float vModel;
in float vMode;
in float vSpeed;
in vec3 vNView;
in vec3 vVView;

uniform sampler2D Sampler0;
uniform float GameTime;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;

out vec4 fragColor;

/* J-20 / F-14 加力尾焰 v6 ——「解析激波单元场」（拟真马赫环 / 推力菱形）。
 *
 * 物理结构（欠膨胀超音速射流）：喷口出来的超音速气流与环境气压反复膨胀/压缩，
 * 沿轴形成一串「桶状激波单元」——单元中心是近乎正激波的马赫盘（极亮小盘），
 * 单元之间是收窄的节点；首节最亮、逐节几何衰减；羽流轮廓是外扩后再收束的
 * 喇叭形，边界为湍流剪切层。
 *
 * 渲染分层：
 *   vMode=0 锥壳（内外两层）：1/|N·V| 体积密度 + 高频噪声扰动，作外层辉光；
 *   vMode=1 十字交叉轴线 billboard：片元用<b>闭式激波单元场</b>逐像素求
 *           菱形激波 + 马赫盘 + 节点底光 —— 单元索引由 floor/fract 解析给出，
 *           幅度按 pow(0.58, n) 几何衰减；噪声扰动横向坐标模拟剪切层抖动，
 *           马赫盘近乎纯白且过亮（加法混合下饱和），能量感由此而来；
 *   vMode=2 火星；vMode=3 喷口辉光盘（喷口砖热环 + 过饱和中心）。
 *
 * 第三人称机后视角沿排气轴看时 billboard 退化，锥壳的轴向驻波提供同心环。
 */
void main() {
    float seed = vFlame.x;
    float power = vFlame.y;
    float t = vFlame.z;
    float core = vFlame.w;
    float time = GameTime * 12000.0;

    /* ---- 机型配色 ramp ----
     * 火焰系配色 v2（用户反馈：偏黄 → 压低黄色，整体推向白热-橙红）：
     * 主焰中段提高蓝通道（去黄）、更早过渡到橙红；白热区拉长。
     * J-20 偏白热，尾端洋红紫 fringe；F-14 更深的橙红煤油火。
     */
    vec3 cHot;
    vec3 cMid;
    vec3 cEdge;
    vec3 cWarm;
    vec3 cWake;
    vec3 cRing;
    vec3 cTail;
    float petals;
    if (vModel < 0.5) {
        // J-20：白热 #FFF7E6 → 橘色主焰 #FF992E → 鲜橙红 #EB4D1A，尾端洋红紫 #6B1A52
        cHot  = vec3(1.000, 0.970, 0.900);
        cMid  = vec3(1.000, 0.600, 0.180);
        cEdge = vec3(0.920, 0.300, 0.100);
        cWarm = vec3(1.000, 0.600, 0.250);
        cWake = vec3(0.420, 0.180, 0.260);
        cRing = vec3(1.000, 0.940, 0.800);
        cTail = vec3(0.420, 0.100, 0.320);
        petals = 14.0;
    } else {
        // F-14 TF30：暖白 #FFEDC6 → 浅橙 #FFB361 → 深橙红 #C73310，尾端暗红棕
        cHot  = vec3(1.000, 0.930, 0.780);
        cMid  = vec3(1.000, 0.700, 0.380);
        cEdge = vec3(0.780, 0.200, 0.060);
        cWarm = vec3(1.000, 0.480, 0.160);
        cWake = vec3(0.280, 0.140, 0.090);
        cRing = vec3(1.000, 0.920, 0.720);
        cTail = vec3(0.350, 0.070, 0.030);
        petals = 12.0;
    }

    /* ---- 尾迹火星（vMode=2）----
     * 小尺寸相机朝向 quad，片元画软光点；位置/寿命由 Java 端按 seed 解析生成。
     * 纯加法混合，亮度高、边缘快速淡出，作为火焰尾部的高速离散火花。
     */
    if (vMode > 1.5 && vMode < 2.5) {
        vec2 p = vUv * 2.0 - 1.0;
        float r2 = dot(p, p);
        if (r2 > 1.0) {
            discard;
        }
        float spot = exp(-r2 * 5.0);
        float halo = exp(-r2 * 2.0) * 0.45;
        vec3 sc = mix(cHot, cMid, 0.30);
        float a = (spot + halo) * vColor.a;
        if (a < 0.012) {
            discard;
        }
        float sfog = 1.0;
        if (FogEnd > FogStart + 0.001) {
            sfog = clamp((FogEnd - length(vVView)) / (FogEnd - FogStart), 0.0, 1.0);
        }
        fragColor = vec4(sc * 1.35 * ColorModulator.rgb, a * ColorModulator.a) * sfog;
        return;
    }

    /* ---- 喷口辉光盘（vMode=3）----
     * 喷口砖在加力状态下的热辐射：中心过饱和白热 + 偏暖的热环。
     * 与锥壳 bloom 叠加后，喷口截面是全羽流最亮的地方（真实加力的标志）。
     */
    if (vMode > 2.5) {
        vec2 p = vUv * 2.0 - 1.0;
        float r = length(p);
        if (r > 1.0) {
            discard;
        }
        float hotRing = exp(-pow((r - 0.60) / 0.22, 2.0));
        float hotCore = exp(-r * r * 4.5);
        vec3 gc = mix(cWarm, cHot, clamp(hotCore * 1.2, 0.0, 1.0));
        float flick = 0.85 + 0.15 * sin(time * 31.0 + seed * 53.0);
        float a = (hotRing * 0.50 + hotCore * 0.78) * vColor.a * flick;
        a = clamp(a, 0.0, 1.0);
        if (a < 0.012) {
            discard;
        }
        float gfog = 1.0;
        if (FogEnd > FogStart + 0.001) {
            gfog = clamp((FogEnd - length(vVView)) / (FogEnd - FogStart), 0.0, 1.0);
        }
        fragColor = vec4(gc * 1.22 * ColorModulator.rgb, a * ColorModulator.a) * gfog;
        return;
    }

    /* ---- 解析激波单元场（vMode=1，十字交叉 billboard）----
     * 逐像素求超音速射流的亮度场，全部闭式、零循环：
     *   单元索引  n = floor(lt·cells)          → 幅度 pow(0.58, n) 几何衰减
     *   单元内相位 x = fract(lt·cells)·2 − 1   → 菱形包络 1−|x|
     *   菱形边界  半宽 = 羽流半宽 × mix(0.38, 1, 菱形包络)
     *   马赫盘    单元中心的高斯小盘，近纯白、×1.5 过亮
     *   节点底光  与锥壳衔接的连续基线
     * 噪声两次八度扰动横向坐标（剪切层抖动）；每个单元独立高频闪烁。
     */
    if (vMode > 0.5) {
        float lt = vUv.y;
        float lat = abs(vUv.x * 2.0 - 1.0);

        // 剪切层抖动：两次噪声八度，向下游卷动速度随飞行速度提高
        float sc = time * (0.30 + 0.55 * vSpeed);
        float w1 = texture(Sampler0,
                vec2(vUv.x * 2.0 + seed * 5.3, lt * 4.0 - sc)).g - 0.5;
        float w2 = texture(Sampler0,
                vec2(vUv.x * 5.0 - seed * 1.7, lt * 9.0 - sc * 1.8)).g - 0.5;
        float latW = clamp(lat + (w1 * 0.050 + w2 * 0.028), 0.0, 1.0);

        float cells = (vModel < 0.5) ? 4.0 : 5.0;
        float spacing = 1.0 / cells;
        float idx = floor(lt / spacing);
        float amp = pow(0.58, idx);                     // 首节 1.0 → 末节 ≈0.11
        float x = (fract(lt / spacing) - 0.5) * 2.0;    // 单元内 −1..1
        float rhombus = max(1.0 - abs(x), 0.0);

        // 羽流半宽（quad 单位，quad 半宽 = 1.5×喷口半径）：喷口后外扩再收束
        float plumeW = 0.82 - 0.18 * lt;
        float diaHalf = plumeW * mix(0.38, 1.0, rhombus);
        float dh = max(diaHalf, 1e-3);

        float fill = 1.0 - smoothstep(dh * 0.42, dh, latW);          // 菱形充填
        float core  = exp(-pow(latW / max(dh * 0.42, 1e-3), 2.0));   // 白热内芯
        float rim   = (1.0 - smoothstep(0.0, 0.030, abs(latW - dh))) // 激波面亮边
                    * step(latW, dh + 0.05);
        // 马赫盘：单元中心的正激波，极小极亮
        float disk = exp(-pow(x / 0.17, 2.0))
                   * exp(-pow(latW / max(plumeW * 0.20, 1e-3), 2.0));

        // 节点底光：单元之间不熄灭，与锥壳连成连续羽流
        float base = 0.22 * exp(-pow(latW / max(plumeW * 0.75, 1e-3), 2.0));

        float energy = base
                     + amp * (fill * 0.42 + rim * 1.05 + core * 0.90)
                     + disk * amp * 1.55;

        float fade = pow(max(1.0 - lt, 0.0), 0.90) * smoothstep(0.0, 0.030, lt);
        float flick = 0.80 + 0.20 * sin(time * 47.0 + seed * 71.0 + idx * 2.63)
                                 * sin(time * 29.0 + seed * 37.0 + lt * 34.0);

        // 温度配色：菱形充填用主焰，内芯/激波面提亮，马赫盘近纯白过饱和
        vec3 dc = mix(cHot, cMid, smoothstep(0.0, 0.85, lt));
        dc = mix(dc, cRing, clamp(core * 0.50 + rim * 0.35, 0.0, 0.85));
        vec3 outCol = dc + vec3(1.0) * disk * amp * 1.10;
        outCol *= 1.26;                                  // 加法混合下核心饱和为白

        float da = clamp(energy * fade * (0.30 + 0.70 * power) * vColor.a * flick,
                         0.0, 1.0);
        if (da < 0.010) {
            discard;
        }
        float dfog = 1.0;
        if (FogEnd > FogStart + 0.001) {
            dfog = clamp((FogEnd - length(vVView)) / (FogEnd - FogStart), 0.0, 1.0);
        }
        fragColor = vec4(outCol * ColorModulator.rgb, da * ColorModulator.a) * dfog;
        return;
    }

    // 体积密度近似：视线越接近切向（看穿管壁边缘）越薄
    vec3 n = normalize(vNView);
    vec3 v = normalize(vVView);
    float facing = abs(dot(n, -v));
    float density = clamp((1.0 / max(facing, 0.30) - 0.75) * 0.85, 0.0, 1.5);

    // 双层湍流条纹：噪声后掠速度随油门/飞行速度提高，高速时机身附近有明显流动感
    float scroll = 0.10 + 0.16 * power + 0.22 * vSpeed;
    vec2 f1 = vUv * vec2(2.5, 1.2) + vec2(seed * 5.3, -time * scroll);
    vec2 f2 = vUv * vec2(5.0, 2.6) + vec2(seed * 1.7, -time * (scroll * 1.7));
    float n1 = texture(Sampler0, fract(f1)).g;
    float n2 = texture(Sampler0, fract(f2)).g;
    float streak = n1 * 0.62 + n2 * 0.38;

    // 花瓣：周向 14/12 瓣调制。喷口段保留径向火舌，向尾端收敛。
    float ang = vUv.x * 6.2831853;
    float lobe = 0.5 + 0.5 * cos(ang * petals + seed * 31.0 + time * 1.6);
    float petal = 0.80 + 0.20 * lobe * lobe;
    petal = mix(1.0, petal, smoothstep(0.0, 0.55, t));

    // 轴向包络：喷口亮、尾部收束
    float env = pow(1.0 - t, 1.20);

    // 马赫环：轴向驻波单元。内核锥按长度缩短单元数，三层环物理对齐。
    // 指数 4.0 把亮带压成窄而锐的激波锋面；噪声扰动 t 让锋面不规则抖动。
    float cells = (vModel < 0.5) ? 4.0 : 5.0;
    if (core > 0.5) {
        cells *= 0.75;
    }
    float tWob = t + (texture(Sampler0,
            vec2(vUv.x * 4.0 + seed * 3.0, t * 6.0 - time * scroll)).g - 0.5) * 0.004;
    float cellProf = pow(max(sin(fract(tWob * cells) * 3.14159265), 0.0), 4.0);
    float cellFade = pow(max(1.0 - t, 0.0), 1.20) * smoothstep(0.02, 0.10, t);
    float diamond = cellProf * cellFade * (0.40 + 0.60 * core)
                    * (0.35 + 0.65 * power);

    // 喷口白热 bloom（内核为主）
    float bloom = exp(-t * 14.0) * (0.35 + 0.65 * power) * (0.5 + 0.5 * core);

    // 温度梯度：白热区拉长（0.40），更快进入橙红段 —— 去掉中段的黄感
    vec3 col = mix(cHot, cMid, smoothstep(0.0, 0.40, t));
    col = mix(col, cEdge, smoothstep(0.52, 1.0, t) * (1.0 - core * 0.65));
    col = mix(col, cHot, core * 0.60);
    // 暖色喷口区（外锥）：喷口砖的热辐射色，快速过渡到主焰
    float warmNozzle = (1.0 - core) * (1.0 - smoothstep(0.0, 0.22, t));
    col = mix(col, cWarm, warmNozzle);
    float outerWarm = (1.0 - core) * (0.10 + 0.22 * smoothstep(0.10, 0.60, t));
    col = mix(col, cWarm, outerWarm);
    col = mix(col, cTail, smoothstep(0.72, 1.0, t) * (0.35 - 0.15 * core));
    // 激波波峰：白色高光 + 锐利亮边，制造高能量感
    col = mix(col, cHot, diamond * 0.40);
    col += cRing * diamond * 0.55;
    col += cHot * bloom * 1.15;
    col *= 0.88 + diamond * 0.45;

    // 外锥的短热尾流：越过主焰后一截低亮湍流
    float wake = smoothstep(0.58, 0.82, t) * (1.0 - t) * (0.35 + 0.65 * streak);
    col += cWake * wake * (0.12 + 0.22 * power) * (1.0 - core * 0.60);

    // 低频整体闪烁 + 高频能量抖动 + 花瓣明暗
    col *= 0.82 + 0.12 * sin(time * 9.0 + seed * 40.0)
               + 0.06 * sin(time * 37.0 + seed * 73.0);
    col *= mix(0.92, 1.0, petal);
    col *= 1.10;

    float alpha = density * env * (0.74 + 0.26 * streak) * vColor.a * petal;
    alpha = clamp(alpha * (1.0 + diamond * 0.22) + diamond * 0.16
                  + bloom * 0.48 + wake * 0.06, 0.0, 1.0);
    if (alpha < 0.012) {
        discard;
    }

    float fog = 1.0;
    if (FogEnd > FogStart + 0.001) {
        fog = clamp((FogEnd - length(vVView)) / (FogEnd - FogStart), 0.0, 1.0);
    }
    fragColor = vec4(col * ColorModulator.rgb, alpha * ColorModulator.a) * fog;
}
