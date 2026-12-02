"""Interpenetration sweep over every equipment clip of a viewer bundle (read-only).

  python3 tools/sweep_app3d_clashes.py <viewer3d> --out sweep.json [--only key ...] [--workers 6]

Draws each clip the way the viewer does (JSON objects minus the overlay's targets/covered, plus every
WGM2 record; WGM-only clips; JSON-only clips) and tests, at every equipment frame:

  * parts moving relative to each other (moving parts vs the static frame, carriages vs rails, levers vs
    stops, plates vs sleeves and uprights, cables vs frame): surface samples of one inside the other's
    closed mesh (winding number), both ways;
  * loaded and stored plates vs every other part, also when they share the motion;
  * the posed body (WGP2 human, watertight) vs every part: body samples inside a part and part samples
    inside the body, at the human frames mapped onto the equipment frames like the viewer.

Depth is the distance of the deepest inside sample to the other surface (sampled at ~6 mm, so +-3 mm).
A pair is `persistent` when it intersects at every frame tested (joints, bores, enclosures: a rail in its
bearing, a pin in its hub) and `transient` otherwise (a collision during the motion). Ranking and triage are
left to the reader (work/unify_audit_20261201/CLASH_SWEEP.md).
"""
from __future__ import annotations

import argparse
import json
from multiprocessing import Pool
from pathlib import Path
import re
import struct
import sys

import numpy as np
import warnings
warnings.filterwarnings("ignore", category=RuntimeWarning, message=".*matmul.*")
from scipy.spatial import cKDTree
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from upgrade_app3d_machines import load_wgp2_human_frames  # noqa: E402

SPACING = .006
MAX_SAMPLES = 12000
MIN_DEPTH = .002          # report from 2 mm (the sample spacing makes anything less noise)
PLATE = re.compile(r"^(?:stored_)?(?:plate|bumper(?:_plate)?|light_plate|weight_plate|loaded_plate.*|loaded_45lb_plate|"
                   r"light_back_plate|plate_\d+kg.*|pendulum_loading_plate|stored_plate.*)$")
MAT_GLASS, MAT_PLATE_FACE = 8, 10
REGION = {"hand": re.compile(r"^(hand|index|middle|pinky|ring|thumb)_"), "forearm": re.compile(r"^lowerarm"),
          "upperarm": re.compile(r"^(upperarm|clavicle)"), "thigh": re.compile(r"^thigh"), "calf": re.compile(r"^calf"),
          "foot": re.compile(r"^(foot|ball)"), "head": re.compile(r"^(head|neck)"), "torso": re.compile(r"^(pelvis|spine)")}


def base(name):
    return re.sub(r"(\.\d+)$", "", name)


# ---------------------------------------------------------------------------
# geometry
# ---------------------------------------------------------------------------

def catalog(stock):
    magic, count = struct.unpack_from("<4sI", stock)
    assert magic == b"WGC2"
    off, out = 8, []
    for _ in range(count):
        nv, nt, flags = struct.unpack_from("<HHB", stock, off)
        mn = np.array(struct.unpack_from("<3f", stock, off + 8))
        sc = np.array(struct.unpack_from("<3f", stock, off + 20))
        v = mn + np.frombuffer(stock, "<u2", nv * 3, off + 32).reshape(-1, 3) * sc
        t = np.frombuffer(stock, "<u2", nt * 3, off + 32 + nv * 6).reshape(-1, 3).astype(np.int64)
        out.append((v, t))
        off += 32 + nv * (6 + 4 * bool(flags & 2)) + nt * 6
    assert off == len(stock)
    return out


def records(blob):
    magic, frames, count = struct.unpack_from("<4sHH", blob)
    assert magic == b"WGM2"
    off, out = 8 + 4 * frames, []
    for _ in range(count):
        pid, r, g, b, mat, flags, nf = struct.unpack_from("<H3BBBxH", blob, off)
        b0 = np.array(struct.unpack_from("<10f", blob, off + 10))
        off += 50
        pos, q, s = np.tile(b0[:3], (nf, 1)), np.tile(b0[3:7], (nf, 1)), np.tile(b0[7:], (nf, 1))
        if nf > 1:
            pos[1:] += np.cumsum(np.frombuffer(blob, "<i2", (nf - 1) * 3, off).reshape(-1, 3), 0) / 1e4
            off += (nf - 1) * 6
            if not flags & 2:
                q[1:] += np.cumsum(np.frombuffer(blob, "<i2", (nf - 1) * 4, off).reshape(-1, 4), 0) / 32767
                off += (nf - 1) * 8
            if not flags & 1:
                s[1:] += np.cumsum(np.frombuffer(blob, "<i2", (nf - 1) * 3, off).reshape(-1, 3), 0) / 1e4
                off += (nf - 1) * 6
        q /= np.linalg.norm(q, axis=1)[:, None]
        out.append(dict(pid=pid, rgb=(r, g, b), mat=mat, pos=pos, q=q, s=s))
    assert off == len(blob)
    return out


def surface_samples(v, t, spacing=SPACING, cap=MAX_SAMPLES):
    """Points on the surface with their triangle's normal: vertices are left out (their normal is ambiguous)."""
    a, b, c = v[t[:, 0]], v[t[:, 1]], v[t[:, 2]]
    cr = np.cross(b - a, c - a)
    area = np.linalg.norm(cr, axis=1) / 2
    keep = area > 1e-12
    a, b, c, cr, area = a[keep], b[keep], c[keep], cr[keep], area[keep]
    nrm = cr / (2 * area[:, None])
    total = area.sum()
    sp = max(spacing, np.sqrt(total / cap)) if total > 0 else spacing
    n = np.maximum(0, np.rint(area / (sp * sp))).astype(int)
    rng = np.random.default_rng(len(v) * 7919 + len(t))
    idx = np.repeat(np.arange(len(a)), n)
    r1, r2 = rng.random(len(idx)), rng.random(len(idx))
    flip = r1 + r2 > 1
    r1[flip], r2[flip] = 1 - r1[flip], 1 - r2[flip]
    pts = a[idx] + (b[idx] - a[idx]) * r1[:, None] + (c[idx] - a[idx]) * r2[:, None]
    k = np.arange(len(a))
    # centroid plus points just inside each edge, so small triangles are represented too
    extra = [(a + b + c) / 3] + [x * .8 + (a + b + c) / 3 * .2 for x in (a, b, c)]
    return np.concatenate([pts, *extra]), np.concatenate([nrm[idx]] + [nrm[k]] * 4)


def winding(pts, tri):
    """Generalised winding number of points (k,3) w.r.t. triangles (T,3,3); > .5 inside a closed mesh."""
    out = np.zeros(len(pts))
    step = max(1, 400000 // max(len(tri), 1))
    for i in range(0, len(pts), step):
        p = pts[i:i + step, None, None, :]
        d = tri[None] - p
        a, b, c = d[..., 0, :], d[..., 1, :], d[..., 2, :]
        la, lb, lc = (np.linalg.norm(x, axis=-1) for x in (a, b, c))
        num = np.einsum("...i,...i", a, np.cross(b, c))
        den = la * lb * lc + np.einsum("...i,...i", a, b) * lc + np.einsum("...i,...i", a, c) * lb + \
            np.einsum("...i,...i", b, c) * la
        out[i:i + step] = np.arctan2(num, den).sum(1) / (2 * np.pi)
    return np.abs(out)


class Part:
    """A drawn part: local verts in its frame-0 world orientation (metres), per-frame affine A_f, t_f."""

    def __init__(self, name, v, t, A, tr, rgb, mat, source):
        self.name, self.rgb, self.mat, self.source = name, rgb, mat, source
        A0 = A[0]
        self.local = v @ A0
        self.tris = t
        inv0 = np.linalg.inv(A0)
        self.A = np.einsum("ij,fjk->fik", inv0, A)       # local -> world rotation part per frame
        self.Ainv = np.linalg.inv(self.A)
        self.t = tr
        self.lo, self.hi = self.local.min(0), self.local.max(0)
        self.ext = self.hi - self.lo
        self.moving = len(tr) > 1 and (np.ptp(tr, 0).max() > 2e-4 or np.ptp(self.A, 0).max() > 2e-4)
        self.tri = self.local[t]
        self.samples, self.normals = surface_samples(self.local, t)
        self.tree = cKDTree(self.samples)
        self.plate = bool(PLATE.match(base(name))) or mat == MAT_PLATE_FACE
        probe = self.samples[:: max(1, len(self.samples) // 40)][:40]
        pn = self.normals[:: max(1, len(self.samples) // 40)][:40]
        eps = max(min(self.ext.min() * .25, .002), 1e-4)
        self.oriented = bool(winding(probe + pn * eps, self.tri).mean() < .25 and winding(probe - pn * eps, self.tri).mean() > .75)

    def nf(self):
        return len(self.t)

    def at(self, f):
        f = min(f, len(self.t) - 1)
        return self.A[f], self.t[f]

    def world(self, f, pts=None):
        A, t = self.at(f)
        return (self.local if pts is None else pts) @ A + t

    def to_local(self, f, pts):
        f = min(f, len(self.t) - 1)
        return (pts - self.t[f]) @ self.Ainv[f]

    def box(self, f):
        w = self.world(f, np.array([[x, y, z] for x in (self.lo[0], self.hi[0]) for y in (self.lo[1], self.hi[1])
                                    for z in (self.lo[2], self.hi[2])]))
        return w.min(0), w.max(0)

    def inside_depth(self, f, pts, grow=0., min_depth=MIN_DEPTH):
        """Depth (m) of each world point inside this part at frame f (0 where outside). The nearest surface
        sample's normal flags candidates (either orientation); the winding number confirms them."""
        loc = self.to_local(f, pts)
        near = np.all((loc > self.lo - grow) & (loc < self.hi + grow), axis=1)
        d = np.zeros(len(pts))
        if not near.any():
            return d
        idx = np.nonzero(near)[0]
        dist, k = self.tree.query(loc[idx])
        side = np.einsum("ij,ij->i", loc[idx] - self.samples[k], self.normals[k])
        cand = (dist >= min_depth) & ((side < 0) | (not self.oriented))
        if not cand.any():
            return d
        idx, dist = idx[cand], dist[cand]
        w = winding(loc[idx], self.tri)
        ins = w > .5
        d[idx[ins]] = np.maximum(dist[ins], 1e-9)
        return d


def load_parts(view, key, cat, manifest):
    data = view / "data"
    raw = json.loads((data / f"{key}.json").read_text())
    n = len(raw["acts"])
    overlay = manifest["machineOverlays"].get(key)
    plate_ov = manifest["plateOverlays"].get(key)
    wgm = key in set(manifest["clips"]) and (data / f"{key}.wgm").exists()
    hide, use_json = set(), True
    if wgm and (overlay or plate_ov):
        hide = {int(i) for i in (overlay["targets"] if overlay else plate_ov)} | \
            {int(i) for i in (overlay or {}).get("covered", {})}
    elif wgm:
        use_json = False
    parts, jboxes = [], []
    for i, o in enumerate(raw["objects"]):
        if not o.get("verts") or not o.get("tris"):
            continue
        v = np.asarray(o["verts"], float).reshape(-1, 3)
        M = np.asarray(o["m"], float).reshape(-1, 4, 4)
        w0 = v @ M[0, :3, :3] + M[0, 3, :3]
        jboxes.append((o["name"], w0.min(0), w0.max(0), len(M) > 1 and np.ptp(M[:, 3, :3], 0).max() > 2e-4))
        if not use_json or i in hide:
            continue
        t = np.asarray(o["tris"], int).reshape(-1, 3)
        if np.linalg.det(M[0, :3, :3]) == 0 or not len(t):
            continue
        parts.append(Part(o["name"], v, t, M[:, :3, :3], M[:, 3, :3], tuple(int(c * 255) for c in o.get("color", (0, 0, 0))[:3]), 0, "json"))
    if wgm:
        for k, r in enumerate(records((data / f"{key}.wgm").read_bytes())):
            if r["mat"] == MAT_GLASS:
                continue
            v, t = cat[r["pid"]]
            R = Rotation.from_quat(r["q"]).as_matrix()          # (nf,3,3) column convention
            A = np.einsum("fi,fji->fij", r["s"], R)              # row-vector: v @ diag(s) @ R^T
            if np.abs(np.linalg.det(A[0])) < 1e-12:
                continue
            p = Part(f"rec{k}", v, t, A, r["pos"], r["rgb"], r["mat"], "wgm")
            # name a record after the JSON object it redraws (frame-0 world box), else it is a detail
            c, e = (p.box(0)[0] + p.box(0)[1]) / 2, np.ptp(np.array(p.box(0)), 0)
            best, err = None, .015
            for name, lo, hi, mov in jboxes:
                d = max(np.abs((lo + hi) / 2 - c).max(), np.abs((hi - lo) - e).max() / 2)
                if d < err and mov == p.moving:
                    best, err = name, d
            p.name = f"{best}#r{k}" if best else f"detail#r{k}"
            p.plate = p.plate or bool(best and PLATE.match(base(best)))
            parts.append(p)
    parts = [p for p in parts if p.ext.min() > .0015 and p.ext.max() < 6]
    return raw, n, parts


def same_motion(a, b, n):
    if not (a.moving or b.moving):
        return True
    probe = (a.lo + a.hi) / 2 + np.eye(3) * .2
    probe = np.vstack([probe, (a.lo + a.hi) / 2])
    ref = None
    for f in range(n):
        loc = b.to_local(f, a.world(f, probe))
        if ref is None:
            ref = loc
        elif np.abs(loc - ref).max() > .002:
            return False
    return True


def overlap(b1, b2, grow=0.):
    return np.all(b1[0] - grow < b2[1]) and np.all(b2[0] - grow < b1[1])


def body_regions(view):
    b = json.loads((view / "human_v5/base.json").read_text())
    names = b["bone_names"]
    j, w = np.asarray(b["joints"]), np.asarray(b["weights"])
    dom = j[np.arange(len(j)), np.argmax(w, 1)]
    reg = []
    for d in dom:
        nm = names[d]
        reg.append(next((r for r, rx in REGION.items() if rx.match(nm)), "torso"))
    return np.asarray(reg), np.asarray(b["triangles"]).reshape(-1, 3)


def sweep_clip(args, pair_filter=None, body=True):
    """pair_filter(name_a, name_b) -> bool limits the part-vs-part pairs tested; body=False skips body vs part.
    Both only drop findings the caller ignores; every pair that is tested gives the same finding as before."""
    view, key = args
    view = Path(view)
    manifest = json.loads((view / "data/wgm_manifest.json").read_text())
    cat = catalog((view / "data/parts.bin").read_bytes())
    raw, n, parts = load_parts(view, key, cat, manifest)
    boxes = [[p.box(f) for f in range(n)] if p.moving else [p.box(0)] * n for p in parts]
    out = []
    # --- part vs part -------------------------------------------------------
    for i, a in enumerate(parts):
        for j in range(i + 1, len(parts)):
            b = parts[j]
            if pair_filter is not None and not pair_filter(a.name, b.name):
                continue
            sm = same_motion(a, b, n)
            if sm and not (a.plate or b.plate):
                continue
            frames = range(n) if not sm else (0,)
            hits, worst, wf, hidden = 0, 0., -1, 0.
            for f in frames:
                if not overlap(boxes[i][f], boxes[j][f]):
                    continue
                pa, pb = a.world(f, a.samples), b.world(f, b.samples)
                da, db = b.inside_depth(f, pa), a.inside_depth(f, pb)
                # a crossing buried inside a third solid (a bar and its rail inside the carriage) is not seen
                pts = np.vstack([pa[da >= MIN_DEPTH], pb[db >= MIN_DEPTH]])
                dep = np.concatenate([da[da >= MIN_DEPTH], db[db >= MIN_DEPTH]])
                if not len(pts):
                    continue
                vis = np.ones(len(pts), bool)
                for c, other in enumerate(parts):
                    if c in (i, j) or not overlap((pts.min(0), pts.max(0)), boxes[c][f]):
                        continue
                    vis &= other.inside_depth(f, pts, .001, 0.) <= 0
                    if not vis.any():
                        break
                hidden = max(hidden, dep[~vis].max() if (~vis).any() else 0.)
                d = dep[vis].max() if vis.any() else 0.
                if d >= MIN_DEPTH:
                    hits += 1
                    if d > worst:
                        worst, wf = d, f
            if hits:
                out.append(dict(kind="part", a=a.name, b=b.name, a_moving=a.moving, b_moving=b.moving,
                                same_motion=sm, depth_mm=round(worst * 1000, 1), frame=wf, hits=hits,
                                frames=len(frames), persistent=hits == len(frames),
                                hidden_mm=round(hidden * 1000, 1)))
    # --- body vs part -------------------------------------------------------
    human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin") if body else None
    if human is not None:
        reg, btri = body_regions(view)
        h = len(human)
        hframe = np.rint(np.arange(h) * (n - 1) / max(h - 1, 1)).astype(int)
        rng = np.random.default_rng(1)
        # fixed barycentric samples on the body (about 1 cm apart at rest), re-posed each frame
        rest = human[0][btri]
        area = np.linalg.norm(np.cross(rest[:, 1] - rest[:, 0], rest[:, 2] - rest[:, 0]), axis=1) / 2
        cnt = np.maximum(1, np.rint(area / 1e-4)).astype(int)
        ti = np.repeat(np.arange(len(btri)), cnt)
        u1, u2 = rng.random(len(ti)), rng.random(len(ti))
        fl = u1 + u2 > 1
        u1[fl], u2[fl] = 1 - u1[fl], 1 - u2[fl]
        sreg = reg[btri[ti, 0]]
        bidx = {id(p): i for i, p in enumerate(parts)}
        found = {}
        for hf, f in enumerate(hframe):
            body = human[hf]
            tri = body[btri]
            nrm = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
            nrm /= np.maximum(np.linalg.norm(nrm, axis=1, keepdims=True), 1e-12)
            bs = tri[ti, 0] + (tri[ti, 1] - tri[ti, 0]) * u1[:, None] + (tri[ti, 2] - tri[ti, 0]) * u2[:, None]
            bn = nrm[ti]
            pts = np.vstack([body, bs])
            preg = np.concatenate([reg, sreg])
            blo, bhi = pts.min(0), pts.max(0)
            tree = None
            for p in parts:
                if not overlap((blo, bhi), boxes[bidx[id(p)]][f]):
                    continue
                d1 = p.inside_depth(f, pts)
                ws = p.world(f, p.samples[:: 2])
                sel = np.nonzero(np.all((ws > blo) & (ws < bhi), axis=1))[0]
                d2, r2 = 0., None
                if len(sel):
                    tree = tree or cKDTree(bs)
                    dist, k = tree.query(ws[sel])
                    side = np.einsum("ij,ij->i", ws[sel] - bs[k], bn[k])
                    cand = (side < 0) & (dist >= MIN_DEPTH)
                    if cand.any():
                        w = winding(ws[sel][cand], tri)
                        ins = w > .5
                        if ins.any():
                            j = np.argmax(dist[cand][ins])
                            d2, r2 = dist[cand][ins][j], sreg[k[cand][ins][j]]
                d = max(d1.max(), d2)
                if d < MIN_DEPTH:
                    continue
                rec = found.setdefault(p.name, dict(hits=0, worst=0., info=None, moving=p.moving))
                rec["hits"] += 1
                if d > rec["worst"]:
                    regs = sorted(set(preg[d1 >= MIN_DEPTH].tolist()) | ({str(r2)} if r2 is not None and d2 >= MIN_DEPTH else set()))
                    rec["worst"], rec["info"] = d, dict(frame=int(f), regions=regs)
        for name, rec in found.items():
            out.append(dict(kind="body", a="BODY", b=name, b_moving=rec["moving"], depth_mm=round(rec["worst"] * 1000, 1),
                            hits=rec["hits"], frames=h, persistent=rec["hits"] == h, **rec["info"]))
    out.sort(key=lambda r: -r["depth_mm"])
    return key, dict(frames=n, parts=len(parts), findings=out)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--only", nargs="*")
    ap.add_argument("--workers", type=int, default=6)
    args = ap.parse_args()
    manifest = json.loads((args.view / "data/wgm_manifest.json").read_text())
    models = json.loads((args.view / "exercise_models.json").read_text())
    keys = sorted({m for v in models.values() for m in v})
    if args.only:
        keys = [k for k in keys if k in args.only]
    result = {}
    with Pool(args.workers) as pool:
        for key, res in pool.imap_unordered(sweep_clip, [(str(args.view), k) for k in keys]):
            result[key] = res
            print(f"{key}: {len(res['findings'])} findings, worst "
                  f"{res['findings'][0]['depth_mm'] if res['findings'] else 0} mm", flush=True)
    args.out.write_text(json.dumps(dict(sorted(result.items())), indent=1, default=lambda o: o.item() if hasattr(o, "item") else str(o)))


if __name__ == "__main__":
    main()
