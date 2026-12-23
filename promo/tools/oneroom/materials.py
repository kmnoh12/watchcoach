import bpy as b, math, re, sys
from pathlib import Path
from mathutils import Vector
s = b.context.scene
O = b.data.objects
M = b.data.materials

def color(h):
    return tuple((((int(h[i:i + 2], 16) / 255 + 0.055) / 1.055) ** 2.4 for i in (0, 2, 4))) + (1,)
fin = {}

def surface(key,a,z,rough,scale,dist,metal=0,variation=.11,fabric=False,wood=False,op=1):
    m = fin[key] = M.new('Studio • ' + key)
    m.use_nodes = True
    nt = m.node_tree
    new = nt.nodes.new
    link = nt.links.new
    p = nt.nodes.get('Principled BSDF')
    def val(n, k, v):
        n.inputs[k].default_value = v
    val(p, 'Metallic', metal)
    val(p, 'Roughness', rough)
    m.diffuse_color = color(a)
    m.roughness = rough
    m.metallic = metal
    if fabric:
        val(p, 'Sheen Weight', 0.19)
        val(p, 'Sheen Roughness', 0.78)
    if key in ('enamel', 'upper', 'vinyl0', 'vinyl1', 'vinyl2', 'film'):
        val(p, 'Coat Weight', 0.13)
        val(p, 'Coat Roughness', rough + 0.04)
    def vec(q,mul):
        v = new('ShaderNodeVectorMath')
        v.operation = 'MULTIPLY'
        val(v, 1, mul)
        link(q, v.inputs[0])
        return v.outputs[0]
    def noise(q,k,det=3,dis=0):
        n = new('ShaderNodeTexNoise')
        val(n, 'Scale', k)
        val(n, 'Detail', det)
        val(n, 'Distortion', dis)
        link(q, n.inputs[0])
        return n.outputs['Fac']
    def ramp(inp,x,y,d=.22,e=.78):
        r = new('ShaderNodeValToRGB')
        r.color_ramp.elements[0].position = d
        r.color_ramp.elements[1].position = e
        r.color_ramp.elements[0].color = x
        r.color_ramp.elements[1].color = y
        link(inp, r.inputs[0])
        return r.outputs[0]
    coord = new('ShaderNodeNewGeometry').outputs['Position']
    uv = vec(coord, scale)
    if wood:
        add = new('ShaderNodeVectorMath')
        add.operation = 'ADD'
        link(uv, add.inputs[0])
        link(vec(noise(coord, 3.1, 3), (0.74, 0.87, 0.82)), add.inputs[1])
        uv = add.outputs[0]
    n = noise(uv, 1, 4 if wood else 2, 0.22 if wood else 0.04)
    base = ramp(n, color(a), color(z), 0.25, 0.76)
    if wood:
        grain = noise(vec(uv, (6.5, 3.2, 6.5)), 1, 2, 0.12)
        mix = new('ShaderNodeMixRGB')
        val(mix, 0, 0.27)
        link(base, mix.inputs[1])
        link(ramp(grain, color(a), color(z), 0.35, 0.65), mix.inputs[2])
        base = mix.outputs[0]
        n = grain
    if key in ('film','enamel','metal','stone','paper','door') or key.startswith('vinyl'):
        # Within reach of pulls and controls the finish is slightly burnished.
        if key in ('enamel','film','door'):
            pt = {'enamel': (-0.917, -2.478, 0.841), 'film': (-0.965, -0.934, 0.738), 'door': (0.14, -2.69, 1)}[key]
            d = new('ShaderNodeVectorMath')
            d.operation = 'DISTANCE'
            link(coord, d.inputs[0])
            val(d, 1, pt)
            mask = ramp(d.outputs[1], (0.24,) * 3 + (1,), (0.0,) * 3 + (1,), 0.025, 0.138)
            mix = new('ShaderNodeMixRGB')
            link(mask, mix.inputs[0])
            link(base, mix.inputs[1])
            val(mix, 2, color('968269'))
            base = mix.outputs[0]
        if key.startswith('vinyl'):
            mottle = noise(coord, 4, 4)
            mix = new('ShaderNodeMixRGB')
            mix.blend_type = 'MULTIPLY'
            val(mix, 0, 0.18)
            link(base, mix.inputs[1])
            link(mottle, mix.inputs[2])
            base = mix.outputs[0]
    link(base, p.inputs[0])
    patches = noise(coord, 19 if metal else 8, 4, 0.14)
    link(ramp(patches, (rough - variation,) * 3 + (1,), (min(1, rough + variation),) * 3 + (1,), 0.29, 0.71), p.inputs['Roughness'])
    if dist:
        bump = new('ShaderNodeBump')
        val(bump, 'Strength', 0.28)
        val(bump, 'Distance', dist)
        link(n, bump.inputs['Height'])
        link(bump.outputs[0], p.inputs['Normal'])
    if op<1:
        trans = new('ShaderNodeBsdfTransparent')
        mix = new('ShaderNodeMixShader')
        val(mix, 0, op)
        link(trans.outputs[0], mix.inputs[1])
        link(p.outputs[0], mix.inputs[2])
        link(mix.outputs[0], nt.nodes.get('Material Output').inputs[0])
        m.surface_render_method = 'DITHERED'
    for i, node in enumerate(nt.nodes):
        node.location = (-1800 + i % 6 * 260, -(i // 6) * 460)
    p.location = (60, 100)
    nt.nodes.get('Material Output').location = (650, 100)
    return m
surface('paper', 'baafa1', 'e4ded1', 0.84, (485, 485, 338), 0.00068)
surface('pvc', 'cdc7b9', 'e5e0d5', 0.42, (55, 66, 75), 6e-05)
surface('enamel', 'd4d4cf', 'e2e2dd', 0.245, (130, 110, 133), 9e-05, 0.15, 0.095)
surface('metal', '969897', 'c6c7c3', 0.255, (21, 840, 760), 2.3e-05, 0.78, 0.064)
surface('seal', '242421', '474740', 0.69, (70, 70, 70), 0.0001)
surface('door', '646e68', '78817c', 0.39, (211, 211, 244), 0.00019, 0.23)
surface('grout', '81796f', 'a69987', 0.79, (50, 60, 65), 0.0004)
surface('tile', '625e59', '91887c', 0.49, (27, 26, 29), 0.00056)
surface('ash', '835c3d', 'c09971', 0.42, (4, 67, 88), 0.00024, wood=True)
surface('bedgrain', '916848', 'c7a279', 0.45, (54, 3, 92), 0.00019, wood=True)
surface('film', '948778', 'ac9e8f', 0.37, (89, 74, 3), 0.00013, wood=True)
surface('upper', 'd1cab9', 'e2decd', 0.29, (105, 95, 8), 7e-05)
surface('stone', '89827b', 'e2ddd1', 0.39, (360, 312, 338), 0.00023)
surface('glass', 'c3d0d3', 'f1f5f4', 0.075, (11, 7, 8), 1e-05, 0.32, 0.04, op=0.065)
surface('blind', 'c9bcab', 'f0ece3', 0.8, (189, 128, 480), 0.00035, fabric=True, op=0.72)
surface('voile', 'c3bcab', 'e4dbce', 0.8, (180, 171, 475), 0.00036, fabric=True, op=0.15)
surface('cotton', 'c0b8a8', 'e3dcca', 0.88, (420, 412, 484), 0.00058, fabric=True)
surface('percale', 'a7a7a1', 'cecabe', 0.87, (563, 518, 319), 0.00047, fabric=True)
surface('quilt', '686f76', '969898', 0.82, (453, 484, 591), 0.0007, fabric=True)
surface('linen', 'ada295', 'd7c7aa', 0.88, (464, 489, 372), 0.0008, fabric=True)
surface('runner', '776658', 'a79783', 0.85, (147, 262, 363), 0.0017, fabric=True)
surface('rib', '62574b', '746456', 0.85, (235, 271, 425), 0.0009, fabric=True)
surface('slate', '2d3738', '465152', 0.55, (164, 164, 142), 8e-05)
surface('pot', '342f2e', '524943', 0.33, (137, 131, 144), 9e-05, 0.38)
surface('wash', 'c6c3b9', 'd1cfc6', 0.24, (65, 88, 56), 4e-05)
for i, (a, z) in enumerate([('ad875f', 'd2b38b'), ('a27f5b', 'd0ae87'), ('ae8e6a', 'd7b88b')]):
    surface('vinyl' + str(i), a, z, 0.45, (60, 2.45, 38), 0.00021, wood=True)
for o in s.objects:
    n = re.sub('\\.\\d+$', '', o.name)
    if o.type not in {'MESH', 'CURVE', 'FONT'}:
        continue
    key = o.get('finish')
    if n == 'Staggered vinyl plank':
        key = 'vinyl' + o.active_material.name[-1]
    if n in ['Wallpaper', 'Plaster ceiling']:
        key = 'paper'
    if n in ['Storage Drawer', 'Slat top', 'Recessed base']:
        key = 'bedgrain'
    if n in ['Shoe Front', 'Shoe Cupboard', 'Washer', 'Microwave', 'Split Ac', 'LED frame']:
        key = 'enamel'
    if n == 'Gloss ceramic tile':
        key = 'wash'
    if n == 'Rumpled indigo duvet':
        key = 'quilt'
    if n == 'Washed cotton pillow':
        key = 'cotton'
    if n in ('Mattress', 'Cotton comfort pad'):
        key = 'percale'
    if n in ['Study Top', 'Full length mirror frame']:
        key = 'ash'
    if n == 'Woven runner':
        key = 'runner'
    if n in ['Rug fringe', 'Tufted stripe']:
        key = 'rib'
    if n in ['Saucepan body', 'Enamel lid', 'Task lamp foot', 'Desk lampshade', 'Enamel lamp arm']:
        key = 'pot'
    if n in ['Desk pad', 'Protein shaker', 'Laundry towel']:
        key = 'slate'
    if n == 'Gathered cotton curtain':
        key = 'linen'
    if n in ['Swan neck mixer', 'Drainboard rail', 'Drying slot', 'Sink drain', 'Extractor', 'Pan lid rim', 'Recessed handle', 'Program dial', 'Bath handle']:
        key = 'metal'
    if n in ['Draped jersey', 'Ribbed collar']:
        key = ['slate', 'cotton', 'pot', 'quilt', 'rib'][int(o.name[-1]) if o.name[-1].isdigit() else 0]
    if key:
        o.data.materials.clear()
        o.data.materials.append(fin[key])
    if n == 'Tea towel over pull':
        o.data.materials[0] = fin['linen']
        o.data.materials[1] = fin['rib']
# Neutral overcast exterior. The existing sky surface stays procedural.
sky = M['D4win_SkyBackdrop'].node_tree
ps = sky.nodes.get('Principled BSDF')
sky.links.remove(ps.inputs['Emission Color'].links[0])
ps.inputs['Emission Color'].default_value = (0.73, 0.856, 1, 1)
ps.inputs['Emission Strength'].default_value = 3.35
s.world.color = (0.06, 0.068, 0.085)
M['LED diffuser'].node_tree.nodes.get('Principled BSDF').inputs['Emission Strength'].default_value = 3.2
lights = {'Daylight through sash': (151, (0.78, 0.879, 1)), 'Ceiling diffuser': (39, (1, 0.864, 0.725)), 'Entry bounce': (5, (1, 0.92, 0.79)), 'Door bounce': (4, (0.91, 0.932, 1)), 'Window bounce': (2, (1, 0.879, 0.76)), 'Worktop task light': (1.4, (1, 0.87, 0.68)), 'Desk pool': (0.44, (1, 0.69, 0.41))}
for n,(w,c) in lights.items():
    o = O[n]
    o.data.energy = w
    o.data.color = c
    o.data.use_shadow = True
    if n=='Daylight through sash':
        o.data.shape = 'RECTANGLE'
        o.data.size = 1.43
        o.data.size_y = 0.93
        o.location = (-0.39, 2.268, 1.54)
        o.rotation_euler = (Vector((0.25, -0.7, 0.36)) - o.location).to_track_quat('-Z', 'Y').to_euler()
    if n=='Ceiling diffuser':
        o.data.shape = 'RECTANGLE'
        o.data.size = 0.498
        o.data.size_y = 0.758
s.render.engine = 'CYCLES'
s.cycles.samples = 48
s.cycles.use_denoising = True
s.cycles.max_bounces = 6
s.cycles.diffuse_bounces = 4
s.cycles.sample_clamp_indirect = 4
s.view_settings.view_transform = 'AgX'
s.view_settings.look = 'AgX - Medium High Contrast'
s.view_settings.exposure = -0.56
s.render.use_compositing = False
s.camera = O['Cam_Wide_Entry']
s.render.resolution_x = 1280
s.render.resolution_y = 720
s.render.resolution_percentage = 100
b.ops.object.select_all(action='DESELECT')
b.context.view_layer.objects.active = s.camera
# Prevent the folded perimeter of the pad from cutting the rounded piping.
from mathutils.bvhtree import BVHTree
dg = b.context.evaluated_depsgraph_get()
a = O['Mattress'].evaluated_get(dg)
tree = BVHTree.FromPolygons([a.matrix_world @ v.co for v in a.data.vertices], [tuple(f.vertices) for f in a.data.polygons])
m = O['Cotton comfort pad'].data
for v in m.vertices:
    if v.co.z<.51:
        x, y, z = v.co
        pt = tree.ray_cast(Vector((x, y, 1)), Vector((0, 0, -1)))[0]
        if pt:
            v.co.z = pt.z + (0.005 if min(x - 0.413, 1.495 - x) + min(y - 0.526, 2.507 - y) < 0.08 else 0.00125)
m.update()
