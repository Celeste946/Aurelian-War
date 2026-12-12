#!/usr/bin/env bash
#
# 驾驶视角相关模块的零依赖验证 harness
#   1) CameraFollowSolverTest    —— 跟随解算器（wrap / 瞬移判据 / 过顶倒飞不变式）
#   2) ChaseDistanceSmootherTest —— 第三人称防穿墙距离平滑器（转向抖动回归）
#   3) CockpitRollSolverTest     —— 第一人称地平线横滚（转头看向后方不得翻转/消失
#                                   + 施加顺序必须为相机空间 Rz·Rx·Ry，不得世界系后乘）
#   4) FreeLookSolverTest        —— 第一人称稳定座舱（灵敏度/非对称平滑/回中/包线/增益曲线
#                                   + 优化⑦机体轴自由视角：约定自检/偏移反解/压坡沿翼展
#                                   扫动/两层合成精确不变式/俯仰钳制）
#   5) JetFovControllerTest      —— 速度感应 FOV / 过载压缩 / 机动微动（曲线、平滑、帧率无关）
#   6) OrientationInterpTest     —— 三样本因果 Hermite 姿态插值（零纹波/拐角减半/钳制）
#   8) ZoomControllerTest        —— 机炮右键缩放（快按下/缓松开/帧率无关/精确吸附）
#   7) RollOutputFilterTest      —— 横滚速率跟踪 + 参数化翻转免疫 + 毛刺限幅
#                                   （匀速滚转零稳态滞后 / 过顶 180° 瞬时同步 / wrap / 帧率无关）
#   9) CockpitMotionSolverTest   —— 第一人称座舱动态（压坡倾斜 / 抖振包络 / 帧率无关 / 有界）
#
# 为什么需要它：项目的 Gradle 配置里没有任何测试源集，Gradle 缓存中也没有 JUnit。
# 而这几个类都被刻意设计成「零 net.minecraft 依赖 + 时间步长外部注入」，
# 因此可以直接用 JDK 的 javac/java 编译运行，唯一外部 classpath 是 JOML。
#
# 用法：
#   tools/run-camera-tests.sh
# 退出码：0 = 全部用例通过；非 0 = 有用例失败；2 = 环境不满足（缺 JOML / JDK）。
#
# 首次使用前请确保依赖已被 Loom 下载过：
#   export JAVA_HOME="E:/java-25" && ./gradlew build --offline

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# 编译沙箱落 artifacts/intermediate/，不再污染 tools/
WORK="$ROOT/artifacts/intermediate/camera-test"
CAMERA="$ROOT/src/client/java/chinese/steel/com/client/camera"

# ---- 清理前先确认路径合法，绝不误删 ----
case "$WORK" in
  "$ROOT"/artifacts/intermediate/camera-test) ;;
  *) echo "ERROR: refusing to clean unexpected path: $WORK" >&2; exit 2 ;;
esac

# ---- 定位 JOML（取非 sources 的那个 jar） ----
JOML="$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.joml/joml" \
          -name 'joml-*.jar' ! -name '*-sources.jar' 2>/dev/null | head -1 || true)"
if [ -z "$JOML" ]; then
  echo "ERROR: JOML jar not found in the Gradle cache." >&2
  echo "       Run './gradlew build --offline' once so Loom fetches it." >&2
  exit 2
fi

# ---- 定位 JDK（Loom 1.18 的守护进程要求 JDK 25，本项目固定为 E:/java-25） ----
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac.exe" ]; then
  JDK="$JAVA_HOME"
elif [ -x "E:/java-25/bin/javac.exe" ]; then
  JDK="E:/java-25"
else
  echo "ERROR: no usable JDK found. Set JAVA_HOME." >&2
  exit 2
fi

echo "JOML : $JOML"
echo "JDK  : $JDK"

rm -rf "$WORK"
mkdir -p "$WORK/classes"
cp "$JOML" "$WORK/joml.jar"

"$JDK/bin/javac.exe" -encoding UTF-8 -cp "$WORK/joml.jar" -d "$WORK/classes" \
  "$CAMERA/CameraFollowSolver.java" \
  "$CAMERA/CockpitMotionSolver.java" \
  "$CAMERA/ChaseDistanceSmoother.java" \
  "$CAMERA/CockpitRollSolver.java" \
  "$CAMERA/FreeLookSolver.java" \
  "$CAMERA/JetFovController.java" \
  "$CAMERA/RollOutputFilter.java" \
  "$ROOT/src/client/java/chinese/steel/com/client/weapon/ZoomController.java" \
  "$ROOT/src/main/java/chinese/steel/com/entity/flight/OrientationInterp.java" \
  "$ROOT/tools/CameraFollowSolverTest.java" \
  "$ROOT/tools/CockpitMotionSolverTest.java" \
  "$ROOT/tools/ChaseDistanceSmootherTest.java" \
  "$ROOT/tools/CockpitRollSolverTest.java" \
  "$ROOT/tools/FreeLookSolverTest.java" \
  "$ROOT/tools/JetFovControllerTest.java" \
  "$ROOT/tools/OrientationInterpTest.java" \
  "$ROOT/tools/RollOutputFilterTest.java" \
  "$ROOT/tools/ZoomControllerTest.java"

STATUS=0
for MAIN in CameraFollowSolverTest CockpitMotionSolverTest ChaseDistanceSmootherTest CockpitRollSolverTest FreeLookSolverTest JetFovControllerTest OrientationInterpTest RollOutputFilterTest ZoomControllerTest; do
  echo
  echo "==================== $MAIN ===================="
  if ! ( cd "$WORK" && "$JDK/bin/java.exe" -cp "classes;joml.jar" "$MAIN" ); then
    STATUS=1
  fi
done

if [ "$STATUS" -eq 0 ]; then
  echo
  echo "ALL CAMERA HARNESSES PASSED"
fi
exit "$STATUS"
