#version 150

in vec2 vUv;
in vec4 vColor;

uniform vec4 ColorModulator;
uniform vec4 OuterColor;
uniform vec4 InnerColor;
uniform vec4 ArcColor;
/* x = 外环半径 · y = 外环线宽 · z = 内环半径 · w = 内环线宽
 * 全部使用「四边形边长」（GUI 像素，Java 侧 = 2×half）为单位的归一化半径：
 * 着色器里 r = |uv−0.5| ∈ [0, 0.5]，0.5 恰好是内切圆，像素半径 ÷ 边长即落在该区间。 */
uniform vec4 RingParams;
/* x = 计时弧半径 · y = 弧线宽 · z = 2 秒进度 0..1 · w = 已锁定标记（>0.5 不画弧） */
uniform vec4 ArcParams;

out vec4 fragColor;

/* 导弹锁定准星（双圆环 + 计时弧）
 *
 * 几何全部在片元里按 UV 半径生成：
 *   r = |uv − 0.5|              → 0 圆心、0.5 四边形边缘
 *   ring = 1 − smoothstep(半线宽 ± aa, |r − R|)   → 任意 HUD 缩放下都是 1px 级软边
 *   arc  = 角度门（从正上方顺时针）+ 同上半径门 → 走满一圈恰好对应 2 秒
 *
 * 三段半径由 Java 保证互不重叠：外环在外、计时弧在中、内环在内，
 * 叠色顺序也按这个层级走，因此即使半透明叠加也读得清谁是谁。
 */
void main() {
    vec2 p = vUv - vec2(0.5);
    float r = length(p);
    float aa = max(fwidth(r), 0.0008);

    // ---- 外圆环：搜索视野，恒为中性色 ----
    float outerMask = 1.0 - smoothstep(RingParams.y * 0.5 - aa,
                                       RingParams.y * 0.5 + aa,
                                       abs(r - RingParams.x));

    // ---- 内圆环：锁定状态色（未识别 / 计时中 / 已锁定红）----
    float innerMask = 1.0 - smoothstep(RingParams.w * 0.5 - aa,
                                       RingParams.w * 0.5 + aa,
                                       abs(r - RingParams.z));

    // ---- 2 秒计时弧：只在「已识别、未锁定」时出现 ----
    float arcMask = 0.0;
    if (ArcParams.w < 0.5 && ArcParams.z > 0.002) {
        // 从正上方起顺时针；mod 保证 −π 侧不会裂开。
        // p 加极小偏移：正中心处 atan(0,0) 未定义，NaN 会顺着 mask 污染整条链路。
        vec2 pd = p + vec2(0.000001);
        float a01 = mod(atan(pd.x, -pd.y), 6.2831853) / 6.2831853;
        // 接缝处 fwidth 会跳变，钳上限避免整圈被抹成软边
        float aaAng = min(fwidth(a01) * 1.5, 0.03);
        float byAngle = 1.0 - smoothstep(ArcParams.z - aaAng,
                                         ArcParams.z + aaAng, a01);
        float byRadius = 1.0 - smoothstep(ArcParams.y * 0.5 - aa,
                                          ArcParams.y * 0.5 + aa,
                                          abs(r - ArcParams.x));
        arcMask = byAngle * byRadius;
    }

    float cover = max(outerMask, max(innerMask, arcMask));
    if (cover <= 0.002) {
        discard;
    }

    // 外 → 中 → 内依次叠色；alpha 取三段最大值，避免边缘重复累积变亮
    vec3 rgb = OuterColor.rgb;
    rgb = mix(rgb, ArcColor.rgb, arcMask);
    rgb = mix(rgb, InnerColor.rgb, innerMask);
    float alpha = max(outerMask * OuterColor.a,
                      max(arcMask * ArcColor.a, innerMask * InnerColor.a));
    fragColor = vec4(rgb, alpha) * ColorModulator * vColor;
}
