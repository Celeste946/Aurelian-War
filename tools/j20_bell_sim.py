#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 "bell / pendulum" (钟形/钟摆) maneuver FULL 3D simulation.

⚠️ 2026-11-07: 自动「钟摆 / 钟形」辅助已从 FlightModel 移除（用户要求），
   飞机现在可以保持 90° 垂直爬升。本脚本保留作**历史参数与滚转退化研究**参考，
   其场景不再与当前运行时行为一致；不要用它判断现版本的机动包线。

v3 — the 2D longitudinal sim missed the ROLL channel, which is where the
in-game bug lives. Past vertical pitch the Euler bank angle degenerates:

  bankAngle = -atan2(r.y, u.y), and for a wings-level pure-pitch plane
  u.y = cos(pitch) flips sign at 90 deg, so the bank reads ±180 deg while
  the wings are actually level. The auto-level ("|bank|>100 -> level it")
  then commands a full ±10 deg/t (200 deg/s) roll. The existing freeze
  only covers |nose.y| > 0.90 (pitch < 114 deg); the bell apex sits at
  98~120 deg, so the garbage roll fires at the apex, precesses the
  nose-drop torque, and the plane CONES around the vertical axis —
  exactly the reported "到达一定角度飞机循环旋转".

This sim mirrors FlightModel.step() completely (pitch + roll + yaw +
coordinated turn + 3-axis quaternion integration) and verifies:

  FIX_ROLL   freeze the roll channel in post-stall (postBlend-faded) —
             kills the apex coning.
  FIX_COORD  suppress the coordinated turn in post-stall — g·tanφ/v
             diverges at v->0 and yaws the nose during the swing.
  FIX_CHOP   two-tier auto throttle chop: adds a near-vertical tier
             (nose.y>0.85 && v<2.75) so holding space at moderate speed
             still bells; only full-AB near-max-speed keeps the kulbit.
  FIX_LATCH  gate exit sets a "stick release required" latch — one pull
             = one maneuver, no bell-after-bell cycling while S is held.

Run: python tools/j20_bell_sim.py            (all fixes ON)
     python tools/j20_bell_sim.py --old      (all fixes OFF = the bug)

Reference study (why the auto-chop stays):
  * SuperbWarfare (VehicleEngineUtils.aircraftEngine): thrust always applied
    along the nose from the pilot's power, drag is a plain speed factor
    (0.96 - 0.0017*resist*v^2), and pitch is clamped to +-89 deg, so the
    aircraft can never go over the top -> no bell at all.
  * ImmersiveAircraft (AirplaneEntity/AircraftEntity): `convertPower` lerps
    the velocity toward the nose with a lift factor; no stall model, no
    automatic engine cut.
  Applying both literally (`--ref`: no chop, only thrust fade + departure)
  makes EVERY entry hang at 80-90 deg or stick after levelling (0/26), i.e.
  a real bell needs the apex energy exhausted. The chop stays, but it must be
  (a) transient/restored and (b) the maneuver must never start dead-stick
  (throttle 0 after a dismount/reboard) - hence the dead-stick relight.
"""
import math
import sys

DEG = math.pi / 180.0
RAD = 180.0 / math.pi
G = 0.060
MAX_THRUST = 0.090
AB = 1.70
MAX_SPEED = 3.00
LIFT_K = 0.150
LIFT_SLOPE = 4.0
CL_MAX = 1.5
DRAG_K = 0.50
CD0 = 0.030
INDUCED_K = 0.050
MAX_LOAD = 3.20
SIDESLIP_DAMP = 0.05
SIDESLIP_MIN = 0.35
WING_INC = 1.4 * DEG
CONTROL_REF = 0.90

RATE_PITCH_MAX = 2.2
RATE_RESPONSE = 0.20
STALL_SPEED = 0.55
STALL_HARD_SPEED = 0.35
ENTRY_SPEED = 1.30
ARM_PITCH = 0.35
# gate-entry pitch: 45 deg (was 25) — a normal climb/turn levels off below
# 40 deg, so the mode no longer self-arms on everyday steep climbs; the bell
# entry loses ~9 ticks of assist but keeps full entry speed.
ENTER_PITCH = 45.0
EXIT_UPY = 0.97
EXIT_AOA = 15.0
CLIMB_EXIT_PITCH = 35.0
# soft pitch envelope: instead of a hard wall at +-30 deg (which freezes the
# nose exactly at 30.0 and reads as "envelope protection blocks the maneuver"),
# the limit becomes a spring that asymptotes ~6 deg past the nominal limit.
PITCH_ENVELOPE_SOFT_BAND = 6.0
PITCH_ENVELOPE_SOFT_GAIN = 0.5
RECOVER_SPEED = 0.55
REENTRY_COOLDOWN = 30
STAB_PITCH = 0.80
NOSE_DROP = 2.40
DROP_TRIGGER_SPEED = 1.20
DROP_TRIGGER_ALPHA = 60.0
DROP_TRIGGER_NY = 0.20
DROP_ALPHA_START = 45.0
DROP_ALPHA_END = 75.0
DROP_RELEASE_NY = -0.70
DROP_RELEASE_ALPHA = 30.0
DROP_COOLDOWN = 20
BLEND_RATE = 0.60
DROP_BLEND_RATE = 0.06

# auto throttle chop (replaces the removed G key) — now OFF by default
CHOP_NY = 0.50
CHOP_SPEED = 1.90
CHOP_VERT_NY = 0.85
CHOP_VERT_SPEED = 2.75
CHOP_RATE = 0.08

# ---- reference-model post-stall (SuperbWarfare / ImmersiveAircraft style) ----
# Both reference mods never cut the engine: thrust stays proportional to the
# pilot's power and drag is a plain speed factor. To end a vertical climb we
# instead fade thrust at extreme nose-up (compressor/intake loss) and apply a
# departure pitch-down moment; the throttle bar never slams to zero.
FADE_NY_START = 0.68       # nose.y: thrust fade begins (~53 deg)
FADE_NY_END = 0.96         # nose.y: fully faded (~79 deg)
FADE_MIN = 0.0             # 0% thrust at vertical (no chop: throttle stays 1.0)
# ⛔ FAILED EXPERIMENT (2026-10-31): gating the fade on airspeed (<2.20) to
# spare full-throttle vertical climbs kills every hold-space bell — holding
# space keeps v above the gate, the fade never bites, and the aircraft hangs
# nose-up at 89 deg coning (S+SPACE 0/13). The fade must stay unconditional:
# "holding space + pulling vertical = bell" is the design, and a sustained
# vertical climb unavoidably transitions into one (physics, not a bug).
DEPART_START = 0.80        # nose.y: departure moment begins
DEPART_END = 0.98          # nose.y: full departure moment
DEPART_SPEED = 1.45        # only below this airspeed (climb truly over)
DEPART_SPEED_FADE = 0.55
DEPART_RATE = 2.60         # deg/tick nose-down when fully in effect
DEPART_NY_TRIGGER = 0.85   # nose.y that latches the forced departure (~58 deg)
DEPART_OVERRIDE = 2.00     # deg/t nose-DOWN override once latched (beats the
                           # pilot's +2.2 pull: the aircraft departs)
FLAT_CD = 0.22             # extra flat-plate drag coefficient at alpha=90 deg

# maneuver assist: a post-stall pull must have usable thrust. Reference mods
# never leave power at 0 (the pilot holds forward / throttle); our J-20 keeps
# the throttle between flights, but a dismount/reboard resets it to 0.
# Only a DEAD-STICK (throttle <= 0) is re-lit, so normal flying is unchanged.
MIN_THROTTLE = 1.00
ASSIST_RATE = 0.20

# roll / yaw channel
BANK_PER_SPEED = 38.0
MIN_BANK_LIMIT = 24.0
MAX_BANK = 60.0
BANK_GAIN = 0.28
BANK_DAMP = 0.55
RATE_ROLL_MAX = 10.0
ROLL_RATE_APPROACH = 6.0
RATE_YAW_MAX = 0.60
YAW_STAB = 0.35
YAW_DAMP = 0.90
RATE_YAW_TURN_MAX = 4.5
COORD_MIN_SPEED = 0.80

# ---- over-pull safety net (the "second pull" fix) ----
# FIX_LATCH ("one pull = one bell") strands any pull made while S is still
# held through a previous exit: the gate refuses to arm, so the second climb
# goes over the top with NO protection at all. The unprotected over-top then
# fights the pilot with full-rate protections (stall nose-down -1.4 deg/t,
# 14 deg AoA hard limit 6 deg/t, inverted auto-level on garbage +/-180 deg
# bank) - the nose hangs at 70~85 deg oscillating and sliding down at
# aoa 40+ deg. In-game feel: "an auto-level logic grabs the stick and the
# bell never happens". The safety net force-enters post-stall once the nose
# is pulled past OVERPULL_PITCH with a real pull, bypassing the latch and
# the cooldown: deep-angle flight gets the protection back (authority
# decay, nose-drop torque, roll freeze) and the second bell completes.
OVERPULL_PITCH = 60.0
OVERPULL_SPEED = 0.80

FIXES = {"roll": True, "coord": True, "chop": False, "latch": True,
         # experiment switches (question: do envelope limits block the bell?)
         "env": False,        # pitch/alpha/stall envelope protection: REMOVED
                              # (2026-10-31 user call: the envelope limiters --
                              # 14 deg AoA hard limit, alpha>8 soft push-down,
                              # stall forced nose-down -- were the residual
                              # "grabbing the stick" feel in/around the bell;
                              # with them gone the stick is never fought)
         "invertlevel": True,   # "|bank|>100 -> roll level" auto-level, but ONLY
                              # when |nose.y|<0.75 (levelness gate): at pitch
                              # ~90 the Euler bank is garbage -> "level it" =
                              # full roll = in-place coning
         "levelgate": True,   # no bank command (damp only) when the stick is
                              # centred and |nose.y|>0.75 (reference levelness
                              # gate) - kills the in-place coning at any pitch
         "pitenv": False,     # +/-30 deg attitude envelope: REMOVED, matching
                              # the reference chinese-steel model (free pitch,
                              # AoA limiter on the pull side only)
         "postlimits": True,  # post-stall pitch-authority decay + nose drop
                              # + roll freeze + coordinated-turn suppression
         "rollgate": True,    # roll/coord freeze faded by ATTITUDE (new fix);
                              # False = old behaviour (freeze for all post-stall
                              # -> a climbing turn above 25 deg cannot roll)
         "climexit": True,    # allow exit at moderate pitch once the stick is
                              # released (new fix); False = old (must push the
                              # nose below 14 deg, so a released climb stays
                              # post-stall with the roll frozen)
         "chop1": False,      # tier-1 chop (nose>30 deg && v<1.9). Java now uses
                              # near-vertical chop only: at a 1.3~1.4 entry the
                              # early chop starves the climb (apex ~70 deg) ->
                              # "speed disappears mid-maneuver, cannot finish"
         "restore": True,     # restore the pre-chop throttle after the apex;
                              # without it the aircraft stays at 0 thrust and
                              # every later pull fails the same way
         "fade": True,       # reference-style thrust fade near vertical
         "depart": False,     # reference-style departure pitch-down moment
         "assist": True,      # post-stall maneuver minimum throttle
         "forcedepart": False,  # latched nose-down moment replacing the chop
         "flatdrag": False,   # flat-plate drag at high AoA in post-stall
         }
DEBUG = False

# attitude-gated roll freeze (mirrors the Java constants)
ROLL_FREEZE_NY = 0.70
ROLL_FREEZE_NY_FADE = 0.15
ROLL_FREEZE_ALPHA = 35.0
ROLL_FREEZE_ALPHA_FADE = 25.0


class Quat:
    __slots__ = ("x", "y", "z", "w")

    def __init__(self, x=0.0, y=0.0, z=0.0, w=1.0):
        self.x, self.y, self.z, self.w = x, y, z, w

    def normalize(self):
        n = math.sqrt(self.x * self.x + self.y * self.y + self.z * self.z + self.w * self.w)
        if n > 1e-12:
            self.x /= n
            self.y /= n
            self.z /= n
            self.w /= n
        return self

    def mul(self, o):
        x = self.w * o.x + self.x * o.w + self.y * o.z - self.z * o.y
        y = self.w * o.y - self.x * o.z + self.y * o.w + self.z * o.x
        z = self.w * o.z + self.x * o.y - self.y * o.x + self.z * o.w
        w = self.w * o.w - self.x * o.x - self.y * o.y - self.z * o.z
        return Quat(x, y, z, w)

    def rot(self, vx, vy, vz):
        qx, qy, qz, qw = self.x, self.y, self.z, self.w
        tx = qy * vz - qz * vy + qw * vx
        ty = qz * vx - qx * vz + qw * vy
        tz = qx * vy - qy * vx + qw * vz
        return (vx + 2 * (qy * tz - qz * ty),
                vy + 2 * (qz * tx - qx * tz),
                vz + 2 * (qx * ty - qy * tx))


def axis_angle(ax, ay, az, angle):
    n = math.sqrt(ax * ax + ay * ay + az * az)
    if n < 1e-12:
        return Quat()
    s = math.sin(angle * 0.5) / n
    return Quat(ax * s, ay * s, az * s, math.cos(angle * 0.5))


def clamp(v, lo, hi):
    return max(lo, min(hi, v))


def approach(cur, tgt, step):
    if tgt > cur + step:
        return cur + step
    if tgt < cur - step:
        return cur - step
    return tgt


def wrap180(a):
    while a > 180.0:
        a -= 360.0
    while a < -180.0:
        a += 360.0
    return a


def bank_angle(q):
    r = q.rot(1.0, 0.0, 0.0)
    u = q.rot(0.0, 1.0, 0.0)
    return -math.atan2(r[1], u[1])


def post_authority(speed):
    a = clamp(speed / 1.20, 0.0, 1.0)
    return a * a


class State:
    def __init__(self, speed=1.56, y=140.0, throttle=1.0, bank0=0.0):
        self.q = axis_angle(0.0, 0.0, -1.0, bank0 * DEG)  # initial bank about nose
        self.vel = [0.0, 0.0, -speed]
        self.pos = [0.0, y, 0.0]
        self.rate_pitch = 0.0
        self.rate_roll = 0.0
        self.rate_yaw = 0.0
        self.throttle = throttle
        self.post = False
        self.armed = False
        self.need_release = False
        self.post_ticks = 0
        self.post_blend = 0.0
        self.drop_latched = False
        self.drop_blend = 0.0
        self.drop_cooldown = 0
        self.post_cooldown = 0
        self.chop = False
        self.coord_turn = 0.0
        self.tick = 0
        # auto-chop is TEMPORARY: remember the throttle to restore afterwards,
        # otherwise the aircraft is left dead-sticked and the next pull cannot
        # reach the vertical ("speed vanishes, cannot finish").
        self.chop_active = False
        self.throttle_before_chop = throttle
        self.assist_active = False
        self.depart_latched = False

    def axes(self):
        return (self.q.rot(0, 0, -1), self.q.rot(0, 1, 0), self.q.rot(1, 0, 0))

    def metrics(self):
        (nx, ny, nz), (ux, uy, uz), _ = self.axes()
        vx, vy, vz = self.vel
        speed = math.sqrt(vx * vx + vy * vy + vz * vz)
        vup = vx * ux + vy * uy + vz * uz
        vfwd = vx * nx + vy * ny + vz * nz
        alpha = math.degrees(math.atan2(-vup, vfwd)) if speed > 1e-4 else 0.0
        brad = bank_angle(self.q)
        return dict(
            pitch=math.degrees(math.asin(clamp(ny, -1.0, 1.0))),
            hdg=math.degrees(math.atan2(-nx, nz)),
            bank=brad * RAD, alpha=alpha, speed=speed, vy=vy,
            y=self.pos[1], upy=uy, nose_y=ny, vfwd=vfwd,
            rp=self.rate_pitch, rr=self.rate_roll, ry=self.rate_yaw,
            post=self.post, thr=self.throttle, chop=self.chop,
            blend=self.post_blend)

    def step(self, pitch_input, turn_input, throttle_up):
        self.tick += 1
        (nx, ny, nz), (ux, uy, uz), (rx, ry, rz) = self.axes()
        vx, vy, vz = self.vel
        speed = math.sqrt(vx * vx + vy * vy + vz * vz)
        if speed > 1e-4:
            vhx, vhy, vhz = vx / speed, vy / speed, vz / speed
        else:
            vhx, vhy, vhz = nx, ny, nz
        vfwd = vx * nx + vy * ny + vz * nz
        ff = clamp(vfwd / max(speed, 1e-4), 0.0, 1.0)
        vup = vx * ux + vy * uy + vz * uz
        alpha = math.atan2(-vup, vfwd) if speed > 1e-4 else 0.0
        alpha_deg = math.degrees(alpha)
        cl = clamp(LIFT_SLOPE * (alpha + WING_INC), -CL_MAX, CL_MAX)
        dyn = speed * speed
        pitch_deg = math.degrees(math.asin(clamp(ny, -1.0, 1.0)))
        bank_rad = bank_angle(self.q)
        bank_deg = bank_rad * RAD
        stall = speed < STALL_SPEED
        authority = clamp(speed / CONTROL_REF, 0.35, 1.0)

        # ---- throttle: player up/down + post-stall auto chop ----
        # While the auto-chop is active the FBW owns the throttle: the
        # space key (throttle-up + AB) is ignored so the chop always wins.
        # Tier 1 (optional): moderate speed, nose past ~30 deg. Tier 2:
        # UNCONDITIONAL near vertical — a post-stall pull always ends in a bell.
        # The chop is TRANSIENT: the throttle is restored as soon as the
        # aircraft leaves the near-vertical zone (or exits post-stall), so the
        # next maneuver still has thrust.
        # Maneuver assist: re-light a dead-stick (throttle ~0, e.g. after a
        # dismount/reboard) so a post-stall pull still has usable thrust.
        # Once started it ramps to full; normal (powered) flying is untouched.
        if (FIXES["assist"] and not self.chop_active
                and (self.post or self.armed)):
            if self.throttle < 0.10:
                self.assist_active = True
            if self.assist_active:
                self.throttle = min(MIN_THROTTLE,
                                    self.throttle + ASSIST_RATE)
                if self.throttle >= MIN_THROTTLE:
                    self.assist_active = False
        else:
            self.assist_active = False
        tier1 = FIXES["chop1"] and ny > CHOP_NY and speed < CHOP_SPEED
        tier2 = FIXES["chop"] and ny > CHOP_VERT_NY
        chop_zone = self.post and (tier1 or tier2)
        if chop_zone:
            if not self.chop_active and FIXES["restore"]:
                self.chop_active = True
                self.throttle_before_chop = self.throttle
            self.chop = True
            self.throttle = max(0.0, self.throttle - CHOP_RATE)
        else:
            self.chop = False
            # restore only AFTER the maneuver ends (gate exit): restoring right
            # after the apex would push the nose back up during the swing and
            # shorten the pendulum.
            if self.chop_active and FIXES["restore"] and not self.post:
                self.chop_active = False
                self.throttle = max(self.throttle, self.throttle_before_chop)
            if throttle_up and not self.chop_active:
                self.throttle = min(1.0, self.throttle + 0.035)

        # ---- forces ----
        fx = fy = fz = 0.0
        ab = AB if throttle_up else 1.0
        thrust_scale = 1.0
        if FIXES["fade"]:
            thrust_scale = 1.0 - (1.0 - FADE_MIN) * clamp(
                (ny - FADE_NY_START) / (FADE_NY_END - FADE_NY_START), 0.0, 1.0)
        th = self.throttle * MAX_THRUST * ab * (0.35 + 0.65 * ff) * thrust_scale
        fx += nx * th
        fy += ny * th
        fz += nz * th
        fy -= G
        lift = clamp(LIFT_K * dyn * cl * (0.30 + 0.70 * ff), -MAX_LOAD * G, MAX_LOAD * G)
        if speed > 1e-4 and abs(lift) > 1e-6:
            udv = ux * vhx + uy * vhy + uz * vhz
            lx, ly, lz = ux - udv * vhx, uy - udv * vhy, uz - udv * vhz
            ll = math.sqrt(lx * lx + ly * ly + lz * lz)
            if ll < 1e-5:
                lx, ly, lz, ll = ux, uy, uz, 1.0
            fx += lift * lx / ll
            fy += lift * ly / ll
            fz += lift * lz / ll
        if speed > 1e-4:
            cd = CD0 + INDUCED_K * cl * cl
            if FIXES["flatdrag"] and self.post:
                # a stalled wing is a flat plate: drag grows with sin^2(alpha).
                # This bleeds the leftover vertical energy at the apex WITHOUT
                # touching the throttle (the chop replacement).
                cd += FLAT_CD * math.sin(math.radians(alpha)) ** 2
            drag = DRAG_K * dyn * cd
            fx -= drag * vhx
            fy -= drag * vhy
            fz -= drag * vhz
        if speed > SIDESLIP_MIN:
            sx, sy, sz = vx - nx * vfwd, vy - ny * vfwd, vz - nz * vfwd
            ss = math.sqrt(sx * sx + sy * sy + sz * sz)
            if ss > 1e-5:
                damp = min(SIDESLIP_DAMP * ss, 0.35)
                fx -= sx * damp
                fy -= sy * damp
                fz -= sz * damp
        nvx, nvy, nvz = vx + fx, vy + fy, vz + fz
        ns = math.sqrt(nvx * nvx + nvy * nvy + nvz * nvz)
        if ns > MAX_SPEED:
            nvx, nvy, nvz = nvx * MAX_SPEED / ns, nvy * MAX_SPEED / ns, nvz * MAX_SPEED / ns
        self.vel = [nvx, nvy, nvz]

        # ---- post-stall gate ----
        if not self.post:
            if pitch_input < 0.20:
                self.need_release = False          # FIX_LATCH (any time)
        if self.post_cooldown > 0:
            self.post_cooldown -= 1
        if not self.post:
            if self.post_cooldown == 0:
                if not self.armed:
                    if (not self.need_release
                            and pitch_input > ARM_PITCH
                            and speed >= ENTRY_SPEED and ny > 0.0):
                        self.armed = True
                elif pitch_input < 0.20 or ny <= 0.0:
                    self.armed = False
                if self.armed and pitch_deg > ENTER_PITCH:
                    self.post = True
                    self.armed = False
                    self.post_ticks = 0
                    self.post_blend = 0.0
                    self.drop_latched = False
                    self.drop_cooldown = 0
                    self.drop_blend = 0.0
            # over-pull safety net: OUTSIDE the cooldown gate, bypassing
            # FIX_LATCH — a nose pulled past 60 deg with a real pull must
            # never fly unprotected (see OVERPULL notes above).
            if (not self.post and not self.armed
                    and pitch_deg > OVERPULL_PITCH
                    and pitch_input > ARM_PITCH
                    and ny > 0.0 and speed >= OVERPULL_SPEED):
                self.post = True
                self.armed = False
                self.post_ticks = 0
                self.post_blend = 0.0
                self.drop_latched = False
                self.drop_cooldown = 0
                self.drop_blend = 0.0
                if DEBUG:
                    print(f"    [t={self.tick}] gate ENTER (overpull) "
                          f"pitch={pitch_deg:.0f}")
                    if DEBUG:
                        print(f"    [t={self.tick}] gate ENTER pitch={pitch_deg:.0f}")
        else:
            self.post_ticks += 1
            if (self.post_ticks >= 20
                    and (uy > EXIT_UPY
                         or (FIXES["climexit"] and pitch_deg < CLIMB_EXIT_PITCH
                             and abs(pitch_input) < 0.35))
                    and abs(alpha_deg) < EXIT_AOA and speed > RECOVER_SPEED
                    and (abs(pitch_input) < 0.35
                         or (speed < 1.0 and not self.drop_latched)
                         or ny < 0.0)):
                self.post = False
                self.post_cooldown = REENTRY_COOLDOWN
                self.drop_latched = False
                self.drop_cooldown = 0
                self.post_blend = 0.0
                if FIXES["latch"]:
                    self.need_release = True           # FIX_LATCH
                if DEBUG:
                    print(f"    [t={self.tick}] gate EXIT pitch={pitch_deg:.0f} "
                          f"aoa={alpha_deg:.0f} need_release={self.need_release}")
        self.post_blend = approach(self.post_blend, 1.0 if self.post else 0.0, BLEND_RATE)
        post_blend = self.post_blend

        # ---- pitch channel ----
        inverted = 0.0 if self.post else (
                clamp((-uy - 0.20) / 0.40, 0.0, 1.0)
                * (1.0 - clamp(abs(ny) / 0.85, 0.0, 1.0)))
        tgt = pitch_input * (1.0 - 2.0 * inverted) * RATE_PITCH_MAX
        if self.post and FIXES["postlimits"]:
            tgt *= 1.0 + (post_authority(speed) - 1.0) * post_blend
        if stall and not self.post and FIXES["env"]:
            tgt = -1.4 if speed < STALL_HARD_SPEED else -0.9
        else:
            if alpha_deg > 8.0 and FIXES["env"]:
                tgt -= (alpha_deg - 8.0) * 0.35 * (1.0 - post_blend)
            env = tgt
            if FIXES["env"] and FIXES["pitenv"]:
                if pitch_deg > 30.0:
                    env = min(env, (30.0 + PITCH_ENVELOPE_SOFT_BAND
                                    - pitch_deg) * PITCH_ENVELOPE_SOFT_GAIN)
                elif pitch_deg < -32.0:
                    env = max(env, (-32.0 - PITCH_ENVELOPE_SOFT_BAND
                                    - pitch_deg) * PITCH_ENVELOPE_SOFT_GAIN)
            tgt = env + (tgt - env) * post_blend
        tgt = clamp(tgt, -RATE_PITCH_MAX, RATE_PITCH_MAX)
        self.rate_pitch = approach(self.rate_pitch, tgt,
                                   RATE_RESPONSE * RATE_PITCH_MAX * 2.0)
        if FIXES["depart"] and self.post:
            # continuous departure moment: near vertical + climb speed gone ->
            # nose falls over by itself, no throttle cut required
            dep = clamp((ny - DEPART_START) / (DEPART_END - DEPART_START), 0.0, 1.0) \
                * clamp((DEPART_SPEED - speed) / DEPART_SPEED_FADE, 0.0, 1.0)
            self.rate_pitch -= DEPART_RATE * dep * post_blend
        if FIXES["forcedepart"] and self.post:
            # latched departure: once the nose has been near vertical it keeps
            # being pushed down until the maneuver ends. Replaces the throttle
            # chop: no engine cut, yet the nose still falls through the horizon.
            if ny > DEPART_NY_TRIGGER:
                self.depart_latched = True
            if self.depart_latched:
                self.rate_pitch = -DEPART_OVERRIDE
        elif not self.post:
            self.depart_latched = False
        if self.post and FIXES["postlimits"]:
            if self.drop_cooldown > 0:
                self.drop_cooldown -= 1
            if not self.drop_latched:
                if (self.drop_cooldown == 0 and speed < DROP_TRIGGER_SPEED
                        and abs(alpha_deg) > DROP_TRIGGER_ALPHA
                        and ny > DROP_TRIGGER_NY):
                    self.drop_latched = True
            elif ny < DROP_RELEASE_NY or abs(alpha_deg) < DROP_RELEASE_ALPHA:
                self.drop_latched = False
                self.drop_cooldown = DROP_COOLDOWN
            self.drop_blend = approach(self.drop_blend,
                                       1.0 if self.drop_latched else 0.0,
                                       DROP_BLEND_RATE)
            if self.drop_blend > 1e-4:
                af = clamp((abs(alpha_deg) - DROP_ALPHA_START)
                           / (DROP_ALPHA_END - DROP_ALPHA_START), 0.0, 1.0)
                self.rate_pitch -= NOSE_DROP * af * self.drop_blend * post_blend
            if speed > 0.08:
                eff = clamp(speed / CONTROL_REF, 0.0, 1.2)
                self.rate_pitch += vup / speed * STAB_PITCH * eff * post_blend
        else:
            self.drop_latched = False
            self.drop_blend = approach(self.drop_blend, 0.0, DROP_BLEND_RATE)

        # ---- roll channel (bank command) ----
        # 参考 chinese-steel：坡度指令只在**接近水平**时有效（|nose.y|<0.75）。
        # 俯仰接近 90° 时 bankAngle 退化（机翼水平也会读出 ±180°），此时任何
        # 坡度指令（包括松杆时的“改平到 0”）都会变成满舵横滚 —— 这正是
        # 「到达一定角度就原地循环旋转」的机制。接近垂直时只做滚转阻尼。
        bank_limit = clamp(speed * BANK_PER_SPEED, MIN_BANK_LIMIT, MAX_BANK)
        target_bank = 0.0 if stall else turn_input * bank_limit
        if FIXES["invertlevel"] and abs(bank_rad) > 100.0 * DEG and abs(ny) < 0.75:
            target_bank = 0.0
        bank_err = clamp(target_bank - bank_deg, -120.0, 120.0)
        tgt_roll = clamp(bank_err * BANK_GAIN - self.rate_roll * BANK_DAMP,
                         -RATE_ROLL_MAX, RATE_ROLL_MAX)
        if FIXES["levelgate"] and abs(turn_input) < 0.01 and abs(ny) > 0.75:
            # 松杆 + 接近垂直：不做「改平到 0」的坡度指令（此时 bank 是垃圾值），
            # 只保留滚转阻尼。否则会满舵横滚 → 原地循环旋转。
            tgt_roll = -self.rate_roll * BANK_DAMP
        vfreeze = clamp((abs(ny) - 0.90) / 0.08, 0.0, 1.0)
        tgt_roll *= 1.0 - vfreeze
        # attitude-gated post-stall roll freeze: only near vertical / deep stall
        if FIXES["rollgate"]:
            rf = post_blend * max(
                clamp((abs(ny) - ROLL_FREEZE_NY) / ROLL_FREEZE_NY_FADE, 0.0, 1.0),
                clamp((abs(alpha_deg) - ROLL_FREEZE_ALPHA) / ROLL_FREEZE_ALPHA_FADE, 0.0, 1.0))
        else:
            rf = post_blend
        if FIXES["roll"] and FIXES["postlimits"]:
            # 过失速段冻结滚转：机头过垂直后 bankAngle 读出 ±180° 垃圾，
            # 自动改平会满舵猛滚（钟摆顶点绕轴打转的根因）。
            tgt_roll *= 1.0 - rf
        self.rate_roll = approach(self.rate_roll, tgt_roll, ROLL_RATE_APPROACH)

        # ---- yaw channel ----
        tgt_yaw = 0.0 * RATE_YAW_MAX * authority
        self.rate_yaw = approach(self.rate_yaw, tgt_yaw,
                                 RATE_RESPONSE * (RATE_YAW_MAX + abs(tgt_yaw)))
        if speed > 0.08:
            vlat = (vx * rx + vy * ry + vz * rz) / speed
            self.rate_yaw += vlat * YAW_STAB * clamp(speed / CONTROL_REF, 0.0, 1.2)
        self.rate_yaw *= YAW_DAMP

        # ---- coordinated turn (world-Y heading rate) ----
        self.coord_turn = 0.0
        if speed > COORD_MIN_SPEED:
            bank_abs = abs(bank_rad)
            if 0.05 < bank_abs < 70.0 * DEG and abs(ny) < 0.60:
                v_horiz = math.sqrt(vx * vx + vz * vz)
                coord_rate = G * math.tan(bank_rad) / max(v_horiz, COORD_MIN_SPEED) * RAD
                blend = 1.0 - clamp(abs(self.rate_roll) / RATE_ROLL_MAX, 0.0, 1.0)
                ct = clamp(coord_rate, -RATE_YAW_TURN_MAX, RATE_YAW_TURN_MAX) * blend
                if FIXES["coord"] and FIXES["postlimits"]:
                    ct *= 1.0 - rf
                self.coord_turn = ct

        # ---- attitude integration (3-axis, mirrors Java) ----
        self.rate_pitch = clamp(self.rate_pitch, -RATE_PITCH_MAX * 1.6, RATE_PITCH_MAX * 1.6)
        self.rate_roll = clamp(self.rate_roll, -RATE_ROLL_MAX * 1.6, RATE_ROLL_MAX * 1.6)
        self.rate_yaw = clamp(self.rate_yaw, -1.2, 1.2)
        wx, wy, wz = self.rate_pitch * DEG, -self.rate_yaw * DEG, -self.rate_roll * DEG
        mag = math.sqrt(wx * wx + wy * wy + wz * wz)
        if mag > 1e-6:
            self.q = self.q.mul(axis_angle(wx / mag, wy / mag, wz / mag, mag)).normalize()
        if abs(self.coord_turn) > 1e-5:
            self.q = axis_angle(0.0, 1.0, 0.0, -self.coord_turn * DEG).mul(self.q).normalize()

        # ---- AoA hard limit (blended out in post-stall) ----
        if FIXES["env"] and speed > 0.45 and vup <= 0.0:
            nx2, ny2, nz2 = self.q.rot(0, 0, -1)
            dot = clamp(nx2 * vhx + ny2 * vhy + nz2 * vhz, -1.0, 1.0)
            aoa = math.acos(dot)
            if 14.0 * DEG < aoa < math.pi * 0.5:
                ax = ny2 * vhz - nz2 * vhy
                ay = nz2 * vhx - nx2 * vhz
                az = nx2 * vhy - ny2 * vhx
                an = math.sqrt(ax * ax + ay * ay + az * az)
                if an > 1e-8:
                    corr = min(aoa - 14.0 * DEG, 6.0 * DEG) * (1.0 - post_blend)
                    if corr > 1e-6:
                        self.q = axis_angle(ax / an, ay / an, az / an, corr).mul(self.q).normalize()

        self.pos[0] += self.vel[0]
        self.pos[1] += self.vel[1]
        self.pos[2] += self.vel[2]


def run(name, profile, ticks, speed=1.56, throttle=1.0, bank0=0.0, verbose=True,
        quiet=False):
    if not quiet:
        print(f"\n===== {name} =====")
    st = State(speed=speed, throttle=throttle, bank0=bank0)
    marks = {"exits": 0}
    apex = -90.0
    bottom = 90.0
    hdg_u = 0.0            # unwrapped heading (no ±180 wrap artifacts)
    prev_raw = None
    hdg_lo, hdg_hi = 1e9, -1e9
    max_rr = 0.0
    max_bank = 0.0
    max_dv = 0.0           # largest single-tick speed loss (detect "speed vanish")
    max_dv_t = -1
    max_dv_v = 0.0
    prev_speed = None
    for t in range(ticks):
        m = st.metrics()
        inp, turn, up = profile(t, m)
        st.step(inp, turn, up)
        m = st.metrics()
        apex = max(apex, m['pitch'])
        bottom = min(bottom, m['pitch'])
        max_rr = max(max_rr, abs(m['rr']))
        max_bank = max(max_bank, abs(m['bank']))
        if prev_speed is not None:
            dv = prev_speed - m['speed']
            if dv > max_dv:
                max_dv, max_dv_t, max_dv_v = dv, t, m['speed']
        prev_speed = m['speed']
        if m['post']:
            # heading is meaningless within ~10 deg of the zenith/nadir
            # (tiny pitch wobble swings the horizontal projection 180 deg);
            # only track azimuth while the nose is clearly off-vertical.
            if abs(m['pitch']) < 80.0:
                if prev_raw is None:
                    hdg_u = m['hdg']
                else:
                    hdg_u += wrap180(m['hdg'] - prev_raw)
                prev_raw = m['hdg']
                hdg_lo = min(hdg_lo, hdg_u)
                hdg_hi = max(hdg_hi, hdg_u)
            else:
                prev_raw = None
        else:
            prev_raw = None
        if m['vfwd'] < -0.05:
            marks.setdefault('tailslide', t)
        if m['post'] and 'enter' not in marks:
            marks['enter'] = t
        if not m['post'] and 'enter' in marks:
            marks['exits'] += 1
            marks.pop('enter')          # re-added on the next gate entry
            if marks['exits'] == 1:
                marks['exit'] = t
            if marks['exits'] == 2:
                marks['exit2'] = t
                break
        if verbose and t % 10 == 0:
            print(f"t={t:3d} pitch={m['pitch']:7.1f} hdg={m['hdg']:7.1f} bank={m['bank']:7.1f}"
                  f" aoa={m['alpha']:7.1f} v={m['speed']:5.2f} thr={m['thr']:4.2f}"
                  f"{' CHOP' if m['chop'] else '     '} rr={m['rr']:+5.1f} post={int(m['post'])}")
    f = st.metrics()
    az_range = (hdg_hi - hdg_lo) if hdg_lo <= hdg_hi else 0.0
    # A bell legitimately flips the horizontal projection once as the nose
    # crosses the zenith (range 180); coning sweeps hundreds of degrees.
    coning = az_range > 270.0
    cycling = marks['exits'] > 1
    LAST.update(apex=apex, bottom=bottom, max_dv=max_dv, max_dv_t=max_dv_t,
                max_dv_v=max_dv_v, exits=marks['exits'], coning=coning,
                cycling=cycling, stuck=f['post'], final_speed=f['speed'],
                final_throttle=f['thr'])
    if not quiet:
        print(f"  apex={apex:.1f} bottom={bottom:.1f} azRange={az_range:.0f}deg"
              f" maxBank={max_bank:.0f}deg maxRollRate={max_rr:.1f}deg/t"
              f" maxDV={max_dv:.3f}/t@t{max_dv_t}(v={max_dv_v:.2f})"
              f" exits={marks['exits']}")
        print(f"  final: pitch={f['pitch']:.1f} hdg={f['hdg']:.0f} aoa={f['alpha']:.1f}"
              f" v={f['speed']:.2f} vy={f['vy']:+.2f} y={f['y']:.1f} thr={f['thr']:.2f}"
              f" post={f['post']}")
    verdict = []
    if coning:
        verdict.append("CONING-BUG")
    if cycling:
        verdict.append("CYCLING")
    if f['post']:
        verdict.append("STUCK-IN-POSTSTALL")
    if not quiet:
        print(f"  >> {' '.join(verdict) if verdict else 'CLEAN'}")
    return coning, cycling, f['post'], apex, bottom


LAST = {}


def sweep(throttle=1.0, profiles=None):
    """Entry-speed sweep: does the bell complete, and is there any sharp
    single-tick speed loss (the in-game 'speed instantly vanishes' report)?"""
    print("\nENTRY SPEED SWEEP — a bell needs apex >= 80 deg, a tail-slide,"
          f" and a swing through the horizon (initial throttle={throttle:.2f})")
    print(f"  {'mode':<10}{'v0':>5}{'apex':>8}{'bottom':>8}{'maxDV':>10}"
          f"{'v@maxDV':>9}{'exits':>7}   verdict")
    if profiles is None:
        profiles = (("S", hold_s, False), ("S+SPACE", hold_s_space, True))
    rows = []
    for label, prof, up_mode in profiles:
        for v0 in (1.05, 1.10, 1.15, 1.20, 1.25, 1.30, 1.40, 1.50, 1.70, 1.90,
                   2.20, 2.60, 3.00):
            run(f"{label} v={v0:.2f}", prof, 300, speed=v0, throttle=throttle,
                verbose=False, quiet=True)
            s = LAST
            bad = []
            if s['apex'] < 80.0:
                bad.append("LOW-APEX")
            if s['bottom'] > -20.0:
                bad.append("NO-SWING")
            if s['coning']:
                bad.append("CONING")
            if s['stuck']:
                bad.append("STUCK")
            if s['max_dv'] > 0.35:
                bad.append("SHARP-DROP")
            print(f"  {label:<10}{v0:>5.2f}{s['apex']:>8.1f}{s['bottom']:>8.1f}"
                  f"{s['max_dv']:>10.3f}{s['max_dv_v']:>9.2f}{s['exits']:>7}"
                  f"   {' '.join(bad) if bad else 'OK'}")
            rows.append((label, v0, bad))
    fails = [r for r in rows if r[2]]
    print(f"\n  {len(rows) - len(fails)}/{len(rows)} entries complete the bell;"
          f" failures: {fails if fails else 'none'}")


def hold_s(t, m):
    return 1.0, 0.0, False


def hold_s_space(t, m):
    return 1.0, 0.0, True


def gentle_s(t, m):
    """Ease the stick to 45%: below the arm threshold (0.50) in the current
    Java, so the gate never enters post-stall and the +-30 deg envelope
    hard-stops the nose."""
    return 0.45, 0.0, False


def trace(ticks=46, speed=1.56):
    """Per-tick trace around post-stall entry: shows whether the +-30 deg
    envelope (faded in by postBlend over ~8 ticks) stalls the rotation."""
    st = State(speed=speed)
    print(f"\nENTRY TRACE v={speed:.2f} blendRate={BLEND_RATE:.2f}")
    print(f"  {'t':>3}{'pitch':>8}{'rate':>7}{'blend':>7}{'v':>6}{'post':>6}")
    for t in range(ticks):
        m = st.metrics()
        st.step(1.0, 0.0, False)
        m = st.metrics()
        print(f"  {t:>3}{m['pitch']:>8.1f}{m['rp']:>7.2f}{m['blend']:>7.2f}"
              f"{m['speed']:>6.2f}{int(m['post']):>6}")


if __name__ == "__main__":
    if "--old" in sys.argv:
        for k in FIXES:
            FIXES[k] = False
        print("*** ALL FIXES OFF (bug reproduction) ***")
    if "--noenv" in sys.argv:
        FIXES["env"] = False
        print("*** ENVELOPE / ALPHA / STALL PROTECTION REMOVED ***")
    if "--nopost" in sys.argv:
        FIXES["postlimits"] = False
        print("*** POST-STALL LIMITERS REMOVED (authority decay, nose drop,"
              " roll freeze, coord-turn suppression) ***")
    if "--oldroll" in sys.argv:
        FIXES["rollgate"] = False
        print("*** OLD ROLL FREEZE (blanket post-stall freeze = turn bug) ***")
    if "--oldturn" in sys.argv:
        FIXES["rollgate"] = False
        FIXES["climexit"] = False
        print("*** OLD TURN BEHAVIOUR (blanket freeze + exit only below 14 deg) ***")
    if "--ref" in sys.argv:
        FIXES["chop"] = False
        FIXES["fade"] = True
        FIXES["depart"] = True
        print("*** REFERENCE MODEL: no throttle chop; thrust fade + departure ***")
    if "--nochop" in sys.argv:
        FIXES["chop"] = False
        print("*** AUTO CHOP DISABLED ***")
    if "--forcedepart" in sys.argv:
        FIXES["forcedepart"] = True
        print("*** FORCED DEPARTURE (chop replacement) ENABLED ***")
    if "--flatdrag" in sys.argv:
        FIXES["flatdrag"] = True
        print("*** FLAT-PLATE DRAG (chop replacement) ENABLED ***")
    if "--fadeonly" in sys.argv:
        FIXES["chop"] = False
        FIXES["fade"] = True
        FADE_MIN = 0.0
        print("*** NO CHOP: near-vertical thrust cutoff (throttle stays 1.0) ***")
    if "--nopitenv" in sys.argv:
        FIXES["pitenv"] = False
        print("*** NO PITCH ATTITUDE ENVELOPE (reference-style free pitch) ***")
    if "--nofade" in sys.argv:
        FIXES["fade"] = False
        print("*** THRUST FADE DISABLED (nose can overshoot past vertical) ***")
    if "--chop1" in sys.argv:
        FIXES["chop1"] = True
        print("*** TIER-1 CHOP ENABLED (old early chop = low-speed entry fails) ***")
    if "--debug" in sys.argv:
        DEBUG = True
    for a in sys.argv:
        if a.startswith("--entry="):
            ENTRY_SPEED = float(a.split("=", 1)[1])
            print(f"*** ENTRY_SPEED overridden to {ENTRY_SPEED:.2f} ***")
        if a.startswith("--arm="):
            ARM_PITCH = float(a.split("=", 1)[1])
            print(f"*** ARM_PITCH overridden to {ARM_PITCH:.2f} ***")
        if a.startswith("--blend="):
            BLEND_RATE = float(a.split("=", 1)[1])
            print(f"*** POST_STALL_BLEND_RATE overridden to {BLEND_RATE:.2f} ***")
        if a.startswith("--departny="):
            DEPART_NY_TRIGGER = float(a.split("=", 1)[1])
            print(f"*** DEPART_NY_TRIGGER overridden to {DEPART_NY_TRIGGER:.2f} ***")
        if a.startswith("--departrate="):
            DEPART_OVERRIDE = float(a.split("=", 1)[1])
            print(f"*** DEPART_OVERRIDE overridden to {DEPART_OVERRIDE:.2f} ***")
    if "--trace" in sys.argv:
        trace()
        sys.exit(0)
    if "--sweep" in sys.argv:
        if "--gentle" in sys.argv:
            sweep(throttle=0.0 if "--thr0" in sys.argv else 1.0,
                  profiles=(("S 45%", gentle_s, False),))
        else:
            sweep(throttle=0.0 if "--thr0" in sys.argv else 1.0)
        sys.exit(0)

    # The reported failure: pull at common cruise speed; the apex passes
    # vertical into the bank-garbage zone and the plane cones.
    run("COAST 2.60 hold S (apex ~118 deg)", hold_s, 260, speed=2.60, throttle=1.0)

    run("BELL 1.56 hold S", hold_s, 220, speed=1.56, throttle=1.0)

    run("BELL banked entry (20 deg bank)", hold_s, 220, speed=1.56, throttle=1.0, bank0=20.0)

    # Over-pull safety net: S held through the first exit — the latch must not
    # strand the second pull into an unprotected over-top (nose hangs at
    # 70~85 deg, protections fight the stick, "bell never happens").
    print("\nHOLD-S THROUGH EXIT x2 (safety net must protect the second pull)")
    run("BELL x2 holding S forever", hold_s, 460, speed=1.56, throttle=1.0)
    print("  expected: exits == 2, second apex >= 80 deg, final aoa < 30 deg"
          "  ('STUCK' here = the hold-S input keeps re-entering via the net:"
          " continuous bells, not a hang)")

    # ...and the pilot can always leave the chain by releasing the stick.
    def hold_then_release(t, m):
        return (1.0, 0.0, False) if t < 260 else (0.0, 0.0, False)

    print("\nHOLD-S then RELEASE at t=260 (must exit post-stall cleanly)")
    run("BELL chain -> release", hold_then_release, 340, speed=1.56, throttle=1.0)
    print("  expected: final post == False, pitch settling, aoa < 15 deg")

    # Holding space (AB): with the near-vertical chop tier this must bell.
    run("S+SPACE 2.30 (chop must catch)", hold_s_space, 260, speed=2.30, throttle=1.0)

    # Full-AB max speed: the chop still catches, one bell, no cycling.
    run("S+SPACE 3.00 (one bell, no cycling)", hold_s_space, 300, speed=3.00, throttle=1.0)

    # Release-and-repull: the latch must allow a SECOND maneuver after the
    # stick is released post-exit (not permanently blocked).
    def release_repull(t, m):
        # hold S; once the first gate exit happens (post false while diving),
        # release S and hold space (re-power) for 40 ticks, then pull again
        phase = getattr(release_repull, "phase", 0)
        if phase == 0:
            if not m['post'] and m['pitch'] < -5.0 and m['vy'] < 0.0:
                release_repull.phase = 1
                release_repull.t0 = t
            return 1.0, 0.0, False
        if phase == 1:
            if t - release_repull.t0 > 40:
                release_repull.phase = 2
            return 0.0, 0.0, True
        return 1.0, 0.0, True


    print("\nRelease-and-repull (latch must re-arm after stick release)")
    coning, cycling, stuck, apex, bottom = run(
        "BELL x2 (release, repull)", release_repull, 460, speed=1.56, throttle=1.0)
    print("  expected: exits == 2 (two deliberate maneuvers), no coning/cycling-loop")

    # TWICE WITHOUT EVER PRESSING SPACE: after bell #1 the auto-chop left the
    # throttle at 0; if it is not restored, bell #2 cannot reach the vertical
    # (apex ~50 deg) - the in-game "speed vanished, cannot finish".
    def bell_twice_nospace(t, m):
        phase = getattr(bell_twice_nospace, "phase", 0)
        if phase == 0:
            if not m['post'] and m['pitch'] < -5.0 and m['vy'] < 0.0:
                bell_twice_nospace.phase = 1
                bell_twice_nospace.t0 = t
            return 1.0, 0.0, False
        if phase == 1:
            if t - bell_twice_nospace.t0 > 15:
                bell_twice_nospace.phase = 2
            return 0.0, 0.0, False
        return 1.0, 0.0, False

    print("\nBELL x2 WITHOUT pressing space (throttle must be restored)")
    run("BELL x2 no-space", bell_twice_nospace, 460, speed=1.56, throttle=1.0)
    print("  expected: exits == 2, second apex >= 80 deg (throttle back to 1.0)")

    # ---- the NEW bug report: "normal flight, sometimes cannot turn" ----
    # Phase 0: pull straight up past 25 deg with NO turn input (gate enters
    # post-stall, wings level). Phase 1: release the stick and hold D —
    # i.e. "level off after a pull and turn". Old code: exit requires the nose
    # below 14 deg, so a released climb stays post-stall with the roll and
    # coordinated turn frozen -> bank stays 0, heading never changes.
    def climb_then_turn(t, m):
        phase = getattr(climb_then_turn, "phase", 0)
        if phase == 0:
            if (m['pitch'] > 30.0 and m['post']
                    and abs(m['bank']) < 5.0):
                climb_then_turn.phase = 1
            return 1.0, 0.0, False
        return 0.0, 1.0, False

    print("\nLevel off after a pull, then turn (expected: exit post-stall,"
          " bank builds, heading changes)")
    run("CLIMB -> RELEASE -> TURN", climb_then_turn, 140, speed=2.00,
        throttle=1.0, verbose=True)
