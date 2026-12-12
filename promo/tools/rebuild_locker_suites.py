"""Rebuild both gym locker suites (gym_locker_suites) and their detail packages in the open gym scene.

Run headless:
    Blender -b promo/scenes/scene_gym.blend --python promo/tools/rebuild_locker_suites.py [-- --save]
Without --save no blend is written. The current gym stores its two public restrooms
outside the locker rooms. Regenerate its shared fittings in place, keeping the walls,
pivots, materials, lights, EP03 props and their transforms.
For legacy files without the new fittings, the original construction pass restores what detail_gym_lockers / detail_gym_wet tagged
(`detail_pkg`), deletes every object under the "Gym Locker Suites" collection tree (keeping the collections),
purges the data those objects used, rebuilds the suites under the same parent collection, then re-runs
detail_gym_lockers.apply() and detail_gym_wet.apply(). No other collection is touched.
"""
import importlib
import os
import sys

import bpy

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

ROOT_COLL = "Gym Locker Suites"


def _parent_of(name):
    for c in bpy.data.collections:
        if name in c.children:
            return c
    return bpy.context.scene.collection if name in bpy.context.scene.collection.children else None


def _clear_suites(root):
    datas = []
    for ob in list(root.all_objects):
        if ob.data is not None:
            datas.append(ob.data)
        bpy.data.objects.remove(ob, do_unlink=True)
    pools = {bpy.types.Mesh: bpy.data.meshes, bpy.types.Curve: bpy.data.curves,
             bpy.types.Light: bpy.data.lights, bpy.types.LightProbe: bpy.data.lightprobes}
    for d in {id(d): d for d in datas}.values():
        try:
            if d.users:
                continue
        except ReferenceError:
            continue
        for t, pool in pools.items():
            if isinstance(d, t):
                pool.remove(d)
                break


def _refresh_fittings(objects):
    """Replace the CAD geometry once per shared mesh. Leave instance bindings intact."""
    from collections import defaultdict
    from pathlib import Path
    import runpy
    import tempfile

    targets = {o.data.name: o.data for o in objects}
    source = Path(HERE) / "gym_suite_fittings.py"
    work = source.parents[2] / "work"
    work.mkdir(exist_ok=True)
    batches = defaultdict(lambda: ([], []))
    with tempfile.TemporaryDirectory(dir=work, prefix="suite_") as folder:
        path = Path(folder)
        items = runpy.run_path(str(source), init_globals={"P": path})["items"]
        for group in dict.fromkeys(g for g, _, _ in items.values()):
            names = [key for key, (g, _, _) in items.items() if g == group]
            if any(key in bpy.data.objects for key in names):
                raise RuntimeError("Forma object name collision in " + group)
            bpy.ops.import_scene.gltf(filepath=str(path / (group + ".glb")))
            for key in names:
                obj = bpy.data.objects[key]
                vertices, faces = batches["Kit " + group + " " + items[key][2]]
                offset = len(vertices)
                vertices.extend(obj.matrix_world @ v.co for v in obj.data.vertices)
                faces.extend(tuple(i + offset for i in f.vertices) for f in obj.data.polygons)
                mesh = obj.data
                bpy.data.objects.remove(obj, do_unlink=True)
                if not mesh.users:
                    bpy.data.meshes.remove(mesh)
    if targets.keys() != batches.keys():
        raise RuntimeError("Room fittings do not match this floor plan")
    for key, (vertices, faces) in batches.items():
        mesh = targets[key]
        mesh.clear_geometry()
        mesh.from_pydata(vertices, [], faces)
        mesh.update()
    bpy.context.view_layer.update()
    return {"meshes": len(targets), "instances": len(objects)}


def rebuild() -> dict:
    fitted = [o for o in bpy.context.scene.objects
              if o.type == "MESH" and o.get("assembly") and o.data.name.startswith("Kit ")]
    if fitted:
        return _refresh_fittings(fitted)

    import detail_gym_lockers as DL
    import detail_gym_wet as DW
    import gym_locker_suites as G
    for m in (G, DL, DW):
        importlib.reload(m)
    DL.restore()
    DW.restore_existing()
    root = bpy.data.collections.get(ROOT_COLL)
    if root is not None:
        parent = _parent_of(ROOT_COLL)
        _clear_suites(root)
    else:
        parent = bpy.data.collections.get("Reel gym fixtures") or bpy.context.scene.collection
    G.build_locker_suites(parent)
    out = {"lockers": DL.apply(), "wet": DW.apply()}
    for k in ("lockers", "wet"):
        out[k] = {kk: out[k].get(kk) for kk in ("objects_added", "triangles_added", "lockers")}
    out["suite_objects"] = len(bpy.data.collections[ROOT_COLL].all_objects)
    out["locker_floor_m2"] = round(G.WIDTH * abs(G.Y_LBACK + G.WALL_T / 2 - G.Y_FRONT), 2)
    return out


if __name__ == "__main__":
    print("REBUILD_LOCKER_SUITES", rebuild())
    if "--save" in sys.argv:
        bpy.context.preferences.filepaths.save_version = 0
        bpy.ops.wm.save_mainfile()
        print("REBUILD_LOCKER_SUITES saved", bpy.data.filepath)
