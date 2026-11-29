"""Rebuild the 6 pulldown machine clips (3 pin water-pump lever, 3 plate Hammer-Strength iso-lateral).

Replaces all old equipment objects in-place with reference-matched geometry whose
grips stay locked to the exact hand trajectories across all 25 frames, and removes
stale WGM/overlay entries for these 6 keys from data/wgm_manifest.json.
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

# Visual palette matching Kyungmin's reference photos
FRAME_BLACK = [0.13, 0.14, 0.16]
FRAME_DARK = [0.22, 0.24, 0.27]
LEVER_RED = [0.72, 0.14, 0.15]
CHROME = [0.76, 0.79, 0.83]
STEEL = [0.54, 0.57, 0.61]
RUBBER = [0.09, 0.10, 0.11]
PAD_COLOR = [0.18, 0.19, 0.22]
STACK_IRON = [0.16, 0.17, 0.19]
PLATE_DARK = [0.15, 0.16, 0.18]
PIN_RED = [0.82, 0.16, 0.16]
CW_DARK = [0.20, 0.22, 0.25]

# Matches discSpecs in tools/viewer3d/index.html: kg -> (diameter_m, thickness_m)
DISC_SPECS = {
    20: (0.450, 0.042),
    15: (0.400, 0.036),
    10: (0.325, 0.027),
    5: (0.230, 0.019),
    2.5: (0.190, 0.015),
    1.25: (0.160, 0.012),
    1: (0.150, 0.010),
}

TARGET_KEYS = [
    "lever_pulldown~m=pin",
    "lever_pulldown~m=pin_single",
    "lever_pulldown~m=plate",
    "lever_pulldown~m=plate_single",
    "pulldown_machine~m=pin",
    "pulldown_machine~m=plate",
]


def _mat_identity(pos=(0.0, 0.0, 0.0), rot_mat=None):
    m = np.eye(4, dtype=float)
    if rot_mat is not None:
        m[:3, :3] = rot_mat.T  # Three.js column-major stored row-by-row (transposed)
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
        p = c_local @ m[:3, :3] + m[3, :3]
        out.append(p)
    return np.asarray(out, dtype=float)


def _extract_grips(clip, grip_prefix, single_arm=False):
    """Extract per-frame (N, 3) left and right grip centers from existing clip objects."""
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    cands = [o for name, o in by_name.items() if name == grip_prefix or name.startswith(grip_prefix + ".")]
    if not cands:
        raise ValueError(f"No grip objects matching {grip_prefix!r} found")
    tracks = [_world_centers(o) for o in cands]
    if single_arm:
        # Active hand is on +x (right hand); idle arm mirrors to -x at f0
        active = max(tracks, key=lambda t: t[0, 0])
        if len(active) == 1:
            active = np.repeat(active, n, axis=0)
        idle_p0 = np.array([-active[0, 0], active[0, 1], active[0, 2]], dtype=float)
        idle = np.repeat(idle_p0[None, :], n, axis=0)
        return idle, active
    left = min(tracks, key=lambda t: t[0, 0])
    right = max(tracks, key=lambda t: t[0, 0])
    if len(left) == 1:
        left = np.repeat(left, n, axis=0)
    if len(right) == 1:
        right = np.repeat(right, n, axis=0)
    return left, right


def make_box_obj(name, mn, mx, color, bevel=0.003, mats=None):
    mn = np.asarray(mn, dtype=float)
    mx = np.asarray(mx, dtype=float)
    center = 0.5 * (mn + mx)
    half = 0.5 * (mx - mn)
    b = min(bevel, float(np.min(half)) * 0.35)
    v, t = make_chamfered_box(-half, half, bevel=b)
    if mats is None:
        mats = [_mat_identity(center)]
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": mats,
    }


def make_cyl_obj(name, profile, center, color, axis=0, sides=24, mats=None):
    """profile: list of (radius, coord_along_axis) tuples."""
    v, t = make_revolved_profile(profile, sides, axis=axis)
    if mats is None:
        mats = [_mat_identity(center)]
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": mats,
    }


def make_tube_obj(name, p0, p1, width, color, bevel=0.003, depth=None):
    """Static chamfered rectangular tube from p0 to p1."""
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
    """Static cylindrical rod from p0 to p1."""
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
    """Rod whose endpoints (p0_seq[t], p1_seq[t]) update every frame (for cables & links)."""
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


def swing_obj(obj, pivot, rots):
    """Rigidly rotate a static object (single matrix in obj['m']) about world pivot by rots."""
    m0 = np.asarray(obj["m"][0], dtype=float).reshape(4, 4)
    p0 = m0[3, :3]
    r0_t = m0[:3, :3]  # stored transposed
    pivot = np.asarray(pivot, dtype=float)
    rel = p0 - pivot
    n = len(rots)
    r_mats = rots.as_matrix()  # (N, 3, 3)
    new_pos = pivot[None, :] + np.einsum("nij,j->ni", r_mats, rel)
    out = np.tile(np.eye(4, dtype=float), (n, 1, 1))
    # New world rot = R_swing @ R_0  => stored transposed = R_0^T @ R_swing^T
    out[:, :3, :3] = np.einsum("ij,nkj->nik", r0_t, r_mats)
    out[:, 3, :3] = new_pos
    obj["m"] = out.reshape(n, 16).tolist()
    return obj


def solve_lever_kinematics(pivot_yz, grip_yz_seq, l_arm, l_clevis):
    """Solve 2-bar rigid linkage in the Y-Z plane.

    Returns:
      tips_yz: (N, 2) lever tip positions at exact distance l_arm from pivot_yz
      angles:  (N,) rigid rotation angles (rad) about +X relative to frame 0
    """
    py, pz = float(pivot_yz[0]), float(pivot_yz[1])
    tips = []
    for gy, gz in grip_yz_seq:
        dy = float(gy) - py
        dz = float(gz) - pz
        d = float(np.hypot(dy, dz))
        if d < abs(l_arm - l_clevis) + 1e-4 or d > (l_arm + l_clevis) - 1e-4:
            raise ValueError(
                f"2-bar linkage unreachable: d={d:.4f}, L_arm={l_arm:.4f}, L_h={l_clevis:.4f}"
            )
        a = (l_arm * l_arm - l_clevis * l_clevis + d * d) / (2.0 * d)
        h = float(np.sqrt(max(0.0, l_arm * l_arm - a * a)))
        my = py + a * dy / d
        mz = pz + a * dz / d
        # Two intersections; pick the upper one (larger z) so clevis hangs down to grip
        c1 = (my - h * dz / d, mz + h * dy / d)
        c2 = (my + h * dz / d, mz - h * dy / d)
        tip = c1 if c1[1] >= c2[1] else c2
        tips.append(tip)
    tips = np.asarray(tips, dtype=float)
    raw_ang = np.unwrap(np.arctan2(tips[:, 1] - pz, tips[:, 0] - py))
    angles = raw_ang - raw_ang[0]
    return tips, angles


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


def add_seat_and_thigh(objs, seat_y, butt_z, thigh_y, thigh_top_z, post_y):
    """Build seat post, contoured seat pad, adjustable thigh post, and twin thigh rollers."""
    seat_top = butt_z - 0.004
    seat_bot = seat_top - 0.068
    # Seat support post from base rail (z=0.04) up to seat plate
    objs.append(make_tube_obj("seat_post", [0.0, seat_y, 0.04], [0.0, seat_y, seat_bot + 0.01], 0.056, FRAME_BLACK))
    objs.append(
        make_box_obj(
            "seat_mount_plate",
            [-0.12, seat_y - 0.12, seat_bot - 0.016],
            [0.12, seat_y + 0.12, seat_bot + 0.004],
            FRAME_DARK,
            bevel=0.003,
        )
    )
    objs.append(
        make_box_obj(
            "seat_pad",
            [-0.18, seat_y - 0.175, seat_bot],
            [0.18, seat_y + 0.175, seat_top],
            PAD_COLOR,
            bevel=0.014,
        )
    )

    # Thigh-hold adjustable post + twin foam rollers
    roller_r = 0.052
    roller_z = thigh_top_z + roller_r + 0.004  # bottom sits 4mm above thigh_top_z
    objs.append(make_tube_obj("thigh_post_outer", [0.0, post_y, 0.04], [0.0, post_y, 0.48], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("thigh_post_inner", [0.0, post_y, 0.44], [0.0, post_y, roller_z + 0.02], 0.040, CHROME))
    # Adjustment pop-pin knob on front/side of thigh post
    objs.append(
        make_cyl_obj(
            "thigh_adjust_pin",
            [(0.008, 0.0), (0.008, 0.032), (0.018, 0.034), (0.018, 0.054)],
            [0.028, post_y, 0.44],
            PIN_RED,
            axis=0,
            sides=16,
        )
    )
    # Horizontal arm from post_y to thigh_y
    objs.append(make_tube_obj("thigh_roller_arm", [0.0, post_y, roller_z], [0.0, thigh_y, roller_z], 0.042, FRAME_BLACK))
    # Crossbar shaft for twin rollers
    objs.append(
        make_cyl_obj(
            "thigh_roller_axle",
            [(0.015, -0.235), (0.015, 0.235)],
            [0.0, thigh_y, roller_z],
            CHROME,
            axis=0,
            sides=16,
        )
    )
    for side, tag in ((-1, "l"), (1, "r")):
        x0, x1 = (side * 0.036, side * 0.225)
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


def add_weight_stack_tower(objs, x_stack, y_stack, lift_seq, pin_side_y=-1.0):
    """Build tall side weight-stack tower with shroud, guide rods, 18 plates, moving pin & rod.

    lift_seq: (N,) vertical lift in meters (>= 0) applied to the top 8 selected plates,
              selector_pin, selector_pin_knob, and selector_rod.
    """
    n = len(lift_seq)
    tower_h = 1.98
    w_x = 0.36  # width along X
    d_y = 0.22  # depth along Y

    # Base and top cap of tower
    objs.append(
        make_box_obj(
            "stack_base",
            [x_stack - w_x * 0.5 - 0.04, y_stack - d_y * 0.5 - 0.05, 0.02],
            [x_stack + w_x * 0.5 + 0.04, y_stack + d_y * 0.5 + 0.05, 0.07],
            FRAME_BLACK,
            bevel=0.004,
        )
    )
    add_foot_pad(objs, "stack_f", x_stack - w_x * 0.45, y_stack - d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_b", x_stack - w_x * 0.45, y_stack + d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_fi", x_stack + w_x * 0.45, y_stack - d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, "stack_bi", x_stack + w_x * 0.45, y_stack + d_y * 0.5, w=0.08, d=0.10)

    objs.append(
        make_box_obj(
            "stack_top_cap",
            [x_stack - w_x * 0.5 - 0.04, y_stack - d_y * 0.5 - 0.04, tower_h - 0.06],
            [x_stack + w_x * 0.5 + 0.04, y_stack + d_y * 0.5 + 0.04, tower_h],
            FRAME_BLACK,
            bevel=0.004,
        )
    )
    # 2 side upright columns
    for s, tag in ((-1, "l"), (1, "r")):
        cx = x_stack + s * (w_x * 0.5 + 0.015)
        objs.append(make_tube_obj(f"stack_col_{tag}", [cx, y_stack, 0.05], [cx, y_stack, tower_h - 0.04], 0.052, FRAME_BLACK))
    # Rear partial shroud panel (keeps front/inner face open so stack & pin are visible)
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
    # Outer side shroud panel (on the outboard side away from x=0)
    out_sign = 1.0 if x_stack > 0 else -1.0
    sx_outer = x_stack + out_sign * (w_x * 0.5 + 0.035)
    objs.append(
        make_box_obj(
            "stack_shroud_outer",
            [sx_outer - 0.007, y_stack - d_y * 0.5, 0.08],
            [sx_outer + 0.007, y_stack + d_y * 0.5, tower_h - 0.07],
            FRAME_DARK,
            bevel=0.002,
        )
    )

    # 2 chrome guide rods
    for s, tag in ((-1, "l"), (1, "r")):
        gx = x_stack + s * 0.115
        objs.append(make_rod_obj(f"guide_rod_{tag}", [gx, y_stack, 0.07], [gx, y_stack, tower_h - 0.06], 0.012, CHROME))

    # 18 weight stack plates (top 8 moving = selected_plate_0..7, bottom 10 resting = rest_plate_0..9)
    n_total = 18
    n_selected = 8
    pitch = 0.050
    thick = 0.043
    pw = 0.30
    pd = 0.165
    bottom_z = 0.14  # center of bottom-most plate
    top_plate_z0 = bottom_z + (n_total - 1) * pitch  # 0.99 m (plenty of lift room up to 1.85 m)

    for i in range(n_total):
        # i=0 is top plate, i=n_total-1 is bottom plate
        zc = top_plate_z0 - i * pitch
        if i < n_selected:
            pos_seq = np.column_stack([
                np.full(n, x_stack),
                np.full(n, y_stack),
                zc + lift_seq,
            ])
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

    # Selector pin in the bottom selected plate (i = n_selected - 1)
    pin_z0 = top_plate_z0 - (n_selected - 1) * pitch
    pin_y0 = y_stack + pin_side_y * (pd * 0.5)
    pin_pos = np.column_stack([np.full(n, x_stack), np.full(n, pin_y0), pin_z0 + lift_seq])
    if pin_side_y > 0:
        shaft_prof = [(0.006, -0.045), (0.006, 0.045)]
        knob_prof = [(0.017, 0.038), (0.017, 0.068)]
    else:
        shaft_prof = [(0.006, -0.045), (0.006, 0.045)]
        knob_prof = [(0.017, -0.068), (0.017, -0.038)]
    objs.append(make_cyl_obj("selector_pin", shaft_prof, [0, 0, 0], CHROME, axis=1, sides=16, mats=_track_mats(pin_pos)))
    objs.append(make_cyl_obj("selector_pin_knob", knob_prof, [0, 0, 0], PIN_RED, axis=1, sides=16, mats=_track_mats(pin_pos)))

    # Selector rod (vertical chrome stem moving with selected plates)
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
    return top_plate_z0 + 0.09


def build_pin_pulldown(clip, cfg):
    """Build water-pump lever pin-loaded pulldown (bilateral or single-arm)."""
    n = len(clip["acts"])
    single = cfg["single_arm"]
    grip_l, grip_r = _extract_grips(clip, cfg["grip_prefix"], single_arm=single)
    pivot_y, pivot_z = cfg["pivot_yz"]
    l_arm = cfg["l_arm"]
    l_clevis = cfg["l_clevis"]
    tail_dir = cfg["tail_dir"]  # +1 means counterweight/tail extends toward +Y

    # Solve right (active) arm kinematics
    tips_r_yz, ang_r = solve_lever_kinematics((pivot_y, pivot_z), grip_r[:, 1:], l_arm, l_clevis)
    rot_r = Rotation.from_euler("x", ang_r)
    if single:
        tips_l_yz = np.repeat(tips_r_yz[:1], n, axis=0)
        ang_l = np.zeros(n, dtype=float)
        rot_l = Rotation.from_euler("x", ang_l)
    else:
        tips_l_yz, ang_l = solve_lever_kinematics((pivot_y, pivot_z), grip_l[:, 1:], l_arm, l_clevis)
        rot_l = Rotation.from_euler("x", ang_l)

    objs = []

    # 1. Base floor frame connecting seat, thigh post, main arch, and side weight stack
    x_stack = cfg["x_stack"]
    y_stack = cfg["y_stack"]
    arch_x = 0.36
    arch_y = pivot_y
    y_front = min(cfg["seat_y"] - 0.16, cfg["post_y"] - 0.14, arch_y - 0.25)
    y_back = max(cfg["seat_y"] + 0.16, cfg["post_y"] + 0.14, arch_y + 0.34, y_stack + 0.14)

    # Central spine rail
    objs.append(make_tube_obj("base_spine", [0.0, y_front, 0.04], [0.0, y_back, 0.04], 0.062, FRAME_BLACK))
    # Rear/arch transverse base beam extending to side weight stack
    x_min_c = min(x_stack - 0.16, -arch_x - 0.10)
    x_max_c = max(x_stack + 0.16, arch_x + 0.10)
    objs.append(make_tube_obj("base_arch_cross", [x_min_c, arch_y, 0.04], [x_max_c, arch_y, 0.04], 0.062, FRAME_BLACK))
    # Front stabilizer foot bar
    objs.append(make_tube_obj("base_front_cross", [-0.34, y_front + 0.06, 0.04], [0.34, y_front + 0.06, 0.04], 0.056, FRAME_BLACK))
    add_foot_pad(objs, "fl", -0.34, y_front + 0.06)
    add_foot_pad(objs, "fr", 0.34, y_front + 0.06)
    add_foot_pad(objs, "al", -arch_x, arch_y)
    add_foot_pad(objs, "ar", arch_x + 0.08, arch_y)
    # Extra floor stabilizer under arch
    objs.append(make_tube_obj("base_arch_side_l", [-arch_x, arch_y - 0.22, 0.04], [-arch_x, arch_y + 0.26, 0.04], 0.054, FRAME_BLACK))
    objs.append(make_tube_obj("base_arch_side_r", [arch_x, arch_y - 0.22, 0.04], [arch_x, arch_y + 0.26, 0.04], 0.054, FRAME_BLACK))
    # Diagonal brace linking stack base to arch
    objs.append(make_tube_obj("base_stack_tie", [x_stack, y_stack, 0.04], [0.0, arch_y, 0.04], 0.056, FRAME_BLACK))

    # 2. Seat & thigh-hold rollers
    add_seat_and_thigh(objs, cfg["seat_y"], cfg["butt_z"], cfg["thigh_y"], cfg["thigh_top_z"], cfg["post_y"])

    # 3. Main inverted-U arch straddling the pivot
    arch_top_z = pivot_z - 0.065
    for s, tag in ((-1, "l"), (1, "r")):
        ux = s * arch_x
        objs.append(make_tube_obj(f"arch_upright_{tag}", [ux, arch_y, 0.04], [ux, arch_y, arch_top_z], 0.066, FRAME_BLACK))
        # Angled rear/front gusset on arch upright
        objs.append(
            make_tube_obj(
                f"arch_gusset_{tag}",
                [ux, arch_y + tail_dir * 0.24, 0.04],
                [ux, arch_y, 0.55],
                0.048,
                FRAME_BLACK,
            )
        )
    objs.append(make_tube_obj("arch_top_beam", [-arch_x - 0.03, arch_y, arch_top_z], [arch_x + 0.03, arch_y, arch_top_z], 0.070, FRAME_BLACK))
    # Pillow-block bearing housings & pivot axle on top of arch
    for bx, tag in ((-0.15, "l"), (0.15, "r")) if not single else ((-0.26, "ll"), (-0.06, "lr"), (0.06, "rl"), (0.26, "rr")):
        objs.append(
            make_box_obj(
                f"pivot_pillow_{tag}",
                [bx - 0.028, pivot_y - 0.045, arch_top_z + 0.01],
                [bx + 0.028, pivot_y + 0.045, pivot_z + 0.036],
                FRAME_DARK,
                bevel=0.005,
            )
        )
    objs.append(
        make_cyl_obj(
            "lever_axle",
            [(0.022, -0.34), (0.022, 0.34)],
            [0.0, pivot_y, pivot_z],
            CHROME,
            axis=0,
            sides=24,
        )
    )

    # 4. Water-pump lever arm(s), V-fork, round counterweight drum, and cable lug
    pivot_3d = np.array([0.0, pivot_y, pivot_z], dtype=float)
    # Cable lug on the counterweight side (r_lug = 0.28 m past pivot)
    lug_y0 = pivot_y + tail_dir * 0.28
    lug_z0 = pivot_z - 0.04
    lug_rel = np.array([0.0, lug_y0 - pivot_y, lug_z0 - pivot_z], dtype=float)
    lug_seq = pivot_3d[None, :] + rot_r.apply(lug_rel)
    if single:
        lug_seq[:, 0] = 0.16

    # Compute exact cable pull distance (lug rises as handles pull down)
    lower_pulley_pos = np.array([lug_seq[0, 0], lug_y0, 0.18], dtype=float)
    seg_lens = np.linalg.norm(lug_seq - lower_pulley_pos[None, :], axis=1)
    lift_seq = np.maximum(0.0, seg_lens - seg_lens[0])

    # Build side weight-stack tower driven by lift_seq
    stack_top_attach_z0 = add_weight_stack_tower(objs, x_stack, y_stack, lift_seq, pin_side_y=cfg["pin_side_y"])

    # Cable path: lug -> lower_arch_pulley -> lower_stack_pulley -> top_stack_pulley -> stack top rod
    stack_low_pulley = np.array([x_stack, y_stack, 0.18], dtype=float)
    stack_top_pulley = np.array([x_stack, y_stack, 1.91], dtype=float)
    stack_rod_top_seq = np.column_stack([
        np.full(n, x_stack),
        np.full(n, y_stack),
        stack_top_attach_z0 + lift_seq,
    ])
    add_pulley(objs, "pulley_arch_low", lower_pulley_pos, radius=0.055, axis=0)
    add_pulley(objs, "pulley_stack_low", stack_low_pulley, radius=0.055, axis=1)
    add_pulley(objs, "pulley_stack_top", stack_top_pulley, radius=0.055, axis=1)
    # Pulley bracket on floor rail
    objs.append(
        make_box_obj(
            "pulley_arch_bracket",
            [lower_pulley_pos[0] - 0.025, lower_pulley_pos[1] - 0.035, 0.05],
            [lower_pulley_pos[0] + 0.025, lower_pulley_pos[1] + 0.035, 0.20],
            FRAME_DARK,
            bevel=0.003,
        )
    )
    objs.append(make_dynamic_rod_obj("cable_lever_drop", lug_seq, np.repeat(lower_pulley_pos[None, :], n, axis=0), 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_base_run", lower_pulley_pos, stack_low_pulley, 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_tower_rise", stack_low_pulley, stack_top_pulley, 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(stack_top_pulley[None, :], n, axis=0), stack_rod_top_seq, 0.0055, RUBBER))

    # Build the water-pump lever arm geometry
    grip_half_len = cfg["grip_half_len"]
    if not single:
        # Bilateral: single central main beam splitting into V-fork + central round counterweight drum
        tip0_y, tip0_z = float(tips_r_yz[0, 0]), float(tips_r_yz[0, 1])
        split_y = pivot_y + 0.22 * (tip0_y - pivot_y)
        split_z = pivot_z + 0.22 * (tip0_z - pivot_z)
        cw_y = pivot_y + tail_dir * 0.35
        cw_z = pivot_z - cfg.get("cw_drop", 0.06)

        # Main central beam from counterweight end through pivot to V-split
        main_beam = make_tube_obj("lever_main_beam", [0.0, cw_y, cw_z], [0.0, split_y, split_z], 0.068, FRAME_DARK, depth=0.082)
        objs.append(swing_obj(main_beam, pivot_3d, rot_r))

        # Pivot hub collar
        hub = make_cyl_obj("lever_pivot_hub", [(0.044, -0.09), (0.044, 0.09)], pivot_3d, STEEL, axis=0, sides=24)
        objs.append(swing_obj(hub, pivot_3d, rot_r))

        # Iconic round counterweight drum on opposite end of water-pump arm
        cw_prof = [
            (0.020, -0.105),
            (0.098, -0.100),
            (0.102, -0.085),
            (0.102, 0.085),
            (0.098, 0.100),
            (0.020, 0.105),
        ]
        cw = make_cyl_obj("counterweight_drum", cw_prof, [0.0, cw_y, cw_z], CW_DARK, axis=0, sides=28)
        objs.append(swing_obj(cw, pivot_3d, rot_r))
        # Chrome end-caps on counterweight drum
        for s, tag in ((-1, "l"), (1, "r")):
            cap = make_cyl_obj(f"counterweight_cap_{tag}", [(0.055, s * 0.104), (0.055, s * 0.112)], [0.0, cw_y, cw_z], CHROME, axis=0, sides=20)
            objs.append(swing_obj(cap, pivot_3d, rot_r))

        # Cable attachment lug bracket on counterweight side
        lug_br = make_tube_obj("lever_cable_lug", [0.0, lug_y0, pivot_z - 0.02], [0.0, lug_y0, lug_z0 - 0.02], 0.030, STEEL)
        objs.append(swing_obj(lug_br, pivot_3d, rot_r))

        # V-fork arms spreading to left & right grip x-positions
        for side, g_seq, t_yz, r_side, g_name in (
            (-1, grip_l, tips_l_yz, rot_l, cfg["grip_prefix"]),
            (1, grip_r, tips_r_yz, rot_r, cfg["grip_prefix"] + ".001"),
        ):
            gx = float(g_seq[0, 0])
            fork_tip = [gx, float(t_yz[0, 0]), float(t_yz[0, 1])]
            fork = make_tube_obj(f"lever_fork_{'l' if side < 0 else 'r'}", [0.0, split_y, split_z], fork_tip, 0.050, FRAME_DARK)
            objs.append(swing_obj(fork, pivot_3d, r_side))
            # Articulated handle clevis connecting rigid lever tip to exact hand grip
            tip_seq = np.column_stack([np.full(n, gx), t_yz[:, 0], t_yz[:, 1]])
            objs.append(make_dynamic_rod_obj(f"handle_clevis_{'l' if side < 0 else 'r'}", tip_seq, g_seq, 0.013, STEEL))
            # Black rubber grip cylinder centered on exact hand trajectory
            g_prof = [
                (0.016, -grip_half_len),
                (0.022, -grip_half_len + 0.008),
                (0.022, grip_half_len - 0.008),
                (0.016, grip_half_len),
            ]
            objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=_track_mats(g_seq)))
    else:
        # Single-arm: two independent water-pump half-arms (right active, left parked at f0)
        for side, g_seq, t_yz, r_side, is_active, g_name in (
            (-1, grip_l, tips_l_yz, rot_l, False, "idle_grip_bar"),
            (1, grip_r, tips_r_yz, rot_r, True, cfg["grip_prefix"]),
        ):
            tag = "r" if side > 0 else "l"
            arm_x = side * 0.16
            gx = float(g_seq[0, 0])
            cw_y = pivot_y + tail_dir * 0.35
            cw_z = pivot_z - cfg.get("cw_drop", 0.06)
            tip0 = [gx, float(t_yz[0, 0]), float(t_yz[0, 1])]
            piv_s = np.array([arm_x, pivot_y, pivot_z], dtype=float)
            mid_y = pivot_y + 0.30 * (tip0[1] - pivot_y)
            mid_z = pivot_z + 0.30 * (tip0[2] - pivot_z)

            beam_rear = make_tube_obj(f"lever_beam_rear_{tag}", [arm_x, cw_y, cw_z], [arm_x, mid_y, mid_z], 0.056, FRAME_DARK)
            beam_front = make_tube_obj(f"lever_beam_front_{tag}", [arm_x, mid_y, mid_z], tip0, 0.048, FRAME_DARK)
            hub = make_cyl_obj(f"lever_hub_{tag}", [(0.038, -0.055), (0.038, 0.055)], piv_s, STEEL, axis=0, sides=20)
            cw = make_cyl_obj(
                f"counterweight_{tag}",
                [(0.018, -0.068), (0.088, -0.064), (0.088, 0.064), (0.018, 0.068)],
                [arm_x, cw_y, cw_z],
                CW_DARK,
                axis=0,
                sides=24,
            )
            if is_active:
                objs.append(swing_obj(beam_rear, piv_s, r_side))
                objs.append(swing_obj(beam_front, piv_s, r_side))
                objs.append(swing_obj(hub, piv_s, r_side))
                objs.append(swing_obj(cw, piv_s, r_side))
                tip_seq = np.column_stack([np.full(n, gx), t_yz[:, 0], t_yz[:, 1]])
                objs.append(make_dynamic_rod_obj(f"handle_clevis_{tag}", tip_seq, g_seq, 0.013, STEEL))
                g_mats = _track_mats(g_seq)
            else:
                # Parked completely still at f0 (single matrix)
                objs.extend([beam_rear, beam_front, hub, cw])
                objs.append(make_rod_obj(f"handle_clevis_{tag}", tip0, g_seq[0], 0.013, STEEL))
                g_mats = [_mat_identity(g_seq[0])]
            g_prof = [
                (0.016, -grip_half_len),
                (0.022, -grip_half_len + 0.008),
                (0.022, grip_half_len - 0.008),
                (0.016, grip_half_len),
            ]
            objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=g_mats))

    return objs


def build_plate_pulldown(clip, cfg):
    """Build Hammer-Strength iso-lateral plate-loaded pulldown (bilateral or single-arm)."""
    n = len(clip["acts"])
    single = cfg["single_arm"]
    grip_l, grip_r = _extract_grips(clip, cfg["grip_prefix"], single_arm=single)
    pivot_y, pivot_z = cfg["pivot_yz"]
    l_arm = cfg["l_arm"]
    l_clevis = cfg["l_clevis"]
    tail_dir = cfg["tail_dir"]  # +1 means plate horns extend toward +Y past tower

    tips_r_yz, ang_r = solve_lever_kinematics((pivot_y, pivot_z), grip_r[:, 1:], l_arm, l_clevis)
    rot_r = Rotation.from_euler("x", ang_r)
    if single:
        tips_l_yz = np.repeat(tips_r_yz[:1], n, axis=0)
        rot_l = Rotation.from_euler("x", np.zeros(n, dtype=float))
    else:
        tips_l_yz, ang_l = solve_lever_kinematics((pivot_y, pivot_z), grip_l[:, 1:], l_arm, l_clevis)
        rot_l = Rotation.from_euler("x", ang_l)

    objs = []

    # 1. Low black Hammer-Strength H/trapezoid base frame with wide floor feet
    tower_x = 0.33
    tower_y_front = pivot_y - 0.14
    tower_y_back = pivot_y + 0.30
    y_min = min(cfg["seat_y"] - 0.16, cfg["post_y"] - 0.14, tower_y_front - 0.10)
    y_max = max(cfg["seat_y"] + 0.16, cfg["post_y"] + 0.14, tower_y_back + 0.12)

    # Central spine rail
    objs.append(make_tube_obj("base_spine", [0.0, y_min, 0.04], [0.0, y_max, 0.04], 0.064, FRAME_BLACK))
    # Wide outer side rails forming Hammer-Strength base footprint
    for s, tag in ((-1, "l"), (1, "r")):
        ox = s * 0.48
        objs.append(make_tube_obj(f"base_side_{tag}", [ox, tower_y_front - 0.12, 0.04], [ox, tower_y_back + 0.10, 0.04], 0.060, FRAME_BLACK))
        add_foot_pad(objs, f"sf_{tag}", ox, tower_y_front - 0.12, w=0.10, d=0.14)
        add_foot_pad(objs, f"sb_{tag}", ox, tower_y_back + 0.10, w=0.10, d=0.14)
    # Transverse base crossbeams
    objs.append(make_tube_obj("base_cross_front", [-0.48, tower_y_front - 0.06, 0.04], [0.48, tower_y_front - 0.06, 0.04], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_back", [-0.48, tower_y_back + 0.04, 0.04], [0.48, tower_y_back + 0.04, 0.04], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_seat_cross", [-0.32, y_min + 0.06, 0.04], [0.32, y_min + 0.06, 0.04], 0.054, FRAME_BLACK))
    add_foot_pad(objs, "seat_l", -0.32, y_min + 0.06)
    add_foot_pad(objs, "seat_r", 0.32, y_min + 0.06)

    # 2. Seat & front thigh-hold rollers
    add_seat_and_thigh(objs, cfg["seat_y"], cfg["butt_z"], cfg["thigh_y"], cfg["thigh_top_z"], cfg["post_y"])

    # 3. Upright black A-frame / ladder tower with spare plate storage horns
    top_z = pivot_z
    for s, tag in ((-1, "l"), (1, "r")):
        tx = s * tower_x
        # Front leg of A-frame rising slightly angled inward from base to top pivot
        objs.append(make_tube_obj(f"tower_leg_front_{tag}", [s * 0.44, tower_y_front - 0.06, 0.04], [tx, pivot_y, top_z], 0.064, FRAME_BLACK))
        # Rear leg of A-frame rising from rear base to top pivot
        objs.append(make_tube_obj(f"tower_leg_back_{tag}", [s * 0.44, tower_y_back + 0.04, 0.04], [tx, pivot_y, top_z], 0.064, FRAME_BLACK))
        # Mid horizontal side strut inside the A
        objs.append(make_tube_obj(f"tower_side_mid_{tag}", [s * 0.39, tower_y_front + 0.02, 0.68], [s * 0.39, tower_y_back - 0.04, 0.68], 0.048, FRAME_BLACK))
        # Top bearing housing block
        objs.append(
            make_box_obj(
                f"tower_bearing_{tag}",
                [tx - 0.055, pivot_y - 0.055, top_z - 0.055],
                [tx + 0.055, pivot_y + 0.055, top_z + 0.055],
                FRAME_DARK,
                bevel=0.008,
            )
        )
        # Spare plate storage horns (2 heights per side) with fixed colorful bumper plates
        # Named stored_plate_<kg>kg_<n> so viewer3d paints them with real discSpecs & printed faces while excluding them from setLoad.
        storage_mix = {
            ("l", 0): [20, 20, 15],
            ("r", 0): [20, 15, 15],
            ("l", 1): [10, 10, 5],
            ("r", 1): [10, 5, 2.5],
        }
        for h_idx, (hz, hy) in enumerate([(0.44, tower_y_back - 0.02), (0.88, tower_y_back - 0.09)]):
            hx = s * (0.44 - (0.44 - tower_x) * (hz / top_z))
            horn_end_x = hx + s * 0.25
            objs.append(make_rod_obj(f"storage_horn_{tag}_{h_idx}", [hx, hy, hz], [horn_end_x, hy, hz], 0.024, CHROME))
            objs.append(
                make_cyl_obj(
                    f"storage_flange_{tag}_{h_idx}",
                    [(0.042, -0.006), (0.042, 0.006)],
                    [hx + s * 0.038, hy, hz],
                    RUBBER,
                    axis=0,
                    sides=20,
                )
            )
            offset = 0.046
            for p_idx, kg in enumerate(storage_mix[(tag, h_idx)]):
                diam, thick = DISC_SPECS[kg]
                plate_r = diam * 0.5
                px = hx + s * (offset + thick * 0.5)
                p_prof = [
                    (0.026, -thick * 0.5),
                    (plate_r, -thick * 0.5),
                    (plate_r, thick * 0.5),
                    (0.026, thick * 0.5),
                ]
                kg_str = f"{kg:g}"
                objs.append(
                    make_cyl_obj(
                        f"stored_plate_{kg_str}kg_{tag}_{h_idx}_{p_idx}",
                        p_prof,
                        [px, hy, hz],
                        PLATE_DARK,
                        axis=0,
                        sides=28,
                    )
                )
                offset += thick + 0.003

    # Ladder crossbeams joining left and right rear A-frame legs flush
    for idx, cz in enumerate([0.44, 0.90, top_z - 0.08]):
        frac = (cz - 0.04) / max(0.01, top_z - 0.04)
        half_x = 0.44 + (tower_x - 0.44) * frac
        cy = (tower_y_back + 0.04) + (pivot_y - (tower_y_back + 0.04)) * frac
        objs.append(make_tube_obj(f"tower_rung_{idx}", [-half_x, cy, cz], [half_x, cy, cz], 0.052, FRAME_BLACK))

    # 4. Two independent RED iso-lateral lever arms, each with its own pivot, grip, plate_horn, loaded_plate, and collar
    grip_half_len = cfg["grip_half_len"]
    for side, g_seq, t_yz, r_side, is_active, suffix, g_name in (
        (-1, grip_l, tips_l_yz, rot_l, not single, ".001" if not single else "_idle", cfg["grip_prefix"] + ".001" if not single else "idle_grip_bar"),
        (1, grip_r, tips_r_yz, rot_r, True, "", cfg["grip_prefix"]),
    ):
        tag = "r" if side > 0 else "l"
        arm_x = side * (tower_x + 0.075)  # sits cleanly outboard of tower bearing
        gx = float(g_seq[0, 0])
        piv_s = np.array([arm_x, pivot_y, pivot_z], dtype=float)

        # Chrome pivot axle stub through tower bearing into arm hub
        objs.append(
            make_cyl_obj(
                f"pivot_axle_{tag}",
                [(0.024, -0.095), (0.024, 0.095)],
                [side * tower_x, pivot_y, pivot_z],
                CHROME,
                axis=0,
                sides=20,
            )
        )

        # Red lever arm path: tail (plate horn end) -> pivot -> arched elbow -> handle tip
        tail_y = pivot_y + tail_dir * 0.30
        tail_z = pivot_z - cfg.get("tail_drop", 0.18)
        tip0_y, tip0_z = float(t_yz[0, 0]), float(t_yz[0, 1])
        # Slight upward arch elbow halfway toward the handle for authentic Hammer-Strength curve
        elbow_y = pivot_y + 0.46 * (tip0_y - pivot_y)
        elbow_z = pivot_z + 0.46 * (tip0_z - pivot_z) + 0.12
        elbow_x = arm_x + 0.5 * (gx - arm_x)

        arm_hub = make_cyl_obj(f"arm_hub_{tag}", [(0.048, -0.045), (0.048, 0.045)], piv_s, LEVER_RED, axis=0, sides=24)
        arm_tail = make_tube_obj(f"arm_tail_{tag}", [arm_x, tail_y, tail_z], piv_s, 0.060, LEVER_RED, depth=0.072)
        arm_upper = make_tube_obj(f"arm_upper_{tag}", piv_s, [elbow_x, elbow_y, elbow_z], 0.056, LEVER_RED, depth=0.066)
        arm_fore = make_tube_obj(f"arm_fore_{tag}", [elbow_x, elbow_y, elbow_z], [gx, tip0_y, tip0_z], 0.050, LEVER_RED, depth=0.058)
        arm_elbow = make_cyl_obj(f"arm_elbow_{tag}", [(0.032, -0.032), (0.032, 0.032)], [elbow_x, elbow_y, elbow_z], LEVER_RED, axis=0, sides=20)

        # Chrome loading horn (plate_horn / plate_horn.001) pointing outward along ±X
        horn_len = 0.28
        horn_start_x = arm_x + side * 0.032
        horn_mid_x = horn_start_x + side * (horn_len * 0.5)
        horn_prof = [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)]
        horn_name = "plate_horn" + suffix if is_active else "idle_plate_horn"
        plate_horn = make_cyl_obj(horn_name, horn_prof, [horn_mid_x, tail_y, tail_z], CHROME, axis=0, sides=24)

        # Bumper stop flange at base of horn
        flange = make_cyl_obj(
            f"horn_flange_{tag}",
            [(0.044, -0.012), (0.044, 0.012)],
            [horn_start_x + side * 0.014, tail_y, tail_z],
            RUBBER,
            axis=0,
            sides=20,
        )

        # 20 kg Olympic plate (diameter 0.450 m, thick 0.042 m) on the loading horn
        plate_x = horn_start_x + side * 0.055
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
        plate_name = ("loaded_plate" + suffix) if is_active else "stored_plate_20kg_idle"
        loaded_plate = make_cyl_obj(plate_name, plate_prof, [plate_x, tail_y, tail_z], PLATE_DARK, axis=0, sides=32)

        # Locking collar just outboard of the plate
        collar_x = plate_x + side * 0.040
        collar_name = ("collar" + suffix) if is_active else "idle_collar"
        collar = make_cyl_obj(collar_name, [(0.026, -0.016), (0.036, -0.016), (0.036, 0.016), (0.026, 0.016)], [collar_x, tail_y, tail_z], STEEL, axis=0, sides=20)

        moving_parts = [arm_hub, arm_tail, arm_upper, arm_elbow, arm_fore, plate_horn, flange, loaded_plate, collar]
        if is_active:
            for part in moving_parts:
                objs.append(swing_obj(part, piv_s, r_side))
            tip_seq = np.column_stack([np.full(n, gx), t_yz[:, 0], t_yz[:, 1]])
            objs.append(make_dynamic_rod_obj(f"handle_clevis_{tag}", tip_seq, g_seq, 0.013, STEEL))
            g_mats = _track_mats(g_seq)
        else:
            # Idle left arm stays parked cleanly at f0
            objs.extend(moving_parts)
            objs.append(make_rod_obj(f"handle_clevis_{tag}", [gx, tip0_y, tip0_z], g_seq[0], 0.013, STEEL))
            g_mats = [_mat_identity(g_seq[0])]

        g_prof = [
            (0.016, -grip_half_len),
            (0.022, -grip_half_len + 0.008),
            (0.022, grip_half_len - 0.008),
            (0.016, grip_half_len),
        ]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=g_mats))

    return objs


CONFIGS = {
    "lever_pulldown~m=pin": dict(
        kind="pin",
        single_arm=False,
        grip_prefix="grip_bar",
        grip_half_len=0.068,
        seat_y=-0.70,
        butt_z=0.436,
        thigh_y=-0.43,
        thigh_top_z=0.647,
        post_y=-0.26,
        pivot_yz=(0.20, 1.38),
        l_arm=0.785,
        l_clevis=0.145,
        tail_dir=1.0,
        x_stack=0.76,
        y_stack=0.22,
        pin_side_y=-1.0,
    ),
    "lever_pulldown~m=pin_single": dict(
        kind="pin",
        single_arm=True,
        grip_prefix="grip_bar",
        grip_half_len=0.068,
        seat_y=-0.70,
        butt_z=0.436,
        thigh_y=-0.43,
        thigh_top_z=0.647,
        post_y=-0.26,
        pivot_yz=(0.20, 1.38),
        l_arm=0.785,
        l_clevis=0.145,
        tail_dir=1.0,
        x_stack=0.76,
        y_stack=0.22,
        pin_side_y=-1.0,
    ),
    "pulldown_machine~m=pin": dict(
        cw_drop=0.18,
        kind="pin",
        single_arm=False,
        grip_prefix="neutral_grip",
        grip_half_len=0.092,
        seat_y=0.06,
        butt_z=0.442,
        thigh_y=-0.24,
        thigh_top_z=0.690,
        post_y=-0.44,
        pivot_yz=(0.26, 1.52),
        l_arm=0.725,
        l_clevis=0.145,
        tail_dir=1.0,
        x_stack=-0.74,
        y_stack=0.42,
        pin_side_y=-1.0,
    ),
    "lever_pulldown~m=plate": dict(
        kind="plate",
        single_arm=False,
        grip_prefix="grip_bar",
        grip_half_len=0.068,
        seat_y=-0.70,
        butt_z=0.436,
        thigh_y=-0.43,
        thigh_top_z=0.647,
        post_y=-0.26,
        pivot_yz=(0.20, 1.38),
        l_arm=0.785,
        l_clevis=0.145,
        tail_dir=1.0,
    ),
    "lever_pulldown~m=plate_single": dict(
        kind="plate",
        single_arm=True,
        grip_prefix="grip_bar",
        grip_half_len=0.068,
        seat_y=-0.70,
        butt_z=0.436,
        thigh_y=-0.43,
        thigh_top_z=0.647,
        post_y=-0.26,
        pivot_yz=(0.20, 1.38),
        l_arm=0.785,
        l_clevis=0.145,
        tail_dir=1.0,
    ),
    "pulldown_machine~m=plate": dict(
        tail_drop=0.28,
        kind="plate",
        single_arm=False,
        grip_prefix="neutral_grip",
        grip_half_len=0.092,
        seat_y=0.06,
        butt_z=0.442,
        thigh_y=-0.24,
        thigh_top_z=0.690,
        post_y=-0.44,
        pivot_yz=(0.26, 1.52),
        l_arm=0.725,
        l_clevis=0.145,
        tail_dir=1.0,
    ),
}


def process_viewer_dir(viewer_dir: Path):
    data_dir = viewer_dir / "data"
    for key in TARGET_KEYS:
        clip_path = data_dir / f"{key}.json"
        if not clip_path.exists():
            raise FileNotFoundError(f"Missing clip JSON: {clip_path}")
        clip = json.loads(clip_path.read_text(encoding="utf-8"))
        cfg = CONFIGS[key]
        if cfg["kind"] == "pin":
            new_objs = build_pin_pulldown(clip, cfg)
        else:
            new_objs = build_plate_pulldown(clip, cfg)
        clip["objects"] = new_objs
        clip_path.write_text(json.dumps(clip, separators=(",", ":")), encoding="utf-8")
        print(f"Rebuilt {key}: {len(new_objs)} objects")

        # Delete stale .wgm so viewer loads the newly built JSON directly
        wgm_path = data_dir / f"{key}.wgm"
        if wgm_path.exists():
            wgm_path.unlink()
            print(f"  Removed stale {wgm_path.name}")

    # Clean stale entries from data/wgm_manifest.json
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
            print("Updated data/wgm_manifest.json (removed 6 pulldown keys)")


def main():
    parser = argparse.ArgumentParser(description="Rebuild the 6 pulldown machine clips.")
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
