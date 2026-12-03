"""Rebuild EP00 from scene_gym.blend with Blender 5.2 and the app preview cache.

From the repo root: blender -b promo/scenes/scene_gym.blend --python-exit-code 1
    -P promo/episodes/ep00/build_ep00.py
"""
import json
import math
import sys
from pathlib import Path

import bpy
import numpy as np
from mathutils import Matrix, Quaternion, Vector

EPISODE = Path(__file__).resolve().parent
PROMO = EPISODE.parents[1]
sys.path.insert(0, str(PROMO / "tools"))
import hero_gear
import wc_lib as W

MOTION = PROMO.parent / "design/exercise-figure/lowpoly-remake/gemini_job"
CUTS = (
    ("1", 1, 30, 1), ("2", 31, 60, 4), ("3", 61, 108, 1),
    ("4", 109, 156, 1), ("5A", 157, 192, 1), ("5B", 193, 216, 2),
    ("6", 217, 252, 2), ("7A", 253, 264, 12), ("7B", 265, 288, 1),
    ("8A", 289, 387, 2), ("8B", 388, 471, 2), ("8C", 472, 531, 2),
)
HOLD_ADDED = 24
BRACE_FIRST, BRACE_LAST = next((first, last) for shot, first, last, _ in CUTS if shot == "5A")
SCENE = bpy.context.scene
AXIS_X = Vector((1, 0, 0))
AXIS_Z = Vector((0, 0, 1))
YAW_RACK = Matrix.Rotation(math.pi, 3, "Z")
FINGERS = ("thumb_", "index_", "middle_", "ring_", "pinky_")


def ramp(f, start, end):
    t = max(0., min(1., (f - start) / (end - start)))
    return t * t * (3 - 2 * t)


def swing(f, start, end, a, b, height):
    t = ramp(f, start, end)
    return Vector(a).lerp(Vector(b), t) + AXIS_Z * (height * 4 * t * (1 - t))


def matrix(q, p):
    result = q.to_matrix().to_4x4()
    result.translation = p
    return result


def rotate_subtree(arm, pose, root_name, angle, axis="X"):
    if abs(angle) < 1e-6:
        return
    pivot = pose[root_name].translation.copy()
    turn = Matrix.Translation(pivot) @ Matrix.Rotation(angle, 4, axis) @ Matrix.Translation(-pivot)
    bone = arm.data.bones[root_name]
    for target in (bone, *bone.children_recursive):
        pose[target.name] = turn @ pose[target.name]


def pitch_subtree(arm, pose, root_name, angle):
    rotate_subtree(arm, pose, root_name, angle, "X")


def translate_pose(pose, offset):
    shift = Matrix.Translation(offset)
    return {name: shift @ mat for name, mat in pose.items()}


def parent_order(arm):
    def depth(bone):
        return len(bone.parent_recursive)
    return sorted(arm.data.bones, key=depth)


def write_pose(arm, pose, frame):
    for bone in parent_order(arm):
        pb = arm.pose.bones[bone.name]
        kwargs = {}
        if bone.parent:
            kwargs = dict(parent_matrix=pose[bone.parent.name], parent_matrix_local=bone.parent.matrix_local)
        local = bone.convert_local_to_pose(pose[bone.name], bone.matrix_local, invert=True, **kwargs)
        loc, q, _ = local.decompose()
        pb.rotation_mode = "QUATERNION"
        q.make_compatible(pb.rotation_quaternion)
        pb.rotation_quaternion = q
        if bone.parent is None:
            pb.location = loc
            pb.keyframe_insert("location", frame=frame, group=bone.name)
        else:
            pb.location = (0.0, 0.0, 0.0)
        pb.keyframe_insert("rotation_quaternion", frame=frame, group=bone.name)


def hinge_frame(direction, hinge_axis):
    along = direction.normalized()
    hinge = (hinge_axis - along * hinge_axis.dot(along)).normalized()
    return Matrix((along.cross(hinge), along, hinge)).transposed()


def solve_limb(arm, pose, rest, names, endpoint, pole, end_rotation=None,
               rest_hinge=None, twist_share=0.45):
    upper, lower, end = names
    start = pose[upper].translation.copy()
    vector = endpoint - start
    along = vector.normalized()
    a = (rest[lower].translation - rest[upper].translation).length
    b = (rest[end].translation - rest[lower].translation).length
    reach = max(abs(a - b) + 1e-4, min(vector.length, a + b - 1e-4))
    center = (a * a - b * b + reach * reach) / (2.0 * reach)
    elbow_direction = pole - start
    perp_raw = elbow_direction - along * elbow_direction.dot(along)
    if perp_raw.length < 1e-6:
        perp_raw = AXIS_X.cross(along)
        if perp_raw.length < 1e-6:
            perp_raw = AXIS_Z.cross(along)
    perpendicular = perp_raw.normalized()
    joint = start + along * center + perpendicular * math.sqrt(max(0.0, a * a - center * center))
    finish = start + along * reach

    u0 = (rest[lower].translation - rest[upper].translation).normalized()
    l0 = (rest[end].translation - rest[lower].translation).normalized()
    if rest_hinge is None:
        rh = u0.cross(l0).normalized()
    else:
        rh = rest_hinge.normalized()

    u1 = (joint - start).normalized()
    l1 = (finish - joint).normalized()
    posed_hinge = perpendicular.cross(along).normalized()

    r_upper = (hinge_frame(u1, posed_hinge) @ hinge_frame(u0, rh).transposed()).to_quaternion()
    r_lower = (hinge_frame(l1, posed_hinge) @ hinge_frame(l0, rh).transposed()).to_quaternion()

    q_upper = r_upper @ rest[upper].to_quaternion()
    q_lower = r_lower @ rest[lower].to_quaternion()
    q_end_natural = r_lower @ rest[end].to_quaternion()

    if end_rotation is not None:
        if twist_share > 0.0:
            # Measure axial pronation/supination directly by comparing hand's local X axis
            # (across knuckles) in the natural zero-twist pose vs target pose, projected perp to forearm l1.
            ref_x = rest[end].to_3x3() @ AXIS_X
            x_nat = r_lower @ ref_x
            x_nat_p = x_nat - l1 * x_nat.dot(l1)
            r_end_delta = end_rotation @ rest[end].to_quaternion().inverted()
            x_tgt = r_end_delta @ ref_x
            x_tgt_p = x_tgt - l1 * x_tgt.dot(l1)
            if x_nat_p.length > 1e-5 and x_tgt_p.length > 1e-5:
                x_nat_p.normalize()
                x_tgt_p.normalize()
                twist_ang = math.atan2(l1.dot(x_nat_p.cross(x_tgt_p)), x_nat_p.dot(x_tgt_p))
                q_lower = Quaternion(l1, twist_ang * twist_share) @ q_lower
        q_end = end_rotation
    else:
        q_end = q_end_natural

    old_end = pose[end].copy()
    pose[upper] = matrix(q_upper, start)
    pose[lower] = matrix(q_lower, joint)
    pose[end] = matrix(q_end, finish)

    transform = pose[end] @ old_end.inverted()
    end_bone = arm.data.bones[end]
    for child in end_bone.children_recursive:
        pose[child.name] = transform @ pose[child.name]
    return (finish - endpoint).length


def rebuild_fk_from_rotations(arm, rest, source_pose):
    """Project a world-space pose onto strict rest bone lengths (translation on root only)."""
    out = {}
    for bone in parent_order(arm):
        if bone.parent is None:
            loc, q, _ = source_pose[bone.name].decompose()
            out[bone.name] = matrix(q, loc)
        else:
            p = bone.parent.name
            rest_rel = rest[p].inverted() @ rest[bone.name]
            src_rel = source_pose[p].inverted() @ source_pose[bone.name]
            _, q_rel, _ = (rest_rel.inverted() @ src_rel).decompose()
            out[bone.name] = out[p] @ rest_rel @ q_rel.to_matrix().to_4x4()
    return out


def blend_poses(arm, rest, pose_a, pose_b, t):
    """Quaternion-slerp FK blend with zero bone stretching."""
    out = {}
    for bone in parent_order(arm):
        name = bone.name
        if bone.parent is None:
            la, qa, _ = pose_a[name].decompose()
            lb, qb, _ = pose_b[name].decompose()
            qb.make_compatible(qa)
            out[name] = matrix(qa.slerp(qb, t), la.lerp(lb, t))
        else:
            p = bone.parent.name
            rest_rel = rest[p].inverted() @ rest[name]
            _, qa, _ = (rest_rel.inverted() @ pose_a[p].inverted() @ pose_a[name]).decompose()
            _, qb, _ = (rest_rel.inverted() @ pose_b[p].inverted() @ pose_b[name]).decompose()
            qb.make_compatible(qa)
            out[name] = out[p] @ rest_rel @ qa.slerp(qb, t).to_matrix().to_4x4()
    return out


def library_pose(arm, pose_name):
    data = W.pose_lib()["poses"][pose_name]["bones"]
    rest = {b.name: b.matrix_local.copy() for b in arm.data.bones}
    pose = {}
    for bone in parent_order(arm):
        location, quat = data.get(bone.name, ((0, 0, 0), (1, 0, 0, 0)))
        loc_v = Vector(location) if bone.parent is None else Vector((0.0, 0.0, 0.0))
        local = matrix(Quaternion(quat), loc_v)
        if bone.parent:
            pose[bone.name] = pose[bone.parent.name] @ rest[bone.parent.name].inverted() @ rest[bone.name] @ local
        else:
            pose[bone.name] = rest[bone.name] @ local
    return pose


def load_squat(arm):
    names = json.loads((MOTION / "v5_motion_pilot/base.json").read_text())["bone_names"]
    assert len(names) == 52 and set(arm.data.bones.keys()) == set(names)
    with np.load(MOTION / "v5_arm_rebuild/catalog_trial/barbell_squat.input.npz") as clip:
        assert clip["palettes"].shape[1:] == (52, 4, 4)
        start = clip["palettes"][0]
        upper = clip["palettes"][5]
        assert clip["held"][0].all() and clip["held"][5].all()
        bar = Vector(clip["bars"][0, 0, :3])
        assert abs(clip["bars"][0, 0, 6] - .015) < .001
        grips = [Vector(p) for p in clip["grip_centers"][0]]
    rest = {b.name: b.matrix_local.copy() for b in arm.data.bones}
    def sample(palette):
        raw = {name: Matrix(palette[i]) @ rest[name] for i, name in enumerate(names)}
        return rebuild_fk_from_rotations(arm, rest, raw)
    relaxed, bent = sample(start), sample(upper)
    offsets = [relaxed[f"hand_{s}"].inverted() @ point for s, point in zip("lr", grips)]
    return rest, relaxed, bent, bar, grips, offsets


def floor_at(x, y):
    hit, p, _, _, ob, _ = SCENE.ray_cast(bpy.context.evaluated_depsgraph_get(),
                                        Vector((x, y, .15)), Vector((0, 0, -1)), distance=.30)
    if not hit:
        raise RuntimeError(f"Floor missing at {x}, {y}")
    print("FLOOR", x, y, p.z, ob.name)
    return p.z


def feet_on_rack(f, s, x, racked_y, ready_y, ground, platform):
    inset = -.17 if s == "l" else .17
    rack = (x + inset, racked_y + (.055 if s == "r" else -.055), platform)
    ready = (x + inset * 1.18, ready_y + (.024 if s == "r" else -.024), ground)
    entry = (rack[0], rack[1] - (.28 if s == "r" else .43), platform if s == "r" else ground)
    if f <= 30:
        return swing(f, *( (2, 13) if s == "r" else (11, 25) ), entry, rack, .065)
    if f < 110:
        return swing(f, *( (79, 104) if s == "r" else (67, 88) ), rack, ready, .095)
    return swing(f, *( (264, 276) if s == "r" else (272, 284) ), ready, rack, .078)


def fit_leg(arm, pose, rest, side, ankle, rotation):
    hip = pose[f"thigh_{side}"].translation
    pole = hip + Vector((.09 if side == "l" else -.09, -1., 0))
    return solve_limb(arm, pose, rest, [f"{p}_{side}" for p in ("thigh", "calf", "foot")],
                      ankle, pole, rotation, rest_hinge=AXIS_X, twist_share=0.0)


def evaluate_vertices(obj):
    evaluated = obj.evaluated_get(bpy.context.evaluated_depsgraph_get())
    mesh = evaluated.to_mesh()
    try:
        return [evaluated.matrix_world @ v.co for v in mesh.vertices]
    finally:
        evaluated.to_mesh_clear()


def retime_brace(scene):
    # Remap the scene in memory. Stretch both the push-in and the brace
    # within 5A, with the same endpoints and camera handoff.
    def shifted(frame):
        if frame <= BRACE_FIRST:
            return frame
        if frame >= BRACE_LAST:
            return frame + HOLD_ADDED
        progress = (frame - BRACE_FIRST) / (BRACE_LAST - BRACE_FIRST)
        return frame + progress * HOLD_ADDED

    seen = set()
    for obj in scene.objects:
        for datablock in (obj, obj.data):
            if datablock is None:
                continue
            for curve in W.anim_fcurves(datablock):
                if curve.as_pointer() in seen:
                    continue
                seen.add(curve.as_pointer())
                for key in curve.keyframe_points:
                    left = shifted(key.handle_left.x)
                    right = shifted(key.handle_right.x)
                    key.co.x = shifted(key.co.x)
                    key.handle_left.x = left
                    key.handle_right.x = right
                curve.update()
    for marker in scene.timeline_markers:
        marker.frame = round(shifted(marker.frame))


def repair_clerk_rig(clerk, hero):
    """Fix the double-scaled connected edit bones in extra_female.blend on this episode copy
    so shoulder/elbow/wrist/spine pivots sit inside the actual mesh joints."""
    hair = next((c for c in clerk.children if "Hair" in c.name), None)
    bpy.context.view_layer.update()
    hair_world = hair.matrix_world.copy() if hair else None

    hr_bones = {b.name: (b.head_local.copy(), b.tail_local.copy()) for b in hero.data.bones}
    sf = ((clerk.data.bones["middle_02_l"].tail_local - clerk.data.bones["middle_02_l"].head_local).length /
          ((hr_bones["middle_02_l"][1] - hr_bones["middle_02_l"][0]).length * 0.93))
    shoulder_inward_x = 0.024

    def is_arm_bone(name):
        return name.startswith(("clavicle_", "upperarm_", "lowerarm_", "hand_",
                                "thumb_", "index_", "middle_", "ring_", "pinky_"))

    view = bpy.context.view_layer
    previous = view.objects.active
    view.objects.active = clerk
    with bpy.context.temp_override(object=clerk, active_object=clerk):
        bpy.ops.object.mode_set(mode="EDIT")
        ebones = clerk.data.edit_bones
        orig_connect = {eb.name: eb.use_connect for eb in ebones}
        orig_rolls = {eb.name: eb.roll for eb in ebones}
        orig_hand_dirs = {bn: (hr_bones[bn][1] - hr_bones[bn][0]).copy() for bn in ("hand_l", "hand_r")}
        for eb in ebones:
            eb.use_connect = False
        for eb in ebones:
            h0, t0 = hr_bones[eb.name]
            h_co, t_co = h0.copy(), t0.copy()
            if is_arm_bone(eb.name):
                side = 1.0 if eb.name.endswith("_l") else -1.0
                if eb.name.startswith("clavicle_"):
                    t_co.x -= side * shoulder_inward_x
                else:
                    h_co.x -= side * shoulder_inward_x
                    t_co.x -= side * shoulder_inward_x
            if eb.name.startswith(("hand_", "thumb_", "index_", "middle_", "ring_", "pinky_")):
                side = 1.0 if eb.name.endswith("_l") else -1.0
                wh = hr_bones["hand_" + ("l" if side > 0 else "r")][0]
                wrist_shifted = Vector((wh.x - side * shoulder_inward_x, wh.y, wh.z))
                h_co = wrist_shifted + (h_co - wrist_shifted) * 0.93
                t_co = wrist_shifted + (t_co - wrist_shifted) * 0.93
            eb.head = h_co * sf
            eb.tail = t_co * sf
            if eb.name in orig_hand_dirs:
                eb.tail = eb.head + orig_hand_dirs[eb.name] * (sf * 0.93)
            if eb.name == "head":
                eb.tail.z = 1.610
        for eb in ebones:
            eb.use_connect = orig_connect[eb.name]
        for eb in ebones:
            eb.roll = orig_rolls[eb.name]
        bpy.ops.object.mode_set(mode="OBJECT")
    view.objects.active = previous
    bpy.context.view_layer.update()

    if hair and hair_world is not None:
        hb = clerk.data.bones["head"]
        rest_bone_mat = Matrix.Translation(hb.tail_local) @ hb.matrix_local.to_3x3().to_4x4()
        hair.matrix_parent_inverse = rest_bone_mat.inverted()
        hair.matrix_world = hair_world
        bpy.context.view_layer.update()


def clerk_hand_rotation(rest, side, yaw_in=0.14, pitch_down=-0.02):
    """Neutral relaxed typing hand rotation: palm facing down toward keys, slight inward angle."""
    wrist = rest[f"hand_{side}"]
    middle = (rest[f"middle_02_{side}"].translation - wrist.translation).normalized()
    cross_palm = (rest[f"index_01_{side}"].translation - rest[f"pinky_01_{side}"].translation).normalized()
    sign = 1.0 if side == "l" else -1.0
    aim = Vector((-sign * math.sin(yaw_in), -math.cos(yaw_in), pitch_down)).normalized()
    turn = middle.rotation_difference(aim)
    current = turn @ cross_palm
    current = (current - aim * current.dot(aim)).normalized()
    desired = Vector((-sign * math.cos(yaw_in), sign * math.sin(yaw_in), 0.0))
    desired = (desired - aim * desired.dot(aim)).normalized()
    angle = math.atan2(aim.dot(current.cross(desired)), current.dot(desired))
    return Quaternion(aim, angle) @ turn @ wrist.to_quaternion()


def curl_clerk_fingers(arm, pose, rest, side):
    """Apply natural relaxed typing curl to all 5 fingers via pure local rotations."""
    curls = {
        "index": (14, 24, 18),
        "middle": (16, 26, 20),
        "ring": (18, 28, 20),
        "pinky": (20, 28, 18),
    }
    hand_name = f"hand_{side}"
    for fname, angles in curls.items():
        parent_name = hand_name
        for idx, deg in enumerate(angles, start=1):
            bname = f"{fname}_0{idx}_{side}"
            rest_rel = rest[parent_name].inverted() @ rest[bname]
            # Local -X flexes fingers toward palmar (-Z) on both L and R hands
            q_flex = Quaternion(AXIS_X, -math.radians(deg))
            pose[bname] = pose[parent_name] @ rest_rel @ q_flex.to_matrix().to_4x4()
            parent_name = bname
    sign = 1.0 if side == "l" else -1.0
    thumb_specs = (
        (f"thumb_01_{side}", Quaternion(AXIS_X, -math.radians(12)) @ Quaternion(AXIS_Z, sign * math.radians(14))),
        (f"thumb_02_{side}", Quaternion(AXIS_X, -math.radians(14))),
        (f"thumb_03_{side}", Quaternion(AXIS_X, -math.radians(12))),
    )
    parent_name = hand_name
    for bname, q_rot in thumb_specs:
        rest_rel = rest[parent_name].inverted() @ rest[bname]
        pose[bname] = pose[parent_name] @ rest_rel @ q_rot.to_matrix().to_4x4()
        parent_name = bname


def setup_neck_headset(episode, hero, headset):
    """Parent headset directly to spine_03 for cuts 8A-8C, and drive it from a head-bone anchor
    via COPY_TRANSFORMS during cuts 1-7B so on-head framing stays exact."""
    bpy.context.view_layer.update()
    head_anchor = bpy.data.objects.new("EP00_Headset_HeadAnchor", None)
    episode.objects.link(head_anchor)
    head_anchor.parent = hero
    head_anchor.parent_type = "BONE"
    head_anchor.parent_bone = "head"
    hb = hero.data.bones["head"]
    head_anchor.matrix_parent_inverse = (Matrix.Translation(hb.tail_local) @ hb.matrix_local.to_3x3().to_4x4()).inverted()
    head_anchor.matrix_basis = Matrix.Identity(4)
    head_anchor.rotation_mode = "QUATERNION"

    # Create swivel pivots for L and R earcup assemblies so cups can open slightly on the collarbones.
    # Because AirPods Max child meshes store rest-armature coordinates with identity local transform,
    # setting part.matrix_parent_inverse = Translation(-sw_center) and part.matrix_basis = Identity
    # keeps them at exact 0.000 mm rest position when pivot rotation is 0, and rotates cleanly around sw_center!
    cup_pivots = {}
    for side_tag in ("L", "R"):
        swivel_obj = next(c for c in headset.children if c.name.endswith(f"AirPodsMax_Swivel_{side_tag}"))
        sw_pts = [swivel_obj.matrix_world @ Vector(co) for co in swivel_obj.bound_box]
        sw_center = sum(sw_pts, Vector()) / 8.0
        piv = bpy.data.objects.new(f"EP00_APM_CupPivot_{side_tag}", None)
        episode.objects.link(piv)
        piv.parent = headset
        piv.matrix_parent_inverse = Matrix.Identity(4)
        piv.location = sw_center
        piv.rotation_mode = "XYZ"
        piv.rotation_euler = (0.0, 0.0, 0.0)
        cup_parts = [c for c in list(headset.children)
                     if c.name.endswith((f"Cup_{side_tag}", f"Cushion_{side_tag}", f"Swivel_{side_tag}", f"MicSlot_{side_tag}"))
                     or (side_tag == "R" and c.name.endswith(("DigitalCrown", "NoiseButton")))]
        for part in cup_parts:
            part.parent = piv
            part.matrix_parent_inverse = Matrix.Translation(-sw_center)
            part.matrix_basis = Matrix.Identity(4)
        cup_pivots[side_tag] = piv

    bpy.context.view_layer.update()

    # Compute around-the-neck transform in hero rest space (relative to spine_03)
    cup_l = next(c for c in cup_pivots["L"].children if c.name.endswith("AirPodsMax_Cup_L"))
    ear_box = [cup_l.matrix_world @ Vector(corner) for corner in cup_l.bound_box]
    pivot = sum(ear_box, Vector()) / 8.0
    pivot.x = 0.0
    # Tilt headband back around X (-68 deg) with gentle real-world headband flex (1.08x width, 1.05x depth)
    # so canopy & rails rest cleanly on the back/sides of the neck and earcups lie open on the collarbones.
    neck_target = Vector((0.0, -0.165, 1.470))
    head_to_neck = (Matrix.Translation(neck_target)
                    @ Matrix.Rotation(-math.radians(68.0), 4, "X")
                    @ Matrix.Diagonal((1.08, 1.0, 1.05, 1.0))
                    @ Matrix.Translation(-pivot))

    # Re-parent headset directly to spine_03 (upper chest / neck base)
    headset.parent = hero
    headset.parent_type = "BONE"
    headset.parent_bone = "spine_03"
    sb = hero.data.bones["spine_03"]
    headset.matrix_parent_inverse = (Matrix.Translation(sb.tail_local) @ sb.matrix_local.to_3x3().to_4x4()).inverted()
    headset.rotation_mode = "QUATERNION"
    headset.location, headset.rotation_quaternion, headset.scale = head_to_neck.decompose()

    con = headset.constraints.new("COPY_TRANSFORMS")
    con.name = "EP00_OnHead"
    con.target = head_anchor
    for frame, inf in ((1, 1.0), (288, 1.0), (289, 0.0), (531, 0.0)):
        con.influence = inf
        con.keyframe_insert("influence", frame=frame)

    # Swivel cups open around the stem axis when worn around the neck so cushions lie flush
    # against the collarbones with zero overlap and zero floating gap.
    for side_tag, sign in (("L", 1.0), ("R", -1.0)):
        piv = cup_pivots[side_tag]
        for frame, rot_xyz in (
            (1, (0.0, 0.0, 0.0)),
            (288, (0.0, 0.0, 0.0)),
            (289, (0.0, sign * math.radians(-5.0), sign * math.radians(-40.0))),
            (531, (0.0, sign * math.radians(-5.0), sign * math.radians(-40.0))),
        ):
            piv.rotation_euler = rot_xyz
            piv.keyframe_insert("rotation_euler", frame=frame)

    return head_anchor, cup_pivots, cup_l


def add_camera(collection, shot, first, keys):
    data = bpy.data.cameras.new("EP00 " + shot)
    ob = bpy.data.objects.new(data.name, data)
    collection.objects.link(ob)
    data.clip_start = .025
    data.sensor_fit = "VERTICAL"
    data.sensor_height = 36
    for frame, loc, aim, focal in keys:
        ob.location = loc
        W.look_at(ob, aim)
        ob.keyframe_insert("location", frame=frame)
        ob.keyframe_insert("rotation_euler", frame=frame)
        data.lens = focal
        data.keyframe_insert("lens", frame=frame)
    marker = SCENE.timeline_markers.new(shot, frame=first)
    marker.camera = ob
    return ob


def build():
    bar = SCENE.objects["P_barbell"]
    seated_bar = bar.location.copy()
    # Seat the 30 mm shaft between the measured back liner and front lip.
    seated_bar.y -= .036
    seated_bar.z -= .004
    rack_y = seated_bar.y - .09
    ready_y = rack_y - .63
    floor_z = floor_at(seated_bar.x, ready_y)
    platform_z = floor_at(seated_bar.x, rack_y)
    info_z = floor_at(-5.88, -4.86)
    desk = SCENE.objects["Desk low top"]
    desk_top = max((desk.matrix_world @ Vector(p)).z for p in desk.bound_box)
    speaker = SCENE.objects["Dgym_ceiling_SpeakerGrilles"]
    grille = [speaker.matrix_world @ v.co for v in speaker.data.vertices
              if abs(v.co.x - 3.3) < .15 and abs(v.co.y - 4.0) < .15]
    speaker_center = sum(grille, Vector()) / len(grille)
    print("BLOCKING", tuple(seated_bar), desk_top, tuple(speaker_center))

    episode = W.coll("EP00")
    cameras = W.coll("EP00 Cameras", episode)
    for name in ("Extra_red", "Extra_yellow"):
        actor = SCENE.objects[name]
        for child in actor.children_recursive:
            bpy.data.objects.remove(child, do_unlink=True)
        bpy.data.objects.remove(actor, do_unlink=True)

    with bpy.data.libraries.load(str(PROMO / "models/hero_rookie.blend"), link=False) as (source, cast):
        cast.objects = source.objects
    for obj in cast.objects:
        W.link(obj, episode)
    hero = next(obj for obj in cast.objects if obj.type == "ARMATURE")
    body = next(obj for obj in cast.objects if obj.name == "Hero_Rookie_Body")
    hero.name = "EP00 Aqua"
    body.name = "EP00 Aqua_Body"
    hero.animation_data_clear()
    for modifier in body.modifiers:
        if modifier.type == "ARMATURE":
            modifier.use_deform_preserve_volume = True
    W.rest(hero)
    bpy.context.view_layer.update()
    hero_sole = min(v.z for v in evaluate_vertices(body))
    rest, high, low, source_bar, source_grips, grip_offsets = load_squat(hero)
    gear = hero_gear.get_gear_roots(hero)
    assert gear["cap"] and gear["headset"]
    headset = gear["headset"]
    head_anchor, cup_pivots, cup = setup_neck_headset(episode, hero, headset)

    cast = W._append_objects(str(PROMO / "models/extra_female.blend"),
                            {"Extra_female", "Extra_female_Body", "Extra_female_Hair"})
    for obj in cast:
        W.link(obj, episode)
    clerk = next(obj for obj in cast if obj.type == "ARMATURE")
    clerk_body = next(obj for obj in cast if obj.name == "Extra_female_Body")
    for modifier in clerk_body.modifiers:
        if modifier.type == "ARMATURE":
            modifier.use_deform_preserve_volume = True
    clerk.animation_data_clear()
    clerk.name = "EP00 Clerk"
    repair_clerk_rig(clerk, hero)
    clerk.location = (-5.63, -6.345, info_z)
    clerk.rotation_euler.z = math.pi
    bpy.context.view_layer.update()
    upholstery = W.mat("EP00 Clerk stool", (.042, .045, .051), rough=.75)
    W.cyl("EP00 Clerk stool base", .16, .032, upholstery, episode, (-5.63, -6.375, info_z+.016), seg=32)
    stool_col = W.cyl("EP00 Clerk stool column", .032, .48, upholstery, episode, (-5.63, -6.375, info_z+.256), seg=24)
    seat = W.cyl("EP00 Clerk stool seat", .17, .057, upholstery, episode, (-5.63, -6.375, info_z+.495), seg=40)

    stand = library_pose(hero, "stand")
    clerk_rest = {b.name: b.matrix_local.copy() for b in clerk.data.bones}
    clerk_stand = library_pose(clerk, "stand")
    chair_drop = Vector((0, .008, -.275))
    clerk_wrist_rotations = {side: clerk_hand_rotation(clerk_rest, side) for side in "lr"}

    stats = {"grip_mm": [], "foot_target_error_mm": [], "shaft_torso_signed_clearance_mm": [],
             "rack_floor_sole_mm": [], "counter_floor_sole_mm": [],
             "contact_frames": []}
    for f in range(1, 532):
        if f < 289:
            yaw = math.pi
            reach = ramp(f, 1, 9)
            duck = .29 * (ramp(f, 1, 6) - ramp(f, 17, 29))
            approach = ramp(f, 7, 24)
            retreat = ramp(f, 66, 104)
            return_to_rack = ramp(f, 265, 283)
            unrack = ramp(f, 60, 67) - ramp(f, 283, 288)
            breathing = .0045 * math.sin((f - 109) * .21) * (ramp(f, 109, 117) - ramp(f, 147, 156))
            brace = (ramp(f, 157, 179) - ramp(f, 266, 272))
            strict_hold = ramp(f, 216, 224) - ramp(f, 264, 272)
            y = rack_y - .460 * (1 - approach) - .63 * (retreat - return_to_rack)
            z_sway = .003 * (math.sin(math.pi * ramp(f, 67, 88)) +
                             math.sin(math.pi * ramp(f, 79, 104)))
            root = Vector((seated_bar.x, y, floor_z))
            bar.location = (seated_bar.x, seated_bar.y - .63 * (retreat - return_to_rack),
                            seated_bar.z + .064 * unrack)
            top_mix = .86 * (1 - unrack) + .14 * unrack
            pose = blend_poses(hero, rest, high, low, top_mix)
            delta = Vector((0, 0, seated_bar.z - source_bar.z + .044 * unrack
                            + breathing + .012 * brace + z_sway - duck - floor_z))
            pose = translate_pose(pose, delta)
            pitch_subtree(hero, pose, "spine_02", .17 * (duck / .275) - .045 * brace)
            # Tuck the whole body rigidly into the bar (zero pelvis->spine stretch).
            back_fit = approach * (1 - duck / .29)
            tuck = Vector((0, (.019 - .009 * brace - .008 * unrack) * back_fit,
                           (.027 - .006 * unrack - .011 * brace) * back_fit))
            pose = translate_pose(pose, tuck)
            pitch_subtree(hero, pose, "head", .068 * brace + .026 * strict_hold
                          - .065 * (ramp(f, 217, 220) - ramp(f, 220, 226)))
            rotate_subtree(hero, pose, "head",
                           -.055 * (ramp(f, 217, 223) - ramp(f, 264, 272)), "Z")
            ankles = {}
            for side_name in "lr":
                foot = feet_on_rack(f, side_name, seated_bar.x, rack_y, ready_y, floor_z, platform_z)
                foot.z += rest[f"foot_{side_name}"].translation.z - hero_sole
                ankles[side_name] = YAW_RACK @ (foot - root)
            lower = 0.
            for side_name, ankle in ankles.items():
                thigh, calf, foot = [rest[f"{part}_{side_name}"].translation for part in ("thigh", "calf", "foot")]
                reach_max = (calf - thigh).length + (foot - calf).length - .0002
                offset = pose[f"thigh_{side_name}"].translation - ankle
                max_z = math.sqrt(max(0., reach_max**2 - offset.x**2 - offset.y**2))
                lower = max(lower, offset.z - max_z)
            if lower > 0.0:
                pose = translate_pose(pose, -AXIS_Z * lower)
            for s, source_grip, grip_offset in zip("lr", source_grips, grip_offsets):
                anchor = YAW_RACK @ (bar.location - root) + (source_grip - source_bar)
                q = high[f"hand_{s}"].to_quaternion()
                desired = anchor - q @ grip_offset
                desired = (stand[f"hand_{s}"].translation + delta).lerp(desired, reach)
                stand_pole = stand[f"lowerarm_{s}"].translation + delta + Vector((0.0, 0.14, 0.0))
                squat_pole = high[f"lowerarm_{s}"].translation + delta + tuck
                arm_pole = stand_pole.lerp(squat_pole, reach)
                q_hand = stand[f"hand_{s}"].to_quaternion().slerp(q, reach)
                arm_error = solve_limb(hero, pose, rest, [f"{p}_{s}" for p in ("upperarm", "lowerarm", "hand")],
                                       desired, arm_pole, q_hand, twist_share=0.45)
                if f >= 9:
                    stats["grip_mm"].append(arm_error * 1000)
                ankle = ankles[s]
                qfoot = Quaternion(AXIS_Z, .10 if s == "l" else -.10) @ rest[f"foot_{s}"].to_quaternion()
                stats["foot_target_error_mm"].append(1000 * fit_leg(hero, pose, rest, s, ankle, qfoot))
        else:
            yaw = 0.
            step = ramp(f, 289, 309)
            talk_env = ramp(f, 298, 314) - ramp(f, 368, 384)
            talk_wave = math.sin((f - 302) * .24)
            talk_wave2 = math.sin((f - 302) * .13)
            hesitate = (ramp(f, 293, 303) - ramp(f, 315, 333))
            breath = (ramp(f, 327, 346) - ramp(f, 353, 365))
            sink = ramp(f, 472, 496)
            root = Vector((-5.89, -4.51 - .34 * step, info_z))
            bar.location = seated_bar
            pose = translate_pose(stand, Vector((0, 0, -.012 - .030 * sink)))
            pitch_subtree(hero, pose, "spine_02", .055 * talk_env + .090 * sink)
            pitch_subtree(hero, pose, "spine_03", .085 * talk_env + .030 * breath + .080 * sink)
            pitch_subtree(hero, pose, "head",
                          .10 * hesitate - .040 * talk_env + .025 * talk_env * talk_wave2 + .21 * sink)
            rotate_subtree(hero, pose, "head", .11 * talk_env, "Z")
            rotate_subtree(hero, pose, "head", .065 * talk_env + .055 * sink, "Y")
            for s, sign in zip("lr", (1, -1)):
                wrist = pose[f"hand_{s}"].translation.copy()
                if s == "r":
                    wrist.x = .205 * sign - .035 * talk_env + .018 * talk_env * talk_wave2
                    wrist.y -= .23 * talk_env + .026 * talk_env * talk_wave2 + .020 * sink
                    wrist.z += .22 * talk_env + .034 * talk_env * talk_wave - .020 * sink
                else:
                    wrist.x = .205 * sign + .015 * sink
                    wrist.y -= .035 * talk_env + .020 * sink
                    wrist.z += .030 * breath - .020 * sink
                pole = Vector((sign * .25, .04, .98))
                solve_limb(hero, pose, rest, [f"{p}_{s}" for p in ("upperarm", "lowerarm", "hand")],
                           wrist, pole, end_rotation=None, twist_share=0.0)
                start = (root.x + sign*.137, -4.49 - (.12 if s == "l" else 0), info_z)
                finish = (root.x + sign*.137, -4.84 - (.045 if s == "r" else 0), info_z)
                foot = swing(f, *((289, 300) if s == "r" else (298, 310)), start, finish, .07)
                foot.z += rest[f"foot_{s}"].translation.z - hero_sole
                stats["foot_target_error_mm"].append(1000 * fit_leg(hero, pose, rest, s, foot - root,
                                                       rest[f"foot_{s}"].to_quaternion()))

        hero.location = root
        hero.rotation_euler.z = yaw
        hero.keyframe_insert("location", frame=f)
        hero.keyframe_insert("rotation_euler", frame=f)
        bar.keyframe_insert("location", frame=f)
        write_pose(hero, pose, f)

        if f < 289:
            micro = .0012 * math.sin(f * 1.34) * (ramp(f, 119, 125) - ramp(f, 211, 217))
            head_anchor.location = Vector((micro, 0.0, 0.0))
            head_anchor.rotation_quaternion = Quaternion()
            head_anchor.keyframe_insert("location", frame=f)
            head_anchor.keyframe_insert("rotation_quaternion", frame=f)

        if f >= 289 or f == 1:
            clerk_pose = translate_pose(clerk_stand, chair_drop)
            pitch_subtree(clerk, clerk_pose, "spine_02", math.radians(4.0))
            glance = ramp(f, 394, 404) - ramp(f, 434, 442)
            typing = (1.0 - glance) if f >= 289 else 0.0
            pitch_subtree(clerk, clerk_pose, "head",
                          .16 - .24 * glance + .012 * typing * math.sin(f * .18))
            rotate_subtree(clerk, clerk_pose, "head", .30 * glance, "Z")
            # Keyboard keys sit at world X in [-5.805, -5.455], Y in [-5.918, -5.803], Z = 0.7785.
            # With clerk at (-5.63, -6.345, info_z) facing +Y (rot_z = pi),
            # local (-Y) = world (+Y) - (-6.345), so keyboard near edge Y=-5.92 -> local Y=-0.425,
            # keyboard center Y=-5.86 -> local Y=-0.485.
            wrist_z = desk_top - info_z + .0635
            for s, sign in zip("lr", (1, -1)):
                ankle = Vector((sign * .13, -.140, .083))
                fit_leg(clerk, clerk_pose, clerk_rest, s, ankle, clerk_rest[f"foot_{s}"].to_quaternion())
                # Upper arm hangs naturally near ribs, elbow bent ~92-100 deg right at desk level,
                # forearm nearly level onto the keyboard, curled fingertips resting cleanly on keys.
                phase = 0.0 if s == "l" else 2.5
                tap_z = .013 * typing * max(0.0, math.sin(f * .95 + phase))
                tap_x = .018 * typing * math.sin(f * .33 + phase)
                lift_r = .024 * glance if s == "r" else 0.0
                target = Vector((sign * .095 + tap_x, -.400, wrist_z + tap_z + lift_r))
                pole = Vector((sign * .215, .020, .775))
                solve_limb(clerk, clerk_pose, clerk_rest,
                           [f"{p}_{s}" for p in ("upperarm", "lowerarm", "hand")],
                           target, pole, clerk_wrist_rotations[s], twist_share=0.58)
                curl_clerk_fingers(clerk, clerk_pose, clerk_rest, s)
            write_pose(clerk, clerk_pose, f)

    SCENE.frame_set(289)
    cushion_height = .057
    contact = min(v.z for v in evaluate_vertices(clerk_body)
                  if .38 < v.z < .75 and math.hypot(v.x-seat.location.x, v.y-seat.location.y) < .15)
    seat.location.z = contact - cushion_height / 2 + .001
    col_h = max(.10, (seat.location.z - cushion_height / 2) - (info_z + .016))
    stool_col.scale.z = col_h / .48
    stool_col.location.z = info_z + .016 + col_h / 2

    # Camera placements use the measured bar, desk and grille as anchors.
    x, ry, py, bz = seated_bar.x, seated_bar.y, ready_y, seated_bar.z
    side = (x - 2.19, ry + 1.16, 1.36)
    SCENE.frame_set(156)
    ear = sum((cup.matrix_world @ Vector(corner) for corner in cup.bound_box), Vector()) / 8
    macro_start = (ear + Vector((-.276, .063, .03)), ear + Vector((0, -.008, -.010)), 85)
    macro_end = (ear + Vector((-.433, .389, .061)), ear + Vector((.066, .036, -.024)), 85)
    light = bpy.data.lights.new("EP00 Grille fill", "AREA")
    light.energy = 48
    light.size = .45
    fill = bpy.data.objects.new(light.name, light)
    episode.objects.link(fill)
    fill.location = speaker_center + Vector((.30, -.35, -.65))
    W.look_at(fill, speaker_center)
    for frame, power in ((252, 0), (253, 48), (264, 48), (265, 0)):
        light.energy = power
        light.keyframe_insert("energy", frame=frame)
    camera_keys = {
        "1": [(1, (x, ry+1.97, .76), (x, ry-.22, 1.13), 28),
              (30, (x, ry+1.31, .86), (x, ry-.03, 1.25), 28)],
        "2": [(31, (x+1.58, ry-.57, bz+.15), (x+.75, ry, bz), 50)],
        "3": [(61, side, (x, rack_y, 1.07), 35), (108, side, (x, py, 1.07), 35)],
        "4": [(109, *macro_start),
              (156, *macro_end)],
        "5A": [(157, (x, py+1.96, .83), (x, py+.02, 1.415), 50),
               (192, (x, py+1.66, .88), (x, py+.02, 1.435), 50)],
        "5B": [(193, (x, py+1.66, 1.575), (x, py+.02, 1.54), 85),
               (204, (x, py+1.66, 1.575), (x, py+.02, 1.54), 85),
               (205, (x, py+1.66, 1.575), (x, py+.02, 1.54), 102)],
        "6": [(217, *macro_end),
              (219, macro_end[0], macro_end[1], 80),
              (224, macro_end[0], macro_end[1], 84)],
        "7A": [(253, (speaker_center.x-.13, speaker_center.y-.50, 2.78), speaker_center, 35)],
        "7B": [(265, side, (x, py, 1.07), 35), (285, side, (x, rack_y, 1.07), 35)],
        "8A": [(289, (-3.15, -3.12, 1.50), (-5.88, -5.52, 1.18), 50),
               (387, (-3.15, -3.12, 1.50), (-5.88, -5.52, 1.21), 56)],
        "8B": [(388, (-4.46, -5.17, 1.52), (-5.63, -6.13, .97), 50),
               (432, (-4.46, -5.17, 1.52), (-5.63, -6.13, .98), 52),
               (442, (-4.46, -5.17, 1.52), (-5.63, -6.13, .99), 60),
               (471, (-4.46, -5.17, 1.52), (-5.63, -6.13, .99), 62)],
        "8C": [(472, (-5.62, -6.16, 1.54), (-5.89, -4.87, 1.515), 50),
               (531, (-5.62, -6.16, 1.54), (-5.89, -4.87, 1.485), 68)],
    }
    for marker in list(SCENE.timeline_markers):
        SCENE.timeline_markers.remove(marker)
    for shot, first, _, _ in CUTS:
        add_camera(cameras, shot, first, camera_keys[shot])

    for obj in (hero, clerk, bar, head_anchor):
        W.set_interp(obj, "LINEAR")
    for obj in (headset, *cup_pivots.values()):
        W.set_interp(obj, "CONSTANT")
    # Stop the preview's expensive effects while keeping the authored gym lighting.
    SCENE.render.engine = "BLENDER_EEVEE"
    SCENE.render.fps = 24
    SCENE.render.fps_base = 1
    SCENE.render.resolution_x = 1080
    SCENE.render.resolution_y = 1920
    SCENE.render.resolution_percentage = 50
    SCENE.render.use_compositing = False
    SCENE.render.use_sequencer = False
    SCENE.render.use_motion_blur = False
    SCENE.eevee.taa_render_samples = 2
    SCENE.eevee.use_raytracing = False
    SCENE.eevee.shadow_ray_count = 1
    SCENE.eevee.use_volumetric_shadows = False
    SCENE.eevee.volumetric_samples = 8
    SCENE.frame_start, SCENE.frame_end = 1, 531
    check_contacts(hero, body, bar, stats, grip_offsets, floor_z, info_z)
    retime_brace(SCENE)
    SCENE.frame_end += HOLD_ADDED
    SCENE.frame_set(1)
    output = PROMO / "scenes/reels/ep00.blend"
    bpy.context.preferences.filepaths.save_version = 0
    bpy.ops.wm.save_as_mainfile(filepath=str(output), compress=True)


def check_contacts(hero, body, bar, stats, offsets, rack_floor, info_floor):
    # World-space checks use the evaluated mesh and joint transforms, not the target keys.
    feet_groups = {g.index for g in body.vertex_groups if g.name.startswith(("foot_", "ball_"))}
    torso_groups = {g.index for g in body.vertex_groups if g.name.startswith(("spine_", "neck_", "head", "clavicle_"))}
    feet = [v.index for v in body.data.vertices if any(g.group in feet_groups and g.weight > .5 for g in v.groups)]
    torso = [v.index for v in body.data.vertices if any(g.group in torso_groups and g.weight > .5 for g in v.groups)]
    for f in [1, 7, 9, 13, 20, 30, 61, 67, 79, 89, 104, 121, 157, 179, 205, 217,
              244, 265, 272, 277, 283, 288, 289, 298, 319, 371, 388, 440, 472, 489, 531]:
        SCENE.frame_set(f)
        vertices = evaluate_vertices(body)
        bar_pos = bar.matrix_world.translation
        ground = info_floor if f >= 289 else rack_floor
        sole = (min(vertices[i].z for i in feet) - ground) * 1000
        if f < 289:
            clear = min(math.hypot(vertices[i].y - bar_pos.y, vertices[i].z - bar_pos.z)
                        for i in torso) * 1000 - 15
            grip = []
            for s, p in zip("lr", offsets):
                point = hero.matrix_world @ hero.pose.bones[f"hand_{s}"].matrix @ p
                grip.append(round(math.hypot(point.y - bar_pos.y, point.z - bar_pos.z) * 1000, 2))
            stats["shaft_torso_signed_clearance_mm"].append(clear)
            stats["rack_floor_sole_mm"].append(sole)
            stats["contact_frames"].append([f, round(sole, 2), round(clear, 2), grip])
        else:
            stats["counter_floor_sole_mm"].append(sole)
            stats["contact_frames"].append([f, round(sole, 2)])
    for name, values in stats.items():
        print("CONTACT", name, values if name == "contact_frames" else
              ([round(min(values), 3), round(max(values), 3)] if values else None))


if __name__ == "__main__":
    build()
