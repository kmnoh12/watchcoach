"""Workbench preview. blender -b <scene> -P render_ep04_workbench.py -- <outdir> [f1,f2,...]"""
import sys
import bpy

out, *frames = sys.argv[sys.argv.index("--") + 1:]
s = bpy.context.scene
s.render.engine = "BLENDER_WORKBENCH"
s.display.shading.light = "STUDIO"
s.display.shading.color_type = "TEXTURE"
s.display.shading.show_shadows = False
s.display.shading.show_cavity = True
s.view_settings.view_transform = "Standard"
s.render.resolution_x, s.render.resolution_y = 540, 960
s.render.image_settings.file_format = "PNG"
for m in bpy.data.materials:
    if m.node_tree:
        n = next((n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if n and not n.inputs["Base Color"].is_linked:
            m.diffuse_color = n.inputs["Base Color"].default_value
cams = sorted((m.frame, m.camera) for m in s.timeline_markers if m.camera)
import json
from bpy_extras.object_utils import world_to_camera_view
heads = {}
wanted = [int(x) for x in frames[0].split(",")] if frames else range(s.frame_start, s.frame_end + 1)
for f in wanted:
    s.frame_set(f)
    s.camera = [c for start, c in cams if start <= f][-1]
    if 442 <= f < 472:
        continue  # black title card, drawn in post
    if f >= 562:
        pt = bpy.data.objects["EP04_Trainer"]
        uv = world_to_camera_view(s, s.camera, pt.matrix_world @ pt.pose.bones["head"].tail)
        heads[f] = (uv.x, 1 - uv.y)
    s.render.filepath = f"{out}/f{f:04d}.png"
    bpy.ops.render.render(write_still=True)
if heads:
    with open(f"{out}/heads.json", "w") as fh:
        json.dump(heads, fh)
