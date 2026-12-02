"""Verify geometry, kinematics, viewer load-compatibility, and manifest hygiene for the 6 group-gd clips."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from fit_app3d_gd import TARGET_KEYS

PLATE_KEYS = {"hack_squat", "leg_press_45", "single_leg_press", "seated_calf"}
STACK_KEYS = {"leg_press_horizontal", "standing_calf", "glute_kickback_machine"}


def _world_box(obj, frame_idx=0):
    verts = np.asarray(obj["verts"], dtype=float).reshape(-1, 3)
    m = np.asarray(obj["m"][min(frame_idx, len(obj["m"]) - 1)], dtype=float).reshape(4, 4)
    w = verts @ m[:3, :3] + m[3, :3]
    return w.min(axis=0), w.max(axis=0), w.mean(axis=0)


def check_viewer_dir(viewer_dir: Path) -> int:
    data_dir = viewer_dir / "data"
    errors = []

    manifest_path = data_dir / "wgm_manifest.json"
    if manifest_path.exists():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        for k in TARGET_KEYS:
            if k in manifest.get("clips", []):
                errors.append(f"{k}: still listed in wgm_manifest.json clips")
            for mk in ("machineOverlays", "plateOverlays"):
                if k in manifest.get(mk, {}):
                    errors.append(f"{k}: still listed in wgm_manifest.json {mk}")

    for key in TARGET_KEYS:
        clip_path = data_dir / f"{key}.json"
        wgm_path = data_dir / f"{key}.wgm"
        if not clip_path.exists():
            errors.append(f"{key}: missing JSON")
            continue
        if wgm_path.exists():
            errors.append(f"{key}: stale .wgm file still present")

        clip = json.loads(clip_path.read_text(encoding="utf-8"))
        n = len(clip["acts"])
        by_name = {o["name"]: o for o in clip["objects"]}

        # Check all moving parts match clip acts length
        for o in clip["objects"]:
            if len(o["m"]) not in (1, n):
                errors.append(f"{key}: {o['name']} has {len(o['m'])} frames, expected 1 or {n}")

        if key in PLATE_KEYS:
            for req in ("plate_horn", "plate_horn.001", "loaded_plate", "loaded_plate.001", "collar", "collar.001"):
                if req not in by_name:
                    errors.append(f"{key}: missing {req}")
            if "loaded_plate" in by_name:
                _, _, p0 = _world_box(by_name["loaded_plate"], 0)
                _, _, pN = _world_box(by_name["loaded_plate"], n - 1)
                rise = pN[2] - p0[2]
                if rise < 0.10:
                    errors.append(f"{key}: loaded_plate rise too small ({rise:.3f}m)")
                print(f"OK {key} (plate): objects={len(clip['objects'])}, plate_rise={rise:.3f}m")
        elif key in STACK_KEYS:
            for req in ("selected_plate_0", "selected_plate_7", "rest_plate_0", "selector_pin", "selector_pin_knob", "selector_rod"):
                if req not in by_name:
                    errors.append(f"{key}: missing {req}")
            if "selected_plate_0" in by_name:
                _, _, p0 = _world_box(by_name["selected_plate_0"], 0)
                _, _, pN = _world_box(by_name["selected_plate_0"], n - 1)
                rise = pN[2] - p0[2]
                if rise < 0.05:
                    errors.append(f"{key}: selected_plate_0 rise too small ({rise:.3f}m)")
                print(f"OK {key} (stack): objects={len(clip['objects'])}, stack_rise={rise:.3f}m")

    if errors:
        print("ERRORS:")
        for e in errors:
            print("  -", e)
        return 1
    print(f"ALL {len(TARGET_KEYS)} GROUP-GD CHECKS PASSED.")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Check the 6 rebuilt group-gd leg machine clips.")
    parser.add_argument(
        "--viewer-dir",
        type=Path,
        default=ROOT.parent / "phone" / "src" / "main" / "assets" / "viewer3d",
    )
    args = parser.parse_args()
    raise SystemExit(check_viewer_dir(args.viewer_dir))


if __name__ == "__main__":
    main()
