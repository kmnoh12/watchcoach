"""Run in Blender background from the project root. Never save over sources."""

import json
import math
import sys
from collections import Counter
from pathlib import Path

import bpy
import numpy as np
from mathutils import Matrix
from mathutils.bvhtree import BVHTree

sys.path.insert(0, str(Path(__file__).resolve().parent))
import head_v2 as M

# For the Phase 1 comparison, point this at a pre-rollout promo tree.
source = (
    Path(sys.argv[sys.argv.index("--") + 1]).resolve() if "--" in sys.argv else M.ROOT
)
D = M.ROOT / "cast/renders/head_v2_review"
D.mkdir(exist_ok=True, parents=True)
data = {}
cases = [
    ("trainer", "models/trainer_188", "Trainer_188"),
    ("aqua", "models/v6", "V5"),
    ("red", "cast/cast_library", "Extra_red"),
    ("grandpa", "models/extra_grandpa", "Extra_grandpa"),
    ("pink", "models/extra_female", "Extra_female"),
]
poses = [("Y", 45), ("Y", -45), ("X", 25), ("X", -20), ("Z", 15), ("Z", -15)]


def sig(o, a):
    return (
        M.topology(o),
        [tuple(e.vertices) for e in o.data.edges],
        [[(g.group, g.weight) for g in v.groups] for v in o.data.vertices],
        [(b.name, b.parent and b.parent.name) for b in a.data.bones],
    )


def geometry(x, t):
    u, v, w = x[t].transpose(1, 0, 2)
    n = np.cross(v - u, w - u)
    return n, np.linalg.norm(n, axis=1)


def intersect(x, t):
    tree = BVHTree.FromPolygons(x.tolist(), t.tolist(), all_triangles=True)
    return [
        (i, j) for i, j in tree.overlap(tree) if i < j and not set(t[i]) & set(t[j])
    ]


def evaluate(o, a, axis="X", angle=0):
    a.pose.bones["head"].matrix_basis = Matrix.Rotation(math.radians(angle), 4, axis)
    bpy.context.view_layer.update()
    obj = o.evaluated_get(bpy.context.evaluated_depsgraph_get())
    obj.data.calc_loop_triangles()
    return M.points(obj)


def polys(m):
    return np.array([p.normal[:] for p in m.polygons]), np.array(
        [p.area for p in m.polygons]
    )


def current(o):
    m = o.evaluated_get(bpy.context.evaluated_depsgraph_get()).data
    return np.array([p.vertices[:] for p in m.loop_triangles]), polys(m)


def norm(x):
    return np.linalg.norm(x, axis=1)


report = {}
for label, path, name in cases:
    bpy.ops.wm.open_mainfile(
        filepath=str(source / (path + ".blend")), use_scripts=False
    )
    o = bpy.data.objects[name + "_Body"]
    if o.data.get("reels_head"):
        raise ValueError("Before/after requires -- <pre-rollout promo directory>")
    a = o.find_armature()
    if label == "red":
        for ob in list(bpy.data.objects):
            if ob not in [o, a]:
                bpy.data.objects.remove(ob, do_unlink=True)
    for ob in bpy.data.objects:
        if "Hair" in ob.name or (label == "pink" and ob not in [o, a]):
            ob.hide_render = True
            ob.hide_set(True)
    a.animation_data_clear()
    for b in a.pose.bones:
        b.matrix_basis = Matrix.Identity(4)
    bpy.context.view_layer.update()
    m = o.data
    m.calc_loop_triangles()
    t = np.array([p.vertices[:] for p in m.loop_triangles])
    ids = np.array([p.polygon_index for p in m.loop_triangles])
    edges = np.array([e.vertices[:] for e in m.edges])
    old = M.points(o)
    key, mp = M.mapping(o)
    H = mp["head"]
    center = (old[H].max(0) + old[H].min(0)) / 2
    data[label + "_center"] = center
    data[label + "_scale"] = a.matrix_world.to_scale().x
    data[label + "_t"] = t
    data[label + "_ids"] = ids
    data[label + "_before"] = evaluate(o, a)
    if label == "trainer":
        continue
    weights = [
        sum(g.weight for g in v.groups if o.vertex_groups[g.group].name in a.data.bones)
        for v in m.vertices
    ]
    original = sig(o, a)
    oldnormal, oldarea = polys(m)
    sequence = [(ax, angle * k / 5) for ax, angle in poses for k in range(1, 6)]
    before = []
    bt = []
    for p in sequence:
        before.append(evaluate(o, a, *p))
        bt.append(current(o))
    evaluate(o, a)
    M.apply(o)
    new = M.points(o)
    M.apply(o)
    assert np.array_equal(new, M.points(o)) and sig(o, a) == original
    fixed = list(set(range(len(old))) - set(map(int, mp["depth"])))
    assert np.array_equal(old[fixed], new[fixed])
    counts = Counter(k for p in m.polygons for k in p.edge_keys)
    m.calc_loop_triangles()
    t = np.array([p.vertices[:] for p in m.loop_triangles])
    data[label + "_newt"] = t
    data[label + "_newids"] = np.array([p.polygon_index for p in m.loop_triangles])
    n0, s0 = oldnormal, oldarea
    n, s = polys(m)
    zone = set(H) | {
        v.index
        for v in m.vertices
        if any(
            g.group == o.vertex_groups["neck_01"].index and g.weight > 0.1
            for g in v.groups
        )
    }

    def region(tri, zone=zone):
        return tri[np.isin(tri, list(zone)).any(axis=1)]

    sub = region(t)
    ed = edges[[bool(zone & set(e)) for e in edges]]

    def lengths(x, ed=ed):
        return norm(x[ed[:, 0]] - x[ed[:, 1]])

    def stats(x, H=H):
        return (np.ptp(x[H], axis=0) * 1000).round(2).tolist()

    res = {
        "before": stats(old),
        "after": stats(new),
        "changed": int(sum(norm(new - old) > 0)),
        "locked": len(fixed),
        "drift_mm": float(norm(new[fixed] - old[fixed]).max() * 1000),
        "weight_error": max(abs(v - 1) for v in weights),
        "open_edges": sum(counts[tuple(sorted(e))] != 2 for e in edges),
        "flips": np.where((n0 * n).sum(1) <= 0)[0].tolist(),
        "zero": int(sum(s == 0)),
        "intersections": intersect(new, t),
        "baseline": intersect(old, data[label + "_t"]),
        "poses": [],
    }
    neutral = evaluate(o, a)
    data[label + "_after"] = neutral
    data[label + "_newt"] = current(o)[0]
    res["neutral_hits"] = intersect(neutral, region(current(o)[0]))
    for j, (ax, angle) in enumerate(sequence):
        x = evaluate(o, a, ax, angle)
        if j % 5 == 0:
            prev = neutral
            oldprev = data[label + "_before"]
        tri, (v, area) = current(o)
        origtri, (u, _) = bt[j]

        ratio = lengths(x) / lengths(neutral)
        orig = lengths(before[j]) / lengths(data[label + "_before"])
        res["poses"].append(
            {
                "axis": ax,
                "angle": angle,
                "hits": intersect(x, region(tri)),
                "oldhits": intersect(before[j], region(origtri)),
                "flips": np.where((n * v).sum(1) <= 0)[0].tolist(),
                "original_flips": np.where((n0 * u).sum(1) <= 0)[0].tolist(),
                "versus_source": np.where((u * v).sum(1) <= 0)[0].tolist(),
                "zero": int(sum(area == 0)),
                "stretch": [ratio.min(), ratio.max()],
                "oldstretch": [orig.min(), orig.max()],
                "step_mm": 1000 * max(abs(lengths(x) - lengths(prev))),
                "oldstep_mm": 1000 * max(abs(lengths(before[j]) - lengths(oldprev))),
            }
        )
        for u1, u2 in res["poses"][-1]["hits"]:
            print("collision", label, *region(tri)[u1], *region(tri)[u2])
        prev = x
        oldprev = before[j]
        if j % 5 == 4:
            data[label + "_p" + str(j // 5)] = x
            data[label + "_p" + str(j // 5) + "t"] = tri
    evaluate(o, a)
    res["pose_hits"] = sum(len(p["hits"]) for p in res["poses"])
    res["rest_region_hits"] = intersect(new, sub)
    report[label] = res
    print(label, {k: v for k, v in res.items() if k != "poses"}, flush=True)
    bpy.context.preferences.filepaths.save_version = 0
    out = str(D / (label + "_candidate.blend"))
    bpy.ops.wm.save_as_mainfile(filepath=out, copy=True, compress=True)
    bpy.ops.wm.open_mainfile(filepath=out, use_scripts=False)
    o = bpy.data.objects[name + "_Body"]
    assert sig(o, o.find_armature()) == original and np.array_equal(new, M.points(o))
    res["reloaded"] = True
(D / "qa.json").write_text(json.dumps(report, indent=1))
np.savez_compressed(D / "surfaces.npz", **data)

# Standalone reference for the same cross sections sampled by the adapters.
bpy.ops.wm.read_factory_settings(use_empty=True)
sections = M.MASTER["rings"]
N = 12
verts = []
faces = [tuple(range(N))]
for row, (z, r, front, back) in enumerate(sections[:-1]):
    for i in range(N):
        theta = 2 * math.pi * i / N
        verts.append(
            (
                0.23 * r * math.sin(theta),
                0.115 * (front + back + (back - front) * math.cos(theta)),
                0.23 * z,
            )
        )
        if row:
            j = row * N + i
            k = row * N + (i + 1) % N
            faces.append((j - N, j, k, k - N))
peak = len(verts)
verts.append((0, 0, 0.23))
for i in range(N):
    faces.append((peak - N + i, peak, peak - N + (i + 1) % N))
mesh = bpy.data.meshes.new("Reels Skull")
mesh.from_pydata(verts, [], faces)
mesh.update()
assert not mesh.validate() and all(p.area > 0 for p in mesh.polygons)
assert all(
    v == 2 for v in Counter(k for p in mesh.polygons for k in p.edge_keys).values()
)
mesh.calc_loop_triangles()
assert not intersect(
    np.array(verts), np.array([t.vertices[:] for t in mesh.loop_triangles])
)
master = bpy.data.objects.new("Master Head", mesh)
bpy.context.scene.collection.objects.link(master)
bpy.context.preferences.filepaths.save_version = 0
bpy.ops.wm.save_as_mainfile(filepath=str(D / "master_head.blend"), compress=True)
