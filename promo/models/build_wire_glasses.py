"""Build the WireGlasses collection and optionally render it on Extra_red.

Run with Blender 5.2 and Forma 3D on PATH:
    blender -b --factory-startup --python-exit-code 1 -P build_wire_glasses.py -- --preview
The asset is in metres, faces -Y, and pivots on the bridge center.
"""
import argparse
import shutil
import subprocess
import sys
from math import cos, radians, sin, tau
from pathlib import Path
from tempfile import TemporaryDirectory

import bmesh
import bpy
from mathutils import Matrix, Vector
from mathutils.bvhtree import BVHTree


MODELS = Path(__file__).resolve().parent
PROMO = MODELS.parent
ASSET = MODELS / "wire_glasses.blend"
PREVIEW = PROMO.parent / "work" / "wire_glasses_preview"
CAST = PROMO / "cast" / "cast_library.blend"
BRIDGE = Vector((0, -0.202, 1.663))  # Extra_red rig space, rest pose
FRAME_WIDTH_SCALE = 1.095  # clear the temples of the reels head
EYE_Z = 1.646  # Design landmark for a faceless character
RIM_RADIUS = 0.0013
RIM_STEPS = 36
WRAP = radians(24)
LENS_CENTER_X = 0.049
LENS_CENTER_Y = 0.0143


def forma_source():
    """Generate the rigid parts as one CAD assembly in metres."""
    def value(item):
        if isinstance(item, (tuple, list)):
            return "[" + ",".join(value(x) for x in item) + "]"
        return f"{item:.7f}"

    def oval(index, radius_x, radius_z):
        angle = tau * index / RIM_STEPS
        height = sin(angle)
        # A slightly broad upper half and soft, round lower corners.
        return (
            radius_x * cos(angle) * (1 + 0.10 * height),
            radius_z * (height * (1.05 - 0.10 * max(0, height))),
        )

    def rim_point(index, side):
        u, z = oval(index, 0.0355, 0.0295)
        return (
            side * (LENS_CENTER_X + u * cos(WRAP)),
            LENS_CENTER_Y + u * sin(WRAP),
            EYE_Z - BRIDGE.z + z,
        )

    def sweep(path, radius, closed=False, taper=1.0):
        profile = [
            (radius * cos(tau * i / 10), radius * sin(tau * i / 10))
            for i in range(10)
        ]
        return (
            f"sweep({value(profile)},{path},scale_end={taper},"
            f"closed={str(closed).lower()}) | smooth(65)"
        )

    lines = []
    bridge_seats = [rim_point(15, side) for side in (-1, 1)]
    bridge_path = [bridge_seats[0], (-0.010, -0.0002, -0.001), (0, 0, 0),
                   (0.010, -0.0002, -0.001), bridge_seats[1]]
    lines.append(f"Bridge = {sweep(value(bridge_path), 0.00115)}")
    lens_outline = [oval(i, 0.0349, 0.0289) for i in range(RIM_STEPS)]
    pad_profile = value([(max(0, 0.005 * cos(radians(a))), 0.005 * sin(radians(a)))
                         for a in range(-90, 91, 30)])
    for side, label in ((-1, "L"), (1, "R")):
        def reflect(points):
            return value([(side * x, y, z) for x, y, z in points])

        rim_path = value([rim_point(i, side) for i in range(RIM_STEPS)])
        lines.append(f"Rim_{label} = {sweep(rim_path, RIM_RADIUS, closed=True)}")
        # Rotate the extruded optical planes about Z after standing them up around X.
        lens_sketch = lens_outline if side == 1 else [(-u, z) for u, z in reversed(lens_outline)]
        lines.append(
            f"Lens_{label} = extrude2d({value(lens_sketch)},-0.00065,0.00065)"
            f" | rot(90,0,0) | rot(0,0,{side * 24})"
            f" | move({side * LENS_CENTER_X},{LENS_CENTER_Y},{EYE_Z - BRIDGE.z})"
        )

        hinge_start = rim_point(2, side)
        hinge_joint = (0.0852, 0.045, 0.000)
        hinge_path = value([hinge_start, (side * 0.084, 0.034, -0.002),
                            (side * hinge_joint[0], *hinge_joint[1:])])
        lines.append(f"Hinge_{label} = {sweep(hinge_path, 0.00185)}")
        # The arm follows the faceted temple, then bends in and down behind it.
        arm = [hinge_joint, (0.086, 0.058, 0.001), (0.0855, 0.083, 0.001),
               (0.0853, 0.103, 0.000), (0.0840, 0.111, -0.002),
               (0.0806, 0.119, -0.006), (0.0768, 0.128, -0.013),
               (0.0725, 0.136, -0.022), (0.069, 0.143, -0.032),
               (0.0642, 0.149, -0.042)]
        lines.append(f"Temple_{label} = {sweep(reflect(arm), 0.00165, taper=0.78)}")

        pad = (0.0194, 0.00875, -0.018)
        mount_start = rim_point(19, side)
        mount = value([mount_start, (side * 0.019, 0.005, -0.020),
                       (side * pad[0], pad[1] - 0.001, pad[2])])
        lines.append(f"PadArm_{label} = {sweep(mount, 0.00083)}")
        lines.append(
            f"Pad_{label} = revolve({pad_profile},segs=12) | scale(0.58,0.43,1)"
            f" | rot(0,{side * 24},{-side * 28})"
            f" | move({side * pad[0]},{pad[1]},{pad[2]}) | smooth(60)"
        )
    return "\n".join(lines) + "\n"


def material(name, color, metallic, roughness):
    mat = bpy.data.materials.new(name)
    mat.diffuse_color = (*color, 1)
    shader = next(node for node in mat.node_tree.nodes if node.type == "BSDF_PRINCIPLED")
    shader.inputs["Base Color"].default_value = (*color, 1)
    shader.inputs["Metallic"].default_value = metallic
    shader.inputs["Roughness"].default_value = roughness
    return mat, shader


def build(forma, cad_preview):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    scene.unit_settings.system = "METRIC"
    with TemporaryDirectory(prefix="watchcoach-wire-glasses-") as directory:
        source = Path(directory) / "wire_glasses.forma"
        glb = source.with_suffix(".glb")
        source.write_text(forma_source(), encoding="utf-8")
        command = [forma, "eval", "--scene", "--strict", "--critique", "--out", str(glb)]
        if cad_preview:
            command += ["--render", str(cad_preview), "--view", "quad", "--size", "700"]
        subprocess.run([*command, str(source)], check=True)
        bpy.ops.import_scene.gltf(filepath=str(glb), merge_vertices=True)

    parts = [obj for obj in scene.objects if obj.type == "MESH"]
    parts_by_name = {obj.name.split(".")[0]: obj for obj in parts}
    expected = {"Bridge"} | {f"{part}_{side}" for part in
                              ("Rim", "Hinge", "Temple", "PadArm", "Pad", "Lens")
                              for side in ("L", "R")}
    if parts_by_name.keys() != expected or len(parts) != len(expected):
        raise RuntimeError(f"Unexpected CAD parts: {list(parts_by_name)}")

    collection = bpy.data.collections.new("WireGlasses")
    scene.collection.children.link(collection)
    lenses = bpy.data.collections.new("WireGlasses_Lenses")
    collection.children.link(lenses)
    root = bpy.data.objects.new("WireGlasses", None)
    collection.objects.link(root)
    root.empty_display_type = "PLAIN_AXES"
    root.empty_display_size = 0.012
    root["axis"] = "-Y front, +Z up; collection origin is bridge center"
    root["Extra_red_bridge_rig_space_m"] = list(BRIDGE)
    root["Extra_red_eye_height_m"] = EYE_Z
    root.scale.x = FRAME_WIDTH_SCALE

    silver, _ = material("WireGlass • Satin silver", (0.53, 0.57, 0.62), 0.88, 0.24)
    pads, shader = material("WireGlass • Clear smoke silicone", (0.34, 0.31, 0.30), 0, 0.30)
    shader.inputs["Transmission Weight"].default_value = 0.34
    glass, shader = material("WireGlass • Optical glass", (0.96, 0.985, 1.0), 0, 0.10)
    shader.inputs["IOR"].default_value = 1.46
    shader.inputs["Transmission Weight"].default_value = 1
    nodes = glass.node_tree.nodes
    output = next(node for node in nodes if node.type == "OUTPUT_MATERIAL")
    mix = nodes.new("ShaderNodeMixShader")
    mix.label = "Glass visibility (0 = off)"
    mix.inputs[0].default_value = 0.18
    glass.node_tree.links.new(nodes.new("ShaderNodeBsdfTransparent").outputs[0], mix.inputs[1])
    glass.node_tree.links.new(shader.outputs[0], mix.inputs[2])
    glass.node_tree.links.new(mix.outputs[0], output.inputs["Surface"])

    import_collections = {col for part in parts for col in part.users_collection}
    bpy.context.view_layer.update()
    for name, part in parts_by_name.items():
        # Bake the glTF axis conversion and weld the shading splits back into solid meshes.
        if part.data.users > 1:
            part.data = part.data.copy()
        part.data.transform(part.matrix_world)
        part.parent = root
        part.matrix_parent_inverse = Matrix.Identity(4)
        part.matrix_basis = Matrix.Identity(4)
        bm = bmesh.new()
        bm.from_mesh(part.data)
        bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=0.000001)
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
        bm.to_mesh(part.data)
        bm.free()
        part.name = name
        for previous in list(part.users_collection):
            previous.objects.unlink(part)
        is_lens = name.startswith("Lens_")
        (lenses if is_lens else collection).objects.link(part)
        part.data.materials.clear()
        part.data.materials.append(glass if is_lens else pads if name.startswith("Pad_") else silver)
    for obj in list(scene.objects):
        if obj != root and obj not in parts:
            bpy.data.objects.remove(obj, do_unlink=True)
    for previous in import_collections:
        if not previous.objects and not previous.children:
            bpy.data.collections.remove(previous)

    bpy.context.view_layer.update()
    for obj in bpy.context.selected_objects:
        obj.select_set(False)
    root.select_set(True)
    bpy.context.view_layer.objects.active = root
    for screen in bpy.data.screens:
        for area in screen.areas:
            if area.type == "VIEW_3D":
                region = area.spaces.active.region_3d
                region.view_rotation = Vector((-0.65, 1, -0.30)).to_track_quat("-Z", "Y")
                region.view_distance = 0.34
                region.view_location = Vector((0, 0.061, -0.018))
    bpy.data.orphans_purge(do_recursive=True)
    bpy.context.preferences.filepaths.save_version = 0
    bpy.ops.wm.save_as_mainfile(filepath=str(ASSET))
    verts = [obj.matrix_world @ v.co for obj in parts for v in obj.data.vertices]
    extents = [max(v[i] for v in verts) - min(v[i] for v in verts) for i in range(3)]
    print("Asset extents XYZ (mm):", [round(x * 1000, 2) for x in extents], flush=True)
    return root, parts


def fit_and_render(root, parts):
    scene = bpy.context.scene
    cast = bpy.data.collections.new("Extra_red fitting reference")
    scene.collection.children.link(cast)
    with bpy.data.libraries.load(str(CAST), link=False) as (_, data):
        # His body hides the skin under the clothes in renders, so load the clothes too.
        data.objects = ["Extra_red", "Extra_red_Body", "Extra_red_Shirt", "Extra_red_Pants", "Extra_red_Shoes"]
    rig, body = data.objects[:2]
    for obj in data.objects:
        cast.objects.link(obj)
        obj.hide_render = False
        obj.hide_viewport = False
        obj.hide_set(False)
    rig.animation_data_clear()
    rig.matrix_world = Matrix.Identity(4)
    for bone in rig.pose.bones:
        bone.matrix_basis = Matrix.Identity(4)
    rig.data.pose_position = "REST"
    bpy.context.view_layer.update()

    head = rig.data.bones["head"]
    bridge_in_rig = Matrix.Translation(BRIDGE) @ Matrix.Diagonal((FRAME_WIDTH_SCALE, 1, 1, 1))
    root.parent = rig
    root.parent_type = "BONE"
    root.parent_bone = head.name
    bpy.context.view_layer.update()
    root.matrix_world = rig.matrix_world @ bridge_in_rig
    bpy.context.view_layer.update()

    evaluated = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
    group = body.vertex_groups["head"].index
    vertices = [evaluated.matrix_world @ v.co for v in evaluated.data.vertices]
    head_vertices = [vertices[v.index] for v in evaluated.data.vertices
                     if any(w.group == group and w.weight > 0.5 for w in v.groups)]
    print("Head bounds XYZ (m):", [(min(v[i] for v in head_vertices),
                                    max(v[i] for v in head_vertices)) for i in range(3)])
    offset = BRIDGE - head.head_local
    print("Bridge offset from head joint XYZ, rig axes (mm):", [round(x * 1000, 2) for x in offset])
    print("Bridge offset in head-bone axes (mm):",
          [round(x * 1000, 2) for x in head.matrix_local.inverted() @ BRIDGE])
    surface = BVHTree.FromPolygons(vertices, [p.vertices[:] for p in evaluated.data.polygons])
    for obj in sorted(parts, key=lambda part: part.name):
        placed = [obj.matrix_world @ v.co for v in obj.data.vertices]
        solid = BVHTree.FromPolygons(placed, [p.vertices[:] for p in obj.data.polygons])
        depths = []
        for vertex in placed:
            nearest, normal, _, distance = surface.find_nearest(vertex)
            depths.append(distance if (vertex - nearest).dot(normal) >= 0 else -distance)
        print(f"Fit {obj.name}: min signed vertex clearance {min(depths) * 1000:.2f} mm,"
              f" surface intersections {len(surface.overlap(solid))}")

    world = bpy.data.worlds.new("Fitting studio")
    scene.world = world
    background = next(node for node in world.node_tree.nodes if node.type == "BACKGROUND")
    background.inputs["Color"].default_value = (0.045, 0.060, 0.086, 1)
    background.inputs["Strength"].default_value = 0.45

    target = Vector((0, -0.083, 1.592))
    for name, position, power, color, size, width in [
        ("Key softbox", (-0.39, -0.54, 2.12), 30, (1.0, 0.93, 0.86), 0.43, 0.30),
        ("Fill softbox", (0.44, -0.40, 1.83), 15, (0.80, 0.89, 1.0), 0.36, 0.55),
        ("Edge strip", (0.11, 0.34, 1.97), 31, (0.83, 0.91, 1.0), 0.22, 0.45),
    ]:
        light = bpy.data.lights.new(name, "AREA")
        light.energy, light.color, light.shape = power, color, "RECTANGLE"
        light.size, light.size_y = size, width
        obj = bpy.data.objects.new(name, light)
        scene.collection.objects.link(obj)
        obj.location = position
        obj.rotation_euler = (target - obj.location).to_track_quat("-Z", "Y").to_euler()

    scene.render.engine = "CYCLES"
    scene.cycles.samples = 32
    scene.cycles.use_denoising = True
    scene.render.resolution_x = 800
    scene.render.resolution_y = 880
    scene.render.resolution_percentage = 100
    scene.render.use_persistent_data = True
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGB"
    scene.view_settings.view_transform = "AgX"
    scene.view_settings.exposure = -0.65
    for name, angle in [("front", 0), ("three_quarter", 45), ("side", 90)]:
        camera = bpy.data.cameras.new(name)
        camera.type, camera.ortho_scale = "ORTHO", 0.36
        obj = bpy.data.objects.new(name, camera)
        scene.collection.objects.link(obj)
        bearing = radians(angle)
        obj.location = target + Vector((sin(bearing), -cos(bearing), 0))
        obj.rotation_euler = (target - obj.location).to_track_quat("-Z", "Y").to_euler()
    scene.camera = bpy.data.objects["front"]
    scene.render.filepath = "//front.png"
    bpy.ops.wm.save_as_mainfile(filepath=str(PREVIEW / "extra_red_fit.blend"))
    for name in ("front", "three_quarter", "side"):
        scene.camera = bpy.data.objects[name]
        scene.render.filepath = str(PREVIEW / f"{name}.png")
        bpy.ops.render.render(write_still=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--preview", action="store_true", help="Save and render the Extra_red fitting scene.")
    parser.add_argument("--cad-preview", type=Path, help="Write the Forma four-view PNG to this path.")
    parser.add_argument("--forma", default=shutil.which("forma-3d") or str(Path.home() / ".local/bin/forma-3d"))
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else [])
    root, parts = build(args.forma, args.cad_preview)
    if args.preview:
        PREVIEW.mkdir(parents=True, exist_ok=True)
        fit_and_render(root, parts)


if __name__ == "__main__":
    main()
