"""Wear garment X on character Y: size from the body -> light penetration clean-up -> real-size trims -> skin to the 52-bone rig.
blender -b TARGET.blend -P wear_garment.py -- --garments grandma_shirt,grandma_vest --armature Extra_grandma --out OUT.blend
   [--remove Jacket,Top] [--size grandma_vest:chest=1.05,body_len=.98] [--sizes FILE.json (load+save)] [--use-saved] [--audit]"""
import bpy, sys, os, json, argparse
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np, garment_kit as g, realcloth as rc
from outfits import GARMENTS
from mathutils.bvhtree import BVHTree
p = argparse.ArgumentParser(); p.add_argument("--garments", required=True); p.add_argument("--armature", required=True); p.add_argument("--out", required=True); p.add_argument("--remove", default=""); p.add_argument("--size", action="append", default=[])
p.add_argument("--wardrobe", default=os.path.join(g.REPO, "promo/cast/wardrobe.blend")); p.add_argument("--sizes", default=os.path.join(g.REPO, "promo/cast/wardrobe_sizes.json")); p.add_argument("--use-saved", action="store_true"); p.add_argument("--audit", action="store_true"); p.add_argument("--ok"); p.add_argument("--no-mask", action="store_true")
a = p.parse_args(sys.argv[sys.argv.index("--") + 1:]); arm = bpy.data.objects[a.armature]; body = bpy.data.objects.get(a.armature + "_Body") or next(o for o in arm.children if o.type == "MESH" and "Body" in o.name)
arm.data.pose_position = "REST"; bpy.context.view_layer.update(); B = g.Body(arm, body); mb = g.measure(B); bones = [b.name for b in arm.data.bones]; saved = json.load(open(a.sizes)) if os.path.exists(a.sizes) else {}
def drop(n):
    o = bpy.data.objects.get(n)
    if o: m = o.data; bpy.data.objects.remove(o); bpy.data.meshes.remove(m) if not m.users else None
for r in filter(None, a.remove.split(",")): drop(f"{arm.name}_{r}")
names = a.garments.split(","); over = {}
for s in a.size: n, kv = s.split(":"); over[n] = {k: float(v) for k, v in (x.split("=") for x in kv.split(","))}
with bpy.data.libraries.load(os.path.abspath(a.wardrobe)) as (src, dst): dst.objects = ["WD_" + n for n in names]
W = {n: o for n, o in zip(names, dst.objects)}; pat = {n: json.loads(W[n]["pattern"]) for n in names}; names.sort(key=lambda n: len(pat[n]["layers"])); cages, st, shells, RR = {}, {}, {}, {}
for n in names:
    P, G = pat[n], GARMENTS[n]; ma = P["master"]; q = g.auto_size(ma, mb, over.get(n) or (saved.get(arm.name, {}).get(n, {}).get("sizes") if a.use_saved else None)); V = np.array(P["V"]); same = all(abs(v - 1) < 1e-6 for v in q.values())
    if "cage" not in P: V = rc.map_points(V, rc.onehot([3] * len(V)), ma, mb, q); V[:, 2] = np.maximum(V[:, 2], -.004); st[n] = (V, None, q, None); shells[P['part']] = BVHTree.FromPolygons(V.tolist(), [t for f, m_ in zip(P['F'], P['M']) if m_ not in G.get('soft', []) for t in (f[:3], [f[0], f[2], f[3]]) if len(set(t)) == 3]); info = dict(sizes=q)
    else:
        C = g.Cloth.load(P["cage"]); sh = [C.P[G["sharp"]][0][0]] if "sharp" in G else []; T = rc.Topo(C, G["levels"], sh); R = T.refine(rc.onehot(C.regs()), True); C.V = rc.map_points(C.V, rc.onehot(C.regs()), ma, mb, q); V = rc.map_points(V, R, ma, mb, q); V0 = V.copy()
        tri = np.vstack([T.F[:, [0, 1, 2]], T.F[:, [0, 2, 3]]]).tolist(); ov = len(BVHTree.FromPolygons(V.tolist(), tri).overlap(B.bvh)); left = 0
        if not same: V, left = rc.push_out(V, T.F, B.bvh, G["clear"] * .8, sm=8)
        for l in P["layers"]:
            if l in shells: V, _ = rc.push_out(V, T.F, shells[l], .0045, closed=False, sm=6, iters=8)
        mv = np.linalg.norm(V - V0, axis=1) * 1000; info = dict(sizes=q, body_overlap_after_sizing=ov, cleanup_left=left, moved_pct=round(float((mv > 1).mean() * 100), 1), max_move_mm=round(float(mv.max()), 1), mean_move_mm=round(float(mv.mean()), 2)); cages[P["part"]] = (C, G["weights"]); shells[P["part"]] = BVHTree.FromPolygons(V.tolist(), tri); tex = rc.fabric_uv(T.refine(C.V), T.F, T.UV, R[T.F][:, :, 1].mean(1) > .5); st[n] = (V, T, q, tex); RR[n] = R
    saved.setdefault(arm.name, {})[n] = info; print("WEAR", n, json.dumps(info))
CW = rc.cage_weights(B, cages, bones); worn = []
for n in names:
    P, G = pat[n], GARMENTS[n]; V, T, q, tex = st[n]; s = q["size"]; ma = P["master"]; drop(f"{arm.name}_{P['part']}")
    if T is None:
        D = rc.Dense(V, np.array(P["F"]), np.array(P["UV"]), P["M"]); w = rc.rigid_weights(V, B, G["weights"]["allow"], bones); w = rc.skin_weights(V, w, np.unique(np.array(P["F"])[np.array(P["M"]) == G["skin_mat"]]), B, bones) if "skin_mat" in G else w; ak_ = np.unique(np.array(P["F"])[np.array(P["M"]) == G["skin_mat"]]) if G.get("bare") else []
        # a bare ankle goes with the shin inside the cuff and with the foot inside the shoe
        for i_ in ak_: sd = "l" if V[i_, 0] > 0 else "r"; k_ = float(rc.ss((V[i_, 2] / s - .080) / .055)); w[i_] = 0; w[i_, bones.index("calf_" + sd)] = k_; w[i_, bones.index("foot_" + sd)] = 1 - k_
        if "flex" in G:                    # the padded heel collar gives with the ankle when the foot points
            z0, z1, k = G["flex"]; fy = B.bone("foot_l")[1]; q_ = k * rc.ss((V[:, 2] - z0) / (z1 - z0)) * rc.ss((V[:, 1] - (fy - .02)) / .05)
            for s_, sd in (("l", V[:, 0] > 0), ("r", V[:, 0] <= 0)): u = q_ * sd; w = w * (1 - u)[:, None]; w[:, bones.index("calf_" + s_)] += u
    else:
        leg = G["weights"]["allow"][-1] == "calf"; gu = ((q["hip"] + q["thigh"]) / 2 if leg else (q["chest"] + q["waist"] + q["hip"]) / 3) * s; gl = (q["leg_len"] if leg else q["body_len"]) * s; w = np.maximum(T.refine(CW[P["part"]]), 0); w /= w.sum(1, keepdims=True); D, V, R_, w = rc.shell(G, T, np.array(P["V"]), V, RR[n], tex, ma, w, [gu, gl]); G["parts"](D, T.P, gu, gl); (None if G.get('hide_legs') else rc.settle(D, B, free=G.get('free_shoulder', False)))
        if not leg: tl = [bones.index("thigh_l"), bones.index("thigh_r")]; w = rc.cloth_weights(V, D.F[0], R_, B, bones, thigh=w[:, tl], sleeve="cuff" in T.P, **G.get("handover", {}))
    if "neck_follow" in G:                               # the collar turns with the neck it lies on
        d0, d1, k_ = G["neck_follow"]; nk_ = V[T.P["neck"][0]]; d_ = np.linalg.norm(V[:, None] - nk_[None], axis=2).min(1); f_ = (k_ * (1 - rc.ss((d_ - d0) / (d1 - d0))))[:, None]; S_ = rc.nearest_weights(V, D.F[0], R_[:, 1] > .5, B, bones, it=25); nh_ = [bones.index(q_) for q_ in ('neck_01', 'head') if q_ in bones]; a_ = S_[:, nh_].sum(1, keepdims=True) * f_; w = w * (1 - a_); w[:, bones.index('neck_01')] += a_[:, 0]
    if "shin_only" in G:                                 # a cuff below the knee turns with the shin alone
        z1, z0 = G["shin_only"]; k_ = rc.ss((z1 * gl - V[:, 2]) / ((z1 - z0) * gl))
        for sd in "lr": i_ = bones.index("thigh_" + sd); t_ = w[:, i_] * k_; w[:, i_] -= t_; w[:, bones.index("calf_" + sd)] += t_
    if "hem_foot" in G:                                  # the front of a long hem rests on the instep and follows the foot, or it stands out as a point when kneeling
        am, z1, z0 = G["hem_foot"]; cl = [bones.index("calf_l"), bones.index("calf_r")]
        for s_, sd in ((1, "l"), (-1, "r")): c_ = V[(V[:, 0] * s_ > 0) & (V[:, 2] < z1)].mean(0)[1]; f_ = am * rc.ss((z1 - V[:, 2]) / (z1 - z0)) * (1 if G.get('hem_all') else rc.ss((c_ + .015 - V[:, 1]) / .05)) * (V[:, 0] * s_ > 0); i_ = bones.index("calf_" + sd); t_ = w[:, i_] * f_; w[:, i_] -= t_; w[:, bones.index("foot_" + sd)] += t_
    ob = rc.build_object(f"{arm.name}_{P['part']}", D, list(W[n].data.materials), B, w, bones, G.get("keep", 0)); ob["garment"] = n
    if G.get("bare"):                                    # low shoe on a bare foot: the ankle piece wears the skin material of whoever puts it on, faceted like the body
        ob.data.materials[G["skin_mat"]] = B.obj.data.materials[0]
        for f_ in ob.data.polygons: f_.use_smooth = f_.use_smooth and f_.material_index != G["skin_mat"]
    if T is not None: ob["openings"] = json.dumps([[float(x) for x in V[i]] for k in ("neck", "cuff", "cuff_r", "armhole", "armhole_r", "hem", "waist") if k in T.P for i in T.P[k][0]] + [[float(x) for x in q_] for S_ in D.S[1:] if "cuff" in T.P and P["part"] == "Shirt" for q_ in S_[::7]])
    if P["part"] == "Vest": rc.arm_lift(ob, B)
    if G.get("round"):                                   # tight shirt with a rounded shoulder: neckline, hem and cuff tell mask_skin which skin can never be seen
        ax_ = np.array(mb["arm"]); u_ = (ax_[1] - ax_[0]) / np.linalg.norm(ax_[1] - ax_[0]); ob["round"] = int(G["round"]); ob["tight"] = json.dumps(dict(neck=[[float(x) for x in V[i]] for i in T.P["neck"][0]], hem=float(V[T.P["hem"][0], 2].max()), arm=mb["arm"], cuff=float(((V[T.P["cuff"][0]] - ax_[0]) @ u_).min())), default=float)
    if G.get("hide_points"): ob["hide_points"] = json.dumps([[float(c) for c in rc.map_points(np.array([p_]), rc.onehot([0]), ma, mb, q)[0]] for p_ in G["hide_points"]])
    if G.get("tuck_points"): ob["tuck_points"] = json.dumps([[float(c) for c in rc.map_points(np.array([p_[:3]]), rc.onehot([0]), ma, mb, q)[0]] + [p_[3]] for p_ in G["tuck_points"]])
    if G.get("raised"): rc.raised_shoulders(ob, B, D.nv, D.F[0], R_, **(G["raised"] if isinstance(G["raised"], dict) else {}))
    if hasattr(D, "collar"): ob["collar"] = json.dumps(D.collar)
    ob["wear_size"] = json.dumps(q); worn.append(ob); print("BUILT", ob.name, "tris", sum(len(f.vertices) - 2 for f in ob.data.polygons))
for o in W.values(): bpy.data.objects.remove(o)
if not a.no_mask:
    rc.mask_skin(B, [o for o in arm.children if o.type == 'MESH' and o.get('garment')], feet=max([GARMENTS[n].get('sock_top', 0) for n in names]), legs=max([GARMENTS[n].get('hide_legs', 0) for n in names]) * mb['hip_z'], ankle=next((GARMENTS[n]['ankle'] for n in names if GARMENTS[n].get('ankle')), None))
    for n in names:
        if 'covers' in GARMENTS[n]: rc.mask_under(bpy.data.objects[f"{arm.name}_{GARMENTS[n]['covers']}"], bpy.data.objects[f"{arm.name}_{pat[n]['part']}"], GARMENTS[n].get('cover_margin', .045))
json.dump(saved, open(a.sizes, "w"), indent=1)
if a.audit:
    pr = [(x, y) for i, x in enumerate(worn) for y in worn[i + 1:] if not x.name.endswith("Shoes") and not y.name.endswith("Shoes")]
    for k, v in g.audit(B, worn, pr).items(): print("AUDIT", k, v)
bpy.ops.outliner.orphans_purge(do_recursive=True); bpy.ops.file.pack_all(); rc.portable_images(); arm.data.pose_position = "POSE"; bpy.context.preferences.filepaths.save_version = 0; bpy.ops.wm.save_as_mainfile(filepath=os.path.abspath(a.out), compress=True)
if a.ok: open(a.ok, "w").write("ok")
