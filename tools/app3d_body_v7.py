"""Put the approved body (V7) on the motion of a finished V5 bundle.

The bundle stores one baked V5 body (1401 vertices) per frame and no bones. The skeleton is read back from those
vertices, so whatever an earlier pipeline step did to a clip is carried over and no second motion source is needed.
V7 (tools/viewer3d/body_v7.json) is then posed with the converter's own formula - linear blending, dual quaternions
on the arms - plus two changes of its own: the forearm shares the wrist's twist along its whole length, and the knee
blends rotations too. Hands and fingers are copied point for point, so every grip stays what the bundle had.

Nothing here resizes the body: no push-out, no volume rescale, no bone stretch.
"""
import json
import struct
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parents[1]
BODY = REPO / "tools/viewer3d/body_v7.json"
TWIST = ((0, .05, .26, .67, .78, 1), (0, .08, .42, .65, .78 * .78 * (3 - 2 * .78), 1))   # elbow..wrist -> share of twist
SIDES = "lr"
FINGERS = ("index", "middl", "ring_", "pinky", "thumb")


def nrm(v):
    return v / np.maximum(np.linalg.norm(v, axis=-1, keepdims=True), 1e-12)


def decode(blob):
    _, n, c, _ = struct.unpack_from("<4sIII", blob)
    lo, sc = np.frombuffer(blob, "<f4", 6, 16).reshape(2, 3).astype(float)
    acts = np.frombuffer(blob, "<f4", n, 40)
    d = np.frombuffer(blob, "<u2", offset=40 + 4 * n).reshape(n, c, 3)
    return acts, np.cumsum(d, 0, dtype=np.uint16) * sc + lo


def rodrigues(w):
    """(...,3) rotation vectors -> (...,3,3)"""
    t = np.linalg.norm(w, axis=-1)[..., None, None]
    x, y, z = np.moveaxis(w, -1, 0)
    o = np.zeros_like(x)
    k = np.stack([np.stack([o, -z, y], -1), np.stack([z, o, -x], -1), np.stack([-y, x, o], -1)], -2)
    a = np.where(t < 1e-8, 1 - t * t / 6, np.sin(t) / np.maximum(t, 1e-12))
    b = np.where(t < 1e-8, .5 - t * t / 24, (1 - np.cos(t)) / np.maximum(t * t, 1e-20))
    return np.eye(3) + a * k + b * (k @ k)


def rigid(x, y, w=None):
    """rest points x (n,3), posed y (f,n,3) -> R, t with y = R x + t"""
    w = np.ones(y.shape[:2]) if w is None else w
    s = w.sum(1)[:, None]
    x0 = np.einsum("fv,vi->fi", w, x) / s
    y0 = np.einsum("fv,fvi->fi", w, y) / s
    u, _, vh = np.linalg.svd(np.einsum("fv,fvi,fvj->fij", w, x - x0[:, None], y - y0[:, None]))
    u[:, :, -1] *= np.linalg.det(u @ vh)[:, None]
    r = (u @ vh).transpose(0, 2, 1)
    return r, y0 - np.einsum("fij,fj->fi", r, x0)


def swing(a, b, pole):
    """shortest rotations a -> b (f,3)"""
    a, b = nrm(a), nrm(b)
    v, c = np.cross(a, b), (a * b).sum(-1)
    s = np.linalg.norm(v, axis=-1)
    axis = np.where(s[:, None] > 1e-9, v / np.maximum(s, 1e-12)[:, None], nrm(np.cross(a, pole)))
    return rodrigues(axis * np.arctan2(s, c)[:, None])


def quats(r):
    from scipy.spatial.transform import Rotation
    return Rotation.from_matrix(r.reshape(-1, 3, 3)).as_quat().reshape(*r.shape[:-2], 4)[..., [3, 0, 1, 2]]


def qmul(a, b):
    return np.concatenate([a[..., :1] * b[..., :1] - (a[..., 1:] * b[..., 1:]).sum(-1, keepdims=True),
                           a[..., :1] * b[..., 1:] + b[..., :1] * a[..., 1:] + np.cross(a[..., 1:], b[..., 1:])], -1)


def qrot(q, v):
    return v + 2 * np.cross(q[..., 1:], np.cross(q[..., 1:], v) + q[..., :1] * v)


class Rig:
    """V5 body of the bundle + V7 body + the shared 52-bone rest pose"""

    def __init__(self, base, body=BODY):
        b = json.loads(Path(body).read_text()) if not isinstance(body, dict) else body
        self.names = base["bone_names"]
        self.ni = {n: i for i, n in enumerate(self.names)}
        self.O = np.array(base["rest"], float).reshape(-1, 3)
        self.OW = np.zeros((len(self.O), len(self.names)))
        np.add.at(self.OW, (np.arange(len(self.O))[:, None], np.array(base["joints"])), np.array(base["weights"]))
        assert b["bone_names"] == self.names
        self.V = np.array(b["rest"], float).reshape(-1, 3)
        self.T = np.array(b["triangles"]).reshape(-1, 3)
        self.VW = np.zeros((len(self.V), len(self.names)))
        np.add.at(self.VW, (np.arange(len(self.V))[:, None], np.array(b["joints"])), np.array(b["weights"]))
        self.dq = np.array(b["rotation_blend"], float)
        self.P = np.array(b["pivots"], float)                      # rest joint centres, metres
        d = np.linalg.norm(self.O[None] - self.V[:, None], axis=2)
        self.near = d.argmin(1)
        self.same = d.min(1) < 1e-6
        self.source_triangles = np.asarray(base["triangles"]).reshape(-1, 3)
        self.hand = [j for j, n in enumerate(self.names) if n[:5] in FINGERS or n.startswith("hand_")]
        self.arm = self.OW[:, [self.ni[k + "_" + s] for s in SIDES for k in ("upperarm", "lowerarm")] + self.hand].sum(1) > 1e-8
        self.ignore = np.array(b["source_ignore"], int)            # V5 points the glute rounding moved: not bone-driven
        assert len(self.O) == 1401, "the source must be the finished V5 bundle"
        self.core = [j for j, n in enumerate(self.names) if self.OW[~self.arm, j].sum() > .5]

    # ---- skeleton from vertices
    def solve_core(self, P, tol=1e-4, iters=30, chunk=8):
        """frames are independent: solved a few at a time, which keeps a worker small in memory"""
        out = [self.solve_frames(P[i:i + chunk], tol, iters) for i in range(0, len(P), chunk)]
        J, R, t, e, step = zip(*out)
        return J[0], np.concatenate(R), np.concatenate(t), np.concatenate(e), max(step)

    def solve_frames(self, P, tol, iters):
        """head, trunk, clavicles and legs: Gauss-Newton on rigid bones against the linear-blend equation, with
        outliers (the V5 glute rounding, biceps relief) weighted down."""
        J = self.core
        ids = np.setdiff1d(np.flatnonzero(~self.arm), self.ignore)
        X, W = self.O[ids], self.OW[np.ix_(ids, J)]
        Y = P[:, ids]
        F, B = len(P), len(J)
        R, t = np.zeros((F, B, 3, 3)), np.zeros((F, B, 3))
        for b in range(B):
            w = W[:, b] ** 4
            R[:, b], t[:, b] = rigid(X, Y, np.broadcast_to(w, (F, len(w))))
        links = [(J.index(self.ni[a]), J.index(self.ni[b]), self.P[self.ni[b]]) for a, b in self.links()
                 if self.ni[a] in J and self.ni[b] in J]
        rob = np.ones((F, len(ids)))
        last = None
        for it in range(iters):
            q = np.einsum("fbij,vj->fbvi", R, X)
            r = Y - np.einsum("vb,fbvi->fvi", W, q + t[:, :, None])
            e = np.linalg.norm(r, axis=2)
            rob = 1 / (1 + (e / .0015) ** 2)
            # rows: d/d(rot) = -w [q]x , d/d(t) = w I
            S = np.zeros((F, len(ids), 3, B, 6))
            wq = W.T[None, :, :, None] * q                                   # f b v 3
            x, y, z = np.moveaxis(wq, -1, 0)
            for (i, k, s, c) in ((0, 1, 1, z), (0, 2, -1, y), (1, 0, -1, z), (1, 2, 1, x), (2, 0, 1, y), (2, 1, -1, x)):
                S[:, :, i, :, k] = s * c.transpose(0, 2, 1)
            for i in range(3):
                S[:, :, i, :, 3 + i] = W
            A = S.reshape(F, -1, 6 * B)
            wr = np.repeat(np.sqrt(rob), 3, axis=1)[:, :, None]
            A = A * wr
            At = A.transpose(0, 2, 1)
            with np.errstate(all="ignore"):                                 # Accelerate raises false float flags here
                H = At @ A
                g = (At @ (r.reshape(F, -1, 1) * wr))[..., 0]
            assert np.isfinite(H).all() and np.isfinite(g).all()
            for a, b, p in links:                                            # weak: bones keep meeting at their joint
                pa, pb = np.einsum("fij,j->fi", R[:, a], p), np.einsum("fij,j->fi", R[:, b], p)
                gap = pa + t[:, a] - pb - t[:, b]
                Jm = np.zeros((F, 3, 6 * B))
                for s0, col, v in ((1, b, pb), (-1, a, pa)):
                    k = np.zeros((F, 3, 3))
                    k[:, 0, 1], k[:, 0, 2], k[:, 1, 0], k[:, 1, 2], k[:, 2, 0], k[:, 2, 1] = v[:, 2], -v[:, 1], -v[:, 2], v[:, 0], v[:, 1], -v[:, 0]
                    Jm[:, :, 6 * col:6 * col + 3] += s0 * k
                    Jm[:, :, 6 * col + 3:6 * col + 6] += s0 * np.eye(3)
                H += .02 * np.einsum("fki,fkj->fij", Jm, Jm)
                g += .02 * np.einsum("fki,fk->fi", Jm, gap)
            H += 1e-7 * np.eye(6 * B)
            d = np.linalg.solve(H, g[..., None])[..., 0].reshape(F, B, 6)
            dr = rodrigues(d[..., :3])
            R = dr @ R
            t = t + d[..., 3:]
            u, _, vh = np.linalg.svd(R)
            R = u @ vh
            step = np.abs(d).max()
            if step < tol:
                break
        return J, R, t, np.median(e, axis=1), step

    def links(self):
        L = [("pelvis", "spine_01"), ("spine_01", "spine_02"), ("spine_02", "spine_03"), ("spine_03", "neck_01"), ("neck_01", "head"), ("spine_03", "head")]
        for s in SIDES:
            L += [("pelvis", "thigh_" + s), ("thigh_" + s, "calf_" + s), ("calf_" + s, "foot_" + s), ("foot_" + s, "ball_" + s), ("spine_03", "clavicle_" + s)]
        return [(a, b) for a, b in L if a in self.ni and b in self.ni]

    def skeleton(self, P):
        """-> S (f,52,4,4) and the per-side forearm twist; the arm keeps its bone lengths, its shoulder and its wrist"""
        F, ni = len(P), self.ni
        S = np.tile(np.eye(4), (F, len(self.names), 1, 1))
        J, R, t, err, step = self.solve_core(P)
        for b, j in enumerate(J):
            S[:, j, :3, :3], S[:, j, :3, 3] = R[:, b], t[:, b]
        info = dict(core_mm=float(err.max() * 1000), step=float(step))
        root = J.index(ni["spine_03"])
        for j in range(len(self.names)):
            if j not in J:
                S[:, j, :3, :3], S[:, j, :3, 3] = R[:, root], t[:, root]
        for s in SIDES:
            u, l, h = ni["upperarm_" + s], ni["lowerarm_" + s], ni["hand_" + s]
            s0, e0, w0 = self.P[[u, l, h]]
            ih, iu = self.OW[:, h] > .98, self.OW[:, u] > .999
            rh, th = rigid(self.O[ih], P[:, ih])
            ru, tu = rigid(self.O[iu], P[:, iu])
            sp, w, eo = ru @ s0 + tu, rh @ w0 + th, ru @ e0 + tu
            L1, L2 = np.linalg.norm(e0 - s0), np.linalg.norm(w0 - e0)
            d = np.linalg.norm(w - sp, axis=1)
            x = (w - sp) / d[:, None]
            dd = np.minimum(d, L1 + L2 - 1e-6)
            a = (L1 * L1 - L2 * L2 + dd * dd) / (2 * dd)
            p = eo - sp
            p = nrm(p - x * (p * x).sum(1)[:, None])
            e = sp + x * a[:, None] + p * np.sqrt(np.maximum(0, L1 * L1 - a * a))[:, None]
            ref = nrm(np.cross(e0 - s0, w0 - e0))
            ru2 = swing(ru @ (e0 - s0), e - sp, p) @ ru
            rl = swing(ru2 @ (w0 - e0), w - e, ru2 @ ref) @ ru2
            S[:, u, :3, :3], S[:, u, :3, 3] = ru2, sp - ru2 @ s0
            S[:, l, :3, :3], S[:, l, :3, 3] = rl, e - rl @ e0
            S[:, h, :3, :3], S[:, h, :3, 3] = rh, th
            ax = nrm(w - e)
            q0, q1 = rl @ ref, rh @ ref
            q0 = nrm(q0 - ax * (q0 * ax).sum(1)[:, None])
            q1 = nrm(q1 - ax * (q1 * ax).sum(1)[:, None])
            tw = np.unwrap(np.arctan2((ax * np.cross(q0, q1)).sum(1), (q0 * q1).sum(1)))
            info[s] = dict(axis=ax, twist=tw, elbow=e, elbow_move_mm=float(np.linalg.norm(e - eo, axis=1).max() * 1000),
                           short_mm=float(np.maximum(0, d - L1 - L2).max() * 1000))
        for j, n in enumerate(self.names):
            if n[:5] in FINGERS:
                S[:, j] = S[:, ni["hand_" + n[-1]]]
        info["hand0"] = S[:, [ni["hand_" + s] for s in SIDES]].copy()
        return S, info

    # ---- skin
    def signs(self, S):
        """quaternions whose signs agree along the arm and leg chains and over time"""
        q = quats(S[:, :, :3, :3])
        ni, root = self.ni, self.ni["spine_03"]
        par = {}
        for s in SIDES:
            for a, b in (("clavicle_", "spine_03"), ("upperarm_", "clavicle_"), ("lowerarm_", "upperarm_"), ("hand_", "lowerarm_"),
                         ("calf_", "thigh_"), ("foot_", "calf_"), ("ball_", "foot_")):
                par[ni[a + s]] = ni[b + s] if b.endswith("_") else ni[b]
            for j, n in enumerate(self.names):
                if n[:5] in FINGERS and n.endswith("_" + s):
                    par[j] = ni["hand_" + s]
        for j in range(len(self.names)):
            if j != root:
                par.setdefault(j, root)
        order = [root]
        while len(order) < len(self.names):
            order += [j for j in par if par[j] in order and j not in order]
        lim = [ni[k + "_" + s] for s in SIDES for k in ("upperarm", "lowerarm")]
        score = ((np.einsum("fji,fkjl->fkil", S[:, root, :3, :3], S[:, lim, :3, :3]) - np.eye(3)) ** 2).sum((1, 2, 3))
        a, F = int(score.argmin()), len(S)
        for f in [*range(a, F), *range(a - 1, -1, -1)]:
            for j in order:
                r = (q[f, par[j]] if j != root else np.array([1., 0, 0, 0])) if f == a else q[f - 1 if f > a else f + 1, j]
                if q[f, j] @ r < 0:
                    q[f, j] *= -1
        return q

    def skin(self, S, info, V=None, W=None, dq=None):
        V = self.V if V is None else V
        W = self.VW if W is None else W
        dq = self.dq if dq is None else dq
        F, n = len(S), len(V)
        q, tr = self.signs(S), S[:, :, :3, 3]
        L, qr, qd = np.zeros((F, n, 3)), np.zeros((F, n, 4)), np.zeros((F, n, 4))
        for j, name in enumerate(self.names):
            ii = np.flatnonzero(W[:, j] > 1e-8)
            if not len(ii):
                continue
            w = W[ii, j][None, :, None]
            if name.startswith("lowerarm"):
                s = name[-1]
                e0, w0 = self.P[j], self.P[self.ni["hand_" + s]]
                al = np.interp(np.clip((V[ii] - e0) @ (w0 - e0) / ((w0 - e0) ** 2).sum(), 0, 1), *TWIST)
                h = info[s]["twist"][:, None] * al / 2
                qt = np.concatenate([np.cos(h)[..., None], np.sin(h)[..., None] * info[s]["axis"][:, None]], -1)
                qq = qmul(qt, np.broadcast_to(q[:, j, None], qt.shape))
                T = info[s]["elbow"][:, None] - qrot(qq, np.broadcast_to(e0, (F, len(ii), 3)))
                p = qrot(qq, np.broadcast_to(V[ii], (F, len(ii), 3))) + T
            else:
                qq = np.broadcast_to(q[:, j, None], (F, len(ii), 4))
                T = np.broadcast_to(tr[:, j, None], (F, len(ii), 3))
                p = np.einsum("fij,vj->fvi", S[:, j, :3, :3], V[ii]) + T
            L[:, ii] += p * w
            qr[:, ii] += qq * w
            qd[:, ii] += .5 * qmul(np.concatenate([np.zeros((F, len(ii), 1)), T], -1), qq) * w
        m = np.linalg.norm(qr, axis=-1, keepdims=True)
        qr, qd = qr / m, qd / m
        U, a, D, b = qr[..., 1:], qr[..., :1], qd[..., 1:], qd[..., :1]
        X = V + 2 * np.cross(U, np.cross(U, V) + a * V) + 2 * (a * D - b * U + np.cross(U, D))
        k = dq[None, :, None]
        return L * (1 - k) + X * k

    def pose(self, P, S, info):
        """V7 frames; hand and finger points come straight from the bundle's own hand (moved with it if S moved it)"""
        Q = self.skin(S, info)
        hw = self.VW[:, self.hand].sum(1)
        b = np.where(self.same, np.clip((hw - .3) / .4, 0, 1), 0)[None, :, None]
        H = P[:, self.near]
        for i, s in enumerate(SIDES):                                      # the copied hand follows its bone
            D = S[:, self.ni["hand_" + s]] @ np.linalg.inv(info["hand0"][:, i])
            if np.abs(D - np.eye(4)).max() > 1e-9:
                m = (self.V[:, 0] > 0) == (s == "l")
                H[:, m] = np.einsum("fij,fvj->fvi", D[:, :3, :3], H[:, m]) + D[:, None, :3, 3]
        return Q * (1 - b) + H * b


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


def joint(rig, S, name):
    j = rig.ni[name]
    return S[:, j, :3, :3] @ rig.P[j] + S[:, j, :3, 3]


def about(R, c):
    """(f,4,4): rotate by R around the points c"""
    D = np.tile(np.eye(4), (len(R), 1, 1))
    D[:, :3, :3], D[:, :3, 3] = R, c - (R @ c[..., None])[..., 0]
    return D


def aim_leg(rig, S, s, thigh, calf):
    """point thigh and shin along the given directions (f,3); the foot keeps its angle to the shin"""
    h, k, f, b = (rig.ni[n + s] for n in ("thigh_", "calf_", "foot_", "ball_"))
    hip, knee, ankle = (joint(rig, S, n + s) for n in ("thigh_", "calf_", "foot_"))
    pole = np.broadcast_to([1., 0, 0], hip.shape)
    D1 = about(swing(knee - hip, thigh, pole), hip)
    S[:, h] = D1 @ S[:, h]
    d = (D1[:, :3, :3] @ (ankle - knee)[..., None])[..., 0]
    k1 = (D1[:, :3, :3] @ knee[..., None])[..., 0] + D1[:, :3, 3]
    D2 = about(swing(d, calf, pole), k1) @ D1
    for j in (k, f, b):
        S[:, j] = D2 @ S[:, j]


def leg_to(rig, S, s, ankle, hip=None):
    """carry the foot to a new ankle (turned as it is) and solve hip-knee-ankle with the bones' own lengths"""
    ids = [rig.ni[n + s] for n in ("thigh_", "calf_", "foot_", "ball_")]
    h0, k0, a0 = (joint(rig, S, n + s) for n in ("thigh_", "calf_", "foot_"))
    h1 = h0 if hip is None else hip
    L1, L2 = np.linalg.norm(k0 - h0, axis=1), np.linalg.norm(a0 - k0, axis=1)
    foot = S[:, ids[2:]].copy()
    d = np.linalg.norm(ankle - h1, axis=1)
    x = (ankle - h1) / d[:, None]
    dd = np.clip(d, None, L1 + L2 - 1e-6)
    a = (L1 * L1 - L2 * L2 + dd * dd) / (2 * dd)
    p = k0 - (h0 + a0) / 2
    p = nrm(p - x * (p * x).sum(1)[:, None])
    k = h1 + x * a[:, None] + p * np.sqrt(np.maximum(0, L1 * L1 - a * a))[:, None]
    S[:, ids[0], :3, 3] += h1 - h0
    S[:, ids[1], :3, 3] += h1 - h0
    aim_leg(rig, S, s, k - h1, ankle - k)
    S[:, ids[2:]] = foot
    for j in ids[2:]:
        S[:, j, :3, 3] += ankle - a0
    return float(np.maximum(0, d - L1 - L2).max() * 1000)
