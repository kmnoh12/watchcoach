"""Swap-proof rebind script for EP06: re-import a new extra_grandpa.blend,
re-apply saved action EP06_cable_angrybird + cable hooks, and re-run hand-on-cable verification.

Usage:
  blender -b --factory-startup --python-exit-code 1 -P promo/episodes/ep06/rebind_ep06.py
  blender -b --factory-startup --python-exit-code 1 -P promo/episodes/ep06/rebind_ep06.py -- \
    --scene promo/scenes/reels/ep06_grandpa_cable.blend \
    --model promo/models/extra_grandpa.blend \
    --output promo/scenes/reels/ep06_grandpa_cable.blend
"""

import argparse
import json
import sys
from pathlib import Path

import bpy
from mathutils import Matrix, Vector

EP06_DIR = Path(__file__).resolve().parent
REPO = EP06_DIR.parents[2]
sys.path.insert(0, str(EP06_DIR))
sys.path.insert(0, str(REPO / "promo/tools"))

import build_ep06  # noqa: E402
import cast_rig  # noqa: E402


def collect_hierarchy(root_obj):
    out = [root_obj]
    for child in list(root_obj.children):
        out.extend(collect_hierarchy(child))
    return out


def rebind(scene_path: Path, model_path: Path, output_path: Path | None):
    bpy.ops.wm.open_mainfile(filepath=str(scene_path.resolve()))
    scene = bpy.context.scene

    old_arm = bpy.data.objects.get(build_ep06.ARM_NAME)
    if old_arm is None:
        raise RuntimeError(f"Armature '{build_ep06.ARM_NAME}' not found in {scene_path}")

    saved_action = bpy.data.actions.get(build_ep06.ACTION_NAME)
    if saved_action is None:
        raise RuntimeError(f"Action '{build_ep06.ACTION_NAME}' not found in {scene_path}")
    saved_action.use_fake_user = True

    arm_loc = old_arm.location.copy()
    arm_rot_mode = old_arm.rotation_mode
    arm_rot = old_arm.rotation_euler.copy()
    arm_scale = old_arm.scale.copy()
    col = old_arm.users_collection[0] if old_arm.users_collection else scene.collection

    # Remove old grandpa armature and its body/accessory children (keep EP06_HandGrip_* to re-parent)
    to_remove = [
        o for o in collect_hierarchy(old_arm)
        if not o.name.startswith("EP06_HandGrip_")
    ]
    for obj in to_remove:
        bpy.data.objects.remove(obj, do_unlink=True)

    # Import new grandpa model
    new_arm, _ = build_ep06.load_grandpa(col, model_path.resolve())
    new_arm.location = arm_loc
    new_arm.rotation_mode = arm_rot_mode
    new_arm.rotation_euler = arm_rot
    new_arm.scale = arm_scale
    bpy.context.view_layer.update()

    # Verify canonical 52-bone compatibility
    rig = cast_rig.CastRig()
    rig.match(new_arm, cast_rig.body_for(new_arm))

    # Re-apply saved action (pure 52-bone names)
    new_arm.animation_data_clear()
    new_arm.animation_data_create()
    new_arm.animation_data.action = saved_action
    bpy.context.view_layer.update()

    # Re-attach hand grip empties to new_arm's hand_l / hand_r at new palm centers
    scene.frame_set(build_ep06.FRAME_START)
    bpy.context.view_layer.update()
    grip_l = build_ep06.attach_hand_grip(new_arm, "l", col)
    grip_r = build_ep06.attach_hand_grip(new_arm, "r", col)
    bpy.context.view_layer.update()

    # Re-create / re-hook cables cleanly to anchor, mid, and new grips
    anchor_l = bpy.data.objects["EP06_Anchor_L"]
    anchor_r = bpy.data.objects["EP06_Anchor_R"]
    mid_l = bpy.data.objects["EP06_CableMid_L"]
    mid_r = bpy.data.objects["EP06_CableMid_R"]
    cable_mat = build_ep06.make_bare_cable_material()

    # Recompute cable midpoint sag keyframes for the new model's exact hand positions
    for frame in range(build_ep06.FRAME_START, build_ep06.FRAME_END + 1):
        scene.frame_set(frame)
        bpy.context.view_layer.update()
        for anchor, grip, mid in (
            (build_ep06.ANCHOR_L, grip_l, mid_l),
            (build_ep06.ANCHOR_R, grip_r, mid_r),
        ):
            p_g = grip.matrix_world.translation
            span = (p_g - anchor).length
            taut = max(0.0, min(1.0, (span - 0.44) / 0.34))
            sag = 0.12 * (1.0 - build_ep06.smoothstep(taut))
            mid.location = anchor.lerp(p_g, 0.5) + Vector((0.0, 0.0, -sag))
            mid.keyframe_insert("location", frame=frame)

    scene.frame_set(build_ep06.FRAME_START)
    bpy.context.view_layer.update()
    cable_l = build_ep06.create_cable("EP06_Cable_L", anchor_l, mid_l, grip_l, cable_mat, col)
    cable_r = build_ep06.create_cable("EP06_Cable_R", anchor_r, mid_r, grip_r, cable_mat, col)
    bpy.context.view_layer.update()

    report = build_ep06.verify_scene(new_arm, cable_l, cable_r, grip_l, grip_r)
    print("REBIND_VERIFY_REPORT:", json.dumps(report, ensure_ascii=False))

    if output_path is not None:
        output_path.parent.mkdir(parents=True, exist_ok=True)
        bpy.context.preferences.filepaths.save_version = 0
        bpy.ops.wm.save_as_mainfile(filepath=str(output_path.resolve()), compress=True)
        print(f"Saved rebound scene to {output_path}")

    return report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--scene", type=Path, default=build_ep06.OUT_BLEND)
    parser.add_argument("--model", type=Path, default=build_ep06.GRANDPA_MODEL)
    parser.add_argument("--output", type=Path, default=None, help="If set, save rebound .blend here")
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    args = parser.parse_args(argv)
    rebind(args.scene, args.model, args.output)


if __name__ == "__main__":
    main()
