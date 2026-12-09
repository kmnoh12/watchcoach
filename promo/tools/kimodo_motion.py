"""WatchCoach Kimodo.cpp -> 52-bone CastRig Text-to-Motion Pipeline.

Usage (two modes):
  1) Full CLI (from normal Python):
     python promo/tools/kimodo_motion.py \
       --prompt "a person walks forward casually, then stops and looks left and right" \
       --frames 120 --seed 42 \
       --target promo/episodes/ep03/props/extra_yellow_uniform.blend \
       --output work/kimodo_test.blend \
       --preview work/kimodo_test_preview.mp4

  2) Inside Blender (retarget already-generated Kimodo output dir onto any 52-bone armature):
     blender -b --factory-startup -P promo/tools/kimodo_motion.py -- \
       --apply-dir work/kimodo_raw \
       --target promo/episodes/ep03/props/extra_yellow_uniform.blend \
       --output work/kimodo_test.blend
"""
import argparse
import os
import subprocess
import sys
import tempfile
from pathlib import Path

KIMODO_ROOT = Path(r"C:\Users\kmnoh\Documents\Default Project\kimodo-pipeline\kimodo.cpp")
KMD_GEN = KIMODO_ROOT / "build" / "kmd-generate.exe"
MOTION_GGUF = KIMODO_ROOT / "models" / "kimodo-soma-rp-v1.1-f32.gguf"
BLENDER_EXE = Path(r"C:\Program Files\Blender Foundation\Blender 5.2\blender.exe")

# Official NVIDIA Kimodo SOMA-30 skeleton (Y-up, +Z forward, +X left)
SOMA30_NAMES = [
    "Hips", "Spine1", "Spine2", "Chest", "Neck1", "Neck2", "Head", "Jaw", "LeftEye", "RightEye",
    "LeftShoulder", "LeftArm", "LeftForeArm", "LeftHand", "LeftHandThumbEnd", "LeftHandMiddleEnd",
    "RightShoulder", "RightArm", "RightForeArm", "RightHand", "RightHandThumbEnd", "RightHandMiddleEnd",
    "LeftLeg", "LeftShin", "LeftFoot", "LeftToeBase",
    "RightLeg", "RightShin", "RightFoot", "RightToeBase",
]
SOMA30_PARENTS = [
    -1, 0, 1, 2, 3, 4, 5, 6, 6, 6,
    3, 10, 11, 12, 13, 13,
    3, 16, 17, 18, 19, 19,
    0, 22, 23, 24,
    0, 26, 27, 28,
]

# SOMA-30 -> WatchCoach 52-bone canonical mapping
SOMA_TO_WC = {
    "Hips": "pelvis",
    "Spine1": "spine_01",
    "Spine2": "spine_02",
    "Chest": "spine_03",
    "Neck1": "neck_01",
    "Head": "head",
    "LeftShoulder": "clavicle_l",
    "LeftArm": "upperarm_l",
    "LeftForeArm": "lowerarm_l",
    "LeftHand": "hand_l",
    "RightShoulder": "clavicle_r",
    "RightArm": "upperarm_r",
    "RightForeArm": "lowerarm_r",
    "RightHand": "hand_r",
    "LeftLeg": "thigh_l",
    "LeftShin": "calf_l",
    "LeftFoot": "foot_l",
    "LeftToeBase": "ball_l",
    "RightLeg": "thigh_r",
    "RightShin": "calf_r",
    "RightFoot": "foot_r",
    "RightToeBase": "ball_r",
}


def find_mingw_bin():
    pkg_root = Path(os.environ.get("LOCALAPPDATA", "")) / "Microsoft" / "WinGet" / "Packages"
    for d in pkg_root.glob("BrechtSanders.WinLibs*"):
        b = d / "mingw64" / "bin"
        if b.is_dir():
            return str(b)
    return ""


def find_text_bundle():
    """Return path to the quantized Llama-3-Kimodo GGUF weights file."""
    for p in KIMODO_ROOT.rglob("*Q4_K_M*.gguf"):
        return p
    for p in KIMODO_ROOT.rglob("*q4_k_m*.gguf"):
        return p
    for p in KIMODO_ROOT.rglob("*Q8_0*.gguf"):
        return p
    return KIMODO_ROOT


def run_kmd_generate(prompt, frames, steps, seed, out_dir):
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    prompt_file = out_dir / "prompt.txt"
    prompt_file.write_text(prompt.strip(), encoding="utf-8")

    text_bundle = find_text_bundle()
    env = os.environ.copy()
    extra = [str(KMD_GEN.parent)]
    mb = find_mingw_bin()
    if mb:
        extra.append(mb)
    env["PATH"] = ";".join(extra) + ";" + env.get("PATH", "")

    cmd = [
        str(KMD_GEN),
        str(MOTION_GGUF),
        str(text_bundle),
        str(prompt_file),
        str(frames),
        str(steps),
        str(seed),
        str(out_dir),
    ]
    print("[Kimodo] Running:", " ".join(cmd))
    subprocess.run(cmd, env=env, check=True)
    return out_dir


def run_kmd_sequence(segments, transition, steps, seed, out_dir):
    """Run kmd-generate --sequence for continuous multi-action motion.
    segments: list of (frames, prompt_text)
    """
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    text_bundle = find_text_bundle()
    env = os.environ.copy()
    extra = [str(KMD_GEN.parent)]
    mb = find_mingw_bin()
    if mb:
        extra.append(mb)
    env["PATH"] = ";".join(extra) + ";" + env.get("PATH", "")

    cmd = [
        str(KMD_GEN),
        str(MOTION_GGUF),
        str(text_bundle),
        "--sequence",
        str(transition),
        str(steps),
        str(seed),
        str(out_dir),
    ]
    for i, (fr, txt) in enumerate(segments):
        pf = out_dir / f"prompt_{i}.txt"
        pf.write_text(txt.strip(), encoding="utf-8")
        cmd += [str(fr), str(pf)]

    print("[Kimodo Sequence] Running:", " ".join(cmd))
    subprocess.run(cmd, env=env, check=True)
    return out_dir


def apply_kimodo_to_armature(arm, motion_dir, start_frame=1, speed=1.0,
                             world_loc=(0.0, 0.0, 0.0), rot_z=0.0,
                             lock_xy=False, arm_clearance_deg=8.0,
                             constant_entry=False):
    """Retarget a Kimodo output dir onto an existing WatchCoach 52-bone armature in-place.

    Includes:
      - T-pose (SOMA30) -> A-pose (WatchCoach) arm rest alignment
      - Loose-uniform anti-clipping: gentle outward shoulder clearance + torso/thigh push-out
      - Optional world_loc / rot_z placement and lock_xy (keep character rooted in place)
    Returns number of keyframes written.
    """
    import bpy
    import numpy as np
    from mathutils import Euler, Matrix, Quaternion, Vector

    motion_dir = Path(motion_dir)
    root_pos = np.fromfile(motion_dir / "root_positions.f32", dtype=np.float32).reshape(-1, 3)
    raw_rot = np.fromfile(motion_dir / "local_rotations_xyzw.f32", dtype=np.float32)
    n_src_frames = root_pos.shape[0]
    n_joints = raw_rot.size // (n_src_frames * 4)
    local_xyzw = raw_rot.reshape(n_src_frames, n_joints, 4)

    if abs(speed - 1.0) > 1e-3:
        n_frames = max(2, int(round(n_src_frames / speed)))
        sample_idx = np.clip(np.round(np.linspace(0, n_src_frames - 1, n_frames)).astype(int), 0, n_src_frames - 1)
        root_pos = root_pos[sample_idx]
        local_xyzw = local_xyzw[sample_idx]
    else:
        n_frames = n_src_frames

    # Keyframe armature object transform at cut start & end
    arm.rotation_mode = "XYZ"
    arm.location = Vector(world_loc)
    arm.rotation_euler = Euler((0.0, 0.0, rot_z), "XYZ")
    arm.keyframe_insert("location", frame=start_frame)
    arm.keyframe_insert("rotation_euler", frame=start_frame)
    arm.keyframe_insert("location", frame=start_frame + n_frames - 1)
    arm.keyframe_insert("rotation_euler", frame=start_frame + n_frames - 1)
    if constant_entry and arm.animation_data and arm.animation_data.action:
        act = arm.animation_data.action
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
                if abs(kp.co.x - start_frame) < 0.01:
                    kp.interpolation = "CONSTANT"

    # SOMA30 (Y-up, +Z forward, +X left) -> WatchCoach Blender (Z-up, -Y forward, +X left)
    C = Matrix((
        (1.0, 0.0,  0.0),
        (0.0, 0.0, -1.0),
        (0.0, 1.0,  0.0),
    ))
    C_inv = C.transposed()

    bind_mats = {b.name: b.matrix_local.copy() for b in arm.data.bones}
    pelvis_bind_z = bind_mats["pelvis"].translation.z
    soma_hips_y0 = float(root_pos[0, 1]) if abs(root_pos[0, 1]) > 0.2 else 0.94
    height_scale = pelvis_bind_z / soma_hips_y0
    root_origin_xz = np.array([root_pos[0, 0], root_pos[0, 2]], dtype=np.float64)

    wc_order = []
    visited = set()

    def visit(b):
        if b.name in visited:
            return
        if b.parent:
            visit(b.parent)
        visited.add(b.name)
        wc_order.append(b.name)

    for b in arm.data.bones:
        visit(b)

    wc_to_soma_idx = {}
    for s_idx, s_name in enumerate(SOMA30_NAMES):
        wc_name = SOMA_TO_WC.get(s_name)
        if wc_name and wc_name in bind_mats:
            wc_to_soma_idx[wc_name] = s_idx

    # T-pose (SOMA30) -> A-pose (WatchCoach) rest-pose alignment + gentle outward clearance
    rest_align = {}
    soma_arm_dirs = {
        "clavicle_l": Vector((1.0, 0.0, 0.0)),
        "upperarm_l": Vector((1.0, 0.0, 0.0)),
        "lowerarm_l": Vector((1.0, 0.0, 0.0)),
        "hand_l": Vector((1.0, 0.0, 0.0)),
        "clavicle_r": Vector((-1.0, 0.0, 0.0)),
        "upperarm_r": Vector((-1.0, 0.0, 0.0)),
        "lowerarm_r": Vector((-1.0, 0.0, 0.0)),
        "hand_r": Vector((-1.0, 0.0, 0.0)),
    }
    for bname, target_dir in soma_arm_dirs.items():
        if bname in arm.data.bones:
            b = arm.data.bones[bname]
            wc_dir = (b.tail_local - b.head_local).normalized()
            if wc_dir.length > 1e-6:
                q_align = wc_dir.rotation_difference(target_dir)
                # For clavicle apply only 35% so shoulders don't shrug unnaturally
                if "clavicle" in bname:
                    q_align = Quaternion((1, 0, 0, 0)).slerp(q_align, 0.35)
                rest_align[bname] = q_align.to_matrix()

    import math
    clr_rad = math.radians(arm_clearance_deg)
    # Outward abduction around Y axis (forward = -Y, up = +Z, left = +X):
    # Rotating +X (left arm) slightly toward +Z = rotation around -Y; -X (right arm) toward +Z = +Y
    R_clr_l = Matrix.Rotation(-clr_rad, 3, 'Y')
    R_clr_r = Matrix.Rotation(clr_rad, 3, 'Y')

    for f_idx in range(n_frames):
        frame = start_frame + f_idx
        soma_grot = [None] * n_joints
        for j in range(n_joints):
            x, y, z, w = local_xyzw[f_idx, j]
            q_loc = Quaternion((float(w), float(x), float(y), float(z))).normalized()
            r_loc = q_loc.to_matrix()
            p = SOMA30_PARENTS[j]
            soma_grot[j] = r_loc if p < 0 else (soma_grot[p] @ r_loc)

        if lock_xy:
            rx, ry = 0.0, 0.0
        else:
            rx = float(root_pos[f_idx, 0] - root_origin_xz[0]) * height_scale
            ry = float(-(root_pos[f_idx, 2] - root_origin_xz[1])) * height_scale
        rz = float(root_pos[f_idx, 1]) * height_scale
        pelvis_pos = Vector((rx, ry, rz))

        posed_mats = {}
        for bname in wc_order:
            bone = arm.data.bones[bname]
            pb = arm.pose.bones[bname]
            bind = bind_mats[bname]

            if bname in wc_to_soma_idx:
                s_idx = wc_to_soma_idx[bname]
                r_delta = C @ soma_grot[s_idx] @ C_inv
                r_al = rest_align.get(bname)
                base_3x3 = (r_al @ bind.to_3x3()) if r_al is not None else bind.to_3x3()
                # Add loose-uniform anti-clipping outward shoulder clearance on upper/lower arm/hand
                if bname in ("upperarm_l", "lowerarm_l", "hand_l"):
                    rot_3x3 = R_clr_l @ r_delta @ base_3x3
                elif bname in ("upperarm_r", "lowerarm_r", "hand_r"):
                    rot_3x3 = R_clr_r @ r_delta @ base_3x3
                else:
                    rot_3x3 = r_delta @ base_3x3
            elif bone.parent:
                p_bind = bind_mats[bone.parent.name]
                rel_rot = p_bind.to_3x3().inverted() @ bind.to_3x3()
                rot_3x3 = posed_mats[bone.parent.name].to_3x3() @ rel_rot
            else:
                rot_3x3 = bind.to_3x3()

            pose_m = rot_3x3.to_4x4()
            kwargs = {}
            if bone.parent:
                p_mat = posed_mats[bone.parent.name]
                p_bind = bind_mats[bone.parent.name]
                pose_m.translation = p_mat @ (p_bind.inverted() @ bind.translation)
                kwargs = {"parent_matrix": p_mat, "parent_matrix_local": p_bind}
            else:
                pose_m.translation = pelvis_pos

            loc, rot_q, _ = bone.convert_local_to_pose(pose_m, bind, invert=True, **kwargs).decompose()
            pb.rotation_mode = "QUATERNION"
            rot_q.make_compatible(pb.rotation_quaternion)
            pb.rotation_quaternion = rot_q
            pb.location = loc if bone.parent is None else (0, 0, 0)
            pb.keyframe_insert("rotation_quaternion", frame=frame)
            if bone.parent is None:
                pb.keyframe_insert("location", frame=frame)
            posed_mats[bname] = pose_m

    print(f"[Kimodo->WC] Applied {n_src_frames}f -> {n_frames}f (speed={speed}x) to {arm.name} @ F{start_frame}..F{start_frame + n_frames - 1}")
    return n_frames


def apply_kimodo_in_blender(motion_dir, target_blend, output_blend, armature_name=None,
                            start_frame=1, speed=1.0, preview_mp4=None):
    import bpy
    from mathutils import Vector

    bpy.ops.wm.open_mainfile(filepath=str(target_blend))
    scene = bpy.context.scene
    scene.render.fps = 30

    if armature_name and armature_name in bpy.data.objects:
        arm = bpy.data.objects[armature_name]
    else:
        arm = next(o for o in bpy.data.objects if o.type == "ARMATURE")
    print(f"[Kimodo->WC] Target armature: {arm.name} ({len(arm.data.bones)} bones)")

    for pb in arm.pose.bones:
        pb.rotation_mode = "QUATERNION"
        pb.location = (0, 0, 0)
        pb.rotation_quaternion = (1, 0, 0, 0)
        pb.scale = (1, 1, 1)

    n_frames = apply_kimodo_to_armature(arm, motion_dir, start_frame=start_frame, speed=speed)
    scene.frame_start = start_frame
    scene.frame_end = start_frame + n_frames - 1

    Path(output_blend).parent.mkdir(parents=True, exist_ok=True)
    bpy.ops.wm.save_as_mainfile(filepath=str(output_blend))
    print(f"[Kimodo->WC] Saved retargeted blend: {output_blend}")

    if preview_mp4:
        # Ensure preview camera frames full character comfortably
        cam = scene.camera
        if cam:
            cam.location = Vector((1.4, -3.4, 1.35))
            cam.rotation_euler = (Vector((0.0, 0.0, 0.95)) - cam.location).to_track_quat('-Z', 'Y').to_euler()
        # Show black uniform cleanly in Workbench
        for ch in arm.children:
            if "Uniform" in ch.name and ch.data and ch.data.materials:
                for m in ch.data.materials:
                    if m:
                        m.diffuse_color = (0.04, 0.04, 0.05, 1.0)
        preview_mp4 = Path(preview_mp4).resolve()
        frames_dir = preview_mp4.parent / (preview_mp4.stem + "_frames")
        frames_dir.mkdir(parents=True, exist_ok=True)
        for old in frames_dir.glob("f*.png"):
            old.unlink()
        scene.render.engine = "BLENDER_WORKBENCH"
        scene.display.shading.light = "STUDIO"
        scene.display.shading.color_type = "MATERIAL"
        scene.render.resolution_x = 540
        scene.render.resolution_y = 960
        scene.render.filepath = str(frames_dir / "f")
        bpy.ops.render.render(animation=True)
        subprocess.run([
            "ffmpeg", "-y", "-framerate", "30",
            "-i", str(frames_dir / "f%04d.png"),
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20",
            "-movflags", "+faststart",
            str(preview_mp4),
        ], check=True)
        print(f"[Kimodo->WC] Rendered preview MP4: {preview_mp4}")


def main():
    argv = sys.argv
    if "--" in argv:
        argv = argv[argv.index("--") + 1:]
    else:
        argv = argv[1:]

    ap = argparse.ArgumentParser()
    ap.add_argument("--prompt", default=None)
    ap.add_argument("--seg", action="append", default=None, help="Sequence segment as 'FRAMES:PROMPT' (repeatable)")
    ap.add_argument("--transition", type=int, default=15)
    ap.add_argument("--frames", type=int, default=120)
    ap.add_argument("--steps", type=int, default=20)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--speed", type=float, default=1.0)
    ap.add_argument("--apply-dir", default=None)
    ap.add_argument("--target", required=True)
    ap.add_argument("--armature", default=None)
    ap.add_argument("--output", required=True)
    ap.add_argument("--start-frame", type=int, default=1)
    ap.add_argument("--preview", default=None)
    args = ap.parse_args(argv)

    in_blender = False
    try:
        import bpy  # noqa: F401
        in_blender = True
    except ImportError:
        pass

    if in_blender:
        apply_kimodo_in_blender(
            args.apply_dir, args.target, args.output,
            armature_name=args.armature, start_frame=args.start_frame,
            speed=args.speed, preview_mp4=args.preview,
        )
    else:
        raw_dir = args.apply_dir or str(Path(args.output).with_suffix("").parent / (Path(args.output).stem + "_kimodo_raw"))
        if args.seg:
            segments = []
            for s in args.seg:
                fr_s, txt = s.split(":", 1)
                segments.append((int(fr_s), txt))
            run_kmd_sequence(segments, args.transition, args.steps, args.seed, raw_dir)
        elif args.prompt:
            run_kmd_generate(args.prompt, args.frames, args.steps, args.seed, raw_dir)
        cmd = [
            str(BLENDER_EXE), "-b", "--factory-startup", "--python-exit-code", "1",
            "-P", str(Path(__file__).resolve()), "--",
            "--apply-dir", raw_dir,
            "--target", args.target,
            "--output", args.output,
            "--start-frame", str(args.start_frame),
            "--speed", str(args.speed),
        ]
        if args.armature:
            cmd += ["--armature", args.armature]
        if args.preview:
            cmd += ["--preview", args.preview]
        subprocess.run(cmd, check=True)


if __name__ == "__main__":
    main()
