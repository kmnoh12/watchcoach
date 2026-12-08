"""Build EP03 cast character: Extra_yellow wearing an all-black Korean polyester gym uniform (no cap/headset).

Matches the uploaded reference:
- All-black functional polyester crewneck short-sleeve T-shirt (clean relaxed straight drape,
  ribbed crewneck collar, loose open sleeves, crisp white WATCH COACH chest logo extracted from
  promo/parts/detail_info_main_sign/sign.json.gz)
- All-black functional polyester relaxed 5-bu gym shorts (elastic waistband, wide loose legs
  above the knee, small mint woven side tab, crisp white WATCH COACH logo on left lower hem)
- 52-bone weights transferred cleanly from Extra_yellow_Body.
"""
import gzip
import json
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
    code = f"""
import gzip, json
from PIL import Image, ImageDraw
with gzip.open(r"{SIGN_SRC}", "rt", encoding="utf-8") as f:
    data = json.load(f)
verts = data["vertices"]
faces = data["faces"]
mats = data["material"]
front_tris = []
xs, ys = [], []
for tri, m in zip(faces, mats):
    if m == 5:
        pts = [verts[i] for i in tri]
        if all(p[2] > 81.5 for p in pts):
            front_tris.append([(p[0], p[1]) for p in pts])
            for p in pts:
                xs.append(p[0]); ys.append(p[1])
x0, x1 = min(xs), max(xs)
y0, y1 = min(ys), max(ys)
pad = 22.0
w_mm = (x1 - x0) + 2 * pad
h_mm = (y1 - y0) + 2 * pad
W = 1024
H = max(64, int(round(W * h_mm / w_mm)))
im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
d = ImageDraw.Draw(im)
sx = (W - 1) / w_mm
sy = (H - 1) / h_mm
for t in front_tris:
    poly = [((px - (x0 - pad)) * sx, (H - 1) - (py - (y0 - pad)) * sy) for px, py in t]
    d.polygon(poly, fill=(245, 247, 250, 255))
im.save(r"{path}")
print("Extracted logo:", im.size, "tris:", len(front_tris))
"""
    subprocess.run(["python", "-c", code], check=True)
    return path


def make_polyester_mat(name, base_rgb=(0.028, 0.030, 0.034), rough=0.72, sheen=0.18):
    """Smooth matte-satin Korean functional polyester gym-uniform fabric."""
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    bsdf = nt.nodes.get("Principled BSDF")
    bsdf.inputs["Roughness"].default_value = rough
    if "Sheen Weight" in bsdf.inputs:
        bsdf.inputs["Sheen Weight"].default_value = sheen
    if "Specular IOR Level" in bsdf.inputs:
        bsdf.inputs["Specular IOR Level"].default_value = 0.28

    tc = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 320.0
    noise.inputs["Detail"].default_value = 6.0
    noise.inputs["Roughness"].default_value = 0.6

    mr = nt.nodes.new("ShaderNodeMapRange")
    mr.inputs["From Min"].default_value = 0.35
    mr.inputs["From Max"].default_value = 0.65
    mr.inputs["To Min"].default_value = 0.0
    mr.inputs["To Max"].default_value = 0.22

    mix = nt.nodes.new("ShaderNodeMix")
    mix.data_type = 'RGBA'
    mix.inputs[6].default_value = (*base_rgb, 1.0)
    mix.inputs[7].default_value = (base_rgb[0] * 1.45, base_rgb[1] * 1.45, base_rgb[2] * 1.45, 1.0)

    nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], mr.inputs["Value"])
    nt.links.new(mr.outputs["Result"], mix.inputs[0])
    nt.links.new(mix.outputs[2], bsdf.inputs["Base Color"])
    return mat


def _ellipse_ring(bm, cx, cy, z, rx, ry, segs=28, sq=0.15):
    """Soft superellipse ring (slightly boxy/natural like a real T-shirt drape)."""
    verts = []
    for i in range(segs):
        a = 2.0 * math.pi * i / segs
        ca, sa = math.cos(a), math.sin(a)
        # Mild squircle blend for natural flat front/back chest drape
        p = 2.0 + sq * 2.0
        sx = math.copysign(abs(ca) ** (2.0 / p), ca)
        sy = math.copysign(abs(sa) ** (2.0 / p), sa)
        verts.append(bm.verts.new((cx + rx * sx, cy + ry * sy, z)))
    return verts


def _loft_rings(bm, rings):
    n = len(rings[0])
    for r0, r1 in zip(rings[:-1], rings[1:]):
        for i in range(n):
            j = (i + 1) % n
            bm.faces.new((r0[i], r0[j], r1[j], r1[i]))


def build_polyester_tshirt(arm_obj, col):
    """Build a clean relaxed all-black Korean polyester crewneck T-shirt centered on Extra_yellow's real torso."""
    bm = bmesh.new()
    segs = 32

    # Measured Extra_yellow_Body torso cy: -0.108 (waist) .. -0.100 (chest) .. -0.066 (neck)
    # y front reaches -0.229 at chest, back reaches +0.039 -> ry ~ 0.148 around cy=-0.102 gives clean clearance!
    torso_spec = [
        # (z, rx, ry, cy, sq)
        (0.915, 0.218, 0.148, -0.108, 0.18),  # hangs cleanly OVER shorts waistband
        (0.995, 0.214, 0.146, -0.109, 0.18),  # hip level
        (1.095, 0.210, 0.144, -0.112, 0.18),  # waist (straight relaxed fit)
        (1.205, 0.214, 0.148, -0.108, 0.20),  # lower chest
        (1.315, 0.222, 0.152, -0.100, 0.22),  # full chest
        (1.415, 0.232, 0.148, -0.092, 0.18),  # upper chest / shoulder line
        (1.482, 0.216, 0.130, -0.078, 0.12),  # full shoulder coverage
        (1.522, 0.104, 0.092, -0.066, 0.05),  # crewneck opening
    ]
    rings = [_ellipse_ring(bm, 0.0, cy, z, rx, ry, segs, sq) for (z, rx, ry, cy, sq) in torso_spec]
    _loft_rings(bm, rings)

    # Ribbed crewneck collar rim
    collar_spec = [
        (1.512, 0.108, 0.095, -0.066),
        (1.534, 0.100, 0.088, -0.066),
        (1.536, 0.087, 0.077, -0.066),
        (1.515, 0.085, 0.075, -0.066),
    ]
    c_rings = [_ellipse_ring(bm, 0.0, cy, z, rx, ry, segs, 0.04) for (z, rx, ry, cy) in collar_spec]
    _loft_rings(bm, c_rings)

    # Smooth set-in short sleeves following upperarm_l/r cleanly (tucked flush into shoulder!)
    for side in ("l", "r"):
        b = arm_obj.data.bones[f"upperarm_{side}"]
        p_head = arm_obj.matrix_world @ b.head_local
        p_tail = arm_obj.matrix_world @ b.tail_local
        axis = (p_tail - p_head).normalized()
        ref = Vector((0.0, 0.0, 1.0)) if abs(axis.z) < 0.9 else Vector((0.0, 1.0, 0.0))
        u_vec = axis.cross(ref).normalized()
        v_vec = axis.cross(u_vec).normalized()

        s_segs = 24
        sleeve_stations = [
            (-0.045, 0.064, 0.066),  # tucked well inside shoulder slope
            ( 0.010, 0.072, 0.074),  # armhole seam
            ( 0.080, 0.076, 0.078),  # mid upper arm
            ( 0.152, 0.076, 0.078),  # relaxed open short-sleeve cuff
            ( 0.188, 0.077, 0.079),  # sleeve hem
        ]
        s_rings = []
        for dist, ru, rv in sleeve_stations:
            center = p_head + axis * dist + Vector((0.0, -0.008, -0.016))
            ring = []
            for i in range(s_segs):
                a = 2.0 * math.pi * i / s_segs
                pt = center + u_vec * (ru * math.cos(a)) + v_vec * (rv * math.sin(a))
                ring.append(bm.verts.new(pt))
            s_rings.append(ring)
        _loft_rings(bm, s_rings)

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    mesh = bpy.data.meshes.new("Extra_yellow_Uniform_Tee_Mesh")
    bm.to_mesh(mesh)
    bm.free()
    for p in mesh.polygons:
        p.use_smooth = True

    obj = bpy.data.objects.new("Extra_yellow_Uniform_Tee", mesh)
    col.objects.link(obj)
    sol = obj.modifiers.new("FabricThickness", 'SOLIDIFY')
    sol.thickness = 0.005
    sol.offset = -1.0
    sol.use_rim = True
    return obj


def build_polyester_shorts(arm_obj, col):
    """Build relaxed all-black Korean polyester 5-bu gym shorts centered on Extra_yellow's real pelvis/thighs."""
    bm = bmesh.new()
    segs = 28

    # Hip/waist block centered on Extra_yellow's real pelvis cy ~ -0.100
    waist_spec = [
        (1.025, 0.176, 0.122, -0.106),  # tucked cleanly under T-shirt hem
        (0.985, 0.184, 0.128, -0.106),
        (0.935, 0.194, 0.134, -0.103),
        (0.885, 0.202, 0.138, -0.098),
        (0.835, 0.202, 0.138, -0.096),  # crotch level
    ]
    w_rings = [_ellipse_ring(bm, 0.0, cy, z, rx, ry, segs, 0.12) for (z, rx, ry, cy) in waist_spec]
    _loft_rings(bm, w_rings)
    bm.faces.new(w_rings[-1][::-1])

    # Two wide relaxed leg tubes following thigh_l/r cleanly down above the knee
    for side in ("l", "r"):
        b = arm_obj.data.bones[f"thigh_{side}"]
        p_head = arm_obj.matrix_world @ b.head_local
        p_tail = arm_obj.matrix_world @ b.tail_local
        axis = (p_tail - p_head).normalized()
        ref = Vector((0.0, 1.0, 0.0))
        u_vec = axis.cross(ref).normalized()
        v_vec = axis.cross(u_vec).normalized()

        l_segs = 24
        leg_stations = [
            (-0.025, 0.118, 0.128),
            ( 0.085, 0.116, 0.126),
            ( 0.215, 0.114, 0.122),
            ( 0.345, 0.113, 0.120),  # clean wide leg opening above knee
        ]
        l_rings = []
        for dist, ru, rv in leg_stations:
            center = p_head + axis * dist + Vector((0.0, -0.036, 0.0))
            ring = []
            for i in range(l_segs):
                a = 2.0 * math.pi * i / l_segs
                pt = center + u_vec * (ru * math.cos(a)) + v_vec * (rv * math.sin(a))
                ring.append(bm.verts.new(pt))
            l_rings.append(ring)
        _loft_rings(bm, l_rings)

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    mesh = bpy.data.meshes.new("Extra_yellow_Uniform_Shorts_Mesh")
    bm.to_mesh(mesh)
    bm.free()
    for p in mesh.polygons:
        p.use_smooth = True

    obj = bpy.data.objects.new("Extra_yellow_Uniform_Shorts", mesh)
    col.objects.link(obj)
    sol = obj.modifiers.new("ShortsThickness", 'SOLIDIFY')
    sol.thickness = 0.005
    sol.offset = -1.0
    sol.use_rim = True
    return obj


def add_mint_side_tab(arm_obj, col):
    """Small mint/aqua woven brand tag on the left hip of the black shorts (matching reference!)."""
    bm = bmesh.new()
    bmesh.ops.create_cube(bm, size=1.0, matrix=Matrix.Diagonal((0.008, 0.014, 0.028, 1.0)))
    mesh = bpy.data.meshes.new("Shorts_MintTab_Mesh")
    bm.to_mesh(mesh)
    bm.free()
    tab = bpy.data.objects.new("Extra_yellow_Shorts_MintTab", mesh)
    col.objects.link(tab)
    mat = make_polyester_mat("Shorts_MintTab_Mat", (0.14, 0.78, 0.64), rough=0.55, sheen=0.1)
    tab.data.materials.append(mat)
    tab.parent = arm_obj
    tab.parent_type = 'BONE'
    tab.parent_bone = "pelvis"
    bpy.context.view_layer.update()
    tab.matrix_world = Matrix.Translation(Vector((0.214, -0.098, 0.900)))
    return tab


def add_logo_decal(name, target_obj, arm_obj, parent_bone, ray_origin, width_m, mat_logo, col, rot_z_deg=0.0):
    """Raycast onto target_obj from front (-Y) and place a flush curved-free logo decal."""
    bpy.context.view_layer.update()
    deps = bpy.context.evaluated_depsgraph_get()
    ev = target_obj.evaluated_get(deps)
    hit, hit_loc, _, _ = ev.ray_cast(ray_origin, Vector((0.0, 1.0, 0.0)))
    surf_pt = (ev.matrix_world @ hit_loc) if hit else Vector((ray_origin.x, -0.25, ray_origin.z))

    # Read texture aspect ratio
    tex_img = None
    for n in mat_logo.node_tree.nodes:
        if n.type == 'TEX_IMAGE' and n.image:
            tex_img = n.image
            break
    aspect = (tex_img.size[0] / max(tex_img.size[1], 1)) if tex_img else 9.0
    h_m = width_m / aspect

    bm = bmesh.new()
    v1 = bm.verts.new((-width_m / 2, 0.0, -h_m / 2))
    v2 = bm.verts.new((width_m / 2, 0.0, -h_m / 2))
    v3 = bm.verts.new((width_m / 2, 0.0, h_m / 2))
    v4 = bm.verts.new((-width_m / 2, 0.0, h_m / 2))
    f = bm.faces.new((v1, v2, v3, v4))
    uv = bm.loops.layers.uv.verify()
    for loop, co in zip(f.loops, [(0, 0), (1, 0), (1, 1), (0, 1)]):
        loop[uv].uv = co
    mesh = bpy.data.meshes.new(name + "_Mesh")
    bm.to_mesh(mesh)
    bm.free()

    obj = bpy.data.objects.new(name, mesh)
    col.objects.link(obj)
    obj.data.materials.append(mat_logo)
    obj.parent = arm_obj
    obj.parent_type = 'BONE'
    obj.parent_bone = parent_bone
    bpy.context.view_layer.update()
    obj.matrix_world = (
        Matrix.Translation(Vector((surf_pt.x, surf_pt.y - 0.010, surf_pt.z)))
        @ Matrix.Rotation(math.radians(rot_z_deg), 4, 'Z')
    )
    return obj


def transfer_weights_and_bind(garment_obj, body_obj, arm_obj):
    garment_obj.parent = arm_obj
    garment_obj.matrix_parent_inverse = arm_obj.matrix_world.inverted()
    for vg in body_obj.vertex_groups:
        garment_obj.vertex_groups.new(name=vg.name)

    dt = garment_obj.modifiers.new("WeightTransfer", 'DATA_TRANSFER')
    dt.object = body_obj
    dt.use_vert_data = True
    dt.data_types_verts = {'VGROUP_WEIGHTS'}
    dt.vert_mapping = 'POLYINTERP_NEAREST'

    bpy.context.view_layer.objects.active = garment_obj
    garment_obj.select_set(True)
    bpy.ops.object.modifier_apply(modifier=dt.name)
    garment_obj.select_set(False)

    arm_mod = garment_obj.modifiers.new("Armature", 'ARMATURE')
    arm_mod.object = arm_obj
    with bpy.context.temp_override(object=garment_obj):
        bpy.ops.object.modifier_move_to_index(modifier=arm_mod.name, index=0)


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

    # All-black functional polyester top & bottom
    mat_black_tee = make_polyester_mat("GymUniform_PolyBlack_Tee", (0.032, 0.034, 0.038), rough=0.70, sheen=0.22)
    mat_black_shorts = make_polyester_mat("GymUniform_PolyBlack_Shorts", (0.026, 0.028, 0.032), rough=0.74, sheen=0.18)

    tee = build_polyester_tshirt(arm, col)
    tee.data.materials.append(mat_black_tee)
    transfer_weights_and_bind(tee, body, arm)

    shorts = build_polyester_shorts(arm, col)
    shorts.data.materials.append(mat_black_shorts)
    transfer_weights_and_bind(shorts, body, arm)

    add_mint_side_tab(arm, col)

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

    # 1) Center chest logo (bold, clean — matching reference!)
    add_logo_decal(
        "Extra_yellow_Chest_Logo", tee, arm, "spine_02",
        Vector((0.0, -1.0, 1.315)), width_m=0.215, mat_logo=mat_logo, col=col, rot_z_deg=0.0
    )
    # 2) Small left-thigh lower-hem logo on the shorts (matching reference!)
    add_logo_decal(
        "Extra_yellow_Shorts_Logo", shorts, arm, "thigh_l",
        Vector((0.148, -1.0, 0.642)), width_m=0.082, mat_logo=mat_logo, col=col, rot_z_deg=14.0
    )

    # Studio floor + lighting + camera
    bm_f = bmesh.new()
    bmesh.ops.create_grid(bm_f, x_segments=1, y_segments=1, size=4.0)
    fmesh = bpy.data.meshes.new("StudioFloor_Mesh")
    bm_f.to_mesh(fmesh)
    bm_f.free()
    floor = bpy.data.objects.new("StudioFloor", fmesh)
    scene.collection.objects.link(floor)
    floor.data.materials.append(make_polyester_mat("StudioFloor_Mat", (0.34, 0.36, 0.39), rough=0.85, sheen=0.0))

    def add_light(name, pos, tgt, energy, size, col_rgb=(1.0, 1.0, 1.0)):
        ld = bpy.data.lights.new(name, 'AREA')
        ld.energy = energy
        ld.size = size
        ld.color = col_rgb
        lo = bpy.data.objects.new(name, ld)
        scene.collection.objects.link(lo)
        lo.location = pos
        lo.rotation_euler = (Vector(tgt) - lo.location).to_track_quat('-Z', 'Y').to_euler()

    add_light("Key", (1.6, -2.5, 2.4), (0, -0.1, 1.05), 260, 1.4, (1.0, 0.98, 0.95))
    add_light("Fill", (-1.8, -1.7, 1.6), (0, -0.1, 1.0), 110, 2.0, (0.88, 0.94, 1.0))
    add_light("Rim", (0.2, 2.2, 2.3), (0, -0.1, 1.15), 180, 1.2, (1.0, 1.0, 1.0))

    cam_d = bpy.data.cameras.new("PreviewCam")
    cam_d.lens = 52
    cam = bpy.data.objects.new("PreviewCam", cam_d)
    scene.collection.objects.link(cam)
    cam.location = (0.72, -2.75, 1.08)
    cam.rotation_euler = (Vector((0.0, -0.10, 0.96)) - cam.location).to_track_quat('-Z', 'Y').to_euler()
    scene.camera = cam

    world = bpy.data.worlds.new("StudioWorld")
    scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    bg.inputs[0].default_value = (0.26, 0.28, 0.31, 1.0)
    bg.inputs[1].default_value = 0.80

    scene.render.engine = 'BLENDER_EEVEE'
    scene.eevee.taa_render_samples = 24
    scene.view_settings.view_transform = 'AgX'
    scene.view_settings.exposure = -0.20
    scene.render.resolution_x = 768
    scene.render.resolution_y = 1024
    scene.render.filepath = PREVIEW_OUT

    bpy.ops.file.pack_all()
    bpy.ops.wm.save_as_mainfile(filepath=BLEND_OUT, compress=True, relative_remap=False)
    bpy.ops.render.render(write_still=True)
    print("Saved:", BLEND_OUT, "and", PREVIEW_OUT)


if __name__ == "__main__":
    main()
