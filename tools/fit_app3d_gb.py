"""Rebuild the 7 group-gb row machine clips to match real gym equipment references.

Targets:
  - high_row_plate, high_row_plate~m=single (Hammer Strength Iso-Lateral High Row)
  - plate_row, plate_row~m=single (Hammer Strength Iso-Lateral Row)
  - seated_row_machine, seated_row_machine~m=single (Life Fitness Insignia / gym80 Pin Seated Row)
  - tbar_row_machine (Hammer Strength Plate-Loaded T-Bar Row)

Replaces all old equipment objects in-place with reference-matched geometry whose
grips stay locked to the exact hand trajectories across all frames, and removes
stale WGM/overlay entries for these 7 keys from data/wgm_manifest.json.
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

# Visual palette matching real Hammer Strength / Life Fitness gym hardware
FRAME_BLACK = [0.13, 0.14, 0.16]
FRAME_DARK = [0.22, 0.24, 0.27]
FRAME_SILVER = [0.58, 0.61, 0.65]
LEVER_RED = [0.72, 0.14, 0.15]
LEVER_CHARCOAL = [0.19, 0.21, 0.24]
CHROME = [0.76, 0.79, 0.83]
STEEL = [0.54, 0.57, 0.61]
RUBBER = [0.09, 0.10, 0.11]
PAD_COLOR = [0.17, 0.18, 0.21]
STACK_IRON = [0.16, 0.17, 0.19]
PLATE_DARK = [0.15, 0.16, 0.18]
PIN_RED = [0.82, 0.16, 0.16]

TARGET_KEYS = [
    "high_row_plate",
    "high_row_plate~m=single",
    "plate_row",
    "plate_row~m=single",
    "seated_row_machine",
    "seated_row_machine~m=single",
    "tbar_row_machine",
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
    """Extract per-frame (N, 3) left (-X) and right (+X) grip centers from existing clip."""
    n = len(clip["acts"])
    cands = [
        o for o in clip["objects"]
        if o["name"] == grip_prefix or o["name"].startswith(grip_prefix + ".")
    ]
    if not cands:
        raise ValueError(f"No grip objects matching {grip_prefix!r} found")
    tracks = [_world_centers(o) for o in cands]
    if single_arm:
        active = max(tracks, key=lambda t: abs(t[0, 0]))
        if len(active) == 1:
            active = np.repeat(active, n, axis=0)
        # Active hand in all gb single-arm clips is on +X; mirror to -X at f0 for idle arm
        idle_p0 = np.array([-active[0, 0], active[0, 1], active[0, 2]], dtype=float)
        idle = np.repeat(idle_p0[None, :], n, axis=0)
        if active[0, 0] >= 0:
            return idle, active
        return active, idle
    left = min(tracks, key=lambda t: t[0, 0])
    right = max(tracks, key=lambda t: t[0, 0])
    if len(left) == 1:
        left = np.repeat(left, n, axis=0)
    if len(right) == 1:
        right = np.repeat(right, n, axis=0)
    return left, right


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


def swing_obj(obj, pivot, rots):
    """Rigidly rotate a static object about world pivot by rots (N rotations)."""
    m0 = np.asarray(obj["m"][0], dtype=float).reshape(4, 4)
    p0 = m0[3, :3]
    r0_t = m0[:3, :3]  # stored transposed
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


def solve_lever_kinematics(pivot_yz, grip_yz_seq, l_arm, l_clevis, pick="upper"):
    """Solve 2-bar rigid linkage in Y-Z plane."""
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
        c1 = (my - h * dz / d, mz + h * dy / d)
        c2 = (my + h * dz / d, mz - h * dy / d)
        if pick == "upper":
            tip = c1 if c1[1] >= c2[1] else c2
        elif pick == "lower":
            tip = c1 if c1[1] <= c2[1] else c2
        elif pick == "front":
            tip = c1 if c1[0] <= c2[0] else c2
        else:
            tip = c1 if c1[0] >= c2[0] else c2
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


def _olympic_plate_profile(radius=0.225, thick=0.042):
    ht = thick * 0.5
    return [
        (0.026, -ht),
        (0.060, -ht),
        (0.065, -ht * 0.67),
        (radius - 0.040, -ht * 0.67),
        (radius - 0.030, -ht),
        (radius, -ht),
        (radius, ht),
        (radius - 0.030, ht),
        (radius - 0.040, ht * 0.67),
        (0.065, ht * 0.67),
        (0.060, ht),
        (0.026, ht),
    ]


# ============================================================================
# 1. HAMMER STRENGTH ISO-LATERAL HIGH ROW (high_row_plate / ~m=single)
# ============================================================================
def build_high_row(clip, cfg):
    n = len(clip["acts"])
    single = cfg["single_arm"]
    grip_l, grip_r = _extract_grips(clip, "neutral_grip", single_arm=single)
    pivot_y, pivot_z = cfg["pivot_yz"]
    l_arm = cfg["l_arm"]
    l_clevis = cfg["l_clevis"]

    tips_r_yz, ang_r = solve_lever_kinematics((pivot_y, pivot_z), grip_r[:, 1:], l_arm, l_clevis, pick="upper")
    rot_r = Rotation.from_euler("x", ang_r)
    if single:
        tips_l_yz = np.repeat(tips_r_yz[:1], n, axis=0)
        rot_l = Rotation.from_euler("x", np.zeros(n, dtype=float))
    else:
        tips_l_yz, ang_l = solve_lever_kinematics((pivot_y, pivot_z), grip_l[:, 1:], l_arm, l_clevis, pick="upper")
        rot_l = Rotation.from_euler("x", ang_l)

    objs = []

    # 1. Floor base frame (Hammer Strength charcoal/silver H-Y footprint)
    base_x = 0.42
    y_front = -0.50
    y_back = 0.74
    objs.append(make_tube_obj("base_spine", [0.0, y_front, 0.04], [0.0, y_back - 0.06, 0.04], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_cross", [-0.34, y_front, 0.04], [0.34, y_front, 0.04], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("base_mid_cross", [-base_x, 0.22, 0.04], [base_x, 0.22, 0.04], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("base_back_cross", [-base_x, y_back, 0.04], [base_x, y_back, 0.04], 0.060, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"base_side_{tag}", [s * base_x, 0.20, 0.04], [s * base_x, y_back, 0.04], 0.060, FRAME_BLACK))
        add_foot_pad(objs, f"front_{tag}", s * 0.34, y_front)
        add_foot_pad(objs, f"mid_{tag}", s * base_x, 0.22)
        add_foot_pad(objs, f"back_{tag}", s * base_x, y_back)

    # 2. Seat post & contoured seat pad (butt_z = 0.474 -> seat_top = 0.470)
    seat_y = -0.02
    seat_top = cfg["butt_z"] - 0.004
    seat_bot = seat_top - 0.068
    objs.append(make_tube_obj("seat_post_outer", [0.0, seat_y, 0.04], [0.0, seat_y, seat_bot - 0.06], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("seat_post_inner", [0.0, seat_y, seat_bot - 0.08], [0.0, seat_y, seat_bot + 0.01], 0.040, CHROME))
    objs.append(make_cyl_obj("seat_pop_pin", [(0.007, 0.0), (0.007, 0.03), (0.016, 0.032), (0.016, 0.050)], [0.029, seat_y, seat_bot - 0.10], PIN_RED, axis=0, sides=16))
    objs.append(make_box_obj("seat_pad", [-0.18, seat_y - 0.17, seat_bot], [0.18, seat_y + 0.17, seat_top], PAD_COLOR, bevel=0.014))

    # 3. Front chest-pad arch post & vertical chest pad (chest_front_y = -0.161)
    chest_back_y = cfg["chest_front_y"] - 0.004  # pad face touching chest
    chest_post_y = -0.44
    objs.append(make_tube_obj("chest_front_post", [0.0, chest_post_y, 0.04], [0.0, chest_post_y, 1.14], 0.054, FRAME_DARK))
    objs.append(make_tube_obj("chest_top_arch", [0.0, chest_post_y, 1.14], [0.0, chest_back_y - 0.09, 1.14], 0.048, FRAME_DARK))
    objs.append(make_tube_obj("chest_mid_arm", [0.0, chest_post_y, 0.96], [0.0, chest_back_y - 0.07, 0.96], 0.046, FRAME_DARK))
    objs.append(make_box_obj("chest_pad_backer", [-0.125, chest_back_y - 0.085, 0.80], [0.125, chest_back_y - 0.062, 1.18], FRAME_BLACK, bevel=0.004))
    objs.append(make_box_obj("chest_pad", [-0.115, chest_back_y - 0.064, 0.81], [0.115, chest_back_y, 1.17], PAD_COLOR, bevel=0.014))

    # 4. Clean twin thigh-hold foam rollers mounted on front post (thigh_top_z = 0.651)
    roller_r = 0.050
    roller_z = cfg["thigh_top_z"] + roller_r + 0.004
    roller_y = -0.37
    objs.append(make_tube_obj("thigh_bracket", [0.0, chest_post_y, roller_z], [0.0, roller_y, roller_z], 0.040, FRAME_BLACK))
    objs.append(make_cyl_obj("thigh_axle", [(0.014, -0.24), (0.014, 0.24)], [0.0, roller_y, roller_z], CHROME, axis=0, sides=16))
    for s, tag in ((-1, "l"), (1, "r")):
        lo, hi = (s * 0.04, s * 0.23)
        lo, hi = min(lo, hi), max(lo, hi)
        prof = [(0.016, lo), (roller_r * 0.92, lo + 0.010), (roller_r, lo + 0.020), (roller_r, hi - 0.020), (roller_r * 0.92, hi - 0.010), (0.016, hi)]
        objs.append(make_cyl_obj(f"thigh_roller_{tag}", prof, [0.0, roller_y, roller_z], PAD_COLOR, axis=0, sides=24))

    # 5. Rear Hammer Strength angled A-frame tower + spare plate storage horns
    tower_x = 0.34
    for s, tag in ((-1, "l"), (1, "r")):
        tx = s * tower_x
        objs.append(make_tube_obj(f"tower_leg_front_{tag}", [s * base_x, 0.22, 0.04], [tx, pivot_y, pivot_z], 0.064, FRAME_SILVER))
        objs.append(make_tube_obj(f"tower_leg_back_{tag}", [s * base_x, y_back, 0.04], [tx, pivot_y + 0.14, pivot_z - 0.04], 0.064, FRAME_SILVER))
        objs.append(make_tube_obj(f"tower_top_cap_{tag}", [tx, pivot_y - 0.04, pivot_z], [tx, pivot_y + 0.18, pivot_z - 0.04], 0.066, FRAME_DARK))
        objs.append(
            make_box_obj(
                f"tower_bearing_{tag}",
                [tx - 0.052, pivot_y - 0.052, pivot_z - 0.052],
                [tx + 0.052, pivot_y + 0.052, pivot_z + 0.052],
                FRAME_BLACK,
                bevel=0.006,
            )
        )
        # 2 spare plate storage horns on rear A-frame leg
        for h_idx, (frac, pr) in enumerate([(0.30, 0.205), (0.60, 0.165)]):
            hx = s * (base_x + (tower_x - base_x) * frac)
            hy = y_back + (pivot_y + 0.14 - y_back) * frac
            hz = 0.04 + (pivot_z - 0.04 - 0.04) * frac
            objs.append(make_rod_obj(f"storage_horn_{tag}_{h_idx}", [hx, hy, hz], [hx + s * 0.22, hy, hz], 0.023, CHROME))
            objs.append(make_cyl_obj(f"stored_plate_{tag}_{h_idx}", [(0.025, -0.018), (pr, -0.018), (pr, 0.018), (0.025, 0.018)], [hx + s * 0.075, hy, hz], PLATE_DARK, axis=0, sides=28))

    # Horizontal ladder rungs connecting left & right rear A-frame legs
    for idx, frac in enumerate([0.30, 0.60, 0.94]):
        half_x = base_x + (tower_x - base_x) * frac
        ry = y_back + (pivot_y + 0.14 - y_back) * frac
        rz = 0.04 + (pivot_z - 0.04 - 0.04) * frac
        objs.append(make_tube_obj(f"tower_rung_{idx}", [-half_x, ry, rz], [half_x, ry, rz], 0.050, FRAME_DARK))

    # 6. Twin independent Hammer Strength iso-lateral upper lever arms
    for side, g_seq, t_yz, r_side, is_active, suffix, g_name in (
        (-1, grip_l, tips_l_yz, rot_l, not single, ".001" if not single else "_idle", "neutral_grip.001" if not single else "idle_grip_bar"),
        (1, grip_r, tips_r_yz, rot_r, True, "", "neutral_grip"),
    ):
        tag = "r" if side > 0 else "l"
        arm_x = side * (tower_x + 0.072)
        gx = float(g_seq[0, 0])
        piv_s = np.array([arm_x, pivot_y, pivot_z], dtype=float)

        # Chrome pivot axle stub
        objs.append(make_cyl_obj(f"pivot_axle_{tag}", [(0.024, -0.095), (0.024, 0.095)], [side * tower_x, pivot_y, pivot_z], CHROME, axis=0, sides=20))

        # Rear loading tail (swings UP on pull, stays inside camera frame)
        tail_y = pivot_y + 0.30
        tail_z = pivot_z - 0.34
        tip0_y, tip0_z = float(t_yz[0, 0]), float(t_yz[0, 1])
        elbow_y = pivot_y + 0.48 * (tip0_y - pivot_y)
        elbow_z = pivot_z + 0.48 * (tip0_z - pivot_z) + 0.10
        elbow_x = arm_x + 0.55 * (gx - arm_x)

        arm_hub = make_cyl_obj(f"arm_hub_{tag}", [(0.046, -0.044), (0.046, 0.044)], piv_s, LEVER_RED, axis=0, sides=24)
        arm_tail = make_tube_obj(f"arm_tail_{tag}", [arm_x, tail_y, tail_z], piv_s, 0.058, LEVER_RED, depth=0.070)
        arm_upper = make_tube_obj(f"arm_upper_{tag}", piv_s, [elbow_x, elbow_y, elbow_z], 0.056, LEVER_RED, depth=0.066)
        arm_fore = make_tube_obj(f"arm_fore_{tag}", [elbow_x, elbow_y, elbow_z], [gx, tip0_y, tip0_z], 0.048, LEVER_RED, depth=0.056)
        arm_elbow = make_cyl_obj(f"arm_elbow_{tag}", [(0.030, -0.030), (0.030, 0.030)], [elbow_x, elbow_y, elbow_z], LEVER_RED, axis=0, sides=20)

        # Chrome loading horn pointing outward along ±X
        horn_len = 0.26
        horn_start_x = arm_x + side * 0.032
        horn_mid_x = horn_start_x + side * (horn_len * 0.5)
        horn_name = "plate_horn" + suffix if is_active else "idle_plate_horn"
        plate_horn = make_cyl_obj(horn_name, [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)], [horn_mid_x, tail_y, tail_z], CHROME, axis=0, sides=24)
        flange = make_cyl_obj(f"horn_flange_{tag}", [(0.042, -0.012), (0.042, 0.012)], [horn_start_x + side * 0.014, tail_y, tail_z], RUBBER, axis=0, sides=20)

        plate_x = horn_start_x + side * 0.055
        plate_name = ("loaded_plate" + suffix) if is_active else "stored_plate_idle"
        loaded_plate = make_cyl_obj(plate_name, _olympic_plate_profile(0.220, 0.042), [plate_x, tail_y, tail_z], PLATE_DARK, axis=0, sides=32)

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
            objs.extend(moving_parts)
            objs.append(make_rod_obj(f"handle_clevis_{tag}", [gx, tip0_y, tip0_z], g_seq[0], 0.013, STEEL))
            g_mats = [_mat_identity(g_seq[0])]

        g_prof = [(0.016, -0.072), (0.022, -0.064), (0.022, 0.064), (0.016, 0.072)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=0, sides=20, mats=g_mats))

    return objs


# ============================================================================
# 2. HAMMER STRENGTH ISO-LATERAL PLATE ROW (plate_row / ~m=single)
# ============================================================================
def build_plate_row(clip, cfg):
    n = len(clip["acts"])
    single = cfg["single_arm"]
    grip_l, grip_r = _extract_grips(clip, "neutral_grip", single_arm=single)
    pivot_y, pivot_z = cfg["pivot_yz"]
    l_arm = cfg["l_arm"]
    l_clevis = cfg["l_clevis"]

    tips_r_yz, ang_r = solve_lever_kinematics((pivot_y, pivot_z), grip_r[:, 1:], l_arm, l_clevis, pick="lower")
    rot_r = Rotation.from_euler("x", ang_r)
    if single:
        tips_l_yz = np.repeat(tips_r_yz[:1], n, axis=0)
        rot_l = Rotation.from_euler("x", np.zeros(n, dtype=float))
    else:
        tips_l_yz, ang_l = solve_lever_kinematics((pivot_y, pivot_z), grip_l[:, 1:], l_arm, l_clevis, pick="lower")
        rot_l = Rotation.from_euler("x", ang_l)

    objs = []

    # 1. Heavy dark charcoal Hammer Strength H-base frame
    base_x = 0.50
    y_front = -0.88
    y_back = 0.46
    objs.append(make_tube_obj("base_spine", [0.0, y_front + 0.08, 0.045], [0.0, y_back, 0.045], 0.066, FRAME_BLACK))
    objs.append(make_tube_obj("base_front_cross", [-base_x, y_front + 0.06, 0.045], [base_x, y_front + 0.06, 0.045], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("base_mid_cross", [-base_x, pivot_y, 0.045], [base_x, pivot_y, 0.045], 0.060, FRAME_BLACK))
    objs.append(make_tube_obj("base_back_cross", [-base_x, y_back, 0.045], [base_x, y_back, 0.045], 0.062, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"base_side_{tag}", [s * base_x, y_front, 0.045], [s * base_x, y_back, 0.045], 0.064, FRAME_BLACK))
        add_foot_pad(objs, f"front_{tag}", s * base_x, y_front, w=0.11, d=0.14)
        add_foot_pad(objs, f"back_{tag}", s * base_x, y_back, w=0.11, d=0.14)
        # Rear spare plate storage horns on base
        objs.append(make_tube_obj(f"storage_post_{tag}", [s * base_x, y_back - 0.04, 0.05], [s * base_x, y_back - 0.04, 0.28], 0.052, FRAME_DARK))
        objs.append(make_rod_obj(f"storage_horn_{tag}", [s * base_x, y_back - 0.04, 0.25], [s * (base_x + 0.22), y_back - 0.04, 0.25], 0.023, CHROME))
        objs.append(make_cyl_obj(f"stored_plate_{tag}", [(0.025, -0.018), (0.195, -0.018), (0.195, 0.018), (0.025, 0.018)], [s * (base_x + 0.075), y_back - 0.04, 0.25], PLATE_DARK, axis=0, sides=28))

    # 2. Properly positioned adjustable seat (butt y in [0.024, 0.182], butt_z = 0.620)
    seat_y = cfg["seat_y"]
    seat_top = cfg["butt_z"] - 0.004
    seat_bot = seat_top - 0.072
    objs.append(make_tube_obj("seat_post_outer", [0.0, seat_y, 0.045], [0.0, seat_y, seat_bot - 0.14], 0.064, FRAME_DARK))
    objs.append(make_tube_obj("seat_post_inner", [0.0, seat_y, seat_bot - 0.16], [0.0, seat_y, seat_bot + 0.01], 0.044, CHROME))
    objs.append(make_cyl_obj("seat_pop_pin", [(0.008, 0.0), (0.008, 0.036), (0.017, 0.038), (0.017, 0.058)], [0.032, seat_y, seat_bot - 0.18], PIN_RED, axis=0, sides=16))
    objs.append(make_box_obj("seat_pad", [-0.19, seat_y - 0.175, seat_bot], [0.19, seat_y + 0.175, seat_top], PAD_COLOR, bevel=0.015))

    # 3. Central angled chest-pad mast & contoured chest pad (chest_front_y = -0.110)
    chest_back_y = cfg["chest_front_y"] - 0.005
    objs.append(make_tube_obj("chest_post_main", [0.0, -0.44, 0.045], [0.0, -0.22, 1.02], 0.062, FRAME_DARK))
    objs.append(make_tube_obj("chest_post_brace", [0.0, -0.22, 0.045], [0.0, -0.34, 0.50], 0.048, FRAME_BLACK))
    objs.append(make_tube_obj("chest_adjust_slide", [0.0, -0.24, 1.01], [0.0, chest_back_y - 0.055, 1.01], 0.040, CHROME))
    objs.append(make_cyl_obj("chest_pop_pin", [(0.007, 0.0), (0.007, 0.03), (0.015, 0.032), (0.015, 0.050)], [0.025, -0.23, 0.96], PIN_RED, axis=0, sides=16))
    tilt_chest = Rotation.from_euler("x", np.radians(-10.0)).as_matrix()
    objs.append(make_box_obj("chest_pad_backer", [-0.13, chest_back_y - 0.075, 0.87], [0.13, chest_back_y - 0.055, 1.18], FRAME_BLACK, bevel=0.004, rot_mat=tilt_chest))
    objs.append(make_box_obj("chest_pad", [-0.125, chest_back_y - 0.058, 0.88], [0.125, chest_back_y, 1.17], PAD_COLOR, bevel=0.015, rot_mat=tilt_chest))

    # 4. Dual angled footplates supporting user's shoes (feet x=±0.26, y=-0.36..-0.12, z_min=0.229)
    tilt_foot = Rotation.from_euler("x", np.radians(20.0)).as_matrix()
    for s, tag in ((-1, "l"), (1, "r")):
        fx = s * 0.25
        objs.append(make_tube_obj(f"footrest_stay_{tag}", [fx, -0.34, 0.045], [fx, -0.25, 0.20], 0.044, FRAME_DARK))
        objs.append(make_box_obj(f"footrest_{tag}", [fx - 0.095, -0.36, 0.185], [fx + 0.095, -0.14, 0.220], RUBBER, bevel=0.005, rot_mat=tilt_foot))

    # 5. Twin angled A-bracket low pivot towers & rubber arm stops
    piv_x = 0.40
    for s, tag in ((-1, "l"), (1, "r")):
        px = s * piv_x
        objs.append(make_tube_obj(f"pivot_leg_front_{tag}", [s * base_x, -0.74, 0.045], [px, pivot_y, pivot_z], 0.058, FRAME_DARK))
        objs.append(make_tube_obj(f"pivot_leg_back_{tag}", [s * base_x, -0.14, 0.045], [px, pivot_y, pivot_z], 0.058, FRAME_DARK))
        objs.append(
            make_box_obj(
                f"pivot_bearing_{tag}",
                [px - 0.048, pivot_y - 0.052, pivot_z - 0.052],
                [px + 0.048, pivot_y + 0.052, pivot_z + 0.052],
                FRAME_BLACK,
                bevel=0.007,
            )
        )
        # Rubber arm stop bumper under front loading boom
        objs.append(make_tube_obj(f"stop_post_{tag}", [s * (piv_x + 0.06), -0.66, 0.045], [s * (piv_x + 0.06), -0.66, 0.24], 0.048, FRAME_DARK))
        objs.append(make_box_obj(f"arm_stop_{tag}", [s * (piv_x + 0.06) - 0.045, -0.71, 0.235], [s * (piv_x + 0.06) + 0.045, -0.61, 0.275], RUBBER, bevel=0.005))

    # 6. Twin independent RED iso-lateral low-pivot lever arms
    for side, g_seq, t_yz, r_side, is_active, suffix, g_name in (
        (-1, grip_l, tips_l_yz, rot_l, not single, ".001" if not single else "_idle", "neutral_grip.001" if not single else "idle_grip_bar"),
        (1, grip_r, tips_r_yz, rot_r, True, "", "neutral_grip"),
    ):
        tag = "r" if side > 0 else "l"
        arm_x = side * (piv_x + 0.068)
        gx = float(g_seq[0, 0])
        piv_s = np.array([arm_x, pivot_y, pivot_z], dtype=float)

        # Chrome pivot axle stub
        objs.append(make_cyl_obj(f"pivot_axle_{tag}", [(0.024, -0.095), (0.024, 0.095)], [side * piv_x, pivot_y, pivot_z], CHROME, axis=0, sides=20))

        # Front lower loading boom (swings UP on backward pull)
        load_y = pivot_y - 0.38
        load_z = pivot_z + 0.06
        tip0_y, tip0_z = float(t_yz[0, 0]), float(t_yz[0, 1])
        mid_y = pivot_y + 0.55 * (tip0_y - pivot_y) - 0.06
        mid_z = pivot_z + 0.55 * (tip0_z - pivot_z)

        arm_hub = make_cyl_obj(f"arm_hub_{tag}", [(0.048, -0.044), (0.048, 0.044)], piv_s, LEVER_RED, axis=0, sides=24)
        arm_load = make_tube_obj(f"arm_load_{tag}", piv_s, [arm_x, load_y, load_z], 0.058, LEVER_RED, depth=0.068)
        arm_lower = make_tube_obj(f"arm_lower_{tag}", piv_s, [arm_x, mid_y, mid_z], 0.060, LEVER_RED, depth=0.072)
        arm_upper = make_tube_obj(f"arm_upper_{tag}", [arm_x, mid_y, mid_z], [arm_x, tip0_y, tip0_z], 0.054, LEVER_RED, depth=0.064)
        arm_knee = make_cyl_obj(f"arm_knee_{tag}", [(0.032, -0.032), (0.032, 0.032)], [arm_x, mid_y, mid_z], LEVER_RED, axis=0, sides=20)
        # Handle inward bridge from arm_x to grip x
        grip_bridge = make_tube_obj(f"grip_bridge_{tag}", [arm_x, tip0_y, tip0_z], [gx, tip0_y, tip0_z], 0.038, FRAME_DARK)

        # Chrome loading horn pointing outward along ±X
        horn_len = 0.28
        horn_start_x = arm_x + side * 0.032
        horn_mid_x = horn_start_x + side * (horn_len * 0.5)
        horn_name = "plate_horn" + suffix if is_active else "idle_plate_horn"
        plate_horn = make_cyl_obj(horn_name, [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)], [horn_mid_x, load_y, load_z], CHROME, axis=0, sides=24)
        flange = make_cyl_obj(f"horn_flange_{tag}", [(0.044, -0.012), (0.044, 0.012)], [horn_start_x + side * 0.014, load_y, load_z], RUBBER, axis=0, sides=20)

        plate_x = horn_start_x + side * 0.056
        plate_name = ("loaded_plate" + suffix) if is_active else "stored_plate_idle"
        loaded_plate = make_cyl_obj(plate_name, _olympic_plate_profile(0.220, 0.042), [plate_x, load_y, load_z], PLATE_DARK, axis=0, sides=32)

        collar_x = plate_x + side * 0.040
        collar_name = ("collar" + suffix) if is_active else "idle_collar"
        collar = make_cyl_obj(collar_name, [(0.026, -0.016), (0.036, -0.016), (0.036, 0.016), (0.026, 0.016)], [collar_x, load_y, load_z], STEEL, axis=0, sides=20)

        moving_parts = [arm_hub, arm_load, arm_lower, arm_knee, arm_upper, grip_bridge, plate_horn, flange, loaded_plate, collar]
        if is_active:
            for part in moving_parts:
                objs.append(swing_obj(part, piv_s, r_side))
            tip_seq = np.column_stack([np.full(n, gx), t_yz[:, 0], t_yz[:, 1]])
            objs.append(make_dynamic_rod_obj(f"handle_clevis_{tag}", tip_seq, g_seq, 0.014, STEEL))
            g_mats = _track_mats(g_seq)
            top_grip_seq = g_seq + np.array([side * 0.05, 0.0, 0.085])
            top_mats = _track_mats(top_grip_seq)
        else:
            objs.extend(moving_parts)
            objs.append(make_rod_obj(f"handle_clevis_{tag}", [gx, tip0_y, tip0_z], g_seq[0], 0.014, STEEL))
            g_mats = [_mat_identity(g_seq[0])]
            top_mats = [_mat_identity(g_seq[0] + np.array([side * 0.05, 0.0, 0.085]))]

        # Vertical neutral grip centered on exact hand trajectory + secondary top pronated handle
        g_prof = [(0.015, -0.085), (0.021, -0.075), (0.021, 0.075), (0.015, 0.085)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=2, sides=20, mats=g_mats))
        objs.append(make_cyl_obj(f"pronated_grip_{tag}", [(0.014, -0.065), (0.019, -0.055), (0.019, 0.055), (0.014, 0.065)], [0, 0, 0], RUBBER, axis=0, sides=16, mats=top_mats))

    return objs


# ============================================================================
# 3. PIN-LOADED SEATED ROW (seated_row_machine / ~m=single)
#    Life Fitness Insignia / gym80 Dual Seated Row (low front pivot + compact open front stack)
# ============================================================================
def _add_front_weight_stack(objs, y_stack, lift_seq, tower_h=1.56):
    """Build compact open-side front weight stack tower so both left & right cameras see plates clearly."""
    n = len(lift_seq)
    w_x = 0.36
    d_y = 0.21

    # Base & top cap
    objs.append(make_box_obj("stack_base", [-w_x * 0.5 - 0.04, y_stack - d_y * 0.5 - 0.04, 0.02], [w_x * 0.5 + 0.04, y_stack + d_y * 0.5 + 0.04, 0.07], FRAME_BLACK, bevel=0.004))
    objs.append(make_box_obj("stack_top_cap", [-w_x * 0.5 - 0.04, y_stack - d_y * 0.5 - 0.04, tower_h - 0.055], [w_x * 0.5 + 0.04, y_stack + d_y * 0.5 + 0.04, tower_h], FRAME_BLACK, bevel=0.004))
    add_foot_pad(objs, "stack_l", -w_x * 0.5 - 0.02, y_stack, w=0.09, d=0.22)
    add_foot_pad(objs, "stack_r", w_x * 0.5 + 0.02, y_stack, w=0.09, d=0.22)

    # 2 side upright columns (open sides -> plates and selector pin clearly visible from ±X cameras!)
    for s, tag in ((-1, "l"), (1, "r")):
        cx = s * (w_x * 0.5 + 0.016)
        objs.append(make_tube_obj(f"stack_col_{tag}", [cx, y_stack, 0.05], [cx, y_stack, tower_h - 0.04], 0.052, FRAME_SILVER))

    # Front-only shroud panel (on -Y outer face, never obstructing side camera views)
    objs.append(
        make_box_obj(
            "stack_shroud_front",
            [-w_x * 0.5 - 0.01, y_stack - d_y * 0.5 - 0.024, 0.075],
            [w_x * 0.5 + 0.01, y_stack - d_y * 0.5 - 0.010, tower_h - 0.06],
            FRAME_DARK,
            bevel=0.002,
        )
    )

    # 2 chrome guide rods
    for s, tag in ((-1, "l"), (1, "r")):
        gx = s * 0.115
        objs.append(make_rod_obj(f"guide_rod_{tag}", [gx, y_stack, 0.07], [gx, y_stack, tower_h - 0.05], 0.012, CHROME))

    # 16 weight stack plates (top 7 moving = selected_plate_0..6, bottom 9 resting = rest_plate_0..8)
    n_total = 16
    n_selected = 7
    pitch = 0.048
    thick = 0.041
    pw = 0.30
    pd = 0.165
    bottom_z = 0.12
    top_plate_z0 = bottom_z + (n_total - 1) * pitch  # 0.84 m (plenty of lift room up to 1.45 m)

    for i in range(n_total):
        zc = top_plate_z0 - i * pitch
        if i < n_selected:
            pos_seq = np.column_stack([np.zeros(n), np.full(n, y_stack), zc + lift_seq])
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
                    [-pw * 0.5, y_stack - pd * 0.5, zc - thick * 0.5],
                    [pw * 0.5, y_stack + pd * 0.5, zc + thick * 0.5],
                    STACK_IRON,
                    bevel=0.003,
                )
            )

    # Selector pin sticking toward user (+Y) from bottom selected plate
    pin_z0 = top_plate_z0 - (n_selected - 1) * pitch
    pin_y0 = y_stack + pd * 0.5
    pin_pos = np.column_stack([np.zeros(n), np.full(n, pin_y0), pin_z0 + lift_seq])
    objs.append(make_cyl_obj("selector_pin", [(0.006, -0.045), (0.006, 0.045)], [0, 0, 0], CHROME, axis=1, sides=16, mats=_track_mats(pin_pos)))
    objs.append(make_cyl_obj("selector_pin_knob", [(0.017, 0.038), (0.017, 0.070)], [0, 0, 0], PIN_RED, axis=1, sides=16, mats=_track_mats(pin_pos)))

    # Selector rod
    rod_bot = pin_z0 - 0.04
    rod_top = top_plate_z0 + 0.09
    rod_len = rod_top - rod_bot
    rod_mid = 0.5 * (rod_bot + rod_top)
    rod_pos = np.column_stack([np.zeros(n), np.full(n, y_stack), rod_mid + lift_seq])
    objs.append(make_cyl_obj("selector_rod", [(0.012, -rod_len * 0.5), (0.012, rod_len * 0.5)], [0, 0, 0], CHROME, axis=2, sides=16, mats=_track_mats(rod_pos)))
    return top_plate_z0 + 0.09


def build_pin_seated_row(clip, cfg):
    n = len(clip["acts"])
    single = cfg["single_arm"]
    grip_l, grip_r = _extract_grips(clip, "grip_neutral_underhand", single_arm=single)
    pivot_y, pivot_z = cfg["pivot_yz"]
    l_arm = cfg["l_arm"]
    l_clevis = cfg["l_clevis"]

    tips_r_yz, ang_r = solve_lever_kinematics((pivot_y, pivot_z), grip_r[:, 1:], l_arm, l_clevis, pick="lower")
    rot_r = Rotation.from_euler("x", ang_r)
    if single:
        tips_l_yz = np.repeat(tips_r_yz[:1], n, axis=0)
        rot_l = Rotation.from_euler("x", np.zeros(n, dtype=float))
    else:
        tips_l_yz, ang_l = solve_lever_kinematics((pivot_y, pivot_z), grip_l[:, 1:], l_arm, l_clevis, pick="lower")
        rot_l = Rotation.from_euler("x", ang_l)

    objs = []

    # 1. Clean low-profile floor base frame (Life Fitness Insignia / gym80 style)
    y_stack = -1.12
    y_back = 0.22
    objs.append(make_tube_obj("base_spine", [0.0, y_stack, 0.04], [0.0, y_back, 0.04], 0.062, FRAME_BLACK))
    objs.append(make_tube_obj("base_back_cross", [-0.32, y_back, 0.04], [0.32, y_back, 0.04], 0.056, FRAME_BLACK))
    objs.append(make_tube_obj("base_pivot_cross", [-0.36, pivot_y, 0.04], [0.36, pivot_y, 0.04], 0.056, FRAME_BLACK))
    add_foot_pad(objs, "back_l", -0.32, y_back)
    add_foot_pad(objs, "back_r", 0.32, y_back)
    add_foot_pad(objs, "piv_l", -0.36, pivot_y)
    add_foot_pad(objs, "piv_r", 0.36, pivot_y)

    # 2. Seat post & contoured seat pad (butt_z = 0.476 -> seat_top = 0.472)
    seat_y = -0.05
    seat_top = cfg["butt_z"] - 0.004
    seat_bot = seat_top - 0.068
    objs.append(make_tube_obj("seat_post_outer", [0.0, seat_y, 0.04], [0.0, seat_y, seat_bot - 0.08], 0.058, FRAME_DARK))
    objs.append(make_tube_obj("seat_post_inner", [0.0, seat_y, seat_bot - 0.10], [0.0, seat_y, seat_bot + 0.01], 0.040, CHROME))
    objs.append(make_cyl_obj("seat_pop_pin", [(0.007, 0.0), (0.007, 0.03), (0.016, 0.032), (0.016, 0.050)], [0.029, seat_y, seat_bot - 0.12], PIN_RED, axis=0, sides=16))
    objs.append(make_box_obj("seat_pad", [-0.18, seat_y - 0.165, seat_bot], [0.18, seat_y + 0.165, seat_top], PAD_COLOR, bevel=0.014))

    # 3. Central chest-pad upright mast + horizontal adjuster + vertical chest pad (NO tall overhead mast!)
    chest_back_y = cfg["chest_front_y"] - 0.004  # -0.182
    mast_y = -0.46
    objs.append(make_tube_obj("chest_mast", [0.0, mast_y, 0.04], [0.0, mast_y, 1.03], 0.058, FRAME_SILVER))
    objs.append(make_tube_obj("chest_mast_gusset", [0.0, -0.32, 0.04], [0.0, mast_y, 0.36], 0.046, FRAME_DARK))
    objs.append(make_tube_obj("chest_adjust_bar", [0.0, mast_y, 0.98], [0.0, chest_back_y - 0.055, 0.98], 0.038, CHROME))
    objs.append(make_cyl_obj("chest_pop_pin", [(0.007, 0.0), (0.007, 0.03), (0.015, 0.032), (0.015, 0.048)], [0.028, mast_y, 0.94], PIN_RED, axis=0, sides=16))
    objs.append(make_box_obj("chest_pad_backer", [-0.125, chest_back_y - 0.075, 0.84], [0.125, chest_back_y - 0.055, 1.14], FRAME_BLACK, bevel=0.004))
    objs.append(make_box_obj("chest_pad", [-0.12, chest_back_y - 0.058, 0.85], [0.12, chest_back_y, 1.13], PAD_COLOR, bevel=0.014))

    # 4. Dual angled footplates supporting user's feet (feet x=±0.18, y=-0.873..-0.589, z_min=0.198)
    tilt_foot = Rotation.from_euler("x", np.radians(38.0)).as_matrix()
    for s, tag in ((-1, "l"), (1, "r")):
        fx = s * 0.145
        objs.append(make_tube_obj(f"foot_stay_{tag}", [0.0, -0.84, 0.04], [fx, -0.82, 0.21], 0.040, FRAME_DARK))
        objs.append(make_box_obj(f"foot_plate_{tag}", [fx - 0.072, -0.89, 0.204], [fx + 0.072, -0.73, 0.236], RUBBER, bevel=0.005, rot_mat=tilt_foot))

    # 5. Low front pivot brackets & horizontal tie frame to stack tower
    piv_x = 0.30
    for s, tag in ((-1, "l"), (1, "r")):
        px = s * piv_x
        objs.append(make_tube_obj(f"pivot_post_{tag}", [px, pivot_y, 0.04], [px, pivot_y, pivot_z], 0.054, FRAME_SILVER))
        objs.append(make_tube_obj(f"pivot_tie_{tag}", [px, pivot_y, pivot_z], [s * 0.20, y_stack + 0.10, 0.22], 0.046, FRAME_DARK))
        objs.append(
            make_box_obj(
                f"pivot_bearing_{tag}",
                [px - 0.040, pivot_y - 0.045, pivot_z - 0.045],
                [px + 0.040, pivot_y + 0.045, pivot_z + 0.045],
                FRAME_BLACK,
                bevel=0.006,
            )
        )
    objs.append(make_cyl_obj("pivot_axle", [(0.020, -0.38), (0.020, 0.38)], [0.0, pivot_y, pivot_z], CHROME, axis=0, sides=20))

    # 6. Cable drive from lower lever cam/lug -> lower pulley -> stack top pulley -> weight stack
    # Lug on front side of active lever swings UP as handle pulls back (ang_r < 0)
    lug_rel = np.array([0.0, -0.24, 0.02], dtype=float)
    piv_center = np.array([0.0, pivot_y, pivot_z], dtype=float)
    lug_seq = piv_center[None, :] + rot_r.apply(lug_rel)
    low_pulley_1 = np.array([0.0, pivot_y - 0.24, 0.11], dtype=float)
    low_pulley_2 = np.array([0.0, y_stack, 0.11], dtype=float)
    top_pulley = np.array([0.0, y_stack, 1.49], dtype=float)

    seg_lens = np.linalg.norm(lug_seq - low_pulley_1[None, :], axis=1)
    lift_seq = np.maximum(0.0, seg_lens - seg_lens[0])

    # Build compact open-side front weight stack tower driven by lift_seq
    stack_attach_z0 = _add_front_weight_stack(objs, y_stack, lift_seq, tower_h=1.56)

    # Pulleys & cables
    add_pulley(objs, "pulley_front_low", low_pulley_1, radius=0.048, axis=0)
    add_pulley(objs, "pulley_stack_low", low_pulley_2, radius=0.048, axis=0)
    add_pulley(objs, "pulley_stack_top", top_pulley, radius=0.052, axis=0)
    objs.append(make_box_obj("pulley_bracket_low", [-0.024, low_pulley_1[1] - 0.03, 0.04], [0.024, low_pulley_1[1] + 0.03, 0.13], FRAME_DARK))

    stack_top_seq = np.column_stack([np.zeros(n), np.full(n, y_stack), stack_attach_z0 + lift_seq])
    objs.append(make_dynamic_rod_obj("cable_lever_drop", lug_seq, np.repeat(low_pulley_1[None, :], n, axis=0), 0.005, RUBBER))
    objs.append(make_rod_obj("cable_base_run", low_pulley_1, low_pulley_2, 0.005, RUBBER))
    objs.append(make_rod_obj("cable_stack_rise", low_pulley_2, top_pulley, 0.005, RUBBER))
    objs.append(make_dynamic_rod_obj("cable_stack_drop", np.repeat(top_pulley[None, :], n, axis=0), stack_top_seq, 0.005, RUBBER))

    # Central cam arm connecting pivot axle to cable lug (rotates with active arm)
    cam_arm = make_tube_obj("cable_cam_arm", [0.0, pivot_y, pivot_z], [0.0, pivot_y - 0.24, pivot_z + 0.02], 0.036, FRAME_DARK)
    objs.append(swing_obj(cam_arm, piv_center, rot_r))

    # 7. Twin independent low-pivot curved lever arms + dual grips
    for side, g_seq, t_yz, r_side, is_active, suffix, g_name in (
        (-1, grip_l, tips_l_yz, rot_l, not single, ".001" if not single else "_idle", "grip_neutral_underhand" if not single else "idle_grip_bar"),
        (1, grip_r, tips_r_yz, rot_r, True, "", "grip_neutral_underhand.001"),
    ):
        tag = "r" if side > 0 else "l"
        arm_x = side * (piv_x + 0.058)
        gx = float(g_seq[0, 0])
        piv_s = np.array([arm_x, pivot_y, pivot_z], dtype=float)
        tip0_y, tip0_z = float(t_yz[0, 0]), float(t_yz[0, 1])
        knee_y = pivot_y + 0.50 * (tip0_y - pivot_y) - 0.07
        knee_z = pivot_z + 0.50 * (tip0_z - pivot_z)

        arm_hub = make_cyl_obj(f"arm_hub_{tag}", [(0.042, -0.036), (0.042, 0.036)], piv_s, LEVER_RED, axis=0, sides=22)
        arm_lower = make_tube_obj(f"arm_lower_{tag}", piv_s, [arm_x, knee_y, knee_z], 0.052, LEVER_RED, depth=0.062)
        arm_knee = make_cyl_obj(f"arm_knee_{tag}", [(0.028, -0.028), (0.028, 0.028)], [arm_x, knee_y, knee_z], LEVER_RED, axis=0, sides=18)
        arm_upper = make_tube_obj(f"arm_upper_{tag}", [arm_x, knee_y, knee_z], [arm_x, tip0_y, tip0_z], 0.046, LEVER_RED, depth=0.056)
        arm_bridge = make_tube_obj(f"arm_bridge_{tag}", [arm_x, tip0_y, tip0_z], [gx, tip0_y, tip0_z], 0.034, FRAME_DARK)

        moving_parts = [arm_hub, arm_lower, arm_knee, arm_upper, arm_bridge]
        if is_active:
            for part in moving_parts:
                objs.append(swing_obj(part, piv_s, r_side))
            tip_seq = np.column_stack([np.full(n, gx), t_yz[:, 0], t_yz[:, 1]])
            objs.append(make_dynamic_rod_obj(f"handle_clevis_{tag}", tip_seq, g_seq, 0.013, STEEL))
            g_mats = _track_mats(g_seq)
            top_mats = _track_mats(g_seq + np.array([side * 0.045, 0.0, 0.165]))
        else:
            objs.extend(moving_parts)
            objs.append(make_rod_obj(f"handle_clevis_{tag}", [gx, tip0_y, tip0_z], g_seq[0], 0.013, STEEL))
            g_mats = [_mat_identity(g_seq[0])]
            top_mats = [_mat_identity(g_seq[0] + np.array([side * 0.045, 0.0, 0.165]))]

        # Vertical neutral grip spanning the exact hand height + upper pronated grip bar
        g_prof = [(0.015, -0.105), (0.021, -0.095), (0.021, 0.160), (0.015, 0.170)]
        objs.append(make_cyl_obj(g_name, g_prof, [0, 0, 0], RUBBER, axis=2, sides=20, mats=g_mats))
        objs.append(make_cyl_obj(f"grip_high_{tag}", [(0.014, -0.068), (0.019, -0.058), (0.019, 0.058), (0.014, 0.068)], [0, 0, 0], RUBBER, axis=0, sides=16, mats=top_mats))

    return objs


# ============================================================================
# 4. HAMMER STRENGTH PLATE-LOADED T-BAR ROW (tbar_row_machine)
# ============================================================================
def build_tbar_row(clip, cfg):
    n = len(clip["acts"])
    by_name = {o["name"]: o for o in clip["objects"]}
    wh_seq = _world_centers(by_name["wide_handle"])
    pivot_y, pivot_z = cfg["pivot_yz"]
    pivot_3d = np.array([0.0, pivot_y, pivot_z], dtype=float)

    raw_ang = np.unwrap(np.arctan2(wh_seq[:, 2] - pivot_z, wh_seq[:, 1] - pivot_y))
    angles = raw_ang - raw_ang[0]
    rots = Rotation.from_euler("x", angles)

    objs = []

    # 1. Heavy Hammer Strength charcoal trapezoid/H base frame
    y_front = -1.06
    y_back = 0.94
    objs.append(make_tube_obj("base_front_cross", [-0.48, -0.84, 0.045], [0.48, -0.84, 0.045], 0.064, FRAME_BLACK))
    objs.append(make_tube_obj("base_mid_cross", [-0.48, 0.02, 0.045], [0.48, 0.02, 0.045], 0.058, FRAME_BLACK))
    objs.append(make_tube_obj("base_back_cross", [-0.48, pivot_y, 0.045], [0.48, pivot_y, 0.045], 0.064, FRAME_BLACK))
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"base_side_{tag}", [s * 0.48, y_front, 0.045], [s * 0.48, y_back, 0.045], 0.066, FRAME_BLACK))
        add_foot_pad(objs, f"front_{tag}", s * 0.48, y_front, w=0.11, d=0.15)
        add_foot_pad(objs, f"back_{tag}", s * 0.48, y_back, w=0.11, d=0.15)
        # Rear spare plate storage horns
        objs.append(make_tube_obj(f"storage_post_{tag}", [s * 0.48, 0.72, 0.045], [s * 0.48, 0.72, 0.27], 0.050, FRAME_DARK))
        objs.append(make_rod_obj(f"storage_horn_{tag}", [s * 0.48, 0.72, 0.24], [s * 0.68, 0.72, 0.24], 0.023, CHROME))
        objs.append(make_cyl_obj(f"stored_plate_{tag}", [(0.025, -0.018), (0.195, -0.018), (0.195, 0.018), (0.025, 0.018)], [s * 0.555, 0.72, 0.24], PLATE_DARK, axis=0, sides=28))

    # 2. Dual raised diamond-plate footplates (feet z_min = 0.388 -> deck top = 0.384)
    deck_top = cfg["foot_z"] - 0.004
    deck_bot = deck_top - 0.048
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"deck_support_f_{tag}", [s * 0.48, -0.14, 0.045], [s * 0.34, -0.10, deck_bot + 0.01], 0.056, FRAME_DARK))
        objs.append(make_tube_obj(f"deck_support_b_{tag}", [s * 0.48, 0.18, 0.045], [s * 0.34, 0.14, deck_bot + 0.01], 0.056, FRAME_DARK))
        objs.append(make_box_obj(f"foot_deck_{tag}", [s * 0.34 - 0.165, -0.26, deck_bot], [s * 0.34 + 0.165, 0.30, deck_top], RUBBER, bevel=0.006))

    # 3. Rear twin-plate pivot clevis tower + chrome axle
    for s, tag in ((-1, "l"), (1, "r")):
        objs.append(make_tube_obj(f"hinge_post_{tag}", [s * 0.22, pivot_y, 0.045], [s * 0.22, pivot_y, pivot_z + 0.04], 0.062, FRAME_SILVER))
        objs.append(make_tube_obj(f"hinge_gusset_{tag}", [s * 0.22, pivot_y - 0.20, 0.045], [s * 0.22, pivot_y, pivot_z - 0.02], 0.046, FRAME_DARK))
    objs.append(make_cyl_obj("pivot_axle", [(0.024, -0.28), (0.024, 0.28)], pivot_3d, CHROME, axis=0, sides=24))

    # 4. Front rubber bumper rest pedestal
    objs.append(make_tube_obj("rest_pedestal", [0.0, -0.84, 0.045], [0.0, -0.84, 0.43], 0.066, FRAME_SILVER))
    objs.append(make_box_obj("rest_rubber_pad", [-0.075, -0.91, 0.425], [0.075, -0.77, 0.475], RUBBER, bevel=0.006))

    # 5. Central moving T-bar boom, multi-grip handle, and front chrome loading horn + 20 kg plate
    boom_tip = np.array([0.0, -0.83, 0.515], dtype=float)
    wh0 = wh_seq[0]  # (0, -0.68, 0.85)
    riser_base_y = float(wh0[1])
    frac_r = (riser_base_y - pivot_y) / (boom_tip[1] - pivot_y)
    riser_base_z = pivot_z + frac_r * (boom_tip[2] - pivot_z)

    boom_hub = make_cyl_obj("boom_pivot_hub", [(0.046, -0.17), (0.046, 0.17)], pivot_3d, LEVER_RED, axis=0, sides=24)
    main_boom = make_tube_obj("main_lever", pivot_3d, boom_tip, 0.068, LEVER_RED, depth=0.082)
    riser = make_tube_obj("handle_riser", [0.0, riser_base_y, riser_base_z], [0.0, wh0[1], wh0[2]], 0.060, LEVER_RED)
    riser_gusset = make_tube_obj("handle_gusset", [0.0, riser_base_y + 0.16, riser_base_z - 0.02], [0.0, wh0[1], wh0[2] - 0.12], 0.042, FRAME_DARK)

    # Multi-grip T-bar handle matching exact original wide & neutral grip locations
    wide_bar = make_cyl_obj("wide_handle", [(0.017, -0.49), (0.017, 0.49)], wh0, STEEL, axis=0, sides=20)
    moving_parts = [boom_hub, main_boom, riser, riser_gusset, wide_bar]
    for s, tag in ((-1, "l"), (1, "r")):
        # Wide outer angled grips (x = ±0.48, y = -0.575, z = 0.86)
        moving_parts.append(make_rod_obj(f"wide_grip_{tag}", [s * 0.48, wh0[1], wh0[2]], [s * 0.48, wh0[1] + 0.21, wh0[2] + 0.02], 0.020, RUBBER))
        # Parallel inner neutral grips (x = ±0.20, y = -0.56, z = 0.85)
        moving_parts.append(make_rod_obj(f"neutral_grip_{tag}", [s * 0.20, wh0[1], wh0[2]], [s * 0.20, wh0[1] + 0.24, wh0[2]], 0.020, RUBBER))

    # Front chrome loading horn extending forward along -Y from boom_tip
    horn_len = 0.34
    horn_mid = boom_tip + np.array([0.0, -horn_len * 0.5, 0.0])
    plate_horn = make_cyl_obj("plate_horn", [(0.024, -horn_len * 0.5), (0.024, horn_len * 0.5)], horn_mid, CHROME, axis=1, sides=24)
    flange = make_cyl_obj("horn_flange", [(0.044, -0.014), (0.044, 0.014)], boom_tip + np.array([0.0, -0.018, 0.0]), RUBBER, axis=1, sides=20)
    loaded_plate = make_cyl_obj("loaded_plate", _olympic_plate_profile(0.222, 0.044), boom_tip + np.array([0.0, -0.075, 0.0]), PLATE_DARK, axis=1, sides=32)
    collar = make_cyl_obj("collar", [(0.026, -0.016), (0.038, -0.016), (0.038, 0.016), (0.026, 0.016)], boom_tip + np.array([0.0, -0.125, 0.0]), STEEL, axis=1, sides=20)

    moving_parts.extend([plate_horn, flange, loaded_plate, collar])
    for part in moving_parts:
        objs.append(swing_obj(part, pivot_3d, rots))

    return objs


CONFIGS = {
    "high_row_plate": dict(
        kind="high_row",
        single_arm=False,
        butt_z=0.474,
        chest_front_y=-0.161,
        thigh_top_z=0.651,
        pivot_yz=(0.34, 1.72),
        l_arm=0.84,
        l_clevis=0.16,
    ),
    "high_row_plate~m=single": dict(
        kind="high_row",
        single_arm=True,
        butt_z=0.474,
        chest_front_y=-0.161,
        thigh_top_z=0.651,
        pivot_yz=(0.34, 1.72),
        l_arm=0.84,
        l_clevis=0.16,
    ),
    "plate_row": dict(
        kind="plate_row",
        single_arm=False,
        seat_y=0.10,
        butt_z=0.620,
        chest_front_y=-0.110,
        pivot_yz=(-0.40, 0.28),
        l_arm=0.65,
        l_clevis=0.14,
    ),
    "plate_row~m=single": dict(
        kind="plate_row",
        single_arm=True,
        seat_y=0.10,
        butt_z=0.620,
        chest_front_y=-0.110,
        pivot_yz=(-0.40, 0.28),
        l_arm=0.65,
        l_clevis=0.14,
    ),
    "seated_row_machine": dict(
        kind="pin_seated_row",
        single_arm=False,
        butt_z=0.476,
        chest_front_y=-0.178,
        pivot_yz=(-0.52, 0.30),
        l_arm=0.56,
        l_clevis=0.14,
    ),
    "seated_row_machine~m=single": dict(
        kind="pin_seated_row",
        single_arm=True,
        butt_z=0.476,
        chest_front_y=-0.178,
        pivot_yz=(-0.52, 0.30),
        l_arm=0.56,
        l_clevis=0.14,
    ),
    "tbar_row_machine": dict(
        kind="tbar_row",
        single_arm=False,
        foot_z=0.388,
        pivot_yz=(0.90, 0.32),
    ),
}


def process_viewer_dir(viewer_dir: Path):
    data_dir = viewer_dir / "data"
    builders = {
        "high_row": build_high_row,
        "plate_row": build_plate_row,
        "pin_seated_row": build_pin_seated_row,
        "tbar_row": build_tbar_row,
    }
    for key in TARGET_KEYS:
        clip_path = data_dir / f"{key}.json"
        if not clip_path.exists():
            raise FileNotFoundError(f"Missing clip JSON: {clip_path}")
        clip = json.loads(clip_path.read_text(encoding="utf-8"))
        cfg = CONFIGS[key]
        new_objs = builders[cfg["kind"]](clip, cfg)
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
            print("Updated data/wgm_manifest.json (removed 7 gb row keys)")


def main():
    parser = argparse.ArgumentParser(description="Rebuild the 7 group-gb row machine clips.")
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
