"""Fit a direct plate-loaded pullover and a short seated shrug before building their phone overlays."""

import argparse
import json
from pathlib import Path

import numpy as np
from scipy.optimize import brentq
from scipy.spatial.transform import Rotation

from build_v5_hand_viewer_copy import decode, rigid
from fit_app3d_belt_hip_levers import FRAME, STEEL, round_x, swing
from fit_app3d_chest_tbar import beam
from fit_app3d_dumbbell_contacts import reach
from fit_app3d_lower_contacts import mats, move, save_mats, store_skin, weights
from fit_app3d_lower_mounts import brace
from fit_app3d_upper_contacts import REST, arm, turn

RUBBER = [0.075, 0.079, 0.082]


def relocate(obj, point):
    m = mats(obj)[:1].copy()
    m[0, 3, :3] = point
    save_mats(obj, m)


def pullover(raw):
    old = {p["name"]: p for p in raw["objects"]}
    pivot = mats(old["rounded_lever"])[0, 3, :3].copy()
    grip = mats(old["grip_bar"])[:, 3, :3] - pivot
    angles = np.unwrap(np.arctan2(grip[:, 2], grip[:, 1]))
    rot = Rotation.from_euler("x", angles - angles[0])
    # Keep only the original body supports and the grasp trajectory. The retired
    # tower, cables and all their overlay targets are removed, not hidden.
    parts = [
        old[n]
        for n in ("back", "headrest", "seat", "grip_bar", "back_support", "headrest_support", "seat_post")
    ]
    raw["objects"] = parts
    move(old["back"], [0, 0.034, 0])
    move(old["seat"], [0, 0, -0.023])
    move(old["headrest"], [0, -0.164, 0.045])
    beam(old["back_support"], (0, 0.166, 0.401), (0, 0.305, 1.13))
    beam(old["headrest_support"], (0, 0.305, 1.13), (0, 0.055, 1.315))
    horn_yz = pivot[1:] + [0.075, -0.35]
    for sign, ext in ((-1, ""), (1, ".001")):

        def xyz(x, y, z):
            return np.array([sign * x, y, z])

        def rod(name, a, b, width, moving=False, color=FRAME):
            part = brace(name + ext, xyz(*a), xyz(*b), width, color)
            if moving:
                swing(part, pivot, rot)
            parts.append(part)

        def roller(name, point, profile, color, moving=False):
            part = round_x(name + ext, profile, xyz(*point), color, sides=32)
            if moving:
                swing(part, pivot, rot)
            parts.append(part)

        rod("base_runner", (0.4, -0.61, 0.058), (0.4, 0.54, 0.058), 0.078)
        for i, y in enumerate((-0.59, 0.52)):
            rod(
                "ground_shoe_" + str(i), (0.4, y - 0.054, 0.019), (0.4, y + 0.054, 0.019), 0.038, color=RUBBER
            )
        rod("pivot_column", (0.4, 0.36, 0.062), (0.4, *pivot[1:]), 0.072)
        rod("pivot_stay", (0.4, -0.49, 0.062), (0.4, 0.046, 0.84), 0.058)
        roller("pivot_bearing", (0.4, *pivot[1:]), [(0.069, -0.035), (0.069, 0.035)], FRAME)
        roller("drive_axle", (0.395, *pivot[1:]), [(0.030, -0.112), (0.030, 0.112)], STEEL, True)
        # Elbow roller on a short inward-facing spindle; both arms meet the
        # existing hand bar at its ends. There is no shaft through the head.
        pad_yz = (-0.0685, 1.366)
        rod("elbow_arm", (0.299, *pivot[1:]), (0.299, *pad_yz), 0.044, True)
        rod("handle_arm", (0.299, *pad_yz), (0.299, *(pivot + grip[0])[1:]), 0.036, True)
        roller("elbow_spindle", (0.234, *pad_yz), [(0.015, -0.067), (0.015, 0.067)], STEEL, True)
        roller(
            "elbow_roller",
            (0.211, *pad_yz),
            [(0.048, -0.068), (0.055, -0.062), (0.055, 0.062), (0.048, 0.068)],
            RUBBER,
            True,
        )
        rod("load_arm", (0.49, *pivot[1:]), (0.49, *horn_yz), 0.058, True)
        roller("load_sleeve", (0.636, *horn_yz), [(0.024, -0.155), (0.024, 0.155)], STEEL, True)
        roller(
            "plate",
            (0.55, *horn_yz),
            [(0.20, -0.020), (0.21, -0.016), (0.21, 0.016), (0.20, 0.020)],
            RUBBER,
            True,
        )
    for name, y in [("front_tie", -0.54), ("seat_tie", 0.03), ("rear_tie", 0.48)]:
        parts.append(brace(name, (-0.4, y, 0.06), (0.4, y, 0.06), 0.066, FRAME))
    parts.append(brace("backrest_socket", (0, 0.03, 0.369), (0, 0.166, 0.411), 0.058, FRAME))
    raw["faces"] = sum(len(p["tris"]) // 3 for p in parts)


def forearm_wrist(base, skin, side):
    # The shipped rig has only two pure palm vertices: a palm-only fit leaves
    # roll (and therefore the offset wrist joint) indeterminate. The forearm
    # has a full-rank patch and shares the same wrist centre.
    wt = weights(base, ["lowerarm_" + side])
    ix = wt >= wt.max() - 0.005
    rest = np.reshape(base["rest"], (-1, 3))[ix]
    assert np.linalg.matrix_rank(rest - rest.mean(0)) == 3
    r, t = rigid(rest, skin[:, ix])
    head = np.array(REST["hand"]) * [-1 if side == "r" else 1, 1, 1]
    return np.einsum("i,fij->fj", head, r) + t


def shrug(raw, base, skin_path):
    times, skin = decode(skin_path.read_bytes())
    parts = raw["objects"]
    objs = {p["name"]: p for p in parts}
    posed = skin.copy()
    # Keep the seated lower body, neck and original clavicle elevation. Reuse
    # the relaxed start arm lengths and closed hand instead of the old curl.
    for side, sign, ext in [("r", -1, ""), ("l", 1, ".001")]:
        (s, e, _), (wu, wl, wh) = arm(base, skin, side)
        w = forearm_wrist(base, skin, side)
        a, b, c = (np.broadcast_to(j[:1], j.shape) for j in (s, e, w))
        upper, lower = np.linalg.norm(b[0] - a[0]), np.linalg.norm(c[0] - b[0])
        reach_len = np.sqrt(upper**2 + lower**2 - 2 * upper * lower * np.cos(np.deg2rad(166)))
        dx, dy = sign * 0.208, -0.152
        wrist = a[0] + [dx, dy, -np.sqrt(reach_len**2 - dx**2 - dy**2)]
        grip = mats(objs["grip" + ext])[0, 3, :3] + wrist - c[0]
        # A near-horizontal arm keeps the short handle stroke vertical. Pick the
        # angle of the rigid lever from shoulder-to-wrist length at each key.
        hinge = np.array([sign * 0.48, 0.58, wrist[2] + 0.03])

        def arc(theta):
            return Rotation.from_euler("x", theta).apply(wrist - hinge) + hinge

        alpha = np.array(
            [brentq(lambda t: np.linalg.norm(arc(t) - shoulder) - reach_len, -0.23, 0.06) for shoulder in s]
        )
        rs = Rotation.from_euler("x", alpha)
        goal = rs.apply(wrist - hinge) + hinge
        # reach() takes the old elbow plane as its pole. Translate the start
        # shoulder to the current shoulder first so both bones retain their length.
        delta = s - a
        en, ru, rl = reach(s, b + delta, c + delta, goal)
        start = np.broadcast_to(skin[:1], skin.shape)
        posed += (
            wu * (turn(start, a, ru, s) - skin)
            + wl * (turn(start, b, rl, en) - skin)
            + wh * (turn(start, c, rs.as_matrix(), goal) - skin)
        )
        rotations = Rotation.from_euler("x", np.interp(raw["acts"], times, alpha))

        def obj(n):
            return objs[n + ext]

        # The centreline goes from the rear hinge past the grip to the front
        # loading horn; the stop acts on the lever rather than on a plate.
        stem_y = grip[1] - 0.035
        horn_y = stem_y - 0.18
        end = np.array(
            [hinge[0], horn_y, hinge[2] + (grip[2] - hinge[2]) * (horn_y - hinge[1]) / (stem_y - hinge[1])]
        )
        beam(obj("lever"), hinge, end)
        relocate(obj("bearing"), hinge)
        beam(obj("pivot_post"), (hinge[0], hinge[1], 0.11), hinge)
        relocate(obj("grip"), grip)
        stem = obj("handle_stem")
        v = np.reshape(stem["verts"], (-1, 3)).copy()
        v[:, 2] *= abs(hinge[0] - grip[0]) / np.ptp(v[:, 2])
        stem["verts"] = v.ravel().tolist()
        relocate(stem, [(hinge[0] + grip[0]) * 0.5, stem_y, grip[2]])
        for n in ("load_sleeve", "plate", "plate.001"):
            # Original slots 12/13 and 18/19 are the four selectable plates.
            p = obj(n) if n == "load_sleeve" else parts[(12 if sign < 0 else 18) + int(n.endswith(".001"))]
            relocate(p, [mats(p)[0, 3, 0], *end[1:]])
            swing(p, hinge, rotations)
        for n in ("grip", "handle_stem", "lever"):
            swing(obj(n), hinge, rotations)
        stop_y = horn_y + 0.032
        top = end[2] + (hinge[2] - end[2]) * (stop_y - horn_y) / (hinge[1] - horn_y) - 0.040
        relocate(obj("rest_stop"), [hinge[0], stop_y, top - 0.045])
        beam(obj("stop_post"), (hinge[0], stop_y, 0.108), (hinge[0], stop_y, top - 0.075))
        parts.append(
            brace("stop_sill" + ext, (sign * 0.57, stop_y, 0.098), (hinge[0], stop_y, 0.108), 0.072, FRAME)
        )
    parts.append(brace("seat_sill", (-0.57, 0.1, 0.103), (0.57, 0.1, 0.103), 0.072, FRAME))
    for n, y in [("crossmember", -0.45), ("crossmember.001", 0.58)]:
        beam(objs[n], (-0.57, y, 0.111), (0.57, y, 0.111))
    beam(objs["back_stay"], (0, 0.58, 0.114), (0, 0.407, 1.303))
    for sg in [-1, 1]:
        for i, y in enumerate((-0.57, 0.68)):
            parts.append(
                brace(
                    f"ground_shoe_{sg}_{i}",
                    (sg * 0.57, y - 0.045, 0.014),
                    (sg * 0.57, y + 0.045, 0.014),
                    0.028,
                    RUBBER,
                )
            )
    raw["faces"] = sum(len(p["tris"]) // 3 for p in parts)
    store_skin(skin_path, posed, times)


def apply(view):
    base = json.loads((view / "human_v5/base.json").read_text())
    for key in ("pullover_machine", "shrug_machine"):
        path = view / "data" / (key + ".json")
        raw = json.loads(path.read_text())
        if key == "pullover_machine":
            pullover(raw)
        else:
            shrug(raw, base, view / "human_v5" / (key + ".bin"))
        path.write_text(json.dumps(raw, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
