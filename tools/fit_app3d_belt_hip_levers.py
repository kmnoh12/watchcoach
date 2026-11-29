"""Fit two plate-loaded linkages to the final body, before packing plate and frame overlays."""

import argparse
import json
from pathlib import Path

import numpy as np
from fit_app3d_lower_contacts import faces_for, mats, move, save_mats, section_gap, world
from fit_app3d_lower_mounts import brace
from part_catalog import make_chamfered_box, make_revolved_profile
from scipy.optimize import brentq
from scipy.spatial.transform import Rotation
from upgrade_app3d_pull_stations import avatar_at_key_times

STEEL = [0.55, 0.58, 0.61]
FRAME = [0.24, 0.26, 0.29]


def track(points, rotations=None):
    points = np.atleast_2d(points)
    m = np.tile(np.eye(4), (len(points), 1, 1))
    if rotations is not None:
        m[:, :3, :3] = rotations.as_matrix().transpose(0, 2, 1)
    m[:, 3, :3] = points
    return m


def round_x(name, profile, centers, color, sides=24):
    v, t = make_revolved_profile(profile, sides, axis=0)
    return {
        "name": name,
        "verts": v.ravel().tolist(),
        "tris": t.tolist(),
        "color": color,
        "m": track(centers).reshape(-1, 16).tolist(),
    }


def swing(obj, pivot, rot):
    """World-space rigid rotation of one rest pose about the transverse bearing."""
    m = mats(obj)[:1].copy()
    poses = track(rot.apply(m[0, 3, :3] - pivot) + pivot, rot)
    poses[:, :3, :3] = m[0, :3, :3] @ poses[:, :3, :3]
    save_mats(obj, poses)


def center(obj):
    return world(obj).mean(axis=1)


def shift_rest(obj, delta):
    save_mats(obj, mats(obj)[:1].copy())
    move(obj, delta)


def ring_point(objects, names):
    return np.mean([center(objects[n]) for n in names], axis=0)


def belt_squat(clip):
    parts = clip["objects"]
    obj = {o["name"]: o for o in parts}
    pivot = center(obj["lever_axle"])[0] - [0, 0, 0.125]
    upper = ring_point(obj, ["belt_attachment.008", "belt_attachment.009"])
    lower = ring_point(obj, ["lever_shackle.002", "lever_shackle.003"])[0] - [0, 0, 0.125]
    # Set the ring proud of the beam end. The near half is pinned to the beam;
    # the far half is exposed for the cable terminal, not buried in the tube.
    lug_offset = [0, 0.012, 0.020]
    lower += lug_offset
    rest_vec = lower - pivot
    length = np.linalg.norm(upper[0] - lower)

    def lug(angle):
        return pivot + Rotation.from_euler("x", angle).apply(rest_vec)

    def cable_excess(angle, top):
        return np.linalg.norm(top - lug(angle)) - length

    angles = [brentq(cable_excess, -0.1, 1.23, args=(top,)) for top in upper]
    rot = Rotation.from_euler("x", angles)
    lower = pivot + rot.apply(rest_vec)
    for name, o in obj.items():
        if name == "lever_axle":
            move(o, [0, 0, -0.125])
        elif name == "ladder_rung":
            # The lowest unused rung used to cross the lever at lockout.
            move(o, [0, 0, 0.120])
        elif name.startswith(
            (
                "central_lever",
                "collar.",
                "lever_shackle",
                "loading_bar",
                "outside_yoke",
                "plate_horn",
                "plate_hub",
                "weight_plate",
            )
        ):
            shift_rest(o, np.array([0, 0, -0.125]) + (lug_offset if name.startswith("lever_shackle") else 0))
            swing(o, pivot, rot)
    # Original 14 cable dashes had air between them. Reuse their existing
    # overlay profiles and make their end planes meet along one inextensible line.
    line = lower - upper
    along = line / length
    across = np.broadcast_to([1.0, 0.0, 0.0], along.shape)
    for i in range(14):
        o = obj["cable" if i == 0 else f"cable.{i:03}"]
        m = track(upper + line * i / 14)
        m[:, :3, :3] = np.stack((across, line / 14, np.cross(across, along)), axis=1)
        save_mats(o, m)

    eye_mount = brace("lever_eye_mount", (0, -0.135, 0.245), (0, -0.108, 0.247), 0.014, STEEL)
    swing(eye_mount, pivot, rot)
    parts.append(eye_mount)
    parts.append(brace("front_post_sill", (-0.47, -0.46, 0.082), (0.47, -0.46, 0.082), 0.060, FRAME))
    foot, tris = make_chamfered_box(np.array([-0.047, -0.062, 0]), np.array([0.047, 0.062, 0.030]))
    for s in (-1, 1):
        for i, y in enumerate((-0.85, 0.50)):
            parts.append(
                {
                    "name": f"rail_shoe_{s}_{i}",
                    "color": [0.10, 0.11, 0.12],
                    "verts": foot.ravel().tolist(),
                    "tris": tris.tolist(),
                    "m": track([s * 0.47, y, 0]).reshape(-1, 16).tolist(),
                }
            )

        def tube(name, a, b, width, s=s):
            parts.append(brace(f"{name}_{s}", np.array(a) * [s, 1, 1], np.array(b) * [s, 1, 1], width, FRAME))

        tube("pivot_pedestal", (0.47, -0.70, 0.055), (0.21, -0.70, pivot[2]), 0.066)
        tube("perimeter_rail", (0.468, -0.375, 0.252), (0.468, 0.465, 0.252), 0.050)
        for i, y in enumerate((-0.30, 0.39)):
            tube(f"deck_bearer_{i}", (0.458, y, 0.252), (0.075, y, 0.252), 0.040)
        tube("rear_storage_post", (0.47, 0.55, 0.055), (0.47, 0.55, 0.59), 0.066)
        parts.append(
            round_x(f"rear_storage_peg_{s}", [(0.028, -0.13), (0.028, 0.13)], [s * 0.595, 0.55, 0.515], STEEL)
        )


def hip_thrust(clip, base, body_path):
    parts = clip["objects"]
    obj = {o["name"]: o for o in parts}

    def replace(old, new):
        parts[parts.index(obj[old])] = new

    clock, skin = avatar_at_key_times(body_path, clip["acts"])
    assert np.array_equal(clock, np.asarray(clip["acts"], "<f4"))
    grip = center(obj["belt_grip"])
    pivot = np.array([0.0, 0.5, grip[0, 2]])
    dy, dz = (grip - pivot)[:, 1:].T
    assert np.max(abs(np.hypot(dy, dz) - 0.62)) < 0.00003
    rocker = Rotation.from_euler("x", np.arctan2(-dz, -dy))
    # The pad is on a short swinging yoke, not rigidly welded to the hand bar.
    # Solve contact against the posed hip and upper thighs at all equipment keys.
    faces = faces_for(base, ["pelvis", "spine_01", "spine_02", "thigh_l", "thigh_r"])
    phi = np.arange(24) * (2 * np.pi / 24)
    rim = 0.062 * np.column_stack((np.cos(phi), np.sin(phi)))

    def offset(a):
        return 0.102 * np.array([np.cos(a), np.sin(a)])

    def pad_clearance(angle, grip_yz, triangles):
        return section_gap(rim + grip_yz + offset(angle), triangles) - 0.0008

    angles = []
    for g, body in zip(grip, skin):
        tris = body[faces][:, :, 1:]
        angles.append(brentq(pad_clearance, -1.35, 0.95, args=(g[1:], tris)))
    roller = grip.copy()
    roller[:, 1:] += np.array([offset(a) for a in angles])
    replace(
        "belt",
        round_x(
            "pelvic_roller",
            [(0.050, -0.218), (0.062, -0.205), (0.062, 0.205), (0.050, 0.218)],
            roller,
            obj["belt"]["color"],
        ),
    )
    replace("belt_buckle", round_x("roller_spindle", [(0.016, -0.249), (0.016, 0.249)], roller, STEEL))
    for s, idx, suffix in ((-1, 0, ""), (1, 2, ".001")):
        bearing = obj["bearing" + suffix]
        move(bearing, pivot - [0, 0.5, center(bearing)[0, 2]])
        # Both side arms terminate at the existing hand bar and share a real
        # bearing. The plate sleeve is welded at their elbow on the lifting side.
        elbow = [s * 0.535, 0.185, grip[0, 2] - 0.025]
        for i, a, b in (
            (idx, [s * 0.650, 0.5, pivot[2]], elbow),
            (idx + 1, elbow, [s * 0.441, *grip[0, 1:]]),
        ):
            name = "belt_arm" + (f".{i:03}" if i else "")
            arm = brace(name, a, b, 0.057, obj[name]["color"])
            swing(arm, pivot, rocker)
            replace(name, arm)
        horn = obj["load_horn" + suffix]
        # Use the authored octagonal sleeve so the shared overlay still fits.
        v = np.reshape(horn["verts"], (-1, 3))
        v[:, 2] *= 0.16 / 0.12
        horn["verts"] = v.ravel().tolist()
        for o, x in [
            (horn, 0.685),
            *[(obj[f"plate.{12 + idx + i:03}"], 0.623 + 0.052 * i) for i in range(2)],
        ]:
            shift_rest(o, np.array([s * x, *elbow[1:]]) - center(o)[0])
            swing(o, pivot, rocker)
        name = "grip_post" + suffix
        # Side cheeks support both ends of the pad spindle outside the thighs.
        arm = brace(name, [s * 0.237, 0, 0], [s * 0.237, 0.102, 0], 0.026, STEEL)
        swing(arm, np.zeros(3), Rotation.from_euler("x", angles))
        move(arm, grip)
        replace(name, arm)
        # Replace the obsolete rear load stops, not the plates on the storage horns.
        replace(
            "horn_rest" + suffix,
            brace(
                "footplate_wing" + suffix, (s * 0.42, -0.62, 0.016), (s * 0.65, -0.62, 0.021), 0.032, FRAME
            ),
        )
        free = obj["free_horn" + suffix]
        v = np.reshape(free["verts"], (-1, 3))
        v[:, 2] *= 1.5
        free["verts"] = v.ravel().tolist()
        move(free, [s * 0.036, 0, 0])
        parts.append(
            brace("storage_post" + suffix, (s * 0.65, 0.82, 0.033), (s * 0.65, 0.82, 0.435), 0.045, FRAME)
        )
    move(obj["rear_cross"], [0, -0.25, 0])
    parts.append(brace("back_support_sill", (-0.65, 0.53, 0.048), (0.65, 0.53, 0.048), 0.074, FRAME))
    # Seat block sits on the floor; do not move its upholstery or the user's soles.
    v = np.reshape(obj["start_base"]["verts"], (-1, 3))
    v[:, 2] = (v[:, 2] - 0.15) * 1.10 + 0.15
    obj["start_base"]["verts"] = v.ravel().tolist()
    # Bring the stationary shoulder rest under the shoulder arc instead of lifting the body.
    pad = obj["back_pad"]
    c = center(pad)[0]
    swing(pad, c, Rotation.from_euler("x", [0.11]))
    move(pad, [0, 0.064, 0.011])


def apply(view):
    for key in ("belt_squat", "hip_thrust_machine"):
        p = view / "data" / (key + ".json")
        clip = json.loads(p.read_text())
        if key == "belt_squat":
            belt_squat(clip)
        else:
            h = view / "human_v5"
            hip_thrust(clip, json.loads((h / "base.json").read_text()), h / (key + ".bin"))
        clip["faces"] = sum(len(o["tris"]) // 3 for o in clip["objects"])
        p.write_text(json.dumps(clip, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
