#version 150

/* 残骸燃烧烟柱顶点程序：只做最便宜的变换 + 传参。
 * 烟团的形状/翻滚/扩散/淡出全部在片元里程序化生成，
 * CPU 每帧只写八个 billboard，不产生任何粒子或逐 tick 数据包。 */

in vec3 Position;
in vec4 Color;
in vec2 UV0;
/* NEW_ENTITY 剩余属性：本程序不采样，但必须声明以匹配顶点格式。 */
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec4 vertexColor;
out vec2 texCoord0;
out float vertexDistance;

void main() {
    vec4 viewPos = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * viewPos;
    vertexDistance = length(viewPos.xyz);
    vertexColor = Color;
    texCoord0 = UV0;
}
