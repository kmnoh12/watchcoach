"""Cut, sew and drape the unworn master garments on the common body form -> out/wardrobe.blend (one collection per garment)
blender -b promo/models/extra_grandma.blend -P build_wardrobe.py -- out/wardrobe.blend [garment,garment]   (others are kept from the old file)"""
import bpy, sys, os, json, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np, garment_kit as g, realcloth as rc
from garments import GARMENTS, material
a = sys.argv[sys.argv.index("--") + 1:]; out = os.path.abspath(a[0]); only = a[1].split(",") if len(a) > 1 and a[1] else list(GARMENTS)
arm = bpy.data.objects["Extra_grandma"]; arm.data.pose_position = "REST"; B = g.Body(arm, bpy.data.objects["Extra_grandma_Body"]); mm = g.measure(B); form = rc.clean_collider(B); made = {}
if os.path.exists(out):
    with bpy.data.libraries.load(out) as (s, d): d.objects = ["WD_" + n for n in GARMENTS if n not in only and "WD_" + n in s.objects]
    for o in d.objects: made[o.name[3:]] = o
for n in only:
    G = GARMENTS[n]; t = time.time(); part = n.split("_")[-1].capitalize(); mats = [material(m) for m in G["mats"]]; pat = dict(part=part, master=mm, layers=G.get("layers", []))
    if "rigid" in G:
        V, F, UV, M = G["rigid"](B); D = rc.Dense(V, F, UV, M); pat["V"] = V.round(6).tolist(); pat["F"] = F.tolist(); pat["UV"] = UV.round(5).tolist(); pat["M"] = M.tolist()
    else:
        C = G["cage"](B); n1 = G["levels"]; k = G.get("sim", n1 - 1); T = rc.Topo(C, n1, [C.P[G["sharp"]][0][0]] if "sharp" in G else []); F = T.FL[k]; R = T.refine(rc.onehot(C.regs()), True, 0, k); V, b = rc.push_out(T.refine(C.V, b=k), F, B.bvh, G["clear"]); V0 = V
        V = G["drape"](V, F, R, mm, B, form); mv = np.linalg.norm(V - V0, axis=1) * 1000; V, b2 = rc.push_out(V, F, B.bvh, G.get("after", G["clear"])); V, b2 = rc.push_out(T.refine(V, a=k), T.F, B.bvh, G.get("after", G["clear"]) * .8); print(n, "drape moved mean/max mm", mv.mean().round(1), mv.max().round(1), "left", b, b2)
        if G.get("crease"):
            from garments import arm_param, arm_angle, creases, SLEEVE_FOLDS
            Ra = T.refine(rc.onehot(C.regs()), True)[:, 1]; s_ = arm_param(V, mm); V = rc.taubin(rc.push_out(T.refine(C.V), T.F, B.bvh, .006)[0], T.F, 160, rc.ss((s_ - .06) / .10) * rc.ss((.905 - s_) / .03) * Ra); V, _ = rc.push_out(V, T.F, B.bvh, .0035, sm=30); s_ = arm_param(V, mm); th, rr = arm_angle(V, mm); A_ = np.array(mm["arm"]); X = creases(V, T.F, s_, th, rr, np.linalg.norm(A_[1] - A_[0]) + np.linalg.norm(A_[2] - A_[1]), SLEEVE_FOLDS); k_ = (rc.ss((Ra - .5) / .5) * rc.ss((s_ - .18) / .08) * rc.ss((.90 - s_) / .03))[:, None]; V = V * (1 - k_) + X * k_; V, _ = rc.push_out(V, T.F, B.bvh, .003)
        if "shape" in G: V = G["shape"](V, T.UV, T.F, T.P)
        pat.update(cage=C.dump(), V=V.round(6).tolist()); D = rc.Dense(V, T.F, T.UV, T.M, rc.fabric_uv(T.refine(C.V), T.F, T.UV, T.refine(rc.onehot(C.regs()), True)[T.F][:, :, 1].mean(1) > .5)); G["parts"](D, T.P, 1, 1)
    ob = rc.build_object("WD_" + n, D, mats, B, None, None); ob.parent = None; ob["pattern"] = json.dumps(pat, default=float); made[n] = ob; print(n, "tris", sum(len(p.vertices) - 2 for p in ob.data.polygons), "%.0fs" % (time.time() - t))
for i, n in enumerate(k for k in GARMENTS if k in made):
    o = made[n]; c = bpy.data.collections.new(n); bpy.context.scene.collection.children.link(c); [u.objects.unlink(o) for u in list(o.users_collection)]; c.objects.link(o); o.location.x = i * .9
for o in list(bpy.data.objects):
    if not o.name.startswith("WD_"): bpy.data.objects.remove(o)
for c in list(bpy.data.collections):
    if not c.objects: bpy.data.collections.remove(c)
bpy.ops.outliner.orphans_purge(do_recursive=True); bpy.ops.file.pack_all(); rc.portable_images(); bpy.context.preferences.filepaths.save_version = 0; bpy.ops.wm.save_as_mainfile(filepath=out + ".tmp.blend", compress=True); os.replace(out + ".tmp.blend", out)
