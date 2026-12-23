"""Fit a clip's supports and pose to body V7, after its skeleton was read back and before it is written.

The new body is a little thicker at the back and shins than the V5 body every clip was fitted to. Rules, by family:
  pads     the cushion a body part rests on gets thinner from its contact face (its mount and frame stay put), until the
           body sinks no deeper than it did in the V5 bundle, or SOFT where that was deeper still
  arms     an upper arm that enters the chest swings its elbow outward around the shoulder-wrist line; hands stay
The body itself is never resized.
"""
import json
import re
import struct

import numpy as np

from app3d_body_v7 import nrm, rodrigues, swing
from sweep_app3d_clashes import catalog, records, winding

SOFT = .010                 # cushions give this much
MIN_LEFT = .55              # a cushion keeps at least this share of its thickness
MARGIN = .012               # rounded cushion edges are not a contact face
PAD = re.compile(r"(?!foot_|hip_bar)((\w+_)?(pad|cushion)(_[lr])?|seat|back|top|backrest|bench_top|back_support(_top)?|rounded_decline_back)$")


def base_name(n):
    return re.sub(r"\.\d+$", "", n)


class Clip:
    """a clip's drawn parts: the JSON objects and the .wgm records, both editable by a world affine per frame"""

    def __init__(self, data, key, cat):
        self.jp, self.wp = data / f"{key}.json", data / f"{key}.wgm"
        self.raw = json.loads(self.jp.read_text())
        self.n = len(self.raw["acts"])
        self.acts = np.array(self.raw["acts"], float)
        self.cat = cat
        self.blob = self.wp.read_bytes() if self.wp.exists() else None
        self.recs = records(self.blob) if self.blob else []
        self.dirty = False
        self.objs = []
        for o in self.raw["objects"]:
            if o.get("verts") and o.get("tris"):
                M = np.asarray(o["m"], float).reshape(-1, 4, 4)
                self.objs.append((o, np.asarray(o["verts"], float).reshape(-1, 3), M))

    @staticmethod
    def rec_affine(r):
        from scipy.spatial.transform import Rotation
        R = Rotation.from_quat(r["q"]).as_matrix()
        return np.einsum("fi,fji->fij", r["s"], R), r["pos"]          # row vectors: v @ A + t

    def write(self):
        if not self.dirty:
            return
        for o, _, M in self.objs:
            o["m"] = [round(float(x), 6) for x in M.ravel()] if np.ndim(o["m"][0]) == 0 else \
                [[round(float(x), 6) for x in f.ravel()] for f in M]
        self.jp.write_text(json.dumps(self.raw, ensure_ascii=False, separators=(",", ":")))
        if self.blob:
            self.wp.write_bytes(self.encode())

    def encode(self):
        """same layout as records(); only headers and deltas of edited records are rewritten"""
        blob, count = self.blob, len(self.recs)
        off = 8 + 4 * struct.unpack_from("<4sHH", blob)[1]
        out = [blob[:off]]
        for r in self.recs:
            flags, nf = struct.unpack_from("<BxH", blob, off + 6)
            size = 50 + (0 if nf < 2 else (nf - 1) * (6 + (0 if flags & 2 else 8) + (0 if flags & 1 else 6)))
            if not r.get("edited"):
                out.append(blob[off:off + size])
            else:
                p, s = r["pos"], r["s"]
                b = bytearray(blob[off:off + size])
                struct.pack_into("<3f", b, 10, *p[0])
                struct.pack_into("<3f", b, 38, *s[0])
                if nf > 1:
                    d = np.diff(np.rint((p - p[0]) * 1e4), axis=0)
                    assert np.abs(d).max() < 32767
                    b[50:50 + (nf - 1) * 6] = d.astype("<i2").tobytes()
                    if not flags & 1:
                        ds = np.diff(np.rint((s - s[0]) * 1e4), axis=0)
                        b[-(nf - 1) * 6:] = ds.astype("<i2").tobytes()
                out.append(bytes(b))
            off += size
        assert off == len(blob) and count
        return b"".join(out)


def pad_groups(c):
    """name -> dict(axis frame per clip frame, thickness, footprint, members)"""
    G = []
    boxes = []
    for i, r in enumerate(c.recs):
        v = c.cat[r["pid"]][0]
        A, t = c.rec_affine(r)
        w = v @ A[0] + t[0]
        boxes.append((w.min(0), w.max(0)))
    for o, v, M in c.objs:
        if not PAD.match(base_name(o["name"])):
            continue
        w = v @ M[0, :3, :3] + M[0, 3, :3]
        lo, hi = w.min(0), w.max(0)
        # contact face axis: the mesh axis its largest flat area looks along
        tri = np.asarray(o["tris"], int).reshape(-1, 3)
        x = v @ M[0, :3, :3]
        nr = np.cross(x[tri[:, 1]] - x[tri[:, 0]], x[tri[:, 2]] - x[tri[:, 0]])
        ar = np.linalg.norm(nr, axis=1)
        u = nr / np.maximum(ar, 1e-15)[:, None]
        k = max(range(0, len(u), max(1, len(u) // 200)), key=lambda i: (ar * (np.abs(u @ u[i]) > .985)).sum())
        sel = np.abs(u @ u[k]) > .985
        n0 = ((u[sel] * np.sign(u[sel] @ u[k])[:, None]) * ar[sel, None]).sum(0)
        n0 /= np.linalg.norm(n0)
        mem = [i for i, (a, b) in enumerate(boxes) if (np.abs((a + b) / 2 - (lo + hi) / 2) < .02).all() and (np.abs((b - a) - (hi - lo)) < .035).all()]
        G.append(dict(name=o["name"], n0=n0, lo=lo, hi=hi, w=w, M=M, members=mem, boxes=boxes, flat=ar[sel].sum() / ar.sum()))
    return G


def body_points(T, keep):
    """vertices, edge middles and face centres of the faces kept, as weights over vertices"""
    T = T[keep]
    return np.concatenate([np.stack([T[:, i], T[:, i], T[:, i]], 1) for i in range(3)] + [np.stack([T[:, i], T[:, (i + 1) % 3], T[:, (i + 1) % 3]], 1) for i in range(3)] + [T])


def fit_pads(c, acts, P, Q, PT, QT, log):
    """P/Q: V5 and V7 frames; PT/QT: their sample triples"""
    F = len(P)
    fr = np.interp(acts, c.acts, np.arange(c.n))
    fr = np.rint(fr).astype(int)
    for g in pad_groups(c):
        M = g["M"]
        A0inv = np.linalg.inv(M[0, :3, :3])
        n = g["n0"]
        a = np.eye(3)[np.argmin(np.abs(n))]
        u = np.cross(n, a); u /= np.linalg.norm(u)
        E = np.stack([u, np.cross(n, u), n])                             # rows: footprint u, v, contact normal
        w = (g["w"]) @ E.T
        lo, hi = w.min(0), w.max(0)
        th = hi[2] - lo[2]
        if th > .16 or th < .015:
            log.append((g["name"], "skip thickness", round(th * 1000)))
            continue

        def local(X, S):
            out = []
            for f in range(F):
                Mf = M[min(fr[f], len(M) - 1)]
                x = X[f][S].mean(1)
                back = (x - Mf[3, :3]) @ np.linalg.inv(Mf[:3, :3]) @ M[0, :3, :3] + M[0, 3, :3]
                out.append(back @ E.T)
            return np.array(out)
        p, q = local(P, PT), local(Q, QT)
        mid = (lo[2] + hi[2]) / 2
        near = lambda X: ((X[..., :2] > lo[:2] + MARGIN) & (X[..., :2] < hi[:2] - MARGIN)).all(-1)
        for sign in (1, -1):
            face = hi[2] if sign > 0 else -lo[2]
            def depth(X):
                h = X[..., 2] * sign
                m = near(X) & (h > face - th) & (h < face)
                return np.where(m, face - h, 0).max()
            # the body rests on the side where it is nearest and mostly outside
            side = (near(p) & (p[..., 2] * sign > face - .02)).sum(), (near(p) & (-p[..., 2] * sign > (-lo[2] if sign > 0 else hi[2]) - .02)).sum()
            if side[0] <= side[1]:
                continue
            old, new = depth(p), depth(q)
            # no worse than before: nothing to do; a body part far inside before is one beside the cushion, not on it
            e = new - min(old, SOFT)
            if new < .003 or new - old < .001 or old > .045:
                continue
            r = max((th - e) / th, MIN_LEFT)
            log.append((g["name"], round(old * 1000, 1), round(new * 1000, 1), round(th * 1000), round(th * r * 1000), "axis %.2f" % np.abs(n @ np.eye(3)).max()))
            fixed = lo[2] if sign > 0 else hi[2]
            squeeze(c, g, E, fixed, r, lo, hi)
    return c.dirty


def squeeze(c, g, E, fixed, r, lo, hi):
    """scale every part inside the cushion's box along its contact normal about the mounted face"""
    n = E[2]
    X = np.eye(3) + (r - 1) * np.outer(n, n)                              # row vectors
    shift = n * fixed * (1 - r)
    M = g["M"]
    A0i = np.linalg.inv(M[0, :3, :3])

    def world(f):
        Af = A0i @ M[min(f, len(M) - 1), :3, :3]                         # frame-0 world -> frame f world (rotation part)
        tf = M[min(f, len(M) - 1), 3, :3] - M[0, 3, :3] @ Af
        Ai = np.linalg.inv(Af)
        Y = Ai @ X @ Af
        return Y, (-tf @ Ai @ X + shift) @ Af + tf

    def inside(w):
        x = w @ E.T
        return (x.min(0) > lo - .008).all() and (x.max(0) < hi + .008).all()
    for o, v, m in c.objs:
        if inside(v @ m[0, :3, :3] + m[0, 3, :3]):
            K = max(len(m), 1)
            for f in range(K):
                Y, t = world(f)
                m[f, :3, :3] = m[f, :3, :3] @ Y
                m[f, 3, :3] = m[f, 3, :3] @ Y + t
            c.dirty = True
    for i, rec in enumerate(c.recs):
        v = c.cat[rec["pid"]][0]
        A, t0 = c.rec_affine(rec)
        if not inside(v @ A[0] + t0[0]):
            continue
        d = A[0] / np.linalg.norm(A[0], axis=1)[:, None] @ n              # mesh axes against the normal
        k = int(np.abs(d).argmax())
        if abs(d[k]) < .97:
            c.off_axis = getattr(c, "off_axis", 0) + 1
            continue
        mid = (v.max(0)[k] + v.min(0)[k]) / 2
        x0 = np.zeros(3); x0[k] = mid
        pos, s = rec["pos"].copy(), rec["s"].copy()
        for f in range(len(pos)):
            Y, t = world(f)
            c0 = x0 @ A[f] + pos[f]                                       # its middle moves with the cushion, its size follows
            c1 = c0 @ Y + t
            s[f, k] *= r
            pos[f] = c1 - x0 @ (A[f] * np.where(np.arange(3) == k, r, 1)[:, None])
        rec.update(pos=pos, s=s, edited=True)
        c.dirty = True


# ---- pose rules: hands and feet stay, bones keep their length
def place_arm(rig, S, info, s, shoulder=None, wrist=None, turn=None):
    """re-solve one arm for a moved shoulder/wrist (f,3) and/or an elbow turned about the shoulder-wrist line (f,)"""
    u, l, h = (rig.ni[k + s] for k in ("upperarm_", "lowerarm_", "hand_"))
    s0, e0, w0 = rig.P[[u, l, h]]
    ru, rh = S[:, u, :3, :3].copy(), S[:, h, :3, :3]
    sp0, w1, eo = ru @ s0 + S[:, u, :3, 3], rh @ w0 + S[:, h, :3, 3], info[s]["elbow"]
    sp, w = sp0 if shoulder is None else shoulder, w1 if wrist is None else wrist
    L1, L2 = np.linalg.norm(e0 - s0), np.linalg.norm(w0 - e0)
    d = np.linalg.norm(w - sp, axis=1)
    x = (w - sp) / d[:, None]
    dd = np.clip(d, abs(L1 - L2) + 1e-6, L1 + L2 - 1e-6)
    a = (L1 * L1 - L2 * L2 + dd * dd) / (2 * dd)
    x0 = nrm(w1 - sp0)
    p = eo - sp0
    p = nrm(p - x0 * (p * x0).sum(1)[:, None])
    p = nrm(p - x * (p * x).sum(1)[:, None])
    if turn is not None:
        p = (rodrigues(x * turn[:, None]) @ p[..., None])[..., 0]
    e = sp + x * a[:, None] + p * np.sqrt(np.maximum(0, L1 * L1 - a * a))[:, None]
    ref = nrm(np.cross(e0 - s0, w0 - e0))
    if turn is not None:
        ru = rodrigues(x * turn[:, None]) @ ru
    ru2 = swing(ru @ (e0 - s0), e - sp, p) @ ru
    rl = swing(ru2 @ (w0 - e0), w - e, ru2 @ ref) @ ru2
    S[:, u, :3, :3], S[:, u, :3, 3] = ru2, sp - ru2 @ s0
    S[:, l, :3, :3], S[:, l, :3, 3] = rl, e - rl @ e0
    dw = w - w1
    for j, n in enumerate(rig.names):
        if j in rig.hand and n.endswith("_" + s):
            S[:, j, :3, 3] += dw
    ax = nrm(w - e)
    q0, q1 = rl @ ref, rh @ ref
    q0 = nrm(q0 - ax * (q0 * ax).sum(1)[:, None])
    q1 = nrm(q1 - ax * (q1 * ax).sum(1)[:, None])
    tw = np.unwrap(np.arctan2((ax * np.cross(q0, q1)).sum(1), (q0 * q1).sum(1)))
    tw += 2 * np.pi * np.rint((np.median(info[s]["twist"]) - np.median(tw)) / (2 * np.pi))
    info[s].update(axis=ax, twist=tw, elbow=e, short_mm=float(np.maximum(0, d - L1 - L2).max() * 1000))


class Torso:
    """how deep the upper arm (its lower half and the elbow side) sits inside the trunk alone, arm holes capped"""

    def __init__(self, rig, rest, T, W):
        arms = [j for j, n in enumerate(rig.names) if n[:-2] in ("upperarm", "lowerarm") or j in rig.hand]
        arm = W[:, arms].sum(1)
        tr = T[arm[T].mean(1) < .5]
        nx, seen = {}, {(a, b) for t in tr for a, b in ((t[0], t[1]), (t[1], t[2]), (t[2], t[0]))}
        for a, b in seen:
            if (b, a) not in seen:
                nx.setdefault(a, []).append(b)
        loops = []
        while nx:
            s = next(iter(nx))
            loop, x = [s], nx[s].pop()
            if not nx[s]:
                del nx[s]
            while x != s and x in nx:
                loop.append(x)
                y = nx[x].pop()
                if not nx[x]:
                    del nx[x]
                x = y
            loops.append(loop)
        self.tr, self.loops, self.ids = tr, loops, {}
        for sg, s in ((1, "l"), (-1, "r")):
            a, b = rig.P[rig.ni["upperarm_" + s]], rig.P[rig.ni["lowerarm_" + s]]
            al = (rest - a) @ (b - a) / ((b - a) ** 2).sum()
            self.ids[s] = np.flatnonzero((arm > .95) & (rest[:, 0] * sg > 0) & (al > .45))

    def depth(self, X, s):
        from scipy.spatial import cKDTree
        tr = self.tr
        t = X[tr]
        caps = [(X[l].mean(0), X[l[(i + 1) % len(l)]], X[l[i]]) for l in self.loops for i in range(len(l))]
        q = X[self.ids[s]]
        mids = np.concatenate([t.mean(1)] + [t[:, i] * .5 + t[:, j] * .3 + t[:, k] * .2 for i, j, k in ((0, 1, 2), (1, 2, 0), (2, 0, 1), (0, 2, 1))])
        nr = np.tile(np.cross(t[:, 1] - t[:, 0], t[:, 2] - t[:, 0]), (5, 1))
        d, k = cKDTree(mids).query(q)
        cand = np.flatnonzero(((q - mids[k]) * nr[k]).sum(1) < 0)
        shell = np.concatenate([t, np.array(caps).reshape(-1, 3, 3)]) if caps else t
        for i in np.array_split(cand[np.argsort(-d[cand])], max(1, len(cand) // 6)):       # deepest first, stop at the first inside
            if len(i):
                w = winding(q[i], shell) > .5
                if w.any():
                    return float(d[i][w].max())
        return 0.


def fit_arms(rig, told, tnew, P, S, info, log, limit=10, free=.008):
    """one constant, smallest outward elbow turn per clip and side: no deeper in the chest than the V5 clip was"""
    F = len(P)
    fs = np.unique(np.linspace(0, F - 1, min(F, 7)).astype(int))
    for s in "lr":
        was = max(told.depth(P[f], s) for f in fs)
        goal = max(was, free) + .002

        def worst(turn):
            S2 = S[fs].copy()
            i2 = {k: ({a: (b[fs] if isinstance(b, np.ndarray) else b) for a, b in v.items()} if isinstance(v, dict) else v) for k, v in info.items()}
            if turn:
                place_arm(rig, S2, i2, s, turn=np.full(len(fs), np.radians(turn)))
            Q = rig.skin(S2, i2)
            d = [tnew.depth(Q[i], s) for i in range(len(fs))]
            return max(d) - goal, max(d), Q
        e0, d0, _ = worst(0)
        if e0 <= .001:
            continue
        best = (e0, 0, d0)
        # outward: the elbow leaves the trunk; the sign is whichever of the two small turns frees it
        trial = {t: worst(t)[0] for t in (4, -4)}
        sg = min(trial, key=trial.get) // 4
        if trial[4 * sg] >= e0 - .0003:
            log.append(("arm_" + s, "in chest", round(d0 * 1000, 1), "a turn does not help"))
            continue
        for t in range(2, limit + 1, 2):
            e, d, _ = worst(sg * t)
            if e < best[0] - .0002:
                best = (e, sg * t, d)
            if e <= 0:
                break
        place_arm(rig, S, info, s, turn=np.full(F, np.radians(best[1])))
        log.append(("arm_" + s, "in chest", round(d0 * 1000, 1), "->", round(best[2] * 1000, 1), "was", round(was * 1000, 1), "turn", best[1]))


class Fitter:
    """everything the converter needs for one clip; built once per worker"""

    def __init__(self, rig, base, data):
        self.rig, self.data = rig, data
        self.cat = catalog((data / "parts.bin").read_bytes())
        T = np.array(base["triangles"]).reshape(-1, 3)
        hw = lambda W, t: W[t][:, :, rig.hand].sum((1, 2)) < 1.
        self.PT, self.QT = body_points(T, hw(rig.OW, T)), body_points(rig.T, hw(rig.VW, rig.T))
        self.told, self.tnew = Torso(rig, rig.O, T, rig.OW), Torso(rig, rig.V, rig.T, rig.VW)

    def __call__(self, key, acts, P, S, info):
        """-> V7 frames; writes the clip's changed equipment"""
        log = []
        fit_arms(self.rig, self.told, self.tnew, P, S, info, log)
        Q = self.rig.pose(P, S, info)
        c = Clip(self.data, key, self.cat)
        fit_pads(c, acts, P, Q, self.PT, self.QT, log)
        c.write()
        return Q, [" ".join(str(float(x) if isinstance(x, np.floating) else x) for x in r) for r in log]
