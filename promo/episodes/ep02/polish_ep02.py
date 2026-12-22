"""Upgrade the four EP02 rigs, stage the purifier shot and tighten timing without rendering."""
import argparse
import json
import math
from pathlib import Path
import re
import sys

import bpy
from mathutils import Quaternion, Vector

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from revise_ep02 import (
    Z, blend, clear_keys, curves, face, feet_at, grip_cup, key_camera,
    key_pose, object_with, pose_sample, ratio, restore_pose, root, set_lines,
    world_bone, wrist_pose,
)
from cast_rig import CastRig, body_for, set_limb_target
from fit_ep02_cups import fit_cup_grips
from fix_ep02_shoulders import fix_front_shoulders
from retarget_v6_to_extra import retarget_pose_to_armature
from render_ep02 import CUTS, MACHINE_EXTRA, MACHINE_WIDE_EXTRA, WALK_TRIM, revised_frame

PROMO = HERE.parents[1]
COLORS = ("red", "gray", "blue")
CLOTHES = ("_Shirt", "_Pants", "_Shoes")
TRIO_SHIFT = -1.24
AQUA_SHIFT = -.86


def bind_rotations(arm):
    return {b.name: b.matrix_local.to_quaternion() for b in arm.data.bones}


def retarget_keyed_rotations(arm, old):
    new = bind_rotations(arm)
    channels = {}
    for curve in curves(arm):
        match = re.fullmatch(r'pose.bones\["(.+)"\].rotation_quaternion', curve.data_path)
        if match:
            channels.setdefault(match.group(1), {})[curve.array_index] = curve
    for name, group in channels.items():
        if set(group) != set(range(4)):
            continue
        align = new[name].inverted() @ old[name]
        frames = sorted({round(p.co.x, 6) for c in group.values() for p in c.keyframe_points})
        previous = None
        for frame in frames:
            original = Quaternion([group[i].evaluate(frame) for i in range(4)]).normalized()
            revised = (align @ original @ align.inverted()).normalized()
            if previous and revised.dot(previous) < 0:
                revised.negate()
            previous = revised.copy()
            for index, curve in group.items():
                point = next((p for p in curve.keyframe_points if abs(p.co.x - frame) < 1e-4), None)
                if point:
                    difference = revised[index] - point.co.y
                    point.co.y += difference
                    point.handle_left.y += difference
                    point.handle_right.y += difference
                else:
                    curve.keyframe_points.insert(frame, revised[index], options={"FAST"})
        for curve in group.values():
            curve.update()


def upgrade_cast(scene, hero, trio):
    scene.frame_set(1)
    binding = CastRig()
    source_names = {actor.name + suffix for actor in trio for suffix in ("", "_Body", *CLOTHES)}
    with bpy.data.libraries.load(str(PROMO / "cast/cast_library.blend"), link=False) as (src, dst):
        selected = tuple(name for name in src.objects if name in source_names)
        dst.objects = list(selected)
    source = dict(zip(selected, dst.objects))
    for actor in trio:
        previous = bind_rotations(actor)
        previous_body = body_for(actor)
        template_arm = source[actor.name]
        new_body = source[actor.name + "_Body"]
        # A dressed extra's body hides the skin under the clothes in renders, so they come along.
        clothes = [source[actor.name + suffix] for suffix in CLOTHES if actor.name + suffix in source]
        for obj in (new_body, *clothes):
            for collection in previous_body.users_collection:
                collection.objects.link(obj)
            obj.parent = actor
            for modifier in obj.modifiers:
                if modifier.type == "ARMATURE":
                    modifier.object = actor
                    modifier.use_deform_preserve_volume = True
            keys = obj.data.shape_keys
            for driver in keys.animation_data.drivers if keys and keys.animation_data else ():
                for variable in driver.driver.variables:
                    for target in variable.targets:
                        if target.id == template_arm:
                            target.id = actor
        actor.data = template_arm.data
        actor["cast_rig_schema"] = template_arm["cast_rig_schema"]
        bpy.data.objects.remove(previous_body, do_unlink=True)
        new_body.name = actor.name + "_Body"
        bpy.data.objects.remove(template_arm, do_unlink=True)
        retarget_keyed_rotations(actor, previous)
        assert new_body.data.get("hand_patch") == "v6_extra_hand_patch_1"
        print("CAST", actor.name, len(new_body.data.vertices), actor.data.bones["hand_r"].length, flush=True)
    previous = bind_rotations(hero)
    binding.bind(hero, body_for(hero))
    retarget_keyed_rotations(hero, previous)
    print("HERO", hero.get("cast_rig_schema"), [m.name for m in body_for(hero).modifiers], flush=True)


def extend_machine_camera(obj, old_start):
    obj.animation_data_clear()
    obj.data.animation_data_clear()
    x, wide_offset, prop, end_offset, lens = {
        71: (5.45, -.38, (5.45, .96, .58), (.09, .58, .30), 44),
        105: (6.90, .86, (6.90, .96, .502), (.11, .47, .52), 47),
        139: (8.35, .43, (8.35, .99, .605), (.07, .70, .31), 44),
    }[old_start]
    first = revised_frame(old_start)
    wide = Vector((x + wide_offset, 3.48, 1.35))
    wide_target = Vector((x, .93, .81))
    close = Vector(prop) + Vector(end_offset)
    for frame in range(first, first + 34 + MACHINE_EXTRA):
        t = blend(ratio(frame, first + 10 + MACHINE_WIDE_EXTRA, first + 18 + MACHINE_WIDE_EXTRA))
        key_camera(obj, frame, wide.lerp(close, t), wide_target.lerp(Vector(prop), t), 25 + (lens - 25) * t)


def source_walk(hero):
    def frames(arm):
        return bind_rotations(arm), {
            b.name: (b.parent.matrix_local.inverted() @ b.matrix_local if b.parent else b.matrix_local).to_quaternion()
            for b in arm.data.bones
        }

    with bpy.data.libraries.load(str(PROMO / "models/v6.blend"), link=False) as (src, dst):
        dst.objects = ["V5_CommonRig"]
    source = dst.objects[0]
    bases = (*frames(source), *frames(hero))
    motion = next(c for c in json.loads((PROMO / "poses/v6_locomotion.json").read_text())["clips"]
                  if c["name"] == "walk")
    keys = next(t for t in motion["tracks"] if t["name"] == "pelvis.position")["values"]
    pelvis = hero.pose.bones["pelvis"]
    inverse = pelvis.bone.matrix_local.to_3x3().inverted()
    result = []
    for index in range(40):
        retarget_pose_to_armature(hero, motion, index, *bases, 1.0)
        x, y, _ = keys[index * 3:index * 3 + 3]
        pelvis.location = inverse @ Vector(((x - .025) * .6, 0, (y - .978) * .75))
        result.append({bone.name: bone.matrix_basis.copy() for bone in hero.pose.bones})
    bpy.data.objects.remove(source, do_unlink=True)
    return result


def soles(body):
    result = {}
    for side in ("l", "r"):
        groups = {g.index for g in body.vertex_groups if g.name in {f"foot_{side}", f"ball_{side}"}}
        result[side] = [v.index for v in body.data.vertices if any(g.group in groups and g.weight > .3 for g in v.groups)]
    return result


def brisk_walk(scene, hero, camera):
    initial = Vector((6.90, 2.45, 0))
    direction = Vector((-.99, -.13, 0)).normalized()
    yaw_end = math.atan2(direction.x, -direction.y)
    start_pose = pose_sample(scene, hero, 231)
    neutral = pose_sample(scene, hero, 70)
    watch = bpy.data.objects["EP02_HTML_WatchOverdue"]
    body = body_for(hero)
    sole_indices = soles(body)
    sample_poses = source_walk(hero)
    scene.frame_set(230)
    plant = feet_at(hero)["l"][0].copy()
    clear_keys(hero, 231, 295)
    camera.animation_data_clear()
    camera.data.animation_data_clear()

    shoulder_snapshot = {}
    prior_side = "l"
    advance = initial.copy()
    last_look = Vector((5.45, 2.20, 1.52))
    for f in range(231, 296 - WALK_TRIM):
        scene.frame_set(f)
        phase = max(15, f - 242 + 15) % len(sample_poses)
        if f <= 233:
            restore_pose(hero, start_pose if f == 231 else neutral)
            root(hero, initial, 0, f)
            if f != 231:
                wrist_pose(hero, watch, 1 - .19 * ratio(f, 231, 233), last_look)
            if f == 233:
                shoulder_snapshot = {bone.name: bone.matrix_basis.copy() for bone in hero.pose.bones}
            pos = initial.copy()
        else:
            t = blend(ratio(f, 233, 242))
            sample = sample_poses[phase]
            restore_pose(hero, {name: source.lerp(sample[name], t) for name, source in shoulder_snapshot.items()}
                         if f < 242 else sample)
            local_yaw = yaw_end * t
            hero.location = (0, 0, 0)
            hero.rotation_euler = (0, 0, local_yaw)
            bpy.context.view_layer.update()
            side = "l" if phase < 20 else "r"
            ankle = world_bone(hero, f"foot_{side}")
            if side != prior_side:
                plant = advance + direction * .034 + ankle
                prior_side = side
            pos = plant - ankle
            evaluated = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
            floor = min((evaluated.matrix_world @ evaluated.data.vertices[idx].co).z
                        for indices in sole_indices.values() for idx in indices)
            pos.z = .005 - floor
            root(hero, pos, local_yaw, f)
            advance = pos.copy()
            if f <= 245:
                face(hero, "head", last_look, .42 * (1 - ratio(f, 238, 245)))
        key_pose(hero, f)
        lens = 20 - 1.4 * blend(ratio(f, 240, 275))
        key_camera(camera, f, pos + Vector((-1.19, -.86, 1.48)), pos + Vector((-.08, -.05, .96)), lens)

    set_lines(hero, 231, 295 - WALK_TRIM)
    set_lines(camera, 231, 295 - WALK_TRIM)
    set_lines(camera.data, 231, 295 - WALK_TRIM)


def shift_x(obj, amount, first=1):
    for c in curves(obj):
        if c.data_path != "location" or c.array_index != 0:
            continue
        for p in c.keyframe_points:
            if p.co.x >= first:
                p.co.y += amount
                p.handle_left.y += amount
                p.handle_right.y += amount
        c.update()


def stage_purifier(scene, hero, trio):
    d = bpy.data.objects
    shift_x(hero, AQUA_SHIFT, 313)
    for actor in trio:
        shift_x(actor, TRIO_SHIFT)
    for name, keys in (
        ("EP02_TrioAtPurifier", [(296, (5.52, -3.32, 1.46), (5.20, -5.70, 1.0), 23)]),
        ("Cam_6_Purifier", [(314, (6.10, -2.86, 1.48), (5.17, -5.15, 1.07), 19),
                           (388, (6.07, -3.18, 1.45), (5.16, -5.12, 1.12), 19)]),
        ("Cam_7_CenterReply", [(389, (4.66, -3.66, 1.39), (4.66, -5.36, 1.21), 26)]),
        ("Cam_8_AquaWTF", [(474, (5.47, -5.38, 1.49), (5.04, -4.28, 1.25), 19),
                         (550, (5.45, -5.33, 1.49), (5.04, -4.28, 1.25), 20)]),
    ):
        cam = d[name]
        cam.animation_data_clear()
        cam.data.animation_data_clear()
        for frame, loc, target, lens in keys:
            key_camera(cam, frame, loc, target, lens)

    for i, actor in enumerate(trio):
        cup = d[f"EP02_Cup_{i}"]
        cup.constraints.clear()
        bpy.data.objects.remove(d[f"EP02_CupGrip_{i}"], do_unlink=True)
        grip_cup(scene, actor, cup, d["Cam_1_AquaWatch"].users_collection[0], 314, 550 if i == 1 else 658, i)
    gray = trio[1]
    phone = d["EP02_HeroS25Root"]
    camera = d["Cam_9_S25OneTake"]
    body = body_for(gray)
    groups = {g.index for g in body.vertex_groups if g.name.endswith("_r") and
              g.name.startswith(("hand", "thumb", "index", "middle", "ring", "pinky"))}
    hand_indices = [v.index for v in body.data.vertices if any(g.group in groups and g.weight > .2 for g in v.groups)]
    for f in range(551, 659):
        scene.frame_set(f)
        wrist = world_bone(gray, "hand_r")
        knuckle = world_bone(gray, "middle_01_r")
        center = wrist.lerp(knuckle, .77) + Vector((-.018, 0, .032))
        posed = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
        points = [posed.matrix_world @ posed.data.vertices[i].co for i in hand_indices]
        center.y = max(p.y for p in points if abs(p.x - center.x) < .055 and abs(p.z - center.z) < .089) + .005
        phone.location = center
        phone.keyframe_insert("location", frame=f)
        t = blend(ratio(f, 552, 578))
        loc = Vector((5.91 + TRIO_SHIFT, -3.36, 1.38)).lerp(center + Vector((.015, .39, .008)), t)
        target = Vector((5.90 + TRIO_SHIFT, -5.26, 1.16)).lerp(center, t)
        key_camera(camera, f, loc, target, 26 + 27 * t)


def refit_watch(scene):
    d = bpy.data.objects
    cam = d["Cam_2_WatchCU"]
    for start, end, screen in ((26, 53, object_with("Aqua_Watch_Display.")),
                               (203, 230, d["EP02_HTML_WatchOverdue"])):
        for f in range(start, end + 1):
            scene.frame_set(f)
            mat = screen.matrix_world
            p = mat @ Vector((0, 0, .0003))
            orient = mat.to_quaternion()
            up = orient @ Vector((0, 1, 0))
            normal = orient @ Z
            side = orient @ Vector((1, 0, 0))
            t = blend(ratio(f, start, start + 11))
            loc = p + normal * (.33 - .165 * t) + up * (.045 - .019 * t) + side * (.039 - .013 * t)
            key_camera(cam, f, loc, p + up * .003, 45, up)


def remap_tracks(scene, actors):
    objects = bpy.data.objects
    phone = objects["EP02_HeroS25Root"]
    names = ("Cam_2_WatchCU", "Cam_5B_AquaGo", "Cam_6_Purifier", "Cam_7_CenterReply",
             "Cam_8_AquaWTF", "Cam_9_S25OneTake", "EP02_TrioAtPurifier", "EP02_HTML_WatchOverdue",
             "EP02_S25_AppReveal", "EP02_Cup_0", "EP02_Cup_1", "EP02_Cup_2")
    owners = [*actors, phone, *phone.children_recursive, object_with("Aqua_Watch_Display."),
              *(objects[name] for name in names)]
    owners.extend(o.data for o in list(owners) if o.type == "CAMERA")
    for owner in dict.fromkeys(owners):
        for curve in curves(owner):
            for point in list(curve.keyframe_points):
                old = point.co.x
                shift = revised_frame(old) - old
                point.co.x += shift
                point.handle_left.x += shift
                point.handle_right.x += shift
            curve.update()
    for marker in scene.timeline_markers:
        marker.frame = revised_frame(marker.frame)
    scene.frame_end = CUTS[-1][2]


def finish_character_contacts(scene, hero, trio):
    fit_cup_grips(scene, trio)
    # The cutaway covers the remaining travel. Start the question with both feet already planted.
    arrive = revised_frame(338)
    settled = pose_sample(scene, hero, arrive)
    location = hero.location.copy()
    first = revised_frame(314)
    clear_keys(hero, first, arrive)
    for frame in (first, arrive):
        scene.frame_set(frame)
        restore_pose(hero, settled)
        root(hero, location, 0, frame)
        key_pose(hero, frame)

    # Re-aim the shrug from relaxed arms so the raised hands do not drag the shoulder sockets inward.
    reference = pose_sample(scene, hero, 70)
    for old, emphasis in ((474, .0), (486, .2), (502, .8), (511, 1.0),
                           (523, .65), (539, .42), (550, .35)):
        frame = revised_frame(old)
        scene.frame_set(frame)
        for side, sign in (("l", 1), ("r", -1)):
            names = tuple(f"{part}_{side}" for part in ("clavicle", "upperarm", "lowerarm", "hand"))
            for name in names:
                hero.pose.bones[name].matrix_basis = reference[name]
            bpy.context.view_layer.update()
            target = hero.matrix_world @ Vector((sign * (.24 + .06 * emphasis), -.265, .93 + .12 * emphasis))
            pole = hero.matrix_world @ Vector((sign * .40, .04, 1.03))
            set_limb_target(hero, names[-1], target, pole)
            key_pose(hero, frame, names)


def polish(scene):
    d = bpy.data.objects
    hero = d["Aqua_Hero_Rookie"]
    trio = [d[f"Extra_{c}"] for c in COLORS]
    upgrade_cast(scene, hero, trio)
    print("BLOCK: new cast", flush=True)
    brisk_walk(scene, hero, d["Cam_5B_AquaGo"])
    print("BLOCK: walk", flush=True)
    stage_purifier(scene, hero, trio)
    print("BLOCK: purifier", flush=True)
    refit_watch(scene)
    remap_tracks(scene, [hero, *trio])
    for name, start in (("Cam_4A_Bottle", 71), ("Cam_4B_Phone", 105), ("Cam_4C_SilverAPM", 139)):
        extend_machine_camera(d[name], start)
    finish_character_contacts(scene, hero, trio)
    fix_front_shoulders(scene)
    scene.sync_mode = "FRAME_DROP"
    scene["ep02_revision"] = 6
    scene.frame_set(1)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:])
    if bpy.context.scene.get("ep02_revision") != 5:
        raise ValueError("Apply the EP02 polish to the v5 scene")
    polish(bpy.context.scene)
    bpy.context.preferences.filepaths.save_version = 0
    bpy.ops.wm.save_as_mainfile(filepath=str(args.output.resolve()), relative_remap=True)
