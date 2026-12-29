"""Fit a clip's supports and pose to body V7, after its skeleton was read back and before it is written.

The new body is a little thicker at the back and shins than the V5 body every clip was fitted to. Rules, by family:
  pads     the cushion a body part rests on gets thinner from its contact face (its mount and frame stay put), until the
           body sinks no deeper than it did in the V5 bundle, or SOFT where that was deeper still
  feet     a shin or foot inside a roller or mat moves out of it, the knee and hip follow
  held     a dumbbell or bar inside the thigh or trunk moves off it together with the hands
  mats     a trunk lying deeper in the mat than before is lifted, hands stay
  elbows   curls and extensions keep a bending elbow beside its shoulder instead of drifting in (ELBOWS)
  arms     an upper arm that enters the chest swings its elbow outward around the shoulder-wrist line; hands stay
The body itself is never resized.
"""
import json
import os
import re
import struct

import numpy as np

from app3d_body_v7 import joint, leg_to, nrm, place_arm, swing
from app3d_body_v7_motion import MOTIONS
from sweep_app3d_clashes import Part, catalog, records, winding

SOFT = .010                 # cushions give this much
MIN_LEFT = .55              # a cushion keeps at least this share of its thickness
CUSHION = 4                 # material of the upholstery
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
        self.added_targets = {}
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

    def part(self, i):
        r = self.recs[i]
        v, t = self.cat[r["pid"]]
        A, pos = self.rec_affine(r)
        return Part(f"rec{i}", v, t, A, pos, r["rgb"], r["mat"], "wgm")

    def named(self):
        """record -> name of the JSON object it redraws"""
        bx, out = self.boxes(), {}
        ob = []
        for o, v, M in self.objs:
            w = v @ M[0, :3, :3] + M[0, 3, :3]
            ob.append((base_name(o["name"]), w.min(0), w.max(0)))
        for i, (a, b) in enumerate(bx):
            e = [max(np.abs((a + b - lo - hi) / 2).max(), np.abs((b - a) - (hi - lo)).max() / 2) for _, lo, hi in ob]
            if e and min(e) < .015:
                out[i] = ob[int(np.argmin(e))][0]
        return out

    def write(self):
        if not self.dirty:
            return
        for o, _, M in self.objs:
            o["m"] = [round(float(x), 6) for x in M.ravel()] if np.ndim(o["m"][0]) == 0 else \
                [[round(float(x), 6) for x in f.ravel()] for f in M]
        tmp_j = self.jp.with_suffix(f".json.tmp.{os.getpid()}")
        tmp_j.write_text(json.dumps(self.raw, ensure_ascii=False, separators=(",", ":")))
        os.replace(tmp_j, self.jp)
        if self.blob:
            tmp_w = self.wp.with_suffix(f".wgm.tmp.{os.getpid()}")
            tmp_w.write_bytes(self.encode())
            os.replace(tmp_w, self.wp)

    def encode(self):
        """same layout as records(); edited or added records are written anew, the others byte for byte"""
        blob = self.blob
        frames = struct.unpack_from("<4sHH", blob)[1]
        off = 8 + 4 * frames
        head = bytearray(blob[:off])
        struct.pack_into("<H", head, 6, len(self.recs))
        out = [bytes(head)]
        for r in self.recs:
            added = r.get("added", False)
            if not added:
                flags, nf = struct.unpack_from("<BxH", blob, off + 6)
                size = 50 + (0 if nf < 2 else (nf - 1) * (6 + (0 if flags & 2 else 8) + (0 if flags & 1 else 6)))
            if not added and not r.get("edited"):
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
                base_fl = 0 if added else (flags & ~3)
                fl = base_fl | (2 if still(q, 32767) else 0) | (1 if still(s, 1e4) else 0)
                if added:
                    b = bytearray(struct.pack("<H3BBBxH10f", r["pid"], *r["rgb"], r["mat"], fl, n, *p[0], *q[0], *s[0]))
                else:
                    b = bytearray(blob[off:off + 50])
                    struct.pack_into("<H", b, 0, r["pid"])
                    struct.pack_into("<3BB", b, 2, *r["rgb"], r["mat"])
                    struct.pack_into("<BxH", b, 6, fl, n)
                    struct.pack_into("<10f", b, 10, *p[0], *q[0], *s[0])
                for x, k, on in ((p, 1e4, True), (q, 32767, not fl & 2), (s, 1e4, not fl & 1)):
                    if n > 1 and on:
                        d = np.diff(np.rint((x - x[0]) * k), axis=0)
                        assert np.abs(d).max() < 32767
                        b += d.astype("<i2").tobytes()
                out.append(bytes(b))
            if not added:
                off += size
        assert off == len(blob)
        return b"".join(out)

    def copy_parts_from(self, other, names, recolor=None):
        """append static/moving JSON objects and their matched .wgm records from another clip"""
        import copy
        recolor = recolor or {}
        want = set(names)
        existing = {o["name"] for o, _, _ in self.objs}
        if want <= existing:
            return
        # Match other's wgm records to the requested objects by bounding box (same criterion as pick()).
        obx = other.boxes()
        rec_indices = []
        rec_obj_name = {}
        for o, v, M in other.objs:
            if o["name"] not in want or o["name"] in existing:
                continue
            w = v @ M[0, :3, :3] + M[0, 3, :3]
            a, b = w.min(0), w.max(0)
            for i, (x, y) in enumerate(obx):
                if (np.abs((x + y - a - b) / 2) < .015).all() and (np.abs((y - x) - (b - a)) < .03).all():
                    if i not in rec_obj_name:
                        rec_indices.append(i)
                        rec_obj_name[i] = o["name"]
            oc = copy.deepcopy(o)
            idx = len(self.raw["objects"])
            self.raw["objects"].append(oc)
            self.objs.append((oc, v.copy(), M.copy()))
            self.added_targets[str(idx)] = oc["name"]
        self.raw["faces"] = sum(len(o.get("tris", [])) // 3 for o in self.raw["objects"])
        for i in rec_indices:
            r = other.recs[i]
            nm = rec_obj_name[i]
            rgb, mat = recolor.get(nm, (r["rgb"], r["mat"]))
            self.recs.append(dict(
                pid=r["pid"], rgb=tuple(rgb), mat=int(mat),
                pos=r["pos"].copy(), q=r["q"].copy(), s=r["s"].copy(),
                added=True,
            ))
        self.dirty = True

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
    named = c.named()
    todo = [(o["name"], v, np.asarray(o["tris"], int).reshape(-1, 3), M) for o, v, M in c.objs if PAD.match(base_name(o["name"]))]
    for i, r in enumerate(c.recs):                                         # cushions drawn without a matching object
        e = np.sort(boxes[i][1] - boxes[i][0])
        if r["mat"] == CUSHION and i not in named and e[0] > .03 and e[1] > .16 and e[2] > .22:
            v, t = c.cat[r["pid"]]
            A, pos = c.rec_affine(r)
            M = np.tile(np.eye(4), (len(pos), 1, 1))
            M[:, :3, :3], M[:, 3, :3] = A, pos
            todo.append((f"cushion{i}", v, np.asarray(t, int).reshape(-1, 3), M))
    for name, v, tri, M in todo:
        w = v @ M[0, :3, :3] + M[0, 3, :3]
        lo, hi = w.min(0), w.max(0)
        # contact face axis: the mesh axis its largest flat area looks along
        x = v @ M[0, :3, :3]
        nr = np.cross(x[tri[:, 1]] - x[tri[:, 0]], x[tri[:, 2]] - x[tri[:, 0]])
        ar = np.linalg.norm(nr, axis=1)
        u = nr / np.maximum(ar, 1e-15)[:, None]
        k = max(range(0, len(u), max(1, len(u) // 200)), key=lambda i: (ar * (np.abs(u @ u[i]) > .985)).sum())
        sel = np.abs(u @ u[k]) > .985
        n0 = ((u[sel] * np.sign(u[sel] @ u[k])[:, None]) * ar[sel, None]).sum(0)
        n0 /= np.linalg.norm(n0)
        mem = [i for i, (a, b) in enumerate(boxes) if (np.abs((a + b) / 2 - (lo + hi) / 2) < .02).all() and (np.abs((b - a) - (hi - lo)) < .035).all()]
        if name.startswith("cushion") and any((lo > g["lo"] - .02).all() and (hi < g["hi"] + .02).all() for g in G if g["members"]):
            continue                                                       # a layer of one already there
        if name.startswith("cushion"):                                      # an object that no longer matches its drawn part
            G = [g for g in G if g["members"] or np.abs((g["lo"] + g["hi"] - lo - hi) / 2).max() > .10]
        G.append(dict(name=name, n0=n0, lo=lo, hi=hi, w=w, M=M, members=mem, boxes=boxes, flat=ar[sel].sum() / ar.sum()))
    return G


def body_points(T, keep):
    """vertices, edge middles and face centres of the faces kept, as weights over vertices"""
    T = T[keep]
    return np.concatenate([np.stack([T[:, i], T[:, i], T[:, i]], 1) for i in range(3)] + [np.stack([T[:, i], T[:, (i + 1) % 3], T[:, (i + 1) % 3]], 1) for i in range(3)] + [T])


ON_PAD = ("trunk", "thigh", "leg", "arm", "fore", "head")


def finish_pads(c, acts, P, Q, bo, bn, log):
    """the edges of a cushion are round and a back is not flat: check the real depth and take the rest off the cushion"""
    F = len(P)
    fr = np.rint(np.interp(acts, c.acts, np.arange(c.n))).astype(int)
    fs = np.unique(np.linspace(0, F - 1, min(F, 13)).astype(int))
    for g in pad_groups(c):
        if not g["members"]:
            continue
        size = [np.prod(c.boxes()[i][1] - c.boxes()[i][0]) for i in g["members"]]
        i = g["members"][int(np.argmax(size))]
        part = c.part(i)
        old = max(contact(part, fr[f], bo, P[f], ON_PAD)[0] for f in fs)
        th0 = None
        first = None
        for _ in range(4):
            d, push, rg = max((contact(part, fr[f], bn, Q[f], ON_PAD) for f in fs), key=lambda x: x[0])
            first = first or d
            e = d - max(min(old, .012), SOFT - .003)                       # also where the V5 body already sank deep
            if e < .0015 or old > .045:
                break
            M = g["M"]
            n = g["n0"]
            a = np.eye(3)[np.argmin(np.abs(n))]
            u = nrm(np.cross(n, a))
            E = np.stack([u, np.cross(n, u), n])
            w = g["w"] @ E.T
            lo, hi = w.min(0), w.max(0)
            th = hi[2] - lo[2]
            th0 = th0 or th
            mid = np.mean([(Q[f][bn.T[np.isin(bn.treg, ("trunk", "thigh"))]].mean((0, 1)) - M[min(fr[f], len(M) - 1), 3, :3]) for f in fs], 0)
            side = 1 if mid @ (np.linalg.inv(M[0, :3, :3]) @ M[min(fr[fs[len(fs) // 2]], len(M) - 1), :3, :3]).T @ n > (w.mean(0)[2] - M[0, 3, :3] @ n) else -1
            r = max((th - e * 1.05) / th, 1 - .25)
            if th * r < .5 * th0 or th > .16 or th < .015:
                break
            squeeze(c, g, E, lo[2] if side > 0 else hi[2], r, lo, hi)
            g = next((x for x in pad_groups(c) if x["name"] == g["name"]), None)
            part = c.part(i)
            if g is None:
                d = max(contact(part, fr[f], bn, Q[f], ON_PAD)[0] for f in fs)
                break
        if th0:
            log.append((g["name"], "true", round(first * 1000, 1), "->", round(d * 1000, 1), "was", round(old * 1000, 1)))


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


# ---- true contact depth
class Body:
    """surface points of one body, without its hands"""

    def __init__(self, rig, T, W, names):
        self.T = T
        dom = W.argmax(1)
        self.reg = np.array([region(names[j]) for j in dom])
        k = self.reg[T]
        self.treg = np.where(k[:, 0] == k[:, 1], k[:, 0], k[:, 2])
        rng = np.random.default_rng(3)
        n = 5
        u, v = rng.random((2, len(T), n))
        f = u + v > 1
        u[f], v[f] = 1 - u[f], 1 - v[f]
        self.u, self.v, self.n = u, v, n

    def sample(self, X):
        t = X[self.T]
        q = t[:, None, 0] + (t[:, None, 1] - t[:, None, 0]) * self.u[..., None] + (t[:, None, 2] - t[:, None, 0]) * self.v[..., None]
        nr = nrm(np.cross(t[:, 1] - t[:, 0], t[:, 2] - t[:, 0]))
        return q.reshape(-1, 3), np.repeat(nr, self.n, 0), np.repeat(self.treg, self.n), t


def region(name):
    n = name.rsplit("_", 1)[0] if name[-2:] in ("_l", "_r") else name
    return {"calf": "leg", "foot": "leg", "ball": "leg", "thigh": "thigh", "upperarm": "arm", "lowerarm": "fore", "head": "head", "neck_01": "head",
            "pelvis": "trunk", "clavicle": "trunk"}.get(n, "trunk" if n.startswith("spine") else "hand")


def contact(part, f, body, X, regs):
    """deepest contact of the body regions with a part: (depth, push that takes the body out, region)"""
    from scipy.spatial import cKDTree
    lo, hi = part.box(f)
    q, nr, rg, tri = body.sample(X)
    m = np.isin(rg, regs) & (q > lo).all(1) & (q < hi).all(1)
    best = (0., np.zeros(3), "")
    if m.any():
        pts = q[m]
        d = part.inside_depth(f, pts)
        i = int(d.argmax())
        if d[i] > best[0]:
            loc = part.to_local(f, pts[i:i + 1])
            _, k = part.tree.query(loc)
            best = (float(d[i]), part.world(f, part.samples[k])[0] - pts[i], str(rg[m][i]))
    mm = np.isin(rg, regs)
    ws = part.world(f, part.samples[::2])
    a, b = q[mm].min(0), q[mm].max(0)
    ws = ws[((ws > a) & (ws < b)).all(1)]
    if len(ws):
        dist, k = cKDTree(q[mm]).query(ws)
        c = (np.einsum("ij,ij->i", ws - q[mm][k], nr[mm][k]) < 0) & (dist > max(best[0], .002))
        if c.any():
            o = np.argsort(-dist[c])
            wsc, dc, kc = ws[c][o], dist[c][o], k[c][o]
            for j in range(0, len(o), 12):
                w = winding(wsc[j:j + 12], tri) > .5
                if w.any():
                    j += int(np.flatnonzero(w)[0])
                    return float(dc[j]), wsc[j] - q[mm][kc[j]], str(rg[mm][kc[j]])
    return best


# ---- pose rules
FOOTREST = re.compile(r".*(roller|instep|floor_mat|rubber_mat|kneeling_pad)(_[lr])?$|mat$")
WEIGHT = re.compile(r".*(dumbbell|barbell|rubber_hex|kettlebell|hex_head).*|(ez_|curl_)?(bar|shaft)$")


def follow(c, i):
    """records that keep their distance to record i through the whole clip (one rigid object)"""
    n = c.n
    up = lambda r: np.repeat(r["pos"], n, 0) if len(r["pos"]) == 1 else r["pos"]
    a = up(c.recs[i])
    return [j for j, r in enumerate(c.recs) if len(r["pos"]) > 1 and np.ptp(np.linalg.norm(up(r) - a, axis=1)) < .0015
            and np.ptp(up(r) - a, axis=0).max() < .9]


def fit_free(rig, c, acts, P, S, info, bo, bn, log, limit=.045):
    """feet, held weights and mats: one fixed direction per family and the smallest constant distance that clears the
    contact (or brings it back to what the V5 clip had); a move that does not help is dropped"""
    F = len(P)
    fr = np.rint(np.interp(acts, c.acts, np.arange(c.n))).astype(int)
    fs = np.unique(np.linspace(0, F - 1, min(F, 17)).astype(int))
    name = c.named()

    def frames(S, info):
        i2 = {k: ({a: (b[fs] if isinstance(b, np.ndarray) else b) for a, b in v.items()} if isinstance(v, dict) else b0(v, fs)) for k, v in info.items()}
        return rig.pose(P[fs], S[fs].copy(), i2)
    Q, done = frames(S, info), set()
    for i, n in sorted(name.items()):
        r = c.recs[i]
        foot, held = bool(FOOTREST.match(n)), bool(WEIGHT.match(n))
        if held and len(r["pos"]) == 1:                                     # a still weight counts only in a hand
            b = c.part(i).box(0)
            held = max(b[1] - b[0]) < .3 and min(np.linalg.norm(joint(rig, S[:1], "hand_" + s)[0] - (b[0] + b[1]) / 2) for s in "lr") < .20
        if not (foot or held) or i in done:
            continue
        mat = "mat" in n or "kneeling" in n
        regs = ("leg", "trunk", "head", "arm", "thigh") if mat else ("leg",) if foot else ("thigh", "trunk", "leg")
        part = c.part(i)
        if part.ext.min() < .0015:
            continue
        deep = lambda part, Q: max(((*contact(part, fr[f], bn, Q[j], regs), j) for j, f in enumerate(fs)), key=lambda x: x[0])
        d0, _, rg, w = deep(part, Q)
        if d0 < .0075:
            continue
        old = max(contact(part, fr[f], bo, P[f], regs)[0] for f in fs)
        lim = max(old, .005) + .001
        small = held and part.ext.max() <= .6
        if small:                                                           # a dumbbell in the thigh was wrong before, too
            lim = min(lim, .010)
        if d0 < lim + .0015 or old > (.065 if small else .045):
            continue
        if foot and not mat:                                                # once a foot has to move, it moves clear
            lim = .006
        f = fs[w]
        lo, hi = part.box(fr[f])
        mid, long = (lo + hi) / 2, part.ext.max() > .6
        hands = {s: joint(rig, S, "hand_" + s) for s in "lr"}
        sides = "lr"
        pts, _, prg, _ = bn.sample(Q[w])
        pts = pts[prg == rg]
        near = pts[np.linalg.norm(np.maximum(np.maximum(lo - pts, pts - hi), 0), axis=1) < .05]
        axis = np.eye(3)[int(np.argmax(hi - lo))]
        whole = mat and max(contact(part, fr[g], bn, Q[j], ("trunk", "head", "arm"))[0] for j, g in enumerate(fs)) > .006
        if len(near) < 3:
            continue
        if mat:
            u = np.array([0, 0, 1.])
        elif foot:                                                          # square off the roller, toward the shin
            if (hi - lo)[0] < .3 and abs(mid[0]) > .05:
                sides = "l" if mid[0] > 0 else "r"
                near = near[near[:, 0] * mid[0] > 0]
            u = near.mean(0) - mid
            u = nrm(u - axis * (u @ axis))
            if u[2] < 0 and min(bn.sample(q)[0][bn.sample(q)[2] == "leg", 2].min() for q in Q) < .03:
                u = nrm(u * [1, 1, 0])                                      # a foot on the floor stays above it
        elif long:                                                          # a bar moves off the body, never along itself
            u = mid - near.mean(0)
            u[0] = 0
            u = nrm(u)
        else:                                                               # dumbbells are held a little wider
            sides = min("lr", key=lambda s: np.linalg.norm(hands[s][f] - mid))
            u = np.array([1. if sides == "l" else -1., 0, 0])
        keep = (S.copy(), {k: (dict(v) if isinstance(v, dict) else v) for k, v in info.items()}, [dict(x) for x in c.recs], list(c.objs), c.dirty)
        obj = (follow(c, i) if len(r["pos"]) > 1 else [j for j, x in enumerate(c.recs) if len(x["pos"]) == 1 and WEIGHT.match(name.get(j, "")) or j == i]) if held else []
        if held and not long:
            obj = [j for j in obj if np.linalg.norm(c.recs[j]["pos"][0] - r["pos"][0]) < .35]
        ojs = [k for k, x in enumerate(c.objs) if held and (len(x[2]) > 1) == (len(r["pos"]) > 1) and WEIGHT.match(base_name(x[0]["name"])) and np.linalg.norm(o_mid(x) - (part.box(0)[0] + part.box(0)[1]) / 2) < (3 if long else .35)]

        def restore():
            S[:] = keep[0]
            for k, v in keep[1].items():
                info[k] = dict(v) if isinstance(v, dict) else v
            c.recs[:], c.objs[:], c.dirty = [dict(x) for x in keep[2]], list(keep[3]), keep[4]

        def apply(m):
            restore()
            step = u * m
            if held:
                c.rigid(obj, ojs, np.eye(3), step)
                for s in sides:
                    place_arm(rig, S, info, s, wrist=hands[s] + step)
            elif not whole:
                turn = np.linalg.inv(part.at(fr[f])[0]) @ part.A[np.minimum(fr, part.nf() - 1)]          # with a moving roller
                for s in sides:
                    leg_to(rig, S, s, joint(rig, S, "foot_" + s) + (step @ turn))
            else:
                S[:, :, :3, 3] += step
                for s in "lr":
                    info[s]["elbow"] = info[s]["elbow"] + step
                    place_arm(rig, S, info, s, wrist=hands[s])
            q = frames(S, info)
            return deep(c.part(i) if held else part, q)[0], q
        best = (d0, 0., Q)
        if mat:                                                             # flat: lie exactly as high as the V5 body lay
            use = ("trunk", "head", "arm") if whole else ("leg",)
            low = lambda body, X: min(body.sample(x)[0][np.isin(body.sample(x)[2], use), 2].min() for x in X)
            m = min(low(bo, P[fs]) - low(bn, Q), limit)
            if m > .002:
                d, q = apply(m)
                Q = q
                log.append((n, "lifted", round(m * 1000, 1), "depth", round(d0 * 1000, 1), "->", round(d * 1000, 1), "was", round(old * 1000, 1)))
            continue
        for m in np.arange(.004, (.024 if small else limit) + .001, .004):
            d, q = apply(m)
            if d < best[0] - .0005:
                best = (d, m, q)
            if d <= lim or d > best[0] + .012:
                break
        gain = d0 - best[0]
        if best[1] == 0 or gain < .003 or gain < .35 * best[1]:
            restore()
            log.append((n, round(d0 * 1000, 1), "was", round(old * 1000, 1), "left as is"))
            continue
        apply(best[1])
        Q = best[2]
        done |= set(obj) if long and best[0] <= lim else set()
        log.append((n, "held" if held else "feet/body", round(d0 * 1000, 1), "->", round(best[0] * 1000, 1), "was", round(old * 1000, 1), "moved", (u * best[1] * 1000).round(1).tolist()))


def fit_belt(c, acts, P, Q, bo, bn, log):
    """a belt goes around the hips: its loop takes the new hips' width and depth, its buckle and chain follow the front"""
    from scipy.spatial.transform import Rotation
    band = c.pick("hip_belt_band")
    if not band:
        return
    lo, hi = np.min([c.boxes()[i][0] for i in band], 0), np.max([c.boxes()[i][1] for i in band], 0)

    def girth(body, X):
        q, _, rg, _ = body.sample(X)
        q = q[np.isin(rg, ("trunk", "thigh")) & (q[:, 2] > lo[2]) & (q[:, 2] < hi[2])]
        return q[:, :2].min(0), q[:, :2].max(0)
    (a0, b0_), (a1, b1) = girth(bo, P[0]), girth(bn, Q[0])
    k = np.maximum((b1 - a1) / (b0_ - a0), 1.) + .08
    mid0, mid1 = (a0 + b0_) / 2, (a1 + b1) / 2
    for i in band:
        r = c.recs[i]
        R = Rotation.from_quat(r["q"]).as_matrix()
        v = c.cat[r["pid"]][0]
        m = (v.max(0) + v.min(0)) / 2
        ax = [int(np.abs(R[0][w]).argmax()) for w in (0, 1)]              # mesh axes lying along world x and y
        s, pos = r["s"].copy(), r["pos"].copy()
        old = pos + np.einsum("fij,fj->fi", R, r["s"] * m)
        for w in (0, 1):
            s[:, ax[w]] *= k[w]
        d = np.array([0, (mid1 - mid0)[1], 0])
        new = old + np.einsum("fij,j->fi", R @ R[0].T, d)
        r.update(s=s, pos=new - np.einsum("fij,fj->fi", R, s * m), edited=True)
    c.dirty = True
    front = np.array([0, (mid1 - mid0)[1] - (hi[1] - lo[1]) / 2 * (k[1] - 1), 0])
    buckle = c.pick("belt_buckle.001", lo=(-.03, -.12, .92), hi=(.03, -.08, .985))
    c.rigid([i for i in buckle if i not in band], [], np.eye(3), front)
    log.append(("belt", "loop x%.2f y%.2f" % tuple(k), "front", round(float(front[1]) * 1000, 1)))


def b0(v, fs):
    return v[fs] if isinstance(v, np.ndarray) else v


def o_mid(x):
    o, v, M = x
    w = v @ M[0, :3, :3] + M[0, 3, :3]
    return (w.min(0) + w.max(0)) / 2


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


# Biceps and triceps clips: how far outside (+) the shoulder joint the elbow of a bending arm belongs, in metres.
# The source motion pulls the elbows in as the arms bend (5-13 cm inside the shoulders, partly inside the trunk).
BESIDE, OVERHEAD, ON_PREACHER = .03, -.015, -.045     # hanging arms; over the head or lying, a little inside the shoulders; on a preacher pad
ELBOWS = {
    **dict.fromkeys(("cable_curl_ez", "cable_tower~h=low~g=rope~p=up",
                     "cable_curl_single", "barbell_biceps_curl", "ez_biceps_curl", "reverse_curl", "zottman_curl", "drag_curl", "cable_drag_curl",
                     "dumbbell_drag_curl", "hammer_curl", "alternating_hammer_curl", "single_arm_hammer_curl", "dumbbell_curl",
                     "alternating_dumbbell_curl", "single_arm_dumbbell_curl", "dumbbell_reverse_curl", "reverse_grip_pushdown",
                     "close_grip_bench_press", "smith_close_grip_bench_press",
                     "single_arm_dumbbell_kickback", "kickback_dumbbell", "dumbbell_seated_kickback", "incline_hammer_curl"), BESIDE),
    **dict.fromkeys(("cable_overhead_extension", "rope_overhead_extension", "ez_lying_extension",
                     "skullcrusher_barbell", "skullcrusher_dumbbell", "jm_press"), OVERHEAD),
    "preacher_machine": ON_PREACHER,
    # presses, pulls and rows whose elbows cut into the ribs
    "arnold_press": 0.05, "lat_pulldown~g=d": 0.03, "landmine_press": 0.03, "landmine_shoulder_press": 0.03,
    "tbar_row_landmine": 0.05, "chest_supported_dumbbell_row": 0.03, "inverted_row": 0.05, "assisted_chin_up": 0.03,
    "cable_tower~h=low~g=d~p=overhead_ext": .02,                # one arm: clear of the head
}

# The same for arms that only hold on (or turn) at a constant bend.
ELBOWS_STILL = {
    "leg_extension": 0.07, "standing_leg_curl": 0.03, "nordic_curl": 0.03,
    "standing_calf": 0.03, "cable_er_both": 0.07, "cable_er_single": 0.05,
    "captain_chair_leg_raise": 0.05, "captain_chair_knee_raise": 0.05,
}


def elbows_beside(rig, target, S, info, log, still=False):
    """swing each bending elbow outward about its shoulder-wrist line; the shoulder and the hand stay where they are"""
    P = {s: joint(rig, S, "upperarm_" + s) for s in "lr"}
    across = nrm(P["l"] - P["r"])
    turns = np.radians(np.arange(0, 91, 1.))
    for s, sg in (("l", 1), ("r", -1)):
        out, x = across * sg, joint(rig, S, "hand_" + s) - P[s]
        reach = np.linalg.norm(x, axis=1)
        if np.ptp(reach) < .1 and not still:       # a resting arm
            continue
        x, e = nrm(x), info[s]["elbow"] - P[s]
        along = (e * x).sum(1)[:, None] * x
        p = e - along
        q = np.cross(x, p)
        now = (e * out).sum(1)
        side = (q * out).sum(1)
        way = 1. if side.sum() >= 0 else -1.                  # one direction per arm: choosing per frame made the elbow jump
        lat = (along * out).sum(1)[:, None] + (p * out).sum(1)[:, None] * np.cos(turns) + way * side[:, None] * np.sin(turns)
        # a nearly straight arm gains nothing from a turn, so the turn fades out there by itself and the motion stays smooth
        cost = (np.minimum(lat - target, 0) / .015) ** 2 + (turns / np.radians(45)) ** 2
        turn = turns[cost.argmin(1)] * way
        if len(turn) > 8:
            k = np.exp(-.5 * (np.arange(-6, 7) / 2.5) ** 2)
            turn = np.convolve(np.pad(turn, 6, mode="reflect", reflect_type="odd"), k / k.sum(), "valid")
        place_arm(rig, S, info, s, turn=turn)
        after = ((info[s]["elbow"] - P[s]) * out).sum(1)
        log.append(("arm_" + s, "elbow beside shoulder", round(now.min() * 1000, 1), "->", round(after.min() * 1000, 1),
                    "turn", round(float(np.degrees(np.abs(turn).max())), 1)))


class Fitter:
    """everything the converter needs for one clip; built once per worker"""

    def __init__(self, rig, base, data):
        self.rig, self.data = rig, data
        self.cat = catalog((data / "parts.bin").read_bytes())
        T = np.array(base["triangles"]).reshape(-1, 3)
        hw = lambda W, t: W[t][:, :, rig.hand].sum((1, 2)) < 1.
        self.PT, self.QT = body_points(T, hw(rig.OW, T)), body_points(rig.T, hw(rig.VW, rig.T))
        self.bo, self.bn = Body(rig, T, rig.OW, rig.names), Body(rig, rig.T, rig.VW, rig.names)
        self.told, self.tnew = Torso(rig, rig.O, T, rig.OW), Torso(rig, rig.V, rig.T, rig.VW)

    def __call__(self, key, acts, P, S, info):
        """-> V7 frames; writes the clip's changed equipment"""
        log = []
        c = Clip(self.data, key, self.cat)
        if key in MOTIONS:
            P, S, info = MOTIONS[key](self.rig, c, acts, P, S, info)
            log.append((key, "motion corrected"))
        fit_free(self.rig, c, acts, P, S, info, self.bo, self.bn, log)
        if key in ELBOWS:
            elbows_beside(self.rig, ELBOWS[key], S, info, log)
        elif key in ELBOWS_STILL:
            elbows_beside(self.rig, ELBOWS_STILL[key], S, info, log, still=True)
        fit_arms(self.rig, self.told, self.tnew, P, S, info, log)
        Q = self.rig.pose(P, S, info)
        fit_pads(c, acts, P, Q, self.PT, self.QT, log)
        fit_belt(c, acts, P, Q, self.bo, self.bn, log)
        finish_pads(c, acts, P, Q, self.bo, self.bn, log)
        c.write()
        self.last_overlay = (c.added_targets, len(c.recs)) if c.added_targets else None
        return Q, [" ".join(str(float(x) if isinstance(x, np.floating) else x) for x in r) for r in log]
