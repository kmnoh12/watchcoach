"""Verify geometry, kinematics, and manifest hygiene for the 4 group-ge clips."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from fit_app3d_ge import TARGET_KEYS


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
            errors.append(f"{key}: stale .wgm still present")
        clip = json.loads(clip_path.read_text(encoding="utf-8"))
        n = len(clip["acts"])
        by = {o["name"]: o for o in clip["objects"]}

        if key == "preacher_machine":
            _, _, g0 = _world_box(by["grip"], 0)
            _, _, gN = _world_box(by["grip"], n - 1)
            arc_dz = gN[2] - g0[2]
            if arc_dz < 0.35:
                errors.append(f"{key}: grip rise too small ({arc_dz:.3f}m)")
            for pn in ("selected_plate_0", "selector_pin", "selector_rod"):
                _, _, p0 = _world_box(by[pn], 0)
                _, _, pN = _world_box(by[pn], n - 1)
                if pN[2] - p0[2] < 0.18:
                    errors.append(f"{key}: {pn} rise too small ({pN[2]-p0[2]:.3f}m)")
            print(f"OK {key}: grip_dz={arc_dz:.3f}m, stack_rise={pN[2]-p0[2]:.3f}m")

        elif key == "lat_pulldown~g=mag":
            _, _, g0 = _world_box(by["grip_mainl"], 0)
            _, _, gN = _world_box(by["grip_mainl"], n - 1)
            pull_dz = g0[2] - gN[2]
            if pull_dz < 0.45:
                errors.append(f"{key}: MAG grip pull travel too small ({pull_dz:.3f}m)")
            for pn in ("selected_plate_0", "selector_pin", "selector_rod"):
                _, _, p0 = _world_box(by[pn], 0)
                _, _, pN = _world_box(by[pn], n - 1)
                if pN[2] - p0[2] < 0.45:
                    errors.append(f"{key}: {pn} rise too small ({pN[2]-p0[2]:.3f}m)")
            for req in ("mag_outer_wing_l", "mag_outer_wing_r", "mag_palm_lip_l", "mag_palm_lip_r"):
                if req not in by:
                    errors.append(f"{key}: missing MAG grip part {req}")
            print(f"OK {key}: pull_dz={pull_dz:.3f}m, stack_rise={pN[2]-p0[2]:.3f}m")

        else:
            # Smith machines
            _, _, b0 = _world_box(by["bar"], 0)
            _, _, bN = _world_box(by["bar"], n - 1)
            bar_dz = bN[2] - b0[2]
            if bar_dz < 0.40:
                errors.append(f"{key}: bar travel too small ({bar_dz:.3f}m)")
            for pn in ("loading_sleeve", "loading_sleeve.001", "plate", "plate.002", "plate_collar", "plate_collar.001"):
                if pn not in by:
                    errors.append(f"{key}: missing {pn}")
                    continue
                _, _, p0 = _world_box(by[pn], 0)
                _, _, pN = _world_box(by[pn], n - 1)
                if abs((pN[2] - p0[2]) - bar_dz) > 0.005:
                    errors.append(f"{key}: {pn} travel {pN[2]-p0[2]:.3f}m != bar {bar_dz:.3f}m")
            # Check hook clearance from rack_tooth
            _, hook_mx, _ = _world_box(by["hook_tip"], 0)
            tooth_mn, _, _ = _world_box(by["rack_tooth_l_0"], 0)
            gap_y = tooth_mn[1] - hook_mx[1]
            if gap_y < 0.005:
                errors.append(f"{key}: hook_tip too close to rack_tooth (gap_y={gap_y:.4f}m)")
            print(f"OK {key}: bar_dz={bar_dz:.3f}m, hook_gap_y={gap_y*1000:.1f}mm")

    if errors:
        print("ERRORS:")
        for e in errors:
            print("  -", e)
        return 1
    print("ALL 4 GROUP-GE CHECKS PASSED.")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Check the 4 group-ge machine clips.")
    parser.add_argument(
        "--viewer-dir",
        type=Path,
        default=ROOT.parent / "phone" / "src" / "main" / "assets" / "viewer3d",
    )
    args = parser.parse_args()
    raise SystemExit(check_viewer_dir(args.viewer_dir))


if __name__ == "__main__":
    main()
