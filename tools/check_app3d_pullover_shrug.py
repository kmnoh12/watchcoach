"""Verify the shipped plate-loaded pullover and seated shrug, including their packed exteriors."""

import argparse
from pathlib import Path

import numpy as np

from check_app3d_belt_hip_levers import center, norm, playback, read, read_parts, seated
from check_app3d_chest_tbar import bumper_gap
from fit_app3d_lower_contacts import faces_for, profile, section_gap, weights
from fit_app3d_pullover_shrug import forearm_wrist
from fit_app3d_upper_contacts import arm
from bench_fit import swept_clear
from body_fit import SkinSweep


def lateral(points, x):
    p = points.copy()
    p[..., 0] = x
    return p


def pad_gap(w, skin, faces, inset=0.008):
    """Bound projected gap: all triangles in the x slab, then inner-width witnesses only."""
    gaps = []
    for v, body in zip(w, skin):
        lo, hi = v[:, 0].min(), v[:, 0].max()
        tri = body[faces]
        a, b = tri[:, :, 0].min(1), tri[:, :, 0].max(1)
        section = profile(v)
        gaps.append(
            [
                section_gap(section, tri[mask, :, 1:])
                for mask in ((a < hi) & (b > lo), (a >= lo + inset) & (b <= hi - inset))
            ]
        )
    return np.array(gaps)


def finger_fit(grip, skin, base, side):
    # Signed distance to the final grip's finite cylindrical envelope, not to
    # the old-hand skeleton or a per-key report saved before the shrug edit.
    c = center(grip)
    v = grip - c[:, None]
    axis = np.linalg.svd(v, full_matrices=False)[2][:, 0]
    along = (v * axis[:, None]).sum(2)
    radius = norm(v - along[:, :, None] * axis[:, None]).max(1)
    assert np.all((radius > 0.021) & (radius < 0.024))
    for digit in ("index", "middle", "ring", "pinky", "thumb"):
        tip = skin[:, weights(base, [digit + "_03_" + side]) > 0.88] - c[:, None]
        a = (tip * axis[:, None]).sum(2)
        d = norm(tip - a[:, :, None] * axis[:, None]) - radius[:, None]
        end = np.maximum(along.min(1)[:, None] - a, a - along.max(1)[:, None])
        sdf = np.minimum(np.maximum(d, end), 0) + np.hypot(np.maximum(d, 0), np.maximum(end, 0))
        assert sdf.min() > -0.001 and sdf.min(1).max() < 0.004, (side, digit, sdf.min(), sdf.min(1).max())


def verify(view, key, catalog, base):
    shrug = key == "shrug_machine"
    stages = [("pull_pad_fit_02.json", "records"), ("rest_pull_fit.json", "records")]
    # indexed_receiver emits the socket collar/lower tube, drilled slider, shaft and knob.
    hardware = (
        {"pull_pad_fit_02.json": [("seat_base", 2), ("seat_adjuster", 1), ("seat_pin", 2)]} if shrug else None
    )
    t, w, skin = playback(view, key, catalog, stages, hardware)
    print(key, len(t), "phases")
    assert len(t) >= (97 if shrug else 33)
    faces = np.reshape(base["triangles"], (-1, 3))
    upper = {"hand", "upperarm", "lowerarm", "index", "middle", "pinky", "ring", "thumb"}
    trunk = faces_for(base, [n for n in base["bone_names"] if n.split("_")[0] not in upper])
    full = SkinSweep(skin, faces)
    for name, shape in w.items():
        if name in ("back", "headrest", "seat"):
            continue
        if np.array_equal(shape[0], shape[-1]):
            assert swept_clear(full, shape[0]), name
        else:
            # Grips and elbow rollers are meant to contact arms, not the trunk.
            subset = trunk if name.split(".")[0] in ("elbow_roller", "grip", "grip_bar") else faces
            for i, (body, mesh) in enumerate(zip(skin, shape)):
                assert swept_clear(SkinSweep(body[None], subset), mesh), (name, i)
    for s, ext, side in [(-1, "", "r"), (1, ".001", "l")]:
        sleeve = "load_sleeve" + ext
        horn = center(w[sleeve])
        plates = (
            (["plate", "plate.001"] if s < 0 else ["plate.002", "plate.003"]) if shrug else ["plate" + ext]
        )
        for plate in plates:
            p = center(w[plate])
            seated(w, p, sleeve)
            assert norm((p - horn)[:, 1:]).max() < 0.0004 and w[plate][:, :, 2].min() > 0.10
        dz = horn[-1, 2] - horn[0, 2]
        assert (0.08 < dz < 0.11 if shrug else 0.68 < dz < 0.72) and np.diff(horn[:, 2]).min() > -0.0002
        grip = "grip" + ext if shrug else "grip_bar"
        g = center(w[grip])
        finger_fit(w[grip], skin, base, side)
        foot = skin[:, weights(base, ["foot_" + side, "ball_" + side]) > 0.7]
        assert abs(foot[:, :, 2].min(1)).max() < 0.006
        if shrug:
            pivot = center(w["bearing" + ext])[0]
            stem = center(w["handle_stem" + ext])
            rail = "foot" + ext
            seated(w, pivot, "bearing" + ext, "pivot_post" + ext, "lever" + ext)
            seated(w, lateral(stem, s * 0.479), "handle_stem" + ext, "lever" + ext)
            seated(w, lateral(stem, g[0, 0]), "handle_stem" + ext, grip)
            seated(w, lateral(horn, s * 0.495), "lever" + ext, sleeve)
            stop = center(w["rest_stop" + ext])[0]
            y = stop[1]
            seated(w, [s * 0.48, y, stop[2] - 0.038], "rest_stop" + ext, "stop_post" + ext)
            gap = bumper_gap(w["rest_stop" + ext], w["lever" + ext])
            assert abs(gap[0]) < 0.013 and gap[-1] > 0.06, (gap[0], gap[-1])
            seated(w, [s * 0.48, y, 0.113], "stop_post" + ext, "stop_sill" + ext)
            seated(w, [s * 0.56, y, 0.09], rail, "stop_sill" + ext)
            seated(w, [s * 0.56, 0.1, 0.094], rail, "seat_sill")
            for n, y in [("crossmember", -0.45), ("crossmember.001", 0.58)]:
                seated(w, [s * 0.55, y, 0.094], rail, n)
            seated(w, [s * 0.48, 0.58, 0.118], "pivot_post" + ext, "crossmember.001")
            for i, y in enumerate((-0.57, 0.68)):
                seated(w, [s * 0.57, y, 0.025], f"ground_shoe_{s}_{i}", rail)
            (shoulder, elbow, _), _ = arm(base, skin, side)
            wrist = forearm_wrist(base, skin, side)
            u, v = shoulder - elbow, wrist - elbow
            angle = np.rad2deg(np.arccos(np.clip((u * v).sum(1) / norm(u) / norm(v), -1, 1)))
            heights = np.array([shoulder[-1, 2] - shoulder[0, 2], g[-1, 2] - g[0, 2]])
            assert 165 < angle.min() <= angle.max() < 167 and np.all((heights > 0.055) & (heights < 0.074))
            assert np.diff(g[:, 2]).min() > -0.0002
            print(
                side,
                "elbow deg",
                angle[[angle.argmin(), angle.argmax()]].round(2),
                "shoulder/grip/plate rise mm",
                (1000 * np.r_[heights, dz]).round(1),
            )
        else:
            pivot = center(w["pivot_bearing" + ext])[0]
            pad = "elbow_roller" + ext
            elbow = center(w[pad])
            axle = "drive_axle" + ext
            seated(w, pivot, "pivot_bearing" + ext, "pivot_column" + ext, axle)
            seated(w, lateral(pivot, s * 0.299), axle, "elbow_arm" + ext)
            seated(w, lateral(pivot, s * 0.49), axle, "load_arm" + ext)
            seated(w, lateral(horn, s * 0.49), sleeve, "load_arm" + ext)
            seated(w, lateral(elbow, s * 0.298), "elbow_arm" + ext, "handle_arm" + ext, "elbow_spindle" + ext)
            seated(w, elbow, pad, "elbow_spindle" + ext)
            seated(w, lateral(g, s * 0.297), grip, "handle_arm" + ext)
            rail = "base_runner" + ext
            for i, y in enumerate((-0.59, 0.52)):
                seated(w, [s * 0.4, y, 0.027], rail, "ground_shoe_" + str(i) + ext)
            for n, y in [("front_tie", -0.54), ("rear_tie", 0.48), ("seat_tie", 0.03)]:
                seated(w, [s * 0.39, y, 0.057], rail, n)
            seated(w, [s * 0.4, 0.36, 0.069], rail, "pivot_column" + ext)
            seated(w, [s * 0.4, -0.49, 0.069], rail, "pivot_stay" + ext)
            seated(w, [s * 0.4, 0.048, 0.832], "pivot_column" + ext, "pivot_stay" + ext)
            gap = pad_gap(w[pad], skin, faces_for(base, ["lowerarm_" + side, "upperarm_" + side]))
            assert -0.003 < gap.min() <= gap.max() < 0.006
            print(
                side,
                "elbow pad section mm",
                np.round(1000 * np.array([gap.min(), gap.max()]), 2),
                "plate rise mm",
                round(1000 * dz, 1),
            )
    if shrug:
        seated(w, [0, 0.58, 0.122], "crossmember.001", "back_stay")
        seated(w, [0, 0.406, 1.30], "back_stay", "back")
        seated(w, [0, 0.1, 0.13], "seat_sill", "seat_base")
        seated(w, [0, 0.1, 0.379], "seat_adjuster", "seat")
    else:
        assert not any(n.startswith(("cable", "stack", "selector")) for n in w)
        for pt, n, m in [
            ([0, 0.03, 0.086], "seat_tie", "seat_post"),
            ([0, 0.03, 0.4], "seat_post", "seat"),
            ([0, 0.03, 0.37], "seat_post", "backrest_socket"),
            ([0, 0.165, 0.41], "backrest_socket", "back_support"),
            ([0, 0.286, 1.056], "back", "back_support"),
            ([0, 0.305, 1.13], "back_support", "headrest_support"),
            ([0, 0.055, 1.315], "headrest_support", "headrest"),
        ]:
            seated(w, pt, n, m)
    for n, bones in [
        ("seat", ["pelvis", "thigh_l", "thigh_r"]),
        ("back", ["spine_01", "spine_02", "spine_03"]),
    ] + ([] if shrug else [("headrest", ["head"])]):
        gaps = pad_gap(w[n], skin, faces_for(base, bones))
        print(n, "profile mm", np.round(1000 * np.array([gaps.min(), gaps.max()]), 2))
        assert -0.002 < gaps.min() <= gaps.max() < (0.022 if shrug and n == "back" else 0.008)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", nargs="?", type=Path, default=Path("phone/src/main/assets/viewer3d"))
    view = parser.parse_args().view
    catalog = read_parts(view / "data/parts.bin")
    base = read(view / "human_v5/base.json")
    for key in ("pullover_machine", "shrug_machine"):
        verify(view, key, catalog, base)
