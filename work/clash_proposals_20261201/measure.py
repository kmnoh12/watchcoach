"""Per-frame body x part depth and the smallest shift that clears it (read-only, 2026-12-01).

  python3 work/clash_proposals_20261201/measure.py --out work/clash_proposals_20261201/measure.json

Uses the geometry of tools/sweep_app3d_clashes.py on the phone bundle. Axes: x = body's left/right, y = -forward
(the face looks to -y), z = up. Two modes:
  held: the held object (dumbbell, bar) vs the body minus the holding arms (hand, forearm, upper arm); the object is
        moved along forward / out / forward-out / up and the smallest shift (5 mm steps) that leaves <= 3 mm is
        reported per frame;
  pad:  a pad vs the whole body; the pad is moved along +-x, +-y, +-z and the smallest single shift that leaves
        <= 8 mm (a cushion squeezed a little) in every frame is reported, with the largest gap it leaves between
        the body and the pad (body floating) and how far the pad comes off the parts it rests on.
"""
from __future__ import annotations

import argparse
import json
from multiprocessing import Pool
from pathlib import Path
import re
import sys

import numpy as np
from scipy.spatial import cKDTree

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
sys.path.insert(0, str(ROOT / "tools" / "viewer3d"))
import sweep_app3d_clashes as S  # noqa: E402
from upgrade_app3d_machines import load_wgp2_human_frames  # noqa: E402

import os
VIEW = Path(os.environ.get("CLASH_VIEW", ROOT / "phone/src/main/assets/viewer3d"))
ARM = {"hand", "forearm", "upperarm"}
HELD = r"^(dumbbell_(head|end)\S*|drc_(hex_head|end)\S*|barbell_shaft|ez_shaft\S*|rubber_hex_head\S*|dumbbell_[lr]_head\S*)$"
TARGETS = {
    # (a) held objects through the thighs
    "dumbbell_curl": ("held", HELD), "single_arm_dumbbell_curl": ("held", HELD),
    "alternating_dumbbell_curl": ("held", HELD), "zottman_curl": ("held", HELD),
    "dumbbell_reverse_curl": ("held", HELD), "cross_body_hammer_curl": ("held", HELD),
    "hammer_curl": ("held", HELD), "alternating_hammer_curl": ("held", HELD), "single_arm_hammer_curl": ("held", HELD),
    "dumbbell_front_raise": ("held", HELD), "dumbbell_shrug": ("held", HELD), "upright_row_dumbbell": ("held", HELD),
    "farmers_carry": ("held", HELD), "bulgarian_split_squat": ("held", HELD),
    "barbell_shrug": ("held", HELD), "romanian_deadlift_barbell": ("held", HELD), "rack_pull": ("held", HELD),
    "conventional_deadlift": ("held", HELD), "ez_biceps_curl": ("held", HELD), "reverse_curl": ("held", HELD),
    "barbell_biceps_curl": ("held", HELD),
    # (a) bar through the head
    "snatch": ("head", HELD), "thruster": ("head", HELD), "bradford_press": ("head", HELD),
    "push_press": ("head", HELD), "smith_shoulder_press": ("head", HELD),
    # (b) pads
    "preacher_curl_dumbbell": ("pad", r"^(arm_pad|seat)\S*$"), "nordic_curl": ("pad", r"^(ankle_roller|knee_pad)\S*$"),
    "rdf_incline": ("pad", r"^seat$"), "incline_curl": ("pad", r"^(seat|back)$"), "incline_hammer_curl": ("pad", r"^(seat|back)$"),
    "arnold_press": ("pad", r"^(seat|back)$"), "dumbbell_shoulder_press": ("pad", r"^(seat|back)$"),
    "decline_sit_up": ("pad", r"^rounded_decline_back$"), "hip_thrust_barbell": ("pad", r"^bench_top$"),
    "single_arm_cable_seated_row": ("pad", r"^bench$"), "seated_leg_curl": ("pad", r"^(seat|knee_axle|back)\S*$"),
    "hip_adductor": ("pad", r"^seat$"), "leg_press_horizontal": ("pad", r"^back_pad$"),
    "seated_cable_row~m=fix3": ("pad", r"^seat\S*$"), "seated_cable_row_neutral15": ("pad", r"^seat\S*$"),
    "lat_pulldown~m=behind_neck": ("pad", r"^seat\S*$"), "lat_pulldown~g=lat": ("pad", r"^seat\S*$"),
    "smith_incline_bench_press": ("pad", r"^(seat_pad|back_pad)$"), "incline_barbell_bench_press": ("pad", r"^(seat_pad|back_pad)$"),
    "incline_dumbbell_bench_press": ("pad", r"^(seat_pad|back_pad)$"), "flat_bench_press": ("pad", r"^(seat_pad|back_pad)$"),
    "single_arm_dumbbell_bench_press": ("pad", r"^back_pad$"), "preacher_machine": ("pad", r"^seat$"),
    "seated_calf": ("pad", r"^seat_pad$"), "wide_pulldown_machine": ("pad", r"^seat_pad$"), "dip_machine": ("pad", r"^seat_pad$"),
    "hyperextension": ("pad", r"^hip_pad\S*$"), "decline_barbell_bench_press": ("pad", r"^back_pad$"),
}
STEP, MAXS = .005, .30


def body_setup(key):
    human = load_wgp2_human_frames(VIEW / "human_v5" / f"{key}.bin")
    reg, btri = S.body_regions(VIEW)
    rng = np.random.default_rng(1)
    rest = human[0][btri]
    area = np.linalg.norm(np.cross(rest[:, 1] - rest[:, 0], rest[:, 2] - rest[:, 0]), axis=1) / 2
    cnt = np.maximum(1, np.rint(area / 1e-4)).astype(int)
    ti = np.repeat(np.arange(len(btri)), cnt)
    u1, u2 = rng.random(len(ti)), rng.random(len(ti))
    fl = u1 + u2 > 1
    u1[fl], u2[fl] = 1 - u1[fl], 1 - u2[fl]
    return human, reg, btri, ti, u1, u2, reg[btri[ti, 0]]


class Frame:
    def __init__(self, body, reg, btri, ti, u1, u2, sreg, drop):
        tri = body[btri]
        nrm = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
        nrm /= np.maximum(np.linalg.norm(nrm, axis=1, keepdims=True), 1e-12)
        bs = tri[ti, 0] + (tri[ti, 1] - tri[ti, 0]) * u1[:, None] + (tri[ti, 2] - tri[ti, 0]) * u2[:, None]
        self.tri, self.bs, self.bn, self.sreg = tri, bs, nrm[ti], sreg
        pts, preg = np.vstack([body, bs]), np.concatenate([reg, sreg])
        keep = ~np.isin(preg, list(drop))
        self.pts, self.preg = pts[keep], preg[keep]
        self.lo, self.hi = pts.min(0), pts.max(0)
        self.tree = cKDTree(bs)
        self.drop = drop

    def depth(self, part, f, shift):
        """Deepest crossing (m) between the body and part moved by shift, and the body regions hit."""
        d1 = part.inside_depth(f, self.pts - shift)
        ws = part.world(f, part.samples[::2]) + shift
        sel = np.nonzero(np.all((ws > self.lo) & (ws < self.hi), axis=1))[0]
        d2 = 0.
        regs = set(self.preg[d1 >= S.MIN_DEPTH].tolist())
        if len(sel):
            dist, k = self.tree.query(ws[sel])
            side = np.einsum("ij,ij->i", ws[sel] - self.bs[k], self.bn[k])
            ok = (side < 0) & (dist >= S.MIN_DEPTH) & ~np.isin(self.sreg[k], list(self.drop))
            if ok.any():
                w = S.winding(ws[sel][ok], self.tri)
                ins = w > .5
                if ins.any():
                    d2 = dist[ok][ins].max()
                    regs |= set(self.sreg[k[ok][ins]].tolist())
        return max(d1.max() if len(d1) else 0., d2), sorted(regs)

    def gap(self, part, f, shift):
        ws = part.world(f, part.samples[::2]) + shift
        return float(self.tree.query(ws)[0].min())


def search(ok, start=0.):
    """Smallest multiple of STEP in [0, MAXS] with ok(s) (20 mm strides, then 5 mm back), > MAXS if none."""
    if ok(start):
        return start
    lo = s = start
    while s <= MAXS:
        s += .02
        if ok(min(s, MAXS)):
            s = min(s, MAXS)
            while s - STEP > lo and ok(s - STEP):
                s -= STEP
            return s
    return MAXS + STEP


def ranges(fr):
    out, s = [], None
    for i, f in enumerate(fr):
        if s is None:
            s = f
        if i + 1 == len(fr) or fr[i + 1] != f + 1:
            out.append(f"{s}-{f}" if f > s else f"{s}")
            s = None
    return ", ".join(out)


def measure(key):
    mode, pat = TARGETS[key]
    manifest = json.loads((VIEW / "data/wgm_manifest.json").read_text())
    cat = S.catalog((VIEW / "data/parts.bin").read_bytes())
    raw, n, parts = S.load_parts(VIEW, key, cat, manifest)
    rx = re.compile(pat)
    tg = [p for p in parts if rx.match(S.base(p.name.split("#")[0]))]
    if mode != "pad":
        tg = [p for p in tg if p.moving]
    human, reg, btri, ti, u1, u2, sreg = body_setup(key)
    h = len(human)
    hframe = np.rint(np.arange(h) * (n - 1) / max(h - 1, 1)).astype(int)
    drop = ARM if mode != "pad" else set()
    frames = [Frame(human[i], reg, btri, ti, u1, u2, sreg, drop) for i in range(h)]
    res = dict(key=key, mode=mode, human_frames=h, parts=[])
    for p in tg:
        per, regs, preg = [], set(), []
        for hf, f in enumerate(hframe):
            d, r = frames[hf].depth(p, f, np.zeros(3))
            per.append(round(d * 1000, 1))
            preg.append(r if d >= .005 else [])
            if d >= .005:
                regs |= set(r)
        if max(per) < 5:
            continue
        hit = [i for i, d in enumerate(per) if d >= 5]
        worst = int(np.argmax(per))
        rec = dict(part=p.name, worst_mm=max(per), worst_frame=worst, frames=ranges(hit), nhit=len(hit),
                   regions=sorted(regs), per_frame=per)
        c = p.world(hframe[worst], p.samples).mean(0)
        if mode == "held" or mode == "head":
            side = np.sign(c[0]) or 1.
            dirs = {"forward": (0, -1, 0), "out": (side, 0, 0), "forward_out": (side * .7071, -.7071, 0),
                    "up": (0, 0, 1)}
            if mode == "head":
                dirs = {"forward": (0, -1, 0), "up": (0, 0, 1), "forward_up": (0, -.7071, .7071)}
            zones = {"all": hit}
            if mode == "head":
                zones = {"head": [i for i in hit if "head" in preg[i]], "body": [i for i in hit if "head" not in preg[i]]}
            rec["zones"] = {}
            for zn, zf in zones.items():
                if not zf:
                    continue
                need = {}
                for dn, dv in dirs.items():
                    dv = np.asarray(dv, float)
                    worst_s = 0.
                    for hf in zf:
                        s = search(lambda x: frames[hf].depth(p, hframe[hf], dv * x)[0] <= .003, worst_s)
                        worst_s = max(worst_s, s)
                    need[dn] = round(worst_s * 1000) if worst_s <= MAXS else None
                zw = max(zf, key=lambda i: per[i])
                rec["zones"][zn] = dict(frames=ranges(zf), worst_mm=per[zw], worst_frame=zw, need_mm=need)
            rec["need_mm"] = rec["zones"].get("all", rec["zones"].get("head", {})).get("need_mm")
            rec["frame_regions"] = preg
            rec["center"] = [round(x, 3) for x in c]
        else:
            # supports: other static parts within 5 mm of the pad at frame 0
            others = [q for q in parts if q is not p and not q.moving]
            pw = p.world(0, p.samples[::2])
            ptree = cKDTree(pw)
            sup = []
            for q in others:
                lo, hi = q.box(0)
                if not S.overlap((pw.min(0), pw.max(0)), (lo, hi), .006):
                    continue
                qs = q.world(0, q.samples[::2])
                if ptree.query(qs)[0].min() < .005:
                    sup.append(q)
            opts = {}
            for dn, dv in {"+x": (1, 0, 0), "-x": (-1, 0, 0), "+y(back)": (0, 1, 0), "-y(forward)": (0, -1, 0),
                           "+z(up)": (0, 0, 1), "-z(down)": (0, 0, -1)}.items():
                dv = np.asarray(dv, float)
                s = search(lambda x: all(frames[hf].depth(p, hframe[hf], dv * x)[0] <= .008 for hf in hit))
                if s > MAXS:
                    continue
                # new crossings in other frames and the largest gap (body floating off the pad)
                after = [frames[hf].depth(p, hframe[hf], dv * s)[0] for hf in range(h)]
                gaps = [frames[hf].gap(p, hframe[hf], dv * s) for hf in range(h)]
                sgap = 0.
                for q in sup:
                    qs = q.world(0, q.samples[::2])
                    sgap = max(sgap, cKDTree(pw + dv * s).query(qs)[0].min())
                opts[dn] = dict(shift_mm=round(s * 1000), after_worst_mm=round(max(after) * 1000, 1),
                                body_gap_max_mm=round(max(gaps) * 1000, 1), support_gap_mm=round(sgap * 1000, 1))
            rec["options"] = dict(sorted(opts.items(), key=lambda kv: kv[1]["shift_mm"]))
            rec["supports"] = [q.name for q in sup]
            rec["moving"] = p.moving
        res["parts"].append(rec)
        print(key, p.name, rec["worst_mm"], rec.get("need_mm") or list(rec["options"].items())[:2], flush=True)
    return key, res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--only", nargs="*")
    ap.add_argument("--workers", type=int, default=5)
    a = ap.parse_args()
    keys = a.only or list(TARGETS)
    out = json.loads(a.out.read_text()) if a.out.exists() else {}
    with Pool(a.workers) as pool:
        for k, r in pool.imap_unordered(measure, keys):
            out[k] = r
            a.out.write_text(json.dumps(out, indent=1, default=lambda o: o.item() if hasattr(o, "item") else str(o)))


if __name__ == "__main__":
    main()
