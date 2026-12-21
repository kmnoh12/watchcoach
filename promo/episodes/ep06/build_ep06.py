"""Build EP06: Grandpa cable Angry Birds slingshot (swap-proof, 4s loop @ 30fps).

Usage:
  blender -b --factory-startup --python-exit-code 1 -P promo/episodes/ep06/build_ep06.py
  blender -b --factory-startup --python-exit-code 1 -P promo/episodes/ep06/build_ep06.py -- --render-stills
"""

import argparse
import json
import math
import sys
from pathlib import Path

import bpy
import numpy as np
from mathutils import Matrix, Quaternion, Vector

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / "promo/tools"))
import cast_rig  # noqa: E402

SCENE_GYM = REPO / "promo/scenes/scene_gym.blend"
GRANDPA_MODEL = REPO / "promo/models/extra_grandpa.blend"
OUT_BLEND = REPO / "promo/scenes/reels/ep06_grandpa_cable.blend"
OUT_DIR = REPO / "promo/episodes/ep06"
STILLS_DIR = OUT_DIR / "render/stills"
ACTION_NAME = "EP06_cable_angrybird"
ARM_NAME = "Extra_grandpa"

FPS = 30
FRAME_START = 1
FRAME_END = 120  # 4.0s loop (frame 120 == frame 1)

# Cable crossover tower pulley anchors (swivel center on slider front, Z=1.45m)
ANCHOR_R = Vector((-3.677, 1.400, 1.450))  # Grandpa's right side (-Y when facing +X)
ANCHOR_L = Vector((-3.677, 3.500, 1.450))  # Grandpa's left side (+Y when facing +X)

# Existing D-handle stirrup objects on the cable crossover sliders to remove (barehanded shot!)
CROSSOVER_HANDLE_NAMES = {
    "stirrup", "stirrup.001", "stirrup_grip", "stirrup_grip_cap1", "stirrup_grip_cap2",
    "stirrup.002", "stirrup.003", "stirrup_grip.001", "stirrup_grip_cap1.001", "stirrup_grip_cap2.001",
}

# Grandpa standing placement between the two towers facing +X (toward camera)
GRANDPA_POS = Vector((-3.660, 2.450, 0.000))
GRANDPA_ROT_Z = math.pi * 0.5  # Rest pose faces -Y; +90deg faces +X
MAX_LEAN_DEG = 54.0  # Clean plank lean angle verified by CastRig audit

# Key stills to render (540x960, no shadows, light preview)
STILL_FRAMES = [
    (1, "f001_start"),
    (22, "f022_mid_lean"),
    (42, "f042_bottom_pull"),
    (52, "f052_hang_peak"),
    (64, "f064_spring_up"),
    (74, "f074_overshoot_top"),
    (96, "f096_settle"),
    (120, "f120_loop_end"),
]


def remove_crossover_handles():
    """Remove existing D-handle stirrup attachments from the crossover sliders (barehanded grip)."""
    removed = []
    for name in CROSSOVER_HANDLE_NAMES:
        obj = bpy.data.objects.get(name)
        if obj is not None:
            bpy.data.objects.remove(obj, do_unlink=True)
            removed.append(name)
    return removed


def load_grandpa(collection, model_path=GRANDPA_MODEL):
    """Append Extra_grandpa armature, body, and attached accessories from model_path."""
    with bpy.data.libraries.load(str(model_path), link=False) as (src, dst):
        dst.objects = list(src.objects)
    arm = None
    appended = []
    for obj in dst.objects:
        if obj is None:
            continue
        collection.objects.link(obj)
        appended.append(obj)
        if obj.type == "ARMATURE":
            arm = obj
    if arm is None:
        raise RuntimeError(f"No armature found in {model_path}")
    arm.name = ARM_NAME
    return arm, appended


def find_palm_local_offset(arm, side):
    """Compute palm grip center in the local space of hand_<side> bone tail (bone-parented)."""
    hand = arm.data.bones[f"hand_{side}"]
    mid = arm.data.bones.get(f"middle_01_{side}")
    idx = arm.data.bones.get(f"index_01_{side}")
    pnk = arm.data.bones.get(f"pinky_01_{side}")
    if mid is not None:
        pts = [mid.head_local]
        if idx is not None:
            pts.append(idx.head_local)
        if pnk is not None:
            pts.append(pnk.head_local)
        knuckle = sum(pts, Vector((0, 0, 0))) / len(pts)
        palm_arm = hand.head_local.lerp(knuckle, 0.58)
    else:
        palm_arm = hand.head_local + Vector((0, -0.02, -0.035))
    bone_mat = hand.matrix_local.copy()
    bone_mat.translation = hand.tail_local
    return bone_mat.inverted() @ palm_arm


def make_bare_cable_material():
    mat = bpy.data.materials.get("EP06_SteelCable_Mat")
    if mat is None:
        mat = bpy.data.materials.new("EP06_SteelCable_Mat")
    if hasattr(mat, "node_tree") and mat.node_tree is None:
        mat.use_nodes = True
    bsdf = mat.node_tree.nodes.get("Principled BSDF") if mat.node_tree else None
    if bsdf:
        bsdf.inputs["Base Color"].default_value = (0.11, 0.11, 0.13, 1.0)
        bsdf.inputs["Metallic"].default_value = 0.85
        bsdf.inputs["Roughness"].default_value = 0.35
    return mat


def create_empty(name, location, collection, size=0.04):
    obj = bpy.data.objects.new(name, None)
    obj.empty_display_type = "SPHERE"
    obj.empty_display_size = size
    obj.location = location
    collection.objects.link(obj)
    return obj


def attach_hand_grip(arm, side, collection):
    """Create an empty parented to hand_<side> bone at the palm center."""
    name = f"EP06_HandGrip_{side.upper()}"
    old = bpy.data.objects.get(name)
    if old:
        bpy.data.objects.remove(old, do_unlink=True)
    grip = bpy.data.objects.new(name, None)
    grip.empty_display_type = "SPHERE"
    grip.empty_display_size = 0.02
    collection.objects.link(grip)
    grip.parent = arm
    grip.parent_type = "BONE"
    grip.parent_bone = f"hand_{side}"
    offset = find_palm_local_offset(arm, side)
    grip.matrix_parent_inverse = Matrix.Identity(4)
    grip.location = offset
    return grip


def create_cable(name, anchor_obj, mid_obj, grip_obj, mat, collection):
    """Create a 3-point hooked bare cable curve (zero handles/attachments)."""
    old = bpy.data.objects.get(name)
    if old:
        bpy.data.objects.remove(old, do_unlink=True)
    curve_data = bpy.data.curves.new(name, type="CURVE")
    curve_data.dimensions = "3D"
    curve_data.resolution_u = 16
    curve_data.bevel_depth = 0.0055  # 11mm diameter reads cleanly at 540x960 and 1080x1920
    curve_data.bevel_resolution = 4
    curve_data.fill_mode = "FULL"
    curve_data.materials.append(mat)

    spline = curve_data.splines.new("NURBS")
    spline.points.add(2)  # 3 points total: anchor, mid (sag), hand grip
    spline.use_endpoint_u = True
    spline.order_u = 3

    p0 = anchor_obj.matrix_world.translation
    p1 = mid_obj.matrix_world.translation
    p2 = grip_obj.matrix_world.translation
    for i, pt in enumerate((p0, p1, p2)):
        spline.points[i].co = (pt.x, pt.y, pt.z, 1.0)

    obj = bpy.data.objects.new(name, curve_data)
    collection.objects.link(obj)

    for idx, target in ((0, anchor_obj), (1, mid_obj), (2, grip_obj)):
        mod = obj.modifiers.new(name=f"Hook_{idx}", type="HOOK")
        mod.object = target
        mod.vertex_indices_set([idx])
        mod.matrix_inverse = target.matrix_world.inverted()

    return obj


def smoothstep(t):
    t = max(0.0, min(1.0, t))
    return t * t * (3.0 - 2.0 * t)


def ease_in_quad(t):
    t = max(0.0, min(1.0, t))
    return t * t


def ease_out_cubic(t):
    t = max(0.0, min(1.0, t))
    return 1.0 - (1.0 - t) ** 3


def motion_curve(frame):
    """Returns (lean_deg, head_nod_deg, knee_bend_deg) for a 1..120 seamless loop.

    lean_deg > 0: leaning BACKWARD toward -X (away from camera).
    lean_deg < 0: forward overshoot toward +X after elastic spring-up.
    """
    f = 1.0 if frame >= 120 else float(frame)

    if 1 <= f <= 42:
        # Gravity fall backward: slow start then accelerates
        u = (f - 1.0) / 41.0
        w = 0.35 * smoothstep(u) + 0.65 * ease_in_quad(u)
        lean = MAX_LEAN_DEG * w
        knee = 6.0 + 9.0 * w
        head_nod = -10.0 * w
    elif 42 < f <= 56:
        # Short comic hang / tension pause at bottom of slingshot
        u = (f - 42.0) / 14.0
        wobble = math.sin(u * math.pi * 2.0) * 1.5
        lean = MAX_LEAN_DEG + 2.5 * math.sin(u * math.pi) + wobble
        knee = 15.0
        head_nod = -11.0
    elif 56 < f <= 74:
        # Quick elastic spring UP (Angry Birds launch!)
        u = (f - 56.0) / 18.0
        w = ease_out_cubic(u)
        lean = MAX_LEAN_DEG + (-12.0 - MAX_LEAN_DEG) * w
        knee = 15.0 + (4.0 - 15.0) * w
        head_nod = -11.0 + 15.0 * w
    elif 74 < f <= 94:
        # Rebound gently after overshoot
        u = (f - 74.0) / 20.0
        w = smoothstep(u)
        lean = -12.0 + (5.5 - (-12.0)) * w
        knee = 4.0 + (7.5 - 4.0) * w
        head_nod = 4.0 + (-2.0 - 4.0) * w
    else:
        # Smooth settle back to exact frame 1 pose
        u = (f - 94.0) / 26.0
        w = smoothstep(u)
        lean = 5.5 * (1.0 - w)
        knee = 7.5 + (6.0 - 7.5) * w
        head_nod = -2.0 * (1.0 - w)

    return lean, head_nod, knee


def set_bone_world_rotation(arm, bone_name, target_quat_world):
    bpy.context.view_layer.update()
    b = arm.pose.bones[bone_name]
    inv_arm = arm.matrix_world.to_quaternion().inverted()
    mat = (inv_arm @ target_quat_world).to_matrix().to_4x4()
    mat.translation = b.head
    b.matrix = mat
    bpy.context.view_layer.update()


def build_animation(arm, grip_l, grip_r, mid_l, mid_r):
    """Keyframe 120-frame seamless loop on Extra_grandpa as EP06_cable_angrybird."""
    scene = bpy.context.scene
    scene.render.fps = FPS
    scene.render.fps_base = 1.0
    scene.frame_start = FRAME_START
    scene.frame_end = FRAME_END

    arm.animation_data_clear()
    action = bpy.data.actions.get(ACTION_NAME)
    if action:
        bpy.data.actions.remove(action)
    action = bpy.data.actions.new(name=ACTION_NAME)
    arm.animation_data_create()
    arm.animation_data.action = action

    for pb in arm.pose.bones:
        pb.rotation_mode = "QUATERNION"
        pb.location = (0, 0, 0)
        pb.rotation_quaternion = (1, 0, 0, 0)
        pb.scale = (1, 1, 1)
    bpy.context.view_layer.update()

    # Slightly narrower, natural stance (~0.34m between ankles instead of wide 0.50m A-pose)
    ankle_z = (arm.matrix_world @ arm.data.bones["foot_l"].head_local).z
    ankle_x = (arm.matrix_world @ arm.data.bones["foot_l"].head_local).x
    ankle_l_target = Vector((ankle_x, GRANDPA_POS.y + 0.17, ankle_z))
    ankle_r_target = Vector((ankle_x, GRANDPA_POS.y - 0.17, ankle_z))
    ankle_center = (ankle_l_target + ankle_r_target) * 0.5

    pelvis_rest = arm.matrix_world @ arm.data.bones["pelvis"].head_local
    pelvis_offset = pelvis_rest - ankle_center

    rest_arm_quat = arm.matrix_world.to_quaternion()
    rest_world_quats = {
        b.name: rest_arm_quat @ b.matrix_local.to_quaternion()
        for b in arm.data.bones
    }

    lean_axis = Vector((0.0, 1.0, 0.0))

    finger_bones = [
        "index_01", "index_02", "index_03",
        "middle_01", "middle_02", "middle_03",
        "ring_01", "ring_02", "ring_03",
        "pinky_01", "pinky_02", "pinky_03",
    ]
    curl_q = Quaternion((1, 0, 0), math.radians(-62.0))
    # Symmetric thumb wrap around the bare cable on both left and right hands
    thumb_01_l_q = Quaternion((0, 0, 1), math.radians(32.0)) @ Quaternion((1, 0, 0), math.radians(-30.0))
    thumb_01_r_q = Quaternion((0, 0, 1), math.radians(-32.0)) @ Quaternion((1, 0, 0), math.radians(-30.0))
    thumb_02_q = Quaternion((1, 0, 0), math.radians(-45.0))

    keyed_bones = [
        "pelvis", "spine_01", "spine_02", "spine_03", "neck_01", "head",
        "clavicle_l", "upperarm_l", "lowerarm_l", "hand_l",
        "clavicle_r", "upperarm_r", "lowerarm_r", "hand_r",
        "thigh_l", "calf_l", "foot_l",
        "thigh_r", "calf_r", "foot_r",
    ]
    for fb in finger_bones:
        keyed_bones.extend([f"{fb}_l", f"{fb}_r"])
    keyed_bones.extend(["thumb_01_l", "thumb_02_l", "thumb_03_l", "thumb_01_r", "thumb_02_r", "thumb_03_r"])

    for frame in range(FRAME_START, FRAME_END + 1):
        scene.frame_set(frame)
        lean_deg, head_nod_deg, knee_deg = motion_curve(frame)
        lean_rad = math.radians(-lean_deg)
        lean_q = Quaternion(lean_axis, lean_rad)

        for pb in arm.pose.bones:
            pb.location = (0, 0, 0)
            pb.rotation_quaternion = (1, 0, 0, 0)
            pb.scale = (1, 1, 1)
        bpy.context.view_layer.update()

        # 1. Pivot pelvis around ankle center as a stiff plank
        pelvis_target = ankle_center + (lean_q @ pelvis_offset)
        pelvis_pb = arm.pose.bones["pelvis"]
        inv_arm = arm.matrix_world.inverted()
        pelvis_mat = (inv_arm.to_quaternion() @ lean_q @ rest_world_quats["pelvis"]).to_matrix().to_4x4()
        pelvis_mat.translation = inv_arm @ pelvis_target
        pelvis_pb.matrix = pelvis_mat
        bpy.context.view_layer.update()

        # 2. Stiff plank spine with tiny elastic lag
        spine_lag = math.radians(-lean_deg * 0.04)
        for sname in ("spine_01", "spine_02", "spine_03"):
            sq = Quaternion(lean_axis, lean_rad + spine_lag)
            set_bone_world_rotation(arm, sname, sq @ rest_world_quats[sname])

        # 3. Head follows plank with slight momentum nod
        head_q = Quaternion(lean_axis, lean_rad + math.radians(head_nod_deg))
        set_bone_world_rotation(arm, "neck_01", head_q @ rest_world_quats["neck_01"])
        set_bone_world_rotation(arm, "head", head_q @ rest_world_quats["head"])

        # 4. Legs planted with slight knee bend
        for side, ankle_tgt in (("l", ankle_l_target), ("r", ankle_r_target)):
            thigh_h = arm.matrix_world @ arm.pose.bones[f"thigh_{side}"].head
            mid_leg = (thigh_h + ankle_tgt) * 0.5
            pole_knee = mid_leg + Vector((0.35 + 0.01 * knee_deg, 0.0, 0.05))
            cast_rig.set_limb_target(
                arm, f"foot_{side}",
                target_world=ankle_tgt,
                pole_world=pole_knee,
                rotation_world=rest_world_quats[f"foot_{side}"],
            )

        # 5. Arms spread wide & straight, hands locked onto cable lines
        for side, anchor in (("l", ANCHOR_L), ("r", ANCHOR_R)):
            shoulder_w = arm.matrix_world @ arm.pose.bones[f"upperarm_{side}"].head
            u_len = arm.data.bones[f"upperarm_{side}"].length
            l_len = arm.data.bones[f"lowerarm_{side}"].length
            max_reach = (u_len + l_len) * 0.965

            to_anchor = anchor - shoulder_w
            dist = to_anchor.length
            dir_v = to_anchor / dist if dist > 1e-5 else Vector((0, 1 if side == "l" else -1, 0))
            hand_target = shoulder_w + dir_v * min(max_reach, dist)
            pole_elbow = shoulder_w + dir_v * (max_reach * 0.5) + Vector((-0.18, 0.0, -0.35))

            hand_rot = lean_q @ rest_world_quats[f"hand_{side}"]
            cast_rig.set_limb_target(
                arm, f"hand_{side}",
                target_world=hand_target,
                pole_world=pole_elbow,
                rotation_world=hand_rot,
            )

            # Clean barehanded fist grip on both hands
            for fb in finger_bones:
                b = arm.pose.bones.get(f"{fb}_{side}")
                if b:
                    b.rotation_quaternion = curl_q
            tb1 = arm.pose.bones.get(f"thumb_01_{side}")
            if tb1:
                tb1.rotation_quaternion = thumb_01_l_q if side == "l" else thumb_01_r_q
            for tn in ("thumb_02", "thumb_03"):
                tb = arm.pose.bones.get(f"{tn}_{side}")
                if tb:
                    tb.rotation_quaternion = thumb_02_q

        bpy.context.view_layer.update()

        for bname in keyed_bones:
            pb = arm.pose.bones.get(bname)
            if pb is None:
                continue
            pb.keyframe_insert("rotation_quaternion", frame=frame, group=bname)
            if bname == "pelvis":
                pb.keyframe_insert("location", frame=frame, group=bname)

        # Cable midpoint sag: slack when upright, dead-straight taut when stretched back
        for anchor, grip, mid in (
            (ANCHOR_L, grip_l, mid_l),
            (ANCHOR_R, grip_r, mid_r),
        ):
            p_a = anchor
            p_g = grip.matrix_world.translation
            span = (p_g - p_a).length
            taut = max(0.0, min(1.0, (span - 0.44) / 0.34))
            sag = 0.12 * (1.0 - smoothstep(taut))
            mid.location = p_a.lerp(p_g, 0.5) + Vector((0.0, 0.0, -sag))
            mid.keyframe_insert("location", frame=frame)

    scene.frame_set(FRAME_START)
    return action


def build_camera(collection):
    """Create Cam_EP06_POV: vertical 9:16 handheld POV (~15deg off-center to show backward lean depth)."""
    cam_data = bpy.data.cameras.new("Cam_EP06_POV")
    cam_data.lens = 19.5
    cam_data.sensor_width = 36.0
    cam_data.clip_start = 0.05
    cam_data.clip_end = 100.0
    cam_obj = bpy.data.objects.new("Cam_EP06_POV", cam_data)
    collection.objects.link(cam_obj)

    # Slightly off-center handheld trainer POV: both towers & full body readable, backward slingshot reads clearly
    base_loc = Vector((-1.32, 1.82, 1.36))
    base_target = Vector((-3.92, 2.45, 1.04))

    scene = bpy.context.scene
    scene.render.resolution_x = 1080
    scene.render.resolution_y = 1920
    scene.render.resolution_percentage = 100
    scene.camera = cam_obj

    for frame in range(FRAME_START, FRAME_END + 1):
        f = 1.0 if frame == FRAME_END else float(frame)
        phase = (f - 1.0) / (FRAME_END - 1.0) * 2.0 * math.pi

        dx = 0.018 * math.sin(phase) + 0.006 * math.sin(4.0 * phase + 0.7)
        dy = 0.024 * math.sin(phase + 1.1) + 0.009 * math.sin(5.0 * phase + 0.3) + 0.004 * math.sin(7.0 * phase)
        dz = 0.014 * math.sin(2.0 * phase + 0.5) + 0.005 * math.cos(6.0 * phase)

        loc = base_loc + Vector((dx, dy, dz))
        lean_deg, _, _ = motion_curve(frame)
        lean_follow = Vector((-0.0045 * lean_deg, 0.0, -0.003 * lean_deg))
        target = base_target + lean_follow + Vector((0.0, dy * 0.4, dz * 0.3))

        cam_obj.location = loc
        direction = (target - loc).normalized()
        rot_quat = direction.to_track_quat("-Z", "Y")
        roll_rad = math.radians(0.6 * math.sin(phase + 0.4) + 0.25 * math.sin(4.0 * phase + 1.8))
        rot_quat = rot_quat @ Quaternion((0, 0, 1), roll_rad)
        cam_obj.rotation_mode = "QUATERNION"
        cam_obj.rotation_quaternion = rot_quat

        cam_obj.keyframe_insert("location", frame=frame)
        cam_obj.keyframe_insert("rotation_quaternion", frame=frame)

    return cam_obj


def evaluated_cable_end_center(cable_obj, grip_w, depsgraph):
    """Compute the true world-space center of the beveled cable tip nearest grip_w."""
    ev = cable_obj.evaluated_get(depsgraph)
    mesh = ev.to_mesh()
    try:
        verts = np.empty(len(mesh.vertices) * 3, dtype=np.float32)
        mesh.vertices.foreach_get("co", verts)
        verts = verts.reshape((-1, 3))
        mat = ev.matrix_world
        # Transform to world space
        world_pts = np.array([tuple(mat @ Vector(v)) for v in verts])
        dists = np.linalg.norm(world_pts - np.array(grip_w), axis=1)
        # Bevel resolution=4 gives a ring of 8 vertices around the cable centerline at the tip
        ring_idx = np.argsort(dists)[:8]
        tip_center = Vector(world_pts[ring_idx].mean(axis=0))
        min_surf_mm = float(dists[ring_idx[0]]) * 1000.0
        center_err_mm = (tip_center - grip_w).length * 1000.0
        return center_err_mm, min_surf_mm
    finally:
        ev.to_mesh_clear()


def verify_scene(arm, cable_l, cable_r, grip_l, grip_r):
    """Run CastRig audit, evaluated hand-on-cable distance check across all 120 frames, and loop check."""
    scene = bpy.context.scene
    body = cast_rig.body_for(arm)

    max_center_l_mm = 0.0
    max_center_r_mm = 0.0
    max_frame_l = 1
    max_frame_r = 1
    spans_l = []
    spans_r = []

    for frame in range(FRAME_START, FRAME_END + 1):
        scene.frame_set(frame)
        bpy.context.view_layer.update()
        depsgraph = bpy.context.evaluated_depsgraph_get()

        for side, cable, grip, anchor in (
            ("l", cable_l, grip_l, ANCHOR_L),
            ("r", cable_r, grip_r, ANCHOR_R),
        ):
            grip_w = grip.matrix_world.translation
            center_err_mm, _ = evaluated_cable_end_center(cable, grip_w, depsgraph)
            span_m = (grip_w - anchor).length
            if side == "l":
                spans_l.append(span_m)
                if center_err_mm > max_center_l_mm:
                    max_center_l_mm = center_err_mm
                    max_frame_l = frame
            else:
                spans_r.append(span_m)
                if center_err_mm > max_center_r_mm:
                    max_center_r_mm = center_err_mm
                    max_frame_r = frame

    audits = {}
    for frame in (1, 42, 52, 74, 120):
        scene.frame_set(frame)
        bpy.context.view_layer.update()
        audits[str(frame)] = cast_rig.audit(arm, body)

    scene.frame_set(1)
    bpy.context.view_layer.update()
    f1 = {pb.name: pb.matrix.copy() for pb in arm.pose.bones}
    scene.frame_set(120)
    bpy.context.view_layer.update()
    max_loop_diff = 0.0
    for pb in arm.pose.bones:
        diff = max(abs(pb.matrix[r][c] - f1[pb.name][r][c]) for r in range(4) for c in range(4))
        max_loop_diff = max(max_loop_diff, diff)

    # Self-intersection proximity check (hands/elbows vs torso & feet vs ground)
    torso_hits = []
    min_foot_z = 999.0
    for frame in (1, 42, 52, 74, 120):
        scene.frame_set(frame)
        bpy.context.view_layer.update()
        chest = arm.matrix_world @ arm.pose.bones["spine_02"].head
        for side in ("l", "r"):
            hw = arm.matrix_world @ arm.pose.bones[f"hand_{side}"].head
            if (hw - chest).length < 0.16:
                torso_hits.append((frame, side, round((hw - chest).length, 3)))
            fw = arm.matrix_world @ arm.pose.bones[f"foot_{side}"].head
            min_foot_z = min(min_foot_z, fw.z)

    scene.frame_set(1)
    return {
        "max_lean_deg": MAX_LEAN_DEG,
        "max_hand_to_cable_mm": {
            "left": round(max_center_l_mm, 3),
            "left_frame": max_frame_l,
            "right": round(max_center_r_mm, 3),
            "right_frame": max_frame_r,
        },
        "cable_span_m": {
            "left_min": round(min(spans_l), 3),
            "left_max": round(max(spans_l), 3),
            "right_min": round(min(spans_r), 3),
            "right_max": round(max(spans_r), 3),
        },
        "max_loop_matrix_diff": round(max_loop_diff, 6),
        "torso_proximity_hits": torso_hits,
        "min_ankle_z_m": round(min_foot_z, 4),
        "cast_rig_audits": audits,
    }


def render_light_stills(scene):
    """Render 8 light EEVEE preview stills (540x960, no shadows)."""
    STILLS_DIR.mkdir(parents=True, exist_ok=True)
    orig_engine = scene.render.engine
    orig_rx, orig_ry = scene.render.resolution_x, scene.render.resolution_y
    orig_samples = scene.eevee.taa_render_samples if hasattr(scene, "eevee") else 8

    scene.render.engine = "BLENDER_EEVEE"
    scene.render.resolution_x = 540
    scene.render.resolution_y = 960
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.eevee.taa_render_samples = 4
    scene.eevee.use_raytracing = False

    saved_shadows = {}
    for obj in scene.objects:
        if obj.type == "LIGHT":
            saved_shadows[obj.name] = obj.data.use_shadow
            obj.data.use_shadow = False

    paths = []
    for frame, tag in STILL_FRAMES:
        scene.frame_set(frame)
        bpy.context.view_layer.update()
        out_path = STILLS_DIR / f"{tag}.png"
        scene.render.filepath = str(out_path)
        bpy.ops.render.render(write_still=True)
        paths.append(str(out_path))

    for obj in scene.objects:
        if obj.type == "LIGHT" and obj.name in saved_shadows:
            obj.data.use_shadow = saved_shadows[obj.name]
    scene.render.engine = orig_engine
    scene.render.resolution_x = orig_rx
    scene.render.resolution_y = orig_ry
    if hasattr(scene, "eevee"):
        scene.eevee.taa_render_samples = orig_samples
    scene.frame_set(1)
    return paths


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--render-stills", action="store_true")
    parser.add_argument("--grandpa-model", type=Path, default=GRANDPA_MODEL)
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    args = parser.parse_args(argv)

    bpy.ops.wm.open_mainfile(filepath=str(SCENE_GYM))
    scene = bpy.context.scene

    removed_handles = remove_crossover_handles()
    print(f"Removed {len(removed_handles)} existing D-handle meshes for barehanded grip")

    col = bpy.data.collections.new("EP06")
    scene.collection.children.link(col)

    arm, _ = load_grandpa(col, args.grandpa_model)
    arm.location = GRANDPA_POS
    arm.rotation_mode = "XYZ"
    arm.rotation_euler = (0.0, 0.0, GRANDPA_ROT_Z)
    bpy.context.view_layer.update()

    anchor_l = create_empty("EP06_Anchor_L", ANCHOR_L, col, size=0.025)
    anchor_r = create_empty("EP06_Anchor_R", ANCHOR_R, col, size=0.025)
    mid_l = create_empty("EP06_CableMid_L", ANCHOR_L, col, size=0.015)
    mid_r = create_empty("EP06_CableMid_R", ANCHOR_R, col, size=0.015)
    grip_l = attach_hand_grip(arm, "l", col)
    grip_r = attach_hand_grip(arm, "r", col)
    bpy.context.view_layer.update()

    cable_mat = make_bare_cable_material()
    cable_l = create_cable("EP06_Cable_L", anchor_l, mid_l, grip_l, cable_mat, col)
    cable_r = create_cable("EP06_Cable_R", anchor_r, mid_r, grip_r, cable_mat, col)

    build_animation(arm, grip_l, grip_r, mid_l, mid_r)
    build_camera(col)

    report = verify_scene(arm, cable_l, cable_r, grip_l, grip_r)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    (OUT_DIR / "verify_report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False))
    print("VERIFY_REPORT:", json.dumps(report, ensure_ascii=False))

    OUT_BLEND.parent.mkdir(parents=True, exist_ok=True)
    bpy.context.preferences.filepaths.save_version = 0
    bpy.ops.wm.save_as_mainfile(filepath=str(OUT_BLEND), compress=True)
    print(f"Saved {OUT_BLEND}")

    if args.render_stills:
        paths = render_light_stills(scene)
        print(f"Rendered {len(paths)} stills to {STILLS_DIR}")


if __name__ == "__main__":
    main()
