"""Rebuild the 6 group-gd leg machine clips (7 exercises: hack_squat, leg_press,
single_leg_press, leg_press_horizontal, seated_calf_raise, standing_calf_raise,
machine_glute_kickback).

Replaces all old equipment objects in-place with reference-matched commercial gym
geometry whose contact surfaces (footplates, pads, handles, ankle roller) stay
locked to the exact existing trajectories across all frames, and removes stale
WGM/overlay entries for these 6 keys from data/wgm_manifest.json.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "viewer3d"))

from part_catalog import make_chamfered_box, make_revolved_profile

# Commercial matte-black gym palette matching reference photos
FRAME_BLACK = [0.12, 0.13, 0.15]
FRAME_DARK = [0.21, 0.23, 0.26]
FRAME_ACCENT = [0.30, 0.33, 0.37]
CHROME = [0.78, 0.81, 0.85]
STEEL = [0.52, 0.55, 0.60]
RUBBER = [0.08, 0.09, 0.10]
PAD_COLOR = [0.16, 0.17, 0.20]
STACK_IRON = [0.15, 0.16, 0.18]
PLATE_DARK = [0.14, 0.15, 0.17]
PIN_RED = [0.82, 0.15, 0.15]
FOOT_TREAD = [0.11, 0.12, 0.13]

TARGET_KEYS = [
    "hack_squat",
    "leg_press_45",
    "single_leg_press",
    "leg_press_horizontal",
    "seated_calf",
    "standing_calf",
    "glute_kickback_machine",
]


def _mat_identity(pos=(0.0, 0.0, 0.0), rot_mat=None):
    m = np.eye(4, dtype=float)
    if rot_mat is not None:
        m[:3, :3] = rot_mat.T
    m[3, :3] = pos
    return m.ravel().tolist()


def _track_mats(positions, rotations=None):
    positions = np.atleast_2d(np.asarray(positions, dtype=float))
    n = len(positions)
    mats = np.tile(np.eye(4, dtype=float), (n, 1, 1))
    if rotations is not None:
        mats[:, :3, :3] = rotations.as_matrix().transpose(0, 2, 1)
    mats[:, 3, :3] = positions
    return mats.reshape(n, 16).tolist()


def _world_centers(obj):
    verts = np.asarray(obj["verts"], dtype=float).reshape(-1, 3)
    c_local = verts.mean(axis=0)
    out = []
    for raw_m in obj["m"]:
        m = np.asarray(raw_m, dtype=float).reshape(4, 4)
        out.append(c_local @ m[:3, :3] + m[3, :3])
    return np.asarray(out, dtype=float)


def _resample_track(track, n_target):
    """Resample (M, D) track uniformly to n_target frames."""
    track = np.asarray(track, dtype=float)
    if len(track) == n_target:
        return track
    if len(track) == 1:
        return np.repeat(track, n_target, axis=0)
    src_t = np.linspace(0.0, 1.0, len(track))
    dst_t = np.linspace(0.0, 1.0, n_target)
    if track.ndim == 1:
        return np.interp(dst_t, src_t, track)
    return np.column_stack([np.interp(dst_t, src_t, track[:, j]) for j in range(track.shape[1])])


def make_box_obj(name, mn, mx, color, bevel=0.004, mats=None, rot_mat=None):
    mn = np.asarray(mn, dtype=float)
    mx = np.asarray(mx, dtype=float)
    center = 0.5 * (mn + mx)
    half = 0.5 * (mx - mn)
    b = min(bevel, float(np.min(half)) * 0.35)
    v, t = make_chamfered_box(-half, half, bevel=b)
    if mats is None:
        mats = [_mat_identity(center, rot_mat)]
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": mats,
    }


def make_oriented_box(name, center, size_xyz, rot_mat, color, bevel=0.005):
    half = 0.5 * np.asarray(size_xyz, dtype=float)
    b = min(bevel, float(np.min(half)) * 0.35)
    v, t = make_chamfered_box(-half, half, bevel=b)
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": [_mat_identity(center, rot_mat)],
    }


def make_cyl_obj(name, profile, center, color, axis=0, sides=24, mats=None, rot_mat=None):
    v, t = make_revolved_profile(profile, sides, axis=axis)
    if mats is None:
        mats = [_mat_identity(center, rot_mat)]
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": mats,
    }


def make_tube_obj(name, p0, p1, width, color, bevel=0.003, depth=None):
    p0 = np.asarray(p0, dtype=float)
    p1 = np.asarray(p1, dtype=float)
    vec = p1 - p0
    length = float(np.linalg.norm(vec))
    if length < 1e-6:
        length = 1e-4
        along = np.array([0.0, 0.0, 1.0])
    else:
        along = vec / length
    ref = np.array([0.0, 0.0, 1.0]) if abs(along[2]) < 0.85 else np.array([1.0, 0.0, 0.0])
    across = np.cross(ref, along)
    across /= np.linalg.norm(across)
    up = np.cross(along, across)
    axes = np.column_stack((across, up, along))
    hw = width * 0.5
    hd = (depth if depth is not None else width) * 0.5
    b = min(bevel, hw * 0.3, hd * 0.3)
    v, t = make_chamfered_box(np.array([-hw, -hd, 0.0]), np.array([hw, hd, length]), bevel=b)
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": [_mat_identity(p0, axes)],
    }


def make_rod_obj(name, p0, p1, radius, color, sides=18):
    p0 = np.asarray(p0, dtype=float)
    p1 = np.asarray(p1, dtype=float)
    vec = p1 - p0
    length = float(np.linalg.norm(vec))
    if length < 1e-6:
        length = 1e-4
        along = np.array([0.0, 0.0, 1.0])
    else:
        along = vec / length
    ref = np.array([0.0, 0.0, 1.0]) if abs(along[2]) < 0.85 else np.array([1.0, 0.0, 0.0])
    across = np.cross(ref, along)
    across /= np.linalg.norm(across)
    up = np.cross(along, across)
    axes = np.column_stack((across, up, along))
    v, t = make_revolved_profile([(radius, 0.0), (radius, length)], sides, axis=2)
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": [_mat_identity(p0, axes)],
    }


def make_dynamic_rod_obj(name, p0_seq, p1_seq, radius, color, sides=14):
    p0_seq = np.asarray(p0_seq, dtype=float)
    p1_seq = np.asarray(p1_seq, dtype=float)
    n = len(p0_seq)
    v, t = make_revolved_profile([(radius, 0.0), (radius, 1.0)], sides, axis=2)
    mats = []
    for i in range(n):
        vec = p1_seq[i] - p0_seq[i]
        length = float(np.linalg.norm(vec))
        if length < 1e-5:
            length = 1e-4
            along = np.array([0.0, 0.0, 1.0])
        else:
            along = vec / length
        ref = np.array([0.0, 0.0, 1.0]) if abs(along[2]) < 0.85 else np.array([1.0, 0.0, 0.0])
        across = np.cross(ref, along)
        across /= np.linalg.norm(across)
        up = np.cross(along, across)
        axes = np.column_stack((across, up, along * length))
        m = np.eye(4, dtype=float)
        m[:3, :3] = axes.T
        m[3, :3] = p0_seq[i]
        mats.append(m.ravel().tolist())
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": mats,
    }


def translate_obj(obj, delta_seq):
    """Rigidly translate a static object by per-frame delta_seq (N, 3)."""
    m0 = np.asarray(obj["m"][0], dtype=float).reshape(4, 4)
    delta_seq = np.asarray(delta_seq, dtype=float)
    n = len(delta_seq)
    out = np.tile(m0, (n, 1, 1))
    out[:, 3, :3] += delta_seq
    obj["m"] = out.reshape(n, 16).tolist()
    return obj


def swing_obj(obj, pivot, rots):
    """Rigidly rotate a static object about world pivot by scipy Rotation sequence."""
    m0 = np.asarray(obj["m"][0], dtype=float).reshape(4, 4)
    p0 = m0[3, :3]
    r0_t = m0[:3, :3]
    pivot = np.asarray(pivot, dtype=float)
    rel = p0 - pivot
    n = len(rots)
    r_mats = rots.as_matrix()
    new_pos = pivot[None, :] + np.einsum("nij,j->ni", r_mats, rel)
    out = np.tile(np.eye(4, dtype=float), (n, 1, 1))
    out[:, :3, :3] = np.einsum("ij,nkj->nik", r0_t, r_mats)
    out[:, 3, :3] = new_pos
    obj["m"] = out.reshape(n, 16).tolist()
    return obj


def add_foot_pad(objs, prefix, x, y, w=0.10, d=0.14, h=0.024):
    objs.append(
        make_box_obj(
            f"foot_pad_{prefix}",
            [x - w * 0.5, y - d * 0.5, 0.0],
            [x + w * 0.5, y + d * 0.5, h],
            RUBBER,
            bevel=0.004,
        )
    )


def add_pulley(objs, name, center, radius=0.055, thick=0.020, axis=0):
    half = thick * 0.5
    prof = [
        (0.010, -half),
        (radius, -half),
        (radius, -half * 0.45),
        (radius * 0.84, 0.0),
        (radius, half * 0.45),
        (radius, half),
        (0.010, half),
    ]
    objs.append(make_cyl_obj(name, prof, center, STEEL, axis=axis, sides=24))


def add_loading_horn_set(parts_list, side, x_start, y, z, suffix, horn_len=0.34, n_plates=1, plate_r=0.225):
    """Add viewer-compatible plate_horn, bumper flange, loaded_plate(s), and collar along ±X."""
    tag = "r" if side > 0 else "l"
    horn_mid_x = x_start + side * (horn_len * 0.5)
    parts_list.append(
        make_cyl_obj(
            "plate_horn" + suffix,
            [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)],
            [horn_mid_x, y, z],
            CHROME,
            axis=0,
            sides=24,
        )
    )
    parts_list.append(
        make_cyl_obj(
            f"horn_flange_{tag}",
            [(0.045, -0.012), (0.045, 0.012)],
            [x_start + side * 0.014, y, z],
            RUBBER,
            axis=0,
            sides=20,
        )
    )
    plate_prof = [
        (0.026, -0.021),
        (0.060, -0.021),
        (0.065, -0.014),
        (plate_r * 0.82, -0.014),
        (plate_r * 0.87, -0.021),
        (plate_r, -0.021),
        (plate_r, 0.021),
        (plate_r * 0.87, 0.021),
        (plate_r * 0.82, 0.014),
        (0.065, 0.014),
        (0.060, 0.021),
        (0.026, 0.021),
    ]
    px = x_start + side * 0.056
    for i in range(n_plates):
        p_suf = suffix if i == 0 else f".{i + (1 if suffix else 2):03d}"
        parts_list.append(
            make_cyl_obj(
                "loaded_plate" + p_suf,
                plate_prof,
                [px + side * (i * 0.045), y, z],
                PLATE_DARK,
                axis=0,
                sides=32,
            )
        )
    collar_x = px + side * ((n_plates - 1) * 0.045 + 0.040)
    parts_list.append(
        make_cyl_obj(
            "collar" + suffix,
            [(0.026, -0.015), (0.036, -0.015), (0.036, 0.015), (0.026, 0.015)],
            [collar_x, y, z],
            STEEL,
            axis=0,
            sides=20,
        )
    )


def add_storage_horn(objs, tag, x_start, side, y, z, plate_r=0.195):
    """Static spare-plate storage peg + stored plate (skipped by viewer plateLoadPlan)."""
    horn_end = x_start + side * 0.24
    objs.append(make_rod_obj(f"storage_horn_{tag}", [x_start, y, z], [horn_end, y, z], 0.022, CHROME))
    px = x_start + side * 0.085
    prof = [(0.025, -0.019), (plate_r, -0.019), (plate_r, 0.019), (0.025, 0.019)]
    objs.append(make_cyl_obj(f"stored_plate_{tag}", prof, [px, y, z], PLATE_DARK, axis=0, sides=28))


def add_weight_stack_tower(objs, x_stack, y_stack, lift_seq, tower_h=1.96, pin_side_y=-1.0, out_sign=1.0):
    """Build open commercial weight-stack tower with 18 plates (top 8 moving), red pin & chrome guides."""
    n = len(lift_seq)
    w_x = 0.36
    d_y = 0.22

    objs.append(
        make_box_obj(
            "stack_base",
            [x_stack - w_x * 0.5 - 0.04, y_stack - d_y * 0.5 - 0.05, 0.02],
            [x_stack + w_x * 0.5 + 0.04, y_stack + d_y * 0.5 + 0.05, 0.07],
            FRAME_BLACK,
            bevel=0.004,
        )
    )
    add_foot_pad(objs, "stack_fl", x_stack - w_x * 0.44, y_stack - d_y * 0.48, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_bl", x_stack - w_x * 0.44, y_stack + d_y * 0.48, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_fr", x_stack + w_x * 0.44, y_stack - d_y * 0.48, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_br", x_stack + w_x * 0.44, y_stack + d_y * 0.48, w=0.08, d=0.10)

    objs.append(
        make_box_obj(
            "stack_top_cap",
            [x_stack - w_x * 0.5 - 0.045, y_stack - d_y * 0.5 - 0.045, tower_h - 0.06],
            [x_stack + w_x * 0.5 + 0.045, y_stack + d_y * 0.5 + 0.045, tower_h],
            FRAME_BLACK,
            bevel=0.005,
        )
    )
    for s, tag in ((-1, "l"), (1, "r")):
        cx = x_stack + s * (w_x * 0.5 + 0.015)
        objs.append(make_tube_obj(f"stack_col_{tag}", [cx, y_stack, 0.05], [cx, y_stack, tower_h - 0.04], 0.054, FRAME_BLACK))

    shroud_y = y_stack - pin_side_y * (d_y * 0.5 + 0.025)
    objs.append(
        make_box_obj(
            "stack_shroud_back",
            [x_stack - w_x * 0.5 - 0.01, shroud_y - 0.008, 0.08],
            [x_stack + w_x * 0.5 + 0.01, shroud_y + 0.008, tower_h - 0.07],
            FRAME_DARK,
            bevel=0.002,
        )
    )
    sx_outer = x_stack + out_sign * (w_x * 0.5 + 0.036)
    objs.append(
        make_box_obj(
            "stack_shroud_outer",
            [sx_outer - 0.007, y_stack - d_y * 0.5, 0.08],
            [sx_outer + 0.007, y_stack + d_y * 0.5, tower_h - 0.07],
            FRAME_DARK,
            bevel=0.002,
        )
    )

    for s, tag in ((-1, "l"), (1, "r")):
        gx = x_stack + s * 0.115
        objs.append(make_rod_obj(f"guide_rod_{tag}", [gx, y_stack, 0.07], [gx, y_stack, tower_h - 0.06], 0.012, CHROME))

    n_total = 18
    n_selected = 8
    pitch = 0.048
    thick = 0.041
    pw = 0.30
    pd = 0.165
    bottom_z = 0.14
    top_plate_z0 = bottom_z + (n_total - 1) * pitch  # 0.956 m

    for i in range(n_total):
        zc = top_plate_z0 - i * pitch
        if i < n_selected:
            pos_seq = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), zc + lift_seq])
            objs.append(
                make_box_obj(
                    f"selected_plate_{i}",
                    [-pw * 0.5, -pd * 0.5, -thick * 0.5],
                    [pw * 0.5, pd * 0.5, thick * 0.5],
                    STACK_IRON,
                    bevel=0.003,
                    mats=_track_mats(pos_seq),
                )
            )
        else:
            r_idx = i - n_selected
            objs.append(
                make_box_obj(
                    f"rest_plate_{r_idx}",
                    [x_stack - pw * 0.5, y_stack - pd * 0.5, zc - thick * 0.5],
                    [x_stack + pw * 0.5, y_stack + pd * 0.5, zc + thick * 0.5],
                    STACK_IRON,
                    bevel=0.003,
                )
            )

    pin_z0 = top_plate_z0 - (n_selected - 1) * pitch
    pin_y0 = y_stack + pin_side_y * (pd * 0.5)
    pin_pos = np.column_stack([np.full(n, x_stack), np.full(n, pin_y0), pin_z0 + lift_seq])
    shaft_prof = [(0.006, -0.045), (0.006, 0.045)]
    knob_prof = [(0.017, 0.038), (0.017, 0.068)] if pin_side_y > 0 else [(0.017, -0.068), (0.017, -0.038)]
    objs.append(make_cyl_obj("selector_pin", shaft_prof, [0, 0, 0], CHROME, axis=1, sides=16, mats=_track_mats(pin_pos)))
    objs.append(make_cyl_obj("selector_pin_knob", knob_prof, [0, 0, 0], PIN_RED, axis=1, sides=16, mats=_track_mats(pin_pos)))

    rod_bot = pin_z0 - 0.04
    rod_top = top_plate_z0 + 0.09
    rod_len = rod_top - rod_bot
    rod_mid = 0.5 * (rod_bot + rod_top)
    rod_pos = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), rod_mid + lift_seq])
    objs.append(
        make_cyl_obj(
            "selector_rod",
            [(0.012, -rod_len * 0.5), (0.012, rod_len * 0.5)],
            [0, 0, 0],
            CHROME,
            axis=2,
            sides=16,
            mats=_track_mats(rod_pos),
        )
    )
    return rod_top


# =============================================================================
# 1. HACK SQUAT (Hammer Strength Linear Hack Squat)
# =============================================================================
def build_hack_squat(clip):
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    back_track = _resample_track(_world_centers((by_name.get("back.004") or by_name["back_pad"])), n)
    delta_seq = back_track - back_track[0]  # (N, 3): (0, +0.245, +0.292)

    objs = []

    # 1. Heavy matte-black H floor base with rubber feet
    for s, tag in ((-1, "l"), (1, "r")):
        bx = s * 0.50
        objs.append(make_tube_obj(f"base_rail_{tag}", [bx, -1.42, 0.055], [bx, 0.92, 0.055], 0.076, FRAME_BLACK, depth=0.076))
        add_foot_pad(objs, f"f_{tag}", bx, -1.40, w=0.13, d=0.15)
        add_foot_pad(objs, f"r_{tag}", bx, 0.90, w=0.13, d=0.15)
    objs.append(make_tube_obj("base_cross_front", [-0.50, -1.34, 0.055], [0.50, -1.34, 0.055], 0.072, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_mid", [-0.50, -0.68, 0.055], [0.50, -0.68, 0.055], 0.068, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_rear", [-0.50, 0.86, 0.055], [0.50, 0.86, 0.055], 0.072, FRAME_BLACK))

    # 2. Rear A-frame uprights + spare plate storage horns (Hammer Strength style)
    for s, tag in ((-1, "l"), (1, "r")):
        # Rear upright leans slightly forward from base (x=±0.50, y=0.86) to rail top (x=±0.38, y=0.68, z=1.90)
        p_bot = np.array([s * 0.50, 0.86, 0.055])
        p_top = np.array([s * 0.38, 0.68, 1.90])
        objs.append(make_tube_obj(f"rear_post_{tag}", p_bot, p_top, 0.074, FRAME_BLACK, depth=0.074))
        # Mid horizontal tie from rear post to inclined rail beam
        objs.append(make_tube_obj(f"rear_brace_{tag}", [s * 0.43, 0.75, 1.18], [s * 0.38, 0.14, 1.24], 0.056, FRAME_BLACK))
        # 2 pairs of spare plate storage horns on rear uprights
        for idx, frac in enumerate((0.28, 0.56)):
            pt = p_bot + frac * (p_top - p_bot)
            add_storage_horn(objs, f"{tag}_{idx}", pt[0] + s * 0.03, s, pt[1], pt[2], plate_r=0.20 if idx == 0 else 0.165)

    objs.append(make_tube_obj("top_cross", [-0.38, 0.68, 1.88], [0.38, 0.68, 1.88], 0.068, FRAME_BLACK))

    # 3. Inclined 50-deg main rail beams + twin chrome linear guide rods
    rail_p0_y, rail_p0_z = -0.68, 0.30
    rail_p1_y, rail_p1_z = 0.68, 1.92
    for s, tag in ((-1, "l"), (1, "r")):
        rx = s * 0.36
        # Heavy black structural rail beam underneath the chrome rod
        objs.append(make_tube_obj(f"rail_beam_{tag}", [rx, rail_p0_y, rail_p0_z - 0.06], [rx, rail_p1_y, rail_p1_z - 0.06], 0.074, FRAME_BLACK, depth=0.088))
        # Front vertical pedestal connecting lower rail to base
        objs.append(make_tube_obj(f"rail_front_post_{tag}", [s * 0.50, -0.68, 0.055], [rx, rail_p0_y, rail_p0_z - 0.05], 0.068, FRAME_BLACK))
        # Twin chrome cylindrical linear guide rails
        objs.append(make_rod_obj(f"guide_rail_{tag}", [rx, rail_p0_y + 0.02, rail_p0_z + 0.03], [rx, rail_p1_y - 0.02, rail_p1_z + 0.03], 0.022, CHROME, sides=20))
        # Top and bottom rail end-caps / rubber bumper stops
        for end_tag, py, pz in (("bot", rail_p0_y + 0.02, rail_p0_z + 0.03), ("top", rail_p1_y - 0.02, rail_p1_z + 0.03)):
            objs.append(make_box_obj(f"rail_cap_{tag}_{end_tag}", [rx - 0.042, py - 0.04, pz - 0.04], [rx + 0.042, py + 0.04, pz + 0.04], FRAME_DARK, bevel=0.005))
        # Lower rubber sled bumper stop
        objs.append(make_box_obj(f"safety_stop_{tag}", [rx - 0.044, -0.49, 0.44], [rx + 0.044, -0.41, 0.54], RUBBER, bevel=0.006))

    # 4. Fixed heavy angled footplate + gusseted black steel supports (exact existing contact plane)
    # Footplate plane: normal along (0, +0.643, +0.766) -> pitch = +40 deg around X
    fp_rot = Rotation.from_euler("x", np.radians(-40.5)).as_matrix()
    fp_center = np.array([0.0, -1.100, 0.549])
    objs.append(make_oriented_box("foot_plate", fp_center, [0.82, 0.78, 0.042], fp_rot, FRAME_BLACK, bevel=0.006))
    objs.append(make_oriented_box("foot_plate_tread", fp_center + np.array([0.0, 0.014, 0.017]), [0.76, 0.72, 0.012], fp_rot, FOOT_TREAD, bevel=0.003))
    # Anti-slip horizontal tread ribs across footplate
    for k in range(-4, 5):
        off_local = np.array([0.0, k * 0.075, 0.024])
        p_rib = fp_center + fp_rot @ off_local
        objs.append(make_oriented_box(f"foot_tread_rib_{k+4}", p_rib, [0.72, 0.014, 0.006], fp_rot, FRAME_DARK, bevel=0.001))
    # Heavy Hammer-Strength black twin angled supports under footplate
    for s, tag in ((-1, "l"), (1, "r")):
        fx = s * 0.32
        objs.append(make_tube_obj(f"foot_support_front_{tag}", [fx, -1.34, 0.055], [fx, -1.28, 0.65], 0.070, FRAME_BLACK, depth=0.076))
        objs.append(make_tube_obj(f"foot_support_rear_{tag}", [fx, -0.84, 0.055], [fx, -0.92, 0.38], 0.066, FRAME_BLACK, depth=0.072))
        objs.append(make_tube_obj(f"foot_support_tie_{tag}", [fx, -1.32, 0.28], [fx, -0.86, 0.28], 0.052, FRAME_BLACK))
        objs.append(make_tube_obj(f"foot_base_link_{tag}", [s * 0.50, -0.92, 0.055], [fx, -0.92, 0.055], 0.058, FRAME_BLACK))

    # 5. Moving sled carriage (all 25 frames, translating by exact delta_seq)
    sled_rot = Rotation.from_euler("x", np.radians(50.0)).as_matrix()  # local Y along rail up, local Z outward-forward
    moving = []

    # Linear bearing housings wrapping the chrome rails
    for s, tag in ((-1, "l"), (1, "r")):
        rx = s * 0.36
        moving.append(make_oriented_box(f"bearing_{tag}", [rx, -0.15, 0.99], [0.095, 0.56, 0.095], sled_rot, FRAME_DARK, bevel=0.008))
    # Main sled crossbeams + back spine
    moving.append(make_tube_obj("sled_cross_mid", [-0.42, -0.10, 1.02], [0.42, -0.10, 1.02], 0.070, FRAME_BLACK))
    moving.append(make_tube_obj("sled_cross_top", [-0.36, 0.07, 1.22], [0.36, 0.07, 1.22], 0.064, FRAME_BLACK))
    moving.append(make_tube_obj("sled_cross_bot", [-0.36, -0.28, 0.80], [0.36, -0.28, 0.80], 0.060, FRAME_BLACK))
    moving.append(make_oriented_box("sled_back_plate", [0.0, -0.15, 0.99], [0.44, 0.86, 0.032], sled_rot, FRAME_DARK, bevel=0.005))

    # Contoured black back pad + upper headrest pad (exact existing back.004 position)
    moving.append(make_oriented_box("back_pad", [0.0, -0.215, 0.975], [0.46, 0.66, 0.078], sled_rot, PAD_COLOR, bevel=0.016))
    moving.append(make_oriented_box("head_pad", [0.0, 0.028, 1.265], [0.24, 0.19, 0.082], sled_rot, PAD_COLOR, bevel=0.016))

    # Twin sculpted shoulder pads + stout brackets + upper grip handles locked to hand track
    for s, tag in ((-1, "l"), (1, "r")):
        sx = s * 0.170
        moving.append(make_tube_obj(f"shoulder_bracket_{tag}", [sx, -0.02, 1.29], [sx, -0.23, 1.32], 0.050, FRAME_BLACK))
        moving.append(make_oriented_box(f"shoulder_pad_{tag}", [sx, -0.210, 1.275], [0.125, 0.25, 0.115], sled_rot, PAD_COLOR, bevel=0.018))
        # Upper grip handle assembly (exact existing handle.001/.002 center: x=±0.34, y=-0.369, z=1.500)
        hx = s * 0.340
        moving.append(make_tube_obj(f"handle_mount_{tag}", [s * 0.21, -0.15, 1.34], [hx, -0.26, 1.42], 0.036, FRAME_BLACK))
        moving.append(make_rod_obj(f"handle_grip_{tag}", [hx, -0.255, 1.416], [hx, -0.483, 1.584], 0.019, RUBBER, sides=18))
        # Side safety lockout release lever
        moving.append(make_tube_obj(f"safety_release_{tag}", [s * 0.40, -0.14, 1.05], [s * 0.40, -0.34, 1.15], 0.026, STEEL))
        moving.append(make_rod_obj(f"safety_knob_{tag}", [s * 0.40, -0.34, 1.15], [s * 0.44, -0.34, 1.15], 0.016, PIN_RED, sides=14))
        # Outward chrome plate loading horn + 20kg loaded_plate + collar
        add_loading_horn_set(moving, s, s * 0.42, -0.10, 1.02, "" if s > 0 else ".001", horn_len=0.36, n_plates=1)

    for part in moving:
        objs.append(translate_obj(part, delta_seq))

    return objs


# =============================================================================
# 2. LEG PRESS 45 (DRAX / Gym80 45-deg Plate-Loaded Linear Leg Press)
#    Shared by leg_press and single_leg_press
# =============================================================================
def build_leg_press_45(clip):
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    fp_track = _resample_track(_world_centers(by_name["footplate"]), n)
    delta_seq = fp_track - fp_track[0]  # (N, 3): (0, -0.283, +0.283)

    objs = []

    # 1. Heavy matte-black base frame + central seat spine + rubber feet
    for s, tag in ((-1, "l"), (1, "r")):
        bx = s * 0.56
        objs.append(make_tube_obj(f"base_side_{tag}", [bx, -1.16, 0.055], [bx, 0.84, 0.055], 0.076, FRAME_BLACK, depth=0.076))
        add_foot_pad(objs, f"f_{tag}", bx, -1.14, w=0.13, d=0.15)
        add_foot_pad(objs, f"r_{tag}", bx, 0.82, w=0.13, d=0.15)
    objs.append(make_tube_obj("base_cross_front", [-0.56, -1.10, 0.055], [0.56, -1.10, 0.055], 0.074, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_mid", [-0.56, 0.16, 0.055], [0.56, 0.16, 0.055], 0.070, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_rear", [-0.56, 0.78, 0.055], [0.56, 0.78, 0.055], 0.074, FRAME_BLACK))
    objs.append(make_tube_obj("seat_spine", [0.0, 0.16, 0.055], [0.0, 0.96, 0.055], 0.074, FRAME_BLACK))
    add_foot_pad(objs, "spine_rear", 0.0, 0.94, w=0.13, d=0.13)

    # 2. Heavy vertical rear tower columns + crossbars + 4 spare-plate storage horns
    for s, tag in ((-1, "l"), (1, "r")):
        tx = s * 0.46
        objs.append(make_tube_obj(f"rear_tower_{tag}", [tx, -1.10, 0.055], [tx, -1.10, 1.66], 0.078, FRAME_BLACK, depth=0.078))
        objs.append(make_tube_obj(f"tower_gusset_{tag}", [s * 0.56, -0.45, 0.055], [tx, -1.10, 1.10], 0.064, FRAME_BLACK))
        add_storage_horn(objs, f"{tag}_low", tx + s * 0.04, s, -1.10, 0.44, plate_r=0.205)
        add_storage_horn(objs, f"{tag}_hi", tx + s * 0.04, s, -1.10, 0.96, plate_r=0.165)
    objs.append(make_tube_obj("tower_cross_top", [-0.46, -1.10, 1.60], [0.46, -1.10, 1.60], 0.070, FRAME_BLACK))
    objs.append(make_tube_obj("tower_cross_mid", [-0.46, -1.10, 0.92], [0.46, -1.10, 0.92], 0.062, FRAME_BLACK))

    # 3. Heavy 45-deg inclined rail beams + twin chrome linear guide rods + bumper stops
    for s, tag in ((-1, "l"), (1, "r")):
        rx = s * 0.450
        # Main inclined box beam just outboard/under the chrome guide rod
        objs.append(make_tube_obj(f"rail_beam_{tag}", [s * 0.54, 0.24, 0.14], [s * 0.54, -1.10, 1.48], 0.072, FRAME_BLACK, depth=0.082))
        objs.append(make_tube_obj(f"rail_front_foot_{tag}", [s * 0.56, 0.24, 0.055], [s * 0.54, 0.24, 0.18], 0.070, FRAME_BLACK))
        # Twin chrome cylindrical linear guide rails (exact existing rail axis)
        objs.append(make_rod_obj(f"guide_rail_{tag}", [rx, 0.30, 0.21], [rx, -1.08, 1.59], 0.024, CHROME, sides=20))
        # Lower & upper rail bearing blocks / rubber stops
        objs.append(make_box_obj(f"rail_stop_{tag}", [rx - 0.05, 0.11, 0.30], [rx + 0.05, 0.21, 0.42], RUBBER, bevel=0.006))
        objs.append(make_box_obj(f"rail_top_cap_{tag}", [rx - 0.05, -1.12, 1.55], [rx + 0.05, -1.04, 1.65], FRAME_DARK, bevel=0.005))
        # Clean matte-black pivoting safety catch levers on the side rails
        objs.append(make_tube_obj(f"safety_post_{tag}", [s * 0.54, 0.08, 0.06], [s * 0.54, 0.08, 0.32], 0.044, FRAME_DARK))
        objs.append(make_tube_obj(f"safety_catch_{tag}", [s * 0.53, 0.08, 0.30], [s * 0.53, -0.10, 0.46], 0.036, STEEL))
        objs.append(make_rod_obj(f"safety_handle_{tag}", [s * 0.53, 0.08, 0.36], [s * 0.60, 0.08, 0.36], 0.015, CHROME, sides=16))
        objs.append(make_rod_obj(f"safety_grip_{tag}", [s * 0.60, 0.08, 0.36], [s * 0.60, -0.06, 0.36], 0.018, RUBBER, sides=16))

    # 4. Contoured seat, wider reclining backrest with ladder-notch support, and side seat grip handles
    objs.append(make_tube_obj("seat_post", [0.0, 0.432, 0.055], [0.0, 0.432, 0.225], 0.062, FRAME_BLACK))
    objs.append(make_box_obj("seat_plate", [-0.18, 0.29, 0.205], [0.18, 0.57, 0.228], FRAME_DARK, bevel=0.003))
    objs.append(make_box_obj("seat_pad", [-0.20, 0.28, 0.222], [0.20, 0.58, 0.298], PAD_COLOR, bevel=0.016))

    # Reclining backrest pad (exact existing plane: y=+0.56..+1.02, z=+0.29..+0.91 -> ~53 deg from horiz)
    back_rot = Rotation.from_euler("x", np.radians(40.5)).as_matrix()
    objs.append(make_oriented_box("back_pad", [0.0, 0.792, 0.601], [0.40, 0.76, 0.072], back_rot, PAD_COLOR, bevel=0.016))
    objs.append(make_oriented_box("back_plate", [0.0, 0.822, 0.575], [0.34, 0.70, 0.024], back_rot, FRAME_DARK, bevel=0.004))
    # Backrest angle-adjustment ladder bracket & pivot hinge
    objs.append(make_tube_obj("back_hinge", [-0.12, 0.58, 0.24], [0.12, 0.58, 0.24], 0.042, FRAME_DARK))
    objs.append(make_tube_obj("back_ladder_strut", [0.0, 0.90, 0.06], [0.0, 0.86, 0.52], 0.058, FRAME_BLACK))
    objs.append(make_box_obj("back_adjust_rack", [-0.024, 0.82, 0.30], [0.024, 0.93, 0.56], CHROME, bevel=0.003))
    objs.append(make_cyl_obj("back_adjust_pin", [(0.016, -0.05), (0.016, 0.05)], [0.0, 0.88, 0.42], PIN_RED, axis=0, sides=16))

    # Twin side seat grip handles (exact existing hand coords: x=±0.297, y=+0.243..+0.468, z=+0.315)
    for s, tag in ((-1, "l"), (1, "r")):
        gx = s * 0.297
        objs.append(make_tube_obj(f"grip_mount_{tag}", [0.0, 0.46, 0.21], [gx, 0.46, 0.315], 0.036, FRAME_BLACK))
        objs.append(make_rod_obj(f"seat_grip_{tag}", [gx, 0.468, 0.315], [gx, 0.243, 0.315], 0.019, RUBBER, sides=18))

    # 5. Moving 45-deg sled carriage (all 25 frames, translating by exact delta_seq)
    sled_rot = Rotation.from_euler("x", np.radians(45.0)).as_matrix()
    moving = []
    for s, tag in ((-1, "l"), (1, "r")):
        rx = s * 0.450
        moving.append(make_oriented_box(f"rail_sleeve_{tag}", [rx, -0.180, 0.693], [0.092, 0.42, 0.092], sled_rot, FRAME_DARK, bevel=0.008))
    # Heavy sled structural crossbeam & A-frame backing behind footplate
    moving.append(make_tube_obj("sled_cross_main", [-0.50, -0.18, 0.69], [0.50, -0.18, 0.69], 0.074, FRAME_BLACK))
    moving.append(make_tube_obj("sled_cross_top", [-0.40, -0.35, 0.89], [0.40, -0.35, 0.89], 0.060, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        moving.append(make_tube_obj(f"sled_brace_{tag}", [s * 0.42, -0.18, 0.69], [s * 0.34, -0.34, 0.88], 0.056, FRAME_BLACK))
    # Wide textured dark footplate facing the user's soles (normal along (0, +0.707, -0.707), contact face at n45=-0.600)
    fp_rot = Rotation.from_euler("x", np.radians(-45.0)).as_matrix()
    fp_c = np.array([0.0, -0.151, 0.754])
    moving.append(make_oriented_box("footplate", fp_c, [0.80, 0.060, 0.62], fp_rot, FRAME_BLACK, bevel=0.008))
    moving.append(make_oriented_box("foot_surface", fp_c + fp_rot @ np.array([0.0, 0.030, 0.0]), [0.74, 0.014, 0.56], fp_rot, FOOT_TREAD, bevel=0.003))
    for k in range(-3, 4):
        p_rib = fp_c + fp_rot @ np.array([0.0, 0.037, k * 0.075])
        moving.append(make_oriented_box(f"foot_rib_{k+3}", p_rib, [0.70, 0.006, 0.012], fp_rot, FRAME_DARK, bevel=0.001))
    # Top grab handle bar above footplate (DRAX/Bolt detail)
    bar_c = fp_c + fp_rot @ np.array([0.0, 0.0, 0.37])
    stem_bot = fp_c + fp_rot @ np.array([0.0, 0.0, 0.30])
    moving.append(make_tube_obj("footplate_top_bar", [-0.26, bar_c[1], bar_c[2]], [0.26, bar_c[1], bar_c[2]], 0.030, CHROME))
    for s, tag in ((-1, "l"), (1, "r")):
        moving.append(make_tube_obj(f"footplate_bar_stem_{tag}", [s * 0.24, stem_bot[1], stem_bot[2]], [s * 0.24, bar_c[1], bar_c[2]], 0.028, FRAME_DARK))

    # Twin outward chrome plate loading horns + 20kg loaded_plate + collar
    for s in (-1, 1):
        add_loading_horn_set(moving, s, s * 0.49, -0.180, 0.693, "" if s > 0 else ".001", horn_len=0.38, n_plates=1)

    for part in moving:
        objs.append(translate_obj(part, delta_seq))

    return objs


# =============================================================================
# 3. LEG PRESS HORIZONTAL (Atlantis C403 / Life Fitness Pro1 Pin-Loaded)
# =============================================================================
def build_leg_press_horizontal(clip):
    n = len(clip["acts"])  # 25
    by_name = {o["name"]: o for o in clip["objects"]}
    fp_raw = _world_centers((by_name.get("foot_plate.004") or by_name["foot_plate"]))
    fp_track = _resample_track(fp_raw, n)
    delta_seq = fp_track - fp_track[0]  # (N, 3): (0, -0.205, 0)
    lift_seq = np.maximum(0.0, -delta_seq[:, 1])  # 0.0 -> 0.205 m

    objs = []

    # 1. Low matte-black base frame + rubber feet + side tie to weight stack
    x_stack = -0.76
    y_stack = 0.64
    for s, tag in ((-1, "l"), (1, "r")):
        bx = s * 0.42
        objs.append(make_tube_obj(f"base_rail_{tag}", [bx, -1.16, 0.055], [bx, 0.88, 0.055], 0.070, FRAME_BLACK))
        add_foot_pad(objs, f"f_{tag}", bx, -1.14, w=0.12, d=0.14)
        add_foot_pad(objs, f"r_{tag}", bx, 0.86, w=0.12, d=0.14)
    objs.append(make_tube_obj("base_cross_front", [-0.42, -1.12, 0.055], [0.42, -1.12, 0.055], 0.068, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_mid", [-0.42, -0.24, 0.055], [0.42, -0.24, 0.055], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_rear", [x_stack, 0.84, 0.055], [0.42, 0.84, 0.055], 0.068, FRAME_BLACK))
    objs.append(make_tube_obj("base_stack_tie", [x_stack, y_stack, 0.055], [-0.42, y_stack, 0.055], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_spine", [0.0, -1.12, 0.055], [0.0, 0.84, 0.055], 0.064, FRAME_BLACK))

    # 2. Horizontal twin chrome linear guide rails + front & rear pedestals
    for s, tag in ((-1, "l"), (1, "r")):
        rx = s * 0.32
        objs.append(make_tube_obj(f"rail_post_f_{tag}", [rx, -1.12, 0.055], [rx, -1.12, 0.34], 0.066, FRAME_BLACK))
        objs.append(make_tube_obj(f"rail_post_r_{tag}", [rx, -0.24, 0.055], [rx, -0.24, 0.34], 0.066, FRAME_BLACK))
        objs.append(make_rod_obj(f"guide_rail_{tag}", [rx, -1.12, 0.30], [rx, -0.24, 0.30], 0.022, CHROME, sides=20))
        objs.append(make_box_obj(f"rail_stop_f_{tag}", [rx - 0.04, -1.15, 0.25], [rx + 0.04, -1.09, 0.35], RUBBER, bevel=0.004))
    objs.append(make_tube_obj("rail_cross_f", [-0.36, -1.12, 0.24], [0.36, -1.12, 0.24], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("rail_cross_r", [-0.36, -0.24, 0.24], [0.36, -0.24, 0.24], 0.056, FRAME_BLACK))

    # 3. Fixed seat pad, reclining backrest pad & frame, and twin side grip handles
    objs.append(make_tube_obj("seat_post", [0.0, 0.17, 0.055], [0.0, 0.17, 0.24], 0.066, FRAME_BLACK))
    objs.append(make_box_obj("seat_frame", [-0.22, 0.035, 0.22], [0.22, 0.33, 0.248], FRAME_DARK, bevel=0.004))
    objs.append(make_box_obj("seat_pad", [-0.24, 0.020, 0.242], [0.24, 0.35, 0.340], PAD_COLOR, bevel=0.016))

    # Reclining backrest (~50 deg from horiz), torso-width (280 mm) and stepped 12 mm back along normal
    # so the scapulae rest flush while hanging upper arms clear the pad sides cleanly.
    back_rot = Rotation.from_euler("x", np.radians(50.0)).as_matrix()
    back_n = back_rot @ np.array([0.0, 0.0, 1.0])
    back_shift = -0.012 * back_n
    objs.append(make_oriented_box("back_pad", np.array([0.0, 0.470, 0.700]) + back_shift, [0.28, 0.80, 0.082], back_rot, PAD_COLOR, bevel=0.016))
    objs.append(make_oriented_box("back_plate", np.array([0.0, 0.505, 0.672]) + back_shift, [0.24, 0.74, 0.026], back_rot, FRAME_DARK, bevel=0.004))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"back_post_{tag}", [s * 0.105, 0.33, 0.22], np.array([s * 0.105, 0.72, 0.94]) + back_shift, 0.052, FRAME_BLACK))
        objs.append(make_tube_obj(f"back_rear_strut_{tag}", [s * 0.105, 0.84, 0.055], np.array([s * 0.105, 0.64, 0.78]) + back_shift, 0.054, FRAME_BLACK))

    # Side grip handles locked to exact hand positions (x=±0.315, y=+0.072, z=+0.47..+0.75)
    for s, tag in ((-1, "l"), (1, "r")):
        gx = s * 0.315
        objs.append(make_tube_obj(f"handle_stem_{tag}", [s * 0.42, 0.12, 0.055], [gx, 0.12, 0.48], 0.040, FRAME_BLACK))
        objs.append(make_rod_obj(f"handle_grip_{tag}", [gx, 0.13, 0.48], [gx, 0.02, 0.74], 0.020, RUBBER, sides=18))

    # 4. Side open weight-stack tower (18 plates, top 8 rising +0.205m) + clean pulley/cable routing
    rod_top_z0 = add_weight_stack_tower(objs, x_stack, y_stack, lift_seq, tower_h=1.94, pin_side_y=-1.0, out_sign=-1.0)

    p_front_pulley = np.array([0.0, -0.26, 0.16])
    p_turn_pulley = np.array([0.0, y_stack, 0.16])
    p_stack_low = np.array([x_stack, y_stack, 0.16])
    p_stack_top = np.array([x_stack, y_stack, 1.86])
    add_pulley(objs, "pulley_mid", p_front_pulley, radius=0.050, axis=0)
    add_pulley(objs, "pulley_turn", p_turn_pulley, radius=0.050, axis=2)
    add_pulley(objs, "pulley_stack_low", p_stack_low, radius=0.052, axis=1)
    add_pulley(objs, "pulley_stack_top", p_stack_top, radius=0.052, axis=1)

    lug_seq = np.column_stack([np.zeros(n), -0.78 + delta_seq[:, 1], np.full(n, 0.16)])
    rod_top_seq = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), rod_top_z0 + lift_seq])
    objs.append(make_dynamic_rod_obj("cable_sled_run", lug_seq, np.repeat(p_front_pulley[None, :], n, axis=0), 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_base_mid", p_front_pulley, p_turn_pulley, 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_base_side", p_turn_pulley, p_stack_low, 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_tower_rise", p_stack_low, p_stack_top, 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(p_stack_top[None, :], n, axis=0), rod_top_seq, 0.0055, RUBBER))

    # 5. Moving horizontal footplate sled (25 frames, tilted +10 deg away at top to match sole & Matrix GO-S70)
    moving = []
    fp_rot = Rotation.from_euler("x", np.radians(10.0)).as_matrix()
    fp_c = np.array([0.0, -0.710, 0.660])
    for s, tag in ((-1, "l"), (1, "r")):
        rx = s * 0.32
        rib_bot = fp_c + fp_rot @ np.array([s * 0.24, -0.048, -0.24])
        rib_top = fp_c + fp_rot @ np.array([s * 0.24, -0.048, 0.24])
        moving.append(make_box_obj(f"rail_sleeve_{tag}", [rx - 0.052, -0.92, 0.24], [rx + 0.052, -0.72, 0.36], FRAME_DARK, bevel=0.006))
        moving.append(make_tube_obj(f"plate_arm_{tag}", [rx, -0.82, 0.30], rib_bot, 0.054, FRAME_BLACK))
        moving.append(make_tube_obj(f"plate_rib_back_{tag}", rib_bot, rib_top, 0.048, FRAME_DARK))
    moving.append(make_tube_obj("carriage_cross", [-0.36, -0.82, 0.30], [0.36, -0.82, 0.30], 0.062, FRAME_BLACK))
    moving.append(make_tube_obj("cable_clevis_drop", [0.0, -0.80, 0.30], [0.0, -0.78, 0.16], 0.040, FRAME_DARK))
    # Contoured matte-black footplate with subtle anti-slip tread ribs
    moving.append(make_oriented_box("foot_plate", fp_c, [0.58, 0.056, 0.58], fp_rot, FRAME_BLACK, bevel=0.008))
    moving.append(make_oriented_box("foot_tread", fp_c + fp_rot @ np.array([0.0, 0.032, 0.0]), [0.52, 0.012, 0.52], fp_rot, FOOT_TREAD, bevel=0.003))
    for k in range(-3, 4):
        p_rib = fp_c + fp_rot @ np.array([0.0, 0.039, k * 0.068])
        moving.append(make_oriented_box(f"foot_rib_{k+3}", p_rib, [0.48, 0.003, 0.012], fp_rot, FRAME_DARK, bevel=0.0008))

    for part in moving:
        objs.append(translate_obj(part, delta_seq))

    return objs


# =============================================================================
# 4. SEATED CALF RAISE (Hammer Strength Plate-Loaded Seated Calf Raise)
# =============================================================================
def build_seated_calf(clip):
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    pivot = np.array([0.0, 0.680, 0.390], dtype=float)
    # Extract exact angular sweep around pivot X from existing knee pad trajectory
    knee_track = _resample_track(_world_centers((by_name.get("knee") or by_name["knee_pad_l"])), n)
    raw_ang = np.unwrap(np.arctan2(knee_track[:, 2] - pivot[2], knee_track[:, 1] - pivot[1]))
    angles = raw_ang - raw_ang[0]  # negative rad (~ -8 deg, raising the -Y end!)
    rots = Rotation.from_euler("x", angles)

    objs = []

    # 1. Heavy Hammer-Strength matte-black floor base frame + rubber feet
    for s, tag in ((-1, "l"), (1, "r")):
        bx = s * 0.38
        objs.append(make_tube_obj(f"base_side_{tag}", [bx, -0.68, 0.055], [bx, 0.72, 0.055], 0.066, FRAME_BLACK))
        add_foot_pad(objs, f"f_{tag}", bx, -0.66, w=0.11, d=0.13)
        add_foot_pad(objs, f"r_{tag}", bx, 0.70, w=0.11, d=0.13)
    objs.append(make_tube_obj("base_front_tie", [-0.38, -0.62, 0.055], [0.38, -0.62, 0.055], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_mid_tie", [-0.38, 0.38, 0.055], [0.38, 0.38, 0.055], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("base_rear_tie", [-0.38, 0.68, 0.055], [0.38, 0.68, 0.055], 0.066, FRAME_BLACK))
    objs.append(make_tube_obj("base_center_tie", [0.0, -0.62, 0.055], [0.0, 0.68, 0.055], 0.056, FRAME_BLACK))

    # 2. Fixed compact horizontal non-slip toe block under balls of feet (open behind y=-0.330 so heels/arches drop freely, matching PL-CALF)
    objs.append(make_tube_obj("foot_block_tie", [-0.38, -0.39, 0.055], [0.38, -0.39, 0.055], 0.054, FRAME_BLACK))
    objs.append(make_tube_obj("foot_block_post_l", [-0.22, -0.39, 0.055], [-0.22, -0.39, 0.205], 0.054, FRAME_BLACK))
    objs.append(make_tube_obj("foot_block_post_r", [0.22, -0.39, 0.055], [0.22, -0.39, 0.205], 0.054, FRAME_BLACK))
    objs.append(make_box_obj("foot_block", [-0.26, -0.450, 0.200], [0.26, -0.330, 0.248], FRAME_BLACK, bevel=0.006))
    objs.append(make_box_obj("foot_block_tread", [-0.25, -0.445, 0.247], [0.25, -0.332, 0.257], FOOT_TREAD, bevel=0.002))

    # 3. Fixed seat assembly + sturdy side grip handles locked to hand positions (x=±0.30, y=+0.02..+0.40, z=+0.80)
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"seat_leg_{tag}", [s * 0.24, 0.38, 0.055], [s * 0.24, 0.38, 0.47], 0.054, FRAME_BLACK))
        objs.append(make_tube_obj(f"grip_upright_{tag}", [s * 0.38, 0.38, 0.055], [s * 0.30, 0.38, 0.80], 0.044, FRAME_BLACK))
        objs.append(make_rod_obj(f"grip_{tag}", [s * 0.300, 0.400, 0.800], [s * 0.300, 0.020, 0.800], 0.019, RUBBER, sides=18))
        objs.append(make_cyl_obj(f"grip_cap_{tag}", [(0.021, -0.012), (0.021, 0.012)], [s * 0.300, 0.016, 0.800], CHROME, axis=1, sides=16))
    objs.append(make_box_obj("seat_plate", [-0.26, 0.20, 0.448], [0.26, 0.54, 0.470], FRAME_DARK, bevel=0.004))
    objs.append(make_box_obj("seat_pad", [-0.19, 0.17, 0.468], [0.19, 0.57, 0.556], PAD_COLOR, bevel=0.016))

    # 4. Rear pivot stanchion & pillow-block bearing housing at (0, +0.680, +0.390)
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"pivot_upright_{tag}", [s * 0.11, 0.680, 0.055], [s * 0.11, 0.680, 0.41], 0.054, FRAME_BLACK))
        objs.append(make_box_obj(f"pivot_bearing_{tag}", [s * 0.11 - 0.026, 0.635, 0.345], [s * 0.11 + 0.026, 0.725, 0.435], FRAME_DARK, bevel=0.006))
    objs.append(make_cyl_obj("pivot_axle", [(0.022, -0.15), (0.022, 0.15)], pivot, CHROME, axis=0, sides=20))
    # Front lever rest bumper on base frame
    objs.append(make_tube_obj("lever_rest_post", [0.0, -0.52, 0.055], [0.0, -0.52, 0.31], 0.056, FRAME_BLACK))
    objs.append(make_box_obj("lever_rest_bumper", [-0.045, -0.56, 0.31], [0.045, -0.48, 0.35], RUBBER, bevel=0.005))

    # 5. Moving lever assembly rotating cleanly about rear pivot (0, +0.680, +0.390)
    moving = []
    # Main horizontal lever beam + pivot hub
    moving.append(make_cyl_obj("lever_hub", [(0.042, -0.068), (0.042, 0.068)], pivot, FRAME_DARK, axis=0, sides=20))
    moving.append(make_tube_obj("lever_main_beam", [0.0, 0.680, 0.390], [0.0, -0.620, 0.390], 0.072, FRAME_BLACK, depth=0.076))
    # Front upright column + Hammer Strength angled front triangular horn truss
    moving.append(make_tube_obj("lever_front_col", [0.0, -0.620, 0.37], [0.0, -0.620, 0.88], 0.068, FRAME_BLACK, depth=0.068))
    moving.append(make_tube_obj("lever_truss_top", [0.0, -0.620, 0.88], [0.0, -0.780, 0.88], 0.056, FRAME_BLACK))
    moving.append(make_tube_obj("lever_truss_diag", [0.0, -0.780, 0.88], [0.0, -0.650, 0.48], 0.054, FRAME_BLACK))
    # Chrome height-adjustment bar + red pop-pin
    moving.append(make_tube_obj("knee_adjust_bar", [0.0, -0.620, 0.68], [0.0, -0.620, 0.92], 0.044, CHROME))
    moving.append(make_cyl_obj("height_pin", [(0.015, -0.065), (0.015, 0.065)], [0.0, -0.620, 0.72], PIN_RED, axis=0, sides=16))
    # Knee pad crossbeam, twin horizontal carrier arms, and contoured knee pads (-3 mm Z for snug 1.6-3 mm thigh contact)
    moving.append(make_tube_obj("knee_cross", [-0.26, -0.620, 0.867], [0.26, -0.620, 0.867], 0.054, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        kx = s * 0.150
        moving.append(make_tube_obj(f"pad_carrier_{tag}", [kx, -0.620, 0.867], [kx, -0.140, 0.867], 0.044, FRAME_BLACK))
        moving.append(make_box_obj(f"knee_pad_{tag}", [kx - 0.110, -0.490, 0.729], [kx + 0.110, -0.110, 0.845], PAD_COLOR, bevel=0.022))
    # Classic curved safety release handle bar on right side, anchored behind loaded_plate (y=-0.39) so it clears both plate and leg
    moving.append(make_rod_obj("safety_handle_bar", [0.036, -0.39, 0.39], [0.26, -0.18, 0.66], 0.014, CHROME, sides=14))
    moving.append(make_rod_obj("safety_handle_grip", [0.26, -0.18, 0.66], [0.26, -0.12, 0.76], 0.018, RUBBER, sides=14))
    # Twin outward chrome plate loading horns + 20kg loaded_plate + collar
    for s in (-1, 1):
        add_loading_horn_set(moving, s, s * 0.045, -0.640, 0.490, "" if s > 0 else ".001", horn_len=0.38, n_plates=1, plate_r=0.205)

    for part in moving:
        objs.append(swing_obj(part, pivot, rots))

    return objs


# =============================================================================
# 5. STANDING CALF RAISE (BeFit HS18 / Exigo Pin-Loaded Standing Calf Raise)
# =============================================================================
def build_standing_calf(clip):
    n = len(clip["acts"])  # 65
    by_name = {o["name"]: o for o in clip["objects"]}
    pad_track = _resample_track(_world_centers((by_name.get("shoulder_pad") or by_name["shoulder_pad_l"])), n)
    delta_seq = pad_track - pad_track[0]  # (N, 3): (0, +0.058, +0.069)
    lift_seq = np.maximum(0.0, delta_seq[:, 2])  # vertical Z lift: 0 -> 0.069 m
    vert_delta = np.column_stack([np.zeros(n), np.zeros(n), delta_seq[:, 2]])

    objs = []

    # 1. Heavy matte-black U base frame + rubber feet + tie to side weight stack
    x_stack = 0.78
    y_stack = 0.28
    for s, tag in ((-1, "l"), (1, "r")):
        bx = s * 0.39
        objs.append(make_tube_obj(f"base_side_{tag}", [bx, -0.58, 0.055], [bx, 0.46, 0.055], 0.072, FRAME_BLACK))
        add_foot_pad(objs, f"f_{tag}", bx, -0.56, w=0.12, d=0.14)
        add_foot_pad(objs, f"r_{tag}", bx, 0.44, w=0.12, d=0.14)
    objs.append(make_tube_obj("base_rear_tie", [-0.39, -0.54, 0.055], [0.39, -0.54, 0.055], 0.066, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_tie", [-0.39, 0.44, 0.055], [x_stack + 0.16, 0.44, 0.055], 0.070, FRAME_BLACK))
    objs.append(make_tube_obj("base_guide_tie", [-0.39, 0.16, 0.055], [x_stack, 0.16, 0.055], 0.062, FRAME_BLACK))

    # 2. Fixed raised non-slip toe step right under balls of feet (exact existing toe_step surface)
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"toe_step_leg_{tag}", [s * 0.24, -0.135, 0.055], [s * 0.24, -0.135, 0.17], 0.054, FRAME_BLACK))
    objs.append(make_tube_obj("toe_step_tie", [-0.39, -0.135, 0.055], [0.39, -0.135, 0.055], 0.056, FRAME_BLACK))
    objs.append(make_box_obj("toe_step", [-0.28, -0.215, 0.152], [0.28, -0.055, 0.262], FRAME_BLACK, bevel=0.006))
    objs.append(make_box_obj("toe_tread", [-0.27, -0.205, 0.260], [0.27, -0.065, 0.270], FOOT_TREAD, bevel=0.002))
    for k in range(-5, 6):
        objs.append(make_box_obj(f"tread_groove_{k+5}", [k * 0.048 - 0.005, -0.200, 0.268], [k * 0.048 + 0.005, -0.070, 0.275], FRAME_DARK, bevel=0.001))

    # 3. Clean twin main uprights + grounded chrome linear guide rods (NO floating rods!)
    for s, tag in ((-1, "l"), (1, "r")):
        ux = s * 0.34
        objs.append(make_tube_obj(f"main_upright_{tag}", [ux, 0.28, 0.055], [ux, 0.28, 1.98], 0.070, FRAME_BLACK))
        objs.append(make_tube_obj(f"upright_gusset_{tag}", [s * 0.39, -0.05, 0.055], [ux, 0.28, 0.45], 0.050, FRAME_BLACK))
        # Grounded chrome vertical linear guide rod from base tie (z=0.06) to top header (z=1.96)
        gx = s * 0.31
        objs.append(make_rod_obj(f"carriage_guide_{tag}", [gx, 0.16, 0.06], [gx, 0.16, 1.96], 0.019, CHROME, sides=20))
        objs.append(make_box_obj(f"guide_bot_cap_{tag}", [gx - 0.035, 0.125, 0.06], [gx + 0.035, 0.195, 0.11], FRAME_DARK, bevel=0.004))
        objs.append(make_box_obj(f"guide_top_cap_{tag}", [gx - 0.035, 0.125, 1.92], [gx + 0.035, 0.28, 1.98], FRAME_DARK, bevel=0.004))
    objs.append(make_tube_obj("top_header", [-0.36, 0.28, 1.95], [x_stack + 0.16, 0.28, 1.95], 0.070, FRAME_BLACK))

    # 4. Side weight-stack tower (18 plates, top 8 rising +0.069m) + clean pulleys & cables
    rod_top_z0 = add_weight_stack_tower(objs, x_stack, y_stack, lift_seq, tower_h=1.98, pin_side_y=-1.0, out_sign=1.0)
    p_carr_pulley = np.array([0.0, 0.22, 1.95])
    p_stack_top = np.array([x_stack, y_stack, 1.92])
    add_pulley(objs, "pulley_carr_top", p_carr_pulley, radius=0.050, axis=1)
    add_pulley(objs, "pulley_stack_top", p_stack_top, radius=0.052, axis=1)
    lug_seq = np.column_stack([np.zeros(n), np.full(n, 0.22), 1.84 + lift_seq])
    rod_top_seq = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), rod_top_z0 + lift_seq])
    objs.append(make_dynamic_rod_obj("cable_carr_drop", lug_seq, np.repeat(p_carr_pulley[None, :], n, axis=0), 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_top_run", p_carr_pulley, p_stack_top, 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(p_stack_top[None, :], n, axis=0), rod_top_seq, 0.0055, RUBBER))

    # 5a. Vertically sliding linear bearing carriage (tracks vertical Z only, stays locked on chrome rods!)
    vert_parts = []
    for s, tag in ((-1, "l"), (1, "r")):
        gx = s * 0.31
        vert_parts.append(make_box_obj(f"carriage_sleeve_{tag}", [gx - 0.044, 0.115, 1.66], [gx + 0.044, 0.205, 1.88], FRAME_DARK, bevel=0.006))
        vert_parts.append(make_tube_obj(f"foreaft_track_{tag}", [gx, 0.12, 1.86], [gx, 0.26, 1.86], 0.046, FRAME_BLACK))
    vert_parts.append(make_tube_obj("carriage_bridge", [-0.31, 0.22, 1.84], [0.31, 0.22, 1.84], 0.056, FRAME_BLACK))
    for part in vert_parts:
        objs.append(translate_obj(part, vert_delta))

    # 5b. Shoulder pad yoke + cantilevered arms + pads + handles (tracks full 65-frame human delta_seq)
    yoke_parts = []
    yoke_parts.append(make_tube_obj("yoke_cross", [-0.31, 0.16, 1.86], [0.31, 0.16, 1.86], 0.056, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        sx = s * 0.165
        yoke_parts.append(make_tube_obj(f"shoulder_arm_{tag}", [sx, 0.16, 1.86], [sx, -0.44, 1.86], 0.054, FRAME_BLACK))
        yoke_parts.append(make_box_obj(f"shoulder_pad_{tag}", [sx - 0.075, -0.478, 1.736], [sx + 0.075, -0.246, 1.844], PAD_COLOR, bevel=0.018))
        # Front drop handle stems + ergonomic grips locked to hand positions (x=±0.205, y=-0.030, z=+1.596)
        yoke_parts.append(make_tube_obj(f"grip_drop_{tag}", [s * 0.285, 0.14, 1.86], [s * 0.285, -0.030, 1.596], 0.034, FRAME_BLACK))
        yoke_parts.append(make_rod_obj(f"hand_grip_{tag}", [s * 0.155, -0.030, 1.596], [s * 0.255, -0.030, 1.596], 0.020, RUBBER, sides=18))
    yoke_parts.append(make_rod_obj("upper_handle_bar", [-0.285, -0.030, 1.596], [0.285, -0.030, 1.596], 0.015, CHROME, sides=16))

    for part in yoke_parts:
        objs.append(translate_obj(part, delta_seq))

    return objs


# =============================================================================
# 6. MACHINE GLUTE KICKBACK (Impulse IF9326 Standing Glute Kickback)
# =============================================================================
def build_glute_kickback(clip):
    n = len(clip["acts"])  # 65
    by_name = {o["name"]: o for o in clip["objects"]}
    pivot = np.array([0.500, -0.179, 1.400], dtype=float)
    roller_track = _resample_track(_world_centers(by_name["sole_roller"]), n)
    raw_ang = np.unwrap(np.arctan2(roller_track[:, 2] - pivot[2], roller_track[:, 1] - pivot[1]))
    angles = raw_ang - raw_ang[0]  # ~ +48.33 deg
    rots = Rotation.from_euler("x", angles)

    # Cable pull on a r=0.16m cam at the pivot drives the weight stack cleanly
    r_cam = 0.16
    lift_seq = np.maximum(0.0, r_cam * angles)  # ~0.135 m lift

    objs = []

    # 1. Heavy matte-black perimeter base frame + rubber feet + raised non-slip standing platform
    x_stack = 0.78
    y_stack = -0.18
    objs.append(make_tube_obj("base_left", [-0.36, -0.78, 0.055], [-0.36, 1.16, 0.055], 0.068, FRAME_BLACK))
    objs.append(make_tube_obj("base_right", [0.78, -0.78, 0.055], [0.78, 1.16, 0.055], 0.068, FRAME_BLACK))
    objs.append(make_tube_obj("base_front", [-0.36, -0.76, 0.055], [0.78, -0.76, 0.055], 0.070, FRAME_BLACK))
    objs.append(make_tube_obj("base_rear", [-0.36, 1.14, 0.055], [0.78, 1.14, 0.055], 0.068, FRAME_BLACK))
    objs.append(make_tube_obj("base_mid_cross", [-0.36, -0.18, 0.055], [0.78, -0.18, 0.055], 0.066, FRAME_BLACK))
    objs.append(make_tube_obj("base_spine", [0.0, -0.76, 0.055], [0.0, 0.12, 0.055], 0.064, FRAME_BLACK))
    add_foot_pad(objs, "fl", -0.36, -0.76, w=0.12, d=0.14)
    add_foot_pad(objs, "rl", -0.36, 1.14, w=0.12, d=0.14)
    add_foot_pad(objs, "fr", 0.78, -0.76, w=0.12, d=0.14)
    add_foot_pad(objs, "rr", 0.78, 1.14, w=0.12, d=0.14)

    # Raised non-slip standing platform under right foot (foot_r at x=-0.088, y=-0.022, ball_r at y=-0.208)
    objs.append(make_box_obj("standing_platform", [-0.28, -0.32, 0.055], [0.08, 0.12, 0.115], FRAME_BLACK, bevel=0.006))
    objs.append(make_box_obj("standing_tread", [-0.26, -0.30, 0.112], [0.06, 0.10, 0.122], FOOT_TREAD, bevel=0.003))

    # 2. Heavy angled front stanchion + chest pad + twin forearm pads + vertical grip handles
    objs.append(make_tube_obj("chest_post", [0.0, -0.72, 0.055], [0.0, -0.48, 1.38], 0.072, FRAME_BLACK, depth=0.076))
    objs.append(make_tube_obj("chest_post_brace", [0.0, -0.34, 0.055], [0.0, -0.58, 0.62], 0.054, FRAME_BLACK))
    # Contoured chest pad (exact existing c0=(0, -0.382, +1.381))
    chest_rot = Rotation.from_euler("x", np.radians(24.0)).as_matrix()
    objs.append(make_oriented_box("chest_pad", [0.0, -0.382, 1.381], [0.29, 0.092, 0.31], chest_rot, PAD_COLOR, bevel=0.018))
    objs.append(make_tube_obj("chest_mount", [0.0, -0.49, 1.35], [0.0, -0.42, 1.37], 0.048, FRAME_DARK))

    # Forearm support crossbar + twin contoured forearm pads + vertical rubber grips (exact existing coords!)
    objs.append(make_tube_obj("armrest_cross", [-0.26, -0.53, 1.18], [0.26, -0.53, 1.18], 0.054, FRAME_BLACK))
    arm_rot = Rotation.from_euler("x", np.radians(-30.0)).as_matrix()
    for s, tag in ((-1, "l"), (1, "r")):
        ax = s * 0.243
        objs.append(make_oriented_box(f"forearm_pad_{tag}", [ax, -0.531, 1.203], [0.130, 0.32, 0.072], arm_rot, PAD_COLOR, bevel=0.016))
        gx = s * 0.180
        objs.append(make_tube_obj(f"handle_stem_{tag}", [ax, -0.66, 1.21], [gx, -0.696, 1.27], 0.032, FRAME_DARK))
        objs.append(make_rod_obj(f"grip_{tag}", [gx, -0.696, 1.265], [gx, -0.696, 1.405], 0.019, RUBBER, sides=18))
        objs.append(make_cyl_obj(f"grip_cap_{tag}", [(0.020, -0.008), (0.020, 0.008)], [gx, -0.696, 1.408], CHROME, axis=2, sides=16))

    # 3. Full-height side weight-stack tower + integrated pivot upright column
    rod_top_z0 = add_weight_stack_tower(objs, x_stack, y_stack, lift_seq, tower_h=1.88, pin_side_y=-1.0, out_sign=1.0)
    # Dedicated heavy pivot upright at x=0.52, y=-0.18 tied firmly to base & stack tower
    objs.append(make_tube_obj("pivot_column", [0.52, -0.18, 0.055], [0.52, -0.18, 1.46], 0.072, FRAME_BLACK))
    objs.append(make_tube_obj("pivot_tower_tie_top", [0.52, -0.18, 1.42], [x_stack - 0.18, -0.18, 1.42], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("pivot_tower_tie_mid", [0.52, -0.18, 0.72], [x_stack - 0.18, -0.18, 0.72], 0.052, FRAME_BLACK))
    objs.append(make_box_obj("pivot_housing", [0.47, -0.24, 1.34], [0.57, -0.12, 1.46], FRAME_DARK, bevel=0.008))
    objs.append(make_cyl_obj("pivot_axle", [(0.024, -0.10), (0.024, 0.10)], pivot, CHROME, axis=0, sides=20))

    # Clean overhead cable routing from pivot cam lug -> tower pulley -> selector_rod
    p_tower_top = np.array([x_stack, y_stack, 1.81])
    p_piv_pulley = np.array([0.52, -0.18, 1.81])
    objs.append(make_tube_obj("pulley_bridge", [0.52, -0.18, 1.46], [0.52, -0.18, 1.84], 0.054, FRAME_BLACK))
    objs.append(make_tube_obj("pulley_top_arm", [0.52, -0.18, 1.84], [x_stack, -0.18, 1.84], 0.054, FRAME_BLACK))
    add_pulley(objs, "pulley_piv_top", p_piv_pulley, radius=0.048, axis=1)
    add_pulley(objs, "pulley_stack_top", p_tower_top, radius=0.052, axis=1)

    lug_rel = np.array([0.02, 0.16, 0.0], dtype=float)
    lug_seq = pivot[None, :] + rots.apply(lug_rel)
    # Approximate cam wrap: as arm kicks back (+angle), lug drops slightly below pivot so cable pulls down from p_piv_pulley
    lug_rel_down = np.array([0.02, -0.16, 0.0], dtype=float)
    lug_seq = pivot[None, :] + rots.apply(lug_rel_down)
    rod_top_seq = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), rod_top_z0 + lift_seq])
    objs.append(make_dynamic_rod_obj("cable_cam_rise", lug_seq, np.repeat(p_piv_pulley[None, :], n, axis=0), 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_top_run", p_piv_pulley, p_tower_top, 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(p_tower_top[None, :], n, axis=0), rod_top_seq, 0.0055, RUBBER))

    # 4. Moving kickback lever arm + ankle/sole roller rotating rigidly around pivot (0.500, -0.179, 1.400)
    moving = []
    arm_x = 0.44
    moving.append(make_cyl_obj("lever_hub", [(0.046, -0.04), (0.046, 0.04)], [arm_x, pivot[1], pivot[2]], FRAME_DARK, axis=0, sides=20))
    # Cam tab for cable
    moving.append(make_tube_obj("cable_cam_arm", [arm_x, pivot[1], pivot[2]], [0.52, pivot[1] - 0.16, pivot[2]], 0.036, STEEL))
    # Sculpted curved/dogleg black tubular lever arm down to roller axle (y=+0.447, z=+0.381)
    p_piv_arm = np.array([arm_x, pivot[1], pivot[2]])
    p_elbow = np.array([arm_x, 0.18, 0.96])
    p_knee = np.array([arm_x, 0.447, 0.56])
    p_roller_end = np.array([arm_x, 0.447, 0.381])
    moving.append(make_tube_obj("kick_arm_upper", p_piv_arm, p_elbow, 0.058, FRAME_BLACK, depth=0.064))
    moving.append(make_tube_obj("kick_arm_mid", p_elbow, p_knee, 0.056, FRAME_BLACK, depth=0.062))
    moving.append(make_tube_obj("kick_arm_lower", p_knee, p_roller_end, 0.052, FRAME_BLACK, depth=0.058))
    moving.append(make_tube_obj("kick_arm_gusset", [arm_x, -0.02, 1.24], [arm_x, 0.28, 0.80], 0.038, FRAME_DARK))
    # Chrome roller axle + thick padded black foam sole_roller + chrome endcaps (exact existing roller position!)
    moving.append(make_rod_obj("roller_axle", [-0.06, 0.447, 0.381], [arm_x, 0.447, 0.381], 0.020, CHROME, sides=18))
    r_prof = [(0.022, -0.155), (0.062, -0.145), (0.065, -0.130), (0.065, 0.130), (0.062, 0.145), (0.022, 0.155)]
    moving.append(make_cyl_obj("sole_roller", r_prof, [0.100, 0.447, 0.381], PAD_COLOR, axis=0, sides=26))
    for ex, tag in ((-0.058, "l"), (0.258, "r")):
        moving.append(make_cyl_obj(f"roller_cap_{tag}", [(0.052, -0.008), (0.052, 0.008)], [ex, 0.447, 0.381], CHROME, axis=0, sides=20))

    for part in moving:
        objs.append(swing_obj(part, pivot, rots))

    return objs


def build_single_leg_press(clip):
    from fit_app3d_single_leg_press import build_equipment

    return build_equipment(clip)


BUILDERS = {
    "hack_squat": build_hack_squat,
    "leg_press_45": build_leg_press_45,
    "single_leg_press": build_single_leg_press,
    "leg_press_horizontal": build_leg_press_horizontal,
    "seated_calf": build_seated_calf,
    "standing_calf": build_standing_calf,
    "glute_kickback_machine": build_glute_kickback,
}


def process_viewer_dir(viewer_dir: Path):
    data_dir = viewer_dir / "data"
    for key in TARGET_KEYS:
        clip_path = data_dir / f"{key}.json"
        if not clip_path.exists():
            raise FileNotFoundError(f"Missing clip JSON: {clip_path}")
        clip = json.loads(clip_path.read_text(encoding="utf-8"))
        new_objs = BUILDERS[key](clip)
        clip["objects"] = new_objs
        clip_path.write_text(json.dumps(clip, separators=(",", ":")), encoding="utf-8")
        print(f"Rebuilt {key}: {len(new_objs)} objects")

        wgm_path = data_dir / f"{key}.wgm"
        if wgm_path.exists():
            wgm_path.unlink()
            print(f"  Removed stale {wgm_path.name}")

    manifest_path = data_dir / "wgm_manifest.json"
    if manifest_path.exists():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        changed = False
        if isinstance(manifest.get("clips"), list):
            new_clips = [c for c in manifest["clips"] if c not in TARGET_KEYS]
            if len(new_clips) != len(manifest["clips"]):
                manifest["clips"] = new_clips
                changed = True
        for map_key in ("machineOverlays", "plateOverlays"):
            if isinstance(manifest.get(map_key), dict):
                for k in TARGET_KEYS:
                    if k in manifest[map_key]:
                        del manifest[map_key][k]
                        changed = True
        if changed:
            manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
            print(f"Updated data/wgm_manifest.json (removed {len(TARGET_KEYS)} gd keys)")


def main():
    parser = argparse.ArgumentParser(description="Rebuild the 6 group-gd leg machine clips.")
    parser.add_argument(
        "--viewer-dir",
        type=Path,
        default=ROOT.parent / "phone" / "src" / "main" / "assets" / "viewer3d",
        help="Path to viewer3d asset directory containing data/",
    )
    args = parser.parse_args()
    process_viewer_dir(args.viewer_dir)


if __name__ == "__main__":
    main()
