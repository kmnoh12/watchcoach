"""Check both independent press mechanisms against the final phone meshes and posed hands."""

import argparse
from pathlib import Path

import numpy as np
from check_app3d_belt_hip_levers import (
    center,
    norm,
    read,
    read_clip,
    read_parts,
    sampled,
    seated,
)
from check_app3d_rotary_torso import finger_gaps, pad_gap, span
from check_app3d_smith_benches import closed_mesh
from fit_app3d_decline_flat_presses import DECLINE, FLAT, SIDES
from fit_app3d_lower_contacts import faces_for, weights
from scipy.optimize import linprog
from scipy.spatial import ConvexHull
from upgrade_app3d_machines import decompose_frames
from upgrade_app3d_press_stations import HERE, assemble
from upgrade_app3d_pull_stations import avatar_at_key_times
from viewer3d.bench_fit import swept_clear
from viewer3d.body_fit import SkinSweep


def playback(view, key, catalog, base):
    data = view / "data"
    raw = read(data / (key + ".json"))
    keys, rows = read_clip(data / (key + ".wgm"), catalog)
    assert np.array_equal(keys, np.array(raw["acts"], "<f4"))
    times, skin = avatar_at_key_times(view / "human_v5" / (key + ".bin"), np.linspace(0, 1, 97))
    manifest = read(data / "wgm_manifest.json")
    overlay = manifest["machineOverlays"][key]
    names = [n for n in manifest["plateOverlays"][key].values() for _ in range(2)]
    if key == DECLINE:
        # Only recover the names/order of the adjustable seat pieces. The
        # positions/vertices measured below come from the shipped WGM stream.
        recipe = read(HERE / "press_station_targets.json")[key]
        built, _ = assemble(raw, recipe, {}, skin, base)
        names += [row["name"] for row in built]
    for report in ("chest_press_pad_fit", "chest_press_rest_fit"):
        info = read(data / (report + ".json"))[key]
        assert info["preceding"] == len(names)
        names += [n for n, part in info["pads"].items() for _ in range(part["records"])]
    assert len(names) == len(rows) == overlay["count"]
    assert set(names) == set(overlay["targets"].values()) and not overlay.get("covered")
    layers = {}
    for n, row in zip(names, rows):
        layers.setdefault(n, []).append(
            sampled(catalog[row["pid"]][0], (row["pos"], row["quat"], row["scale"]), keys, times)
        )
    w = {n: np.concatenate(shapes, axis=1) for n, shapes in layers.items()}
    for i, obj in enumerate(raw["objects"]):
        closed_mesh(obj)
        if str(i) not in overlay["targets"]:
            w[obj["name"]] = sampled(
                np.reshape(obj["verts"], (-1, 3)), decompose_frames(obj["m"]), keys, times
            )
        else:
            assert overlay["targets"][str(i)] == obj["name"]
    assert set(w) == {p["name"] for p in raw["objects"]}
    return w, skin


def fixed_joints(key, w):
    """Check a common point in both convex structural members, not just overlapping boxes."""
    pairs = []
    if key == FLAT:
        for i, (_, ext) in enumerate(SIDES):
            rail = "base_side" + ext
            feet = ["rubber_foot" + (f".{n:03}" if n else "") for n in (2 * i, 2 * i + 1)]
            pairs.extend(
                (rail, n)
                for n in feet
                + [
                    "front_cross",
                    "rear_cross",
                    "bench_base_tie",
                    "bench_base_tie.001",
                    "pivot_upright" + ext,
                    "rack_post" + ext,
                ]
            )
            pairs.extend(
                [("rack_post" + ext, "rear_stabilizer" + ext), ("pivot_upright" + ext, "axle_bearing" + ext)]
            )
        for pad, uprights in [
            ("seat", ["pad_upright", "pad_upright.001"]),
            ("back", ["pad_upright.002", "pad_upright.003"]),
        ]:
            for (_, ext), upright in zip(SIDES, uprights):
                mount = pad + "_mount" + ext
                pairs.extend(
                    [(pad, mount), (mount, pad + "_rail"), (pad + "_rail", upright), (upright, "lower_spine")]
                )
        pairs.extend(
            [
                ("front_cross", "spine_mount"),
                ("bench_base_tie.001", "spine_mount.001"),
                ("spine_mount", "lower_spine"),
                ("spine_mount.001", "lower_spine"),
            ]
        )
    else:
        for i, (_, ext) in enumerate(SIDES):
            rail = "side_base." + f"{2 + i:03}"
            for j in (0, 1):
                cross = f"cross_foot.{4 + j:03}"
                pairs.extend([(rail, cross), (cross, f"rubber_foot.{42 + 2 * j + i:03}")])
            pairs.extend((rail, n + ext) for n in ["rear_column", "front_stay", "guide_pedestal"])
        pairs.extend(
            [
                ("back.006", "back_support_top"),
                ("back_support_top", "back_support.003"),
                ("back_support.003", "base_rail.005"),
                ("base_rail.005", "seat_post.008"),
                ("seat.015", "seat_slide.002"),
            ]
        )
    hulls = {n: ConvexHull(w[n][0]).equations for n in {n for pair in pairs for n in pair}}
    for a, b in pairs:
        eq = np.vstack([hulls[a], hulls[b]])
        # Largest shared inscribed sphere; allow only 0.5 mm packing tolerance.
        fit = linprog(
            [0, 0, 0, -1],
            A_ub=np.column_stack([eq[:, :3], np.ones(len(eq))]),
            b_ub=-eq[:, 3],
            bounds=[(None, None)] * 4,
            method="highs",
        )
        assert fit.success and fit.x[3] >= -0.0005, (a, b, fit.message, fit.x)
    print("fixed joints:", len(pairs))


def measure(key, w, skin, base):
    decline = key == DECLINE
    assert len(skin) == 97
    fixed_joints(key, w)
    faces = np.reshape(base["triangles"], (-1, 3))
    poses = [SkinSweep(s[None], faces) for s in skin]
    fixed_sweep = SkinSweep(skin, faces)
    for n, v in w.items():
        if n.split(".")[0] in {"seat", "back", "grip"}:
            continue  # contacts checked separately below
        if np.array_equal(v[0], v[-1]):
            assert swept_clear(fixed_sweep, v[0]), n
        else:
            assert all(swept_clear(s, mesh) for mesh, s in zip(v, poses)), n
    print(key, "97 phases")
    for role, bones in [
        ("seat", ["pelvis", "thigh_l", "thigh_r"]),
        ("back", ["spine_01", "spine_02", "spine_03"]),
    ]:
        (shape,) = [v for n, v in w.items() if n.split(".")[0] == role]
        gaps = pad_gap(shape, skin, faces_for(base, bones))
        print(role, "sampled pad gap mm", np.round(1000 * span(gaps), 2))
        assert gaps.min() > -0.003 and gaps[0] < 0.024 and gaps.max() < 0.045
    for s, ext in SIDES:
        side = "r" if s < 0 else "l"
        grip_name = ("grip.018" if s < 0 else "grip.019") if decline else "grip" + ext
        grips = w[grip_name]
        g = center(grips)
        fingers = finger_gaps(grips, skin, base, side)
        assert fingers.min() > -0.0015 and fingers.max() < 0.008, (side, span(fingers))
        sole = skin[:, weights(base, ["foot_" + side, "ball_" + side]) > 0.65, 2].min(1)
        assert abs(sole).max() < 0.007
        h = center(w["horn_sleeve" + ext])
        assert np.diff(h[:, 2]).min() > 0 and 0.22 < h[-1, 2] - h[0, 2] < 0.27
        plates = [v for n, v in w.items() if n.startswith("loaded_plate") and center(v)[0, 0] * s > 0]
        assert len(plates) == 3
        for v in plates:
            p = center(v)
            assert norm((p - h)[:, 1:]).max() < 0.0005
            seated(w, p, "horn_sleeve" + ext)
        spare = w["stored_plate" + ext]
        assert np.array_equal(spare, np.broadcast_to(spare[0], spare.shape))
        seated(w, center(spare), "storage_horn" + ext)
        seated(w, center(w["plate_collar" + ext]), "horn_sleeve" + ext)

        def joint(yz, x, *parts, s=s, ext=ext):
            yz = np.broadcast_to(yz, (len(skin), 2))
            seated(w, np.column_stack([np.full(len(skin), s * x), yz]), *(n + ext for n in parts))

        if decline:
            high = center(w["upper_bearing" + ext])[0, 1:]
            low = center(w["guide_bearing" + ext])[0, 1:]
            j = center(w["rocker_pin" + ext])[:, 1:]
            assert high[1] > 1.45 and not any(
                n.startswith(("tower", "cable", "pulley", "selected_plate")) for n in w
            )
            assert (
                abs(norm(j - high) - 0.480).max() < 0.0002 and abs(norm(j - g[:, 1:]) - 0.840).max() < 0.0002
            )
            assert np.ptp(norm(g[:, 1:] - low)) < 0.0003
            joint(high, 0.495, "rear_column", "front_stay", "upper_bearing")
            joint(high, 0.565, "upper_bearing", "overhead_rocker", "load_arm")
            joint(low, 0.495, "guide_pedestal", "guide_bearing")
            joint(low, 0.424, "path_guide", "guide_bearing")
            joint(j, 0.565, "rocker_pin", "overhead_rocker")
            joint(j, 0.619, "rocker_pin", "handle_link")
            for x, n in [(0.619, "handle_link"), (0.424, "path_guide")]:
                joint(g[:, 1:], x, n, "handle_spindle")
            seated(
                w,
                np.column_stack([np.full(len(skin), s * 0.303), g[:, 1:]]),
                grip_name,
                "handle_spindle" + ext,
            )
            joint(h[:, 1:], 0.565, "load_arm", "horn_sleeve")
            joint(center(spare)[0, 1:], 0.495, "rear_column", "storage_horn")
            assert g[-1, 2] < g[0, 2] - 0.25
        else:
            pivot = center(w["press_axle" + ext])[0, 1:]
            joint(pivot, 0.49, "press_axle", "press_arm", "horn_arm")
            joint(h[:, 1:], 0.514, "horn_arm", "horn_gusset", "horn_sleeve")
            joint(center(spare)[0, 1:], 0.50, "rack_post", "storage_horn")
            joint([1.13, 0.09], 0.50, "rack_post", "base_side")
            assert np.ptp(norm(g[:, 1:] - pivot)) < 0.0003 and g[-1, 2] > g[0, 2] + 0.38
        print(
            side,
            "finger gap mm",
            np.round(1000 * span(fingers), 2),
            "grip/plate travel z mm",
            np.round(1000 * np.array([g[-1, 2] - g[0, 2], h[-1, 2] - h[0, 2]]), 1),
        )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", nargs="?", type=Path, default=Path("phone/src/main/assets/viewer3d"))
    view = parser.parse_args().view
    catalog = read_parts(view / "data/parts.bin")
    base = read(view / "human_v5/base.json")
    for key in (DECLINE, FLAT):
        w, skin = playback(view, key, catalog, base)
        measure(key, w, skin, base)
