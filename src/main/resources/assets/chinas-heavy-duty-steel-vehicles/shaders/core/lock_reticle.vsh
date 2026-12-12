#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec2 vUv;
out vec4 vColor;

/* 锁定准星是 GUI 空间的一个四边形：顶点已经是 GUI 像素坐标，
 * 这里只做一次标准正交投影。两个圆环与 2 秒计时弧全部由片元程序化生成，
 * Java 侧不提交任何圆形网格/贴图。 */
void main() {
    vUv = UV0;
    vColor = Color;
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
}
