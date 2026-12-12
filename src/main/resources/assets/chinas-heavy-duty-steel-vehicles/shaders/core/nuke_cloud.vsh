#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec4 vColor;
out vec2 vUv;
out vec3 vSeed;
out float vViewDist;

void main() {
    vec4 view = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * view;
    vColor = Color;
    vUv = UV0;
    vViewDist = length(view.xyz);

    // UV2.x = seed(0..255) | heat(0..255)<<8, UV2.y = age(tick)
    // 这是给自研片元着色器的每团数据通道；原版发光实体程序会忽略 UV2，
    // 所以同一份几何可以直接走光影兼容路径。
    float seed = float(UV2.x & 255) / 255.0;
    float heat = float((UV2.x >> 8) & 255) / 255.0;
    float age = clamp(float(UV2.y) / 420.0, 0.0, 1.0);
    vSeed = vec3(seed, heat, age);
}
