"""Verify the phone's decoded exercise surfaces through every key and quarter-key phase."""

import argparse
from pathlib import Path
import numpy as np
from scipy.spatial.transform import Rotation
from check_app3d_belt_hip_levers import playback, read, read_parts, sampled, center, norm, seated
from check_app3d_rotary_torso import pad_gap, finger_gaps, span, end_rings
from check_app3d_stage1 import read_clip
from fit_app3d_lower_contacts import faces_for
from fit_app3d_pendulum_pec import PEC, SQUAT
from upgrade_app3d_machines import decompose_frames
from upgrade_app3d_pull_stations import avatar_at_key_times
from upgrade_app3d_upper_stations import build_model, HERE, load_source
from bench_fit import swept_clear
from body_fit import SkinSweep


def pec_playback(view, catalog, base):
    data = view / "data"
    raw = read(data / (PEC + ".json"))
    keys, rows = read_clip(data / (PEC + ".wgm"), catalog)
    assert np.array_equal(keys, np.asarray(raw["acts"], "<f4"))
    layers = read(data / "wgm_manifest.json")["machineOverlays"][PEC]
    assert len(rows) == layers["count"]
    clock = np.r_[np.linspace(keys[:-1], keys[1:], 4, endpoint=False).T.ravel(), keys[-1]]
    path = view / "human_v5" / (PEC + ".bin")
    times, skin = avatar_at_key_times(path, clock)
    world = {}
    targets = layers["targets"]
    for i, o in enumerate(raw["objects"]):
        if str(i) in targets:
            assert targets[str(i)] == o["name"]
        else:
            world[o["name"]] = sampled(
                np.reshape(o["verts"], (-1, 3)), decompose_frames(o["m"]), keys, times
            )
    # Recover only the slot names from the recipes; sample actual on-disk WGM2 meshes and tracks.
    entries, _ = build_model(
        PEC,
        raw,
        read(HERE / "upper_station_targets.json")[PEC],
        load_source(),
        avatar_at_key_times(path, keys)[1],
        base,
    )
    names = [e["name"] for e in entries]
    for file in ("arm_press_pad_fit.json", "press_rest_fit.json"):
        fit = read(data / file)[PEC]
        assert len(names) == fit["preceding"]
        names.extend(n for n, row in fit["pads"].items() for _ in range(row["records"]))
    assert len(names) == len(rows) and set(names) == set(targets.values())
    groups = {}
    for n, row in zip(names, rows):
        groups.setdefault(n, []).append(
            sampled(catalog[row["pid"]][0], (row["pos"], row["quat"], row["scale"]), keys, times)
        )
    world.update({n: np.concatenate(v, axis=1) for n, v in groups.items()})
    assert len(world) == len(raw["objects"])
    return times, world, skin


def clear_hardware(w, skin, base, contacts):
    faces = np.reshape(base["triangles"], (-1, 3))
    full = SkinSweep(skin, faces)
    for n, v in w.items():
        if n in contacts or ((v.max((0, 1)) < skin.min((0, 1))) | (v.min((0, 1)) > skin.max((0, 1)))).any():
            continue
        if np.array_equal(v[0], v[-1]):
            assert swept_clear(full, v[0]), n
        else:
            for i, (part, body) in enumerate(zip(v, skin)):
                if ((part.max(0) < body.min(0)) | (part.min(0) > body.max(0))).any():
                    continue
                assert swept_clear(SkinSweep(body[None], faces), part), (n, i)


def gap(w, skin, base, n, bones, lower, upper):
    g = pad_gap(w[n], skin, faces_for(base, bones) if bones else np.reshape(base["triangles"], (-1, 3)))
    print(n, "signed gap mm", (span(g) * 1000).round(2))
    assert lower <= g.min() <= g.max() <= upper, n


def squat(w, skin, base):
    w = {n.removeprefix("pendulum_"): v for n, v in w.items()}
    pivot = center(w["axle"])[0]
    assert np.allclose(pivot, [0, -1.05, 1.62], atol=1e-5)
    root = center(w["carriage_cross"])
    d = root[:, 1:] - pivot[1:]
    angle = np.unwrap(np.arctan2(d[:, 1], d[:, 0]))
    angle -= angle[0]
    rot = Rotation.from_euler("x", angle)
    assert abs(np.degrees(angle[-1]) - 13) < 0.05 and np.diff(angle).min() > -0.0001

    def swung(p):
        return pivot + rot.apply(p - pivot)

    normal = np.array([0, np.sin(np.deg2rad(27)), np.cos(np.deg2rad(27))])
    deck = w["footplate"]
    assert np.array_equal(deck[0], deck[-1])
    for s, suffix, side, j in [(-1, "", "r", 0), (1, ".001", "l", 2)]:
        horn = center(w["loading_horn" + suffix])
        rise = horn[-1, 2] - horn[0, 2]
        print("sleeve rise mm, angle deg", round(rise * 1000, 2), np.degrees(angle[-1]).round(2))
        assert (
            0.29 < rise < 0.307
            and np.diff(horn[:, 2]).min() > -0.0001
            and norm(swung(horn[0]) - horn).max() < 0.001
        )
        point = horn.copy()
        point[:, 0] = s * 0.43
        seated(w, point, "loading_horn" + suffix, "arm" + suffix)
        seated(
            w, swung(np.array([s * 0.43, -1.37, 1.58])), "balance_casting" + suffix, "counterarm" + suffix
        )
        for index in (j, j + 1):
            n = "loading_plate" + (f".{index:03}" if index else "")
            plate = center(w[n])
            assert norm(plate[:, 1:] - horn[:, 1:]).max() < 0.0005
            seated(w, plate, "loading_horn" + suffix)
            # Plates swing forward of the tower and outboard of the inclined deck and carriage.
            assert (
                w[n][:, :, 1].min() > w["post" + suffix][:, :, 1].max() + 0.1
                and np.min(s * w[n][:, :, 0]) > 0.50
            )
        assert (
            abs(w["plate_collar" + suffix][0, :, 0]).max()
            <= abs(w["loading_plate" + (f".{j:03}" if j else "")][0, :, 0]).min() + 0.002
        )
        point = center(w["shoulder_yoke"])
        point[:, 0] = s * 0.18
        seated(w, point, "shoulder_yoke", "shoulder_mount" + suffix)
        seated(w, center(w["shoulder_yoke"]), "shoulder_yoke", "head_bracket")
        point = center(w["deck_bearer" + suffix])[0] + 0.018 * normal
        seated(w, point, "footplate", "deck_bearer" + suffix)
        fingers = finger_gaps(w["handle_grip" + suffix], skin, base, side)
        print(side, "fingertip range mm", (span(fingers) * 1000).round(2))
        assert -0.001 < fingers.min() <= fingers.max() < 0.007
        gap(w, skin, base, "footplate", ["foot_" + side, "ball_" + side], -0.005, 0.010)
        gap(
            w,
            skin,
            base,
            "shoulder_pad." + ("006" if s < 0 else "007"),
            ["clavicle_" + side, "upperarm_" + side, "spine_03"],
            -0.005,
            0.012,
        )
    gap(w, skin, base, "back_pad", ["spine_01", "spine_02", "spine_03", "pelvis"], -0.004, 0.012)
    clear_hardware(
        w,
        skin,
        base,
        {"back_pad", "shoulder_pad.006", "shoulder_pad.007", "footplate", "handle_grip", "handle_grip.001"},
    )


def rope(w):
    # Follow the single rope from the working drum clamp to the parked one.
    # Raw links expose interleaved ring vertices; baked straight leads expose end planes.

    def links(prefix):
        return sorted(n for n in w if n.startswith(prefix + "_"))

    order = (
        links("cam_wrap")[::-1]
        + ["cable.002"]
        + links("head_wrap")
        + ["cable"]
        + links("selector_wrap")
        + ["cable.001"]
        + links("head_wrap.001")[::-1]
        + ["parked_lead"]
        + links("cam_wrap.001")
    )
    assert len(order) == 78
    start = center(w["cable_anchor"])
    lengths = []
    joins = []
    for n in order:
        v = w[n]
        if n in ("cable.002", "cable", "cable.001"):
            # Long dimension of the straight lead, positive away from the preceding piece.
            axis = center(v) - start
            a, b = end_rings(v, axis, start)
        else:
            a, b = v[:, ::2].mean(1), v[:, 1::2].mean(1)
            if norm(a - start).max() > norm(b - start).max():
                a, b = b, a
        if "_wrap" in n:
            wheel, r = (
                ("parked_cam" if ".001" in n else "pivot_disc", 0.151 / (np.pi / 2))
                if n.startswith("cam")
                else ("travelling_sheave", 0.075)
                if n.startswith("selector")
                else ("pulley.001" if ".001" in n else "pulley", 0.059)
            )
            c = center(w[wheel])
            assert max(abs(norm(pt - c) - r).max() for pt in [a, b]) < 0.001, n
        joins.append(norm(a - start))
        lengths.append(norm(b - a))
        start = b
    joins.append(norm(start - center(w["cable_anchor.001"])))
    error, slack = np.max(joins), np.ptp(np.sum(lengths, axis=0))
    print("rope: worst join / length variation mm", np.round([1000 * error, 1000 * slack], 2))
    assert error < 0.0015 and slack < 0.0008


def pec(w, skin, base):
    pivot = center(w["pivot_hub"])
    palm = center(w["grip_knuckle"])
    delta = palm - pivot
    angle = np.unwrap(np.arctan2(delta[:, 1], delta[:, 0]))
    angle -= angle[0]
    assert abs(np.degrees(angle[-1]) + 90) < 0.05 and np.diff(angle).max() < 0.0002
    lift = center(w["selector_stem"])[:, 2]
    lift -= lift[0]
    assert abs(lift[-1] - 0.0755) < 0.0002 and abs(lift - lift[-1] * angle / angle[-1]).max() < 0.0001
    print("active arm deg; selected lift mm", np.degrees(angle[-1]).round(2), round(1000 * lift[-1], 2))
    for n, v in w.items():
        if n.startswith(("resting_plate", "parked_")):
            assert np.array_equal(v[0], v[-1]), n
        if n.startswith(
            ("selected_plate", "selector_fork", "selector_yoke", "selector_pin", "travelling_sheave")
        ):
            z = center(v)[:, 2]
            assert abs(z - z[0] - lift).max() < 0.0002, n
    assert w["horizontal_grip"][:, :, 0].min() - w["parked_horizontal_grip"][:, :, 0].max() > 0.10
    for prefix in ("", "parked_"):
        p = center(w[prefix + "grip_knuckle"])
        seated(w, p, prefix + "handle_drop", prefix + "grip_knuckle")
        p[:, 2] = 1.86
        seated(w, p, prefix + "fly_arm", prefix + "handle_drop")
        hub = center(w[prefix + "pivot_hub"])
        seated(w, hub, prefix + "fly_arm", prefix + "pivot_hub")
        shaft = "drive_shaft" + (".001" if prefix else "")
        seated(w, hub, shaft)
        hub[:, 2] = 2.11
        seated(w, hub, shaft, prefix + "pivot_cap")
    axle = center(w["selector_axle"])
    seated(w, axle - [0, 0, 0.105], "selector_yoke", "selector_stem")
    for s in (-1, 1):
        side = ".001" if s == 1 else ""
        eye = axle + [0, s * 0.031, 0]
        seated(w, eye, "selector_axle", f"selector_fork_{s}")
        seated(w, eye - [0, 0, 0.103], "selector_yoke", f"selector_fork_{s}")
        seated(w, [s * 0.24, 0.59, 1.72], f"crown_rail_{s}", "tower_side" + side)
        seated(w, [s * 0.24, 0.51, 1.747], f"crown_rail_{s}", "head_sheave_bridge")
        seated(w, [s * 0.24, 0.684, 1.74], f"crown_rail_{s}", "tower_cap")
        seated(w, [s * 0.095, 0.59, 0.127], f"stack_bumper_{s}", "resting_plate")
        seated(w, [s * 0.21, -0.747, 0.068], f"entry_rail_tab_{s}", "cross_foot")
    rope(w)
    gap(w, skin, base, "back", [], -0.002, 0.008)
    gap(w, skin, base, "seat", ["pelvis", "thigh_r", "thigh_l"], -0.004, 0.009)
    g = finger_gaps(w["horizontal_grip"], skin, base, "r")
    print("right fingertips mm", (1000 * span(g)).round(2))
    assert -0.002 <= g.min() <= g.max() < 0.009
    clear_hardware(w, skin, base, {"seat", "back", "horizontal_grip"})


def check(view):
    catalog = read_parts(view / "data/parts.bin")
    base = read(view / "human_v5/base.json")
    times, w, skin = playback(
        view, SQUAT, catalog, [("lower_pad_fit_02.json", "records"), ("lower_sled_fit.json", "records")]
    )
    print(SQUAT, len(times), "phases")
    assert len(times) == 97
    squat(w, skin, base)
    times, w, skin = pec_playback(view, catalog, base)
    print(PEC, len(times), "phases")
    assert len(times) == 97
    pec(w, skin, base)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("view", type=Path, nargs="?", default=Path("phone/src/main/assets/viewer3d"))
    check(p.parse_args().view)
