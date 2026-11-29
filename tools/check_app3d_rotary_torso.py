"""Check the fixed-seat torso drive and the unchanged Cybex-style U-lever in the final phone bundle."""

import argparse
from pathlib import Path

import numpy as np
from scipy.spatial import ConvexHull
from scipy.spatial.transform import Rotation

from check_app3d_belt_hip_levers import center, norm, read, read_parts, sampled, seated
from check_app3d_lower_towers import check_stack
from check_app3d_stage1 import original, read_clip
from bench_fit import swept_clear
from body_fit import SkinSweep
from fit_app3d_lower_contacts import faces_for, weights
from upgrade_app3d_lower_towers import HERE, assemble, sources
from upgrade_app3d_machines import decompose_frames
from upgrade_app3d_pull_stations import avatar_at_key_times

TORSO = "torso_rotation_machine"
TRICEPS = "machine_triceps_extension"


def playback(view, key, catalog):
    data = view / "data"
    raw = read(data / (key + ".json"))
    objs = raw["objects"]
    keys, rows = read_clip(data / (key + ".wgm"), catalog)
    assert np.array_equal(keys, np.array(raw["acts"], dtype="<f4")) and len(keys) == 65
    times, skin = avatar_at_key_times(view / "human_v5" / (key + ".bin"), (keys[1:] + keys[:-1]) / 2)
    assert len(times) == 129
    manifest = read(data / "wgm_manifest.json")
    world = {}
    if key == TORSO:
        overlay = manifest["machineOverlays"][key]
        assert len(rows) == overlay["count"] and not overlay.get("covered")
        for i, obj in enumerate(objs):
            if str(i) not in overlay["targets"]:
                world[obj["name"]] = sampled(
                    np.reshape(obj["verts"], (-1, 3)), decompose_frames(obj["m"]), keys, times
                )
            else:
                assert obj["name"] == overlay["targets"][str(i)]
        # Only recover the row names from the recipes; measure the decoded exteriors.
        slots = read(HERE / "lower_tower_targets.json")[key]
        built = assemble(key, raw, slots, sources())
        names = [objs[e["index"]]["name"] for e in built]
        hardware = [
            o
            for o in objs
            if o["name"].split(".")[0] in {"weight_guide", "selector_lift_rod", "selector_pin"}
        ]
        plates = set()
        for e, row in zip(built, rows):
            index = e["index"]
            if e["name"].endswith("stack_plate") and index not in plates:
                assert not check_stack(key, raw, row, original(objs[index]), hardware), objs[index]["name"]
                plates.add(index)
        assert len(plates) == 7
        fit = read(data / "lower_iso_fit.json")[key]
        assert len(names) == fit["preceding"] and not manifest.get("plateOverlays", {}).get(key)
        names += [n for n, entry in fit["pads"].items() for _ in range(entry["records"])]
    else:
        assert key in manifest["clips"] and key not in manifest["machineOverlays"]
        names = [o["name"] for o in objs]
    assert len(names) == len(rows)
    layers = {}
    for n, row in zip(names, rows):
        layers.setdefault(n, []).append(
            sampled(catalog[row["pid"]][0], (row["pos"], row["quat"], row["scale"]), keys, times)
        )
    assert world.keys().isdisjoint(layers)
    world.update({n: np.concatenate(v, axis=1) for n, v in layers.items()})
    assert len(world) == len(objs) and all(np.isfinite(v).all() for v in world.values())
    return world, skin


def pad_gap(pad, skin, faces):
    """Minimum signed support-plane distance of nearby sampled skin triangles to the finite pad."""
    b = np.array([[i / 6, j / 6, 1 - (i + j) / 6] for i in range(7) for j in range(7 - i)])
    gaps = []
    for shape, pose in zip(pad, skin):
        planes = np.unique(ConvexHull(shape).equations.round(9), axis=0)
        tri = pose[faces]
        keep = ((tri.min(1) < shape.max(0) + 0.12) & (tri.max(1) > shape.min(0) - 0.12)).all(1)
        points = np.einsum("bk,tkc->tbc", b, tri[keep]).reshape(-1, 3)
        distance = np.einsum("ic,jc->ij", points, planes[:, :3]) + planes[:, 3]
        gaps.append(distance.max(1).min())
    return np.array(gaps)


def span(v):
    return np.array([v.min(), v.max()])


def finger_gaps(w, skin, base, side):
    c = center(w)
    v = w - c[:, None]
    axis = np.linalg.svd(v, full_matrices=False)[2][:, 0]
    a = (v * axis[:, None]).sum(2)
    radius = norm(v - a[:, :, None] * axis[:, None]).max(1)
    assert 0.015 < radius.min() <= radius.max() < 0.023
    gaps = []
    for digit in ("thumb", "index", "middle", "ring", "pinky"):
        tip = skin[:, weights(base, [digit + "_03_" + side]) > 0.88] - c[:, None]
        axial = (tip * axis[:, None]).sum(2)
        radial = norm(tip - axial[:, :, None] * axis[:, None]) - radius[:, None]
        ends = np.maximum(a.min(1)[:, None] - axial, axial - a.max(1)[:, None])
        sdf = np.minimum(np.maximum(radial, ends), 0) + np.hypot(radial.clip(0), ends.clip(0))
        gaps.append(sdf.min(1))
    return np.array(gaps)


def end_rings(w, toward, origin):
    # Ring centres at the axial extrema, not the AABB centre of a tilted cylinder.
    direction = np.broadcast_to(toward, (len(w), 3)).copy()
    direction /= norm(direction)[:, None]
    ax = (w * direction[:, None]).sum(2)

    def ring(target):
        mask = abs(ax - target[:, None]) < 0.00012
        return (
            np.where(mask[:, :, None], w, np.inf).min(1) + np.where(mask[:, :, None], w, -np.inf).max(1)
        ) / 2

    a, b = ring(ax.min(1)), ring(ax.max(1))
    assert norm(a - origin).max() < norm(b - origin).max()
    return a, b


def drive(w):
    rod = center(w["selector_lift_rod"])
    paid = rod[:, 2] - rod[0, 2]
    assert abs(paid[-1] - 0.105) < 0.0002 and np.diff(paid).min() >= -0.0001
    for i in range(7):
        name = "weight_plate" + (f".{i:03}" if i else "")
        z = center(w[name])[:, 2]
        assert np.abs(z - z[0] - (paid if i >= 5 else 0)).max() < 0.0002
    pivot = center(w["takeup_drum"])[0]

    def relative_yaw(n):
        pt = center(w[n]) - pivot
        a = np.unwrap(np.arctan2(pt[:, 1], pt[:, 0]))
        return a - a[0]

    angle = relative_yaw("rotating_handgrip_r")
    assert abs(np.degrees(angle[-1]) + 65) < 0.05 and np.diff(angle).max() < 0.0002
    for n in ("pad_bracket", "grip_crossarm", "cable_clamp"):
        assert abs(relative_yaw(n) - angle).max() < 0.003
    origin = np.array([*pivot[:2], 0.0])
    rotor = Rotation.from_euler("z", angle + np.radians(15))
    for pt, names in [
        ([-0.09, 0.09, 0.342], ["hub_disc", "hub_arm"]),
        ([-0.53, 0.12, 0.345], ["hub_arm", "right_upright"]),
        ([-0.53, 0.12, 0.704], ["right_upright", "handle_bracket"]),
        ([-0.53, -0.37, 0.704], ["handle_bracket", "grip_crossarm"]),
        ([-0.27, -0.37, 0.704], ["grip_crossarm", "grip_socket"]),
        ([-0.27, -0.37, 0.821], ["grip_socket", "rotating_handgrip_r"]),
        ([-0.53, 0.12, 0.825], ["right_upright", "pad_bracket"]),
        ([-0.418, 0.004, 0.702], ["pad_bracket", "elbow_pad"]),
    ]:
        seated(w, rotor.apply(pt - origin) + origin, *names)
    # The sheaves actually turn on their own fixed axles. Track one outer vertex,
    # taking the signed angle about the common axle normal.
    upper, lower = (center(w[n + "_axle"])[0] for n in ("return_wheel.001", "return_wheel"))
    along = upper - rod[0]
    along[2] = 0
    along /= norm(along)
    z = np.array([0.0, 0.0, 1.0])
    radial = np.cross(along, z)
    for n, c, pitch in [("return_wheel.001", upper, 0.091), ("return_wheel", lower, 0.060)]:
        piece = w[n] - c
        vertex = piece[:, np.argmax(norm(np.cross(piece[0], radial)))]
        a = np.unwrap(np.arctan2(vertex @ z, vertex @ along))
        assert abs((a - a[0]) * pitch + paid).max() < 0.0002
        assert np.max(abs(center(w[n + "_axle"]) - c)) < 1e-6
        for sign in [-1, 1]:
            end = c + sign * 0.029 * radial
            fork = n + "_fork_" + str(sign)
            seated(w, end, fork, n + "_axle")
            high = c[2] > 1
            seated(w, [*end[:2], 1.588 if high else 0.142], fork, "tower_top" if high else "tower_base")
    spans = (
        ["torso_cable"]
        + sorted(n for n in w if n.startswith("head_wrap_"))
        + ["torso_cable.001"]
        + sorted(n for n in w if n.startswith("lower_wrap_"))
        + ["torso_cable.002"]
        + sorted(n for n in w if n.startswith("drum_wrap_"))
    )
    assert len(spans) == 39
    start = rod.copy()
    start[:, 2] = w["selector_lift_rod"][:, :, 2].max(1)
    lengths, joins = [], []
    for n in spans:
        # Arc links reuse the stock interleaved six-sided section.
        # The two exported end rings have identical topology; their mean is on the axis.
        if n.startswith(("head_wrap_", "lower_wrap_", "drum_wrap_")):
            v = w[n]
            m = v.shape[1] // 2
            assert 2 * m == v.shape[1]
            a, b = v[:, ::2].mean(1), v[:, 1::2].mean(1)
            if norm(a - start).max() > norm(b - start).max():
                a, b = b, a
        else:
            axis = {"torso_cable": z, "torso_cable.001": -z, "torso_cable.002": -along}[n]
            a, b = end_rings(w[n], axis, start)
        if n.startswith(("head_wrap_", "lower_wrap_")):
            c, r = (upper, 0.091) if n.startswith("head") else (lower, 0.060)
            assert max(np.max(abs(norm(pt - c) - r)) for pt in (a, b)) < 0.0005
        if n.startswith("drum_wrap_"):
            assert max(abs(norm(pt - pivot) - 0.105 / np.radians(65)).max() for pt in (a, b)) < 0.001
        joins.append(norm(a - start))
        lengths.append(norm(b - a))
        start = b
    joins.append(norm(start - center(w["cable_clamp"])))
    join = np.max(joins)
    slack = np.ptp(np.sum(lengths, axis=0))
    print("cable joints / length variation mm", np.round(1000 * np.array([join, slack]), 2))
    assert join < 0.0012 and slack < 0.0006
    assert w["return_wheel"][0, :, 2].max() + 0.01 < w["weight_plate"][0, :, 2].min()
    assert w["tower_back"][0, :, 0].min() > w["return_wheel.001"][:, :, 0].max() + 0.005
    for sign, pillar in [(-1, "tower_pillar.001"), (1, "tower_pillar")]:
        for height in [0.32, 1.45]:
            standoff = f"shroud_standoff_{sign}_{height}"
            seated(w, [0.875, 0.39 + sign * 0.215, height], standoff, pillar)
            seated(w, [0.923, 0.39 + sign * 0.207, height], standoff, "tower_back")
    print("torso travel deg / selected lift mm", np.degrees(angle[-1]).round(2), (paid[-1] * 1000).round(2))


def torso(w, skin, base):
    assert np.array_equal(w["seat_cushion"][0], w["seat_cushion"][-1])
    assert np.array_equal(w["fixed_handgrip_l"][0], w["fixed_handgrip_l"][-1])
    drive(w)
    for n, bones in [
        ("elbow_pad", ["upperarm_r", "lowerarm_r"]),
        ("seat_cushion", ["pelvis", "thigh_r", "thigh_l"]),
        ("lumbar_pad", ["spine_01", "spine_02", "pelvis"]),
    ]:
        g = pad_gap(w[n], skin, faces_for(base, bones))
        print(n, "signed gap range mm", (1000 * span(g)).round(2))
        assert -0.004 < g.min() <= g.max() < 0.009, n
    for side, n in [("r", "rotating_handgrip_r"), ("l", "fixed_handgrip_l")]:
        g = finger_gaps(w[n], skin, base, side)
        print(n, "fingertip mm", (span(g) * 1000).round(2))
        assert -0.001 < g.min() <= g.max() < 0.006
        sole = skin[:, weights(base, ["foot_" + side, "ball_" + side]) > 0.7]
        foot = w["foot_deck_" + side][0]
        low = sole[np.arange(len(sole)), sole[:, :, 2].argmin(1)]
        assert ((low[:, :2] > foot.min(0)[:2]) & (low[:, :2] < foot.max(0)[:2])).all() and abs(
            low[:, 2] - foot[:, 2].max()
        ).max() < 0.005
    faces = np.reshape(base["triangles"], (-1, 3))
    full = SkinSweep(skin, faces)
    body_min, body_max = skin.min((0, 1)), skin.max((0, 1))
    for n, v in w.items():
        if n in (
            "seat_cushion",
            "lumbar_pad",
            "elbow_pad",
            "rotating_handgrip_r",
            "fixed_handgrip_l",
            "foot_deck_l",
            "foot_deck_r",
        ):
            continue
        if ((v.max((0, 1)) < body_min) | (v.min((0, 1)) > body_max)).any():
            continue
        if np.array_equal(v[0], v[-1]):
            assert swept_clear(full, v[0]), n
        else:
            for i, (part, body) in enumerate(zip(v, skin)):
                assert swept_clear(SkinSweep(body[None], faces), part), (n, i)
    for pt, ns in [
        ([0.37, -0.30, 0.841], ["left_handle_arm", "fixed_handgrip_l"]),
        ([0.55, -0.30, 0.84], ["fixed_grip_post", "left_handle_arm"]),
        ([0.55, -0.30, 0.063], ["fixed_grip_post", "left_floor_runner"]),
        ([0, 0.42, 0.06], ["lumbar_post", "rear_cross"]),
        ([0, 0.197, 0.70], ["lumbar_post", "lumbar_pad"]),
        ([0.38, 0.42, 0.05], ["rear_cross", "rear_tower_tie"]),
        ([0.72, 0.42, 0.077], ["rear_tower_tie", "tower_base"]),
    ]:
        seated(w, pt, *ns)
    assert w["hub_disc"][:, :, 2].max() < w["seat_mount"][0, :, 2].min()


def triceps(w, skin, base):
    for pt, ns in [
        ([0, 0.215, 0.361], ["seat", "seat_pan"]),
        ([0, 0.207, 0.350], ["seat_pan", "seat_bracket"]),
        ([0, -0.076, 0.30], ["seat_bracket", "seat_sleeve"]),
        ([0, -0.076, 0.75], ["seat_post", "arm_pad_pan"]),
        ([0, -0.119, 0.7566], ["arm_pad_pan", "arm_pad"]),
        ([0, 0.298, 0.78], ["back_pad", "back_mount_plate"]),
        ([0, 0.309, 0.78], ["back_mount_plate", "back_rail"]),
        ([-0.325, -0.152, 0.864], ["pivot_bearing", "pivot_axle"]),
    ]:
        seated(w, pt, *ns)
    # The two hand grips and the U-yoke turn about the same transverse axle.
    pivot = center(w["pivot_axle"])[:, 1:]
    assert np.ptp(pivot, axis=0).max() < 0.0002
    rotation = None
    for side in "lr":
        n = "grip_" + side
        g = center(w[n])
        d = g[:, 1:] - pivot
        a = np.unwrap(np.arctan2(d[:, 1], d[:, 0]))
        a -= a[0]
        assert np.ptp(norm(d)) < 0.0004
        if rotation is not None:
            assert np.max(abs(a - rotation)) < 0.0005
        rotation = a
        drop = g[0, 2] - g[-1, 2]
        assert abs(drop - 0.412) < 0.001 and np.diff(g[:, 2]).max() < 0.0001
        forward = g[0, 1] - g[-1, 1]
        assert abs(forward - 0.339) < 0.001 and abs(abs(np.degrees(a[-1])) - 98) < 0.1
        gaps = finger_gaps(w[n], skin, base, side)
        print(n, "drop mm / finger mm", round(1000 * drop, 2), (1000 * span(gaps)).round(2))
        assert -0.001 < gaps.min() <= gaps.max() < 0.006
        support = pad_gap(w["arm_pad"], skin, faces_for(base, ["upperarm_" + side, "lowerarm_" + side]))
        print(side, "arm pad signed gap mm", (1000 * span(support)).round(2))
        assert 0.001 < support.min() <= support.max() < 0.009
    # Pick a real yoke vertex: AABB centres of a curved rotating part are not rigid markers.
    d = w["lever_arm_yoke"][:, 0, 1:] - pivot
    a = np.unwrap(np.arctan2(d[:, 1], d[:, 0]))
    assert np.max(abs((a - a[0]) - rotation)) < 0.003
    for i in range(5):
        assert np.array_equal(w["rest_plate_" + str(i)][0], w["rest_plate_" + str(i)][-1])
    for n in ["selected_plate_" + str(i) for i in range(4)] + ["selector_rod", "selector_pin"]:
        z = center(w[n])[:, 2]
        assert abs(z[-1] - z[0] - 0.220) < 0.0002 and np.diff(z).min() > -0.0001
    cable = w["cable_stack"][:, :, 2]
    assert np.ptp(cable.max(1)) < 0.0002 and abs(np.ptp(cable.min(1)) - 0.220) < 0.0002
    print(
        "U-lever deg / fixed pad / stack lift mm",
        np.degrees(rotation[-1]).round(2),
        np.ptp(w["arm_pad"], axis=0).max(),
        1000 * np.ptp(cable.min(1)),
    )


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("view", type=Path, nargs="?", default=Path("phone/src/main/assets/viewer3d"))
    view = p.parse_args().view
    base = read(view / "human_v5/base.json")
    catalog = read_parts(view / "data/parts.bin")
    for key, check in [(TRICEPS, triceps), (TORSO, torso)]:
        w, skin = playback(view, key, catalog)
        print(key, len(skin), "samples")
        check(w, skin, base)
