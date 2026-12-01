"""Before/after point sheets from measure.json (supporting images only; numbers come from measure.json).

  CLASH_VIEW=<bundle> python3 work/clash_proposals_20261201/sheets.py
Each panel: the body's surface points near the part (grey), the part now (red: inside the body), and the part
moved by the proposed shift (green). Front view = x/z, side view = y/z (forward is to the left).
"""
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import measure as M  # noqa: E402

CASES = [  # key, part, shift direction, shift mm (from measure.json), title
    ("dumbbell_curl", "dumbbell_head#r3", (1, 0, 0), None, "out", "dumbbell_curl: dumbbell head in the thigh"),
    ("snatch", "barbell_shaft#r4", (0, -1, 0), None, "forward", "snatch: bar through the face"),
    ("incline_dumbbell_bench_press", "seat_pad#r3", None, None, None, "incline_dumbbell_bench_press: sitting into the seat"),
    ("nordic_curl", "ankle_roller#r0", None, None, None, "nordic_curl: ankle roller in the shins"),
]


def main():
    res = json.loads((HERE / "measure.json").read_text())
    manifest = json.loads((M.VIEW / "data/wgm_manifest.json").read_text())
    cat = M.S.catalog((M.VIEW / "data/parts.bin").read_bytes())
    for key, pname, dv, s, dn, title in CASES:
        rec = next(r for r in res[key]["parts"] if r["part"] == pname)
        hf = rec["worst_frame"]
        if rec.get("zones"):
            z = rec["zones"].get("head") or rec["zones"]["all"]
            hf, s = z["worst_frame"], z["need_mm"][dn]
            if dv[0]:
                dv = (np.sign(rec["center"][0]) or 1, 0, 0)
        else:
            x = json.loads((HERE / "pad_extra.json").read_text())[key][pname]
            s, dv, dn = x["shift_mm"], x["dir"], "away from the body"
        _, n, parts = M.S.load_parts(M.VIEW, key, cat, manifest)
        p = next(q for q in parts if q.name == pname)
        human, reg, btri, ti, u1, u2, sreg = M.body_setup(key)
        h = len(human)
        f = int(np.rint(hf * (n - 1) / max(h - 1, 1)))
        fr = M.Frame(human[hf], reg, btri, ti, u1, u2, sreg, M.ARM if res[key]["mode"] != "pad" else set())
        shift = np.asarray(dv, float) * s / 1000
        before = p.world(f, p.samples[::2])
        after = before + shift
        ins = p.inside_depth(f, fr.pts) > 0
        lo, hi = np.minimum(before.min(0), after.min(0)) - .12, np.maximum(before.max(0), after.max(0)) + .12
        near = np.all((fr.bs > lo) & (fr.bs < hi), axis=1)
        fig, ax = plt.subplots(1, 2, figsize=(10, 5))
        for a, (i, j, lab) in zip(ax, [(0, 2, "front (x, z)"), (1, 2, "side (y, z; forward = left)")]):
            a.scatter(fr.bs[near, i], fr.bs[near, j], s=1, c="#bbbbbb")
            a.scatter(fr.pts[ins, i], fr.pts[ins, j], s=2, c="#7a0000", label="body inside the part")
            a.scatter(before[:, i], before[:, j], s=1, c="#d62728", alpha=.5, label="now")
            a.scatter(after[:, i], after[:, j], s=1, c="#2ca02c", alpha=.5, label=f"moved {s} mm {dn}")
            a.set_aspect("equal")
            a.set_title(lab)
        ax[0].legend(loc="lower left", markerscale=6, fontsize=8)
        fig.suptitle(f"{title} - frame {hf}, depth {rec['per_frame'][hf]} mm")
        fig.tight_layout()
        out = HERE / f"{key}.png"
        fig.savefig(out, dpi=90)
        plt.close(fig)
        print(out)


if __name__ == "__main__":
    main()
