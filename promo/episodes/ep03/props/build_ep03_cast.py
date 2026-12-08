"""Build EP03 cast character: Extra_yellow wearing a realistic all-black Korean polyester gym uniform.

Proper seamless garment pipeline (no blocky stacked cylinders!):
- Extracts continuous manifold T-shirt (torso + shoulders + short sleeves) and continuous
  manifold 5-bu shorts (waist + natural Y-crotch + wide relaxed legs) from Extra_yellow_Body.
- Subdivides + relaxes/smooths into natural draped polyester silhouettes (U-shaped crewneck
  with ribbed collar, smooth sloped shoulders, relaxed straight hem, wide above-knee shorts).
- Deep matte-satin black polyester material matching reference photo (#16171a).
- Subdivided WATCH COACH logo decals shrinkwrapped flush onto center chest & left shorts hem
  (extracted from promo/parts/detail_info_main_sign/sign.json.gz).
"""
import math
import os
import subprocess
import bpy
import bmesh
from mathutils import Vector, Matrix

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, "..", "..", "..", ".."))
CAST_SRC = os.path.join(REPO_ROOT, "promo", "cast", "cast_library.blend")
SIGN_SRC = os.path.join(REPO_ROOT, "promo", "parts", "detail_info_main_sign", "sign.json.gz")
TEX_DIR = os.path.join(SCRIPT_DIR, "tex")
BLEND_OUT = os.path.join(SCRIPT_DIR, "extra_yellow_uniform.blend")
PREVIEW_OUT = os.path.join(REPO_ROOT, "work", "extra_yellow_uniform_preview.png")


def extract_watchcoach_sign_logo():
    """Rasterize the exact WATCH COACH info-sign lettering (material slot 5) from sign.json.gz."""
    os.makedirs(TEX_DIR, exist_ok=True)
    path = os.path.join(TEX_DIR, "watchcoach_sign_logo.png")
    if os.path.exists(path):
        return path
    code = f"""
import gzip, json
from PIL import Image, ImageDraw
with gzip.open(r"{SIGN_SRC}", "rt", encoding="utf-8") as f:
    data = json.load(f)
verts, faces, mats = data["vertices"], data["faces"], data["material"]
front_tris, xs, ys = [], [], []
for tri, m in zip(faces, mats):
    if m == 5:
        pts = [verts[i] for i in tri]
        if all(p[2] > 81.5 for p in pts):
            front_tris.append([(p[0], p[1]) for p in pts])
            for p in pts:
                xs.append(p[0]); ys.append(p[1])
x0, x1, y0, y1 = min(xs), max(xs), min(ys), max(ys)
pad = 22.0
w_mm, h_mm = (x1 - x0) + 2 * pad, (y1 - y0) + 2 * pad
W = 1024
H = max(64, int(round(W * h_mm / w_mm)))
im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
d = ImageDraw.Draw(im)
sx, sy = (W - 1) / w_mm, (H - 1) / h_mm
for t in front_tris:
    poly = [((px - (x0 - pad)) * sx, (H - 1) - (py - (y0 - pad)) * sy) for px, py in t]
    d.polygon(poly, fill=(246, 248, 250, 255))
im.save(r"{path}")
"""
    subprocess.run(["python", "-c", code], check=True)
    return path


def make_deep_polyester_mat(name, base_rgb=(0.011, 0.012, 0.014), rough=0.78, sheen=0.14):
    """Deep black functional Korean polyester fabric with subtle knit micro-bump."""
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    bsdf = nt.nodes.get("Principled BSDF")
    bsdf.inputs["Base Color"].default_value = (*base_rgb, 1.0)
    bsdf.inputs["Roughness"].default_value = rough
    if "Specular IOR Level" in bsdf.inputs:
        bsdf.inputs["Specular IOR Level"].default_value = 0.14
    if "Sheen Weight" in bsdf.inputs:
        bsdf.inputs["Sheen Weight"].default_value = sheen

    tc = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 420.0
    noise.inputs["Detail"].default_value = 6.0
    noise.inputs["Roughness"].default_value = 0.65

    bump = nt.nodes.new("ShaderNodeBump")
    bump.inputs["Strength"].default_value = 0.045
    bump.inputs["Distance"].default_value = 0.002

    nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
    nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    return mat


def build_seamless_garment(body_obj, arm_obj, name, cut_planes, post_deform_fn, col,
                           subdiv_levels=2, smooth_iters=14, thick_m=0.0032):
    """Create a seamless, draped garment from body_obj via planar bisects + Subsurf + Smooth + custom drape."""
    g = body_obj.copy()
    g.data = body_obj.data.copy()
    g.name = name
    g.data.name = name + "_Mesh"
    col.objects.link(g)

    for mod in list(g.modifiers):
        g.modifiers.remove(mod)

    bm = bmesh.new()
    bm.from_mesh(g.data)
    mw = g.matrix_world
    mw_inv = mw.inverted()

    for p_co, p_no, clear_in, clear_out, region_fn in cut_planes:
        l_co = mw_inv @ Vector(p_co)
        l_no = (mw_inv.to_3x3() @ Vector(p_no)).normalized()
        if region_fn is None:
            geom = list(bm.verts) + list(bm.edges) + list(bm.faces)
        else:
            sel_v = {v for v in bm.verts if region_fn(mw @ v.co)}
            sel_f = [f for f in bm.faces if any(v in sel_v for v in f.verts)]
            sel_e = {e for f in sel_f for e in f.edges}
            sel_v2 = {v for f in sel_f for v in f.verts}
            geom = list(sel_v2) + list(sel_e) + sel_f
        if geom:
            bmesh.ops.bisect_plane(
                bm, geom=geom, plane_co=l_co, plane_no=l_no,
                clear_inner=clear_in, clear_outer=clear_out
            )

    loose = [v for v in bm.verts if not v.link_faces]
    if loose:
        bmesh.ops.delete(bm, geom=loose, context='VERTS')

    # Keep only the largest connected island (removes any tiny chin/neck stray speck)
    visited = set()
    islands = []
    for v in bm.verts:
        if v in visited:
            continue
        stack, comp = [v], []
        visited.add(v)
        while stack:
            cur = stack.pop()
            comp.append(cur)
            for e in cur.link_edges:
                ov = e.other_vert(cur)
                if ov not in visited:
                    visited.add(ov)
                    stack.append(ov)
        islands.append(comp)
    if len(islands) > 1:
        islands.sort(key=len, reverse=True)
        drop_v = [v for isl in islands[1:] for v in isl]
        bmesh.ops.delete(bm, geom=drop_v, context='VERTS')

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    bm.to_mesh(g.data)
    bm.free()

    # Subdivide + smooth to convert faceted body into smooth, natural draped fabric!
    bpy.context.view_layer.objects.active = g
    g.select_set(True)

    sub = g.modifiers.new("Subsurf", 'SUBSURF')
    sub.levels = subdiv_levels
    sub.render_levels = subdiv_levels
    bpy.ops.object.modifier_apply(modifier=sub.name)

    sm = g.modifiers.new("SmoothDrape", 'SMOOTH')
    sm.factor = 0.5
    sm.iterations = smooth_iters
    sm.use_z = False
    bpy.ops.object.modifier_apply(modifier=sm.name)

    # Apply custom garment shaping (relaxed drape, U-neckline dip, loose hem/sleeves/legs)
    bm = bmesh.new()
    bm.from_mesh(g.data)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    post_deform_fn(bm, mw, mw_inv)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    bm.to_mesh(g.data)
    bm.free()

    # Light final smooth pass after drape shaping
    sm2 = g.modifiers.new("SmoothFinal", 'SMOOTH')
    sm2.factor = 0.45
    sm2.iterations = 5
    sm2.use_z = False
    bpy.ops.object.modifier_apply(modifier=sm2.name)

    # Smooth shading
    for p in g.data.polygons:
        p.use_smooth = True

    # Transfer clean 52-bone weights from body_obj
    g.vertex_groups.clear()
    for vg in body_obj.vertex_groups:
        g.vertex_groups.new(name=vg.name)
    dt = g.modifiers.new("Weights", 'DATA_TRANSFER')
    dt.object = body_obj
    dt.use_vert_data = True
    dt.data_types_verts = {'VGROUP_WEIGHTS'}
    dt.vert_mapping = 'POLYINTERP_NEAREST'
    bpy.ops.object.modifier_apply(modifier=dt.name)
    g.select_set(False)

    # Bind armature + thin fabric solidify
    arm_mod = g.modifiers.new("Armature", 'ARMATURE')
    arm_mod.object = arm_obj

    sol = g.modifiers.new("FabricThickness", 'SOLIDIFY')
    sol.thickness = thick_m / max(arm_obj.scale.x, 1e-4)
    sol.offset = 1.0
    sol.use_rim = True

    g.data.materials.clear()
    return g


def build_tshirt(body_obj, arm_obj, col):
    """Seamless relaxed black polyester crewneck T-shirt with U-neck & natural loose sleeves."""
    # Get upperarm bone axes for clean perpendicular sleeve cuts (~17cm down from shoulder)
    sleeve_planes = []
    for side, sgn in (("l", 1.0), ("r", -1.0)):
        b = arm_obj.data.bones[f"upperarm_{side}"]
        p_head = arm_obj.matrix_world @ b.head_local
        p_tail = arm_obj.matrix_world @ b.tail_local
        axis = (p_tail - p_head).normalized()
        cut_pt = p_head + axis * 0.170
        # Only bisect arm geometry (never touch torso!)
        sleeve_planes.append((cut_pt, axis, False, True, lambda p, s=sgn: p.x * s > 0.19))

    # Clean crewneck opening + straight bottom hem covering shorts waistband
    neck_no = Vector((0.0, 0.22, 1.0)).normalized()
    cut_planes = [
        ((0.0, 0.0, 0.935), (0.0, 0.0, 1.0), True, False, None),   # straight bottom hem
        ((0.0, -0.075, 1.508), neck_no, False, True, None),        # natural crewneck opening
        *sleeve_planes,
    ]

    def drape_tee(bm, mw, mw_inv):
        # Precompute actual upperarm bone segments so sleeve outward direction is 100% exact!
        arm_segs = {}
        for side, sgn in (("l", 1.0), ("r", -1.0)):
            b = arm_obj.data.bones[f"upperarm_{side}"]
            arm_segs[sgn] = (arm_obj.matrix_world @ b.head_local, arm_obj.matrix_world @ b.tail_local)

        for v in bm.verts:
            wp = mw @ v.co
            wn = (mw.to_3x3() @ v.normal).normalized()
            if abs(wp.x) > 0.17:
                p0, p1 = arm_segs[1.0 if wp.x > 0 else -1.0]
                d = p1 - p0
                t = max(0.0, min(1.0, (wp - p0).dot(d) / max(d.length_squared, 1e-6)))
                ref_pt = p0 + d * t
            else:
                ref_pt = Vector((0.0, -0.100, wp.z))
            if (wp - ref_pt).dot(wn) < 0:
                wn = -wn
            # Generous base clearance so body never pokes through anywhere
            push = 0.024
            # Relax waist & hip (z = 0.935..1.28) into a straight regular-fit T-shirt drape over shorts!
            if 0.935 <= wp.z <= 1.28 and abs(wp.x) < 0.22:
                waist_t = 1.0 - abs(wp.z - 1.08) / 0.22
                waist_t = max(0.0, waist_t)
                push += 0.032 * waist_t
                if wp.z < 1.05:
                    push += 0.016 * (1.05 - wp.z) / 0.115
            # Loosen short-sleeve cuffs gently around upper arms
            if abs(wp.x) > 0.18:
                arm_t = min(1.0, (abs(wp.x) - 0.18) / 0.15)
                push += 0.022 * arm_t
                wp.z -= 0.006 * arm_t
            # Subtle organic fabric drape ripple near lower hem (keeps it looking like real cloth!)
            if wp.z < 1.15 and abs(wp.x) < 0.22:
                ang = math.atan2(wp.y + 0.105, wp.x)
                hem_t = max(0.0, (1.15 - wp.z) / 0.22)
                push += 0.0028 * hem_t * math.sin(ang * 5.0 + 0.6)
            wp = wp + wn * push
            v.co = mw_inv @ wp

    return build_seamless_garment(
        body_obj, arm_obj, "Extra_yellow_Uniform_Tee",
        cut_planes=cut_planes, post_deform_fn=drape_tee, col=col,
        subdiv_levels=2, smooth_iters=16, thick_m=0.0032
    )


def build_shorts(body_obj, arm_obj, col):
    """Seamless relaxed black polyester 5-bu gym shorts with natural Y-inseam & wide legs."""
    cut_planes = [
        ((0.0, 0.0, 0.565), (0.0, 0.0, 1.0), True, False, None),   # clean above-knee cuffs
        ((0.0, 0.0, 1.020), (0.0, 0.0, 1.0), False, True, None),   # elastic waistband top
        ((0.36, 0.0, 0.80), (1.0, 0.0, 0.0), False, True, None),   # guard against hands/wrists
        ((-0.36, 0.0, 0.80), (1.0, 0.0, 0.0), True, False, None),
    ]

    def drape_shorts(bm, mw, mw_inv):
        for v in bm.verts:
            wp = mw @ v.co
            wn = (mw.to_3x3() @ v.normal).normalized()
            # Keep waist tucked under tee, flare leg openings gently outward (relaxed A-line 5-bu!)
            if wp.z > 0.94:
                push = 0.018
            else:
                leg_t = max(0.0, min(1.0, (0.94 - wp.z) / 0.375))
                push = 0.022 + 0.026 * leg_t
                # Subtle natural cloth fold on relaxed thighs
                ang = math.atan2(wp.y + 0.095, wp.x - (0.11 if wp.x > 0 else -0.11))
                push += 0.0022 * leg_t * math.sin(ang * 4.0)
            wp = wp + wn * push
            v.co = mw_inv @ wp

    return build_seamless_garment(
        body_obj, arm_obj, "Extra_yellow_Uniform_Shorts",
        cut_planes=cut_planes, post_deform_fn=drape_shorts, col=col,
        subdiv_levels=2, smooth_iters=18, thick_m=0.0032
    )


def add_curved_logo(name, target_obj, arm_obj, parent_bone, center_xz, width_m, mat_logo, col):
    """Create a subdivided quad and Shrinkwrap it cleanly onto target_obj so it hugs curved fabric!"""
    tex_img = None
    for n in mat_logo.node_tree.nodes:
        if n.type == 'TEX_IMAGE' and n.image:
            tex_img = n.image
            break
    aspect = (tex_img.size[0] / max(tex_img.size[1], 1)) if tex_img else 9.0
    h_m = width_m / aspect

    bm = bmesh.new()
    nx, nz = 16, 4
    verts = []
    for iz in range(nz + 1):
        row = []
        vz = center_xz[1] + (iz / nz - 0.5) * h_m
        for ix in range(nx + 1):
            vx = center_xz[0] + (ix / nx - 0.5) * width_m
            row.append(bm.verts.new((vx, -0.35, vz)))
        verts.append(row)
    uv = bm.loops.layers.uv.verify()
    for iz in range(nz):
        for ix in range(nx):
            f = bm.faces.new((verts[iz][ix], verts[iz][ix + 1], verts[iz + 1][ix + 1], verts[iz + 1][ix]))
            uvs = [
                (ix / nx, iz / nz),
                ((ix + 1) / nx, iz / nz),
                ((ix + 1) / nx, (iz + 1) / nz),
                (ix / nx, (iz + 1) / nz),
            ]
            for loop, co in zip(f.loops, uvs):
                loop[uv].uv = co
    mesh = bpy.data.meshes.new(name + "_Mesh")
    bm.to_mesh(mesh)
    bm.free()
    for p in mesh.polygons:
        p.use_smooth = True

    obj = bpy.data.objects.new(name, mesh)
    col.objects.link(obj)
    obj.data.materials.append(mat_logo)

    # Project along +Y onto the garment surface so it curves 100% flush with zero clipping!
    bpy.context.view_layer.objects.active = obj
    obj.select_set(True)
    sw = obj.modifiers.new("HugFabric", 'SHRINKWRAP')
    sw.target = target_obj
    sw.wrap_method = 'PROJECT'
    sw.use_project_y = True
    sw.use_positive_direction = True
    sw.use_negative_direction = False
    sw.offset = 0.0022
    bpy.ops.object.modifier_apply(modifier=sw.name)

    # Transfer bone weights from target_obj so logo deforms seamlessly with fabric!
    for vg in target_obj.vertex_groups:
        obj.vertex_groups.new(name=vg.name)
    dt = obj.modifiers.new("Weights", 'DATA_TRANSFER')
    dt.object = target_obj
    dt.use_vert_data = True
    dt.data_types_verts = {'VGROUP_WEIGHTS'}
    dt.vert_mapping = 'POLYINTERP_NEAREST'
    bpy.ops.object.modifier_apply(modifier=dt.name)
    obj.select_set(False)

    obj.parent = arm_obj
    obj.matrix_parent_inverse = arm_obj.matrix_world.inverted()
    arm_mod = obj.modifiers.new("Armature", 'ARMATURE')
    arm_mod.object = arm_obj
    return obj


def main():
    logo_path = extract_watchcoach_sign_logo()

    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene

    with bpy.data.libraries.load(CAST_SRC, link=False) as (data_from, data_to):
        data_to.objects = ["Extra_yellow", "Extra_yellow_Body"]

    col = bpy.data.collections.new("Cast_Yellow_Uniform")
    scene.collection.children.link(col)

    arm, body = None, None
    for ob in data_to.objects:
        if ob is None:
            continue
        col.objects.link(ob)
        if ob.type == 'ARMATURE':
            arm = ob
        elif ob.type == 'MESH':
            body = ob

    arm.location = (0.0, 0.0, 0.0)
    arm.rotation_euler = (0.0, 0.0, 0.0)
    if arm.animation_data:
        arm.animation_data_clear()
    for pb in arm.pose.bones:
        pb.location = (0.0, 0.0, 0.0)
        pb.rotation_quaternion = (1.0, 0.0, 0.0, 0.0)
        pb.rotation_euler = (0.0, 0.0, 0.0)
        pb.scale = (1.0, 1.0, 1.0)
    body.parent = arm
    body.matrix_parent_inverse.identity()
    bpy.context.view_layer.update()

    # Deep matte-satin black polyester top & bottom
    mat_black_tee = make_deep_polyester_mat("GymUniform_PolyBlack_Tee", (0.011, 0.012, 0.014), rough=0.76, sheen=0.14)
    mat_black_shorts = make_deep_polyester_mat("GymUniform_PolyBlack_Shorts", (0.009, 0.010, 0.012), rough=0.80, sheen=0.12)

    tee = build_tshirt(body, arm, col)
    tee.data.materials.append(mat_black_tee)

    shorts = build_shorts(body, arm, col)
    shorts.data.materials.append(mat_black_shorts)

    # Crisp white WATCH COACH logo material (exact info-sign lettering!)
    mat_logo = bpy.data.materials.new("GymUniform_WatchCoach_Logo")
    mat_logo.use_nodes = True
    if hasattr(mat_logo, "surface_render_method"):
        mat_logo.surface_render_method = 'BLENDED'
    nt = mat_logo.node_tree
    bsdf = nt.nodes.get("Principled BSDF")
    bsdf.inputs["Roughness"].default_value = 0.65
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(logo_path)
    nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    nt.links.new(tex.outputs["Alpha"], bsdf.inputs["Alpha"])

    # Shrinkwrap both logos flush onto curved fabric!
    add_curved_logo("Extra_yellow_Chest_Logo", tee, arm, "spine_02", (0.0, 1.315), 0.200, mat_logo, col)
    add_curved_logo("Extra_yellow_Shorts_Logo", shorts, arm, "thigh_l", (0.165, 0.635), 0.068, mat_logo, col)

    # Studio floor + lighting + camera
    bm_f = bmesh.new()
    bmesh.ops.create_grid(bm_f, x_segments=1, y_segments=1, size=4.0)
    fmesh = bpy.data.meshes.new("StudioFloor_Mesh")
    bm_f.to_mesh(fmesh)
    bm_f.free()
    floor = bpy.data.objects.new("StudioFloor", fmesh)
    scene.collection.objects.link(floor)
    floor.data.materials.append(make_deep_polyester_mat("StudioFloor_Mat", (0.36, 0.38, 0.41), rough=0.88, sheen=0.0))

    def add_light(name, pos, tgt, energy, size, col_rgb=(1.0, 1.0, 1.0)):
        ld = bpy.data.lights.new(name, 'AREA')
        ld.energy = energy
        ld.size = size
        ld.color = col_rgb
        lo = bpy.data.objects.new(name, ld)
        scene.collection.objects.link(lo)
        lo.location = pos
        lo.rotation_euler = (Vector(tgt) - lo.location).to_track_quat('-Z', 'Y').to_euler()

    add_light("Key", (1.6, -2.5, 2.4), (0, -0.1, 1.05), 210, 1.4, (1.0, 0.98, 0.95))
    add_light("Fill", (-1.8, -1.7, 1.6), (0, -0.1, 1.0), 80, 2.0, (0.88, 0.94, 1.0))
    add_light("Rim", (0.2, 2.2, 2.3), (0, -0.1, 1.15), 160, 1.2, (1.0, 1.0, 1.0))

    cam_d = bpy.data.cameras.new("PreviewCam")
    cam_d.lens = 52
    cam = bpy.data.objects.new("PreviewCam", cam_d)
    scene.collection.objects.link(cam)
    cam.location = (0.68, -2.75, 1.08)
    cam.rotation_euler = (Vector((0.0, -0.10, 0.96)) - cam.location).to_track_quat('-Z', 'Y').to_euler()
    scene.camera = cam

    world = bpy.data.worlds.new("StudioWorld")
    scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    bg.inputs[0].default_value = (0.30, 0.32, 0.35, 1.0)
    bg.inputs[1].default_value = 0.70

    scene.render.engine = 'BLENDER_EEVEE'
    scene.eevee.taa_render_samples = 24
    scene.view_settings.view_transform = 'AgX'
    scene.view_settings.exposure = -0.25
    scene.render.resolution_x = 768
    scene.render.resolution_y = 1024
    scene.render.filepath = PREVIEW_OUT

    bpy.ops.file.pack_all()
    bpy.ops.wm.save_as_mainfile(filepath=BLEND_OUT, compress=True, relative_remap=False)
    bpy.ops.render.render(write_still=True)
    print("Saved:", BLEND_OUT, "and", PREVIEW_OUT)


if __name__ == "__main__":
    main()
