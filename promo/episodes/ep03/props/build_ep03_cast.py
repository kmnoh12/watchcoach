"""Build EP03 cast character: Extra_yellow wearing a realistic all-black Korean polyester gym uniform.

Glass-smooth, deformation-safe garment pipeline:
- Subdivides and smooths the uncut manifold Extra_yellow_Body FIRST (Catmull-Clark -> pure quads +
  smooth interpolated 52-bone weights BEFORE any outward offset, eliminating boundary puckering,
  high-valence pole dimples, and armpit/waist weight cross-contamination).
- Drapes the continuous shell outward along smooth vertex normals with armpit-safe / crotch-safe
  anti-crossing guards, smooth shoulder-top dome (preventing overhead skin poke-through), gentle
  chest flattening (preventing perspective warp on WATCH COACH), and relaxed 5-bu shorts flare.
- Cuts razor-clean boundaries AFTER draping (level-set 3D oval crewneck preserving 100% shoulder
  coverage, perpendicular short-sleeve cuffs, flat tee hem, tucked shorts waistband, and clean
  above-knee 5-bu shorts hems) and extrudes a subtle 2-ring ribbed crewneck collar band.
- Applies physically grounded garment weight cleanup (no head drag on collar, full clavicle support
  across shoulder tops, stabilized thoracic chest patch for WATCH COACH, smooth armpit diffusion,
  pelvis-locked shorts waistband, zero calf weight on shorts hem) + Corrective Smooth + Solidify.
- Maps crisp white WATCH COACH logos directly onto the outer fabric via dedicated per-face LogoUV
  shader decals (zero clipping, zero floating, zero z-fighting in any pose).
"""
import math
import os
import subprocess
import bpy
import bmesh
from mathutils import Vector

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


def make_polyester_mat(name, base_rgb=(0.011, 0.012, 0.014), rough=0.78, sheen=0.14,
                       logo_img=None, uv_name="LogoUV"):
    """Deep black Korean functional polyester fabric, optionally with screen-printed logo decal."""
    mat = bpy.data.materials.new(name)
    nt = mat.node_tree
    bsdf = next(n for n in nt.nodes if n.type == 'BSDF_PRINCIPLED')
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
    bump.inputs["Strength"].default_value = 0.036
    bump.inputs["Distance"].default_value = 0.002

    nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
    nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])

    if logo_img is not None:
        uv_node = nt.nodes.new("ShaderNodeUVMap")
        uv_node.uv_map = uv_name

        tex = nt.nodes.new("ShaderNodeTexImage")
        tex.image = logo_img
        tex.extension = 'CLIP'
        tex.interpolation = 'Cubic'

        mix_col = nt.nodes.new("ShaderNodeMix")
        mix_col.data_type = 'RGBA'
        mix_col.inputs["A"].default_value = (*base_rgb, 1.0)

        mix_rough = nt.nodes.new("ShaderNodeMix")
        mix_rough.data_type = 'FLOAT'
        mix_rough.inputs["A"].default_value = rough
        mix_rough.inputs["B"].default_value = 0.48

        nt.links.new(uv_node.outputs["UV"], tex.inputs["Vector"])
        nt.links.new(tex.outputs["Alpha"], mix_col.inputs["Factor"])
        nt.links.new(tex.outputs["Color"], mix_col.inputs["B"])
        nt.links.new(mix_col.outputs["Result"], bsdf.inputs["Base Color"])

        nt.links.new(tex.outputs["Alpha"], mix_rough.inputs["Factor"])
        nt.links.new(mix_rough.outputs["Result"], bsdf.inputs["Roughness"])

    return mat


def smoothstep(edge0, edge1, x):
    if edge1 == edge0:
        return 1.0 if x >= edge1 else 0.0
    t = max(0.0, min(1.0, (x - edge0) / (edge1 - edge0)))
    return t * t * (3.0 - 2.0 * t)


def apply_mod(obj, mod):
    with bpy.context.temp_override(object=obj, active_object=obj, selected_objects=[obj], selected_editable_objects=[obj]):
        bpy.ops.object.modifier_apply(modifier=mod.name)


def make_smooth_body_shell(body_obj, name, col, subdiv_levels=2, smooth_iters=14):
    """Copy uncut manifold body, Catmull-Clark subdivide, and Blender-smooth while watertight."""
    g = body_obj.copy()
    g.data = body_obj.data.copy()
    g.name = name
    g.data.name = name + "_Mesh"
    col.objects.link(g)

    for mod in list(g.modifiers):
        g.modifiers.remove(mod)
    g.data.materials.clear()

    # Strip non-bone helper vertex groups (e.g. 'Cast joint support')
    arm_bones = set(body_obj.parent.data.bones.keys()) if (body_obj.parent and body_obj.parent.type == 'ARMATURE') else set()
    for vg in list(g.vertex_groups):
        if arm_bones and vg.name not in arm_bones:
            g.vertex_groups.remove(vg)

    sub = g.modifiers.new("Subsurf", 'SUBSURF')
    sub.levels = subdiv_levels
    sub.render_levels = subdiv_levels
    apply_mod(g, sub)

    sm = g.modifiers.new("PreSmooth", 'SMOOTH')
    sm.factor = 0.5
    sm.iterations = smooth_iters
    sm.use_z = False
    apply_mod(g, sm)
    return g


def keep_largest_island(bm):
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


def level_set_cut(bm, mw, phi_fn):
    """Cut bmesh cleanly along exact zero-contour phi_fn(world_pos) == 0 and delete phi < 0."""
    phi = {v: phi_fn(mw @ v.co) for v in bm.verts}
    for v, val in list(phi.items()):
        if abs(val) < 1e-4:
            phi[v] = 1e-4

    crossing = []
    for e in list(bm.edges):
        v0, v1 = e.verts
        p0, p1 = phi[v0], phi[v1]
        if (p0 < 0.0 and p1 > 0.0) or (p0 > 0.0 and p1 < 0.0):
            crossing.append((e, v0, v1, p0, p1))

    split_verts = set()
    for e, v0, v1, p0, p1 in crossing:
        if not e.is_valid:
            continue
        t = max(0.05, min(0.95, p0 / (p0 - p1)))
        _, nv = bmesh.utils.edge_split(e, v0, t)
        phi[nv] = 0.0
        split_verts.add(nv)

    if split_verts:
        for f in list(bm.faces):
            if not f.is_valid:
                continue
            svs = [v for v in f.verts if v in split_verts]
            if len(svs) == 2:
                try:
                    bmesh.utils.face_split(f, svs[0], svs[1])
                except ValueError:
                    pass
            elif len(svs) == 4:
                bmesh.ops.connect_verts(bm, verts=svs)

    drop_v = [v for v in bm.verts if phi.get(v, 0.0) < -1e-6]
    if drop_v:
        bmesh.ops.delete(bm, geom=drop_v, context='VERTS')

    loose = [v for v in bm.verts if not v.link_faces]
    if loose:
        bmesh.ops.delete(bm, geom=loose, context='VERTS')
    keep_largest_island(bm)


def clean_boundary_slivers(bm, merge_dist=0.0018):
    """Remove microscopic cut slivers and any valence-2 staircase teeth without disturbing smooth surface."""
    bmesh.ops.remove_doubles(bm, verts=list(bm.verts), dist=merge_dist)
    for _ in range(4):
        teeth = [v for v in bm.verts if v.is_boundary and len(v.link_faces) == 1]
        if not teeth:
            break
        tooth_faces = list({f for v in teeth for f in v.link_faces})
        bmesh.ops.delete(bm, geom=tooth_faces, context='FACES')
        loose = [v for v in bm.verts if not v.link_faces]
        if loose:
            bmesh.ops.delete(bm, geom=loose, context='VERTS')
    keep_largest_island(bm)


def get_boundary_loops(bm):
    """Return ordered vertex lists for each closed boundary loop."""
    b_edges = [e for e in bm.edges if e.is_boundary]
    visited = set()
    loops = []
    for e in b_edges:
        if e in visited:
            continue
        v_start = e.verts[0]
        cur_v = e.verts[1]
        visited.add(e)
        verts = [v_start]
        while cur_v != v_start:
            verts.append(cur_v)
            nxt = None
            for oe in cur_v.link_edges:
                if oe.is_boundary and oe not in visited:
                    nxt = oe
                    break
            if nxt is None:
                break
            visited.add(nxt)
            cur_v = nxt.other_vert(cur_v)
        if len(verts) >= 4:
            loops.append(verts)
    return loops


def smooth_boundary_loop(loop_verts, mw, mw_inv, iters=12, factor=0.5, project_fn=None):
    n = len(loop_verts)
    for _ in range(iters):
        pts = [mw @ v.co for v in loop_verts]
        new_pts = []
        for i in range(n):
            avg = 0.5 * (pts[(i - 1) % n] + pts[(i + 1) % n])
            np = pts[i].lerp(avg, factor)
            if project_fn is not None:
                np = project_fn(np)
            new_pts.append(np)
        for v, np in zip(loop_verts, new_pts):
            v.co = mw_inv @ np


def laplacian_smooth_verts(bm, weight_fn, mw, mw_inv, iters=12, factor=0.45, smooth_z=True, pin_boundary=True):
    bm.verts.ensure_lookup_table()
    wmap = {}
    for v in bm.verts:
        if pin_boundary and v.is_boundary:
            w = 0.0
        else:
            w = weight_fn(mw @ v.co, v)
        if w > 1e-4:
            wmap[v] = w
    if not wmap:
        return
    for _ in range(iters):
        updates = {}
        for v, w in wmap.items():
            nbrs = [e.other_vert(v) for e in v.link_edges if (not v.is_boundary or e.is_boundary)]
            if not nbrs:
                continue
            avg = Vector((0.0, 0.0, 0.0))
            for nv in nbrs:
                avg += nv.co
            avg /= len(nbrs)
            delta = (avg - v.co) * (factor * w)
            if not smooth_z:
                wp = mw @ v.co
                wp2 = mw @ (v.co + delta)
                wp2.z = wp.z
                updates[v] = mw_inv @ wp2
            else:
                updates[v] = v.co + delta
        for v, co in updates.items():
            v.co = co


def read_vgroup_dict(mesh_obj):
    idx_to_name = {vg.index: vg.name for vg in mesh_obj.vertex_groups}
    out = []
    for v in mesh_obj.data.vertices:
        d = {}
        for g in v.groups:
            if g.weight > 1e-6:
                d[idx_to_name[g.group]] = g.weight
        out.append(d)
    return out


def write_vgroup_dict(mesh_obj, weights, max_influences=4, min_weight=0.005):
    mesh_obj.vertex_groups.clear()
    all_names = sorted({k for d in weights for k in d})
    vg_map = {n: mesh_obj.vertex_groups.new(name=n) for n in all_names}
    for vi, d in enumerate(weights):
        items = [(k, w) for k, w in d.items() if w >= min_weight]
        if not items:
            items = sorted(d.items(), key=lambda x: -x[1])[:1]
        items.sort(key=lambda x: -x[1])
        items = items[:max_influences]
        s = sum(w for _, w in items)
        if s <= 1e-8:
            continue
        for k, w in items:
            vg_map[k].add([vi], w / s, 'REPLACE')


def smooth_weights_topology(mesh_obj, weights, mask_fn, iters=6, factor=0.5):
    mw = mesh_obj.matrix_world
    n = len(mesh_obj.data.vertices)
    adj = [[] for _ in range(n)]
    for e in mesh_obj.data.edges:
        a, b = e.vertices
        adj[a].append(b)
        adj[b].append(a)
    masks = [mask_fn(mw @ v.co) for v in mesh_obj.data.vertices]

    for _ in range(iters):
        new_w = []
        for i in range(n):
            m = masks[i]
            if m <= 1e-4 or not adj[i]:
                new_w.append(dict(weights[i]))
                continue
            avg = {}
            inv_deg = 1.0 / len(adj[i])
            for j in adj[i]:
                for k, val in weights[j].items():
                    avg[k] = avg.get(k, 0.0) + val * inv_deg
            keys = set(weights[i].keys()) | set(avg.keys())
            blend = factor * m
            res = {}
            for k in keys:
                val = (1.0 - blend) * weights[i].get(k, 0.0) + blend * avg.get(k, 0.0)
                if val > 1e-5:
                    res[k] = val
            s = sum(res.values())
            if s > 1e-8:
                res = {k: v / s for k, v in res.items()}
            new_w.append(res)
        weights = new_w
    return weights


def add_deform_modifiers(obj, arm_obj, thick_m=0.0024, cs_factor=0.50, cs_iters=5):
    """Attach Armature -> Corrective Smooth (matched to Extra_yellow_Body) -> Solidify."""
    arm_mod = obj.modifiers.new("Armature", 'ARMATURE')
    arm_mod.object = arm_obj
    arm_mod.use_deform_preserve_volume = False

    cs = obj.modifiers.new("GarmentCorrectiveSmooth", 'CORRECTIVE_SMOOTH')
    cs.factor = cs_factor
    cs.iterations = cs_iters
    cs.smooth_type = 'LENGTH_WEIGHTED'
    cs.rest_source = 'ORCO'
    cs.use_pin_boundary = False

    sol = obj.modifiers.new("FabricThickness", 'SOLIDIFY')
    sol.thickness = thick_m / max(arm_obj.scale.x, 1e-4)
    sol.offset = 1.0
    sol.use_rim = True
    sol.material_offset = 1
    sol.material_offset_rim = 1


def build_tshirt(body_obj, arm_obj, col, logo_aspect):
    """Build glass-smooth crewneck polyester T-shirt by draping watertight shell BEFORE cutting."""
    # 1. Subdivide + moderate smooth uncut watertight body (melts 20-gon poles without shrinking narrow arms!)
    g = make_smooth_body_shell(body_obj, "Extra_yellow_Uniform_Tee", col, subdiv_levels=2, smooth_iters=8)
    mw = g.matrix_world
    mw_inv = mw.inverted()

    arm_segs = {}
    for side, sgn in (("l", 1.0), ("r", -1.0)):
        b = arm_obj.data.bones[f"upperarm_{side}"]
        p0 = arm_obj.matrix_world @ b.head_local
        p1 = arm_obj.matrix_world @ b.tail_local
        arm_segs[sgn] = (p0, p1, (p1 - p0).normalized())

    sleeve_len = 0.165
    hem_z = 0.915
    neck_cx, neck_cy = 0.0, -0.068
    neck_rx = 0.088
    neck_ry_front = 0.088
    neck_ry_back = 0.076

    # 2. Drape the continuous shell outward along smooth vertex normals (zero neck/armpit self-overlap!)
    bm = bmesh.new()
    bm.from_mesh(g.data)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    dvert_layer = bm.verts.layers.deform.verify()
    vg_idx = {vg.name: vg.index for vg in g.vertex_groups}
    arm_l_idx = vg_idx.get("upperarm_l", -1)
    arm_r_idx = vg_idx.get("upperarm_r", -1)

    for v in bm.verts:
        wp = mw @ v.co
        if wp.z < 0.84 or wp.z > 1.56:
            continue
        wn = (mw.to_3x3() @ v.normal).normalized()
        dv = v[dvert_layer]
        arm_w = max(
            dv.get(arm_l_idx, 0.0) if arm_l_idx >= 0 else 0.0,
            dv.get(arm_r_idx, 0.0) if arm_r_idx >= 0 else 0.0,
        )

        # Ensure outward orientation
        if arm_w > 0.55 and abs(wp.x) > 0.165:
            sgn = 1.0 if wp.x >= 0 else -1.0
            p0, p1, axis = arm_segs[sgn]
            proj = p0 + axis * max(0.0, min((p1 - p0).length, (wp - p0).dot(axis)))
            ref_pt = proj
        else:
            ref_pt = Vector((0.0, -0.095, wp.z))
        if (wp - ref_pt).dot(wn) < 0:
            wn = -wn

        # Base polyester clearance (~1.9 cm over chest/torso)
        push = 0.019

        # Smooth shoulder-top dome (natural sloped shoulder silhouette + zero overhead skin poke-through!)
        sh_cap = smoothstep(1.41, 1.49, wp.z) * smoothstep(0.090, 0.155, abs(wp.x))
        push += 0.007 * sh_cap
        wp.z += 0.007 * sh_cap

        # Straight relaxed regular-fit torso silhouette (z = 0.90..1.28)
        torso_mask = 1.0 - smoothstep(0.20, 0.55, arm_w)
        if wp.z < 1.28 and torso_mask > 0.01:
            waist_dip = max(0.0, 1.0 - abs(wp.z - 1.07) / 0.22)
            hem_flare = smoothstep(1.08, 0.915, wp.z)
            push += torso_mask * (0.024 * waist_dip + 0.018 * hem_flare)

        # Smooth relaxed short sleeves: clean clearance all around arm without crossing torso
        if arm_w > 0.15:
            sgn = 1.0 if wp.x >= 0 else -1.0
            p0, p1, axis = arm_segs[sgn]
            along = max(0.0, (wp - p0).dot(axis))
            cuff_t = smoothstep(0.035, sleeve_len, along)
            arm_m = smoothstep(0.15, 0.55, arm_w)
            inner_pit = max(0.0, -wn.x * sgn) * (1.0 - smoothstep(0.05, 0.11, along))
            sleeve_extra = (0.011 + 0.013 * cuff_t) * (1.0 - 0.22 * inner_pit)
            push += arm_m * sleeve_extra

        # Gentle armpit anti-collision ease strictly at tightest armpit crease (zero self-overlap, zero skin poke!)
        pit_z = smoothstep(1.27, 1.32, wp.z) * (1.0 - smoothstep(1.37, 1.43, wp.z))
        pit_x = smoothstep(0.135, 0.165, abs(wp.x)) * (1.0 - smoothstep(0.195, 0.220, abs(wp.x)))
        push *= (1.0 - 0.14 * pit_z * pit_x)

        # Taper push smoothly to 0 strictly inside neck column (prevents neck-vs-shoulder self-overlap!)
        ry = neck_ry_front if wp.y < neck_cy else neck_ry_back
        r_neck = math.sqrt(((wp.x - neck_cx) / neck_rx) ** 2 + ((wp.y - neck_cy) / ry) ** 2)
        in_neck_col = (1.0 - smoothstep(0.85, 1.15, r_neck)) * smoothstep(1.48, 1.53, wp.z)
        push *= (1.0 - 0.85 * in_neck_col)

        wp = wp + wn * push

        # Gentle athletic chest flattening (reduces forward barrel bulge so WATCH COACH stays flat when leaning!)
        if wp.y < -0.17 and 1.25 < wp.z < 1.42 and abs(wp.x) < 0.13:
            fx = 1.0 - smoothstep(0.05, 0.13, abs(wp.x))
            fz = smoothstep(1.25, 1.31, wp.z) * (1.0 - smoothstep(1.37, 1.42, wp.z))
            target_y = -0.244
            if wp.y < target_y:
                wp.y = wp.y + (target_y - wp.y) * (0.55 * fx * fz)

        # Keep lateral ribcage gently inside armpit midline so torso never crosses inner sleeve
        if arm_w < 0.20 and 1.24 < wp.z < 1.38 and abs(wp.x) > 0.170:
            sgn = 1.0 if wp.x >= 0 else -1.0
            wp.x = sgn * min(abs(wp.x), 0.170)

        v.co = mw_inv @ wp

    # Smooth armpit saddle in 3D (including Z!) while watertight so arch bridges torso->sleeve cleanly
    laplacian_smooth_verts(
        bm,
        lambda wp, v: (
            0.85 * smoothstep(1.22, 1.29, wp.z) * (1.0 - smoothstep(1.38, 1.46, wp.z))
            * smoothstep(0.11, 0.16, abs(wp.x)) * (1.0 - smoothstep(0.21, 0.27, abs(wp.x)))
        ),
        mw, mw_inv, iters=16, factor=0.45, smooth_z=True, pin_boundary=False,
    )
    bm.to_mesh(g.data)
    bm.free()

    # 3. Light Blender C++ SMOOTH pass -> glass-smooth fabric without shrinking narrow sleeves!
    sm2 = g.modifiers.new("DrapeSmooth", 'SMOOTH')
    sm2.factor = 0.40
    sm2.iterations = 4
    sm2.use_z = False
    apply_mod(g, sm2)

    # 4. NOW make razor-clean cuts on the already-smooth draped shell!
    bm = bmesh.new()
    bm.from_mesh(g.data)
    dvert_layer = bm.verts.layers.deform.verify()

    # Exact level-set 3D crewneck cut FIRST
    def neck_phi(wp):
        if wp.z > 1.545:
            return -1.0
        if wp.z < 1.410:
            return +1.0
        ry = neck_ry_front if wp.y < neck_cy else neck_ry_back
        nx = (wp.x - neck_cx) / (neck_rx + 0.008)
        ny = (wp.y - neck_cy) / (ry + 0.008)
        return math.sqrt(nx * nx + ny * ny) - 1.0

    level_set_cut(bm, mw, neck_phi)
    clean_boundary_slivers(bm, merge_dist=0.0006)

    # Bottom hem cut (z = 0.915)
    bmesh.ops.bisect_plane(
        bm,
        geom=list(bm.verts) + list(bm.edges) + list(bm.faces),
        plane_co=mw_inv @ Vector((0.0, 0.0, hem_z)),
        plane_no=(mw_inv.to_3x3() @ Vector((0.0, 0.0, 1.0))).normalized(),
        clear_inner=True,
        clear_outer=False,
    )

    # Perpendicular sleeve cuts (~16.5 cm down from shoulder pivot)
    # Restricted strictly to true upperarm sleeve vertices (arm_w > 0.55) -> NEVER nicks armpit or torso!
    sleeve_planes = {}
    for sgn, arm_idx in ((1.0, arm_l_idx), (-1.0, arm_r_idx)):
        p0, p1, axis = arm_segs[sgn]
        cut_pt = p0 + axis * sleeve_len
        sleeve_planes[sgn] = (cut_pt, axis)
        sel_v = {
            v for v in bm.verts
            if (mw @ v.co).x * sgn > 0.195
            and (mw @ v.co).z > 1.15
            and (v[dvert_layer].get(arm_idx, 0.0) if arm_idx >= 0 else 0.0) > 0.55
        }
        sel_f = [f for f in bm.faces if any(v in sel_v for v in f.verts)]
        sel_e = {e for f in sel_f for e in f.edges}
        sel_v2 = {v for f in sel_f for v in f.verts}
        geom = list(sel_v2) + list(sel_e) + sel_f
        if geom:
            bmesh.ops.bisect_plane(
                bm, geom=geom,
                plane_co=mw_inv @ cut_pt,
                plane_no=(mw_inv.to_3x3() @ axis).normalized(),
                clear_inner=False, clear_outer=True,
            )

    loose = [v for v in bm.verts if not v.link_faces]
    if loose:
        bmesh.ops.delete(bm, geom=loose, context='VERTS')
    bmesh.ops.remove_doubles(bm, verts=list(bm.verts), dist=0.0005)
    keep_largest_island(bm)

    # 5. Fair all boundary loops cleanly & extrude 2-ring ribbed crewneck collar band
    loops = get_boundary_loops(bm)
    neck_candidates = []
    for lp in loops:
        zs = [(mw @ v.co).z for v in lp]
        xs = [(mw @ v.co).x for v in lp]
        z_avg = sum(zs) / len(zs)
        x_avg = sum(xs) / len(xs)
        if z_avg > 1.40 and abs(x_avg) < 0.08:
            neck_candidates.append(lp)
        elif z_avg < 1.00:
            smooth_boundary_loop(lp, mw, mw_inv, iters=6, factor=0.30,
                                 project_fn=lambda p: Vector((p.x, p.y, hem_z)))
        elif x_avg > 0.14:
            cp, ax = sleeve_planes[1.0]
            smooth_boundary_loop(lp, mw, mw_inv, iters=6, factor=0.30,
                                 project_fn=lambda p, c=cp, a=ax: p - a * (p - c).dot(a))
        elif x_avg < -0.14:
            cp, ax = sleeve_planes[-1.0]
            smooth_boundary_loop(lp, mw, mw_inv, iters=6, factor=0.30,
                                 project_fn=lambda p, c=cp, a=ax: p - a * (p - c).dot(a))

    neck_loop = max(neck_candidates, key=len) if neck_candidates else None

    if neck_loop:
        smooth_boundary_loop(neck_loop, mw, mw_inv, iters=14, factor=0.45)
        neck_set = set(neck_loop)
        cur_edges = [e for e in bm.edges if e.is_boundary and e.verts[0] in neck_set and e.verts[1] in neck_set]
        for (in_r, up_z, rib_bump) in ((0.0045, 0.0050, 0.0012), (0.0045, 0.0050, 0.0004)):
            ret = bmesh.ops.extrude_edge_only(bm, edges=cur_edges)
            new_verts = [el for el in ret["geom"] if isinstance(el, bmesh.types.BMVert)]
            new_edges = [el for el in ret["geom"] if isinstance(el, bmesh.types.BMEdge) and el.is_boundary]
            for v in new_verts:
                wp = mw @ v.co
                rad = Vector((wp.x - neck_cx, wp.y - neck_cy, 0.0))
                if rad.length > 1e-5:
                    wp -= rad.normalized() * (in_r - rib_bump)
                wp.z += up_z
                v.co = mw_inv @ wp
            for nl in get_boundary_loops(bm):
                if nl and nl[0] in set(new_verts):
                    smooth_boundary_loop(nl, mw, mw_inv, iters=12, factor=0.45)
                    break
            cur_edges = new_edges

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)

    # 6. Dedicated per-face LogoUV for crisp centered chest WATCH COACH decal
    uv_layer = bm.loops.layers.uv.new("LogoUV")
    logo_cx, logo_cz = 0.0, 1.345
    logo_w = 0.165
    logo_h = logo_w / logo_aspect
    for f in bm.faces:
        fc = mw @ f.calc_center_median()
        fn = (mw.to_3x3() @ f.normal).normalized()
        is_chest = (
            fc.y < -0.10
            and abs(fc.x) < 0.13
            and 1.26 < fc.z < 1.42
            and fn.y < -0.25
        )
        for loop in f.loops:
            if is_chest:
                vp = mw @ loop.vert.co
                u = 0.5 + (vp.x - logo_cx) / logo_w
                v_coord = 0.5 + (vp.z - logo_cz) / logo_h
                loop[uv_layer].uv = (u, v_coord)
            else:
                loop[uv_layer].uv = (-10.0, -10.0)

    bm.to_mesh(g.data)
    bm.free()

    for p in g.data.polygons:
        p.use_smooth = True

    # 7. Physically grounded garment weights on T-shirt
    weights = read_vgroup_dict(g)
    for vi, v in enumerate(g.data.vertices):
        wp = mw @ v.co
        d = dict(weights[vi])

        # (a) Strip stray limb/head weights
        for bad in ("head", "lowerarm_l", "lowerarm_r", "hand_l", "hand_r",
                    "calf_l", "calf_r", "foot_l", "foot_r", "ball_l", "ball_r"):
            if bad in d:
                val = d.pop(bad)
                if bad == "head":
                    d["spine_03"] = d.get("spine_03", 0.0) + val
                elif bad.startswith("lowerarm_l") or bad.startswith("hand_l"):
                    d["upperarm_l"] = d.get("upperarm_l", 0.0) + val
                elif bad.startswith("lowerarm_r") or bad.startswith("hand_r"):
                    d["upperarm_r"] = d.get("upperarm_r", 0.0) + val

        # (b) Neck/collar: zero neck_01 drag on front/sides, smooth 35% neck_01 on high back collar
        if "neck_01" in d:
            nw = d.pop("neck_01")
            back_collar = smoothstep(-0.045, 0.005, wp.y) * smoothstep(1.485, 1.520, wp.z)
            keep_n = nw * (0.35 * back_collar)
            if keep_n > 1e-4:
                d["neck_01"] = keep_n
            d["spine_03"] = d.get("spine_03", 0.0) + (nw - keep_n)

        # (c) Narrow inner collar rim ONLY (|x| < 0.092): tame clavicle pull at center while
        #     preserving 100% clavicle weight across shoulder tops (|x| >= 0.095 -> ZERO poke-through!)
        if wp.z > 1.43 and abs(wp.x) < 0.092:
            rim_t = 1.0 - smoothstep(0.055, 0.092, abs(wp.x))
            for cname in ("clavicle_l", "clavicle_r"):
                if cname in d:
                    cw = d[cname]
                    redir = cw * (0.50 * rim_t)
                    d[cname] = cw - redir
                    d["spine_03"] = d.get("spine_03", 0.0) + redir

        # (d) Lower torso & bottom hem: clean raw thigh noise + gentle front-lap ride-up for deep sit
        if wp.z < 1.08:
            for th in ("thigh_l", "thigh_r"):
                if th in d:
                    val = d.pop(th)
                    d["pelvis"] = d.get("pelvis", 0.0) + val
            s_cur = sum(d.values())
            if s_cur > 1e-8:
                d = {k: val / s_cur for k, val in d.items()}
            hem_t = smoothstep(1.005, 0.915, wp.z)
            front_t = smoothstep(-0.04, -0.14, wp.y)
            lap_w = 0.28 * hem_t * front_t
            if lap_w > 1e-4:
                for k in list(d.keys()):
                    d[k] *= (1.0 - lap_w)
                l_frac = smoothstep(-0.04, 0.04, wp.x)
                if l_frac > 1e-3:
                    d["thigh_l"] = d.get("thigh_l", 0.0) + lap_w * l_frac
                if (1.0 - l_frac) > 1e-3:
                    d["thigh_r"] = d.get("thigh_r", 0.0) + lap_w * (1.0 - l_frac)

        s = sum(d.values())
        if s > 1e-8:
            d = {k: val / s for k, val in d.items()}
        weights[vi] = d

    # (e) Smooth armpit, shoulder, collar, and hem weights FIRST
    weights = smooth_weights_topology(
        g, weights,
        lambda wp: max(
            0.90 * smoothstep(1.20, 1.28, wp.z) * (1.0 - smoothstep(1.44, 1.50, wp.z)) * smoothstep(0.10, 0.16, abs(wp.x)),
            0.65 * smoothstep(1.42, 1.48, wp.z) * (1.0 - smoothstep(0.08, 0.115, abs(wp.x))),
            0.65 * smoothstep(1.06, 0.94, wp.z),
        ),
        iters=7, factor=0.48,
    )

    # (f) AFTER smoothing: lock front chest logo patch cleanly to thoracic spine (ZERO clavicle/arm bleed)
    for vi, v in enumerate(g.data.vertices):
        wp = mw @ v.co
        if wp.y < -0.10 and 1.22 < wp.z < 1.44 and abs(wp.x) < 0.160:
            cx_m = 1.0 - smoothstep(0.100, 0.155, abs(wp.x))
            cz_m = smoothstep(1.23, 1.29, wp.z) * (1.0 - smoothstep(1.385, 1.435, wp.z))
            cy_m = smoothstep(-0.10, -0.16, wp.y)
            cmask = cx_m * cz_m * cy_m
            if cmask > 1e-4:
                d = dict(weights[vi])
                target = {"spine_02": 0.78, "spine_03": 0.22}
                all_k = set(d.keys()) | set(target.keys())
                res = {}
                for k in all_k:
                    val = (1.0 - cmask) * d.get(k, 0.0) + cmask * target.get(k, 0.0)
                    if val > 1e-5:
                        res[k] = val
                s = sum(res.values())
                if s > 1e-8:
                    weights[vi] = {k: val / s for k, val in res.items()}

    write_vgroup_dict(g, weights, max_influences=4)
    add_deform_modifiers(g, arm_obj, thick_m=0.0024, cs_factor=0.50, cs_iters=5)
    return g


def build_shorts(body_obj, arm_obj, col, logo_aspect):
    """Build glass-smooth 5-bu polyester gym shorts by draping watertight shell BEFORE cutting."""
    # 1. Subdivide + smooth uncut watertight body FIRST (melts all low-poly thigh ridges!)
    g = make_smooth_body_shell(body_obj, "Extra_yellow_Uniform_Shorts", col, subdiv_levels=2, smooth_iters=16)
    mw = g.matrix_world
    mw_inv = mw.inverted()

    waist_z = 1.045  # Tucked 13 cm underneath T-shirt bottom hem (0.915)
    hem_z = 0.585    # Clean above-knee 5-bu length (~8 cm above knee pivot at 0.504)

    # 2. Drape hips & thighs smoothly along glass-smooth vertex normals
    bm = bmesh.new()
    bm.from_mesh(g.data)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)

    thigh_segs = {}
    for side, sgn in (("l", 1.0), ("r", -1.0)):
        b = arm_obj.data.bones[f"thigh_{side}"]
        thigh_segs[sgn] = (arm_obj.matrix_world @ b.head_local, arm_obj.matrix_world @ b.tail_local)

    for v in bm.verts:
        wp = mw @ v.co
        # Ignore arms/hands (abs(x) > 0.34) and upper torso/lower shins
        if abs(wp.x) > 0.34 or wp.z > 1.12 or wp.z < 0.50:
            continue
        wn = (mw.to_3x3() @ v.normal).normalized()
        if wp.z < 0.86:
            sgn = 1.0 if wp.x >= 0 else -1.0
            p0, p1 = thigh_segs[sgn]
            d = p1 - p0
            t = max(0.0, min(1.0, (wp - p0).dot(d) / max(d.length_squared, 1e-6)))
            ref_pt = p0 + d * t
        else:
            ref_pt = Vector((0.0, -0.095, wp.z))
        if (wp - ref_pt).dot(wn) < 0:
            wn = -wn

        if wp.z > 0.94:
            # Snug waistband tucked neatly underneath the T-shirt
            push = 0.015
        else:
            leg_t = smoothstep(0.94, hem_z, wp.z)
            # Smooth relaxed 5-bu A-line flare (2.0cm upper hip -> 4.6cm relaxed above-knee cuff!)
            push = 0.020 + 0.026 * leg_t
            sgn = 1.0 if wp.x >= 0 else -1.0
            inner_face = max(0.0, -wn.x * sgn)
            if abs(wp.x) < 0.11:
                push *= (1.0 - 0.30 * inner_face)

        wp = wp + wn * push

        # Gentle relaxed crotch drop (-1.0 cm) so scissor strides NEVER poke skin at crotch seam!
        crotch_m = (1.0 - smoothstep(0.03, 0.10, abs(wp.x))) * smoothstep(0.78, 0.85, wp.z) * (1.0 - smoothstep(0.89, 0.95, wp.z))
        wp.z -= 0.010 * crotch_m

        # Hard inner-thigh anti-crossing guard below crotch
        if wp.z < 0.825 and abs(wp.x) < 0.012:
            sgn = 1.0 if wp.x >= 0 else -1.0
            wp.x = sgn * 0.012

        v.co = mw_inv @ wp

    # Smooth crotch arch slightly in 3D while watertight
    laplacian_smooth_verts(
        bm,
        lambda wp, v: 0.70 * smoothstep(0.75, 0.83, wp.z) * (1.0 - smoothstep(0.88, 0.95, wp.z)) * (1.0 - smoothstep(0.05, 0.12, abs(wp.x))),
        mw, mw_inv, iters=12, factor=0.42, smooth_z=True, pin_boundary=False,
    )
    bm.to_mesh(g.data)
    bm.free()

    # 3. Blender C++ SMOOTH pass on the draped watertight shell -> silky-smooth tailored 5-bu shorts!
    sm2 = g.modifiers.new("DrapeSmooth", 'SMOOTH')
    sm2.factor = 0.45
    sm2.iterations = 6
    sm2.use_z = False
    apply_mod(g, sm2)

    # 4. NOW make razor-clean planar cuts on the already-smooth draped shell!
    bm = bmesh.new()
    bm.from_mesh(g.data)

    cut_planes = [
        ((0.0, 0.0, hem_z), (0.0, 0.0, 1.0), True, False),
        ((0.0, 0.0, waist_z), (0.0, 0.0, 1.0), False, True),
        ((0.35, 0.0, 0.80), (1.0, 0.0, 0.0), False, True),
        ((-0.35, 0.0, 0.80), (1.0, 0.0, 0.0), True, False),
    ]
    for p_co, p_no, clear_in, clear_out in cut_planes:
        bmesh.ops.bisect_plane(
            bm,
            geom=list(bm.verts) + list(bm.edges) + list(bm.faces),
            plane_co=mw_inv @ Vector(p_co),
            plane_no=(mw_inv.to_3x3() @ Vector(p_no)).normalized(),
            clear_inner=clear_in,
            clear_outer=clear_out,
        )

    loose = [v for v in bm.verts if not v.link_faces]
    if loose:
        bmesh.ops.delete(bm, geom=loose, context='VERTS')
    bmesh.ops.remove_doubles(bm, verts=list(bm.verts), dist=0.0015)
    keep_largest_island(bm)
    # Keep leg cuff & waistband edges strictly planar & smooth (zero dangling corner tabs!)
    for lp in get_boundary_loops(bm):
        z_avg = sum((mw @ v.co).z for v in lp) / len(lp)
        tz = waist_z if z_avg > 0.90 else hem_z
        smooth_boundary_loop(lp, mw, mw_inv, iters=6, factor=0.30, project_fn=lambda p, z=tz: Vector((p.x, p.y, z)))
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)

    # 5. Dedicated per-face LogoUV on left thigh hem (centered on front of left shorts leg!)
    uv_layer = bm.loops.layers.uv.new("LogoUV")
    l_front = [mw @ v.co for v in bm.verts if (mw @ v.co).x > 0.06 and (mw @ v.co).y < -0.07 and abs((mw @ v.co).z - 0.642) < 0.025]
    slogo_cx = sum(p.x for p in l_front) / len(l_front) if l_front else 0.190
    slogo_cz = 0.642
    slogo_w = 0.068
    slogo_h = slogo_w / logo_aspect
    for f in bm.faces:
        fc = mw @ f.calc_center_median()
        fn = (mw.to_3x3() @ f.normal).normalized()
        is_thigh_logo = (
            fc.x > 0.08
            and fc.y < -0.06
            and 0.60 < fc.z < 0.69
            and fn.y < -0.25
        )
        for loop in f.loops:
            if is_thigh_logo:
                vp = mw @ loop.vert.co
                u = 0.5 + (vp.x - slogo_cx) / slogo_w
                v_coord = 0.5 + (vp.z - slogo_cz) / slogo_h
                loop[uv_layer].uv = (u, v_coord)
            else:
                loop[uv_layer].uv = (-10.0, -10.0)

    bm.to_mesh(g.data)
    bm.free()

    for p in g.data.polygons:
        p.use_smooth = True

    # 6. Physically clean shorts weights:
    # - Waistband (z > 0.99): 100% pelvis + subtle spine_01 (ZERO thigh pull -> NO waist gap!)
    # - Hip crease (0.87..0.99): smooth pelvis <-> thigh_l/r ramp
    # - Thighs/hem (z < 0.87): 100% thigh_l / thigh_r (ZERO calf_l/r pull -> NO knee clipping!)
    weights = []
    for v in g.data.vertices:
        wp = mw @ v.co
        front_t = smoothstep(-0.02, -0.14, wp.y)
        z_low = 0.865 + 0.035 * front_t
        z_high = 0.990 + 0.010 * front_t
        pelvis_t = smoothstep(z_low, z_high, wp.z)

        spine_frac = 0.25 * smoothstep(0.995, waist_z, wp.z)
        w_spine1 = pelvis_t * spine_frac
        w_pelvis = pelvis_t * (1.0 - spine_frac)

        thigh_total = 1.0 - pelvis_t
        crotch_half = 0.024 if wp.z > 0.83 else 0.008
        l_frac = smoothstep(-crotch_half, crotch_half, wp.x)
        w_th_l = thigh_total * l_frac
        w_th_r = thigh_total * (1.0 - l_frac)

        d = {}
        if w_spine1 > 1e-4:
            d["spine_01"] = w_spine1
        if w_pelvis > 1e-4:
            d["pelvis"] = w_pelvis
        if w_th_l > 1e-4:
            d["thigh_l"] = w_th_l
        if w_th_r > 1e-4:
            d["thigh_r"] = w_th_r
        weights.append(d)

    weights = smooth_weights_topology(
        g, weights,
        lambda wp: smoothstep(0.78, 0.86, wp.z) * (1.0 - smoothstep(0.98, 1.03, wp.z)),
        iters=6, factor=0.45,
    )
    write_vgroup_dict(g, weights, max_influences=4)
    add_deform_modifiers(g, arm_obj, thick_m=0.0024, cs_factor=0.50, cs_iters=5)
    return g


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

    logo_img = bpy.data.images.load(logo_path)
    logo_aspect = logo_img.size[0] / max(logo_img.size[1], 1)

    mat_tee_outer = make_polyester_mat(
        "GymUniform_PolyBlack_Tee", (0.011, 0.012, 0.014), rough=0.76, sheen=0.14,
        logo_img=logo_img, uv_name="LogoUV",
    )
    mat_tee_inner = make_polyester_mat(
        "GymUniform_PolyBlack_Tee_Inner", (0.008, 0.009, 0.011), rough=0.84, sheen=0.06,
    )
    mat_shorts_outer = make_polyester_mat(
        "GymUniform_PolyBlack_Shorts", (0.009, 0.010, 0.012), rough=0.80, sheen=0.12,
        logo_img=logo_img, uv_name="LogoUV",
    )
    mat_shorts_inner = make_polyester_mat(
        "GymUniform_PolyBlack_Shorts_Inner", (0.007, 0.008, 0.010), rough=0.86, sheen=0.05,
    )

    tee = build_tshirt(body, arm, col, logo_aspect)
    tee.data.materials.append(mat_tee_outer)
    tee.data.materials.append(mat_tee_inner)

    shorts = build_shorts(body, arm, col, logo_aspect)
    shorts.data.materials.append(mat_shorts_outer)
    shorts.data.materials.append(mat_shorts_inner)

    # Studio floor + lighting + camera
    bm_f = bmesh.new()
    bmesh.ops.create_grid(bm_f, x_segments=1, y_segments=1, size=4.0)
    fmesh = bpy.data.meshes.new("StudioFloor_Mesh")
    bm_f.to_mesh(fmesh)
    bm_f.free()
    floor = bpy.data.objects.new("StudioFloor", fmesh)
    scene.collection.objects.link(floor)
    floor.data.materials.append(make_polyester_mat("StudioFloor_Mat", (0.36, 0.38, 0.41), rough=0.88, sheen=0.0))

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
    bg = next(n for n in world.node_tree.nodes if n.type == 'BACKGROUND')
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
    print(f"Saved: {BLEND_OUT} (Tee verts={len(tee.data.vertices)}, Shorts verts={len(shorts.data.vertices)})")


if __name__ == "__main__":
    main()
