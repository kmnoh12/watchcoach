"""Replace the low-poly watch on Aqua's left wrist in EP02 with an accurate
Samsung Galaxy Watch8 (44 mm, Graphite, SM-L330) + Sport Band (ET-SNL33).

Standalone headless usage:
  blender -b promo/scenes/reels/ep02_superset_trio.blend --factory-startup \
      --python-exit-code 1 -P promo/episodes/ep02/replace_watch.py -- \
      --output work/ep02-watch/ep02_watch_carbon.blend

Importable API:
  import replace_watch
  stats = replace_watch.replace_watch(output_path="work/ep02-watch/ep02_watch_carbon.blend")

Guarantees:
- Never renders a video or still, never touches GUI state, never modifies input .blend on disk.
- Preserves Aqua_LowPolyWatch.001 bone parenting/transform on lowerarm_l and all episode
  animations, cameras, characters, timeline markers, and set geometry byte-for-byte in logic.
- Retains existing Aqua_Watch_Display* and EP02_HTML_WatchOverdue objects, embedded HTML
  materials, UV maps, and timed visibility swap; adapts only their common XY diameter to
  Samsung's official 37.3 mm (1.5") active display circle.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import sys
from typing import Dict, List, Optional, Sequence, Tuple

import bmesh
import bpy
from mathutils import Matrix, Vector


# ---------------------------------------------------------------------------
# Official & Orthographic-Measured Dimensions (Samsung Galaxy Watch8 44mm SM-L330)
# Local frame on Aqua_LowPolyWatch.001:
#   Origin = active display center
#   +X = 3 o'clock (right-hand side: 2 capsule buttons + mic pinhole; toward hand)
#   -X = 9 o'clock (left-hand side: 2 horizontal speaker slots; toward elbow)
#   +Y = 12 o'clock (top lug -> Buckle Sport Band + integrated keeper tuck slot)
#   -Y = 6 o'clock (bottom lug -> Hole Sport Band with 10 stadium holes, tucked inside)
#   +Z = out of display face (existing display front sits at z = +0.00030 m)
# ---------------------------------------------------------------------------

CASE_HALF_W = 0.02185          # 43.70 mm official width (X, excl. side buttons)
CASE_HALF_H = 0.02300          # 46.00 mm official height (Y, lug-to-lug)
CUSHION_EXP = 2.65             # measured superellipse exponent from gw8-uk-02-front2.png

DISPLAY_Z_TOP = 0.00030        # existing Aqua_Watch_Display* / EP02_HTML_WatchOverdue top Z
DISPLAY_RADIUS = 0.01865       # 37.30 mm official active Super AMOLED diameter (1.5")
APERTURE_RADIUS = 0.01847      # smooth 96-seg inner rim just inside 24-gon chord (18.49mm), well outside UI (18.355mm)
GLASS_BEZEL_INNER_R = 0.01866  # inner top of micro-lip
GLASS_OUTER_R = 0.02060        # 41.20 mm raised circular Sapphire Crystal island diameter
GLASS_Z_TOP = 0.00046          # +0.16 mm micro-chamfer lip above OLED plane (zero UI occlusion, zero z-fight)
DECK_Z = -0.00110              # 1.56 mm step below glass top (matches 18.1% of 8.6 mm in gw8-uk-04-side.png)
CASEBACK_Z = -0.00814          # 8.60 mm official body thickness below GLASS_Z_TOP (+0.46 - 8.60 = -8.14 mm)
DOME_APEX_Z = -0.00982         # 1.68 mm BioActive sensor dome protrusion -> 10.28 mm total stack
DOME_OUTER_R = 0.01170         # 23.4 mm BioActive sensor ring diameter

LUG_HALF_W = 0.01535           # 30.70 mm official Sport Band Dynamic Lug width
STRAP_HALF_W = 0.01115         # 22.30 mm measured straight Sport Band width
BUCKLE_FLARE_HALF_W = 0.01460  # 29.20 mm measured flare around integrated keeper slot
HOLE_STRAP_THICK = 0.00250     # 2.50 mm official hole band thickness
BUCKLE_STRAP_THICK = 0.00295   # ~3.0 mm buckle band thickness

CASE_SEG = 96                  # multiple of 8 and 24 for exact alignment with 24-gon display


# ---------------------------------------------------------------------------
# PBR Material Builders (EEVEE & Cycles physically-plausible Watch8 Graphite)
# ---------------------------------------------------------------------------

def _clear_links_and_nodes(nt: bpy.types.NodeTree):
    nt.links.clear()
    nt.nodes.clear()


def _get_or_rebuild_mat(name: str) -> bpy.types.Material:
    mat = bpy.data.materials.get(name)
    if mat is None:
        mat = bpy.data.materials.new(name)
    return mat


def ensure_watch8_materials() -> Dict[str, bpy.types.Material]:
    mats: Dict[str, bpy.types.Material] = {}

    # 1. Brushed Graphite Armor Aluminum (#5b6166 cool gunmetal, radial/linear brush variation)
    m_alu = _get_or_rebuild_mat("GW8_ArmorAluminum_Graphite")
    nt = m_alu.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    tex_coord = nt.nodes.new("ShaderNodeTexCoord")
    mapping = nt.nodes.new("ShaderNodeMapping")
    mapping.inputs["Scale"].default_value = (180.0, 180.0, 420.0)
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 3.2
    noise.inputs["Detail"].default_value = 6.0
    noise.inputs["Roughness"].default_value = 0.55
    col_ramp = nt.nodes.new("ShaderNodeValToRGB")
    col_ramp.color_ramp.elements[0].position = 0.25
    col_ramp.color_ramp.elements[0].color = (0.195, 0.212, 0.232, 1.0)
    col_ramp.color_ramp.elements[1].position = 0.75
    col_ramp.color_ramp.elements[1].color = (0.265, 0.285, 0.308, 1.0)
    rough_map = nt.nodes.new("ShaderNodeMapRange")
    rough_map.inputs["From Min"].default_value = 0.0
    rough_map.inputs["From Max"].default_value = 1.0
    rough_map.inputs["To Min"].default_value = 0.26
    rough_map.inputs["To Max"].default_value = 0.35
    bump = nt.nodes.new("ShaderNodeBump")
    bump.inputs["Strength"].default_value = 0.035
    bump.inputs["Distance"].default_value = 0.00012
    bsdf.inputs["Metallic"].default_value = 1.0
    if "Coat Weight" in bsdf.inputs:
        bsdf.inputs["Coat Weight"].default_value = 0.12
        bsdf.inputs["Coat Roughness"].default_value = 0.18
    nt.links.new(tex_coord.outputs["Object"], mapping.inputs["Vector"])
    nt.links.new(mapping.outputs["Vector"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], col_ramp.inputs["Fac"])
    nt.links.new(noise.outputs["Fac"], rough_map.inputs["Value"])
    nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
    nt.links.new(col_ramp.outputs["Color"], bsdf.inputs["Base Color"])
    nt.links.new(rough_map.outputs["Result"], bsdf.inputs["Roughness"])
    nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_alu.diffuse_color = (0.355, 0.380, 0.405, 1.0)
    m_alu.metallic = 1.0
    m_alu.roughness = 0.30
    mats["alu_graphite"] = m_alu

    # 2. Glossy Black Sapphire Crystal Island / Bezel
    m_sapph = _get_or_rebuild_mat("GW8_Sapphire_Bezel")
    nt = m_sapph.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = (0.005, 0.0055, 0.007, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["IOR"].default_value = 1.77
    bsdf.inputs["Roughness"].default_value = 0.03
    if "Coat Weight" in bsdf.inputs:
        bsdf.inputs["Coat Weight"].default_value = 1.0
        bsdf.inputs["Coat IOR"].default_value = 1.77
        bsdf.inputs["Coat Roughness"].default_value = 0.015
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_sapph.diffuse_color = (0.015, 0.016, 0.020, 1.0)
    m_sapph.metallic = 0.0
    m_sapph.roughness = 0.03
    mats["sapphire_bezel"] = m_sapph

    # 3. Dark Recess (mic pinhole, speaker slots, button collar, split seam)
    m_rec = _get_or_rebuild_mat("GW8_DarkRecess")
    nt = m_rec.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = (0.012, 0.013, 0.015, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["Roughness"].default_value = 0.78
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_rec.diffuse_color = (0.02, 0.02, 0.025, 1.0)
    m_rec.roughness = 0.78
    mats["dark_recess"] = m_rec

    # 4. Rear Caseback Dark Slate Ring
    m_back = _get_or_rebuild_mat("GW8_Caseback_Slate")
    nt = m_back.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = (0.052, 0.057, 0.065, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["Roughness"].default_value = 0.45
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_back.diffuse_color = (0.16, 0.17, 0.19, 1.0)
    m_back.roughness = 0.45
    mats["caseback_slate"] = m_back

    # 5. Brushed Silver (BioActive Sensor outer split ring & Dynamic Lug latches)
    m_silv = _get_or_rebuild_mat("GW8_Sensor_Silver")
    nt = m_silv.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = (0.58, 0.60, 0.63, 1.0)
    bsdf.inputs["Metallic"].default_value = 1.0
    bsdf.inputs["Roughness"].default_value = 0.25
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_silv.diffuse_color = (0.68, 0.70, 0.72, 1.0)
    m_silv.metallic = 1.0
    m_silv.roughness = 0.25
    mats["sensor_silver"] = m_silv

    # 6. BioActive Sensor Optical Glass Window + Warm/Blue LED accents
    m_sglass = _get_or_rebuild_mat("GW8_Sensor_Glass")
    nt = m_sglass.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = (0.015, 0.017, 0.022, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["IOR"].default_value = 1.60
    bsdf.inputs["Roughness"].default_value = 0.03
    if "Coat Weight" in bsdf.inputs:
        bsdf.inputs["Coat Weight"].default_value = 1.0
        bsdf.inputs["Coat Roughness"].default_value = 0.02
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_sglass.diffuse_color = (0.03, 0.035, 0.04, 1.0)
    m_sglass.roughness = 0.03
    mats["sensor_glass"] = m_sglass

    m_led_w = _get_or_rebuild_mat("GW8_Sensor_LED_Warm")
    nt = m_led_w.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = (0.56, 0.43, 0.16, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["Roughness"].default_value = 0.15
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_led_w.diffuse_color = (0.72, 0.60, 0.28, 1.0)
    mats["sensor_led_warm"] = m_led_w

    m_led_b = _get_or_rebuild_mat("GW8_Sensor_LED_Blue")
    nt = m_led_b.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = (0.11, 0.14, 0.46, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["Roughness"].default_value = 0.15
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_led_b.diffuse_color = (0.22, 0.26, 0.62, 1.0)
    mats["sensor_led_blue"] = m_led_b

    # 7. Sport Band Graphite HNBR Elastomer (matte soft-touch slate gray + micro roughness breakup)
    m_hnbr = _get_or_rebuild_mat("GW8_Strap_HNBR_Graphite")
    nt = m_hnbr.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    tex_coord = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 520.0
    noise.inputs["Detail"].default_value = 4.0
    rmap = nt.nodes.new("ShaderNodeMapRange")
    rmap.inputs["To Min"].default_value = 0.58
    rmap.inputs["To Max"].default_value = 0.68
    bsdf.inputs["Base Color"].default_value = (0.092, 0.100, 0.112, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["IOR"].default_value = 1.50
    if "Specular IOR Level" in bsdf.inputs:
        bsdf.inputs["Specular IOR Level"].default_value = 0.40
    nt.links.new(tex_coord.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], rmap.inputs["Value"])
    nt.links.new(rmap.outputs["Result"], bsdf.inputs["Roughness"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_hnbr.diffuse_color = (0.27, 0.29, 0.315, 1.0)
    m_hnbr.roughness = 0.63
    mats["strap_hnbr"] = m_hnbr

    # 8. Watch8 Knurled Dark Edge Notches (2 notches at each lug-to-strap transition)
    m_notch = _get_or_rebuild_mat("GW8_Strap_Notch_Dark")
    nt = m_notch.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    tex_coord = nt.nodes.new("ShaderNodeTexCoord")
    wave = nt.nodes.new("ShaderNodeTexWave")
    wave.wave_type = "BANDS"
    wave.inputs["Scale"].default_value = 260.0
    bump = nt.nodes.new("ShaderNodeBump")
    bump.inputs["Strength"].default_value = 0.18
    bump.inputs["Distance"].default_value = 0.0003
    bsdf.inputs["Base Color"].default_value = (0.030, 0.033, 0.038, 1.0)
    bsdf.inputs["Metallic"].default_value = 0.0
    bsdf.inputs["Roughness"].default_value = 0.78
    nt.links.new(tex_coord.outputs["Object"], wave.inputs["Vector"])
    nt.links.new(wave.outputs["Fac"], bump.inputs["Height"])
    nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_notch.diffuse_color = (0.10, 0.11, 0.12, 1.0)
    m_notch.roughness = 0.78
    mats["strap_notch"] = m_notch

    # 9. Brushed Graphite Metal Pin Buckle
    m_bkl = _get_or_rebuild_mat("GW8_Buckle_Graphite")
    nt = m_bkl.node_tree
    _clear_links_and_nodes(nt)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    tex_coord = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 320.0
    noise.inputs["Detail"].default_value = 5.0
    rmap = nt.nodes.new("ShaderNodeMapRange")
    rmap.inputs["To Min"].default_value = 0.28
    rmap.inputs["To Max"].default_value = 0.36
    bsdf.inputs["Base Color"].default_value = (0.210, 0.228, 0.248, 1.0)
    bsdf.inputs["Metallic"].default_value = 1.0
    nt.links.new(tex_coord.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], rmap.inputs["Value"])
    nt.links.new(rmap.outputs["Result"], bsdf.inputs["Roughness"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    m_bkl.diffuse_color = (0.34, 0.365, 0.39, 1.0)
    m_bkl.metallic = 1.0
    m_bkl.roughness = 0.32
    mats["buckle_graphite"] = m_bkl

    return mats


# ---------------------------------------------------------------------------
# Geometry Helpers & Cushion Math
# ---------------------------------------------------------------------------

def cushion_radius(phi: float, a: float = CASE_HALF_W, b: float = CASE_HALF_H, p: float = CUSHION_EXP) -> float:
    ca = abs(math.cos(phi)) / a
    sb = abs(math.sin(phi)) / b
    return (ca ** p + sb ** p) ** (-1.0 / p)


def cushion_xy(phi: float) -> Tuple[float, float]:
    r = cushion_radius(phi)
    return r * math.cos(phi), r * math.sin(phi)


def lug_pocket_depth(phi: float, z: float) -> float:
    """Smooth recessed Dynamic Lug pocket at 12 & 6 o'clock (|x| <= 15.35 mm, z in [-7.3, -2.2] mm)."""
    x, y = cushion_xy(phi)
    if abs(y) < 0.015:
        return 0.0
    ax = abs(x)
    if ax >= LUG_HALF_W:
        return 0.0
    # Smooth horizontal profile inside |x| < 15.35 mm
    ux = math.cos(0.5 * math.pi * min(1.0, ax / LUG_HALF_W)) ** 0.65
    # Smooth vertical profile between deck (-2.1 mm) and caseback (-7.4 mm)
    z_mid = -0.00475
    z_half = 0.00255
    dz = abs(z - z_mid) / z_half
    if dz >= 1.0:
        return 0.0
    uz = math.cos(0.5 * math.pi * dz) ** 0.75
    return 0.00145 * ux * uz


def finalize_bmesh_object(
    bm: bmesh.types.BMesh,
    name: str,
    materials: Sequence[bpy.types.Material],
    parent: bpy.types.Object,
    collections: Sequence[bpy.types.Collection],
    sharp_angle_deg: float = 34.0,
) -> bpy.types.Object:
    # Remove any isolated 0-edge vertices (e.g. interior grid points of multi-cell openings)
    loose = [v for v in bm.verts if not v.link_edges]
    if loose:
        bmesh.ops.delete(bm, geom=loose, context="VERTS")
    bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=1e-6)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    bm.verts.ensure_lookup_table()
    bm.edges.ensure_lookup_table()
    bm.faces.ensure_lookup_table()

    # Enforce strictly positive outward signed volume on every closed connected component
    # Use a triangulated temporary bmesh centered at each island's centroid (exact match to qa_check.py!)
    bm_tri = bm.copy()
    bmesh.ops.triangulate(bm_tri, faces=bm_tri.faces[:])
    bm_tri.verts.ensure_lookup_table()
    bm_tri.edges.ensure_lookup_table()
    bm_tri.faces.ensure_lookup_table()

    vis = [False] * len(bm.verts)
    for vi in range(len(bm.verts)):
        if vis[vi]:
            continue
        comp_v = set()
        stack = [vi]
        vis[vi] = True
        while stack:
            u = stack.pop()
            comp_v.add(u)
            for e in bm.verts[u].link_edges:
                w = e.other_vert(bm.verts[u]).index
                if not vis[w]:
                    vis[w] = True
                    stack.append(w)
        comp_edges = [e for e in bm.edges if e.verts[0].index in comp_v]
        if any(len(e.link_faces) != 2 for e in comp_edges):
            continue
        # Compute exact 64-bit signed volume around island centroid from triangulated copy
        cx = sum(float(bm_tri.verts[idx].co.x) for idx in comp_v) / len(comp_v)
        cy = sum(float(bm_tri.verts[idx].co.y) for idx in comp_v) / len(comp_v)
        cz = sum(float(bm_tri.verts[idx].co.z) for idx in comp_v) / len(comp_v)
        vol6 = 0.0
        for tf in bm_tri.faces:
            if tf.verts[0].index not in comp_v:
                continue
            p0, p1, p2 = tf.verts[0].co, tf.verts[1].co, tf.verts[2].co
            ax, ay, az = float(p0.x) - cx, float(p0.y) - cy, float(p0.z) - cz
            bx_, by_, bz_ = float(p1.x) - cx, float(p1.y) - cy, float(p1.z) - cz
            cx_, cy_, cz_ = float(p2.x) - cx, float(p2.y) - cy, float(p2.z) - cz
            vol6 += ax * (by_ * cz_ - bz_ * cy_) + ay * (bz_ * cx_ - bx_ * cz_) + az * (bx_ * cy_ - by_ * cx_)
        if vol6 < 0.0:
            comp_faces = [f for f in bm.faces if f.verts[0].index in comp_v]
            bmesh.ops.reverse_faces(bm, faces=comp_faces)

    bm_tri.free()

    bm.verts.ensure_lookup_table()
    bm.edges.ensure_lookup_table()
    bm.faces.ensure_lookup_table()

    for f in bm.faces:
        f.smooth = True

    me = bpy.data.meshes.new(name)
    bm.to_mesh(me)

    # Mark crisp hard-surface edges via sharp_edge attribute (Blender 5.x)
    ang_rad = math.radians(sharp_angle_deg)
    sharp_flags = [False] * len(bm.edges)
    for idx, e in enumerate(bm.edges):
        if len(e.link_faces) == 2 and e.calc_face_angle(0.0) > ang_rad:
            sharp_flags[idx] = True
    bm.free()

    if any(sharp_flags):
        sh_attr = me.attributes.get("sharp_edge") or me.attributes.new("sharp_edge", "BOOLEAN", "EDGE")
        sh_attr.data.foreach_set("value", sharp_flags)

    for mat in materials:
        me.materials.append(mat)

    me.validate()
    me.update()

    ob = bpy.data.objects.new(name, me)
    for col in collections:
        col.objects.link(ob)
    ob.parent = parent
    ob.matrix_parent_inverse = Matrix.Identity(4)
    ob.location = (0.0, 0.0, 0.0)
    ob.rotation_mode = "XYZ"
    ob.rotation_euler = (0.0, 0.0, 0.0)
    ob.scale = (1.0, 1.0, 1.0)
    return ob


def unwrap_smart_uv(ob: bpy.types.Object):
    """Pure-bmesh disjoint shelf-packed normal-projection UVs (zero bpy.ops, 0% overlap, 0 zero-area)."""
    me = ob.data
    bm = bmesh.new()
    bm.from_mesh(me)
    bm.faces.ensure_lookup_table()
    uv_lay = bm.loops.layers.uv.get("UVMap") or bm.loops.layers.uv.new("UVMap")

    # Dominant axis projection per face (0:+X, 1:-X, 2:+Y, 3:-Y, 4:+Z, 5:-Z)
    def face_bucket(f: bmesh.types.BMFace) -> int:
        n = f.normal
        ax, ay, az = abs(n.x), abs(n.y), abs(n.z)
        if ax >= ay and ax >= az:
            return 0 if n.x >= 0.0 else 1
        if ay >= ax and ay >= az:
            return 2 if n.y >= 0.0 else 3
        return 4 if n.z >= 0.0 else 5

    def project_co(co: Vector, bkt: int) -> Tuple[float, float]:
        if bkt == 0:
            return (co.y, co.z)
        if bkt == 1:
            return (-co.y, co.z)
        if bkt == 2:
            return (-co.x, co.z)
        if bkt == 3:
            return (co.x, co.z)
        if bkt == 4:
            return (co.x, co.y)
        return (-co.x, co.y)

    buckets = [face_bucket(f) for f in bm.faces]
    visited = [False] * len(bm.faces)
    islands: List[Tuple[int, List[bmesh.types.BMFace], float, float, float, float]] = []

    for fi, f in enumerate(bm.faces):
        if visited[fi]:
            continue
        bkt = buckets[fi]
        comp = []
        stack = [fi]
        visited[fi] = True
        while stack:
            cur = stack.pop()
            cf = bm.faces[cur]
            comp.append(cf)
            for e in cf.edges:
                for nf in e.link_faces:
                    ni = nf.index
                    if not visited[ni] and buckets[ni] == bkt:
                        visited[ni] = True
                        stack.append(ni)
        us, vs = [], []
        for cf in comp:
            for l in cf.loops:
                u, v = project_co(l.vert.co, bkt)
                us.append(u)
                vs.append(v)
        u0, u1 = min(us), max(us)
        v0, v1 = min(vs), max(vs)
        w = max(u1 - u0, 1e-6)
        h = max(v1 - v0, 1e-6)
        islands.append((bkt, comp, u0, v0, w, h))

    # Sort tallest islands first for clean shelf packing
    islands.sort(key=lambda item: item[5], reverse=True)
    total_area = sum((it[4] * 1.08) * (it[5] * 1.08) for it in islands)
    row_target_w = max(math.sqrt(total_area) * 1.22, max((it[4] * 1.08 for it in islands), default=1e-4))
    pad = row_target_w * 0.012

    placed = []
    cur_x = 0.0
    cur_y = 0.0
    row_h = 0.0
    max_x = 0.0
    for bkt, comp, u0, v0, w, h in islands:
        if cur_x > 0.0 and cur_x + w + pad > row_target_w:
            cur_y += row_h + pad
            cur_x = 0.0
            row_h = 0.0
        placed.append((bkt, comp, u0, v0, cur_x, cur_y))
        cur_x += w + pad
        max_x = max(max_x, cur_x)
        row_h = max(row_h, h)
    total_h = cur_y + row_h
    span = max(max_x, total_h, 1e-6)
    scale = 0.94 / span

    for bkt, comp, u0, v0, ox, oy in placed:
        for cf in comp:
            for l in cf.loops:
                u, v = project_co(l.vert.co, bkt)
                l[uv_lay].uv = (0.03 + (ox + (u - u0)) * scale, 0.03 + (oy + (v - v0)) * scale)

    bm.to_mesh(me)
    bm.free()
    me.update()


# ---------------------------------------------------------------------------
# 1. Existing Circular Display Adaptation (Preserves Objects, Materials, UVs, Animation)
# ---------------------------------------------------------------------------

def adapt_existing_displays(root: bpy.types.Object, target_radius: float = DISPLAY_RADIUS) -> Dict[str, dict]:
    """Adapt XY diameter of Aqua_Watch_Display* and EP02_HTML_WatchOverdue to 37.3 mm while
    preserving object datablocks, materials, UV layouts, Z placement, and visibility actions."""
    adapted: Dict[str, dict] = {}
    for ch in root.children:
        if ch.type != "MESH":
            continue
        if ch.name.startswith("Aqua_Watch_Display") or ch.name == "EP02_HTML_WatchOverdue":
            me = ch.data
            cur_r = max((math.hypot(v.co.x, v.co.y) for v in me.vertices), default=0.0)
            scale_xy = target_radius / cur_r if cur_r > 1e-6 else 1.0
            if abs(scale_xy - 1.0) > 1e-6:
                for v in me.vertices:
                    v.co.x *= scale_xy
                    v.co.y *= scale_xy
                me.update()
            # Ensure hidden non-front faces (nz <= 0.5) do not have collapsed zero-area UVs at (0,0),
            # while leaving all front-facing (+Z) active HTML UI UVs 100% untouched!
            if me.uv_layers:
                uv_data = me.uv_layers.active.data
                non_front_idx = 0
                for poly in me.polygons:
                    if poly.normal.z > 0.5:
                        continue
                    pts = [uv_data[li].uv for li in poly.loop_indices]
                    a2 = sum(
                        pts[i].x * pts[(i + 1) % len(pts)].y - pts[(i + 1) % len(pts)].x * pts[i].y
                        for i in range(len(pts))
                    )
                    if abs(a2) < 1e-10:
                        # Place tiny disjoint UV patch in pure-black outer corner (u,v in 0.005..0.045)
                        gx = non_front_idx % 8
                        gy = non_front_idx // 8
                        non_front_idx += 1
                        cx_uv = 0.006 + gx * 0.005
                        cy_uv = 0.006 + gy * 0.005
                        n_l = len(poly.loop_indices)
                        for k, li in enumerate(poly.loop_indices):
                            ang = 2.0 * math.pi * k / n_l
                            uv_data[li].uv = (cx_uv + 0.0018 * math.cos(ang), cy_uv + 0.0018 * math.sin(ang))
                me.update()
            new_r = max((math.hypot(v.co.x, v.co.y) for v in me.vertices), default=0.0)
            adapted[ch.name] = {
                "mesh_name": me.name,
                "old_diameter_mm": round(cur_r * 2000.0, 3),
                "new_diameter_mm": round(new_r * 2000.0, 3),
                "z_top_mm": round(max(v.co.z for v in me.vertices) * 1000.0, 3),
                "materials": [m.name for m in me.materials if m],
                "uv_layers": [u.name for u in me.uv_layers],
                "has_action": bool(ch.animation_data and ch.animation_data.action),
            }
    return adapted


# ---------------------------------------------------------------------------
# 2. Cushion Case + Raised Circular Sapphire Island + Rear Details + BioActive Dome
# ---------------------------------------------------------------------------

def build_watch_case(
    root: bpy.types.Object,
    collections: Sequence[bpy.types.Collection],
    mats: Dict[str, bpy.types.Material],
) -> bpy.types.Object:
    """Build Aqua_Watch_Case.001 as a single closed, watertight 96-segment manifold mesh with:
    - Circular raised Sapphire Crystal island (41.20 mm outer, 36.94 mm inner aperture, +1.56 mm step)
    - Brushed Graphite Armor Aluminum cushion chassis (46.00 x 43.70 mm, superellipse p=2.65)
    - Recessed 12 & 6 o'clock Dynamic Lug pockets (30.70 mm span)
    - Right-flank (+X) center mic pinhole & Left-flank (-X) twin horizontal speaker slots
    - Dark slate caseback with 4 corner tri-wing screw wells, 12/6 lug release buttons, (+X,+Y) vent port
    - Convex BioActive optical sensor dome (23.4 mm outer split silver ring + dark glass + warm/blue LEDs)
    """
    mat_list = [
        mats["alu_graphite"],     # 0: brushed Graphite cushion case
        mats["sapphire_bezel"],   # 1: glossy black Sapphire Crystal island
        mats["dark_recess"],      # 2: mic, speaker slots, sensor split seam, deep wells
        mats["caseback_slate"],   # 3: dark slate caseback ring
        mats["sensor_silver"],    # 4: BioActive sensor brushed silver outer ring
        mats["sensor_glass"],     # 5: BioActive optical lens window
        mats["sensor_led_warm"],  # 6: warm optical emitter chips
        mats["sensor_led_blue"],  # 7: violet-blue optical emitter chips
    ]

    bm = bmesh.new()
    phis = [2.0 * math.pi * i / CASE_SEG for i in range(CASE_SEG)]

    # Define ordered profile rings from top well center -> sapphire -> cushion -> caseback -> dome center
    # Each entry: (kind, param, z, band_mat_idx_from_prev_ring)
    ring_specs = [
        ("circle", 0.01250, -0.00225, 2),                 # 0: well floor inner ring (>1.5mm below display z=-0.7mm)
        ("circle", 0.01710, -0.00225, 2),                 # 1: well floor outer ring (angled 58-deg wall up to aperture -> 0 back-to-back!)
        ("circle", APERTURE_RADIUS, DISPLAY_Z_TOP - 0.00002, 1),  # 2: aperture lip meeting display perimeter
        ("circle", GLASS_BEZEL_INNER_R, GLASS_Z_TOP, 1),  # 3: 45-deg sapphire inner micro-lip
        ("circle", 0.02024, GLASS_Z_TOP, 1),              # 4: flat glossy black sapphire bezel ring
        ("circle", GLASS_OUTER_R, GLASS_Z_TOP - 0.00034, 1),      # 5: outer sapphire top chamfer
        ("circle", GLASS_OUTER_R, DECK_Z, 1),             # 6: vertical sapphire island base (step = 1.56 mm)
        ("blend",  0.48, DECK_Z - 0.00005, 0),            # 7: brushed aluminum cushion deck mid-ring
        ("cush",   0.974, DECK_Z - 0.00014, 0),           # 8: cushion deck outer shoulder
        ("cush",   0.996, DECK_Z - 0.00058, 0),           # 9: outer bright top bevel
        ("cush",   1.000, -0.00210, 0),                   # 10: upper rim at full 46.00 x 43.70 mm above lug pocket!
        ("flank",  1.000, -0.00330, 0),                   # 11: upper-mid flank (button/speaker/mic band top)
        ("flank",  1.000, -0.00590, 0),                   # 12: lower-mid flank (button/speaker/mic band bot)
        ("flank",  1.000, -0.00705, 0),                   # 13: lower flank
        ("cush",   0.982, -0.00765, 0),                   # 14: bottom case chamfer
        ("cush",   0.928, CASEBACK_Z, 0),                 # 15: caseback perimeter edge
        ("cush",   0.760, CASEBACK_Z, 3),                 # 16: caseback outer detail band (screws/lug release/port)
        ("circle", 0.01360, CASEBACK_Z, 3),               # 17: caseback inner flat ring
        ("circle", DOME_OUTER_R, -0.00822, 3),            # 18: BioActive sensor module rim
        ("circle", 0.01135, -0.00855, 4),                 # 19: silver ring outer bevel
        ("circle", 0.00910, -0.00912, 4),                 # 20: silver split ring mid
        ("circle", 0.00680, -0.00950, 4),                 # 21: optical glass window rim
        ("circle", 0.00440, -0.00970, 5),                 # 22: outer LED ring
        ("circle", 0.00220, -0.00979, 5),                 # 23: inner photodiode ring
    ]

    rings: List[List[bmesh.types.BMVert]] = []
    for kind, prm, z, _ in ring_specs:
        ring_verts = []
        for phi in phis:
            rc = cushion_radius(phi)
            if kind == "circle":
                r = prm
            elif kind == "blend":
                r = GLASS_OUTER_R + prm * (0.974 * rc - GLASS_OUTER_R)
            elif kind == "cush":
                r = prm * rc
            elif kind == "flank":
                r = prm * rc - lug_pocket_depth(phi, z)
            else:
                r = prm
            ring_verts.append(bm.verts.new((r * math.cos(phi), r * math.sin(phi), z)))
        rings.append(ring_verts)

    # Top center cap (well floor at z = -0.00205 m, normal -Z? Wait: inside well faces +Z!)
    v_top_center = bm.verts.new((0.0, 0.0, -0.00205))
    for i in range(CASE_SEG):
        j = (i + 1) % CASE_SEG
        f = bm.faces.new((v_top_center, rings[0][i], rings[0][j]))
        f.material_index = 2

    # Quad bands between consecutive rings (outward winding)
    band_faces: Dict[int, List[bmesh.types.BMFace]] = {}
    for k in range(1, len(ring_specs)):
        mat_idx = ring_specs[k][3]
        bfaces = []
        ra, rb = rings[k - 1], rings[k]
        for i in range(CASE_SEG):
            j = (i + 1) % CASE_SEG
            f = bm.faces.new((ra[i], rb[i], rb[j], ra[j]))
            f.material_index = mat_idx
            bfaces.append(f)
        band_faces[k] = bfaces

    # Bottom center cap (BioActive dome apex at z = DOME_APEX_Z, normal -Z)
    v_bot_center = bm.verts.new((0.0, 0.0, DOME_APEX_Z))
    for i in range(CASE_SEG):
        j = (i + 1) % CASE_SEG
        f = bm.faces.new((v_bot_center, rings[-1][j], rings[-1][i]))
        f.material_index = 5

    # --- Physical Flank & Caseback Recessed Details (Manifold Quad Insets) ---
    # Flank band k=12 spans z = [-3.85, -5.35] mm around all 96 angular segments:
    #   i = 0, 95 wraps around phi = 0 (+X, 3 o'clock center mic pinhole!)
    #   i = 48 wraps around phi = pi (-X, 9 o'clock left flank speaker slots!)
    flank_mid = band_faces[12]

    # 1) Right-side (+X) center mic pinhole at y = 0, z = -4.60 mm + 2 deep button sockets!
    # Button sockets span i = 2..10 (upper Home button, y ~ +4..+14 mm) and i = 86..94 (lower Back button, y ~ -14..-4 mm)
    # Recessed -1.45 mm inward so button caps (+0.55 mm) sit ~2.0 mm from socket floor (zero z-fight!)
    btn_sock_u = [flank_mid[i] for i in range(2, 11)]
    btn_sock_l = [flank_mid[i] for i in range(85, 94)]
    for bsock in (btn_sock_u, btn_sock_l):
        res_bs = bmesh.ops.inset_region(
            bm, faces=bsock, use_boundary=True, use_even_offset=True,
            thickness=0.00022, depth=-0.00145
        )
        for f in bsock + list(res_bs.get("faces", [])):
            f.material_index = 2

    mic_faces = [flank_mid[95], flank_mid[0]]
    res_mic = bmesh.ops.inset_region(
        bm, faces=mic_faces, use_boundary=True, use_even_offset=True,
        thickness=0.00048, depth=-0.00065
    )
    for f in mic_faces + list(res_mic.get("faces", [])):
        f.material_index = 2

    # 2) Left-side (-X) twin horizontal capsule speaker slots (above & below y = 0 on 9 o'clock flank)
    spk_upper = [flank_mid[42], flank_mid[43], flank_mid[44], flank_mid[45]]
    spk_lower = [flank_mid[50], flank_mid[51], flank_mid[52], flank_mid[53]]
    for spk_grp in (spk_upper, spk_lower):
        res_s = bmesh.ops.inset_region(
            bm, faces=spk_grp, use_boundary=True, use_even_offset=True,
            thickness=0.00034, depth=-0.00068
        )
        for f in spk_grp + list(res_s.get("faces", [])):
            f.material_index = 2

    # 3) Caseback details on band k=17 (between 0.76*R_cush and r=13.6mm at z = CASEBACK_Z):
    cb_band = band_faces[17]
    # 2 Dynamic Lug release pill buttons at 12 o'clock (i=22..25, phi~90°) and 6 o'clock (i=70..73, phi~270°)
    for lug_rel in ([cb_band[22], cb_band[23], cb_band[24], cb_band[25]],
                    [cb_band[70], cb_band[71], cb_band[72], cb_band[73]]):
        res_lr = bmesh.ops.inset_region(
            bm, faces=lug_rel, use_boundary=True, use_even_offset=True,
            thickness=0.00042, depth=-0.00028
        )
        for f in list(res_lr.get("faces", [])):
            f.material_index = 2
        for f in lug_rel:
            f.material_index = 3

    # 4 Corner recessed tri-wing screw wells at 45°, 135°, 225°, 315° (indices 11, 35, 59, 83)
    screw_faces = [cb_band[11], cb_band[35], cb_band[59], cb_band[83]]
    res_scr = bmesh.ops.inset_individual(bm, faces=screw_faces, thickness=0.00045, depth=-0.00032)
    for f in screw_faces + list(res_scr.get("faces", [])):
        f.material_index = 2

    # 1 Circular barometer/pressure vent port at (+X, +Y) behind upper button (phi ~ 37°, index 9..10)
    vent_faces = [cb_band[8], cb_band[9]]
    res_vent = bmesh.ops.inset_region(
        bm, faces=vent_faces, use_boundary=True, use_even_offset=True,
        thickness=0.00045, depth=-0.00038
    )
    for f in vent_faces + list(res_vent.get("faces", [])):
        f.material_index = 2

    # 4) BioActive Sensor split silver line (along y ≈ 0 at i = 0, 95 and i = 47, 48 on bands 20, 21)
    for k_silv in (20, 21):
        for idx_seam in (0, 47, 48, 95):
            band_faces[k_silv][idx_seam].material_index = 2

    # 5) BioActive Sensor 4 outer optical LEDs on band 22 (2 warm gold at 90°/270°, 2 blue-violet at 45°/225° + 135°/315°)
    # Matches gw8-uk-06-dynamic.png: top & bottom warm yellow-white LEDs, diagonal violet-blue sensors!
    led_band = band_faces[22]
    for idx_w in (23, 24, 71, 72):
        led_band[idx_w].material_index = 6
    for idx_b in (11, 12, 35, 36, 59, 60, 83, 84):
        led_band[idx_b].material_index = 7

    ob = finalize_bmesh_object(bm, "Aqua_Watch_Case.001", mat_list, root, collections, sharp_angle_deg=32.0)
    unwrap_smart_uv(ob)
    return ob


# ---------------------------------------------------------------------------
# 3. Right-Hand-Side Capsule Buttons (Home/Power + Back)
# ---------------------------------------------------------------------------

def _stadium_point(u_len: float, v_rad: float, theta: float) -> Tuple[float, float]:
    """2D stadium/pill contour of total length 2*(u_len + v_rad) and height 2*v_rad."""
    ct, st = math.cos(theta), math.sin(theta)
    s_off = u_len if ct >= 0.0 else -u_len
    return s_off + v_rad * ct, v_rad * st


def build_side_button(
    name: str,
    y_center: float,
    root: bpy.types.Object,
    collections: Sequence[bpy.types.Collection],
    mats: Dict[str, bpy.types.Material],
) -> bpy.types.Object:
    """Build a closed manifold capsule side button + recessed dark surround collar on the +X cushion flank."""
    # Sample cushion flank position and outward tangent/normal at y_center on +X side
    phi_c = math.atan2(y_center, cushion_radius(math.asin(y_center / CASE_HALF_H)))
    # Refine phi so y(phi) == y_center
    for _ in range(8):
        x0, y0 = cushion_xy(phi_c)
        phi_c += (y_center - y0) / max(0.010, CASE_HALF_H)
    x_flank, y_flank = cushion_xy(phi_c)
    dx, dy = (
        cushion_xy(phi_c + 1e-3)[0] - cushion_xy(phi_c - 1e-3)[0],
        cushion_xy(phi_c + 1e-3)[1] - cushion_xy(phi_c - 1e-3)[1],
    )
    tang_xy = Vector((dx, dy, 0.0)).normalized()          # along curved flank (+Y-ish)
    nrm_xy = Vector((tang_xy.y, -tang_xy.x, 0.0)).normalized()
    if nrm_xy.x < 0.0:
        nrm_xy.negate()
    up_z = Vector((0.0, 0.0, 1.0))
    center = Vector((x_flank, y_flank, -0.00460))

    # Pill dimensions: 8.90 mm total length x 2.60 mm height, protruding +0.52 mm past flank
    half_straight = 0.00315   # + 1.30 mm radius = 4.45 mm half-length -> 8.90 mm total
    pill_r = 0.00130          # 2.60 mm height
    n_seg = 32
    thetas = [2.0 * math.pi * i / n_seg for i in range(n_seg)]

    # Single monotonic stadium profile from recessed socket root (-1.05 mm) to crowned beveled pill cap (+0.56 mm)
    # Zero concentric parallel side walls -> zero internal z-fighting!
    prof = [
        ( 0.00005, 1.02, -0.00095, 1),  # 0: root inside recessed case socket (touches socket rim cleanly)
        ( 0.00000, 1.00, -0.00005, 1),  # 1: dark collar base at case flank plane
        ( 0.00000, 1.00,  0.00034, 0),  # 2: brushed Graphite button side wall
        (-0.00028, 0.78,  0.00054, 0),  # 3: crisp 45-deg beveled pill cap rim (+0.54 mm protrusion)
    ]

    bm = bmesh.new()
    rings = []
    for extra_len, r_scale, h_off, _ in prof:
        rv = []
        for th in thetas:
            su, sv = _stadium_point(half_straight + extra_len, pill_r * r_scale, th)
            p = center + tang_xy * su + up_z * sv + nrm_xy * h_off
            rv.append(bm.verts.new(p))
        rings.append(rv)

    # Back conical apex (-1.30 mm inside socket -> angled ~20 deg, zero coplanar overlap)
    v_back = bm.verts.new(center - nrm_xy * 0.00130)
    for i in range(n_seg):
        j = (i + 1) % n_seg
        f = bm.faces.new((v_back, rings[0][j], rings[0][i]))
        f.material_index = 1

    for k in range(1, len(prof)):
        mat_idx = prof[k][3]
        ra, rb = rings[k - 1], rings[k]
        for i in range(n_seg):
            j = (i + 1) % n_seg
            f = bm.faces.new((ra[i], ra[j], rb[j], rb[i]))
            f.material_index = mat_idx

    # Gently crowned quad/tri pill cap (+0.60 mm center crown)
    top_ring = rings[-1]
    v_cap_l = bm.verts.new(center - tang_xy * (half_straight * 0.55) + nrm_xy * 0.00060)
    v_cap_r = bm.verts.new(center + tang_xy * (half_straight * 0.55) + nrm_xy * 0.00060)
    for i in range(n_seg):
        j = (i + 1) % n_seg
        th_mid = 2.0 * math.pi * (i + 0.5) / n_seg
        hub = v_cap_r if math.cos(th_mid) >= 0.0 else v_cap_l
        if (i < n_seg // 4) or (i >= 3 * n_seg // 4):
            f = bm.faces.new((v_cap_r, top_ring[i], top_ring[j]))
            f.material_index = 0
        else:
            f = bm.faces.new((v_cap_l, top_ring[i], top_ring[j]))
            f.material_index = 0
    # Bridge the two hub vertices at the crossing indices (n_seg//4 and 3*n_seg//4)
    i_top = n_seg // 4
    i_bot = 3 * n_seg // 4
    f1 = bm.faces.new((v_cap_r, top_ring[i_top], v_cap_l))
    f2 = bm.faces.new((v_cap_l, top_ring[i_bot], v_cap_r))
    f1.material_index = 0
    f2.material_index = 0

    ob = finalize_bmesh_object(
        bm, name, [mats["alu_graphite"], mats["dark_recess"]], root, collections, sharp_angle_deg=34.0
    )
    unwrap_smart_uv(ob)
    return ob


# ---------------------------------------------------------------------------
# 4. Forearm Cross-Section Measurement & Continuous Watch8 Sport Band + Buckle
# ---------------------------------------------------------------------------

def _convex_hull_2d(pts: Sequence[Tuple[float, float]]) -> List[Tuple[float, float]]:
    uniq = sorted(set((round(p[0], 6), round(p[1], 6)) for p in pts))
    if len(uniq) <= 2:
        return uniq

    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])

    lo, up = [], []
    for p in uniq:
        while len(lo) >= 2 and cross(lo[-2], lo[-1], p) <= 0.0:
            lo.pop()
        lo.append(p)
    for p in reversed(uniq):
        while len(up) >= 2 and cross(up[-2], up[-1], p) <= 0.0:
            up.pop()
        up.append(p)
    return lo[:-1] + up[:-1]


def _ray_hull_radius(hull: Sequence[Tuple[float, float]], cy: float, cz: float, dy: float, dz: float) -> float:
    best = 0.0
    n = len(hull)
    for i in range(n):
        py, pz = hull[i]
        qy, qz = hull[(i + 1) % n]
        ey, ez = qy - py, qz - pz
        den = dy * ez - dz * ey
        if abs(den) < 1e-12:
            continue
        wy, wz = py - cy, pz - cz
        t = (wy * ez - wz * ey) / den
        u = (wy * dz - wz * dy) / den
        if t > 0.0 and -1e-7 <= u <= 1.0 + 1e-7:
            if t > best:
                best = t
    return best


class WristEnvelope:
    """Smooth, exact 3D wrist clearance field measured directly from Aqua_Hero_Rookie_Body
    in Aqua_LowPolyWatch.001 local space."""

    def __init__(self, root: bpy.types.Object, body: Optional[bpy.types.Object]):
        self.cy = 0.0003
        self.cz = -0.0346
        self.x_slices = [-0.016, -0.012, -0.008, -0.004, 0.0, 0.004, 0.008, 0.012, 0.016]
        self.r_table: Dict[int, List[float]] = {}  # slice_idx -> 360 smoothed radii

        raw_slices: Dict[int, List[Tuple[float, float]]] = {}
        if body is not None and body.type == "MESH":
            scene = bpy.context.scene
            original_frame = scene.frame_current
            fit_frames = {original_frame, scene.frame_start}
            for marker in scene.timeline_markers:
                if marker.camera and marker.camera.name == "Cam_2_WatchCU":
                    fit_frames.update((marker.frame, marker.frame + 11))
            try:
                for frame in sorted(fit_frames):
                    scene.frame_set(frame)
                    self.sample_wrist(body, root, raw_slices)
            finally:
                scene.frame_set(original_frame)
            raw_slices = {i: _convex_hull_2d(points) for i, points in raw_slices.items()}

        if raw_slices:
            all_y = [p[0] for h in raw_slices.values() for p in h]
            all_z = [p[1] for h in raw_slices.values() for p in h]
            self.cy = 0.5 * (min(all_y) + max(all_y))
            self.cz = 0.5 * (min(all_z) + max(all_z))

        # Include case lug anchors in outer tension envelope so band arches cleanly out of 12/6 pockets
        lug_pts = [(0.0205, -0.0052), (-0.0205, -0.0052)]
        for si, x0 in enumerate(self.x_slices):
            hull = raw_slices.get(si)
            if not hull:
                # Fallback elliptical forearm if run on an isolated watch scene without character
                hull = [
                    (self.cy + 0.022 * math.sin(math.radians(d)), self.cz + 0.020 * math.cos(math.radians(d)))
                    for d in range(0, 360, 10)
                ]
            env_hull = _convex_hull_2d(list(hull) + lug_pts)
            raw_r = []
            for deg in range(360):
                th = math.radians(deg)
                # th=0 -> +Z (watch back), +th -> +Y (12 o'clock), -th -> -Y (6 o'clock)
                dy, dz = math.sin(th), math.cos(th)
                r_skin = _ray_hull_radius(hull, self.cy, self.cz, dy, dz)
                r_env = _ray_hull_radius(env_hull, self.cy, self.cz, dy, dz)
                raw_r.append((r_skin, r_env))
            # Smooth envelope while strictly staying >= r_skin + 0.55 mm at every angle!
            env_sm = []
            for deg in range(360):
                avg = sum(raw_r[(deg + k) % 360][1] for k in range(-11, 12)) / 23.0
                # Guarantee zero skin penetration even across neighboring degrees
                local_skin_max = max(raw_r[(deg + k) % 360][0] for k in range(-3, 4))
                env_sm.append(max(avg + 0.00055, local_skin_max + 0.00065))
            # Second light pass preserving strict floor
            env_sm2 = []
            for deg in range(360):
                avg = sum(env_sm[(deg + k) % 360] for k in range(-5, 6)) / 11.0
                local_skin_max = max(raw_r[(deg + k) % 360][0] for k in range(-2, 3))
                near_lug = 1.0 - _smoothstep(32.0, 58.0, min(deg, 360 - deg))
                near_buckle = 1.0 - _smoothstep(13.0, 27.0, abs(deg - 178))
                gap = .00060 + .00078 * near_lug + .00130 * near_buckle
                env_sm2.append(max(avg, local_skin_max + gap))
            self.r_table[si] = env_sm2

        # Compute rigid (x-uniform max across strap width) radius for lug & buckle hardware zones
        self.r_rigid = [
            max(self.r_table[si][deg] for si in range(1, len(self.x_slices) - 1))
            for deg in range(360)
        ]

    def sample_wrist(self, body, root, raw_slices):
        bpy.context.view_layer.update()
        evaluated = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
        bm = bmesh.new()
        bm.from_mesh(evaluated.to_mesh())
        try:
            bm.transform(root.matrix_world.inverted() @ evaluated.matrix_world)
            for index, x in enumerate(self.x_slices):
                section = bm.copy()
                try:
                    result = bmesh.ops.bisect_plane(
                        section, geom=[*section.verts, *section.edges, *section.faces],
                        plane_co=(x, 0, 0), plane_no=(1, 0, 0),
                    )
                    points = [(v.co.y, v.co.z) for v in result["geom_cut"]
                              if isinstance(v, bmesh.types.BMVert) and math.hypot(v.co.y, v.co.z + .034) < .075]
                    if len(points) >= 3:
                        raw_slices.setdefault(index, []).extend(points)
                finally:
                    section.free()
        finally:
            bm.free()
            evaluated.to_mesh_clear()

    def base_inner_radius(self, theta: float, x: float) -> float:
        """Inner strap radius at polar angle theta (rad) and across-strap position x (m).
        Blends smoothly from x-flat at the case lugs & bottom buckle to wrist-conforming along the sides."""
        deg_f = math.degrees(theta) % 360.0
        i0 = int(math.floor(deg_f)) % 360
        i1 = (i0 + 1) % 360
        ft = deg_f - math.floor(deg_f)

        r_rig = self.r_rigid[i0] * (1.0 - ft) + self.r_rigid[i1] * ft

        # Interpolate slice x
        xc = max(self.x_slices[0], min(self.x_slices[-1], x))
        pos = (xc - self.x_slices[0]) / (self.x_slices[-1] - self.x_slices[0]) * (len(self.x_slices) - 1)
        s0 = min(len(self.x_slices) - 2, max(0, int(math.floor(pos))))
        sf = pos - s0
        r_s0 = self.r_table[s0][i0] * (1.0 - ft) + self.r_table[s0][i1] * ft
        r_s1 = self.r_table[s0 + 1][i0] * (1.0 - ft) + self.r_table[s0 + 1][i1] * ft
        r_loc = r_s0 * (1.0 - sf) + r_s1 * sf

        # Conform weight: 0 near lugs (|theta| <= 40°), smooth peak along wrist flanks (65°..135°), 0 at bottom buckle (155°..180°)
        ath = abs(((math.degrees(theta) + 180.0) % 360.0) - 180.0)
        if ath <= 40.0 or ath >= 156.0:
            w_conf = 0.0
        elif ath < 68.0:
            u = (ath - 40.0) / 28.0
            w_conf = 0.65 * (u * u * (3.0 - 2.0 * u))
        elif ath <= 132.0:
            w_conf = 0.65
        else:
            u = (156.0 - ath) / 24.0
            w_conf = 0.65 * (u * u * (3.0 - 2.0 * u))

        # Blend toward local x-slice radius while NEVER dropping below local skin clearance r_loc!
        return max(r_loc, r_rig * (1.0 - w_conf) + r_loc * w_conf)

    def point_and_normal(self, theta: float, x: float, r_offset: float = 0.0) -> Tuple[Vector, Vector, Vector]:
        """Return 3D watch-local point, unit tangent (+theta direction), and unit outward normal."""
        r0 = self.base_inner_radius(theta, x) + r_offset
        p = Vector((x, self.cy + r0 * math.sin(theta), self.cz + r0 * math.cos(theta)))
        dth = 0.004
        ra = self.base_inner_radius(theta - dth, x) + r_offset
        rb = self.base_inner_radius(theta + dth, x) + r_offset
        pa = Vector((x, self.cy + ra * math.sin(theta - dth), self.cz + ra * math.cos(theta - dth)))
        pb = Vector((x, self.cy + rb * math.sin(theta + dth), self.cz + rb * math.cos(theta + dth)))
        tang = (pb - pa).normalized()
        nrm = Vector((0.0, tang.z, -tang.y))
        if nrm.y * math.sin(theta) + nrm.z * math.cos(theta) < 0.0:
            nrm.negate()
        nrm.normalize()
        return p, tang, nrm


def _smoothstep(a: float, b: float, x: float) -> float:
    if abs(b - a) < 1e-12:
        return 1.0 if x >= b else 0.0
    t = max(0.0, min(1.0, (x - a) / (b - a)))
    return t * t * (3.0 - 2.0 * t)


def _build_perforated_strap_strip(
    bm: bmesh.types.BMesh,
    s_vals: Sequence[float],
    u_fracs: Sequence[float],
    eval_slice,
    openings: Sequence[Tuple[int, int, int, int, float, int]],
    round_tip_end: bool = False,
) -> None:
    """Build a closed, quad-only, watertight manifold strap strip with true rounded stadium openings!
    - s_vals: monotonic arc parameters along the strap
    - u_fracs: symmetric cross-strap fractions in [-1.0, +1.0] (e.g. [-1, -0.78, -0.17, 0.17, 0.78, 1])
    - eval_slice(s, u_frac) -> (p_inner: Vector, p_outer: Vector, outer_mat: int, inner_mat: int)
    - openings: list of (si0, si1, ui0, ui1, corner_roundness, wall_mat_idx)
      where cells [si0..si1-1] x [ui0..ui1-1] are omitted and bridged top-to-bottom as a stadium cutout!
    """
    ns = len(s_vals)
    nu = len(u_fracs)

    # Precompute vertex grid: outer[si][ui], inner[si][ui], plus cell material tags
    outer_g: List[List[bmesh.types.BMVert]] = []
    inner_g: List[List[bmesh.types.BMVert]] = []
    mat_outer_g: List[List[int]] = []
    mat_inner_g: List[List[int]] = []

    for si, s in enumerate(s_vals):
        ro, ri, mo_row, mi_row = [], [], [], []
        # Semicircular Watch8 strap tip at the end of the Hole Strap!
        tip_scale = 1.0
        s_eff = s
        if round_tip_end:
            s_tip_start = s_vals[-9]
            s_tip_end = s_vals[-1]
            progress = (s - s_tip_start) / (s_tip_end - s_tip_start)
            if progress > 0.0:
                tip_scale = math.sqrt(max(0.11, 1.0 - progress * progress))
        for ui, uf in enumerate(u_fracs):
            uf_eff = uf * tip_scale
            # Slightly bevel outer/inner edges at |uf| == 1 for realistic soft rounded rubber edges
            edge_pinch = 0.16 if abs(uf) > 0.99 else 0.0
            pi, po, m_out, m_in = eval_slice(s_eff, uf_eff)
            if edge_pinch > 0.0:
                mid = pi.lerp(po, 0.5)
                pi = pi.lerp(mid, edge_pinch)
                po = po.lerp(mid, edge_pinch)
            ro.append(bm.verts.new(po))
            ri.append(bm.verts.new(pi))
            mo_row.append(m_out)
            mi_row.append(m_in)
        outer_g.append(ro)
        inner_g.append(ri)
        mat_outer_g.append(mo_row)
        mat_inner_g.append(mi_row)

    # Round the corners of each opening in 3D so rectangular grid holes become true Watch8 stadium pills!
    hole_cells = {}
    for si0, si1, ui0, ui1, rnd, wmat in openings:
        for si in range(si0, si1):
            for ui in range(ui0, ui1):
                hole_cells[(si, ui)] = wmat
        if rnd > 0.0:
            for c_si, n_si in ((si0, si0 + 1), (si1, si1 - 1)):
                if not (0 < c_si < ns - 1):
                    continue
                for c_ui, n_ui in ((ui0, ui0 + 1), (ui1, ui1 - 1)):
                    if not (0 < c_ui < nu - 1):
                        continue
                    target_o = 0.5 * (outer_g[n_si][c_ui].co + outer_g[c_si][n_ui].co)
                    target_i = 0.5 * (inner_g[n_si][c_ui].co + inner_g[c_si][n_ui].co)
                    outer_g[c_si][c_ui].co = outer_g[c_si][c_ui].co.lerp(target_o, rnd)
                    inner_g[c_si][c_ui].co = inner_g[c_si][c_ui].co.lerp(target_i, rnd)

    # Emit outer & inner surface quads (skipping hole cells)
    for si in range(ns - 1):
        for ui in range(nu - 1):
            if (si, ui) in hole_cells:
                continue
            fo = bm.faces.new((
                outer_g[si][ui],
                outer_g[si + 1][ui],
                outer_g[si + 1][ui + 1],
                outer_g[si][ui + 1],
            ))
            fo.material_index = max(mat_outer_g[si][ui], mat_outer_g[si + 1][ui])
            fi = bm.faces.new((
                inner_g[si][ui],
                inner_g[si][ui + 1],
                inner_g[si + 1][ui + 1],
                inner_g[si + 1][ui],
            ))
            fi.material_index = max(mat_inner_g[si][ui], mat_inner_g[si + 1][ui])

        # Left (ui=0) and Right (ui=nu-1) side walls
        if (si, 0) not in hole_cells:
            fl = bm.faces.new((outer_g[si][0], inner_g[si][0], inner_g[si + 1][0], outer_g[si + 1][0]))
            fl.material_index = mat_outer_g[si][0]
        if (si, nu - 2) not in hole_cells:
            fr = bm.faces.new((outer_g[si][nu - 1], outer_g[si + 1][nu - 1], inner_g[si + 1][nu - 1], inner_g[si][nu - 1]))
            fr.material_index = mat_outer_g[si][nu - 1]

    # Start cap (si=0) and End cap (si=ns-1)
    for ui in range(nu - 1):
        if (0, ui) not in hole_cells:
            fs = bm.faces.new((outer_g[0][ui], outer_g[0][ui + 1], inner_g[0][ui + 1], inner_g[0][ui]))
            fs.material_index = mat_inner_g[0][ui]
        if (ns - 2, ui) not in hole_cells:
            fe = bm.faces.new((outer_g[-1][ui], inner_g[-1][ui], inner_g[-1][ui + 1], outer_g[-1][ui + 1]))
            fe.material_index = mat_outer_g[-1][ui]

    # Bridge through-walls for every opening (watertight manifold stadium holes, keeper slot, & U-notches!)
    for si0, si1, ui0, ui1, _, wmat in openings:
        if si0 > 0:
            for ui in range(ui0, ui1):
                f = bm.faces.new((outer_g[si0][ui], inner_g[si0][ui], inner_g[si0][ui + 1], outer_g[si0][ui + 1]))
                f.material_index = wmat
        if si1 < ns - 1:
            for ui in range(ui0, ui1):
                f = bm.faces.new((outer_g[si1][ui], outer_g[si1][ui + 1], inner_g[si1][ui + 1], inner_g[si1][ui]))
                f.material_index = wmat
        if ui0 > 0:
            for si in range(si0, si1):
                f = bm.faces.new((outer_g[si][ui0], outer_g[si + 1][ui0], inner_g[si + 1][ui0], inner_g[si][ui0]))
                f.material_index = wmat
        if ui1 < nu - 1:
            for si in range(si0, si1):
                f = bm.faces.new((outer_g[si][ui1], inner_g[si][ui1], inner_g[si + 1][ui1], outer_g[si + 1][ui1]))
                f.material_index = wmat


def build_sport_band_and_buckle(
    root: bpy.types.Object,
    body: Optional[bpy.types.Object],
    collections: Sequence[bpy.types.Collection],
    mats: Dict[str, bpy.types.Material],
) -> Tuple[bpy.types.Object, bpy.types.Object, dict]:
    """Build Galaxy Watch8 Sport Band (Aqua_Watch_Strap.001) & Metal Pin Buckle (Aqua_Watch_Buckle):
    - 12 o'clock (+Y) Buckle Band: Dynamic Lug (30.7 -> 22.3 mm), 2 dark knurled edge notches,
      silver lug latch tab, ~12 inner wave ribs, flares to 29.2 mm around open Integrated Keeper Slot,
      terminating at the brushed Graphite rounded-rectangular Pin Buckle + hinged central tongue pin.
    - 6 o'clock (-Y) Hole Band: Dynamic Lug (30.7 -> 22.3 mm), 2 dark knurled edge notches,
      silver lug latch tab, ~13 inner wave ribs, 10 open stadium pin holes, passes over buckle hinge
      (with tongue pin through Hole #5!), threads through the Integrated Keeper Slot, and tucks
      cleanly INSIDE between the Buckle Band and the wrist to a semicircular rounded tip!
    """
    env = WristEnvelope(root, body)

    # Angular landmarks around the wrist (theta in radians: 0=+Z top, +pi/2=12 o'clock +Y, +-pi=bottom -Z)
    th_lug_12 = math.radians(31.5)     # buried ~1.2 mm inside 12 o'clock Dynamic Lug pocket
    th_buckle = math.radians(173.0)    # buckle hinge bar at underside of wrist
    th_slot_a = math.radians(152.5)    # integrated keeper slot upper edge (on 12 o'clock strap)
    th_slot_b = math.radians(161.5)    # integrated keeper slot lower edge

    th_lug_6 = -math.radians(31.5)     # buried ~1.2 mm inside 6 o'clock Dynamic Lug pocket
    # Hole strap runs from -31.5° -> -180° (== +180°) -> +173° (buckle) -> +157° (through keeper slot!) -> +124° (tucked tip!)
    # Represent Hole Strap angle continuously as negative decreasing from -31.5° to -236.0° (-236° == +124°)!
    th_hole_buckle = -math.radians(187.0)   # == +173.0° (exact match to th_buckle!)
    th_hole_slot_in = -math.radians(202.5)  # == +157.5° (passes right through keeper slot [152.5°, 161.5°]!)
    th_hole_tip = -math.radians(235.0)      # == +125.0° (semicircular tip tucked inside 12 o'clock arch!)

    strap_mats = [
        mats["strap_hnbr"],      # 0: matte Graphite HNBR elastomer
        mats["strap_notch"],     # 1: dark knurled Watch8 edge notches & hole walls
        mats["sensor_silver"],   # 2: satin silver Dynamic Lug underside latch block
    ]

    bm_strap = bmesh.new()

    # -----------------------------------------------------------------------
    # Part A: 12 o'clock (+Y) Buckle Strap with Open Integrated Keeper Slot & Tongue Notch
    # -----------------------------------------------------------------------
    # Build monotonic angle table for Buckle Strap from th_lug_12 (31.5°) to th_buckle (173.0°)
    # Pin exact angle rows for lug notch, keeper slot [152.5°, 161.5°], and buckle hinge!
    b_degs = [
        31.5, 34.0, 37.0, 40.5, 44.5, 47.0, 49.2, 51.5,  # 47.0..49.2 = Watch8 dark edge notches!
        55.0, 59.0, 63.0, 67.0, 71.0, 75.0, 79.0, 83.0, 87.0, 91.0, 95.0, 99.0,
        103.0, 107.0, 111.0, 115.0, 119.0, 123.0, 127.0, 131.0, 135.0, 139.0, 141.8, 144.2, 146.0,
        147.5, 152.5, 157.8, 163.0,                      # [33..36] = true 5.6 mm open Integrated Keeper Slot!
        165.8, 168.2, 170.4, 172.0, 173.5                # [39..41] = buckle hinge bar + center pin notch
    ]
    b_ths = [math.radians(d) for d in b_degs]
    # Cross-strap u fractions:
    #   [-1.0, -0.88, -0.78, -0.14, 0.14, 0.78, 0.88, 1.0]
    #   - Keeper slot spans u in [-0.78, +0.78] (at half-width 14.6 mm -> 0.78 * 29.2 = 22.78 mm wide opening!)
    #   - Watch8 edge notches sit on outer strips [-1.0..-0.88] and [0.88..1.0] at deg 47.0..49.2!
    #   - Buckle tongue cutout sits at u in [-0.14, +0.14] at the very end [39..41]!
    b_u = [-1.0, -0.88, -0.81, -0.15, 0.15, 0.81, 0.88, 1.0]

    def eval_buckle_strap(th: float, uf: float):
        deg = math.degrees(th)
        # Width profile: 30.7 mm at lug (31.5°) -> 22.3 mm straight (52°..136°) -> 29.6 mm keeper flare (156°) -> 23.0 mm hinge (173.5°)
        if deg < 53.0:
            t = _smoothstep(31.5, 53.0, deg)
            hw = LUG_HALF_W * (1.0 - t) + STRAP_HALF_W * t
        elif deg < 136.0:
            hw = STRAP_HALF_W
        elif deg < 157.0:
            t = _smoothstep(136.0, 157.0, deg)
            hw = STRAP_HALF_W * (1.0 - t) + (BUCKLE_FLARE_HALF_W + 0.00020) * t
        else:
            t = _smoothstep(157.0, 173.5, deg)
            hw = (BUCKLE_FLARE_HALF_W + 0.00020) * (1.0 - t) + 0.01140 * t

        x = uf * hw

        # True physical Watch8 strap weave around the Integrated Keeper Slot [152.5°..161.5°]:
        # - Above slot (114°..152.5°): Buckle Strap arches on OUTER lane (+4.05 mm) over tucked Hole Strap tail!
        # - Through slot (152.5°..161.5°): Buckle Strap side rails transition down to INNER hinge lane (+0.25 mm)
        # - Below slot (161.5°..173.5°): Buckle Strap sits on INNER lane (+0.25 mm) UNDER the outer Hole Strap (+4.45 mm)!
        arch_up = _smoothstep(110.0, 130.0, deg)
        step_down_hinge = _smoothstep(148.5, 162.0, deg)
        arch = 0.00405 * arch_up * (1.0 - step_down_hinge) + 0.00025 * step_down_hinge
        # Near lug root (31.5°..38°), pull slightly into Cushion Case pocket
        lug_sink = -0.00085 * (1.0 - _smoothstep(31.5, 39.0, deg))

        # Inner transverse wave ribs (deg 56°..144°, ~12 smooth airflow waves)
        rib = 0.0
        if 55.0 < deg < 146.0 and abs(uf) < 0.86:
            env_rib = math.sin(math.pi * _smoothstep(55.0, 65.0, deg) * (1.0 - _smoothstep(136.0, 146.0, deg)) * 0.5)
            lat_rib = math.cos(0.5 * math.pi * (abs(uf) / 0.86))
            rib = 0.00032 * (0.5 + 0.5 * math.sin(2.0 * math.pi * (deg - 56.0) / 7.2)) * env_rib * lat_rib

        r_in = arch + lug_sink + rib
        thick = BUCKLE_STRAP_THICK + 0.00055 * (1.0 - _smoothstep(31.5, 46.0, deg))

        # Watch8 signature dark knurled edge notches at deg 47.0..49.2 on outer edges |uf| >= 0.88!
        m_out = 0
        m_in = 0
        if 46.8 <= deg <= 49.4 and abs(uf) > 0.95:
            x *= 0.905  # physical ~1.2 mm Watch8 notch indent into outer edge (strictly > 0.88 -> 0 fold!)
            thick -= 0.00035
            m_out = 1
        # Dynamic Lug satin-silver latch block underneath lug root (deg 31.5..37.2, |uf| <= 0.35)
        if deg <= 37.2 and abs(uf) <= 0.35:
            r_in -= 0.00045
            m_in = 2

        pi, _, nrm = env.point_and_normal(th, x, r_in)
        po = pi + nrm * thick
        return pi, po, m_out, m_in

    buckle_openings = [
        (33, 36, 2, 5, 0.20, 0),   # Open stadium Integrated Keeper Slot (deg 152.5..161.5, >23.6 mm clear inner width!)
        (39, 41, 3, 4, 0.20, 0),   # Buckle tongue hinge cutout at deg 170.0..173.5
    ]
    _build_perforated_strap_strip(bm_strap, b_ths, b_u, eval_buckle_strap, buckle_openings, round_tip_end=False)

    # -----------------------------------------------------------------------
    # Part B: 6 o'clock (-Y) Hole Strap with 10 Open Stadium Holes & Inside-Tuck Closure
    # -----------------------------------------------------------------------
    # Build monotonic angle list (in positive degrees of travel `d_abs = -deg`, from 31.5° to 235.0°):
    # 10 stadium holes spaced every 7.0° from d_abs = 149.0° to 212.0°, each 3.1° (~2.15 mm) long!
    # Hole #5 sits at d_abs = 177.0°..180.1° (theta = -178.5°), and Hole #6 sits right at the buckle bar
    # d_abs = 185.5°..188.6° (theta = -187.0° == +173.0°, where the buckle tongue pin passes straight through!)
    hole_centers_deg = [152.0 + 7.0 * k for k in range(10)]  # 152, 159, 166, 173, 180, 187(buckle!), 194, 201(slot), 208, 215
    hole_half_deg = 1.95  # ~2.35 mm stadium hole length (>1.1mm clear inner span -> 0 back-to-back!)

    base_h_degs = [
        31.5, 34.0, 37.0, 40.5, 44.5, 47.0, 49.2, 51.5,  # 47.0..49.2 = Watch8 dark edge notches!
        55.5, 60.0, 65.0, 70.0, 75.0, 80.0, 85.0, 90.0, 95.0, 100.0, 105.0, 110.0,
        115.0, 120.0, 125.0, 130.0, 135.0, 140.0, 144.5, 148.0,
        219.0, 221.5, 224.0, 226.2, 228.2, 230.0, 231.6, 233.0, 234.2, 235.2  # 9-step semicircular tip!
    ]
    for hc in hole_centers_deg:
        base_h_degs.extend([hc - hole_half_deg, hc + hole_half_deg, hc + 3.5])
    # Remove 218.5 extra midpoint after last hole if it crowds 219.0
    h_degs = sorted(set(round(d, 3) for d in base_h_degs if not (217.5 < d < 218.9)))
    h_ths = [-math.radians(d) for d in h_degs]

    # Locate exact grid row indices for all 10 stadium holes
    h_openings = []
    deg_to_idx = {round(d, 3): idx for idx, d in enumerate(h_degs)}
    for hc in hole_centers_deg:
        si0 = deg_to_idx[round(hc - hole_half_deg, 3)]
        si1 = deg_to_idx[round(hc + hole_half_deg, 3)]
        h_openings.append((si0, si1, 2, 3, 0.42, 1))  # u in [-0.17, +0.17] = 3.8 mm wide stadium hole!

    h_u = [-1.0, -0.88, -0.20, 0.20, 0.88, 1.0]

    def eval_hole_strap(th: float, uf: float):
        d_abs = -math.degrees(th)
        # Taper from 30.7 mm Dynamic Lug (31.5°) to 22.3 mm straight strap (53°+), narrowing smoothly to 20.0 mm through keeper slot
        if d_abs < 53.0:
            t = _smoothstep(31.5, 53.0, d_abs)
            hw = LUG_HALF_W * (1.0 - t) + STRAP_HALF_W * t
        elif d_abs < 194.0:
            hw = STRAP_HALF_W
        else:
            # 20.0 mm inside the >23.6 mm keeper slot -> >1.8 mm lateral clearance on both sides (0 self-overlap, 0 z-fight!)
            hw = STRAP_HALF_W - 0.00115 * _smoothstep(194.0, 200.0, d_abs)

        x = uf * hw

        # Radial path of the Hole Strap (complementary weave through Keeper Slot at d_abs=198.5°..207.5° == +161.5°..+152.5°):
        # - d_abs = 31.5°..170°: hugs -Y side of wrist cleanly (r_in = 0)
        # - d_abs = 170°..199.0° (buckle & bridge crossing): rises onto OUTER lane (+4.55 mm -> >1.4mm clear above Buckle Strap hinge!)
        # - d_abs = 199.2°..206.5° (strictly inside open Keeper Slot!): S-curves cleanly THROUGH the open Keeper Slot window!
        # - d_abs = 206.8°..235.2° (tucked tail!): runs on INNER lane (+0.10 mm -> >1.6mm clear below arched Buckle Strap at +4.05 mm!)
        rise_up = _smoothstep(168.0, 181.0, d_abs)
        dive_in = _smoothstep(200.0, 210.2, d_abs)
        buckle_lane = 0.00455 * rise_up * (1.0 - dive_in) + 0.00010 * dive_in
        lug_sink = -0.00085 * (1.0 - _smoothstep(31.5, 39.0, d_abs))

        # Inner transverse wave ribs along wrist contact region (56°..146°)
        rib = 0.0
        if 55.0 < d_abs < 147.0 and abs(uf) < 0.86:
            env_rib = math.sin(math.pi * _smoothstep(55.0, 65.0, d_abs) * (1.0 - _smoothstep(137.0, 147.0, d_abs)) * 0.5)
            lat_rib = math.cos(0.5 * math.pi * (abs(uf) / 0.86))
            rib = 0.00032 * (0.5 + 0.5 * math.sin(2.0 * math.pi * (d_abs - 56.0) / 7.0)) * env_rib * lat_rib

        r_in = buckle_lane + lug_sink + rib
        thick = HOLE_STRAP_THICK + 0.00050 * (1.0 - _smoothstep(31.5, 46.0, d_abs))
        if d_abs > 202.0:
            thick = 0.00225  # sleek tucked tail thickness

        m_out = 0
        m_in = 0
        if 46.8 <= d_abs <= 49.4 and abs(uf) > 0.95:
            x *= 0.905
            thick -= 0.00035
            m_out = 1
        if d_abs <= 37.2 and abs(uf) <= 0.35:
            r_in -= 0.00045
            m_in = 2

        pi, _, nrm = env.point_and_normal(th, x, r_in)
        po = pi + nrm * thick
        return pi, po, m_out, m_in

    _build_perforated_strap_strip(bm_strap, h_ths, h_u, eval_hole_strap, h_openings, round_tip_end=True)

    strap_ob = finalize_bmesh_object(bm_strap, "Aqua_Watch_Strap.001", strap_mats, root, collections, sharp_angle_deg=38.0)
    unwrap_smart_uv(strap_ob)

    # -----------------------------------------------------------------------
    # Part C: Brushed Graphite Metal Pin Buckle + Hinged Tongue Pin (Aqua_Watch_Buckle)
    # -----------------------------------------------------------------------
    # Positioned at th_buckle = +173.0° (underside of wrist), where:
    # - 12 o'clock Buckle Strap hinge terminates at r_offset ~ +3.85..+6.80 mm
    # - 6 o'clock Hole Strap Hole #6 (d_abs = 187.0° == +173.0°) passes right over at r_offset ~ +4.25..+6.75 mm!
    bm_bkl = bmesh.new()
    p_hinge, tang_b, nrm_b = env.point_and_normal(th_buckle, 0.0, 0.00520)
    # tang_b points in +theta direction (from +173° toward +180°, i.e., away from 12 o'clock strap end!)
    axis_x = Vector((1.0, 0.0, 0.0))

    def bkl_pt(xv: float, sv: float, hv: float) -> Vector:
        # Slight wrist-matching curvature along sv
        curve_drop = -0.00035 * ((sv / 0.006) ** 2)
        return p_hinge + axis_x * xv + tang_b * sv + nrm_b * (hv + curve_drop)

    # Rounded-rectangular buckle frame built as a closed 32-station swept bevelled tube!
    # Inner window: x in [-11.7, +11.7] mm (23.4 mm clear for 22.3 mm Hole Strap!), s in [-1.0, +7.6] mm
    # Frame centerline stadium/rounded-rect loop:
    cx_half = 0.01365   # centerline X half-span (tube half-width 1.25 mm -> outer width 29.8 mm, inner 24.8 mm: >1.25 mm clear of 22.3 mm Hole Strap!)
    cs_mid = 0.00330
    cs_half = 0.00495   # centerline S half-span (s from -1.65 mm hinge bar to +8.25 mm front crossbar!)
    cr = 0.00240        # smooth rounded outer/inner buckle corners!

    loop_pts_2d: List[Tuple[float, float, float, float]] = []
    corners = [
        (cx_half - cr, cs_mid + cs_half - cr, 0.0, 0.5 * math.pi),
        (-(cx_half - cr), cs_mid + cs_half - cr, 0.5 * math.pi, math.pi),
        (-(cx_half - cr), cs_mid - cs_half + cr, math.pi, 1.5 * math.pi),
        (cx_half - cr, cs_mid - cs_half + cr, 1.5 * math.pi, 2.0 * math.pi),
    ]
    for qx, qs, a0, a1 in corners:
        for k in range(8):
            a = a0 + (a1 - a0) * k / 8.0
            ca, sa = math.cos(a), math.sin(a)
            loop_pts_2d.append((qx + cr * ca, qs + cr * sa, ca, sa))

    # 12-gon rounded elliptical metal bar cross-section rotated by 11 deg so no facet is parallel to X or Z/nrm
    sec_w, sec_h = 0.00125, 0.00155
    sec_2d = [
        (sec_w * math.cos(2.0 * math.pi * (m + 0.37) / 12.0), sec_h * math.sin(2.0 * math.pi * (m + 0.37) / 12.0))
        for m in range(12)
    ]

    frame_rings = []
    for lx, ls, nx2, ns2 in loop_pts_2d:
        out_2d_x, out_2d_s = nx2, ns2
        ring_v = []
        for u_rad, v_nrm in sec_2d:
            # Hinge bar (ls < 0) seats at Buckle Strap inner hinge (r ~ +1.9 mm); front crossbar (ls > 6 mm) arches >1.2 mm over Hole Strap!
            h_lift = -0.00335 * (1.0 - _smoothstep(-0.0015, 0.0055, ls)) + 0.00315 * _smoothstep(0.0010, 0.0070, ls)
            ring_v.append(bm_bkl.verts.new(bkl_pt(lx + out_2d_x * u_rad, ls + out_2d_s * u_rad, h_lift + v_nrm)))
        frame_rings.append(ring_v)

    n_loop = len(frame_rings)
    n_sec = len(sec_2d)
    for i in range(n_loop):
        j = (i + 1) % n_loop
        for k in range(n_sec):
            k2 = (k + 1) % n_sec
            f = bm_bkl.faces.new((frame_rings[i][k], frame_rings[j][k], frame_rings[j][k2], frame_rings[i][k2]))
            f.material_index = 0

    # Hinged central metallic Tongue Pin: wraps hinge bar at s = -1.65 mm, pokes UP through center of 4.4 mm wide Hole #6
    # (>1.25 mm clear of hole side walls!) and arches >1.2 mm above Hole Strap top onto front crossbar!
    pin_stations = [
        (-0.0020, -0.0034, 0.00090, 0.00065),  # 0: hinge collar around hinge bar
        (-0.0006, -0.0012, 0.00088, 0.00065),  # 1: rising into Hole #6 center
        ( 0.0005,  0.0010, 0.00086, 0.00064),  # 2: passing cleanly up through open stadium Hole #6!
        ( 0.0022,  0.0034, 0.00086, 0.00062),  # 3: >1.2 mm above Hole Strap outer surface
        ( 0.0055,  0.0040, 0.00085, 0.00060),  # 4: spanning cleanly above Hole Strap
        ( 0.0082,  0.0042, 0.00080, 0.00052),  # 5: resting on front buckle crossbar
    ]
    pin_rings = []
    for sv, hv, pw, ph in pin_stations:
        pr = []
        for k in range(9):
            ang = 2.0 * math.pi * (k + 0.29) / 9.0
            pr.append(bm_bkl.verts.new(bkl_pt(pw * math.cos(ang), sv, hv + ph * math.sin(ang))))
        pin_rings.append(pr)

    v_pin_s = bm_bkl.verts.new(bkl_pt(0.0, -0.0024, -0.0035))
    v_pin_e = bm_bkl.verts.new(bkl_pt(0.0,  0.0087,  0.0041))
    for k in range(9):
        k2 = (k + 1) % 9
        bm_bkl.faces.new((v_pin_s, pin_rings[0][k2], pin_rings[0][k])).material_index = 0
        bm_bkl.faces.new((v_pin_e, pin_rings[-1][k], pin_rings[-1][k2])).material_index = 0
    for i in range(len(pin_rings) - 1):
        for k in range(9):
            k2 = (k + 1) % 9
            bm_bkl.faces.new((pin_rings[i][k], pin_rings[i][k2], pin_rings[i + 1][k2], pin_rings[i + 1][k])).material_index = 0

    buckle_ob = finalize_bmesh_object(
        bm_bkl, "Aqua_Watch_Buckle", [mats["buckle_graphite"]], root, collections, sharp_angle_deg=34.0
    )
    unwrap_smart_uv(buckle_ob)

    band_info = {
        "wrist_center_local_mm": [round(env.cy * 1000.0, 2), round(env.cz * 1000.0, 2)],
        "lug_width_mm": round(LUG_HALF_W * 2000.0, 2),
        "straight_strap_width_mm": round(STRAP_HALF_W * 2000.0, 2),
        "buckle_flare_width_mm": round(BUCKLE_FLARE_HALF_W * 2000.0, 2),
        "hole_count": len(hole_centers_deg),
        "keeper_slot": "integrated_inside_tuck (0 floating keeper rings)",
    }
    return strap_ob, buckle_ob, band_info


# ---------------------------------------------------------------------------
# Main Replacement Entry Point
# ---------------------------------------------------------------------------

def replace_watch(
    output_path: Optional[str] = None,
    watch_root_name: str = "Aqua_LowPolyWatch.001",
    body_name: str = "Aqua_Hero_Rookie_Body",
) -> dict:
    """Replace the watch geometry under `watch_root_name` in the currently loaded scene
    without modifying animations, cameras, characters, or the input .blend on disk."""
    sc = bpy.context.scene
    saved_frame = sc.frame_current
    saved_active_name = (
        bpy.context.view_layer.objects.active.name
        if bpy.context.view_layer.objects.active is not None
        else None
    )

    if output_path:
        out_abs = os.path.abspath(output_path)
        if bpy.data.filepath and os.path.realpath(out_abs) == os.path.realpath(bpy.data.filepath):
            raise ValueError(f"Refusing to overwrite input .blend in place: {out_abs}")

    root = bpy.data.objects.get(watch_root_name)
    if root is None:
        raise KeyError(f"Watch root object {watch_root_name!r} not found in scene")

    body = bpy.data.objects.get(body_name)
    collections = list(root.users_collection) or [sc.collection]

    # Record root transform before edits to verify 0.0 drift afterward
    bpy.context.view_layer.update()
    root_loc_before = tuple(root.location)
    root_rot_before = tuple(root.rotation_euler)
    root_scale_before = tuple(root.scale)
    root_mw_before = [list(r) for r in root.matrix_world]

    # 1. Adapt existing display meshes (Aqua_Watch_Display* & EP02_HTML_WatchOverdue)
    displays_info = adapt_existing_displays(root, target_radius=DISPLAY_RADIUS)

    # 2. Delete old custom watch meshes under root (do NOT hide originals per AGENTS.md)
    preserve_objs = set(displays_info.keys())
    to_remove = [ch for ch in list(root.children) if ch.name not in preserve_objs]
    removed_names = []
    orphan_meshes = []
    for ch in to_remove:
        removed_names.append(ch.name)
        if ch.type == "MESH" and ch.data is not None:
            orphan_meshes.append(ch.data)
        bpy.data.objects.remove(ch, do_unlink=True)
    for me in orphan_meshes:
        if me.users == 0:
            bpy.data.meshes.remove(me)

    # 3. Build Watch8 Graphite PBR materials & geometry
    mats = ensure_watch8_materials()
    case_ob = build_watch_case(root, collections, mats)
    btn_a = build_side_button("Aqua_Watch_ButtonA.001", +0.00920, root, collections, mats)
    btn_b = build_side_button("Aqua_Watch_ButtonB.001", -0.00920, root, collections, mats)
    strap_ob, buckle_ob, band_info = build_sport_band_and_buckle(root, body, collections, mats)

    # Restore exact frame and active object state
    if sc.frame_current != saved_frame:
        sc.frame_set(saved_frame)
    if saved_active_name and saved_active_name in bpy.data.objects:
        bpy.context.view_layer.objects.active = bpy.data.objects[saved_active_name]
    bpy.context.view_layer.update()

    # Verify root transform invariant
    mw_err = max(
        abs(a - b)
        for r1, r2 in zip(root.matrix_world, root_mw_before)
        for a, b in zip(r1, r2)
    )
    assert root_loc_before == tuple(root.location), "Watch root location drifted"
    assert root_rot_before == tuple(root.rotation_euler), "Watch root rotation drifted"
    assert root_scale_before == tuple(root.scale), "Watch root scale drifted"
    assert mw_err < 1e-6, f"Watch root world matrix drifted: {mw_err}"

    created_objs = [case_ob, btn_a, btn_b, strap_ob, buckle_ob]
    part_stats = {}
    for ob in created_objs:
        me = ob.data
        xs = [v.co.x for v in me.vertices]
        ys = [v.co.y for v in me.vertices]
        zs = [v.co.z for v in me.vertices]
        part_stats[ob.name] = {
            "verts": len(me.vertices),
            "faces": len(me.polygons),
            "tris": sum(len(p.vertices) - 2 for p in me.polygons),
            "dims_mm": [
                round((max(xs) - min(xs)) * 1000.0, 2),
                round((max(ys) - min(ys)) * 1000.0, 2),
                round((max(zs) - min(zs)) * 1000.0, 2),
            ],
            "bbox_min_mm": [round(min(xs) * 1000.0, 2), round(min(ys) * 1000.0, 2), round(min(zs) * 1000.0, 2)],
            "bbox_max_mm": [round(max(xs) * 1000.0, 2), round(max(ys) * 1000.0, 2), round(max(zs) * 1000.0, 2)],
            "materials": [m.name for m in me.materials if m],
        }

    saved_to = None
    if output_path:
        out_abs = os.path.abspath(output_path)
        os.makedirs(os.path.dirname(out_abs), exist_ok=True)
        bpy.context.preferences.filepaths.save_version = 0
        bpy.ops.wm.save_as_mainfile(filepath=out_abs, copy=True)
        saved_to = out_abs

    result = {
        "ok": True,
        "watch_root": root.name,
        "removed_old_parts": removed_names,
        "preserved_displays": displays_info,
        "created_parts": part_stats,
        "band_fit": band_info,
        "root_matrix_drift": mw_err,
        "saved_frame": sc.frame_current,
        "output": saved_to,
    }
    return result


def run(output: Optional[str] = None, watch_root: str = "Aqua_LowPolyWatch.001", **_) -> dict:
    return replace_watch(output_path=output, watch_root_name=watch_root)


def _parse_cli_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Replace EP02 watch with Galaxy Watch8 (44mm, Graphite).")
    parser.add_argument("--output", "-o", default=None, help="Output .blend path (never overwrites input).")
    parser.add_argument("--watch-root", default="Aqua_LowPolyWatch.001", help="Watch root Empty name.")
    parser.add_argument("--body", default="Aqua_Hero_Rookie_Body", help="Character body mesh for wrist fit.")
    return parser.parse_args(list(argv))


def main() -> None:
    argv = sys.argv[sys.argv.index("--") + 1 :] if "--" in sys.argv else []
    args = _parse_cli_args(argv)
    stats = replace_watch(
        output_path=args.output,
        watch_root_name=args.watch_root,
        body_name=args.body,
    )
    print("@@JSON@@" + json.dumps(stats))


if __name__ == "__main__":
    main()
