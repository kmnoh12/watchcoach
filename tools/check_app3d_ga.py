"""Verify geometry, kinematics, load travel, and manifest hygiene for the 5 Group GA clips."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from fit_app3d_ga import TARGET_KEYS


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

        if "seat_pad" not in by_name or "back_pad" not in by_name:
            errors.append(f"{key}: missing seat_pad or back_pad")
            continue

        if key == "chest_press_variants~m=lying_incline":
            for g in ("grip", "grip.001"):
                _, _, g0 = _world_box(by_name[g], 0)
                _, _, gN = _world_box(by_name[g], n - 1)
                if gN[2] - g0[2] < 0.40:
                    errors.append(f"{key}: {g} rise too small ({gN[2]-g0[2]:.3f}m)")
            for lp in ("loaded_plate", "loaded_plate.001"):
                _, _, p0 = _world_box(by_name[lp], 0)
                _, _, pN = _world_box(by_name[lp], n - 1)
                rise = pN[2] - p0[2]
                if rise < 0.15:
                    errors.append(f"{key}: {lp} must rise on press, got {rise:+.3f}m")
            print(f"OK {key}: grip_dz={gN[2]-g0[2]:+.3f}m, plate_dz={pN[2]-p0[2]:+.3f}m")

        elif key == "chest_press_variants~m=incline_pin":
            for suffix in ("", ".001"):
                for pn in (f"selected_plate_0{suffix}", f"selector_pin{suffix}", f"selector_rod{suffix}"):
                    if pn not in by_name:
                        errors.append(f"{key}: missing {pn}")
                        continue
                    _, _, p0 = _world_box(by_name[pn], 0)
                    _, _, pN = _world_box(by_name[pn], n - 1)
                    if pN[2] - p0[2] < 0.12:
                        errors.append(f"{key}: {pn} rise too small ({pN[2]-p0[2]:+.3f}m)")
            _, _, sp0 = _world_box(by_name["selected_plate_0"], 0)
            _, _, spN = _world_box(by_name["selected_plate_0"], n - 1)
            print(f"OK {key}: dual_stack_rise={spN[2]-sp0[2]:+.3f}m")

        elif key in ("chest_press_variants~m=incline_plate", "chest_press_variants~m=plate"):
            for lp in ("loaded_plate", "loaded_plate.001"):
                if lp not in by_name:
                    errors.append(f"{key}: missing {lp}")
                    continue
                _, _, p0 = _world_box(by_name[lp], 0)
                _, _, pN = _world_box(by_name[lp], n - 1)
                rise = pN[2] - p0[2]
                if rise < 0.10:
                    errors.append(f"{key}: {lp} rise too small ({rise:+.3f}m)")
            print(f"OK {key}: plate_rise={pN[2]-p0[2]:+.3f}m")

        elif key == "dip_machine":
            _, _, g0 = _world_box(by_name["handle_grip"], 0)
            _, _, gN = _world_box(by_name["handle_grip"], n - 1)
            dip_dz = g0[2] - gN[2]
            if dip_dz < 0.18:
                errors.append(f"{key}: handle_grip downward travel too small ({dip_dz:.3f}m)")
            for pn in ("selected_plate_0", "selector_pin", "selector_rod"):
                if pn not in by_name:
                    errors.append(f"{key}: missing {pn}")
                    continue
                _, _, p0 = _world_box(by_name[pn], 0)
                _, _, pN = _world_box(by_name[pn], n - 1)
                if pN[2] - p0[2] < 0.10:
                    errors.append(f"{key}: {pn} rise too small ({pN[2]-p0[2]:+.3f}m)")
            _, _, sp0 = _world_box(by_name["selected_plate_0"], 0)
            _, _, spN = _world_box(by_name["selected_plate_0"], n - 1)
            print(f"OK {key}: dip_dz={dip_dz:.3f}m, stack_rise={spN[2]-sp0[2]:+.3f}m")

    if errors:
        print("ERRORS:")
        for e in errors:
            print("  -", e)
        return 1
    print("ALL 5 GROUP GA CHECKS PASSED.")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Check the 5 rebuilt Group GA clips.")
    parser.add_argument(
        "--viewer-dir",
        type=Path,
        default=ROOT.parent / "phone" / "src" / "main" / "assets" / "viewer3d",
    )
    args = parser.parse_args()
    raise SystemExit(check_viewer_dir(args.viewer_dir))


if __name__ == "__main__":
    main()
