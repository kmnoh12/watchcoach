"""Build polished WatchCoach EP03 3D prop library (ep03_props.blend) and studio QA preview.

Imports the 4 sculta-3d hard-surface GLBs, upgrades PBR materials + PIL textures,
adds curved USB charging cables, builds the organic boxer briefs + soap foam prop,
packs all textures into ep03_props.blend, and renders work/ep03_props_preview.png.
"""
import math
import os
import random
import subprocess
import sys

import bpy
import bmesh
from mathutils import Vector, Matrix, Euler

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, "..", "..", "..", ".."))
TEX_DIR = os.path.join(SCRIPT_DIR, "tex")
BLEND_OUT = os.path.join(SCRIPT_DIR, "ep03_props.blend")
PREVIEW_OUT = os.path.join(REPO_ROOT, "work", "ep03_props_preview.png")


def ensure_textures():
    needed = [
        "water_bottle_label.png",
        "power_bank_top.png",
        "power_strip_label.png",
    ]
    if all(os.path.exists(os.path.join(TEX_DIR, f)) for f in needed):
        return
    gen_script = os.path.join(SCRIPT_DIR, "gen_textures.py")
    subprocess.run(["python", gen_script], check=True)


def clear_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def make_collection(name, parent=None):
    col = bpy.data.collections.new(name)
    if parent is None:
        bpy.context.scene.collection.children.link(col)
    else:
        parent.children.link(col)
    return col


def move_obj_to_collection(obj, target_col):
    for c in list(obj.users_collection):
        c.objects.unlink(obj)
    target_col.objects.link(obj)


def import_glb_prop(glb_name, col_name, root_name):
    col = make_collection(col_name)
    root = bpy.data.objects.new(root_name, None)
    root.empty_display_type = 'PLAIN_AXES'
    root.empty_display_size = 0.04
    col.objects.link(root)

    before = set(bpy.data.objects)
    glb_path = os.path.join(SCRIPT_DIR, glb_name)
    bpy.ops.import_scene.gltf(filepath=glb_path)
    imported = [o for o in bpy.data.objects if o not in before]

    # Collect mesh objects, apply parent transforms cleanly, reparent to root
    meshes = [o for o in imported if o.type == 'MESH']
    empties = [o for o in imported if o.type != 'MESH']

    bpy.context.view_layer.update()
    for m in meshes:
        world_mat = m.matrix_world.copy()
        m.parent = None
        m.matrix_world = world_mat
        move_obj_to_collection(m, col)
        m.parent = root
        m.matrix_parent_inverse = Matrix.Identity(4)

    for e in empties:
        bpy.data.objects.remove(e, do_unlink=True)

    return col, root, meshes


def set_bsdf_input(bsdf, name, value):
    if name in bsdf.inputs:
        bsdf.inputs[name].default_value = value


def make_pbr_mat(name, base_color, metallic=0.0, roughness=0.4, coat=0.0, coat_rough=0.05,
                 sheen=0.0, subsurface=0.0, emission=None, emission_strength=0.0, alpha=1.0):
    mat = bpy.data.materials.new(name=name)
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])

    c = (*base_color[:3], 1.0)
    set_bsdf_input(bsdf, "Base Color", c)
    set_bsdf_input(bsdf, "Metallic", metallic)
    set_bsdf_input(bsdf, "Roughness", roughness)
    set_bsdf_input(bsdf, "Coat Weight", coat)
    set_bsdf_input(bsdf, "Coat Roughness", coat_rough)
    set_bsdf_input(bsdf, "Sheen Weight", sheen)
    set_bsdf_input(bsdf, "Subsurface Weight", subsurface)
    set_bsdf_input(bsdf, "Alpha", alpha)
    if emission is not None and emission_strength > 0.0:
        set_bsdf_input(bsdf, "Emission Color", (*emission[:3], 1.0))
        set_bsdf_input(bsdf, "Emission Strength", emission_strength)
    if alpha < 1.0 and hasattr(mat, "surface_render_method"):
        mat.surface_render_method = 'BLENDED'
    return mat


def make_clear_pet_mat(name, tint=(0.88, 0.96, 1.0), base_alpha=0.14, edge_alpha=0.72, roughness=0.04):
    """EEVEE-friendly crystal-clear PET / water material with Fresnel edge highlights."""
    mat = bpy.data.materials.new(name=name)
    mat.use_nodes = True
    if hasattr(mat, "surface_render_method"):
        mat.surface_render_method = 'BLENDED'
    nt = mat.node_tree
    nt.nodes.clear()

    out = nt.nodes.new("ShaderNodeOutputMaterial")
    mix = nt.nodes.new("ShaderNodeMixShader")
    trans = nt.nodes.new("ShaderNodeBsdfTransparent")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    lw = nt.nodes.new("ShaderNodeLayerWeight")
    mr = nt.nodes.new("ShaderNodeMapRange")

    lw.inputs["Blend"].default_value = 0.28
    mr.inputs["From Min"].default_value = 0.0
    mr.inputs["From Max"].default_value = 1.0
    mr.inputs["To Min"].default_value = base_alpha
    mr.inputs["To Max"].default_value = edge_alpha

    trans.inputs["Color"].default_value = (*tint, 1.0)
    set_bsdf_input(bsdf, "Base Color", (*tint, 1.0))
    set_bsdf_input(bsdf, "Roughness", roughness)
    set_bsdf_input(bsdf, "IOR", 1.48)
    set_bsdf_input(bsdf, "Coat Weight", 1.0)
    set_bsdf_input(bsdf, "Coat Roughness", 0.02)
    set_bsdf_input(bsdf, "Specular IOR Level", 0.85)

    nt.links.new(lw.outputs["Facing"], mr.inputs["Value"])
    nt.links.new(mr.outputs["Result"], mix.inputs["Fac"])
    nt.links.new(trans.outputs["BSDF"], mix.inputs[1])
    nt.links.new(bsdf.outputs["BSDF"], mix.inputs[2])
    nt.links.new(mix.outputs["Shader"], out.inputs["Surface"])
    return mat


def make_image_decal_mat(name, image_path, roughness=0.30, metallic=0.0, use_alpha=True):
    mat = bpy.data.materials.new(name=name)
    mat.use_nodes = True
    if use_alpha and hasattr(mat, "surface_render_method"):
        mat.surface_render_method = 'BLENDED'
    nt = mat.node_tree
    nt.nodes.clear()

    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    tex = nt.nodes.new("ShaderNodeTexImage")
    img = bpy.data.images.load(image_path, check_existing=True)
    tex.image = img
    tex.extension = 'CLIP' if use_alpha else 'REPEAT'

    set_bsdf_input(bsdf, "Roughness", roughness)
    set_bsdf_input(bsdf, "Metallic", metallic)
    nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    if use_alpha:
        nt.links.new(tex.outputs["Alpha"], bsdf.inputs["Alpha"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    return mat


def assign_mat_by_name_match(meshes, rules):
    """Replace materials on imported meshes based on object or material name substrings."""
    for obj in meshes:
        obj_lower = obj.name.lower()
        for idx, slot in enumerate(obj.material_slots):
            mat_lower = slot.material.name.lower() if slot.material else ""
            for key, new_mat in rules:
                if key in obj_lower or key in mat_lower:
                    obj.data.materials[idx] = new_mat
                    break


def add_decal_plane(name, width, height, mat, parent, col, location, rotation=(0, 0, 0)):
    mesh = bpy.data.meshes.new(name)
    obj = bpy.data.objects.new(name, mesh)
    col.objects.link(obj)

    bm = bmesh.new()
    hw, hh = width / 2.0, height / 2.0
    v0 = bm.verts.new((-hw, -hh, 0.0))
    v1 = bm.verts.new((hw, -hh, 0.0))
    v2 = bm.verts.new((hw, hh, 0.0))
    v3 = bm.verts.new((-hw, hh, 0.0))
    f = bm.faces.new((v0, v1, v2, v3))
    uv_layer = bm.loops.layers.uv.new("UVMap")
    uvs = [(0.0, 0.0), (1.0, 0.0), (1.0, 1.0), (0.0, 1.0)]
    for loop, uv in zip(f.loops, uvs):
        loop[uv_layer].uv = uv
    bm.to_mesh(mesh)
    bm.free()

    obj.data.materials.append(mat)
    obj.parent = parent
    obj.location = location
    obj.rotation_euler = rotation
    return obj


def cylindrical_uv_wrap(mesh_obj):
    """Apply clean cylindrical UV projection around Z for water bottle label band."""
    mesh = mesh_obj.data
    bm = bmesh.new()
    bm.from_mesh(mesh)
    uv_layer = bm.loops.layers.uv.verify()

    zs = [v.co.z for v in bm.verts]
    z_min, z_max = min(zs), max(zs)
    z_span = max(z_max - z_min, 1e-6)

    for face in bm.faces:
        # Compute raw u in [0, 1) where -Y maps to u = 0.25 (front label center at x=512/2048)
        raw_us = []
        vs = []
        for loop in face.loops:
            co = loop.vert.co
            angle = math.atan2(co.y, co.x)
            u = ((angle + math.pi) / (2.0 * math.pi) - 0.085) % 1.0
            v = (co.z - z_min) / z_span
            raw_us.append(u)
            vs.append(v)
        # Fix seam crossing
        if max(raw_us) - min(raw_us) > 0.5:
            raw_us = [u + 1.0 if u < 0.5 else u for u in raw_us]
        for loop, u, v in zip(face.loops, raw_us, vs):
            loop[uv_layer].uv = (u, v)

    bm.to_mesh(mesh)
    bm.free()


def add_bezier_cable(name, world_points, radius, mat, col, parent_root, add_plugs=True,
                     plug_start_dir=None, plug_end_dir=None, plug_mat=None):
    """Create a smooth flexible cable curve in parent_root's local space with optional USB-C connector boots."""
    inv_mat = parent_root.matrix_world.inverted()
    local_pts = [inv_mat @ Vector(p) for p in world_points]

    curve_data = bpy.data.curves.new(name, type='CURVE')
    curve_data.dimensions = '3D'
    curve_data.resolution_u = 16
    curve_data.bevel_depth = radius
    curve_data.bevel_resolution = 5
    curve_data.use_fill_caps = True

    spline = curve_data.splines.new('BEZIER')
    spline.bezier_points.add(len(local_pts) - 1)
    for i, pt in enumerate(local_pts):
        bp = spline.bezier_points[i]
        bp.co = pt
        bp.handle_left_type = 'AUTO'
        bp.handle_right_type = 'AUTO'

    curve_obj = bpy.data.objects.new(name, curve_data)
    col.objects.link(curve_obj)
    curve_obj.data.materials.append(mat)
    curve_obj.parent = parent_root

    if add_plugs:
        p_mat = plug_mat if plug_mat is not None else mat
        metal_mat = make_pbr_mat(f"{name}_usb_metal", (0.78, 0.80, 0.84), metallic=0.95, roughness=0.20)
        endpoints = []
        if plug_start_dir is not None:
            endpoints.append((f"{name}_PlugStart", local_pts[0], (inv_mat.to_3x3() @ Vector(plug_start_dir)).normalized(), False))
        if plug_end_dir is not None:
            endpoints.append((f"{name}_PlugEnd", local_pts[-1], (inv_mat.to_3x3() @ Vector(plug_end_dir)).normalized(), True))

        for pname, pos, direction, add_tip in endpoints:
            bm = bmesh.new()
            # Connector boot (sleek rounded rectangular USB-C boot)
            bmesh.ops.create_cube(bm, size=1.0)
            bmesh.ops.scale(bm, vec=(0.0082, 0.0048, 0.014), verts=bm.verts)
            bmesh.ops.bevel(bm, geom=list(bm.edges), offset=0.0012, segments=2, affect='EDGES')
            mesh = bpy.data.meshes.new(pname)
            bm.to_mesh(mesh)
            bm.free()

            p_obj = bpy.data.objects.new(pname, mesh)
            col.objects.link(p_obj)
            p_obj.data.materials.append(p_mat)
            p_obj.parent = parent_root
            p_obj.location = pos
            rot_quat = Vector((0, 0, 1)).rotation_difference(direction)
            p_obj.rotation_euler = rot_quat.to_euler()

            if add_tip:
                bm2 = bmesh.new()
                bmesh.ops.create_cube(bm2, size=1.0)
                bmesh.ops.scale(bm2, vec=(0.0068, 0.0028, 0.007), verts=bm2.verts)
                mesh2 = bpy.data.meshes.new(f"{pname}_Tip")
                bm2.to_mesh(mesh2)
                bm2.free()
                t_obj = bpy.data.objects.new(f"{pname}_Tip", mesh2)
                col.objects.link(t_obj)
                t_obj.data.materials.append(metal_mat)
                t_obj.parent = p_obj
                t_obj.location = (0, 0, 0.0095)

    return curve_obj


def build_boxer_briefs_and_foam():
    """Build organic men's boxer briefs (드로즈 속옷) + glossy soap foam bubbles directly in Blender."""
    col = make_collection("Prop_Underwear")
    root = bpy.data.objects.new("Root_Underwear", None)
    root.empty_display_type = 'PLAIN_AXES'
    root.empty_display_size = 0.04
    col.objects.link(root)

    # --- Materials ---
    # Dark navy/charcoal cotton jersey with subtle woven micro-bump
    mat_fabric = bpy.data.materials.new("Underwear_Fabric_Navy")
    mat_fabric.use_nodes = True
    nt = mat_fabric.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    tex_coord = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    bump = nt.nodes.new("ShaderNodeBump")
    noise.inputs["Scale"].default_value = 300.0
    noise.inputs["Detail"].default_value = 6.0
    bump.inputs["Strength"].default_value = 0.12
    bump.inputs["Distance"].default_value = 0.0006
    set_bsdf_input(bsdf, "Base Color", (0.038, 0.052, 0.092, 1.0))
    set_bsdf_input(bsdf, "Roughness", 0.88)
    set_bsdf_input(bsdf, "Sheen Weight", 0.25)
    set_bsdf_input(bsdf, "Sheen Roughness", 0.65)
    nt.links.new(tex_coord.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
    nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])

    # Lighter heather-gray elastic waistband with fine horizontal ribbed bump
    mat_band = bpy.data.materials.new("Underwear_Waistband_Gray")
    mat_band.use_nodes = True
    nt2 = mat_band.node_tree
    nt2.nodes.clear()
    out2 = nt2.nodes.new("ShaderNodeOutputMaterial")
    bsdf2 = nt2.nodes.new("ShaderNodeBsdfPrincipled")
    tc2 = nt2.nodes.new("ShaderNodeTexCoord")
    wave = nt2.nodes.new("ShaderNodeTexWave")
    bump2 = nt2.nodes.new("ShaderNodeBump")
    wave.wave_type = 'BANDS'
    wave.bands_direction = 'Y'
    wave.inputs["Scale"].default_value = 75.0
    bump2.inputs["Strength"].default_value = 0.16
    bump2.inputs["Distance"].default_value = 0.0006
    set_bsdf_input(bsdf2, "Base Color", (0.36, 0.39, 0.44, 1.0))
    set_bsdf_input(bsdf2, "Roughness", 0.82)
    set_bsdf_input(bsdf2, "Sheen Weight", 0.22)
    nt2.links.new(tc2.outputs["Object"], wave.inputs["Vector"])
    nt2.links.new(wave.outputs["Fac"], bump2.inputs["Height"])
    nt2.links.new(bump2.outputs["Normal"], bsdf2.inputs["Normal"])
    nt2.links.new(bsdf2.outputs["BSDF"], out2.inputs["Surface"])

    # Accent thin dark stripe on waistband
    mat_stripe = make_pbr_mat("Underwear_Waistband_Stripe", (0.08, 0.10, 0.14), roughness=0.75, sheen=0.2)

    # --- Build Boxer Briefs Geometry via Smooth Procedural Grid with Bifurcated Legs ---
    # Laid naturally on tabletop (X = left-right width ~0.20m, Y = waist(+Y) to leg hems(-Y) ~0.21m, Z = soft folded puff ~0.036m)
    mesh = bpy.data.meshes.new("BoxerBriefs_Mesh")
    obj = bpy.data.objects.new("BoxerBriefs", mesh)
    col.objects.link(obj)
    obj.parent = root
    obj.data.materials.append(mat_fabric)   # slot 0
    obj.data.materials.append(mat_band)     # slot 1
    obj.data.materials.append(mat_stripe)   # slot 2

    bm = bmesh.new()

    # Build a clean 2D silhouette extruded with organic cloth thickness and subdivided smoothly:
    # We sample rows from waist (y = +0.105) down to leg hems (y = -0.105)
    # Waistband: y in [0.072, 0.105]
    # Hip/pouch trunk: y in [-0.015, 0.072]
    # Left & right legs: y in [-0.105, -0.015] separated by crotch arch
    nx_half = 8  # per side (total 16 across)
    y_rows_top = [0.105, 0.095, 0.083, 0.072, 0.052, 0.030, 0.008, -0.014]
    y_rows_leg = [-0.036, -0.058, -0.080, -0.102]

    def rumple_z(x, y, is_top):
        # Realistic damp cloth thickness (thinner than a pillow) + organic hand-wash rumples
        edge_dist = max(0.0, 1.0 - (abs(x) / 0.104) ** 2)
        base_h = 0.0095 * (0.40 + 0.60 * math.sqrt(edge_dist))
        # Natural cloth folds
        fold = (
            0.0055 * math.sin(x * 42.0 + y * 28.0)
            + 0.0038 * math.cos(x * 26.0 - y * 36.0)
            + 0.0032 * math.sin((x - 0.02) * 58.0) * math.exp(-((y - 0.01) / 0.07) ** 2)
        )
        pouch = 0.0055 * math.exp(-((x / 0.050) ** 2 + ((y - 0.005) / 0.050) ** 2))
        if is_top:
            return 0.011 + base_h + fold + pouch
        else:
            return max(0.0005, 0.0065 - base_h * 0.55 + fold * 0.30)

    def half_width_at(y):
        # Waist slightly narrower than hips, legs taper slightly
        if y >= 0.072:
            return 0.092
        elif y >= -0.014:
            t = (0.072 - y) / (0.072 - (-0.014))
            return 0.092 + 0.010 * math.sin(t * math.pi * 0.65)
        else:
            t = (-0.014 - y) / (-0.014 - (-0.102))
            return 0.101 - 0.009 * t

    # Create top & bottom sheets for upper trunk (waist to crotch)
    top_grid = []
    bot_grid = []
    xs_unit = [i / nx_half for i in range(-nx_half, nx_half + 1)]  # -1 .. +1 (17 cols)

    for y in y_rows_top:
        hw = half_width_at(y)
        row_t = []
        row_b = []
        for u in xs_unit:
            x = u * hw
            # Subtle natural curve of waistband
            y_eff = y - 0.004 * (u * u)
            zt = rumple_z(x, y_eff, True)
            zb = rumple_z(x, y_eff, False)
            row_t.append(bm.verts.new((x, y_eff, zt)))
            row_b.append(bm.verts.new((x, y_eff, zb)))
        top_grid.append(row_t)
        bot_grid.append(row_b)

    # Connect upper trunk faces
    for r in range(len(y_rows_top) - 1):
        y_mid = 0.5 * (y_rows_top[r] + y_rows_top[r + 1])
        if y_mid > 0.096:
            mat_idx = 2  # dark top accent stripe
        elif y_mid > 0.072:
            mat_idx = 1  # heather gray elastic waistband
        else:
            mat_idx = 0  # dark navy cotton body
        for c in range(len(xs_unit) - 1):
            ft = bm.faces.new((top_grid[r][c], top_grid[r + 1][c], top_grid[r + 1][c + 1], top_grid[r][c + 1]))
            ft.material_index = mat_idx
            fb = bm.faces.new((bot_grid[r][c], bot_grid[r][c + 1], bot_grid[r + 1][c + 1], bot_grid[r + 1][c]))
            fb.material_index = mat_idx

        # Stitch left and right outer seams
        fl = bm.faces.new((top_grid[r][0], bot_grid[r][0], bot_grid[r + 1][0], top_grid[r + 1][0]))
        fl.material_index = mat_idx
        fr = bm.faces.new((top_grid[r][-1], top_grid[r + 1][-1], bot_grid[r + 1][-1], bot_grid[r][-1]))
        fr.material_index = mat_idx

    # Stitch waistband top rim (row 0)
    for c in range(len(xs_unit) - 1):
        fw = bm.faces.new((top_grid[0][c], top_grid[0][c + 1], bot_grid[0][c + 1], bot_grid[0][c]))
        fw.material_index = 2

    # Now build left leg (cols 0..nx_half-1) and right leg (cols nx_half+1..end)
    # Center col (nx_half) is the crotch point; we branch cleanly from the last row of trunk
    last_t = top_grid[-1]
    last_b = bot_grid[-1]

    # Stitch tiny center crotch gusset bridge (col nx_half-1 to nx_half+1)
    for c in (nx_half - 1, nx_half):
        fc = bm.faces.new((last_t[c], bot_grid[-1][c], bot_grid[-1][c + 1], last_t[c + 1]))
        fc.material_index = 0

    for side in (-1, 1):
        if side == -1:
            # Left leg starts from cols 0 .. nx_half-1 (8 verts)
            prev_t = last_t[0:nx_half]
            prev_b = last_b[0:nx_half]
        else:
            # Right leg starts from cols nx_half+1 .. 2*nx_half (8 verts)
            prev_t = last_t[nx_half + 1:]
            prev_b = last_b[nx_half + 1:]

        n_leg = len(prev_t)
        leg_rows_t = [prev_t]
        leg_rows_b = [prev_b]

        for idx_y, y in enumerate(y_rows_leg):
            t_leg = (idx_y + 1) / len(y_rows_leg)
            hw = half_width_at(y)
            # Inner thigh gap widens cleanly as we go down
            inner_x = 0.012 + 0.014 * t_leg
            outer_x = hw + 0.004 * t_leg  # slight relaxed splay of legs
            row_t = []
            row_b = []
            for k in range(n_leg):
                frac = k / (n_leg - 1)
                if side == -1:
                    x = -outer_x + frac * (outer_x - inner_x)
                else:
                    x = inner_x + frac * (outer_x - inner_x)
                zt = rumple_z(x, y, True) * (1.0 - 0.10 * t_leg)
                zb = rumple_z(x, y, False)
                row_t.append(bm.verts.new((x, y, zt)))
                row_b.append(bm.verts.new((x, y, zb)))
            leg_rows_t.append(row_t)
            leg_rows_b.append(row_b)

        for r in range(len(leg_rows_t) - 1):
            for c in range(n_leg - 1):
                ft = bm.faces.new((leg_rows_t[r][c], leg_rows_t[r + 1][c], leg_rows_t[r + 1][c + 1], leg_rows_t[r][c + 1]))
                ft.material_index = 0
                fb = bm.faces.new((leg_rows_b[r][c], leg_rows_b[r][c + 1], leg_rows_b[r + 1][c + 1], leg_rows_b[r + 1][c]))
                fb.material_index = 0
            # Side seams of each leg
            fl = bm.faces.new((leg_rows_t[r][0], leg_rows_b[r][0], leg_rows_b[r + 1][0], leg_rows_t[r + 1][0]))
            fl.material_index = 0
            fr = bm.faces.new((leg_rows_t[r][-1], leg_rows_t[r + 1][-1], leg_rows_b[r + 1][-1], leg_rows_b[r][-1]))
            fr.material_index = 0

        # Close leg hem cuff cleanly
        hem_t = leg_rows_t[-1]
        hem_b = leg_rows_b[-1]
        for c in range(n_leg - 1):
            fh = bm.faces.new((hem_t[c], hem_b[c], hem_b[c + 1], hem_t[c + 1]))
            fh.material_index = 0

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    bm.to_mesh(mesh)
    bm.free()

    # Smooth shading + Subdivision Surface modifier for plush organic cloth drape
    for poly in mesh.polygons:
        poly.use_smooth = True
    sub = obj.modifiers.new("Subsurf", 'SUBSURF')
    sub.levels = 2
    sub.render_levels = 2

    # --- Soap Foam Bubble Cluster (Soap_Foam) ---
    mat_foam = make_pbr_mat(
        "Soap_Foam_Bubble",
        base_color=(0.95, 0.98, 1.0),
        metallic=0.0,
        roughness=0.04,
        coat=1.0,
        coat_rough=0.015,
        subsurface=0.65,
        alpha=0.88,
    )

    foam_mesh = bpy.data.meshes.new("Soap_Foam_Mesh")
    foam_obj = bpy.data.objects.new("Soap_Foam", foam_mesh)
    col.objects.link(foam_obj)
    foam_obj.parent = root
    foam_obj.data.materials.append(mat_foam)

    rng = random.Random(42)
    bm_f = bmesh.new()

    # 3 natural soapy clusters resting cleanly on the thinner damp cloth
    cluster_centers = [
        (0.018, 0.022, 0.026, 42, 0.036, 0.028),   # main lush foam mound on center-right front
        (-0.044, -0.022, 0.021, 24, 0.025, 0.020), # secondary foam patch on left thigh
        (0.054, -0.055, 0.018, 16, 0.020, 0.016),  # smaller suds on right leg
    ]
    for cx, cy, cz, count, sx, sy in cluster_centers:
        for i in range(count):
            ang = rng.uniform(0, 2 * math.pi)
            dist = rng.random() ** 0.72
            bx = cx + math.cos(ang) * dist * sx
            by = cy + math.sin(ang) * dist * sy
            r = rng.uniform(0.0032, 0.0120) * (1.15 - 0.55 * dist)
            bz = cz + (1.0 - dist) * 0.009 + rng.uniform(-0.002, 0.004)
            res = bmesh.ops.create_icosphere(bm_f, subdivisions=2, radius=r)
            bmesh.ops.translate(bm_f, vec=(bx, by, bz), verts=res["verts"])

    # A few tiny stray bubbles on the tabletop edge beside the underwear
    for bx, by, r in [
        (-0.095, -0.095, 0.0065),
        (-0.084, -0.102, 0.0045),
        (-0.103, -0.086, 0.0038),
        (0.098, 0.045, 0.0055),
        (0.105, 0.038, 0.0038),
    ]:
        res = bmesh.ops.create_icosphere(bm_f, subdivisions=2, radius=r)
        bmesh.ops.translate(bm_f, vec=(bx, by, r * 0.85), verts=res["verts"])

    bm_f.to_mesh(foam_mesh)
    bm_f.free()
    for poly in foam_mesh.polygons:
        poly.use_smooth = True

    return col, root


def setup_studio_and_camera():
    col = make_collection("Studio_Showcase")

    # Seamless matte light-gray tabletop / backdrop cyclorama
    bm = bmesh.new()
    # Flat floor from y=-0.6 to y=+0.45, then gentle curved sweep up to z=+0.55
    xs = [-0.85, 0.85]
    profile = [
        (-0.65, 0.0),
        (0.28, 0.0),
        (0.38, 0.025),
        (0.46, 0.095),
        (0.51, 0.22),
        (0.53, 0.45),
        (0.53, 0.72),
    ]
    rows = []
    for y, z in profile:
        rows.append([bm.verts.new((x, y, z)) for x in xs])
    for i in range(len(rows) - 1):
        bm.faces.new((rows[i][0], rows[i][1], rows[i + 1][1], rows[i + 1][0]))

    mesh = bpy.data.meshes.new("Studio_Cyclorama")
    cyc = bpy.data.objects.new("Studio_Cyclorama", mesh)
    col.objects.link(cyc)
    bm.to_mesh(mesh)
    bm.free()
    for p in mesh.polygons:
        p.use_smooth = True
    sub = cyc.modifiers.new("Subsurf", 'SUBSURF')
    sub.levels = 2
    sub.render_levels = 2

    mat_floor = make_pbr_mat("Studio_Floor_Gray", (0.44, 0.47, 0.51), roughness=0.76)
    cyc.data.materials.append(mat_floor)

    # Balanced neutral studio world (not blown out)
    world = bpy.data.worlds.new("Studio_World")
    bpy.context.scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    if bg:
        bg.inputs["Color"].default_value = (0.72, 0.76, 0.82, 1.0)
        bg.inputs["Strength"].default_value = 0.22

    # 3-Point Studio Area Lights
    def add_area_light(name, loc, target, energy, size_x, size_y, color):
        ldata = bpy.data.lights.new(name, type='AREA')
        ldata.energy = energy
        ldata.shape = 'RECTANGLE'
        ldata.size = size_x
        ldata.size_y = size_y
        ldata.color = color
        lobj = bpy.data.objects.new(name, ldata)
        col.objects.link(lobj)
        lobj.location = loc
        direction = Vector(target) - Vector(loc)
        lobj.rotation_euler = direction.to_track_quat('-Z', 'Y').to_euler()
        return lobj

    # Warm soft key light (front-left-high)
    add_area_light("Light_Key", (-0.58, -0.78, 0.88), (0.04, 0.0, 0.08), 32.0, 0.80, 0.60, (1.0, 0.96, 0.92))
    # Cool fill light (front-right)
    add_area_light("Light_Fill", (0.85, -0.58, 0.55), (0.04, 0.0, 0.06), 13.0, 0.90, 0.60, (0.85, 0.93, 1.0))
    # Crisp rim / back light (highlights clear PET bottle, ceramic AirPods, soap bubbles)
    add_area_light("Light_Rim", (0.04, 0.70, 0.65), (0.02, 0.02, 0.11), 28.0, 1.15, 0.35, (0.95, 0.98, 1.0))

    # Camera framed cleanly on ALL 5 props with full headroom for 2L bottle cap & underwear
    cam_data = bpy.data.cameras.new("Studio_Camera")
    cam_data.lens = 50.0
    cam_obj = bpy.data.objects.new("Studio_Camera", cam_data)
    col.objects.link(cam_obj)
    cam_obj.location = (0.03, -1.06, 0.52)
    cam_target = Vector((0.03, 0.02, 0.105))
    cam_obj.rotation_euler = (cam_target - cam_obj.location).to_track_quat('-Z', 'Y').to_euler()
    bpy.context.scene.camera = cam_obj

    return col


def configure_render():
    scene = bpy.context.scene
    # Blender 5.2 EEVEE
    for eng in ('BLENDER_EEVEE', 'BLENDER_EEVEE_NEXT'):
        try:
            scene.render.engine = eng
            break
        except Exception:
            pass

    if hasattr(scene, "eevee"):
        if hasattr(scene.eevee, "taa_render_samples"):
            scene.eevee.taa_render_samples = 64
        if hasattr(scene.eevee, "use_raytracing"):
            scene.eevee.use_raytracing = True
        if hasattr(scene.eevee, "use_shadows"):
            scene.eevee.use_shadows = True

    scene.render.resolution_x = 1400
    scene.render.resolution_y = 900
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = 'PNG'

    scene.view_settings.view_transform = 'AgX'
    for look in ('AgX - Medium High Contrast', 'AgX - Base Contrast', 'None'):
        try:
            scene.view_settings.look = look
            break
        except Exception:
            pass
    scene.view_settings.exposure = -0.65


def main():
    ensure_textures()
    clear_scene()
    configure_render()

    # 1. Import 4 hard-surface props from sculta-3d GLBs
    col_ps, root_ps, meshes_ps = import_glb_prop("power_strip.glb", "Prop_PowerStrip", "Root_PowerStrip")
    col_pb, root_pb, meshes_pb = import_glb_prop("power_bank.glb", "Prop_PowerBank", "Root_PowerBank")
    col_ap, root_ap, meshes_ap = import_glb_prop("airpods_case.glb", "Prop_AirPodsCase", "Root_AirPodsCase")
    col_wb, root_wb, meshes_wb = import_glb_prop("water_bottle_2l.glb", "Prop_WaterBottle2L", "Root_WaterBottle2L")

    # 2. Upgrade materials & add textures
    # --- Power Strip ---
    mat_ps_white = make_pbr_mat("PowerStrip_ABS_White", (0.93, 0.93, 0.92), roughness=0.26, coat=0.2)
    mat_ps_boot = make_pbr_mat("PowerStrip_Boot", (0.87, 0.87, 0.86), roughness=0.45)
    mat_ps_chrome = make_pbr_mat("PowerStrip_Chrome", (0.85, 0.86, 0.88), metallic=0.95, roughness=0.20)
    mat_ps_sw_on = make_pbr_mat("PowerStrip_Switch_Glow", (0.98, 0.18, 0.03), roughness=0.22,
                                emission=(1.0, 0.22, 0.02), emission_strength=7.5)
    mat_ps_sw_off = make_pbr_mat("PowerStrip_Switch_Off", (0.42, 0.10, 0.08), roughness=0.35)
    mat_ad_white = make_pbr_mat("Adapter_Gloss_White", (0.96, 0.96, 0.97), roughness=0.18, coat=0.4)
    mat_ad_dark = make_pbr_mat("Adapter_Matte_Charcoal", (0.14, 0.15, 0.17), roughness=0.36)

    assign_mat_by_name_match(meshes_ps, [
        ("switch_main", mat_ps_sw_on),
        ("switches_on", mat_ps_sw_on),
        ("switch_glow", mat_ps_sw_on),
        ("switch_off", mat_ps_sw_off),
        ("switch_dark", mat_ps_sw_off),
        ("ground_clips", mat_ps_chrome),
        ("chrome", mat_ps_chrome),
        ("adapter_2", mat_ad_dark),
        ("adapter_dark", mat_ad_dark),
        ("adapter_1", mat_ad_white),
        ("adapter_3", mat_ad_white),
        ("adapter_white", mat_ad_white),
        ("cord_boot", mat_ps_boot),
        ("strip_body", mat_ps_white),
        ("strip_white", mat_ps_white),
    ])

    # Front label decal on power strip (-Y face at y = -0.0325, z = 0.017)
    mat_ps_lbl = make_image_decal_mat("PowerStrip_Front_Label", os.path.join(TEX_DIR, "power_strip_label.png"), roughness=0.35)
    add_decal_plane(
        "PowerStrip_Label_Decal", 0.14, 0.030, mat_ps_lbl, root_ps, col_ps,
        location=(0.0, -0.0329, 0.017),
        rotation=(math.radians(90), 0.0, 0.0),
    )

    # --- Power Bank ---
    mat_pb_slate = make_pbr_mat("PowerBank_Anodized_Slate", (0.12, 0.15, 0.21), metallic=0.68, roughness=0.36)
    mat_pb_btn = make_pbr_mat("PowerBank_Button", (0.24, 0.28, 0.34), metallic=0.72, roughness=0.28)
    mat_pb_port = make_pbr_mat("PowerBank_Port_Dark", (0.04, 0.04, 0.05), roughness=0.45)
    mat_pb_led = make_pbr_mat("PowerBank_LED_Cyan", (0.08, 0.98, 0.78), roughness=0.12,
                              emission=(0.08, 1.0, 0.80), emission_strength=9.5)

    assign_mat_by_name_match(meshes_pb, [
        ("led_dots", mat_pb_led),
        ("pb_led", mat_pb_led),
        ("port_inserts", mat_pb_port),
        ("port_dark", mat_pb_port),
        ("power_btn", mat_pb_btn),
        ("pb_btn", mat_pb_btn),
        ("pb_body", mat_pb_slate),
        ("pb_slate", mat_pb_slate),
    ])

    # Crisp 10000mAh graphic decal flush on top of power bank (match anodized metal specular)
    mat_pb_top = make_image_decal_mat("PowerBank_Top_Print", os.path.join(TEX_DIR, "power_bank_top.png"), roughness=0.36, metallic=0.65)
    add_decal_plane(
        "PowerBank_Top_Decal", 0.095, 0.0475, mat_pb_top, root_pb, col_pb,
        location=(-0.012, 0.0, 0.0162),
        rotation=(0.0, 0.0, 0.0),
    )

    # --- AirPods Case ---
    mat_ap_white = make_pbr_mat("AirPods_Ceramic_White", (0.97, 0.97, 0.98), roughness=0.07, coat=0.75, coat_rough=0.03)
    mat_ap_silver = make_pbr_mat("AirPods_Silver_Hinge", (0.86, 0.87, 0.90), metallic=0.98, roughness=0.14)
    mat_ap_led = make_pbr_mat("AirPods_LED_Green", (0.06, 0.98, 0.18), roughness=0.10,
                              emission=(0.08, 1.0, 0.20), emission_strength=11.0)

    assign_mat_by_name_match(meshes_ap, [
        ("status_led", mat_ap_led),
        ("led_green", mat_ap_led),
        ("rear_hinge", mat_ap_silver),
        ("port_ring", mat_ap_silver),
        ("silver_hinge", mat_ap_silver),
        ("case_body", mat_ap_white),
        ("ceramic_white", mat_ap_white),
    ])

    # --- 2L Water Bottle ---
    mat_pet = make_clear_pet_mat("WaterBottle_PET_Clear", tint=(0.93, 0.98, 1.0), base_alpha=0.08, edge_alpha=0.56, roughness=0.03)
    mat_water = make_clear_pet_mat("WaterBottle_Inner_Water", tint=(0.86, 0.96, 1.0), base_alpha=0.055, edge_alpha=0.32, roughness=0.015)
    mat_cap = make_pbr_mat("WaterBottle_Cap_Blue", (0.05, 0.34, 0.82), roughness=0.28, coat=0.25)
    mat_wb_lbl = make_image_decal_mat("WaterBottle_Korean_Label", os.path.join(TEX_DIR, "water_bottle_label.png"), roughness=0.24, use_alpha=False)

    assign_mat_by_name_match(meshes_wb, [
        ("label_band", mat_wb_lbl),
        ("bottle_label", mat_wb_lbl),
        ("bottle_cap", mat_cap),
        ("neck_ring", mat_cap),
        ("cap_blue", mat_cap),
        ("water_inner", mat_water),
        ("water_vol", mat_water),
        ("bottle_body", mat_pet),
        ("pet_clear", mat_pet),
    ])

    # Project cylindrical UV onto label_band so '맑은샘물 2L' wraps cleanly facing -Y
    water_mesh = None
    for m in meshes_wb:
        if "label_band" in m.name.lower():
            cylindrical_uv_wrap(m)
        if "water_inner" in m.name.lower() or "water_vol" in m.name.lower():
            water_mesh = m

    # Animatable rising water fill rig: keyframe Root_WaterBottle2L["fill_level"] (0.0 = empty .. 1.0 = full)
    if water_mesh is not None:
        z_min, z_max = 0.004, 0.252
        root_wb["fill_level"] = 0.84
        ui = root_wb.id_properties_ui("fill_level")
        ui.update(min=0.0, max=1.0, soft_min=0.0, soft_max=1.0, description="Water fill level (0=empty, 1=full)")

        bm_cut = bmesh.new()
        bmesh.ops.create_cube(bm_cut, size=1.0)
        # Scale cutter to 0.16 x 0.16 x 0.32 with its bottom face at local z = 0
        for v in bm_cut.verts:
            v.co.x *= 0.16
            v.co.y *= 0.16
            v.co.z = (v.co.z + 0.5) * 0.32
        cut_mesh = bpy.data.meshes.new("Water_Fill_Cutter_Mesh")
        bm_cut.to_mesh(cut_mesh)
        bm_cut.free()
        cutter = bpy.data.objects.new("Water_Fill_Cutter", cut_mesh)
        col_wb.objects.link(cutter)
        cutter.parent = root_wb
        cutter.location = (0.0, 0.0, z_min + 0.84 * (z_max - z_min))
        cutter.display_type = 'WIRE'
        cutter.hide_viewport = True
        cutter.hide_render = True

        # Non-scripted AVERAGE driver + linear GENERATOR modifier (works even without autoexec!)
        fc_z = cutter.driver_add("location", 2)
        drv_z = fc_z.driver
        drv_z.type = 'AVERAGE'
        var_z = drv_z.variables.new()
        var_z.name = "fill"
        var_z.targets[0].id = root_wb
        var_z.targets[0].data_path = '["fill_level"]'
        fmod = fc_z.modifiers.new('GENERATOR')
        fmod.mode = 'POLYNOMIAL'
        fmod.poly_order = 1
        fmod.coefficients = (z_min, z_max - z_min)

        # Boolean DIFFERENCE slices water_inner cleanly at a flat horizontal surface
        # At fill_level=0.0, cutter bottom sits at z=0.004 (< water bottom 0.006), cleanly emptying the bottle.
        mod_bool = water_mesh.modifiers.new(name="WaterFillSlice", type='BOOLEAN')
        mod_bool.operation = 'DIFFERENCE'
        mod_bool.solver = 'EXACT'
        mod_bool.object = cutter

        # Dispenser water stream cylinder: same water material, top at nozzle z_nozzle=0.42m,
        # bottom automatically stops 1mm ABOVE the rising water surface (zero overlap below surface!)
        z_nozzle = 0.420
        bm_st = bmesh.new()
        bmesh.ops.create_cone(
            bm_st, cap_ends=True, cap_tris=False, segments=20,
            radius1=0.0042, radius2=0.0048, depth=1.0
        )
        # Shift so top is at local z = 0.0 and bottom is at local z = -1.0
        for v in bm_st.verts:
            v.co.z -= 0.5
        st_mesh = bpy.data.meshes.new("Water_Stream_Mesh")
        bm_st.to_mesh(st_mesh)
        bm_st.free()
        for poly in st_mesh.polygons:
            poly.use_smooth = True
        stream = bpy.data.objects.new("Water_Stream", st_mesh)
        col_wb.objects.link(stream)
        stream.parent = root_wb
        stream.location = (0.0, 0.0, z_nozzle)
        stream.data.materials.append(mat_water)

        # Non-scripted driver: scale.z = (z_nozzle - (z_min + 0.001)) - (z_max - z_min) * fill_level
        fc_st = stream.driver_add("scale", 2)
        drv_st = fc_st.driver
        drv_st.type = 'AVERAGE'
        var_st = drv_st.variables.new()
        var_st.name = "fill"
        var_st.targets[0].id = root_wb
        var_st.targets[0].data_path = '["fill_level"]'
        fmod_st = fc_st.modifiers.new('GENERATOR')
        fmod_st.mode = 'POLYNOMIAL'
        fmod_st.poly_order = 1
        fmod_st.coefficients = (z_nozzle - (z_min + 0.001), -(z_max - z_min))

        # Hidden by default while cap is on in the prop pack; unhide (+ hide bottle_cap) when pouring!
        stream.hide_viewport = True
        stream.hide_render = True

    # 3. Build organic Boxer Briefs + Soap Foam prop
    col_uw, root_uw = build_boxer_briefs_and_foam()

    # 4. Arrange all 5 props cleanly in the studio showcase (realistic scale, clear separation)
    # 2L Water Bottle: back-left
    root_wb.location = (-0.24, 0.08, 0.0)
    root_wb.rotation_euler = (0.0, 0.0, math.radians(-14))

    # Power Strip: center-back
    root_ps.location = (0.02, 0.09, 0.0)
    root_ps.rotation_euler = (0.0, 0.0, math.radians(-6))

    # Power Bank: front-left-center (USB-C +X port facing toward the power strip / right)
    root_pb.location = (-0.09, -0.10, 0.0)
    root_pb.rotation_euler = (0.0, 0.0, math.radians(16))

    # AirPods Case: front-center-right, lying flat on its back so green LED faces UP & bottom port faces power strip
    root_ap.location = (0.055, -0.115, 0.011)
    root_ap.rotation_euler = (math.radians(-90), 0.0, math.radians(172))

    # Boxer Briefs + Soap Foam: right side (well separated from coiled cable)
    root_uw.location = (0.29, -0.01, 0.0)
    root_uw.rotation_euler = (0.0, 0.0, math.radians(-12))

    bpy.context.view_layer.update()

    # 5. Add 3 curved flexible USB charging cables + main AC power cord to Prop_PowerStrip
    mat_cable_white = make_pbr_mat("Cable_Jacket_White", (0.93, 0.93, 0.94), roughness=0.40)
    mat_cable_dark = make_pbr_mat("Cable_Jacket_Dark", (0.14, 0.15, 0.17), roughness=0.44)
    mat_plug_white = make_pbr_mat("Plug_Boot_White", (0.95, 0.95, 0.96), roughness=0.28)
    mat_plug_dark = make_pbr_mat("Plug_Boot_Dark", (0.16, 0.17, 0.19), roughness=0.35)

    # Helper to transform prop-local point to world space
    def ps_world(x, y, z):
        return root_ps.matrix_world @ Vector((x, y, z))

    def pb_world(x, y, z):
        return root_pb.matrix_world @ Vector((x, y, z))

    def ap_world(x, y, z):
        return root_ap.matrix_world @ Vector((x, y, z))

    # Cable 1 (White): Adapter 1 top port (-0.064, 0.008, 0.075) -> Power Bank USB-C port (0.0675, -0.012, 0.008)
    c1_start = ps_world(-0.064, 0.008, 0.077)
    c1_end = pb_world(0.070, -0.012, 0.008)
    c1_dir_end = (pb_world(0.060, -0.012, 0.008) - pb_world(0.075, -0.012, 0.008)).normalized()
    c1_pts = [
        c1_start,
        c1_start + Vector((-0.01, -0.02, 0.032)),
        Vector((-0.095, 0.01, 0.016)),
        Vector((-0.025, -0.035, 0.004)),
        c1_end - c1_dir_end * 0.024,
        c1_end,
    ]
    add_bezier_cable(
        "Cable_1_ToPowerBank", c1_pts, 0.0018, mat_cable_white, col_ps, root_ps,
        add_plugs=True, plug_start_dir=(0, 0, -1), plug_end_dir=c1_dir_end, plug_mat=mat_plug_white
    )

    # Cable 2 (Dark Gray): Adapter 2 top port (-0.016, 0.008, 0.081) -> AirPods Case bottom port (0, 0, 0)
    c2_start = ps_world(-0.016, 0.008, 0.083)
    c2_end = ap_world(0.0, 0.0, -0.003)
    c2_dir_end = (ap_world(0.0, 0.0, 0.010) - ap_world(0.0, 0.0, -0.010)).normalized()
    c2_pts = [
        c2_start,
        c2_start + Vector((0.008, -0.025, 0.032)),
        Vector((0.025, 0.005, 0.012)),
        Vector((0.048, -0.045, 0.004)),
        c2_end - c2_dir_end * 0.022,
        c2_end,
    ]
    add_bezier_cable(
        "Cable_2_ToAirPods", c2_pts, 0.0017, mat_cable_dark, col_ps, root_ps,
        add_plugs=True, plug_start_dir=(0, 0, -1), plug_end_dir=c2_dir_end, plug_mat=mat_plug_dark
    )

    # Cable 3 (White): Adapter 3 top port (0.032, 0.008, 0.072) -> neat coiled spare phone-charging USB-C end
    c3_start = ps_world(0.032, 0.008, 0.074)
    coil_cx, coil_cy = 0.125, -0.068
    c3_pts = [
        c3_start,
        c3_start + Vector((0.022, -0.022, 0.028)),
        Vector((0.095, 0.015, 0.014)),
        Vector((coil_cx + 0.022, coil_cy + 0.026, 0.003)),
        Vector((coil_cx + 0.032, coil_cy - 0.006, 0.0025)),
        Vector((coil_cx + 0.006, coil_cy - 0.028, 0.0025)),
        Vector((coil_cx - 0.022, coil_cy - 0.012, 0.0035)),
        Vector((coil_cx - 0.014, coil_cy + 0.018, 0.0045)),
        Vector((coil_cx + 0.012, coil_cy + 0.016, 0.0050)),
        Vector((coil_cx + 0.018, coil_cy - 0.008, 0.0040)),
    ]
    c3_dir_end = (c3_pts[-1] - c3_pts[-2]).normalized()
    add_bezier_cable(
        "Cable_3_SpareCoiled", c3_pts, 0.0018, mat_cable_white, col_ps, root_ps,
        add_plugs=True, plug_start_dir=(0, 0, -1), plug_end_dir=c3_dir_end, plug_mat=mat_plug_white
    )

    # Main thick white AC power cord exiting cord_boot (+X end of power strip)
    ac_start = ps_world(0.137, 0.0, 0.016)
    ac_pts = [
        ac_start,
        ac_start + Vector((0.045, 0.005, -0.006)),
        ac_start + Vector((0.095, 0.055, -0.012)),
        ac_start + Vector((0.155, 0.145, -0.012)),
    ]
    add_bezier_cable(
        "PowerStrip_AC_Cord", ac_pts, 0.0042, mat_cable_white, col_ps, root_ps,
        add_plugs=False
    )

    # 6. Setup Studio Lighting & Camera
    setup_studio_and_camera()

    # 7. Pack all external images & save ep03_props.blend
    bpy.ops.file.pack_all()
    os.makedirs(os.path.dirname(BLEND_OUT), exist_ok=True)
    bpy.ops.wm.save_as_mainfile(filepath=BLEND_OUT)
    print("Saved blend:", BLEND_OUT)

    # 8. Render studio QA preview
    os.makedirs(os.path.dirname(PREVIEW_OUT), exist_ok=True)
    bpy.context.scene.render.filepath = PREVIEW_OUT
    bpy.ops.render.render(write_still=True)
    print("Rendered preview:", PREVIEW_OUT)


if __name__ == "__main__":
    main()
