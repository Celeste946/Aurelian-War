#version 150

in vec4 vertColor;
in vec2 vertUv;

uniform float GameTime;

out vec4 fragColor;

/* 翼尖涡凝结水汽（物理涡迹版）。
 *
 * 纵向衰减不再在这里做：Java 侧已按「涡量 e^(−t/τΓ) 耗散 + 凝结起点滞后 +
 * 8 秒寿命末段淡出」逐顶点算出 alpha，并随历史物质线连续变化。
 * 片元只负责涡核截面质感：
 *   vertUv.x  横跨涡核直径 0..1
 *   vertUv.y  该截面的年龄（秒）—— 让扰动相位沿涡迹传播，而不是静态贴图噪声
 *
 * 与旧版的差别：删掉 pow(1−along, 1.7) 对整条带的硬衰减（「形态生硬」的根因），
 * 高频 t=GameTime*2400 的闪烁也改成随时间缓慢推进的低频涡丝摆动。
 */
void main() {
    float across = clamp(vertUv.x, 0.0, 1.0);
    float age = vertUv.y;

    // 涡核浓度分布：sin^1.7 比线性或硬边更接近凝结白雾的软剖面
    float core = pow(sin(across * 3.14159265), 1.40);

    // 涡丝细结构：低频、相位随 GameTime 沿涡迹推进（≈0.8~1.1 Hz）。
    // 三层不同频率的密度调制叠加：单层正弦会像均匀的「塑料管」，三层互不整除
    // 的拍频才接近真实水汽的絮状疏密。
    float filament = 0.88 + 0.12 * sin(across * 9.0 + age * 24.0 - GameTime * 5.0);
    float breathe  = 0.92 + 0.08 * sin(age * 11.0 - GameTime * 6.5 + across * 2.0);
    float shred    = 0.94 + 0.06 * sin(across * 17.0 + age * 31.0 + GameTime * 3.0);

    float alpha = clamp(vertColor.a * core * filament * breathe * shred, 0.0, 1.0);
    fragColor = vec4(vertColor.rgb, alpha);
}
