"""Fit the front-pivot squat and independent seated rear-delt arms before overlay packing."""

import argparse
from copy import deepcopy
import json
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from fit_app3d_belt_hip_levers import FRAME, STEEL, shift_rest, swing
from fit_app3d_chest_tbar import beam
from fit_app3d_lower_contacts import mats, move, save_mats
from fit_app3d_lower_mounts import brace
from fit_app3d_rotary_torso import cable, shape
from part_catalog import make_chamfered_box, make_revolved_profile

SQUAT = "pendulum_squat"
PEC = "pec_deck~m=reverse_single"
Z = np.array([0.0, 0.0, 1.0])
X = np.array([1.0, 0.0, 0.0])
RUBBER = [0.075, 0.082, 0.09]


def resize(p, axis, size):
    v = np.reshape(p["verts"], (-1, 3)).copy()
    assert abs(v[:, axis].min() + v[:, axis].max()) < 1e-5
    v[:, axis] *= size / np.ptp(v[:, axis])
    p["verts"] = v.ravel().tolist()


def box(name, at, size, color, rotation=None):
    half = np.array(size) / 2
    return shape(
        name, make_chamfered_box(-half, half, bevel=min(0.006, half.min() / 2)), at, color, rotation
    )


def squat(parts):
    o = {p["name"].removeprefix("pendulum_"): p for p in parts}
    pivot = mats(o["axle"])[0, 3, :3]
    cross = mats(o["carriage_cross"])
    rot = Rotation.from_matrix(cross[:, :3, :3].transpose(0, 2, 1))
    pad = mats(o["back_pad"])[0]
    normal, up = pad[1, :3], pad[2, :3]

    def follow(p):
        swing(p, pivot, rot)
        parts.append(p)

    # The old horns were on the *counterweight* end, assisting the ascent.
    # Seat them on the load-bearing side tubes and retain a separate fixed ballast.
    root = cross[0, 3, :3]
    station = pivot + 0.70 * (root - pivot)
    old = mats(o["loading_horn"])[0, 3, :3]
    for n, p in o.items():
        if n.startswith(("loading_horn", "loading_plate", "plate_collar")):
            delta = (station - old) * [0, 1, 1]
            if n.startswith("plate_collar"):
                # Inboard stop against the first plate, not through its bore.
                resize(p, 2, 0.077)
                delta[0] = np.sign(mats(p)[0, 3, 0]) * (0.4765 - 0.57)
            shift_rest(p, delta)
            swing(p, pivot, rot)
    for sign, suffix in [(-1, ""), (1, ".001")]:
        follow(box("balance_casting" + suffix, [sign * 0.43, -1.37, 1.58], [0.14, 0.17, 0.19], FRAME))
        # Deck bearers follow the underside, not a horizontal line through the tread.
        deck = mats(o["footplate"])[0]
        at = deck[3, :3] + X * (sign * 0.29) - 0.046 * deck[2, :3]
        parts.append(
            brace("deck_bearer" + suffix, at - 0.286 * deck[1, :3], at + 0.286 * deck[1, :3], 0.038, FRAME)
        )
    # A backing plate spans the cushion. A transverse yoke actually picks up
    # both outboard shoulder brackets; the original brackets missed the spine.
    pos = pad[3, :3]
    follow(
        box(
            "backing_pan",
            pos + normal * 0.046,
            [0.245, 0.018, 0.575],
            FRAME,
            Rotation.from_matrix(pad[:3, :3].T[None]),
        )
    )
    shift_rest(o["back_pad"], -0.008 * normal)
    swing(o["back_pad"], pivot, rot)
    mount = mats(o["shoulder_mount"])[0]
    shoulder = mount[3, :3] - mount[0, :3] * 0.135
    follow(
        brace(
            "shoulder_yoke",
            shoulder * [0, 1, 1] - 0.183 * X,
            shoulder * [0, 1, 1] + 0.183 * X,
            0.046,
            FRAME,
        )
    )
    for n in ("shoulder_pad.006", "shoulder_pad.007"):
        shift_rest(o[n], -0.004 * up)
        swing(o[n], pivot, rot)


def pec(parts):
    o = {p["name"]: p for p in parts}

    def replace(n, p):
        parts[parts.index(o[n])] = p
        o[n] = p

    yaw = np.unwrap(np.arctan2(mats(o["pivot_disc"])[:, 0, 1], mats(o["pivot_disc"])[:, 0, 0]))
    rot = Rotation.from_euler("z", yaw)
    pivot = mats(o["pivot_disc"])[0, 3, :3].copy()
    palm = mats(o["grip_knuckle"])[0, 3, :3]
    hinge = mats(o["pivot_hub"])[0, 3, :3]
    elbow = palm.copy()
    elbow[2] = 1.86
    beam(o["fly_arm"], hinge, elbow)
    swing(o["fly_arm"], pivot, rot)
    drop = brace("handle_drop", elbow, palm, 0.043, FRAME)
    swing(drop, pivot, rot)
    parts.append(drop)
    # Rigid half-turn of the parked assembly would put it behind the seat.
    # Reflect its rest shape in the station centre plane; preserve handedness
    # of transforms, and reverse the mirrored triangle winding exactly once.
    mirror = np.diag([-1.0, 1.0, 1.0, 1.0])
    for p in [
        o[n]
        for n in (
            "fly_arm",
            "grip_knuckle",
            "horizontal_grip",
            "hbar_stem",
            "vertical_grip",
            "vbar_stem",
            "pivot_mount",
            "pivot_housing",
            "pivot_hub",
            "pivot_cap",
        )
    ] + [drop]:
        q = deepcopy(p)
        q["name"] = "parked_" + p["name"]
        q["verts"] = (np.reshape(p["verts"], (-1, 3)) * [-1, 1, 1]).ravel().tolist()
        q["tris"] = np.reshape(p["tris"], (-1, 3))[:, [0, 2, 1]].ravel().tolist()
        save_mats(q, mirror @ mats(p)[:1] @ mirror)
        # Index the idle arm outwards on its own shaft. Two inward-facing
        # horizontal grips would otherwise overlap at the beginning of the rep.
        if p["name"] not in ("pivot_mount", "pivot_housing", "pivot_cap"):
            swing(q, pivot * [-1, 1, 1], Rotation.from_euler("z", [22], degrees=True))
        parts.append(q)
    # Cut the high end of the pad below the across-body upper-arm sweep. Keep
    # the lower sternum supported and the rigid mount completely behind it.
    pad = o["back"]
    m = mats(pad)[0]
    normal, up = m[1, :3], m[2, :3]
    resize(pad, 2, 0.280)
    move(pad, 0.022 * normal - 0.140 * up)
    pos = mats(pad)[0, 3, :3]
    post = np.array([0.0, 0.034, pos[2]])
    beam(o["back_support"], [0, 0.034, 0.094], post)
    beam(o["back_brace"], post, pos + 0.042 * normal)
    # Lifted pulley: right drum takes up twice the stack travel, left drum
    # stays parked. Both ends belong to the SAME continuous rope.
    lift = mats(o["selector_stem"])[:, 3, 2]
    rise = (lift[-1] - lift[0]) * yaw / yaw[-1]
    for n, p in o.items():
        if n.startswith(("selected_plate", "selector_pin", "selector_stem")):
            m = mats(p)
            m[:, 3, 2] = m[0, 3, 2] + rise
            save_mats(p, m)
    r = 2 * rise[-1] / abs(yaw[-1])
    rw = 0.075
    rh = 0.059
    mid = np.array([0, 0.59, 1.224]) + rise[:, None] * Z
    seed = deepcopy(o["cable"])

    def line(n, a, b):
        if n in o:
            p = o[n]
        else:
            p = dict(seed, name=n)
            parts.append(p)
        cable(p, a, b)

    def wrap(name, points):
        for j, (a, b) in enumerate(zip(points, points[1:])):
            line(f"{name}_{j:02}", a, b)

    def pulley(n, at, radius, orientation, theta):
        profile = [
            (radius + 0.004, -0.012),
            (radius + 0.004, -0.007),
            (radius - 0.0048, -0.003),
            (radius - 0.0048, 0.003),
            (radius + 0.004, 0.007),
            (radius + 0.004, 0.012),
        ]
        theta = np.atleast_1d(theta)
        at = np.broadcast_to(at, (len(theta), 3))
        p = shape(
            n, make_revolved_profile(profile, 48), at, FRAME, orientation * Rotation.from_euler("z", theta)
        )
        if n in o:
            replace(n, p)
        else:
            parts.append(p)

    # Narrow rear crown and side ties leave the two vertical strands a real opening.
    resize(o["tower_cap"], 1, 0.060)
    move(o["tower_cap"], [0, 0.102, 0])
    for s in (1, -1):
        parts.append(
            brace(f"crown_rail_{s}", [s * 0.24, 0.485, 1.74], [s * 0.24, 0.71, 1.74], 0.057, FRAME)
        )
    parts.append(brace("head_sheave_bridge", [-0.24, 0.51, 1.747], [0.24, 0.51, 1.747], 0.045, FRAME))
    # Ground both guides and the idle stack. The old first casting floated.
    for s in (1, -1):
        parts.append(brace(f"tower_floor_tie_{s}", [s * 0.24, 0.59, 0.074], [0, 0.59, 0.085], 0.062, FRAME))
        parts.append(box(f"stack_bumper_{s}", [s * 0.095, 0.59, 0.108], [0.076, 0.124, 0.046], RUBBER))
        parts.append(
            brace(f"guide_cap_{s}", [s * 0.12, 0.59, 1.65], [s * 0.12, 0.677, 1.739], 0.032, STEEL)
        )
    # Attach the entry step to the front crossfoot.
    for s in (-1, 1):
        parts.append(
            brace(f"entry_rail_tab_{s}", [s * 0.21, -0.747, 0.068], [s * 0.21, -0.68, 0.134], 0.03, FRAME)
        )
    for s, suffix in [(1, ""), (-1, ".001")]:
        cam = pivot * [s, 1, 1]
        dest = np.array([s * rw, 0.59, cam[2]])
        d = (dest - cam)[:2] * [s, 1]
        angle = np.arctan2(d[1], d[0]) + np.arcsin(r / np.linalg.norm(d))
        along = np.array([s * np.cos(angle), np.sin(angle), 0.0])
        radial = np.array([s * np.sin(angle), -np.cos(angle), 0.0])
        axis = np.cross(along, Z)
        ori = Rotation.from_matrix(np.column_stack((along, Z, axis))[None])
        paid = 2 * rise if s == 1 else np.zeros(1)
        head = dest - rh * along - rh * Z
        pulley(
            "pivot_disc" if s == 1 else "parked_cam", cam, r, Rotation.identity(), yaw if s == 1 else [0]
        )
        # Sleeve mechanically joins the above-bridge drum to the underhung arm hub.
        parts.append(
            shape(
                "drive_shaft" + suffix,
                make_revolved_profile([(0.028, -0.101), (0.028, 0.101)], 24),
                cam - 0.081 * Z,
                STEEL,
            )
        )
        pulley("pulley" + suffix, head, rh, ori, paid / rh)
        hub = "pulley_hub" + suffix
        replace(
            hub, shape(hub, make_revolved_profile([(0.014, -0.043), (0.014, 0.043)], 20), head, STEEL, ori)
        )
        for side in (-1, 1):
            end = head + side * 0.034 * axis
            parts.append(brace(f"head_fork_{s}_{side}", end, [end[0], 0.51, 1.747], 0.022, FRAME))
        tangent = cam + r * radial
        line("cable.002" if s == 1 else "parked_lead", tangent, head + rh * Z)
        line("cable" if s == 1 else "cable.001", head + rh * along, mid + s * rw * X)
        wrap(
            "head_wrap" + suffix,
            [head + rh * (np.cos(a) * Z + np.sin(a) * along) for a in np.linspace(0, np.pi / 2, 11)],
        )
        arc = np.deg2rad(28) + paid / r
        points = [
            cam + r * (np.cos(f * arc)[:, None] * radial - np.sin(f * arc)[:, None] * along)
            for f in np.linspace(0, 1, 18)
        ]
        wrap("cam_wrap" + suffix, points)
        parts.append(
            shape(
                "cable_anchor" + suffix,
                make_revolved_profile([(0.008, -0.008), (0.008, 0.008)], 16),
                points[-1],
                STEEL,
            )
        )
    orientation = Rotation.from_matrix(np.column_stack((X, Z, np.cross(X, Z)))[None])
    pulley("travelling_sheave", mid, rw, orientation, rise / rw)
    wrap("selector_wrap", [mid + rw * (np.cos(a) * X - np.sin(a) * Z) for a in np.linspace(0, np.pi, 21)])
    parts.append(
        shape(
            "selector_axle",
            make_revolved_profile([(0.012, -0.038), (0.012, 0.038)], 24),
            mid,
            STEEL,
            orientation,
        )
    )
    for s in (-1, 1):
        a = mid[0] + [0, s * 0.031, 0]
        b = mid[0] + [0, s * 0.031, -0.103]
        part = brace(f"selector_fork_{s}", a, b, 0.021, FRAME)
        m = np.repeat(mats(part), len(rise), axis=0)
        m[:, 3, 2] += rise
        save_mats(part, m)
        parts.append(part)
    part = brace("selector_yoke", [0, -0.031 + 0.59, 1.121], [0, 0.031 + 0.59, 1.121], 0.021, STEEL)
    m = np.repeat(mats(part), len(rise), axis=0)
    m[:, 3, 2] += rise
    save_mats(part, m)
    parts.append(part)


def apply(view):
    for k, fn in ((SQUAT, squat), (PEC, pec)):
        path = view / "data" / (k + ".json")
        raw = json.loads(path.read_text())
        fn(raw["objects"])
        raw["faces"] = sum(np.size(p["tris"]) // 3 for p in raw["objects"])
        path.write_text(json.dumps(raw, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
