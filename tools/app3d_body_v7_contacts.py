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

from app3d_body_v7 import nrm, place_arm, swing
from app3d_body_v7_motion import MOTIONS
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
        """same layout as records(); edited records are written anew, the others byte for byte"""
        blob = self.blob
        off = 8 + 4 * struct.unpack_from("<4sHH", blob)[1]
        out = [blob[:off]]
        for r in self.recs:
            flags, nf = struct.unpack_from("<BxH", blob, off + 6)
            size = 50 + (0 if nf < 2 else (nf - 1) * (6 + (0 if flags & 2 else 8) + (0 if flags & 1 else 6)))
            if not r.get("edited"):
                out.append(blob[off:off + size])
            else:
                p, q, s = r["pos"], r["q"].copy(), r["s"]
                for f in range(1, len(q)):
                    if q[f] @ q[f - 1] < 0:
                        q[f] *= -1
                still = lambda x, k: len(x) < 2 or np.ptp(np.rint((x - x[0]) * k), 0).max() == 0
                if still(p, 1e4) and still(q, 32767) and still(s, 1e4):
                    p, q, s = p[:1], q[:1], s[:1]
                n = len(p)
                fl = (flags & ~3) | (2 if still(q, 32767) else 0) | (1 if still(s, 1e4) else 0)
                b = bytearray(blob[off:off + 50])
                struct.pack_into("<BxH", b, 6, fl, n)
                struct.pack_into("<10f", b, 10, *p[0], *q[0], *s[0])
                for x, k, on in ((p, 1e4, True), (q, 32767, not fl & 2), (s, 1e4, not fl & 1)):
                    if n > 1 and on:
                        d = np.diff(np.rint((x - x[0]) * k), axis=0)
                        assert np.abs(d).max() < 32767
                        b += d.astype("<i2").tobytes()
                out.append(bytes(b))
            off += size
        assert off == len(blob)
        return b"".join(out)

    # ---- editing by region
    def boxes(self):
        out = []
        for r in self.recs:
            A, t = self.rec_affine(r)
            w = self.cat[r["pid"]][0] @ A[0] + t[0]
            out.append((w.min(0), w.max(0)))
        return out

    def pick(self, *names, lo=None, hi=None):
        """records redrawing the named JSON objects plus every record inside the box lo..hi (frame 0)"""
        bx = self.boxes()
        got = set()
        for o, v, M in self.objs:
            if o["name"] in names:
                w = v @ M[0, :3, :3] + M[0, 3, :3]
                a, b = w.min(0), w.max(0)
                got |= {i for i, (x, y) in enumerate(bx) if (np.abs((x + y - a - b) / 2) < .015).all() and (np.abs((y - x) - (b - a)) < .03).all()}
        if lo is not None:
            got |= {i for i, (x, y) in enumerate(bx) if (x > np.array(lo)).all() and (y < np.array(hi)).all()}
        return sorted(got)

    def objects(self, *names):
        return [i for i, (o, _, _) in enumerate(self.objs) if o["name"] in names]

    def rigid(self, recs, objs, R, t):
        """move parts by x -> R x + t; R (3,3) or (f,3,3), t (3,) or (f,3)"""
        from scipy.spatial.transform import Rotation
        R, t = np.asarray(R, float), np.asarray(t, float)
        n = self.n if R.ndim == 3 or t.ndim == 2 else 1
        for i in recs:
            r = self.recs[i]
            k = max(n, len(r["pos"]))
            up = lambda x: np.repeat(x, k, 0) if len(x) == 1 and k > 1 else x
            pos, q, s = up(r["pos"]), up(r["q"]), up(r["s"])
            Rk, tk = np.broadcast_to(R, (k, 3, 3)).copy(), np.broadcast_to(t, (k, 3))
            r.update(pos=np.einsum("fij,fj->fi", Rk, pos) + tk, q=(Rotation.from_matrix(Rk) * Rotation.from_quat(q)).as_quat(), s=s.copy(), edited=True)
        for i in objs:
            o, v, M = self.objs[i]
            k = max(n, len(M))
            M = np.repeat(M, k, 0) if len(M) == 1 and k > 1 else M.copy()
            Rk, tk = np.broadcast_to(R, (k, 3, 3)).copy(), np.broadcast_to(t, (k, 3))
            M[:, :3, :3] = M[:, :3, :3] @ Rk.transpose(0, 2, 1)
            M[:, 3, :3] = np.einsum("fij,fj->fi", Rk, M[:, 3, :3]) + tk
            self.objs[i] = (o, v, M)
        self.dirty = True

    def aim(self, i, B, near=None):
        """turn and stretch a long part so its far end goes to B (3,) or (f,3); its near end (the one farther from B) stays"""
        from scipy.spatial.transform import Rotation
        r = self.recs[i]
        v = self.cat[r["pid"]][0]
        A, t = self.rec_affine(r)
        ex = np.ptp(v, 0) * np.abs(r["s"][0])
        k = int(ex.argmax())
        m = (v.max(0) + v.min(0)) / 2
        e0, e1 = m.copy(), m.copy()
        e0[k], e1[k] = v[:, k].min(), v[:, k].max()
        w0, w1 = e0 @ A[0] + t[0], e1 @ A[0] + t[0]
        B = np.atleast_2d(np.asarray(B, float))
        if near is not None and np.linalg.norm(w1 - near) < np.linalg.norm(w0 - near) or \
                near is None and np.linalg.norm(w0 - B[0]) < np.linalg.norm(w1 - B[0]):
            w0, w1, e0 = w1, w0, e1
        d0 = np.broadcast_to(w1 - w0, B.shape)
        d1 = B - w0
        Rr = swing(d0, d1, np.broadcast_to([0., 0, 1], B.shape))
        n = len(B)
        q = (Rotation.from_matrix(Rr) * Rotation.from_quat(np.repeat(r["q"][:1], n, 0))).as_quat()
        s = np.repeat(r["s"][:1], n, 0)
        s[:, k] *= np.linalg.norm(d1, axis=1) / np.linalg.norm(d0, axis=1)
        R2 = Rotation.from_quat(q).as_matrix()
        r.update(q=q, s=s, pos=w0 - np.einsum("fij,fj->fi", R2, s * e0), edited=True)
        self.dirty = True

    def hold(self, i):
        """forget a part's motion: it stays as in frame 0"""
        r = self.recs[i]
        r.update(pos=r["pos"][:1], q=r["q"][:1], s=r["s"][:1], edited=True)

    def ends(self, i):
        """frame-0 end points of a long part"""
        r = self.recs[i]
        v = self.cat[r["pid"]][0]
        A, t = self.rec_affine(r)
        k = int((np.ptp(v, 0) * np.abs(r["s"][0])).argmax())
        e = np.tile((v.max(0) + v.min(0)) / 2, (2, 1))
        e[0, k], e[1, k] = v[:, k].min(), v[:, k].max()
        return e @ A[0] + t[0]

    def stand(self, i, a, b):
        """lay a long part from a to b"""
        e = self.ends(i)
        self.rigid([i], [], np.eye(3), np.asarray(a, float) - e[0])
        self.recs[i].update(pos=self.recs[i]["pos"][:1], q=self.recs[i]["q"][:1], s=self.recs[i]["s"][:1])
        self.aim(i, np.asarray(b, float), near=np.asarray(a, float))

    def resample(self, u, recs=None, objs=None):
        """play moving parts at clip positions u (0..1 per frame); past the ends the motion goes on at its last rate"""
        from scipy.spatial.transform import Rotation
        n = self.n
        x = np.clip(np.asarray(u) * (n - 1), 0, None)
        i = np.minimum(x.astype(int), n - 2)
        f = (x - i)[:, None]
        for j, r in enumerate(self.recs):
            if (recs is None or j in recs) and len(r["pos"]) > 1:
                p, s = r["pos"], r["s"]
                q0, q1 = Rotation.from_quat(r["q"][i]), Rotation.from_quat(r["q"][i + 1])
                w = (q1 * q0.inv()).as_rotvec()
                q = (Rotation.from_rotvec(w * f) * q0).as_quat()
                new = p[i] * (1 - f) + p[i + 1] * f
                for k in np.flatnonzero(np.linalg.norm(w, axis=1) > 2e-3):     # a turning part runs on its arc
                    R = Rotation.from_rotvec(w[k]).as_matrix()
                    c = np.linalg.pinv(np.eye(3) - R, rcond=1e-6) @ (p[i[k] + 1] - R @ p[i[k]])
                    ax = w[k] / np.linalg.norm(w[k])
                    if np.linalg.norm(p[i[k]] - c) < 3:
                        new[k] = Rotation.from_rotvec(w[k] * f[k]).as_matrix() @ (p[i[k]] - c) + c + ax * (ax @ (p[i[k] + 1] - p[i[k]])) * f[k]
                r.update(pos=new, s=s[i] * (1 - f) + s[i + 1] * f, q=q, edited=True)
        for j, (o, v, M) in enumerate(self.objs):
            if (objs is None or j in objs) and len(M) > 1:
                self.objs[j] = (o, v, M[i] * (1 - f[..., None]) + M[i + 1] * f[..., None])
        self.dirty = True

    def hide(self, recs, objs=()):
        for i in recs:
            r = self.recs[i]
            r.update(pos=r["pos"][:1] * 0, q=r["q"][:1], s=np.full((1, 3), 1e-7), edited=True)
        for i in objs:
            o, v, M = self.objs[i]
            M = M[:1].copy()
            M[:, :3, :3] *= 1e-7
            M[:, 3, :3] = 0
            self.objs[i] = (o, v, M)
        self.dirty = True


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


# ---- pose rules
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
        c = Clip(self.data, key, self.cat)
        if key in MOTIONS:
            P, S, info = MOTIONS[key](self.rig, c, acts, P, S, info)
            log.append((key, "motion corrected"))
        fit_arms(self.rig, self.told, self.tnew, P, S, info, log)
        Q = self.rig.pose(P, S, info)
        fit_pads(c, acts, P, Q, self.PT, self.QT, log)
        c.write()
        return Q, [" ".join(str(float(x) if isinstance(x, np.floating) else x) for x in r) for r in log]
