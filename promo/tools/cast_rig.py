"""Shared 52-bone cast binding, motion transfer and deformation audit for Blender."""

import argparse
import json
import math
from pathlib import Path
import re
import sys

import bpy
from mathutils import Matrix, Quaternion, Vector
import numpy as np


PROMO = Path(__file__).resolve().parents[1]
SCHEMA = "watchcoach.cast-rig.v1"
# Set this armature property to True when its joints were placed deliberately.
KEEP_JOINTS = "cast_rig_keep_joints"
SOURCE_ASSETS = (
    PROMO / "cast/src_figure_copy.blend",
    PROMO / "cast/src_v5_rig.blend",
)


def body_for(arm):
    bodies = [obj for obj in arm.children if obj.type == "MESH" and any(
        mod.type == "ARMATURE" and mod.object == arm for mod in obj.modifiers
    )]
    if len(bodies) > 1:
        # Clothed characters carry several skinned meshes; the skin is <Armature>_Body.
        stem = lambda name: re.sub(r"\.\d{3}$", "", name)
        bodies = [obj for obj in bodies if stem(obj.name) == f"{stem(arm.name)}_Body"] or bodies
    if len(bodies) != 1:
        raise ValueError(f"{arm.name}: expected one rigged body, found {len(bodies)}")
    return bodies[0]


def vertices(mesh):
    values = np.empty(len(mesh.vertices) * 3, dtype=np.float32)
    mesh.vertices.foreach_get("co", values)
    return values.reshape((-1, 3)).astype(np.float64)


def topology(mesh):
    edges = np.empty(len(mesh.edges) * 2, dtype=np.int32)
    mesh.edges.foreach_get("vertices", edges)
    return edges.reshape((-1, 2))


def arm_vertices(arm, body):
    transform = arm.matrix_world.inverted() @ body.matrix_world
    return np.array([tuple(transform @ Vector(co)) for co in vertices(body.data)])


def hierarchy(arm):
    return {bone.name: bone.parent.name if bone.parent else None for bone in arm.data.bones}


def template_from(path):
    # Load only one armature and its body datablocks. Linking the objects to the
    # current scene would introduce another cast member and change review renders.
    with bpy.data.libraries.load(str(path)) as (src, dst):
        dst.objects = list(src.objects)
    arm = next(obj for obj in dst.objects if obj and obj.type == "ARMATURE")
    body = next(obj for obj in dst.objects if obj and obj.type == "MESH" and any(
        mod.type == "ARMATURE" and mod.object == arm for mod in obj.modifiers
    ))
    parent_space = body.matrix_parent_inverse @ body.matrix_basis
    data = {
        "hierarchy": hierarchy(arm),
        "edges": topology(body.data),
        "vertices": np.array([tuple(parent_space @ Vector(co)) for co in vertices(body.data)]),
        "rest": {b.name: b.matrix_local.copy() for b in arm.data.bones},
        "tails": {b.name: b.tail_local.copy() for b in arm.data.bones},
        "connected": {b.name for b in arm.data.bones if b.use_connect},
    }
    for obj in dst.objects:
        if obj and obj.users == 0:
            bpy.data.objects.remove(obj)
    return data


class CastRig:
    def __init__(self):
        self.templates = [template_from(path) for path in SOURCE_ASSETS]
        self.motion_source = self.templates[-1]

    def match(self, arm, body):
        if hierarchy(arm) != self.motion_source["hierarchy"]:
            raise ValueError(f"{arm.name}: expected the canonical 52-bone names and parents")
        edges = topology(body.data)
        for template in self.templates:
            if len(body.data.vertices) == len(template["vertices"]) and np.array_equal(edges, template["edges"]):
                return template
        raise ValueError(f"{arm.name}: body topology or vertex order differs from the supported cast templates")

    def bind(self, arm, body=None):
        """Transport bind pivots through the same local deformation as the body."""
        body = body if body is not None else body_for(arm)
        source = self.match(arm, body)
        bpy.context.view_layer.update()
        scale = arm.matrix_world.to_scale()
        if min(scale) <= 0 or max(scale) - min(scale) > 1e-5:
            raise ValueError(f"{arm.name}: bake non-uniform cast proportions into the body before binding")
        target = arm_vertices(arm, body)
        if arm.get(KEEP_JOINTS):
            self.finish_bind(arm, body, target)
            return 0.0
        reference = source["vertices"]
        # Collapse coincident seam vertices for fitting so UV splits do not bias the local map.
        unique = np.sort(np.unique(np.round(reference, 6), axis=0, return_index=True)[1])

        def fit(point):
            delta = reference[unique] - np.array(point)
            distances = np.linalg.norm(delta, axis=1)
            near = np.argsort(distances, kind="stable")[:40]
            offsets = delta[near]
            radius = max(distances[near[-1]], 0.003)
            weights = np.exp(-2.0 * (distances[near] / radius) ** 2)
            design = np.column_stack((offsets / radius, np.ones(len(near))))
            result = target[unique[near]]
            coefficients, _, rank, _ = np.linalg.lstsq(
                design * weights[:, None], result * weights[:, None], rcond=None
            )
            if rank != 4:
                raise ValueError(f"{arm.name}: cannot fit bind neighborhood at {tuple(point)}")
            rotation = Matrix((coefficients[:3].T / radius).tolist()).to_quaternion()
            return Vector(coefficients[3]), rotation

        heads = {}
        tails = {}
        rolls = {}
        for name, rest in source["rest"].items():
            heads[name], orientation = fit(rest.translation)
            tails[name] = fit(source["tails"][name])[0]
            rolls[name] = orientation @ rest.to_quaternion() @ Vector((0, 0, 1))
        for name in source["connected"]:
            tails[source["hierarchy"][name]] = heads[name]

        # Keep each rigid attachment in its old bind location, even in files with a preview pose.
        attachments = [obj for obj in arm.children if obj.parent_type == "BONE"]
        previous_position = arm.data.pose_position
        previous_active = bpy.context.view_layer.objects.active
        arm.data.pose_position = "REST"
        bpy.context.view_layer.update()
        accessory_world = {obj: obj.matrix_world.copy() for obj in attachments}
        bpy.context.view_layer.objects.active = arm
        bpy.ops.object.mode_set(mode="EDIT")
        try:
            for bone in arm.data.edit_bones:
                bone.use_connect = False
            for bone in arm.data.edit_bones:
                bone.head, bone.tail = heads[bone.name], tails[bone.name]
                bone.align_roll(rolls[bone.name])
            for name in source["connected"]:
                arm.data.edit_bones[name].use_connect = True
        finally:
            bpy.ops.object.mode_set(mode="OBJECT")
            bpy.context.view_layer.objects.active = previous_active
        bpy.context.view_layer.update()
        for obj, matrix in accessory_world.items():
            obj.matrix_world = matrix
        arm.data.pose_position = previous_position
        self.finish_bind(arm, body, target)
        return max((arm.data.bones[name].head_local - value).length for name, value in heads.items())

    def finish_bind(self, arm, body, target):
        """Normalize the skin weights and refresh joint support without touching the joints."""
        deform_groups = {group.index for group in body.vertex_groups if group.name in arm.data.bones}
        for vertex in body.data.vertices:
            weights = [(g.group, g.weight) for g in vertex.groups if g.group in deform_groups]
            total = sum(weight for _, weight in weights)
            if total <= 1e-5:
                raise ValueError(f"{arm.name}: unweighted vertex {vertex.index}")
            if abs(total - 1) > 1e-5:
                for group, weight in weights:
                    body.vertex_groups[group].add([vertex.index], weight / total, "REPLACE")
        self.add_joint_support(arm, body, target)
        arm["cast_rig_schema"] = SCHEMA
        bpy.context.view_layer.update()

    @staticmethod
    def add_joint_support(arm, body, target):
        """Preserve rest shape and spread the deformation around load-bearing joints."""
        name = "Cast joint support"
        modifier = body.modifiers.get(name)
        if modifier is None:
            modifier = body.modifiers.new(name, "CORRECTIVE_SMOOTH")
        group = body.vertex_groups.get(name)
        if group is None:
            group = body.vertex_groups.new(name=name)
        else:
            group.remove(list(range(len(target))))
        weights = np.zeros(len(target))
        for side in ("l", "r"):
            for joint, radius_factor in (
                ("upperarm", .58), ("lowerarm", .37), ("hand", .26),
                ("thigh", .27), ("calf", .30),
            ):
                bone = arm.data.bones[f"{joint}_{side}"]
                radius = radius_factor * (max(bone.length, bone.parent.length)
                                          if joint in {"hand", "upperarm"} else bone.length)
                distance = np.linalg.norm(target - np.array(bone.head_local), axis=1)
                falloff = np.clip(1 - distance / radius, 0, 1)
                weights = np.maximum(weights, falloff ** 2 * (3 - 2 * falloff))
        for index in np.flatnonzero(weights):
            group.add([int(index)], float(weights[index]), "REPLACE")
        modifier.vertex_group = group.name
        modifier.smooth_type = "LENGTH_WEIGHTED"
        modifier.factor = .55
        modifier.iterations = 5

    def apply_pose(self, arm, transforms, frame=None):
        """Apply a shared pose-library entry through the same canonical motion path."""
        rest = self.motion_source["rest"]
        parents = self.motion_source["hierarchy"]
        posed = {}
        for name, bind in rest.items():
            location, rotation = transforms.get(name, ((0, 0, 0), (1, 0, 0, 0)))
            parent = parents[name]
            delta = Matrix.LocRotScale(Vector(location), Quaternion(rotation), None)
            posed[name] = posed[parent] @ rest[parent].inverted() @ bind @ delta if parent else bind @ delta
        palette = np.array([posed[name] @ bind.inverted() for name, bind in rest.items()])
        self.apply_palette(arm, list(rest), palette, frame)

    def apply_palette(self, arm, names, palette, frame=None):
        """Use canonical absolute axes, keeping the target's bind offsets and lengths."""
        rest = self.motion_source["rest"]
        if len(names) != len(rest) or set(names) != set(rest) or palette.shape != (len(rest), 4, 4):
            raise ValueError("Expected one 4×4 palette matrix for each canonical joint")
        if not np.isfinite(palette).all():
            raise ValueError("Palette contains non-finite transforms")
        source_pose = {name: Matrix(palette[i].tolist()) @ rest[name] for i, name in enumerate(names)}
        posed = {}
        for name in rest:
            bone = arm.data.bones[name]
            b = arm.pose.bones[name]
            bind = bone.matrix_local
            pose = source_pose[bone.name].to_quaternion().to_matrix().to_4x4()
            kwargs = {}
            if bone.parent:
                parent = posed[bone.parent.name]
                parent_bind = bone.parent.matrix_local
                pose.translation = parent @ (parent_bind.inverted() @ bind.translation)
                kwargs = {"parent_matrix": parent, "parent_matrix_local": parent_bind}
            else:
                source_bind = rest[bone.name].translation
                scale = bind.translation.z / source_bind.z
                pose.translation = bind.translation + (source_pose[bone.name].translation - source_bind) * scale
            location, rotation, _ = bone.convert_local_to_pose(pose, bind, invert=True, **kwargs).decompose()
            b.rotation_mode = "QUATERNION"
            rotation.make_compatible(b.rotation_quaternion)
            b.rotation_quaternion = rotation
            b.location = location if bone.parent is None else (0, 0, 0)
            b.scale = (1, 1, 1)
            if frame is not None:
                b.keyframe_insert("rotation_quaternion", frame=frame, group=b.name)
                if bone.parent is None:
                    b.keyframe_insert("location", frame=frame, group=b.name)
            posed[bone.name] = pose


def set_limb_target(arm, end_name, target_world, pole_world=None, rotation_world=None):
    """Place a hand or foot, checking the skin before accepting shoulder assistance."""
    args = (arm, end_name, target_world, pole_world, rotation_world)
    if end_name not in {"hand_l", "hand_r"}:
        return _solve_limb(*args)

    bpy.context.view_layer.update()
    end = arm.pose.bones[end_name]
    lower, upper = end.parent, end.parent.parent
    chest_up = (arm.pose.bones["neck_01"].head - arm.pose.bones["spine_02"].head).normalized()
    reach = arm.matrix_world.inverted() @ Vector(target_world) - upper.head
    if not reach.length or reach.normalized().dot(chest_up) <= 0.12:
        return _solve_limb(*args)

    bones = (upper.parent, upper, lower, end)
    start = [bone.matrix_basis.copy() for bone in bones]

    def restore(basis):
        for bone, matrix in zip(bones, basis):
            bone.matrix_basis = matrix
        bpy.context.view_layer.update()

    body = body_for(arm)
    points = arm_vertices(arm, body)
    edges = topology(body.data)
    a, b = edges.T
    rest_vertices = vertices(body.data)
    lengths = np.linalg.norm(rest_vertices[a] - rest_vertices[b], axis=1)
    distance = np.linalg.norm((points[a] + points[b]) * .5 - np.array(upper.bone.head_local), axis=1)
    region = (lengths > .012) & (distance < upper.bone.length * .47)
    if not region.any():
        return _solve_limb(*args)

    def shoulder_deformation():
        evaluated = vertices(body.evaluated_get(bpy.context.evaluated_depsgraph_get()).data)
        ratios = np.linalg.norm(evaluated[a[region]] - evaluated[b[region]], axis=1) / lengths[region]
        return np.percentile(ratios, (0, 5, 100))

    normal_error = _solve_limb(*args)
    normal = shoulder_deformation()
    normal_basis = [bone.matrix_basis.copy() for bone in bones]
    restore(start)
    try:
        assisted_error = _solve_limb(*args, shoulder_assist=True)
    except ValueError:
        restore(normal_basis)
        return normal_error
    assisted = shoulder_deformation()
    if assisted[0] >= normal[0] and assisted[1] > normal[1] + .015 and assisted[2] < normal[2] + .15:
        return assisted_error
    restore(normal_basis)
    return normal_error


def _solve_limb(arm, end_name, target_world, pole_world, rotation_world, shoulder_assist=False):
    """Solve two fixed-length segments and optionally coordinate an elevated shoulder."""
    if end_name not in {"hand_l", "hand_r", "foot_l", "foot_r"}:
        raise ValueError("Expected hand_l, hand_r, foot_l or foot_r")
    bpy.context.view_layer.update()
    end = arm.pose.bones[end_name]
    lower, upper = end.parent, end.parent.parent
    world = arm.matrix_world
    inverse = world.inverted()
    target = inverse @ Vector(target_world)
    start = upper.head.copy()
    current_elbow = lower.head.copy()
    first = (current_elbow - start).length
    second = (end.head - current_elbow).length
    offset = target - start
    distance = offset.length
    if not abs(first - second) + 1e-6 < distance < first + second - 1e-6:
        raise ValueError(f"{arm.name}/{end_name}: unreachable without changing limb length")
    lift = 0.0
    if shoulder_assist:
        sign = 1 if end_name.endswith("_l") else -1
        # A high reach elevates the shoulder girdle before the elbow is solved.
        # The clavicle stays the same length and the wrist target stays fixed.
        clavicle = upper.parent
        chest_up = (arm.pose.bones["neck_01"].head - arm.pose.bones["spine_02"].head).normalized()
        elevation = offset.normalized().dot(chest_up)
        lift = min(1.0, max(0.0, (elevation - 0.12) / 0.8))
        if lift > 0:
            old_clavicle = clavicle.matrix.copy()
            shoulder_direction = (start - clavicle.head).normalized()
            raised = shoulder_direction + lift * lift * (3 - 2 * lift) * (
                .52 * chest_up + .13 * offset.normalized()
            )
            turn = shoulder_direction.rotation_difference(raised)
            external_roll = Quaternion(raised.normalized(), math.radians(-35 * lift * sign))
            matrix = (external_roll @ turn @ clavicle.matrix.to_quaternion()).to_matrix().to_4x4()
            matrix.translation = clavicle.head
            clavicle.matrix = matrix
            bpy.context.view_layer.update()
            shifted_start = upper.head.copy()
            shifted_distance = (target - shifted_start).length
            if abs(first - second) + 1e-6 < shifted_distance < first + second - 1e-6:
                start = shifted_start
                offset = target - start
                distance = shifted_distance
                current_elbow = lower.head.copy()
            else:
                clavicle.matrix = old_clavicle
                lift = 0.0
                bpy.context.view_layer.update()
    axis = offset / distance
    pole = (inverse @ Vector(pole_world)) if pole_world is not None else current_elbow
    perpendicular = pole - start - axis * (pole - start).dot(axis)
    if perpendicular.length < 1e-6:
        raise ValueError(f"{arm.name}/{end_name}: supply a pole off the reach axis")
    along = (first * first - second * second + distance * distance) / (2 * distance)
    elbow = start + axis * along + perpendicular.normalized() * (first * first - along * along) ** .5

    def aim(bone, child, point):
        current = child.head - bone.head
        turn = current.rotation_difference(point - bone.head)
        matrix = (turn @ bone.matrix.to_quaternion()).to_matrix().to_4x4()
        matrix.translation = bone.head
        bone.matrix = matrix
        bpy.context.view_layer.update()

    aim(upper, lower, elbow)
    if lift > 0:
        # Rotate the upper arm outward while keeping the elbow point fixed.
        external_roll = Quaternion((elbow - start).normalized(), math.radians(-35 * lift * sign))
        matrix = (external_roll @ upper.matrix.to_quaternion()).to_matrix().to_4x4()
        matrix.translation = upper.head
        upper.matrix = matrix
        bpy.context.view_layer.update()
    aim(lower, end, target)
    if rotation_world is not None:
        orientation = (world.to_quaternion().inverted() @ rotation_world).to_matrix().to_4x4()
        orientation.translation = end.head
        end.matrix = orientation
        bpy.context.view_layer.update()
    return (world @ end.head - Vector(target_world)).length


def audit(arm, body):
    """Measure skinning and visible deformation separately from bone scale."""
    edges = topology(body.data)
    lengths = lambda co: np.linalg.norm(co[edges[:, 0]] - co[edges[:, 1]], axis=1)
    base = lengths(vertices(body.data))
    evaluated = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
    if len(evaluated.data.vertices) != len(body.data.vertices):
        raise ValueError(f"{arm.name}: audit requires unchanged body topology")
    changed = lengths(vertices(evaluated.data))
    significant = base > 0.012
    ratios = changed[significant] / base[significant]
    groups = {group.index for group in body.vertex_groups if group.name in arm.data.bones}
    sums = [sum(g.weight for g in v.groups if g.group in groups) for v in body.data.vertices]
    worst = int(np.argmax(ratios))
    return {
        "vertices": len(body.data.vertices),
        "polygons": len(body.data.polygons),
        "unweighted": sum(value < 1e-5 for value in sums),
        "unnormalized": sum(abs(value - 1) > .01 for value in sums),
        "scaled_bones": sum(max(abs(s - 1) for s in b.scale) > 1e-4 for b in arm.pose.bones),
        "edge_p99": round(float(np.percentile(ratios, 99)), 3),
        "edge_max": round(float(ratios[worst]), 3),
        "worst_edge": edges[significant][worst].tolist(),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, help="standalone cast or cast library .blend")
    parser.add_argument("--output", type=Path, help="save the converted file at a different path")
    parser.add_argument("--clip", type=Path, help="app-viewer .input.npz to bake onto the cast")
    parser.add_argument("--seconds", type=float, help="map the clip's normalized sample times to this duration")
    parser.add_argument("--armature", action="append", default=[], help="only process the named armature")
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:])
    if args.seconds is not None and (not args.clip or not math.isfinite(args.seconds) or args.seconds <= 0):
        parser.error("--seconds needs a clip and a finite positive duration")
    if args.output and args.output.resolve() == args.input.resolve():
        parser.error("write and inspect a separate converted asset")
    bpy.ops.wm.open_mainfile(filepath=str(args.input.resolve()))
    scene = bpy.context.scene
    arms = [obj for obj in scene.objects if obj.type == "ARMATURE" and (
        obj.name in args.armature or not args.armature
    )]
    if not arms:
        parser.error("no matching cast armatures")
    rig = CastRig()
    for arm in arms:
        body = body_for(arm)
        before = {b.name: b.head_local.copy() for b in arm.data.bones}
        drift = rig.bind(arm, body)
        largest = max((b.head_local - before[b.name]).length for b in arm.data.bones)
        print(json.dumps({"character": arm.name, "bind_change_mm": round(largest * 1000, 2),
                          "bind_residual_mm": round(drift * 1000, 3), **audit(arm, body)}))
    issues = []
    if args.clip:
        names = list(rig.motion_source["rest"])
        with np.load(args.clip, allow_pickle=False) as clip:
            palettes = clip["palettes"]
            times = clip.get("acts") if args.seconds is not None else None
            if "bone_names" in clip:
                names = [name.decode() if isinstance(name, bytes) else str(name) for name in clip["bone_names"]]
        if not len(palettes):
            parser.error("clip contains no frames")
        scene.render.fps = 30
        scene.render.fps_base = 1
        if times is not None:
            if times.shape != (len(palettes),) or not np.isfinite(times).all() or np.any(np.diff(times) <= 0):
                parser.error("clip sample times must be finite and strictly increasing")
            frames = 1 + times * (30 * args.seconds)
        elif args.seconds is not None:
            parser.error("clip has no normalized sample times")
        else:
            frames = range(1, len(palettes) + 1)
        scene.frame_start, scene.frame_end = 1, math.ceil(frames[-1])
        for arm in arms:
            arm.animation_data_clear()
            for frame, palette in zip(frames, palettes):
                rig.apply_palette(arm, names, palette, frame)
                bpy.context.view_layer.update()
                result = audit(arm, body_for(arm))
                if result["edge_max"] > 4 or result["edge_p99"] > 2 or result["scaled_bones"] or result["unweighted"]:
                    issue = {"warning": "inspect deformation", "character": arm.name,
                             "frame": float(frame), **result}
                    issues.append(issue)
                    print(json.dumps(issue))
        scene.frame_set(1)
    if issues:
        raise RuntimeError(f"{len(issues)} deformation findings. Inspect the reported frames before saving.")
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        bpy.context.preferences.filepaths.save_version = 0
        bpy.ops.wm.save_as_mainfile(filepath=str(args.output.resolve()), compress=True)


if __name__ == "__main__":
    main()
