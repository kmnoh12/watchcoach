"""Mount the two assisted stations around the unchanged kneeling clips, before overlay packing."""

import argparse
import json
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from build_v5_hand_viewer_copy import decode
from fit_app3d_belt_hip_levers import FRAME, STEEL
from fit_app3d_chest_tbar import beam
from fit_app3d_lower_contacts import faces_for, mats, move, profile, save_mats, section_gap, world
from fit_app3d_lower_mounts import brace
from fit_app3d_pendulum_pec import RUBBER, box, resize
from fit_app3d_rotary_torso import cable, shape
from part_catalog import make_revolved_profile

KEYS = ("assisted_chin_up", "assisted_dip")
Z = np.array([0.0, 0.0, 1.0])


def groups(parts):
    result = {}
    for p in parts:
        result.setdefault(p["name"].split(".")[0], []).append(p)
    return result


def fit(key, raw, skin, base):
    chin = key == KEYS[0]
    parts = raw["objects"]
    g = groups(parts)
    assert "carriage_eye" not in g

    def at(p):
        return mats(p)[0, 3, :3].copy()

    def rod(name, a, b, width=0.05, color=FRAME):
        p = brace(name, a, b, width, color)
        parts.append(p)
        return p

    def block(name, at, size, color=FRAME):
        p = box(name, at, size, color)
        parts.append(p)
        return p

    # Tangent plane under both shins, restricted to the finite fore/aft extent
    # of the cushion. The avatar clock is not exactly the serialized machine clock.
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

    # Lower the four selected plates as a unit when the knee platform rises.
    # Close the conspicuous air slits between castings without moving the guide bores.
    plates = g["selected_weight"]
    rest = g["unselected_weight"]
    pitch = 0.0755
    side_shift = np.array([0.0, 0.095, 0.0]) if chin else np.array([0.57, -0.17, 0.0])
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
    # Retain a little preload (and never let the upper group enter the lower one).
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
    approach = -1 if chin else 1
    # The rear central shroud (Newtech), or outboard shroud on a common wide
    # base (GymKing). Leave the selector face open. Seat all rails on floor shoes.
    cross_y = 0.58 if chin else -1.57
    cross_z = at(g["base_cross"][0])[2]
    cross_end = 0.65 if chin else 0.90
    beam(g["base_cross"][0], [-0.65, cross_y, cross_z], [cross_end, cross_y, cross_z])
    floor_z = at(g["foot"][0])[2]
    for i, sign in enumerate((-1, 1)):
        foot = g["foot"][i]
        bounds = world(foot)[0]
        fy = at(foot)[1]
        for label, y in [
            ("entry", fy + approach * (np.ptp(bounds[:, 1]) / 2 - 0.06)),
            ("rear", fy - approach * (np.ptp(bounds[:, 1]) / 2 - 0.06)),
        ]:
            block(f"{label}_shoe_{i}", [sign * 0.65, y, 0.016], [0.12, 0.14, 0.032], RUBBER)
        x = sx + sign * 0.267
        rod(f"tower_sill_{i}", [x, cross_y, cross_z], [x, sy - approach * 0.21, cross_z], 0.077)
        block(f"tower_shoe_{i}", [x, sy - approach * 0.15, 0.027], [0.106, 0.16, 0.054], RUBBER)
        # Solid side skins flank (not intersect) the guides, plates and selector; tie the back and header in.
        cap_z = at(g["stack_cap"][0])[2]
        header = g["stack_header"][0]
        block(
            f"shroud_flank_{i}",
            [sx + sign * 0.277, sy + approach * 0.005, (cap_z + 0.09) / 2],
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
    move(header, [0, 0, -0.15])  # cable clears the top of the front panel
    pad_bottom = pad_w[0, :, 2].min() + lift[0]
    py = at(pad)[1]
    rides(block("knee_pan", [0, py, pad_bottom - 0.008], [0.345, 0.355, 0.023]))
    if chin:
        rides(
            block(
                "knee_pan_socket",
                [0, py, (carriage[0, 2] + pad_bottom) / 2],
                [0.084, 0.108, pad_bottom - carriage[0, 2]],
            )
        )
    else:
        # The original short central bracket stopped 110 mm behind its front mounting stud.
        rides(rod("under_pan_bearer", [0, py - 0.14, carriage[0, 2]], [0, py + 0.12, carriage[0, 2]], 0.047))

    gy = carriage[0, 1]
    gz = world(g["carriage_guide"][0])[0, :, 2]
    for i, sign in enumerate((-1, 1)):
        gx = at(g["carriage_guide"][i])[0]
        for end, h in [("low", gz.min() + 0.009), ("high", gz.max() - 0.009)]:
            rod(
                f"slide_anchor_{end}_{i}",
                [gx, gy, h],
                [sign * (0.445 if chin else 0.65), 0.38 if chin else gy, h],
                0.045,
            )
        if chin:
            # Short forked crown instead of a 1.30 m rectangular overhead cage.
            postx = sign * 0.445
            beam(g["upright"][i], [postx, 0.38, cross_z], [postx, 0.38, 2.24])
            rod(f"foot_to_post_{i}", [sign * 0.65, 0.38, cross_z], [postx, 0.38, cross_z], 0.072)
            rod(f"crown_riser_{i}", [postx, 0.38, 2.22], [sign * 0.33, 0.26, 2.78], 0.072)
            beam(g["top_arm"][i], [sign * 0.33, 0.26, 2.78], [sign * 0.48, -0.08, 2.78])
            drop = g["grip_drop"][i]
            move(drop, [sign * 0.48 - at(drop)[0], 0, 0])
            beam(g["dip_arm"][i], [postx, 0.38, 1.43], [postx, -0.23, 1.43])
            move(g["dip_grip"][i], [postx - sign * 0.65, 0, 0])
        else:
            # Outward upper landing and a lower threshold, on a grounded sill on each side.
            landing_x = sign * 0.755
            step = g["step"][i]
            y = at(step)[1]
            resize(step, 0, 0.282)
            resize(step, 1, 0.345)
            move(step, [landing_x - at(step)[0], 0, 0])
            move(g["step_post"][i], [sign * 0.105, 0, 0])
            for tread in g["step_tread"][5 * i : 5 * i + 5]:
                resize(tread, 0, 0.25)
                move(tread, [sign * 0.105, 0, 0])
            rod(f"landing_tie_{i}", [sign * 0.65, y, floor_z], [landing_x, y, floor_z], 0.073)
            block(f"entry_sill_{i}", [landing_x, y + 0.17, 0.060], [0.08, 0.47, 0.080])
            block(f"sill_shoe_{i}", [landing_x, y + 0.335, 0.016], [0.12, 0.15, 0.032], RUBBER)
            block(f"entry_pedestal_{i}", [landing_x, y + 0.335, 0.136], [0.088, 0.115, 0.156])
            block(f"entry_tread_{i}", [landing_x, y + 0.335, 0.224], [0.278, 0.22, 0.041], RUBBER)
    if chin:
        beam(g["top_cross"][0], [-0.336, 0.26, 2.78], [0.336, 0.26, 2.78])
    # Two tangent quarter wraps and a straight bridge between parallel sheaves;
    # the moving ends change length oppositely. The dip haul line clears the head.
    tail = carriage.copy()
    tail[:, 0] += 0 if chin else 0.175
    tail[:, 1] += 0 if chin else -0.080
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
        # Fixed axle captured by a fork on each face, carried by the side cheek of the tower.
        for j, sgn in enumerate((-1, 1)):
            foot = c + axis * sgn * 0.035
            distal = foot - Z * 0.102
            rod(f"sheave_cheek_{i}_{j}", foot, distal, 0.022)
        rod(f"sheave_saddle_{i}", c - axis * 0.038 - Z * 0.102, c + axis * 0.038 - Z * 0.102, 0.029)
        # Bring the support in from the axial side, not across a vertical cable run.
        side = 1 if chin else -1
        rod(
            f"sheave_arm_{i}",
            c + axis * side * 0.033 - Z * 0.102,
            [sx + (0.277 if chin else -0.277), sy + approach * 0.13, h - 0.13 - i * 0.055],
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


def apply(view):
    def read(p):
        return json.loads(p.read_text())

    base = read(view / "human_v5/base.json")
    for key in KEYS:
        path = view / "data" / f"{key}.json"
        raw = read(path)
        times, frames = decode((view / "human_v5" / f"{key}.bin").read_bytes())
        t = np.asarray(raw["acts"])
        i = np.searchsorted(times, t).clip(1, len(times) - 1)
        alpha = ((t - times[i - 1]) / (times[i] - times[i - 1])).clip(0, 1)[:, None, None]
        fit(key, raw, frames[i - 1] * (1 - alpha) + frames[i] * alpha, base)
        path.write_text(json.dumps(raw, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("viewer", type=Path)
    apply(parser.parse_args().viewer)
