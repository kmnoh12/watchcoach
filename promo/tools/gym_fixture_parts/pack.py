"""Compile the reviewed Forma GLBs in an empty background Blender, never in the set."""
import bpy,bmesh,sys
from pathlib import Path
here=Path(__file__).resolve().parent
# Usage: blender -b --factory-startup -P pack.py -- <reviewed GLB folder>
if not bpy.app.background or bpy.data.filepath:
    raise RuntimeError("Use a fresh background Blender process without a scene.")
folder=Path(sys.argv[sys.argv.index('--')+1]).resolve() if '--' in sys.argv else here
bpy.ops.wm.read_factory_settings(use_empty=True)
for key in ('shell','well','fork','tray','spout','bin','deck','grip','mount','frame','hanger','spot'):
    bpy.ops.import_scene.gltf(filepath=str(folder/(key+'.glb')),merge_vertices=True)
    for ob in list(bpy.context.selected_objects):
        assert ob.type=='MESH' and ob.matrix_world.is_identity
        part=ob.name.split('.')[0]
        me=ob.data
        me.name=ob.name='Fit.'+key+'.'+part
        me.materials.clear()
        bm=bmesh.new()
        bm.from_mesh(me)
        bmesh.ops.remove_doubles(bm,verts=list(bm.verts),dist=.000002)
        bmesh.ops.recalc_face_normals(bm,faces=list(bm.faces))
        for e in bm.edges:e.smooth=e.calc_face_angle(3.14)<.66
        for f in bm.faces:f.smooth=True
        bm.to_mesh(me)
        bm.free()
        print(me.name,list(ob.dimensions))
        ob.select_set(False)
bpy.context.preferences.filepaths.save_version=0
bpy.ops.wm.save_as_mainfile(filepath=str(here/'fittings.blend'),compress=True)