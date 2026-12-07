"""Correct the front shoulder silhouette and skin transition for the EP02 cast."""
import bpy
from mathutils import Quaternion, Vector

from cast_rig import body_for, set_limb_target
from render_ep02 import revised_frame
from revise_ep02 import blend, key_camera, key_pose

SHOULDER_GROUP = "EP02 shoulder contour"


def smooth_weight(x):
    return blend(max(0.0, min(1.0, x)))


def fix_costume_color(body):
    # The newest red cast asset has a second shirt material. The episode's trio
    # uses one body color per character, including both arms and hands.
    material = next((m for m in body.data.materials if m and "_Color" in m.name), None)
    if material is None:
        return
    body.data.materials.clear()
    body.data.materials.append(material)
    for polygon in body.data.polygons:
        polygon.material_index = 0


def shape_deltoids(arm, body):
    group = body.vertex_groups.new(name=SHOULDER_GROUP)
    transform = arm.matrix_world.inverted() @ body.matrix_world
    inverse = transform.inverted()
    patch = set()
    for side in ("l", "r"):
        upper = arm.data.bones[f"upperarm_{side}"]
        origin = upper.head_local
        axis = (upper.tail_local - origin).normalized()
        skin_groups = [body.vertex_groups[name] for name in ("spine_03", f"clavicle_{side}", f"upperarm_{side}")]
        group_indices = {g.index for g in skin_groups}
        for vertex in body.data.vertices:
            point = transform @ vertex.co
            radial = point - origin
            reach = radial.dot(axis)
            across = (radial - axis * reach).length
            longitudinal = smooth_weight((reach + .095) / .102) * smooth_weight((.162 - reach) / .116)
            local = longitudinal * smooth_weight((.155 - across) / .083)
            if local <= .02:
                continue
            group.add([vertex.index], local, "REPLACE")
            patch.add(vertex.index)

            # Fill the anterior deltoid, then taper back into the original chest and bicep.
            front = smooth_weight((-.010 - radial.y) / .056)
            peak = longitudinal * smooth_weight((.135 - across) / .090)
            point += Vector((0, -.018 * front, .007 * front)) * peak
            vertex.co = inverse @ point

            area = [g.weight for g in vertex.groups if g.group in group_indices]
            total = sum(area)
            if total < .25:
                continue
            existing = {g.group: g.weight for g in vertex.groups if g.group in group_indices}
            arm_weight = smooth_weight((reach + .064) / .197)
            clavicle_fraction = .54 + .21 * smooth_weight((reach + .073) / .115)
            new = (total * (1 - arm_weight) * (1 - clavicle_fraction),
                   total * (1 - arm_weight) * clavicle_fraction, total * arm_weight)
            adjustment = local * .50
            for slot, want in zip(skin_groups, new):
                weight = existing.get(slot.index, 0) * (1 - adjustment) + want * adjustment
                if weight > .0001:
                    slot.add([vertex.index], weight, "REPLACE")

    for face in body.data.polygons:
        if sum(i in patch for i in face.vertices) >= 2:
            face.use_smooth = True
    for edge in body.data.edges:
        if all(i in patch for i in edge.vertices):
            edge.use_edge_sharp = False
    body.data.update()
    relax = body.modifiers.new(name="EP02 shoulder surface relax", type="LAPLACIANSMOOTH")
    relax.vertex_group = group.name
    relax.iterations = 4
    relax.lambda_factor = .42
    relax.lambda_border = .20
    relax.use_volume_preserve = True
    relax.use_normalized = True
    return len(patch)


def relax_free_arm(scene, actor):
    names = ("clavicle_l", "upperarm_l", "lowerarm_l", "hand_l")
    for old in (314, 330, 350, 388, 389, 418, 473, 474, 550, 551, 594, 658):
        frame = revised_frame(old)
        scene.frame_set(frame)
        # Start from the fitted bind axes, without carrying over the old wrist's arm roll.
        for name in names:
            actor.pose.bones[name].rotation_quaternion = Quaternion()
        bpy.context.view_layer.update()
        target = actor.matrix_world @ Vector((.25, -.07, .79))
        elbow = actor.matrix_world @ Vector((.38, .17, 1.06))
        set_limb_target(actor, "hand_l", target, elbow)
        key_pose(actor, frame, names)


def fix_front_shoulders(scene):
    scene.frame_set(1)
    d = bpy.data.objects
    for name in ("Aqua_Hero_Rookie", "Extra_red", "Extra_gray", "Extra_blue"):
        arm = d[name]
        body = body_for(arm)
        if name.startswith("Extra_"):
            fix_costume_color(body)
        count = shape_deltoids(arm, body)
        if name.startswith("Extra_"):
            relax_free_arm(scene, arm)
        print("SHOULDER CONTOUR", name, count, flush=True)
    camera = d["Cam_7_CenterReply"]
    camera.animation_data_clear()
    camera.data.animation_data_clear()
    key_camera(camera, revised_frame(389), (4.97, -3.34, 1.42), (4.91, -5.40, 1.19), 20)
    scene.frame_set(1)
