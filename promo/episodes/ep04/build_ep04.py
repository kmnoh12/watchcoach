"""EP04 「헬스장 깔짝 어르신」 scene builder (30fps, 548 frames = 18.3s, loops: last shot flows into frame 1).

Body pose comes from the app-viewer machine chest press clip; hands are IK-locked to the
machine handles every frame, so the grip cannot drift. No sit/stand transitions (cuts only).
  blender -b -P promo/episodes/ep04/build_ep04.py
"""
import json
import math
import sys
from pathlib import Path

import bpy
import numpy as np
from mathutils import Matrix, Quaternion, Vector

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / "promo" / "tools"))
import cast_rig  # noqa: E402

CLIP = REPO / "promo/episodes/ep04/motion/chest_press_pin.input.npz"  # copy of the app-viewer clip
OUT = REPO / "promo/scenes/reels/ep04_kkaljjak.blend"
TOTAL = 548
EXIT = 444                      # final shot: right after grandpa's line; BGM restarts here
REP = 8                         # fast 5 cm rep, same at both ends of the loop
CUTS = [("c1", 1), ("c2a", 106), ("c2b", 148), ("c2c", 175), ("c3", 214),
        ("c4", 346), ("c6", EXIT)]
AX = 5.45                       # chest press centre x
PIVOT_Y, PIVOT_Z = 1.04, 1.38   # lever hub axis (parallel to X)
FWD = Vector((0, 1, 0))         # direction a seated user faces
UP = Vector((0, 0, 1))

bpy.ops.wm.open_mainfile(filepath=str(REPO / "promo/scenes/scene_gym.blend"))
scene = bpy.context.scene
scene.render.fps, scene.frame_start, scene.frame_end = 30, 1, TOTAL
scene.timeline_markers.clear()
col = bpy.data.collections.new("EP04")
scene.collection.children.link(col)
# the gym already has an extra sitting on this very machine
squatter = bpy.data.objects.get("Extra_gray")
if squatter:
    for o in [*squatter.children_recursive, squatter]:
        bpy.data.objects.remove(o, do_unlink=True)
RIG = cast_rig.CastRig()
POSES = json.loads((REPO / "promo/poses/pose_library.json").read_text())
POSES = POSES.get("poses", POSES)


def load_cast(blend, name):
    with bpy.data.libraries.load(str(blend), link=False) as (src, dst):
        dst.objects = list(src.objects)
    objs = [o for o in dst.objects if o]
    arm = next(o for o in objs if o.type == "ARMATURE")
    keep = {arm, *arm.children_recursive}
    for o in objs:
        if o in keep:
            col.objects.link(o)
        else:
            bpy.data.objects.remove(o, do_unlink=True)
    arm.name = name
    arm.animation_data_clear()
    bpy.context.view_layer.update()
    return arm


gpa = load_cast(REPO / "promo/models/extra_grandpa.blend", "EP04_Grandpa")
pt = load_cast(REPO / "promo/models/trainer_188.blend", "EP04_Trainer")
for a in (gpa, pt):
    RIG.bind(a)

with np.load(CLIP, allow_pickle=False) as z:
    NAMES = list(RIG.motion_source["rest"])
    PALETTES, ACTS = z["palettes"].copy(), z["acts"].copy()
    SEAT_PALETTE = PALETTES[0]

# ---------------------------------------------------------------- machine
obj = bpy.data.objects
levers = [obj["P_Moving assembly.012"], obj["P_Moving assembly.013"]]
stack = obj["P_Head plate assembly.005"]
pin = obj["P_Selector pin.005"]
for o in (*levers, stack, pin, obj["P_Load pulley spindle.005"]):
    o.animation_data_clear()
bpy.context.view_layer.update()
LEVER0 = {o: o.matrix_world.copy() for o in levers}
STACK0, PIN0 = stack.matrix_world.copy(), pin.matrix_world.copy()


def grip_point(name):
    o = obj[name]
    pts = [o.matrix_world @ v.co for v in o.data.vertices]
    c = sum(pts, Vector()) / len(pts)
    return c


# index 0 = user's left hand (-x), 1 = right hand (+x)
GRIP0 = [grip_point("handle.041"), grip_point("handle.040")]


def lever_matrix(theta):
    p = Vector((0, PIVOT_Y, PIVOT_Z))
    return Matrix.Translation(p) @ Matrix.Rotation(theta, 4, "X") @ Matrix.Translation(-p)


def grip(i, theta):
    return lever_matrix(theta) @ GRIP0[i]


def set_machine(frame, theta, pin_drop=0.0):
    for o in levers:
        o.matrix_world = lever_matrix(theta) @ LEVER0[o]
        o.keyframe_insert("location", frame=frame)
        o.keyframe_insert("rotation_euler", frame=frame)
    stack.matrix_world = Matrix.Translation((0, 0, max(0.0, theta) * 0.22)) @ STACK0
    stack.keyframe_insert("location", frame=frame)
    pin.matrix_world = Matrix.Translation((0, 0, -pin_drop)) @ PIN0
    pin.keyframe_insert("location", frame=frame)


# ---------------------------------------------------------------- body helpers
def upd():
    bpy.context.view_layer.update()


def wpos(arm, bone):
    return arm.matrix_world @ arm.pose.bones[bone].head


def facing_angle(arm):
    """Yaw that turns the rest character toward +Y."""
    b = arm.data.bones
    d = (b["ball_l"].head_local - b["foot_l"].head_local)
    return math.atan2(FWD.y, FWD.x) - math.atan2(d.y, d.x)


def place(arm, loc, yaw_offset=0.0):
    arm.rotation_mode = "XYZ"
    arm.rotation_euler = (0, 0, facing_angle(arm) + yaw_offset)
    arm.location = Vector(loc)
    upd()


def turn(arm, bone, axis_world, angle):
    """Rotate one bone about a world axis through its own head."""
    pb = arm.pose.bones[bone]
    axis = (arm.matrix_world.to_3x3().inverted() @ Vector(axis_world)).normalized()
    m = Matrix.Rotation(angle, 4, axis) @ pb.matrix.to_3x3().to_4x4()
    m.translation = pb.head
    pb.matrix = m
    upd()


def library(arm, name):
    RIG.apply_pose(arm, POSES[name]["bones"], frame=None)
    upd()


def lowest_z(arm):
    body = cast_rig.body_for(arm)
    ev = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
    return min((ev.matrix_world @ v.co).z for v in ev.data.vertices)


def key(arm, frame):
    arm.keyframe_insert("location", frame=frame)
    arm.keyframe_insert("rotation_euler", frame=frame)
    for pb in arm.pose.bones:
        pb.keyframe_insert("rotation_quaternion", frame=frame)
        if pb.parent is None:
            pb.keyframe_insert("location", frame=frame)


def hide_away(arm, frame):
    library(arm, "stand")
    place(arm, (AX, -30, -10))
    key(arm, frame)


# seat surface and back pad of this machine
def bbox(name):
    o = obj[name]
    pts = [o.matrix_world @ Vector(c) for c in o.bound_box]
    return [(min(p[i] for p in pts), max(p[i] for p in pts)) for i in range(3)]


mach = obj["P_chest_press_machine"]
seat_obj = next(c for c in mach.children if c.type == "MESH" and c.name.lower().startswith("seat"))
SEAT = bbox(seat_obj.name)
BACK = bbox("back.004")
print("SEAT", SEAT, "BACK", BACK, "GRIP", GRIP0)


def palm(arm, side):
    pts = [wpos(arm, f"{f}_01_{side}") for f in ("index", "middle", "ring", "pinky")]
    return (sum(pts, Vector()) / 4).lerp(wpos(arm, f"hand_{side}"), 0.25)


MISS = []


def hands_to(arm, targets, frame, label, poles=None):
    """Drive palm centres onto targets; fixed-length IK, wrist offset solved iteratively."""
    for i, side in enumerate("lr"):
        sx = -1 if side == "l" else 1
        shoulder = wpos(arm, f"upperarm_{side}")
        pole = poles[i] if poles else shoulder + Vector((0.5 * sx, -0.35, -0.35))
        want = Vector(targets[i])
        wrist = want - (palm(arm, side) - wpos(arm, f"hand_{side}"))
        for _ in range(4):
            u, l = arm.pose.bones[f"upperarm_{side}"], arm.pose.bones[f"lowerarm_{side}"]
            hand = arm.pose.bones[f"hand_{side}"]
            reach = ((l.head - u.head).length + (hand.head - l.head).length) * arm.matrix_world.to_scale().x * 0.995
            v = wrist - wpos(arm, f"upperarm_{side}")
            if v.length > reach:
                wrist = wpos(arm, f"upperarm_{side}") + v.normalized() * reach
            cast_rig._solve_limb(arm, f"hand_{side}", wrist, pole, None)
            wrist += want - palm(arm, side)
        MISS.append((label, frame, side, (palm(arm, side) - want).length))


def seated(arm, theta, frame, label, nod=0.0, yaw=0.0):
    """App-viewer seated chest-press body on this machine, hands on both handles."""
    RIG.apply_palette(arm, NAMES, SEAT_PALETTE, None)
    place(arm, (0, 0, 0))
    hips = wpos(arm, "pelvis")
    goal = Vector((AX, BACK[1][1] + 0.12, SEAT[2][1] + 0.11))
    arm.location += goal - hips
    upd()
    if nod:
        turn(arm, "head", (1, 0, 0), nod)
    if yaw:
        turn(arm, "head", UP, yaw)
    hands_to(arm, [grip(0, theta), grip(1, theta)], frame, label)
    key(arm, frame)


def clip_palette(u):
    """App-viewer clip at u: 0 = handles at the chest, 1 = arms extended."""
    i = max(0, min(len(ACTS) - 2, int(np.searchsorted(ACTS, u, side="right")) - 1))
    k = (u - ACTS[i]) / (ACTS[i + 1] - ACTS[i])
    return PALETTES[i] * (1 - k) + PALETTES[i + 1] * k


def demo(arm, u, frame, label):
    """Full range-of-motion rep: the clip's whole body pose, its elbows as IK poles."""
    theta = DEMO_LO + (DEMO_HI - DEMO_LO) * u
    RIG.apply_palette(arm, NAMES, clip_palette(u), None)
    place(arm, (0, 0, 0))
    # square the shoulders to the machine (the toe-out of one foot is not the facing direction)
    across = wpos(arm, "upperarm_r") - wpos(arm, "upperarm_l")
    arm.rotation_euler.z -= math.atan2(across.y, across.x)
    upd()
    arm.location += Vector((AX, BACK[1][1] + 0.12, SEAT[2][1] + 0.11)) - wpos(arm, "pelvis")
    upd()
    poles = [wpos(arm, "lowerarm_l"), wpos(arm, "lowerarm_r")]
    # feet flat on the floor instead of hovering
    drop = lowest_z(arm)
    for side in "lr":
        foot, knee = wpos(arm, f"foot_{side}"), wpos(arm, f"calf_{side}")
        cast_rig._solve_limb(arm, f"foot_{side}", foot - Vector((0, 0, drop)), knee + Vector((0, 0.3, 0)), None)
    hands_to(arm, [grip(0, theta), grip(1, theta)], frame, label, poles=poles)
    key(arm, frame)
    return theta


def standing(arm, xy, yaw, pose="stand"):
    library(arm, pose)
    place(arm, (xy[0], xy[1], 0), yaw)
    arm.location.z -= lowest_z(arm)
    upd()


def ease(t):
    t = min(1.0, max(0.0, t))
    return t * t * (3 - 2 * t)


def tri(frame, start, period):
    """0→1→0 ping-pong with soft ends."""
    t = ((frame - start) % period) / period
    return ease(1 - abs(2 * t - 1))


EXIT_AZ = -40.0                 # first shot camera azimuth
SMALL_LO, SMALL = 0.36, 0.11   # ≈5 cm at the handle, near lock-out
DEMO_LO, DEMO_HI = -0.34, 1.07  # lever angles that give the trainer the clip's elbow range
PT_SIDE = (AX - 0.80, 1.34)    # trainer's coaching spot, user's left-front
GPA_ASIDE = (AX + 0.95, 0.55)  # beside and behind the seat, free of equipment


def yaw_to(frm, to):
    """yaw offset (from facing +Y) so a standing person at frm looks at to."""
    return math.atan2(to[1] - frm[1], to[0] - frm[0]) - math.pi / 2


PIN_NEW = 0.12

def walk_pose(arm, phase):
    """Blend the two library walk poses; phase counts steps."""
    library(arm, "walk_a")
    first = {pb.name: pb.rotation_quaternion.copy() for pb in arm.pose.bones}
    library(arm, "walk_b")
    k = 0.5 - 0.5 * math.cos(math.pi * phase)
    for pb in arm.pose.bones:
        pb.rotation_quaternion = first[pb.name].slerp(pb.rotation_quaternion, k)
    upd()


# proud exit, laid out against the first shot's camera: starts left of the machine,
# walks toward the lens and leaves frame left, growing on the way
_az = math.radians(-32.0)       # azimuth the CAM_c1 search settles on
_cam = Vector((AX + math.sin(_az) * 2.8, 0.98 + math.cos(_az) * 2.8, 0))
_fwd = Vector((-math.sin(_az), -math.cos(_az), 0))
_right = Vector((_fwd.y, -_fwd.x, 0))


def on_screen(depth, u):
    """Floor point at this distance from the lens, at screen position u (0 = left edge)."""
    return _cam + _fwd * depth + _right * ((u - 0.5) * 0.405 * depth)


WALK_FROM = on_screen(2.40, 0.07)
WALK_TO = on_screen(1.45, -0.65)


def exit_walk(t, f):
    go = max(0.0, (t - 8) / 30)  # seconds walking
    walk_pose(pt, go * 2.2)
    d = WALK_TO - WALK_FROM
    pos = WALK_FROM + d.normalized() * min(d.length, go * 0.6)
    heading = math.atan2(d.y, d.x) - math.pi / 2
    start = yaw_to((WALK_FROM.x, WALK_FROM.y), (AX, 0.98))  # still facing grandpa
    turn_by = (heading - start + math.pi) % (2 * math.pi) - math.pi
    place(pt, (pos.x, pos.y, 0), start + turn_by * ease(t / 12))
    pt.location.z -= lowest_z(pt)
    upd()
    side = (pt.matrix_world.to_3x3() @ Vector((1, 0, 0))).normalized()
    turn(pt, "spine_02", side, -0.10)  # chest out
    turn(pt, "head", side, -0.12)      # chin up
    key(pt, f)


# Pose with the rest of the gym switched off, so each depsgraph update stays cheap.
layers = bpy.context.view_layer.layer_collection.children
excluded = [lc for lc in layers if lc.collection != col and not lc.exclude]
borrowed = [o for o in (mach, *mach.children_recursive) if o.name not in col.objects]
for o in borrowed:
    col.objects.link(o)
for lc in excluded:
    lc.exclude = True
upd()
for f in range(1, TOTAL + 1):
    cut, start = [c for c in CUTS if c[1] <= f][-1]
    t = f - start
    # down = more plates: heavy 83 kg -> light 39 kg in the insert, heavy again in the last shot
    pin_drop = PIN_NEW if f >= EXIT else PIN_NEW * (1 - 2 * ease((f - 188) / 12))
    if cut in ("c1", "c6"):
        # phase is counted from frame 1 (== TOTAL + 1), so the loop point is seamless
        k = tri(f, 1 if cut == "c1" else TOTAL + 1, REP)
        th = SMALL_LO + SMALL * k
        set_machine(f, th, pin_drop)
        seated(gpa, th, f, cut, nod=0.05 * k)
        if cut == "c1":
            hide_away(pt, f)
        else:
            exit_walk(f - start, f)
    elif cut == "c2a":
        # grandpa winds down while the trainer's hand comes in and holds the left lever
        amp = SMALL * (1 - ease((t - 8) / 14))
        th = SMALL_LO + amp * tri(f, 1, REP)
        set_machine(f, th)
        seated(gpa, th, f, cut, yaw=ease((t - 12) / 12) * 0.75)
        standing(pt, PT_SIDE, yaw_to(PT_SIDE, (AX, 1.36)))
        turn(pt, "spine_02", (pt.matrix_world.to_3x3() @ Vector((1, 0, 0))).normalized(), 0.0)
        k = ease(t / 18)
        rest_r = palm(pt, "r")
        rest_l = palm(pt, "l")
        hold = grip(0, th) + Vector((-0.03, 0.0, 0.07))
        near = min(("l", "r"), key=lambda s: (wpos(pt, f"upperarm_{s}") - hold).length)
        sh = wpos(pt, f"upperarm_{near}")
        tgt = (rest_l if near == "l" else rest_r).lerp(hold, k)
        u, l = pt.pose.bones[f"upperarm_{near}"], pt.pose.bones[f"lowerarm_{near}"]
        reach = (u.bone.length + l.bone.length) * 0.97
        wrist = tgt
        if (wrist - sh).length > reach:
            wrist = sh + (wrist - sh).normalized() * reach
        cast_rig._solve_limb(pt, f"hand_{near}", wrist, sh + Vector((-0.4, -0.3, -0.4)), None)
        if k >= 1:
            MISS.append(("c2a-trainer-hold", f, near, (wpos(pt, f"hand_{near}") - hold).length))
        turn(pt, "head", UP, 0.0)
        key(pt, f)
    elif cut == "c2b":
        # cut on action: grandpa already up and stepping aside, trainer already seated
        set_machine(f, DEMO_LO)
        demo(pt, 0.0, f, cut)
        k = ease(t / 22)
        xy = (GPA_ASIDE[0] - 0.18 * (1 - k), GPA_ASIDE[1])
        standing(gpa, xy, yaw_to(xy, (AX, 1.0)))
        key(gpa, f)
    elif cut in ("c2c", "c3"):
        # one slow full rep: chest -> extended (hold) -> chest
        u = ease((t - 4) / 52) - ease((t - 72) / 52) if cut == "c3" else 0.0
        th = DEMO_LO + (DEMO_HI - DEMO_LO) * u
        set_machine(f, th, pin_drop)
        if cut == "c2c":
            # insert shot: only the forearm and hand are in frame
            standing(pt, PT_SIDE, math.radians(180))
            knob = obj["Selector knob.005"]
            upd()
            tip = sum((knob.matrix_world @ Vector(c) for c in knob.bound_box), Vector()) / 8
            upd()
            pt.location += tip + Vector((0.38, 0.12, 0.22)) - wpos(pt, "upperarm_r")
            upd()
            sh = wpos(pt, "upperarm_r")
            approach = 1 - ease(t / 12)
            want = tip + Vector((0.015, 0.02, 0.0)) + Vector((0.12, 0.08, 0.02)) * approach
            fingers = palm(pt, "r") - wpos(pt, "hand_r")
            for _ in range(4):
                cast_rig._solve_limb(pt, "hand_r", want - fingers * 1.35, sh + Vector((0.3, 0.2, -0.3)), None)
                fingers = palm(pt, "r") - wpos(pt, "hand_r")
            key(pt, f)
        else:
            demo(pt, u, f, cut)
        standing(gpa, GPA_ASIDE, yaw_to(GPA_ASIDE, (AX, 1.2)))
        # watching politely: hands behind the back, small nods
        back = (gpa.matrix_world.to_3x3() @ Vector((0, 1, 0))).normalized()  # rest model looks -Y
        side = (wpos(gpa, "upperarm_l") - wpos(gpa, "upperarm_r")).normalized()
        low = wpos(gpa, "pelvis") + back * 0.17 + Vector((0, 0, 0.02))
        hands_to(gpa, [low + side * 0.035, low - side * 0.035], f, "behind-back",
                 poles=[wpos(gpa, "upperarm_l") + side * 0.4 + back * 0.4,
                        wpos(gpa, "upperarm_r") - side * 0.4 + back * 0.4])
        if cut == "c3" and (t % 40) < 20:
            axis = (gpa.matrix_world.to_3x3() @ Vector((1, 0, 0))).normalized()
            turn(gpa, "head", axis, 0.2 * math.sin(math.pi * (t % 40) / 20))
        key(gpa, f)
    elif cut == "c4":
        set_machine(f, 0.02, pin_drop)
        a, b = (AX - 0.42, 2.2), (AX + 0.42, 2.2)
        standing(gpa, a, yaw_to(a, b))
        standing(pt, b, yaw_to(b, a))
        # grandpa: two warm bows, hands together in front
        bow = 0.0
        for s in (6, 46):
            if s <= t < s + 36:
                bow = math.sin(math.pi * (t - s) / 36)
        fwd = (Vector((b[0], b[1], 0)) - Vector((a[0], a[1], 0))).normalized()
        axis = UP.cross(fwd)
        turn(gpa, "spine_01", axis, 0.34 * bow)
        turn(gpa, "spine_03", axis, 0.2 * bow)
        turn(gpa, "head", axis, 0.26 * bow)
        chest = wpos(gpa, "spine_02") + fwd * 0.24
        sidev = fwd.cross(UP)
        l_is = (wpos(gpa, "upperarm_l") - wpos(gpa, "upperarm_r")).normalized()
        hands_to(gpa, [chest + l_is * 0.04, chest - l_is * 0.04], f, "c4-clasp",
                 poles=[wpos(gpa, "upperarm_l") + l_is * 0.4 - UP * 0.4,
                        wpos(gpa, "upperarm_r") - l_is * 0.4 - UP * 0.4])
        key(gpa, f)
        if 50 <= t < 74:
            turn(pt, "head", -axis, 0.18 * math.sin(math.pi * (t - 50) / 24))
        key(pt, f)
    if f % 60 == 0:
        print("frame", f, flush=True)


for lc in excluded:
    lc.exclude = False
for o in borrowed:
    col.objects.unlink(o)
upd()

# ---------------------------------------------------------------- cameras
def cam(name, loc, target, lens, end_loc=None, frame=None, end_frame=None):
    data = bpy.data.cameras.new(name)
    data.lens, data.clip_start = lens, 0.05
    c = bpy.data.objects.new(name, data)
    col.objects.link(c)
    c.location = Vector(loc)
    c.rotation_euler = (Vector(target) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()
    if end_loc:
        c.keyframe_insert("location", frame=frame)
        c.keyframe_insert("rotation_euler", frame=frame)
        c.location = Vector(end_loc)
        c.rotation_euler = (Vector(target) - Vector(end_loc)).to_track_quat("-Z", "Y").to_euler()
        c.keyframe_insert("location", frame=end_frame)
        c.keyframe_insert("rotation_euler", frame=end_frame)
    return c


from bpy_extras.object_utils import world_to_camera_view  # noqa: E402

scene.render.resolution_x, scene.render.resolution_y = 540, 960
MACHINE = {mach, *mach.children_recursive}
CHARS = {a: {a, *a.children_recursive} for a in (gpa, pt)}


def targets_of(arm, bones):
    return [(wpos(arm, bone), CHARS[arm]) for bone in bones]


def score(c, targets, near_limit):
    """Occlusion score: required points visible and in frame, little clutter near the lens."""
    dg = bpy.context.evaluated_depsgraph_get()
    upd()
    origin = c.matrix_world.translation
    seen = 0.0
    for point, owner in targets:
        uv = world_to_camera_view(scene, c, point)
        if not (0.06 < uv.x < 0.94 and 0.08 < uv.y < 0.92):
            continue
        d = point - origin
        hit, loc, _n, _i, ob, _m = scene.ray_cast(dg, origin, d.normalized(), distance=d.length)
        if not hit or ob.original in owner or (loc - point).length < 0.12:
            seen += 1.0
    frame = c.data.view_frame(scene=scene)
    xs, ys, z = [v.x for v in frame], [v.y for v in frame], frame[0].z
    clutter = 0
    for i in range(7):
        for j in range(11):
            local = Vector((min(xs) + (max(xs) - min(xs)) * (i + 0.5) / 7,
                            min(ys) + (max(ys) - min(ys)) * (j + 0.5) / 11, z))
            d = (c.matrix_world.to_3x3() @ local).normalized()
            hit, loc, *_ = scene.ray_cast(dg, origin, d, distance=near_limit)
            clutter += bool(hit)
    return seen / len(targets) - clutter / 77


def shot(name, frame, look, az, dist, height, lens, targets_fn, near=0.6):
    """Search around the wanted angle (az: degrees from +Y toward +X) for a clean view."""
    scene.frame_set(frame)
    upd()
    targets = targets_fn()
    data = bpy.data.cameras.new(name)
    data.lens, data.clip_start = lens, 0.05
    c = bpy.data.objects.new(name, data)
    col.objects.link(c)
    best = None
    for daz in (0, -8, 8, -16, 16, -24, 24, -34, 34, -46, 46):
        for k in (1.0, 0.88, 1.14, 0.76):
            for dz in (0.0, 0.22, -0.18):
                a = math.radians(az + daz)
                loc = Vector((look[0] + math.sin(a) * dist * k, look[1] + math.cos(a) * dist * k, height + dz))
                c.location = loc
                c.rotation_euler = (Vector(look) - loc).to_track_quat("-Z", "Y").to_euler()
                v = score(c, targets, near * dist * k) - abs(daz) / 600 - abs(1 - k) / 8 - abs(dz) / 10
                if best is None or v > best[0]:
                    best = (v, loc.copy(), c.rotation_euler.copy(), daz, k, dz)
    c.location, c.rotation_euler = best[1], best[2]
    print("CAM", name, "score", round(best[0], 3), "daz", best[3], "k", best[4], "dz", best[5])
    return c


def push(c, look, f0, f1, amount):
    """Slow push-in along the view axis."""
    start = c.location.copy()
    c.keyframe_insert("location", frame=f0)
    c.location = start.lerp(Vector(look), amount)
    c.keyframe_insert("location", frame=f1)


gym_body = ["head", "hand_l", "hand_r", "pelvis", "spine_03", "foot_l"]
look1 = (AX, 0.98, 0.92)
c1 = shot("CAM_c1", 8, look1, EXIT_AZ, 2.8, 1.35, 50, lambda: targets_of(gpa, gym_body))
c6 = c1.copy()  # static first-frame framing
col.objects.link(c6)
push(c1, look1, 1, 105, 0.07)
CAMS = {
    "c1": c1,
    "c6": c6,
    "c2a": shot("CAM_c2a", 135, (AX - 0.35, 1.15, 1.05), 8, 3.3, 1.5, 42,
                lambda: targets_of(pt, ["head", "pelvis", "calf_l"]) + targets_of(gpa, ["head", "hand_r", "pelvis"])),
    "c2b": shot("CAM_c2b", 170, (AX + 0.4, 1.15, 0.98), 15, 3.5, 1.45, 42,
                lambda: targets_of(pt, ["head", "hand_l", "pelvis"]) + targets_of(gpa, ["head", "pelvis", "calf_l"])),
    "c3": shot("CAM_c3", 258, look1, -38, 3.0, 1.3, 45, lambda: targets_of(pt, gym_body) + targets_of(gpa, ["head", "head", "spine_03"])),
    "c4": shot("CAM_c4", 364, (AX, 2.2, 1.02), 0, 2.15, 1.3, 36,
               lambda: targets_of(gpa, ["head", "hand_l", "spine_03", "pelvis", "calf_l", "foot_l"])
               + targets_of(pt, ["head", "spine_03", "spine_02", "pelvis", "foot_r"]), near=0.9),
}
scene.frame_set(175)
upd()
kb = obj["Selector knob.005"]
aim = PIN0.to_translation() * 0 + sum((kb.matrix_world @ Vector(v) for v in kb.bound_box), Vector()) / 8 + Vector((0, 0, PIN_NEW))  # pin's rest height
data = bpy.data.cameras.new("CAM_c2c")
data.lens, data.clip_start = 32, 0.02
CAMS["c2c"] = bpy.data.objects.new("CAM_c2c", data)
col.objects.link(CAMS["c2c"])
CAMS["c2c"].location = aim + Vector((-0.14, 0.34, 0.10))
CAMS["c2c"].rotation_euler = (aim + Vector((0.05, 0, 0.01)) - CAMS["c2c"].location).to_track_quat("-Z", "Y").to_euler()
push(CAMS["c3"], look1, 214, 345, 0.12)
# conversation shot: switch off the foreground gear crossing the two faces (that shot only)
scene.frame_set(364)
upd()
dg = bpy.context.evaluated_depsgraph_get()
origin = CAMS["c4"].matrix_world.translation
mine = CHARS[gpa] | CHARS[pt]
blockers = set()
for arm, bones in ((gpa, ["head", "neck_01", "spine_03", "spine_02", "spine_01", "pelvis"]),
                   (pt, ["head", "neck_01", "spine_03", "spine_02", "spine_01", "pelvis"])):
    for bone in bones:
        for off in (-0.2, -0.1, 0.0, 0.1, 0.2):
            point = wpos(arm, bone) + Vector((off, 0, 0.04))
            start_at = origin.copy()
            for _ in range(6):
                d = point - start_at
                hit, loc, _n, _i, ob, _m = scene.ray_cast(dg, start_at, d.normalized(), distance=max(0, d.length - 0.25))
                if not hit:
                    break
                if ob.original not in mine and (loc - origin).length < (point - origin).length - 0.4:
                    blockers.add(ob.original)
                start_at = loc + d.normalized() * 0.02
print("C4_HIDDEN", sorted(o.name for o in blockers))
for o in blockers:
    for frame, hidden in ((1, False), (346, True), (EXIT, False)):
        o.hide_render = o.hide_viewport = hidden
        o.keyframe_insert("hide_render", frame=frame)
        o.keyframe_insert("hide_viewport", frame=frame)
for name, start in CUTS:
    marker = scene.timeline_markers.new(name, frame=start)
    marker.camera = CAMS[name]
scene.camera = CAMS["c1"]

worst = {}
for label, frame, side, d in MISS:
    if d > worst.get(label, (0,))[0]:
        worst[label] = (round(d, 4), frame, side)
print("HAND_MISS_m", worst)
bpy.context.preferences.filepaths.save_version = 0
bpy.ops.wm.save_as_mainfile(filepath=str(OUT), compress=True)
print("SAVED", OUT)
