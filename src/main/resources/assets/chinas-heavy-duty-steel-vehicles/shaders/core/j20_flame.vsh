#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform float GameTime;

out vec4 vColor;
out vec2 vUv;
out vec4 vFlame;
out float vModel;
out float vMode;
out float vSpeed;
out vec3 vNView;
out vec3 vVView;

/* J-20 尾焰 v4 顶点级湍流：
 *   UV0   = (周向角/2π, 轴向 t)；billboard 模式为 (横向 0..1, 轴向 t)
 *   UV1.x = 255 = 内核锥 / 0 = 外锥（原版发光程序忽略 overlay，兼容路径安全）
 *   UV1.y = bit0 billboard / bit1 机型 / bit2 火花（vMode: 0=锥壳 1=钻石 2=火花）
 *   UV2.x = seed(0..255) | power(0..255)<<8
 *   UV2.y = axial(0..255) | speed(0..255)<<8
 * 位移沿径向 Normal 抖动；除原有两个低频正弦外，再叠一层高频项模拟湍流噪声，
 * 幅度随轴向/油门/速度增强 —— 火焰轮廓在 GPU 上持续翻涌、不再像光滑果冻。
 * 马赫环 billboard 与火花必须保持刚性：激波节点/火星不能被位移破坏。
 */
void main() {
    float seed = float(UV2.x & 255) / 255.0;
    float power = float((UV2.x >> 8) & 255) / 255.0;
    float axial = float(UV2.y & 255) / 255.0;
    float speed = float((UV2.y >> 8) & 255) / 255.0;
    float core = float(UV1.x & 255) / 255.0;
    /* overlay：bit0 = billboard，bit1 = 机型，bit2 = 火星（vMode=2），
     * bit3 = 喷口辉光盘（vMode=3）。 */
    vModel = float((UV1.y >> 1) & 1);
    vMode = float(UV1.y & 1)
          + float((UV1.y >> 2) & 1) * 2.0
          + float((UV1.y >> 3) & 1) * 3.0;
    vFlame = vec4(seed, power, axial, core);
    vSpeed = speed;
    vUv = UV0;

    vec3 disp = Position;
    if (vMode < 0.5) {
        float time = GameTime * 12000.0;
        float ang = UV0.x * 6.2831853;
        float ph = seed * 37.0 + axial * 11.0;
        float turb = sin(time * (2.0 + 1.8 * power + 1.5 * speed) + ph + ang)
                   + 0.55 * sin(time * 3.3 + ph * 2.0 + ang * 2.0);
        // 高频湍流项：让边缘出现不规则抖动（不是光滑的糖葫芦壳）
        float turbHi = sin(time * (7.5 + 5.0 * power + 6.0 * speed) + ph * 3.7 + ang * 3.0)
                     + 0.60 * sin(time * (12.0 + 7.0 * power) + ph * 5.1 + ang * 5.0);
        turb += turbHi * 0.55;
        float amp = (0.030 + 0.095 * axial) * (0.35 + 0.65 * power) * (1.0 - 0.5 * core);
        disp += Normal * (turb * amp);
    }

    vec4 view = ModelViewMat * vec4(disp, 1.0);
    gl_Position = ProjMat * view;
    vColor = Color;
    vNView = mat3(ModelViewMat) * Normal;
    vVView = view.xyz;
}
