"""Check the visible phone meshes (raw JSON + decoded overlays) between equipment keys."""

import argparse
import json
from pathlib import Path

import numpy as np
from check_app3d_stage1 import read_clip, read_parts
from fit_app3d_lower_contacts import faces_for, profile, section_gap, weights
from scipy.spatial import ConvexHull
from scipy.spatial.transform import Rotation, Slerp
from upgrade_app3d_machines import decompose_frames
from upgrade_app3d_pull_stations import avatar_at_key_times


def read(path):
    return json.loads(path.read_text())


def sampled(vertices, trs, keys, times):
    pos, quat, scale = trs
    if len(pos) == 1:
        vertices = Rotation.from_quat(quat[0]).apply(vertices * scale[0]) + pos[0]
        return np.broadcast_to(vertices, (len(times), *vertices.shape))
    assert len(keys) == len(pos)
    i = np.searchsorted(keys, times, side="right").clip(1, len(keys) - 1)
    t = ((times - keys[i - 1]) / (keys[i] - keys[i - 1]))[:, None]
    p = pos[i - 1] * (1 - t) + pos[i] * t
    s = scale[i - 1] * (1 - t) + scale[i] * t
    rot = Slerp(keys, Rotation.from_quat(quat))(times).as_matrix()
    return (vertices * s[:, None, :]) @ rot.transpose(0, 2, 1) + p[:, None, :]


def playback(view, key, catalog, stages=None, hardware=None):
    data = view / "data"
    clip = read(data / (key + ".json"))
    keys, rows = read_clip(data / (key + ".wgm"), catalog)
    assert np.array_equal(keys, np.asarray(clip["acts"], "<f4"))
    samples = np.r_[np.linspace(keys[:-1], keys[1:], 4, endpoint=False).T.ravel(), keys[-1]]
    times, skin = avatar_at_key_times(view / "human_v5" / (key + ".bin"), samples)
    manifest = read(data / "wgm_manifest.json")
    overlay = manifest["machineOverlays"][key]
    targets = overlay["targets"]
    assert overlay["count"] == len(rows) and not overlay.get("covered")
    assert all(clip["objects"][int(i)]["name"] == n for i, n in targets.items())
    shapes = {
        o["name"]: sampled(np.reshape(o["verts"], (-1, 3)), decompose_frames(o["m"]), keys, times)
        for i, o in enumerate(clip["objects"])
        if str(i) not in targets
    }
    offset = 0

    def take(name, count):
        nonlocal offset
        assert name not in shapes
        shapes[name] = np.concatenate(
            [
                sampled(catalog[r["pid"]][0], (r["pos"], r["quat"], r["scale"]), keys, times)
                for r in rows[offset : offset + count]
            ],
            axis=1,
        )
        offset += count

    for name in manifest["plateOverlays"][key].values():
        take(name, 2)
    if stages is None:
        stages = [("lower_pad_fit_02.json", "records")] if key == "hip_thrust_machine" else []
        stages.append(("lower_sled_fit.json", "records"))
    for file, count_field in stages:
        fit = read(data / file)[key]
        assert fit["preceding"] == offset
        for name, row in fit["pads"].items():
            take(name, row[count_field])
        for name, count in (hardware or {}).get(file, ()):
            take(name, count)
    assert offset == len(rows) and shapes.keys() == {o["name"] for o in clip["objects"]}
    return times, shapes, skin


def center(w):
    return (w.max(axis=1) + w.min(axis=1)) / 2


def norm(v):
    return np.linalg.norm(v, axis=-1)


def inside(w, point, label, tol=0.0015):
    """Assembly witness: same physical point inside both exterior envelopes."""
    points = np.broadcast_to(point, (len(w), 3))
    for i, (shape, p) in enumerate(zip(w, points)):
        h = ConvexHull(shape).equations
        err = np.max(np.einsum("ij,j->i", h[:, :3], p) + h[:, 3])
        assert err <= tol, (label, i, err)


def seated(w, point, *names):
    for n in names:
        inside(w[n], point, n)


def soles(w, skin, base, belt=False):
    gaps = []
    for s, suffix in [("r", ""), ("l", ".001")]:
        foot = skin[:, weights(base, ["foot_" + s, "ball_" + s]) > 0.6]
        deck = w["standing_deck" + suffix if belt else "foot_mat"]
        assert np.array_equal(deck[0], deck[-1])
        for shape, sole in zip(deck, foot):
            i = sole[:, 2].argmin()
            p = sole[i]
            assert ((p[:2] > shape[:, :2].min(0)) & (p[:2] < shape[:, :2].max(0))).all()
            gaps.append(p[2] - shape[:, 2].max())
    print("  sole vs fixed deck, mm:", np.round(1000 * np.array([min(gaps), max(gaps)]), 2))
    assert -0.008 <= min(gaps) and max(gaps) < 0.012


def belt(w, skin, base):
    soles(w, skin, base, belt=True)
    waist = skin[:, weights(base, ["pelvis", "spine_01", "spine_02"]) > 0.45].mean(1)
    assert np.max(np.ptp(center(w["hip_belt_band"]) - waist, axis=0)) < 0.010
    pivot = center(w["lever_axle"])[0]
    assert abs(pivot[2] - 0.245) < 0.0001
    c = [w["cable" if i == 0 else f"cable.{i:03}"] for i in range(14)]
    top = (center(w["belt_attachment.008"]) + center(w["belt_attachment.009"])) / 2
    low = (center(w["lever_shackle.002"]) + center(w["lever_shackle.003"])) / 2
    length = norm(low - top)
    axis = (low - top) / length[:, None]
    # Measure packed cable end planes along its actual centreline, not its AABB.
    span = [np.einsum("fvc,fc->fv", piece - top[:, None, :], axis) for piece in c]
    errors = [abs(span[0].min(1)), abs(span[-1].max(1) - length)]
    errors.extend(abs(span[i - 1].max(1) - span[i].min(1)) for i in range(1, len(span)))
    for i, piece in enumerate(c):
        residual = center(piece) - (top + (low - top) * ((i + 0.5) / 14))
        assert norm(residual).max() < 0.001
        assert np.max(abs(piece[:, :, 0])) < 0.050  # within the split deck
    assert np.max(abs(w["belt_strap_main"][:, :, 0])) < 0.045
    err = np.max(errors)
    assert err < 0.001 and np.ptp(length) < 0.001
    seated(w, pivot, "central_lever", "lever_axle")
    collar = center(w["plate_horn"])
    shaft = center(w["loading_bar"])
    lever = collar.copy()
    lever[:, 0] = 0.0
    radius = norm(lever - pivot)
    assert np.max(abs(radius - 0.58)) < 0.0015
    # In-between keys the origin of the pin follows a chord, the lever rotates.
    ang = np.arctan2(lever[:, 2] - pivot[2], lever[:, 1] - pivot[1])
    r = Rotation.from_euler("x", ang)

    def swung(p):
        return pivot + r.apply(np.array(p) - pivot)

    seated(w, swung([0.0, -0.132, 0.245]), "lever_eye_mount", "central_lever")
    seated(w, swung([0.0, -0.108, 0.246]), "lever_eye_mount", "lever_shackle.008", "lever_shackle.009")
    seated(w, shaft, "central_lever", "loading_bar")
    rung = profile(w["ladder_rung"][0])
    rung_tris = rung[
        np.stack((np.zeros(len(rung) - 2, int), np.arange(1, len(rung) - 1), np.arange(2, len(rung))), axis=1)
    ]
    assert min(section_gap(profile(mesh), rung_tris) for mesh in w["central_lever"]) > 0.025
    for n in ("grip.004", "grip.007"):
        assert np.array_equal(w[n][0], w[n][-1])
    for s, suffix, offset in [(-1, "", 0), (1, ".001", 2)]:
        rail = "base.001" if s < 0 else "base.002"
        seated(w, [s * 0.47, -0.70, 0.245], "pivot_pedestal_" + str(s), "lever_axle")
        for i, y in enumerate((-0.85, 0.50)):
            shoe = f"rail_shoe_{s}_{i}"
            assert abs(w[shoe][0, :, 2].min()) < 1e-6
            seated(w, [s * 0.47, y, 0.025], shoe, rail)
        seated(w, [s * 0.17, -0.46, 0.105], "front_post_sill", "handle_post" + suffix)
        p = shaft.copy()
        p[:, 0] = s * 0.54
        seated(w, p, "loading_bar", "outside_yoke" + suffix)
        p = collar.copy()
        p[:, 0] = s * 0.54
        seated(w, p, "plate_horn" + suffix, "outside_yoke" + suffix)
        for j in range(offset, offset + 2):
            name = "weight_plate" + (f".{j:03}" if j else "")
            plate = center(w[name])
            assert norm(plate[:, 1:] - collar[:, 1:]).max() < 0.001
            inside(w["plate_horn" + suffix], plate, name)
            assert w[name][:, :, 2].min() > 0.025
    rise = collar[-1, 2] - collar[0, 2]
    assert rise > 0.45 and np.min(np.diff(collar[:, 2])) > -0.0002
    assert np.min(np.diff(top[:, 2])) > -0.0002
    print(
        f"  plate rise {rise * 1000:.1f} mm; cable end error {err * 1000:.3f} mm, length variation {np.ptp(length) * 1000:.3f} mm"
    )


def hip(w, skin, base):
    soles(w, skin, base)
    grip = center(w["belt_grip"])
    roller = center(w["pelvic_roller"])
    assert np.max(abs(norm((roller - grip)[:, 1:]) - 0.118)) < 0.0003
    for s, suffix, idx in [(-1, "", 0), (1, ".001", 2)]:
        arm1 = "belt_arm" + (f".{idx:03}" if idx else "")
        arm2 = f"belt_arm.{idx + 1:03}"
        horn = "load_horn" + suffix
        p = center(w[horn])
        bearing = center(w["bearing" + suffix])[0]
        assert np.max(abs(norm(grip[:, 1:] - bearing[1:]) - 0.620)) < 0.0003
        seated(w, [s * 0.65, *bearing[1:]], arm1, "bearing" + suffix, "post.00" + str(7 + idx // 2))
        elbow = p.copy()
        elbow[:, 0] = s * 0.540
        seated(w, elbow, arm1, arm2, horn)
        for x, c, names in [
            (s * 0.44, grip, [arm2, "belt_grip"]),
            (s * 0.435, grip, ["grip_post" + suffix, "belt_grip"]),
            (s * 0.435, roller, ["grip_post" + suffix, "roller_spindle"]),
        ]:
            point = c.copy()
            point[:, 0] = x
            seated(w, point, *names)
        for j in (12 + idx, 13 + idx):
            plate = center(w[f"plate.{j:03}"])
            assert norm(plate[:, 1:] - p[:, 1:]).max() < 0.0004
            inside(w[horn], plate, horn)
        for j in (idx, idx + 1):
            n = "free_plate" + (f".{j:03}" if j else "")
            assert np.array_equal(w[n][0], w[n][-1])
            inside(w["free_horn" + suffix], center(w[n]), n)
        seated(w, [s * 0.65, 0.82, 0.42], "free_horn" + suffix, "storage_post" + suffix)
        seated(w, [s * 0.44, -0.62, 0.015], "footplate_wing" + suffix, "foot_mat")
        seated(w, [s * 0.65, -0.62, 0.022], "footplate_wing" + suffix, "floor_rail" + suffix)
        seated(w, [s * 0.20, 0.265, 0.426], "back_pad", "pad_arm.00" + str(1 + idx))
        assert p[-1, 2] - p[0, 2] > 0.20 and np.min(np.diff(p[:, 2])) > -0.0002
    pelvis = faces_for(base, ["pelvis", "spine_01", "spine_02", "thigh_l", "thigh_r"])
    back = faces_for(base, ["spine_01", "spine_02", "spine_03", "clavicle_l", "clavicle_r"])
    gap = []
    shoulder = []
    for pad, rest, body in zip(w["pelvic_roller"], w["back_pad"], skin):
        tris = body[pelvis]
        core = tris[np.max(abs(tris[:, :, 0]), axis=1) < 0.248]
        # Lower bound from the infinite-axis silhouette, upper bound from skin
        # wholly inside the foam's full-radius region (not its tapered ends).
        gap.append((section_gap(profile(pad), tris[:, :, 1:]), section_gap(profile(pad), core[:, :, 1:])))
        shoulder.append(section_gap(profile(rest), body[back][:, :, 1:]))
    gap = np.array(gap)
    shoulder = np.array(shoulder)
    horn_z = center(w["load_horn"])[:, 2]
    rise = horn_z[-1] - horn_z[0]
    print(
        f"  plate rise {rise * 1000:.1f} mm; pelvic roller gap {gap.min() * 1000:.3f}..{gap.max() * 1000:.3f} mm; shoulder profile {shoulder.min() * 1000:.1f}..{shoulder.max() * 1000:.1f} mm"
    )
    assert 0 <= gap.min() and gap.max() < 0.002 and max(abs(shoulder)) < 0.009
    assert np.min(np.diff(roller[:, 2])) > -0.0002


def check(view):
    catalog = read_parts(view / "data/parts.bin")
    base = read(view / "human_v5/base.json")
    for key, verify in [("belt_squat", belt), ("hip_thrust_machine", hip)]:
        times, parts, skin = playback(view, key, catalog)
        print(f"{key}: {len(times)} phases")
        verify(parts, skin, base)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path, nargs="?", default=Path("phone/src/main/assets/viewer3d"))
    check(parser.parse_args().view)
