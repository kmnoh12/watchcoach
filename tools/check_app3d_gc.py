"""Verify geometry, kinematics, load-rig naming, and manifest hygiene for the 5 group-GC clips."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from fit_app3d_gc import REBUILT_KEYS, SMITH_KEY


def _world_box(obj, frame_idx=0):
    verts = np.asarray(obj["verts"], dtype=float).reshape(-1, 3)
    m = np.asarray(obj["m"][min(frame_idx, len(obj["m"]) - 1)], dtype=float).reshape(4, 4)
    w = verts @ m[:3, :3] + m[3, :3]
    return w.min(axis=0), w.max(axis=0), w.mean(axis=0)


def check_viewer_dir(viewer_dir: Path) -> int:
    data_dir = viewer_dir / "data"
    errors = []

    # 1. Verify exercise_models.json split
    em_path = viewer_dir / "exercise_models.json"
    if em_path.exists():
        em = json.loads(em_path.read_text(encoding="utf-8"))
        if em.get("machine_shoulder_press") != ["shoulder_press_machine~m=pin"]:
            errors.append(f"exercise_models.json: machine_shoulder_press={em.get('machine_shoulder_press')}")
        if em.get("machine_shoulder_press_plate") != ["shoulder_press_machine"]:
            errors.append(f"exercise_models.json: machine_shoulder_press_plate={em.get('machine_shoulder_press_plate')}")

    if not (viewer_dir / "human_v5" / "shoulder_press_machine~m=pin.bin").exists():
        errors.append("human_v5/shoulder_press_machine~m=pin.bin missing")

    # 2. Manifest hygiene for rebuilt keys
    manifest_path = data_dir / "wgm_manifest.json"
    if manifest_path.exists():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        for k in REBUILT_KEYS:
            if k in manifest.get("clips", []):
                errors.append(f"{k}: still listed in wgm_manifest.json clips")
            for mk in ("machineOverlays", "plateOverlays"):
                if k in manifest.get(mk, {}):
                    errors.append(f"{k}: still listed in wgm_manifest.json {mk}")

    for k in REBUILT_KEYS:
        if (data_dir / f"{k}.wgm").exists():
            errors.append(f"{k}: stale .wgm still present")

    # 3. Check shoulder_press_machine~m=pin (Precor Vitality pin-loaded)
    clip = json.loads((data_dir / "shoulder_press_machine~m=pin.json").read_text(encoding="utf-8"))
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    _, _, g0 = _world_box(by_name["grip.004"], 0)
    _, _, gN = _world_box(by_name["grip.004"], n - 1)
    grip_dz = gN[2] - g0[2]
    if grip_dz < 0.30:
        errors.append(f"shoulder_press_machine~m=pin: grip rise too small ({grip_dz:.3f}m)")
    for nm in ("selected_plate_0", "selector_pin", "selector_rod"):
        _, _, p0 = _world_box(by_name[nm], 0)
        _, _, pN = _world_box(by_name[nm], n - 1)
        rise = pN[2] - p0[2]
        if rise < 0.12:
            errors.append(f"shoulder_press_machine~m=pin: {nm} rise too small ({rise:.3f}m)")
    print(f"OK shoulder_press_machine~m=pin: grip_dz={grip_dz:.3f}m, stack_rise={pN[2]-p0[2]:.3f}m")

    # 4. Check shoulder_press_machine (Hammer Strength plate-loaded)
    clip = json.loads((data_dir / "shoulder_press_machine.json").read_text(encoding="utf-8"))
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    _, _, g0 = _world_box(by_name["grip.004"], 0)
    _, _, gN = _world_box(by_name["grip.004"], n - 1)
    for nm in ("loaded_plate", "loaded_plate.001", "plate_horn", "plate_horn.001"):
        _, _, p0 = _world_box(by_name[nm], 0)
        _, _, pN = _world_box(by_name[nm], n - 1)
        rise = pN[2] - p0[2]
        if rise < 0.14:
            errors.append(f"shoulder_press_machine: {nm} rise too small ({rise:.3f}m)")
    print(f"OK shoulder_press_machine: grip_dz={gN[2]-g0[2]:.3f}m, plate_rise={pN[2]-p0[2]:.3f}m")

    # 5. Check pec_deck~m=reverse (DRAX)
    clip = json.loads((data_dir / "pec_deck~m=reverse.json").read_text(encoding="utf-8"))
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    _, _, k0 = _world_box(by_name["grip_knuckle.001"], 0)
    _, _, kN = _world_box(by_name["grip_knuckle.001"], n - 1)
    sweep_dx = kN[0] - k0[0]
    if sweep_dx < 0.55:
        errors.append(f"pec_deck~m=reverse: arm sweep dx too small ({sweep_dx:.3f}m)")
    for nm in ("selected_plate_0", "selector_pin", "selector_rod"):
        _, _, p0 = _world_box(by_name[nm], 0)
        _, _, pN = _world_box(by_name[nm], n - 1)
        rise = pN[2] - p0[2]
        if rise < 0.12:
            errors.append(f"pec_deck~m=reverse: {nm} rise too small ({rise:.3f}m)")
    print(f"OK pec_deck~m=reverse: sweep_dx={sweep_dx:.3f}m, stack_rise={pN[2]-p0[2]:.3f}m")

    # 6. Check viking_press (Gymleco)
    clip = json.loads((data_dir / "viking_press.json").read_text(encoding="utf-8"))
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    _, _, g0 = _world_box(by_name["shoulder_grip"], 0)
    _, _, gN = _world_box(by_name["shoulder_grip"], n - 1)
    grip_dz = gN[2] - g0[2]
    if grip_dz < 0.50:
        errors.append(f"viking_press: grip rise too small ({grip_dz:.3f}m)")
    for nm in ("loaded_plate", "loaded_plate.001", "plate_horn", "plate_horn.001"):
        _, _, p0 = _world_box(by_name[nm], 0)
        _, _, pN = _world_box(by_name[nm], n - 1)
        rise = pN[2] - p0[2]
        if rise < 0.22:
            errors.append(f"viking_press: {nm} rise too small ({rise:.3f}m)")
    # Verify base stays clear of standing lifter's feet (y < -0.35)
    _, mx_base, _ = _world_box(by_name["base_cross_front"], 0)
    if mx_base[1] > -0.35:
        errors.append(f"viking_press: base_cross_front encroaches on lifter feet (y_max={mx_base[1]:.3f}m)")
    print(f"OK viking_press: grip_dz={grip_dz:.3f}m, plate_rise={pN[2]-p0[2]:.3f}m")

    # 7. Check smith_seated_shoulder_press (unlatched hook clearance + grounded shoes)
    clip = json.loads((data_dir / f"{SMITH_KEY}.json").read_text(encoding="utf-8"))
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    teeth = [o for o in clip["objects"] if o["name"].startswith("rack_tooth")]
    tooth_ymin = min(_world_box(t, 0)[0][1] for t in teeth)
    hook_ymax = max(_world_box(by_name["hook_tip"], f)[1][1] for f in range(n))
    gap_mm = (tooth_ymin - hook_ymax) * 1000.0
    if gap_mm < 5.0:
        errors.append(f"{SMITH_KEY}: hook_tip clearance to rack_tooth too small ({gap_mm:.2f}mm)")
    mn_shoe, _, _ = _world_box(by_name["rail_shoe_fl"], 0)
    if abs(mn_shoe[2]) > 0.002:
        errors.append(f"{SMITH_KEY}: rail_shoe_fl not grounded (z_min={mn_shoe[2]:.4f}m)")
    print(f"OK {SMITH_KEY}: hook_tooth_gap={gap_mm:.2f}mm, rail_shoe_z={mn_shoe[2]:.4f}m")

    if errors:
        print("ERRORS:")
        for e in errors:
            print("  -", e)
        return 1
    print("ALL 5 GROUP-GC CHECKS PASSED.")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Check the 5 group-GC shoulder machine clips.")
    parser.add_argument(
        "--viewer-dir",
        type=Path,
        default=ROOT.parent / "phone" / "src" / "main" / "assets" / "viewer3d",
    )
    args = parser.parse_args()
    raise SystemExit(check_viewer_dir(args.viewer_dir))


if __name__ == "__main__":
    main()
