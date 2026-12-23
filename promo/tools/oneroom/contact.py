import bpy as b, math
from pathlib import Path
from mathutils import Vector
from mathutils.bvhtree import BVHTree
s = b.context.scene
O = b.data.objects
for i,n in enumerate(['Slipper sole','Slipper sole.001']):
    for o in [O[n],O['Slipper strap '+str(i)]]:
        o.location.x += 0.162 + 0.007 * i
        o.location.y -= 0.043 * i
# Bring the compressed middle of the duvet down to the quilted surface.
o = O['Rumpled indigo duvet']
p = O['Cotton comfort pad']
b.context.view_layer.update()
dg = b.context.evaluated_depsgraph_get()

def data(o):
    e = o.evaluated_get(dg)
    m = e.to_mesh()
    v = [e.matrix_world @ pt.co for pt in m.vertices]
    f = [tuple(t.vertices) for t in m.polygons]
    e.to_mesh_clear()
    return (v, f)
v, f = data(p)
t = BVHTree.FromPolygons(v, f)

def gap():
    pts, polys = data(o)
    return min(((q.z - pt.z, q.x, q.y) for q in pts if 0.5 < q.x < 1.41 and 0.65 < q.y < 1.96 for pt in [t.ray_cast(Vector((q.x, q.y, 1)), Vector((0, 0, -1)))[0]] if pt))
g = gap()
print('gap', g)
if g[0]>.0002:
    for v in o.data.vertices:
        x, y, z = v.co
        a = min(1, max(0, min((x - 0.41) / 0.09, (1.5 - x) / 0.09, (y - 0.53) / 0.12, (2.05 - y) / 0.09)))
        v.co.z -= (g[0] - 0.0001) * a * a * (3 - 2 * a)
    o.data.update()
    b.context.view_layer.update()
    print('contact', gap())
