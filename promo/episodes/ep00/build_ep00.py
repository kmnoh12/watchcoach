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
    ("6", 217, 252, 4), ("7A", 253, 264, 12), ("7B", 265, 288, 1),
    ("8A", 289, 387, 2), ("8B", 388, 471, 2), ("8C", 472, 531, 4),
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


def pitch(pose, names, angle):
    pivot = pose[names[0]].translation
    turn = Matrix.Translation(pivot) @ Matrix.Rotation(angle, 4, "X") @ Matrix.Translation(-pivot)
    for name in names:
        pose[name] = turn @ pose[name]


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
        pb.location, q, _ = local.decompose()
        pb.rotation_mode = "QUATERNION"
        q.make_compatible(pb.rotation_quaternion)
        pb.rotation_quaternion = q
        pb.keyframe_insert("location", frame=frame, group=bone.name)
        pb.keyframe_insert("rotation_quaternion", frame=frame, group=bone.name)


def move_bone(old, head, direction):
    previous_direction = old.to_3x3() @ Vector((0, 1, 0))
    q = previous_direction.rotation_difference(direction) @ old.to_quaternion()
    return matrix(q, head)


def solve_limb(pose, rest, names, endpoint, pole, end_rotation=None):
    upper, lower, end = names
    start = pose[upper].translation
    vector = endpoint - start
    along = vector.normalized()
    a = (rest[lower].translation - rest[upper].translation).length
    b = (rest[end].translation - rest[lower].translation).length
    reach = min(vector.length, a + b - .0001)
    center = (a*a - b*b + reach*reach) / (2 * reach)
    elbow_direction = pole - start
    perpendicular = (elbow_direction - along * elbow_direction.dot(along)).normalized()
    joint = start + along * center + perpendicular * math.sqrt(max(0, a*a - center*center))
    finish = start + along * reach
    pose[upper] = move_bone(pose[upper], start, joint - start)
    pose[lower] = move_bone(pose[lower], joint, finish - joint)
    old_end = pose[end]
    pose[end] = matrix(end_rotation or old_end.to_quaternion(), finish)
    transform = pose[end] @ old_end.inverted()
    for name in pose:
        if name.endswith(end[-2:]) and ((end.startswith("foot") and name.startswith("ball_"))
                                        or (end.startswith("hand") and name.startswith(FINGERS))):
            pose[name] = transform @ pose[name]
    return (finish - endpoint).length


def library_pose(arm, pose_name):
    data = W.pose_lib()["poses"][pose_name]["bones"]
    pose = {}
    for bone in parent_order(arm):
        location, quat = data.get(bone.name, ((0, 0, 0), (1, 0, 0, 0)))
        local = matrix(Quaternion(quat), Vector(location))
        if bone.parent:
            local = pose[bone.parent.name] @ bone.parent.matrix_local.inverted() @ bone.matrix_local @ local
        else:
            local = bone.matrix_local @ local
        pose[bone.name] = local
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
        return {name: Matrix(palette[i]) @ rest[name] for i, name in enumerate(names)}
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


def fit_leg(pose, rest, side, ankle, rotation):
    hip = pose[f"thigh_{side}"].translation
    pole = hip + Vector((.09 if side == "l" else -.09, -1., 0))
    return solve_limb(pose, rest, [f"{p}_{side}" for p in ("thigh", "calf", "foot")],
                      ankle, pole, rotation)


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


def enable_world_space_pose(arm):
    # Imported rigs use connected edit bones. EP00 keys solved joint
    # positions in each chain, so Blender must honor local translations.
    view = bpy.context.view_layer
    previous = view.objects.active
    view.objects.active = arm
    with bpy.context.temp_override(object=arm, active_object=arm):
        bpy.ops.object.mode_set(mode="EDIT")
        for bone in arm.data.edit_bones:
            bone.use_connect = False
        bpy.ops.object.mode_set(mode="OBJECT")
    view.objects.active = previous


def clerk_hand_rotation(rest, side):
    wrist = rest[f"hand_{side}"]
    middle = rest[f"middle_02_{side}"].translation - wrist.translation
    cross_palm = rest[f"index_01_{side}"].translation - rest[f"pinky_01_{side}"].translation
    aim = Vector((0, -1, .035)).normalized()
    turn = middle.rotation_difference(aim)
    current = turn @ cross_palm
    current = (current - aim * current.dot(aim)).normalized()
    desired = Vector((-1 if side == "l" else 1, 0, 0))
    angle = math.atan2(aim.dot(current.cross(desired)), current.dot(desired))
    return Quaternion(aim, angle) @ turn @ wrist.to_quaternion()


def clerk_arm(pose, rest, side, target, pole, wrist_rotation):
    upper, lower, hand = [f"{part}_{side}" for part in ("upperarm", "lowerarm", "hand")]
    solve_limb(pose, rest, (upper, lower, hand), target, pole, wrist_rotation)
    rest_upper = rest[lower].translation - rest[upper].translation
    rest_lower = rest[hand].translation - rest[lower].translation
    posed_upper = pose[lower].translation - pose[upper].translation
    posed_lower = pose[hand].translation - pose[lower].translation
    rest_plane = rest_upper.cross(rest_lower).normalized()
    posed_plane = posed_upper.cross(posed_lower).normalized()

    def hinge_frame(direction, normal):
        along = direction.normalized()
        return Matrix((along.cross(normal), along, normal)).transposed()

    for bone, initial, bent in ((upper, rest_upper, posed_upper), (lower, rest_lower, posed_lower)):
        swing = (hinge_frame(bent, posed_plane) @ hinge_frame(initial, rest_plane).transposed()).to_quaternion()
        if bone == lower:
            # Share the palm's twist with the forearm without twisting the elbow.
            palm = wrist_rotation @ rest[hand].to_quaternion().inverted()
            aim = (palm @ initial).rotation_difference(bent) @ palm
            swing = swing.slerp(aim, .38)
        pose[bone] = matrix(swing @ rest[bone].to_quaternion(), pose[bone].translation)


def smooth_clerk_joints(body, rest):
    # Soften only the two joints on each arm on the episode copy. The fingers
    # and the desk contact points stay outside the falloff.
    arm_groups = {group.index for group in body.vertex_groups
                  if group.name.startswith(("upperarm_", "lowerarm_", "hand_"))}
    weights = body.vertex_groups.new(name="EP00 Arm joints")
    joints = [rest[f"{name}_{side}"].translation for side in "lr" for name in ("lowerarm", "hand")]
    for vertex in body.data.vertices:
        influence = sum(group.weight for group in vertex.groups if group.group in arm_groups)
        distance = min((vertex.co - joint).length for joint in joints)
        weight = influence * (1 - ramp(distance, .042, .095))
        if weight > 0:
            weights.add([vertex.index], weight, "REPLACE")
    smooth = body.modifiers.new("EP00 Clerk joint smoothing", "SMOOTH")
    smooth.vertex_group = weights.name
    smooth.factor = .75
    smooth.iterations = 5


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
    enable_world_space_pose(hero)
    W.rest(hero)
    bpy.context.view_layer.update()
    hero_sole = min(v.z for v in evaluate_vertices(body))
    rest, high, low, source_bar, source_grips, grip_offsets = load_squat(hero)
    gear = hero_gear.get_gear_roots(hero)
    assert gear["cap"] and gear["headset"]
    headset = gear["headset"]
    cup = next(obj for obj in headset.children if obj.name.endswith("AirPodsMax_Cup_L"))
    headset.rotation_mode = "QUATERNION"
    ear_box = [cup.matrix_world @ Vector(corner) for corner in cup.bound_box]
    pivot = sum(ear_box, Vector()) / 8
    pivot.x = 0.
    neck = Vector((0, -.277, 1.405))
    head_to_neck = Matrix.Translation(neck) @ Matrix.Rotation(-math.radians(76), 4, "X") @ Matrix.Translation(-pivot)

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
    enable_world_space_pose(clerk)
    clerk.location = (-5.63, -6.405, info_z)
    clerk.rotation_euler.z = math.pi
    bpy.context.view_layer.update()
    upholstery = W.mat("EP00 Clerk stool", (.042, .045, .051), rough=.75)
    W.cyl("EP00 Clerk stool base", .16, .032, upholstery, episode, (-5.63, -6.435, info_z+.016), seg=32)
    W.cyl("EP00 Clerk stool column", .032, .406, upholstery, episode, (-5.63, -6.435, info_z+.22), seg=24)
    seat = W.cyl("EP00 Clerk stool seat", .17, .057, upholstery, episode, (-5.63, -6.435, info_z+.436), seg=40)

    stand = library_pose(hero, "stand")
    clerk_rest = {b.name: b.matrix_local.copy() for b in clerk.data.bones}
    clerk_stand = library_pose(clerk, "stand")
    chair_drop = Vector((0, .008, -.395))
    clerk_wrist_rotations = {side: clerk_hand_rotation(clerk_rest, side) for side in "lr"}
    smooth_clerk_joints(clerk_body, clerk_rest)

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
            pose = {n: high[n].lerp(low[n], top_mix) for n in rest}
            delta = Vector((0, 0, seated_bar.z - source_bar.z + .044 * unrack
                            + breathing + .012 * brace + z_sway - duck - floor_z))
            pose = {n: Matrix.Translation(delta) @ p for n, p in pose.items()}
            pitch(pose, ("spine_02", "spine_03", "neck_01", "head", "clavicle_l", "clavicle_r",
                         "upperarm_l", "upperarm_r"), .17 * (duck/.275) - .045 * brace)
            # Tuck the bar into the upper back. The forearms are solved after
            # this upper-body adjustment, using the shaft as their fixed anchor.
            back_fit = approach * (1 - duck / .29)
            tuck = Vector((0, (.019 - .009 * brace - .008 * unrack) * back_fit,
                           (.027 - .006 * unrack - .011 * brace) * back_fit))
            for name in pose:
                if not name.startswith(("pelvis", "thigh_", "calf_", "foot_", "ball_")):
                    pose[name] = Matrix.Translation(tuck) @ pose[name]
            pitch(pose, ("head",), .068 * brace + .026 * strict_hold)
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
            for name in ("pelvis", "thigh_l", "thigh_r"):
                pose[name].translation -= AXIS_Z * lower
            for s, source_grip, grip_offset in zip("lr", source_grips, grip_offsets):
                anchor = YAW_RACK @ (bar.location - root) + (source_grip - source_bar)
                q = high[f"hand_{s}"].to_quaternion()
                desired = anchor - q @ grip_offset
                desired = (stand[f"hand_{s}"].translation + delta).lerp(desired, reach)
                arm_error = solve_limb(pose, rest, [f"{p}_{s}" for p in ("upperarm", "lowerarm", "hand")],
                                       desired, high[f"lowerarm_{s}"].translation + delta, q)
                if f >= 9:
                    stats["grip_mm"].append(arm_error * 1000)
                ankle = ankles[s]
                qfoot = Quaternion(AXIS_Z, .10 if s == "l" else -.10) @ rest[f"foot_{s}"].to_quaternion()
                stats["foot_target_error_mm"].append(1000 * fit_leg(pose, rest, s, ankle, qfoot))
        else:
            yaw = 0.
            step = ramp(f, 289, 309)
            ask = (ramp(f, 298, 321) - ramp(f, 355, 379))
            hesitate = (ramp(f, 293, 303) - ramp(f, 315, 333))
            breath = (ramp(f, 327, 346) - ramp(f, 353, 365))
            sink = ramp(f, 472, 489)
            root = Vector((-5.89, -4.51 - .34 * step, info_z))
            bar.location = seated_bar
            pose = {n: Matrix.Translation(Vector((0, 0, -.012 - .013 * sink))) @ p for n, p in stand.items()}
            pitch(pose, ("spine_03", "neck_01", "head", "clavicle_l", "clavicle_r",
                         "upperarm_l", "upperarm_r"), .09 * ask + .035 * breath)
            pitch(pose, ("head",), .10 * hesitate - .045 * ask + .079 * sink)
            for s, sign in zip("lr", (1, -1)):
                wrist = pose[f"hand_{s}"].translation.copy()
                wrist.x = .20 * sign + (.015 * breath if s == "r" else 0)
                wrist.y -= (.21 * ask if s == "r" else .024 * ask)
                wrist.z += (.22 * ask if s == "r" else .025 * breath)
                solve_limb(pose, rest, [f"{p}_{s}" for p in ("upperarm", "lowerarm", "hand")],
                           wrist, Vector((sign*.32, .09, .95)))
                start = (root.x + sign*.137, -4.49 - (.12 if s == "l" else 0), info_z)
                finish = (root.x + sign*.137, -4.84 - (.045 if s == "r" else 0), info_z)
                foot = swing(f, *((289, 300) if s == "r" else (298, 310)), start, finish, .07)
                foot.z += rest[f"foot_{s}"].translation.z - hero_sole
                stats["foot_target_error_mm"].append(1000 * fit_leg(pose, rest, s, foot - root,
                                                       rest[f"foot_{s}"].to_quaternion()))

        hero.location = root
        hero.rotation_euler.z = yaw
        hero.keyframe_insert("location", frame=f)
        hero.keyframe_insert("rotation_euler", frame=f)
        bar.keyframe_insert("location", frame=f)
        write_pose(hero, pose, f)

        if f >= 289:
            # One headset rig changes attachment at the smash cut. Its neck transform
            # is relative to the upper chest, while Blender keeps the same bone parent.
            chest_skin = pose["spine_03"] @ rest["spine_03"].inverted()
            head_skin = pose["head"] @ rest["head"].inverted()
            transform = head_skin.inverted() @ chest_skin @ head_to_neck
        else:
            micro = .0012 * math.sin(f * 1.34) * (ramp(f, 119, 125) - ramp(f, 211, 217))
            transform = Matrix.Translation(Vector((micro, 0, 0)))
        headset.location, headset.rotation_quaternion, _ = transform.decompose()
        headset.keyframe_insert("location", frame=f)
        headset.keyframe_insert("rotation_quaternion", frame=f)

        if f >= 289 or f == 1:
            clerk_pose = {n: Matrix.Translation(chair_drop) @ p for n, p in clerk_stand.items()}
            reply = ramp(f, 393, 407) - ramp(f, 414, 424)
            dismissal = ramp(f, 435, 446) - ramp(f, 452, 462)
            head = clerk_pose["head"]
            look_down = matrix(Quaternion(AXIS_X, .16 - .22 * reply + .10 * dismissal),
                               head.translation)
            clerk_pose["head"] = look_down @ Matrix.Translation(-head.translation) @ head
            for s, sign in zip("lr", (1, -1)):
                ankle = Vector((sign * .13, -.300, .083))
                fit_leg(clerk_pose, clerk_rest, s, ankle, clerk_rest[f"foot_{s}"].to_quaternion())
                # Separate targets over the staff side of the keyboard,
                # with the elbows below and outside the ribs.
                target = Vector((sign*.105, -.403, desk_top-info_z+.0471))
                clerk_arm(clerk_pose, clerk_rest, s, target, Vector((sign*.215, -.145, .675)),
                          clerk_wrist_rotations[s])
            write_pose(clerk, clerk_pose, f)

    SCENE.frame_set(289)
    cushion_height = .057
    contact = min(v.z for v in evaluate_vertices(clerk_body)
                  if .33 < v.z < .65 and math.hypot(v.x-seat.location.x, v.y-seat.location.y) < .15)
    seat.location.z = contact - cushion_height / 2 + .001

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
        "6": [(217, *macro_end)],
        "7A": [(253, (speaker_center.x-.13, speaker_center.y-.50, 2.78), speaker_center, 35)],
        "7B": [(265, side, (x, py, 1.07), 35), (285, side, (x, rack_y, 1.07), 35)],
        "8A": [(289, (-3.15, -3.12, 1.50), (-5.88, -5.52, 1.18), 50)],
        "8B": [(388, (-4.46, -5.17, 1.52), (-5.63, -6.13, .97), 50)],
        "8C": [(472, (-5.62, -6.16, 1.54), (-5.89, -4.87, 1.515), 50)],
    }
    for marker in list(SCENE.timeline_markers):
        SCENE.timeline_markers.remove(marker)
    for shot, first, _, _ in CUTS:
        add_camera(cameras, shot, first, camera_keys[shot])

    for obj in (hero, clerk, bar, headset):
        W.set_interp(obj, "LINEAR")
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
