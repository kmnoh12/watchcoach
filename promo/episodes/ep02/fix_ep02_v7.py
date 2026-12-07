"""EP02 v7 clean fix: zero-twist shoulder posing, 1.8s purifier trio intro with drinking/chatting,
clean Aqua reaction pose, and zero 11-13s arm popping (keeping crisp flat low-poly bodies)."""
import math
import bpy
from mathutils import Euler, Matrix, Quaternion, Vector

TRIO_INTRO_START = 317
OLD_DIALOGUE_START = 335
TRIO_INTRO_EXTRA = 36  # 18 -> 54 frames (1.8s)
NEW_DIALOGUE_START = OLD_DIALOGUE_START + TRIO_INTRO_EXTRA  # 371


def iter_fcurves(action):
    """Blender 5.2 slotted-action safe fcurve iterator."""
    if action is None:
        return
    if hasattr(action, "layers") and action.layers:
        for layer in action.layers:
            for strip in layer.strips:
                for cb in strip.channelbags:
                    for fc in cb.fcurves:
                        yield fc
    elif hasattr(action, "fcurves"):
        for fc in action.fcurves:
            yield fc


def shift_timeline(scene, cutoff, delta):
    """Shift all keyframes and timeline markers at frame >= cutoff by +delta."""
    shifted_actions = set()
    for obj in bpy.data.objects:
        for ad in (obj.animation_data, getattr(obj.data, "animation_data", None)):
            if not ad or not ad.action or ad.action.name in shifted_actions:
                continue
            shifted_actions.add(ad.action.name)
            for fc in iter_fcurves(ad.action):
                pts = [kp for kp in fc.keyframe_points if kp.co.x >= cutoff - 0.01]
                for kp in reversed(pts):
                    kp.co.x += delta
                    kp.handle_left.x += delta
                    kp.handle_right.x += delta
                fc.update()
    for m in scene.timeline_markers:
        if m.frame >= cutoff:
            m.frame += delta
    scene.frame_end += delta


def clear_bone_keys(arm, bone_names, start_frame, end_frame=9999):
    """Remove keyframes on specified pose bones within [start_frame, end_frame]."""
    ad = arm.animation_data
    if not ad or not ad.action:
        return
    prefixes = tuple(f'pose.bones["{b}"].' for b in bone_names)
    for fc in iter_fcurves(ad.action):
        if fc.data_path.startswith(prefixes):
            to_del = [kp for kp in fc.keyframe_points if start_frame - 0.01 <= kp.co.x <= end_frame + 0.01]
            for kp in reversed(to_del):
                fc.keyframe_points.remove(kp, fast=True)
            fc.update()


def clear_object_loc_rot_keys(obj, start_frame, end_frame=9999):
    ad = obj.animation_data
    if not ad or not ad.action:
        return
    for fc in iter_fcurves(ad.action):
        if fc.data_path in ("location", "rotation_euler", "rotation_quaternion"):
            to_del = [kp for kp in fc.keyframe_points if start_frame - 0.01 <= kp.co.x <= end_frame + 0.01]
            for kp in reversed(to_del):
                fc.keyframe_points.remove(kp, fast=True)
            fc.update()


def set_bone_aim_zero_twist(arm, bone_name, target_dir_arm, extra_roll_deg=0.0):
    """Rotate bone to aim its local +Y axis along target_dir_arm with ZERO axial twist."""
    bpy.context.view_layer.update()
    pb = arm.pose.bones[bone_name]
    # Reset basis first to measure rest-in-current-parent orientation
    pb.rotation_mode = "QUATERNION"
    pb.rotation_quaternion = Quaternion()
    bpy.context.view_layer.update()

    # Current bone matrix in armature space (with identity local rotation)
    mat_arm = pb.matrix.to_3x3()
    cur_y = mat_arm.col[1].normalized()
    want_y = target_dir_arm.normalized()
    q_world_delta = cur_y.rotation_difference(want_y)

    # Convert delta into bone-local space: R_local = M^T * R_arm * M
    q_local = (mat_arm.inverted() @ q_world_delta.to_matrix() @ mat_arm).to_quaternion()
    if abs(extra_roll_deg) > 1e-4:
        q_local = q_local @ Quaternion((0.0, 1.0, 0.0), math.radians(extra_roll_deg))
    pb.rotation_quaternion = q_local.normalized()
    bpy.context.view_layer.update()


def pose_arm_clean(arm, side, upper_dir, lower_dir, clav_lift=0.0, clav_fwd=0.0,
                   forearm_roll=0.0, hand_pitch=0.0, hand_roll=0.0):
    """Anatomically clean arm posing in armature space (+X=left, -Y=front, +Z=up).
    Guarantees zero candy-wrapper shoulder twist."""
    s = 1.0 if side == "l" else -1.0
    clav = arm.pose.bones[f"clavicle_{side}"]
    clav.rotation_mode = "QUATERNION"
    # Gentle clavicle assist in armature space: lift around -Y*s, protract around Z*s
    q_clav = Quaternion((0.0, 0.0, 1.0), math.radians(clav_fwd * s)) @ Quaternion((1.0, 0.0, 0.0), math.radians(-clav_lift))
    # Map simple small euler cleanly via aim offset
    clav.rotation_quaternion = Quaternion()
    bpy.context.view_layer.update()
    clav_mat = clav.matrix.to_3x3()
    clav_rest_y = clav_mat.col[1].normalized()
    clav_want_y = (clav_rest_y + Vector((0.0, -clav_fwd * 0.015, clav_lift * 0.015))).normalized()
    set_bone_aim_zero_twist(arm, f"clavicle_{side}", clav_want_y)

    # Upperarm: pure zero-twist swing!
    set_bone_aim_zero_twist(arm, f"upperarm_{side}", Vector(upper_dir), extra_roll_deg=0.0)
    # Lowerarm: swing + modest forearm pronation/supination
    set_bone_aim_zero_twist(arm, f"lowerarm_{side}", Vector(lower_dir), extra_roll_deg=forearm_roll)
    # Hand: modest wrist alignment
    hand = arm.pose.bones[f"hand_{side}"]
    hand.rotation_mode = "QUATERNION"
    hand.rotation_quaternion = Euler((math.radians(hand_pitch), math.radians(hand_roll), 0.0), "XYZ").to_quaternion()
    bpy.context.view_layer.update()


def key_bones(arm, frame, bone_names):
    for b in bone_names:
        pb = arm.pose.bones[b]
        pb.rotation_mode = "QUATERNION"
        pb.keyframe_insert("rotation_quaternion", frame=frame)


def set_head_neck(arm, frame, neck_euler_deg=(0, 0, 0), head_euler_deg=(0, 0, 0), spine_euler_deg=None):
    for bname, deg in (("neck_01", neck_euler_deg), ("head", head_euler_deg)):
        pb = arm.pose.bones[bname]
        pb.rotation_mode = "QUATERNION"
        pb.rotation_quaternion = Euler([math.radians(a) for a in deg], "XYZ").to_quaternion()
        pb.keyframe_insert("rotation_quaternion", frame=frame)
    if spine_euler_deg is not None:
        pb = arm.pose.bones["spine_03"]
        pb.rotation_mode = "QUATERNION"
        pb.rotation_quaternion = Euler([math.radians(a) for a in spine_euler_deg], "XYZ").to_quaternion()
        pb.keyframe_insert("rotation_quaternion", frame=frame)


def key_camera(cam, frame, loc, target, lens):
    cam.location = Vector(loc)
    direction = (Vector(target) - Vector(loc)).normalized()
    cam.rotation_mode = "XYZ"
    cam.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    cam.data.lens = lens
    cam.keyframe_insert("location", frame=frame)
    cam.keyframe_insert("rotation_euler", frame=frame)
    cam.data.keyframe_insert("lens", frame=frame)


def main():
    scene = bpy.context.scene
    if scene.get("ep02_revision") == 7:
        print("Already at ep02_revision 7, skipping timeline shift.")
    else:
        shift_timeline(scene, OLD_DIALOGUE_START, TRIO_INTRO_EXTRA)
        scene["ep02_revision"] = 7

    d = bpy.data.objects
    aqua = d["Aqua_Hero_Rookie"]
    blue = d["Extra_blue"]
    gray = d["Extra_gray"]
    red = d["Extra_red"]

    arm_bones = (
        "clavicle_l", "upperarm_l", "lowerarm_l", "hand_l",
        "clavicle_r", "upperarm_r", "lowerarm_r", "hand_r",
    )
    upper_bones = arm_bones + ("head", "neck_01", "spine_03")

    # 1. Reposition trio into a natural chat huddle right next to the water purifier (5.90, -6.34)
    #    Looking from y=-2.8 toward -Y: +X is left (purifier side), -X is right.
    trio_setup = [
        # (obj, loc, intro_rot_z, talk_rot_z)
        # Note: character front is -Y at rot_z=0, so rot_z=pi faces +Y (toward camera/Aqua).
        (blue, (5.48, -5.54, 0.0), 3.72, 3.42),   # left (near purifier), angled toward Gray/Red in intro
        (gray, (4.90, -5.42, 0.0), 3.22, 3.14),   # center, facing slightly toward Blue/Red
        (red,  (4.30, -5.54, 0.0), 2.52, 2.86),   # right, angled inward toward Gray/Blue in intro
    ]
    # Keep Aqua off-camera during the entire 1.8s trio intro (317..370), arriving at 371 (aqua_asks)
    clear_object_loc_rot_keys(aqua, TRIO_INTRO_START, NEW_DIALOGUE_START + 2)
    scene.frame_set(TRIO_INTRO_START - 1)
    aqua_pre_loc = aqua.location.copy()
    aqua_pre_rot = aqua.rotation_euler.copy()
    aqua.location = aqua_pre_loc
    aqua.rotation_euler = aqua_pre_rot
    aqua.keyframe_insert("location", frame=TRIO_INTRO_START)
    aqua.keyframe_insert("rotation_euler", frame=TRIO_INTRO_START)
    aqua.keyframe_insert("location", frame=NEW_DIALOGUE_START - 1)
    aqua.keyframe_insert("rotation_euler", frame=NEW_DIALOGUE_START - 1)
    aqua.location = Vector((5.04, -4.25, 0.0))
    aqua.rotation_euler = Euler((0.0, 0.0, 0.0), "XYZ")
    aqua.keyframe_insert("location", frame=NEW_DIALOGUE_START)
    aqua.keyframe_insert("rotation_euler", frame=NEW_DIALOGUE_START)
    for obj, loc, rot_intro, rot_talk in trio_setup:
        clear_object_loc_rot_keys(obj, TRIO_INTRO_START)
        obj.location = Vector(loc)
        obj.rotation_mode = "XYZ"
        obj.rotation_euler = Euler((0.0, 0.0, rot_intro), "XYZ")
        obj.keyframe_insert("location", frame=TRIO_INTRO_START)
        obj.keyframe_insert("rotation_euler", frame=TRIO_INTRO_START)
        obj.keyframe_insert("rotation_euler", frame=NEW_DIALOGUE_START - 2)
        # Turn smoothly toward Aqua when Aqua speaks
        obj.rotation_euler = Euler((0.0, 0.0, rot_talk), "XYZ")
        obj.keyframe_insert("rotation_euler", frame=NEW_DIALOGUE_START + 12)
        obj.keyframe_insert("rotation_euler", frame=scene.frame_end)

    # Clear ALL stray upper-body / arm keys on the trio from 317 onward (kills 11-13s popping!)
    for obj in (blue, gray, red):
        clear_bone_keys(obj, upper_bones, TRIO_INTRO_START)

    # 2. Animate Trio Intro (317..370): chatting & laughing by the purifier + Blue actually drinks water!
    # Armature space: +X=left, -X=right, -Y=front, +Z=up.
    # --- BLUE: lifts paper cup to mouth & takes a sip of water ---
    blue_keys = [
        # (frame, r_upper, r_lower, r_clav_lift, r_roll, l_upper, l_lower, head_deg, spine_deg)
        (317, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (0, 0, -10), (0, 0, -4)),
        (332, (-0.22, -0.68, -0.70), (0.12, -0.58, 0.80),   8.0, -20.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (-6, 0, -6), (0, 0, -2)),
        (344, (-0.18, -0.80, -0.57), (0.18, -0.38, 0.91),  12.0, -22.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (-14, 0, -4), (-3, 0, -2)),  # sipping!
        (356, (-0.20, -0.76, -0.62), (0.15, -0.45, 0.88),  10.0, -20.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (-12, 0, -4), (-2, 0, -2)),
        (369, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (0, 0, -8), (0, 0, -3)),
        # Aqua asks & trio replies: attentive holding cup, clean zero-twist
        (385, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (2, 0, 4), (0, 0, 0)),
        (460, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (4, 0, 2), (0, 0, 0)),
        (560, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (2, 0, 2), (0, 0, 0)),
        (scene.frame_end, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34), 2.0, -15.0, (0.22, -0.10, -0.97), (0.12, -0.25, -0.96), (0, 0, 0), (0, 0, 0)),
    ]
    for f, ru, rl, r_cl, r_roll, lu, ll, hdeg, sdeg in blue_keys:
        scene.frame_set(f)
        set_head_neck(blue, f, neck_euler_deg=(hdeg[0]*0.3, 0, hdeg[2]*0.3), head_euler_deg=hdeg, spine_euler_deg=sdeg)
        pose_arm_clean(blue, "r", ru, rl, clav_lift=r_cl, clav_fwd=2.0, forearm_roll=r_roll)
        pose_arm_clean(blue, "l", lu, ll, clav_lift=0.0, clav_fwd=0.0, forearm_roll=0.0)
        key_bones(blue, f, arm_bones)

    # --- GRAY: center speaker, gesturing warmly with left hand (kept inside own personal space) ---
    gray_keys = [
        (317, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.20, -0.36, -0.91), (-0.05, -0.92, 0.38), (2, 0, 8), (0, 0, 3)),
        (334, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.22, -0.44, -0.87), (-0.02, -0.86, 0.50), (-4, 0, -6), (2, 0, -2)),
        (352, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.20, -0.32, -0.93), (-0.05, -0.94, 0.33), (4, 0, 6), (-1, 0, 2)),
        (369, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.20, -0.14, -0.97), (0.08, -0.28, -0.96), (0, 0, 0), (0, 0, 0)),
        # Aqua asks
        (388, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.20, -0.12, -0.97), (0.08, -0.25, -0.96), (0, 0, 0), (0, 0, 0)),
        # Trio replies ("예에? 저희 기구 3개 슈퍼세트 하는 중인데요?") - natural polite gesture
        (454, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.22, -0.42, -0.88), (-0.02, -0.88, 0.47), (-3, 0, 4), (0, 0, 0)),
        (485, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.24, -0.48, -0.84), (0.02, -0.84, 0.54), (3, 0, -3), (2, 0, 0)),
        (522, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33),  2.0, -15.0, (0.20, -0.22, -0.95), (0.08, -0.45, -0.89), (0, 0, 0), (0, 0, 0)),
        (scene.frame_end, (-0.26, -0.36, -0.89), (-0.04, -0.94, 0.33), 2.0, -15.0, (0.20, -0.12, -0.97), (0.08, -0.25, -0.96), (0, 0, 0), (0, 0, 0)),
    ]
    for f, ru, rl, r_cl, r_roll, lu, ll, hdeg, sdeg in gray_keys:
        scene.frame_set(f)
        set_head_neck(gray, f, neck_euler_deg=(hdeg[0]*0.3, 0, hdeg[2]*0.3), head_euler_deg=hdeg, spine_euler_deg=sdeg)
        pose_arm_clean(gray, "r", ru, rl, clav_lift=r_cl, clav_fwd=2.0, forearm_roll=r_roll)
        pose_arm_clean(gray, "l", lu, ll, clav_lift=2.0 if ll[2] > 0 else 0.0, clav_fwd=1.5, forearm_roll=12.0 if ll[2] > 0 else 0.0)
        key_bones(gray, f, arm_bones)

    # --- RED: right side, nodding/laughing along with Gray & Blue ---
    red_keys = [
        (317, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.12, -0.97), (0.12, -0.25, -0.96), (0, 0, 12), (0, 0, 4)),
        (332, (-0.28, -0.38, -0.88), (-0.05, -0.92, 0.38),  2.0, -15.0, (0.24, -0.20, -0.95), (0.14, -0.35, -0.92), (7, 0, 10), (3, 0, 4)),   # laughing nod
        (346, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.12, -0.97), (0.12, -0.25, -0.96), (-3, 0, 14), (-1, 0, 5)),
        (360, (-0.28, -0.38, -0.88), (-0.05, -0.92, 0.38),  2.0, -15.0, (0.24, -0.18, -0.95), (0.12, -0.30, -0.94), (6, 0, 10), (2, 0, 4)),
        (385, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.12, -0.97), (0.12, -0.25, -0.96), (0, 0, -4), (0, 0, 0)),
        (480, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34),  2.0, -15.0, (0.22, -0.12, -0.97), (0.12, -0.25, -0.96), (4, 0, -2), (0, 0, 0)),
        (scene.frame_end, (-0.28, -0.35, -0.89), (-0.05, -0.94, 0.34), 2.0, -15.0, (0.22, -0.12, -0.97), (0.12, -0.25, -0.96), (0, 0, 0), (0, 0, 0)),
    ]
    for f, ru, rl, r_cl, r_roll, lu, ll, hdeg, sdeg in red_keys:
        scene.frame_set(f)
        set_head_neck(red, f, neck_euler_deg=(hdeg[0]*0.3, 0, hdeg[2]*0.3), head_euler_deg=hdeg, spine_euler_deg=sdeg)
        pose_arm_clean(red, "r", ru, rl, clav_lift=r_cl, clav_fwd=2.0, forearm_roll=r_roll)
        pose_arm_clean(red, "l", lu, ll, clav_lift=0.0, clav_fwd=0.0, forearm_roll=0.0)
        key_bones(red, f, arm_bones)

    # 3. Clean, restrained Aqua reaction pose ("아니, 누가 슈퍼세트를 3개씩 해요?" frames 531..607)
    react_start = 495 + TRIO_INTRO_EXTRA  # 531
    react_end = 571 + TRIO_INTRO_EXTRA    # 607
    clear_bone_keys(aqua, upper_bones, react_start, react_end)
    aqua_react_keys = [
        # Upright, subtle disbelief lean, relaxed left arm (watch clearly visible), modest right-hand "what?!" gesture
        (react_start,      (-0.26, -0.34, -0.90), (-0.12, -0.88, 0.45), 3.0, -15.0, (0.22, -0.12, -0.97), (0.14, -0.28, -0.95), (0, 0, 0),  (-2, 0, 0)),
        (react_start + 18, (-0.30, -0.44, -0.85), (-0.18, -0.82, 0.54), 5.0, -20.0, (0.22, -0.14, -0.96), (0.14, -0.32, -0.94), (-2, 0, 5), (-3, 0, 0)),
        (react_start + 40, (-0.32, -0.46, -0.83), (-0.20, -0.80, 0.57), 5.0, -22.0, (0.24, -0.16, -0.96), (0.16, -0.34, -0.93), (-1, 0, -5), (-3, 0, 0)),
        (react_start + 60, (-0.28, -0.38, -0.88), (-0.14, -0.86, 0.48), 3.0, -15.0, (0.22, -0.12, -0.97), (0.14, -0.28, -0.95), (0, 0, 2),  (-2, 0, 0)),
        (react_end,        (-0.26, -0.34, -0.90), (-0.12, -0.88, 0.45), 3.0, -15.0, (0.22, -0.12, -0.97), (0.14, -0.28, -0.95), (0, 0, 0),  (-2, 0, 0)),
    ]
    for f, ru, rl, r_cl, r_roll, lu, ll, hdeg, sdeg in aqua_react_keys:
        scene.frame_set(f)
        set_head_neck(aqua, f, neck_euler_deg=(hdeg[0]*0.3, 0, hdeg[2]*0.3), head_euler_deg=hdeg, spine_euler_deg=sdeg)
        pose_arm_clean(aqua, "r", ru, rl, clav_lift=r_cl, clav_fwd=2.0, forearm_roll=r_roll)
        pose_arm_clean(aqua, "l", lu, ll, clav_lift=0.0, clav_fwd=0.0, forearm_roll=0.0)
        key_bones(aqua, f, arm_bones)

    # 4. Reframe EP02_TrioAtPurifier so purifier + ALL 3 extras fit comfortably with margin!
    trio_cam = d["EP02_TrioAtPurifier"]
    trio_cam.animation_data_clear()
    trio_cam.data.animation_data_clear()
    # Gentle slow push-in over 1.8s: purifier (5.90) on left, Blue (5.42), Gray (4.92), Red (4.42) all in frame
    key_camera(trio_cam, TRIO_INTRO_START, (5.20, -2.55, 1.44), (5.16, -5.60, 1.12), 18.5)
    key_camera(trio_cam, NEW_DIALOGUE_START - 1, (5.18, -2.72, 1.44), (5.15, -5.60, 1.13), 19.2)

    # Reframe Cam_7_CenterReply to match new trio center (4.92, -5.45)
    reply_cam = d["Cam_7_CenterReply"]
    reply_cam.animation_data_clear()
    reply_cam.data.animation_data_clear()
    key_camera(reply_cam, 410 + TRIO_INTRO_EXTRA, (4.94, -3.25, 1.42), (4.92, -5.45, 1.18), 20.0)

    scene.frame_set(1)
    bpy.ops.wm.save_mainfile()
    print(f"EP02_V7_SAVED_OK frame_end={scene.frame_end}")


if __name__ == "__main__":
    main()
