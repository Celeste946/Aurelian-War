#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
/* NEW_ENTITY 的剩余属性：自研程序不采样，但必须声明以匹配顶点格式。
 * overlay/UV2 由 WingtipVapor 写入合法默认值；compat 的 emissive 程序用
 * NO_LIGHTMAP/NO_OVERLAY，不会采样它们。 */
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec4 vertColor;
out vec2 vertUv;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vertColor = Color;
    vertUv = UV0;
}
