"""Rebuild the 5 Group GA chest-press & dip machine clips to match real gym equipment.

Target keys:
  1. chest_press_variants~m=lying_incline  (incline_machine_bench_press_plate)
  2. chest_press_variants~m=incline_pin    (incline_machine_chest_press_pin)
  3. chest_press_variants~m=incline_plate  (incline_machine_chest_press_plate)
  4. chest_press_variants~m=plate          (machine_chest_press_plate)
  5. dip_machine                           (machine_dip)

Replaces all old equipment objects in-place with reference-matched geometry whose
grips stay locked to the exact hand trajectories across all frames, and removes
stale .wgm and data/wgm_manifest.json entries for these 5 keys.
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

# Visual palette consistent with WatchCoach studio & Hammer Strength / Impulse references
FRAME_BLACK = [0.13, 0.14, 0.16]
FRAME_DARK = [0.22, 0.24, 0.27]
FRAME_SILVER = [0.56, 0.59, 0.62]
LEVER_RED = [0.72, 0.14, 0.15]
CHROME = [0.76, 0.79, 0.83]
STEEL = [0.54, 0.57, 0.61]
RUBBER = [0.09, 0.10, 0.11]
PAD_COLOR = [0.18, 0.19, 0.22]
STACK_IRON = [0.16, 0.17, 0.19]
PLATE_DARK = [0.15, 0.16, 0.18]
PIN_RED = [0.82, 0.16, 0.16]
CW_DARK = [0.20, 0.22, 0.25]

TARGET_KEYS = [
    "chest_press_variants~m=lying_incline",
    "chest_press_variants~m=incline_pin",
    "chest_press_variants~m=incline_plate",
    "chest_press_variants~m=plate",
    "dip_machine",
]


def _mat_identity(pos=(0.0, 0.0, 0.0), rot_mat=None):
    m = np.eye(4, dtype=float)
    if rot_mat is not None:
        m[:3, :3] = rot_mat.T  # Three.js column-major stored row-by-row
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


def _extract_lr_grips(clip, names):
    """Extract per-frame (N, 3) right (-X) and left (+X) grip centers from existing clip."""
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    cands = [by_name[nm] for nm in names if nm in by_name]
    if len(cands) < 2:
        raise ValueError(f"Expected 2 grips from {names}, found {[o['name'] for o in cands]}")
    tracks = [_world_centers(o) for o in cands]
    neg_x = min(tracks, key=lambda t: t[0, 0])
    pos_x = max(tracks, key=lambda t: t[0, 0])
    if len(neg_x) == 1:
        neg_x = np.repeat(neg_x, n, axis=0)
    if len(pos_x) == 1:
        pos_x = np.repeat(pos_x, n, axis=0)
    return neg_x, pos_x


def make_box_obj(name, mn, mx, color, bevel=0.003, mats=None, rot_mat=None, center_override=None):
    mn = np.asarray(mn, dtype=float)
    mx = np.asarray(mx, dtype=float)
    center = 0.5 * (mn + mx) if center_override is None else np.asarray(center_override, dtype=float)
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


def swing_obj(obj, pivot, rots):
    """Rigidly rotate a static object about world pivot by rots (Rotation sequence)."""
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


def solve_2bar_yz(pivot_yz, grip_yz_seq, l_arm, l_clevis, pick="rear"):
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
                f"2-bar linkage unreachable: d={d:.4f}, L_arm={l_arm:.4f}, L_clevis={l_clevis:.4f}"
            )
        a = (l_arm * l_arm - l_clevis * l_clevis + d * d) / (2.0 * d)
        h = float(np.sqrt(max(0.0, l_arm * l_arm - a * a)))
        my = py + a * dy / d
        mz = pz + a * dz / d
        c1 = (my - h * dz / d, mz + h * dy / d)
        c2 = (my + h * dz / d, mz - h * dy / d)
        if pick == "rear":
            tip = c1 if c1[0] >= c2[0] else c2
        elif pick == "front":
            tip = c1 if c1[0] <= c2[0] else c2
        else:
            tip = c1 if c1[1] >= c2[1] else c2
        tips.append(tip)
    tips = np.asarray(tips, dtype=float)
    raw_ang = np.unwrap(np.arctan2(tips[:, 1] - pz, tips[:, 0] - py))
    angles = raw_ang - raw_ang[0]
    return tips, angles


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


def olympic_plate_profile(outer_r=0.225, thick=0.042):
    h = thick * 0.5
    return [
        (0.026, -h),
        (0.060, -h),
        (0.065, -h * 0.67),
        (outer_r - 0.040, -h * 0.67),
        (outer_r - 0.030, -h),
        (outer_r, -h),
        (outer_r, h),
        (outer_r - 0.030, h),
        (outer_r - 0.040, h * 0.67),
        (0.065, h * 0.67),
        (0.060, h),
        (0.026, h),
    ]


def add_plate_horn_assembly(objs, arm_x, y, z, side, suffix, piv_s, rots):
    """Add viewer-recognized plate_horn, loaded_plate, collar + rubber flange rotating about piv_s."""
    tag = "r" if side > 0 else "l"
    horn_len = 0.28
    horn_start_x = arm_x + side * 0.032
    horn_mid_x = horn_start_x + side * (horn_len * 0.5)
    horn_prof = [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)]
    plate_horn = make_cyl_obj(f"plate_horn{suffix}", horn_prof, [horn_mid_x, y, z], CHROME, axis=0, sides=24)

    flange = make_cyl_obj(
        f"horn_flange_{tag}",
        [(0.044, -0.012), (0.044, 0.012)],
        [horn_start_x + side * 0.014, y, z],
        RUBBER,
        axis=0,
        sides=20,
    )
    plate_x = horn_start_x + side * 0.056
    loaded_plate = make_cyl_obj(
        f"loaded_plate{suffix}",
        olympic_plate_profile(0.225, 0.042),
        [plate_x, y, z],
        PLATE_DARK,
        axis=0,
        sides=32,
    )
    collar_x = plate_x + side * 0.040
    collar = make_cyl_obj(
        f"collar{suffix}",
        [(0.026, -0.015), (0.036, -0.015), (0.036, 0.015), (0.026, 0.015)],
        [collar_x, y, z],
        STEEL,
        axis=0,
        sides=20,
    )
    for part in (plate_horn, flange, loaded_plate, collar):
        objs.append(swing_obj(part, piv_s, rots))


def add_storage_horns(objs, x_fn, y_fn, z_list, side, tag):
    """Add static spare-plate storage horns (stored_plate_* so viewer load plan ignores them)."""
    radii = [0.210, 0.175, 0.145]
    for i, hz in enumerate(z_list):
        hx = x_fn(hz)
        hy = y_fn(hz)
        horn_end_x = hx + side * 0.24
        objs.append(make_rod_obj(f"storage_horn_{tag}_{i}", [hx, hy, hz], [horn_end_x, hy, hz], 0.024, CHROME))
        px = hx + side * 0.085
        r = radii[min(i, len(radii) - 1)]
        prof = [(0.026, -0.018), (r, -0.018), (r, 0.018), (0.026, 0.018)]
        objs.append(make_cyl_obj(f"stored_plate_{tag}_{i}", prof, [px, hy, hz], PLATE_DARK, axis=0, sides=28))


def add_weight_stack_tower(
    objs,
    x_stack,
    y_stack,
    lift_seq,
    tower_h=1.78,
    pin_side_y=-1.0,
    suffix="",
    tag="s",
    w_x=0.34,
    d_y=0.20,
):
    """Build weight-stack tower with viewer-recognized selected_plate_*, rest_plate_*, selector_pin, selector_rod.

    Uses optional Blender-style suffix ('' or '.001') so multiple independent towers all pass
    index.html's partBase() regexes cleanly.
    """
    n = len(lift_seq)
    objs.append(
        make_box_obj(
            f"stack_base_{tag}",
            [x_stack - w_x * 0.5 - 0.035, y_stack - d_y * 0.5 - 0.04, 0.02],
            [x_stack + w_x * 0.5 + 0.035, y_stack + d_y * 0.5 + 0.04, 0.07],
            FRAME_BLACK,
            bevel=0.004,
        )
    )
    add_foot_pad(objs, f"st_{tag}_fl", x_stack - w_x * 0.45, y_stack - d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, f"st_{tag}_bl", x_stack - w_x * 0.45, y_stack + d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, f"st_{tag}_fr", x_stack + w_x * 0.45, y_stack - d_y * 0.5, w=0.08, d=0.10)
    add_foot_pad(objs, f"st_{tag}_br", x_stack + w_x * 0.45, y_stack + d_y * 0.5, w=0.08, d=0.10)

    objs.append(
        make_box_obj(
            f"stack_top_cap_{tag}",
            [x_stack - w_x * 0.5 - 0.035, y_stack - d_y * 0.5 - 0.035, tower_h - 0.06],
            [x_stack + w_x * 0.5 + 0.035, y_stack + d_y * 0.5 + 0.035, tower_h],
            FRAME_BLACK,
            bevel=0.004,
        )
    )
    for s, ct in ((-1, "l"), (1, "r")):
        cx = x_stack + s * (w_x * 0.5 + 0.015)
        objs.append(make_tube_obj(f"stack_col_{tag}_{ct}", [cx, y_stack, 0.05], [cx, y_stack, tower_h - 0.04], 0.048, FRAME_BLACK))

    # Rear and outer shroud panels (front face open so plates and pin are clearly visible)
    shroud_y = y_stack - pin_side_y * (d_y * 0.5 + 0.022)
    objs.append(
        make_box_obj(
            f"stack_shroud_back_{tag}",
            [x_stack - w_x * 0.5 - 0.01, shroud_y - 0.008, 0.08],
            [x_stack + w_x * 0.5 + 0.01, shroud_y + 0.008, tower_h - 0.07],
            FRAME_DARK,
            bevel=0.002,
        )
    )
    out_sign = 1.0 if x_stack >= 0 else -1.0
    sx_outer = x_stack + out_sign * (w_x * 0.5 + 0.032)
    objs.append(
        make_box_obj(
            f"stack_shroud_outer_{tag}",
            [sx_outer - 0.007, y_stack - d_y * 0.5, 0.08],
            [sx_outer + 0.007, y_stack + d_y * 0.5, tower_h - 0.07],
            FRAME_DARK,
            bevel=0.002,
        )
    )

    for s, ct in ((-1, "l"), (1, "r")):
        gx = x_stack + s * 0.105
        objs.append(make_rod_obj(f"guide_rod_{tag}_{ct}", [gx, y_stack, 0.07], [gx, y_stack, tower_h - 0.06], 0.011, CHROME))

    n_total = 18
    n_selected = 8
    pitch = 0.046
    thick = 0.039
    pw = w_x - 0.05
    pd = d_y - 0.04
    bottom_z = 0.13
    top_plate_z0 = bottom_z + (n_total - 1) * pitch  # ~0.912m

    for i in range(n_total):
        zc = top_plate_z0 - i * pitch
        if i < n_selected:
            pos_seq = np.column_stack([
                np.full(n, x_stack),
                np.full(n, y_stack),
                zc + lift_seq,
            ])
            objs.append(
                make_box_obj(
                    f"selected_plate_{i}{suffix}",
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
                    f"rest_plate_{r_idx}{suffix}",
                    [x_stack - pw * 0.5, y_stack - pd * 0.5, zc - thick * 0.5],
                    [x_stack + pw * 0.5, y_stack + pd * 0.5, zc + thick * 0.5],
                    STACK_IRON,
                    bevel=0.003,
                )
            )

    pin_z0 = top_plate_z0 - (n_selected - 1) * pitch
    pin_y0 = y_stack + pin_side_y * (pd * 0.5)
    pin_pos = np.column_stack([np.full(n, x_stack), np.full(n, pin_y0), pin_z0 + lift_seq])
    shaft_prof = [(0.006, -0.042), (0.006, 0.042)]
    knob_prof = [(0.016, 0.035), (0.016, 0.064)] if pin_side_y > 0 else [(0.016, -0.064), (0.016, -0.035)]
    objs.append(make_cyl_obj(f"selector_pin{suffix}", shaft_prof, [0, 0, 0], CHROME, axis=1, sides=16, mats=_track_mats(pin_pos)))
    objs.append(make_cyl_obj(f"selector_pin_knob{suffix}", knob_prof, [0, 0, 0], PIN_RED, axis=1, sides=16, mats=_track_mats(pin_pos)))

    rod_bot = pin_z0 - 0.035
    rod_top = top_plate_z0 + 0.085
    rod_len = rod_top - rod_bot
    rod_mid = 0.5 * (rod_bot + rod_top)
    rod_pos = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), rod_mid + lift_seq])
    objs.append(
        make_cyl_obj(
            f"selector_rod{suffix}",
            [(0.011, -rod_len * 0.5), (0.011, rod_len * 0.5)],
            [0, 0, 0],
            CHROME,
            axis=2,
            sides=16,
            mats=_track_mats(rod_pos),
        )
    )
    return top_plate_z0 + 0.085


# =============================================================================
# 1. Lying Incline Machine Bench Press (Plate-Loaded)
# =============================================================================
def build_lying_incline_plate(clip):
    n = len(clip["acts"])
    grip_r, grip_l = _extract_lr_grips(clip, ["grip", "grip.001"])
    piv_y, piv_z = 0.468, 1.060

    # Exact rotation about +X from grip arc around (piv_y, piv_z)
    raw_ang = np.unwrap(np.arctan2(grip_r[:, 2] - piv_z, grip_r[:, 1] - piv_y))
    angles = raw_ang - raw_ang[0]
    rots = Rotation.from_euler("x", angles)

    objs = []
    # 1. Wide commercial H-base frame (keeps clear of feet at Y=-0.98..-0.69)
    for s, tag in ((-1, "l"), (1, "r")):
        bx = s * 0.50
        objs.append(make_tube_obj(f"base_side_{tag}", [bx, -0.52, 0.042], [bx, 0.98, 0.042], 0.062, FRAME_BLACK))
        add_foot_pad(objs, f"f_{tag}", bx, -0.52)
        add_foot_pad(objs, f"b_{tag}", bx, 0.98)
    objs.append(make_tube_obj("base_cross_front", [-0.50, -0.52, 0.042], [0.50, -0.52, 0.042], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_mid", [-0.50, piv_y, 0.042], [0.50, piv_y, 0.042], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_rear", [-0.50, 0.96, 0.042], [0.50, 0.96, 0.042], 0.058, FRAME_BLACK))

    # 2. Central bench spine + seat & 30-deg inclined backrest pads
    objs.append(make_tube_obj("bench_spine", [0.0, -0.78, 0.14], [0.0, piv_y, 0.14], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("spine_post_f", [0.0, -0.52, 0.042], [0.0, -0.52, 0.14], 0.054, FRAME_BLACK))
    objs.append(make_tube_obj("spine_post_r", [0.0, piv_y, 0.042], [0.0, piv_y, 0.14], 0.054, FRAME_BLACK))

    # Horizontal seat pad (matches exact human butt/thigh contact)
    objs.append(make_tube_obj("seat_post_f", [0.0, -0.74, 0.14], [0.0, -0.74, 0.36], 0.048, FRAME_BLACK))
    objs.append(make_tube_obj("seat_post_r", [0.0, -0.36, 0.14], [0.0, -0.36, 0.36], 0.048, FRAME_BLACK))
    objs.append(make_tube_obj("seat_rail", [0.0, -0.82, 0.36], [0.0, -0.30, 0.36], 0.050, FRAME_DARK))
    objs.append(make_box_obj("seat_pad", [-0.14, -0.86, 0.382], [0.14, -0.27, 0.468], PAD_COLOR, bevel=0.015))

    # 30-degree inclined backrest pad (local Y along incline, local Z normal)
    inc_rot = Rotation.from_euler("x", np.deg2rad(30.0)).as_matrix()
    objs.append(make_tube_obj("back_rail", [0.0, -0.16, 0.33], [0.0, 0.50, 0.71], 0.052, FRAME_DARK))
    objs.append(make_tube_obj("back_strut_f", [0.0, -0.06, 0.14], [0.0, -0.06, 0.39], 0.048, FRAME_BLACK))
    objs.append(make_tube_obj("back_strut_r", [0.0, 0.42, 0.14], [0.0, 0.42, 0.67], 0.048, FRAME_BLACK))
    objs.append(
        make_box_obj(
            "back_pad",
            [-0.14, -0.38, -0.042],
            [0.14, 0.38, 0.042],
            PAD_COLOR,
            bevel=0.016,
            rot_mat=inc_rot,
            center_override=[0.0, 0.133, 0.616],
        )
    )

    # 3. Twin rear A-frame pivot towers + spare plate storage horns
    for s, tag in ((-1, "l"), (1, "r")):
        tx = s * 0.50
        objs.append(make_tube_obj(f"tower_front_{tag}", [tx, piv_y, 0.042], [tx, piv_y, piv_z], 0.064, FRAME_BLACK))
        objs.append(make_tube_obj(f"tower_rear_{tag}", [tx, 0.96, 0.042], [tx, piv_y, piv_z], 0.060, FRAME_BLACK))
        objs.append(make_tube_obj(f"tower_mid_{tag}", [tx, piv_y, 0.50], [tx, 0.72, 0.50], 0.046, FRAME_BLACK))
        objs.append(
            make_box_obj(
                f"tower_bearing_{tag}",
                [tx - 0.048, piv_y - 0.055, piv_z - 0.055],
                [tx + 0.048, piv_y + 0.055, piv_z + 0.055],
                FRAME_DARK,
                bevel=0.008,
            )
        )
        objs.append(
            make_cyl_obj(
                f"pivot_axle_{tag}",
                [(0.024, -0.095), (0.024, 0.095)],
                [tx, piv_y, piv_z],
                CHROME,
                axis=0,
                sides=22,
            )
        )
        # Spare plate storage horn on rear angled leg
        add_storage_horns(
            objs,
            x_fn=lambda z, tx=tx: tx,
            y_fn=lambda z: 0.96 + (piv_y - 0.96) * ((z - 0.042) / (piv_z - 0.042)),
            z_list=[0.42],
            side=s,
            tag=tag,
        )

    # 4. Twin red iso-lateral press arms with FORWARD-mounted plate loading horns (plates RISE on press!)
    for s, g_seq, g_name, suffix in (
        (-1, grip_r, "grip", ".001"),
        (1, grip_l, "grip.001", ""),
    ):
        tag = "r" if s > 0 else "l"
        arm_x = s * 0.435
        piv_s = np.array([arm_x, piv_y, piv_z], dtype=float)
        g0 = g_seq[0]
        # Elbow slightly outboard and forward along the arm
        horn_y = 0.05
        horn_z = 0.96
        wrist_x = s * 0.40

        hub = make_cyl_obj(f"arm_hub_{tag}", [(0.048, -0.042), (0.048, 0.042)], piv_s, LEVER_RED, axis=0, sides=24)
        arm_main = make_tube_obj(f"arm_main_{tag}", piv_s, [arm_x, horn_y, horn_z], 0.062, LEVER_RED, depth=0.072)
        arm_fore = make_tube_obj(f"arm_fore_{tag}", [arm_x, horn_y, horn_z], [wrist_x, g0[1], g0[2]], 0.054, LEVER_RED, depth=0.062)
        arm_joint = make_cyl_obj(f"arm_joint_{tag}", [(0.036, -0.036), (0.036, 0.036)], [arm_x, horn_y, horn_z], LEVER_RED, axis=0, sides=20)
        grip_stub = make_tube_obj(f"grip_stub_{tag}", [wrist_x, g0[1], g0[2]], [g0[0] + s * 0.12, g0[1], g0[2]], 0.036, FRAME_DARK)

        for part in (hub, arm_main, arm_fore, arm_joint, grip_stub):
            objs.append(swing_obj(part, piv_s, rots))

        # Plate horn mounted on the FORWARD (load) side of pivot so plates rise +265mm on press
        add_plate_horn_assembly(objs, arm_x, horn_y, horn_z, s, suffix, piv_s, rots)

        # Black rubber grip locked to exact hand trajectory
        g_prof = [(0.016, -0.135), (0.022, -0.125), (0.022, 0.125), (0.016, 0.135)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=_track_mats(g_seq)))

    return objs


# =============================================================================
# Shared Seat & Backrest Builder for Seated Chest Presses
# =============================================================================
def _add_seated_press_seat_back(objs, cfg):
    """Build adjustable seat + backrest + optional headrest matching exact human contact."""
    sy = cfg["seat_y"]
    sz_top = cfg["seat_top"]
    sz_bot = sz_top - 0.070
    objs.append(make_tube_obj("seat_post_outer", [0.0, sy, 0.042], [0.0, sy, sz_bot - 0.06], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("seat_post_inner", [0.0, sy, sz_bot - 0.10], [0.0, sy, sz_bot + 0.01], 0.042, CHROME))
    objs.append(
        make_cyl_obj(
            "seat_adjust_pin",
            [(0.008, 0.0), (0.008, 0.032), (0.017, 0.034), (0.017, 0.056)],
            [0.030, sy, sz_bot - 0.09],
            PIN_RED,
            axis=0,
            sides=16,
        )
    )
    objs.append(make_box_obj("seat_pad", [-0.185, sy - 0.20, sz_bot], [0.185, sy + 0.22, sz_top], PAD_COLOR, bevel=0.016))

    # Backrest pad (tilted by back_tilt_deg from vertical)
    back_rot = Rotation.from_euler("x", np.deg2rad(-cfg["back_tilt_deg"])).as_matrix()
    bc = np.array(cfg["back_center"], dtype=float)
    bh = cfg["back_half"]
    objs.append(
        make_box_obj(
            "back_pad",
            [-bh[0], -bh[1], -bh[2]],
            [bh[0], bh[1], bh[2]],
            PAD_COLOR,
            bevel=0.018,
            rot_mat=back_rot,
            center_override=bc,
        )
    )
    # Backrest structural spine behind pad down to base rail
    back_dir = back_rot @ np.array([0.0, 0.0, 1.0])
    back_norm = back_rot @ np.array([0.0, 1.0, 0.0])  # points behind backrest (+Y)
    spine_top = bc + back_dir * (bh[2] + (0.24 if cfg.get("headrest_center") else 0.0)) + back_norm * (bh[1] + 0.032)
    spine_bot = bc - back_dir * (bh[2] + 0.12) + back_norm * (bh[1] + 0.032)
    objs.append(make_tube_obj("back_spine_post", [0.0, spine_bot[1], 0.042], spine_top, 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("back_spine_gusset", [0.0, spine_bot[1] + 0.24, 0.042], [0.0, spine_bot[1] + 0.04, 0.56], 0.046, FRAME_BLACK))

    if cfg.get("headrest_center") is not None:
        hc = np.array(cfg["headrest_center"], dtype=float)
        objs.append(
            make_box_obj(
                "headrest_pad",
                [-0.12, -0.042, -0.105],
                [0.12, 0.042, 0.105],
                PAD_COLOR,
                bevel=0.016,
                rot_mat=back_rot,
                center_override=hc,
            )
        )


# =============================================================================
# 2. Incline Machine Chest Press (Pin-Loaded, Hammer Strength MTS Dual-Stack)
# =============================================================================
def build_incline_chest_press_pin(clip):
    n = len(clip["acts"])
    grip_r, grip_l = _extract_lr_grips(clip, ["grip.018", "grip.019"])
    piv_y, piv_z = 0.42, 1.52
    l_arm, l_clevis = 0.68, 0.18

    tips_r_yz, ang_r = solve_2bar_yz((piv_y, piv_z), grip_r[:, 1:], l_arm, l_clevis, pick="rear")
    tips_l_yz, ang_l = solve_2bar_yz((piv_y, piv_z), grip_l[:, 1:], l_arm, l_clevis, pick="rear")
    rot_r = Rotation.from_euler("x", ang_r)
    rot_l = Rotation.from_euler("x", ang_l)

    objs = []
    tower_x = 0.66
    tower_y = 0.44
    tower_h = 1.66

    # 1. Perimeter H-base frame connecting seat spine and both side weight-stack towers
    objs.append(make_tube_obj("base_spine", [0.0, -0.64, 0.042], [0.0, 0.68, 0.042], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_cross", [-0.62, -0.64, 0.042], [0.62, -0.64, 0.042], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_rear_cross", [-tower_x, tower_y, 0.042], [tower_x, tower_y, 0.042], 0.062, FRAME_BLACK))
    add_foot_pad(objs, "fl", -0.62, -0.64)
    add_foot_pad(objs, "fr", 0.62, -0.64)

    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"base_side_{tag}", [s * 0.62, -0.64, 0.042], [s * tower_x, tower_y, 0.042], 0.056, FRAME_BLACK))
        # Swept front MTS frame strut rising from front base to upper pivot housing
        objs.append(make_tube_obj(f"mts_front_leg_{tag}", [s * 0.64, -0.18, 0.042], [s * 0.64, 0.36, 1.48], 0.056, FRAME_BLACK))
        # Overhead pivot bracket linking tower top to pivot axle
        objs.append(make_tube_obj(f"pivot_bracket_{tag}", [s * tower_x, tower_y, piv_z], [s * 0.46, piv_y, piv_z], 0.060, FRAME_BLACK))
        objs.append(
            make_box_obj(
                f"pivot_housing_{tag}",
                [s * 0.50 - 0.045, piv_y - 0.052, piv_z - 0.052],
                [s * 0.50 + 0.045, piv_y + 0.052, piv_z + 0.052],
                FRAME_DARK,
                bevel=0.008,
            )
        )
        objs.append(
            make_cyl_obj(
                f"pivot_axle_{tag}",
                [(0.022, -0.085), (0.022, 0.085)],
                [s * 0.50, piv_y, piv_z],
                CHROME,
                axis=0,
                sides=20,
            )
        )

    # Top transverse tie beam linking left & right MTS towers behind head
    objs.append(make_tube_obj("top_cross_beam", [-tower_x, tower_y + 0.06, 1.48], [tower_x, tower_y + 0.06, 1.48], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("mid_cross_beam", [-tower_x, tower_y + 0.06, 0.86], [tower_x, tower_y + 0.06, 0.86], 0.048, FRAME_BLACK))

    # 2. Seat, inclined backrest & headrest
    _add_seated_press_seat_back(
        objs,
        dict(
            seat_y=0.12,
            seat_top=0.412,
            back_tilt_deg=30.0,
            back_center=[0.0, 0.427, 0.767],
            back_half=[0.16, 0.045, 0.25],
            headrest_center=[0.0, 0.593, 1.056],
        ),
    )

    # 3. Cable lift calculation & twin side weight-stack towers + hanging overhead press arms
    for s, g_seq, t_yz, r_side, g_name, suffix, tag in (
        (-1, grip_r, tips_r_yz, rot_r, "grip.018", "", "r"),
        (1, grip_l, tips_l_yz, rot_l, "grip.019", ".001", "l"),
    ):
        arm_x = s * 0.50
        gx = float(g_seq[0, 0])
        piv_s = np.array([arm_x, piv_y, piv_z], dtype=float)
        tip0 = np.array([arm_x, float(t_yz[0, 0]), float(t_yz[0, 1])], dtype=float)

        # Cable lug on lower-front of upper arm (swings forward/up -> pulls cable from rear pulley!)
        lug_rel = np.array([0.0, -0.06, -0.34], dtype=float)
        lug_seq = piv_s[None, :] + r_side.apply(lug_rel)
        rear_pulley = np.array([arm_x, piv_y + 0.22, piv_z - 0.12], dtype=float)
        seg_lens = np.linalg.norm(lug_seq - rear_pulley[None, :], axis=1)
        lift_seq = np.maximum(0.0, seg_lens - seg_lens[0])

        sx = s * tower_x
        top_rod_z0 = add_weight_stack_tower(
            objs, sx, tower_y, lift_seq, tower_h=tower_h, pin_side_y=-1.0, suffix=suffix, tag=tag, w_x=0.30, d_y=0.19
        )

        # Pulleys & cables from arm lug -> rear pulley -> tower top pulley -> stack selector_rod
        top_pulley = np.array([sx, tower_y, tower_h - 0.09], dtype=float)
        add_pulley(objs, f"pulley_arm_{tag}", rear_pulley, radius=0.048, axis=0)
        add_pulley(objs, f"pulley_top_{tag}", top_pulley, radius=0.048, axis=1)
        rod_top_seq = np.column_stack([np.full(n, sx), np.full(n, tower_y), top_rod_z0 + lift_seq])
        objs.append(make_dynamic_rod_obj(f"cable_arm_{tag}", lug_seq, np.repeat(rear_pulley[None, :], n, axis=0), 0.0055, RUBBER))
        objs.append(make_rod_obj(f"cable_top_{tag}", rear_pulley, top_pulley, 0.0055, RUBBER))
        objs.append(make_dynamic_rod_obj(f"cable_drop_{tag}", np.repeat(top_pulley[None, :], n, axis=0), rod_top_seq, 0.0055, RUBBER))

        # Overhead hanging MTS press arm with upper counterweight stub
        cw_pos = np.array([arm_x, piv_y + 0.14, piv_z + 0.16], dtype=float)
        arm_hub = make_cyl_obj(f"arm_hub_{tag}", [(0.044, -0.040), (0.044, 0.040)], piv_s, LEVER_RED, axis=0, sides=22)
        arm_cw_stem = make_tube_obj(f"arm_cw_stem_{tag}", piv_s, cw_pos, 0.052, LEVER_RED)
        arm_cw_blk = make_box_obj(
            f"arm_cw_blk_{tag}",
            [arm_x - 0.042, cw_pos[1] - 0.05, cw_pos[2] - 0.045],
            [arm_x + 0.042, cw_pos[1] + 0.05, cw_pos[2] + 0.045],
            CW_DARK,
            bevel=0.006,
        )
        arm_drop = make_tube_obj(f"arm_drop_{tag}", piv_s, tip0, 0.056, LEVER_RED, depth=0.066)
        for part in (arm_hub, arm_cw_stem, arm_cw_blk, arm_drop):
            objs.append(swing_obj(part, piv_s, r_side))

        # Articulated handle yoke connecting rigid arm tip to exact grip trajectory
        tip_seq = np.column_stack([np.full(n, arm_x), t_yz[:, 0], t_yz[:, 1]])
        grip_out_seq = g_seq.copy()
        grip_out_seq[:, 0] = gx + s * 0.12
        objs.append(make_dynamic_rod_obj(f"handle_yoke_a_{tag}", tip_seq, grip_out_seq, 0.018, FRAME_DARK))
        objs.append(make_dynamic_rod_obj(f"handle_yoke_b_{tag}", grip_out_seq, g_seq, 0.014, STEEL))

        g_prof = [(0.015, -0.125), (0.020, -0.115), (0.020, 0.115), (0.015, 0.125)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=_track_mats(g_seq)))

    return objs


# =============================================================================
# 3 & 4. Plate-Loaded Seated Chest Presses (Hammer Strength Iso-Lateral)
# =============================================================================
def build_seated_chest_press_plate(clip, cfg):
    n = len(clip["acts"])
    grip_r, grip_l = _extract_lr_grips(clip, ["grip.018", "grip.019"])
    piv_y, piv_z = cfg["pivot_yz"]
    l_arm, l_clevis = cfg["l_arm"], cfg["l_clevis"]

    tips_r_yz, ang_r = solve_2bar_yz((piv_y, piv_z), grip_r[:, 1:], l_arm, l_clevis, pick="rear")
    tips_l_yz, ang_l = solve_2bar_yz((piv_y, piv_z), grip_l[:, 1:], l_arm, l_clevis, pick="rear")
    rot_r = Rotation.from_euler("x", ang_r)
    rot_l = Rotation.from_euler("x", ang_l)

    objs = []
    tower_x = cfg["tower_x"]
    rear_y = cfg["rear_y"]
    front_y = cfg["front_y"]
    base_x = tower_x + 0.09

    # 1. Wide Hammer Strength H-base frame
    objs.append(make_tube_obj("base_spine", [0.0, front_y, 0.042], [0.0, rear_y, 0.042], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_front", [-base_x, front_y, 0.042], [base_x, front_y, 0.042], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_cross_rear", [-base_x, rear_y, 0.042], [base_x, rear_y, 0.042], 0.060, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"base_side_{tag}", [s * base_x, front_y, 0.042], [s * base_x, rear_y, 0.042], 0.058, FRAME_BLACK))
        add_foot_pad(objs, f"f_{tag}", s * base_x, front_y)
        add_foot_pad(objs, f"b_{tag}", s * base_x, rear_y)

    # 2. Seat & backrest
    _add_seated_press_seat_back(objs, cfg)

    # 3. Twin tall Hammer Strength A-frame towers + top overhead pivot brackets + 3 spare storage horns per side
    for s, tag in ((-1, "l"), (1, "r")):
        tx = s * tower_x
        bx = s * base_x
        # Rear vertical upright
        objs.append(make_tube_obj(f"tower_rear_{tag}", [tx, rear_y, 0.042], [tx, rear_y, piv_z], 0.064, FRAME_BLACK))
        # Front angled leg rising from front-mid base to top of rear upright / pivot
        objs.append(make_tube_obj(f"tower_front_{tag}", [bx, cfg["front_leg_y"], 0.042], [tx, piv_y + 0.14, piv_z], 0.062, FRAME_BLACK))
        # Top horizontal cantilever carrying the overhead pivot bearing
        objs.append(make_tube_obj(f"tower_top_arm_{tag}", [tx, rear_y + 0.03, piv_z], [tx, piv_y - 0.02, piv_z], 0.066, FRAME_BLACK))
        # Mid side tie inside A-frame
        objs.append(make_tube_obj(f"tower_mid_side_{tag}", [tx, rear_y, 0.72], [tx + s * 0.04, 0.5 * (cfg["front_leg_y"] + piv_y), 0.72], 0.046, FRAME_BLACK))
        # Top pivot bearing housing & chrome axle
        objs.append(
            make_box_obj(
                f"tower_bearing_{tag}",
                [tx - 0.050, piv_y - 0.054, piv_z - 0.054],
                [tx + 0.050, piv_y + 0.054, piv_z + 0.054],
                FRAME_DARK,
                bevel=0.008,
            )
        )
        objs.append(
            make_cyl_obj(
                f"pivot_axle_{tag}",
                [(0.024, -0.095), (0.024, 0.095)],
                [tx, piv_y, piv_z],
                CHROME,
                axis=0,
                sides=22,
            )
        )
        # 3 spare plate storage horns on rear vertical upright
        add_storage_horns(
            objs,
            x_fn=lambda z, tx=tx: tx,
            y_fn=lambda z, ry=rear_y: ry,
            z_list=[0.38, 0.78, 1.18],
            side=s,
            tag=tag,
        )

    # Rear crossbeams linking left & right towers behind backrest
    for idx, cz in enumerate((0.55, 1.12, piv_z - 0.04)):
        objs.append(make_tube_obj(f"tower_cross_{idx}", [-tower_x, rear_y, cz], [tower_x, rear_y, cz], 0.052, FRAME_BLACK))

    # 4. Twin independent RED iso-lateral hanging press arms + front/mid-mounted chrome loading horns
    for s, g_seq, t_yz, r_side, g_name, suffix in (
        (-1, grip_r, tips_r_yz, rot_r, "grip.018", ".001"),
        (1, grip_l, tips_l_yz, rot_l, "grip.019", ""),
    ):
        tag = "r" if s > 0 else "l"
        arm_x = s * (tower_x + 0.072)  # sits cleanly outboard of tower bearing
        gx = float(g_seq[0, 0])
        piv_s = np.array([arm_x, piv_y, piv_z], dtype=float)
        tip0 = np.array([arm_x, float(t_yz[0, 0]), float(t_yz[0, 1])], dtype=float)

        # Mid-upper elbow along hanging arm where loading horn mounts (Hammer Strength style)
        frac = cfg["horn_frac"]
        horn_y = piv_y + frac * (tip0[1] - piv_y) - cfg["horn_fwd_offset"]
        horn_z = piv_z + frac * (tip0[2] - piv_z)

        arm_hub = make_cyl_obj(f"arm_hub_{tag}", [(0.046, -0.042), (0.046, 0.042)], piv_s, LEVER_RED, axis=0, sides=24)
        arm_upper = make_tube_obj(f"arm_upper_{tag}", piv_s, [arm_x, horn_y, horn_z], 0.060, LEVER_RED, depth=0.072)
        arm_elbow = make_cyl_obj(f"arm_elbow_{tag}", [(0.036, -0.036), (0.036, 0.036)], [arm_x, horn_y, horn_z], LEVER_RED, axis=0, sides=20)
        arm_lower = make_tube_obj(f"arm_lower_{tag}", [arm_x, horn_y, horn_z], tip0, 0.054, LEVER_RED, depth=0.064)
        # Rear counterweight stop bumper stub above pivot
        arm_stop = make_tube_obj(f"arm_stop_{tag}", piv_s, [arm_x, piv_y + 0.16, piv_z + 0.10], 0.048, FRAME_DARK)

        for part in (arm_hub, arm_upper, arm_elbow, arm_lower, arm_stop):
            objs.append(swing_obj(part, piv_s, r_side))

        # Chrome loading horn + 20kg loaded_plate + collar mounted outboard at (horn_y, horn_z)
        add_plate_horn_assembly(objs, arm_x, horn_y, horn_z, s, suffix, piv_s, r_side)

        # Articulated handle yoke connecting rigid lever tip to exact hand grip
        tip_seq = np.column_stack([np.full(n, arm_x), t_yz[:, 0], t_yz[:, 1]])
        grip_out_seq = g_seq.copy()
        grip_out_seq[:, 0] = gx + s * 0.12
        objs.append(make_dynamic_rod_obj(f"handle_yoke_a_{tag}", tip_seq, grip_out_seq, 0.018, FRAME_DARK))
        objs.append(make_dynamic_rod_obj(f"handle_yoke_b_{tag}", grip_out_seq, g_seq, 0.014, STEEL))

        g_prof = [(0.015, -0.125), (0.020, -0.115), (0.020, 0.115), (0.015, 0.125)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=_track_mats(g_seq)))

    return objs


# =============================================================================
# 5. Machine Dip (Impulse / DHZ Pin-Loaded Seated Dip)
# =============================================================================
def build_machine_dip(clip):
    n = len(clip["acts"])
    grip_r, grip_l = _extract_lr_grips(clip, ["handle_grip", "handle_grip.001"])
    piv_y, piv_z = 0.460, 0.520

    # Exact rotation around (piv_y, piv_z) from handle_grip arc
    raw_ang = np.unwrap(np.arctan2(grip_r[:, 2] - piv_z, grip_r[:, 1] - piv_y))
    angles = raw_ang - raw_ang[0]
    rots = Rotation.from_euler("x", angles)

    objs = []
    x_stack = -0.76
    y_stack = 0.24
    tower_h = 1.74

    # 1. Integrated base frame connecting main seat/rear pivot frame AND side weight-stack tower
    objs.append(make_tube_obj("base_spine", [0.0, -0.58, 0.042], [0.0, 0.62, 0.042], 0.066, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_cross", [-0.36, -0.58, 0.042], [0.36, -0.58, 0.042], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("base_rear_cross", [x_stack, 0.46, 0.042], [0.42, 0.46, 0.042], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_stack_tie", [x_stack, y_stack, 0.042], [x_stack, 0.46, 0.042], 0.060, FRAME_BLACK))
    add_foot_pad(objs, "fl", -0.36, -0.58)
    add_foot_pad(objs, "fr", 0.36, -0.58)
    add_foot_pad(objs, "rr", 0.42, 0.46)

    # Front rubberized footrest bar (Impulse/DHZ style, clear of human feet at Y=-0.526..-0.239)
    objs.append(make_tube_obj("footrest_post", [0.0, -0.58, 0.042], [0.0, -0.58, 0.088], 0.044, FRAME_BLACK))
    objs.append(make_cyl_obj("footrest_bar", [(0.025, -0.28), (0.025, 0.28)], [0.0, -0.58, 0.088], RUBBER, axis=0, sides=20))

    # 2. Adjustable seat post, seat pad, and tall upright backrest pad
    objs.append(make_tube_obj("seat_post_outer", [0.0, 0.02, 0.042], [0.0, 0.02, 0.31], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("seat_post_inner", [0.0, 0.02, 0.28], [0.0, 0.02, 0.39], 0.044, CHROME))
    objs.append(
        make_cyl_obj(
            "seat_adjust_pin",
            [(0.008, 0.0), (0.008, 0.032), (0.017, 0.034), (0.017, 0.056)],
            [0.032, 0.02, 0.28],
            PIN_RED,
            axis=0,
            sides=16,
        )
    )
    objs.append(make_box_obj("seat_pad", [-0.20, -0.19, 0.382], [0.20, 0.22, 0.456], PAD_COLOR, bevel=0.016))

    # Upright backrest pad (front face at Y=+0.165, clear of back maxY=0.154)
    objs.append(make_box_obj("back_pad", [-0.18, 0.165, 0.66], [0.18, 0.245, 1.24], PAD_COLOR, bevel=0.018))
    objs.append(make_tube_obj("back_spine", [0.0, 0.28, 0.042], [0.0, 0.28, 1.20], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("back_brace", [0.0, 0.28, 0.52], [0.0, piv_y, 0.52], 0.052, FRAME_BLACK))
    objs.append(make_tube_obj("back_top_brace", [0.0, 0.28, 1.12], [0.0, piv_y, 0.94], 0.048, FRAME_BLACK))

    # 3. Rear pivot upright arch & mid-height tie beam to side weight-stack tower
    for s, tag in ((-1, "l"), (1, "r")):
        px = s * 0.36
        objs.append(make_tube_obj(f"rear_post_{tag}", [px, piv_y, 0.042], [px, piv_y, 0.96], 0.060, FRAME_BLACK))
        objs.append(
            make_box_obj(
                f"pivot_bearing_{tag}",
                [px - 0.042, piv_y - 0.048, piv_z - 0.048],
                [px + 0.042, piv_y + 0.048, piv_z + 0.048],
                FRAME_DARK,
                bevel=0.006,
            )
        )
    objs.append(make_tube_obj("rear_top_beam", [-0.36, piv_y, 0.96], [0.36, piv_y, 0.96], 0.056, FRAME_BLACK))
    # Horizontal mid tie beam solidly connecting main dip frame to side weight-stack tower
    objs.append(make_tube_obj("tower_mid_tie", [x_stack + 0.16, y_stack, 0.88], [-0.36, piv_y, 0.88], 0.052, FRAME_BLACK))
    # Full-width chrome pivot axle
    objs.append(make_cyl_obj("pivot_axle", [(0.022, -0.44), (0.022, 0.44)], [0.0, piv_y, piv_z], CHROME, axis=0, sides=22))

    # 4. Rear cable crank arm + cable routing + side weight-stack tower
    # Pressing handles DOWN (ang > 0 about +X? Let's verify: grip is at dy=-0.485 < 0; z goes 0.610->0.392 =>
    # atan2(dz, dy) goes from ~170 deg to ~195 deg => ang > 0! Rotating a rear crank at +Y by ang > 0 lifts it UP!)
    piv_c = np.array([0.0, piv_y, piv_z], dtype=float)
    crank_rel = np.array([-0.14, 0.42, -0.06], dtype=float)
    lug_seq = piv_c[None, :] + rots.apply(crank_rel)
    rear_low_pulley = np.array([-0.14, piv_y + 0.42, 0.16], dtype=float)
    seg_lens = np.linalg.norm(lug_seq - rear_low_pulley[None, :], axis=1)
    lift_seq = np.maximum(0.0, seg_lens - seg_lens[0])

    # Build rear crank arm rotating with the dip axle
    crank_arm = make_tube_obj("rear_crank_arm", [-0.14, piv_y, piv_z], piv_c + crank_rel, 0.044, FRAME_DARK)
    objs.append(swing_obj(crank_arm, piv_c, rots))

    # Build real side weight-stack tower (18 plates, guide rods, red selector pin, moving selector rod)
    top_rod_z0 = add_weight_stack_tower(
        objs, x_stack, y_stack, lift_seq, tower_h=tower_h, pin_side_y=-1.0, suffix="", tag="dip", w_x=0.34, d_y=0.20
    )

    # Pulleys & cables from rear crank -> rear low pulley -> stack low pulley -> stack top pulley -> selector_rod
    stack_low_pulley = np.array([x_stack, y_stack, 0.16], dtype=float)
    stack_top_pulley = np.array([x_stack, y_stack, tower_h - 0.08], dtype=float)
    rod_top_seq = np.column_stack([np.full(n, x_stack), np.full(n, y_stack), top_rod_z0 + lift_seq])
    add_pulley(objs, "pulley_rear_low", rear_low_pulley, radius=0.048, axis=0)
    add_pulley(objs, "pulley_stack_low", stack_low_pulley, radius=0.048, axis=1)
    add_pulley(objs, "pulley_stack_top", stack_top_pulley, radius=0.048, axis=1)
    objs.append(make_dynamic_rod_obj("cable_crank_drop", lug_seq, np.repeat(rear_low_pulley[None, :], n, axis=0), 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_base_run", rear_low_pulley, stack_low_pulley, 0.0055, RUBBER))
    objs.append(make_rod_obj("cable_tower_rise", stack_low_pulley, stack_top_pulley, 0.0055, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(stack_top_pulley[None, :], n, axis=0), rod_top_seq, 0.0055, RUBBER))

    # 5. Long sweeping left & right dip lever arms from rear pivot forward to exact dip handles
    for s, g_seq, g_name in (
        (-1, grip_r, "handle_grip"),
        (1, grip_l, "handle_grip.001"),
    ):
        tag = "r" if s > 0 else "l"
        arm_x = s * 0.40
        gx = float(g_seq[0, 0])
        piv_s = np.array([arm_x, piv_y, piv_z], dtype=float)
        g0 = g_seq[0]
        # Rear-to-front sweeping arm: pivot -> mid elbow beside backrest -> handle rear collar -> handle grip
        mid_pt = [arm_x, 0.24, 0.60]
        collar_pt = [gx, g0[1] + 0.11, g0[2]]

        hub = make_cyl_obj(f"dip_hub_{tag}", [(0.042, -0.036), (0.042, 0.036)], piv_s, LEVER_RED, axis=0, sides=22)
        arm_rear = make_tube_obj(f"dip_arm_rear_{tag}", piv_s, mid_pt, 0.052, LEVER_RED, depth=0.060)
        arm_front = make_tube_obj(f"dip_arm_front_{tag}", mid_pt, collar_pt, 0.046, LEVER_RED, depth=0.052)
        arm_bend = make_cyl_obj(f"dip_bend_{tag}", [(0.030, -0.030), (0.030, 0.030)], mid_pt, LEVER_RED, axis=0, sides=18)
        h_collar = make_cyl_obj(f"handle_collar_{tag}", [(0.026, -0.015), (0.026, 0.015)], collar_pt, CHROME, axis=1, sides=20)
        # Black rubber dip grip oriented along Y, rotating rigidly with the dip arm around piv_s!
        g_prof = [(0.016, -0.120), (0.021, -0.110), (0.021, 0.110), (0.016, 0.120)]
        grip_obj = make_cyl_obj(g_name, g_prof, g0, RUBBER, axis=1, sides=20)
        end_cap = make_cyl_obj(
            f"handle_end_{tag}",
            [(0.024, -0.010), (0.024, 0.010)],
            [gx, g0[1] - 0.125, g0[2]],
            CHROME,
            axis=1,
            sides=18,
        )

        for part in (hub, arm_rear, arm_front, arm_bend, h_collar, grip_obj, end_cap):
            objs.append(swing_obj(part, piv_s, rots))

    return objs


SEATED_PLATE_CONFIGS = {
    "chest_press_variants~m=incline_plate": dict(
        seat_y=0.12,
        seat_top=0.412,
        back_tilt_deg=30.0,
        back_center=[0.0, 0.427, 0.767],
        back_half=[0.16, 0.045, 0.25],
        headrest_center=[0.0, 0.593, 1.056],
        tower_x=0.46,
        front_y=-0.62,
        rear_y=0.74,
        front_leg_y=0.08,
        pivot_yz=(0.42, 1.52),
        l_arm=0.68,
        l_clevis=0.18,
        horn_frac=0.46,
        horn_fwd_offset=0.12,
    ),
    "chest_press_variants~m=plate": dict(
        seat_y=0.02,
        seat_top=0.412,
        back_tilt_deg=10.0,
        back_center=[0.0, 0.255, 0.900],
        back_half=[0.175, 0.048, 0.33],
        headrest_center=None,
        tower_x=0.44,
        front_y=-0.70,
        rear_y=0.58,
        front_leg_y=0.04,
        pivot_yz=(0.04, 1.54),
        l_arm=0.68,
        l_clevis=0.25,
        horn_frac=0.48,
        horn_fwd_offset=0.26,
    ),
}


def process_viewer_dir(viewer_dir: Path):
    data_dir = viewer_dir / "data"
    for key in TARGET_KEYS:
        clip_path = data_dir / f"{key}.json"
        if not clip_path.exists():
            raise FileNotFoundError(f"Missing clip JSON: {clip_path}")
        clip = json.loads(clip_path.read_text(encoding="utf-8"))
        if key == "chest_press_variants~m=lying_incline":
            new_objs = build_lying_incline_plate(clip)
        elif key == "chest_press_variants~m=incline_pin":
            new_objs = build_incline_chest_press_pin(clip)
        elif key in SEATED_PLATE_CONFIGS:
            new_objs = build_seated_chest_press_plate(clip, SEATED_PLATE_CONFIGS[key])
        elif key == "dip_machine":
            new_objs = build_machine_dip(clip)
        else:
            raise ValueError(f"Unexpected key: {key}")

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
            print("Updated data/wgm_manifest.json (removed 5 GA keys)")


def main():
    parser = argparse.ArgumentParser(description="Rebuild the 5 Group GA chest-press & dip clips.")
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
