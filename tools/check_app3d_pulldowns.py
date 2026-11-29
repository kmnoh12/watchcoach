"""Verify geometry, kinematics, and manifest hygiene for the 6 rebuilt pulldown clips."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from fit_app3d_pulldowns import CONFIGS, TARGET_KEYS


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

        # Seat and thigh roller clearance checks
        _, seat_mx, _ = _world_box(by_name["seat_pad"], 0)
        seat_gap = cfg["butt_z"] - seat_mx[2]
        if not (-0.015 <= seat_gap <= 0.020):
            errors.append(f"{key}: seat_pad top gap {seat_gap:.4f}m out of range")

        th_mn, _, _ = _world_box(by_name["thigh_roller_r"], 0)
        thigh_gap = th_mn[2] - cfg["thigh_top_z"]
        if not (-0.005 <= thigh_gap <= 0.025):
            errors.append(f"{key}: thigh_roller gap {thigh_gap:.4f}m out of range")

        # Active grip pull travel check
        g_name = cfg["grip_prefix"]
        if g_name not in by_name:
            errors.append(f"{key}: missing {g_name}")
            continue
        _, _, g0 = _world_box(by_name[g_name], 0)
        _, _, gN = _world_box(by_name[g_name], n - 1)
        pull_dz = g0[2] - gN[2]
        if pull_dz < 0.40:
            errors.append(f"{key}: active grip downward travel too small ({pull_dz:.3f}m)")

        if cfg["single_arm"]:
            idle_g = by_name.get("idle_grip_bar")
            if idle_g is None or len(idle_g["m"]) != 1:
                errors.append(f"{key}: idle_grip_bar missing or not static")

        if cfg["kind"] == "pin":
            # Weight stack & selector pin must rise when handles pull down
            for part_name in ("selected_plate_0", "selector_pin", "selector_rod"):
                if part_name not in by_name:
                    errors.append(f"{key}: missing {part_name}")
                    continue
                _, _, p0 = _world_box(by_name[part_name], 0)
                _, _, pN = _world_box(by_name[part_name], n - 1)
                rise = pN[2] - p0[2]
                if rise < 0.12:
                    errors.append(f"{key}: {part_name} rise too small ({rise:.3f}m)")
            cw_name = "counterweight_r" if cfg["single_arm"] else "counterweight_drum"
            _, _, c0 = _world_box(by_name[cw_name], 0)
            _, _, cN = _world_box(by_name[cw_name], n - 1)
            cw_rise = cN[2] - c0[2]
            if cw_rise < 0.15:
                errors.append(f"{key}: {cw_name} rise too small ({cw_rise:.3f}m)")
            print(f"OK {key}: pull_dz={pull_dz:.3f}m, stack_rise={pN[2]-p0[2]:.3f}m, cw_rise={cw_rise:.3f}m")
        else:
            # Loaded plate & horn must swing upward on pull
            lp = by_name.get("loaded_plate")
            if lp is None:
                errors.append(f"{key}: missing loaded_plate")
                continue
            _, _, lp0 = _world_box(lp, 0)
            _, _, lpN = _world_box(lp, n - 1)
            lp_rise = lpN[2] - lp0[2]
            if lp_rise < 0.10:
                errors.append(f"{key}: loaded_plate rise too small ({lp_rise:.3f}m)")
            if not cfg["single_arm"] and "loaded_plate.001" not in by_name:
                errors.append(f"{key}: missing loaded_plate.001")
            stored_plates = [o for o in clip["objects"] if o["name"].startswith("stored_plate_")]
            if len(stored_plates) < 12:
                errors.append(f"{key}: expected >=12 stored plates, got {len(stored_plates)}")
            for sp in stored_plates:
                if "kg_" not in sp["name"] or len(sp["m"]) != 1:
                    errors.append(f"{key}: stored plate {sp['name']} must declare weight and be static")
            if cfg["single_arm"]:
                idle_p = by_name.get("stored_plate_20kg_idle")
                if idle_p is None or len(idle_p["m"]) != 1:
                    errors.append(f"{key}: stored_plate_20kg_idle missing or not static")
            print(f"OK {key}: pull_dz={pull_dz:.3f}m, plate_rise={lp_rise:.3f}m")

    if errors:
        print("ERRORS:")
        for e in errors:
            print("  -", e)
        return 1
    print("ALL 6 PULLDOWN CHECKS PASSED.")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Check the 6 rebuilt pulldown machine clips.")
    parser.add_argument(
        "--viewer-dir",
        type=Path,
        default=ROOT.parent / "phone" / "src" / "main" / "assets" / "viewer3d",
    )
    args = parser.parse_args()
    raise SystemExit(check_viewer_dir(args.viewer_dir))


if __name__ == "__main__":
    main()
