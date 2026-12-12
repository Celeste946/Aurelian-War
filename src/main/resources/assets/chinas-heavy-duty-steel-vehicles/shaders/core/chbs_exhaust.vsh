#version 150

/* 尾烟「光影后直绘层」顶点程序 —— 逐行复刻 vanilla
 * rendertype_entity_translucent_emissive.vsh 的输出链：
 *   1. 距离 = 视空间长度（球型雾，与 vanilla emissive 完全同式）；
 *   2. 顶点色 × minecraft_mix_light（两盏方向光 × 面法线，环境光 0.4 / 光强 0.6）；
 *   3. 不做 overlay 混合（本模组烟几何 NO_OVERLAY，UV1 恒 (0,0)，
 *      OverlayTexture 的 (0,0) 像素 alpha=0，vanilla 的 mix 是恒等变换）。
 * 函数体内联 vanilla light.glsl 的 minecraft_mix_light（含 normalize），
 * 不用 #moj_import，避免跨命名空间 include 解析的不确定性。 */

in vec3 Position;
in vec4 Color;
in vec2 UV0;
/* NEW_ENTITY 的剩余属性：本程序不采样，但必须声明以匹配顶点格式
 * （NEW_ENTITY 顶点 6 个元素必须全部写满，见维护守则）。 */
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 Light0_Direction;
uniform vec3 Light1_Direction;

out float vertexDistance;
out vec4 vertexColor;
out vec2 texCoord0;

/* vanilla light.glsl::minecraft_mix_light 的内联复刻。 */
vec4 mixLight(vec3 lightDir0, vec3 lightDir1, vec3 normal, vec4 color) {
    lightDir0 = normalize(lightDir0);
    lightDir1 = normalize(lightDir1);
    float light0 = max(0.0, dot(lightDir0, normal));
    float light1 = max(0.0, dot(lightDir1, normal));
    float lightAccum = min(1.0, (light0 + light1) * 0.6 + 0.4);
    return vec4(color.rgb * lightAccum, color.a);
}

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vertexDistance = length((ModelViewMat * vec4(Position, 1.0)).xyz);
    vertexColor = mixLight(Light0_Direction, Light1_Direction, Normal, Color);
    texCoord0 = UV0;
}
