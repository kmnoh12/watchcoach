"""Fit the fixed-seat rotary torso around the unchanged new-hand body, before packing."""

import argparse
import json
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from fit_app3d_belt_hip_levers import FRAME, STEEL, swing, track
from fit_app3d_chest_tbar import beam
from fit_app3d_lower_contacts import faces_for, mats, move, save_mats
from fit_app3d_lower_mounts import brace
from part_catalog import make_chamfered_box, make_revolved_profile
from upgrade_app3d_pull_stations import avatar_at_key_times

KEY = "torso_rotation_machine"
Z = np.array([0.0, 0.0, 1.0])
RUBBER = [0.068, 0.074, 0.080]


def shape(name, mesh, pos, color, rotation=None):
    v, tri = mesh
    return dict(
        name=name,
        verts=v.ravel().tolist(),
        tris=tri.ravel().tolist(),
        color=color,
        m=track(pos, rotation).reshape(-1, 16).tolist(),
    )


def cable(part, start, end):
    # The stock cable is a 1 m cylinder along local +Y with its origin at one end.
    a, b = np.broadcast_arrays(np.atleast_2d(start), np.atleast_2d(end))
    m = track(a)
    along = b - a
    y = along / np.linalg.norm(along, axis=1)[:, None]
    seed = np.tile([0.0, 0.0, 1.0], (len(y), 1))
    seed[abs(y[:, 2]) > 0.9] = [1.0, 0.0, 0.0]
    x = np.cross(y, seed)
    x /= np.linalg.norm(x, axis=1)[:, None]
    m[:, :3, :3] = np.stack([x, along, np.cross(x, y)], axis=1)
    save_mats(part, m)


def fit(raw, skin, base):
    parts = raw["objects"]
    o = {p["name"]: p for p in parts}
    hub = mats(o["hub_disc"])
    pivot = hub[0, 3, :3].copy()
    rot = Rotation.from_matrix(hub[:, :3, :3].transpose(0, 2, 1))

    def swung(part):
        swing(part, pivot, rot)
        return part

    def beam_at(name, a, b, turning=False):
        beam(o[name], a, b)
        if turning:
            swung(o[name])

    def bar(name, a, b, width, color=FRAME, turning=False):
        part = brace(name, a, b, width, color)
        parts.append(swung(part) if turning else part)

    def box(name, pos, dims, color):
        half = np.array(dims) / 2
        parts.append(
            shape(name, make_chamfered_box(-half, half, bevel=min(0.004, half.min() / 2)), pos, color)
        )

    # The fixed pan sits above the rotor, not inside it. Extend the outboard
    # upright downward without moving either of its welded grip/pad brackets.
    drop = 0.043
    for n in ("hub_disc", "hub_arm"):
        move(o[n], [0, 0, -drop])
    upright = o["right_upright"]
    uv = np.reshape(upright["verts"], (-1, 3)).copy()
    assert abs(abs(mats(upright)[0, 0, 2]) - 1) < 1e-6
    uv[:, 0] *= 1 + drop / np.ptp(uv[:, 0])
    upright["verts"] = uv.ravel().tolist()
    move(upright, [0, 0, -drop / 2])
    # A thinner cushion seats the pelvis without lowering the pan into the hub.
    seat = o["seat_cushion"]
    v = np.reshape(seat["verts"], (-1, 3)).copy()
    v[:, 2] = v[:, 2].min() + (v[:, 2] - v[:, 2].min()) * (0.054 / 0.075)
    seat["verts"] = v.ravel().tolist()
    move(o["lumbar_pad"], [0, -0.018, 0])
    beam_at("lumbar_post", [0, 0.42, 0.055], [0, 0.197, 0.70])
    # Rear-side elbow cradle. Choose the support plane of the entire right arm
    # in the rotor's co-moving coordinates; do not slide a pad for individual keys.
    arm = np.unique(faces_for(base, ["upperarm_r", "lowerarm_r"]))
    local = np.einsum("fvi,fij->fvj", skin[:, arm] - pivot, rot.as_matrix()) + pivot
    az, tilt = np.radians([128.0, -41.0])
    normal = np.array([np.cos(az) * np.cos(tilt), np.sin(az) * np.cos(tilt), np.sin(tilt)])
    x = np.array([np.sin(az), -np.cos(az), 0.0])
    axes = np.stack([x, normal, np.cross(x, normal)])
    d = local @ normal
    nearest = local[np.arange(len(local)), d.argmax(1)].mean(0)
    at = nearest + normal * (d.max() - nearest @ normal + 0.035 + 0.0015)
    p = o["elbow_pad"]
    save_mats(p, track(at, Rotation.from_matrix(axes.T[None])))
    swung(p)
    beam_at("pad_bracket", [-0.53, 0.12, 0.825], at + 0.032 * normal, True)
    # Run the grip stem below and outside the forearm rather than diagonally through it.
    beam_at("handle_bracket", [-0.53, 0.12, 0.704], [-0.53, -0.37, 0.704], True)
    bar("grip_crossarm", [-0.53, -0.37, 0.704], [-0.27, -0.37, 0.704], 0.035, turning=True)
    bar("grip_socket", [-0.27, -0.37, 0.70], [-0.27, -0.37, 0.823], 0.028, STEEL, True)
    beam_at("left_handle_arm", [0.553, -0.30, 0.84], [0.37, -0.30, 0.84])
    bar("fixed_grip_post", [0.55, -0.30, 0.053], [0.55, -0.30, 0.845], 0.053)
    bar("left_floor_runner", [0.55, -0.40, 0.047], [0.55, 0.53, 0.047], 0.074)
    bar("rear_tower_tie", [0.37, 0.42, 0.051], [0.72, 0.42, 0.069], 0.065)
    bar("front_runner_tie", [0.28, -0.10, 0.05], [0.55, -0.10, 0.05], 0.055)
    # Low, fixed foot decks match the existing shoes without raising the lifter.
    for side, sign, height in [("r", -1, 0.004), ("l", 1, 0.0075)]:
        box("foot_deck_" + side, [sign * 0.095, -0.425, height / 2], [0.148, 0.52, height], RUBBER)
        bar("deck_tab_" + side, [sign * 0.095, -0.103, 0.043], [sign * 0.095, -0.184, 0.008], 0.022)
    for label, x0, y0, h in [
        ("rear_r", -0.35, 0.42, 0.016),
        ("front_r", -0.26, -0.10, 0.030),
        ("runner_f", 0.55, -0.37, 0.014),
        ("runner_r", 0.55, 0.50, 0.014),
    ]:
        box("floor_shoe_" + label, [x0, y0, h / 2], [0.097, 0.082, h], RUBBER)

    # Keep the tower square to its original guides and selector bores; only its
    # position changes. Both selected castings still lift together by 105 mm.
    stack = np.array([0.72, 0.39, 0.0])
    delta = stack - [0.98, -0.30, 0.0]
    for name, part in o.items():
        if name.startswith(("tower_", "instruction_panel", "weight_", "selector_")):
            move(part, delta)
    # Leave the bottom return sheave its own bay under the stack.
    lift_bay = 0.085
    move(o["selector_lift_rod"], [0, 0, lift_bay])
    for i in range(7):
        move(o["weight_plate" + (f".{i:03}" if i else "")], [0, 0, lift_bay + 0.0095 * (6 - i)])
    move(o["selector_pin"], [0, 0, lift_bay + 0.0095])
    move(o["tower_back"], [0.050, 0, 0])
    for sign in [-1, 1]:
        xy = stack + [0, sign * 0.13, 0]
        box(f"stack_bumper_{sign}", xy + (0.197 + lift_bay / 2) * Z, [0.075, 0.068, 0.104 + lift_bay], RUBBER)
        box(f"guide_top_socket_{sign}", xy + 1.551 * Z, [0.052, 0.052, 0.118], FRAME)
        box(f"tower_floor_shoe_{sign}", stack + [0, sign * 0.215, 0.028], [0.35, 0.078, 0.056], RUBBER)
    for z in [0.32, 1.45]:
        for sign in [-1, 1]:
            bar(
                f"shroud_standoff_{sign}_{z}",
                stack + [0.155, sign * 0.215, z],
                stack + [0.208, sign * 0.207, z],
                0.038,
            )
    # Fasten the instruction placard to the opposite pair of posts.
    for sign in [-1, 1]:
        bar(
            f"placard_tab_{sign}",
            stack + [-0.177, sign * 0.195, 1.45],
            stack + [-0.150, sign * 0.215, 1.45],
            0.034,
        )

    # A clockwise drum winds exactly as much cable as the selector takes up.
    yaw = np.unwrap(rot.as_euler("zyx")[:, 0])
    rise = np.ptp(mats(o["selector_lift_rod"])[:, 3, 2])
    radius = rise / (yaw[0] - yaw[-1])
    drum = np.array([*pivot[:2], 0.176])
    delta_xy = stack[:2] - drum[:2]
    theta = np.arctan2(delta_xy[1], delta_xy[0]) + np.arcsin(radius / np.linalg.norm(delta_xy))
    along = np.array([np.cos(theta), np.sin(theta), 0.0])
    radial = np.cross(along, Z)
    # The axial seat support stays fixed inside the annular rotating sleeve.
    cam = shape(
        "takeup_drum",
        make_revolved_profile(
            [
                (0.064, -0.017),
                (radius + 0.004, -0.017),
                (radius + 0.004, -0.009),
                (radius - 0.0045, -0.006),
                (radius - 0.0045, 0.006),
                (radius + 0.004, 0.009),
                (radius + 0.004, 0.017),
                (0.064, 0.017),
                (0.064, -0.017),
            ],
            64,
            cap_bottom=False,
            cap_top=False,
        ),
        drum,
        FRAME,
    )
    swung(cam)
    parts[parts.index(o["stationary_cam"])] = cam
    sleeve = shape(
        "drive_sleeve",
        make_revolved_profile([(0.071, 0.016), (0.071, 0.155)], 40, cap_bottom=False, cap_top=False),
        drum,
        STEEL,
    )
    parts.append(swung(sleeve))
    # Lower deflector and head sheave sit in the same vertical plane. Each
    # straight span ends tangent to the groove, not at a wheel's centre.
    r_top, r_low = 0.091, 0.060
    upper = stack + r_top * along + 1.475 * Z
    lower = stack + (2 * r_top - r_low) * along + (drum[2] + r_low) * Z
    orient = Rotation.from_matrix(np.column_stack([along, Z, radial])[None])
    for n, c, r in [("return_wheel", lower, r_low), ("return_wheel.001", upper, r_top)]:
        wheel = o[n]
        v = np.reshape(wheel["verts"], (-1, 3)).copy()
        # WGM wheel groove floor is 62/74 of the donor's outer radius.
        v[:, :2] *= (r - 0.0045) / (0.045 * 62 / 74)
        v[:, 2] *= 0.56
        wheel["verts"] = v.ravel().tolist()
        paid = mats(o["selector_lift_rod"])[:, 3, 2] - mats(o["selector_lift_rod"])[0, 3, 2]
        save_mats(
            wheel, track(np.broadcast_to(c, (len(paid), 3)), orient * Rotation.from_euler("z", -paid / r))
        )
        # A fixed fork grips the axle ends, outside the cable groove.
        parts.append(
            shape(n + "_axle", make_revolved_profile([(0.012, -0.035), (0.012, 0.035)], 20), c, STEEL, orient)
        )
        for s in (-1, 1):
            end = c + s * 0.029 * radial
            bar(n + "_fork_" + str(s), end, end + Z * (1.592 - c[2] if c[2] > 1 else 0.138 - c[2]), 0.021)
    top_a, top_b = upper - r_top * along, upper + r_top * along
    low_b, low_a = lower + r_low * along, lower - r_low * Z
    tangent = drum + radius * radial
    cable(o["torso_cable"], mats(o["selector_lift_rod"])[:, 3, :3] + 0.20 * Z, top_a)
    cable(o["torso_cable.001"], top_b, low_b)
    cable(o["torso_cable.002"], low_a, tangent)

    def arc(name, points):
        # Reuse the original round section; all moving links share the same time grid.
        for i, (a, b) in enumerate(zip(points, points[1:])):
            p = dict(o["torso_cable"], name=f"{name}_{i:02}")
            cable(p, a, b)
            parts.append(p)

    arc(
        "head_wrap", [upper + r_top * (-np.cos(a) * along + np.sin(a) * Z) for a in np.linspace(0, np.pi, 16)]
    )
    arc(
        "lower_wrap",
        [lower + r_low * (np.cos(a) * along - np.sin(a) * Z) for a in np.linspace(0, np.pi / 2, 10)],
    )
    wrap = np.deg2rad(45) + yaw[0] - yaw
    points = [
        drum + radius * Rotation.from_rotvec(-f * wrap[:, None] * Z).apply(radial)
        for f in np.linspace(0, 1, 13)
    ]
    arc("drum_wrap", points)
    clamp = shape(
        "cable_clamp", make_revolved_profile([(0.008, -0.01), (0.008, 0.01)], 12), points[-1][0], STEEL
    )
    swing(clamp, drum, Rotation.from_euler("z", yaw - yaw[0]))
    parts.append(clamp)
    raw["faces"] = sum(len(p["tris"]) // 3 for p in parts)


def apply(view):
    path = view / "data" / f"{KEY}.json"
    raw = json.loads(path.read_text())
    base = json.loads((view / "human_v5/base.json").read_text())
    _, skin = avatar_at_key_times(view / "human_v5" / f"{KEY}.bin", raw["acts"])
    fit(raw, skin, base)
    path.write_text(json.dumps(raw, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
