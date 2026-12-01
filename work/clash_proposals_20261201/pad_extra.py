"""Extra pad numbers on top of measure.json (read-only): worst depth per body region, and the shift along the pad's
direction pointing away from the body (the body's outward normal where it is inside the pad) that leaves <= 8 mm in every frame.

  CLASH_VIEW=<bundle> python3 work/clash_proposals_20261201/pad_extra.py
"""
import json
from multiprocessing import Pool
from pathlib import Path
import sys

import numpy as np
from scipy.spatial import cKDTree

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import measure as M  # noqa: E402


def run(key):
    res = json.loads((HERE / "measure.json").read_text())[key]
    manifest = json.loads((M.VIEW / "data/wgm_manifest.json").read_text())
    cat = M.S.catalog((M.VIEW / "data/parts.bin").read_bytes())
    _, n, parts = M.S.load_parts(M.VIEW, key, cat, manifest)
    human, reg, btri, ti, u1, u2, sreg = M.body_setup(key)
    h = len(human)
    hframe = np.rint(np.arange(h) * (n - 1) / max(h - 1, 1)).astype(int)
    frames = [M.Frame(human[i], reg, btri, ti, u1, u2, sreg, set()) for i in range(h)]
    out = {}
    for rec in res["parts"]:
        p = next(q for q in parts if q.name == rec["part"])
        hit = [i for i, d in enumerate(rec["per_frame"]) if d >= 5]
        # per region: body points inside the pad (d1) only, which is what "sinking" means
        byreg = {}
        nsum = np.zeros(3)
        for hf in hit:
            fr = frames[hf]
            d1 = p.inside_depth(hframe[hf], fr.pts)
            for r in set(fr.preg[d1 > .002].tolist()):
                byreg[r] = max(byreg.get(r, 0.), float(d1[fr.preg == r].max()))
            db = p.inside_depth(hframe[hf], fr.bs)
            m = db > .002
            if m.any():
                nsum += (fr.bn[m] * db[m, None]).sum(0)   # body's outward normal where it is inside the pad
        if np.linalg.norm(nsum) < 1e-9:
            continue
        dv = nsum / np.linalg.norm(nsum)           # move the pad away from the body
        s = M.search(lambda x: all(frames[hf].depth(p, hframe[hf], dv * x)[0] <= .008 for hf in hit))
        o = dict(dir=[round(float(x), 2) for x in dv], by_region_mm={k: round(v * 1000, 1) for k, v in byreg.items()},
                 per_frame_min_mm=min(rec["per_frame"]), per_frame_max_mm=max(rec["per_frame"]))
        if s <= M.MAXS:
            gaps = [frames[i].gap(p, hframe[i], dv * s) for i in range(h)]
            o.update(shift_mm=round(s * 1000), body_gap_max_mm=round(max(gaps) * 1000, 1))
        out[rec["part"]] = o
        print(key, rec["part"], o, flush=True)
    return key, out


def main():
    res = json.loads((HERE / "measure.json").read_text())
    keys = [k for k, v in res.items() if v["mode"] == "pad" and v["parts"]]
    out = {}
    with Pool(5) as pool:
        for k, o in pool.imap_unordered(run, keys):
            out[k] = o
    (HERE / "pad_extra.json").write_text(json.dumps(dict(sorted(out.items())), indent=1))


if __name__ == "__main__":
    main()
