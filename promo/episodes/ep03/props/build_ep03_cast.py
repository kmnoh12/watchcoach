"""Build EP03 cast character: Extra_yellow wearing a classic Korean gym uniform (no cap/headset).

Creates:
- promo/episodes/ep03/props/extra_yellow_uniform.blend (clean Collection `Cast_Yellow_Uniform`)
- work/extra_yellow_uniform_preview.png (studio front-3/4 preview render)
"""
import math
import os
import bpy
import bmesh
from mathutils import Vector

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, "..", "..", "..", ".."))
CAST_SRC = os.path.join(REPO_ROOT, "promo", "cast", "cast_library.blend")
TEX_DIR = os.path.join(SCRIPT_DIR, "tex")
BLEND_OUT = os.path.join(SCRIPT_DIR, "extra_yellow_uniform.blend")
PREVIEW_OUT = os.path.join(REPO_ROOT, "work", "extra_yellow_uniform_preview.png")


def make_uniform_chest_tex():
    """Generate classic Korean heather-gray gym T-shirt chest mark ('WATCH GYM') via system Python."""
    import subprocess
    os.makedirs(TEX_DIR, exist_ok=True)
    path = os.path.join(TEX_DIR, "gym_uniform_chest.png")
    if os.path.exists(path):
        return path
    code = f"""
import os
from PIL import Image, ImageDraw, ImageFont
im = Image.new("RGBA", (512, 256), (0, 0, 0, 0))
d = ImageDraw.Draw(im)
fp = os.path.join(os.environ.get("WINDIR", "C:/Windows"), "Fonts", "malgunbd.ttf")
f_ko = ImageFont.truetype(fp, 58)
f_en = ImageFont.truetype(fp, 30)
ink = (42, 48, 56, 235)
d.rounded_rectangle([76, 36, 436, 220], radius=18, outline=ink, width=7)
d.text((256, 98), "워치짐", fill=ink, font=f_ko, anchor="mm")
d.text((256, 166), "WATCH GYM", fill=ink, font=f_en, anchor="mm")
im.save(r"{path}")
"""
    subprocess.run(["python", "-c", code], check=True)
    return path


def dominant_vgroup(mesh_obj, vert_idx):
    v = mesh_obj.data.vertices[vert_idx]
    best_name, best_w = None, 0.0
    for g in v.groups:
        vg_name = mesh_obj.vertex_groups[g.group].name
        if vg_name == "Cast joint support":
            continue
        if g.weight > best_w:
            best_w = g.weight
            best_name = vg_name
    return best_name


def extract_garment(body_obj, arm_obj, name, keep_groups, z_min, z_max, offset_m, thick_m, col,
                    cut_planes=None):
    """Duplicate body_obj, cleanly bisect along world-space planes, inflate & solidify preserving 52-bone weights."""
    garment = body_obj.copy()
    garment.data = body_obj.data.copy()
    garment.name = name
    garment.data.name = name + "_Mesh"
    col.objects.link(garment)

    for mod in list(garment.modifiers):
        if mod.type == 'ARMATURE':
            mod.object = arm_obj
        else:
            garment.modifiers.remove(mod)

    bm = bmesh.new()
    bm.from_mesh(garment.data)

    mw = garment.matrix_world
    mw_inv = mw.inverted()

    # Clean planar bisects in world space directly on the full body mesh -> razor-sharp hems & cuffs!
    planes = list(cut_planes or [])
    planes.append(((0.0, 0.0, z_min), (0.0, 0.0, 1.0), True, False))   # clear below z_min
    planes.append(((0.0, 0.0, z_max), (0.0, 0.0, 1.0), False, True))   # clear above z_max
    for p_co, p_no, clear_inner, clear_outer in planes:
        l_co = mw_inv @ Vector(p_co)
        l_no = (mw_inv.to_3x3() @ Vector(p_no)).normalized()
        geom = list(bm.verts) + list(bm.edges) + list(bm.faces)
        if geom:
            bmesh.ops.bisect_plane(
                bm, geom=geom, plane_co=l_co, plane_no=l_no,
                clear_inner=clear_inner, clear_outer=clear_outer
            )

    loose_v = [v for v in bm.verts if not v.link_faces]
    if loose_v:
        bmesh.ops.delete(bm, geom=loose_v, context='VERTS')

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    scale_inv = 1.0 / max(arm_obj.scale.x, 1e-4)
    for v in bm.verts:
        v.co += v.normal * (offset_m * scale_inv)

    bm.to_mesh(garment.data)
    bm.free()

    sol = garment.modifiers.new("UniformThickness", 'SOLIDIFY')
    sol.thickness = thick_m * scale_inv
    sol.offset = 1.0
    sol.use_rim = True

    garment.data.materials.clear()
    return garment


def make_fabric_mat(name, base_rgb, rough=0.88):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    bsdf = nt.nodes.get("Principled BSDF")
    bsdf.inputs["Base Color"].default_value = (*base_rgb, 1.0)
    bsdf.inputs["Roughness"].default_value = rough
    if "Sheen Weight" in bsdf.inputs:
        bsdf.inputs["Sheen Weight"].default_value = 0.25
    # Subtle heather cotton noise
    tex_coord = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 180.0
    noise.inputs["Detail"].default_value = 6.0
    mix = nt.nodes.new("ShaderNodeMix")
    mix.data_type = 'RGBA'
    mix.inputs[0].default_value = 0.14
    mix.inputs[6].default_value = (*base_rgb, 1.0)
    mix.inputs[7].default_value = (base_rgb[0] * 0.72, base_rgb[1] * 0.72, base_rgb[2] * 0.72, 1.0)
    nt.links.new(tex_coord.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], mix.inputs[0])
    nt.links.new(mix.outputs[2], bsdf.inputs["Base Color"])
    return mat


def make_logo_badge(arm_obj, col, tex_path):
    """Add a clean gym-uniform chest logo decal parented to spine_02."""
    bm = bmesh.new()
    w, h = 0.145, 0.072
    v1 = bm.verts.new((-w / 2, 0.0, -h / 2))
    v2 = bm.verts.new((w / 2, 0.0, -h / 2))
    v3 = bm.verts.new((w / 2, 0.0, h / 2))
    v4 = bm.verts.new((-w / 2, 0.0, h / 2))
    f = bm.faces.new((v1, v2, v3, v4))
    uv = bm.loops.layers.uv.verify()
    uvs = [(0, 0), (1, 0), (1, 1), (0, 1)]
    for loop, co in zip(f.loops, uvs):
        loop[uv].uv = co
    mesh = bpy.data.meshes.new("Uniform_Logo_Mesh")
    bm.to_mesh(mesh)
    bm.free()

    obj = bpy.data.objects.new("Extra_yellow_Uniform_Logo", mesh)
    col.objects.link(obj)

    mat = bpy.data.materials.new("GymUniform_Logo")
    mat.use_nodes = True
    if hasattr(mat, "surface_render_method"):
        mat.surface_render_method = 'BLENDED'
    nt = mat.node_tree
    bsdf = nt.nodes.get("Principled BSDF")
    bsdf.inputs["Roughness"].default_value = 0.85
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(tex_path)
    nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    nt.links.new(tex.outputs["Alpha"], bsdf.inputs["Alpha"])
    obj.data.materials.append(mat)

    # Place slightly in front of chest (world space), then parent to spine_02 bone
    obj.parent = arm_obj
    obj.parent_type = 'BONE'
    obj.parent_bone = "spine_02"
    # Position cleanly on chest front in local bone space
    bone = arm_obj.data.bones["spine_02"]
    b_tail_world = arm_obj.matrix_world @ bone.tail_local
    # Place at chest height z~1.345, slightly in front of T-shirt surface (-Y)
    arm_loc = arm_obj.matrix_world.translation
    target_world = Vector((arm_loc.x, arm_loc.y - 0.132, 1.345))
    obj.matrix_world = arm_obj.matrix_world.copy()
    obj.matrix_world.translation = target_world
    return obj


def main():
    tex_path = make_uniform_chest_tex()

    # Load clean empty scene and append Extra_yellow + Extra_yellow_Body from cast_library.blend
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene

    with bpy.data.libraries.load(CAST_SRC, link=False) as (data_from, data_to):
        data_to.objects = ["Extra_yellow", "Extra_yellow_Body"]

    col = bpy.data.collections.new("Cast_Yellow_Uniform")
    scene.collection.children.link(col)

    arm = None
    body = None
    for ob in data_to.objects:
        if ob is None:
            continue
        col.objects.link(ob)
        if ob.type == 'ARMATURE':
            arm = ob
        elif ob.type == 'MESH':
            body = ob

    # Reset armature to origin and clean relaxed standing pose (arms lowered slightly from rest/T)
    arm.location = (0.0, 0.0, 0.0)
    arm.rotation_euler = (0.0, 0.0, 0.0)
    if arm.animation_data:
        arm.animation_data_clear()
    for pb in arm.pose.bones:
        pb.location = (0.0, 0.0, 0.0)
        pb.rotation_quaternion = (1.0, 0.0, 0.0, 0.0)
        pb.rotation_euler = (0.0, 0.0, 0.0)
        pb.scale = (1.0, 1.0, 1.0)
    bpy.context.view_layer.update()

    # Make Extra_yellow_Body sit cleanly at origin under arm
    body.parent = arm
    body.matrix_parent_inverse.identity()
    bpy.context.view_layer.update()

    # Extract Korean gym uniform T-shirt (heather gray) & Shorts (dark charcoal-navy)
    mat_tee = make_fabric_mat("GymUniform_HeatherGray", (0.58, 0.60, 0.62), rough=0.88)
    mat_shorts = make_fabric_mat("GymUniform_DarkCharcoal", (0.06, 0.08, 0.11), rough=0.86)

    # Short-sleeve planes: slice arms cleanly at |x| = 0.31m (mid-bicep short sleeve!)
    sleeve_cuts = [
        ((0.31, 0.0, 1.35), (1.0, 0.0, 0.0), False, True),
        ((-0.31, 0.0, 1.35), (1.0, 0.0, 0.0), True, False),
    ]
    tee = extract_garment(
        body, arm, "Extra_yellow_Uniform_Tee",
        keep_groups={"pelvis", "spine_01", "spine_02", "spine_03", "clavicle_l", "clavicle_r", "upperarm_l", "upperarm_r"},
        z_min=0.945, z_max=1.505, offset_m=0.018, thick_m=0.005, col=col,
        cut_planes=sleeve_cuts,
    )
    tee.data.materials.append(mat_tee)

    shorts_cuts = [
        ((0.36, 0.0, 0.80), (1.0, 0.0, 0.0), False, True),
        ((-0.36, 0.0, 0.80), (1.0, 0.0, 0.0), True, False),
    ]
    shorts = extract_garment(
        body, arm, "Extra_yellow_Uniform_Shorts",
        keep_groups={"pelvis", "thigh_l", "thigh_r"},
        z_min=0.565, z_max=1.035, offset_m=0.012, thick_m=0.005, col=col,
        cut_planes=shorts_cuts,
    )
    shorts.data.materials.append(mat_shorts)

    # Add chest '워치짐 / WATCH GYM' print cleanly centered on chest (z = 1.32m)
    bpy.context.view_layer.update()
    deps = bpy.context.evaluated_depsgraph_get()
    ev_tee = tee.evaluated_get(deps)
    hit, hit_loc, hit_norm, _ = ev_tee.ray_cast(Vector((0.0, -1.0, 1.32)), Vector((0.0, 1.0, 0.0)))
    surf_y = (ev_tee.matrix_world @ hit_loc).y if hit else -0.140

    bm_l = bmesh.new()
    lw, lh = 0.155, 0.078
    v1 = bm_l.verts.new((-lw / 2, 0.0, -lh / 2))
    v2 = bm_l.verts.new((lw / 2, 0.0, -lh / 2))
    v3 = bm_l.verts.new((lw / 2, 0.0, lh / 2))
    v4 = bm_l.verts.new((-lw / 2, 0.0, lh / 2))
    f = bm_l.faces.new((v1, v2, v3, v4))
    uv = bm_l.loops.layers.uv.verify()
    for loop, co in zip(f.loops, [(0, 0), (1, 0), (1, 1), (0, 1)]):
        loop[uv].uv = co
    lmesh = bpy.data.meshes.new("Uniform_Logo_Mesh")
    bm_l.to_mesh(lmesh)
    bm_l.free()
    logo = bpy.data.objects.new("Extra_yellow_Uniform_Logo", lmesh)
    col.objects.link(logo)
    mat_logo = bpy.data.materials.new("GymUniform_Logo")
    mat_logo.use_nodes = True
    if hasattr(mat_logo, "surface_render_method"):
        mat_logo.surface_render_method = 'BLENDED'
    nt = mat_logo.node_tree
    bsdf = nt.nodes.get("Principled BSDF")
    bsdf.inputs["Roughness"].default_value = 0.85
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(tex_path)
    nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    nt.links.new(tex.outputs["Alpha"], bsdf.inputs["Alpha"])
    logo.data.materials.append(mat_logo)
    logo.parent = arm
    logo.parent_type = 'BONE'
    logo.parent_bone = "spine_02"
    bpy.context.view_layer.update()
    from mathutils import Matrix
    logo.matrix_world = Matrix.Translation(Vector((0.0, surf_y - 0.010, 1.32)))

    # Pose arms down naturally for preview (store as clean pose, easy to reset)
    for side, sgn in (("l", 1.0), ("r", -1.0)):
        ua = arm.pose.bones.get(f"upperarm_{side}")
        if ua:
            ua.rotation_mode = 'XYZ'
            ua.rotation_euler = (0.0, 0.0, sgn * math.radians(-12))

    # Studio floor + 3-point lighting + camera
    bm_f = bmesh.new()
    bmesh.ops.create_grid(bm_f, x_segments=1, y_segments=1, size=4.0)
    fmesh = bpy.data.meshes.new("StudioFloor_Mesh")
    bm_f.to_mesh(fmesh)
    bm_f.free()
    floor = bpy.data.objects.new("StudioFloor", fmesh)
    scene.collection.objects.link(floor)
    floor.data.materials.append(make_fabric_mat("StudioFloor_Mat", (0.28, 0.30, 0.33), rough=0.85))

    def add_light(name, pos, tgt, energy, size, col_rgb=(1.0, 1.0, 1.0)):
        ld = bpy.data.lights.new(name, 'AREA')
        ld.energy = energy
        ld.size = size
        ld.color = col_rgb
        lo = bpy.data.objects.new(name, ld)
        scene.collection.objects.link(lo)
        lo.location = pos
        lo.rotation_euler = (Vector(tgt) - lo.location).to_track_quat('-Z', 'Y').to_euler()

    add_light("Key", (1.6, -2.4, 2.4), (0, 0, 1.05), 220, 1.4, (1.0, 0.98, 0.94))
    add_light("Fill", (-1.8, -1.6, 1.6), (0, 0, 1.0), 85, 2.0, (0.88, 0.94, 1.0))
    add_light("Rim", (0.2, 2.2, 2.3), (0, 0, 1.15), 140, 1.2, (1.0, 1.0, 1.0))

    cam_d = bpy.data.cameras.new("PreviewCam")
    cam_d.lens = 50
    cam = bpy.data.objects.new("PreviewCam", cam_d)
    scene.collection.objects.link(cam)
    cam.location = (0.72, -2.55, 1.08)
    cam.rotation_euler = (Vector((0.0, 0.0, 0.95)) - cam.location).to_track_quat('-Z', 'Y').to_euler()
    scene.camera = cam

    world = bpy.data.worlds.new("StudioWorld")
    scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    bg.inputs[0].default_value = (0.22, 0.24, 0.27, 1.0)
    bg.inputs[1].default_value = 0.7

    scene.render.engine = 'BLENDER_EEVEE'
    scene.eevee.taa_render_samples = 16
    scene.view_settings.view_transform = 'AgX'
    scene.view_settings.exposure = -0.35
    scene.render.resolution_x = 768
    scene.render.resolution_y = 1024
    scene.render.filepath = PREVIEW_OUT

    bpy.ops.file.pack_all()
    bpy.ops.wm.save_as_mainfile(filepath=BLEND_OUT, compress=True, relative_remap=False)
    bpy.ops.render.render(write_still=True)
    print("Saved:", BLEND_OUT, "and", PREVIEW_OUT)


if __name__ == "__main__":
    main()
