"""EP02 v8: Exact Photo Booth hand-holding-phone grip (palm behind phone, thumb on inner edge,
4 fingertips wrapping outer edge) + final deadpan Aqua cut ('미친 놈인가…', frames 716..763)."""
import math
import sys
from pathlib import Path
import bpy
from mathutils import Euler, Matrix, Quaternion, Vector

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fix_ep02_v7 import clear_bone_keys, clear_object_loc_rot_keys, key_bones, pose_arm_clean, set_head_neck


def build_basis(x_vec, y_vec, z_vec):
    x = x_vec.normalized()
    y = (y_vec - x * y_vec.dot(x)).normalized()
    z = x.cross(y).normalized()
    if z.dot(z_vec) < 0:
        z = -z
        y = z.cross(x).normalized()
    return Matrix((x, y, z)).transposed()


def align_hand_to_world_basis(arm, bone_name, rest_basis_arm, want_basis_world):
    """Set hand_l local rotation so its rest_basis_arm maps exactly to want_basis_world."""
    pb = arm.pose.bones[bone_name]
    pb.rotation_mode = "QUATERNION"
    pb.rotation_quaternion = Quaternion()
    bpy.context.view_layer.update()

    # Current world orientation of the hand when local rotation = identity
    cur_bone_world = (arm.matrix_world @ pb.matrix).to_3x3()
    rest_bone_arm = pb.bone.matrix_local.to_3x3()
    # Map rest_basis_arm into current world frame (before hand's own rotation)
    cur_basis_world = cur_bone_world @ rest_bone_arm.inverted() @ rest_basis_arm
    # Desired world delta rotation
    R_delta_world = want_basis_world @ cur_basis_world.inverted()
    # Convert delta into bone-local space
    R_local = cur_bone_world.inverted() @ R_delta_world @ cur_bone_world
    pb.rotation_quaternion = R_local.to_quaternion().normalized()
    bpy.context.view_layer.update()


def rotate_bone_world_axis(arm, bone_name, axis_world, deg):
    """Apply a clean world-axis rotation delta to a pose bone."""
    pb = arm.pose.bones[bone_name]
    pb.rotation_mode = "QUATERNION"
    bpy.context.view_layer.update()
    cur_w = (arm.matrix_world @ pb.matrix).to_3x3()
    q_w = Quaternion(axis_world.normalized(), math.radians(deg)).to_matrix()
    q_local = (cur_w.inverted() @ q_w @ cur_w).to_quaternion()
    pb.rotation_quaternion = (pb.rotation_quaternion @ q_local).normalized()
    bpy.context.view_layer.update()


def pose_fingers_for_phone(arm):
    """Curl 4 fingers forward (+Y) around the right bezel (-X) and angle thumb UP (+Z) hugging the left bezel (+X),
    matching photobooth_20260813_1914.jpg."""
    # Reset all 15 left finger bones first
    for f in ("thumb", "index", "middle", "ring", "pinky"):
        for s in ("01", "02", "03"):
            b = f"{f}_{s}_l"
            if b in arm.pose.bones:
                arm.pose.bones[b].rotation_mode = "QUATERNION"
                arm.pose.bones[b].rotation_quaternion = Quaternion()
    bpy.context.view_layer.update()

    # For 4 fingers pointing -X (right), rotating around -Z curls them toward +Y (forward around the right bezel!)
    for fname in ("index", "middle", "ring", "pinky"):
        rotate_bone_world_axis(arm, f"{fname}_01_l", Vector((0, 0, -1)), 14.0)
        rotate_bone_world_axis(arm, f"{fname}_02_l", Vector((0, 0, -1)), 42.0)
        rotate_bone_world_axis(arm, f"{fname}_03_l", Vector((0, 0, -1)), 48.0)

    # Thumb: swing UP (+Z) and slightly forward (+Y) so it rests cleanly on the middle-left bezel like Photo Booth!
    rotate_bone_world_axis(arm, "thumb_01_l", Vector((0, 1, 0)), -55.0)
    rotate_bone_world_axis(arm, "thumb_01_l", Vector((0, 0, 1)), 22.0)
    rotate_bone_world_axis(arm, "thumb_02_l", Vector((0, 0, 1)), 18.0)
    rotate_bone_world_axis(arm, "thumb_03_l", Vector((0, 0, 1)), 20.0)


def main():
    scene = bpy.context.scene
    d = bpy.data.objects
    gray = d["Extra_gray"]
    aqua = d["Aqua_Hero_Rookie"]
    phone = d["EP02_HeroS25Root"]
    cam = d["Cam_9_S25OneTake"]

    show_start = 608
    hold_start = 636
    app_start = 686
    app_end = 715
    crazy_start = 716
    crazy_end = 763  # +48 frames (1.6s) for 05_aqua_crazy.wav (1.416s)

    scene.frame_end = crazy_end

    # 1. Measure Extra_gray's exact rest hand basis in armature space
    b_hand = gray.data.bones["hand_l"]
    b_idx = gray.data.bones["index_01_l"]
    b_mid = gray.data.bones["middle_01_l"]
    b_mid3 = gray.data.bones["middle_03_l"]
    b_pnk = gray.data.bones["pinky_01_l"]

    finger_dir_rest = (b_mid.head_local - b_hand.head_local).normalized()
    up_dir_rest = (b_idx.head_local - b_pnk.head_local).normalized()  # pinky -> index
    curl_hint = (b_mid3.tail_local - b_mid.head_local).normalized()
    palm_normal_rest = finger_dir_rest.cross(up_dir_rest).normalized()
    # Ensure palm_normal_rest points toward the curl side (inside of palm)
    if palm_normal_rest.dot(curl_hint) < 0:
        palm_normal_rest = -palm_normal_rest
    rest_basis = build_basis(finger_dir_rest, up_dir_rest, palm_normal_rest)

    # Desired world hand orientation (matching photobooth_20260813_1914.jpg):
    # - fingers point RIGHT across back of phone (-X world)
    # - index-to-pinky stack goes UP (+Z world)
    # - palm faces CAMERA (+Y world) against the back glass of the phone!
    want_basis_world = build_basis(Vector((-1.0, 0.0, 0.0)), Vector((0.0, 0.0, 1.0)), Vector((0.0, 1.0, 0.0)))

    # Clear left arm + all 15 left finger bones on Extra_gray from show_start onward
    finger_bones = tuple(
        f"{f}_{s}_l" for f in ("thumb", "index", "middle", "ring", "pinky") for s in ("01", "02", "03")
    )
    left_all = ("clavicle_l", "upperarm_l", "lowerarm_l", "hand_l") + finger_bones
    clear_bone_keys(gray, left_all, show_start, crazy_end)

    # Extend Gray's left arm forward toward camera (+Y world = -Y armature)
    # Slightly angled inward so hand sits cleanly right beside Gray's head/shoulder like the Photo Booth ref!
    arm_poses = [
        (show_start,      (0.16, -0.60, -0.78), (-0.04, -0.94,  0.34),  4.0,  6.0),
        (show_start + 16, (0.08, -0.92, -0.38), (-0.08, -0.98,  0.18), 10.0, 12.0),
        (hold_start,      (0.08, -0.93, -0.35), (-0.08, -0.99,  0.14), 10.0, 12.0),
        (app_start,       (0.08, -0.93, -0.35), (-0.08, -0.99,  0.14), 10.0, 12.0),
        (app_end,         (0.08, -0.93, -0.35), (-0.08, -0.99,  0.14), 10.0, 12.0),
    ]

    phone_targets = {}
    for f, lu, ll, cl_lift, cl_fwd in arm_poses:
        scene.frame_set(f)
        pose_arm_clean(gray, "l", lu, ll, clav_lift=cl_lift, clav_fwd=cl_fwd, forearm_roll=0.0)
        align_hand_to_world_basis(gray, "hand_l", rest_basis, want_basis_world)
        pose_fingers_for_phone(gray)
        key_bones(gray, f, left_all)
        bpy.context.view_layer.update()

        # Compute exact phone center from thumb tip and middle/ring knuckle so phone sits snugly between thumb (+X) and 4 fingers (-X)!
        p_thumb = gray.matrix_world @ gray.pose.bones["thumb_03_l"].tail
        p_idx = gray.matrix_world @ gray.pose.bones["index_02_l"].head
        p_mid = gray.matrix_world @ gray.pose.bones["middle_02_l"].head
        p_ring = gray.matrix_world @ gray.pose.bones["ring_02_l"].head
        p_knuckle = (p_idx + p_mid + p_ring) / 3.0
        # Phone width is ~7.8cm, thickness ~0.9cm. Place center midway between thumb & knuckles, flush against palm (+Y ~0.014m)
        center_x = 0.52 * p_thumb.x + 0.48 * p_knuckle.x
        center_y = max(p_thumb.y, p_knuckle.y) + 0.008
        center_z = p_mid.z + 0.012
        phone_targets[f] = Vector((center_x, center_y, center_z))
        print(f"GRIP f={f}: thumb={tuple(round(v,3) for v in p_thumb)} knuckle={tuple(round(v,3) for v in p_knuckle)} phone={tuple(round(v,3) for v in phone_targets[f])}")

    # Place S25 Ultra directly in the palm/grip at every keyframe (ZERO floating!)
    scene.frame_set(hold_start)
    phone_rot = phone.rotation_euler.copy()
    clear_object_loc_rot_keys(phone, show_start, crazy_end)
    for f, p_loc in phone_targets.items():
        phone.location = p_loc
        phone.rotation_euler = phone_rot
        phone.keyframe_insert("location", frame=f)
        phone.keyframe_insert("rotation_euler", frame=f)

    # Lock Cam_9_S25OneTake to exact level Euler (90, 0, 180) — silky smooth straight push-in matching Photo Booth framing!
    p_hold = phone_targets[hold_start]
    cam.animation_data_clear()
    cam.data.animation_data_clear()
    cam.rotation_mode = "XYZ"
    level_rot = Euler((math.radians(90.0), 0.0, math.radians(180.0)), "XYZ")
    cam_keys = [
        # f=608: medium shot showing Gray raising & extending arm with phone
        (show_start, (p_hold.x + 0.06, p_hold.y + 1.15, p_hold.z - 0.03), 26.0),
        # f=636: pushed in (Photo Booth framing — Gray's face on left, phone held by hand on right!)
        (hold_start, (p_hold.x + 0.04, p_hold.y + 0.50, p_hold.z + 0.01), 36.0),
        # f=686..715: hero close-up on WatchCoach app screen with thumb & 4 fingertips clearly gripping bezels!
        (app_start,  (p_hold.x,        p_hold.y + 0.34, p_hold.z + 0.01), 44.0),
        (app_end,    (p_hold.x,        p_hold.y + 0.32, p_hold.z + 0.01), 46.0),
    ]
    for f, loc, lens in cam_keys:
        cam.location = Vector(loc)
        cam.rotation_euler = level_rot
        cam.data.lens = lens
        cam.keyframe_insert("location", frame=f)
        cam.keyframe_insert("rotation_euler", frame=f)
        cam.data.keyframe_insert("lens", frame=f)

    # 2. Add final deadpan Aqua cut ('미친 놈인가…', frames 716..763) on Cam_8_AquaWTF!
    # Remove any old marker at >= 716
    for m in list(scene.timeline_markers):
        if m.frame >= crazy_start:
            scene.timeline_markers.remove(m)
    m_crazy = scene.timeline_markers.new("아쿠아 막타", frame=crazy_start)
    m_crazy.camera = d["Cam_8_AquaWTF"]

    # Ensure Aqua is standing in place at (5.04, -4.25, 0) with clean deadpan arms-down disbelief pose for 716..763
    clear_object_loc_rot_keys(aqua, crazy_start, crazy_end)
    aqua.location = Vector((5.04, -4.25, 0.0))
    aqua.rotation_mode = "XYZ"
    aqua.rotation_euler = Euler((0.0, 0.0, 0.0), "XYZ")
    aqua.keyframe_insert("location", frame=crazy_start)
    aqua.keyframe_insert("rotation_euler", frame=crazy_start)
    aqua.keyframe_insert("location", frame=crazy_end)
    aqua.keyframe_insert("rotation_euler", frame=crazy_end)

    arm_bones = (
        "clavicle_l", "upperarm_l", "lowerarm_l", "hand_l",
        "clavicle_r", "upperarm_r", "lowerarm_r", "hand_r",
    )
    clear_bone_keys(aqua, arm_bones + ("head", "neck_01", "spine_03"), crazy_start, crazy_end)
    for f, hdeg, sdeg in (
        (crazy_start,      (0, 0, 0),   (-1, 0, 0)),
        (crazy_start + 18, (4, 0, -4),  (-2, 0, 0)),  # subtle deadpan sigh / head drop
        (crazy_end,        (5, 0, -4),  (-2, 0, 0)),
    ):
        scene.frame_set(f)
        set_head_neck(aqua, f, neck_euler_deg=(hdeg[0]*0.3, 0, hdeg[2]*0.3), head_euler_deg=hdeg, spine_euler_deg=sdeg)
        pose_arm_clean(aqua, "r", (-0.22, -0.10, -0.97), (-0.12, -0.22, -0.97), clav_lift=0.0, clav_fwd=0.0, forearm_roll=0.0)
        pose_arm_clean(aqua, "l", ( 0.22, -0.10, -0.97), ( 0.12, -0.22, -0.97), clav_lift=0.0, clav_fwd=0.0, forearm_roll=0.0)
        key_bones(aqua, f, arm_bones)

    scene["ep02_revision"] = 8
    scene.frame_set(1)
    bpy.ops.wm.save_mainfile()
    print(f"EP02_V8_SAVED_OK frame_end={scene.frame_end}")


if __name__ == "__main__":
    main()
