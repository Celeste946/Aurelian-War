#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec2 vUv;
out vec4 vColor;

/* 小地图是 GUI 空间的一个四边形：顶点位置已经由 GuiGraphics 的 PoseStack 变换到
 * GUI 像素坐标，这里只做一次标准投影。真正的「圆形」和全部特效用片元着色器完成，
 * 所以不管 HUD 缩放到多少、地图画多大，圆的边缘都是抗锯齿的。 */
void main() {
    vUv = UV0;
    vColor = Color;
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
}
