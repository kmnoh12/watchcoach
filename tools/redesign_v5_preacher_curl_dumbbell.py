"""Support the reaching upper arms and lower the dumbbell preacher bench seat."""

from copy import deepcopy

import numpy as np
from scipy.interpolate import PchipInterpolator

from fit_app3d_dumbbell_contacts import HAMMER_L, HAMMER_R, normalize, swing_segment
from publish_v5_clip_redesign import matrices, move_equipment, write_matrices


def resize_upright(post, x, y, top, bottom=None):
    frames = matrices(post)
    transform = frames[0]
    world_z = np.asarray(post["verts"]).reshape(-1, 3) @ transform[:3, 2] + transform[3, 2]
    bottom = world_z.min() if bottom is None else bottom
    transform[0, :3] *= (top - bottom) / np.ptp(world_z)
    transform[3, :3] = [x, y, (top + bottom) / 2]
    write_matrices(post, frames)


def redesign(pose, parts, acts):
    objects = {p["name"]: p for p in parts}
    supports = []
    front_posts_y = -.375
    extension = PchipInterpolator([0, .11, .68, 1], [0, .034, .037, .065])(acts)
    flex = np.radians(12 + 112 * acts)
    for side, sign, suffix, names in (("l", 1, "", HAMMER_L), ("r", -1, ".001", HAMMER_R)):
        joints = pose.arm(side)
        shoulder, elbow, wrist = joints
        upper = normalize(np.c_[np.full(len(acts), sign * .16), np.full(len(acts), -.92),
                                -.39 - extension])
        joint = shoulder + np.linalg.norm(elbow[0] - shoulder[0]) * upper
        lift = normalize(np.cross(upper, [1., 0., 0.]))
        fore = upper * np.cos(flex)[:, None] + lift * np.sin(flex)[:, None]
        # Keep the two inside dumbbell heads apart at full flexion.
        fore[:, 0] += sign * .13 * acts**2
        fore = normalize(fore)
        target = joint + np.linalg.norm(wrist[0] - elbow[0]) * fore
        upper_rot = swing_segment(elbow - shoulder, joint - shoulder)
        lower_rot = swing_segment(wrist - elbow, target - joint)
        pose.move_arm(side, joints, joint, target, upper_rot, lower_rot, lower_rot)
        move_equipment([objects[n] for n in names], wrist, target, lower_rot)

        # The pad ends near the elbow so the forearm can flex freely.
        pad = objects["arm_pad" + suffix]
        frames = matrices(pad)
        normal = lift[0]
        direction = upper[0]
        lateral = np.cross(normal, direction)
        frames[0, :3, :3] = [.78 * lateral, .45 * direction, -normal]
        center = joint[0] - .065 * direction - .127 * normal
        frames[0, 3, :3] = center
        write_matrices(pad, frames)
        supports.append(center)

    seat = objects["seat"]
    frames = matrices(seat)
    frames[0, 3, 2] -= .113
    write_matrices(seat, frames)
    resize_upright(objects["seat_post"], 0, .28, .366)

    # Join the pads to the uprights in front of the knees using a rail and crossbeam.
    center = np.mean(supports, axis=0)
    crossbeam = deepcopy(objects["pad_post"])
    crossbeam["name"] = "arm_pad_crossbeam"
    post_length = np.ptp(np.asarray(crossbeam["verts"]).reshape(-1, 3)[:, 0])
    frames = matrices(crossbeam)
    across = np.array([1., 0, 0])
    along_pad = np.cross(normal, across)
    # Match the sloping pad underside with a small mounting lap.
    beam_center = center - normal * (.04 + .039 * .68 - .003)
    frames[0, :3, :3] = [across * (.372 / post_length), along_pad * .8, normal * .68]
    frames[0, 3, :3] = beam_center
    write_matrices(crossbeam, frames)
    parts.append(crossbeam)

    rail = deepcopy(crossbeam)
    rail["name"] = "arm_pad_support_rail"
    frames = matrices(rail)
    rail_front = front_posts_y - .035
    rail_back = (beam_center - .039 * .8 * along_pad)[1] + .001
    rail_z = beam_center[2] - .010
    frames[0, :3, :3] = [[0, (rail_back - rail_front) / post_length, 0],
                        [-1.65, 0, 0], [0, 0, .63]]
    frames[0, 3, :3] = [0, (rail_front + rail_back) / 2, rail_z]
    write_matrices(rail, frames)
    parts.append(rail)
    for name, sign in (("pad_post", 1), ("pad_post.001", -1)):
        resize_upright(objects[name], .041 * sign, front_posts_y,
                       rail_z - .039 * .63 + .005, bottom=.132)
