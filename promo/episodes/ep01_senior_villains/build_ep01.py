"""Build promo/scenes/reels/ep01_senior_villains.blend (30fps, F001-F465, 15.5s)
using real 52-bone app-viewer motion data (.input.npz) via rebuild_fk_from_rotations.

Run:
  /Applications/Blender.app/Contents/MacOS/Blender -b promo/scenes/scene_gym.blend \
      --python promo/episodes/ep01_senior_villains/build_ep01.py
"""
import json
import math
from pathlib import Path

import bpy
import mathutils
import numpy as np
from mathutils import Euler, Matrix, Quaternion, Vector

REPO = Path(__file__).resolve().parents[3]
MODELS = REPO / "promo/models"
MOTION = REPO / "design/exercise-figure/lowpoly-remake/gemini_job"
CATALOG = MOTION / "v5_arm_rebuild/catalog_trial"
OUT_BLEND = REPO / "promo/scenes/reels/ep01_senior_villains.blend"

BONE_NAMES = json.loads((MOTION / "v5_motion_pilot/base.json").read_text())["bone_names"]

# (cut_name, first_frame, last_frame, stride, loop_period) on 30fps timeline (14.80s = 444 output frames)
# Villain cuts play 2.5s (75f) via 1-cycle loop reuse; Aqua cuts & 1.8s Pin close-up run at full 30fps!
CUTS = [
    ("1_grandma", 1, 90, 1, 12),       # 30fps, 2.5s play (12 unique imgs looped): Grandma 90-deg cable sway
    ("2_aqua_lr", 91, 135, 1, 0),      # 30fps, 1.5s (45 unique imgs): Aqua solo front look left -> right + sweat
    ("3_grandpa", 136, 225, 1, 24),    # 30fps, 2.5s play (24 unique imgs looped): Grandpa + stack + Grandma
    ("4_pin10kg", 226, 279, 1, 0),     # 30fps, 1.8s (54 unique imgs): wide stack -> zoom-in on 7.5kg yellow pin
    ("5_aqua_rf", 280, 324, 1, 0),     # 30fps, 1.5s (45 unique imgs): Aqua look right -> front + ?! shock
    ("6_ajumma", 325, 414, 1, 15),     # 30fps, 2.5s play (15 unique imgs looped): Ajumma leg press 5cm + phone
    ("7_aqua_end", 415, 489, 1, 0),    # 30fps, 2.5s (75 unique imgs): Aqua slumped + blue gloom curtain
]


# Grandma remains visible behind Grandpa in the lat-pulldown cut.
GRANDMA_SWING_END = next(last for name, _, last, _, _ in CUTS if name == "3_grandpa")


def cut_frames(first, last, stride):
    if stride == 1:
        return list(range(first, last + 1))
    out = []
    cur = float(first)
    while int(round(cur)) <= last:
        f = int(round(cur))
        if not out or out[-1] != f:
            out.append(f)
        cur += stride
    return out


def parent_order(arm):
    done, order = set(), []
    bones = list(arm.data.bones)
    while len(order) < len(bones):
        for b in bones:
            if b.name not in done and (b.parent is None or b.parent.name in done):
                order.append(b)
                done.add(b.name)
    return order


def make_mat(q, loc):
    m = q.to_matrix().to_4x4()
    m.translation = loc
    return m


def rebuild_fk_from_rotations(arm, rest, source_pose):
    """Project a 52-bone palette onto strict rest bone lengths (zero stretching!)."""
    out = {}
    for bone in parent_order(arm):
        if bone.parent is None:
            loc, q, _ = source_pose[bone.name].decompose()
            out[bone.name] = make_mat(q, loc)
        else:
            p = bone.parent.name
            rest_rel = rest[p].inverted() @ rest[bone.name]
            src_rel = source_pose[p].inverted() @ source_pose[bone.name]
            _, q_rel, _ = (rest_rel.inverted() @ src_rel).decompose()
            out[bone.name] = out[p] @ rest_rel @ q_rel.to_matrix().to_4x4()
    return out


def load_clip_poses(arm, npz_name):
    """Load all frames from an app-viewer .input.npz into strict FK bone matrices for `arm`."""
    rest = {b.name: b.matrix_local.copy() for b in arm.data.bones}
    with np.load(CATALOG / npz_name) as clip:
        palettes = clip["palettes"]
        poses = []
        for idx in range(len(palettes)):
            pal = palettes[idx]
            raw = {name: Matrix(pal[i]) @ rest[name] for i, name in enumerate(BONE_NAMES)}
            poses.append(rebuild_fk_from_rotations(arm, rest, raw))
    return rest, poses


def blend_poses(arm, rest, pose_a, pose_b, t):
    out = {}
    for bone in parent_order(arm):
        name = bone.name
        if bone.parent is None:
            la, qa, _ = pose_a[name].decompose()
            lb, qb, _ = pose_b[name].decompose()
            qb.make_compatible(qa)
            out[name] = make_mat(qa.slerp(qb, t), la.lerp(lb, t))
        else:
            p = bone.parent.name
            rest_rel = rest[p].inverted() @ rest[name]
            _, qa, _ = (rest_rel.inverted() @ pose_a[p].inverted() @ pose_a[name]).decompose()
            _, qb, _ = (rest_rel.inverted() @ pose_b[p].inverted() @ pose_b[name]).decompose()
            qb.make_compatible(qa)
            out[name] = out[p] @ rest_rel @ qa.slerp(qb, t).to_matrix().to_4x4()
    return out


def apply_pose(arm, rest, pose, frame=None, extra_euler=None):
    """Apply FK pose matrices to pose bones with optional per-bone local Euler tweaks (degrees)."""
    extra_euler = extra_euler or {}
    for bone in parent_order(arm):
        pb = arm.pose.bones[bone.name]
        pb.rotation_mode = "QUATERNION"
        if bone.parent is None:
            rel = rest[bone.name].inverted() @ pose[bone.name]
        else:
            p = bone.parent.name
            rest_rel = rest[p].inverted() @ rest[bone.name]
            rel = rest_rel.inverted() @ pose[p].inverted() @ pose[bone.name]
        loc, q, _ = rel.decompose()
        if bone.name in extra_euler:
            rx, ry, rz = extra_euler[bone.name]
            q = q @ Euler((math.radians(rx), math.radians(ry), math.radians(rz)), "XYZ").to_quaternion()
        pb.location = loc if bone.parent is None else Vector((0.0, 0.0, 0.0))
        pb.rotation_quaternion = q
        pb.scale = (1.0, 1.0, 1.0)
        if frame is not None:
            if bone.parent is None:
                pb.keyframe_insert("location", frame=frame)
            pb.keyframe_insert("rotation_quaternion", frame=frame)


def append_model(blend_name, prefix):
    path = str(MODELS / blend_name)
    col = bpy.data.collections.new(f"EP01_{prefix}")
    bpy.context.scene.collection.children.link(col)
    with bpy.data.libraries.load(path, link=False) as (data_from, data_to):
        data_to.objects = list(data_from.objects)
    added = []
    for obj in data_to.objects:
        if obj is not None:
            col.objects.link(obj)
            obj.name = f"{prefix}_{obj.name}"
            for mod in getattr(obj, "modifiers", []):
                if mod.type == "ARMATURE":
                    mod.use_deform_preserve_volume = True
            added.append(obj)
    arm = next((o for o in added if o.type == "ARMATURE"), None)
    return arm, added, col


def make_straight_bar(col):
    import bmesh
    mesh = bpy.data.meshes.new("EP01_CableBar_Mesh")
    bar = bpy.data.objects.new("EP01_CableBar", mesh)
    col.objects.link(bar)
    bm = bmesh.new()
    bmesh.ops.create_cone(
        bm, cap_ends=True, cap_tris=False, segments=16,
        radius1=0.015, radius2=0.015, depth=0.64,
        matrix=Matrix.Rotation(math.radians(90), 4, "X"),
    )
    bm.to_mesh(mesh)
    bm.free()
    mat = bpy.data.materials.new("EP01_ChromeBar")
    bsdf = mat.node_tree.nodes.get("Principled BSDF")
    if bsdf:
        bsdf.inputs["Base Color"].default_value = (0.75, 0.77, 0.80, 1.0)
        bsdf.inputs["Metallic"].default_value = 0.90
        bsdf.inputs["Roughness"].default_value = 0.25
    bar.data.materials.append(mat)
    return bar


def make_cable_cylinder(name, col, radius=0.0055):
    """Create a 1m-tall Z-aligned cylinder whose endpoints can be positioned exactly on any frame."""
    import bmesh
    mesh = bpy.data.meshes.new(f"{name}_Mesh")
    obj = bpy.data.objects.new(name, mesh)
    col.objects.link(obj)
    bm = bmesh.new()
    bmesh.ops.create_cone(bm, cap_ends=True, cap_tris=False, segments=10, radius1=radius, radius2=radius, depth=1.0)
    bm.to_mesh(mesh)
    bm.free()
    mat = bpy.data.materials.new(f"{name}_Mat")
    bsdf = mat.node_tree.nodes.get("Principled BSDF")
    if bsdf:
        bsdf.inputs["Base Color"].default_value = (0.04, 0.04, 0.045, 1.0)
        bsdf.inputs["Roughness"].default_value = 0.40
    obj.data.materials.append(mat)
    return obj


def update_cable_cylinder(obj, p0, p1, frame):
    """Position & stretch cable cylinder cleanly between world points p0 and p1."""
    v0 = Vector(p0)
    v1 = Vector(p1)
    diff = v1 - v0
    length = max(0.01, diff.length)
    obj.location = 0.5 * (v0 + v1)
    obj.rotation_euler = diff.normalized().to_track_quat("Z", "Y").to_euler()
    obj.scale = (1.0, 1.0, length)
    obj.keyframe_insert("location", frame=frame)
    obj.keyframe_insert("rotation_euler", frame=frame)
    obj.keyframe_insert("scale", frame=frame)


def world_hand_mid(arm):
    """Return world midpoint and L->R vector of arm's hands after depsgraph update."""
    bpy.context.view_layer.update()
    hl = arm.matrix_world @ arm.pose.bones["hand_l"].head
    hr = arm.matrix_world @ arm.pose.bones["hand_r"].head
    return 0.5 * (hl + hr), (hr - hl)


def aim_bone_world(arm, bone_name, target_world, frame=None):
    """Rotate pose bone so its head->tail points directly toward target_world (exact 3D quaternion)."""
    bpy.context.view_layer.update()
    pb = arm.pose.bones[bone_name]
    head_w = arm.matrix_world @ pb.head
    tail_w = arm.matrix_world @ pb.tail
    cur_dir = tail_w - head_w
    des_dir = Vector(target_world) - head_w
    if cur_dir.length < 1e-6 or des_dir.length < 1e-6:
        return
    dq_w = cur_dir.normalized().rotation_difference(des_dir.normalized())
    arm_q = arm.matrix_world.to_quaternion()
    dq_arm = arm_q.inverted() @ dq_w @ arm_q
    pb_q_arm = pb.matrix.to_quaternion()
    dq_local = pb_q_arm.inverted() @ dq_arm @ pb_q_arm
    pb.rotation_mode = "QUATERNION"
    pb.rotation_quaternion = (pb.rotation_quaternion @ dq_local).normalized()
    if frame is not None:
        pb.keyframe_insert("rotation_quaternion", frame=frame)


def direction_frame(along, across):
    """Build a rotation from a long axis and a transverse reference."""
    along = along.normalized()
    across = (across - along * across.dot(along)).normalized()
    return Matrix((along, across, along.cross(across))).transposed()


def set_world_rotation(arm, bone, rotation, frame):
    """Key an absolute orientation while keeping the joint at its FK position."""
    local = arm.matrix_world.to_quaternion().inverted() @ rotation
    bone.matrix = make_mat(local, bone.head)
    bone.keyframe_insert("rotation_quaternion", frame=frame)
    bpy.context.view_layer.update()


def orient_arm(arm, side, upper_dir, lower_dir, elbow_normal, frame):
    upper = arm.pose.bones[f"upperarm_{side}"]
    lower = arm.pose.bones[f"lowerarm_{side}"]
    rest_upper = upper.bone.tail_local - upper.bone.head_local
    rest_lower = lower.bone.tail_local - lower.bone.head_local
    rest_normal = rest_upper.cross(rest_lower)
    for bone, original, direction in ((upper, rest_upper, upper_dir), (lower, rest_lower, lower_dir)):
        source = direction_frame(original, rest_normal)
        target = direction_frame(direction, elbow_normal)
        rotation = (target @ source.transposed() @ bone.bone.matrix_local.to_3x3()).to_quaternion()
        set_world_rotation(arm, bone, rotation, frame)


def palm_rotation(arm, side, along, across):
    bones = arm.data.bones
    hand = bones[f"hand_{side}"]
    middle = bones[f"middle_01_{side}"].head_local
    index = bones[f"index_01_{side}"].head_local
    pinky = bones[f"pinky_01_{side}"].head_local
    source = direction_frame(middle - hand.head_local, index - pinky)
    target = direction_frame(along, across)
    return (target @ source.transposed()).to_quaternion()


def fit_grandma_arm_joints(arm):
    """Match this model's arm pivots to its baked shoulder, elbow and wrist rings."""
    wrist = Vector((0.386, -0.215, 0.780))
    if (arm.data.bones["hand_l"].head_local - wrist).length < 1e-5:
        return

    previous_active = bpy.context.view_layer.objects.active
    bpy.context.view_layer.objects.active = arm
    bpy.ops.object.mode_set(mode="EDIT")
    bones = arm.data.edit_bones
    for side, sign in (("l", 1), ("r", -1)):
        shoulder = Vector((0.108 * sign, -0.150, 1.192))
        elbow = Vector((0.275 * sign, -0.109, 0.974))
        wrist_point = Vector((wrist.x * sign, wrist.y, wrist.z))
        hand = bones[f"hand_{side}"]
        knuckle = bones[f"middle_01_{side}"].head.copy()
        bones[f"clavicle_{side}"].tail = shoulder
        bones[f"upperarm_{side}"].head = shoulder
        bones[f"upperarm_{side}"].tail = elbow
        bones[f"lowerarm_{side}"].head = elbow
        bones[f"lowerarm_{side}"].tail = wrist_point
        hand.head = wrist_point
        hand.tail = wrist_point.lerp(knuckle, 0.68)
    bpy.ops.object.mode_set(mode="OBJECT")
    bpy.context.view_layer.objects.active = previous_active


def soften_grandma_shoulder_seam(arm):
    """Limit corrective smoothing to the sweater's shoulder transitions."""
    body = next(obj for obj in arm.children if obj.type == "MESH" and any(
        mod.type == "ARMATURE" for mod in obj.modifiers
    ))
    if body.modifiers.get("EP01 Shoulder seam"):
        return
    seam = body.vertex_groups.new(name="EP01 Shoulder seam")
    shoulders = [arm.data.bones[f"upperarm_{side}"].head_local for side in ("l", "r")]
    for vertex in body.data.vertices:
        distance = min((vertex.co - shoulder).length for shoulder in shoulders)
        falloff = min(1.0, max(0.0, (0.15 - distance) / 0.09))
        if falloff > 0:
            seam.add([vertex.index], falloff ** 2 * (3 - 2 * falloff), "REPLACE")
    correction = body.modifiers.new("EP01 Shoulder seam", "CORRECTIVE_SMOOTH")
    correction.vertex_group = seam.name
    correction.smooth_type = "LENGTH_WEIGHTED"
    correction.factor = 0.45
    correction.iterations = 4


def grandma_bar_grip(arm, bar):
    """Fit the finger joints around the bar in its own cross-section."""
    bpy.context.view_layer.update()
    space = bar.matrix_world.copy()
    inverse = space.inverted()
    grip = {}
    for side in ("l", "r"):
        for finger, angles in (
            ("index", (161, 217, 270)),
            ("middle", (154, 214, 269)),
            ("ring", (149, 209, 263)),
            ("pinky", (142, 197, 249)),
            ("thumb", (5, -42, -88)),
        ):
            for joint, angle in enumerate(angles, 1):
                name = f"{finger}_{joint:02}_{side}"
                bone = arm.pose.bones[name]
                bpy.context.view_layer.update()
                axial = (inverse @ arm.matrix_world @ bone.head).y
                angle = math.radians(angle)
                # Bone centerlines sit outside the 15 mm bar radius by the finger thickness.
                aim = Vector((0.025 * math.cos(angle), axial, 0.025 * math.sin(angle)))
                aim_bone_world(arm, name, space @ aim)
                grip[name] = bone.rotation_quaternion.copy()
    return grip


def animate_grandma(arm, bar, cable):
    fit_grandma_arm_joints(arm)
    soften_grandma_shoulder_seam(arm)
    rest, row_poses = load_clip_poses(arm, "barbell_row.input.npz")
    _, lat_poses = load_clip_poses(arm, "lat_pulldown~g=lat.input.npz")
    pose = dict(row_poses[0])
    arm_prefixes = ("clavicle_", "upperarm_", "lowerarm_", "hand_")
    finger_prefixes = ("thumb_", "index_", "middle_", "ring_", "pinky_")
    for bone in parent_order(arm):
        if bone.name.startswith(arm_prefixes + finger_prefixes):
            parent = bone.parent.name
            source = lat_poses[0] if bone.name.startswith(finger_prefixes) else rest
            pose[bone.name] = pose[parent] @ source[parent].inverted() @ source[bone.name]

    arm.location = (0.0, 0.0, 0.0)
    arm.rotation_euler = (0.0, 0.0, math.radians(-90))
    apply_pose(arm, rest, pose)
    bpy.context.view_layer.update()
    feet = sum((arm.matrix_world @ arm.pose.bones[f"foot_{side}"].head for side in ("l", "r")), Vector()) / 2
    # Move 50cm closer to cable column (-1.65 -> -2.15) without touching a single bone rotation or grip!
    arm.location = Vector((-2.15, 1.40, 0.08)) - feet

    frame = 1
    apply_pose(arm, rest, pose, frame=frame, extra_euler={
        "spine_01": (10.0, 0.0, 0.0),
        "spine_02": (7.0, 0.0, 0.0),
        "spine_03": (2.0, 0.0, 0.0),
        "head": (1.0, 0.0, 0.0),
    })
    for side, sign in (("l", 1), ("r", -1)):
        clavicle = arm.pose.bones[f"clavicle_{side}"]
        clavicle.rotation_quaternion = clavicle.rotation_quaternion @ Quaternion((0, 1, 0), math.radians(-30 * sign))
        clavicle.keyframe_insert("rotation_quaternion", frame=frame)
    bpy.context.view_layer.update()
    shoulders = [arm.matrix_world @ arm.pose.bones[f"upperarm_{side}"].head for side in ("l", "r")]
    bar_axis = (shoulders[1] - shoulders[0]).normalized()
    forward = Vector((-1.0, 0.0, 0.12))
    forward = (forward - bar_axis * forward.dot(bar_axis)).normalized()
    down = Vector((0.0, 0.0, -1.0))
    contacts = []
    for side, sign in (("l", 1), ("r", -1)):
        upper_dir = (forward + 0.085 * down - sign * 0.025 * bar_axis).normalized()
        lower_dir = (forward - 0.085 * down + sign * 0.025 * bar_axis).normalized()
        # Carry the grip's roll up the arm, with a shortest swing at each
        # joint. This keeps the wrist and upper arm from twisting against one another.
        upper, lower, hand = [arm.pose.bones[f"{name}_{side}"] for name in ("upperarm", "lowerarm", "hand")]
        palm = palm_rotation(arm, side, forward, sign * bar_axis)
        lower_rest = (lower.bone.tail_local - lower.bone.head_local).normalized()
        upper_rest = (upper.bone.tail_local - upper.bone.head_local).normalized()
        lower_rotation = (palm @ lower_rest).rotation_difference(lower_dir) @ palm
        upper_rotation = (lower_rotation @ upper_rest).rotation_difference(upper_dir) @ lower_rotation
        for bone, rotation in ((upper, upper_rotation), (lower, lower_rotation), (hand, palm)):
            set_world_rotation(arm, bone, rotation @ bone.bone.matrix_local.to_quaternion(), frame)

        wrist = arm.matrix_world @ hand.head
        knuckle = arm.matrix_world @ arm.pose.bones[f"middle_01_{side}"].head
        contacts.append(wrist.lerp(knuckle, 0.86) + 0.025 * down)

    center = (contacts[0] + contacts[1]) / 2
    bar.location = center
    bar.rotation_euler = bar_axis.to_track_quat("Y", "Z").to_euler()
    bar.keyframe_insert("location", frame=frame)
    bar.keyframe_insert("rotation_euler", frame=frame)

    for name, rotation in grandma_bar_grip(arm, bar).items():
        bone = arm.pose.bones[name]
        bone.rotation_quaternion = rotation
        bone.keyframe_insert("rotation_quaternion", frame=frame)
    animate_grandma_swing(arm, bar, cable)


def animate_grandma_swing(arm, bar, cable):
    """Swing the upper body and held bar together around the waist above planted feet."""
    scene = bpy.context.scene
    scene.frame_set(1)
    spine = arm.pose.bones["spine_02"]
    spine_frame = (arm.matrix_world @ spine.matrix).to_quaternion()
    pivot = arm.matrix_world @ spine.head
    center = bar.location.copy()
    bar_rotation = bar.rotation_euler.to_quaternion()
    pulley = Vector((-3.735, 1.40, 0.96))
    rotations = {bone.name: bone.rotation_quaternion.copy() for bone in arm.pose.bones}

    for frame in range(1, GRANDMA_SWING_END + 1):
        # Exact 12-frame period (2.5 Hz @ 30fps) so both Cut 1 (12f) and Cut 3 background (24f = 2 cycles) loop seamlessly!
        phase = math.tau * ((frame - 1) % 12) / 12.0
        # Each end of the bar alternately leads. Both hands share the same rigid motion.
        turn = Quaternion((0.0, 0.0, 1.0), math.radians(23.0) * math.sin(phase))
        for name, rotation in rotations.items():
            bone = arm.pose.bones[name]
            bone.rotation_quaternion = rotation
            if bone == spine:
                bone.rotation_quaternion @= spine_frame.inverted() @ turn @ spine_frame
            bone.keyframe_insert("rotation_quaternion", frame=frame)

        bar.location = pivot + turn @ (center - pivot)
        bar.rotation_euler = (turn @ bar_rotation).to_euler("XYZ", bar.rotation_euler)
        bar.keyframe_insert("location", frame=frame)
        bar.keyframe_insert("rotation_euler", frame=frame)
        update_cable_cylinder(cable, pulley, bar.location, frame)


def setup_grandma(scene):
    arm, _, col = append_model("extra_grandma.blend", "Grandma")
    bar = make_straight_bar(col)
    cable = make_cable_cylinder("EP01_GrandmaCable", col)
    animate_grandma(arm, bar, cable)

    head_plate = bpy.data.objects.get("P_Head plate assembly.002")
    if head_plate is not None:
        head_plate.driver_remove("location")
        base = head_plate.location.copy()
        for frame in range(1, GRANDMA_SWING_END + 1):
            sway = math.sin(math.tau * ((frame - 1) % 12) / 12.0)
            head_plate.location = (base.x, base.y, base.z + 0.08 + 0.06 * abs(sway))
            head_plate.keyframe_insert("location", frame=frame)
    return arm


def setup_grandpa(scene):
    """Cut 3 & 4 (F136-F255): Grandpa gripping lat bar with arms extended overhead,
    then violently throwing his whole upper body ALL THE WAY BACK (almost lying flat horizontal!)
    with visible cable pulling from the top pulley!"""
    arm, _, col = append_model("extra_grandpa.blend", "Grandpa")
    rest, poses = load_clip_poses(arm, "lat_pulldown~g=lat.input.npz")

    # Rotate +90 deg around Z so Grandpa sits facing -X (legs tucked under thigh rollers!)
    arm.rotation_euler = (0.0, 0.0, math.radians(90.0))
    apply_pose(arm, rest, poses[0])
    bpy.context.view_layer.update()
    pelv0 = arm.matrix_world @ arm.pose.bones["pelvis"].head
    arm.location = Vector((-3.20, 0.25, 0.58)) - pelv0

    lat_bar = bpy.data.objects["P_lat_bar"]
    lat_bar.driver_remove("location")
    lat_bar.constraints.clear()
    bar_parent = lat_bar.parent

    # Move selector pin up to 2nd plate (7.5kg / ~10kg!) directly in local Z
    pin = bpy.data.objects.get("P_Selector pin.001")
    p_head = bpy.data.objects.get("P_Head plate assembly.001")
    plate1 = bpy.data.objects.get("Selector plate.020")
    plate2 = bpy.data.objects.get("Selector plate.021")
    for obj in (pin, p_head, plate1, plate2):
        if obj is not None:
            obj.driver_remove("location")
    if pin is not None:
        pin.location.z = 0.844
    stack_objs = [o for o in (p_head, plate1, plate2, pin) if o is not None]
    stack_bases = [o.location.copy() for o in stack_objs]

    # Precompute exact parent transform for lat_bar (respecting matrix_parent_inverse!)
    bar_to_local = (bar_parent.matrix_world @ lat_bar.matrix_parent_inverse).inverted() if bar_parent else Matrix.Identity(4)

    # Create 100%-reliable dynamic black cable from the front top pulley (-3.368, 0.250, 2.080) straight to P_lat_bar!
    gp_cable = make_cable_cylinder("EP01_GrandpaCable", col, radius=0.0055)
    gp_pulley = Vector((-3.368, 0.250, 2.080))

    # Animate VIOLENT full-layback bouncy pulldown matching the exact 3-stage sketch:
    # Upright app-viewer start -> 45 deg -> completely flat horizontal,
    # with BOTH ARMS staying stretched straight toward the top pulley along the cable line!
    # Make lat pulldown acrylic shield much clearer so weight stack numbers & yellow pin are crisp and readable
    acr = bpy.data.materials.get("Ddetail6_LP_Acrylic")
    if acr is not None:
        acr.diffuse_color = (0.78, 0.84, 0.90, 0.08)
        if acr.node_tree:
            bsdf = next((n for n in acr.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            if bsdf is not None:
                for lnk in list(bsdf.inputs["Alpha"].links):
                    acr.node_tree.links.remove(lnk)
                bsdf.inputs["Alpha"].default_value = 0.09
                bsdf.inputs["Roughness"].default_value = 0.08

    # Animate from F91 (Cut 2) through F279 (Cut 4, 1.8s)
    for f in range(91, 280):
        phase = ((f - 136) % 24) / 24.0
        pull = (0.5 - 0.5 * math.cos(2.0 * math.pi * phase)) ** 0.72

        # Sit-up style STRAIGHT-BACK hip hinge (-82 deg on pelvis) + exact counter-rotation (+82 deg on thighs)
        # so thighs stay 100% frozen UNDER the roller pad while his entire back lays flat horizontal in one straight line!
        lay = 82.0 * pull
        extra = {
            "pelvis": (-lay, 0.0, 0.0),
            "thigh_l": (lay, 0.0, 0.0),
            "thigh_r": (lay, 0.0, 0.0),
            "spine_01": (-4.0 * pull, 0.0, 0.0),
            "neck_01": (12.0 * pull, 0.0, 0.0),
            "head": (12.0 * pull, 0.0, 0.0),
        }
        apply_pose(arm, rest, poses[0], frame=f, extra_euler=extra)

        # Aim BOTH arms STRAIGHT toward the top front pulley (-3.368, 0.250, 2.080) with wide lat-bar grip (±0.34m in Y)!
        bpy.context.view_layer.update()
        sh_l = arm.matrix_world @ arm.pose.bones["upperarm_l"].head
        sh_r = arm.matrix_world @ arm.pose.bones["upperarm_r"].head
        yl = 0.250 - 0.34 if sh_l.y < sh_r.y else 0.250 + 0.34
        yr = 0.250 + 0.34 if sh_l.y < sh_r.y else 0.250 - 0.34
        aim_bone_world(arm, "upperarm_l", (gp_pulley.x, yl, gp_pulley.z), frame=f)
        aim_bone_world(arm, "lowerarm_l", (gp_pulley.x, yl, gp_pulley.z), frame=f)
        aim_bone_world(arm, "upperarm_r", (gp_pulley.x, yr, gp_pulley.z), frame=f)
        aim_bone_world(arm, "lowerarm_r", (gp_pulley.x, yr, gp_pulley.z), frame=f)

        # Glue P_lat_bar & cable directly inside Grandpa's real outstretched hands!
        mid, _ = world_hand_mid(arm)
        lat_bar.location = bar_to_local @ (mid + Vector((0.0, 0.0, -0.04)))
        lat_bar.keyframe_insert("location", frame=f)
        update_cable_cylinder(gp_cable, gp_pulley, mid + Vector((0.0, 0.0, 0.04)), frame=f)

        lift = 0.38 * pull
        for obj, base in zip(stack_objs, stack_bases):
            obj.location = (base.x, base.y, base.z + lift)
            obj.keyframe_insert("location", frame=f)

    return arm


def animate_phone_grip(scene, arm, phone):
    phone.rotation_euler = (math.radians(20), 0.0, 0.0)
    phone.location = (5.45, -2.43, 0.964)
    phone.scale = (1.25, 1.25, 1.25)
    bpy.context.view_layer.update()
    phone_space = phone.matrix_world.copy()
    phone_rotation = phone_space.to_quaternion()

    grip = {}
    for frame in range(325, 415):
        scene.frame_set(frame)
        for side, sign in (("l", -1), ("r", 1)):
            along = phone_rotation @ Vector((-0.52 * sign, 0.0, 0.85))
            across = phone_rotation @ Vector((0.85 * sign, 0.0, 0.52))
            hand_rotation = palm_rotation(arm, side, along, across)
            hand = arm.pose.bones[f"hand_{side}"]
            middle = arm.data.bones[f"middle_01_{side}"]
            middle_target = phone_space @ Vector((sign * 0.050, -0.015, -0.057))
            wrist = middle_target - hand_rotation @ (middle.head_local - hand.bone.head_local)

            upper = arm.pose.bones[f"upperarm_{side}"]
            lower = arm.pose.bones[f"lowerarm_{side}"]
            shoulder = arm.matrix_world @ upper.head
            reach = wrist - shoulder
            axis = reach.normalized()
            upper_len, lower_len = upper.length, lower.length
            offset = (upper_len ** 2 - lower_len ** 2 + reach.length_squared) / (2 * reach.length)
            drop = math.sqrt(max(0.0, upper_len ** 2 - offset ** 2))
            pole = Vector((0.56 * sign, 0.10, -1.0))
            pole = (pole - axis * pole.dot(axis)).normalized()
            elbow = shoulder + offset * axis + drop * pole
            upper_dir = elbow - shoulder
            lower_dir = wrist - elbow
            orient_arm(arm, side, upper_dir, lower_dir, upper_dir.cross(lower_dir), frame)
            set_world_rotation(arm, hand, hand_rotation @ hand.bone.matrix_local.to_quaternion(), frame)

            if frame == 325:
                for bone in arm.pose.bones:
                    if bone.name.endswith("_" + side) and bone.name.startswith(
                        ("thumb_", "index_", "middle_", "ring_", "pinky_")
                    ):
                        bone.rotation_quaternion = Quaternion()
                # Curl fingers around the outer edge onto the rear glass. Thumbs stay on the screen side.
                for finger, height, edge in (
                    ("index", -0.041, 0.045), ("middle", -0.057, 0.045),
                    ("ring", -0.072, 0.049), ("pinky", -0.084, 0.054),
                ):
                    targets = (
                        (sign * edge, 0.001, height),
                        (sign * (edge - 0.012), 0.016, height + 0.004),
                        (sign * (edge - 0.028), 0.009, height + 0.008),
                    )
                    for joint, target in enumerate(targets, 1):
                        bone_name = f"{finger}_{joint:02}_{side}"
                        aim_bone_world(arm, bone_name, phone_space @ Vector(target))
                        grip[bone_name] = arm.pose.bones[bone_name].rotation_quaternion.copy()
                for joint, target in enumerate((
                    (sign * 0.058, -0.038, -0.028),
                    (sign * 0.047, -0.023, -0.025),
                    (sign * 0.035, -0.005, -0.024),
                ), 1):
                    bone_name = f"thumb_{joint:02}_{side}"
                    aim_bone_world(arm, bone_name, phone_space @ Vector(target))
                    grip[bone_name] = arm.pose.bones[bone_name].rotation_quaternion.copy()
        for name, rotation in grip.items():
            bone = arm.pose.bones[name]
            bone.rotation_quaternion = rotation
            bone.keyframe_insert("rotation_quaternion", frame=frame)


def setup_ajumma(scene):
    """Cut 6 (F301-F390): Ajumma using real leg_press_45.input.npz TOP lockout frames (22.5..24.0),
    legs stretched straight doing ultra-fast 5cm micro-bounces at 2 reps/sec while holding Galaxy S25 Ultra!"""
    arm, _, col = append_model("extra_ajumma.blend", "Ajumma")
    _, phone_objs, _ = append_model("galaxy_s25_ultra.blend", "AjummaPhone")
    phone_root = next((o for o in phone_objs if o.parent is None), phone_objs[0])

    rest, poses = load_clip_poses(arm, "leg_press_45.input.npz")
    # Rotate 180 deg around Z so Ajumma reclines cleanly on backrest with feet pressing +Y onto footplate!
    arm.rotation_euler = (0.0, 0.0, math.radians(180.0))
    apply_pose(arm, rest, poses[24])
    bpy.context.view_layer.update()
    pelv0 = arm.matrix_world @ arm.pose.bones["pelvis"].head
    arm.location = Vector((5.45, -2.52, 0.44)) - pelv0

    sled = bpy.data.objects["P_sled"]
    sled.driver_remove("location")
    sled_base = sled.location.copy()
    # Raise sled to match straight-leg lockout top range (frames 22.5..24, ~+0.25m along 45-deg rail)
    base_ext = 0.25 * 0.7071

    # Animate 5cm ultra-fast leg micro-bounce (2 reps/sec = 15 frames period @ 30fps) at straight-leg lockout!
    dist = 0.045
    d45 = dist * 0.7071
    for f in range(325, 415):
        phase = ((f - 325) % 15) / 15.0
        push = 0.5 - 0.5 * math.cos(2.0 * math.pi * phase)
        c_idx = 22.5 + push * 1.5
        i0 = int(c_idx)
        i1 = min(len(poses) - 1, i0 + 1)
        pose_f = blend_poses(arm, rest, poses[i0], poses[i1], c_idx - i0)

        extra = {
            "neck_01": (8.0, 0.0, 0.0),
            "head": (14.0, 0.0, 0.0),
        }
        apply_pose(arm, rest, pose_f, frame=f, extra_euler=extra)

        sled.location = (
            sled_base.x,
            sled_base.y - base_ext - d45 * push,
            sled_base.z + base_ext + d45 * push,
        )
        sled.keyframe_insert("location", frame=f)

    animate_phone_grip(scene, arm, phone_root)
    return arm


def setup_aqua(scene):
    """Cuts 2, 5, 7: Aqua seated in mid-gym facing camera (+X/-Y) so Cut 2 frames Aqua in foreground
    with BOTH Grandpa (lat pulldown) and Grandma (cable crossover) visible in the background!"""
    arm, _, col = append_model("hero_rookie.blend", "Aqua")
    rest, poses = load_clip_poses(arm, "lat_pulldown~g=lat.input.npz")
    sit_base = poses[0]

    # Position Aqua at (0.35, -0.35, 0.45) facing (+0.91, -0.42) toward camera so (-3.20, 0.25) Grandpa
    # and (-1.65, 1.40) Grandma sit cleanly behind his shoulders in Cut 2!
    bx, by, bz = 0.35, -0.35, 0.45
    arm.rotation_euler = (0.0, 0.0, math.radians(-115.0))
    apply_pose(arm, rest, sit_base)
    bpy.context.view_layer.update()
    pelv0 = arm.matrix_world @ arm.pose.bones["pelvis"].head
    arm.location = Vector((bx, by, bz + 0.08)) - pelv0

    # Replace upper arms with relaxed seated rest pose (hands resting on thighs)
    rest_pose = dict(sit_base)
    for bn in ("clavicle_l", "clavicle_r", "upperarm_l", "upperarm_r", "lowerarm_l", "lowerarm_r", "hand_l", "hand_r",
               "spine_01", "spine_02", "spine_03", "neck_01", "head"):
        if bn in arm.data.bones:
            b = arm.data.bones[bn]
            p = b.parent.name
            rest_pose[bn] = rest_pose[p] @ (rest[p].inverted() @ rest[bn])

    for f, yaw, pitch, slump in [
        (91, 36, -2, 0),
        (110, 36, -2, 0),
        (126, -36, -2, 2),
        (135, -36, -2, 2),
        (280, -36, -2, 2),
        (296, -36, -2, 2),
        (306, 0, -6, 0),
        (324, 0, -6, 0),
        (415, 0, -4, 0),
        (439, 0, 8, 10),
        (489, 0, 12, 14),
    ]:
        extra = {
            "upperarm_l": (-18.0, 0.0, 28.0),
            "upperarm_r": (-18.0, 0.0, -28.0),
            "lowerarm_l": (-38.0, 0.0, 8.0),
            "lowerarm_r": (-38.0, 0.0, -8.0),
            "neck_01": (pitch * 0.4, yaw * 0.45, 0.0),
            "head": (pitch * 0.6, yaw * 0.55, 0.0),
            "spine_02": (slump * 0.5, 0.0, 0.0),
            "spine_03": (slump * 0.5, 0.0, 0.0),
        }
        apply_pose(arm, rest, rest_pose, frame=f, extra_euler=extra)

    return arm, (bx, by, bz)


def make_camera(name, loc, target, lens, col):
    cd = bpy.data.cameras.new(name)
    cd.lens = lens
    co = bpy.data.objects.new(name, cd)
    col.objects.link(co)
    co.location = loc
    direction = Vector(target) - Vector(loc)
    co.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    return co


def setup_cameras(scene, aqua_pos):
    col = bpy.data.collections.new("EP01_Cameras")
    scene.collection.children.link(col)
    scene.timeline_markers.clear()

    bx, by, bz = aqua_pos

    # 1. Grandma at cable crossover (-2.15, 1.40) -> fixed clean oblique profile for seamless 12-frame loop!
    c1 = make_camera("EP01 1", (-1.28, -0.22, 1.30), (-2.85, 1.40, 0.88), 26, col)

    # 2. Aqua clean solo front-facing shot (left -> right head turn + sweat drop)
    fwd = Vector((math.sin(math.radians(115.0)), -math.cos(math.radians(115.0)), 0.0))  # (+0.906, -0.423, 0)
    p2 = Vector((bx, by, bz + 0.72)) + fwd * 1.48
    c2 = make_camera("EP01 2", p2, (bx, by, bz + 0.68), 50, col)

    # 3. Grandpa-centered oblique from right: weight stack+pin (left) + Grandpa (center!) + Grandma (-2.15, right!)
    c3 = make_camera("EP01 3", (-2.05, -2.30, 1.28), (-3.22, 0.50, 1.00), 23, col)

    # 4. 7.5kg yellow pin (1.8s = F226..F279): wide establishing view of whole weight stack -> smooth zoom-in to pin!
    c4 = make_camera("EP01 4", (-2.95, -1.20, 1.05), (-4.28, 0.25, 0.96), 24, col)
    c4.data.keyframe_insert("lens", frame=226)
    c4.data.keyframe_insert("lens", frame=234)
    c4.data.lens = 68
    c4.data.keyframe_insert("lens", frame=254)
    c4.data.keyframe_insert("lens", frame=279)

    # 5. Aqua closer front-facing shot (right -> front snap)
    p5 = Vector((bx, by, bz + 0.76)) + fwd * 1.25
    c5 = make_camera("EP01 5", p5, (bx, by, bz + 0.74), 52, col)
    c5.data.keyframe_insert("lens", frame=280)
    c5.data.keyframe_insert("lens", frame=300)
    c5.data.lens = 62
    c5.data.keyframe_insert("lens", frame=308)

    # 6. Ajumma on leg press (5.45, -2.52) facing +Y -> oblique side showing phone + 5cm footplate bounce!
    c6 = make_camera("EP01 6", (3.65, -1.60, 1.18), (5.45, -2.35, 0.82), 34, col)

    # 7. Aqua ending tight slow zoom-in + blue gloom curtain
    p7 = Vector((bx, by, bz + 0.78)) + fwd * 1.18
    c7 = make_camera("EP01 7", p7, (bx, by, bz + 0.74), 52, col)
    c7.data.keyframe_insert("lens", frame=415)
    c7.data.lens = 68
    c7.data.keyframe_insert("lens", frame=489)

    for frame, cam in [(1, c1), (91, c2), (136, c3), (226, c4), (280, c5), (325, c6), (415, c7)]:
        m = scene.timeline_markers.new(cam.name, frame=frame)
        m.camera = cam
    scene.frame_set(1)
    scene.camera = c1


def main():
    scene = bpy.context.scene
    scene.render.fps = 30
    scene.render.fps_base = 1.0
    scene.frame_start = 1
    scene.frame_end = 489
    scene.render.resolution_x = 1080
    scene.render.resolution_y = 1920
    scene.render.resolution_percentage = 50
    scene.render.engine = "BLENDER_EEVEE"

    setup_grandma(scene)
    setup_grandpa(scene)
    setup_ajumma(scene)
    _, aqua_pos = setup_aqua(scene)
    setup_cameras(scene, aqua_pos)

    OUT_BLEND.parent.mkdir(parents=True, exist_ok=True)
    bpy.ops.wm.save_as_mainfile(filepath=str(OUT_BLEND))
    print(f"SAVED {OUT_BLEND} (30fps, app-viewer .input.npz motion data)")


if __name__ == "__main__":
    main()
