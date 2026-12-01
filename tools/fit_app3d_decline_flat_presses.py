"""Build the seated decline and supine horizontal plate presses around their unchanged grips."""

import argparse
import json
from pathlib import Path

import numpy as np
from fit_app3d_belt_hip_levers import FRAME, STEEL, round_x, shift_rest, swing
from fit_app3d_chest_tbar import beam
from fit_app3d_lower_contacts import mats, move, save_mats
from fit_app3d_lower_mounts import brace
from scipy.spatial.transform import Rotation

DECLINE, FLAT = ("chest_press_variants~m=" + kind for kind in ("decline", "flat_bench"))
SIDES = ((-1, ""), (1, ".001"))


def rotations(vector):
    angles = np.unwrap(np.arctan2(vector[:, 1], vector[:, 0]))
    return Rotation.from_euler("x", angles - angles[0])


def axle(name, side, yz, ends, radius):
    a, b = sorted(side * x for x in ends)
    return round_x(name, [(radius, (a - b) / 2), (radius, (b - a) / 2)], [(a + b) / 2, *yz], STEEL, sides=32)


def disc(template, name, side, x, yz):
    part = dict(template, name=name)
    shift_rest(part, np.r_[side * x, yz] - mats(part)[0, 3, :3])
    return part


def storage(parts, template, s, ext, yz):
    parts.append(axle("storage_horn" + ext, s, yz, (0.495, 0.765), 0.024))
    parts.append(axle("storage_flange" + ext, s, yz, (0.510, 0.55), 0.053))
    parts.append(disc(template, "stored_plate" + ext, s, 0.578, yz))


def linkage(high, grip):
    # Intersect circles rather than aiming a telescoping arm. The forward
    # intersection keeps this rocker on the same branch throughout the stroke.
    u = grip - high
    distance = np.linalg.norm(u, axis=1)[:, None]
    u = u / distance
    along = (0.480**2 - 0.840**2 + distance**2) / (2 * distance)
    height2 = 0.480**2 - along**2
    assert np.min(height2) > 0.01, "decline rocker approaches a toggle"
    return high + along * u - np.sqrt(height2) * u[:, ::-1] * [-1, 1]


def decline(raw, templates):
    keep = {
        "back",
        "back_support",
        "back_support_top",
        "base_rail",
        "cross_foot",
        "grip",
        "rubber_foot",
        "seat",
        "seat_adjust",
        "seat_post",
        "seat_slide",
        "side_base",
    }
    old = {o["name"]: o for o in raw["objects"]}
    parts = raw["objects"] = [o for o in old.values() if o["name"].split(".")[0] in keep]
    low = mats(old["press_axle.002"])[0, 3, 1:3]
    high = np.array([0.14, 1.48])
    horn = high + [0.33, -0.36]
    move(old["back.006"], [0, -0.011, 0])
    move(old["back_support_top"], [0, -0.011, 0])
    for s, ext in SIDES:
        g = mats(old["grip.018" if s < 0 else "grip.019"])[:, 3, 1:3]
        j = linkage(high, g)
        rocker, guide, coupler = rotations(j - high), rotations(g - low), rotations(g - j)

        def rod(name, x, a, b, width, pivot=None, rotation=None, *, s=s, ext=ext):
            part = brace(name + ext, [s * x, *a], [s * x, *b], width, FRAME)
            if rotation is not None:
                swing(part, np.r_[s * x, pivot], rotation)
            parts.append(part)
            return part

        def pin(name, yz, ends, radius, pivot=None, rotation=None, *, s=s, ext=ext):
            part = axle(name + ext, s, yz, ends, radius)
            if rotation is not None:
                swing(part, np.r_[0, pivot], rotation)
            parts.append(part)
            return part

        # Trapezoidal side pedestals are inboard of the rocker and loading
        # horn. Nothing spans the seat or head at either independent axle.
        stand = np.array([0.67, 0.099])
        rod("rear_column", 0.495, stand, high, 0.072)
        # Foot at y -0.25 (was -0.56): the stay stands behind the handle spindle's whole arc instead of
        # crossing it at frames 0-6 (30 mm, 2026-12-01 clash sweep).
        rod("front_stay", 0.495, (-0.25, 0.099), high, 0.062)
        rod("guide_pedestal", 0.495, (low[0], 0.099), low, 0.072)
        pin("guide_bearing", low, (0.418, 0.535), 0.046)
        pin("upper_bearing", high, (0.45, 0.605), 0.059)
        rod("path_guide", 0.424, low, g[0], 0.043, low, guide)
        rod("overhead_rocker", 0.565, high, j[0], 0.063, high, rocker)
        pin("rocker_pin", j[0], (0.525, 0.64), 0.039, high, rocker)
        moving = rod("handle_link", 0.619, j[0], g[0], 0.044, j[0], coupler)
        move(moving, np.column_stack([np.zeros(len(j)), j - j[0]]))
        pin("handle_spindle", g[0], (0.300, 0.646), 0.018, low, guide)
        rod("load_arm", 0.565, high, horn, 0.066, high, rocker)
        pin("horn_sleeve", horn, (0.558, 0.876), 0.024, high, rocker)
        pin("load_flange", horn, (0.579, 0.615), 0.051, high, rocker)
        for i, x in enumerate((0.641, 0.69, 0.74)):
            slot = i + (3 if s > 0 else 0)
            obj = disc(templates[i], "loaded_plate" + (f".{slot:03}" if slot else ""), s, x, horn)
            swing(obj, np.r_[0, high], rocker)
            parts.append(obj)
        pin("plate_collar", horn, (0.767, 0.795), 0.041, high, rocker)
        storage(parts, templates[1], s, ext, stand + 0.22 * (high - stand))
    parts.append(brace("rear_frame_tie", [-0.495, 0.67, 0.099], [0.495, 0.67, 0.099], 0.060, FRAME))


def flat(raw, templates):
    parts = raw["objects"]
    old = {p["name"]: p for p in parts}
    # The front cross member already occupies the old duplicated tie position.
    move(old["bench_base_tie"], [0, 0.37, 0])
    # Use the full-length stock rails and mounts (not shortened exterior
    # donors): the feet, end ties and pads must actually land on the frame.
    for side in ("base_side", "base_side.001"):
        move(old[side], [0, 0, -0.002])
    for group, dz in [("seat", -0.014), ("back", 0.017)]:
        for n in (group, group + "_mount", group + "_mount.001", group + "_rail"):
            move(old[n], [0, 0, dz + (0.004 if n.startswith(group + "_mount") else 0)])
    for s, ext in SIDES:
        pivot = mats(old["press_axle" + ext])[0, 3, :3]
        grip = mats(old["grip" + ext])[:, 3, 1:3]
        rot = rotations(grip - pivot[1:])
        horn = np.array([0.24, 0.64])
        # Form a triangular lifting arm on the pressing side, rather than a
        # counterweight behind the fulcrum. The load rises with the handles.
        arm = old["horn_arm" + ext]
        # Keep the local donor profile intact: other presses share its packed mesh.
        stock = arm["verts"]
        beam(arm, [s * 0.49, *pivot[1:]], [s * 0.514, *horn])
        m = mats(arm)
        m[:, 0, :3] *= np.ptp(np.reshape(arm["verts"], (-1, 3))[:, 0]) / np.ptp(
            np.reshape(stock, (-1, 3))[:, 0]
        )
        arm["verts"] = stock
        save_mats(arm, m)
        swing(arm, pivot, rot)
        tie = brace("horn_gusset" + ext, [s * 0.514, *horn], [s * 0.454, 0.24, 0.778], 0.05, FRAME)
        swing(tie, pivot, rot)
        parts.append(tie)
        for n, out, radius, ends in [
            ("horn_end", "plate_collar", 0.041, (0.725, 0.753)),
            ("horn_sleeve", "horn_sleeve", 0.024, (0.508, 0.866)),
            ("plate_hub", "load_flange", 0.05, (0.51, 0.551)),
        ]:
            obj = axle(out + ext, s, horn, ends, radius)
            swing(obj, pivot, rot)
            parts[parts.index(old[n + ext])] = obj
        for i, x in enumerate((0.577, 0.629, 0.683)):
            idx = i + (3 if s > 0 else 0)
            obj = old["loaded_plate" + (f".{idx:03}" if idx else "")]
            shift_rest(obj, np.r_[s * x, horn] - mats(obj)[0, 3, :3])
            swing(obj, pivot, rot)
        # Rear rack is tied into the existing rear stabilizer. Its plates
        # have one pose, so they never follow the load setting or the lifter.
        parts.append(brace("rack_post" + ext, [s * 0.50, 1.13, 0.074], [s * 0.50, 1.13, 0.405], 0.062, FRAME))
        storage(parts, templates[1], s, ext, [1.13, 0.375])


def apply(view):
    root = view / "data"
    clips = {key: json.loads((root / (key + ".json")).read_text()) for key in (DECLINE, FLAT)}
    templates = [p.copy() for p in clips[FLAT]["objects"] if p["name"].split(".")[0] == "loaded_plate"][:3]
    decline(clips[DECLINE], templates)
    flat(clips[FLAT], templates)
    for key, raw in clips.items():
        raw["faces"] = sum(len(p["tris"]) // 3 for p in raw["objects"])
        assert len({p["name"] for p in raw["objects"]}) == len(raw["objects"])
        (root / (key + ".json")).write_text(json.dumps(raw, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
