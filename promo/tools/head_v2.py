"""Reels only. Sample one variable-radius skull on two intact, indexed cages."""

import hashlib
import json
from collections import Counter
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
MASTER = json.loads((ROOT / "models/head_v2.json").read_text())
TABLE = ROOT / "models/head_v2_map.json"


def points(o):
    return np.array([v.co[:] for v in o.data.vertices], float)


def topology(o):
    m = o.data
    return hashlib.sha256(
        str([tuple(p.vertices) for p in m.polygons]).encode()
    ).hexdigest()


def mapping(o):
    m = o.data
    key, spec = next(
        (k, s)
        for k, s in MASTER["families"].items()
        if len(m.vertices) == s["vertices"]
    )
    h = {
        v.index
        for v in m.vertices
        if any(
            g.group == o.vertex_groups["head"].index and g.weight > 0.5
            for g in v.groups
        )
    }
    c = Counter(k for p in m.polygons if set(p.vertices) <= h for k in p.edge_keys)
    r = spec["ring"]
    assert len(h) == spec["head"] and {k for k, v in c.items() if v == 1} == {
        tuple(sorted(pair)) for pair in zip(r, r[1:] + r[:1])
    }
    # Include even diagonal neighbours of a protected vertex on a quad.
    fixed = {i for p in m.polygons if set(p.vertices) & set(r) for i in p.vertices}
    depth = {i: 0 for i in fixed}
    for n in range(1, len(h) + 1):
        reach = {
            i
            for e in m.edges
            if any(j in depth for j in e.vertices)
            for i in e.vertices
        }
        depth.update({i: n for i in reach & h if i not in depth})
        if h <= depth.keys():
            break
    assert h <= depth.keys()
    return key, {
        "topology": topology(o),
        "head": sorted(h),
        "depth": {str(i): depth[i] for i in sorted(h - fixed)},
    }


def smooth(u):
    u = np.clip(u, 0, 1)
    return u * u * (3 - 2 * u)


def apply(o, width=1.0):
    key, mp = mapping(o)
    if json.loads(TABLE.read_text())[key] != mp:
        raise ValueError("Unregistered head topology")
    spec = MASTER["families"][key]
    token = MASTER["version"] + ":" + str(width)
    if o.data.get("reels_head"):
        if o.data["reels_head"] != token:
            raise ValueError("Rebuild from clean source")
        return mp
    x = points(o)
    h = x[mp["head"]]
    H = np.ptp(h[:, 2])
    base = h[:, 2].min()
    center = (h[:, 1].min() + h[:, 1].max()) / 2
    rings = np.array(MASTER["rings"]).T
    for idx, depth in mp["depth"].items():
        i = int(idx)
        a, b, z = x[i]
        t = (z - base) / H
        w, front, back = [np.interp(t, rings[0], col) for col in rings[1:]]
        # Polar correspondence preserves the front/back and L/R ordering.
        dy = b - center
        theta = np.arctan2(a, dy * 0.80)
        size = H * (1 - spec["lift"])
        target = np.array(
            [
                size * w * np.sin(theta) * width * spec["width"],
                center + size * ((front + back) + (back - front) * np.cos(theta)) / 2,
                z + H * spec["lift"] * (1 - t),
            ]
        )
        fade = smooth(depth / 2.6) * (1 - smooth((t - 0.925) / 0.073))
        blend = (
            np.array([0.85, 0.61, 1.0]) if key == "B" else np.array([0.69, 0.52, 1.0])
        )
        if key == "B":
            target[2] = z + H * 0.038 * (1 - t)
            target[0] *= 1.045
            blend[1] = 0.34
            fade *= smooth((t - 0.22) / 0.16) + (
                1 - smooth((t - 0.22) / 0.16)
            ) * smooth((-dy / H - 0.19) / 0.21)
        o.data.vertices[i].co = x[i] + fade * blend * (target - x[i])
    # Interpolate subdivided edges before adding clearance to thin facets.
    delta = points(o) - x
    constraints = {}

    def support(i, j, k):
        if str(i) not in mp["depth"]:
            return
        axis = x[k] - x[j]
        u = (x[i] - x[j]) @ axis / (axis @ axis)
        if 0.02 < u < 0.98 and np.linalg.norm(x[i] - x[j] - axis * u) < 0.00015:
            constraints[i] = (j, k, u)

    for p in o.data.polygons:
        v = list(p.vertices)
        if not set(v) & set(mp["head"]):
            continue
        for l, i in enumerate(v):
            support(i, v[l - 1], v[(l + 1) % len(v)])
    for _ in range(22):
        for i, (j, k, u) in constraints.items():
            delta[i] = (1 - u) * delta[j] + u * delta[k]
    for i in constraints:
        o.data.vertices[i].co = x[i] + delta[i]
    if key == "B":
        for i, (j, k, u) in constraints.items():
            if np.linalg.norm(delta[i]) < 1e-8:
                continue
            radial = x[i] - [0, center, base + H * 0.53]
            o.data.vertices[i].co = (
                x[i] + delta[i] + radial / np.linalg.norm(radial) * 0.001
            )
        for i, j, k in [(338, 981, 827), (541, 1053, 900)]:
            if str(i) in mp["depth"]:
                delta[i] = (delta[j] + delta[k]) * 0.5
                o.data.vertices[i].co = x[i] + delta[i]
        for i in [984, 345, 830]:
            v = o.data.vertices
            u = (v[i].co.z - v[172].co.z) / (v[190].co.z - v[172].co.z)
            v[i].co.y = v[172].co.y * (1 - u) + v[190].co.y * u + 0.005 * u * (1 - u)
        for i, j, k in [
            (1071, 185, 192),
            (918, 185, 192),
            (578, 185, 192),
            (1001, 62, 67),
            (847, 62, 67),
            (381, 62, 67),
        ]:
            v = o.data.vertices
            u = (v[i].co.z - v[j].co.z) / (v[k].co.z - v[j].co.z)
            v[i].co.x = (
                v[j].co.x * (1 - u)
                + v[k].co.x * u
                - np.sign(x[i, 0]) * 0.006 * u * (1 - u)
            )
        for i in [999, 1069]:
            o.data.vertices[i].co = x[i]
        for i in [338, 541]:
            o.data.vertices[i].co.x += np.sign(x[i, 0]) * 0.0013
    if key == "A":
        for p in o.data.polygons:
            if p.area > 1e-7:
                continue
            v = list(p.vertices)
            for i in v:
                if i not in constraints:
                    continue
                j, k, u = constraints[i]
                if j not in v or k not in v:
                    continue
                off = x[i] - x[j] - u * (x[k] - x[j])
                if np.linalg.norm(off) > 0:
                    o.data.vertices[i].co = (
                        x[i] + delta[i] + off / np.linalg.norm(off) * 0.0015
                    )
        o.data.vertices[424].co = x[424] + [-0.003, 0, 0.00025]
    o.data["reels_head_topology"] = mp["topology"]
    o.data["reels_head"] = token
    o.data.update()
    return mp


def normalize_rookie(body):
    """Keep each influence ratio on the old template, which sums as low as .9834."""
    arm = body.find_armature()
    groups = {g.index for g in body.vertex_groups if g.name in arm.data.bones}
    for vertex in body.data.vertices:
        influences = [(g.group, g.weight) for g in vertex.groups if g.group in groups]
        total = sum(w for _, w in influences)
        if total <= 0:
            raise ValueError("Unweighted rookie vertex")
        if abs(total - 1) > 1e-5:
            for index, weight in influences:
                body.vertex_groups[index].add([vertex.index], weight / total, "REPLACE")


def refit_hair(body, hair, before):
    """Carry existing scalp attachments along with the local skull displacement."""
    from mathutils import Matrix

    if hair.get("scalp_version") == MASTER["version"]:
        return
    arm = body.find_armature()
    bone = arm.data.bones["head"]
    rest = Matrix.Translation(bone.tail_local) @ bone.matrix_local.to_3x3().to_4x4()
    local = np.array(rest @ hair.matrix_parent_inverse @ hair.matrix_basis)
    inverse = np.linalg.inv(local)
    region = mapping(body)[1]["head"]
    delta = (points(body) - before)[region]
    for v in hair.data.vertices:
        p = local @ [*v.co, 1]
        d2 = np.sum((before[region] - p[:3]) ** 2, axis=1)
        weights = 1 / (d2 + 0.015**2) ** 2
        falloff = 1 - smooth((np.sqrt(d2.min()) - 0.035) / 0.09)
        p[:3] += falloff * np.average(delta, axis=0, weights=weights)
        v.co = (inverse @ p)[:3]
    hair.data.update()
    hair["scalp_version"] = MASTER["version"]


def seat_hair(body, hair):
    """Trim hidden roots only, with a 0.7 mm scalp clearance in rest pose."""
    import bpy

    if hair.get("seat_version") == MASTER["version"]:
        return
    bpy.context.view_layer.update()
    evaluated = body.evaluated_get(bpy.context.evaluated_depsgraph_get()).data
    evaluated.calc_loop_triangles()
    shell = bpy.data.meshes.new("Scalp clearance")
    # A convex scalp avoids cutting the undersides into thin, folded slivers.
    import bmesh

    bm = bmesh.new()
    scalp_ids = set(mapping(body)[1]["head"])
    if "ajumma" in hair.name.lower():
        # The long bob extends over the nape.
        neck = body.vertex_groups["neck_01"].index
        scalp_ids.update(
            v.index
            for v in body.data.vertices
            if any(g.group == neck and g.weight > 0.30 for g in v.groups)
        )
        # Continue the neck clearance down past the bottom edge of the bob.
        axis = body.find_armature().data.bones["neck_01"].head_local
        for angle in np.linspace(0, 2 * np.pi, 16, endpoint=False):
            bm.verts.new(
                (
                    axis.x + 0.058 * np.cos(angle),
                    axis.y + 0.062 * np.sin(angle),
                    axis.z - 0.025,
                )
            )
    for i in sorted(scalp_ids):
        bm.verts.new(evaluated.vertices[i].co)
    bmesh.ops.convex_hull(bm, input=list(bm.verts))
    bmesh.ops.delete(
        bm, geom=[v for v in bm.verts if not v.link_faces], context="VERTS"
    )
    bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
    bm.to_mesh(shell)
    bm.free()
    cutter = bpy.data.objects.new("Temporary scalp clearance", shell)
    bpy.context.scene.collection.objects.link(cutter)
    cutter.matrix_world = body.matrix_world
    normals = [v.normal.copy() for v in shell.vertices]
    for v, normal in zip(shell.vertices, normals):
        v.co += 0.0007 * normal
    shell.update()
    mod = hair.modifiers.new("Fit inner roots", "BOOLEAN")
    mod.operation = "DIFFERENCE"
    mod.solver = "EXACT"
    mod.object = cutter
    mod.use_self = True
    try:
        with bpy.context.temp_override(object=hair, active_object=hair):
            bpy.ops.object.modifier_apply(modifier=mod.name)
        if not hair.data.polygons:
            raise ValueError("Empty fitted hair")
        hair["seat_version"] = MASTER["version"]
    finally:
        bpy.data.objects.remove(cutter, do_unlink=True)
        bpy.data.meshes.remove(shell)
    # Intersections of the triangulated cut can survive near non-planar facets.
    # Move only contact patches, along their local scalp normal.
    from mathutils.bvhtree import BVHTree

    bpy.context.view_layer.update()
    evaluated = body.evaluated_get(bpy.context.evaluated_depsgraph_get()).data
    to_hair = hair.matrix_world.inverted() @ body.matrix_world
    scalp = BVHTree.FromPolygons(
        [to_hair @ v.co for v in evaluated.vertices],
        [t.vertices[:] for t in evaluated.loop_triangles],
        all_triangles=True,
    )
    mesh = hair.data
    for step in range(30):
        mesh.calc_loop_triangles()
        triangles = [t.vertices[:] for t in mesh.loop_triangles]
        tree = BVHTree.FromPolygons(
            [v.co for v in mesh.vertices], triangles, all_triangles=True
        )
        affected = {i for _, t in scalp.overlap(tree) for i in triangles[t]}
        if not affected:
            break
        for i in affected:
            v = mesh.vertices[i]
            pt, n, _, _d = scalp.find_nearest(v.co)
            v.co += n * (0.00025 + max(0, (pt - v.co).dot(n)))
        mesh.update()
    else:
        raise ValueError("Scalp clearance failed: " + hair.name)
