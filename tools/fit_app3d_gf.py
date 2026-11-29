"""Fix seated pin-loaded chest press (group gf): add under-seat torque yoke linking left and right
press arms, and synchronize weight-stack lift and upper cable length to exact cable pull."""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from fit_app3d_belt_hip_levers import swing
from fit_app3d_lower_contacts import mats, save_mats
from fit_app3d_lower_mounts import brace

KEY = "chest_press_variants~m=pin"
YOKE_NAMES = ("yoke_arm_r", "yoke_arm_l", "yoke_crossbar")
YOKE_COLOR = [0.13, 0.14, 0.16]
STACK_MOVERS = (
    "selected_plate.039",
    "selected_plate.040",
    "selected_plate.041",
    "selected_plate.042",
    "selector_pin.010",
    "selector_stem.001",
)


def fit(clip):
    # Remove any prior yoke parts so the pass is idempotent without shifting stock indices.
    parts = [p for p in clip["objects"] if p["name"] not in YOKE_NAMES]
    clip["objects"] = parts
    o = {p["name"]: p for p in parts}

    pivot = mats(o["press_axle.002"])[0, 3, 1:3]
    grip = mats(o["grip.018"])[:, 3, 1:3]
    vec = grip - pivot
    ang = np.unwrap(np.arctan2(vec[:, 1], vec[:, 0]))
    rot = Rotation.from_euler("x", ang - ang[0])

    # Under-seat torque yoke rigidly linking left and right press arm hubs.
    # Radius 0.255 m at -112 deg sweeps cleanly behind calves, in front of seat post,
    # above the center base rail, and below the seat cushion across the full 57 deg stroke.
    r_yoke = 0.255
    theta0 = np.deg2rad(-112.0)
    y0 = float(pivot[0] + r_yoke * np.cos(theta0))
    z0 = float(pivot[1] + r_yoke * np.sin(theta0))
    py, pz = float(pivot[0]), float(pivot[1])

    for name, x in (("yoke_arm_r", -0.441), ("yoke_arm_l", 0.441)):
        arm = brace(name, [x, py, pz], [x, y0, z0], 0.044, YOKE_COLOR)
        swing(arm, [x, py, pz], rot)
        parts.append(arm)

    cross = brace("yoke_crossbar", [-0.460, y0, z0], [0.460, y0, z0], 0.044, YOKE_COLOR)
    swing(cross, [0.0, py, pz], rot)
    parts.append(cross)

    # Synchronize weight stack lift and upper cable length to exact cable.070 pull.
    m70 = mats(o["cable.070"])
    l70 = np.linalg.norm(m70[:, 1, :3], axis=1)
    delta_l = l70 - l70[0]

    for name in STACK_MOVERS:
        m = mats(o[name])
        m[:, 3, 2] = m[0, 3, 2] + delta_l
        save_mats(o[name], m)

    m68 = mats(o["cable.068"])
    z_top = float(m68[0, 3, 2] + m68[0, 1, 2])
    z_bot0 = float(m68[0, 3, 2])
    m68[:, 3, 2] = z_bot0 + delta_l
    m68[:, 1, 2] = z_top - m68[:, 3, 2]
    save_mats(o["cable.068"], m68)

    clip["faces"] = sum(len(p["tris"]) // 3 for p in parts)


def apply(view):
    p = view / "data" / f"{KEY}.json"
    clip = json.loads(p.read_text())
    fit(clip)
    p.write_text(json.dumps(clip, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("viewer", type=Path, nargs="?", default=Path("phone/src/main/assets/viewer3d"))
    apply(parser.parse_args().viewer)
