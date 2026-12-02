"""Derive the unilateral leg press (Bolt Fitness STORM YETI) from leg_press_45."""
from __future__ import annotations

import argparse
import copy
import hashlib
import json
from pathlib import Path
import sys

import numpy as np

TOOLS = Path(__file__).resolve().parent
REPO = TOOLS.parent
KEY = "single_leg_press"
SOURCE = "leg_press_45"


def add_motion(bundle: Path, base: dict, manifest: dict, models: dict, rows: list):
    """Add or update the derived single_leg_press clip in an old-hand master bundle."""
    if str(TOOLS) not in sys.path:
        sys.path.insert(0, str(TOOLS))
    from build_app3d_v5 import pack_motion
    from build_v5_hand_viewer_copy import decode
    from fit_app3d_lower_contacts import weights

    # This rig's left leg is +X (working leg). The opposite right leg (-X) rests
    # on its parked sled at the frame-0 bottom pose, blended through the hip skin
    # weights so there is no hard mesh seam at the pelvis.
    source = next(row for row in manifest["clips"] if row["id"] == SOURCE)
    _, points = decode((bundle / "human_v5" / f"{SOURCE}.bin").read_bytes())
    weight = weights(base, [f"{bone}_r" for bone in ("thigh", "calf", "foot", "ball")])
    weight = np.clip(weight, 0., 1.).astype(np.float32)
    points = points.copy()
    points += (points[:1] - points) * weight[None, :, None]

    motion = {"acts": source["acts"], "frames": points}
    blob, error = pack_motion(motion, base["vertices"])
    (bundle / "human_v5" / f"{KEY}.bin").write_bytes(blob)

    gear = (bundle / "data" / f"{SOURCE}.json").read_bytes()
    (bundle / "data" / f"{KEY}.json").write_bytes(gear)

    clip = dict(
        source,
        id=KEY,
        name=KEY,
        positions=f"{KEY}.positions.bin",
        json=f"{KEY}.json",
        hand_posture_browser_reviewed=False,
    )
    manifest["clips"] = sorted(
        [c for c in manifest["clips"] if c["id"] != KEY] + [clip],
        key=lambda c: c["id"],
    )
    models[KEY] = [KEY]
    row = dict(
        id=KEY,
        source_sha256=hashlib.sha256(points.tobytes()).hexdigest(),
        packed_sha256=hashlib.sha256(blob).hexdigest(),
        equipment_sha256=hashlib.sha256(gear).hexdigest(),
        maximum_error_mm=error,
        frames=len(points),
    )
    rows[:] = sorted([r for r in rows if r["id"] != KEY] + [row], key=lambda r: r["id"])


def install_oldhand(bundle: Path):
    """Install/update single_leg_press in the old-hand master bundle."""
    base = json.loads((bundle / "human_v5/base.json").read_text(encoding="utf-8"))
    manifest_path = bundle / "human_v5/manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    models_path = bundle / "exercise_models.json"
    models = json.loads(models_path.read_text(encoding="utf-8"))
    report_path = bundle / "v5_bundle_report.json"
    report = json.loads(report_path.read_text(encoding="utf-8"))

    add_motion(bundle, base, manifest, models, report["rows"])

    manifest_path.write_text(
        json.dumps(manifest, ensure_ascii=False, separators=(",", ":")), encoding="utf-8"
    )
    models_path.write_text(
        json.dumps(models, ensure_ascii=False, separators=(",", ":")), encoding="utf-8"
    )
    report["models"] = len(report["rows"])
    report["exercises"] = len(models)
    report["maximum_error_mm"] = max(r["maximum_error_mm"] for r in report["rows"])
    report["bytes"] = sum(p.stat().st_size for p in bundle.rglob("*") if p.is_file())
    report_path.write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(f"Installed {KEY} in {bundle} (models={report['models']}, exercises={report['exercises']})")


def build_equipment(clip):
    """Build the split-sled Bolt Fitness STORM YETI unilateral 45-deg leg press."""
    from fit_app3d_gd import (
        CHROME,
        FOOT_TREAD,
        FRAME_BLACK,
        FRAME_DARK,
        RUBBER,
        _resample_track,
        _world_centers,
        add_loading_horn_set,
        build_leg_press_45,
        make_box_obj,
        make_oriented_box,
        make_rod_obj,
        make_tube_obj,
        translate_obj,
    )
    from scipy.spatial.transform import Rotation

    by_name = {o["name"]: o for o in clip["objects"]}
    track = _resample_track(_world_centers(by_name["footplate"]), len(clip["acts"]))
    travel = track - track[0]

    common = build_leg_press_45(clip)
    objs = [o for o in common if len(o["m"]) == 1]
    sleeves = {o["name"]: o for o in common if o["name"].startswith("rail_sleeve_")}

    turn = Rotation.from_euler("x", -45., degrees=True).as_matrix()
    normal, tangent = turn[:, 1], turn[:, 2]  # normal=(0,+.707,-.707), tangent=(0,+.707,+.707)
    sled_rot = Rotation.from_euler("x", 45., degrees=True).as_matrix()

    # Crossbar on rear tower anchoring the two low inner linear guide rails (t = -0.285).
    objs.append(
        make_tube_obj("tower_cross_inner", [-0.46, -1.10, 1.288], [0.46, -1.10, 1.288], 0.056, FRAME_BLACK)
    )

    for side, tag in ((-1, "l"), (1, "r")):
        cx = side * 0.215
        inner_x = side * 0.095
        delta = travel if side > 0 else travel[:1]

        # Low inner guide rail below the footplate bottom (t = -0.185) and legs (t >= -0.114),
        # anchored to base_cross_mid at the bottom and tower_cross_inner at the top.
        p_rail_mid = np.array([inner_x, -0.151, 0.754]) - 0.285 * tangent
        p_rail_bot = p_rail_mid + 0.700 * normal
        p_rail_top = p_rail_mid - 1.040 * normal
        objs.append(make_rod_obj(f"guide_rail_inner_{tag}", p_rail_bot, p_rail_top, 0.022, CHROME, sides=20))
        objs.append(
            make_oriented_box(
                f"rail_stop_inner_{tag}", p_rail_mid + 0.145 * normal, [0.072, 0.070, 0.072],
                sled_rot, RUBBER, bevel=0.005,
            )
        )
        objs.append(
            make_box_obj(
                f"rail_top_cap_inner_{tag}",
                [inner_x - 0.036, p_rail_top[1] - 0.04, p_rail_top[2] - 0.038],
                [inner_x + 0.036, p_rail_top[1] + 0.03, p_rail_top[2] + 0.038],
                FRAME_DARK,
                bevel=0.004,
            )
        )

        # Independent carriage: outer + inner linear bearing sleeves, split backing,
        # split footplate, top grab handle, and twin outboard loading horns.
        sleeve = copy.deepcopy(sleeves[f"rail_sleeve_{tag}"])
        inner_sleeve_c = p_rail_mid - 0.095 * normal
        inner_sleeve = make_oriented_box(
            f"rail_sleeve_inner_{tag}", inner_sleeve_c, [0.084, 0.34, 0.084],
            sled_rot, FRAME_DARK, bevel=0.007,
        )
        moving = [sleeve, inner_sleeve]

        # Split footplate positioned so soles sit 2.2-3.4 mm off the tread with 0 mm sink.
        fp_center = np.array([cx, -0.151, 0.754]) + 0.055 * tangent + 0.0045 * normal
        moving.append(
            make_oriented_box(f"footplate_{tag}", fp_center, [0.360, 0.046, 0.480], turn, FRAME_BLACK, bevel=0.007)
        )
        moving.append(
            make_oriented_box(
                f"foot_surface_{tag}", fp_center + 0.029 * normal, [0.334, 0.012, 0.436],
                turn, FOOT_TREAD, bevel=0.002,
            )
        )
        for i in range(-2, 3):
            rib_c = fp_center + 0.035 * normal + i * 0.082 * tangent
            moving.append(
                make_oriented_box(
                    f"foot_rib_{tag}.{i + 2:03d}", rib_c, [0.312, 0.003, 0.012],
                    turn, FRAME_DARK, bevel=0.0008,
                )
            )

        # Top grab bar above each independent footplate.
        bar_top = fp_center + 0.295 * tangent - 0.008 * normal
        bar_base = fp_center + 0.235 * tangent - 0.008 * normal
        moving.append(
            make_tube_obj(
                f"footplate_top_bar_{tag}",
                [cx - 0.11, bar_top[1], bar_top[2]],
                [cx + 0.11, bar_top[1], bar_top[2]],
                0.024,
                CHROME,
            )
        )
        for ds, stag in ((-1, "a"), (1, "b")):
            sx = cx + ds * 0.095
            moving.append(
                make_tube_obj(
                    f"footplate_bar_stem_{tag}_{stag}",
                    [sx, bar_base[1], bar_base[2]],
                    [sx, bar_top[1], bar_top[2]],
                    0.022,
                    FRAME_DARK,
                )
            )

        # Backing frame strictly behind the footplate (n <= -0.020) and clear of both guide rails.
        p_riser_bot = np.array([inner_x, -0.151, 0.754]) - 0.239 * tangent - 0.050 * normal
        p_riser_top = np.array([inner_x, -0.151, 0.754]) + 0.190 * tangent - 0.050 * normal
        moving.append(make_tube_obj(f"sled_inner_riser_{tag}", p_riser_bot, p_riser_top, 0.048, FRAME_BLACK))
        p_sl_top = inner_sleeve_c + 0.046 * tangent
        moving.append(
            make_tube_obj(f"sled_inner_link_{tag}", p_sl_top, p_riser_bot + 0.004 * tangent, 0.040, FRAME_BLACK)
        )

        outer_plate_x = side * 0.390
        for idx_s, station in enumerate((-0.090, 0.180)):
            m_pt = np.array([0.0, -0.151, 0.754]) + station * tangent - 0.050 * normal
            a, b = m_pt.copy(), m_pt.copy()
            a[0], b[0] = inner_x, outer_plate_x
            moving.append(make_tube_obj(f"sled_backing_{tag}.{idx_s:03d}", a, b, 0.052, FRAME_BLACK))

        p_out_bot = np.array([side * 0.382, -0.151, 0.754]) - 0.090 * tangent - 0.050 * normal
        p_out_top = np.array([side * 0.382, -0.151, 0.754]) + 0.180 * tangent - 0.050 * normal
        moving.append(make_tube_obj(f"sled_outer_spine_{tag}", p_out_bot, p_out_top, 0.052, FRAME_BLACK))
        moving.append(
            make_tube_obj(
                f"sled_sleeve_link_{tag}",
                [side * 0.382, -0.180, 0.693],
                [side * 0.408, -0.180, 0.693],
                0.054,
                FRAME_BLACK,
            )
        )

        # Twin outboard loading horns per carriage (4 total), mounted outboard of rail_beam
        # and above rail_beam so loaded plates stay clear along the full stroke.
        carriage = np.array([0.0, -0.180, 0.693])
        p_out_sleeve = carriage.copy()
        p_out_sleeve[0] = side * 0.494
        p_horn_post_bot = carriage.copy()
        p_horn_post_bot[0] = side * 0.595
        p_horn_post_top = carriage + 0.480 * tangent
        p_horn_post_top[0] = side * 0.595
        moving.append(make_tube_obj(f"load_horn_stub_{tag}", p_out_sleeve, p_horn_post_bot, 0.054, FRAME_BLACK))
        moving.append(make_tube_obj(f"load_horn_upright_{tag}", p_horn_post_bot, p_horn_post_top, 0.054, FRAME_BLACK))
        p_sleeve_up = carriage - 0.14 * normal + 0.03 * tangent
        p_sleeve_up[0] = side * 0.494
        moving.append(
            make_tube_obj(f"load_horn_brace_{tag}", p_sleeve_up, p_horn_post_top - 0.06 * tangent, 0.044, FRAME_BLACK)
        )

        for station, suffix in zip((0.0, 0.480), (".001", ".003") if side < 0 else ("", ".002")):
            anchor = carriage + station * tangent
            add_loading_horn_set(
                moving, side, side * 0.610, anchor[1], anchor[2], suffix, horn_len=0.36, n_plates=1
            )
            moving[-3]["name"] += suffix

        for o in moving:
            objs.append(translate_obj(o, delta))

    return objs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, default=REPO / "work/viewer3d-oldhand")
    args = parser.parse_args()
    install_oldhand(args.bundle.resolve())


if __name__ == "__main__":
    main()
