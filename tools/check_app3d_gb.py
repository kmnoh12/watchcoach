"""Verify geometry, kinematics, and manifest hygiene for the 7 rebuilt group-gb row clips."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from fit_app3d_gb import CONFIGS, TARGET_KEYS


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
        cfg = CONFIGS[key]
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
        kind = cfg["kind"]

        if kind == "high_row":
            _, seat_mx, _ = _world_box(by_name["seat_pad"], 0)
            if abs((cfg["butt_z"] - seat_mx[2]) - 0.004) > 0.015:
                errors.append(f"{key}: seat_pad top mismatch")
            th_mn, _, _ = _world_box(by_name["thigh_roller_r"], 0)
            if not (-0.005 <= (th_mn[2] - cfg["thigh_top_z"]) <= 0.025):
                errors.append(f"{key}: thigh_roller clearance out of range")
            _, _, g0 = _world_box(by_name["neutral_grip"], 0)
            _, _, gN = _world_box(by_name["neutral_grip"], n - 1)
            travel = float(np.linalg.norm(gN - g0))
            if travel < 0.45:
                errors.append(f"{key}: grip travel too small ({travel:.3f}m)")
            _, _, lp0 = _world_box(by_name["loaded_plate"], 0)
            _, _, lpN = _world_box(by_name["loaded_plate"], n - 1)
            lp_rise = lpN[2] - lp0[2]
            if lp_rise < 0.08:
                errors.append(f"{key}: loaded_plate rise too small ({lp_rise:.3f}m)")
            if cfg["single_arm"]:
                if by_name.get("idle_grip_bar") is None or len(by_name["idle_grip_bar"]["m"]) != 1:
                    errors.append(f"{key}: idle_grip_bar missing or not static")
                if by_name.get("stored_plate_idle") is None or len(by_name["stored_plate_idle"]["m"]) != 1:
                    errors.append(f"{key}: stored_plate_idle missing or not static")
            elif "loaded_plate.001" not in by_name:
                errors.append(f"{key}: missing loaded_plate.001")
            print(f"OK {key}: travel={travel:.3f}m, plate_rise={lp_rise:.3f}m")

        elif kind == "plate_row":
            _, seat_mx, _ = _world_box(by_name["seat_pad"], 0)
            if abs((cfg["butt_z"] - seat_mx[2]) - 0.004) > 0.015:
                errors.append(f"{key}: seat_pad top mismatch")
            _, _, g0 = _world_box(by_name["neutral_grip"], 0)
            _, _, gN = _world_box(by_name["neutral_grip"], n - 1)
            pull_dy = gN[1] - g0[1]
            if pull_dy < 0.40:
                errors.append(f"{key}: pull dy too small ({pull_dy:.3f}m)")
            _, _, lp0 = _world_box(by_name["loaded_plate"], 0)
            _, _, lpN = _world_box(by_name["loaded_plate"], n - 1)
            lp_rise = lpN[2] - lp0[2]
            if lp_rise < 0.12:
                errors.append(f"{key}: loaded_plate rise too small ({lp_rise:.3f}m)")
            if cfg["single_arm"]:
                if by_name.get("idle_grip_bar") is None or len(by_name["idle_grip_bar"]["m"]) != 1:
                    errors.append(f"{key}: idle_grip_bar missing or not static")
                if by_name.get("stored_plate_idle") is None or len(by_name["stored_plate_idle"]["m"]) != 1:
                    errors.append(f"{key}: stored_plate_idle missing or not static")
            elif "loaded_plate.001" not in by_name:
                errors.append(f"{key}: missing loaded_plate.001")
            print(f"OK {key}: pull_dy={pull_dy:.3f}m, plate_rise={lp_rise:.3f}m")

        elif kind == "pin_seated_row":
            _, seat_mx, _ = _world_box(by_name["seat_pad"], 0)
            if abs((cfg["butt_z"] - seat_mx[2]) - 0.004) > 0.015:
                errors.append(f"{key}: seat_pad top mismatch")
            _, _, g0 = _world_box(by_name["grip_neutral_underhand.001"], 0)
            _, _, gN = _world_box(by_name["grip_neutral_underhand.001"], n - 1)
            pull_dy = gN[1] - g0[1]
            if pull_dy < 0.35:
                errors.append(f"{key}: pull dy too small ({pull_dy:.3f}m)")
            for part_name in ("selected_plate_0", "selector_pin", "selector_rod"):
                if part_name not in by_name:
                    errors.append(f"{key}: missing {part_name}")
                    continue
                _, _, p0 = _world_box(by_name[part_name], 0)
                _, _, pN = _world_box(by_name[part_name], n - 1)
                rise = pN[2] - p0[2]
                if rise < 0.10:
                    errors.append(f"{key}: {part_name} rise too small ({rise:.3f}m)")
            if cfg["single_arm"]:
                if by_name.get("idle_grip_bar") is None or len(by_name["idle_grip_bar"]["m"]) != 1:
                    errors.append(f"{key}: idle_grip_bar missing or not static")
            print(f"OK {key}: pull_dy={pull_dy:.3f}m, stack_rise={pN[2]-p0[2]:.3f}m")

        elif kind == "tbar_row":
            _, deck_mx, _ = _world_box(by_name["foot_deck_r"], 0)
            if abs((cfg["foot_z"] - deck_mx[2]) - 0.004) > 0.015:
                errors.append(f"{key}: foot_deck top mismatch")
            _, _, lp0 = _world_box(by_name["loaded_plate"], 0)
            _, _, lpN = _world_box(by_name["loaded_plate"], n - 1)
            lp_rise = lpN[2] - lp0[2]
            if lp_rise < 0.35:
                errors.append(f"{key}: loaded_plate rise too small ({lp_rise:.3f}m)")
            print(f"OK {key}: plate_rise={lp_rise:.3f}m")

    if errors:
        print("ERRORS:")
        for e in errors:
            print("  -", e)
        return 1
    print("ALL 7 GROUP-GB ROW CHECKS PASSED.")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Check the 7 rebuilt group-gb row machine clips.")
    parser.add_argument(
        "--viewer-dir",
        type=Path,
        default=ROOT.parent / "phone" / "src" / "main" / "assets" / "viewer3d",
    )
    args = parser.parse_args()
    raise SystemExit(check_viewer_dir(args.viewer_dir))


if __name__ == "__main__":
    main()
