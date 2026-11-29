"""Rebuild the 4 group-ge clips:
  - preacher_machine (preacher_curl)
  - lat_pulldown~g=mag (mag_grip_lat_pulldown)
  - smith_close_grip_bench_press
  - smith_incline_bench_press

Replaces old equipment geometry in-place with reference-matched commercial machines
while keeping exact human trajectories and grip/pad contacts, and cleans stale
WGM / overlay entries for these 4 keys from data/wgm_manifest.json.
"""

from __future__ import annotations

import argparse
import json
import math
import sys
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "viewer3d"))

from part_catalog import make_chamfered_box, make_revolved_profile

# Commercial equipment palette
FRAME_BLACK = [0.12, 0.13, 0.15]
FRAME_DARK = [0.21, 0.23, 0.26]
ACCENT_RED = [0.72, 0.14, 0.15]
CHROME = [0.78, 0.81, 0.85]
STEEL = [0.55, 0.58, 0.62]
RUBBER = [0.08, 0.09, 0.10]
PAD_COLOR = [0.16, 0.17, 0.20]
STACK_IRON = [0.15, 0.16, 0.18]
PLATE_DARK = [0.14, 0.15, 0.17]
PIN_RED = [0.84, 0.16, 0.16]
MAG_COAT = [0.10, 0.11, 0.13]

TARGET_KEYS = [
    "preacher_machine",
    "lat_pulldown~g=mag",
    "smith_close_grip_bench_press",
    "smith_incline_bench_press",
]


def _mat_identity(pos=(0.0, 0.0, 0.0), rot_mat=None):
    m = np.eye(4, dtype=float)
    if rot_mat is not None:
        m[:3, :3] = np.asarray(rot_mat, dtype=float).T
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


def make_box_obj(name, mn, mx, color, bevel=0.003, mats=None, rot_mat=None):
    mn = np.asarray(mn, dtype=float)
    mx = np.asarray(mx, dtype=float)
    center = 0.5 * (mn + mx)
    half = 0.5 * (mx - mn)
    b = min(bevel, float(np.min(half)) * 0.35)
    v, t = make_chamfered_box(-half, half, bevel=b)
    if mats is None:
        mats = [_mat_identity(center, rot_mat=rot_mat)]
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": mats,
    }


def make_cyl_obj(name, profile, center, color, axis=0, sides=24, mats=None, rot_mat=None):
    v, t = make_revolved_profile(profile, sides, axis=axis)
    if mats is None:
        mats = [_mat_identity(center, rot_mat=rot_mat)]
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
    v, t = make_chamfered_box(
        np.array([-hw, -hd, 0.0]),
        np.array([hw, hd, length]),
        bevel=b,
    )
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": [_mat_identity(p0, axes)],
    }


def make_rod_obj(name, p0, p1, radius, color, sides=16):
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


def translate_obj(obj, offsets):
    """Translate a static object (single matrix) by per-frame (N, 3) world offsets."""
    m0 = np.asarray(obj["m"][0], dtype=float).reshape(4, 4)
    offsets = np.asarray(offsets, dtype=float)
    n = len(offsets)
    out = np.tile(m0, (n, 1, 1))
    out[:, 3, :3] += offsets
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


def add_foot_pad(objs, prefix, x, y, w=0.09, d=0.14, h=0.025):
    objs.append(
        make_box_obj(
            f"foot_pad_{prefix}",
            [x - w * 0.5, y - d * 0.5, 0.0],
            [x + w * 0.5, y + d * 0.5, h],
            RUBBER,
            bevel=0.004,
        )
    )


def add_pulley(objs, name, center, radius=0.052, thick=0.020, axis=0):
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


def add_weight_stack_tower(
    objs,
    x_stack,
    y_stack,
    lift_seq,
    tower_h=1.70,
    pin_side_y=-1.0,
    n_total=18,
    n_selected=8,
    pitch=0.048,
    bottom_z=0.14,
    outer_shroud_side=None,
):
    """Commercial black pin-loaded weight stack tower compatible with index.html setLoad()."""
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
    add_foot_pad(objs, "stack_fl", x_stack - w_x * 0.45, y_stack - d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_bl", x_stack - w_x * 0.45, y_stack + d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_fr", x_stack + w_x * 0.45, y_stack - d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_br", x_stack + w_x * 0.45, y_stack + d_y * 0.5, w=0.08, d=0.10)

    objs.append(
        make_box_obj(
            "stack_top_cap",
            [x_stack - w_x * 0.5 - 0.04, y_stack - d_y * 0.5 - 0.04, tower_h - 0.06],
            [x_stack + w_x * 0.5 + 0.04, y_stack + d_y * 0.5 + 0.04, tower_h],
            FRAME_BLACK,
            bevel=0.004,
        )
    )
    for s, tag in ((-1, "l"), (1, "r")):
        cx = x_stack + s * (w_x * 0.5 + 0.018)
        objs.append(make_tube_obj(f"stack_col_{tag}", [cx, y_stack, 0.05], [cx, y_stack, tower_h - 0.04], 0.054, FRAME_BLACK))

    # Rear partial shroud panel (keeps front/pin face open)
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
    if outer_shroud_side is not None:
        sx = x_stack + outer_shroud_side * (w_x * 0.5 + 0.036)
        objs.append(
            make_box_obj(
                "stack_shroud_outer",
                [sx - 0.007, y_stack - d_y * 0.5, 0.08],
                [sx + 0.007, y_stack + d_y * 0.5, tower_h - 0.07],
                FRAME_DARK,
                bevel=0.002,
            )
        )
    else:
        for s, tag in ((-1, "l"), (1, "r")):
            sx = x_stack + s * (w_x * 0.5 + 0.036)
            objs.append(
                make_box_obj(
                    f"stack_shroud_side_{tag}",
                    [sx - 0.007, y_stack - d_y * 0.48, 0.08],
                    [sx + 0.007, y_stack + d_y * 0.48, tower_h - 0.07],
                    FRAME_DARK,
                    bevel=0.002,
                )
            )

    for s, tag in ((-1, "l"), (1, "r")):
        gx = x_stack + s * 0.115
        objs.append(make_rod_obj(f"guide_rod_{tag}", [gx, y_stack, 0.07], [gx, y_stack, tower_h - 0.06], 0.012, CHROME))

    thick = pitch - 0.006
    pw = 0.30
    pd = 0.165
    top_plate_z0 = bottom_z + (n_total - 1) * pitch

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
    rod_top = top_plate_z0 + 0.08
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


# ==============================================================================
# 1. PREACHER CURL (Hammer Strength Select Biceps Curl style)
# ==============================================================================
def build_preacher_machine(clip):
    by_name = {o["name"]: o for o in clip["objects"]}
    n = len(clip["acts"])

    grip_l = _world_centers(by_name["grip"])      # x = -0.1552
    grip_r = _world_centers(by_name["grip.001"])  # x = +0.1552

    pivot_y, pivot_z = -0.087, 0.867
    pivot_3d = np.array([0.0, pivot_y, pivot_z], dtype=float)

    # Exact curl rotation around +X matching the original grip arc
    raw_ang = np.unwrap(np.arctan2(grip_l[:, 2] - pivot_z, grip_l[:, 1] - pivot_y))
    ang_rel = raw_ang - raw_ang[0]
    rots = Rotation.from_euler("x", ang_rel)

    # Stack lift proportional to angular sweep (max 0.220m, matching original stack travel)
    frac = (ang_rel - ang_rel[0]) / (ang_rel[-1] - ang_rel[0])
    lift_seq = np.clip(frac, 0.0, 1.0) * 0.220

    objs = []

    # 1. Compact black commercial base frame (eliminating the awkward y=-0.83 front extension!)
    x_side = 0.40
    y_front = -0.40
    y_back = 0.50
    x_stack, y_stack = -0.68, 0.47

    objs.append(make_tube_obj("base_spine", [0.0, y_front, 0.045], [0.0, y_back, 0.045], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_cross", [-x_side, y_front, 0.045], [x_side, y_front, 0.045], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("base_rear_cross", [x_stack - 0.16, y_stack, 0.045], [x_side, y_stack, 0.045], 0.060, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"base_side_{tag}", [s * x_side, y_front, 0.045], [s * x_side, y_back, 0.045], 0.056, FRAME_BLACK))
        add_foot_pad(objs, f"f_{tag}", s * x_side, y_front, w=0.09, d=0.13)
        add_foot_pad(objs, f"b_{tag}", s * x_side, y_back, w=0.09, d=0.13)

    # 2. Seat column & contoured seat pad (butt min z = 0.4916 -> seat top = 0.515)
    seat_y = 0.260
    seat_top = 0.515
    seat_bot = 0.445
    objs.append(make_tube_obj("seat_socket", [0.0, seat_y, 0.045], [0.0, seat_y, 0.34], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("seat_slide", [0.0, seat_y, 0.30], [0.0, seat_y, seat_bot + 0.01], 0.044, CHROME))
    objs.append(
        make_cyl_obj(
            "seat_pin",
            [(0.008, 0.0), (0.008, 0.036), (0.018, 0.038), (0.018, 0.058)],
            [0.031, seat_y, 0.31],
            PIN_RED,
            axis=0,
            sides=16,
        )
    )
    objs.append(
        make_box_obj(
            "seat_mount_plate",
            [-0.12, seat_y - 0.12, seat_bot - 0.014],
            [0.12, seat_y + 0.12, seat_bot + 0.004],
            FRAME_DARK,
            bevel=0.003,
        )
    )
    objs.append(
        make_box_obj(
            "seat",
            [-0.185, seat_y - 0.18, seat_bot],
            [0.185, seat_y + 0.18, seat_top],
            PAD_COLOR,
            bevel=0.014,
        )
    )

    # 3. Preacher arm pad (exact original 30 deg tilt & position) + angled front upright
    pad_rot = Rotation.from_euler("x", 30.0, degrees=True).as_matrix()
    pad_center = np.array([0.0, -0.1464, 0.6945], dtype=float)
    objs.append(make_tube_obj("pad_post", [0.0, -0.32, 0.045], [0.0, -0.16, 0.62], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("pad_brace", [0.0, -0.02, 0.045], [0.0, -0.22, 0.42], 0.046, FRAME_BLACK))
    # Backing plate slightly underneath pad along local -Z
    pad_normal = pad_rot[:, 2]
    objs.append(
        make_box_obj(
            "preacher_pad_plate",
            [-0.28, -0.19, -0.010],
            [0.28, 0.19, 0.010],
            FRAME_DARK,
            bevel=0.003,
            mats=[_mat_identity(pad_center - pad_normal * 0.052, rot_mat=pad_rot)],
        )
    )
    objs.append(
        make_box_obj(
            "preacher_pad",
            [-0.305, -0.220, -0.045],
            [0.305, 0.220, 0.045],
            PAD_COLOR,
            bevel=0.016,
            mats=[_mat_identity(pad_center, rot_mat=pad_rot)],
        )
    )

    # 4. Compact vertical/slightly-angled bearing uprights flanking the preacher pad (Hammer Strength style)
    for s, tag in ((-1, "l"), (1, "r")):
        bx = s * 0.36
        objs.append(make_tube_obj(f"bearing_upright_{tag}", [s * x_side, -0.28, 0.045], [bx, pivot_y, pivot_z - 0.03], 0.060, FRAME_BLACK))
        objs.append(make_tube_obj(f"bearing_gusset_{tag}", [s * x_side, 0.02, 0.045], [bx, -0.19, 0.44], 0.046, FRAME_BLACK))
        objs.append(
            make_box_obj(
                f"bearing_{tag}",
                [bx - 0.032, pivot_y - 0.050, pivot_z - 0.050],
                [bx + 0.032, pivot_y + 0.050, pivot_z + 0.050],
                FRAME_DARK,
                bevel=0.008,
            )
        )
    objs.append(make_tube_obj("bearing_cross_brace", [-0.38, -0.20, 0.38], [0.38, -0.20, 0.38], 0.048, FRAME_BLACK))
    # Twin outboard chrome stub axles (clears forearms/elbows completely)
    objs.append(
        make_cyl_obj(
            "pivot_axle_l",
            [(0.022, -0.46), (0.022, -0.30)],
            [0.0, pivot_y, pivot_z],
            CHROME,
            axis=0,
            sides=24,
        )
    )
    objs.append(
        make_cyl_obj(
            "pivot_axle_r",
            [(0.022, 0.30), (0.022, 0.40)],
            [0.0, pivot_y, pivot_z],
            CHROME,
            axis=0,
            sides=24,
        )
    )

    # 5. Moving Curl Arms, Counterweight Lobes, Handles, and Eccentric Drive Cam
    g0_y, g0_z = float(grip_l[0, 1]), float(grip_l[0, 2])
    gx_l, gx_r = float(grip_l[0, 0]), float(grip_r[0, 0])
    # Mid-elbow bend on the curl arms for a clean commercial silhouette
    arm_mid_y = pivot_y + 0.55 * (g0_y - pivot_y)
    arm_mid_z = pivot_z + 0.55 * (g0_z - pivot_z) - 0.03

    for s, tag, gx, g_name, neck_name in (
        (-1, "l", gx_l, "grip", "handle_neck"),
        (1, "r", gx_r, "grip.001", "handle_neck.001"),
    ):
        ax = s * 0.335
        # Pivot hub collar
        hub = make_cyl_obj(f"curl_hub_{tag}", [(0.044, -0.028), (0.044, 0.028)], [ax, pivot_y, pivot_z], ACCENT_RED, axis=0, sides=24)
        # Short counterweight stub behind pivot (Hammer Strength detail)
        cw_stub = make_tube_obj(f"curl_cw_{tag}", [ax, pivot_y, pivot_z], [ax, pivot_y + 0.11, pivot_z + 0.03], 0.044, FRAME_DARK)
        # Main curl arm segments from pivot to handle neck
        arm1 = make_tube_obj(f"curl_arm_{tag}_a", [ax, pivot_y, pivot_z], [ax, arm_mid_y, arm_mid_z], 0.048, ACCENT_RED, depth=0.056)
        arm2 = make_tube_obj(f"curl_arm_{tag}_b", [ax, arm_mid_y, arm_mid_z], [s * 0.30, g0_y, g0_z], 0.044, ACCENT_RED, depth=0.050)
        # Handle neck bridging curl arm to grip cylinder
        neck = make_rod_obj(neck_name, [s * 0.30, g0_y, g0_z], [gx + s * 0.065, g0_y, g0_z], 0.017, CHROME, sides=18)
        # Black rubber grip locked to exact hand center
        grip_obj = make_cyl_obj(
            g_name,
            [(0.016, -0.068), (0.021, -0.062), (0.021, 0.062), (0.016, 0.068)],
            [gx, g0_y, g0_z],
            RUBBER,
            axis=0,
            sides=20,
        )
        # Inner chrome end-cap
        cap = make_cyl_obj(f"grip_cap_{tag}", [(0.019, -0.006), (0.019, 0.006)], [gx - s * 0.070, g0_y, g0_z], CHROME, axis=0, sides=16)
        for part in (hub, cw_stub, arm1, arm2, neck, grip_obj, cap):
            objs.append(swing_obj(part, pivot_3d, rots))

    # Eccentric drive cam on the left side of the pivot axle (x = -0.43)
    cam_x = -0.43
    cam_disc = make_cyl_obj(
        "drive_cam",
        [(0.022, -0.016), (0.125, -0.016), (0.125, 0.016), (0.022, 0.016)],
        [cam_x, pivot_y - 0.025, pivot_z - 0.015],
        FRAME_DARK,
        axis=0,
        sides=28,
    )
    cam_rim = make_cyl_obj(
        "drive_cam_rim",
        [(0.115, -0.020), (0.132, -0.020), (0.132, 0.020), (0.115, 0.020)],
        [cam_x, pivot_y - 0.025, pivot_z - 0.015],
        STEEL,
        axis=0,
        sides=28,
    )
    objs.append(swing_obj(cam_disc, pivot_3d, rots))
    objs.append(swing_obj(cam_rim, pivot_3d, rots))

    # 6. Side Weight Stack Tower & Clean Under-Frame Cable Routing
    rod_top_z0 = add_weight_stack_tower(
        objs,
        x_stack=x_stack,
        y_stack=y_stack,
        lift_seq=lift_seq,
        tower_h=1.70,
        pin_side_y=-1.0,
        n_total=18,
        n_selected=8,
        pitch=0.048,
        bottom_z=0.14,
        outer_shroud_side=-1.0,
    )

    # Cable path: cam tangent -> lower cam pulley -> under-frame base pulley -> tower top pulley -> selector rod
    p_cam_low = np.array([cam_x, pivot_y - 0.11, 0.14], dtype=float)
    p_stack_low = np.array([x_stack, y_stack, 0.14], dtype=float)
    p_stack_top = np.array([x_stack, y_stack, 1.59], dtype=float)

    add_pulley(objs, "pulley_cam_low", p_cam_low, radius=0.050, axis=0)
    add_pulley(objs, "pulley_stack_low", p_stack_low, radius=0.050, axis=1)
    add_pulley(objs, "pulley_stack_top", p_stack_top, radius=0.052, axis=1)
    objs.append(
        make_box_obj(
            "pulley_cam_bracket",
            [cam_x - 0.024, p_cam_low[1] - 0.032, 0.045],
            [cam_x + 0.024, p_cam_low[1] + 0.032, 0.165],
            FRAME_DARK,
            bevel=0.003,
        )
    )
    # Cam tangent point stays on the front-bottom of the cam as it rotates
    cam_attach = np.repeat(np.array([[cam_x, pivot_y - 0.11, pivot_z - 0.05]], dtype=float), n, axis=0)
    rod_top_seq = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), rod_top_z0 + lift_seq])

    objs.append(make_rod_obj("cable_cam_drop", cam_attach[0], p_cam_low, 0.005, RUBBER))
    objs.append(make_rod_obj("cable_base_run", p_cam_low, p_stack_low, 0.005, RUBBER))
    objs.append(make_rod_obj("cable_tower_rise", p_stack_low, p_stack_top, 0.005, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(p_stack_top[None, :], n, axis=0), rod_top_seq, 0.005, RUBBER))

    return objs


# ==============================================================================
# 2. MAG GRIP LAT PULLDOWN (Commercial Black Tower + Authentic MAG Grip Blade)
# ==============================================================================
def build_mag_grip_lat_pulldown(clip):
    by_name = {o["name"]: o for o in clip["objects"]}
    n = len(clip["acts"])

    bar_c = _world_centers(by_name["bar_main_center"])
    grip_l = _world_centers(by_name["grip_mainl"])
    grip_r = _world_centers(by_name["grip_mainr"])

    # Vertical travel of the bar (dz = -0.550m) drives the weight stack upward
    bar_offsets = bar_c - bar_c[0]
    lift_seq = np.maximum(0.0, bar_c[0, 2] - bar_c[:, 2])

    objs = []

    # 1. Commercial Black Lat Pulldown Base Frame
    y_stack = 0.58
    y_seat = -0.66
    objs.append(make_tube_obj("base_spine", [0.0, -1.00, 0.045], [0.0, y_stack + 0.18, 0.045], 0.072, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_foot", [-0.38, -0.98, 0.045], [0.38, -0.98, 0.045], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("base_mid_foot", [-0.34, -0.45, 0.045], [0.34, -0.45, 0.045], 0.056, FRAME_BLACK))
    add_foot_pad(objs, "fl", -0.38, -0.98, w=0.10, d=0.12)
    add_foot_pad(objs, "fr", 0.38, -0.98, w=0.10, d=0.12)
    add_foot_pad(objs, "ml", -0.34, -0.45, w=0.09, d=0.11)
    add_foot_pad(objs, "mr", 0.34, -0.45, w=0.09, d=0.11)

    # 2. Seat & Twin Thigh Rollers (butt min z = 0.4356, thigh max z = 0.6314)
    seat_top = 0.432
    seat_bot = 0.362
    objs.append(make_tube_obj("seat_post", [0.0, y_seat, 0.045], [0.0, y_seat, seat_bot + 0.01], 0.064, FRAME_BLACK))
    objs.append(
        make_box_obj(
            "seat_mount_plate",
            [-0.14, y_seat - 0.14, seat_bot - 0.014],
            [0.14, y_seat + 0.14, seat_bot + 0.004],
            FRAME_DARK,
            bevel=0.003,
        )
    )
    objs.append(
        make_box_obj(
            "seat_pad",
            [-0.19, y_seat - 0.19, seat_bot],
            [0.19, y_seat + 0.19, seat_top],
            PAD_COLOR,
            bevel=0.014,
        )
    )

    # Thigh-hold upright & twin foam rollers sitting cleanly above thigh_max_z = 0.6314
    roller_r = 0.052
    roller_z = 0.688  # bottom = 0.636 (+4.6mm above thigh)
    thigh_y = -0.44
    post_y = -0.18
    objs.append(make_tube_obj("thigh_post_outer", [0.0, post_y, 0.045], [0.0, post_y, 0.50], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("thigh_post_inner", [0.0, post_y, 0.46], [0.0, post_y, roller_z + 0.02], 0.042, CHROME))
    objs.append(
        make_cyl_obj(
            "thigh_adjust_pin",
            [(0.008, 0.0), (0.008, 0.032), (0.018, 0.034), (0.018, 0.054)],
            [0.030, post_y, 0.46],
            PIN_RED,
            axis=0,
            sides=16,
        )
    )
    objs.append(make_tube_obj("thigh_arm", [0.0, post_y, roller_z], [0.0, thigh_y, roller_z], 0.046, FRAME_BLACK))
    objs.append(
        make_cyl_obj(
            "thigh_axle",
            [(0.015, -0.24), (0.015, 0.24)],
            [0.0, thigh_y, roller_z],
            CHROME,
            axis=0,
            sides=16,
        )
    )
    for s, tag in ((-1, "l"), (1, "r")):
        x0, x1 = s * 0.038, s * 0.232
        lo, hi = min(x0, x1), max(x0, x1)
        prof = [
            (0.018, lo),
            (roller_r * 0.92, lo + 0.010),
            (roller_r, lo + 0.022),
            (roller_r, hi - 0.022),
            (roller_r * 0.92, hi - 0.010),
            (0.018, hi),
        ]
        objs.append(make_cyl_obj(f"thigh_roller_{tag}", prof, [0.0, thigh_y, roller_z], PAD_COLOR, axis=0, sides=24))

    # 3. Weight Stack Tower (height 2.18m to accommodate 0.550m lift cleanly)
    rod_top_z0 = add_weight_stack_tower(
        objs,
        x_stack=0.0,
        y_stack=y_stack,
        lift_seq=lift_seq,
        tower_h=2.18,
        pin_side_y=-1.0,
        n_total=18,
        n_selected=8,
        pitch=0.050,
        bottom_z=0.14,
        outer_shroud_side=None,
    )

    # 4. Overhead Boom, Pulleys & Live Cable Path
    y_pulley_front = float(bar_c[0, 1])
    z_boom = 2.15
    objs.append(make_tube_obj("overhead_boom", [0.0, y_stack, z_boom], [0.0, y_pulley_front - 0.04, z_boom], 0.072, FRAME_BLACK, depth=0.088))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"overhead_gusset_{tag}", [s * 0.198, y_stack, 1.84], [0.0, 0.08, z_boom - 0.02], 0.044, FRAME_BLACK))
    # Front pulley housing plates
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(
            make_box_obj(
                f"front_pulley_guard_{tag}",
                [s * 0.026 - 0.006, y_pulley_front - 0.065, z_boom - 0.11],
                [s * 0.026 + 0.006, y_pulley_front + 0.065, z_boom + 0.01],
                FRAME_DARK,
                bevel=0.002,
            )
        )

    p_top_back = np.array([0.0, y_stack, z_boom - 0.07], dtype=float)
    p_top_front = np.array([0.0, y_pulley_front, z_boom - 0.07], dtype=float)
    add_pulley(objs, "pulley_stack_top", p_top_back, radius=0.056, axis=0)
    add_pulley(objs, "pulley_front_top", p_top_front, radius=0.060, axis=0)

    rod_top_seq = np.column_stack([np.zeros(n), np.full(n, y_stack), rod_top_z0 + lift_seq])
    # Top of MAG grip swivel eye
    eye_z0 = float(bar_c[0, 2]) + 0.085
    eye_seq = np.column_stack([bar_c[:, 0], bar_c[:, 1], eye_z0 + bar_offsets[:, 2]])

    objs.append(make_rod_obj("cable_overhead_run", p_top_back + [0, 0, 0.056], p_top_front + [0, 0, 0.060], 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(p_top_back[None, :], n, axis=0), rod_top_seq, 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_front_drop", np.repeat(p_top_front[None, :], n, axis=0), eye_seq, 0.0055, RUBBER))

    # 5. Authentic Matte-Black MAG Grip (Maximum Advantage Grip) Medium-Wide Bar
    # Built at frame 0 around exact bar_c[0], grip_l[0], grip_r[0], then translated by bar_offsets
    cx0, cy0, cz0 = float(bar_c[0, 0]), float(bar_c[0, 1]), float(bar_c[0, 2])
    gl0 = grip_l[0]
    gr0 = grip_r[0]
    gz0 = 0.5 * (float(gl0[2]) + float(gr0[2]))  # ~1.623

    mag_parts = []
    # Central steel mounting tab & chrome carabiner/swivel eye
    mag_parts.append(
        make_box_obj(
            "mag_center_tab",
            [cx0 - 0.032, cy0 - 0.008, cz0 - 0.018],
            [cx0 + 0.032, cy0 + 0.008, cz0 + 0.058],
            MAG_COAT,
            bevel=0.003,
        )
    )
    mag_parts.append(
        make_cyl_obj(
            "mag_swivel_eye",
            [(0.014, -0.010), (0.022, -0.010), (0.022, 0.010), (0.014, 0.010)],
            [cx0, cy0, cz0 + 0.072],
            CHROME,
            axis=1,
            sides=18,
        )
    )
    # Flat laser-cut gull-wing steel blade sweeping smoothly from center to both MAG paddles
    # (thin in Y = 0.014m, tall in Z = 0.044m)
    for s, tag, gx in ((-1, "l", float(gl0[0])), (1, "r", float(gr0[0]))):
        p_mid = [s * 0.16, cy0, cz0 + 0.008]
        p_sh = [s * 0.34, cy0, gz0 + 0.014]
        p_out = [gx + s * 0.052, cy0, gz0 + 0.014]
        mag_parts.append(make_tube_obj(f"mag_blade_in_{tag}", [cx0, cy0, cz0], p_mid, 0.016, MAG_COAT, bevel=0.003, depth=0.044))
        mag_parts.append(make_tube_obj(f"mag_blade_mid_{tag}", p_mid, p_sh, 0.016, MAG_COAT, bevel=0.003, depth=0.044))
        mag_parts.append(make_tube_obj(f"mag_blade_top_{tag}", p_sh, p_out, 0.016, MAG_COAT, bevel=0.003, depth=0.034))

        # Signature MAG Grip outer pinky hook / cupped palm cradle curving outside the hand
        # Outer vertical cheek at x = gx + s * 0.056 (clears hand outer edge cleanly)
        ox = gx + s * 0.056
        mag_parts.append(
            make_box_obj(
                f"mag_outer_wing_{tag}",
                [ox - 0.009, cy0 - 0.044, gz0 - 0.036],
                [ox + 0.009, cy0 + 0.044, gz0 + 0.026],
                MAG_COAT,
                bevel=0.004,
            )
        )
        # Flared upper-back palm rest lip characteristic of MAG Grip (behind knuckles, +Y side)
        mag_parts.append(
            make_box_obj(
                f"mag_palm_lip_{tag}",
                [min(gx - s * 0.035, ox), cy0 + 0.024, gz0 + 0.004],
                [max(gx - s * 0.035, ox), cy0 + 0.046, gz0 + 0.030],
                MAG_COAT,
                bevel=0.004,
            )
        )
        # Lower pinky-side hook return
        mag_parts.append(
            make_box_obj(
                f"mag_pinky_hook_{tag}",
                [min(gx + s * 0.012, ox), cy0 - 0.040, gz0 - 0.040],
                [max(gx + s * 0.012, ox), cy0 + 0.040, gz0 - 0.022],
                MAG_COAT,
                bevel=0.004,
            )
        )
        # Contoured ergonomic grip core centered on exact hand grip point
        g_name = "grip_mainl" if s < 0 else "grip_mainr"
        mag_parts.append(
            make_cyl_obj(
                g_name,
                [(0.016, -0.052), (0.020, -0.044), (0.020, 0.044), (0.016, 0.052)],
                [gx, cy0, gz0],
                RUBBER,
                axis=0,
                sides=20,
            )
        )

    for part in mag_parts:
        objs.append(translate_obj(part, bar_offsets))

    return objs


# ==============================================================================
# 3 & 4. COMMERCIAL SMITH MACHINE (Matrix / DRAX / Precor DPL0802 style)
# ==============================================================================
def build_smith_machine(clip, incline=False):
    by_name = {o["name"]: o for o in clip["objects"]}
    n = len(clip["acts"])

    bar_centers = _world_centers(by_name["bar"])
    y_bar = float(bar_centers[0, 1])
    z_bar0 = float(bar_centers[0, 2])
    bar_offsets = bar_centers - bar_centers[0]

    objs = []

    # 1. Commercial Matte-Black / Charcoal Smith Machine Frame (DRAX / Precor DPL0802)
    x_post = 0.72
    y_front_post = y_bar + 0.145
    y_rear_bot = y_bar + 0.84
    y_rear_top = y_bar + 0.72
    y_foot_front = y_bar - 0.30
    y_foot_rear = y_bar + 0.90
    h_front = 2.26
    h_rear = 2.16

    for s, tag in ((-1, "l"), (1, "r")):
        xp = s * x_post
        # Side floor rail + wide rubber feet
        objs.append(make_tube_obj(f"base_rail_{tag}", [xp, y_foot_front, 0.045], [xp, y_foot_rear, 0.045], 0.076, FRAME_BLACK, depth=0.068))
        add_foot_pad(objs, f"smith_f_{tag}", xp, y_foot_front, w=0.13, d=0.15)
        add_foot_pad(objs, f"smith_r_{tag}", xp, y_foot_rear, w=0.13, d=0.15)

        # Front vertical column (clean commercial black box section, no power-rack dot holes)
        objs.append(make_tube_obj(f"front_post_{tag}", [xp, y_front_post, 0.05], [xp, y_front_post, h_front], 0.076, FRAME_BLACK, depth=0.076))
        # Rear angled storage upright
        objs.append(make_tube_obj(f"rear_post_{tag}", [xp, y_rear_bot, 0.05], [xp, y_rear_top, h_rear], 0.072, FRAME_BLACK, depth=0.072))
        # Top side tie beam connecting front & rear columns
        objs.append(make_tube_obj(f"top_side_beam_{tag}", [xp, y_front_post, h_front - 0.05], [xp, y_rear_top, h_rear - 0.04], 0.064, FRAME_BLACK, depth=0.068))

        # Chrome vertical linear guide rod aligned strictly with the bar's vertical path
        objs.append(make_rod_obj(f"guide_rail_{tag}", [xp, y_bar, 0.08], [xp, y_bar, h_front - 0.08], 0.018, CHROME, sides=20))
        # Top & bottom machined guide-rod mounting brackets on front post
        objs.append(make_tube_obj(f"guide_mount_bot_{tag}", [xp, y_front_post, 0.09], [xp, y_bar - 0.015, 0.09], 0.052, FRAME_DARK))
        objs.append(make_tube_obj(f"guide_mount_top_{tag}", [xp, y_front_post, h_front - 0.09], [xp, y_bar - 0.015, h_front - 0.09], 0.052, FRAME_DARK))

        # Brushed-steel sawtooth racking catch plate mounted on front face of front_post
        rack_y = y_front_post - 0.044
        objs.append(
            make_box_obj(
                f"rack_plate_{tag}",
                [xp - 0.012, rack_y - 0.014, 0.36],
                [xp + 0.012, rack_y + 0.014, 2.02],
                STEEL,
                bevel=0.002,
            )
        )
        # 11 clean sawtooth catch notches along the racking plate (y around y_bar + 0.082)
        for ti in range(11):
            tz = 0.42 + ti * 0.15
            objs.append(
                make_box_obj(
                    f"rack_tooth_{tag}_{ti}",
                    [xp - 0.018, rack_y - 0.036, tz - 0.011],
                    [xp + 0.018, rack_y, tz + 0.011],
                    STEEL,
                    bevel=0.002,
                )
            )

        # Adjustable safety stop collar below lowest bar position (z_bar0 - 0.15m)
        z_stop = z_bar0 - 0.155
        objs.append(
            make_box_obj(
                f"safety_stop_{tag}",
                [xp - 0.044, y_bar - 0.044, z_stop - 0.042],
                [xp + 0.044, y_bar + 0.056, z_stop + 0.042],
                FRAME_DARK,
                bevel=0.006,
            )
        )
        # Rubber bumper pad on top of safety stop
        objs.append(
            make_box_obj(
                f"safety_bumper_{tag}",
                [xp - 0.040, y_bar - 0.040, z_stop + 0.042],
                [xp + 0.040, y_bar + 0.040, z_stop + 0.056],
                RUBBER,
                bevel=0.003,
            )
        )
        # Red safety stop release handle
        objs.append(
            make_cyl_obj(
                f"safety_handle_{tag}",
                [(0.011, 0.0), (0.011, s * 0.075)],
                [xp + s * 0.044, y_bar, z_stop],
                PIN_RED,
                axis=0,
                sides=14,
            )
        )

        # 3 Chrome Olympic plate storage horns on rear upright + auto-textured stored bumper plates
        for hi, (hz, kg, pr, pt) in enumerate([
            (0.46, 20, 0.225, 0.042),
            (0.98, 10, 0.1625, 0.027),
            (1.48, 5, 0.115, 0.019),
        ]):
            frac = (hz - 0.05) / (h_rear - 0.05)
            hy = y_rear_bot + frac * (y_rear_top - y_rear_bot)
            objs.append(make_rod_obj(f"storage_horn_{tag}_{hi}", [xp + s * 0.032, hy, hz], [xp + s * 0.30, hy, hz], 0.024, CHROME, sides=20))
            objs.append(
                make_cyl_obj(
                    f"stored_plate_{kg}kg_{tag}_{hi}",
                    [(0.026, -pt * 0.5), (pr, -pt * 0.5), (pr, pt * 0.5), (0.026, pt * 0.5)],
                    [xp + s * 0.095, hy, hz],
                    PLATE_DARK,
                    axis=0,
                    sides=28,
                )
            )

    # Top front pull-up / header crossbar + high rear crossbeam with DRAX/Precor corner gussets
    objs.append(make_tube_obj("top_header", [-x_post - 0.03, y_front_post, h_front - 0.04], [x_post + 0.03, y_front_post, h_front - 0.04], 0.064, FRAME_BLACK))
    z_rear_cross = 1.88
    frac_rc = (z_rear_cross - 0.05) / (h_rear - 0.05)
    y_rc = y_rear_bot + frac_rc * (y_rear_top - y_rear_bot)
    objs.append(make_tube_obj("rear_high_cross", [-x_post, y_rc, z_rear_cross], [x_post, y_rc, z_rear_cross], 0.068, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(
            make_tube_obj(
                f"rear_gusset_{tag}",
                [s * x_post, y_rc + 0.02, z_rear_cross - 0.34],
                [s * (x_post - 0.28), y_rc, z_rear_cross],
                0.048,
                FRAME_BLACK,
            )
        )

    # 2. Moving Smith Bar Assembly (exact 33-frame trajectory + index.html plateLoadPlan names)
    bar_parts = []
    # Main 28mm chrome bar spanning between the linear bearing carriages
    bar_parts.append(
        make_cyl_obj(
            "bar",
            [(0.0145, -0.76), (0.0145, 0.76)],
            [0.0, y_bar, z_bar0],
            CHROME,
            axis=0,
            sides=24,
        )
    )

    plate_prof = [
        (0.026, -0.021),
        (0.060, -0.021),
        (0.065, -0.014),
        (0.185, -0.014),
        (0.195, -0.021),
        (0.225, -0.021),
        (0.225, 0.021),
        (0.195, 0.021),
        (0.185, 0.014),
        (0.065, 0.014),
        (0.060, 0.021),
        (0.026, 0.021),
    ]

    for s, tag, slv_name, col_name, p_names in (
        (-1, "l", "loading_sleeve", "plate_collar", ("plate", "plate.001")),
        (1, "r", "loading_sleeve.001", "plate_collar.001", ("plate.002", "plate.003")),
    ):
        xp = s * x_post
        # Machined linear bearing carriage riding on guide_rail
        bar_parts.append(
            make_box_obj(
                "bearing_sleeve" if s < 0 else "bearing_sleeve.001",
                [xp - 0.042, y_bar - 0.042, z_bar0 - 0.095],
                [xp + 0.042, y_bar + 0.042, z_bar0 + 0.095],
                FRAME_DARK,
                bevel=0.008,
            )
        )
        # Disengaged J-hook arm & tip (stops at y_bar + 0.056, clearing rack_tooth at y_bar + 0.065+)
        bar_parts.append(
            make_box_obj(
                "hook_arm" if s < 0 else "hook_arm.001",
                [xp - 0.016, y_bar + 0.018, z_bar0 + 0.020],
                [xp + 0.016, y_bar + 0.054, z_bar0 + 0.046],
                STEEL,
                bevel=0.003,
            )
        )
        bar_parts.append(
            make_box_obj(
                "hook_tip" if s < 0 else "hook_tip.001",
                [xp - 0.016, y_bar + 0.040, z_bar0 + 0.030],
                [xp + 0.016, y_bar + 0.056, z_bar0 + 0.072],
                STEEL,
                bevel=0.003,
            )
        )
        # 50mm Olympic loading sleeve (length 0.36m, from x = ±0.76 to ±1.12)
        slv_mid = s * 0.94
        bar_parts.append(
            make_cyl_obj(
                slv_name,
                [(0.025, -0.18), (0.025, 0.18)],
                [slv_mid, y_bar, z_bar0],
                CHROME,
                axis=0,
                sides=24,
            )
        )
        # Inner sleeve flange collar (part of sleeve, named sleeve_flange_* so collarName skips it)
        bar_parts.append(
            make_cyl_obj(
                f"sleeve_flange_{tag}",
                [(0.026, -0.012), (0.040, -0.012), (0.040, 0.012), (0.026, 0.012)],
                [s * 0.775, y_bar, z_bar0],
                RUBBER,
                axis=0,
                sides=20,
            )
        )
        # Two 20kg plates on each sleeve + outer locking collar (auto-managed by index.html setLoad)
        bar_parts.append(make_cyl_obj(p_names[0], plate_prof, [s * 0.845, y_bar, z_bar0], PLATE_DARK, axis=0, sides=32))
        bar_parts.append(make_cyl_obj(p_names[1], plate_prof, [s * 0.891, y_bar, z_bar0], PLATE_DARK, axis=0, sides=32))
        bar_parts.append(
            make_cyl_obj(
                col_name,
                [(0.026, -0.015), (0.038, -0.015), (0.038, 0.015), (0.026, 0.015)],
                [s * 0.935, y_bar, z_bar0],
                STEEL,
                axis=0,
                sides=20,
            )
        )

    for part in bar_parts:
        objs.append(translate_obj(part, bar_offsets))

    # 3. Commercial Matte-Black Bench (preserving exact original pad top planes!)
    # Base spine & cross-feet
    objs.append(make_tube_obj("bench_spine", [0.0, -0.33, 0.085], [0.0, 0.53, 0.085], 0.068, FRAME_BLACK))
    objs.append(make_tube_obj("bench_foot_front", [-0.26, -0.33, 0.045], [0.26, -0.33, 0.045], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("bench_foot_rear", [-0.26, 0.53, 0.045], [0.26, 0.53, 0.045], 0.060, FRAME_BLACK))
    for fx in (-0.26, 0.26):
        add_foot_pad(objs, f"bf_{'l' if fx < 0 else 'r'}", fx, -0.33, w=0.09, d=0.11, h=0.022)
        add_foot_pad(objs, f"br_{'l' if fx < 0 else 'r'}", fx, 0.53, w=0.09, d=0.11, h=0.022)

    # Seat pad & front support (same for both flat and incline: c=(0, -0.290, 0.395), top=0.440)
    objs.append(make_tube_obj("bench_support_front", [0.0, -0.27, 0.085], [0.0, -0.27, 0.345], 0.064, FRAME_BLACK))
    objs.append(make_box_obj("seat_pad_frame", [-0.11, -0.40, 0.335], [0.11, -0.17, 0.352], FRAME_DARK, bevel=0.003))
    seat_w = 0.30 if incline else 0.27
    objs.append(
        make_box_obj(
            "seat_pad",
            [-seat_w * 0.5, -0.43, 0.350],
            [seat_w * 0.5, -0.15, 0.440],
            PAD_COLOR,
            bevel=0.014,
        )
    )

    if not incline:
        # Flat bench backrest (exact c=(0, +0.245, +0.395), sz=(0.270, 0.770, 0.090))
        objs.append(make_tube_obj("bench_support_rear", [0.0, 0.48, 0.085], [0.0, 0.48, 0.345], 0.064, FRAME_BLACK))
        objs.append(make_tube_obj("back_pad_rail", [0.0, -0.11, 0.325], [0.0, 0.59, 0.325], 0.052, FRAME_DARK))
        objs.append(
            make_box_obj(
                "back_pad",
                [-0.135, -0.14, 0.350],
                [0.135, 0.63, 0.440],
                PAD_COLOR,
                bevel=0.014,
            )
        )
    else:
        # 30 deg Incline bench backrest (exact original rot_x = +30 deg, c=(0, 0.2079, 0.6235))
        back_rot = Rotation.from_euler("x", 30.0, degrees=True).as_matrix()
        back_c = np.array([0.0, 0.2079, 0.6235], dtype=float)
        back_n = back_rot[:, 2]
        # Rear upright + angled adjustment ladder strut supporting backrest
        objs.append(make_tube_obj("bench_support_rear", [0.0, 0.48, 0.085], [0.0, 0.48, 0.70], 0.060, FRAME_BLACK))
        objs.append(make_tube_obj("bench_incline_strut", [0.0, 0.12, 0.085], [0.0, 0.48, 0.68], 0.044, CHROME))
        # Hinge bracket between seat & backrest
        objs.append(make_box_obj("bench_hinge", [-0.055, -0.13, 0.31], [0.055, -0.05, 0.39], FRAME_DARK, bevel=0.004))
        # Backrest steel spine rail & pad
        objs.append(
            make_box_obj(
                "back_pad_rail",
                [-0.028, -0.34, -0.022],
                [0.028, 0.34, 0.022],
                FRAME_DARK,
                bevel=0.003,
                mats=[_mat_identity(back_c - back_n * 0.058, rot_mat=back_rot)],
            )
        )
        objs.append(
            make_box_obj(
                "back_pad",
                [-0.135, -0.375, -0.045],
                [0.135, 0.375, 0.045],
                PAD_COLOR,
                bevel=0.014,
                mats=[_mat_identity(back_c, rot_mat=back_rot)],
            )
        )

    return objs


BUILDERS = {
    "preacher_machine": build_preacher_machine,
    "lat_pulldown~g=mag": build_mag_grip_lat_pulldown,
    "smith_close_grip_bench_press": lambda clip: build_smith_machine(clip, incline=False),
    "smith_incline_bench_press": lambda clip: build_smith_machine(clip, incline=True),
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
            print("Updated data/wgm_manifest.json (removed 4 group-ge keys)")


def main():
    parser = argparse.ArgumentParser(description="Rebuild the 4 group-ge machine clips.")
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
