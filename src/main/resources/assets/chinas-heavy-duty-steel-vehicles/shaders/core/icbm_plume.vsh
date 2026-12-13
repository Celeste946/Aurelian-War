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
/* 单调帧时钟（tick，含 tickDelta），由 IcbmPlumeFx 每帧写入。
 *
 * 不要用 GameTime 推时间：原版把 GameTime 归一化成「当天 tick / 24000」，
 * 乘 2400 后在跨天时从 2400 直接跳回 0 —— 湍流相位、激波胞格、噪声流速
 * 全部瞬移一次（发射过程中刚好跨天就会看到整条尾焰「抖一下」）。 */
uniform float PlumeClock;

out vec4 vColor;
out vec2 vUv;
/* x=seed(0..1) y=strength/温度(0..1) z=age(0..1) w=layer(整数值) */
out vec4 vData;
out vec3 vNView;
out vec3 vVView;
/* 世界空间（world − camera）位置与 billboard 标架轴：烟团层做体积光影用 */
out vec3 vWorldPos;
out vec3 vAxis;

/* ICBM 尾羽顶点着色器。
 *
 *   UV0   锥壳 = (周向角/2π, 轴向 t)；billboard = (u, v)，v=0 为上边缘
 *   UV1.x layer: 0=白热核心焰 1=橙黄外焰 2=高温烟 3=地面尘云
 *                4=再入等离子 5=高空凝结尾
 *   UV2.x seed(0..255) | strength(0..255)<<8
 *   UV2.y 烟团年龄 / 锥壳强度微调 (0..255)
 *
 * 火焰层（0/1/4）沿径向法线在 GPU 上翻涌：三层正弦，角向频率取整数倍，
 * UV 接缝不裂；幅度随轴向 t 增大，模拟欠膨胀射流的边界剪切层。
 * 烟团层（>=2）不位移 —— 几何由 CPU 每帧按年龄重算（旋转/膨胀/上浮），
 * 片元只负责湍流侵蚀，避免 4 顶点的 billboard 被拉变形。
 */
void main() {
    float seed = float(UV2.x & 255) / 255.0;
    float strength = float((UV2.x >> 8) & 255) / 255.0;
    float age = float(UV2.y & 255) / 255.0;
    float layer = float(UV1.x & 255);
    vData = vec4(seed, strength, age, layer);
    vUv = UV0;
    vColor = Color;

    float time = PlumeClock;
    float flame = 1.0 - step(1.5, layer);                              // layer 0/1
    float plasma = step(3.5, layer) * (1.0 - step(4.5, layer));        // layer 4
    float displace = max(flame, plasma);

    float t = UV0.y;
    float ang = UV0.x * 6.2831853;
    float ph = seed * 31.0 + t * 9.0;
    float turb = sin(time * 1.70 + ph + ang)
               + 0.55 * sin(time * 2.90 + ph * 1.7 + ang * 2.0)
               + 0.30 * sin(time * 4.70 + ph * 0.6 + ang * 3.0);
    float amp = (0.05 + 0.20 * t) * (0.45 + 0.55 * strength) * displace;
    vec3 pos = Position + Normal * (turb * amp);

    vec4 view = ModelViewMat * vec4(pos, 1.0);
    gl_Position = ProjMat * view;
    vNView = mat3(ModelViewMat) * Normal;
    vVView = view.xyz;
    vWorldPos = pos;
    vAxis = Normal;
}
