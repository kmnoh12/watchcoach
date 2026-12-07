"""Apply the agreed EP02 shot and rig changes to the v4 scene, without rendering."""
import argparse
import math
import sys
from pathlib import Path

import bpy
from bpy_extras.anim_utils import action_get_channelbag_for_slot
from mathutils import Matrix, Quaternion, Vector

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[1] / "tools"))
from cast_rig import body_for, set_limb_target
from render_ep02 import APP_REVEAL, BASE_CUTS, DIALOGUE_SHIFT

Z = Vector((0, 0, 1))
RIGHT = Vector((1, 0, 0))
FRONT = Vector((0, -1, 0))
SCREENS = HERE / "screens"


def curves(owner):
    animation = owner.animation_data
    if animation and animation.action:
        bag = action_get_channelbag_for_slot(animation.action, animation.action_slot)
        if bag:
            return list(bag.fcurves)
    return []


def shift_dialogue_actions(owner):
    for curve in curves(owner):
        for point in reversed(list(curve.keyframe_points)):
            if point.co.x >= 253:
                point.co.x += DIALOGUE_SHIFT
                point.handle_left.x += DIALOGUE_SHIFT
                point.handle_right.x += DIALOGUE_SHIFT
        curve.update()


def clear_keys(owner, first, last):
    for curve in curves(owner):
        for point in reversed(list(curve.keyframe_points)):
            if first <= point.co.x <= last:
                curve.keyframe_points.remove(point, fast=True)
        curve.update()


def world_bone(arm, name, tail=False):
    bone = arm.pose.bones[name]
    return arm.matrix_world @ (bone.tail if tail else bone.head)


def world_rotation(arm, name):
    return arm.matrix_world.to_quaternion() @ arm.pose.bones[name].matrix.to_quaternion()


def rotate_bone(arm, name, rotation):
    bone = arm.pose.bones[name]
    pose = (arm.matrix_world.to_quaternion().inverted() @ rotation).to_matrix().to_4x4()
    pose.translation = bone.head
    bone.matrix = pose
    bpy.context.view_layer.update()


def pose_sample(scene, arm, frame):
    scene.frame_set(frame)
    return {bone.name: bone.matrix_basis.copy() for bone in arm.pose.bones}


def restore_pose(arm, pose):
    for name, basis in pose.items():
        arm.pose.bones[name].matrix_basis = basis


def key_pose(arm, frame, names=None):
    for bone in arm.pose.bones if names is None else (arm.pose.bones[n] for n in names):
        bone.keyframe_insert("rotation_quaternion", frame=frame, group=bone.name)
        if bone.parent is None:
            bone.keyframe_insert("location", frame=frame, group=bone.name)


def root(arm, location, yaw, frame):
    arm.location = location
    arm.rotation_euler = (0, 0, yaw)
    arm.keyframe_insert("location", frame=frame)
    arm.keyframe_insert("rotation_euler", frame=frame)
    bpy.context.view_layer.update()


def blend(value):
    return value * value * (3 - 2 * value)


def ratio(frame, start, end):
    return max(0.0, min(1.0, (frame - start) / (end - start)))


def face(arm, name, target, amount):
    # Aim the existing pose's forward direction from the actor toward its focus.
    forward = arm.matrix_world.to_quaternion() @ FRONT
    desired = (Vector(target) - world_bone(arm, name)).normalized()
    turn = Quaternion().slerp(forward.rotation_difference(desired), amount)
    rotate_bone(arm, name, turn @ world_rotation(arm, name))


def constrain_hand(arm, side, target, pole):
    set_limb_target(arm, f"hand_{side}", arm.matrix_world @ Vector(target),
                    arm.matrix_world @ Vector(pole))


def wrist_pose(arm, watch, weight, focus):
    neutral = arm.matrix_world.inverted() @ world_bone(arm, "hand_l")
    target = neutral.lerp(Vector((0.13, -0.34, 1.30)), weight)
    constrain_hand(arm, "l", target, (0.45, -0.03, 1.06))
    if weight > 0:
        origin = watch.matrix_world.translation
        eye = world_bone(arm, "head").lerp(world_bone(arm, "head", True), 0.49)
        axis = (world_bone(arm, "hand_l") - world_bone(arm, "lowerarm_l")).normalized()
        normal = watch.matrix_world.to_quaternion() @ Z
        toward_eye = eye - origin
        old = (normal - axis * normal.dot(axis)).normalized()
        new = (toward_eye - axis * toward_eye.dot(axis)).normalized()
        twist = math.atan2(axis.dot(old.cross(new)), old.dot(new))
        forearm = world_rotation(arm, "lowerarm_l")
        rotate_bone(arm, "lowerarm_l", Quaternion(axis, twist * weight) @ forearm)
        face(arm, "head", watch.matrix_world.translation, 0.86 * weight)
    if focus and weight < 1:
        face(arm, "head", focus, 0.74 * (1 - weight))


def set_lines(owner, first, last):
    for curve in curves(owner):
        for point in curve.keyframe_points:
            if first <= point.co.x <= last:
                point.interpolation = "LINEAR"
        curve.update()


def feet_at(arm):
    return {side: (world_bone(arm, f"foot_{side}"), world_rotation(arm, f"foot_{side}"))
            for side in ("l", "r")}


def walk(scene, arm, neutral, start, direction, pivot_start, steps, final_pose=None):
    """Bake fixed-length legs against world-space plants and lifted swing trajectories."""
    direction = Vector(direction).normalized()
    yaw = math.atan2(direction.x, -direction.y)
    scene.frame_set(pivot_start - 1)
    plants = feet_at(arm)
    offsets = {side: position - Vector(start) for side, (position, _) in plants.items()}
    standard = {side: rotation for side, (_, rotation) in plants.items()}
    distance = 0.0
    first = pivot_start
    side_order = ("r", "l")
    last_frame = steps[-1][0]
    for index, (last, advance, turned_fraction) in enumerate(steps):
        side = side_order[index % 2]
        old, old_rotation = plants[side]
        previous = distance
        distance += advance
        end_yaw = yaw * turned_fraction
        end_q = Quaternion(Z, end_yaw)
        next_advance = steps[index + 1][1] if index + 1 < len(steps) else 0.0
        target = Vector(start) + direction * (distance + next_advance * .52) + end_q @ offsets[side]
        target.z = old.z
        swing_rotation = end_q @ standard[side]
        for frame in range(first, last + 1):
            scene.frame_set(frame)
            progress = (frame - first + 1) / (last - first + 1)
            foot_progress = blend(progress)
            walk_yaw = yaw * (steps[index - 1][2] if index else 0.0)
            walk_yaw += (end_yaw - walk_yaw) * foot_progress
            base = Vector(start) + direction * (previous + advance * progress)
            base.z -= .032 * min(1.0, (frame - pivot_start + 1) / 5)
            base.z += .012 * math.sin(math.pi * progress) ** 2
            if final_pose and last_frame - frame < 10:
                handover = blend(1 - (last_frame - frame) / 10)
                for name, basis in neutral.items():
                    arm.pose.bones[name].matrix_basis = basis.lerp(final_pose[name], handover)
            else:
                restore_pose(arm, neutral)
            root(arm, base, walk_yaw, frame)
            for leg in ("l", "r"):
                foot, rotation = plants[leg]
                if leg == side:
                    foot = old.lerp(target, foot_progress)
                    foot.z += (.062 if advance > 0 else .036) * math.sin(math.pi * progress) ** 1.3
                    rotation = old_rotation.slerp(swing_rotation, foot_progress)
                pole = world_bone(arm, f"thigh_{leg}") + Quaternion(Z, walk_yaw) @ FRONT
                error = set_limb_target(arm, f"foot_{leg}", foot, pole, rotation)
                if error > .001:
                    raise ValueError(f"Foot missed its plant by {error} m at frame {frame}")
            if not final_pose:
                stride = math.sin(math.pi * (index + progress))
                for suffix, sign in (("l", 1), ("r", -1)):
                    bone = f"upperarm_{suffix}"
                    rotation = Quaternion(Quaternion(Z, walk_yaw) @ RIGHT, sign * .15 * stride)
                    rotate_bone(arm, bone, rotation @ world_rotation(arm, bone))
            key_pose(arm, frame)
        plants[side] = (target, swing_rotation)
        first = last + 1
    set_lines(arm, pivot_start - 1, last_frame)


def key_camera(camera, frame, location, target, lens, up=None):
    camera.location = location
    direction = Vector(target) - Vector(location)
    if up is None:
        camera.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    else:
        back = -direction.normalized()
        right = Vector(up).cross(back).normalized()
        camera.rotation_euler = Matrix((right, back.cross(right), back)).transposed().to_euler()
    camera.data.lens = lens
    camera.keyframe_insert("location", frame=frame)
    camera.keyframe_insert("rotation_euler", frame=frame)
    camera.data.keyframe_insert("lens", frame=frame)


def aim_machine(camera, first, x, wide_offset, prop, end_offset, lens):
    camera.animation_data_clear()
    camera.data.animation_data_clear()
    wide = Vector((x + wide_offset, 3.48, 1.35))
    wide_target = Vector((x, 0.93, 0.81))
    close = Vector(prop) + Vector(end_offset)
    for frame in range(first, first + 34):
        t = blend(ratio(frame, first + 10, first + 18))
        key_camera(camera, frame, wide.lerp(close, t), wide_target.lerp(Vector(prop), t), 25 + (lens - 25) * t)


def object_with(prefix):
    return next(obj for obj in bpy.data.objects if obj.name.startswith(prefix))


def image_material(name, texture_path):
    image = bpy.data.images.load(str(texture_path), check_existing=True)
    if image.packed_file is None:
        image.pack()
    material = bpy.data.materials.new(name)
    material.use_nodes = True
    nodes = material.node_tree.nodes
    nodes.clear()
    tex = nodes.new("ShaderNodeTexImage")
    tex.image = image
    tex.extension = "EXTEND"
    emit = nodes.new("ShaderNodeEmission")
    out = nodes.new("ShaderNodeOutputMaterial")
    material.node_tree.links.new(tex.outputs["Color"], emit.inputs["Color"])
    material.node_tree.links.new(emit.outputs[0], out.inputs["Surface"])
    nodes.active = tex
    return material


def projected_uv(mesh, x_axis, y_axis):
    uv = mesh.uv_layers.active or mesh.uv_layers.new(name="Display UV")
    coords = [v.co for v in mesh.vertices]
    x0, x1 = min(v[x_axis] for v in coords), max(v[x_axis] for v in coords)
    y0, y1 = min(v[y_axis] for v in coords), max(v[y_axis] for v in coords)
    for loop in mesh.loops:
        co = coords[loop.vertex_index]
        x = (co[x_axis] - x0) / (x1 - x0)
        y = (co[y_axis] - y0) / (y1 - y0)
        uv.data[loop.index].uv = (x, y)


def visible_from(obj, frame, initially=False):
    for key, visible in ((1, initially), (frame, not initially)):
        for prop in ("hide_render", "hide_viewport"):
            setattr(obj, prop, not visible)
            obj.keyframe_insert(prop, frame=key)


def display_variant(display, name, png, frame, axes):
    copy = display.copy()
    copy.name = name
    copy.data = display.data.copy()
    display.users_collection[0].objects.link(copy)
    projected_uv(copy.data, *axes)
    copy.data.materials.clear()
    copy.data.materials.append(image_material(name, SCREENS / png))
    visible_from(display, frame, initially=True)
    visible_from(copy, frame)
    return copy


def hollow_cup(obj):
    old = obj.data
    mesh = bpy.data.meshes.new(f"{obj.name}_paper_shell")
    rings = ((.023, -.040), (.034, .042), (.032, .042), (.021, -.036))
    sides = 24
    points = [(r * math.cos(2 * math.pi * i / sides), r * math.sin(2 * math.pi * i / sides), z)
              for r, z in rings for i in range(sides)]
    faces = [tuple(reversed(range(sides)))]
    for ring in range(3):
        for i in range(sides):
            a, b = ring * sides + i, ring * sides + (i + 1) % sides
            faces.append((a, b, b + sides, a + sides))
    faces.append(tuple(range(3 * sides, 4 * sides)))
    mesh.from_pydata(points, [], faces)
    mesh.update()
    mesh.materials.append(old.materials[0])
    obj.data = mesh


def bone_anchor(collection, arm, bone, name, position):
    anchor = bpy.data.objects.new(name, None)
    collection.objects.link(anchor)
    anchor.parent = arm
    anchor.parent_type = "BONE"
    anchor.parent_bone = bone
    # Setting matrix_world keeps the offset relative to the evaluated bone tail.
    bpy.context.view_layer.update()
    anchor.matrix_world = Matrix.Translation(position)
    bpy.context.view_layer.update()
    return anchor


def follow_position(obj, anchor):
    obj.animation_data_clear()
    obj.parent = None
    obj.matrix_parent_inverse = Matrix.Identity(4)
    obj.location = anchor.matrix_world.translation
    obj.rotation_euler = (0, 0, 0)
    obj.scale = (1, 1, 1)
    link = obj.constraints.new("COPY_LOCATION")
    link.target = anchor


def grip_cup(scene, arm, cup, collection, starts, lasts, index):
    axes = ("clavicle_r", "upperarm_r", "lowerarm_r", "hand_r")
    frames = sorted(set(range(starts, lasts + 1, 4)) | {lasts, 389, 418, 448, 473})
    for frame in frames:
        scene.frame_set(frame)
        forward = arm.matrix_world.to_quaternion() @ FRONT
        side = arm.matrix_world.to_quaternion() @ RIGHT
        lift = .025 * math.sin((frame - 314) * .065 + index * 1.85)
        constrain_hand(arm, "r", (-.24, -.33, 1.13 + lift), (-.48, 0, 1.0))
        wrist = world_bone(arm, "hand_r")
        middle = world_bone(arm, "middle_01_r")
        top = world_bone(arm, "index_01_r") - world_bone(arm, "pinky_01_r")
        along = (middle - wrist).normalized()
        top = (top - along * along.dot(top)).normalized()
        old = Matrix((along.cross(top), along, top)).transposed().to_quaternion()
        aim = (forward + side * .14).normalized()
        new = Matrix((aim.cross(Z), aim, Z)).transposed().to_quaternion()
        rotate_bone(arm, "hand_r", new @ old.inverted() @ world_rotation(arm, "hand_r"))
        key_pose(arm, frame, axes)
        if frame == 418:
            middle = world_bone(arm, "middle_01_r")
            curl = world_bone(arm, "middle_02_r") - middle
            curl -= aim * curl.dot(aim) + Z * curl.dot(Z)
            point = middle + aim * .019 + curl.normalized() * .029 - Z * .011
            anchor = bone_anchor(collection, arm, "hand_r", f"EP02_CupGrip_{index}", point)
    set_lines(arm, starts, lasts)
    scene.frame_set(418)
    hollow_cup(cup)
    follow_position(cup, anchor)
    if index == 1:
        visible_from(cup, 551, initially=True)


def title_camera(collection):
    camera = bpy.data.cameras.new("EP02_15MinutesCamera")
    camera.type = "ORTHO"
    camera.sensor_fit = "VERTICAL"
    camera.ortho_scale = 16 / 9
    camera.clip_start, camera.clip_end = .1, 4
    view = bpy.data.objects.new(camera.name, camera)
    collection.objects.link(view)
    view.location = (0, 0, -11)
    mesh = bpy.data.meshes.new("EP02_15MinutesCard")
    mesh.from_pydata([(-.5, -8/9, -13), (.5, -8/9, -13), (.5, 8/9, -13), (-.5, 8/9, -13)],
                     [], [(0, 1, 2, 3)])
    projected_uv(mesh, 0, 1)
    mesh.materials.append(image_material("EP02_15MinutesCard", SCREENS / "time_jump.png"))
    card = bpy.data.objects.new(mesh.name, mesh)
    collection.objects.link(card)
    return view


def finish_blocking(scene):
    objects = bpy.data.objects
    aqua = objects["Aqua_Hero_Rookie"]
    gray = objects["Extra_gray"]
    watch = object_with("Aqua_Watch_Display.")
    # The wider walk camera maintains the wrist continuity before revealing both feet.
    for name, keys in (
        ("Cam_1_AquaWatch", [(1, (6.84, 1.43, 1.60), (6.95, 2.33, 1.32), 28),
                            (25, (6.84, 1.43, 1.60), (6.95, 2.33, 1.32), 28)]),
        ("Cam_5B_AquaGo", [(231, (5.72, 1.60, 1.48), (6.88, 2.43, .94), 20),
                          (248, (5.72, 1.60, 1.48), (6.88, 2.43, .94), 20),
                          (295, (4.96, 1.65, 1.43), (6.00, 2.28, .91), 18)]),
        ("EP02_TrioAtPurifier", [(296, (5.95, -4.14, 1.46), (5.90, -5.37, 1.11), 21)]),
        ("Cam_6_Purifier", [(314, (6.86, -2.85, 1.42), (5.92, -4.90, 1.10), 19),
                           (388, (6.75, -3.21, 1.44), (6.00, -4.85, 1.15), 20)]),
        ("Cam_8_AquaWTF", [(474, (6.33, -5.38, 1.49), (5.90, -4.28, 1.25), 19),
                         (550, (6.31, -5.33, 1.49), (5.90, -4.28, 1.25), 20)]),
    ):
        cam = objects[name]
        cam.animation_data_clear()
        cam.data.animation_data_clear()
        for frame, loc, target, lens in keys:
            key_camera(cam, frame, loc, target, lens)
    watch_cam = objects["Cam_2_WatchCU"]
    for first, last, screen in ((26, 53, watch), (203, 230, objects["EP02_HTML_WatchOverdue"])):
        for frame in range(first, last + 1):
            scene.frame_set(frame)
            transform = screen.matrix_world
            p = transform @ Vector((0, 0, .0003))
            normal = transform.to_quaternion() @ Z
            up = transform.to_quaternion() @ Vector((0, 1, 0))
            side = transform.to_quaternion() @ RIGHT
            t = blend(ratio(frame, first, first + 11))
            loc = p + normal * (.33 - .165 * t) + up * (.045 - .019 * t) + side * (.039 - .013 * t)
            key_camera(watch_cam, frame, loc, p + up * .003, 45, up)

    for frame, tilt in ((389, 0), (396, .30), (409, .55), (418, .40), (435, .62), (465, .28), (473, .12), (550, 0)):
        scene.frame_set(frame)
        gray.location.y = -5.36
        gray.keyframe_insert("location", frame=frame)
        bpy.context.view_layer.update()
        face(gray, "head", (5.90, -4.25, 1.47), tilt)
        key_pose(gray, frame, ("head",))

    # Settle the shoulders and keep both hands in view during the timed head tilt.
    for frame, tilt, spread in ((474, 0, .10), (486, -5, .25), (500, 1, .45),
                                (511, 24, 1), (523, 18, .78), (550, 10, .48)):
        scene.frame_set(frame)
        look = Quaternion(FRONT, math.radians(tilt))
        rotate_bone(aqua, "head", look @ world_rotation(aqua, "head"))
        for side, sign in (("l", 1), ("r", -1)):
            constrain_hand(aqua, side, (sign * (.24 + .106 * spread), -.28, 1.02 + .14 * spread),
                           (sign * .45, 0, 1.08))
        key_pose(aqua, frame, ("head", "clavicle_l", "clavicle_r", "upperarm_l", "upperarm_r",
                               "lowerarm_l", "lowerarm_r", "hand_l", "hand_r"))

    phone = objects["EP02_HeroS25Root"]
    scene.timeline_markers["15분 후… · 1초"].camera = title_camera(phone.users_collection[0])
    camera = objects["Cam_9_S25OneTake"]
    body = body_for(gray)
    hand_groups = {g.index for g in body.vertex_groups if g.name.endswith("_r") and
                   g.name.startswith(("hand", "thumb", "index", "middle", "ring", "pinky"))}
    hand_vertices = [v.index for v in body.data.vertices
                     if any(g.group in hand_groups and g.weight > .2 for g in v.groups)]
    for frame in range(551, 659):
        scene.frame_set(frame)
        hand = world_bone(gray, "hand_r").lerp(world_bone(gray, "hand_r", True), .59)
        evaluated = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
        skin = [evaluated.matrix_world @ evaluated.data.vertices[i].co for i in hand_vertices]
        center = Vector((hand.x - .018, hand.y, hand.z + .032))
        center.y = max(p.y for p in skin if abs(p.x - center.x) < .051 and abs(p.z - center.z) < .089) + .005
        phone.location = center
        phone.rotation_euler = (0, 0, math.pi)
        phone.keyframe_insert("location", frame=frame)
        phone.keyframe_insert("rotation_euler", frame=frame)
        t = blend(ratio(frame, 552, 578))
        loc = Vector((5.91, -3.36, 1.38)).lerp(center + Vector((.015, .39, .008)), t)
        target = Vector((5.90, -5.26, 1.16)).lerp(center, t)
        key_camera(camera, frame, loc, target, 26 + 27 * t)
    scene.frame_set(1)
    scene.camera = objects["Cam_1_AquaWatch"]


def revise(scene):
    objects = bpy.data.objects
    collection = objects["Cam_1_AquaWatch"].users_collection[0]
    scene.frame_set(84)
    aqua = objects["Aqua_Hero_Rookie"]
    watch = object_with("Aqua_Watch_Display.")
    # Keep the v4 cast and exercise-derived base poses. Replace the walking block and shot-specific reaching.
    neutral = pose_sample(scene, aqua, 84)
    asks = pose_sample(scene, aqua, 276)
    for obj in [aqua, *(objects[f"Extra_{c}"] for c in ("red", "gray", "blue"))]:
        shift_dialogue_actions(obj)
    clear_keys(aqua, 1, 313)
    clear_keys(aqua, 314, 338)
    bpy.data.objects.remove(objects["EP02_AngerMark3D"], do_unlink=True)
    for obj in list(objects["Aqua_Hero_Rookie_Headset"].children_recursive) + [objects["Aqua_Hero_Rookie_Headset"]]:
        bpy.data.objects.remove(obj, do_unlink=True)

    original_phone = next(o for o in objects if o.name.endswith("Phone_on_pecdeck"))
    bpy.data.objects.remove(original_phone, do_unlink=True)
    phone_on_seat = objects["EP02_SeatPhoneRoot"]
    phone_on_seat.rotation_euler = (math.pi / 2, 0, math.radians(-18))
    phone_on_seat.scale = (1, 1, 1)
    phone_on_seat.location.z = .498

    start = Vector((6.9, 2.45, 0))
    wrist_beats = {
        1: (0, None), 6: (.08, None), 12: (.55, None), 19: (1, None), 25: (1, None),
        26: (1, None), 53: (1, None), 54: (1, None), 60: (.65, (5.45, .88, .9)),
        66: (.12, (5.45, .88, .9)), 70: (0, (5.45, .88, .9)), 172: (0, (5.45, .88, .9)),
        202: (1, None), 203: (1, None), 230: (1, None), 231: (1, None), 238: (.95, None),
        245: (.35, (6.3, 2.30, 1.40)), 249: (0, (6.0, 2.24, 1.40)),
    }
    for frame, (weight, focus) in wrist_beats.items():
        scene.frame_set(frame)
        restore_pose(aqua, neutral)
        root(aqua, start, 0, frame)
        wrist_pose(aqua, watch, weight, focus)
        key_pose(aqua, frame)
    # Walk toward the aisle, then match the direction in the cut to the purifier.
    walk(scene, aqua, neutral, start, (-1, -.20, 0), 250,
         [(255, .02, .42), (262, .07, 1), (272, .25, 1), (282, .27, 1), (292, .26, 1), (295, .05, 1)])
    scene.frame_set(313)
    restore_pose(aqua, neutral)
    root(aqua, Vector((5.90, -3.85, 0)), 0, 313)
    key_pose(aqua, 313)
    walk(scene, aqua, neutral, (5.90, -3.85, 0), (0, -1, 0), 314,
         [(323, .16, 1), (332, .16, 1), (338, .08, 1)], final_pose=asks)
    # Preserve the grounded end of the walk through the following line.
    scene.frame_set(338)
    stop_feet = feet_at(aqua)
    for frame in (340, 355, 373, 388):
        scene.frame_set(frame)
        root(aqua, Vector((5.90, -4.25, -.032)), 0, frame)
        for leg, (target, rotation) in stop_feet.items():
            set_limb_target(aqua, f"foot_{leg}", target, world_bone(aqua, f"thigh_{leg}") + FRONT, rotation)
        key_pose(aqua, frame)
    scene.frame_set(231)
    head = world_bone(aqua, "head").lerp(world_bone(aqua, "head", True), .68)
    bone_anchor(collection, aqua, "head", "EP02_ForeheadTrack", head + FRONT * .080 + Z * .055)

    projected_uv(watch.data, 0, 1)
    watch.data.materials.clear()
    watch.data.materials.append(image_material("EP02_HTML_WatchRest", SCREENS / "watch_rest.png"))
    display_variant(watch, "EP02_HTML_WatchOverdue", "watch_overdue.png", 203, (0, 1))

    intro = objects["Cam_1_AquaWatch"]
    lookup = objects["Cam_3_AquaLookUp"]
    walk_camera = objects["Cam_5B_AquaGo"]
    watch_camera = objects["Cam_2_WatchCU"]
    for frame in (54, 70):
        key_camera(lookup, frame, (6.37, .96, 1.53), (6.92, 2.29, 1.29), 38)
    for camera, first, x, offset, prop, close, lens in (
        ("Cam_4A_Bottle", 71, 5.45, -.38, (5.45, .96, .58), (.09, .58, .30), 44),
        ("Cam_4B_Phone", 105, 6.90, .86, (6.90, .96, .502), (.11, .47, .52), 47),
        ("Cam_4C_SilverAPM", 139, 8.35, .43, (8.35, .99, .605), (.07, .70, .31), 44),
    ):
        aim_machine(objects[camera], first, x, offset, prop, close, lens)

    # A quieter cutaway gives the question a clear destination.
    trio_camera = objects["Cam_6_Purifier"]
    cutaway = trio_camera.copy()
    cutaway.data = trio_camera.data.copy()
    cutaway.animation_data_clear()
    cutaway.data.animation_data_clear()
    cutaway.name = "EP02_TrioAtPurifier"
    collection.objects.link(cutaway)

    hero_phone = objects["EP02_HeroS25Root"]
    hero_phone.animation_data_clear()
    display = object_with("HeroS25_S25U_Display_Screen")
    # Replace this temporary screen asset with the actual app capture when available.
    display_variant(display, "EP02_S25_AppReveal", "phone_reveal.png", APP_REVEAL, (0, 2))
    visible_from(hero_phone, 551)
    for child in hero_phone.children_recursive:
        if child in (display, objects["EP02_S25_AppReveal"]):
            continue
        visible_from(child, 551)
    for obj in (display, objects["EP02_S25_AppReveal"]):
        obj.hide_render = True
        obj.hide_viewport = True
        obj.keyframe_insert("hide_render", frame=1)
        obj.keyframe_insert("hide_viewport", frame=1)
    for attr in ("hide_render", "hide_viewport"):
        setattr(display, attr, False)
        display.keyframe_insert(attr, frame=551)

    trio = [objects[f"Extra_{color}"] for color in ("red", "gray", "blue")]
    for index, actor in enumerate(trio):
        grip_cup(scene, actor, objects[f"EP02_Cup_{index}"], collection,
                 314, 550 if index == 1 else 658, index)
    phone_cam = objects["Cam_9_S25OneTake"]
    phone_cam.animation_data_clear()
    phone_cam.data.animation_data_clear()

    scene.timeline_markers.clear()
    for label, frame, camera in (
        ("손목 들어 보기", 1, intro), ("워치 휴식", 26, watch_camera), ("기구 쪽으로 시선", 54, lookup),
        ("체스트 프레스 · 물통", 71, objects["Cam_4A_Bottle"]),
        ("펙덱 · 뒤집은 S25", 105, objects["Cam_4B_Phone"]),
        ("레터럴 레이즈 · 헤드셋", 139, objects["Cam_4C_SilverAPM"]),
        ("15분 후… · 1초", 173, None), ("워치 휴식 초과", 203, watch_camera),
        ("손목 내리고 걸어가기", 231, walk_camera), ("정수기 앞 3인방", 296, cutaway),
        ("아쿠아 질문", 314, trio_camera), ("가운데 인물 대답", 389, objects["Cam_7_CenterReply"]),
        ("아쿠아 리액션", 474, objects["Cam_8_AquaWTF"]),
        ("S25 내밀기", 551, phone_cam), ("워치코치 화면", APP_REVEAL, phone_cam),
    ):
        marker = scene.timeline_markers.new(label, frame=frame)
        marker.camera = camera
    scene.render.resolution_x = 1080
    scene.render.resolution_y = 1920
    scene.render.resolution_percentage = 100
    scene.render.fps = 30
    scene.frame_end = BASE_CUTS[-1][2]
    scene["ep02_revision"] = 5
    finish_blocking(scene)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:])
    if bpy.context.scene.get("ep02_revision") == 5:
        raise RuntimeError("Use the v4 source scene when applying this revision")
    revise(bpy.context.scene)
    bpy.context.preferences.filepaths.save_version = 0
    bpy.ops.wm.save_as_mainfile(filepath=str(args.output.resolve()), relative_remap=True)
