"""Build WatchCoach EP03 ('헬스장 비용 회수하는 상급 노하우') v4 scene using Kimodo motions + exact prop contacts.

Fixes ALL review feedback:
  - Cut 1A: Remove bottle_cap on filling bottle, remove Water_Stream on 4 floor & 5 fridge bottles,
            rebuild dispenser lever pivot as top-hinged 90-deg forward flip (keeping silver style),
            tilt 5th bottle so its open mouth sits directly under the cold nozzle,
            keep Water_Stream strictly vertical (world Z-axis) from nozzle into bottle mouth!
  - Cut 1B: Clean 5 filled bottles in oneroom fridge (no stray streams).
  - Cut 2:  Kimodo cut2_towel (NO looking around!), towel tracks hand_l into gym bag.
  - Cut 3:  Remove duvet completely, NO awkward stretch/flop; character lies flat ON mattress
            from start to end, pillow lowered/aligned directly under head (0mm floating).
  - Cut 4A: Preserve exact ep03_props.blend cable-to-port offsets so Cable 1 -> PowerBank,
            Cable 2 -> AirPods, Cable 3 -> Galaxy S25 Ultra are physically plugged in!
  - Cut 4B: Clean dumbbell curl with NO neck-tilt/roll bug (pure yaw glance only).
  - Cut 5:  Kimodo cut5_wash + underwear tracks hands (scrubbing in basin -> eye-level inspect -> scrub).
  - Cut 6:  Kimodo cut6_dryer (NO looking around!) + right dryer tracks hand_r into bag + left dryer straightened.
  - Cut 7A: Kimodo cut7a_pocket (ONLY cut with natural head look-left/right!) + dumbbell inserted halfway into right pocket.
  - Cut 7B: Kimodo cut7b_walk (smooth continuous walking, NO teleport/stutter) + dumbbell half-inserted in right pocket tracking pelvis.
"""
import json
import math
import os
import sys
from pathlib import Path

import bpy
from mathutils import Euler, Matrix, Quaternion, Vector

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / "promo" / "tools"))
import cast_rig  # noqa: E402
import kimodo_motion as km  # noqa: E402

GYM_BLEND = REPO / "promo" / "scenes" / "scene_gym.blend"
ONEROOM_BLEND = REPO / "promo" / "scenes" / "scene_oneroom.blend"
PROPS_BLEND = REPO / "promo" / "episodes" / "ep03" / "props" / "ep03_props.blend"
CAST_BLEND = REPO / "promo" / "episodes" / "ep03" / "props" / "extra_yellow_uniform.blend"
PHONE_BLEND = REPO / "promo" / "models" / "galaxy_s25_ultra.blend"
POSE_LIB_PATH = REPO / "promo" / "poses" / "pose_library.json"
KIMODO_MOTIONS = REPO / "work" / "ep03_kimodo_motions"

OUT_BLEND = REPO / "promo" / "scenes" / "reels" / "ep03_gym_hacks.blend"
ONEROOM_OFFSET = Vector((0.0, 40.0, 0.0))
FPS = 30
TOTAL_FRAMES = 735


def _safe_body_for(arm):
    for obj in arm.children:
        if obj.type == "MESH" and "Body" in obj.name:
            return obj
    for obj in arm.children:
        if obj.type == "MESH" and any(m.type == "ARMATURE" and m.object == arm for m in obj.modifiers):
            return obj
    raise ValueError(f"No body mesh under {arm.name}")


cast_rig.body_for = _safe_body_for


def append_objects(blend_path, exclude_types=("CAMERA", "LIGHT"), prefix="", offset=None):
    with bpy.data.libraries.load(str(blend_path), link=False) as (src, dst):
        dst.objects = list(src.objects)
    target_col = bpy.data.collections.new(prefix.rstrip("_") or Path(blend_path).stem)
    bpy.context.scene.collection.children.link(target_col)
    loaded = []
    for obj in dst.objects:
        if obj is None:
            continue
        if obj.type in exclude_types:
            bpy.data.objects.remove(obj, do_unlink=True)
            continue
        if prefix:
            obj.name = f"{prefix}{obj.name}"
        target_col.objects.link(obj)
        loaded.append(obj)
    if offset is not None:
        for obj in loaded:
            if obj.parent is None:
                obj.location += offset
    return loaded


def duplicate_hierarchy(root_obj, suffix, target_col, skip_substr=()):
    mapping = {}

    def _collect(o):
        res = [o]
        for ch in o.children:
            res.extend(_collect(ch))
        return res

    all_objs = [o for o in _collect(root_obj) if not any(s in o.name for s in skip_substr)]
    for o in all_objs:
        cp = o.copy()
        if o.data is not None:
            cp.data = o.data.copy()
        cp.name = f"{o.name}_{suffix}"
        target_col.objects.link(cp)
        mapping[o] = cp
    for o, cp in mapping.items():
        if o.parent in mapping:
            cp.parent = mapping[o.parent]
            cp.matrix_parent_inverse = o.matrix_parent_inverse.copy()
    return mapping[root_obj]


def _set_key_interp(obj, frame, interp="CONSTANT"):
    act = obj.animation_data.action if obj.animation_data else None
    if not act:
        return
    fcs = []
    if hasattr(act, "layers"):
        for l in act.layers:
            for st in l.strips:
                for cb in st.channelbags:
                    fcs.extend(cb.fcurves)
    elif hasattr(act, "fcurves"):
        fcs = list(act.fcurves)
    for fc in fcs:
        for kp in fc.keyframe_points:
            if abs(kp.co.x - frame) < 0.01:
                kp.interpolation = interp


def key_loc_rot(obj, frame, loc=None, rot_euler=None, scale=None, constant=False):
    if loc is not None:
        obj.location = Vector(loc)
    if rot_euler is not None:
        obj.rotation_mode = "XYZ"
        obj.rotation_euler = Euler(rot_euler, "XYZ")
    if scale is not None:
        obj.scale = Vector(scale)
    obj.keyframe_insert("location", frame=frame)
    obj.keyframe_insert("rotation_euler", frame=frame)
    if scale is not None:
        obj.keyframe_insert("scale", frame=frame)
    if constant:
        _set_key_interp(obj, frame, "CONSTANT")


def key_visible(obj, frame, visible, skip_substr=("Water_Fill_Cutter", "Water_Stream")):
    if any(s in obj.name for s in skip_substr):
        return
    obj.hide_viewport = not visible
    obj.hide_render = not visible
    obj.keyframe_insert("hide_viewport", frame=frame)
    obj.keyframe_insert("hide_render", frame=frame)
    for ch in obj.children:
        key_visible(ch, frame, visible, skip_substr=skip_substr)


def add_pose_delta(arm, bone_name, rx=0.0, ry=0.0, rz=0.0):
    pb = arm.pose.bones[bone_name]
    pb.rotation_mode = "QUATERNION"
    q_add = Euler((math.radians(rx), math.radians(ry), math.radians(rz)), "XYZ").to_quaternion()
    pb.rotation_quaternion = pb.rotation_quaternion @ q_add


def key_all_bones(arm, frame):
    for pb in arm.pose.bones:
        pb.keyframe_insert("rotation_quaternion", frame=frame)
        if pb.parent is None:
            pb.keyframe_insert("location", frame=frame)


def set_cut_pose(rig, poses, arm, frame, pose_name, world_loc, rot_z_rad,
                 deltas=None, limb_targets=None, root_tilt=(0.0, 0.0), constant_jump=False, stable=False):
    if stable:
        bpy.context.scene.frame_set(frame)
    arm.rotation_mode = "XYZ"
    arm.location = Vector(world_loc)
    arm.rotation_euler = Euler((root_tilt[0], root_tilt[1], rot_z_rad), "XYZ")
    arm.keyframe_insert("location", frame=frame)
    arm.keyframe_insert("rotation_euler", frame=frame)
    if constant_jump:
        _set_key_interp(arm, frame, "CONSTANT")

    rig.apply_pose(arm, poses[pose_name]["bones"], frame=None)
    if deltas:
        for bname, vals in deltas.items():
            add_pose_delta(arm, bname, vals[0], vals[1], vals[2])

    if stable:
        key_all_bones(arm, frame)   # lock intended pose so animation re-evaluation cannot restore the previous cut's pose
    bpy.context.view_layer.update()
    if limb_targets:
        for end_name, target_w, pole_w in limb_targets:
            try:
                end_pb = arm.pose.bones[end_name]
                lower_pb = end_pb.parent
                upper_pb = lower_pb.parent
                sh_w = arm.matrix_world @ upper_pb.head
                scale_w = arm.matrix_world.to_scale().x
                max_reach = (upper_pb.bone.length + lower_pb.bone.length) * scale_w * 0.96
                min_reach = abs(upper_pb.bone.length - lower_pb.bone.length) * scale_w + 0.04
                vec = Vector(target_w) - sh_w
                dist = vec.length
                t_clamped = Vector(target_w)
                if dist > max_reach and dist > 1e-6:
                    t_clamped = sh_w + vec.normalized() * max_reach
                elif dist < min_reach and dist > 1e-6:
                    t_clamped = sh_w + vec.normalized() * min_reach
                cast_rig._solve_limb(arm, end_name, t_clamped, Vector(pole_w) if pole_w else None, None, False)
            except Exception as e:
                print(f"[WARN] limb {end_name} at F{frame}: {e}")
    key_all_bones(arm, frame)


def make_camera(name, loc, target, lens=35.0, col=None):
    cam_data = bpy.data.cameras.new(name)
    cam_data.lens = lens
    cam_data.clip_start = 0.05
    cam_data.clip_end = 200.0
    cam_obj = bpy.data.objects.new(name, cam_data)
    cam_obj.location = Vector(loc)
    direction = Vector(target) - Vector(loc)
    cam_obj.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    (col or bpy.context.scene.collection).objects.link(cam_obj)
    return cam_obj


def aim_camera(cam_obj, frame, loc, target, lens=None):
    cam_obj.location = Vector(loc)
    direction = Vector(target) - Vector(loc)
    cam_obj.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    cam_obj.keyframe_insert("location", frame=frame)
    cam_obj.keyframe_insert("rotation_euler", frame=frame)
    if lens is not None:
        cam_obj.data.lens = lens
        cam_obj.data.keyframe_insert("lens", frame=frame)


def world_bbox(obj):
    pts = [obj.matrix_world @ Vector(c) for c in obj.bound_box]
    mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return mn, mx


def build_scene():
    print("[EP03 v4] Opening scene_gym.blend ...")
    bpy.ops.wm.open_mainfile(filepath=str(GYM_BLEND))
    scene = bpy.context.scene
    scene.render.fps = FPS
    scene.frame_start = 1
    scene.frame_end = TOTAL_FRAMES
    scene.timeline_markers.clear()

    ep03_col = bpy.data.collections.new("EP03_Master")
    scene.collection.children.link(ep03_col)

    # 1. Append Oneroom at offset (0, 40, 0)
    oneroom_objs = append_objects(ONEROOM_BLEND, exclude_types=("CAMERA",), prefix="OR_", offset=ONEROOM_OFFSET)
    or_fridge_door = next((o for o in oneroom_objs if o.name == "OR_Fridge Door"), None)
    or_fridge = next((o for o in oneroom_objs if o.name == "OR_Fridge"), None)
    or_duvet = next((o for o in oneroom_objs if o.name == "OR_Rumpled indigo duvet"), None)
    or_pillow = next((o for o in oneroom_objs if o.name == "OR_Washed cotton pillow"), None)
    or_bed = next((o for o in oneroom_objs if o.name == "OR_Storage Bed"), None)

    # REMOVE duvet completely (per user feedback: no blanket covering!)
    if or_duvet:
        oneroom_objs = [o for o in oneroom_objs if o != or_duvet]
        bpy.data.objects.remove(or_duvet, do_unlink=True)
        print("  Removed OR_Rumpled indigo duvet")

    # 2. Append Extra_yellow_uniform
    cast_objs = append_objects(CAST_BLEND, exclude_types=("CAMERA", "LIGHT"), prefix="EP03_")
    kept_cast = []
    for o in cast_objs:
        if "StudioFloor" in o.name:
            bpy.data.objects.remove(o, do_unlink=True)
        else:
            kept_cast.append(o)
    arm = next(o for o in kept_cast if o.type == "ARMATURE")
    print(f"  Cast: {arm.name}, children: {[c.name for c in arm.children]}")

    # 3. Append EP03 props (preserve original relative layout for PowerStrip + PowerBank + AirPods!)
    prop_objs = append_objects(PROPS_BLEND, exclude_types=("CAMERA", "LIGHT"), prefix="")
    for o in list(prop_objs):
        if "Studio_Cyclorama" in o.name:
            bpy.data.objects.remove(o, do_unlink=True)

    root_bottle = bpy.data.objects["Root_WaterBottle2L"]
    root_pb = bpy.data.objects["Root_PowerBank"]
    root_airpods = bpy.data.objects["Root_AirPodsCase"]
    root_strip = bpy.data.objects["Root_PowerStrip"]
    root_underwear = bpy.data.objects["Root_Underwear"]
    water_cutter = bpy.data.objects.get("Water_Fill_Cutter")
    water_stream = bpy.data.objects.get("Water_Stream")

    # Record original ep03_props.blend relative offsets so cables stay plugged into exact ports!
    orig_strip_loc = root_strip.location.copy()
    pb_rel = root_pb.location - orig_strip_loc
    ap_rel = root_airpods.location - orig_strip_loc

    # 4. Append Galaxy S25 Ultra phone
    phone_objs = append_objects(PHONE_BLEND, exclude_types=("CAMERA", "LIGHT"), prefix="EP03_Phone_")
    phone_root = bpy.data.objects.new("EP03_PhoneRoot", None)
    ep03_col.objects.link(phone_root)
    for o in phone_objs:
        if o.parent is None:
            o.parent = phone_root

    # Sync material viewport colors so Workbench shows black uniform cleanly
    for mat in bpy.data.materials:
        if mat.use_nodes and mat.node_tree:
            bsdf = next((n for n in mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            if bsdf:
                bc = bsdf.inputs.get("Base Color")
                if bc and not bc.is_linked:
                    c = bc.default_value
                    mat.diffuse_color = (c[0], c[1], c[2], 1.0)
    for ch in arm.children:
        if "Uniform" in ch.name and ch.data and ch.data.materials:
            for m in ch.data.materials:
                if m:
                    m.diffuse_color = (0.04, 0.04, 0.05, 1.0)

    rig = cast_rig.CastRig()
    poses = json.load(open(POSE_LIB_PATH, encoding="utf-8"))["poses"]

    gym_bag_src = bpy.data.objects.get("Men Gym bag on bench")
    gym_towel_src = bpy.data.objects.get("Dgym_lockers_Clean towel.003")
    gym_db_src = bpy.data.objects.get("Dgym_posing_Hex dumbbell 5kg")
    dryer_r = bpy.data.objects.get("D4ap_HairDryer_Men")
    dryer_l = bpy.data.objects.get("D4ap_HairDryer_Men_001")
    push_lever = bpy.data.objects.get("Cup push lever")

    def clone_mesh(src_obj, name):
        cp = src_obj.copy()
        cp.data = src_obj.data.copy()
        cp.name = name
        cp.parent = None
        cp.matrix_world = src_obj.matrix_world.copy()
        ep03_col.objects.link(cp)
        return cp

    # =========================================================================
    # CUT 1A (F1 - F72): 정수기 2L 삼다수 채우기 (병뚜껑 제거 + 상단 힌지 레버 + 수직 물줄기!)
    # =========================================================================
    print("[EP03 v4] Cut 1A (F1-F72): Water Dispenser ...")
    # Full, capped copies use the uncut water mesh. A copied Boolean would
    # otherwise still refer to the cutter in the bottle under the tap.
    def full_bottle(suffix, collection, location, yaw):
        b = duplicate_hierarchy(root_bottle, suffix, collection,
                                skip_substr=("Water_Stream", "Water_Fill_Cutter"))
        b.location = location
        b.rotation_euler = (0, 0, yaw)
        for ch in b.children:
            mod = ch.modifiers.get("WaterFillSlice")
            if mod:
                ch.modifiers.remove(mod)
        return b

    for idx, (bx, by, bz, rz) in enumerate([
        (5.48, -6.22, 0.0, 0.2),
        (5.33, -6.20, 0.0, -0.4),
        (5.42, -6.04, 0.0, 0.7),
        (5.26, -6.03, 0.0, -0.1),
    ]):
        b = full_bottle(f"Floor{idx+1}", ep03_col, (bx, by, bz), rz)
        key_visible(b, 1, True)
        key_visible(b, 73, False)

    # 5 fridge bottles — skip Water_Stream completely!
    fridge_col = bpy.data.collections.new("EP03_FridgeInterior")
    scene.collection.children.link(fridge_col)
    for idx, (bx, by) in enumerate([
        (-1.22, -2.46), (-1.22, -2.24), (-1.22, -2.02),
        (-1.04, -2.35), (-1.04, -2.13),
    ]):
        full_bottle(f"Fridge{idx+1}", fridge_col, ONEROOM_OFFSET + Vector((bx, by, .55)), math.pi / 2)

    # REMOVE bottle_cap on the active 5th filling bottle!
    for ch in list(root_bottle.children):
        if "bottle_cap" in ch.name.lower():
            bpy.data.objects.remove(ch, do_unlink=True)
            print("  Removed bottle_cap from filling bottle!")

    # The packaged bottle and tamper band also have solid end disks. Leave a
    # narrow rim on the uncapped copy so the stream can pass into its neck.
    import bmesh
    bpy.context.view_layer.update()
    for ch in root_bottle.children:
        rims = {'bottle_body': ((.289, .0135, .019, True),),
                'neck_ring': ((.282, .0165, 0, False), (.2855, .0165, .0035, True))}.get(ch.name)
        if not rims:
            continue
        local = root_bottle.matrix_world.inverted() @ ch.matrix_world
        inv = local.inverted()
        bm = bmesh.new()
        bm.from_mesh(ch.data)
        for z, bore, depth, top in rims:
            faces = [f for f in bm.faces if all(abs((local @ v.co).z - z) < .00001 for v in f.verts)]
            perimeter = {}
            for f in faces:
                for v in f.verts:
                    p = local @ v.co
                    if p.xy.length > bore:
                        perimeter[round(p.x, 6), round(p.y, 6)] = v
            outer = [perimeter[xy] for xy in sorted(perimeter, key=lambda p: math.atan2(p[1], p[0]))]
            if len(outer) < 3:
                raise ValueError(f'Missing rim on {ch.name} at {z} m')
            bmesh.ops.delete(bm, geom=faces, context='FACES_ONLY')
            inner, lower = [], []
            for v in outer:
                xy = (local @ v.co).xy.normalized() * bore
                inner.append(bm.verts.new(inv @ Vector((*xy, z))))
                if depth:
                    lower.append(bm.verts.new(inv @ Vector((*xy, z - depth))))
            for i in range(len(outer)):
                j = (i + 1) % len(outer)
                rim = (outer[i], outer[j], inner[j], inner[i])
                bm.faces.new(rim if top else rim[::-1])
                if depth:
                    bm.faces.new((inner[i], inner[j], lower[j], lower[i]))
        for edge in list(bm.edges):
            if not edge.link_faces:
                bm.edges.remove(edge)
        bm.to_mesh(ch.data)
        bm.free()

    # Locate exact cold nozzle world position from scene_gym
    nozzle_obj = bpy.data.objects.get("Steel nozzle") or bpy.data.objects.get("Tap escutcheon")
    if nozzle_obj:
        n_mn, n_mx = world_bbox(nozzle_obj)
        nozzle_tip = Vector(((n_mn.x + n_mx.x) * 0.5, (n_mn.y + n_mx.y) * 0.5, n_mn.z))
    else:
        nozzle_tip = Vector((5.96, -6.14, 0.94))
    print(f"  Nozzle tip world: {nozzle_tip}")

    # Rebuild push_lever with TOP-HINGED pivot so it flips 90 deg forward horizontally!
    if push_lever:
        l_mn, l_mx = world_bbox(push_lever)
        hinge_loc = Vector(((l_mn.x + l_mx.x) * 0.5, (l_mn.y + l_mx.y) * 0.5, l_mx.z))
        lever_pivot = bpy.data.objects.new("EP03_Lever_TopHinge", None)
        ep03_col.objects.link(lever_pivot)
        lever_pivot.location = hinge_loc
        # Rest transform in hinge space, independent of depsgraph update order.
        wm = push_lever.matrix_world.copy()
        push_lever.parent = lever_pivot
        push_lever.matrix_parent_inverse = Matrix.Identity(4)
        push_lever.matrix_basis = Matrix.Translation(-hinge_loc) @ wm
        # Animate 90 deg forward (+Y) flip up -> hold -> flip back down!
        key_loc_rot(lever_pivot, 1, hinge_loc, (0.0, 0.0, 0.0))
        key_loc_rot(lever_pivot, 12, hinge_loc, (math.radians(88), 0.0, 0.0))
        key_loc_rot(lever_pivot, 58, hinge_loc, (math.radians(88), 0.0, 0.0))
        key_loc_rot(lever_pivot, 66, hinge_loc, (0.0, 0.0, 0.0))

    # Anchor the mouth and swing the base toward the person, clear of the drip tray.
    c1_pos = Vector((nozzle_tip.x + .035, nozzle_tip.y + .385, 0))
    to_person = Vector((c1_pos.x - nozzle_tip.x, c1_pos.y - nozzle_tip.y, 0)).normalized()
    bottle_rot = Quaternion((to_person.y, -to_person.x, 0), math.radians(33))
    mouth_local = Vector((0.0, 0.0, 0.289))
    mouth = nozzle_tip - Vector((0, 0, .035))
    bottle_fill_loc = mouth - bottle_rot @ mouth_local
    root_bottle.location = bottle_fill_loc
    root_bottle.rotation_euler = bottle_rot.to_euler()
    key_visible(root_bottle, 1, True)
    key_visible(root_bottle, 73, False)

    # Detach Water_Stream from tilted bottle -> place strictly VERTICAL (world Z-axis!) from nozzle_tip down into bottle!
    if water_stream:
        water_stream.parent = None
        water_stream.driver_remove("scale", 2)
        water_stream.location = nozzle_tip
        water_stream.rotation_euler = Euler((0.0, 0.0, 0.0), "XYZ")
        water_stream.scale = (.65, .65, nozzle_tip.z - mouth.z + .008)
        water_stream.hide_viewport = True
        water_stream.hide_render = True
        water_stream.keyframe_insert("hide_viewport", frame=1)
        water_stream.keyframe_insert("hide_render", frame=1)
        water_stream.hide_viewport = False
        water_stream.hide_render = False
        water_stream.keyframe_insert("hide_viewport", frame=13)
        water_stream.keyframe_insert("hide_render", frame=13)
        water_stream.hide_viewport = True
        water_stream.hide_render = True
        water_stream.keyframe_insert("hide_viewport", frame=59)
        water_stream.keyframe_insert("hide_render", frame=59)

    if water_cutter:
        # A level surface in a tilted bottle: move the plane up its axis,
        # counter-rotate it and cover the entire volume above the plane.
        water_cutter.driver_remove("location", 2)
        water_cutter.rotation_euler = bottle_rot.inverted().to_euler()
        water_cutter.scale = (3, 3, 1.3)
        for frame, height in ((1, .07), (13, .07), (58, .248)):
            water_cutter.location.z = height
            water_cutter.keyframe_insert("location", index=2, frame=frame)

    # Aim from the actual palm/finger pads; hand_l and hand_r are wrist bones.
    hand_sites = {}
    for side in ('l', 'r'):
        to_hand = arm.data.bones['hand_' + side].matrix_local.inverted()
        knuckles = [to_hand @ arm.data.bones[f'{d}_01_{side}'].head_local
                    for d in ('index', 'middle', 'ring', 'pinky')]
        hand_sites[side] = (sum(knuckles, Vector()) * (.70 / 4) + Vector((0, 0, -.012))
                            if side == 'l' else to_hand @ arm.data.bones['index_03_r'].tail_local)

    def tap_hand(frame, side, contact, fingers, back):
        y = fingers.normalized()
        x = y.cross(back).normalized()
        orient = Matrix((x, y, x.cross(y))).transposed().to_quaternion()
        hand = arm.pose.bones['hand_' + side]
        upper = hand.parent.parent
        wrist = contact - orient @ (hand_sites[side] * arm.matrix_world.to_scale().x)
        pole = arm.matrix_world @ upper.head + Vector((.36 if side == 'l' else -.36, .08, -.40))
        cast_rig.set_limb_target(arm, hand.name, wrist, pole, orient)
        for bone in (upper.parent, upper, hand.parent, hand):
            bone.keyframe_insert('rotation_quaternion', frame=frame, group=bone.name)
        for digit in ('index', 'middle', 'ring', 'pinky', 'thumb'):
            for joint in range(1, 4):
                bone = arm.pose.bones[f'{digit}_{joint:02}_{side}']
                if side == 'l' and digit == 'thumb' and joint == 1:
                    # Oppose the other fingers across the near face of the bottle.
                    rest = bone.bone.matrix_local
                    bind = (rest.inverted() @ arm.data.bones['thumb_02_l'].head_local).normalized()
                    basis = orient @ (hand.bone.matrix_local.inverted() @ rest).to_quaternion()
                    aim = basis.inverted() @ bottle_rot @ Vector((-1, -.20, .10))
                    bone.rotation_quaternion = bind.rotation_difference(aim.normalized())
                else:
                    curl = {'index': 1.3, 'middle': 1.4, 'ring': 1.3, 'pinky': 1}.get(digit, 0)
                    bend = (10, 35, 31)[joint - 1] * curl if side == 'l' else 0
                    if digit == 'thumb':
                        bend = (9, 12, 8)[joint - 1] if side == 'l' else 3
                    bone.rotation_quaternion = Quaternion((-1, 0, 0), math.radians(bend))
                bone.keyframe_insert('rotation_quaternion', frame=frame, group=bone.name)

    grip = bottle_fill_loc + bottle_rot @ Vector((.052, .019, .151))
    for frame, glance, release in ((1, 15, 0), (6, 16, 0), (12, 18, 0), (20, 19, 0),
                                   (38, 22, 1), (55, 18, 0), (58, 18, 0), (62, 16, 0),
                                   (66, 15, 0), (72, 12, 1)):
        set_cut_pose(rig, poses, arm, frame, 'stand', c1_pos, math.radians(-12), stable=True,
                     deltas={'spine_01': (14, 0, 0), 'spine_02': (22, 0, 0), 'head': (glance, 0, 0)})
        tap_hand(frame, 'l', grip, bottle_rot @ Vector((0, -1, 0)), bottle_rot @ Vector((1, 0, 0)))
        if push_lever:
            tip = lever_pivot.matrix_world @ Vector((-.012, .003, -.055))
            tip += Vector((-.064, .08, -.055)) * release
            tap_hand(frame, 'r', tip, Vector((1, -.25, .06)), Vector((0, .12, 1)))
    _set_key_interp(arm, 72, 'CONSTANT')

    cam_1a = make_camera('Cam_1A', (4.04, -6.12, 1.10), (5.91, -5.99, .77), lens=33, col=ep03_col)
    aim_camera(cam_1a, 1, (4.04, -6.12, 1.10), (5.91, -5.99, .77), lens=33)
    aim_camera(cam_1a, 72, (4.15, -6.13, 1.08), (5.93, -5.99, .78), lens=34)

    # =========================================================================
    # CUT 1B (F73 - F108): 원룸 냉장고 문 열면 삼다수 5통 칼각!
    # =========================================================================
    print("[EP03 v4] Cut 1B (F73-F108): Oneroom Fridge ...")
    if or_fridge and or_fridge_door:
        # The source cabinet is solid. Use its existing enamel panel mesh for
        # the liner and shelves, keeping the original exterior and freezer in place.
        lo, hi = world_bbox(or_fridge)
        d0, d1 = world_bbox(or_fridge_door)
        extent = hi - lo
        cabinet = or_fridge.matrix_world.copy()

        def fridge_panel(name, a, b, turn=None, obj=None):
            if obj is None:
                obj = bpy.data.objects.new('EP03_Fridge_' + name, or_fridge.data)
                fridge_col.objects.link(obj)
            factors = [(b[i] - a[i]) / extent[i] for i in range(3)]
            world = (Matrix.Translation(Vector(a)) @ Matrix.Diagonal(Vector((*factors, 1)))
                     @ Matrix.Translation(-lo) @ cabinet)
            obj.matrix_world = turn @ world if turn is not None else world

        x0, x1, y0, y1 = lo.x, hi.x, lo.y, hi.y
        fridge_panel('Back', lo, (x0 + .035, y1, hi.z), obj=or_fridge)
        fridge_panel('LeftWall', (x0, y0, lo.z), (x1, y0 + .025, hi.z))
        fridge_panel('RightWall', (x0, y1 - .025, lo.z), (x1, y1, hi.z))
        fridge_panel('Floor', (x0, y0 + .025, lo.z), (x1, y1 - .025, d0.z + .019))
        fridge_panel('Freezer', (x0, y0 + .025, d1.z), (x1, y1 - .025, hi.z))
        fridge_panel('Shelf', (x0 + .035, y0 + .024, .532), (x1 - .008, y1 - .024, .55))

        # The low-Y stile carries the handle; the opposite edge is the hinge.
        hinge = Vector((x1 + .002, d1.y - .002, d0.z))
        swing = Matrix.Translation(hinge) @ Matrix.Rotation(math.radians(100), 4, 'Z') @ Matrix.Translation(-hinge)
        for part in (or_fridge_door, bpy.data.objects['OR_Recessed handle']):
            part.matrix_world = swing @ part.matrix_world.copy()
        # The two shallow door bins also show which face of the open door is inside.
        for i, z in enumerate((.235, .665)):
            l, r = d0.y + .045, d1.y - .055
            front = d0.x - .070
            fridge_panel(f'Bin{i}Base', (front, l, z), (d0.x + .004, r, z + .012), swing)
            fridge_panel(f'Bin{i}Lip', (front, l, z + .012), (front + .009, r, z + .060), swing)
            for j, y in enumerate((l, r - .010)):
                fridge_panel(f'Bin{i}End{j}', (front + .009, y, z + .012), (d0.x, y + .010, z + .060), swing)

    c1b_pos = ONEROOM_OFFSET + Vector((0.55, -0.80, 0.0))
    set_cut_pose(rig, poses, arm, 73, "stand", c1b_pos, math.radians(-120), constant_jump=True)
    set_cut_pose(rig, poses, arm, 108, "stand", c1b_pos, math.radians(-120))
    cam_1b = make_camera("Cam_1B", ONEROOM_OFFSET + Vector((.92, -2.07, 1.00)),
                         ONEROOM_OFFSET + Vector((-.97, -2.12, .60)), lens=36, col=ep03_col)

    # =========================================================================
    # CUT 2 (F109 - F192): Kimodo high-shelf reach and carry.
    # =========================================================================
    import numpy as np
    from bpy_extras import anim_utils

    print('[EP03] Cut 2: take one towel from the high shelf')
    motion = KIMODO_MOTIONS / 'cut2_high_shelf'
    if not all((motion / f).is_file() for f in ('local_rotations_xyzw.f32', 'root_positions.f32')):
        km.run_kmd_generate('A person stands upright facing forward with arms at their sides, reaches up '
                            'with the left hand to a high shelf at head height, takes down a folded towel '
                            'with the left hand, and holds it still in front of the chest. Their feet stay planted.',
                            84, 20, 42, motion)
    scene.frame_set(108)
    entry = {b.name: (b.rotation_quaternion.copy(), b.location.copy()) for b in arm.pose.bones}
    scene.frame_set(109)
    source_count = (motion / 'root_positions.f32').stat().st_size // 12
    km.apply_kimodo_to_armature(arm, motion, start_frame=109, speed=source_count / 84,
                                world_loc=(9.06, -11.29, 0), rot_z=0, lock_xy=True, arm_clearance_deg=4)

    def smooth01(t):
        t = min(1., max(0., t))
        return t * t * (3 - 2*t)

    def key_fingers(side, frame, amount):
        hand_rest = arm.data.bones['hand_' + side].matrix_local
        for digit in ('index', 'middle', 'ring', 'pinky', 'thumb'):
            for i in range(3):
                b = arm.pose.bones[f'{digit}_{i+1:02}_{side}']
                axis, bend = Vector((-1, 0, 0)), (55, 72, 43)[i]
                if digit == 'thumb':
                    rel = (hand_rest.inverted() @ b.bone.matrix_local).to_quaternion()
                    oppose = Vector((-.75 if side == 'l' else .75, .28, -.62))
                    axis = rel.inverted() @ (rel @ Vector((0, 1, 0))).cross(oppose).normalized()
                    bend = (38, 24, 18)[i]
                b.rotation_quaternion = Quaternion(axis, math.radians(bend * amount))
                b.keyframe_insert('rotation_quaternion', frame=frame, group=b.name)

    # Start with 1B's actual standing pose, in this camera's set. Redistribute the
    # native samples by hand travel so the fast part of the reach gets more screen time.
    hand = arm.pose.bones['hand_l']
    pad = hand_sites['l']  # knuckle pad in hand space, not the tiny wrist-bone tail
    cost, reach, last = [0.], [], None
    for fr in range(109, 193):
        scene.frame_set(fr)
        if fr < 118:
            t = smooth01((fr - 109) / 9)
            for b in arm.pose.bones:
                src = b.rotation_quaternion.copy()
                q = entry[b.name][0].slerp(src, t)
                q.make_compatible(src)
                b.rotation_quaternion = q
                if b.parent is None:
                    b.location = entry[b.name][1].lerp(b.location, t)
            key_all_bones(arm, fr)
            bpy.context.view_layer.update()
        sites = [arm.matrix_world @ hand.matrix @ pad,
                 arm.matrix_world @ arm.pose.bones['hand_r'].head,
                 arm.matrix_world @ arm.pose.bones['head'].head]
        reach.append(sites[0].y)
        if last is not None:
            step = max((a-b).length for a, b in zip(sites, last))
            cost.append(cost[-1] + math.hypot(.021, step))
        last = sites
    pick = int(np.argmin(reach))
    grab = 109 + round(83 * cost[pick] / cost[-1])
    clock = np.interp(cost, [0, cost[pick], cost[-1]], [109, grab, 192])
    # Leave nine frames for the native wrist to settle with the towel at chest height.
    clock = np.interp(clock, [109, grab, 188, 192], [109, grab, 183, 192])
    for i in range(pick-5, 84):
        key_fingers('l', 109+i, .61 * smooth01((i-pick+5)/6))
    anim = arm.animation_data
    curves = anim_utils.action_get_channelbag_for_slot(anim.action, anim.action_slot).fcurves
    for fc in curves:
        if fc.data_path.startswith('pose.bones['):
            for k in fc.keyframe_points:
                if 109 <= k.co.x <= 192:
                    i = round(k.co.x)-109
                    k.co_ui.x = float(clock[i])
                    k.interpolation = 'CONSTANT' if i == 83 else 'LINEAR'
            fc.update()
    _set_key_interp(arm, 192, 'CONSTANT')
    scene.frame_set(grab)
    at_grab = arm.matrix_world @ hand.matrix
    contact = at_grab @ pad

    # Mount the existing two-tier shelf on the free locker-room wall for this shot.
    # The white top towel stays supported by the next fold, with a corner overhanging.
    towel = bpy.data.objects['Dgym_lockers_Clean towel.010']
    below = bpy.data.objects['Dgym_lockers_Clean towel.009']
    shelf = towel.parent
    shelf_home, shelf_rot = shelf.location.copy(), shelf.rotation_euler.copy()
    top_home = towel.location.copy()
    key_loc_rot(shelf, 1, shelf_home, shelf_rot, constant=True)
    mount = (contact.x - .079 - top_home.x, -12.249, contact.z - top_home.z)
    key_loc_rot(shelf, 109, mount, (0, 0, 0), constant=True)
    key_loc_rot(shelf, 193, shelf_home, shelf_rot, constant=True)
    scene.frame_set(grab)
    rest = towel.matrix_world.translation.copy()
    rest.y = contact.y - .096
    rest.z += world_bbox(below)[1].z - world_bbox(towel)[0].z
    for fr, loc in ((1, top_home), (109, shelf.matrix_world.inverted() @ rest), (193, top_home)):
        towel.location = loc
        towel.keyframe_insert('location', frame=fr)
        _set_key_interp(towel, fr, 'CONSTANT')
    held = towel.constraints.new('CHILD_OF')
    held.name = 'Take the top towel at contact'
    held.target, held.subtarget = arm, hand.name
    held.inverse_matrix = at_grab.inverted()
    for fr, influence in ((grab-1, 0.), (grab, 1.), (193, 0.)):
        held.influence = influence
        held.keyframe_insert('influence', frame=fr)
        _set_key_interp(towel, fr, 'CONSTANT')
    print(f'[Cut 2] contact F{grab}: hand {tuple(round(v,4) for v in contact)}')
    cam_2 = make_camera('Cam_2', (10.96, -11.76, 1.56), (9.10, -11.66, 1.31), lens=33, col=ep03_col)
    scene.frame_set(192)

    # =========================================================================
    # CUT 3 (F193 - F282): 원룸 침대 (이불 제거 + 처음부터 매트리스 밀착 + 베개 높이 재조정!)
    # =========================================================================
    print("[EP03 v4] Cut 3 (F193-F282): Oneroom Mattress + Pillow Fit (No Duvet) ...")
    # Measure exact mattress top Z from Storage Bed / mattress meshes in oneroom
    mattress_z = 0.42
    for o in oneroom_objs:
        if o.type == "MESH" and ("bed" in o.name.lower() or "mattress" in o.name.lower() or "sheet" in o.name.lower()):
            mn, mx = world_bbox(o)
            if mx.z > mattress_z and mx.z < 0.65:
                mattress_z = mx.z
    print(f"  Measured mattress top Z: {mattress_z:.3f}")
    # Character lies flat ON mattress (back touches mattress_z, ~0.11m torso half-thickness -> z = mattress_z + 0.11)
    lie_pos = ONEROOM_OFFSET + Vector((0.95, 0.58, mattress_z + 0.10))
    scene.frame_set(193)
    set_cut_pose(
        rig, poses, arm, 193, "stand", lie_pos, 0.0,
        root_tilt=(math.radians(-89.5), 0.0),
        deltas={
            "lowerarm_l": (0, 0, 0),
            "lowerarm_r": (0, 0, 0),
            "thigh_l": (0, 0, 6), "thigh_r": (0, 0, -6),
            "head": (4, 0, 10),
        },
        constant_jump=True, stable=True,
    )
    # Subtle relaxed breathing + gentle head turn while sleeping peacefully
    set_cut_pose(
        rig, poses, arm, 240, "stand", lie_pos, 0.0,
        root_tilt=(math.radians(-89.5), 0.0),
        deltas={
            "spine_02": (-2, 0, 0),
            "lowerarm_l": (0, 0, 0),
            "lowerarm_r": (0, 0, 0),
            "thigh_l": (0, 0, 6), "thigh_r": (0, 0, -6),
            "head": (4, 0, 18),
        },
        stable=True,
    )
    set_cut_pose(
        rig, poses, arm, 282, "stand", lie_pos, 0.0,
        root_tilt=(math.radians(-89.5), 0.0),
        deltas={
            "lowerarm_l": (0, 0, 0),
            "lowerarm_r": (0, 0, 0),
            "thigh_l": (0, 0, 6), "thigh_r": (0, 0, -6),
            "head": (4, 0, 14),
        },
        stable=True,
    )
    # Fit pillow directly UNDER the lying character's actual head!
    if or_pillow:
        scene.frame_set(193)
        head_w = arm.matrix_world @ ((arm.pose.bones["head"].head + arm.pose.bones["head"].tail) * 0.5)
        p_mn, p_mx = world_bbox(or_pillow)
        p_ctr = (p_mn + p_mx) * 0.5
        # Flatten pillow slightly & place so its top kisses the back of the head (head_w.z - 0.08)
        or_pillow.scale.z *= 0.55
        bpy.context.view_layer.update()
        p_mn, p_mx = world_bbox(or_pillow)
        target_pillow_top = head_w.z - 0.075
        or_pillow.location.x += (head_w.x - (p_mn.x + p_mx.x) * 0.5)
        or_pillow.location.y += (head_w.y - (p_mn.y + p_mx.y) * 0.5)
        or_pillow.location.z += (target_pillow_top - p_mx.z)
        print(f"  Aligned pillow under head_w={head_w} -> top_z={target_pillow_top:.3f}")

    cam_3 = make_camera("Cam_3", ONEROOM_OFFSET + Vector((-0.95, 0.35, 1.48)),
                        ONEROOM_OFFSET + Vector((0.95, 1.55, mattress_z + 0.14)), lens=32.0, col=ep03_col)
    aim_camera(cam_3, 193, ONEROOM_OFFSET + Vector((-0.95, 0.35, 1.48)),
               ONEROOM_OFFSET + Vector((0.95, 1.55, mattress_z + 0.14)), lens=32.0)
    aim_camera(cam_3, 282, ONEROOM_OFFSET + Vector((-0.78, 0.55, 1.54)),
               ONEROOM_OFFSET + Vector((0.95, 1.62, mattress_z + 0.14)), lens=35.0)

    # =========================================================================
    # CUT 4A (F283 - F324): 멀티탭 3연타 — 케이블 3개 끝단이 각 기기 포트에 정확히 꽂힘!
    # =========================================================================
    print("[EP03 v4] Cut 4A (F283-F324): Power Strip with EXACT Cable-Port Connections ...")
    strip_base = Vector((4.60, -6.32, 0.005))
    # Rotate strip 180 deg around Z so cables extend toward +Y (into room, facing camera cleanly!)
    rot_180 = Matrix.Rotation(math.pi, 3, "Z")
    key_loc_rot(root_strip, 283, strip_base, (0.0, 0.0, math.pi), constant=True)

    # 1st tap: PowerBank at its exact original plugged-in relative position!
    pb_plugged = strip_base + (rot_180 @ pb_rel)
    key_visible(root_pb, 1, False)
    key_visible(root_pb, 283, True)
    key_loc_rot(root_pb, 283, pb_plugged, (0.0, 0.0, math.pi), constant=True)
    # Also reveal Cable_1 at F283, Cable_2 at F297, Cable_3 at F311!
    for ch in root_strip.children:
        if "Cable_1" in ch.name:
            key_visible(ch, 1, False, skip_substr=())
            key_visible(ch, 283, True, skip_substr=())
        elif "Cable_2" in ch.name:
            key_visible(ch, 1, False, skip_substr=())
            key_visible(ch, 297, True, skip_substr=())
        elif "Cable_3" in ch.name:
            key_visible(ch, 1, False, skip_substr=())
            key_visible(ch, 311, True, skip_substr=())

    # 2nd tap: AirPodsCase at its exact original plugged-in relative position!
    ap_plugged = strip_base + (rot_180 @ ap_rel)
    key_visible(root_airpods, 1, False)
    key_visible(root_airpods, 297, True)
    key_loc_rot(root_airpods, 297, ap_plugged, (0.0, 0.0, math.pi), constant=True)

    # 3rd tap: Galaxy S25 Ultra plugged directly onto Cable_3_SpareCoiled_PlugEnd!
    scene.frame_set(311)
    c3_plug = bpy.data.objects.get("Cable_3_SpareCoiled_PlugEnd")
    if c3_plug:
        c3_mn, c3_mx = world_bbox(c3_plug)
        plug3_w = (c3_mn + c3_mx) * 0.5
    else:
        plug3_w = strip_base + Vector((-0.14, 0.15, 0.006))
    # Lay phone flat on floor so its bottom USB-C port meets plug3_w!
    key_visible(phone_root, 1, False)
    key_visible(phone_root, 311, True)
    key_loc_rot(phone_root, 311, plug3_w + Vector((0.0, 0.075, 0.008)), (math.radians(-90), 0.0, 0.0), constant=True)

    cam_4a = make_camera("Cam_4A", strip_base + Vector((0.0, 0.52, 0.52)),
                         strip_base + Vector((0.0, 0.14, 0.01)), lens=40.0, col=ep03_col)

    # =========================================================================
    # CUT 4B (F325 - F396): two standing curls from the exercise viewer.
    # =========================================================================
    print('[EP03] Cut 4B: transfer both arms and grips from the viewer')
    viewer = REPO / 'promo/renders/v5_hands_viewer'
    base = json.loads((viewer / 'human_v5/base.json').read_text(encoding='utf-8'))
    clip = (viewer / 'human_v5/dumbbell_curl.bin').read_bytes()
    equipment = json.loads((viewer / 'data/dumbbell_curl.json').read_text(encoding='utf-8'))
    # The viewer animates skinned vertices (WGP2 unsigned 16-bit time deltas) and
    # separate column-major handle matrices. It does not contain local bone keys.
    n, nv = map(int, np.frombuffer(clip, '<u4', 2, 4))
    if clip[:4] != b'WGP2' or nv != base['vertices'] or len(clip) != 40 + n*4 + n*nv*6:
        raise ValueError('Unexpected viewer curl point cache')
    lo, step = np.frombuffer(clip, '<f4', 6, 16).reshape(2, 3)
    phases = np.frombuffer(clip, '<f4', n, 40)
    if not np.allclose(phases, equipment['acts']):
        raise ValueError('Curl hand and handle phases differ')
    deltas = np.frombuffer(clip, '<u2', offset=40+n*4).reshape(n, nv, 3)
    points = lo + np.cumsum(deltas, axis=0, dtype=np.uint16) * step
    bind_pts = np.asarray(base['rest']).reshape(nv, 3)
    joints, weights = np.asarray(base['joints']), np.asarray(base['weights'])

    def viewer_bone(name):
        # Rigid fit to the eight vertices most strongly bound to this segment.
        w = ((joints == base['bone_names'].index(name)) * weights).sum(axis=1)
        idx = w >= np.partition(w, -8)[-8] - 1e-6
        a, b = bind_pts[idx], points[:, idx].astype(float)
        ac, bc = a.mean(axis=0), b.mean(axis=1)
        u, _, vt = np.linalg.svd((b-bc[:, None]).transpose(0, 2, 1) @ (a-ac))
        u[:, :, -1] *= np.linalg.det(u @ vt)[:, None]  # rotation, never reflection
        rotations = u @ vt
        qs = [Matrix(m).to_quaternion() for m in rotations]
        for prev, q in zip(qs, qs[1:]):
            q.make_compatible(prev)
        first = rotations[0]
        fit = Matrix(first).to_4x4()
        fit.translation = Vector(bc[0] - first @ ac)
        return qs, fit @ rig.motion_source['rest'][name]

    c4_pos, yaw = Vector((-1.20, -8.20, 0)), math.radians(10)
    for fr in (325, 396):
        set_cut_pose(rig, poses, arm, fr, 'stand', c4_pos, yaw, stable=True)
    scene.frame_set(325)
    for side, handle_name in (('l', 'dumbbell_handle'), ('r', 'dumbbell_handle.001')):
        names = [part+'_'+side for part in ('upperarm', 'lowerarm', 'hand')]
        tracks = [viewer_bone(name) for name in names]
        # Recover the handle centre and shaft axis in the viewer's palm space.
        # The gym prop's shaft runs along Y; the viewer mesh's shaft runs along Z.
        handle = next(o for o in equipment['objects'] if o['name'] == handle_name)['m'][0]
        in_hand = tracks[-1][1].inverted()
        db = clone_mesh(gym_db_src, 'EP03_Curl_DB_' + side.upper())
        db.location = in_hand @ Vector(handle[12:15])
        axis = in_hand.to_quaternion() @ Vector(handle[8:11])
        db.rotation_mode = 'QUATERNION'
        db.rotation_quaternion = axis.to_track_quat('Y', 'Z')
        follow = db.constraints.new('CHILD_OF')
        follow.name = 'Viewer palm grip'
        follow.target, follow.subtarget = arm, names[-1]
        follow.inverse_matrix = Matrix.Identity(4)
        for fr, on in ((1, False), (325, True), (397, False)):
            key_visible(db, fr, on)

        bones = [arm.pose.bones[name] for name in names]
        clavicle = bones[0].parent.matrix.to_quaternion()
        # The cast shorts are wider than the viewer mesh. Keep the elbow in a fixed
        # position just clear of them; curl a little farther to still reach the shoulder.
        clearance = Quaternion((0, 1, 0), math.radians(-6 if side == 'l' else 6))
        fore = bones[2].bone.head_local - bones[1].bone.head_local
        lower_track = tracks[1][0]
        curl_axis = (lower_track[0] @ fore).cross(lower_track[-1] @ fore).normalized()
        previous = [b.rotation_quaternion.copy() for b in bones]
        for fr in range(325, 397):
            # Four half-strokes with a short ease at each reversal. The 65 viewer
            # phases run bottom-to-top; the return must retrace the same path.
            t = 1 - abs(((fr-325)*4/71) % 2 - 1)
            ramp = .16
            if t < ramp: phase = t*t/(2*ramp*(1-ramp))
            elif t > 1-ramp: phase = 1 - (1-t)**2/(2*ramp*(1-ramp))
            else: phase = (t-ramp/2)/(1-ramp)
            p = float(np.interp(phase, phases, np.arange(n)))
            i = min(int(p), n-2)
            parent = clavicle
            fore_clearance = clearance @ Quaternion(curl_axis, math.radians(20) * phase)
            for j, (bone, (qs, _)) in enumerate(zip(bones, tracks)):
                # Fix the upper arms to the recorded starting direction. Transfer
                # forearm flexion and wrist supination in armature space below them.
                turn = qs[0] if j == 0 else qs[i].slerp(qs[i+1], p-i)
                bind = bone.bone.matrix_local.to_quaternion()
                absolute = (clearance if j == 0 else fore_clearance) @ turn @ bind
                local = bind.inverted() @ bone.parent.bone.matrix_local.to_quaternion() @ parent.inverted() @ absolute
                local.normalize()
                local.make_compatible(previous[j])
                bone.rotation_quaternion = previous[j] = local
                bone.keyframe_insert('rotation_quaternion', frame=fr, group=bone.name)
                parent = absolute
        for fr in (325, 396):
            key_fingers(side, fr, .93)
    _set_key_interp(arm, 396, 'CONSTANT')
    cam_4b = make_camera('Cam_4B', (-.29, -10.18, 1.40), (-1.27, -8.27, 1.19), lens=34, col=ep03_col)
    scene.frame_set(396)

    # =========================================================================
    # CUT 5 (F397 - F492): 샤워실 세면대 속옷 손빨래 (Kimodo cut5_wash + 속옷 손 추적!)
    # =========================================================================
    print("[EP03] Cut 5 (F397-F492): wash, inspect, wash")
    scene.frame_set(397)
    km.apply_kimodo_to_armature(
        arm, KIMODO_MOTIONS / "cut5_wash", start_frame=397, speed=120.0 / 96.0,
        world_loc=(10.77, -10.47, 0.0), rot_z=math.pi * 0.5,
        lock_xy=True, arm_clearance_deg=6.0, constant_entry=True,
    )

    def ease(f, a, b):
        t = min(1.0, max(0.0, (f - a) / (b - a)))
        return t * t * (3 - 2 * t)

    # Play the captured bend in reverse on the way back down to the basin.
    # All body keys already exist; sample the whole channel before replacing any of them.
    from bpy_extras import anim_utils
    anim = arm.animation_data
    channels = anim_utils.action_get_channelbag_for_slot(anim.action, anim.action_slot)
    def wash_time(f):
        if f <= 450: return 397 + 88 * (f - 397) / 53
        if f <= 460: return 485 + 7 * ease(f, 450, 460)
        if f <= 481: return 492 - 81 * ease(f, 460, 481)
        return 411 + (f - 481)
    for fc in channels.fcurves:
        if fc.data_path.startswith('pose.bones['):
            keys = [k for k in fc.keyframe_points if 397 <= k.co.x <= 492]
            values = [fc.evaluate(wash_time(k.co.x)) for k in keys]
            for k, value in zip(keys, values):
                k.co_ui.y = value
            fc.update()

    # The tiny hand bone ends at the wrist. Locate the pad from the actual knuckles;
    # local +Y runs down the fingers, local -Z faces out through the palm skin.
    pads = {}
    for side in ('l', 'r'):
        rest = arm.data.bones['hand_' + side].matrix_local.inverted()
        knuckles = [rest @ arm.data.bones[f'{d}_01_{side}'].head_local
                    for d in ('index', 'middle', 'ring', 'pinky')]
        pads[side] = sum(knuckles, Vector()) * (0.70 / 4) + Vector((0, 0, -0.012))

    def palm(side):
        return arm.matrix_world @ arm.pose.bones['hand_' + side].matrix @ pads[side]

    def hand_frame(fingers, back):
        y = Vector(fingers).normalized()
        x = y.cross(Vector(back)).normalized()
        return Matrix((x, y, x.cross(y))).transposed().to_quaternion()

    def place_hand(fr, side, contact, orientation, grip):
        hand = arm.pose.bones['hand_' + side]
        upper = hand.parent.parent
        sgn = 1 if side == 'l' else -1
        wrist = contact - orientation @ (pads[side] * arm.matrix_world.to_scale().x)
        shoulder = arm.matrix_world @ upper.head
        pole = shoulder + Vector((-0.16, sgn * 0.38, -0.40))
        cast_rig.set_limb_target(arm, hand.name, wrist, pole, orientation)
        for bone in (upper.parent, upper, hand.parent, hand):
            bone.keyframe_insert('rotation_quaternion', frame=fr, group=bone.name)
        # Curl toward the palm; the thumb opposes the fingers rather than bending with them.
        for digit in ('index', 'middle', 'ring', 'pinky', 'thumb'):
            for joint in range(1, 4):
                bone = arm.pose.bones[f'{digit}_{joint:02}_{side}']
                axis = Vector((-1, 0, 0))
                bend = (55, 72, 43)[joint - 1]
                if digit == 'thumb':
                    rel = hand.bone.matrix_local.inverted() @ bone.bone.matrix_local
                    direction = rel.to_quaternion() @ Vector((0, 1, 0))
                    axis = rel.to_quaternion().inverted() @ direction.cross(Vector((-sgn * .75, .28, -.62))).normalized()
                    bend = (38, 24, 18)[joint - 1]
                bone.rotation_quaternion = Quaternion(axis, math.radians(bend * grip))
                bone.keyframe_insert('rotation_quaternion', frame=fr, group=bone.name)

    # The sewn shell has one waist and two continuous leg openings. Workbench
    # uses MATERIAL, so the elastic, its woven stripe and the hems are face slots.
    def jersey_material(name, rgb, knit=False, thread_axis=None):
        m = bpy.data.materials.new('C5_' + name)
        m.diffuse_color = (*rgb, 1)
        m.roughness = .90
        m.use_nodes = True
        nodes, link = m.node_tree.nodes, m.node_tree.links.new
        bs = next(n for n in nodes if n.type == 'BSDF_PRINCIPLED')
        bs.inputs['Base Color'].default_value = m.diffuse_color
        bs.inputs['Roughness'].default_value = .83
        bs.inputs['Sheen Weight'].default_value = .16 if knit else .10
        if not knit:
            return m
        # Panel UVs are in metres (apart from atlas scaling), fixed to the yarn
        # when the cloth bunches. Curved courses cross vertical wales at ~1 mm.
        uv = nodes.new('ShaderNodeTexCoord').outputs['UV']
        sep = nodes.new('ShaderNodeSeparateXYZ'); link(uv, sep.inputs[0])
        def calc(op, a, b=None):
            n = nodes.new('ShaderNodeMath'); n.operation = op
            for i, v in enumerate((a,b)):
                if isinstance(v, (float,int)): n.inputs[i].default_value = v
                elif v is not None: link(v, n.inputs[i])
            return n.outputs[0]
        wale = calc('COSINE', calc('MULTIPLY', sep.outputs['X'], 2*math.pi*.94/.00125))
        course = calc('MULTIPLY', sep.outputs['Y'], 2*math.pi*.60/.00105)
        yarn = calc('COSINE', calc('ADD', course, calc('MULTIPLY', wale, 1.75)))
        fiber = nodes.new('ShaderNodeTexNoise'); link(uv, fiber.inputs['Vector'])
        fiber.inputs['Scale'].default_value = 580; fiber.inputs['Detail'].default_value = 2.0
        height = calc('ADD', calc('MULTIPLY', wale, .22), calc('MULTIPLY', yarn, .37))
        height = calc('ADD', height, calc('MULTIPLY', fiber.outputs['Fac'], .25))
        bump = nodes.new('ShaderNodeBump'); bump.inputs['Strength'].default_value = .23
        bump.inputs['Distance'].default_value = .00035
        link(height, bump.inputs['Height']); link(bump.outputs['Normal'], bs.inputs['Normal'])
        dye = nodes.new('ShaderNodeTexNoise'); link(uv, dye.inputs['Vector'])
        dye.inputs['Scale'].default_value = 60; dye.inputs['Detail'].default_value = 3
        shade = calc('ADD', calc('MULTIPLY', dye.outputs['Fac'], .74),
                     calc('MULTIPLY', calc('ADD', height, .63), .20))
        ramp = nodes.new('ShaderNodeValToRGB')
        for e, gain in zip(ramp.color_ramp.elements, (.70, 1.25)):
            e.color = tuple(c*gain for c in rgb) + (1,)
        link(shade, ramp.inputs[0]); link(ramp.outputs[0], bs.inputs['Base Color'])
        link(calc('ADD', .73, calc('MULTIPLY', fiber.outputs['Fac'], .19)), bs.inputs['Roughness'])
        if thread_axis is not None:
            # 3.2 mm lockstitches follow the pattern: across the hem, down the fly.
            axis,metres=thread_axis
            wave=calc('COSINE',calc('MULTIPLY',sep.outputs[axis],2*math.pi*metres/.0032))
            stitch=nodes.new('ShaderNodeValToRGB'); stitch.color_ramp.interpolation='EASE'
            for e,pos in zip(stitch.color_ramp.elements,(.25,.62)): e.position=pos
            link(calc('ADD',.5,calc('MULTIPLY',.5,wave)),stitch.inputs[0])
            mix=nodes.new('ShaderNodeMixRGB'); link(stitch.outputs[0],mix.inputs[0]); link(ramp.outputs[0],mix.inputs[1])
            mix.inputs[2].default_value=(.037,.085,.074,1); link(mix.outputs[0],bs.inputs['Base Color'])
            raised=nodes.new('ShaderNodeBump'); raised.inputs['Strength'].default_value=.40; raised.inputs['Distance'].default_value=.00024
            link(stitch.outputs[0],raised.inputs['Height']); link(bump.outputs['Normal'],raised.inputs['Normal']); link(raised.outputs['Normal'],bs.inputs['Normal'])
            m.diffuse_color=tuple(v*1.22 for v in rgb)+(1,)
        return m

    def sew_boxers():
        from math import sin, cos, exp, pi, sqrt
        bottle=(.017,.061,.054); hem=(.016,.053,.047)
        mats = [jersey_material('Bottle_green_jersey',bottle,True),
                jersey_material('Graphite_elastic',(.010,.012,.013),True),
                jersey_material('Silver_knit_stripe',(.32,.35,.33)),
                jersey_material('Folded_hem',hem,True),
                jersey_material('Hem_lockstitch',hem,True,('X',.94)),
                jersey_material('Fly_underlap',(.016,.055,.049),True),
                jersey_material('Fly_lockstitch',bottle,True,('Y',.60))]
        rows = (0,.0018,.010,.0123,.0153,.021,.027,.029,.031,.035,.042,.053,
                .067,.084,.101,.118,.134,.147,.159,.171,.182,.194,.207,
                .214,.216,.2172,.221,.2222,.228,.230)
        us = (0,.038,.08,.13,.18,.225,.239,.249,.26,.27,.29,.32,.37,.44,.51,
              .58,.65,.72,.79,.85,.90,.94,.968,.988,1.)
        crotch = .171
        verts, faces, slots, atlas, unique = [], [], [], [], {}
        def vertex(co):
            k = tuple(round(n,7) for n in co)
            if k not in unique:
                unique[k] = len(verts); verts.append(k)
            return unique[k]
        def panel(sign, face, u, depth):
            t = depth/.230; leg = ease(depth, crotch, .230)
            outer = .180 + .008*sin(pi*min(1,t*1.02))**1.4 + .022*t - .007*leg
            inner = .024*leg
            # A curved overlapping fly edge on the front; the back is one panel.
            cut = .25 - (.17 if sign > 0 else .10)*ease(depth,.082,.171)
            w = (u*cut/.25 if u < .25 else cut+(u-.25)*(1-cut)/.75) if face < 0 else u
            w = u + (w-u)*ease(depth,.029,.05)*(1-ease(depth,.17,.206))
            w = 1.0 if u == 1.0 else max(0.0, min(1.0, w))
            x = sign*(inner+(outer-inner)*w)
            arc = sqrt(max(0,1-w*w)); band = 1-ease(depth,.028,.042)
            # Gather the front and back together at the two real pinch sites.
            grip = 1-.88*exp(-((abs(x)-.158)/.021)**2)*(1-ease(depth,.029,.070))
            pouch = exp(-((x/.058)**2+((depth-.128)/.060)**2))
            bulk = (.019 + .010*sin(pi*t) + (.016*pouch if face < 0 else .002))*grip
            scallop = (.0047*sin(118*x+12*depth)+.0031*sin(226*x+1.3*sin(30*x)-28*depth))*exp(-((depth-.050)/.027)**2)
            longfold = .0038*sin(57*x+17*depth+.7*sin(28*depth)) + .0015*sin(106*x-33*depth)
            # An asymmetric lip casts the fly shadow without a second coplanar surface.
            fly = (.0027*exp(-((u-.237)/.020)**2)*ease(depth,.031,.052)
                   *(1-ease(depth,.150,.179)) if face < 0 and sign > 0 else 0)
            y = face*arc*(bulk+(scallop+longfold)*(1-band)+fly)
            # The rear lip is higher; the inside hems hang lower than the outseams.
            sag = (.011*(1-w*w) + (.006 if face < 0 else -.003)*arc)*(1-t)**2
            z = -depth-sag-.015*(1-w)**1.8*t*t + face*.004*arc*t*t + .0025*sin(27*x+8*depth)*t
            z += (.011 if face<0 else -.003)*arc*ease(depth,.185,.230)*(.35+.65*exp(-((w-.16)/.32)**2))
            return (x,y,z)
        def add(indices, slot, uv):
            faces.append(indices); slots.append(slot); atlas.append(uv)
        grids = {}
        for sign in (-1,1):
            for face in (-1,1):
                grid = [[vertex(panel(sign,face,u,d)) for u in us] for d in rows]
                grids[sign,face] = grid
                for j,(d0,d1) in enumerate(zip(rows,rows[1:])):
                    d=(d0+d1)/2
                    for i,(u0,u1) in enumerate(zip(us,us[1:])):
                        u=(u0+u1)/2
                        ix=[grid[j][i],grid[j][i+1],grid[j+1][i+1],grid[j+1][i]]
                        slot = (2 if .0123<d<.0153 else 1) if d<.029 else 0
                        if d>.214: slot=4 if (.216<d<.2172 or .221<d<.2222) else 3
                        if face<0 and .035<d<.171:
                            if .239<u<.249: slot=6
                            if sign>0 and .249<u<.26 and .067<d<.16: slot=5
                        if .171<d<.194 and u<.13: slot=3
                        if sign!=face: ix.reverse()
                        add(ix,slot,[((.25 if face<0 else .75)+verts[v][0]/.94,
                                      .08-verts[v][2]/.60) for v in ix])
            # Saddle: both inseams share just the crosswise crotch edge; from
            # here down each front joins its own back, never the opposite leg.
            for j in range(rows.index(crotch),len(rows)-1):
                a,b=grids[sign,-1],grids[sign,1]
                ix=[a[j][0],a[j+1][0],b[j+1][0],b[j][0]]
                if sign>0: ix.reverse()
                add(ix,3,[(.62+.17*sign+verts[v][1]/.94,.54-verts[v][2]/.60) for v in ix])
        me=bpy.data.meshes.new('C5_sewn_panels'); me.from_pydata(verts,[],faces); me.update()
        ob=bpy.data.objects.new('BoxerBriefs_C5',me); ep03_col.objects.link(ob); ob.parent=root_underwear
        for m in mats: me.materials.append(m)
        uv=me.uv_layers.new(name='Pattern')
        for poly,slot,coords in zip(me.polygons,slots,atlas):
            poly.material_index=slot; poly.use_smooth=True
            for i,co in zip(poly.loop_indices,coords): uv.data[i].uv=co
        ob.shape_key_add(name='Hanging from the elastic')
        scrunched=ob.shape_key_add(name='Gathered between the palms')
        for p,(x,y,z) in zip(scrunched.data,verts):
            t=max(0,min(1,-z/.245)); wave=sin(2*pi*t+.5*sin(23*x))
            flap=exp(-(x/.115)**2)
            p.co=(x*(.32+.10*sin(pi*t))+.008*sin(27*x+4*t)*t,
                  y*.78+.035*wave*t**.45+.009*sin(48*x-5*t)*t-.050*flap*ease(t,.25,1),
                  z*(.20+.17*flap)+.009*sin(3*pi*t)*sin(14*x+1)+.0025*sin(63*x)*t)
        sub=ob.modifiers.new('Soften the sewn folds','SUBSURF'); sub.levels=sub.render_levels=1
        lining=ob.modifiers.new('Jersey thickness and turned edges','SOLIDIFY'); lining.thickness=.00085; lining.offset=0
        return ob,scrunched

    old_shell = next(c for c in root_underwear.children if c.name.startswith('BoxerBriefs'))
    bpy.data.objects.remove(old_shell, do_unlink=True)
    fabric, scrunched = sew_boxers()
    suds = next(c for c in root_underwear.children if c.name.startswith('Soap_Foam'))
    key_visible(root_underwear, 1, False)
    key_visible(root_underwear, 397, True)
    key_visible(root_underwear, 493, False)
    scene.frame_set(397)
    # The background basin is capped with a flat porcelain disk. Open only the
    # basin used for washing so the hands can dip inside its lip in this shot.
    import bmesh
    basin_shell = bpy.data.objects['Vessel basin']
    basin_disk = bpy.data.objects['Vessel basin inside']
    basin_min, basin_max = world_bbox(basin_disk)
    basin = (basin_min + basin_max) * .5
    wash_bowl = clone_mesh(basin_shell, 'EP03_OpenWashBowl')
    wash_bowl.data.materials.append(basin_disk.data.materials[0])
    bm = bmesh.new()
    bm.from_mesh(wash_bowl.data)
    cap = max(bm.faces, key=lambda face: face.normal.z)
    rim = list(cap.verts)
    for v in bm.verts:
        factor = 1.10 if v.co.z > 0 else .76
        v.co.x *= factor
        v.co.y *= factor
    bm.faces.remove(cap)
    previous = rim
    for radius, level in ((.164, .060), (.151, .037), (.122, -.010), (.072, -.035)):
        ring = [bm.verts.new((v.co.x * radius / .176, v.co.y * radius / .176, level)) for v in rim]
        for i in range(len(rim)):
            face = bm.faces.new((previous[i-1], previous[i], ring[i], ring[i-1]))
            face.material_index = int(previous is not rim)
        previous = ring
    bm.faces.new(previous).material_index = 1
    bm.normal_update()
    bm.to_mesh(wash_bowl.data)
    bm.free()
    for obj, in_cut in ((basin_disk, False), (basin_shell, False), (wash_bowl, True)):
        for f, visible in ((1, not in_cut), (397, in_cut), (493, not in_cut)):
            key_visible(obj, f, visible)
    # Aim from the elbow, then roll the forearm around the elbow-to-wrist line.
    # The hand supplies only a small remaining turn. The original shared
    # place_hand() above is also used by the dryer in cut 6 and stays untouched.
    from mathutils.bvhtree import BVHTree
    digits = ('thumb','index','middle','ring','pinky')
    up = Vector((0,0,1))
    finger_bind = {}
    for side in 'lr':
        hand_rest = arm.data.bones['hand_'+side].matrix_local.inverted()
        for digit in digits:
            bones=[arm.pose.bones[f'{digit}_{i:02}_{side}'] for i in (1,2,3)]
            bind=[(hand_rest@b.bone.matrix_local).to_quaternion() for b in bones]
            joint=[hand_rest@b.bone.head_local for b in bones]+[hand_rest@bones[-1].bone.tail_local]
            finger_bind[side,digit]=(bones,bind,joint)

    def bend_digit(side, digit, fr, goal, bulge):
        # Three phalanges, fixed lengths, one smooth arc. Solve in hand space
        # so the thumb and index can land on opposite faces of the same band.
        bones,bind,joints=finger_bind[side,digit]
        vec=goal-joints[0]; axis=vec.normalized()
        bow=(bulge-axis*axis.dot(bulge)).normalized()
        lengths=[(b-a).length for a,b in zip(joints,joints[1:])]
        lo,hi=0.,1.90
        for _ in range(13):
            k=(lo+hi)*.5; angles=(0.,k,1.75*k)
            cx=sum(l*math.cos(a) for l,a in zip(lengths,angles))
            cy=sum(l*math.sin(a) for l,a in zip(lengths,angles))
            if math.hypot(cx,cy)>vec.length: lo=k
            else: hi=k
        lead=math.atan2(cy,cx); parent_delta=Quaternion()
        for i,(bone,a) in enumerate(zip(bones,angles)):
            direction=math.cos(lead-a)*axis+math.sin(lead-a)*bow
            rest=(joints[i+1]-joints[i]).normalized()
            # Carry roll from the preceding joint; avoid twisting a fingertip
            # merely because the neighboring phalanx points a different way.
            delta=(parent_delta@rest).rotation_difference(direction)@parent_delta
            local=bind[i].inverted()@parent_delta.inverted()@delta@bind[i]
            local.make_compatible(bone.rotation_quaternion)
            bone.rotation_quaternion=local; bone.keyframe_insert('rotation_quaternion',frame=fr,group=bone.name)
            parent_delta=delta

    # Seat each palm independently; a curled fingertip must not displace the entire hand.
    wash_skin=_safe_body_for(arm); wash_skin.data.calc_loop_triangles(); hand_samples={}
    for side in 'lr':
        group=wash_skin.vertex_groups['hand_'+side].index
        ids={v.index for v in wash_skin.data.vertices if any(w.group==group and w.weight>.4 for w in v.groups)}
        triangles=[tuple(t.vertices) for t in wash_skin.data.loop_triangles if all(i in ids for i in t.vertices)]
        edges={(min(a,b),max(a,b)) for tri in triangles for a,b in zip(tri,tri[1:]+tri[:1])}
        hand_samples[side]=(sorted(ids),triangles,edges)

    def place_wash_hand(fr,side,sign,grip,look,cloth_rot,phase,fold,center):
        hand=arm.pose.bones['hand_'+side]; lower=hand.parent; upper=lower.parent
        world=arm.matrix_world; wr=world.to_quaternion(); size=world.to_scale().x
        s=world@upper.head; l1=(world@lower.head-s).length; l2=(world@hand.head-world@lower.head).length
        gx,back=(cloth_rot@Vector(v) for v in ((1,0,0),(0,1,0)))
        raised=(.019,-.025,.016) if side=='l' else (.020,-.057,.018)
        offset=(gx*(sign*raised[0])+back*raised[1]+up*raised[2])*look+gx*(sign*.014*(1-look))
        pad=pads[side]; pinch=Vector((sign*.027,.068,-.046)); anchor=pad.lerp(pinch,look)
        pole=s+Vector((-.13,sign*.22,-.57))
        target_back=Vector((-.10,sign*.95,.24)).lerp(back*.80+gx*sign*.68,look)
        preferred=Vector((.76,-sign*.28,-.48)).lerp(up+Vector((.05,0,0)),look)
        orient=hand_frame(preferred,target_back)
        for _ in range(8):
            wrist=grip+offset-orient@(size*anchor)
            ray=wrist-s; length=ray.length; direction=ray.normalized()
            perp=pole-s; perp=(perp-direction*perp.dot(direction)).normalized()
            along=(l1*l1-l2*l2+length*length)/(2*length)
            elbow=s+direction*along+perp*math.sqrt(max(0,l1*l1-along*along))
            fore=(wrist-elbow).normalized()
            orient=hand_frame(fore.lerp(preferred.normalized(),.22),target_back)
        wrist=grip+offset-orient@(size*anchor)
        bind=(lower.bone.matrix_local.inverted()@hand.bone.matrix_local).to_quaternion()
        rest_axis=(hand.bone.matrix_local.to_quaternion().inverted()@
                   (hand.bone.head_local-lower.bone.head_local)).normalized()
        def world_rot(bone,q):
            orient_m=(wr.inverted()@q).to_matrix().to_4x4(); orient_m.translation=bone.head
            bone.matrix=orient_m; bpy.context.view_layer.update()
        def pose_arm(at):
            cast_rig._solve_limb(arm,hand.name,at,pole,None)
            fore=(world@hand.head-world@lower.head).normalized()
            straight=(orient@rest_axis).rotation_difference(fore)@orient
            straight=Quaternion(fore,math.radians(sign*(5+4*look)))@straight
            world_rot(lower,straight@bind.inverted()); world_rot(hand,orient)
        pose_arm(wrist)
        if fold is not None:
            bpy.context.view_layer.update(); sk=wash_skin.evaluated_get(bpy.context.evaluated_depsgraph_get())
            inv=cloth_rot.inverted(); ids,triangles,edges=hand_samples[side]
            pts={i:inv@(sk.matrix_world@sk.data.vertices[i].co-center) for i in ids}
            samples=list(pts.values())+[(pts[a]+pts[b]+pts[c])/3 for a,b,c in triangles]
            samples.extend((pts[a]+pts[b])*.5 for a,b in edges)
            offsets=[]; axis=Vector((-sign,0,0))
            for p in samples:
                rim=fold.ray_cast(Vector((sign*.28,p.y,p.z)),axis)[0]
                if rim is not None: offsets.append(sign*(rim.x-p.x)+.0003)
            out=max(-.060,max(offsets,default=0.))
            shift=gx*(sign*out*(1-ease(look,.16,.66)))
            if shift.length>.0001:
                wrist+=shift; offset+=shift; pose_arm(wrist)
        # The point on the elastic travels with the cloth as it unfolds. The
        # fingers curl around the upper edge, while the thumb stays in front.
        lift=ease(look,.12,.64)
        band=center+cloth_rot@Vector((sign*(.053+.105*look),0,-.001-.011*look))
        for i,d in enumerate(digits):
            across=(0,0,.017,.031,.044)[i]
            inset=((- .004 if side=='l' else -.010)-.002*math.sin(math.pi*look),
                   .005 if side=='l' else .0065,.013 if side=='l' else .015,.018,.020)[i]
            dz=(0,.001,-.008,-.016,-.022)[i]+.009*math.sin(math.pi*lift)
            finger=orient.inverted()@(band+gx*(sign*across)+back*inset+up*dz-wrist)/size
            bulge=Vector((0,1,.24))
            if i==0:
                bulge=Vector((sign*.65,-.05,-.85)).lerp(orient.inverted()@(-back*.85+up*.32+gx*sign*.27),look*.80)
            if lift<1 and fold is not None:
                # Seat the pads on the envelope of a fingertip-sized patch,
                # so a single ray cannot select a crease beneath another fold.
                level=(-.012,-.006,-.023,-.042,-.053)[i]
                xdest=sign*((.044,.046,.050,.049,.045)[i]+.108*look)
                origin=Vector((xdest,.005,.105) if i==0 else (xdest,-.175,level-.006*look))
                toward=Vector((0,0,-1) if i==0 else (0,1,0)); edge=Vector((0,1,0) if i==0 else (0,0,1))
                depths=[h.dot(toward) for a in (-.012,0,.012) for b in (-.011,0,.011)
                        if (h:=fold.ray_cast(origin+Vector((a,0,0))+edge*b,toward)[0]) is not None]
                depth=min(depths) if depths else fold.find_nearest(Vector((xdest,.012 if i==0 else -.040,level)))[0].dot(toward)
                clearance=(.004,.000 if side=='l' else -.003,-.002,.001,.005)[i]
                hit=origin+toward*(depth-origin.dot(toward)-clearance)
                press=orient.inverted()@(center+cloth_rot@hit-wrist)/size
                arc=orient.inverted()@(up*.92+gx*sign*.36 if i==0 else gx*sign*.80-back*.90)
                finger=press.lerp(finger,lift); bulge=arc.lerp(bulge,lift)
            bend_digit(side,d,fr,finger,bulge)
        for b in (upper,lower,hand): b.keyframe_insert('rotation_quaternion',frame=fr,group=b.name)
        return world@hand.matrix@anchor-offset

    check_frames={397,420,440,450,460,470,492}
    for fr in range(397,493):
        scene.frame_set(fr)
        look=ease(fr,429,450)*(1-ease(fr,460,481)); scrub=1-look
        phase=2*math.pi*(fr-397)/17
        center=basin+Vector((-.034-.177*look+.025*math.sin(phase)*scrub,
                             .009*math.sin(.5*phase)*scrub,
                             .016+.626*look+.006*math.cos(2*phase)*scrub))
        # X runs along the waistband; local -Y is its front. At inspection
        # the hems point down and the separated front/back lips face camera.
        yaw=math.radians(18+38*look); x=Vector((-math.sin(yaw),math.cos(yaw),0))
        x.z=.12*math.sin(phase)*scrub+.020*look; x.normalize()
        x=Quaternion(up,-.21*math.cos(phase)*scrub)@x
        y=up.cross(x).normalized(); rot=Matrix((x,y,x.cross(y))).transposed().to_quaternion()
        rot=rot@Quaternion((1,0,0),math.radians(12*scrub-8*look))
        scrunched.value=scrub; scrunched.keyframe_insert('value',frame=fr)
        fold=None
        if look<.66:
            bpy.context.view_layer.update(); fold=BVHTree.FromObject(fabric,bpy.context.evaluated_depsgraph_get())
        gathered=Vector((.073,0,-.020)); lifted=Vector((.158,0,-.012))
        actual=[]
        for side,sign in (('l',1),('r',-1)):
            point=gathered.lerp(lifted,look); point.x*=sign
            contact=center+rot@point
            actual.append(place_wash_hand(fr,side,sign,contact,look,rot,phase,fold,center))
        # Follow the actual skin/knuckle anchors, rather than a wrist midpoint.
        mid=(actual[0]+actual[1])*.5
        anchor=gathered.lerp(lifted,look); anchor.x=0
        key_loc_rot(root_underwear,fr,mid-rot@anchor,rot.to_euler(),(1,1,1))
        # Only a little lather clings to the gathered cloth. It drains as the
        # garment comes out; the fly and both hems stay visible on the hold.
        suds.location=(0,-.015,-.012); suds.scale=(.29*scrub,)*3
        suds.keyframe_insert('scale',frame=fr)
        if fr in check_frames:
            bpy.context.view_layer.update(); dg=bpy.context.evaluated_depsgraph_get()
            cloth=fabric.evaluated_get(dg); surf=BVHTree.FromObject(fabric,dg); inv=cloth.matrix_world.inverted()
            for side in 'lr':
                h=arm.pose.bones['hand_'+side]; f=h.parent
                neutral=(f.matrix@f.bone.matrix_local.inverted()@h.bone.matrix_local).to_quaternion()
                rel=neutral.rotation_difference(h.matrix.to_quaternion())
                fingertip=rel@Vector((0,1,0))
                flex=math.degrees(math.atan2(fingertip.z,fingertip.y))
                dev=math.degrees(math.atan2(fingertip.x,math.hypot(fingertip.y,fingertip.z)))
                twist=math.degrees(rel.to_swing_twist('Y')[1])
                def dist(p):
                    nearest=surf.find_nearest(inv@p)[0]
                    return ((cloth.matrix_world@nearest)-p).length*1000
                tips=[dist(arm.matrix_world@arm.pose.bones[d+'_03_'+side].tail) for d in ('thumb','index')]
                print(f'C5 F{fr} {side.upper()} flex={flex:+.1f} dev={dev:+.1f} twist={twist:+.1f} '
                      f'palm={dist(palm(side)):.1f}mm thumb/index={tips[0]:.1f}/{tips[1]:.1f}mm',flush=True)
                if abs(flex)>=60 or abs(dev)>=30 or abs(twist)>=50:
                    raise ValueError(f'Cut 5 wrist out of range: F{fr} {side}')
    sink_view, sink_aim = (11.35, -9.26, 1.78), (11.06, -10.47, 1.15)
    check_view, check_aim = (11.39, -9.26, 1.78), (10.96, -10.47, 1.43)
    cam_5 = make_camera('Cam_5', sink_view, sink_aim, lens=35, col=ep03_col)
    for fr, loc, target, lens in ((397, sink_view, sink_aim, 35), (429, sink_view, sink_aim, 35),
                                  (450, check_view, check_aim, 36), (460, check_view, check_aim, 36),
                                  (481, sink_view, sink_aim, 35)):
        aim_camera(cam_5, fr, loc, target, lens=lens)

    # =========================================================================
    # CUT 6 (F493 - F594): 공용 드라이기 1개 챙기기 (Kimodo cut6_dryer, 두리번 없음!)
    # =========================================================================
    print("[EP03] Cut 6 (F493-F594): reach, close, lift, stow")
    scene.frame_set(493)
    km.apply_kimodo_to_armature(
        arm, KIMODO_MOTIONS / "cut6_dryer", start_frame=493, speed=140.0 / 102.0,
        world_loc=(10.87, -9.075, 0.0), rot_z=math.pi * 0.5,
        lock_xy=True, arm_clearance_deg=7.0, constant_entry=True,
    )
    # Open a shot-local copy of the gym's nylon duffel. The bench placeholder is solid.
    c6_bag = duplicate_hierarchy(bpy.data.objects['Locker gym duffel bag'], 'C6', ep03_col,
                                 skip_substr=('strap band',))
    c6_bag.name = 'EP03_Bag_Cut6'
    # The actor stands where the vanity stool is normally parked. Stand it next
    # to his right foot and raise the telescoping seat, keeping the base on the floor.
    seat_rise = .11
    for part, rise in (('Stool base', 0), ('Stool post', seat_rise / 2), ('Stool cushion', seat_rise)):
        piece = bpy.data.objects[part]
        loc, scale = piece.location.copy(), piece.scale.copy()
        parent_axes = (piece.matrix_world @ piece.matrix_basis.inverted()).to_3x3()
        staged_loc = loc + parent_axes.inverted() @ Vector((-.20, -.15, rise))
        staged_scale = scale.copy()
        if part == 'Stool post':
            bottom, top = world_bbox(piece)
            staged_scale.z *= 1 + seat_rise / (top.z - bottom.z)
        for fr, position, size in ((1, loc, scale), (493, staged_loc, staged_scale), (595, loc, scale)):
            piece.location, piece.scale = position, size
            piece.keyframe_insert('location', frame=fr)
            piece.keyframe_insert('scale', frame=fr)
            _set_key_interp(piece, fr, 'CONSTANT')
    scene.frame_set(493)
    stool_min, stool_max = world_bbox(bpy.data.objects['Stool cushion'])
    c6_bag.location = Vector(((stool_min.x + stool_max.x) / 2,
                              (stool_min.y + stool_max.y) / 2, stool_max.z))
    c6_bag.rotation_euler = (0, 0, 0)
    c6_bag.scale = (1, 1.12, .95)  # room for the turned barrel and its curled cord
    bag_body = next(o for o in c6_bag.children if o.name.startswith('Duffel main body'))
    fabric_mat = bag_body.data.materials[0].copy()
    fabric_mat.name = 'EP03_BlueGrayDuffelNylon'
    fabric_mat.diffuse_color = (.16, .22, .27, 1)
    fabric_mat.node_tree.nodes.get('Principled BSDF').inputs['Base Color'].default_value = fabric_mat.diffuse_color
    bag_body.data.materials[0] = fabric_mat
    bm = bmesh.new()
    bm.from_mesh(bag_body.data)
    bm.faces.remove(max(bm.faces, key=lambda face: face.normal.z))
    bm.to_mesh(bag_body.data)
    bm.free()
    lining = bag_body.modifiers.new('Inside of opened bag', 'SOLIDIFY')
    lining.thickness = .008
    lining.offset = -1
    for strap in (o for o in c6_bag.children if o.name.startswith('Duffel handle')):
        # Lay the two handles outwards about their stitched ends, clear of the opening.
        ys = [p.co.y for spline in strap.data.splines for p in spline.points]
        sign = 1 if sum(ys) > 0 else -1
        pivot = Vector((0, sign * .095, .228))
        turn = Quaternion((1, 0, 0), math.radians(-117 * sign))
        strap.rotation_euler = turn.to_euler()
        strap.location = pivot - turn @ pivot
    key_visible(c6_bag, 1, False)
    key_visible(c6_bag, 493, True)
    key_visible(c6_bag, 595, False)

    scene.frame_set(493)
    rest_dryer = dryer_r.matrix_world.copy()
    # Grip the exposed front side of the tapered handle, between the barrel and holder.
    azimuth = math.radians(-35)
    radial = Vector((math.cos(azimuth), math.sin(azimuth), 0))
    hit, handle, _, _ = dryer_r.ray_cast(Vector((0, .0015, .005)) + .075 * radial, -radial)
    if not hit:
        raise ValueError('Cut 6: no dryer handle at grip height')
    on_counter = rest_dryer @ handle
    beside_handle = on_counter + .135 * (rest_dryer.to_3x3() @ radial) + Vector((-.035, 0, -.002))
    grip_frame = (Quaternion((0, 0, 1), azimuth) @ Quaternion((0, 1, 0), math.radians(20))
                  @ Quaternion((1, 0, 0), math.radians(40)) @ hand_frame((1, 0, 0), (0, -1, 0)))
    # Mount the resting ring below the fingers for this shot. Its position in other cuts is unchanged.
    holder = bpy.data.objects['D4ap_DryerHolster_Men']
    mount = holder.location.copy()
    parent_space = holder.matrix_world @ holder.matrix_basis.inverted()
    below_grip = parent_space.to_3x3().inverted() @ Vector((0, 0, -.042))
    for fr, loc in ((1, mount), (493, mount + below_grip), (595, mount)):
        holder.location = loc
        holder.keyframe_insert('location', frame=fr)
        _set_key_interp(holder, fr, 'CONSTANT')
    grab, seat, release = 520, 570, 574
    key_loc_rot(dryer_r, 493, rest_dryer.translation, rest_dryer.to_euler(), constant=True)
    key_loc_rot(dryer_r, grab, rest_dryer.translation, rest_dryer.to_euler(), constant=True)
    # The loose cable trails behind the grip as it comes through the narrow holster.
    # Keep the socket fixed and preserve the cross section of each ring of rubber.
    if dryer_r.data.users > 1:
        dryer_r.data = dryer_r.data.copy()
    mesh = dryer_r.data
    cord_ids = sorted({i for face in mesh.polygons
                       if mesh.materials[face.material_index].name.endswith('CordRubber') for i in face.vertices})
    if len(cord_ids) != 42 * 6:
        raise ValueError('Cut 6: the topology of the dryer cord has changed')
    dryer_r.shape_key_add(name='Basis')
    trailing = dryer_r.shape_key_add(name='Cord clears holster')
    rings = [cord_ids[i:i+6] for i in range(0, len(cord_ids), 6)]
    centers = [sum((mesh.vertices[i].co for i in ring), Vector()) / 6 for ring in rings]
    socket = centers[0]
    for j, ring in enumerate(rings):
        t = j / (len(rings) - 1)
        center = socket + Vector((.002 * math.sin(math.pi * t), .015 * t, -.105 * t))
        old_tangent = (centers[min(j+1, len(rings)-1)] - centers[max(j-1, 0)]).normalized()
        new_tangent = Vector((.002 * math.pi * math.cos(math.pi*t), .015, -.105)).normalized()
        follow = old_tangent.rotation_difference(new_tangent)
        for i in ring:
            vertex = mesh.vertices[i].co
            trailing.data[i].co = center + follow @ (vertex - centers[j]) if j else vertex
    for fr in range(grab, 540):
        trailing.value = ease(fr, grab, 524) * (1 - ease(fr, 532, 539))
        trailing.keyframe_insert('value', frame=fr)
    # Turn it flat as it travels. Land the lowest actual vertex on the lining and
    # center the *geometry* in the opening, allowing for the nozzle and curled cord.
    packed_turn = Quaternion((0, 1, 0), math.radians(45)) @ Quaternion((0, 0, 1), math.radians(-90))
    packed_q = packed_turn @ rest_dryer.to_quaternion()
    offsets = [packed_q @ (v.co - handle) for v in dryer_r.data.vertices]
    min_off = Vector(tuple(min(v[i] for v in offsets) for i in range(3)))
    max_off = Vector(tuple(max(v[i] for v in offsets) for i in range(3)))
    in_bag = c6_bag.location + Vector((-(min_off.x + max_off.x) / 2,
                                      -(min_off.y + max_off.y) / 2, .012 - min_off.z))
    above_bag = in_bag + Vector((.015, 0, .30))
    lifted = on_counter + Vector((-.075, -.020, .235))
    relax = Vector((-.012, .004, .058))
    # The second dryer is straightened around its heel while the left hand touches the nozzle.
    other_rest = dryer_l.matrix_world.copy()
    other_q = other_rest.to_quaternion()
    pivot = Vector((0, -.012, -.065))
    heel = other_rest @ pivot
    nozzle = min((v.co for v in dryer_l.data.vertices), key=lambda co: (co - Vector((-.019, -.077, .105))).length_squared).copy()
    previous_right_arm = {}
    for fr in range(493, 595):
        scene.frame_set(fr)
        lift = ease(fr, grab, 534)
        clear_ring = ease(lift, .73, 1)
        carry = ease(fr, 534, 551)
        lower = ease(fr, 551, seat)
        turn = Quaternion().slerp(packed_turn, ease(fr, 534, 553))
        target = Vector((10.99, -9.27, .995)).lerp(beside_handle, ease(fr, 493, 507))
        target = target.lerp(on_counter, ease(fr, 507, 517))
        # Feed the heel and cable up through the ring before carrying the dryer sideways.
        target += Vector((.016 * math.sin(math.pi * min(1, lift/.66)) - .075 * clear_ring,
                          -.020 * clear_ring, .235 * lift))
        target += (above_bag - lifted) * carry + (in_bag - above_bag) * lower
        target.z += .060 * math.sin(math.pi * carry)
        let_go = ease(fr, release, 584)
        target += relax * let_go
        orient = hand_frame((.68, .08, -.72), (0, -1, 0)).slerp(grip_frame, ease(fr, 493, 510))
        orient = Quaternion((1, 0, 0), math.radians(-48) * let_go) @ turn @ orient
        squeeze = .08 + .88 * ease(fr, 516, grab) - .90 * ease(fr, seat, release)
        place_hand(fr, 'r', target, orient, squeeze)
        # Both IK joints can give the same pose as q or -q. Interpolate the short
        # turn so neither the forearm nor the wrist flips between sampled poses.
        for name in ('lowerarm_r', 'hand_r'):
            bone = arm.pose.bones[name]
            q = bone.rotation_quaternion.copy()
            if name in previous_right_arm and q.dot(previous_right_arm[name]) < 0:
                q.negate()
                bone.rotation_quaternion = q
                bone.keyframe_insert('rotation_quaternion', frame=fr, group=name)
            previous_right_arm[name] = q
        tilt = math.radians(16) * (1 - ease(fr, 565, 580))
        other_rot = other_q @ Quaternion((1, 0, 0), tilt)
        other_loc = heel - other_rot @ pivot
        if fr in (493, 565, 580) or 565 < fr < 580:
            key_loc_rot(dryer_l, fr, other_loc, other_rot.to_euler(), constant=(fr == 493))
        if fr >= 530:
            left_base = palm('l')
            left_q = (arm.matrix_world @ arm.pose.bones['hand_l'].matrix).to_quaternion()
            touch = ease(fr, 541, 563) * (1 - ease(fr, 582, 594))
            contact = other_loc + other_rot @ nozzle
            neutral = Vector((11.035, -9.035, 1.025))
            left_base = left_base.lerp(neutral, ease(fr, 530, 541))
            left_orient = left_q.slerp(hand_frame((.96, -.22, -.12), (0, 1, .25)), touch)
            place_hand(fr, 'l', left_base.lerp(contact, touch), left_orient, .26 * touch)
        if fr in (grab, seat):
            bpy.context.view_layer.update()
            hand_world = arm.matrix_world @ arm.pose.bones['hand_r'].matrix
            if fr == grab:
                if (palm('r') - on_counter).length > .005:
                    raise ValueError(f'Cut 6 missed the dryer grip at F{fr}: {palm("r")} vs {on_counter}')
                inverse_grasp = hand_world.inverted()
                hand_to_dryer = inverse_grasp @ rest_dryer
            else:
                settled = hand_world @ hand_to_dryer
                key_loc_rot(dryer_r, seat, settled.translation,
                            settled.to_euler('XYZ', rest_dryer.to_euler('XYZ')), constant=True)
    # The rack and bag are stationary. Between them, use the evaluated hand at
    # every instant, including fractional frames and the last moment before landing.
    held = dryer_r.constraints.new('CHILD_OF')
    held.name = 'Right hand on dryer handle'
    held.target, held.subtarget = arm, 'hand_r'
    held.inverse_matrix = inverse_grasp
    # Take the weight during the first lift frame. At the closed-grip frame the
    # dryer still has its exact, untouched rack transform.
    for fr, influence in ((grab, 0.0), (grab + 1, 1.0), (seat, 0.0)):
        held.influence = influence
        held.keyframe_insert('influence', frame=fr)
        if fr != grab:
            _set_key_interp(dryer_r, fr, 'CONSTANT')
    cam_6 = make_camera('Cam_6', (11.18, -10.82, 1.73), (11.16, -9.35, 1.14), lens=32, col=ep03_col)
    aim_camera(cam_6, 493, (11.18, -10.82, 1.73), (11.16, -9.35, 1.14), lens=32)
    aim_camera(cam_6, 525, (11.20, -10.75, 1.71), (11.19, -9.35, 1.11), lens=34)
    # Pan along the counter, in front of the lockers, to see into the entire bag.
    for fr in (551, 594):
        aim_camera(cam_6, fr, (10.82, -10.64, 1.89), (10.86, -9.37, 1.13), lens=26)

    # =========================================================================
    # CUT 7A (F595 - F663): 덤벨 주머니에 절반 삽입 (Kimodo cut7a_pocket — 유일한 두리번!)
    # =========================================================================
    print("[EP03 v4] Cut 7A (F595-F663): Kimodo Dumbbell Steal + Half-Pocket Insert ...")
    c7a_pos = Vector((-2.72, -9.55, 0.0))
    km.apply_kimodo_to_armature(
        arm, KIMODO_MOTIONS / "cut7a_pocket",
        start_frame=595, speed=120.0 / 69.0,
        world_loc=c7a_pos, rot_z=0.0,
        lock_xy=True, arm_clearance_deg=7.0, constant_entry=True,
    )
    c7_db = clone_mesh(gym_db_src, "EP03_Pocket_Dumbbell")
    key_visible(c7_db, 1, False)
    key_visible(c7_db, 595, True)

    # F595..F638: Dumbbell follows hand_r while looking around & stuffing into right pocket
    # F639..F663: Dumbbell settles HALF-INSIDE right shorts pocket (pelvis local right-side offset)!
    for fr in range(595, 664):
        scene.frame_set(fr)
        if fr < 638:
            hr = arm.matrix_world @ arm.pose.bones["hand_r"].tail
            key_loc_rot(c7_db, fr, hr, (0.0, math.radians(70), 0.1), constant=(fr == 595))
        else:
            # Halfway embedded inside right shorts pocket (-X local to pelvis when facing -Y)
            pelvis_m = arm.matrix_world @ arm.pose.bones["pelvis"].matrix
            pocket_w = pelvis_m @ Vector((-0.145, -0.02, -0.06))
            key_loc_rot(c7_db, fr, pocket_w, (0.0, math.radians(82), 0.1))

    cam_7a = make_camera("Cam_7A", (-1.35, -8.10, 1.15), (-2.72, -9.55, 0.96), lens=30.0, col=ep03_col)

    # =========================================================================
    # CUT 7B (F664 - F735): Kimodo 연속 보행 + 덤벨 오른쪽 바지 주머니 절반 꽂힌 채 퇴장!
    # =========================================================================
    print("[EP03 v4] Cut 7B (F664-F735): Kimodo Confident Lopsided Exit Walk ...")
    c7b_start = Vector((-4.55, -4.30, 0.0))
    km.apply_kimodo_to_armature(
        arm, KIMODO_MOTIONS / "cut7b_walk",
        start_frame=664, speed=90.0 / 72.0,
        world_loc=c7b_start, rot_z=-math.pi * 0.5 + 0.30,
        lock_xy=False, arm_clearance_deg=8.0, constant_entry=True,
    )
    # Track dumbbell HALF-INSERTED in right pocket on EVERY single frame of the walk!
    for fr in range(664, 736):
        scene.frame_set(fr)
        pelvis_m = arm.matrix_world @ arm.pose.bones["pelvis"].matrix
        # Right pocket in pelvis space (embedded halfway inside shorts!)
        pocket_w = pelvis_m @ Vector((-0.145, -0.02, -0.06))
        p_rot = pelvis_m.to_euler("XYZ")
        key_loc_rot(c7_db, fr, pocket_w, (math.radians(82), 0.0, p_rot.z), constant=(fr == 664))

    cam_7b = make_camera("Cam_7B", (-3.60, -2.90, 1.30), (-5.20, -4.60, 0.96), lens=32.0, col=ep03_col)
    aim_camera(cam_7b, 664, (-3.60, -2.90, 1.30), (-5.00, -4.50, 0.96), lens=32.0)
    aim_camera(cam_7b, 735, (-5.00, -3.20, 1.30), (-8.10, -5.35, 0.96), lens=32.0)

    # Entrance glass double door swings OUTWARD so the character walks out through it (not through the wall)
    door_parts = [o for o in bpy.data.objects if o.type == "MESH" and o.parent is not None
                  and o.parent.name == "Door_MainEntrance"
                  and not any(k in o.name for k in ("jamb", "header", "threshold"))]
    hinges = {}
    for tag, hy in (("A", -6.27), ("B", -4.83)):
        h = bpy.data.objects.new(f"EP03_DoorHinge_{tag}", None)
        h.location = Vector((-7.55, hy, 0.0))
        ep03_col.objects.link(h)
        hinges[tag] = h
    bpy.context.view_layer.update()
    for o in door_parts:
        mn, mx = world_bbox(o)
        h = hinges["A" if (mn.y + mx.y) * 0.5 < -5.55 else "B"]
        mw = o.matrix_world.copy()
        o.parent = h
        o.matrix_world = mw
    for tag, sign in (("A", 1.0), ("B", -1.0)):
        h = hinges[tag]
        key_loc_rot(h, 1, h.location, (0, 0, 0), constant=True)
        key_loc_rot(h, 686, h.location, (0, 0, 0))
        key_loc_rot(h, 704, h.location, (0, 0, sign * math.radians(88)))

    # Bind cameras to timeline markers
    for fr, name, cam in [
        (1, "Cut1A_Water", cam_1a), (73, "Cut1B_Fridge", cam_1b),
        (109, "Cut2_Towel", cam_2), (193, "Cut3_Bed", cam_3),
        (283, "Cut4A_Strip", cam_4a), (325, "Cut4B_Curl", cam_4b),
        (397, "Cut5_Wash", cam_5), (493, "Cut6_Dryer", cam_6),
        (595, "Cut7A_Pocket", cam_7a), (664, "Cut7B_Exit", cam_7b),
    ]:
        m = scene.timeline_markers.new(name, frame=fr)
        m.camera = cam
    scene.camera = cam_1a

    # Hide all Water_Fill_Cutter boxes
    for o in bpy.data.objects:
        if "Water_Fill_Cutter" in o.name:
            o.hide_viewport = True
            o.hide_render = True

    OUT_BLEND.parent.mkdir(parents=True, exist_ok=True)
    bpy.ops.wm.save_as_mainfile(filepath=str(OUT_BLEND))
    print(f"[EP03 v4] Saved complete Kimodo-powered scene: {OUT_BLEND}")


if __name__ == "__main__":
    build_scene()
