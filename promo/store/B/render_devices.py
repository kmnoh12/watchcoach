"""Blender 5.2, factory startup. Append only the product, never save a blend."""
from pathlib import Path
import sys
import bpy
from mathutils import Vector

ROOT = Path(__file__).resolve().parents[3]
OUT = ROOT / "promo/store/B/art"
scene = bpy.context.scene
for obj in list(scene.objects):
    bpy.data.objects.remove(obj, do_unlink=True)


def phone():
    with bpy.data.libraries.load(str(ROOT / "promo/models/galaxy_s25_ultra.blend")) as (_, dest):
        dest.collections = ["Galaxy_S25_Ultra"]
    group = dest.collections[0]
    scene.collection.children.link(group)
    for obj in group.all_objects:
        if "Logo" in obj.name:
            obj.hide_render = True
    return group.all_objects["S25U_Display_Screen"]


def studio(screen, eye, up, width, height, span, name):
    # The black insert is replaced at publication resolution, outside color management.
    mat = bpy.data.materials.new("Display matte")
    tree = mat.node_tree
    tree.nodes.clear()
    em = tree.nodes.new("ShaderNodeEmission")
    em.inputs["Color"].default_value = (0, 0, 0, 1)
    tree.links.new(em.outputs[0], tree.nodes.new("ShaderNodeOutputMaterial").inputs[0])
    screen.data.materials.clear()
    screen.data.materials.append(mat)
    render = scene.render
    render.engine = "CYCLES"
    scene.cycles.samples = 12
    scene.cycles.max_bounces = 4
    scene.cycles.use_denoising = True
    render.film_transparent = True
    render.resolution_x, render.resolution_y = width, height
    render.resolution_percentage = 100
    render.image_settings.file_format = "PNG"
    render.image_settings.color_mode = "RGBA"
    scene.view_settings.view_transform = "AgX"
    scene.view_settings.look = "AgX - Medium High Contrast"
    scene.world.color = (0.26, 0.32, 0.39)
    cam = bpy.data.objects.new("Ortho", bpy.data.cameras.new("Ortho"))
    scene.collection.objects.link(cam)
    cam.data.type = "ORTHO"
    cam.data.ortho_scale = span
    cam.location = eye
    cam.rotation_euler = (-Vector(eye)).to_track_quat("-Z", up).to_euler()
    if name.startswith("watch"):
        from math import atan
        cam.rotation_euler = (0, atan(eye[0] / eye[2]), 0)
        scene.view_settings.exposure = -2.6
    scene.camera = cam
    bpy.context.view_layer.update()
    softboxes = [
        (-1, .75, .75, 48, .38, 1.6, (1,.98,.91)),
        (.95, .2, .22, 32, .16, 1.5, (.73,.88,1)),
        (.2, 1, -.32, 36, 1.65, .5, (.9,.97,1)),
        (-.4, -.95, .35, 14, .92, .25, (.5,.76,.92)),
    ]
    if name == "watch_b":
        scene.world.color = (.025, .033, .04)
        softboxes = [
            (-1, .6, .33, 42, .19, 1.8, (.76, .90, 1)),
            (1, .1, .12, 24, .115, 1.1, (.8, .90, 1)),
            (0, 1, -.15, 25, 1.7, .38, (.95, 1, 1)),
            (.15, -1, -.35, 18, 1.05, .25, (.65, .83, 1)),
            (-.5, .7, 1, 6, .9, 1.6, (1, 1, 1)),
        ]
    if name in ("watch_a", "watch_b"):
        # The stock aluminium has a coarse procedural pattern at poster scale.
        # Use a satin finish and control the strap's broad specular highlight.
        dark = name == "watch_b"
        for mat in bpy.data.materials:
            if not mat.node_tree:
                continue
            tree = mat.node_tree
            for node in tree.nodes:
                if node.type != "BSDF_PRINCIPLED":
                    continue
                if mat.name.startswith("GW8_Strap"):
                    color = (.0028, .004, .006, 1) if dark else (.055, .077, .083, 1)
                    node.inputs["Base Color"].default_value = color
                    node.inputs["Specular IOR Level"].default_value = .045 if dark else .29
                if mat.name.startswith("GW8_ArmorAluminum"):
                    for slot in ("Base Color", "Normal", "Roughness"):
                        for link in list(node.inputs[slot].links):
                            tree.links.remove(link)
                    node.inputs["Base Color"].default_value = (.12, .14, .16, 1) if dark else (.33, .37, .39, 1)
                    node.inputs["Roughness"].default_value = .31
    for x, y, z, power, w, h, color in softboxes:
        data = bpy.data.lights.new("Softbox", "AREA")
        light = bpy.data.objects.new(data.name, data)
        scene.collection.objects.link(light)
        light.location = cam.rotation_euler.to_matrix() @ Vector((x,y,z)) * span * 2
        light.rotation_euler = (-light.location).to_track_quat("-Z", "Y").to_euler()
        data.shape = "RECTANGLE"
        data.size, data.size_y = w*span*2, h*span*2
        data.energy, data.color = power * (span/.17)**2, color
    bpy.context.view_layer.update()
    objects = [o for o in scene.objects if o.type == "MESH" and not o.hide_render]
    print(name, len(objects), sum(len(o.data.loop_triangles) for o in objects),
          len({m for o in objects for m in o.data.materials}), list(screen.dimensions))
    render.filepath = str(OUT / (name+".png"))
    bpy.ops.render.render(write_still=True)


if sys.argv[-1] == "phone":
    studio(phone(), (0,-.5,0), "Y", 1100, 2200, .17, "phone")
elif sys.argv[-2] in ("watch", "watch_a", "watch_b"):
    with bpy.data.libraries.load(str(Path(sys.argv[-1]).resolve())) as (_, dest):
        dest.collections = ["Watch8_Fixed"]
    group = dest.collections[0]
    scene.collection.children.link(group)
    name = sys.argv[-2]
    yaw = {"watch": .27, "watch_a": .085, "watch_b": 0}[name]
    studio(group.all_objects["Aqua_Watch_Display.001"], (yaw*.5, 0, .5), "Y", 1900, 1900, .076, name)
