"""Fit the new cast fingers around the actual tapered paper cup."""
import bpy
import numpy as np
from mathutils import Matrix, Quaternion, Vector

from cast_rig import body_for
from render_ep02 import revised_frame
from revise_ep02 import curves, key_pose, world_bone

DIGITS = ("thumb", "index", "middle", "ring", "pinky")
FINGERS = tuple(f"{digit}_{joint:02d}_r" for digit in DIGITS for joint in (1, 2, 3))


def skin_groups(body):
    groups = {g.index: digit for digit in DIGITS for g in body.vertex_groups if g.name.startswith(digit) and g.name.endswith("_r")}
    rows = []
    for vertex in body.data.vertices:
        weights = {digit: 0.0 for digit in DIGITS}
        for group in vertex.groups:
            if group.group in groups:
                weights[groups[group.group]] += group.weight
        digit = max(weights, key=weights.get)
        if weights[digit] > .28:
            rows.append((vertex.index, DIGITS.index(digit)))
    return np.asarray(rows, dtype=int).T


def apply_profile(arm, profile, original):
    if profile is None:
        for name, q in original.items():
            arm.pose.bones[name].rotation_quaternion = q
        return
    prox, middle, distal, thumb_yaw = profile
    for order, digit in enumerate(DIGITS):
        for j in (1, 2, 3):
            name = f"{digit}_{j:02d}_r"
            if not order:
                q = original[name].slerp(Quaternion(), .50)
                if j == 1:
                    q = Quaternion((0, 0, 1), thumb_yaw) @ q
            else:
                angle = (prox + 2.4 * (order - 2.5), middle, distal)[j - 1]
                q = Quaternion((1, 0, 0), np.deg2rad(-angle))
            arm.pose.bones[name].rotation_quaternion = q


def best_placement(arm, body, vertex_indices, labels):
    w = np.array(world_bone(arm, "middle_01_r"))
    tip = np.array(world_bone(arm, "middle_03_r", True))
    thumb = np.array(world_bone(arm, "thumb_03_r", True))
    near = (w + tip + thumb) / 3
    dx, dy, dz = np.meshgrid(np.arange(-.052, .053, .004),
                             np.arange(-.052, .053, .004), np.arange(-.020, .021, .005), indexing="ij")
    centers = near + np.column_stack((dx.ravel(), dy.ravel(), dz.ravel()))
    posed = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
    values = np.array([tuple(posed.matrix_world @ posed.data.vertices[int(i)].co) for i in vertex_indices])
    delta = values[None, :, :] - centers[:, None, :]
    radial = np.linalg.norm(delta[:, :, :2], axis=2)
    inside_height = (delta[:, :, 2] > -.038) & (delta[:, :, 2] < .041)
    radius = .023 + (delta[:, :, 2] + .04) * (.011 / .082)
    clearance = (radial - radius) * 1000
    intrusion = np.max(np.where(inside_height, np.maximum(-clearance, 0), 0), axis=1)
    contact = np.where(inside_height, np.abs(clearance), 100)
    group_contacts = np.column_stack([np.min(contact[:, labels == digit], axis=1) for digit in range(len(DIGITS))])
    thumb_distance = group_contacts[:, 0]
    nearby_fingers = np.sort(group_contacts[:, 1:], axis=1)
    score = (np.maximum(intrusion - .22, 0) * 9.0
             + thumb_distance * 1.8 + nearby_fingers[:, 0] * 1.4
             + nearby_fingers[:, 1] * .7 + nearby_fingers[:, 2] * .35
             + np.linalg.norm(centers[:, :2] - near[:2], axis=1) * 16)
    best = int(np.argmin(score))
    return float(score[best]), Vector(centers[best]), float(intrusion[best]), group_contacts[best]


def fit_cup_grips(scene, actors):
    for index, arm in enumerate(actors):
        scene.frame_set(revised_frame(418))
        body = body_for(arm)
        vertices, labels = skin_groups(body)
        original = {name: arm.pose.bones[name].rotation_quaternion.copy() for name in FINGERS}
        proposals = [None, (-18, -18, -12, 0), (8, 12, 11, 0)]
        proposals.extend((prox, middle, distal, thumb) for prox, middle, distal in
                         ((17, 23, 15), (23, 26, 17), (30, 35, 20), (42, 39, 22))
                         for thumb in (-.16, 0, .16))
        best = None
        for profile in proposals:
            apply_profile(arm, profile, original)
            bpy.context.view_layer.update()
            result = best_placement(arm, body, vertices, labels)
            if best is None or result[0] < best[0][0]:
                best = (result, profile)
        (_, position, intrusion, contacts), profile = best
        apply_profile(arm, profile, original)
        bpy.context.view_layer.update()
        bpy.data.objects[f"EP02_CupGrip_{index}"].matrix_world = Matrix.Translation(position)
        rotations = {name: arm.pose.bones[name].rotation_quaternion.copy() for name in FINGERS}
        first, last = revised_frame(314), revised_frame(550 if index == 1 else 658)
        for curve in curves(arm):
            if not any(f'["{name}"]' in curve.data_path for name in FINGERS):
                continue
            for point in reversed(list(curve.keyframe_points)):
                if first <= point.co.x <= last:
                    curve.keyframe_points.remove(point, fast=True)
            curve.update()
        for frame in (first, last):
            for name, q in rotations.items():
                arm.pose.bones[name].rotation_quaternion = q
            key_pose(arm, frame, FINGERS)
        print("CUP FIT", arm.name, profile, "penetration mm", round(intrusion, 2),
              "thumb-to-pinky mm", contacts.round(2).tolist(), flush=True)
