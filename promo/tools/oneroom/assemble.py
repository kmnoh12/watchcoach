import bpy as b, json, math, re, random
from math import sin, cos, pi, exp, sqrt
from mathutils import Vector
from pathlib import Path
s = b.context.scene
O = b.data.objects
M = b.data.materials

def base(o):
    return re.sub('\\.\\d+$', '', o.name)

def move(o, x=0, y=0, z=0):
    o.location += Vector((x, y, z))
for o in list(s.objects):
    n = base(o)
    if n == 'Swan neck mixer':
        move(o, z=0.002)
    if n == 'Ceramic induction':
        move(o, z=0.0005)
    if n == 'Recessed handle':
        move(o, y=-0.01)
    if n=='Tea towel over pull':
        for v in o.data.vertices:
            u = (v.co.y + 0.999) / 0.143
            t = (0.772 - v.co.z) / 0.24
            v.co.y = -0.999 + 0.126 * u
            v.co.z = 0.769 - 0.247 * max(0, t - 0.062)
            v.co.x = -0.948 + 0.026 * min(1, t / 0.061) + (0.009 * math.sin(5 * pi * u + t) + 0.005) * min(1, t * 3)
        continue
    if n == 'Canvas sneaker':
        move(o, y=0.272)
    if n == 'Peephole':
        move(o, y=-0.156)
    if n == 'Bath handle':
        move(o, x=0.094)
    if n == 'Sink drain':
        move(o, z=-0.116)
    if n == 'Grocery list' or n in ('장보기', '우유  달걀'):
        move(o, x=-0.0045, z=0.086)
    if n == 'Fridge magnet':
        move(o, x=0.003, z=0.053 if o.name.endswith('1') else 0.009)
    if n in ('Power efficiency sticker', 'Grade bars', '에너지'):
        move(o, x=-0.003)
    if n == 'Dish soap' or n == 'Soap pump':
        move(o, y=0.017, z=-0.0015)
    if n == 'Tea towel over pull':
        continue
    if n in ('Induction coil',):
        move(o, z=-0.0023)
    if n in ('Saucepan body', 'Pan lid rim', 'Enamel lid', 'Lid knob', 'Pan handle'):
        move(o, z=-0.003)
    if n == 'Drainboard feet':
        move(o, z=0.004)
    if n == 'Stoneware plate':
        move(o, y=0.021, z=0.013)
    if n == 'Phone':
        move(o, y=0.041, z=-0.001)
    if n=='Draped jersey':
        i = int(o.name[-1]) if o.name[-1].isdigit() else 0
        for p in o.data.vertices:
            x, y, z = p.co
            w = max(0, min(1, (1.455 - z) / 0.5))
            p.co.z -= w * ([0.26, 0.052, 0.178, 0.09, 0.32][i] + 0.021 * sin(19 * x + 1.8 * i))
            p.co.y += 0.007 * w * sin(36 * x + i * 4 + 6 * z)
            p.co.x += w * (0.023 * sin(i * 2) + 0.009 * sin(6 * z + i))
    if n == 'Task lamp foot' or n == 'Power bar':
        move(o, z=-0.0005)
    if n in ('Woven runner', 'Rug fringe', 'Tufted stripe'):
        move(o, x=-0.05, y=-0.076)
    if n in ('Draped jersey', 'Ribbed collar', 'Hanger hook', 'Hanger shoulders', 'Clothes rail', 'Rack Foot', 'Rail Post'):
        move(o, x=0.013, y=-0.057)
    if n == 'Gathered cotton curtain' and o.name.endswith('1'):
        move(o, x=-0.195)
    if n == 'Gloss ceramic tile':
        move(o, x=0.0015)
    if n == 'Parcel' or n in ('Shipping label', 'Packing tape'):
        move(o, y=0.06)
    if n == 'Shoe Front':
        move(o, y=-0.002)
    if n == 'Wall controls' or n in ('Inset screen', '난방  22°', '공동현관'):
        move(o, x=0.0015)
    if n == 'Curtain track':
        move(o, x=-0.064)
    if n in ('Desk chair seat', 'Gas lift', 'Chair spoke', 'Lumbar bracket', 'Mesh warp', 'Mesh weft', 'Chair frame', 'Chair rim', 'Caster'):
        move(o, x=-0.039, y=0.054)
groups = {}

def group(n):
    c = b.data.collections.new('Studio | ' + n)
    s.collection.children.link(c)
    groups[n] = c
    return c
parts = json.loads((P / 'parts.json').read_text())
for g in dict.fromkeys(a[2] for a in parts.values()):
    col = group(g)
    b.ops.import_scene.gltf(filepath=str(P / (g + '.glb')))
    for k,(name,mat,grp) in parts.items():
        if grp != g:
            continue
        o = O[k]
        o.name = name
        o['finish'] = mat
        for c in list(o.users_collection):
            c.objects.unlink(o)
        col.objects.link(o)
b.context.view_layer.update()

def child(o,par):
    w = o.matrix_world.copy()
    o.parent = par
    o.matrix_world = w
for o in s.objects:
    if base(o) == 'Gasket':
        child(o, O['Fridge Door'])
    if base(o) in ('Grocery list', '장보기', '우유  달걀', 'Fridge magnet', 'Power efficiency sticker', 'Grade bars', '에너지', 'Upper seal'):
        child(o, O['Freezer Door'])
col = group('Soft goods')

def wire(name,points,d,mat='Warm enamel',kind='BEZIER'):
    c = b.data.curves.new(name, 'CURVE')
    c.dimensions = '3D'
    c.bevel_depth = d
    c.bevel_resolution = 3
    c.use_fill_caps = True
    sp = c.splines.new(kind)
    sp.bezier_points.add(len(points) - 1)
    for a,p in zip(sp.bezier_points,points):
        a.co = p
        a.handle_left_type = a.handle_right_type = 'AUTO'
    for i,a in enumerate(sp.bezier_points):
        L = Vector(points[max(i - 1, 0)])
        R = Vector(points[min(i + 1, len(points) - 1)])
        left = a.handle_left.copy()
        right = a.handle_right.copy()
        a.handle_left_type = a.handle_right_type = 'FREE'
        for k in range(3):
            if (L[k] - a.co[k]) * (R[k] - a.co[k]) >= 0:
                left[k] = right[k] = a.co[k]
        a.handle_left = left
        a.handle_right = right
    c.resolution_u = 10
    o = O.new(name, c)
    col.objects.link(o)
    c.materials.append(M[mat])
    return o
wire('AC conduit', [(1.467, 2.51, 2.105), (1.511, 2.51, 2.12), (1.513, 2.516, 2.25), (1.513, 2.597, 2.275)], 0.018)
wire('Power bar cord', [(-1.31, 2.317, 0.77), (-1.398, 2.32, 0.768), (-1.449, 2.319, 0.75), (-1.475, 2.18, 0.365), (-1.493, 1.926, 0.051), (-1.5, 1.693, 0.022), (-1.478, 1.401, 0.048), (-1.46, 1.278, 0.235), (-1.477, 1.278, 0.27)], 0.005)
wire('Monitor power', [(-0.89, 2.179, 1.038), (-0.973, 2.27, 0.811), (-1.054, 2.304, 0.762), (-1.08, 2.319, 0.801), (-1.107, 2.317, 0.848), (-1.135, 2.317, 0.83)], 0.003, 'Graphite')
wire('Charging lead', [(0.177, 2.19, 0.417), (0.146, 2.148, 0.407), (0.041, 2.117, 0.296), (-0.082, 2.24, 0.125), (-0.115, 2.38, 0.153), (-0.107, 2.53, 0.247)], 0.0022)
for x in [-1.395, 0.568]:
    wire('Curtain bracket', [(x, 2.44, 2.267), (x, 2.465, 2.297), (x, 2.599, 2.297)], 0.007, 'Brushed nickel')
wire('Blind pull', [(0.216, 2.489, 2.181), (0.215, 2.47, 1.095), (0.23, 2.47, 1.074), (0.243, 2.47, 1.092), (0.245, 2.49, 2.18)], 0.0017)

def surf(name,w,h,fn,mat,t=0):
    verts = [fn(i / w, j / h) for j in range(h + 1) for i in range(w + 1)]
    faces = [(a, a + 1, a + w + 2, a + w + 1) for j in range(h) for i in range(w) for a in [j * (w + 1) + i]]
    m = b.data.meshes.new(name)
    m.from_pydata(verts, [], faces)
    m.update()
    for f in m.polygons:
        f.use_smooth = True
    o = O.new(name, m)
    col.objects.link(o)
    m.materials.append(M[mat])
    if t:
        mod = o.modifiers.new('Hem', 'SOLIDIFY')
        mod.thickness = t
        mod.offset = -1
    return o

def ga(a):
    return exp(-a * a)

def spow(x, g):
    return math.copysign(abs(x) ** g, x)

def pillow(u,v):
    a = 2 * pi * u
    p = pi * (v - 0.5)
    x = spow(cos(p), 0.57) * spow(cos(a), 0.48)
    y = spow(cos(p), 0.57) * spow(sin(a), 0.48)
    wrinkles = (0.005 * sin(18 * a + 2 * p) + 0.003 * sin(31 * a - p)) * cos(p) ** 4
    return (0.974 + 0.349 * x + 0.016 * y, 2.243 + 0.208 * y - 0.016 * x, 0.569 + 0.07 * spow(sin(p), 0.65) + wrinkles - 0.018 * ga(x / 0.48) * ga(y / 0.76) * max(0, sin(p)))
lift = 0.04679

def pad(u,v):
    x = 0.413 + 1.082 * u
    y = 0.526 + 1.981 * v
    edge = min(x - 0.413, 1.495 - x, y - 0.526, 2.507 - y)
    z = 0.499 + lift - 0.01 * ga(edge / 0.014) - 0.00135 * (ga(sin(31 * (x + y)) / 0.13) + ga(sin(31 * (x - y)) / 0.13))
    return (x, y, z)
pad_obj = surf('Cotton comfort pad', 158, 270, pad, 'Flax')
m = pad_obj.data
for p in m.vertices:
    x, y, z = p.co
    if x<.465 or x>1.44 or y<.58 or y>2.45:
        p.co.z -= 0.008 * max(0, 1 - min(x - 0.413, 1.495 - x, y - 0.526, 2.507 - y) / 0.05) ** 2
# A fitted gusset extends to the rounded mattress shoulder.
from mathutils.bvhtree import BVHTree
import bmesh
dg = b.context.evaluated_depsgraph_get()
a = O['Mattress'].evaluated_get(dg)
t = BVHTree.FromPolygons([a.matrix_world @ v.co for v in a.data.vertices], [tuple(f.vertices) for f in a.data.polygons])
bm = bmesh.new()
bm.from_mesh(m)
out = bmesh.ops.extrude_edge_only(bm, edges=[e for e in bm.edges if e.is_boundary])
rim = [x for x in out['geom'] if isinstance(x, bmesh.types.BMVert)]
for v in rim:
    x, y, z = v.co
    hit = t.ray_cast(Vector((x, y, 1)), Vector((0, 0, -1)))[0]
    if hit:v.co.z=hit.z+.00125
    else:v.co.z=.49
bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
bm.to_mesh(m)
bm.free()
m.update()
p = surf('Washed cotton pillow', 128, 62, pillow, 'Flax')
p.location.z = lift
rng = random.Random(32)
folds = [(rng.uniform(0.35, 1.55), rng.uniform(0.43, 2.01), rng.uniform(-3, 3), rng.uniform(0.015, 0.057), rng.uniform(0.12, 0.47), rng.uniform(0.012, 0.047)) for _ in range(79)]

def quilt(u,v):
    x = 0.274 + 1.26 * u + 0.034 * sin(v * 9 + 1) * (1 - u) ** 6 - 0.017 * v
    y = 0.345 + 1.596 * v + (0.096 * sin(5 * u + 2) + 0.063 * sin(10 * u)) * v ** 4 + 0.052 * sin(5 * u + 1) * (1 - v) ** 6
    dx = max(0, 0.47 - x)
    dy = max(0, 0.586 - y)
    r = sqrt(dx * dx + dy * dy)
    z = 0.535 + 0.009 * sin(11 * x + 3 * y) + 0.007 * sin(15 * y - 7 * x)
    for xx,yy,a,w,l,h in folds:
        X = x - xx
        Y = y - yy
        d = X * cos(a) + Y * sin(a)
        q = Y * cos(a) - X * sin(a)
        z += h * (ga((d + 0.28 * q * q) / w) - 0.29 * ga((d - w * 1.6) / w)) * ga(q / l)
    z += 0.066 * ga((v - 0.875 + 0.044 * sin(6 * u)) / 0.06) * (0.82 + 0.18 * sin(13 * u)) + 0.042 * ga((x - 0.698) / 0.23) * ga((y - 1.53) / 0.41)
    z -= 0.029 * ga((x - 1.05) / 0.264) * ga((y - 1.28) / 0.48)
    z -= 0.008 * (ga((u - 0.024) / 0.004) + ga((v - 0.025) / 0.003) + ga((v - 0.974) / 0.003))
    z = max(0.523, z)
    z += 0.0034 * sin(45 * y + 11 * x + 4 * cos(18 * x + y)) + 0.0024 * sin(79 * x + 15 * y + 3 * sin(21 * y))
    z += 0.022 * ga((v - 0.97 + 0.022 * sin(9 * u)) / 0.018) * ga((u - 0.21) / 0.37)
    z += 0.016 * ga((u - 0.24 + 0.055 * sin(5 * v)) / 0.021) * ga((v - 0.28) / 0.22)
    if dx:
        x = 0.47 - 0.146 * math.tanh(dx / 0.104) + (0.016 * sin(23 * y) + 0.01 * sin(38 * y)) * dx / 0.2
    if dy:
        y = 0.586 - 0.165 * math.tanh(dy / 0.123) + 0.022 * sin(20 * x) * dy / 0.24
    z -= max(0, r - 0.062) ** 1.34 * 1.64 + 0.034 * max(0, x - 1.46) / 0.08
    if .393<x<1.514 and .501<y<2.53:
        z = max(z, 0.517 - 0.78 * max(0, 0.423 - x, 0.54 - y, x - 1.483))
    return (x, y, z)
surf('Rumpled indigo duvet', 184, 220, quilt, 'Indigo chambray', 0.016).location.z = lift
b.context.view_layer.update()
for name,stem in [('Steel Door','Peephole|Latch housing|Thumb turn|Lever neck|Inside grip|Closer|Door closer fixing'),('Bath door','Bath escutcheon|Bath handle|Raised stile|Raised panel'),('Freezer Door','Recessed handle.001')]:
    for o in s.objects:
        if o.name in stem.split('|') or base(o) in stem.split('|'):
            child(o, O[name])
for i in range(4):
    suffix = '.%03d' % i if i else ''
    child(O['Aluminium underpull' + suffix], O['Locker Door' + suffix])
for i in range(2):
    par = O['Cupboard Front' + ('.001' if i else '')]
    for j in range(2):
        k = i * 2 + j
        child(O['Pull post' + ('.%03d' % k if k else '')], par)
    child(O['Drawer pull' + ('.001' if i else '')], par)
child(O['Tea towel over pull'], O['Cupboard Front'])
from mathutils import Matrix
# Place the rotation centre on the actual hinge, keeping EP03's independent handle.

def pivot(name,xyz):
    o = O[name]
    w = o.matrix_world.copy()
    ws = [(ob, ob.matrix_world.copy()) for ob in o.children]
    after = w.copy()
    after.translation = Vector(xyz)
    o.data.transform(after.inverted() @ w)
    o.matrix_world = after
    for ob, t in ws:
        ob.matrix_world = t
pivot('Steel Door', (-0.611, -2.743, -0.036))
pivot('Bath door', (1.623, -1.872, 0.035))
pivot('Fridge Door', (-0.954, -1.94, 0.025))
pivot('Freezer Door', (-0.954, -1.94, 1.016))
for i in range(4):
    pivot('Locker Door' + ('.%03d' % i if i else ''), (-1.183, -1.881 + 0.484 * i + (0.482 if i % 2 else 0.002), 1.518))
for name, xy in [('Cupboard Front', (-0.967, -1.263)), ('Cupboard Front.001', (-0.967, 0.052)), ('Shoe Front', (0.5575, -2.2)), ('Shoe Front.001', (1.4225, -2.2))]:
    pivot(name, (*xy, 0.1))
b.context.view_layer.update()
s.render.image_settings.file_format = 'PNG'
s.render.use_file_extension = True
