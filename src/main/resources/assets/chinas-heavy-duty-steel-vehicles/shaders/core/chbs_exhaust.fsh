#version 150

/* 尾烟「光影后直绘层」片元程序 —— 逐行复刻 vanilla
 * rendertype_entity_translucent_emissive.fsh 的输出链：
 *   贴图 × 顶点色 × ColorModulator，再乘 linear_fog_fade（距离淡出）。
 * 雾是 alpha 渐隐（远处烟变透明消失），不是混色雾 —— 与无光影路径
 * 完全同式。FogStart/FogEnd uniform 由 vanilla 每帧设置
 * （RenderSystem.setShaderFog），Iris 不修改该全局状态，光影下读到的
 * 仍是原版雾参数，与无光影一致。 */

uniform sampler2D Sampler0;

uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

/* vanilla fog.glsl::linear_fog_fade 的内联复刻。 */
float linearFogFade(float dist, float fogStart, float fogEnd) {
    if (dist <= fogStart) {
        return 1.0;
    } else if (dist >= fogEnd) {
        return 0.0;
    }
    return smoothstep(fogEnd, fogStart, dist);
}

void main() {
    vec4 color = texture(Sampler0, texCoord0);
    if (color.a < 0.1) {
        discard;
    }
    color *= vertexColor * ColorModulator;
    fragColor = color * linearFogFade(vertexDistance, FogStart, FogEnd);
}
