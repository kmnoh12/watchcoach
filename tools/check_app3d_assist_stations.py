"""Measure both assist stations in the final phone meshes, including between equipment keys."""

import argparse
from pathlib import Path

import numpy as np

from check_app3d_belt_hip_levers import center, read, read_clip, read_parts, sampled, seated, norm
from check_app3d_rotary_torso import end_rings, faces_for, finger_gaps, pad_gap, span
from check_app3d_smith_benches import closed_mesh
from fit_app3d_assist_stations import KEYS, Z
from fit_app3d_lower_contacts import weights
from upgrade_app3d_machines import decompose_frames
from upgrade_app3d_pull_stations import avatar_at_key_times, verify_skin
from upgrade_app3d_upper_stations import HERE, TARGETS, build_model, load_source
from bench_fit import swept_clear
from body_fit import SkinSweep


def playback(view, key, base, parts):
    data = view / "data"
    raw = read(data / (key + ".json"))
    keys, rows = read_clip(data / (key + ".wgm"), parts)
    assert np.array_equal(keys, np.asarray(raw["acts"], "<f4"))
    clock = np.r_[np.linspace(keys[:-1], keys[1:], 4, endpoint=False).T.ravel(), keys[-1]]
    times, skin = avatar_at_key_times(view / "human_v5" / (key + ".bin"), clock)
    overlay = read(data / "wgm_manifest.json")["machineOverlays"][key]
    assert len(rows) == overlay["count"] and not overlay.get("covered")
    built, _ = build_model(key, raw, read(HERE / TARGETS)[key], load_source(), skin, base)
    verify_skin(built, times, skin, keys, np.reshape(base["triangles"], (-1, 3)))
    names = [r["name"] for r in built]
    for file in ("pull_tower_pad_fit", "rest_pull_tower_fit"):
        fit = read(data / (file + ".json"))[key]
        assert fit["preceding"] == len(names)
        names += [n for n, details in fit["pads"].items() for _ in range(details["records"])]
    assert len(names) == len(rows) and set(names) == set(overlay["targets"].values())
    layers = {}
    for name, r in zip(names, rows):
        layers.setdefault(name, []).append(
            sampled(parts[r["pid"]][0], (r["pos"], r["quat"], r["scale"]), keys, times)
        )
    world = {n: np.concatenate(v, axis=1) for n, v in layers.items()}
    for i, p in enumerate(raw["objects"]):
        n = p["name"]
        if str(i) not in overlay["targets"]:
            world[n] = sampled(np.reshape(p["verts"], (-1, 3)), decompose_frames(p["m"]), keys, times)
        else:
            assert overlay["targets"][str(i)] == n
    assert len(world) == len(raw["objects"]) and all(np.isfinite(w).all() for w in world.values())
    for p in raw["objects"][next(i for i, p in enumerate(raw["objects"]) if p["name"] == "entry_shoe_0") :]:
        closed_mesh(p)
    return world, skin


def station(key, w, skin, base):
    chin = key == KEYS[0]

    def group(s):
        return [w[n] for n in sorted(w) if n.split(".")[0] == s]

    def one(s):
        (v,) = group(s)
        return v

    pad = one("knee_pad")
    delta = center(pad) - center(pad)[0]
    assert abs(delta[:, :2]).max() < 0.0001
    print(key, len(skin), "samples; vertical travel mm", round(delta[-1, 2] * 1000, 2))
    assert abs(delta[-1, 2] - (0.54 if chin else -0.274)) < 0.004
    for side in "lr":
        g = pad_gap(pad, skin, faces_for(base, ["calf_" + side, "thigh_" + side]))
        hand = skin[:, weights(base, ["hand_" + side]) > 0.6]
        grip = min(
            group("wide_grip" if chin else "dip_grip"),
            key=lambda v: abs(center(v)[0, 0] - hand[0, :, 0].mean()),
        )
        fingers = finger_gaps(grip, skin, base, side)
        print(side, "knee / fingertips mm", *(np.round(1000 * span(v), 2) for v in [g, fingers]))
        assert -0.001 < g.min() <= g.max() < 0.009 and -0.001 < fingers.min() <= fingers.max() < (0.005 if chin else 0.008)
    # Rigid co-motion of the entire carriage; slides remain engaged on finite shafts.
    for n in (
        "carriage_cross",
        "guide_bushing",
        "pad_bracket",
        "pad_mount",
        "carriage_eye",
        "knee_pan",
        "knee_pan_socket",
        "under_pan_bearer",
    ):
        for v in group(n):
            assert abs(v - v[0] - delta[:, None]).max() < 0.00020, n
    for rail, bush in zip(group("carriage_guide"), group("guide_bushing")):
        assert abs(center(rail)[:, :2] - center(bush)[:, :2]).max() < 0.00025
        assert rail[:, :, 2].min() < bush[:, :, 2].min() and rail[:, :, 2].max() > bush[:, :, 2].max()
    selected, rest = group("selected_weight"), group("unselected_weight")
    assert len(selected) == 4 and len(rest) == 3
    for v in selected + group("selector_rod") + group("selector_pin"):
        assert abs(v - v[0] + delta[:, None]).max() < 0.00021
    assert all(np.array_equal(v[0], v[-1]) for v in rest)
    gap = selected[0][:, :, 2].min(1) - rest[-1][:, :, 2].max(1)
    print("stack split minimum mm", round(1000 * gap.min(), 2))
    assert 0 < gap.min() < 0.006
    assert (
        max(
            abs(center(v)[:, 2] - center(u)[:, 2] - 0.0755).max()
            for deck in [rest, selected]
            for u, v in zip(deck, deck[1:])
        )
        < 0.00015
    )
    assert abs(center(one("selector_pin"))[:, 2] - center(selected[0])[:, 2]).max() < 0.001
    # Actual cable end rings and the capped ends of each curved link.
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
            assert max(np.abs(norm(pt - c) - 0.064).max() for pt in (a, b)) < 0.0002
        # Track a real rim vertex as the two wheels turn on stationary hubs.
        v = group("pulley")[i] - c
        radial = v[:, np.argmax(norm(np.cross(v[0], axis)))]
        angle = np.unwrap(np.arctan2(radial @ Z, radial @ along))
        sheave_error = abs((angle - angle[0]) * 0.064 - delta[:, 2]).max()
        assert sheave_error < 0.00025, (i, sheave_error)
    paths.append(end_rings(last, -Z, paths[-1][1]))
    eye = one("carriage_eye")
    assert (paths[-1][1] >= eye.min(1) - 0.0002).all() and (paths[-1][1] <= eye.max(1) + 0.0002).all()
    errors.extend(norm(v - u) for (_, u), (v, _) in zip(paths, paths[1:]))
    slack = np.ptp(sum(norm(v - u) for u, v in paths))
    print("max cable join / length change mm", np.round([np.max(errors) * 1000, slack * 1000], 3))
    assert np.max(errors) < 0.001 and slack < 0.0004
    # The collision sweep excludes intentional contacts. Check added mounts, both
    # vertical cable runs, the deck and the lengths of the fixed upper members.
    faces = np.reshape(base["triangles"], (-1, 3))
    static = SkinSweep(skin, faces)
    riding = SkinSweep(skin - delta[:, None], faces)
    for n, v in w.items():
        tag = n.split(".")[0]
        if tag in ("knee_pad", "wide_grip", "dip_grip", "dip_bar", "pulley", "cable"):
            continue
        if np.ptp(v, axis=0).max() < 1e-7:
            assert swept_clear(static, v[0]), n
        elif tag not in ("selected_weight", "selector_rod", "selector_pin"):
            assert swept_clear(riding, v[0]), n
    for v in (first, last):
        # Both vertical runs have fixed XY, so their union is a conservative envelope.
        assert swept_clear(static, np.concatenate([v[0], v[-1]]))
    fixed = {n: v[:1] for n, v in w.items()}

    def name(stem, i=0):
        return sorted(n for n in w if n.split(".")[0] == stem)[i]

    for i in range(2):
        for j, sign in enumerate((-1, 1)):
            cheek = f"sheave_cheek_{i}_{j}"
            seated(fixed, hubs[i] + axis * sign * 0.028 - Z * 0.003, name("pulley_hub", i), cheek)
            seated(fixed, hubs[i] + axis * sign * 0.035 - Z * 0.098, cheek, f"sheave_saddle_{i}")
        for prefix in ["entry_shoe", "rear_shoe", "tower_shoe"] + ([] if chin else ["sill_shoe"]):
            assert abs(w[f"{prefix}_{i}"][0, :, 2].min()) < 0.0001
        rail = group("carriage_guide")[i][0]
        c = (rail.min(0) + rail.max(0)) / 2
        for end, h in [("low", rail[:, 2].min() + 0.009), ("high", rail[:, 2].max() - 0.009)]:
            seated(fixed, [*c[:2], h], name("carriage_guide", i), f"slide_anchor_{end}_{i}")
        if chin:
            sign = (-1, 1)[i]
            seated(fixed, [sign * 0.445, 0.38, 2.23], name("upright", i), f"crown_riser_{i}")
            seated(
                fixed, [sign * 0.33, 0.26, 2.78], name("top_cross"), name("top_arm", i), f"crown_riser_{i}"
            )
            seated(fixed, [sign * 0.48, -0.08, 2.675], name("grip_drop", i), name("wide_grip", i))
        else:
            step = group("step")[i]
            low = w[f"entry_tread_{i}"]
            assert abs(center(step)[0, 0]) > 0.74 and 0.19 < center(step)[0, 2] - center(low)[0, 2] < 0.25
            x, y = center(low)[0, :2]
            seated(fixed, [x, y, 0.208], f"entry_pedestal_{i}", f"entry_tread_{i}")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("viewer", nargs="?", type=Path, default=Path("phone/src/main/assets/viewer3d"))
    view = p.parse_args().viewer
    base = read(view / "human_v5/base.json")
    parts = read_parts(view / "data/parts.bin")
    for k in KEYS:
        station(k, *playback(view, k, base, parts), base)
