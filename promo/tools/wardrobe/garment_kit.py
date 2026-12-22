"""Sewn-pattern garment kit: every garment has its own clean grid (panels/rings), never copied body faces.

Torso garments ray-cast a clean column/row grid onto an inflated convex hull of the torso (cloth bridges
hollows and hangs), sleeves grow out of the armhole loop, pants split at a crotch bridge, shoes are lofted
from the foot outline. Hems/necklines/armholes are named vertex paths that get real folded bands.
All work is in armature REST space, built on x>=0 and mirrored.
"""
import bpy, math, json, os
import numpy as np
from mathutils import Vector
from mathutils.bvhtree import BVHTree
from mathutils.geometry import convex_hull_2d
import bmesh

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = HERE
while not os.path.isdir(os.path.join(REPO, "promo", "models")): REPO = os.path.dirname(REPO)      # works from any depth in the repository


def interp(x, table):
    t = np.array(table, float); return np.array([np.interp(x, t[:, 0], t[:, k]) for k in range(1, t.shape[1])])


def inside(bvh, p):
    votes = 0
    for d in ((.31, .23, .92), (-.52, .33, .79), (.11, -.83, .55)):
        q, c, d = Vector(p), 0, Vector(d).normalized()
        while True:
            h = bvh.ray_cast(q, d)
            if h[0] is None: break
            c += 1; q = h[0] + d * 1e-5
        votes += c % 2
    return votes >= 2


class Body:
    def __init__(self, arm, body):
        self.arm, self.obj = arm, body
        self.V = np.array([v.co for v in body.data.vertices])
        self.names = {g.index: g.name for g in body.vertex_groups}
        bones = set(arm.data.bones.keys())
        self.W = [{self.names[g.group]: g.weight for g in v.groups if self.names[g.group] in bones and g.weight > 1e-5} for v in body.data.vertices]
        body.data.calc_loop_triangles()
        self.T = [tuple(t.vertices) for t in body.data.loop_triangles]
        # the shared bodies have mixed winding: orient every triangle outward by ray parity
        b0 = BVHTree.FromPolygons([tuple(v) for v in self.V], self.T); T = []
        for a, b, c in self.T:
            p0, p1, p2 = self.V[[a, b, c]]; n = np.cross(p1 - p0, p2 - p0); l = np.linalg.norm(n); m = (p0 + p1 + p2) / 3
            T.append((a, b, c) if l < 1e-12 or not inside(b0, m + n / l * 2e-5) else (a, c, b))
        self.flipped = sum(x != y for x, y in zip(T, self.T)); self.T = T; print("body tris reoriented", self.flipped, "/", len(T))
        self.bvh = BVHTree.FromPolygons([tuple(v) for v in self.V], self.T)
        self.E = np.array([e.vertices for e in body.data.edges])

    def wsum(self, keys):
        return np.array([sum(w for n, w in d.items() if any(k in n for k in keys)) for d in self.W])

    def bone(self, n): return np.array(self.arm.data.bones[n].head_local)

    def section(self, o, n, mask):
        """points where edges (both ends in mask) cross plane"""
        E = self.E[mask[self.E].all(1)]; da = (self.V[E[:, 0]] - o) @ n; db = (self.V[E[:, 1]] - o) @ n
        k = da * db < 0; t = (da[k] / (da[k] - db[k]))[:, None]
        return self.V[E[k, 0]] * (1 - t) + self.V[E[k, 1]] * t


def hull_bvh(P, d):
    """3D convex hull of P (mirrored), inflated by d"""
    P = np.vstack([P, P * [-1, 1, 1]]); bm = bmesh.new()
    for p in np.unique(P.round(5), axis=0): bm.verts.new(p)
    r = bmesh.ops.convex_hull(bm, input=bm.verts); junk = [g for g in r["geom_interior"] + r["geom_unused"] if isinstance(g, bmesh.types.BMVert)]
    bmesh.ops.delete(bm, geom=list(set(junk)), context="VERTS"); bmesh.ops.recalc_face_normals(bm, faces=bm.faces); bm.normal_update()
    pts, tri = [], []                       # Minkowski-style: hull of verts pushed along every adjacent face normal
    for v in bm.verts:
        for f in v.link_faces: pts.append(v.co + f.normal * d)
    bm.free(); bm = bmesh.new()
    for p in pts: bm.verts.new(p)
    r = bmesh.ops.convex_hull(bm, input=bm.verts); bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    b = BVHTree.FromBMesh(bm); bm.free(); return b


class Cloth:
    """half-built mesh (x>=0) with uv, face material index and named paths"""
    def __init__(self): self.V, self.UV, self.F, self.M, self.P = [], [], [], [], {}; self.alt, self.back, self.period = {}, set(), 0; self.reg = {}
    def v(self, co, uv): self.V.append(np.array(co, float)); self.UV.append(tuple(uv)); return len(self.V) - 1
    def f(self, idx, m=0):
        q = [i for k, i in enumerate(idx) if i != idx[k - 1]]
        if len(set(q)) >= 3: self.F.append(tuple(q)); self.M.append(m)
    def strip(self, a, b, m=0, closed=False):
        n = len(a)
        for i in range(n if closed else n - 1): j = (i + 1) % n; self.f((a[i], a[j], b[j], b[i]), m)

    def mirror(self):
        n = len(self.V); V = np.array(self.V); mp = {}
        for i in range(n):
            if abs(V[i, 0]) < 1e-5: self.V[i][0] = 0; mp[i] = i
            else: mp[i] = self.v(V[i] * [-1, 1, 1], (-self.UV[i][0], self.UV[i][1]))
        self.alt.update({mp[k]: (-u, v) for k, (u, v) in list(self.alt.items())}); self.back |= {mp[k] for k in self.back}
        for f, m in list(zip(self.F, self.M)): self.f(tuple(mp[i] for i in reversed(f)), m)
        for k, (p, closed) in list(self.P.items()):
            q = [mp[i] for i in p]
            if p == q: continue
            if p[0] == q[0] and p[-1] == q[-1]: self.P[k] = (p + q[-2:0:-1], True)
            elif p[0] == q[0]: self.P[k] = (q[:0:-1] + p, closed)
            elif p[-1] == q[-1]: self.P[k] = (p + q[-2::-1], closed)
            else: self.P[k] = (p, closed); self.P[k + "_r"] = (q, closed)
        self.V = np.array(self.V); self.mp = np.arange(len(self.V))
        for a, b in mp.items(): self.mp[a] = b; self.mp[b] = a

    def orient(self, B):
        """consistent outward winding"""
        bm = bmesh.new(); vs = [bm.verts.new(p) for p in self.V]
        for f, m in zip(self.F, self.M):
            try: bm.faces.new([vs[i] for i in f]).material_index = m
            except ValueError: pass
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces); bm.verts.index_update()
        self.F = [tuple(v.index for v in f.verts) for f in bm.faces]; self.M = [f.material_index for f in bm.faces]; bm.free(); par = list(range(len(self.V)))
        def fd(i):
            while par[i] != i: par[i] = par[par[i]]; i = par[i]
            return i
        for f in self.F:
            for i in f[1:]: par[fd(i)] = fd(f[0])
        sc = {}
        for f in self.F:
            p = self.V[list(f)]; m = p.mean(0); n = np.cross(p[1] - p[0], p[2] - p[0]); q = np.array(B.bvh.find_nearest(Vector(m))[0]); sc[fd(f[0])] = sc.get(fd(f[0]), 0) + n @ (m - q) * (-1 if inside(B.bvh, m) else 1)
        self.F = [f if sc[fd(f[0])] > 0 else f[::-1] for f in self.F]

    def face_uv(self, f):
        """per-corner uv: left/right sides, back panel past the shoulder seam and wrap-around seams get their own values"""
        back = any(i in self.back for i in f); uv = [self.alt.get(i, self.UV[i]) if back else self.UV[i] for i in f]
        if max(f) >= getattr(self, "shell_n", 1e9): return uv
        sg = np.sign(self.V[list(f), 0].mean()) or 1; uv = [(abs(u), v) for u, v in uv]
        if self.period and max(u for u, _ in uv) - min(u for u, _ in uv) > self.period / 2: uv = [(u + self.period if u < self.period / 2 else u, v) for u, v in uv]
        return [(u * sg, v) for u, v in uv]

    def normals(self):
        N = np.zeros_like(self.V)
        for f in self.F:
            p = self.V[list(f)]; n = np.cross(p[2] - p[0], p[-1] - p[1]) if len(f) > 3 else np.cross(p[1] - p[0], p[2] - p[0])
            for i in f: N[i] += n
        return N / np.maximum(np.linalg.norm(N, axis=1), 1e-9)[:, None]

    def relax(self, bvh, clear, smooth=0, lam=.35, iters=40, pin=(), clear_fn=None, closed=True):
        """optional smoothing, then push verts / edge mids / face centres outside blocker by `clear`"""
        nb = [set() for _ in self.V]
        for f in self.F:
            for k, i in enumerate(f): nb[i].add(f[k - 1]); nb[f[k - 1]].add(i)
        bd = {i for p, _ in self.P.values() for i in p} | set(pin)
        for it in range(smooth):
            Q = self.V.copy()
            for i, s in enumerate(nb):
                if i not in bd and s: Q[i] += lam * (self.V[list(s)].mean(0) - self.V[i])
            self.V = Q
        for it in range(iters):
            D = np.zeros_like(self.V); bad = 0
            for f in self.F:
                n = len(f); samples = [((i,), 1) for i in f] + [((f[k - 1], f[k]), 1) for k in range(n)] + [(f, 1)] + [((f[k - 1], f[k], f[(k + 1) % n], f[k]), 1) for k in range(n)]
                for s, _ in samples:
                    p = Vector(self.V[list(s)].mean(0)); loc, no, _, dist = bvh.find_nearest(p); c = clear_fn(p) if clear_fn else clear
                    if dist > max(c, .05): continue
                    nn = sum((h[1] for h in bvh.find_nearest_range(loc, 2e-4)), Vector()); ins = (p - loc).dot(nn) < 0 and (not closed or inside(bvh, p))
                    if not closed and dist > 1e-6 and abs((p - loc).normalized().dot(nn.normalized())) < .7: continue      # beyond an open edge
                    if not ins and dist >= c - 1e-5: continue
                    d = (loc - p) if ins else (p - loc); d = d.normalized() if dist > 1e-6 else nn.normalized(); bad += 1
                    g = np.array(d) * min(dist + c if ins else c - dist, .012)
                    for i in set(s): D[i] = np.where(abs(g) > abs(D[i]), g, D[i])
            if not bad: break
            if len(self.mp) == len(D):
                D[:, 0] = np.where(self.mp == np.arange(len(D)), 0, D[:, 0])
                Dm = D[self.mp] * [-1, 1, 1]; D = np.where(abs(Dm) > abs(D), Dm, D)
            self.V += D * .8
        return it, bad

    def band(self, name, width, h, thk, mat, uvs=1.0, lap=0.0, rnd=True, up=None):
        """fold a real binding over a boundary path: closed tube with outside lip, rounded nose and inside turn-in"""
        path, closed = self.P[name]; N = self.normals(); V = self.V; n = len(path)
        inner = np.zeros((n, 3)); pos = {v: k for k, v in enumerate(path)}
        for f in self.F:
            hit = [i for i in f if i in pos]
            for i in hit: inner[pos[i]] += V[list(f)].mean(0) - V[i]
        rings = []
        for k, i in enumerate(path):
            a = V[path[k - 1]] if closed or k else V[i]; b = V[path[(k + 1) % n]] if closed or k < n - 1 else V[i]
            T = b - a; T /= np.linalg.norm(T); nn = N[i] - T * (N[i] @ T); nn /= np.linalg.norm(nn)
            B = np.cross(T, nn); B *= np.sign(B @ inner[k]) or 1
            p = V[i]; e = h * .8 + lap
            prof = [p + B * width + nn * h, p + B * .1 * width - B * lap + nn * h * 1.25, p - B * e + nn * h * .2, p - B * e - nn * thk * .8, p + B * .1 * width - nn * (thk + h * .4), p + B * width - nn * (thk + h * .2)]
            rings.append([len(self.V) + 6 * k + q for q in range(6)]); rings[-1].append(prof)
        self.V = np.vstack([V] + [np.array(r[6]) for r in rings]); L = 0
        for k, r in enumerate(rings):
            L += 0 if k == 0 else np.linalg.norm(V[path[k]] - V[path[k - 1]]); self.UV += [(L, q * .01) for q in range(6)]
        R = [r[:6] for r in rings]
        for k in range(n if closed else n - 1):
            a, b = R[k], R[(k + 1) % n]
            for q in range(6): self.F.append((a[q], b[q], b[(q + 1) % 6], a[(q + 1) % 6])); self.M.append(mat)
        if not closed: self.F += [tuple(R[0]), tuple(reversed(R[-1]))]; self.M += [mat, mat]

    # ---- pattern i/o ----
    KEYS = ("V", "UV", "F", "M", "P", "alt", "back", "period", "mp", "reg")
    def dump(self): return dict(V=np.asarray(self.V).tolist(), UV=[list(map(float, u)) for u in self.UV], F=[list(map(int, f)) for f in self.F], M=list(map(int, self.M)), P={k: [list(map(int, p)), bool(c)] for k, (p, c) in self.P.items()}, alt={str(k): list(map(float, v)) for k, v in self.alt.items()}, back=[int(b) for b in self.back], period=self.period, mp=[int(i) for i in self.mp], reg=self.regs())
    def regs(self):
        half = self.reg; return [half.get(i, half.get(int(self.mp[i]), 0)) for i in range(len(self.V))]
    @classmethod
    def load(cls, d):
        C = cls(); C.V = np.array(d["V"]); C.UV = [tuple(u) for u in d["UV"]]; C.F = [tuple(f) for f in d["F"]]; C.M = list(d["M"]); C.P = {k: (list(p), c) for k, (p, c) in d["P"].items()}
        C.alt = {int(k): tuple(v) for k, v in d["alt"].items()}; C.back = set(d["back"]); C.period = d["period"]; C.mp = np.array(d["mp"]); C.reg = dict(enumerate(d["reg"])); return C

    def bvh(self): return BVHTree.FromPolygons([tuple(v) for v in self.V], self.F)


    # ---- finishing (real-size parts, always built AFTER sizing) ----
    def at_uv(self, u, v, nf):
        """surface point+normal for a pattern coordinate, searching the first nf (shell) faces"""
        q = np.array([u, v]); best = (1e9, None)
        for f in self.F[:nf]:
            fu = dict(zip(f, self.face_uv(f)))
            if max(x[0] for x in fu.values()) < u - .1 or min(x[0] for x in fu.values()) > u + .1: continue
            for t in ((f[0], f[1], f[2]), (f[0], f[2], f[-1])):
                if len(set(t)) < 3: continue
                a, b, c = (np.array(fu[i]) for i in t); M = np.stack([b - a, c - a], 1); det = np.linalg.det(M)
                if abs(det) < 1e-9: continue
                s, r = np.linalg.solve(M, q - a); w = np.array([1 - s - r, s, r]); e = -w.min()
                if e < best[0]: best = (e, (w, t))
        w, t = best[1]; p = sum(k * self.V[i] for k, i in zip(w, t)); n = np.cross(self.V[t[1]] - self.V[t[0]], self.V[t[2]] - self.V[t[0]]); return p, n / np.linalg.norm(n), best[0]

    def tube(self, pts, nrm, w, h, mat, sink=.003):
        """raised cord following pts"""
        n = len(pts); R = []; V = []
        for k in range(n):
            T = pts[min(k + 1, n - 1)] - pts[max(k - 1, 0)]; T = T / np.linalg.norm(T); s = np.cross(T, nrm[k]); s /= np.linalg.norm(s); p = pts[k]; nn = nrm[k]
            V += [p - s * w / 2 - nn * sink, p - s * w / 2 + nn * h * .6, p - s * w * .2 + nn * h, p + s * w * .2 + nn * h, p + s * w / 2 + nn * h * .6, p + s * w / 2 - nn * sink]; R.append([len(self.V) + 6 * k + q for q in range(6)])
        self.V = np.vstack([self.V, V]); self.UV += [(0, 0)] * len(V)
        for a, b in zip(R, R[1:]):
            for q in range(6): self.F.append((a[q], b[q], b[(q + 1) % 6], a[(q + 1) % 6])); self.M.append(mat)
        self.F += [tuple(R[0]), tuple(reversed(R[-1]))]; self.M += [mat, mat]

    def button(self, p, n, r, h, mat):
        t = np.cross(n, [0, 0, 1]); t /= np.linalg.norm(t); b = np.cross(n, t); k0 = len(self.V); V = []
        for rr, hh in ((r, -.004), (r, h * .6), (r * .72, h)): V += [p + n * hh + rr * (t * math.cos(a) + b * math.sin(a)) for a in np.arange(8) * math.pi / 4]
        self.V = np.vstack([self.V, V]); self.UV += [(0, 0)] * 24
        for l in (0, 8):
            for q in range(8): self.F.append((k0 + l + q, k0 + l + (q + 1) % 8, k0 + l + 8 + (q + 1) % 8, k0 + l + 8 + q)); self.M.append(mat)
        self.F.append(tuple(k0 + 16 + q for q in range(8))); self.M.append(mat)

    def pocket(self, u0, u1, v0, v1, lift, mat, trim, nf, trim_h=.012, n=5):
        """patch pocket: closed slab with bottom corners cut and a folded top edge"""
        for sg in (1, -1):
            idx = {}; k0 = len(self.V); V = []; uv = []
            us = np.linspace(u0, u1, n); vs = np.r_[np.linspace(v0, v1 - trim_h, n), v1]
            for j, v in enumerate(vs):
                for i, u in enumerate(us):
                    vv = v + (.016 if j == 0 and i in (0, n - 1) else 0); uu = u + (.010 * (1 if i == 0 else -1) if j == 0 and i in (0, n - 1) else 0)
                    p, nn, _ = self.at_uv(uu * sg, vv, nf); l = lift + (.0025 if j >= n - 1 else 0); V += [p + nn * l, p - nn * .001]; uv += [(uu * sg, vv)] * 2
            self.V = np.vstack([self.V, V]); self.UV += uv; J = len(vs); I = lambda i, j, b: k0 + 2 * (j * n + i) + b
            for j in range(J - 1):
                for i in range(n - 1): q = (I(i, j, 0), I(i + 1, j, 0), I(i + 1, j + 1, 0), I(i, j + 1, 0)); self.F.append(q if sg > 0 else q[::-1]); self.M.append(trim if j == J - 2 else mat)
            rim = [(i, 0) for i in range(n)] + [(n - 1, j) for j in range(1, J)] + [(i, J - 1) for i in range(n - 2, -1, -1)] + [(0, j) for j in range(J - 2, 0, -1)]
            o3 = [np.array(self.V[I(*a, 0)]) for a in rim]; nn = [np.array(self.V[I(*a, 0)] - self.V[I(*a, 1)]) for a in rim]; nn = [q / np.linalg.norm(q) for q in nn]; self.tube(o3 + o3[:1], nn + nn[:1], .005, .0025, trim)
            for a, b in zip(rim, rim[1:] + rim[:1]): q = (I(*a, 1), I(*b, 1), I(*b, 0), I(*a, 0)); self.F.append(q if sg > 0 else q[::-1]); self.M.append(trim)

    def finish(self, spec, B=None):
        nf, N = len(self.F), self.normals(); self.shell_n = len(self.V); V0 = self.V.copy()
        for pk in spec.get("pockets", []): self.pocket(*pk, nf)
        for c in spec.get("cords", []):
            i = self.P[c["path"]][0]; self.tube([V0[k] + [c["dx"], 0, 0] for k in i], [N[k] for k in i], c["w"], c["h"], c["mat"])
        for bt in spec.get("buttons", []):
            i = self.P[bt["path"]][0]; P = V0[i]; L = np.r_[0, np.cumsum(np.linalg.norm(np.diff(P, axis=0), axis=1))]
            for t in bt["at"]:
                x = t * L[-1]; k = min(np.searchsorted(L, x, side="right") - 1, len(i) - 2); f = (x - L[k]) / (L[k + 1] - L[k]); n = N[i[k]] * (1 - f) + N[i[k + 1]] * f; self.button(P[k] * (1 - f) + P[k + 1] * f + [bt["dx"], 0, 0], n / np.linalg.norm(n), bt["r"], bt["h"], bt["mat"])
        for b in spec.get("bands", []):
            for nm in (b[0], b[0] + "_r"):
                if nm in self.P: self.band(nm, *b[1:])
        if B: self.settle_parts(B)
        return self

    def settle_parts(self, B): self.clear_overlap([(B.V, B.T)], .0015, first=self.shell_n)

    def tris(self): return [t for f in self.F for t in [(f[0], f[k], f[k + 1]) for k in range(1, len(f) - 1)]]

    def clear_overlap(self, blockers, step=.0015, first=0, iters=40):
        """move verts of triangles that still cut a blocker outward along the garment normal until nothing overlaps"""
        bs = [BVHTree.FromPolygons([tuple(p) for p in V], T) for V, T in blockers]; left = 0; sym = len(self.mp) == len(self.V)
        for it in range(iters):
            T = self.tris(); tb = BVHTree.FromPolygons([tuple(p) for p in self.V], T); hit = {i for b in bs for t, _ in tb.overlap(b) for i in T[t] if i >= first}; left = len(hit)
            if not hit: break
            if sym: hit |= {int(self.mp[i]) for i in hit}
            N = self.normals(); w = {i: 1.0 for i in hit}
            if not first:                                       # share the push with neighbours so no lump appears
                for f in self.F:
                    if any(i in hit for i in f):
                        for i in f: w.setdefault(i, .6)
            for i in w:
                n = N[i]
                if first:                                   # thin parts: use the blocker's own outward direction
                    loc, no, _, d = bs[0].find_nearest(Vector(self.V[i])); n = np.array(no)
                self.V[i] = self.V[i] + n * step * w[i] * ((1, 1, 1) if abs(self.V[i][0]) > 1e-5 else (0, 1, 1))
        return it, left

def cast(b, o, d):
    h = b.ray_cast(Vector(o), Vector(d).normalized())
    if h[0] is None: raise ValueError(f"ray missed hull {o} {d}")
    return np.array(h[0])


def torso(B, spec):
    """returns Cloth with paths neck, armhole, hem. spec keys documented in dress script."""
    s = spec; arms = B.wsum(["upperarm", "lowerarm", "hand", "index", "middle", "ring", "pinky", "thumb"]); neck = B.wsum(["neck", "head"])
    V = B.V; k = (V[:, 2] > s["hull_z"][0]) & (V[:, 2] < s["hull_z"][1]) & (neck < .6) & ((arms < .3) | ((abs(V[:, 0]) < s["hull_x"]) & (V[:, 2] > 1.12 * s["zs"])))
    H = hull_bvh(V[k], s["d"]); za, py = s["za"], s["py"]; phi = s["phi"]; n = s["cols"]; C = Cloth()
    def fl(p, z, c):                                   # flare table: z, sx, sy_front, sy_back (metres added)
        a, f, bk = interp(z, s["flare"]); q = np.array(p, float); r = math.hypot(q[0], q[1] - c) or 1
        ux, uy = q[0] / r, (q[1] - c) / r; q[0] += a * ux; q[1] += (f if uy < 0 else bk) * uy; return q
    G = []
    for j, (ph, xi, xo) in enumerate(phi):
        row = []; a = math.radians(ph)
        for i in range(n + 1):
            x = xi + (xo - xi) * i / n; p = cast(H, (x, np.interp(x, [.06, .125], [py, s['py_out']]), za), (0, -math.cos(a), math.sin(a))); 
            if abs(math.cos(a)) > .999: p = fl(p, za, py)
            row.append(p)
        G.append(row)
    back0 = len(phi) - 1; ids = []; sgn = lambda j: 1 if phi[j][0] <= 90 else -1
    # uv: u = signed arc from centre front, back panel continues past the side
    side_u = 0
    for j, row in enumerate(G):
        ids.append([C.v(p, ((p[0] if sgn(j) > 0 else side_u - p[0]), za + (phi[j][0] if sgn(j) > 0 else 180 - phi[j][0]) / 90 * .22)) for p in row])
    for j in range(len(G) - 1): C.strip(ids[j], ids[j + 1])
    pf, pb = G[0][-1], G[-1][-1]; af = math.atan2(pf[1] - py, pf[0]); ab = math.atan2(pb[1] - py, pb[0]); m = s["under"]
    ring = list(ids[0]); P0 = [G[0][i] for i in range(n + 1)]
    for q in range(1, m + 1):
        t = af + (ab - af) * q / (m + 1); p = fl(cast(H, (0, py, za), (math.cos(t), math.sin(t), 0)), za, py); p[2] -= s["sag"] * math.sin(math.pi * q / (m + 1)); ring.append(C.v(p, (0, 0))); P0.append(p)
    ring += ids[-1][::-1]; P0 += G[-1][::-1]
    cum = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.array(P0), axis=0), axis=1))]; 
    for i, u in zip(ring, cum): C.UV[i] = (u, za)
    for j, row in enumerate(G):
        if phi[j][0] >= 90:
            for i, p in zip(ids[j], row):
                u = (cum[-1] - p[0], za + (180 - phi[j][0]) / 90 * .22)
                if phi[j][0] == 90: C.alt[i] = u
                else: C.back.add(i); C.UV[i] = u if j < len(G) - 1 else C.UV[i]
    ang = [math.atan2(p[1] - py, p[0]) for p in P0]; prev = ring; centre = [ring[0]]
    for z in s["rows"]:
        c = interp(z, s["cy"])[0]; cur = []
        zc = max(z, s["hull_z"][0] + .012)
        for t, u in zip(ang, cum): cur.append(C.v(np.array([1, 1, 0]) * fl(cast(H, (0, c, zc), (math.cos(t) if abs(math.cos(t)) > 1e-6 else 0, math.sin(t), 0)), z, c) + [0, 0, z], (u, z)))
        C.V[cur[0]][0] = C.V[cur[-1]][0] = 0; C.strip(prev, cur); prev = cur; centre.append(cur[0])
    C.P["hem"] = (prev, False)
    r0 = max(j for j in range(len(phi)) if phi[j][0] < 90 and phi[j][1] == 0); r1 = min(j for j in range(len(phi)) if phi[j][0] > 90 and phi[j][1] == 0)
    C.P["neck"] = ([ids[j][0] for j in range(r0, r1 + 1)], False)
    C.P["armhole"] = ([ids[j][-1] for j in range(len(phi))] + ring[n + 1:n + 1 + m][::-1], True)
    C.top = [j for j in range(len(phi)) if phi[j][0] == 90][0]; C.P["front"] = ([ids[r][0] for r in range(r0, 0, -1)] + centre, False)
    C.grid = ids; return C


def arm_frame(B, side="l"):
    a, b, c = (B.bone(f"{n}_{side}") for n in ("upperarm", "lowerarm", "hand")); return a, b, c


def sleeve(C, B, stations, m_sleeve=0, m_cuff=0, cuff_from=None):
    """grow from armhole loop along the arm. stations: (dist along arm 0..1 to wrist, target radius, min clearance)"""
    loop = C.P.pop("armhole")[0]; K = len(loop); a, b, c = arm_frame(B); L1, L2 = np.linalg.norm(b - a), np.linalg.norm(c - b)
    mask = B.wsum(["upperarm", "lowerarm", "hand", "index", "middle", "ring", "pinky", "thumb"]) > .25; mask &= B.V[:, 0] > 0
    # angular parameter: loop[top] is the shoulder point, going to the back
    P = np.array([C.V[i] for i in loop]); prev = loop; Lp = np.r_[0, np.cumsum(np.linalg.norm(np.diff(P, axis=0), axis=1))]; vv = 0; last = P.mean(0)
    for q, (s, rad, cl) in enumerate(stations):
        d = s * (L1 + L2); blend = np.clip((d - L1 + .05) / .10, 0, 1); d1 = (b - a) / L1; d2 = (c - b) / L2; ax = d1 * (1 - blend) + d2 * blend; ax /= np.linalg.norm(ax)
        o = a + d1 * d if d < L1 else b + d2 * (d - L1); S = B.section(o, ax, mask)
        up = np.array([.8, 0, .6]); up -= ax * (up @ ax); up /= np.linalg.norm(up); bk = np.cross(ax, up); bk *= np.sign(bk[1])
        S = S[np.linalg.norm(S - o, axis=1) < .09]; ctr = o
        if len(S) > 3:
            u, w = (S - o) @ up, (S - o) @ bk; ctr = o + up * (u.min() + u.max()) / 2 + bk * (w.min() + w.max()) / 2
        cur = []
        for i in range(K):
            t = -2 * math.pi * 0 + 2 * math.pi * (i - C.top) / K; dr = up * math.cos(t) + bk * math.sin(t)
            sup = max(((S - ctr) @ dr).max() if len(S) > 3 else 0, 0); cur.append(ctr + dr * max(rad, sup + cl))
        vv += np.linalg.norm(ctr - last); last = ctr
        idx = [C.v(p, (2 * math.pi * .045 * i / K + .5, .9 - vv)) for i, p in enumerate(cur)]
        C.reg.update({i: 1 for i in idx})
        C.strip(prev, idx, m_cuff if cuff_from is not None and q >= cuff_from else m_sleeve, True); prev = idx
    C.P["cuff"] = (prev, True); return C


def pants(B, s):
    legs = B.wsum(["thigh", "calf", "pelvis", "spine_01"]); V = B.V; k = (V[:, 2] > s["hull_z"][0]) & (V[:, 2] < s["hull_z"][1]) & (legs > .5)
    H = hull_bvh(V[k], s["d"]); C = Cloth(); C.period = .62; n = s["half"]; m = s["crotch_pts"]; prev = None
    ang = [-math.pi / 2 + math.pi * i / n for i in range(n + 1)]; u = np.linspace(0, .45, n + 1)
    for z in s["hip_rows"]:
        c = interp(z, s["cy"])[0]; cur = []
        for t, uu in zip(ang, u):
            p = cast(H, (0, c, z), (max(math.cos(t), 0) if abs(math.cos(t)) > 1e-6 else 0, math.sin(t), 0)); cur.append(C.v(p, (uu, z)))
        C.V[cur[0]][0] = C.V[cur[-1]][0] = 0
        side = side + [cur[n // 2]] if prev else [cur[n // 2]]
        if prev: C.strip(prev, cur)
        else: C.P["waist"] = (cur, False)
        prev = cur
    f, b = C.V[prev[0]], C.V[prev[-1]]; zc = s["crotch_z"]; br = []
    for q in range(m, 0, -1):
        t = q / (m + 1); sag = math.sin(math.pi * t) ** .6; p = f * (1 - t) + b * t; p[2] = p[2] * (1 - sag) + zc * sag; br.append(C.v((0, p[1], p[2]), (.45 + .17 * (1 - t), zc)))
    loop = prev + br; K = len(loop); mask = (B.wsum(["thigh", "calf", "foot"]) > .3) & (V[:, 0] > 0); C.legs = []
    for z, rx, ry, cl in s["leg_rows"]:
        S = B.section(np.array([0, 0, z]), np.array([0, 0, 1.]), mask); lo, hi = S.min(0), S.max(0); cx, cy = (lo[0] + hi[0]) / 2 + interp(z, s["leg_dx"])[0], (lo[1] + hi[1]) / 2 + interp(z, s["leg_dy"])[0]; cur = []
        for i in range(K):
            t = -math.pi / 2 - .35 + (math.pi + .7) * i / n if i <= n else math.pi / 2 + .35 + (math.pi - .7) * (i - n) / (m + 1)
            dr = np.array([math.cos(t), math.sin(t), 0]); r = (abs(dr[0] / rx) ** 2.3 + abs(dr[1] / ry) ** 2.3) ** (-1 / 2.3); sup = max((S - [cx, cy, z]) @ dr) + cl
            cur.append(C.v(np.array([cx, cy, z]) + dr * max(r, sup), (.45 * i / n if i <= n else .45 + .17 * (i - n) / (m + 1), z)))
        for i in cur: C.V[i][0] = max(C.V[i][0], .006)
        C.reg.update({i: 2 for i in cur}); C.strip(loop, cur, 0, True); loop = cur; side.append(cur[n // 2]); C.legs.append(cur)
    C.P["cuff"] = (loop, True); C.P["side"] = (side, False); return C


def shoes(B, s):
    V = B.V; mask = (V[:, 0] > 0) & (B.wsum(["foot", "ball", "calf"]) > .5); F = V[mask & (V[:, 2] < s["outline_z"])]
    h = np.array([F[i][:2] for i in convex_hull_2d([tuple(p[:2]) for p in F])]); ctr2 = (h.min(0) + h.max(0)) / 2
    if np.cross(h[1] - h[0], h[2] - h[1]) < 0: h = h[::-1]
    heel, toe = B.bone("foot_l")[:2] + [0, .05], B.bone("ball_l")[:2]; ax = toe - heel; ax /= np.linalg.norm(ax); lat = np.array([-ax[1], ax[0]]); K = s["n"]
    def outline(off, off_heel, toe_ext=0):
        c = heel + ax * ((h - heel) @ ax).mean(); L = ((h - heel) @ ax); l0, l1 = L.min(), L.max(); mid = (l0 + l1) / 2; hl = (l1 - l0) / 2; pts = []
        for i in range(K):
            t = 2 * math.pi * i / K; d = -ax * math.cos(t) * hl + lat * math.sin(t) * .055; d /= np.linalg.norm(d); o = heel + ax * mid + lat * np.mean((h - heel) @ lat)
            # superellipse support that contains the foot hull
            hw = np.abs((h - o) @ lat).max(); q = (abs(d @ ax / (hl + off + (toe_ext if d @ ax > 0 else off_heel - off))) ** 2.6 + abs(d @ lat / (hw + off)) ** 2.6) ** (-1 / 2.6); pts.append(o + d * q)
        return np.array(pts)
    C = Cloth(); loops = []
    an = B.section(np.array([0, 0, s["ankle_z"]]), np.array([0, 0, 1.]), mask); a0, a1 = an.min(0), an.max(0); ac = (a0 + a1)[:2] / 2; ar = (a1 - a0)[:2] / 2 + s["open_gap"]
    base = outline(s["upper_off"], s["upper_off"], s["toe_ext"])
    def add(P2, z, m, close=False):
        i = [C.v((p[0], p[1], zz), (p[0], p[1])) for p, zz in zip(P2, np.broadcast_to(z, K))]
        if loops: C.strip(loops[-1], i, m, True)
        loops.append(i); return i
    tt = np.array([2 * math.pi * i / K for i in range(K)]); fr = (1 - np.cos(tt)) / 2          # 0 heel .. 1 toe
    bot = add(outline(s["sole_off"] - .004, s["sole_off"] - .004, s["toe_ext"]), s["z0"] + .012 * fr ** 6, 1); c = C.v((*(np.array([C.V[i] for i in bot]).mean(0)[:2]), s["z0"]), (0, 0))
    for i in range(K): C.f((bot[i], c, bot[(i + 1) % K]), 1)
    add(outline(s["sole_off"], s["sole_off"], s["toe_ext"]), s["sole_h"] * .55 + .010 * fr ** 6, 1); add(outline(s["sole_off"], s["sole_off"], s["toe_ext"]), s["sole_h"] + .006 * fr ** 4, 1)
    add(base, s["sole_h"] + .002 + .006 * fr ** 4, 1); 
    dirs = np.array([-ax * math.cos(t) + lat * math.sin(t) for t in tt]); op = ac + dirs * ar - ax * s["open_back"]; op += np.outer(fr ** 2, ax) * s["open_front"]
    zo = s["open_z"][0] * (1 - fr) + s["open_z"][1] * fr - s["open_dip"] * np.sin(tt) ** 2
    for w, zz in s["upper"]:
        P2 = base * (1 - w[0]) + op * w[0]; add(P2, s["sole_h"] + (zo - s["sole_h"]) * zz, 0)
    add(op, zo, 0); C.P["open"] = (loops[-1], True); C.reg = {i: 3 for i in range(len(C.V))}; return C


def transfer_weights(ob, B, allow, smooth=6, lam=.5, deny=(), under=None, limit=4, support=False, scale=None):
    """barycentric nearest-surface weights restricted to `allow`, Laplacian smoothed on the garment, max 4, sum 1"""
    me = ob.data; ok = np.array([any(any(a in n for a in allow) and not any(x in n for x in deny) and w > .02 for n, w in d.items()) for d in B.W])
    T = [t for t in B.T if all(ok[i] for i in t)]; bvh = BVHTree.FromPolygons([tuple(v) for v in B.V], T); bones = [b.name for b in B.arm.data.bones]; ix = {b: i for i, b in enumerate(bones)}
    W = np.zeros((len(me.vertices), len(bones)))
    for v in me.vertices:
        loc, _, f, _ = bvh.find_nearest(v.co); tri = T[f]; a, b, c = (B.V[i] for i in tri); p = np.array(loc)
        M = np.stack([b - a, c - a], 1); uv, *_ = np.linalg.lstsq(M, p - a, rcond=None); bc = np.clip([1 - uv.sum(), uv[0], uv[1]], 0, 1); bc /= bc.sum()
        for k, i in zip(bc, tri):
            for n, w in B.W[i].items():
                if any(a in n for a in allow) and not any(x in n for x in deny): W[v.index, ix[n]] += k * w
    for k, q in (scale or {}).items():                                     # e.g. skirts of a vest follow the pelvis, only lightly the thighs
        for b in bones:
            if k in b: W[:, ix[b]] *= q
    W += 1e-9 * (np.arange(len(bones)) == ix["pelvis"]); W /= W.sum(1, keepdims=True)
    # weld coincident/band verts through proximity so folded bands follow the shell exactly
    n = len(W); A = [[] for _ in range(n)]
    for e in me.edges: i, j = e.vertices; A[i].append(j); A[j].append(i)
    ns = getattr(ob, "_shell", None) or ob.get("shell_n", n)
    for _ in range(smooth):
        Q = W.copy()
        for i in range(ns):
            if A[i]: Q[i] = (1 - lam) * W[i] + lam * W[[j for j in A[i]]].mean(0)
        W = Q
    if under:                                                             # inner layer moves with the layer worn over it
        o = bpy.data.objects[f"{B.arm.name}_{under}"]; k = o["shell_n"]; oc = np.array([v.co for v in o.data.vertices])[:k]; op = [tuple(p.vertices) for p in o.data.polygons if max(p.vertices) < k]; ot = BVHTree.FromPolygons([tuple(c) for c in oc], op)
        OW = np.zeros((k, len(bones))); gn = {g.index: g.name for g in o.vertex_groups}
        for i in range(k):
            for g in o.data.vertices[i].groups:
                if gn[g.group] in ix: OW[i, ix[gn[g.group]]] = g.weight
        aw = W[:, [ix[b] for b in bones if 'upperarm' in b or 'lowerarm' in b]].sum(1)
        for i in range(ns):
            loc, no, f, d = ot.find_nearest(me.vertices[i].co); t = np.clip((.045 - d) / .015, 0, 1) * np.clip(1.3 - 3 * aw[i], 0, 1)
            if t > 0: vs = list(op[f]); q = 1 / np.maximum(np.linalg.norm(oc[vs] - np.array(loc), axis=1), 1e-5) ** 2; W[i] = (1 - t) * W[i] + t * (OW[vs] * (q / q.sum())[:, None]).sum(0)
    if ns < n:                                                            # bands copy the closest shell surface point
        co = np.array([v.co for v in me.vertices]); polys = [tuple(p.vertices) for p in me.polygons if max(p.vertices) < ns]; tb = BVHTree.FromPolygons([tuple(c) for c in co], polys)
        for i in range(ns, n):
            loc, _, f, _ = tb.find_nearest(Vector(co[i])); vs = list(polys[f]); d = 1 / np.maximum(np.linalg.norm(co[vs] - np.array(loc), axis=1), 1e-5) ** 2; W[i] = (W[vs] * (d / d.sum())[:, None]).sum(0)
    lim = np.sort(W, 1)[:, -limit][:, None]; W = np.where((W >= lim) & (W > .005), W, 0); W /= W.sum(1, keepdims=True)
    ob.vertex_groups.clear()
    for k, b in enumerate(bones):
        idx = np.flatnonzero(W[:, k])
        if len(idx):
            g = ob.vertex_groups.new(name=b)
            for i in idx: g.add([int(i)], float(W[i, k]), "REPLACE")
    src = B.obj.vertex_groups.get("Cast joint support")
    if support and src:                                                   # same corrective smoothing the body has at elbows/knees, off at open edges
        G = {v.index: next((g.weight for g in v.groups if g.group == src.index), 0) for v in B.obj.data.vertices}; cnt = {}
        for p in me.polygons:
            if max(p.vertices) < ns:
                for e in p.edge_keys: cnt[e] = cnt.get(e, 0) + 1
        edge = {i for e, c in cnt.items() if c == 1 for i in e}; g = ob.vertex_groups.new(name="Garment joint support")
        for i in range(ns):
            if i in edge: continue
            f = bvh.find_nearest(me.vertices[i].co)[2]; w = np.mean([G[k] for k in T[f]])
            if w > .01: g.add([i], float(w), "REPLACE")
        m = ob.modifiers.new("Garment joint support", "CORRECTIVE_SMOOTH"); m.vertex_group = g.name; m.smooth_type = "LENGTH_WEIGHTED"; m.factor = .55; m.iterations = 5
    return W


def tidy(C):
    """closed trim parts face outward; no loose verts"""
    par = list(range(len(C.V)))
    def fd(i):
        while par[i] != i: par[i] = par[par[i]]; i = par[i]
        return i
    for f in C.F:
        for i in f[1:]: par[fd(i)] = fd(f[0])
    vol, ed = {}, {}
    for f in C.F:
        k = fd(f[0]); p = C.V[list(f)]; vol[k] = vol.get(k, 0) + sum(p[0] @ np.cross(p[q], p[q + 1]) for q in range(1, len(f) - 1))
        for a, b in zip(f, f[1:] + f[:1]): e = (min(a, b), max(a, b)); ed[e] = ed.get(e, 0) + 1
    opened = {fd(a) for (a, b), c in ed.items() if c == 1}; C.F = [f[::-1] if vol[fd(f[0])] < 0 and fd(f[0]) not in opened else f for f in C.F]
    used = sorted({i for f in C.F for i in f} | set(range(C.shell_n))); mp = {o: n for n, o in enumerate(used)}; C.V = C.V[used]; C.UV = [C.UV[i] for i in used]; C.F = [tuple(mp[i] for i in f) for f in C.F]


def make_object(name, C, mats, B, shell_n=None):
    if not name.endswith('__cage'): tidy(C)
    old = bpy.data.objects.get(name)
    if old: m = old.data; bpy.data.objects.remove(old); bpy.data.meshes.remove(m) if not m.users else None
    me = bpy.data.meshes.new(name); me.from_pydata([tuple(v) for v in C.V], [], C.F); me.update()
    for m in mats: me.materials.append(m)
    me.polygons.foreach_set("material_index", C.M); me.polygons.foreach_set("use_smooth", [False] * len(C.F))
    uv = me.uv_layers.new(name="UVMap")
    for p, f in zip(me.polygons, C.F):
        for l, q in zip(p.loop_indices, C.face_uv(tuple(f))): uv.data[l].uv = q
    ob = bpy.data.objects.new(name, me); B.obj.users_collection[0].objects.link(ob); ob.parent = B.arm
    ob.modifiers.new("Armature", "ARMATURE").object = B.arm; ob["shell_n"] = shell_n or len(C.V); return ob


def lib_pose(rig, arm, name):
    P = json.load(open(os.path.join(REPO, "promo/poses/pose_library.json")))["poses"][name]["bones"]
    rig.apply_pose(arm, {b: (tuple(v[0]), tuple(v[1])) for b, v in P.items()}); bpy.context.view_layer.update()


def audit(B, obs, pairs=()):
    """overlap triangle pairs and penetration depth (mm) of every garment against body, and garment pairs, per pose"""
    import sys; sys.path.insert(0, os.path.join(REPO, "promo/tools")); from cast_rig import CastRig
    rig = CastRig(); arm = B.arm; out = {}
    def ev(o):
        e = o.evaluated_get(bpy.context.evaluated_depsgraph_get()); m = e.to_mesh(); m.calc_loop_triangles(); v = [tuple(o.matrix_world @ x.co) for x in m.vertices]; t = [tuple(x.vertices) for x in m.loop_triangles]; e.to_mesh_clear(); return v, t
    for pn in ("rest", "stand", "triumph", "sit", "despair_kneel"):
        if pn == "rest": arm.data.pose_position = "REST"; bpy.context.view_layer.update()
        else: arm.data.pose_position = "POSE"; lib_pose(rig, arm, pn)
        bv, _ = ev(B.obj); bb = BVHTree.FromPolygons(bv, B.T); r = {}; TR = {}
        for o in obs:
            v, t = ev(o); tb = BVHTree.FromPolygons(v, t); TR[o.name] = tb; pen = 0
            for tri in t:
                for p in [Vector(v[i]) for i in tri] + [sum((Vector(v[i]) for i in tri), Vector()) / 3]:
                    loc, no, _, d = bb.find_nearest(p)
                    if d > pen and (p - loc).dot(no) < 0:
                        if inside(bb, p): pen = d
            # skin poking OUT of cloth: body vertices beyond the garment are caught by overlap count
            r[o.name.split("_")[-1]] = (len(tb.overlap(bb)), round(pen * 1000, 1))
        for a, b in pairs: r[a.name.split("_")[-1] + "x" + b.name.split("_")[-1]] = len(TR[a.name].overlap(TR[b.name]))
        out[pn] = r
    arm.data.pose_position = "POSE"
    for pb in arm.pose.bones: pb.location = (0, 0, 0); pb.rotation_quaternion = (1, 0, 0, 0)
    bpy.context.view_layer.update(); return out


# ---------------------------------------------------------------- sizing
def measure(B):
    """body measurements that choose a garment size (armature rest space, metres)"""
    arms = B.wsum(["upperarm", "lowerarm", "hand", "index", "middle", "ring", "pinky", "thumb"]); V = B.V; hz, nz = B.bone("thigh_l")[2], B.bone("neck_01")[2]; Z = np.array([0, 0, 1.]); m = {"hip_z": hz, "neck_z": nz}
    per = lambda P: (lambda h: float(np.linalg.norm(h - np.roll(h, 1, 0), axis=1).sum()))(np.array([P[i] for i in convex_hull_2d([tuple(p) for p in P])]))
    for k, f in (("chest", .70), ("waist", .30), ("hip", -.04)):
        S = B.section(np.array([0, 0, hz + (nz - hz) * f]), Z, arms < .35); m[k] = per(S[:, :2])
    m["cy"] = []
    for f in (-.35, -.1, .1, .3, .5, .7, .85):
        z = hz + (nz - hz) * f; S = B.section(np.array([0, 0, z]), Z, arms < .35); S = S[abs(S[:, 0]) < .26]; m["cy"].append([float(z), float((S[:, 1].min() + S[:, 1].max()) / 2)])
    a, b, c = arm_frame(B); m["shoulder"] = float(2 * a[0]); m["body_len"] = float(nz - hz); m["sleeve_len"] = float(np.linalg.norm(b - a) + np.linalg.norm(c - b)); m["arm"] = [a.tolist(), b.tolist(), c.tolist()]
    def ring(o, n, u, w, mask, lim): S = B.section(o, n, mask); S = S[np.linalg.norm(S - o, axis=1) < lim]; return per(np.stack([(S - o) @ u, (S - o) @ w], 1)) if len(S) > 3 else None
    ax = (b - a) / np.linalg.norm(b - a); u = np.cross(ax, [0, 1, 0]); u /= np.linalg.norm(u); w = np.cross(ax, u); m["arm_girth"] = ring(a + (b - a) * .6, ax, u, w, (arms > .3) & (V[:, 0] > 0), .15)
    t, k, f = B.bone("thigh_l"), B.bone("calf_l"), B.bone("foot_l"); m["leg"] = [t.tolist(), k.tolist(), f.tolist()]; m["leg_len"] = float(t[2] - f[2]); legm = (B.wsum(["thigh", "calf", "foot"]) > .3) & (V[:, 0] > 0)
    X, Y = np.array([1., 0, 0]), np.array([0, 1., 0]); m["thigh_girth"] = ring(t + (k - t) * .6, Z, X, Y, legm, .25); m["calf_girth"] = ring(k + (f - k) * .4, Z, X, Y, legm, .2)
    F = V[(V[:, 0] > 0) & (B.wsum(["foot", "ball"]) > .5) & (V[:, 2] < .05 * (nz / 1.242))]; bl = B.bone("ball_l"); d = (bl - f)[:2]; d /= np.linalg.norm(d); l = np.array([-d[1], d[0]]); s, q = F[:, :2] @ d, F[:, :2] @ l
    m["foot"] = [(d * (s.min() + s.max()) / 2 + l * (q.min() + q.max()) / 2).tolist(), d.tolist(), float(s.max() - s.min()), float(q.max() - q.min()), float(f[2])]; return m


SIZES = ("size", "chest", "waist", "hip", "shoulder", "body_len", "sleeve_len", "sleeve_girth", "leg_len", "thigh", "calf", "foot_len", "foot_width")


def auto_size(a, b, over=None):
    """scale factors master body a -> target body b; `over` values win; `size` multiplies all girths and lengths"""
    q = {"size": 1.0, **{k: b[k] / a[k] for k in ("chest", "waist", "hip", "shoulder", "body_len", "sleeve_len", "leg_len")}, "sleeve_girth": b["arm_girth"] / a["arm_girth"], "thigh": b["thigh_girth"] / a["thigh_girth"], "calf": b["calf_girth"] / a["calf_girth"], "foot_len": b["foot"][2] / a["foot"][2], "foot_width": b["foot"][3] / a["foot"][3]}
    q.update(over or {}); return {k: round(float(q[k]), 3) for k in SIZES}


def size_shell(C, a, b, q):
    """resize a master shell; girth and length independent, prints and later trims stay real size"""
    s = q["size"]; ha, na, hb, nb = a["hip_z"], a["neck_z"], b["hip_z"], b["neck_z"]; La, Lb = na - ha, nb - hb; V = np.array(C.V); reg = C.regs() if not C.reg else [C.reg[i] for i in range(len(V))]; out = V.copy()
    A = [np.array(p) for p in a["arm"]]; Bm = [np.array(p) for p in b["arm"]]; LA = [np.array(p) for p in a["leg"]]; LB = [np.array(p) for p in b["leg"]]
    def fr(p0, p1): x = (p1 - p0) / np.linalg.norm(p1 - p0); u = np.array([.8, 0, .6]); u = u - x * (u @ x); u /= np.linalg.norm(u); return x, u, np.cross(x, u)
    for i, v in enumerate(V):
        sg = -1 if v[0] < 0 else 1; p = v * [sg, 1, 1]
        if reg[i] == 0:
            z = nb - (na - p[2]) * q["body_len"] * s; f = (p[2] - ha) / La; g = np.interp(f, [-.04, .30, .70], [q["hip"], q["waist"], q["chest"]]) * s; gx = g + (q["shoulder"] * s - g) * np.clip((f - .70) / .22, 0, 1)
            ca, cb = np.interp(p[2], *zip(*a["cy"])), np.interp(z, *zip(*b["cy"])); r = np.array([p[0] * gx, cb + (p[1] - ca) * g, z])
        elif reg[i] == 1:
            l1, l2 = np.linalg.norm(A[1] - A[0]), np.linalg.norm(A[2] - A[1]); d = (p - A[0]) @ ((A[1] - A[0]) / l1); k = 0 if d < l1 else 1; o, e = A[k], A[k + 1]; x, u, w = fr(o, e); d = (p - o) @ x; rr = p - o - x * d
            x2, u2, w2 = fr(Bm[k], Bm[k + 1]); lb = np.linalg.norm(Bm[k + 1] - Bm[k]); la = np.linalg.norm(e - o); corr = q["sleeve_len"] * s / (b["sleeve_len"] / a["sleeve_len"])
            r = Bm[k] + x2 * (d * lb / la * corr) + (u2 * (rr @ u) + w2 * (rr @ w)) * q["sleeve_girth"] * s
        elif reg[i] == 2:
            z = hb - (ha - p[2]) * q["leg_len"] * s; c = lambda L, zz: np.array([np.interp(zz, [L[2][2], L[1][2], L[0][2]], [L[2][j], L[1][j], L[0][j]]) for j in (0, 1)]); g = np.interp((ha - p[2]) / (ha - LA[2][2]), [0, .35, .7], [q["thigh"], q["thigh"], q["calf"]]) * s; o = c(LB, z) + (p[:2] - c(LA, p[2])) * g; r = np.array([max(o[0], .006), o[1], z])
        else:
            ca, da, la, wa, fa = a["foot"]; cb, db, *_ , fb = b["foot"]; da, db = np.array(da), np.array(db); o = p[:2] - ca; o = np.array(cb) + db * (o @ da) * q["foot_len"] * s + np.array([-db[1], db[0]]) * (o @ [-da[1], da[0]]) * q["foot_width"] * s; r = np.array([*o, p[2] * (fb / fa if p[2] > .03 else 1)])
        out[i] = r * [sg, 1, 1]
        if C.mp[i] == i: out[i, 0] = 0
    C.V = out; gu = (q["chest"] + q["waist"] + q["hip"]) / 3 * s if 2 not in reg else (q["hip"] + q["thigh"]) / 2 * s; gl = (q["body_len"] if 2 not in reg else q["leg_len"]) * s
    C.UV = [(u * gu, v * gl) for u, v in C.UV]; C.alt = {k: (u * gu, v * gl) for k, (u, v) in C.alt.items()}; C.period *= gu; return gu, gl


def wear(B, pat, ma, part, over=None, layers=(), log=None):
    """size -> light cleanup -> real-size finishing. pat: pattern dict, ma: master body measurements"""
    mb = measure(B); q = auto_size(ma, mb, over); C = Cloth.load(pat["shell"]); gu, gl = size_shell(C, ma, mb, q); V0 = C.V.copy(); nm = pat["clean"]; T = C.tris()
    ov = len(BVHTree.FromPolygons([tuple(v) for v in C.V], T).overlap(B.bvh)); st = C.relax(B.bvh, nm["clear"], smooth=0, clear_fn=(lambda p: nm["hi_clear"] if p[2] > mb["hip_z"] - .05 else nm["clear"]) if "hi_clear" in nm else None); C.clear_overlap([(B.V, B.T)])
    if layers: C.clear_overlap([(np.array([v.co for v in o.data.vertices]), [tuple(t.vertices) for t in (o.data.calc_loop_triangles(), o.data.loop_triangles)[1]]) for o in layers], .002)
    if 3 in C.reg.values(): C.V[:, 2] = np.maximum(C.V[:, 2], -.004)                  # soles stay on the floor
    mv = np.linalg.norm(C.V - V0, axis=1); info = dict(sizes=q, overlap_after_sizing=ov, relax_left=st[1], moved_pct=round(100 * float((mv > .001).mean()), 1), max_move_mm=round(1000 * float(mv.max()), 1), mean_move_mm=round(1000 * float(mv.mean()), 1))
    fs = json.loads(json.dumps(pat["finish"]))
    for k in fs.get("pockets", []): w, h = k[1] - k[0], k[3] - k[2]; k[0] *= gu; k[1] = k[0] + w; k[3] *= gl; k[2] = k[3] - h
    C.finish(fs, B); return C, info
