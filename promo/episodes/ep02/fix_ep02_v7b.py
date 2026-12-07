"""Fix EP02 AirPods Max flat on seat (zero clipping) and Extra_gray extending arm to hold S25 Ultra."""
import math
import sys
from pathlib import Path
import bpy
from mathutils import Euler, Quaternion, Vector

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fix_ep02_v7 import clear_bone_keys, clear_object_loc_rot_keys, key_bones, key_camera, pose_arm_clean


def fix_airpods_max(scene):
    d = bpy.data.objects
    apm = d["EP02_SeatAirPodsMax"]
    # Clear any animation on APM so it stays cleanly flat on the seat
    if apm.animation_data:
        apm.animation_data_clear()

    # Lay flat horizontally on the seat cushion, angled naturally (~25 deg yaw)
    # In rest pose (0,0,0), headband arches in +Z, earcups face +/-X or +/-Y.
    # Rotate +90 deg around X so headband lies flat on the seat surface!
    apm.rotation_mode = "XYZ"
    apm.rotation_euler = Euler((math.radians(90.0), 0.0, math.radians(28.0)), "XYZ")
    # Center slightly forward on the seat so headband doesn't clip the backrest
    apm.location = Vector((8.35, 1.03, 0.56))
    bpy.context.view_layer.update()

    # Measure exact world bbox of all APM child meshes and sit cleanly on seat.009 (z=0.5070)
    children = [o for o in d if o.parent == apm and o.type == "MESH"]
    min_z = min((c.matrix_world @ Vector(corner)).z for c in children for corner in c.bound_box)
    seat_z = 0.5070
    apm.location.z += (seat_z - min_z) + 0.001
    bpy.context.view_layer.update()

    # Verify new bbox
    mins = [min((c.matrix_world @ Vector(corner))[i] for c in children for corner in c.bound_box) for i in range(3)]
    maxs = [max((c.matrix_world @ Vector(corner))[i] for c in children for corner in c.bound_box) for i in range(3)]
    print(f"APM_FIXED loc={tuple(round(v,4) for v in apm.location)} bbox_z=({mins[2]:.4f}, {maxs[2]:.4f}) seat_z={seat_z}")


def fix_gray_phone_hold(scene):
    d = bpy.data.objects
    gray = d["Extra_gray"]
    phone = d["EP02_HeroS25Root"]
    cam = d["Cam_9_S25OneTake"]

    show_start = 608   # S25 내밀기
    hold_start = 636   # hold_phone
    app_start = 686    # 워치코치 화면
    end_f = scene.frame_end  # 715

    left_bones = ("clavicle_l", "upperarm_l", "lowerarm_l", "hand_l")
    clear_bone_keys(gray, left_bones, show_start, end_f)

    # Smoothly extend Extra_gray's left arm forward toward the camera (+Y world = -Y armature)
    # Use forearm_roll = -80 deg + hand_pitch = -35 deg so the PALM faces forward (+Y world, toward camera),
    # cradling the BACK of the phone directly in his palm with fingers supporting from behind!
    arm_poses = [
        # f=608: raising arm forward with palm upright behind phone
        (show_start,      (0.14, -0.62, -0.77), (-0.02, -0.94,  0.34),  4.0,  6.0, 100.0, -55.0),
        # f=624: fully extended forward holding phone to camera!
        (show_start + 16, (0.06, -0.94, -0.33), (-0.06, -0.98,  0.18), 10.0, 12.0, 100.0, -65.0),
        # f=636..715: steady extended arm showing phone screen
        (hold_start,      (0.06, -0.95, -0.30), (-0.06, -0.99,  0.14), 10.0, 12.0, 100.0, -65.0),
        (app_start,       (0.06, -0.95, -0.30), (-0.06, -0.99,  0.14), 10.0, 12.0, 100.0, -65.0),
        (end_f,           (0.06, -0.95, -0.30), (-0.06, -0.99,  0.14), 10.0, 12.0, 100.0, -65.0),
    ]
    hand_positions = {}
    for f, lu, ll, cl_lift, cl_fwd, roll, hpitch in arm_poses:
        scene.frame_set(f)
        pose_arm_clean(gray, "l", lu, ll, clav_lift=cl_lift, clav_fwd=cl_fwd, forearm_roll=roll, hand_pitch=hpitch)
        key_bones(gray, f, left_bones)
        bpy.context.view_layer.update()
        pb = gray.pose.bones["hand_l"]
        palm = gray.matrix_world @ pb.head.lerp(pb.tail, 0.55)
        hand_positions[f] = palm
        print(f"GRAY_HAND_L f={f}: palm={tuple(round(v,3) for v in palm)}")

    # Phone back glass sits flush against the upright palm/fingers (+Y=0.048, +Z=0.062)
    scene.frame_set(hold_start)
    phone_rot = phone.rotation_euler.copy()
    clear_object_loc_rot_keys(phone, show_start, end_f)
    for f in (show_start, show_start + 16, hold_start, app_start, end_f):
        palm = hand_positions[f]
        p_loc = palm + Vector((0.0, 0.048, 0.062))
        phone.location = p_loc
        phone.rotation_euler = phone_rot
        phone.keyframe_insert("location", frame=f)
        phone.keyframe_insert("rotation_euler", frame=f)

    # Lock Cam_9_S25OneTake to exact level Euler (90, 0, 180) so there is ZERO gimbal flip / camera shake!
    p_hold = hand_positions[hold_start] + Vector((0.0, 0.048, 0.062))
    cam.animation_data_clear()
    cam.data.animation_data_clear()
    cam.rotation_mode = "XYZ"
    level_rot = Euler((math.radians(90.0), 0.0, math.radians(180.0)), "XYZ")
    cam_keys = [
        (show_start, (p_hold.x, p_hold.y + 1.25, p_hold.z - 0.04), 26.0),
        (hold_start, (p_hold.x, p_hold.y + 0.56, p_hold.z),        36.0),
        (app_start,  (p_hold.x, p_hold.y + 0.34, p_hold.z),        46.0),
        (end_f,      (p_hold.x, p_hold.y + 0.32, p_hold.z),        48.0),
    ]
    for f, loc, lens in cam_keys:
        cam.location = Vector(loc)
        cam.rotation_euler = level_rot
        cam.data.lens = lens
        cam.keyframe_insert("location", frame=f)
        cam.keyframe_insert("rotation_euler", frame=f)
        cam.data.keyframe_insert("lens", frame=f)


def main():
    scene = bpy.context.scene
    fix_airpods_max(scene)
    fix_gray_phone_hold(scene)
    scene.frame_set(1)
    bpy.ops.wm.save_mainfile()
    print("V7B_SAVED_OK")


if __name__ == "__main__":
    main()
