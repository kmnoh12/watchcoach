"""Raise each neutral-grip dumbbell before taking it toward the opposite shoulder."""

import numpy as np
from scipy.interpolate import PchipInterpolator

from fit_app3d_dumbbell_contacts import OTHER, PAIRED, normalize, swing_segment
from publish_v5_clip_redesign import move_equipment


def redesign(pose, parts, acts):
    objects = {p["name"]: p for p in parts}
    path_shape = PchipInterpolator(
        [0, .15, .36, .67, 1],
        [[.30, -.155, .754], [.285, -.227, .807], [.213, -.324, .917],
         [.052, -.355, 1.064], [-.057, -.358, 1.190]],
        axis=0,
    )
    for side, sign, names, start in (("l", 1, PAIRED, 0), ("r", -1, OTHER, .5)):
        joints = pose.arm(side)
        shoulder, elbow, wrist = joints
        phase = np.clip((acts - start) * 2, 0, 1)
        progress = np.sin(np.pi * phase)**2
        upper = normalize(np.c_[sign * (.23 - .31 * progress), -.12 - .42 * progress,
                                -np.ones(len(acts))])
        joint = shoulder + np.linalg.norm(elbow[0] - shoulder[0]) * upper
        guide = path_shape(progress)
        guide[:, 0] *= sign
        fore = normalize(guide - joint)
        target = joint + np.linalg.norm(wrist[0] - elbow[0]) * fore
        upper_rot = swing_segment(elbow - shoulder, joint - shoulder)
        lower_rot = swing_segment(wrist - elbow, fore)
        pose.move_arm(side, joints, joint, target, upper_rot, lower_rot, lower_rot)
        move_equipment([objects[n] for n in names], wrist, target, lower_rot)
