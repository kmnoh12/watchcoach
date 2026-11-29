"""Verify assisted_pullup and lying_decline in the final phone meshes."""
import argparse
from pathlib import Path

import numpy as np
from scipy.optimize import linprog
from scipy.spatial import ConvexHull

from check_app3d_assist_stations import playback as assist_playback
from check_app3d_belt_hip_levers import center, norm, read, read_clip, read_parts, sampled, seated
from check_app3d_rotary_torso import end_rings, faces_for, finger_gaps, pad_gap, span
from check_app3d_smith_benches import closed_mesh
from fit_app3d_decline_flat_presses import SIDES
from fit_app3d_gg import LYING_DECLINE, PULLUP, Z
from fit_app3d_lower_contacts import weights
from upgrade_app3d_machines import decompose_frames
from upgrade_app3d_pull_stations import avatar_at_key_times


def check_pullup(view, base, parts):
    w, skin = assist_playback(view, PULLUP, base, parts)

    def group(s):
        return [w[n] for n in sorted(w) if n.split(".")[0] == s]

    def one(s):
        (v,) = group(s)
        return v

    pad = one("knee_pad")
    delta = center(pad) - center(pad)[0]
    assert abs(delta[:, :2]).max() < 0.0001
    print(PULLUP, len(skin), "samples; vertical travel mm", round(delta[-1, 2] * 1000, 2))
    assert abs(delta[-1, 2] - 0.44) < 0.015
    for side in "lr":
        g = pad_gap(pad, skin, faces_for(base, ["calf_" + side, "thigh_" + side]))
        hand = skin[:, weights(base, ["hand_" + side]) > 0.6]
        grip = min(
            group("wide_grip"),
            key=lambda v: abs(center(v)[0, 0] - hand[0, :, 0].mean()),
        )
        hand_dist = np.linalg.norm(hand[:, :, 1:] - center(grip)[:, None, 1:], axis=-1).min(axis=1)
        print(side, "knee / hand-axis mm", *(np.round(1000 * span(v), 2) for v in [g, hand_dist]))
        assert -0.001 < g.min() <= g.max() < 0.009 and hand_dist.max() < 0.035
    for n in (
        "carriage_cross",
        "guide_bushing",
        "pad_bracket",
        "carriage_eye",
        "knee_pan",
        "knee_pan_socket",
    ):
        for v in group(n):
            assert abs(v - v[0] - delta[:, None]).max() < 0.00025, n
    selected, rest = group("selected_weight"), group("unselected_weight")
    assert len(selected) == 4 and len(rest) == 3
    for v in selected + group("selector_rod") + group("selector_pin"):
        assert abs(v - v[0] + delta[:, None]).max() < 0.00025
    assert all(np.array_equal(v[0], v[-1]) for v in rest)
    gap = selected[0][:, :, 2].min(1) - rest[-1][:, :, 2].max(1)
    assert 0 < gap.min() < 0.006

    # Cable join and length conservation
    first, bridge, last = group("cable")
    hubs = [center(v)[0] for v in group("pulley_hub")]
    along = hubs[1] - hubs[0]
    along /= norm(along)
    axis = np.cross(along, Z)
    start = center(one("selector_rod"))
    start[:, 2] = one("selector_rod")[:, :, 2].max(1) - 0.002
    paths = [end_rings(first, Z, start)]
    errors = [norm(paths[0][0] - start)]
    for i, c in enumerate(hubs):
        if i == 1:
            paths.append(end_rings(bridge, along, paths[-1][1]))
        for j in range(8) if i == 0 else reversed(range(8)):
            v = w[f"sheave_wrap_{i}_{j}"]
            a, b = v[:, -2], v[:, -1]
            paths.append((a, b) if i == 0 else (b, a))
    paths.append(end_rings(last, -Z, paths[-1][1]))
    errors.extend(norm(v - u) for (_, u), (v, _) in zip(paths, paths[1:]))
    slack = np.ptp(sum(norm(v - u) for u, v in paths))
    print("pullup max cable join / length change mm", np.round([np.max(errors) * 1000, slack * 1000], 3))
    assert np.max(errors) < 0.001 and slack < 0.0004


def check_lying_decline(view, base, parts):
    data = view / "data"
    raw = read(data / (LYING_DECLINE + ".json"))
    keys, rows = read_clip(data / (LYING_DECLINE + ".wgm"), parts)
    assert np.array_equal(keys, np.array(raw["acts"], "<f4"))
    times, skin = avatar_at_key_times(view / "human_v5" / (LYING_DECLINE + ".bin"), np.linspace(0, 1, 97))
    manifest = read(data / "wgm_manifest.json")
    overlay = manifest["machineOverlays"][LYING_DECLINE]
    names = [n for n in manifest["plateOverlays"][LYING_DECLINE].values() for _ in range(2)]
    for report in ("chest_press_pad_fit", "chest_press_rest_fit"):
        info = read(data / (report + ".json"))[LYING_DECLINE]
        assert info["preceding"] == len(names)
        names += [n for n, part in info["pads"].items() for _ in range(part["records"])]
    assert len(names) == len(rows) == overlay["count"]
    layers = {}
    for n, row in zip(names, rows):
        layers.setdefault(n, []).append(
            sampled(parts[row["pid"]][0], (row["pos"], row["quat"], row["scale"]), keys, times)
        )
    w = {n: np.concatenate(shapes, axis=1) for n, shapes in layers.items()}
    for i, obj in enumerate(raw["objects"]):
        closed_mesh(obj)
        if str(i) not in overlay["targets"]:
            w[obj["name"]] = sampled(
                np.reshape(obj["verts"], (-1, 3)), decompose_frames(obj["m"]), keys, times
            )

    # Check pad gaps
    for role, bones in [
        ("seat", ["pelvis", "thigh_l", "thigh_r"]),
        ("back", ["spine_01", "spine_02", "spine_03"]),
    ]:
        gaps = pad_gap(w[role], skin, faces_for(base, bones))
        print(LYING_DECLINE, role, "pad gap mm", np.round(1000 * span(gaps), 2))
        assert gaps.min() > -0.008 and gaps.max() < 0.020

    # Check pressing-side plates rise monotonically and stay clear of floor
    for s, ext in SIDES:
        side = "r" if s < 0 else "l"
        grips = w["grip" + ext]
        g = center(grips)
        fingers = finger_gaps(grips, skin, base, side)
        assert fingers.min() > -0.002 and fingers.max() < 0.009, (side, span(fingers))
        h = center(w["horn_sleeve" + ext])
        assert np.diff(h[:, 2]).min() > 0, "plates must rise when pressing"
        assert 0.18 < h[-1, 2] - h[0, 2] < 0.30, (h[0, 2], h[-1, 2])
        plates = [v for n, v in w.items() if n.startswith("loaded_plate") and center(v)[0, 0] * s > 0]
        assert len(plates) == 3
        for v in plates:
            p = center(v)
            assert norm((p - h)[:, 1:]).max() < 0.0005
            assert v[:, :, 2].min() > 0.05, "plates must clear the floor"
            seated(w, p, "horn_sleeve" + ext)
        spare = w["stored_plate" + ext]
        assert np.array_equal(spare, np.broadcast_to(spare[0], spare.shape))
        seated(w, center(spare), "storage_horn" + ext)
        seated(w, center(w["plate_collar" + ext]), "horn_sleeve" + ext)
        pivot = center(w["press_axle" + ext])[0, 1:]
        assert np.ptp(norm(g[:, 1:] - pivot)) < 0.0004
        print(
            LYING_DECLINE,
            side,
            "grip/plate travel z mm",
            np.round(1000 * np.array([g[-1, 2] - g[0, 2], h[-1, 2] - h[0, 2]]), 1),
        )


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("viewer", nargs="?", type=Path, default=Path("phone/src/main/assets/viewer3d"))
    view = p.parse_args().viewer
    base = read(view / "human_v5/base.json")
    parts = read_parts(view / "data/parts.bin")
    check_pullup(view, base, parts)
    check_lying_decline(view, base, parts)
