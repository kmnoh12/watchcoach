"""Fit assisted_pullup (Newtech forked crown) and lying_decline (pressing-side plate levers)."""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from build_v5_hand_viewer_copy import decode
from fit_app3d_belt_hip_levers import FRAME, STEEL, round_x, shift_rest, swing
from fit_app3d_chest_tbar import beam
from fit_app3d_decline_flat_presses import SIDES, axle, rotations, storage
from fit_app3d_lower_contacts import faces_for, mats, move, profile, save_mats, section_gap, world
from fit_app3d_lower_mounts import brace
from fit_app3d_pendulum_pec import RUBBER, box
from fit_app3d_rotary_torso import cable, shape
from part_catalog import make_revolved_profile

PULLUP = "assisted_pullup"
LYING_DECLINE = "chest_press_variants~m=lying_decline"
Z = np.array([0.0, 0.0, 1.0])


def groups(parts):
    result = {}
    for p in parts:
        result.setdefault(p["name"].split(".")[0], []).append(p)
    return result


def fit_assisted_pullup(raw, skin, base):
    """Rebuild assisted_pullup to match the Newtech rear-tower + forked-crown design."""
    parts = raw["objects"]
    g = groups(parts)
    assert "carriage_eye" not in g, "apply to the converted source, not an already fitted pullup"

    def at(p):
        return mats(p)[0, 3, :3].copy()

    def rod(name, a, b, width=0.05, color=FRAME):
        p = brace(name, a, b, width, color)
        parts.append(p)
        return p

    def block(name, pos, size, color=FRAME):
        p = box(name, pos, size, color)
        parts.append(p)
        return p

    # Lift knee_pad & carriage so shins rest cleanly on the cushion throughout the rep.
    (pad,) = g["knee_pad"]
    pad_w = world(pad)
    shins = faces_for(base, ["calf_l", "calf_r", "thigh_l", "thigh_r"])
    lift = np.array([section_gap(profile(w), s[shins, 1:]) - 0.002 for w, s in zip(pad_w, skin)])
    assert len(lift) == len(raw["acts"]) and 0 < min(lift) < max(lift) < 0.035
    for group in ("knee_pad", "pad_bracket", "pad_mount", "carriage_cross", "guide_bushing"):
        for p in g.get(group, []):
            move(p, lift[:, None] * Z)
    carriage = mats(g["carriage_cross"][0])[:, 3, :3]
    stroke = carriage - carriage[0]

    def rides(p):
        m = np.repeat(mats(p), len(stroke), axis=0)
        m[:, 3, :3] += stroke
        save_mats(p, m)

    # Stack plates: close gaps, shift rear shroud back to Newtech position, move selected plates opposite knee pad.
    plates = g["selected_weight"]
    rest = g["unselected_weight"]
    pitch = 0.0755
    side_shift = np.array([0.0, 0.095, 0.0])
    for group in (
        "stack_side",
        "stack_cap",
        "stack_back",
        "stack_header",
        "weight_guide",
        "selector_pin",
        "selector_rod",
        "unselected_weight",
        "selected_weight",
    ):
        for p in g[group]:
            move(p, side_shift)
    h0 = at(rest[0])[2]
    z0 = h0 + pitch * len(rest)
    lowest = z0 + 0.003 + stroke[:, 2].max() - stroke[:, 2]
    for i, p in enumerate(rest):
        move(p, (h0 + pitch * i - at(p)[2]) * Z)
    for i, p in enumerate(plates):
        move(p, (lowest + i * pitch - mats(p)[:, 3, 2])[:, None] * Z)
    for p, neighbor, above in [
        (g["selector_pin"][0], plates[0], 0.0),
        (g["selector_rod"][0], plates[-1], 0.19),
    ]:
        move(p, (mats(neighbor)[:, 3, 2] + above - mats(p)[:, 3, 2])[:, None] * Z)
    stack_rod = g["selector_rod"][0]
    stack_end = mats(stack_rod)[:, 3, :3].copy()
    stack_end[:, 2] = world(stack_rod)[:, :, 2].max(1) - 0.002
    sx, sy = stack_end[0, :2]

    cross_y = 0.58
    cross_z = at(g["base_cross"][0])[2]
    beam(g["base_cross"][0], [-0.65, cross_y, cross_z], [0.65, cross_y, cross_z])
    cap_z = at(g["stack_cap"][0])[2]
    header = g["stack_header"][0]
    for i, sign in enumerate((-1, 1)):
        foot = g["foot"][i]
        bounds = world(foot)[0]
        fy = at(foot)[1]
        for label, y in [
            ("entry", fy - (np.ptp(bounds[:, 1]) / 2 - 0.06)),
            ("rear", fy + (np.ptp(bounds[:, 1]) / 2 - 0.06)),
        ]:
            block(f"{label}_shoe_{i}", [sign * 0.65, y, 0.016], [0.12, 0.14, 0.032], RUBBER)
        x = sx + sign * 0.267
        rod(f"tower_sill_{i}", [x, cross_y, cross_z], [x, sy + 0.21, cross_z], 0.077)
        block(f"tower_shoe_{i}", [x, sy + 0.15, 0.027], [0.106, 0.16, 0.054], RUBBER)
        block(
            f"shroud_flank_{i}",
            [sx + sign * 0.277, sy - 0.005, (cap_z + 0.09) / 2],
            [0.027, 0.405, cap_z - 0.09],
            [0.28, 0.30, 0.33],
        )
        rod(f"guide_foot_{i}", [sx + sign * 0.15, sy, cross_z], [x, sy, cross_z], 0.07)
        guide = g["weight_guide"][i]
        w = world(guide)[0]
        block(
            f"stack_bumper_{i}",
            [sx + sign * 0.15, sy, (cross_z + h0 - 0.037) / 2],
            [0.073, 0.080, h0 - 0.037 - cross_z],
            RUBBER,
        )
        gz = w[:, 2].max()
        block(f"guide_top_{i}", [sx + sign * 0.15, sy, (gz + cap_z) / 2], [0.053, 0.060, cap_z - gz + 0.010])
    move(header, [0, 0, -0.15])

    pad_bottom = pad_w[0, :, 2].min() + lift[0]
    py = at(pad)[1]
    rides(block("knee_pan", [0, py, pad_bottom - 0.008], [0.345, 0.355, 0.023]))
    rides(
        block(
            "knee_pan_socket",
            [0, py, (carriage[0, 2] + pad_bottom) / 2],
            [0.084, 0.108, pad_bottom - carriage[0, 2]],
        )
    )

    # Anchor carriage guides to uprights, and build the Newtech forked crown.
    # Hands grip wide_grip at x = +/-0.45..0.53; place grip_drop at x = +/-0.60 (well outside hands).
    gy = carriage[0, 1]
    gz = world(g["carriage_guide"][0])[0, :, 2]
    for i, sign in enumerate((-1, 1)):
        gx = at(g["carriage_guide"][i])[0]
        for end, h in [("low", gz.min() + 0.009), ("high", gz.max() - 0.009)]:
            rod(f"slide_anchor_{end}_{i}", [gx, gy, h], [sign * 0.445, 0.38, h], 0.045)
        postx = sign * 0.445
        beam(g["upright"][i], [postx, 0.38, cross_z], [postx, 0.38, 2.24])
        rod(f"foot_to_post_{i}", [sign * 0.65, 0.38, cross_z], [postx, 0.38, cross_z], 0.072)
        rod(f"crown_riser_{i}", [postx, 0.38, 2.22], [sign * 0.33, 0.26, 2.78], 0.072)
        beam(g["top_arm"][i], [sign * 0.33, 0.26, 2.78], [sign * 0.60, -0.08, 2.78])
        drop = g["grip_drop"][i]
        move(drop, [sign * 0.60 - at(drop)[0], 0, 0])
        beam(g["dip_arm"][i], [postx, 0.38, 1.43], [postx, -0.23, 1.43])
        move(g["dip_grip"][i], [postx - sign * 0.65, 0, 0])
    beam(g["top_cross"][0], [-0.336, 0.26, 2.78], [0.336, 0.26, 2.78])

    # Pulleys, sheaves, forks, and tangent cable wraps.
    tail = carriage.copy()
    tail[:, 2] += 0.044
    rides(rod("carriage_eye", [tail[0, 0], gy, carriage[0, 2]], tail[0], 0.031, STEEL))
    h = at(g["pulley"][0])[2] - 0.035
    radius = 0.064
    a = np.r_[stack_end[0, :2], h]
    b = np.r_[tail[0, :2], h]
    along = (b - a) / np.linalg.norm(b - a)
    axis = np.cross(along, Z)
    bearings = [a + along * radius, b - along * radius]
    cable(g["cable"][0], stack_end, a)
    cable(g["cable"][1], bearings[0] + Z * radius, bearings[1] + Z * radius)
    cable(g["cable"][2], b, tail)
    for i, c in enumerate(bearings):
        direction = (-1 if i == 0 else 1) * along
        for group in ("pulley", "pulley_hub"):
            p = g[group][i]
            m = mats(p)[:1].copy()
            m[0, 3, :3] = c
            m[0, :3, :3] = [-Z, along, axis]
            if group == "pulley":
                spin = Rotation.from_rotvec(stroke[:, 2, None] * axis / radius)
                m = np.repeat(m, len(stroke), axis=0)
                m[:, :3, :3] = (spin * Rotation.from_matrix(m[0, :3, :3].T)).as_matrix().transpose(0, 2, 1)
            save_mats(p, m)
        for j, sgn in enumerate((-1, 1)):
            foot = c + axis * sgn * 0.035
            distal = foot - Z * 0.102
            rod(f"sheave_cheek_{i}_{j}", foot, distal, 0.022)
        rod(f"sheave_saddle_{i}", c - axis * 0.038 - Z * 0.102, c + axis * 0.038 - Z * 0.102, 0.029)
        rod(
            f"sheave_arm_{i}",
            c + axis * 0.033 - Z * 0.102,
            [sx + 0.277, sy - 0.13, h - 0.13 - i * 0.055],
            0.034,
        )
        path = [c + radius * (np.cos(t) * direction + np.sin(t) * Z) for t in np.linspace(0, np.pi / 2, 9)]
        for j, (u, v) in enumerate(zip(path, path[1:])):
            seg = shape(
                f"sheave_wrap_{i}_{j}",
                make_revolved_profile([(0.0046, 0.0), (0.0046, np.linalg.norm(v - u))], 12, axis=2),
                u,
                RUBBER,
            )
            m = mats(seg)
            m[0, :3, :3] = (
                Rotation.align_vectors([(v - u) / np.linalg.norm(v - u), axis], [Z, [1, 0, 0]])[0]
                .as_matrix()
                .T
            )
            save_mats(seg, m)
            parts.append(seg)
    raw["faces"] = sum(len(p["tris"]) // 3 for p in parts)


def fit_lying_decline(raw):
    """Move plate horns onto the pressing side of the pivot so plates rise with the handles."""
    parts = raw["objects"]
    old = {p["name"]: p for p in parts}
    assert "horn_gusset" not in old, "apply to the converted source, not an already fitted lying_decline"
    templates = [p.copy() for p in parts if p["name"].split(".")[0] == "loaded_plate"][:3]

    # Separate the duplicated bench_base_tie from front_cross.
    move(old["bench_base_tie"], [0, 0.37, 0])
    # Fit seat (pelvis sank 26.5mm) and back (22.5mm below torso).
    for group, dz in [("seat", -0.025), ("back", 0.020)]:
        for n in (group, group + "_mount", group + "_mount.001", group + "_rail"):
            move(old[n], [0, 0, dz])
    # Extend rear pad uprights up by 0.020m so they stay seated in back_rail.
    for uname in ("pad_upright.002", "pad_upright.003"):
        move(old[uname], [0, 0, 0.010])

    for s, ext in SIDES:
        pivot = mats(old["press_axle" + ext])[0, 3, :3]
        grip = mats(old["grip" + ext])[:, 3, 1:3]
        rot = rotations(grip - pivot[1:])
        horn = np.array([0.30, 0.55])

        # Reposition horn_arm onto the pressing side (preserving stock verts for shared WGM donor).
        arm = old["horn_arm" + ext]
        stock = arm["verts"]
        beam(arm, [s * 0.49, *pivot[1:]], [s * 0.514, *horn])
        m = mats(arm)
        m[:, 0, :3] *= np.ptp(np.reshape(arm["verts"], (-1, 3))[:, 0]) / np.ptp(np.reshape(stock, (-1, 3))[:, 0])
        arm["verts"] = stock
        save_mats(arm, m)
        swing(arm, pivot, rot)

        # Gusset connecting horn to press_arm centerline at y=0.30.
        tie = brace("horn_gusset" + ext, [s * 0.514, *horn], [s * 0.452, 0.30, 0.759], 0.05, FRAME)
        swing(tie, pivot, rot)
        parts.append(tie)

        for n, out, radius, ends in [
            ("horn_end", "plate_collar", 0.041, (0.725, 0.753)),
            ("horn_sleeve", "horn_sleeve", 0.024, (0.508, 0.866)),
            ("plate_hub", "load_flange", 0.05, (0.51, 0.551)),
        ]:
            obj = axle(out + ext, s, horn, ends, radius)
            swing(obj, pivot, rot)
            parts[parts.index(old[n + ext])] = obj

        for i, x in enumerate((0.577, 0.629, 0.683)):
            idx = i + (3 if s > 0 else 0)
            obj = old["loaded_plate" + (f".{idx:03}" if idx else "")]
            shift_rest(obj, np.r_[s * x, horn] - mats(obj)[0, 3, :3])
            swing(obj, pivot, rot)

        # Rear plate storage rack tied into base_side and rear_stabilizer.
        parts.append(brace("rack_post" + ext, [s * 0.50, 1.13, 0.074], [s * 0.50, 1.13, 0.405], 0.062, FRAME))
        storage(parts, templates[1], s, ext, [1.13, 0.375])

    raw["faces"] = sum(len(p["tris"]) // 3 for p in parts)
    assert len({p["name"] for p in parts}) == len(parts)


def apply(view):
    def read(p):
        return json.loads(p.read_text())

    base = read(view / "human_v5/base.json")
    # 1. assisted_pullup
    p_path = view / "data" / f"{PULLUP}.json"
    p_raw = read(p_path)
    times, frames = decode((view / "human_v5" / f"{PULLUP}.bin").read_bytes())
    t = np.asarray(p_raw["acts"])
    i = np.searchsorted(times, t).clip(1, len(times) - 1)
    alpha = ((t - times[i - 1]) / (times[i] - times[i - 1])).clip(0, 1)[:, None, None]
    fit_assisted_pullup(p_raw, frames[i - 1] * (1 - alpha) + frames[i] * alpha, base)
    p_path.write_text(json.dumps(p_raw, separators=(",", ":"), allow_nan=False))

    # 2. chest_press_variants~m=lying_decline
    d_path = view / "data" / f"{LYING_DECLINE}.json"
    d_raw = read(d_path)
    fit_lying_decline(d_raw)
    d_path.write_text(json.dumps(d_raw, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("viewer", type=Path)
    apply(parser.parse_args().viewer)
