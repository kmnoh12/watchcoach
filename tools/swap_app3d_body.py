#!/usr/bin/env python3
"""Body swap in one go: convert, apply the contact rules, measure, list only the clips that got worse.

  python3 -B tools/swap_app3d_body.py --source <finished V5 bundle> [--clips a b]

Works on a copy in work/viewer3d-newbody; the source bundle is only read. Results are kept with the files' hashes in
work/body_swap_state.json, so after a rule or body change only the clips whose output changed are measured again.
Worse = a contact of 8 mm or more that is 5 mm deeper than before, a hand point that slid on its grip by more than 2 mm,
or a foot more than 4 mm under the floor that was not there before.
"""
import argparse
import hashlib
import json
import shutil
import subprocess
import sys
from multiprocessing import Pool
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import app3d_body_v7 as A
import sweep_app3d_clashes as SW

ROOT = Path(__file__).resolve().parent.parent
OUT, STATE = ROOT / "work/viewer3d-newbody", ROOT / "work/body_swap_state.json"


def digest(bundle, k):
    h = hashlib.sha1()
    for p in (bundle / "human_v5" / f"{k}.bin", bundle / "data" / f"{k}.json", bundle / "data" / f"{k}.wgm"):
        h.update(p.read_bytes() if p.exists() else b"-")
    return h.hexdigest()


def contacts(bundle, k):
    found = SW.sweep_clip((str(bundle), k), pair_filter=lambda a, b: False)[1]["findings"]
    return {f["b"].split("#")[-1]: [round(float(f["depth_mm"]), 1), int(f["frame"]), "/".join(map(str, f["regions"])), f["b"]] for f in found}


def setup(src, out):
    global RIG, NEW, CAT, MAN, SRC, DST
    SRC, DST = Path(src), Path(out)
    RIG = A.Rig(json.loads((SRC / "human_v5/base.json").read_text()))
    CAT, MAN = SW.catalog((SRC / "data/parts.bin").read_bytes()), json.loads((SRC / "data/wgm_manifest.json").read_text())


def pose_checks(k):
    """how far a hand slid on what it holds, and the lowest point of the feet (before, now), mm"""
    a, P = A.decode((SRC / "human_v5" / f"{k}.bin").read_bytes())
    _, Q = A.decode((DST / "human_v5" / f"{k}.bin").read_bytes())
    foot = lambda w: w[:, [j for j, n in enumerate(RIG.names) if n.startswith(("foot_", "ball_"))]].sum(1) > .5
    o = dict(foot=[round(float(P[:, foot(RIG.OW), 2].min() * 1000), 1), round(float(Q[:, foot(RIG.VW), 2].min() * 1000), 1)], slip=0.)
    if len(P) != len(Q):
        return o
    hw, old, parts = RIG.VW[:, RIG.hand].sum(1), P[:, RIG.near], None
    for left in (True, False):
        h = np.flatnonzero(RIG.same & (hw >= .7) & ((RIG.V[:, 0] > 0) == left))
        if np.linalg.norm(Q[:, h] - old[:, h], axis=2).max() < 1e-3:
            continue
        if parts is None:
            parts = [SW.load_parts(b, k, CAT, MAN) for b in (SRC, DST)]
        n, f = parts[0][1], len(P) // 2
        at = lambda i: int(round(a[i] * (n - 1)))
        near = [int((p.tree.query(p.to_local(at(f), old[f, h]))[0] < .012).sum()) for p in parts[0][2]]
        if len(parts[0][2]) != len(parts[1][2]) or max(near) < 8:
            continue
        p, q = (x[2][int(np.argmax(near))] for x in parts)
        for i in np.unique(np.linspace(0, len(P) - 1, 9).astype(int)):
            d = [np.sort(x.tree.query(x.to_local(at(i), X[i, h]))[0])[:20] for x, X in ((p, old), (q, Q))]
            o["slip"] = max(o["slip"], round(float(np.abs(d[0] - d[1]).max() * 1000), 2))
    return o


def measure(job):
    k, before = job
    return k, contacts(SRC, k) if before else None, contacts(DST, k), pose_checks(k)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--source", type=Path, required=True)
    ap.add_argument("--clips", nargs="*")
    ap.add_argument("--workers", type=int, default=2)
    ap.add_argument("--no-convert", action="store_true", help="measure what is already in work/viewer3d-newbody")
    a = ap.parse_args()
    src = a.source.resolve()
    keys = a.clips or sorted(p.stem for p in (src / "human_v5").glob("*.bin"))
    if not a.no_convert:
        assert OUT.resolve() != src
        for k in keys:
            for p in (src / "data").glob("*"):
                if p.name in (f"{k}.json", f"{k}.wgm"):
                    (OUT / "data").mkdir(parents=True, exist_ok=True)
                    shutil.copyfile(p, OUT / "data" / p.name)
        subprocess.run([sys.executable, "-B", "-W", "ignore", str(ROOT / "tools/convert_app3d_body_v7.py"), str(OUT), "--source", str(src),
                        "--workers", str(a.workers), *(["--clips", *a.clips] if a.clips else [])], check=True)
    st = json.loads(STATE.read_text()) if STATE.exists() else {}
    jobs, hs = [], {}
    for k in keys:
        hs[k] = digest(src, k), digest(OUT, k)
        s = st.get(k, {})
        if s.get("new_hash") != hs[k][1] or s.get("old_hash") != hs[k][0]:
            jobs.append((k, s.get("old_hash") != hs[k][0]))
    print(f"{len(keys)} clips, {len(jobs)} changed and measured again", flush=True)
    with Pool(a.workers, setup, (str(src), str(OUT)), maxtasksperchild=40) as pool:
        for i, (k, b, n, pose) in enumerate(pool.imap_unordered(measure, jobs)):
            s = st.setdefault(k, {})
            s.update(old_hash=hs[k][0], new_hash=hs[k][1], new=n, pose=pose, **({"old": b} if b is not None else {}))
            if i % 10 == 9:
                STATE.write_text(json.dumps(st))
    STATE.write_text(json.dumps(st))
    worse = []
    for k in keys:
        s = st[k]
        for r, v in s["new"].items():
            o = s["old"].get(r, [0])[0]
            if v[0] >= 8 and v[0] - o >= 5:
                worse.append((round(v[0] - o, 1), k, f"{v[3]} {v[2]} {o} -> {v[0]} mm, frame {v[1]}"))
        f = s.get("pose", {}).get("foot", [0, 0])
        if f[1] < min(-4, f[0] - 3):
            worse.append((round(f[0] - f[1], 1), k, f"feet {f[0]} -> {f[1]} mm"))
        if s.get("pose", {}).get("slip", 0) > 2:
            worse.append((s["pose"]["slip"], k, "hand slid on its grip, mm"))
    top = lambda s, w: max([v[0] for v in s[w].values()] or [0])
    print(f"contacts over 10 mm: before {sum(top(st[k], 'old') > 10 for k in keys)}, now {sum(top(st[k], 'new') > 10 for k in keys)} clips")
    print(f"{len({w[1] for w in worse})} clips worse:")
    for d, k, t in sorted(worse, reverse=True):
        print(f"  {k:44s} +{d:<6} {t}")


if __name__ == "__main__":
    main()
