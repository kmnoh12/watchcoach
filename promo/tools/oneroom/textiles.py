# Fabric only. EP03 still removes the complete duvet by its original name.
import bpy as b, math, numpy as np
from pathlib import Path
from math import pi, sin, cos, exp, sqrt
from mathutils import Vector
s = b.context.scene
O = b.data.objects
M = b.data.materials
col = O['Rumpled indigo duvet'].users_collection[0]
fin = lambda n: M['Studio • ' + n]

def cloth(n,nu,nv,point,mat,t):
    m = b.data.meshes.new(n)
    m.from_pydata([point(i / nu, j / nv) for j in range(nv + 1) for i in range(nu + 1)], [], [(q, q + 1, q + nu + 2, q + nu + 1) for j in range(nv) for i in range(nu) for q in [j * (nu + 1) + i]])
    m.update()
    o = O.new(n, m)
    col.objects.link(o)
    m.materials.append(fin(mat))
    for f in m.polygons:
        f.use_smooth = True
    d = o.modifiers.new('Stitched return', 'SOLIDIFY')
    d.thickness = t
    d.offset = 0
    return o

def towel(u,v):
    u = 2 * u - 1
    x = 1.32 + 0.114 * u + 0.004 * sin(8 * u + v * 5)
    edge = 0.208 - sqrt(0.178 ** 2 - (x - 1.32) ** 2)
    t = min(1, v / 0.542)
    y = 0.283 + (edge - 0.283) * t
    z = 0.448 + 0.008 * sin(10 * u + 4 * v) + 0.004 * cos(20 * u - 3 * v) + 0.006 * sin(6 * v + 2 * u)
    z = max(0.4375, z)
    if v>.542:
        a = (v - 0.542) / 0.458
        y = edge - 0.011 * sin(2.2 * a) + 0.004 * sin(10 * u + 4 * a) * a
        z = 0.445 + 0.007 * sin(10 * u + 2) - a * (0.187 + 0.018 * cos(5 * u) + 0.021 * u)
    return (x, y, z)
o = cloth('Laundry towel', 80, 102, towel, 'slate', 0.005)
o.data.materials.append(fin('percale'))
for f in o.data.polygons:
    if f.index // 80 in (92, 95):
        f.material_index = 1
for i,x in enumerate([-.36,-.21]):
    def slipper(u,v):
        a = pi * u
        return (x + 0.057 * cos(a), -2.219 + 0.116 * v + 0.009 * cos(a) * (-1 if i else 1), -0.047 + (0.055 + 0.018 * v) * sin(a) ** 0.83)
    o = cloth('Slipper strap ' + str(i), 48, 23, slipper, 'slate', 0.0045)
    o.data.materials.append(fin('rib'))
    for f in o.data.polygons:
        if f.index // 48 in (0, 1, 21, 22):
            f.material_index = 1
# A loose, low valley in the centre and a gravity-driven drop on the hanging
# end. Half-ellipse return keeps the loose hem from doubling back on itself.
o = O['Rumpled indigo duvet']
m = o.data
a = np.array([tuple(v.co) for v in m.vertices]).reshape(221, 185, 3)
for j in range(221):
    for i in range(185):
        x, y, z = a[j, i]
        u = i / 184
        v = j / 220
        g = lambda t: exp(-t * t)
        if j>=26:
            val = 0.19 + 0.61 * g((x - 0.99) / 0.32) * g((y - 1.1) / 0.51)
            z = z * (1 - val) + (0.517 + 0.002 * sin(28 * x + 13 * y)) * val if 0.438 < x < 1.467 else z
            z += 0.0035 * g((u - 0.015) / 0.004) + 0.002 * g((u - 0.977) / 0.005)
            a[j, i, 2] = z
for i in range(185):
    u = i / 184
    x0, y0, z0 = a[26, i]
    for j in range(26):
        t = (26 - j) / 26
        x, y, z = a[j, i]
        ease = t * t * (3 - 2 * t)
        depth = 0.112 + 0.053 * cos(8 * u + 0.6) + 0.02 * sin(17 * u) + 0.009 * sin(28 * u)
        v = math.sin(t * pi / 2)
        a[j, i, 0] = x0 + 0.011 * ease * sin(16 * u + 0.5) + 0.004 * sin(t * 3) * cos(24 * u)
        a[j, i, 1] = y0 - (y0 - 0.425 - 0.021 * sin(16 * u) - 0.012 * cos(31 * u)) * v
        a[j, i, 2] = z0 + (0.522 - z0) * ease - depth * t ** 1.64 + 0.009 * sin(31 * u + 4 * t) * sin(pi * t) + 0.004 * g((t - 0.925) / 0.035)
        if a[j, i, 1] > 0.52:
            a[j, i, 2] = max(a[j, i, 2], 0.517)
for k, p in enumerate(a.reshape(-1, 3)):
    m.vertices[k].co = p
m.update()
o.modifiers['Hem'].thickness = 0.011
# A narrow, slightly lighter sewn border and two fine stitch rows.
ed = fin('quilt').copy()
ed.name = 'Bound edge'
for e in ed.node_tree.nodes:
    if e.type=='VALTORGB':
        for it in e.color_ramp.elements:
            if it.color[0] != it.color[2]:
                it.color = (*(min(1, x * 1.24) for x in it.color[:3]), 1)
m.materials.append(ed)
for f in m.polygons:
    i, j = (f.index % 184, f.index // 184)
    if j in (0, 1, 5, 215, 218, 219) or i in (0, 1, 182, 183):
        f.material_index = 1
# Dress the slack of the lead over the front-left lip of the bedside shelf.
c = O['Charging lead'].data.splines[0]
pts = [(0.177, 2.19, 0.417), (0.155, 2.157, 0.406), (0.044, 2.145, 0.236), (-0.096, 2.226, 0.104), (-0.124, 2.412, 0.121), (-0.107, 2.53, 0.247)]
for a, p in zip(c.bezier_points, pts):
    a.co = p
    a.handle_left_type = a.handle_right_type = 'AUTO'
b.context.view_layer.update()
# Preserve existing EP03 transform contract for the loose lower handle.
