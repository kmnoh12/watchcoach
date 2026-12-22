"""Realistic cloth stage: the sewn cage of garment_kit becomes a dense, simulated, smooth-shaded garment with modelled parts."""
import bpy, math, json, os
import numpy as np
from mathutils import Vector, Matrix
from mathutils.bvhtree import BVHTree
from mathutils.kdtree import KDTree
import garment_kit as g


class Topo:
    """Catmull-Clark refinement of a cage: vertex data is refined with matrices, so shape, weights and tags share one topology"""
    def __init__(self, C, levels, sharp=()):
        self.steps = []; self.FL = []; F = [tuple(f) for f in C.F]; n = len(C.V); UV = [np.array(C.face_uv(f), float) for f in F]; M = list(C.M); P = {k: (list(p), c) for k, (p, c) in C.P.items()}; sharp = set(sharp)
        for _ in range(levels):
            self.FL.append(np.array([f if len(f) == 4 else tuple(f) + (f[-1],) * (4 - len(f)) for f in F])); E = {}; EF = []
            for fi, f in enumerate(F):
                for a, b in zip(f, f[1:] + f[:1]):
                    k = (min(a, b), max(a, b))
                    if k not in E: E[k] = len(EF); EF.append([])
                    EF[E[k]].append(fi)
            ne = len(EF); ev = np.array(list(E.keys())); FA = np.array([f if len(f) == 4 else f + (f[-1],) * (4 - len(f)) for f in F]); FN = np.array([len(f) for f in F]); FW = np.array([[1 / len(f)] * len(f) + [0] * (4 - len(f)) for f in F])
            ef = np.array([(x[0], x[-1]) for x in EF]); bd = np.array([len(x) == 1 for x in EF]); self.steps.append((n, ev, ef, bd, FA, FW, np.array(sorted(sharp), int)))
            NF, NUV, NM = [], [], []
            for fi, f in enumerate(F):
                L = len(f); c = UV[fi].mean(0); u = UV[fi]
                for k in range(L):
                    e1 = E[(min(f[k], f[(k + 1) % L]), max(f[k], f[(k + 1) % L]))]; e0 = E[(min(f[k - 1], f[k]), max(f[k - 1], f[k]))]
                    NF.append((f[k], n + e1, n + ne + fi, n + e0)); NUV.append(np.array([u[k], (u[k] + u[(k + 1) % L]) / 2, c, (u[k] + u[k - 1]) / 2])); NM.append(M[fi])
            NP = {}
            for k, (p, c) in P.items():
                q = []
                for i in range(len(p) if c else len(p) - 1): a, b = p[i], p[(i + 1) % len(p)]; q += [a, n + E[(min(a, b), max(a, b))]]
                NP[k] = (q if c else q + [p[-1]], c)
            F, UV, M, P = NF, NUV, NM, NP; n = n + ne + len(FN)
        self.FL.append(np.array(F)); self.n, self.F, self.UV, self.M, self.P = n, np.array(F), np.array(UV), np.array(M), P

    def refine(self, X, linear=False, a=0, b=None):
        X = np.asarray(X, float)
        for n, ev, ef, bd, FA, FW, sharp in self.steps[a:b]:
            f = (X[FA] * FW[..., None]).sum(1); mid = X[ev].mean(1)
            if linear: X = np.vstack([X, mid, f]); continue
            e = np.where(bd[:, None], mid, (mid * 2 + f[ef[:, 0]] + f[ef[:, 1]]) / 4); val = np.zeros(n); np.add.at(val, ev.ravel(), 1); R = np.zeros_like(X); np.add.at(R, ev[:, 0], mid); np.add.at(R, ev[:, 1], mid); R /= np.maximum(val, 1)[:, None]
            Q = np.zeros_like(X); fc = np.zeros(n); use = FW > 0
            for k in range(4): np.add.at(Q, FA[use[:, k], k], f[use[:, k]]); np.add.at(fc, FA[use[:, k], k], 1)
            Q /= np.maximum(fc, 1)[:, None]; v = (Q + 2 * R + (val[:, None] - 3) * X) / np.maximum(val, 1)[:, None]; b = ev[bd]; S = np.zeros_like(X); cnt = np.zeros(n); np.add.at(S, b[:, 0], X[b[:, 1]]); np.add.at(S, b[:, 1], X[b[:, 0]]); np.add.at(cnt, b.ravel(), 1)
            v = np.where((cnt == 2)[:, None], (6 * X + S) / 8, np.where((cnt > 0)[:, None], X, v)); v[sharp] = X[sharp]; X = np.vstack([v, e, f])
        return X


def fabric_uv(V, F, PUV, piece=None):
    """low-stretch unwrap in real metres; the panels are the pattern pieces (cuts where the pattern coordinates jump), turned so the grain follows the pattern"""
    E = {}
    for fi, f in enumerate(F):
        for k in range(4):
            a, b = int(f[k]), int(f[(k + 1) % 4]); E.setdefault((min(a, b), max(a, b)), []).append((fi, k) if a < b else (fi, k, 1))
    me = bpy.data.meshes.new("uv"); me.from_pydata(V.tolist(), [], F.tolist()); me.update(); idx = {tuple(sorted(e.vertices)): e.index for e in me.edges}; cut = np.zeros(len(me.edges), bool)
    for key, x in E.items():
        if len(x) != 2: continue
        q = []
        for y in x: u0, u1 = PUV[y[0]][y[1]], PUV[y[0]][(y[1] + 1) % 4]; q.append((u1, u0) if len(y) == 3 else (u0, u1))
        if max(np.abs(q[0][0] - q[1][0]).max(), np.abs(q[0][1] - q[1][1]).max()) > 1e-4 or (piece is not None and piece[x[0][0]] != piece[x[1][0]]): cut[idx[key]] = True
    if piece is not None and piece.any():                   # a tube (sleeve) needs its underarm seam: shortest edge path from the lowest armhole point to the cuff
        import heapq
        for sg in (1, -1):
            fs = np.flatnonzero(piece & (V[F].mean(1)[:, 0] * sg > 0)); adj, bd = {}, {}
            cnt = {}
            for fi in fs:
                for k in range(4): a, b = int(F[fi][k]), int(F[fi][(k + 1) % 4]); e = (min(a, b), max(a, b)); cnt[e] = cnt.get(e, 0) + 1; L = float(np.linalg.norm(V[a] - V[b])); adj.setdefault(a, {})[b] = L; adj.setdefault(b, {})[a] = L; cut[idx[e]] = cut[idx[e]] if cnt[e] == 1 else False
            for (a, b), c in cnt.items():
                if c == 1: cut[idx[(a, b)]] = True; bd.setdefault(a, []).append(b); bd.setdefault(b, []).append(a)
            loops, seen = [], set()
            for v in bd:
                if v in seen: continue
                st, L = [v], []
                while st:
                    q = st.pop()
                    if q not in seen: seen.add(q); L.append(q); st += bd[q]
                loops.append(L)
            loops.sort(key=lambda L: -V[L][:, 2].mean()); s0 = min(loops[0], key=lambda i: V[i][2]); goal = set(loops[-1]); dist = {s0: 0}; prev = {}; H = [(0, s0)]; rim = set(loops[0]) - {s0}
            while H:
                d_, v = heapq.heappop(H)
                if v in goal: break
                if d_ > dist[v]: continue
                for u, L in adj[v].items():
                    if u not in rim and d_ + L < dist.get(u, 1e9): dist[u] = d_ + L; prev[u] = v; heapq.heappush(H, (d_ + L, u))
            while v != s0: u = prev[v]; cut[idx[(min(u, v), max(u, v))]] = True; v = u
    me.edges.foreach_set("use_seam", cut); me.uv_layers.new(name="UVMap"); o = bpy.data.objects.new("uv", me); bpy.context.scene.collection.objects.link(o); vl = bpy.context.view_layer
    for x in vl.objects: x.select_set(False)
    o.select_set(True); vl.objects.active = o; bpy.ops.object.mode_set(mode="EDIT"); bpy.ops.mesh.select_all(action="SELECT"); bpy.ops.uv.unwrap(method="ANGLE_BASED", margin=.001); bpy.ops.uv.select_all(action="SELECT")
    bpy.ops.uv.minimize_stretch(iterations=60); bpy.ops.object.mode_set(mode="OBJECT"); U = np.empty(len(F) * 8, np.float32); me.uv_layers[0].data.foreach_get("uv", U); U = U.reshape(-1, 4, 2).astype(float); bpy.data.objects.remove(o); bpy.data.meshes.remove(me)
    par = list(range(len(F)))
    def root(i):
        while par[i] != i: par[i] = par[par[i]]; i = par[i]
        return i
    for key, x in E.items():
        if len(x) == 2 and not cut[idx[key]]: par[root(x[0][0])] = root(x[1][0])
    r = np.array([root(i) for i in range(len(F))]); p = V[F]; A3 = np.linalg.norm(np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]), axis=1); d = lambda W: np.abs((W[:, 2, 0] - W[:, 0, 0]) * (W[:, 3, 1] - W[:, 1, 1]) - (W[:, 2, 1] - W[:, 0, 1]) * (W[:, 3, 0] - W[:, 1, 0])); Z = lambda W: W[..., 0] + 1j * W[..., 1]
    for k in np.unique(r):
        m = r == k; z, w = Z(U[m]), Z(PUV[m]); zc, wc = z.mean(), w.mean(); a = (np.conj(z - zc) * (w - wc)).sum(); a = a / max(abs(a), 1e-12) * math.sqrt(A3[m].sum() / max(d(U[m]).sum(), 1e-12)); q = (z - zc) * a + wc; U[m] = np.stack([q.real, q.imag], -1)
    s = np.sqrt(d(U) / np.maximum(A3, 1e-12)); print('  print scale p2/p50/p98', np.percentile(s, [2, 50, 98]).round(2), 'pieces', len(np.unique(r)))
    return U


def vnormals(V, F):
    p = V[F]; n = np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]); N = np.zeros_like(V)
    for k in range(F.shape[1]): np.add.at(N, F[:, k], n)
    return N / np.maximum(np.linalg.norm(N, axis=1), 1e-12)[:, None]


def edges_of(F): E = np.sort(np.vstack([F[:, [k, (k + 1) % F.shape[1]]] for k in range(F.shape[1])]), 1); return np.unique(E, axis=0)


def smooth(V, E, it, lam=.5, mask=None):
    d = np.zeros(len(V)); np.add.at(d, E.ravel(), 1)
    for _ in range(it):
        S = np.zeros_like(V); np.add.at(S, E[:, 0], V[E[:, 1]]); np.add.at(S, E[:, 1], V[E[:, 0]]); L = S / d.reshape(-1, *[1] * (V.ndim - 1)) - V; V = V + lam * (L if mask is None else L * mask[:, None])
    return V


def taubin(V, F, it, mask, lam=.5, mu=-.53):
    """remove lumps without shrinking the volume; long, even shapes such as a taper stay"""
    E = edges_of(F)
    for _ in range(it): V = smooth(V, E, 1, lam, mask); V = smooth(V, E, 1, mu, mask)
    return V


def fair_edge(V, F, path, closed, sigma, spread=14, keep=(), keep_r=.03):
    """fair an open edge along its length and let the cloth beside it follow. keep: points whose corner is wanted (V-neck tip)"""
    p = V[path]; n = len(p); q = np.vstack([p, p[:1]]) if closed else p; s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(q, axis=0), axis=1))]; L = s[-1]; s = s[:n]; d = np.abs(s[:, None] - s[None])
    if closed: d = np.minimum(d, L - d)
    seg = np.r_[np.diff(s), L - s[-1] if closed else 0]; w = np.exp(-(d / sigma) ** 2 / 2) * (seg + np.roll(seg, 1)); w /= w.sum(1, keepdims=True); mv = w @ p - p
    if not closed: mv *= np.clip(np.minimum(s, L - s) / (2 * sigma), 0, 1)[:, None]
    for k in keep: mv *= (1 - np.exp(-(np.linalg.norm(p - k, axis=1) / keep_r) ** 2))[:, None]
    E = edges_of(F); D = np.zeros_like(V); D[path] = mv; free = np.ones(len(V)); free[path] = 0
    for _ in range(spread * spread): D = smooth(D, E, 1, .5, free)
    return V + D


def push_out(V, F, bvh, clear, iters=12, closed=True, sm=3, reach=.03):
    """dense version of the cage clean-up: verts and face centres leave the blocker, displacement is diffused so no dents or lumps show"""
    E = edges_of(F); clear = np.broadcast_to(clear, len(V)); V0 = V
    for it in range(iters):
        D = np.zeros_like(V); bad = 0; P = np.vstack([V, V[F].mean(1)]); C = np.r_[clear, clear[F].mean(1)]
        for i, (p, c) in enumerate(zip(P, C)):
            p = Vector(p); loc, no, _, d = bvh.find_nearest(p, reach + c)
            if loc is None: continue
            s = (p - loc).dot(no)
            if not closed and d > 1e-6 and abs(s) < .6 * d: continue
            if s < 0 and closed and not g.inside(bvh, p): s = d
            if s < 0: v = np.array((loc - p).normalized() if d > 1e-6 else no) * (d + c)
            elif d < c - 1e-5: v = np.array((p - loc).normalized() if d > 1e-6 else no) * (c - d)
            else: continue
            bad += 1
            for k in ([i] if i < len(V) else F[i - len(V)]): D[k] = np.where(abs(v) > abs(D[k]), v, D[k])
        if not bad: break
        S = smooth(D, E, sm) if it < iters - 4 else D; V = V + np.where(abs(S) > abs(D) * .9, S, D * .9)
    return V, bad


def clean_collider(B):
    me = bpy.data.meshes.new("form"); me.from_pydata([tuple(v) for v in B.V], [], B.T); me.update(); o = bpy.data.objects.new("form", me); bpy.context.scene.collection.objects.link(o); return o


def simulate(V, R, F, pin, colliders, frames=60, tension=12, bending=.15, mass=.08, dist=.003, selfc=True, gravity=1.0, thick=.003, quality=7, friction=8, wind=None):
    """drape: the cloth is cut as R (pattern with extra length) and its pinned edges are pulled to where they sit when worn (V), so the surplus gathers into folds"""
    sc = bpy.context.scene; me = bpy.data.meshes.new("sim"); me.from_pydata(R.tolist(), [], F.tolist()); me.update(); o = bpy.data.objects.new("sim", me); sc.collection.objects.link(o); o.shape_key_add(name="Basis"); k = o.shape_key_add(name="worn"); k.data.foreach_set("co", V.astype(np.float32).ravel()); k.value = 0; k.keyframe_insert("value", frame=1); k.value = 1; k.keyframe_insert("value", frame=int(frames * .5))
    vg = o.vertex_groups.new(name="pin")
    for w in np.unique(np.round(pin, 2)):
        if w > 0: vg.add(np.flatnonzero(np.round(pin, 2) == w).tolist(), float(w), "REPLACE")
    m = o.modifiers.new("c", "CLOTH"); s = m.settings; s.vertex_group_mass = "pin"; s.quality = quality; s.mass = mass; s.tension_stiffness = s.compression_stiffness = tension; s.shear_stiffness = tension * .4; s.bending_stiffness = bending; s.tension_damping = s.compression_damping = 8; s.shear_damping = 5; s.bending_damping = .8; s.air_damping = 2; s.pin_stiffness = 5; s.effector_weights.gravity = gravity
    c = m.collision_settings; c.collision_quality = 4; c.distance_min = dist; c.use_self_collision = selfc; c.self_distance_min = .0025; c.self_friction = 5; m.point_cache.frame_start, m.point_cache.frame_end = 1, frames
    mods = []
    for q in colliders: x = q.modifiers.new("col", "COLLISION"); q.collision.thickness_outer = thick; q.collision.cloth_friction = friction; q.collision.use_culling = True; mods.append((q, x))
    for f in range(1, frames + 1): sc.frame_set(f)
    e = o.evaluated_get(bpy.context.evaluated_depsgraph_get()); em = e.to_mesh(); out = np.empty(len(V) * 3, np.float32); em.vertices.foreach_get("co", out); e.to_mesh_clear(); sc.frame_set(1); bpy.data.objects.remove(o); bpy.data.meshes.remove(me)
    for q, x in mods: q.modifiers.remove(x)
    return out.reshape(-1, 3).astype(float)


class Dense:
    """finished mesh under construction: shell first, then parts. Every part vertex remembers the shell point it is sewn to"""
    def __init__(self, V, F, UV, M, tex=None): self.tex = tex; self.V = np.array(V); self.nv = len(V); self.nf = len(F); self.F = [np.asarray(F)]; self.UV = [np.asarray(UV, float).reshape(-1, 4, 2)]; self.M = [np.asarray(M)]; self.S = [self.V]; self.anchor = []; self.N = vnormals(self.V, np.asarray(F)); self.E = edges_of(np.asarray(F)); self.off = self.nv; self.extra = []
    def add(self, V, F, UV, m, anchor):
        V = np.asarray(V, float); F = np.asarray(F, int); self.S.append(V); self.F.append(F + self.off); self.UV.append(np.asarray(UV, float).reshape(-1, 4, 2)); self.M.append(np.full(len(F), m)); self.anchor.append(np.broadcast_to(np.asarray(anchor, float), V.shape)); self.off += len(V)

    def sweep(self, prof, closed, m, anchor, uvscale=1.0, flip=False, caps=True, ustart=0):
        """prof: (n path, k ring, 3) closed ring profile"""
        n, k = prof.shape[:2]; I = np.arange(n * k).reshape(n, k); J = np.vstack([I, I[:1]]) if closed else I; a, b = J[:-1], J[1:]; F = np.stack([a, b, np.roll(b, -1, 1), np.roll(a, -1, 1)], -1).reshape(-1, 4)
        c = prof.mean(1); L = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.vstack([c, c[:1]]) if closed else c, axis=0), axis=1))] + ustart; r = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.concatenate([prof, prof[:, :1]], 1), axis=1), axis=2).mean(0))]
        u = np.broadcast_to(L[:, None], (len(L), k + 1)); v = np.broadcast_to(r[None], (len(L), k + 1)); G = np.stack([u, v], -1); UV = np.stack([G[:-1, :-1], G[1:, :-1], G[1:, 1:], G[:-1, 1:]], 2).reshape(-1, 4, 2) * uvscale
        V = prof.reshape(-1, 3)
        p = V[F]; vol = np.einsum("ij,ij->i", p[:, 0], np.cross(p[:, 1], p[:, 2])).sum() + np.einsum("ij,ij->i", p[:, 0], np.cross(p[:, 2], p[:, 3])).sum()
        o = c.mean(0) if closed else c[len(c) // 2]; q = p - 0; cc = p.mean(1); ring = np.repeat(np.arange(len(J) - 1), k); out = (np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]) * (cc - c[ring % n])).sum()
        if out < 0: F = F[:, ::-1]; UV = UV[:, ::-1]
        self.add(V, F, UV, m, np.repeat(anchor, k, 0))
        if not closed and caps:
            for e, w in ((0, 1), (n - 1, -1)):
                R = prof[e]; ce = R.mean(0); W = np.vstack([R, ce]); f = np.array([(q, (q + 1) % k, k, k) for q in range(k)]); self.add(W, f[:, ::-1] if w > 0 else f, np.zeros((k, 4, 2)), m, anchor[e])

    def frames(self, path, closed, resample=None, sm=0):
        """path points with tangent, surface normal, and inward (into the cloth) direction"""
        p = self.V[path]; N = self.N[path]; f = self.F[0]; inn = np.zeros((self.nv, 3)); ce = self.V[f].mean(1)
        for k in range(4): np.add.at(inn, f[:, k], ce - self.V[f[:, k]])
        inn = inn[path]
        if resample:
            q = np.vstack([p, p[:1]]) if closed else p; s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(q, axis=0), axis=1))]; n = max(int(s[-1] / resample), 8); t = np.linspace(0, s[-1], n + (0 if closed else 1), endpoint=not closed); W = lambda X: np.stack([np.interp(t, s, np.r_[X[:, j], X[:1, j]] if closed else X[:, j]) for j in range(3)], 1); p, N, inn = W(p), W(N), W(inn)
        for _ in range(sm):
            for X in (p, N, inn):
                Y = (np.roll(X, 1, 0) + np.roll(X, -1, 0)) / 2; Z = X * .5 + Y * .5
                if not closed: Z[0], Z[-1] = X[0], X[-1]
                X[:] = Z
        T = np.roll(p, -1, 0) - np.roll(p, 1, 0)
        if not closed: T[0], T[-1] = p[1] - p[0], p[-1] - p[-2]
        T /= np.linalg.norm(T, axis=1, keepdims=True); N = N - T * (N * T).sum(1, keepdims=True); N /= np.linalg.norm(N, axis=1, keepdims=True); B = np.cross(T, N); B *= np.sign((B * inn).sum(1, keepdims=True)); return p, T, N, B

    def binding(self, path, closed, width, h, thk, m, lap=.0015, step=.0085, sm=2, bulge=1.0):
        """folded fabric edge: rounded, wraps outside and inside of the cloth"""
        p, T, N, B = self.frames(path, closed, step, sm); pr = [(width, .15 * h), (width * .92, h * .8), (width * .5, h * 1.05 * bulge), (width * .15, h), (-lap * .7, h * .45), (-lap, -thk * .5), (-lap * .5, -thk * 1.25), (width * .3, -thk * 1.5), (width, -thk * 1.2)]
        self.sweep(np.stack([p + B * a + N * b for a, b in pr], 1), closed, m, p)

    def cord(self, p, N, r, m, closed=False, lift=.3, flat=1.0, seg=8):
        T = np.gradient(p, axis=0) if not closed else np.roll(p, -1, 0) - np.roll(p, 1, 0); T /= np.linalg.norm(T, axis=1, keepdims=True); N = N - T * (N * T).sum(1, keepdims=True); N /= np.linalg.norm(N, axis=1, keepdims=True); B = np.cross(T, N); a = np.arange(seg) * 2 * math.pi / seg
        self.sweep(np.stack([p + N * (r * lift + r * flat * math.sin(t)) + B * r * math.cos(t) for t in a], 1), closed, m, p)

    def rib(self, path, closed, width, h, thk, m, ribs, flare=0.0, per=4, rows=5, up=0.0):
        """real knitted rib band standing on an edge: `ribs` ridges, soft swell, folded end. Extends the cloth outward along -B"""
        p, T, N, B = self.frames(path, closed, .004, 4); n = ribs * per; q = np.vstack([p, p[:1]]) if closed else p; s = np.linspace(0, len(q) - 1, n + (0 if closed else 1), endpoint=not closed); W = lambda X: np.stack([np.interp(s, np.arange(len(q)), np.r_[X[:, j], X[:1, j]] if closed else X[:, j]) for j in range(3)], 1); p, N, B = W(p), W(N), W(B)
        for X in (N, B): X /= np.linalg.norm(X, axis=1, keepdims=True)
        w = np.array([0, .75, 1, .75])[np.arange(len(p)) % per] if per == 4 else (np.arange(len(p)) % per > 0) * 1.0; prof = [p + B * .0035 + N * .0002, p + B * .003 + N * h * .55]; dirn = -B * (1 - up) + N * up
        for r in range(rows + 1): t = r / rows; sw = math.sin(math.pi * min(t * 1.0, 1)) ** .5; prof.append(p + dirn * width * t + N * (h * (.35 + .65 * sw) + flare * t)[..., None] + N * (w * .0011 * (sw * .9 + .1))[:, None] if False else p + dirn * width * t + N * ((h * (.35 + .65 * sw) + flare * t) + w * .0011 * (sw * .9 + .1))[:, None])
        for r in (rows, 0): t = r / rows; prof.append(p + dirn * (width * t - (.0008 if r == rows else 0)) + N * (flare * t - thk)[..., None] if False else p + dirn * (width * t) + N * (flare * t - thk))
        prof.append(p + B * .0035 - N * thk)
        self.sweep(np.stack(prof, 1), closed, m, p)

    def lathe(self, c, n, prof, seg, mats):
        t = np.cross(n, [0, .3, 1]); t /= np.linalg.norm(t); b = np.cross(n, t); a = np.arange(seg) * 2 * math.pi / seg; ring = np.cos(a)[:, None] * t + np.sin(a)[:, None] * b; V = np.vstack([c + r * ring + n * h for r, h in prof] + [[c + n * prof[-1][1]]]); k = len(prof); F, U = [], []
        for j in range(k - 1): F += [(j * seg + i, j * seg + (i + 1) % seg, (j + 1) * seg + (i + 1) % seg, (j + 1) * seg + i) for i in range(seg)]
        F += [((k - 1) * seg + i, (k - 1) * seg + (i + 1) % seg, k * seg, k * seg) for i in range(seg)]; F = np.array(F); p = V[F]; o = ((np.cross(p[:, 1] - p[:, 0], p[:, 2] - p[:, 0])) @ n)[-seg:].sum(); self.add(V, F if o > 0 else F[:, ::-1], np.zeros((len(F), 4, 2)), mats, c)

    def uvmap(self, front=True):
        """callable (u,v)->(point, normal) on the shell through pattern coordinates"""
        uv = self.UV[0]; f = self.F[0]; sel = np.ones(len(f), bool); T, src = [], []
        P = uv[sel].reshape(-1, 2); t = BVHTree.FromPolygons([(x, y, 0) for x, y in P], [tuple(range(4 * i, 4 * i + 4)) for i in range(sel.sum())]); idx = np.flatnonzero(sel); N = self.N
        def at(u, v):
            loc, _, i, _ = t.find_nearest((u, v, 0)); q = f[idx[i]]; a = uv[idx[i]]; w = 1 / np.maximum(np.linalg.norm(a - [loc.x, loc.y], axis=1), 1e-6) ** 2
            A = np.array([a[1] - a[0], a[3] - a[0]]).T
            try: s, r = np.clip(np.linalg.solve(A, np.array([loc.x, loc.y]) - a[0]), 0, 1); w = np.array([(1 - s) * (1 - r), s * (1 - r), s * r, (1 - s) * r])
            except np.linalg.LinAlgError: w /= w.sum()
            n = w @ N[q]; return w @ self.V[q], n / np.linalg.norm(n)
        return at

    def patch(self, at, sg, u0, u1, v0, v1, lift, m, trim, rc=.018, n=18, cord=.0016, topw=.009, pipe=None):
        """patch pocket: real slab with rounded corners, bellied fabric, stitched-down cord edge and a turned top band"""
        us, vs = np.linspace(0, 1, n), np.linspace(0, 1, n + 4); w, h = u1 - u0, v1 - v0; G = np.zeros((len(vs), n, 3)); NN = G.copy(); base = G.copy(); uvg = np.zeros((len(vs), n, 2))
        for j, v in enumerate(vs):
            y = v * h; ins = rc - math.sqrt(max(rc * rc - max(rc - y, 0) ** 2, 0)) if y < rc else 0
            for i, u in enumerate(us):
                x = u0 + ins + (w - 2 * ins) * u; p, nn = at(sg * x, v0 + y); e = min(u, 1 - u, v * 1.2 + .02) * 6; l = lift * (.35 + .65 * min(1, e) ** .5) + .0015 * v ** 3 * math.sin(math.pi * u); G[j, i] = p + nn * l; NN[j, i] = nn; base[j, i] = p - nn * .001; uvg[j, i] = (sg * x + .11, v0 + y + .07)
        J = len(vs); I = np.arange(J * n).reshape(J, n); q = lambda A: np.stack([A[:-1, :-1], A[:-1, 1:], A[1:, 1:], A[1:, :-1]], -2 if A.ndim == 3 else -1); F = q(I).reshape(-1, 4); UV = q(uvg).reshape(-1, 4, 2); self.add(G.reshape(-1, 3), F if sg > 0 else F[:, ::-1], UV if sg > 0 else UV[:, ::-1], m, base.reshape(-1, 3))
        rim = [(j, 0) for j in range(J - 1, 0, -1)] + [(0, i) for i in range(n)] + [(j, n - 1) for j in range(1, J)]; r = np.array([G[a] for a in rim]); rb = np.array([base[a] for a in rim]); k = len(rim); W = np.vstack([r, rb]); f = np.array([(i, i + 1, k + i + 1, k + i) for i in range(k - 1)]); self.add(W, f, np.zeros((k - 1, 4, 2)), trim if pipe is None else pipe, np.vstack([rb, rb])); self.cord(r, np.array([NN[a] for a in rim]), cord, trim if pipe is None else pipe, lift=.0)
        top = G[-1]; tn = NN[-1]; T = np.gradient(top, axis=0); T /= np.linalg.norm(T, axis=1, keepdims=True); dn = G[-3] - G[-1]; dn /= np.linalg.norm(dn, axis=1, keepdims=True); pr = [(topw, 0), (topw * .9, .0016), (topw * .45, .0022), (.0005, .0018), (-.0008, .0002), (0, -.0022), (topw, -.0018)]; self.sweep(np.stack([top + dn * a + tn * b for a, b in pr], 1), False, trim, top)

    def finish(self): V = np.vstack(self.S); return V, np.vstack(self.F), np.vstack(([self.tex] if self.tex is not None else self.UV[:1]) + self.UV[1:]), np.concatenate(self.M), (np.vstack(self.anchor) if self.anchor else np.zeros((0, 3)))


def build_object(name, D, mats, B, Wshell, bones, clear=0):
    old = bpy.data.objects.get(name)
    if old: m = old.data; bpy.data.objects.remove(old); bpy.data.meshes.remove(m) if not m.users else None
    V, F, UV, M, anc = D.finish(); keep = [list(dict.fromkeys(f)) for f in F.tolist()]; me = bpy.data.meshes.new(name); me.from_pydata(V.tolist(), [], keep); me.update(); [me.materials.append(m) for m in mats]; me.polygons.foreach_set("material_index", M.astype(np.int32)); me.polygons.foreach_set("use_smooth", np.ones(len(F), bool))
    uv = me.uv_layers.new(name="UVMap"); L = np.concatenate([UV[i][:len(k)] for i, k in enumerate(keep)]); uv.data.foreach_set("uv", L.astype(np.float32).ravel()); ob = bpy.data.objects.new(name, me); B.obj.users_collection[0].objects.link(ob); ob.parent = B.arm
    if Wshell is not None:
        W = Wshell
        if len(anc):
            kd = KDTree(D.nv); [kd.insert(p, i) for i, p in enumerate(D.V)]; kd.balance(); X = np.zeros((len(anc), W.shape[1]))
            for i, a in enumerate(anc):
                h = kd.find_n(a, 4); d = 1 / np.maximum([x[2] for x in h], 1e-5) ** 2; X[i] = (W[[x[1] for x in h]] * (d / d.sum())[:, None]).sum(0)
            W = np.vstack([W, X])
            for o0, b, sh in D.extra: k_ = bones.index(b); q_ = slice(o0, o0 + len(sh)); W[q_] *= (1 - sh)[:, None]; W[q_, k_] += sh      # e.g. a standing collar follows the neck
        lim = np.sort(W, 1)[:, -4][:, None]; W = np.where((W >= lim) & (W > .004), W, 0); W /= W.sum(1, keepdims=True)
        for k, b in enumerate(bones):
            idx = np.flatnonzero(W[:, k])
            if len(idx):
                vg = ob.vertex_groups.new(name=b)
                for i in idx: vg.add([int(i)], float(W[i, k]), "REPLACE")
        ob.modifiers.new("Armature", "ARMATURE").object = B.arm
        if clear: m = ob.modifiers.new("Joint support", "CORRECTIVE_SMOOTH"); m.factor = .5; m.iterations = clear; m.smooth_type = "LENGTH_WEIGHTED"; m.use_pin_boundary = False
    return ob


def settle(D, B, c=.002, free=False):
    """sewn parts must not dip into the skin. free: except at the shoulder corner, which gives way under a rounded shoulder (see mask_skin)"""
    sh = np.array(B.bone("upperarm_l")) + [.022, 0, .025]
    for S in D.S[1:]:
        for i, p in enumerate(S):
            if free and np.linalg.norm([abs(p[0]) - sh[0], p[1] - sh[1], p[2] - sh[2]]) < .075: continue
            p = Vector(p); loc, no, _, d = B.bvh.find_nearest(p, .02)
            if loc is None: continue
            ins = (p - loc).dot(no) < 0 and g.inside(B.bvh, p)
            if ins or d < c: v = ((loc - p) if ins else (p - loc)); v = v.normalized() if d > 1e-6 else no; S[i] += np.array(v) * (d + c if ins else c - d)


# ------------------------------------------------------------------ sizing of dense points
def map_points(P, R, a, b, q):
    """vectorised garment sizing. R: per-point membership (torso, arm, leg, foot)"""
    s = q["size"]; sg = np.where(P[:, 0] < 0, -1., 1.); p = P * np.stack([sg, sg * 0 + 1, sg * 0 + 1], 1); out = np.zeros_like(p); ha, na, hb, nb = a["hip_z"], a["neck_z"], b["hip_z"], b["neck_z"]; La = na - ha
    z = nb - (na - p[:, 2]) * q["body_len"] * s; f = (p[:, 2] - ha) / La; G = np.interp(f, [-.04, .30, .70], [q["hip"], q["waist"], q["chest"]]) * s; gx = G + (q["shoulder"] * s - G) * np.clip((f - .70) / .22, 0, 1); T = np.stack([p[:, 0] * gx, np.interp(z, *zip(*b["cy"])) + (p[:, 1] - np.interp(p[:, 2], *zip(*a["cy"]))) * G, z], 1); out += R[:, :1] * T
    if R[:, 1].any():
        A, Bm = np.array(a["arm"]), np.array(b["arm"])
        def fr(p0, p1): x = (p1 - p0) / np.linalg.norm(p1 - p0); u = np.array([.8, 0, .6]); u = u - x * (u @ x); u /= np.linalg.norm(u); return x, u, np.cross(x, u)
        corr = q["sleeve_len"] * s / (b["sleeve_len"] / a["sleeve_len"]); X = []
        for k in (0, 1):
            x, u, w = fr(A[k], A[k + 1]); x2, u2, w2 = fr(Bm[k], Bm[k + 1]); r = p - A[k]; r = np.stack([r @ x, r @ u, r @ w], 1); X.append((Bm[k] + np.outer(r[:, 0] * np.linalg.norm(Bm[k + 1] - Bm[k]) / np.linalg.norm(A[k + 1] - A[k]) * corr, x2) + (np.outer(r[:, 1], u2) + np.outer(r[:, 2], w2)) * q["sleeve_girth"] * s, r[:, 0] - (np.linalg.norm(A[1] - A[0]) if k == 0 else 0)))
        t = np.clip(X[0][1] / .06 + .5, 0, 1)[:, None]; off = (np.array(Bm[1]) - Bm[0]) * (corr - 1); out += R[:, 1:2] * (X[0][0] * (1 - t) + (X[1][0] + off) * t)
    if R[:, 2].any():
        LA, LB = np.array(a["leg"]), np.array(b["leg"]); z = hb - (ha - p[:, 2]) * q["leg_len"] * s; c = lambda L, zz: np.stack([np.interp(zz, L[::-1, 2], L[::-1, j]) for j in (0, 1)], 1); G = np.interp((ha - p[:, 2]) / (ha - LA[2, 2]), [0, .35, .7], [q["thigh"], q["thigh"], q["calf"]]) * s; o = c(LB, z) + (p[:, :2] - c(LA, p[:, 2])) * G[:, None]; out += R[:, 2:3] * np.column_stack([o, z])
    if R[:, 3].any():
        ca, da, la, wa, fa = a["foot"]; cb, db, *_, fb = b["foot"]; da, db = np.array(da), np.array(db); o = p[:, :2] - ca; o = np.array(cb) + np.outer(o @ da * q["foot_len"] * s, db) + np.outer(o @ [-da[1], da[0]] * q["foot_width"] * s, [-db[1], db[0]]); out += R[:, 3:4] * np.column_stack([o, np.where(p[:, 2] > .03, .03 * 1 + (p[:, 2] - .03) * fb / fa, p[:, 2])])
    out[:, 0] *= sg; return out


def onehot(r): R = np.zeros((len(r), 4)); R[np.arange(len(r)), np.asarray(r, int)] = 1; return R


def cage_weights(B, items, bones):
    """skin weights are solved on the coarse cage (smooth by construction) and refined with the cloth. items: {part: (cage, weight spec)}"""
    obs = {}
    for part, (C, w) in items.items(): ob = g.make_object(f"{B.arm.name}_{part}__cage", C, [], B, len(C.V)); obs[part] = ob
    out = {}
    for part in sorted(items, key=lambda p: "under" in items[p][1]):
        w = dict(items[part][1]); u = w.pop("under", None)
        if u and u in obs: w["under"] = u + "__cage"
        out[part] = g.transfer_weights(obs[part], B, **w)
    for o in obs.values(): m = o.data; bpy.data.objects.remove(o); bpy.data.meshes.remove(m)
    return out


def rigid_weights(V, B, allow, bones):
    ix = {b: i for i, b in enumerate(bones)}; W = np.zeros((len(V), len(bones))); ok = [i for i, d in enumerate(B.W) if any(any(a in n for a in allow) for n in d)]; kd = KDTree(len(ok)); [kd.insert(B.V[i], i) for i in ok]; kd.balance()
    prof = {}
    for sd in "lr":                                        # the body's own foot-to-toe blend, read along the foot
        f, b = B.bone("foot_" + sd), B.bone("ball_" + sd); q = (b - f)[:2]; s = 1 if sd == "l" else -1; m = [i for i, x in enumerate(B.W) if B.V[i][0] * s > 0 and x.get("ball_" + sd, 0) + x.get("foot_" + sd, 0) > .9]; t = ((B.V[m][:, :2] - f[:2]) @ q) / (q @ q); w = np.array([B.W[i].get("ball_" + sd, 0) for i in m]); x = np.linspace(-.5, 2.2, 28); y = np.array([(w * np.exp(-((t - a) / .07) ** 2)).sum() / max(np.exp(-((t - a) / .07) ** 2).sum(), 1e-9) if np.abs(t - a).min() < .15 else np.nan for a in x]); ok_ = ~np.isnan(y); prof[sd] = (x[ok_], np.maximum.accumulate(y[ok_]))
    for j, p in enumerate(V):                              # sole/upper bend together at the ball line: weight only from position along the foot
        sd = "l" if p[0] > 0 else "r"; f, b = B.bone("foot_" + sd), B.bone("ball_" + sd); d = (b - f)[:2]; L = np.linalg.norm(d); t = ((p[:2] - f[:2]) @ d) / L ** 2; w = float(np.interp(t, *prof[sd])); W[j, ix["ball_" + sd]] = w; W[j, ix["foot_" + sd]] = 1 - w
    return W


def seam_distance(V, F, arm):
    """distance along the cloth from the armhole seam: + on the sleeve, - on the trunk"""
    import heapq
    E = edges_of(F); adj = [[] for _ in V]
    for a, b in E: L = float(np.linalg.norm(V[a] - V[b])); adj[a].append((b, L)); adj[b].append((a, L))
    D = np.full(len(V), 1e9); H = []
    for a, b in E:
        if arm[a] != arm[b]:
            for i in (a, b): D[i] = 0; H.append((0.0, int(i)))
    heapq.heapify(H)
    while H:
        d, i = heapq.heappop(H)
        if d > D[i] or d > .25: continue
        for j, L in adj[i]:
            if d + L < D[j]: D[j] = d + L; heapq.heappush(H, (d + L, j))
    return np.where(arm, D, -D)


ss = lambda x: (lambda t: t * t * (3 - 2 * t))(np.clip(x, 0, 1))
def spine_profile(B, bones, z):
    """how the trunk itself is shared between pelvis and spine bones at each height; arm and shoulder skin never enters"""
    trunk = [b for b in bones if b.startswith(("pelvis", "spine"))]; armw = B.wsum(["clavicle", "upperarm", "lowerarm", "hand", "thigh", "calf", "neck", "head"]); W0 = np.array([[d.get(b, 0) for b in trunk] for d in B.W]); zz = np.linspace(B.V[:, 2].min(), B.V[:, 2].max(), 220); P = np.zeros((len(zz), len(trunk)))
    w = np.clip(1 - armw * 1.2, 0, 1) * (W0.sum(1) > .05); S = W0 / np.maximum(W0.sum(1, keepdims=True), 1e-6)
    for i, q in enumerate(zz): k = np.exp(-((B.V[:, 2] - q) / .03) ** 2) * w; P[i] = (S * k[:, None]).sum(0) / max(k.sum(), 1e-9) if k.sum() > 1e-3 else np.nan
    ok = ~np.isnan(P[:, 0]); out = np.zeros((len(z), len(bones)))
    for j, b in enumerate(trunk): out[:, bones.index(b)] = np.interp(z, zz[ok], P[ok, j])
    return out / out.sum(1, keepdims=True)


def cloth_weights(V, F, R, B, bones, thigh=None, sleeve=False, clav=.45, top=(-.035, .040), mid=(-.024, .042), follow=0):
    """trunk garment weights from the garment's own geometry. thigh: (n,2) share for the hem (left, right)"""
    ix = {b: i for i, b in enumerate(bones)}; z = V[:, 2]; W = spine_profile(B, bones, z); sh = B.bone("upperarm_l"); zt = B.bone("neck_01")[2]; z0 = sh[2] - .035; side = ss((np.abs(V[:, 0]) / sh[0] - .25) / .65); c = clav * ss((z - z0) / max(zt - z0, .04)) * side; left = V[:, 0] > 0
    W *= (1 - c)[:, None]; W[left, ix["clavicle_l"]] += c[left]; W[~left, ix["clavicle_r"]] += c[~left]
    if thigh is not None: W *= (1 - thigh.sum(1))[:, None]; W[:, ix["thigh_l"]] += thigh[:, 0]; W[:, ix["thigh_r"]] += thigh[:, 1]
    if sleeve:
        arm = R[:, 1] > .5; d = seam_distance(V, F, arm); a, e = np.array(B.bone("upperarm_l")), np.array(B.bone("lowerarm_l")); p = V * np.where(left, 1, -1)[:, None] ** np.array([1, 0, 0]); ax = (e - a) / np.linalg.norm(e - a); r = p - a; r = r - np.outer(r @ ax, ax); up = np.array([.8, 0, .6]); up -= ax * (up @ ax); up /= np.linalg.norm(up); t = (r @ up) / np.maximum(np.linalg.norm(r, axis=1), 1e-6)      # +1 top of shoulder, -1 armpit
        lo, hi = np.interp(t, [-1, 0, 1], [-.020, mid[0], top[0]]), np.interp(t, [-1, 0, 1], [.036, mid[1], top[1]]); wa = ss((d - lo) / (hi - lo)); wrist = np.array(B.bone("hand_l")); f = (wrist - e) / np.linalg.norm(wrist - e); m = ax + f; m /= np.linalg.norm(m); wl = ss(((p - e) @ m) / .11 + .5) * (d > .05)
        W0 = W.copy(); W *= (1 - wa)[:, None]
        for s, k in (("l", left), ("r", ~left)): W[k, ix["upperarm_" + s]] += (wa * (1 - wl))[k]; W[k, ix["lowerarm_" + s]] += (wa * wl)[k]
        if follow:                  # a close sleeve moves exactly like the skin under it: weights of the nearest skin, evened out along the cloth, fading in from the trunk
            S = nearest_weights(V, F, arm, B, bones); k = np.interp(t, [-1, -.2, .4, 1], [0, .3, 1, 1]); lo = -.004 * (1 - k) - .060 * k; hi = .040 * (1 - k) + .015 * k; k = ss((d - lo) / (hi - lo))[:, None]; W = W0 * (1 - k) + S * k
    return W / W.sum(1, keepdims=True)


def nearest_weights(V, F, arm, B, bones, it=60):
    """bone weights of the nearest skin point, smoothed over the cloth; sleeve points only look at the shoulder and arm of their own side"""
    ix = {b: i for i, b in enumerate(bones)}; A = np.zeros((len(B.V), len(bones)))
    for i, w in enumerate(B.W):
        for b, x in w.items():
            if b in ix: A[i, ix[b]] += x
    A /= np.maximum(A.sum(1, keepdims=True), 1e-9); T = np.array(B.T); aw = B.wsum(["clavicle", "upperarm", "lowerarm"]); O = np.zeros((len(V), len(bones)))
    for sel, tri in ((~arm, T), (arm & (V[:, 0] > 0), T[(aw[T].mean(1) > .55) & (B.V[T][:, :, 0].mean(1) > 0)]), (arm & (V[:, 0] <= 0), T[(aw[T].mean(1) > .55) & (B.V[T][:, :, 0].mean(1) < 0)])):
        bv = BVHTree.FromPolygons(B.V.tolist(), tri.tolist())
        for i in np.flatnonzero(sel):
            p, _, f, _ = bv.find_nearest(Vector(V[i])); a, b, c = B.V[tri[f]]; q = np.array(p); v0, v1, v2 = b - a, c - a, q - a; d00, d01, d11, d20, d21 = v0 @ v0, v0 @ v1, v1 @ v1, v2 @ v0, v2 @ v1; dn = max(d00 * d11 - d01 * d01, 1e-14); y, z = (d11 * d20 - d01 * d21) / dn, (d00 * d21 - d01 * d20) / dn; O[i] = np.clip([1 - y - z, y, z], 0, 1) @ A[tri[f]]
    O = np.maximum(smooth(O, edges_of(F), it), 0); return O / O.sum(1, keepdims=True)


def mask_skin(B, worn, inset=.032, reach=.16, feet=0, legs=0, ankle=None):
    """hide skin that is always under cloth: a vertex group + Mask modifier, render only (CastRig.audit needs the full body in the viewport).
    A skin point is hidden when one garment surrounds it, it lies well inside that garment's own openings (ob["openings"]) and all its neighbours are covered too. Neck, head, hands and feet stay"""
    M = B.obj; name = "Under clothes"; V = B.V; tri = np.array(B.T); N = np.zeros_like(V); p = V[tri]; n = np.cross(p[:, 1] - p[:, 0], p[:, 2] - p[:, 0])
    for k in range(3): np.add.at(N, tri[:, k], n)
    N /= np.maximum(np.linalg.norm(N, axis=1, keepdims=True), 1e-12); cov, safe = np.zeros(len(V), bool), np.zeros(len(V), bool); limb = B.wsum(['clavicle', 'upperarm', 'spine', 'pelvis', 'thigh']) > .5; dist = np.zeros(len(V))
    for o in worn:
        if not o.get("openings"): continue
        t = BVHTree.FromPolygons([x.co for x in o.data.vertices], [tuple(f.vertices) for f in o.data.polygons]); O = np.array(json.loads(o["openings"])); kd = KDTree(len(O)); [kd.insert(q, i) for i, q in enumerate(O)]; kd.balance()
        for i, q in enumerate(V):
            u = Vector(N[i]); a = u.orthogonal().normalized(); b = u.cross(a); q = Vector(q) - u * .001; h = sum(t.ray_cast(q, d, reach)[0] is not None for d in [u] + [u * .5 + (a * math.cos(x) + b * math.sin(x)) * .866 for x in np.arange(8) * math.pi / 4])
            d = kd.find(q)[2]          # armpits and shoulder creases fool the rays (skin faces skin), so deep inside the garment two hits are enough
            if h >= 5 or (h >= 2 and limb[i] and d > .045): cov[i] = True; safe[i] |= d > inset; dist[i] = max(dist[i], d)
    if any(o.get('collar') or o.get('round') for o in worn):               # a rounded shoulder cuts the square corner of the body: that corner gives way
        s_ = np.array(B.bone('upperarm_l')) + [.022, 0, .025]; k = np.linalg.norm(np.stack([np.abs(V[:, 0]), V[:, 1], V[:, 2]], 1) - s_, axis=1) < .055; cov |= k; dist[k] = np.maximum(dist[k], .09)
    stay = (B.wsum(["neck", "head"]) > .35) | (B.wsum(["hand", "index", "middle", "ring", "pinky", "thumb"]) > .5) | (B.wsum(["foot", "ball"]) > .5); cov &= ~stay; ok = cov & safe; edge = np.zeros(len(V), bool)
    for f in M.data.polygons:
        q = list(f.vertices)
        if not cov[q].all(): edge[q] = True
    hide = ok & ~edge; nb = [set() for _ in V]
    for e in M.data.edges: i, j = e.vertices; nb[i].add(j); nb[j].add(i)
    far = ok | (B.wsum(["clavicle", "upperarm", "spine", "pelvis", "thigh"]) > .6) & ~stay
    for _ in range(4): hide |= far & np.array([len(q) > 0 and sum(hide[k] for k in q) >= .55 * len(q) and not any(stay[k] for k in q) for q in nb])      # stray points enclosed by hidden skin
    tight = np.zeros(len(V))
    if any(o.get('round') for o in worn):                # tight shirt: every skin face that lies completely below the neckline, above the hem and inside the sleeves goes, whatever the rays say
        und = np.zeros(len(V), bool)
        for o in worn:
            if not o.get('tight'): continue
            T_ = json.loads(o['tight']); nk = np.array(T_['neck']); p_ = V * [1, 1, 1]; k_ = ((V[:, None, :2] - nk[None, :, :2]) ** 2).sum(-1).argmin(1); below = V[:, 2] < nk[k_, 2] - .010; a_ = [np.array(q) for q in T_['arm']]; q_ = np.stack([np.abs(V[:, 0]), V[:, 1], V[:, 2]], 1); ax_ = (a_[1] - a_[0]) / np.linalg.norm(a_[1] - a_[0]); s_ = (q_ - a_[0]) @ ax_; armv = B.wsum(['upperarm', 'lowerarm', 'hand', 'index', 'middle', 'ring', 'pinky', 'thumb']) > .5; out_ = np.linalg.norm(q_[:, :2] - nk[k_, :2] * [np.sign(1), 1], axis=1); und |= np.where(armv, s_ < T_['cuff'] - .010, (V[:, 2] > T_['hem'] + .010) & (below | (np.abs(V[:, 0]) > np.abs(nk[:, 0]).max() + .008))) & ~stay
            tight = np.maximum(tight, und * np.where(armv, np.clip((T_['cuff'] - .008 - s_) / .032, 0, 1), .85))
        bad_ = np.zeros(len(V), bool)
        for f in M.data.polygons:
            q = list(f.vertices)
            if not und[q].all(): bad_[q] = True
        print('tight cover adds', int((und & ~bad_ & ~hide).sum())); hide |= und & ~bad_
        z_ = B.bone('upperarm_l')[2]; hide |= any(o.get('round') == 1 for o in worn) & und & (V[:, 2] > z_ + .035) & (np.abs(V[:, 0]) > np.abs(nk[:, 0]).max() + .050)      # the top of the shoulder is one big face from the neck to the arm: all of it lies under the shirt
    if feet: hide |= (V[:, 2] < feet) & (B.wsum(['foot', 'ball', 'calf']) > .5)       # inside shoe and sock
    if legs: hide |= (V[:, 2] < legs) & (B.wsum(['thigh', 'calf', 'foot', 'ball'] + ['pelvis', 'spine_01'] * any(o.get('round') for o in worn)) > .4)        # long trousers over a sock: no leg skin is ever seen
    for o in worn:                                       # skin that shows only in some poses (armpit fold): named points of the left side, both sides go
        for x, y, z in json.loads(o.get('hide_points', '[]')):
            for sg in (1, -1): hide[np.linalg.norm(V - [x * sg, y, z], axis=1).argmin()] = True
    used = np.zeros(len(V), bool); used[tri.ravel()] = True; hide &= used; g_ = M.vertex_groups.get(name); m = M.modifiers.get("Hide skin under clothes")
    if g_: M.vertex_groups.remove(g_)
    if m: M.modifiers.remove(m)
    # covered points that cannot be hidden, because their large face also reaches a visible opening, are tucked inwards instead (render only)
    tn = "Tuck under clothes"; g2, m2 = M.vertex_groups.get(tn), M.modifiers.get(tn)
    if g2: M.vertex_groups.remove(g2)
    if m2: M.modifiers.remove(m2)
    neckw = B.wsum(['neck', 'head']) > .2; low = np.zeros(len(V))
    for o in worn:                                       # the throat gives way inside a standing collar
        if o.get('collar'): T_ = np.array(json.loads(o['collar'])); near = T_[((V[:, None, :2] - T_[None, :, :2]) ** 2).sum(-1).argmin(1)]; low = np.maximum(low, neckw * ss((near[:, 2] - .006 - V[:, 2]) / .014) * (V[:, 2] < near[:, 2]))
    g2 = M.vertex_groups.new(name=tn); tuck = np.where(cov & limb & ~hide & used, ss((dist - .045) / .025), 0); tuck = np.maximum(tuck, low * .75 * ~hide); tuck = np.maximum(tuck, tight * ~hide * used)
    if any(o.get('round') == 2 for o in worn):           # beside the neckline the neck keeps its shape, or a hollow opens behind the collar
        nk2 = np.array([p_ for o in worn if o.get('tight') for p_ in json.loads(o['tight'])['neck']]); tuck = tuck * np.where(limb | neckw, ss((np.linalg.norm(V[:, None] - nk2[None], axis=2).min(1) - .008) / .035), 1)
    for o in worn:                                       # single skin points that need a set tuck: (x, y, z, amount)
        for x, y, z, k_ in json.loads(o.get('tuck_points', '[]')): tuck[np.linalg.norm(V - [x, y, z], axis=1).argmin()] = k_
    for i in np.flatnonzero(tuck > .01): g2.add([int(i)], float(tuck[i]), "REPLACE")
    m2 = M.modifiers.new(tn, "DISPLACE"); m2.vertex_group = tn; m2.direction = "NORMAL"; m2.mid_level = 0; m2.strength = -.022; m2.show_viewport = False; m2.show_render = True; print("tucked", int((tuck > .01).sum()))
    an = "Ankle in shoe"; g3, m3 = M.vertex_groups.get(an), M.modifiers.get(an)
    if g3: M.vertex_groups.remove(g3)
    if m3: M.modifiers.remove(m3)
    if ankle:                                            # a low shoe is slimmer than the foot: the ankle points at the rim are drawn in (render only) instead of being cut away
        g3 = M.vertex_groups.new(name=an); mx = max(ankle.values())
        for i, d_ in ankle.items():
            for j in (i, int(np.linalg.norm(V - V[i] * [-1, 1, 1], axis=1).argmin())): hide[j] = False; g2.remove([j]); g3.add([j], d_ / mx, "REPLACE")
        m3 = M.modifiers.new(an, "DISPLACE"); m3.vertex_group = an; m3.direction = "NORMAL"; m3.mid_level = 0; m3.strength = -mx / 1000; m3.show_viewport = False; m3.show_render = True
    g_ = M.vertex_groups.new(name=name); g_.add([int(i) for i in np.flatnonzero(hide)], 1, "REPLACE"); m = M.modifiers.new("Hide skin under clothes", "MASK"); m.vertex_group = name; m.invert_vertex_group = True; m.show_viewport = False; m.show_render = True
    print("skin hidden under clothes:", int(hide.sum()), "of", len(V)); return hide


def arm_lift(ob, B, lift=.013):
    """the vest rides up a little when an arm goes up: one shape key per side, driven by the distance elbow - pelvis (no Python in the driver). Purely vertical, so it cannot add width"""
    ob.shape_key_add(name="Basis", from_mix=False); V = np.array([v.co for v in ob.data.vertices]); a = np.array(B.bone("upperarm_l")); e = np.array(B.bone("lowerarm_l")); pel = np.array(B.bone("pelvis")); L = np.linalg.norm(e - a); dist = lambda el: float(np.linalg.norm(a + L * np.array([math.sin(el), 0, -math.cos(el)]) - pel)); d0, d1 = dist(math.radians(55)), dist(math.radians(165))
    for s, k in (("l", 1), ("r", -1)):
        key = ob.shape_key_add(name="Arm up " + s, from_mix=False); X = V.copy(); X[:, 2] += lift * ss((V[:, 0] * k + .05) / .15) * (1 - .45 * ss((V[:, 2] - (a[2] - .10)) / .12)); key.data.foreach_set("co", X.astype(np.float32).ravel()); fc = key.driver_add("value"); dr = fc.driver; dr.type = "AVERAGE"; v = dr.variables.new(); v.type = "LOC_DIFF"
        for t, b in zip(v.targets, ("lowerarm_" + s, "pelvis")): t.id = B.arm; t.bone_target = b; t.transform_space = "WORLD_SPACE"
        for m in list(fc.modifiers): fc.modifiers.remove(m)
        fc.keyframe_points.add(2); fc.keyframe_points[0].co = (d0, 0); fc.keyframe_points[1].co = (d1, 1); fc.extrapolation = "CONSTANT"
        for q in fc.keyframe_points: q.interpolation = "LINEAR"
        fc.update()


def raised_shoulders(ob, B, nv, F, R, elevs=(66, 92, 130, 170), start=40, reach=(.060, .115), scale_free=False, cuff=0, most=.045, soft=0):
    """a set-in sleeve pinches at its seam when the arm goes up. For a few arm heights the posed shoulder cloth is faired (smooth surface between chest and upper arm), taken back through the skinning
    and stored as a shape key, driven by the distance elbow - pelvis (no Python in the driver), one set per side.
    scale_free: that distance is divided by hip - pelvis, so the armature may be scaled. cuff: gap kept between a short sleeve's opening and the arm. soft: rounds the hollow between shoulder and raised arm. most: longest correction"""
    arm = B.arm; pb = arm.pose.bones; me = ob.data; V = np.array([v.co for v in me.vertices]); X0 = V[:nv]; E = edges_of(F); E = E[E[:, 0] != E[:, 1]]; a, e, pel = (np.array(B.bone(n)) for n in ("upperarm_l", "lowerarm_l", "pelvis")); Rm = R[:, 1] > .5; d = seam_distance(X0, F, Rm); p = X0 * np.where(X0[:, :1] > 0, [1., 1, 1], [-1., 1, 1]); ax = (e - a) / np.linalg.norm(e - a); r = p - a; r = r - np.outer(r @ ax, ax); up = np.array([.8, 0, .6]); up -= ax * (up @ ax); up /= np.linalg.norm(up); t = (r @ up) / np.maximum(np.linalg.norm(r, axis=1), 1e-6)
    k = ss((t + .45) / .75); free = (d > -reach[0] * k) & (d < reach[1] * k) & (k > .12); free &= p[:, 2] < B.bone("neck_01")[2] + .012; free &= (p - a) @ ax < (json.loads(ob['tight'])['cuff'] - .011 if ob.get('tight') else 9); w = 1 / np.maximum(np.linalg.norm(X0[E[:, 0]] - X0[E[:, 1]], axis=1), .0015); sw = np.zeros(nv); np.add.at(sw, E[:, 0], w); np.add.at(sw, E[:, 1], w)
    cz = np.zeros(nv); s_ = (p - a) @ ax
    if cuff: c0 = json.loads(ob['tight'])['cuff']; cz = ss((s_ - (c0 - .050)) / .030) * Rm; sk = B.obj; aT = np.array(B.T); aT = aT[B.wsum(['upperarm', 'lowerarm'])[aT].mean(1) > .5]
    fr2 = free | (cz > .01)
    def close(T, k):                                     # the cuff opening follows the arm when it goes up
        if not cuff or k <= 0: return T
        sv = sk.evaluated_get(bpy.context.evaluated_depsgraph_get()).data; Q = np.array([v.co for v in sv.vertices]); tr = BVHTree.FromPolygons(Q.tolist(), aT.tolist()); mv = np.zeros_like(T)
        for i in np.flatnonzero(cz > .01):
            h, n_, _, d_ = tr.find_nearest(Vector(T[i]), .08)
            if h is None: continue
            u_ = np.array(T[i]) - np.array(h); sg = 1 if u_ @ np.array(n_) >= 0 else -1; g_ = d_ * sg; u_ = u_ / max(d_, 1e-6) * sg if d_ > .002 else np.array(n_)
            mv[i] = u_ * (max(cuff - g_, 0) - k * max(g_ - cuff, 0)) * cz[i]
        for _ in range(10): a_ = np.zeros_like(mv); m_ = np.zeros(nv); np.add.at(a_, E[:, 0], mv[E[:, 1]]); np.add.at(a_, E[:, 1], mv[E[:, 0]]); np.add.at(m_, E.ravel(), 1); mv = .5 * mv + .5 * a_ / np.maximum(m_, 1)[:, None]
        return T + mv
    def Lp(x): y = np.zeros_like(x); np.add.at(y, E[:, 0], x[E[:, 1]] * w[:, None]); np.add.at(y, E[:, 1], x[E[:, 0]] * w[:, None]); return y / sw[:, None] - x
    def Lt(x): q = x / sw[:, None]; y = np.zeros_like(x); np.add.at(y, E[:, 0], q[E[:, 1]] * w[:, None]); np.add.at(y, E[:, 1], q[E[:, 0]] * w[:, None]); return y - x
    def fair(x):                                         # least squares |L x|^2 with everything outside the shoulder held
        f = free[:, None]; A = lambda q: Lt(Lp(q)) * f; x = x.copy(); r_ = -A(x); q = r_.copy(); g0 = (r_ ** 2).sum(0)
        for _ in range(900): Aq = A(q); al = g0 / np.maximum((q * Aq).sum(0), 1e-30); x += al * q; r_ -= al * Aq; g1 = (r_ ** 2).sum(0); q = r_ + q * (g1 / np.maximum(g0, 1e-30)); g0 = g1
        return x
    gi = {g_.index: g_.name for g_ in ob.vertex_groups}; bn = [b.name for b in arm.data.bones]; W = np.zeros((nv, len(bn)))
    for i in range(nv):
        for q in me.vertices[i].groups:
            if gi[q.group] in bn: W[i, bn.index(gi[q.group])] = q.weight
    keep = [(b, b.matrix_basis.copy(), b.rotation_mode) for b in pb]; pp = arm.data.pose_position; arm.data.pose_position = "POSE"; vl = bpy.context.view_layer; kd = KDTree(nv); [kd.insert(q, i) for i, q in enumerate(X0)]; kd.balance(); near = [kd.find_n(q, 4) for q in V[nv:]]; ni = np.array([[x[1] for x in h] for h in near]); nd = np.array([[1 / max(x[2], 1e-5) ** 2 for x in h] for h in near]); nd /= nd.sum(1, keepdims=True)
    def pose(el):
        for b in pb: b.rotation_mode = "QUATERNION"; b.location = (0, 0, 0); b.rotation_quaternion = (1, 0, 0, 0); b.scale = (1, 1, 1)
        vl.update(); an, cl = math.radians(el), math.radians(max(0, el - 60) * .28)
        for s, sg in (("l", 1), ("r", -1)):
            b = pb["clavicle_" + s]; b.matrix = Matrix.Translation(b.head) @ Matrix.Rotation(-cl * sg, 4, "Y") @ Matrix.Translation(-b.head) @ b.matrix; vl.update()
            for n_ in ("upperarm_", "lowerarm_"): b = pb[n_ + s]; q = (b.tail - b.head).rotation_difference(Vector((math.sin(an) * sg, 0, -math.cos(an)))); b.matrix = Matrix.Translation(b.head) @ q.to_matrix().to_4x4() @ Matrix.Translation(-b.head) @ b.matrix; vl.update()
        return float((pb["lowerarm_l"].head - pb["pelvis"].head).length / ((pb["thigh_l"].head - pb["pelvis"].head).length if scale_free else 1))
    def ev(): o = ob.evaluated_get(bpy.context.evaluated_depsgraph_get()); m = o.data; q = np.empty(len(m.vertices) * 3, np.float32); m.vertices.foreach_get("co", q); return q.reshape(-1, 3).astype(float)[:nv]
    ob.shape_key_add(name="Basis", from_mix=False); d0 = pose(start); D_, dist = [], []
    for el in elevs:
        dist.append(pose(el)); tmp = ob.shape_key_add(name="tmp", from_mix=False); tmp.value = 1; dl = np.zeros_like(X0); M = np.stack([np.array(pb[b].matrix @ arm.data.bones[b].matrix_local.inverted())[:3, :3] for b in bn]); M = np.einsum("ij,jkl->ikl", W, M); Mi = np.linalg.solve(np.einsum("nji,njk->nik", M, M) + np.eye(3) * .02, np.swapaxes(M, 1, 2)); vl.update(); Y = ev(); T = fair(Y); sf = soft * float(np.interp(el, [92, 130, 170], [0, .7, 1]))
        if sf > 0: T = T + sf * (smooth(T, E, 420, .5, free * 1.0) - T)      # the corner between shoulder and raised arm becomes a round hollow
        T = close(T, float(np.interp(el, [66, 92, 130], [.4, .8, 1])))
        for _ in range(6): cur = ev(); dl += np.einsum("nij,nj->ni", Mi, (T - cur)) * fr2[:, None]; ln = np.linalg.norm(dl, axis=1, keepdims=True); dl *= np.minimum(1, most / np.maximum(ln, 1e-9)); full = np.vstack([dl, (dl[ni] * nd[..., None]).sum(1)]) if len(ni) else dl; tmp.data.foreach_set("co", (V + full).astype(np.float32).ravel()); me.update(); vl.update()
        print("RAISED", el, "moved max mm %.1f, left %.1f" % (np.linalg.norm(T - Y, axis=1).max() * 1000, np.percentile(np.linalg.norm(T - ev(), axis=1)[free], 98) * 1000)); D_.append(full); ob.shape_key_remove(tmp)
    for s, sg in (("l", 1), ("r", -1)):
        for i, el in enumerate(elevs):
            key = ob.shape_key_add(name="Arm %d %s" % (el, s), from_mix=False); key.data.foreach_set("co", (V + D_[i] * (V[:, :1] * sg > 0)).astype(np.float32).ravel()); fc = key.driver_add("value"); dr = fc.driver; dr.type = "SCRIPTED" if scale_free else "AVERAGE"
            for vn, b0 in (("a", "lowerarm_" + s), ("b", "thigh_" + s))[:1 + scale_free]:
                v = dr.variables.new(); v.name = vn; v.type = "LOC_DIFF"
                for t_, b in zip(v.targets, (b0, "pelvis")): t_.id = arm; t_.bone_target = b; t_.transform_space = "WORLD_SPACE"
            if scale_free: dr.expression = "a / b"       # simple expression: works without allowing scripts
            for m in list(fc.modifiers): fc.modifiers.remove(m)
            pts = [((dist[i - 1] if i else d0), 0), (dist[i], 1)] + ([(dist[i + 1], 0)] if i + 1 < len(elevs) else []); fc.keyframe_points.add(len(pts))
            for q, c in zip(fc.keyframe_points, pts): q.co = c; q.interpolation = "LINEAR"
            fc.extrapolation = "CONSTANT"; fc.update()
    for b, m, md in keep: b.rotation_mode = md; b.matrix_basis = m
    arm.data.pose_position = pp; vl.update()


def portable_images():
    """packed images keep a short relative name instead of a path on this computer"""
    for i in bpy.data.images:
        if i.packed_file: i.filepath_raw = "//textures/" + os.path.basename(i.filepath)


# ------------------------------------------------------------------ colour panels and trims placed on the master pattern
class Cut:
    """splits the shell along panel seams so that colour panels end on real edges. fields: functions of master points -> signed distance (NaN = seam does not reach here)"""
    def __init__(self, Vm, F, fields, snap=.0009):
        self.n0 = len(Vm); self.pairs = []; self.src = [(i, [(k, 1.0)]) for i in range(len(F)) for k in ()]; P = [np.asarray(p, float) for p in Vm]
        polys = [([int(v) for v in f], fi, [np.eye(4)[k] for k in range(4)]) for fi, f in enumerate(F)]      # vertices, source face, corner blend (for per-corner data)
        for fn in fields:
            X = np.array(P); f = fn(X); f = np.where(np.abs(f) < snap, 0, f); f = list(f); new = {}; out = []
            for vs, fi, cb in polys:
                g_ = [f[v] for v in vs]
                if any(x != x for x in g_) or not (min(g_) < 0 < max(g_)): out.append((vs, fi, cb)); continue
                Q, C, Z = [], [], []; n = len(vs)
                for k in range(n):
                    a, b = vs[k], vs[(k + 1) % n]; Q.append(a); C.append(cb[k])
                    if f[a] == 0: Z.append(len(Q) - 1)
                    if f[a] * f[b] < 0:
                        key = (min(a, b), max(a, b)); t = f[key[0]] / (f[key[0]] - f[key[1]])
                        if key not in new: new[key] = len(P); P.append(P[key[0]] * (1 - t) + P[key[1]] * t); f.append(0.0); self.pairs.append((key[0], key[1], t))
                        tt = t if a == key[0] else 1 - t; Q.append(new[key]); C.append(cb[k] * (1 - tt) + cb[(k + 1) % n] * tt); Z.append(len(Q) - 1)
                if len(Z) != 2 or (Z[1] - Z[0]) in (1, len(Q) - 1): out.append((Q, fi, C)); continue
                i, j = Z; out.append((Q[i:j + 1], fi, C[i:j + 1])); out.append((Q[j:] + Q[:i + 1], fi, C[j:] + C[:i + 1]))
            polys = out
        FF, SF, CB = [], [], []
        for vs, fi, cb in polys:
            while len(vs) > 4: FF.append(vs[:4]); SF.append(fi); CB.append(cb[:4]); vs = [vs[0]] + vs[3:]; cb = [cb[0]] + cb[3:]
            if len(vs) == 3: vs = vs + [vs[2]]; cb = cb + [cb[2]]
            FF.append(vs); SF.append(fi); CB.append(cb)
        self.F, self.sf, self.cb = np.array(FF), np.array(SF), np.array(CB)
    def verts(self, X):
        X = list(np.asarray(X, float))
        for a, b, t in self.pairs: X.append(X[a] * (1 - t) + X[b] * t)
        return np.array(X)
    def corners(self, U): return np.einsum("fkc,fcd->fkd", self.cb, np.asarray(U, float)[self.sf])


def poly_field(poly, closed=True):
    """signed distance to a polygon (inside > 0) or, open, to a line (left of its direction > 0)"""
    A = np.asarray(poly, float); B = np.roll(A, -1, 0) if closed else A[1:]; A = A if closed else A[:-1]
    def f(p):
        p = np.asarray(p, float); d = np.full(len(p), 1e9); s = np.ones(len(p)); ins = np.zeros(len(p), bool)
        for a, b in zip(A, B):
            e = b - a; t = np.clip(((p - a) @ e) / (e @ e), 0, 1); q = p - a - np.outer(t, e); r = np.hypot(*q.T); cr = e[0] * (p[:, 1] - a[1]) - e[1] * (p[:, 0] - a[0]); s = np.where(r < d - 1e-9, np.sign(cr), s); d = np.minimum(d, r)
            if closed: up = (a[1] <= p[:, 1]) & (b[1] > p[:, 1]) & (cr > 0); dn = (a[1] > p[:, 1]) & (b[1] <= p[:, 1]) & (cr < 0); ins ^= up | dn
        return np.where(ins, d, -d) if closed else d * s
    return f


def curve(pts, step=.004, it=30):
    """smooth, evenly sampled polyline through control points (ends fixed)"""
    p = np.asarray(pts, float); s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(p, axis=0), axis=1))]; n = max(int(s[-1] / step), 6); t = np.linspace(0, s[-1], n + 1); q = np.stack([np.interp(t, s, p[:, k]) for k in range(p.shape[1])], 1)
    for _ in range(it): q[1:-1] = (q[:-2] + 2 * q[1:-1] + q[2:]) / 4
    return q


class Pins:
    """trims are pinned to the master cloth (face + barycentric) and read back on the sized cloth, so they follow every size"""
    def __init__(self, D, Vm, R, axis, ma):
        self.D = D; self.t = np.vstack([D.F[0][:, [0, 1, 2]], D.F[0][:, [0, 2, 3]]]); self.t = self.t[(self.t[:, 0] != self.t[:, 1]) & (self.t[:, 1] != self.t[:, 2]) & (self.t[:, 0] != self.t[:, 2])]; self.Vm = Vm; arm = R[self.t][:, :, 1].mean(1) > .5; mk = lambda m: (BVHTree.FromPolygons(Vm.tolist(), self.t[m].tolist()), np.flatnonzero(m)); self.trunk, self.arm_ = mk(~arm), mk(arm); self.axis = axis; self.ma = ma
    def _hit(self, bv, o, d):
        loc, _, i, _ = bv[0].ray_cast(Vector(o), Vector(d).normalized())
        self.miss.append(loc is None)
        if loc is None: loc, _, i, _ = bv[0].find_nearest(Vector(o) + Vector(d) * .1)
        q = self.t[bv[1][i]]; a, b, c = self.Vm[q]; l = np.array(loc); v0, v1, v2 = b - a, c - a, l - a; d00, d01, d11, d20, d21 = v0 @ v0, v0 @ v1, v1 @ v1, v2 @ v0, v2 @ v1; de = d00 * d11 - d01 * d01; v = (d11 * d20 - d01 * d21) / de; w = (d00 * d21 - d01 * d20) / de; k = np.array([1 - v - w, v, w]); n = k @ self.D.N[q]; self.miss[-1] |= bool(n @ np.asarray(d) * (-1 if bv is self.arm_ or self.inside else 1) > 0); return k @ self.D.V[q], n / np.linalg.norm(n), l
    def many(self, bv, O, D_, inside=False): self.miss = []; self.inside = inside; r = [self._hit(bv, o, d) for o, d in zip(O, D_)]; r = [x for x, m in zip(r, self.miss) if not m] or r; self.master = np.array([x[2] for x in r]); return np.array([x[0] for x in r]), np.array([x[1] for x in r])
    def snap(self, p):
        """back onto the sized cloth: nearest point and smooth normal"""
        if not hasattr(self, "sv"): self.sv = BVHTree.FromPolygons(self.D.V.tolist(), self.t.tolist())
        X, N = [], []
        for q in p:
            loc, _, i, _ = self.sv.find_nearest(Vector(q)); t = self.t[i]; w = 1 / np.maximum(np.linalg.norm(self.D.V[t] - np.array(loc), axis=1), 1e-5); n = w @ self.D.N[t]; X.append(loc); N.append(n / np.linalg.norm(n))
        return np.array(X), np.array(N)
    def fair(self, p, n, it=6):
        """take the small zigzags out of a line that crosses folds, without leaving the cloth"""
        p = p.copy()
        for _ in range(it):
            for _ in range(4): p[1:-1] = (p[:-2] + 2 * p[1:-1] + p[2:]) / 4
            p, n = self.snap(p)
        return p, n
    def belly(self, xz, end):
        """a line drawn in the front view that turns towards the side: faired in (angle, height), where it is not foreshortened"""
        self.front(curve(xz, .006, 4)); m = self.master; tz = np.array([(math.atan2(q[0], self.axis(q[2]) - q[1]) * .16, q[2]) for q in m] + [(end[0] * .16, end[1])]); tz = curve(tz, .005, 60); return self.ring([(a / .16, z) for a, z in tz])
    def front(self, xz): return self.many(self.trunk, [(x, -1, z) for x, z in xz], [(0, 1, 0)] * len(xz))
    def back(self, xz): return self.many(self.trunk, [(x, 1, z) for x, z in xz], [(0, -1, 0)] * len(xz))
    def ring(self, tz, sg=1): return self.many(self.trunk, [(0, self.axis(z), z) for _, z in tz], [(sg * math.sin(t), -math.cos(t), 0) for t, _ in tz], True)      # theta 0 = front, pi = back
    def sleeve(self, st, sg=1):
        """(s along arm 0..1, angle: 0 outer/top, + towards the back)"""
        A = np.array(self.ma["arm"]); l1, l2 = np.linalg.norm(A[1] - A[0]), np.linalg.norm(A[2] - A[1]); O, D_ = [], []
        for s, th in st:
            d = s * (l1 + l2); k = 0 if d < l1 else 1; x = (A[k + 1] - A[k]) / (l1, l2)[k]; o = A[k] + x * (d - (0, l1)[k]); u = np.array([.8, 0, .6]); u -= x * (u @ x); u /= np.linalg.norm(u); w = np.cross(x, u); w *= np.sign(w[1]); r = u * math.cos(th) + w * math.sin(th); m = np.array([sg, 1, 1]); O.append(o * m); D_.append(r * m)
        return self.many(self.arm_, O, D_)


def shell(G, T, Vm, V, R, tex, ma, W=None, uvs=(1, 1)):
    """finished cloth shell ready for its trims: cut into colour panels where the pattern asks for it"""
    F, UV, M = T.F, np.asarray(T.UV), T.M
    if "cut" in G:
        C = Cut(Vm, F, G["cut"](Vm)); Vm, V, R = C.verts(Vm), C.verts(V), C.verts(R); W = C.verts(W) if W is not None else None; F, UV, tex = C.F, C.corners(UV), C.corners(tex); M = G["panels"](Vm[F].mean(1), R[F][:, :, 1].mean(1) > .02)
    D = Dense(V, F, UV * np.asarray(uvs), M, tex); D.pins = Pins(D, Vm, R, lambda z: float(np.interp(z, *zip(*ma["cy"]))), ma); return D, V, R, W


def skin_weights(V, W, idx, B, bones):
    """parts that sit on the skin itself (sock) take the smoothed weights of the skin under them"""
    kd = KDTree(len(B.V)); [kd.insert(q, i) for i, q in enumerate(B.V)]; kd.balance(); ix = {b: i for i, b in enumerate(bones)}
    for i in idx:
        W[i] = 0
        for _, j, d in kd.find_n(V[i], 6):
            for b, x in B.W[j].items():
                if b in ix: W[i, ix[b]] += x / max(d, .004) ** 2
        W[i] /= W[i].sum()
    return W


def mask_under(ob, over, margin=.045):
    """render only: drop the part of a garment that is always under the hem of another (trouser waist under a top)"""
    zh = min(v.co.z for v in over.data.vertices) + margin; name = "Under " + over.name.split("_")[-1]; vg = ob.vertex_groups.new(name=name); vg.add([v.index for v in ob.data.vertices if v.co.z > zh], 1, "REPLACE"); m = ob.modifiers.new("Hide " + name.lower(), "MASK"); m.vertex_group = name; m.invert_vertex_group = True; m.show_viewport = False; m.show_render = True
