"""Snatch pull, turnover and overhead receive in the old-hand catalog."""

import numpy as np
from scipy.interpolate import PchipInterpolator
from scipy.spatial.transform import Rotation

from fit_app3d_dumbbell_contacts import normalize, swing_segment
from publish_v5_clip_redesign import matrices, move_equipment


def solve_arm(joints, wrist, pole):
    shoulder, old_elbow, old_wrist = joints
    upper, lower = old_elbow - shoulder, old_wrist - old_elbow
    lu, ll = (np.linalg.norm(segment, axis=1) for segment in (upper, lower))
    delta = wrist - shoulder
    aim = normalize(delta)
    bend = normalize(pole - (pole * aim).sum(1)[:, None] * aim)
    distance = np.linalg.norm(delta, axis=1)
    if (distance > lu + ll + .003).any():
        raise ValueError("Snatch bar path exceeds arm reach")
    distance = np.minimum(distance, lu + ll - .0005)
    axial = (distance**2 + lu**2 - ll**2) / (2 * distance)
    elbow = shoulder + axial[:, None] * aim + np.sqrt(lu**2 - axial**2)[:, None] * bend
    return elbow, swing_segment(upper, elbow - shoulder), swing_segment(lower, wrist - elbow)


def redesign(pose, parts, acts):
    if parts[0]["name"] != "barbell_shaft" or len(acts) != 65:
        raise ValueError("Unexpected snatch catalog input")
    frame = np.arange(len(acts))
    bar = matrices(parts[0])[:, 3, :3]
    path = bar.copy()
    # Hold the floor start and lift earlier while the athlete drops into the receive.
    path[:, 2] += PchipInterpolator(
        [0, 6, 14, 21, 24, 29, 33, 36, 39, 43, 48, 64],
        [0, .032, .026, .015, .070, .135, .097, .119, .071, .046, .046, .047],
    )(frame)
    path[:, 1] = PchipInterpolator(
        [0, 5, 10, 14, 18, 22, 25, 29, 32, 34, 37, 41, 46, 56, 64],
        [-.326, -.369, -.365, -.303, -.261, -.234, -.252, -.253, -.234, -.202,
         -.072, .005, .024, -.015, -.035],
    )(frame)
    # Rotate the hanging grip from above the shaft to underneath it, around its rear side.
    wrist_angle = PchipInterpolator(
        [0, 12, 20, 24, 29, 34, 40, 46, 64],
        [78, 77, 58, 34, 0, -46, -76, -90, -98],
    )(frame)
    turnover = np.exp(-((frame - 28) / 5.5)**4)[:, None]
    grips = {}
    overhead = frame >= 34
    for side, sign in (("l", 1), ("r", -1)):
        joints = pose.arm(side)
        shoulder, elbow, wrist = joints
        offset = wrist - bar
        source_angle = np.degrees(np.arctan2(offset[:, 2], offset[:, 1]))
        roll = Rotation.from_euler("x", wrist_angle - source_angle, degrees=True).as_matrix()
        grip = (offset[:, None] @ roll.transpose(0, 2, 1))[:, 0]
        # Keep the same wide grip from the floor to overhead.
        grip[:, 0] -= sign * .029
        reach = np.linalg.norm(elbow - shoulder, axis=1) + np.linalg.norm(wrist - elbow, axis=1)
        horizontal = path[:, :2] + grip[:, :2] - shoulder[:, :2]
        height = np.sqrt(np.maximum(0, (reach - .001)**2 - (horizontal**2).sum(1)))
        ceiling = shoulder[:, 2] + height - grip[:, 2]
        path[overhead, 2] = np.minimum(path[overhead, 2], ceiling[overhead])
        grips[side] = (sign, joints, grip, roll)
    for side, (sign, joints, grip, roll) in grips.items():
        shoulder, elbow, _ = joints
        target = path + grip
        pole = (elbow - shoulder) * (1 - turnover) + [sign * .5, .25, .15] * turnover
        elbow, upper_rot, lower_rot = solve_arm(joints, target, pole)
        pose.move_arm(side, joints, elbow, target, upper_rot, lower_rot, roll)

    move_equipment(parts, bar, path, np.broadcast_to(np.eye(3), (len(acts), 3, 3)))
    lock_soles(pose)


def lock_soles(pose):
    transfer = pose.transfer
    rest = pose.original[0]
    for side in ("l", "r"):
        ids = [transfer.names.index(name + "_" + side) for name in ("foot", "ball")]
        weight = transfer.w[:, ids].sum(1)
        sole = (weight > .5) & (rest[:, 2] <= .025)
        sole_height = rest[sole, 2].min()
        height_blend = np.clip((.105 - rest[:, 2]) / .080, 0, 1)
        height_blend *= height_blend * (3 - 2 * height_blend)
        influence = np.clip(weight * 2, 0, 1) * height_blend
        planted = rest.copy()
        planted[:, 2] -= sole_height
        pose.vertices += (planted - pose.original) * influence[None, :, None]
