"""Last body step of the refresh: replace the finished V5 body of a bundle with the approved body V7.

  python3 tools/convert_app3d_body_v7.py <bundle folder> [--source <V5 bundle>] [--clips id ...] [--workers 3]

Runs after every equipment/pose step, which all keep working on the V5 body they were written for. Reads each clip's
baked frames, takes the skeleton from them (tools/app3d_body_v7.py) and writes the same motion on V7 with the hands
unchanged; supports and elbows are then fitted to it (tools/app3d_body_v7_contacts.py). With --source the bundle's own
data folder must hold unfitted equipment. --source reads the V5 clips from another finished bundle instead of converting in place.
"""
import argparse
import json
from multiprocessing import Pool
import os
from pathlib import Path

os.environ.setdefault("VECLIB_MAXIMUM_THREADS", "2")
import numpy as np

from app3d_body_v7 import Rig, decode
from app3d_body_v7_contacts import Fitter
from build_app3d_v5 import pack_motion

RIG = FIT = None


def setup(base, data=None):
    global RIG, FIT
    b = json.loads(Path(base).read_text())
    RIG = Rig(b)
    FIT = Fitter(RIG, b, Path(data)) if data else None


def convert(job):
    src, dst = map(Path, job)
    acts, P = decode(src.read_bytes())
    if P.shape[1] != len(RIG.O):
        raise ValueError(f"{src.name}: {P.shape[1]} vertices, expected the V5 body ({len(RIG.O)})")
    S, info = RIG.skeleton(P)
    Q, fitted = FIT(src.stem, acts, P, S, info)
    blob, error = pack_motion(dict(acts=acts, frames=Q), len(RIG.V))
    dst.write_bytes(blob)
    row = dict(frames=len(acts), bones_mm=round(info["core_mm"], 3), pack_mm=round(error, 4),
               elbow_move_mm=round(max(info[s]["elbow_move_mm"] for s in "lr"), 2), fitted=fitted)
    if getattr(FIT, "last_overlay", None):
        row["_overlay"] = FIT.last_overlay
    return src.stem, row


def view_centres(rig):
    """The four body centres the viewer aims its camera by, at the spots they had on the V5 body."""
    out = {}
    for name in ("clavicle_l", "clavicle_r", "neck_01", "pelvis"):
        j = rig.ni[name]
        goal = rig.OW[:, j] @ rig.O / rig.OW[:, j].sum()
        ids = np.flatnonzero(rig.VW[:, j] > 1e-6)
        x, w = rig.V[ids], rig.VW[ids, j] / rig.VW[ids, j].sum()
        d = x - w @ x
        w = w * (1 + d @ np.linalg.solve((d * w[:, None]).T @ d + 1e-9 * np.eye(3), goal - w @ x))
        assert np.linalg.norm(w @ x - goal) < 1e-4
        out[name] = [[int(i), round(float(k), 7)] for i, k in zip(ids, w)]
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("bundle", type=Path)
    ap.add_argument("--source", type=Path)
    ap.add_argument("--clips", nargs="+")
    ap.add_argument("--workers", type=int, default=2)
    a = ap.parse_args()
    out, src = a.bundle / "human_v5", (a.source or a.bundle) / "human_v5"
    base = json.loads((src / "base.json").read_text())
    assert base["vertices"] == 1401, "the source bundle must carry the finished V5 body"
    manifest = json.loads((src / "manifest.json").read_text())
    ids = a.clips or [c["id"] for c in manifest["clips"]]
    out.mkdir(parents=True, exist_ok=True)
    jobs = [(str(src / f"{k}.bin"), str(out / f"{k}.bin")) for k in ids]
    with Pool(a.workers, setup, (str(src / "base.json"), str(a.bundle / "data")), maxtasksperchild=40) as pool:
        rows = dict(pool.imap_unordered(convert, jobs, 4))
    overlays = {k: r.pop("_overlay") for k, r in rows.items() if "_overlay" in r}
    man_path = a.bundle / "data/wgm_manifest.json"
    if overlays and man_path.exists():
        man = json.loads(man_path.read_text())
        mo = man.setdefault("machineOverlays", {})
        for k, (added_targets, count) in overlays.items():
            if k in mo:
                mo[k].setdefault("targets", {}).update(added_targets)
                mo[k]["count"] = count
        man_path.write_text(json.dumps(man, ensure_ascii=False, separators=(",", ":")))
    setup(src / "base.json")
    watch = json.loads((src / "watch.json").read_text())
    spots = np.array(watch["anchor_rest"]).reshape(-1, 3)
    d = np.linalg.norm(RIG.V[None] - spots[:, None], axis=2)
    assert d.min(1).max() < 1e-5, "the watch's three wrist points are not on the new body"
    watch["anchors"] = d.argmin(1).tolist()
    (out / "watch.json").write_text(json.dumps(watch, separators=(",", ":")) + "\n")
    base.update(vertices=len(RIG.V), rest=RIG.V.ravel().tolist(), triangles=RIG.T.ravel().tolist())
    order = np.argsort(-RIG.VW, axis=1)[:, :4]
    base.update(joints=order.tolist(), weights=np.take_along_axis(RIG.VW, order, 1).round(7).tolist())
    base["view_centres"] = view_centres(RIG)
    (out / "base.json").write_text(json.dumps(base, separators=(",", ":")))
    if a.source:
        (out / "manifest.json").write_bytes((src / "manifest.json").read_bytes())
    worst = max(rows, key=lambda k: rows[k]["bones_mm"])
    (a.bundle / "body_v7_report.json").write_text(json.dumps(dict(sorted(rows.items())), separators=(",", ":")))
    print(f"body V7: {len(rows)} clips, worst skeleton fit {rows[worst]['bones_mm']} mm ({worst})")


if __name__ == "__main__":
    main()
