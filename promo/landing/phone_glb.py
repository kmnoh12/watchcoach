"""루틴 장면에서 도는 폰: S25 울트라 블렌더 모델을 재질별로 합쳐 web/run/phone.glb로 뽑는다.
저장소 맨 위에서: Blender -b --factory-startup --python promo/landing/phone_glb.py
"""
import bpy
from pathlib import Path
REPO = Path(__file__).resolve().parents[2]
bpy.ops.wm.read_factory_settings(use_empty=True)
with bpy.data.libraries.load(str(REPO / "promo/models/galaxy_s25_ultra.blend"), link=False) as (src, dst):
    dst.objects = [n for n in src.objects if n.startswith("S25U_") and "Logo" not in n]
def kind(m):
    if "Screen" in m: return "screen"
    if any(k in m for k in ("Bezel", "Lens", "Port_Dark", "Ring_Black")): return "black"
    return "paint" if "Back" in m or "Antenna" in m else "metal"
groups = {}
for o in [o for o in dst.objects if o.type == "MESH"]:
    world = o.matrix_basis.copy()
    o.parent = None; o.animation_data_clear()
    bpy.context.scene.collection.objects.link(o)
    o.matrix_world = world
    k = kind(o.data.materials[0].name)
    o.data.materials.clear(); o.data.materials.append(bpy.data.materials.get(k) or bpy.data.materials.new(k))
    groups.setdefault(k, []).append(o)
bpy.context.view_layer.update()
for k, objs in groups.items():
    bpy.ops.object.select_all(action="DESELECT")
    for o in objs: o.select_set(True)
    bpy.context.view_layer.objects.active = objs[0]
    bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)
    if len(objs) > 1: bpy.ops.object.join()
    objs[0].name = k
    print("PART", k, len(objs[0].data.polygons), [round(v * 1000, 1) for v in objs[0].dimensions])
bpy.ops.export_scene.gltf(filepath=str(REPO / "web/run/phone.glb"), export_format="GLB", export_yup=True, export_materials="EXPORT", export_animations=False)
