"""Rebuild the 5 group-GC shoulder machine clips:
  1. machine_shoulder_press       -> shoulder_press_machine~m=pin (Precor Vitality pin-loaded)
  2. machine_shoulder_press_plate -> shoulder_press_machine       (Hammer Strength Iso-Lateral plate-loaded)
  3. machine_reverse_fly          -> pec_deck~m=reverse           (DRAX Pec & Rear Deltoid)
  4. viking_press                 -> viking_press                 (Gymleco Viking Press)
  5. smith_seated_shoulder_press  -> smith_seated_shoulder_press  (surgical unlatched hooks + grounded shoes)

Replaces wrong equipment objects in-place (never hides originals), locks grips to exact
original hand trajectories across all frames, and cleans stale WGM/overlay entries for
rebuilt clips from data/wgm_manifest.json.
"""

from __future__ import annotations

import argparse
import copy
import json
import shutil
import sys
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "viewer3d"))

from part_catalog import make_chamfered_box, make_revolved_profile

# Visual palette matching reference photos
FRAME_BLACK = [0.13, 0.14, 0.16]
FRAME_DARK = [0.22, 0.24, 0.27]
SHROUD_GREY = [0.26, 0.28, 0.31]
LEVER_RED = [0.72, 0.14, 0.15]
CHROME = [0.76, 0.79, 0.83]
STEEL = [0.54, 0.57, 0.61]
RUBBER = [0.09, 0.10, 0.11]
PAD_COLOR = [0.18, 0.19, 0.22]
STACK_IRON = [0.16, 0.17, 0.19]
PLATE_DARK = [0.15, 0.16, 0.18]
PIN_RED = [0.82, 0.16, 0.16]
ACCENT_YELLOW = [0.88, 0.68, 0.10]
CW_DARK = [0.20, 0.22, 0.25]

REBUILT_KEYS = [
    "shoulder_press_machine~m=pin",
    "shoulder_press_machine",
    "pec_deck~m=reverse",
    "viking_press",
]
SMITH_KEY = "smith_seated_shoulder_press"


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


def make_box_obj(name, mn, mx, color, bevel=0.003, mats=None):
    mn = np.asarray(mn, dtype=float)
    mx = np.asarray(mx, dtype=float)
    center = 0.5 * (mn + mx)
    half = 0.5 * (mx - mn)
    b = min(bevel, float(np.min(half)) * 0.35)
    v, t = make_chamfered_box(-half, half, bevel=b)
    if mats is None:
        mats = [_mat_identity(center)]
    return {"name": name, "verts": v.ravel().tolist(), "tris": t.tolist(), "color": color, "m": mats}


def make_cyl_obj(name, profile, center, color, axis=0, sides=24, mats=None):
    v, t = make_revolved_profile(profile, sides, axis=axis)
    if mats is None:
        mats = [_mat_identity(center)]
    return {"name": name, "verts": v.ravel().tolist(), "tris": t.tolist(), "color": color, "m": mats}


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
    return {"name": name, "verts": v.ravel().tolist(), "tris": t.tolist(), "color": color, "m": [_mat_identity(p0, axes)]}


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
    return {"name": name, "verts": v.ravel().tolist(), "tris": t.tolist(), "color": color, "m": [_mat_identity(p0, axes)]}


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
    return {"name": name, "verts": v.ravel().tolist(), "tris": t.tolist(), "color": color, "m": mats}


def swing_obj(obj, pivot, rots):
    """Rigidly rotate a static object about world pivot by rots (N-frame Rotation)."""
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


def add_foot_pad(objs, prefix, x, y, w=0.095, d=0.14, h=0.025):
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


def add_weight_stack_tower(objs, x_stack, y_stack, lift_seq, tower_h=1.94, pin_side_y=-1.0, shroud_sides=("back", "outer")):
    """Build commercial 18-plate weight-stack tower with viewer-recognized part names."""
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
    for sx, sy, tag in ((-1, -1, "fl"), (-1, 1, "bl"), (1, -1, "fr"), (1, 1, "br")):
        add_foot_pad(objs, f"stack_{tag}", x_stack + sx * (w_x * 0.48), y_stack + sy * (d_y * 0.52), w=0.08, d=0.10)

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
        cx = x_stack + s * (w_x * 0.5 + 0.016)
        objs.append(make_tube_obj(f"stack_col_{tag}", [cx, y_stack, 0.05], [cx, y_stack, tower_h - 0.04], 0.052, FRAME_BLACK))

    if "back" in shroud_sides:
        shroud_y = y_stack - pin_side_y * (d_y * 0.5 + 0.026)
        objs.append(
            make_box_obj(
                "stack_shroud_back",
                [x_stack - w_x * 0.5 - 0.01, shroud_y - 0.008, 0.08],
                [x_stack + w_x * 0.5 + 0.01, shroud_y + 0.008, tower_h - 0.07],
                SHROUD_GREY,
                bevel=0.002,
            )
        )
    if "outer" in shroud_sides:
        out_sign = 1.0 if x_stack > 0 else -1.0
        sx_outer = x_stack + out_sign * (w_x * 0.5 + 0.036)
        objs.append(
            make_box_obj(
                "stack_shroud_outer",
                [sx_outer - 0.007, y_stack - d_y * 0.5, 0.08],
                [sx_outer + 0.007, y_stack + d_y * 0.5, tower_h - 0.07],
                SHROUD_GREY,
                bevel=0.002,
            )
        )
    if "both_sides" in shroud_sides:
        for s, tag in ((-1, "l"), (1, "r")):
            sx_side = x_stack + s * (w_x * 0.5 + 0.036)
            objs.append(
                make_box_obj(
                    f"stack_shroud_{tag}",
                    [sx_side - 0.007, y_stack - d_y * 0.5, 0.08],
                    [sx_side + 0.007, y_stack + d_y * 0.5, tower_h - 0.07],
                    SHROUD_GREY,
                    bevel=0.002,
                )
            )
    if "front_slotted" in shroud_sides:
        fy = y_stack + pin_side_y * (d_y * 0.5 + 0.024)
        for s, tag in ((-1, "l"), (1, "r")):
            x0 = x_stack + s * 0.055
            x1 = x_stack + s * (w_x * 0.5 + 0.01)
            objs.append(
                make_box_obj(
                    f"stack_shroud_front_{tag}",
                    [min(x0, x1), fy - 0.007, 0.08],
                    [max(x0, x1), fy + 0.007, tower_h - 0.07],
                    SHROUD_GREY,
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
    objs.append(make_cyl_obj("selector_pin_knob", knob_prof, [0, 0, 0], ACCENT_YELLOW, axis=1, sides=16, mats=_track_mats(pin_pos)))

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


def add_shoulder_press_seat_and_back(objs):
    """Shared ergonomic seat + angled backrest + headrest matching the shoulder_press_machine human pose."""
    # Human butt_z = 0.489, pelvis y = +0.049; back y = 0.151 at z=0.75, 0.224 at z=1.10
    seat_top = 0.484
    seat_bot = seat_top - 0.065
    seat_y = 0.04
    objs.append(make_tube_obj("seat_post_outer", [0.0, seat_y, 0.04], [0.0, seat_y, 0.31], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("seat_post_inner", [0.0, seat_y, 0.28], [0.0, seat_y, seat_bot + 0.01], 0.040, CHROME))
    objs.append(
        make_cyl_obj(
            "seat_adjust_knob",
            [(0.008, 0.0), (0.008, 0.036), (0.018, 0.038), (0.018, 0.065)],
            [0.028, seat_y, 0.29],
            ACCENT_YELLOW,
            axis=0,
            sides=16,
        )
    )
    objs.append(
        make_box_obj(
            "seat_mount_plate",
            [-0.12, seat_y - 0.13, seat_bot - 0.015],
            [0.12, seat_y + 0.13, seat_bot + 0.004],
            FRAME_DARK,
            bevel=0.003,
        )
    )
    objs.append(
        make_box_obj(
            "seat_pad",
            [-0.185, seat_y - 0.18, seat_bot],
            [0.185, seat_y + 0.18, seat_top],
            PAD_COLOR,
            bevel=0.014,
        )
    )

    # Angled backrest: bottom at (y=0.145, z=0.61), top at (y=0.285, z=1.24) => tilt ~12.5 deg back
    p_bot = np.array([0.0, 0.145, 0.61])
    p_top = np.array([0.0, 0.285, 1.24])
    back_vec = p_top - p_bot
    back_len = float(np.linalg.norm(back_vec))
    up_dir = back_vec / back_len
    right_dir = np.array([1.0, 0.0, 0.0])
    # Front normal faces -Y (toward user), back normal faces +Y
    back_norm = np.cross(up_dir, right_dir)
    back_norm /= np.linalg.norm(back_norm)
    if back_norm[1] < 0:
        back_norm = -back_norm
    rot_back = np.column_stack((right_dir, back_norm, up_dir))

    pad_thick = 0.068
    back_mid = 0.5 * (p_bot + p_top) + back_norm * (pad_thick * 0.5 + 0.008)
    v, t = make_chamfered_box(
        np.array([-0.145, -pad_thick * 0.5, -back_len * 0.5]),
        np.array([0.145, pad_thick * 0.5, back_len * 0.5]),
        bevel=0.014,
    )
    objs.append({"name": "back_pad", "verts": v.ravel().tolist(), "tris": t.tolist(), "color": PAD_COLOR, "m": [_mat_identity(back_mid, rot_back)]})

    # Headrest cushion above backrest
    hr_center = p_top + up_dir * 0.085 + back_norm * (pad_thick * 0.5 + 0.010)
    vh, th = make_chamfered_box(np.array([-0.105, -0.032, -0.068]), np.array([0.105, 0.032, 0.068]), bevel=0.012)
    objs.append({"name": "headrest_pad", "verts": vh.ravel().tolist(), "tris": th.tolist(), "color": PAD_COLOR, "m": [_mat_identity(hr_center, rot_back)]})

    # Steel backrest spine behind pad running down to base spine
    spine_top = p_top + back_norm * (pad_thick + 0.035)
    spine_bot = np.array([0.0, 0.16, 0.04])
    objs.append(make_tube_obj("back_spine", spine_bot, spine_top, 0.056, FRAME_BLACK))
    # Two mounting brackets joining spine to back_pad
    for frac, tag in ((0.25, "lo"), (0.78, "hi")):
        q_pad = p_bot + up_dir * (back_len * frac) + back_norm * (pad_thick + 0.006)
        q_sp = spine_bot + (spine_top - spine_bot) * (0.45 + 0.45 * frac)
        objs.append(make_tube_obj(f"back_mount_{tag}", q_sp, q_pad, 0.034, FRAME_DARK))


def _shoulder_press_grips_and_angles(src_clip, pivot_yz):
    by_name = {o["name"]: o for o in src_clip["objects"]}
    grip_r = _world_centers(by_name["grip.003"])  # x = -0.461
    grip_l = _world_centers(by_name["grip.004"])  # x = +0.461
    py, pz = float(pivot_yz[0]), float(pivot_yz[1])
    # Vector from pivot to grip points in -Y; compute elevation angle upward
    ang = np.unwrap(np.arctan2(grip_l[:, 2] - pz, py - grip_l[:, 1]))
    d_ang = ang - ang[0]  # positive as grip rises
    # Right-hand rule: rotating (-Y) upward (+Z) is negative angle about +X
    rots = Rotation.from_euler("x", -d_ang)
    return grip_l, grip_r, d_ang, rots


def build_shoulder_press_pin(src_clip):
    """Build Precor Vitality pin-loaded shoulder press (shoulder_press_machine~m=pin)."""
    n = len(src_clip["acts"])
    pivot_y, pivot_z = 0.90, 1.43
    pivot_3d = np.array([0.0, pivot_y, pivot_z], dtype=float)
    grip_l, grip_r, d_ang, rots = _shoulder_press_grips_and_angles(src_clip, (pivot_y, pivot_z))

    objs = []
    x_stack = -0.82
    y_stack = 0.34

    # 1. Fixed floor frame & rear upright column
    objs.append(make_tube_obj("base_spine", [0.0, -0.24, 0.04], [0.0, 0.96, 0.04], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_cross", [-0.30, -0.22, 0.04], [0.30, -0.22, 0.04], 0.056, FRAME_BLACK))
    add_foot_pad(objs, "fl", -0.30, -0.22)
    add_foot_pad(objs, "fr", 0.30, -0.22)
    objs.append(make_tube_obj("base_rear_cross", [-0.30, 0.92, 0.04], [0.30, 0.92, 0.04], 0.056, FRAME_BLACK))
    add_foot_pad(objs, "rl", -0.30, 0.92)
    add_foot_pad(objs, "rr", 0.30, 0.92)

    # Tie beams to side weight-stack tower (bottom + mid)
    objs.append(make_tube_obj("tower_tie_bot", [x_stack + 0.16, y_stack, 0.04], [0.0, y_stack, 0.04], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("tower_tie_rear", [x_stack + 0.16, y_stack + 0.10, 0.04], [0.0, pivot_y, 0.04], 0.052, FRAME_BLACK))
    objs.append(make_tube_obj("tower_tie_mid", [x_stack + 0.16, y_stack, 0.96], [0.0, pivot_y, 0.96], 0.056, FRAME_BLACK))

    # Rear vertical column rising to top pivot bearing
    objs.append(make_tube_obj("rear_column", [0.0, pivot_y, 0.04], [0.0, pivot_y, pivot_z - 0.04], 0.072, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(
            make_box_obj(
                f"pivot_pillow_{tag}",
                [s * 0.11 - 0.024, pivot_y - 0.045, pivot_z - 0.055],
                [s * 0.11 + 0.024, pivot_y + 0.045, pivot_z + 0.045],
                FRAME_DARK,
                bevel=0.005,
            )
        )
    objs.append(make_cyl_obj("pivot_axle", [(0.020, -0.16), (0.020, 0.16)], pivot_3d, CHROME, axis=0, sides=20))

    # 2. Seat & backrest
    add_shoulder_press_seat_and_back(objs)

    # 3. Cable lug forward of pivot so pressing UP lifts the weight stack UP
    lug_local = np.array([0.0, -0.44, -0.10])  # at y=0.46, z=1.33
    lug_seq = pivot_3d[None, :] + rots.apply(lug_local)
    low_pulley_pos = np.array([0.0, float(lug_seq[0, 1]), 0.16])
    seg_lens = np.linalg.norm(lug_seq - low_pulley_pos[None, :], axis=1)
    lift_seq = np.maximum(0.0, seg_lens - seg_lens[0])

    # 4. Side weight-stack tower (Precor Vitality style)
    stack_top_attach_z0 = add_weight_stack_tower(
        objs, x_stack, y_stack, lift_seq, tower_h=1.94, pin_side_y=-1.0, shroud_sides=("back", "outer", "front_slotted")
    )

    stack_low_pulley = np.array([x_stack, y_stack, 0.16])
    stack_top_pulley = np.array([x_stack, y_stack, 1.86])
    stack_rod_top_seq = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), stack_top_attach_z0 + lift_seq])

    add_pulley(objs, "pulley_base_low", low_pulley_pos, radius=0.055, axis=0)
    add_pulley(objs, "pulley_stack_low", stack_low_pulley, radius=0.055, axis=1)
    add_pulley(objs, "pulley_stack_top", stack_top_pulley, radius=0.055, axis=1)
    objs.append(
        make_box_obj(
            "pulley_base_bracket",
            [-0.026, low_pulley_pos[1] - 0.035, 0.05],
            [0.026, low_pulley_pos[1] + 0.035, 0.19],
            FRAME_DARK,
            bevel=0.003,
        )
    )
    objs.append(make_dynamic_rod_obj("cable_lever_drop", lug_seq, np.repeat(low_pulley_pos[None, :], n, axis=0), 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_base_run", low_pulley_pos, stack_low_pulley, 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_tower_rise", stack_low_pulley, stack_top_pulley, 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(stack_top_pulley[None, :], n, axis=0), stack_rod_top_seq, 0.0055, RUBBER))

    # 5. Overhead U-shaped press boom + counterweight drum + locked grips
    cw_pos = np.array([0.0, pivot_y + 0.28, pivot_z + 0.04])
    split_pos = np.array([0.0, pivot_y - 0.34, pivot_z - 0.04])
    objs.append(swing_obj(make_tube_obj("boom_spine", cw_pos, split_pos, 0.062, FRAME_DARK, depth=0.072), pivot_3d, rots))
    objs.append(swing_obj(make_cyl_obj("boom_hub", [(0.042, -0.08), (0.042, 0.08)], pivot_3d, STEEL, axis=0, sides=20), pivot_3d, rots))
    objs.append(
        swing_obj(
            make_cyl_obj(
                "counterweight_drum",
                [(0.020, -0.095), (0.088, -0.090), (0.092, -0.075), (0.092, 0.075), (0.088, 0.090), (0.020, 0.095)],
                cw_pos,
                CW_DARK,
                axis=0,
                sides=24,
            ),
            pivot_3d,
            rots,
        )
    )
    # Cable lug bracket hanging from boom_spine
    objs.append(
        swing_obj(
            make_tube_obj("boom_cable_lug", [0.0, pivot_y - 0.44, pivot_z - 0.04], pivot_3d + lug_local, 0.028, STEEL),
            pivot_3d,
            rots,
        )
    )
    # U-shaped left/right press arms sweeping around the backrest to exact grip positions
    for side, g_seq, g_name, tag in ((-1, grip_r, "grip.003", "r"), (1, grip_l, "grip.004", "l")):
        gx = float(g_seq[0, 0])
        shoulder_pt = np.array([side * 0.48, pivot_y - 0.46, pivot_z - 0.07])
        tip0 = np.array([gx, float(g_seq[0, 1]) + 0.08, float(g_seq[0, 2]) + 0.06])
        objs.append(swing_obj(make_tube_obj(f"boom_branch_{tag}", split_pos, shoulder_pt, 0.052, FRAME_DARK), pivot_3d, rots))
        objs.append(swing_obj(make_tube_obj(f"boom_arm_{tag}", shoulder_pt, tip0, 0.048, FRAME_DARK), pivot_3d, rots))
        objs.append(swing_obj(make_cyl_obj(f"boom_elbow_{tag}", [(0.028, -0.028), (0.028, 0.028)], shoulder_pt, FRAME_DARK, axis=0, sides=16), pivot_3d, rots))
        # Dynamic short clevis connecting rotated boom tip to exact hand grip
        tip_seq = pivot_3d[None, :] + rots.apply(tip0 - pivot_3d)
        objs.append(make_dynamic_rod_obj(f"handle_stem_{tag}", tip_seq, g_seq, 0.015, STEEL))
        # Rubber grip locked 0.000mm to hand trajectory
        g_prof = [(0.015, -0.090), (0.020, -0.082), (0.020, 0.082), (0.015, 0.090)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=_track_mats(g_seq)))
        # Chrome end cap on outer side of grip
        cap_seq = g_seq + np.array([side * 0.092, 0.0, 0.0])
        objs.append(make_cyl_obj(f"grip_cap_{tag}", [(0.021, -0.008), (0.021, 0.008)], [0, 0, 0], CHROME, axis=0, sides=16, mats=_track_mats(cap_seq)))

    return objs


def build_shoulder_press_plate(src_clip):
    """Build Hammer Strength Iso-Lateral plate-loaded shoulder press (shoulder_press_machine)."""
    n = len(src_clip["acts"])
    pivot_y, pivot_z = 0.88, 1.44
    grip_l, grip_r, d_ang, rots = _shoulder_press_grips_and_angles(src_clip, (pivot_y, pivot_z))

    objs = []
    rack_x = 0.58
    y_front = -0.16
    y_rear = pivot_y
    top_z = 1.76

    # 1. Heavy black 4-post Hammer Strength walk-in rack
    for s, tag in ((-1, "r"), (1, "l")):
        ux = s * rack_x
        objs.append(make_tube_obj(f"base_side_{tag}", [ux, y_front - 0.08, 0.04], [ux, y_rear + 0.08, 0.04], 0.064, FRAME_BLACK))
        add_foot_pad(objs, f"front_{tag}", ux, y_front - 0.08, w=0.11, d=0.15)
        add_foot_pad(objs, f"rear_{tag}", ux, y_rear + 0.08, w=0.11, d=0.15)
        # Front upright with 3 chrome spare plate storage horns
        objs.append(make_tube_obj(f"front_upright_{tag}", [ux, y_front, 0.04], [ux, y_front, top_z], 0.064, FRAME_BLACK))
        # Rear upright
        objs.append(make_tube_obj(f"rear_upright_{tag}", [ux, y_rear, 0.04], [ux, y_rear, top_z], 0.064, FRAME_BLACK))
        # Top longitudinal side rail & mid brace
        objs.append(make_tube_obj(f"top_side_rail_{tag}", [ux, y_front - 0.03, top_z], [ux, y_rear + 0.03, top_z], 0.062, FRAME_BLACK))
        objs.append(make_tube_obj(f"side_brace_{tag}", [ux, y_front, 0.92], [ux, y_rear, 0.56], 0.048, FRAME_BLACK))
        # Pivot bearing housing on rear upright
        objs.append(
            make_box_obj(
                f"pivot_bearing_{tag}",
                [ux - 0.048, pivot_y - 0.055, pivot_z - 0.055],
                [ux + 0.048, pivot_y + 0.055, pivot_z + 0.055],
                FRAME_DARK,
                bevel=0.007,
            )
        )
        objs.append(make_cyl_obj(f"pivot_axle_{tag}", [(0.022, -0.095), (0.022, 0.095)], [ux, pivot_y, pivot_z], CHROME, axis=0, sides=20))
        # 3 spare plate storage horns + dark stored plates (named stored_plate_* so viewer skips them)
        for h_idx, (hz, pr) in enumerate([(0.36, 0.205), (0.82, 0.165), (1.24, 0.125)]):
            objs.append(make_rod_obj(f"storage_horn_{tag}_{h_idx}", [ux, y_front, hz], [ux + s * 0.24, y_front, hz], 0.024, CHROME))
            px = ux + s * 0.085
            p_prof = [(0.026, -0.020), (pr, -0.020), (pr, 0.020), (0.026, 0.020)]
            objs.append(make_cyl_obj(f"stored_plate_{tag}_{h_idx}", p_prof, [px, y_front, hz], PLATE_DARK, axis=0, sides=24))
        # Rest bumper stop under red press arm
        objs.append(make_box_obj(f"arm_stop_{tag}", [ux - 0.04, 0.42, 1.04], [ux + 0.04, 0.50, 1.12], RUBBER, bevel=0.006))
        objs.append(make_tube_obj(f"arm_stop_post_{tag}", [ux, 0.46, 0.04], [ux, 0.46, 1.06], 0.042, FRAME_BLACK))

    # Transverse floor & overhead crossbeams
    objs.append(make_tube_obj("base_cross_front", [-rack_x, y_front + 0.04, 0.04], [rack_x, y_front + 0.04, 0.04], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_mid", [-rack_x, 0.04, 0.04], [rack_x, 0.04, 0.04], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_rear", [-rack_x, y_rear, 0.04], [rack_x, y_rear, 0.04], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_spine", [0.0, y_front + 0.04, 0.04], [0.0, y_rear, 0.04], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("top_header_rear", [-rack_x - 0.03, y_rear, top_z], [rack_x + 0.03, y_rear, top_z], 0.064, FRAME_BLACK))

    # 2. Seat & backrest
    add_shoulder_press_seat_and_back(objs)

    # 3. Two independent RED iso-lateral press arms with forward-of-pivot loading horns
    plate_prof = [
        (0.026, -0.021), (0.060, -0.021), (0.065, -0.014), (0.185, -0.014),
        (0.195, -0.021), (0.225, -0.021), (0.225, 0.021), (0.195, 0.021),
        (0.185, 0.014), (0.065, 0.014), (0.060, 0.021), (0.026, 0.021),
    ]
    for side, g_seq, g_name, suffix, tag in (
        (-1, grip_r, "grip.003", ".001", "r"),
        (1, grip_l, "grip.004", "", "l"),
    ):
        arm_x = side * (rack_x + 0.072)
        piv_s = np.array([arm_x, pivot_y, pivot_z], dtype=float)
        gx = float(g_seq[0, 0])
        horn_y = 0.36   # 0.52m in FRONT of pivot -> swings UP ~215mm on press!
        horn_z = 1.24
        tip0 = np.array([gx, float(g_seq[0, 1]) + 0.07, float(g_seq[0, 2]) + 0.05])
        mid_pt = np.array([arm_x, horn_y, horn_z + 0.10])

        arm_hub = make_cyl_obj(f"arm_hub_{tag}", [(0.048, -0.044), (0.048, 0.044)], piv_s, LEVER_RED, axis=0, sides=24)
        arm_main = make_tube_obj(f"arm_main_{tag}", piv_s, mid_pt, 0.058, LEVER_RED, depth=0.068)
        arm_fore = make_tube_obj(f"arm_fore_{tag}", mid_pt, tip0, 0.050, LEVER_RED, depth=0.058)
        arm_load_drop = make_tube_obj(f"arm_load_drop_{tag}", mid_pt, [arm_x, horn_y, horn_z], 0.054, LEVER_RED, depth=0.062)
        arm_gusset = make_tube_obj(f"arm_gusset_{tag}", piv_s + [0, -0.10, -0.08], [arm_x, horn_y, horn_z], 0.042, LEVER_RED)

        horn_len = 0.28
        horn_start_x = arm_x + side * 0.030
        horn_mid_x = horn_start_x + side * (horn_len * 0.5)
        plate_horn = make_cyl_obj("plate_horn" + suffix, [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)], [horn_mid_x, horn_y, horn_z], CHROME, axis=0, sides=24)
        flange = make_cyl_obj(f"horn_flange_{tag}", [(0.044, -0.012), (0.044, 0.012)], [horn_start_x + side * 0.014, horn_y, horn_z], RUBBER, axis=0, sides=20)
        plate_x = horn_start_x + side * 0.055
        loaded_plate = make_cyl_obj("loaded_plate" + suffix, plate_prof, [plate_x, horn_y, horn_z], PLATE_DARK, axis=0, sides=32)
        collar_x = plate_x + side * 0.040
        collar = make_cyl_obj("collar" + suffix, [(0.026, -0.016), (0.036, -0.016), (0.036, 0.016), (0.026, 0.016)], [collar_x, horn_y, horn_z], STEEL, axis=0, sides=20)

        for part in (arm_hub, arm_main, arm_fore, arm_load_drop, arm_gusset, plate_horn, flange, loaded_plate, collar):
            objs.append(swing_obj(part, piv_s, rots))

        tip_seq = piv_s[None, :] + rots.apply(tip0 - piv_s)
        objs.append(make_dynamic_rod_obj(f"handle_stem_{tag}", tip_seq, g_seq, 0.015, STEEL))
        g_prof = [(0.015, -0.090), (0.020, -0.082), (0.020, 0.082), (0.015, 0.090)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=_track_mats(g_seq)))

    return objs


def build_reverse_fly(src_clip):
    """Build DRAX Pec & Rear Deltoid machine (pec_deck~m=reverse)."""
    n = len(src_clip["acts"])
    by_name = {o["name"]: o for o in src_clip["objects"]}
    knuckle_l = _world_centers(by_name["grip_knuckle"])      # x=-0.155 -> -0.810
    knuckle_r = _world_centers(by_name["grip_knuckle.001"])  # x=+0.155 -> +0.810
    hgrip_l = _world_centers(by_name["horizontal_grip"])
    hgrip_r = _world_centers(by_name["horizontal_grip.001"])

    piv_x = 0.155
    piv_y = -0.210
    piv_z = 1.76
    y_tower = 0.59

    # Exact yaw angle for left (-X) and right (+X) arms about vertical Z-axis
    ang_l = np.unwrap(np.arctan2(knuckle_l[:, 1] - piv_y, knuckle_l[:, 0] - (-piv_x)))
    yaw_l = ang_l - ang_l[0]  # 0 -> +pi/2
    ang_r = np.unwrap(np.arctan2(knuckle_r[:, 1] - piv_y, knuckle_r[:, 0] - (+piv_x)))
    yaw_r = ang_r - ang_r[0]  # 0 -> -pi/2
    rot_l = Rotation.from_euler("z", yaw_l)
    rot_r = Rotation.from_euler("z", yaw_r)

    # Weight stack lift proportional to arm sweep (0 -> 0.165 m)
    cam_r = 0.105
    lift_seq = np.abs(yaw_r) * cam_r  # 1.5708 * 0.105 = 0.165 m

    objs = []

    # 1. Central DRAX shrouded weight-stack tower at (0, +0.59)
    stack_top_attach_z0 = add_weight_stack_tower(
        objs, 0.0, y_tower, lift_seq, tower_h=1.82, pin_side_y=-1.0, shroud_sides=("back", "both_sides", "front_slotted")
    )

    # Clean grounded DRAX A-frame rear stabilizer legs behind tower
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"rear_leg_diag_{tag}", [s * 0.21, y_tower + 0.08, 0.56], [s * 0.44, y_tower + 0.34, 0.04], 0.052, FRAME_BLACK))
        objs.append(make_tube_obj(f"rear_leg_base_{tag}", [s * 0.20, y_tower + 0.04, 0.04], [s * 0.44, y_tower + 0.34, 0.04], 0.052, FRAME_BLACK))
        add_foot_pad(objs, f"rear_a_{tag}", s * 0.44, y_tower + 0.34, w=0.09, d=0.12)

    # 2. Central base spine, front cross-foot, seat, and chest pad
    objs.append(make_tube_obj("base_spine", [0.0, -0.72, 0.04], [0.0, y_tower, 0.04], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_cross", [-0.34, -0.70, 0.04], [0.34, -0.70, 0.04], 0.056, FRAME_BLACK))
    add_foot_pad(objs, "front_l", -0.34, -0.70)
    add_foot_pad(objs, "front_r", 0.34, -0.70)

    # Seat (human butt_z = 0.487, pelvis y = -0.336)
    seat_y = -0.336
    seat_top = 0.483
    seat_bot = seat_top - 0.066
    objs.append(make_tube_obj("seat_post_outer", [0.0, seat_y, 0.04], [0.0, seat_y, 0.31], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("seat_post_inner", [0.0, seat_y, 0.28], [0.0, seat_y, seat_bot + 0.01], 0.040, CHROME))
    objs.append(
        make_cyl_obj(
            "seat_adjust_knob",
            [(0.008, 0.0), (0.008, 0.038), (0.018, 0.040), (0.018, 0.066)],
            [0.028, seat_y, 0.29],
            ACCENT_YELLOW,
            axis=0,
            sides=16,
        )
    )
    objs.append(make_box_obj("seat_mount_plate", [-0.12, seat_y - 0.12, seat_bot - 0.015], [0.12, seat_y + 0.12, seat_bot + 0.004], FRAME_DARK, bevel=0.003))
    objs.append(make_box_obj("seat_pad", [-0.165, seat_y - 0.165, seat_bot], [0.165, seat_y + 0.165, seat_top], PAD_COLOR, bevel=0.014))

    # Chest support upright & pad (matching original back pad bounds: x=±0.11, y=-0.145..-0.025, z=0.71..1.20)
    objs.append(make_tube_obj("chest_post", [0.0, 0.03, 0.04], [0.0, 0.03, 1.24], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("chest_post_tie", [0.0, 0.03, 1.22], [0.0, y_tower - 0.13, 1.22], 0.048, FRAME_BLACK))
    objs.append(make_box_obj("chest_pad_back", [-0.09, -0.035, 0.74], [0.09, 0.01, 1.18], FRAME_DARK, bevel=0.004))
    objs.append(make_box_obj("chest_pad", [-0.112, -0.142, 0.71], [0.112, -0.028, 1.20], PAD_COLOR, bevel=0.014))

    # 3. Overhead cam bridge from tower top forward to twin vertical pivots
    bridge_z = 1.78
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"overhead_rail_{tag}", [s * piv_x, y_tower - 0.02, bridge_z], [s * piv_x, piv_y, bridge_z], 0.054, FRAME_BLACK))
        objs.append(make_cyl_obj(f"pivot_housing_{tag}", [(0.046, -0.055), (0.046, 0.055)], [s * piv_x, piv_y, bridge_z], FRAME_DARK, axis=2, sides=20))
        objs.append(make_cyl_obj(f"pivot_shaft_{tag}", [(0.022, -0.11), (0.022, 0.11)], [s * piv_x, piv_y, bridge_z], CHROME, axis=2, sides=20))
    objs.append(make_tube_obj("overhead_cross_front", [-piv_x - 0.03, piv_y, bridge_z], [piv_x + 0.03, piv_y, bridge_z], 0.048, FRAME_BLACK))

    # Top tower guide pulleys & cables from twin cams to weight stack
    stack_rod_top_seq = np.column_stack([np.zeros(n), np.full(n, y_tower), stack_top_attach_z0 + lift_seq])
    for s, tag in ((-1, "l"), (1, "r")):
        p_top = np.array([s * 0.10, y_tower, 1.76])
        add_pulley(objs, f"pulley_top_{tag}", p_top, radius=0.050, axis=0)
        cam_tangent = np.array([s * (piv_x + cam_r * 0.55), piv_y + cam_r * 0.45, 1.845])
        objs.append(make_rod_obj(f"cable_overhead_{tag}", cam_tangent, [p_top[0], p_top[1], 1.81], 0.005, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(np.array([[0.0, y_tower, 1.76]]), n, axis=0), stack_rod_top_seq, 0.0055, RUBBER))

    # 4. Two DRAX overhead horizontal booms + long vertical drop arms + twin cams + dual handles
    boom_z = 1.70
    for side, k_seq, hg_seq, rot_s, tag, suffix in (
        (-1, knuckle_l, hgrip_l, rot_l, "l", ""),
        (1, knuckle_r, hgrip_r, rot_r, "r", ".001"),
    ):
        px = side * piv_x
        piv_s = np.array([px, piv_y, piv_z], dtype=float)
        k0 = k_seq[0]  # (±0.155, +0.445, 1.200)
        elbow0 = np.array([k0[0], k0[1], boom_z])

        # Overhead circular cam disc + yellow ROM adjustment pin
        cam_prof = [(0.025, -0.014), (cam_r, -0.014), (cam_r, -0.005), (cam_r * 0.90, 0.0), (cam_r, 0.005), (cam_r, 0.014), (0.025, 0.014)]
        cam = make_cyl_obj(f"cam_disc_{tag}", cam_prof, [px, piv_y, 1.845], STEEL, axis=2, sides=28)
        rom_pin = make_cyl_obj(f"rom_pin_{tag}", [(0.008, -0.040), (0.008, 0.0), (0.018, -0.042), (0.018, -0.064)], [px, piv_y + 0.075, 1.81], ACCENT_YELLOW, axis=2, sides=16)

        # Horizontal overhead boom + elbow joint + long vertical drop arm (DRAX signature!)
        hub = make_cyl_obj(f"arm_hub_{tag}", [(0.042, -0.036), (0.042, 0.036)], [px, piv_y, boom_z], FRAME_DARK, axis=2, sides=20)
        boom = make_tube_obj(f"overhead_boom_{tag}", [px, piv_y, boom_z], elbow0, 0.052, FRAME_BLACK, depth=0.058)
        elbow_cap = make_box_obj(f"elbow_joint_{tag}", elbow0 - [0.032, 0.032, 0.035], elbow0 + [0.032, 0.032, 0.035], FRAME_DARK, bevel=0.005)
        drop_arm = make_tube_obj(f"vertical_drop_arm_{tag}", elbow0, k0, 0.046, FRAME_BLACK, depth=0.052)
        knuckle = make_box_obj(f"grip_knuckle{suffix}", k0 - [0.032, 0.032, 0.032], k0 + [0.032, 0.032, 0.032], FRAME_DARK, bevel=0.005)

        # Secondary vertical neutral grip bar hanging below knuckle
        vg_top = np.array([k0[0], k0[1], k0[2] - 0.03])
        vg_bot = np.array([k0[0], k0[1], k0[2] - 0.34])
        v_grip = make_rod_obj(f"vertical_grip{suffix}", vg_top, vg_bot, 0.020, RUBBER, sides=18)
        v_cap = make_cyl_obj(f"vertical_grip_cap_{tag}", [(0.021, -0.008), (0.021, 0.008)], vg_bot, CHROME, axis=2, sides=16)

        # Horizontal parallel grip (the grip the hands hold!)
        hg0 = hg_seq[0]  # (±0.045, +0.445, 1.120)
        h_stem = make_tube_obj(f"hbar_stem{suffix}", k0, [k0[0], k0[1], hg0[2]], 0.026, STEEL)
        h_arm = make_rod_obj(f"hbar_arm_{tag}", [k0[0], k0[1], hg0[2]], hg0, 0.015, STEEL)
        h_grip = make_cyl_obj(f"horizontal_grip{suffix}", [(0.016, -0.078), (0.021, -0.070), (0.021, 0.070), (0.016, 0.078)], hg0, RUBBER, axis=0, sides=20)

        for part in (cam, rom_pin, hub, boom, elbow_cap, drop_arm, knuckle, v_grip, v_cap, h_stem, h_arm, h_grip):
            objs.append(swing_obj(part, piv_s, rot_s))

    return objs


def build_viking_press(src_clip):
    """Build Gymleco compact A-frame Viking Press (viking_press)."""
    n = len(src_clip["acts"])
    by_name = {o["name"]: o for o in src_clip["objects"]}
    grip_r = _world_centers(by_name["shoulder_grip"])      # x = -0.340
    grip_l = _world_centers(by_name["shoulder_grip.001"])  # x = +0.340

    pivot_y = -1.080
    pivot_z = 1.400
    pivot_3d = np.array([0.0, pivot_y, pivot_z], dtype=float)

    # Exact rotation angle about +X (positive rotates +Y upward to +Z)
    ang = np.unwrap(np.arctan2(grip_l[:, 2] - pivot_z, grip_l[:, 1] - pivot_y))
    d_ang = ang - ang[0]  # 0 -> +28.8 deg
    rots = Rotation.from_euler("x", d_ang)

    objs = []
    frame_x = 0.33
    y_back = -1.12
    y_front = -0.46  # Completely clear of standing lifter (feet at y=-0.01, body at y=+0.085)

    # 1. Gymleco compact trapezoidal matte-black A-frame tower
    objs.append(make_tube_obj("base_cross_rear", [-0.46, y_back, 0.04], [0.46, y_back, 0.04], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_front", [-0.46, y_front, 0.04], [0.46, y_front, 0.04], 0.064, FRAME_BLACK))
    for s, tag in ((-1, "r"), (1, "l")):
        add_foot_pad(objs, f"rear_{tag}", s * 0.44, y_back, w=0.10, d=0.12)
        add_foot_pad(objs, f"front_{tag}", s * 0.44, y_front, w=0.10, d=0.12)
        fx = s * frame_x
        objs.append(make_tube_obj(f"base_rail_{tag}", [fx, y_back, 0.04], [fx, y_front, 0.04], 0.058, FRAME_BLACK))
        # Angled rear upright rising to high pivot
        objs.append(make_tube_obj(f"rear_upright_{tag}", [fx, y_back, 0.04], [fx, pivot_y, pivot_z], 0.064, FRAME_BLACK))
        # Angled front upright rising to mid-upper brace
        objs.append(make_tube_obj(f"front_upright_{tag}", [fx, y_front, 0.04], [fx, -0.74, 1.12], 0.060, FRAME_BLACK))
        # Upper diagonal strut connecting front upright top to rear pivot
        objs.append(make_tube_obj(f"upper_strut_{tag}", [fx, -0.74, 1.12], [fx, pivot_y, pivot_z - 0.04], 0.054, FRAME_BLACK))
        # Mid horizontal side strut
        objs.append(make_tube_obj(f"mid_side_strut_{tag}", [fx, y_back + 0.02, 0.50], [fx, -0.58, 0.50], 0.048, FRAME_BLACK))
        # Pivot bearing housing block
        objs.append(make_box_obj(f"pivot_bearing_{tag}", [fx - 0.042, pivot_y - 0.050, pivot_z - 0.050], [fx + 0.042, pivot_y + 0.050, pivot_z + 0.050], FRAME_DARK, bevel=0.006))
        # 2 chrome spare plate storage horns per side on lower uprights
        for h_idx, (hy, hz, pr) in enumerate([(-0.56, 0.36, 0.195), (-1.10, 0.44, 0.165)]):
            objs.append(make_rod_obj(f"storage_horn_{tag}_{h_idx}", [fx, hy, hz], [fx + s * 0.22, hy, hz], 0.024, CHROME))
            px = fx + s * 0.08
            objs.append(make_cyl_obj(f"stored_plate_{tag}_{h_idx}", [(0.026, -0.018), (pr, -0.018), (pr, 0.018), (0.026, 0.018)], [px, hy, hz], PLATE_DARK, axis=0, sides=24))

    # Transverse crossbars on A-frame
    objs.append(make_tube_obj("tower_cross_low", [-frame_x, -0.60, 0.46], [frame_x, -0.60, 0.46], 0.052, FRAME_BLACK))
    objs.append(make_tube_obj("tower_cross_mid", [-frame_x, -0.74, 1.10], [frame_x, -0.74, 1.10], 0.052, FRAME_BLACK))
    objs.append(make_tube_obj("tower_cross_rear", [-frame_x, y_back + 0.02, 0.88], [frame_x, y_back + 0.02, 0.88], 0.052, FRAME_BLACK))

    # Central chrome pivot axle
    objs.append(make_cyl_obj("hinge_axle", [(0.024, -0.42), (0.024, 0.42)], pivot_3d, CHROME, axis=0, sides=24))

    # Central height-adjustable rest stopper post at y=-0.48 (well clear of lifter's chest)
    objs.append(make_tube_obj("rest_post_outer", [0.0, y_front, 0.04], [0.0, y_front, 1.10], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("rest_post_inner", [0.0, y_front, 1.06], [0.0, y_front, 1.38], 0.040, CHROME))
    objs.append(make_cyl_obj("rest_adjust_pin", [(0.008, 0.0), (0.008, 0.036), (0.018, 0.038), (0.018, 0.062)], [0.028, y_front, 1.08], PIN_RED, axis=0, sides=16))
    objs.append(make_box_obj("rest_bumper", [-0.045, y_front - 0.045, 1.365], [0.045, y_front + 0.045, 1.400], RUBBER, bevel=0.006))

    # 2. Heavy matte-black Gymleco twin lever yoke + lower forward loading arms + Viking grips
    plate_prof = [
        (0.026, -0.021), (0.060, -0.021), (0.065, -0.014), (0.185, -0.014),
        (0.195, -0.021), (0.225, -0.021), (0.225, 0.021), (0.195, 0.021),
        (0.185, 0.014), (0.065, 0.014), (0.060, 0.021), (0.026, 0.021),
    ]
    # Cross-beams tying left & right moving lever arms into a rigid yoke
    yoke_front = make_tube_obj("yoke_front_cross", [-0.36, -0.46, 1.425], [0.36, -0.46, 1.425], 0.058, FRAME_BLACK, depth=0.064)
    yoke_rear = make_tube_obj("yoke_rear_cross", [-0.36, -0.94, 1.405], [0.36, -0.94, 1.405], 0.054, FRAME_BLACK)
    load_cross = make_tube_obj("load_arm_cross", [-0.36, -0.58, 1.08], [0.36, -0.58, 1.08], 0.048, FRAME_BLACK)
    for part in (yoke_front, yoke_rear, load_cross):
        objs.append(swing_obj(part, pivot_3d, rots))

    for side, g_seq, g_name, suffix, tag in (
        (-1, grip_r, "shoulder_grip", "", "r"),
        (1, grip_l, "shoulder_grip.001", ".001", "l"),
    ):
        arm_x = side * (frame_x + 0.062)
        g0 = g_seq[0]  # (±0.340, +0.195, +1.455)
        front_end = np.array([side * 0.34, -0.02, 1.448])

        hub = make_cyl_obj(f"lever_hub_{tag}", [(0.044, -0.040), (0.044, 0.040)], [arm_x, pivot_y, pivot_z], FRAME_DARK, axis=0, sides=20)
        main_beam = make_tube_obj(f"lever_beam_{tag}", [arm_x, pivot_y, pivot_z], front_end, 0.058, FRAME_BLACK, depth=0.068)
        # Lower angled loading arm (Gymleco signature) -> plate horn at y=-0.52, z=1.08 (rises ~310mm!)
        horn_pt = np.array([arm_x, -0.58, 1.08])
        load_arm = make_tube_obj(f"load_arm_{tag}", [arm_x, -0.86, 1.41], horn_pt, 0.052, FRAME_BLACK, depth=0.058)
        load_brace = make_tube_obj(f"load_brace_{tag}", [arm_x, -0.46, 1.425], horn_pt, 0.044, FRAME_BLACK)

        horn_len = 0.28
        horn_start_x = arm_x + side * 0.028
        horn_mid_x = horn_start_x + side * (horn_len * 0.5)
        plate_horn = make_cyl_obj("plate_horn" + suffix, [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)], [horn_mid_x, horn_pt[1], horn_pt[2]], CHROME, axis=0, sides=24)
        flange = make_cyl_obj(f"horn_flange_{tag}", [(0.044, -0.012), (0.044, 0.012)], [horn_start_x + side * 0.014, horn_pt[1], horn_pt[2]], RUBBER, axis=0, sides=20)
        plate_x = horn_start_x + side * 0.055
        loaded_plate = make_cyl_obj("loaded_plate" + suffix, plate_prof, [plate_x, horn_pt[1], horn_pt[2]], PLATE_DARK, axis=0, sides=32)
        collar_x = plate_x + side * 0.040
        collar = make_cyl_obj("collar" + suffix, [(0.026, -0.016), (0.036, -0.016), (0.036, 0.016), (0.026, 0.016)], [collar_x, horn_pt[1], horn_pt[2]], STEEL, axis=0, sides=20)

        # Viking neutral grip handle stem + rubber grip locked to exact shoulder_grip trajectory
        h_stem = make_rod_obj(f"handle_stem_{tag}", front_end, [g0[0], g0[1] - 0.08, g0[2]], 0.018, STEEL)
        grip = make_cyl_obj(g_name, [(0.016, -0.095), (0.021, -0.088), (0.021, 0.088), (0.016, 0.095)], g0, RUBBER, axis=1, sides=20)
        grip_cap = make_cyl_obj(f"grip_cap_{tag}", [(0.022, -0.008), (0.022, 0.008)], [g0[0], g0[1] + 0.096, g0[2]], CHROME, axis=1, sides=16)

        for part in (hub, main_beam, load_arm, load_brace, plate_horn, flange, loaded_plate, collar, h_stem, grip, grip_cap):
            objs.append(swing_obj(part, pivot_3d, rots))

    return objs


def fix_smith_seated_shoulder_press(clip):
    """Surgical fix for smith_seated_shoulder_press: unlatch hooks clear of rack_tooth + ground rail shoes.
    Preserves all existing object indices so wgm_manifest.json overlays stay 100% valid.
    """
    objs = clip["objects"]
    by_name = {o["name"]: o for o in objs}
    if "rail_shoe_fl" in by_name:
        return  # idempotent

    bar_m = np.asarray(by_name["bar"]["m"], dtype=float).reshape(-1, 4, 4)
    bar_pos = bar_m[:, 3, :3]  # (N, 3)
    release = Rotation.from_euler("x", 35.0, degrees=True).as_matrix().T

    for o in objs:
        nm = o["name"]
        if nm.startswith("rack_tooth"):
            m = np.asarray(o["m"], dtype=float).reshape(-1, 4, 4)
            m[:, 3, 1] += 0.044  # seat teeth into front_post so unlatched hooks clear cleanly
            o["m"] = m.reshape(-1, 16).tolist()
        elif nm.startswith(("hook_arm", "hook_tip")):
            m = np.asarray(o["m"], dtype=float).reshape(-1, 4, 4)
            m[:, 3, :3] = (m[:, 3, :3] - bar_pos) @ release + bar_pos
            m[:, :3, :3] = m[:, :3, :3] @ release
            o["m"] = m.reshape(-1, 16).tolist()

    # Ground front/rear ends of foot and foot.001 (which float 21mm above z=0)
    for suffix, side in (("", "r"), (".001", "l")):
        fm = np.asarray(by_name["foot" + suffix]["m"][0], dtype=float).reshape(4, 4)
        c = fm[3, :3]
        for off, end in ((-0.575, "f"), (0.575, "b")):
            objs.append(
                make_box_obj(
                    f"rail_shoe_{end}{side}",
                    [c[0] - 0.055, c[1] + off - 0.08, 0.0],
                    [c[0] + 0.055, c[1] + off + 0.08, 0.030],
                    RUBBER,
                    bevel=0.004,
                )
            )


def _sync_pin_shoulder_press_assets(viewer_dir: Path):
    """Ensure human_v5/shoulder_press_machine~m=pin.bin, manifest.json, and exercise_models.json are wired."""
    src_bin = viewer_dir / "human_v5" / "shoulder_press_machine.bin"
    dst_bin = viewer_dir / "human_v5" / "shoulder_press_machine~m=pin.bin"
    if src_bin.exists():
        shutil.copyfile(src_bin, dst_bin)

    hman_path = viewer_dir / "human_v5" / "manifest.json"
    if hman_path.exists():
        hman = json.loads(hman_path.read_text(encoding="utf-8"))
        clips = hman.get("clips", [])
        src_entry = next((c for c in clips if c.get("id") == "shoulder_press_machine"), None)
        if src_entry is not None:
            clips = [c for c in clips if c.get("id") != "shoulder_press_machine~m=pin"]
            pin_entry = copy.deepcopy(src_entry)
            pin_entry["id"] = "shoulder_press_machine~m=pin"
            clips.append(pin_entry)
            hman["clips"] = clips
            hman_path.write_text(json.dumps(hman, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")

    em_path = viewer_dir / "exercise_models.json"
    if em_path.exists():
        em = json.loads(em_path.read_text(encoding="utf-8"))
        em["machine_shoulder_press"] = ["shoulder_press_machine~m=pin"]
        em["machine_shoulder_press_plate"] = ["shoulder_press_machine"]
        em_path.write_text(json.dumps(em, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")


def process_viewer_dir(viewer_dir: Path):
    data_dir = viewer_dir / "data"

    # 1. Read shoulder_press_machine source BEFORE overwriting it, so both pin & plate use exact grips
    sp_path = data_dir / "shoulder_press_machine.json"
    sp_src = json.loads(sp_path.read_text(encoding="utf-8"))

    # Build pin-loaded shoulder press (shoulder_press_machine~m=pin)
    sp_pin = copy.deepcopy(sp_src)
    sp_pin["objects"] = build_shoulder_press_pin(sp_src)
    sp_pin["faces"] = sum(len(o["tris"]) // 3 for o in sp_pin["objects"])
    (data_dir / "shoulder_press_machine~m=pin.json").write_text(json.dumps(sp_pin, separators=(",", ":")), encoding="utf-8")
    print(f"Rebuilt shoulder_press_machine~m=pin: {len(sp_pin['objects'])} objects")

    # Build plate-loaded shoulder press (shoulder_press_machine)
    sp_plate = copy.deepcopy(sp_src)
    sp_plate["objects"] = build_shoulder_press_plate(sp_src)
    sp_plate["faces"] = sum(len(o["tris"]) // 3 for o in sp_plate["objects"])
    sp_path.write_text(json.dumps(sp_plate, separators=(",", ":")), encoding="utf-8")
    print(f"Rebuilt shoulder_press_machine: {len(sp_plate['objects'])} objects")

    # Sync human_v5 + exercise_models.json for the split pin clip
    _sync_pin_shoulder_press_assets(viewer_dir)

    # 2. Build DRAX reverse fly (pec_deck~m=reverse)
    rf_path = data_dir / "pec_deck~m=reverse.json"
    rf_clip = json.loads(rf_path.read_text(encoding="utf-8"))
    rf_clip["objects"] = build_reverse_fly(rf_clip)
    rf_clip["faces"] = sum(len(o["tris"]) // 3 for o in rf_clip["objects"])
    rf_path.write_text(json.dumps(rf_clip, separators=(",", ":")), encoding="utf-8")
    print(f"Rebuilt pec_deck~m=reverse: {len(rf_clip['objects'])} objects")

    # 3. Build Gymleco Viking Press (viking_press)
    vp_path = data_dir / "viking_press.json"
    vp_clip = json.loads(vp_path.read_text(encoding="utf-8"))
    vp_clip["objects"] = build_viking_press(vp_clip)
    vp_clip["faces"] = sum(len(o["tris"]) // 3 for o in vp_clip["objects"])
    vp_path.write_text(json.dumps(vp_clip, separators=(",", ":")), encoding="utf-8")
    print(f"Rebuilt viking_press: {len(vp_clip['objects'])} objects")

    # 4. Surgical fix for smith_seated_shoulder_press (keeps existing WGM overlays intact)
    sm_path = data_dir / f"{SMITH_KEY}.json"
    sm_clip = json.loads(sm_path.read_text(encoding="utf-8"))
    fix_smith_seated_shoulder_press(sm_clip)
    sm_clip["faces"] = sum(len(o["tris"]) // 3 for o in sm_clip["objects"])
    sm_path.write_text(json.dumps(sm_clip, separators=(",", ":")), encoding="utf-8")
    print(f"Updated {SMITH_KEY}: {len(sm_clip['objects'])} objects")

    # Delete stale .wgm and clean wgm_manifest.json for the 4 fully rebuilt clips
    for key in REBUILT_KEYS:
        wgm_path = data_dir / f"{key}.wgm"
        if wgm_path.exists():
            wgm_path.unlink()
            print(f"  Removed stale {wgm_path.name}")

    manifest_path = data_dir / "wgm_manifest.json"
    if manifest_path.exists():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        changed = False
        if isinstance(manifest.get("clips"), list):
            new_clips = [c for c in manifest["clips"] if c not in REBUILT_KEYS]
            if len(new_clips) != len(manifest["clips"]):
                manifest["clips"] = new_clips
                changed = True
        for map_key in ("machineOverlays", "plateOverlays"):
            if isinstance(manifest.get(map_key), dict):
                for k in REBUILT_KEYS:
                    if k in manifest[map_key]:
                        del manifest[map_key][k]
                        changed = True
        if changed:
            manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
            print("Updated data/wgm_manifest.json (removed 4 rebuilt gc keys)")


def main():
    parser = argparse.ArgumentParser(description="Rebuild the 5 group-GC shoulder machine clips.")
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
