"""Contained geometry fixes for parts that run through each other (last pipeline step, after the Smith details).

  python3 tools/fit_app3d_clash_fixes.py <viewer3d stage>            # fix, then check
  python3 tools/fit_app3d_clash_fixes.py <viewer3d stage> --check    # check only

Found by tools/sweep_app3d_clashes.py (work/unify_audit_20261201/CLASH_SWEEP.md). Each fix moves or shortens
a part without touching a mechanism, a track's shape or the human clip: a constant offset on a record's base
position (the per-frame deltas stay) or the far end of a box pulled in (a new catalog part, the record's pid
swapped). The JSON object the record redraws gets the same edit, so the viewer's live plate load (which
matches overlay records to JSON plates, collars and sleeves) and the later tools keep finding it.

  * smith_shoulder_press: the loaded plates sat on the rail line (x 0.732..0.768), cut by the vertical rails,
    the carriage blocks and, near the top, the rail mounts. Plates (rubber body + hub) slide out along the
    sleeve to 4 mm off the carriage's outer face, the spring collars follow 1.5 mm outside them.
  * smith_squat: the hook arms (to y 0.055) ran through the rack teeth (from y -0.018) and the bearing sleeves
    scraped the teeth fronts. Arms end 3 cm behind the carriage, teeth stand 3.3 cm off the upright face,
    8 mm between them and 3.8 cm clear of the carriage.
  * smith_jm_press, smith_flat_bench_press: the same hook arms / teeth fix; the upturned hook tips move back with
    the arm ends.
  * incline_pin chest press, both seated cable rows, the pin shoulder press and the dip machine: a frame tie laid out
    for the old stack position ran into the kit tower's moving plates. Its tower end is pulled back along the tie
    into the tower's inner side panel, or to 8 mm off the stack face where the tower is open on that side.
  * FIXES below: clips whose loaded plates or small parts cross a frame member, same two operations.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import struct
import sys

import numpy as np
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from app3d_tower_kit import record_spans  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402

PLATE_GAP = .004      # loaded plate to carriage face
COLLAR_GAP = .0015    # collar to plate (the viewer's PLATE_GAP)


def base(name):
    return re.sub(r"(\.\d+)$", "", name)


def _axis(axis):
    if np.ndim(axis) == 0:
        u = np.zeros(3)
        u[int(axis)] = 1.
        return u
    u = np.asarray(axis, float)
    return u / np.linalg.norm(u)


class Clip:
    def __init__(self, view: Path, key: str, parts: "Catalog"):
        self.view, self.key, self.cat = view, key, parts
        self.jpath, self.wpath = view / "data" / f"{key}.json", view / "data" / f"{key}.wgm"
        self.raw = json.loads(self.jpath.read_text())
        self.blob = bytearray(self.wpath.read_bytes())
        self.spans = record_spans(bytes(self.blob))

    # --- JSON ---------------------------------------------------------------
    def objects(self, pattern):
        return [(i, o) for i, o in enumerate(self.raw["objects"]) if re.fullmatch(pattern, base(o["name"]))]

    @staticmethod
    def obj_box(o):
        v = np.asarray(o["verts"], float).reshape(-1, 3)
        M = np.asarray(o["m"][0], float).reshape(4, 4)
        w = v @ M[:3, :3] + M[3, :3]
        return w.min(0), w.max(0)

    @staticmethod
    def obj_shift(o, d):
        for m in o["m"]:
            for k in range(3):
                m[12 + k] = round(m[12 + k] + float(d[k]), 6)

    @staticmethod
    def obj_trim(o, axis, end, delta):
        """Pull the end of the object at world +axis (end=1) or -axis (end=-1) in by delta. `axis` is 0/1/2 or a
        world unit vector (a beam's own long axis)."""
        v = np.asarray(o["verts"], float).reshape(-1, 3)
        M3 = np.asarray(o["m"][0], float).reshape(4, 4)[:3, :3]
        w = v @ M3
        u = _axis(axis)
        c = w @ u
        far = (c - (c.min() + c.max()) / 2) * end > 0
        step = -end * delta * u
        v[far] += step @ np.linalg.inv(M3)
        o["verts"] = np.round(v, 6).ravel().tolist()

    # --- records ------------------------------------------------------------
    def rec(self, k):
        off = self.spans[k][0]
        pid, r, g, b, mat, flags, nf = struct.unpack_from("<H3BBBxH", self.blob, off)
        b0 = np.array(struct.unpack_from("<10f", self.blob, off + 10))
        return off, pid, mat, nf, b0

    def rec_box0(self, k):
        off, pid, mat, nf, b0 = self.rec(k)
        v = self.cat.verts(pid) * b0[7:]
        w = Rotation.from_quat(b0[3:7]).apply(v) + b0[:3]
        return w.min(0), w.max(0)

    def records_in(self, lo, hi, grow=.004):
        out = []
        for k in range(len(self.spans)):
            rlo, rhi = self.rec_box0(k)
            if np.all(rlo > lo - grow) and np.all(rhi < hi + grow):
                out.append(k)
        return out

    def records_like(self, lo, hi, tol=.015):
        """Records that redraw the object with this box (not the smaller parts that happen to sit inside it)."""
        return [k for k in range(len(self.spans))
                if np.abs(np.concatenate(self.rec_box0(k)) - np.concatenate([lo, hi])).max() < tol]

    def union_box(self, recs):
        boxes = [self.rec_box0(k) for k in recs]
        return np.min([b[0] for b in boxes], 0), np.max([b[1] for b in boxes], 0)

    def rec_shift(self, k, d):
        off, *_ , b0 = self.rec(k)
        struct.pack_into("<3f", self.blob, off + 10, *(b0[:3] + d))

    def rec_trim(self, k, axis, end, delta):
        off, pid, mat, nf, b0 = self.rec(k)
        rot, s = Rotation.from_quat(b0[3:7]), b0[7:]
        v = self.cat.verts(pid)
        w = rot.apply(v * s)
        u = _axis(axis)
        c = w @ u
        far = (c - (c.min() + c.max()) / 2) * end > 0
        step = -end * delta * u
        v = v.copy()
        v[far] += rot.inv().apply(step) / s
        struct.pack_into("<H", self.blob, off, self.cat.add_like(pid, v))

    def save(self):
        record_spans(bytes(self.blob))
        self.wpath.write_bytes(bytes(self.blob))
        self.jpath.write_text(json.dumps(self.raw, separators=(",", ":")))


class Catalog:
    def __init__(self, path: Path):
        self.path = path
        stock = path.read_bytes()
        self.magic, self.count = struct.unpack_from("<4sI", stock)
        self.stock = stock
        self.recs = list(catalog_records(stock))
        self.extra = []

    def verts(self, pid):
        rec = self.recs[pid] if pid < len(self.recs) else self.extra[pid - len(self.recs)]
        nv = struct.unpack_from("<H", rec)[0]
        mn = np.array(struct.unpack_from("<3f", rec, 8))
        sc = np.array(struct.unpack_from("<3f", rec, 20))
        return mn + np.frombuffer(rec, "<u2", nv * 3, 32).reshape(-1, 3) * sc

    def add_like(self, pid, verts):
        """A copy of part `pid` (same triangles, shading flags, UVs) with new vertex positions."""
        rec = self.recs[pid] if pid < len(self.recs) else self.extra[pid - len(self.recs)]
        nv, nt, flags = struct.unpack_from("<HHB", rec)
        mn, mx = verts.min(0), verts.max(0)
        sc = np.maximum((mx - mn) / 65535.0, 1e-9)
        q = np.rint((verts - mn) / sc).clip(0, 65535).astype("<u2")
        new = struct.pack("<HHB3x6f", nv, nt, flags, *mn.tolist(), *sc.tolist()) + q.tobytes() + rec[32 + nv * 6:]
        assert len(new) == len(rec)
        self.extra.append(new)
        return len(self.recs) + len(self.extra) - 1

    def save(self):
        if self.extra:
            self.path.write_bytes(struct.pack("<4sI", self.magic, self.count + len(self.extra)) + self.stock[8:] +
                                  b"".join(self.extra))


# ---------------------------------------------------------------------------
# fixes
# ---------------------------------------------------------------------------

def seat_plates_outboard(c: Clip, carriage=r"bearing(_sleeve)?", plate=r"plate", collar=r"collar"):
    """Loaded plates outside the carriage blocks (both sides), collars just outside the plates."""
    moved = []
    plate_recs = {k for _, o in c.objects(plate) for k in c.records_in(*c.obj_box(o))}
    carr = [c.union_box([k for k in c.records_in(*c.obj_box(o)) if k not in plate_recs]) for _, o in c.objects(carriage)]
    for i, o in c.objects(plate):
        recs = c.records_in(*c.obj_box(o))
        assert recs, f"{c.key}: no overlay record for {o['name']}"
        lo, hi = c.union_box(recs)          # what is drawn (the printed plate is not the JSON disc's size)
        side = np.sign((lo[0] + hi[0]) / 2)
        face = max(h[0] for l, h in carr if np.sign(l[0] + h[0]) == side) if side > 0 else \
            min(l[0] for l, h in carr if np.sign(l[0] + h[0]) == side)
        inner = lo[0] if side > 0 else hi[0]
        need = face + side * PLATE_GAP
        dx = need - inner
        if dx * side <= 1e-4:
            continue
        d = np.array([dx, 0, 0])
        for k in recs:
            c.rec_shift(k, d)
        c.obj_shift(o, d)
        moved.append(f"{o['name']} {dx * 1000:+.1f} mm x ({len(recs)} records)")
        outer = (hi[0] if side > 0 else lo[0]) + dx
        for j, q in c.objects(collar):
            crecs = c.records_in(*c.obj_box(q))
            assert crecs, f"{c.key}: no overlay record for {q['name']}"
            qlo, qhi = c.union_box(crecs)
            if np.sign(qlo[0] + qhi[0]) != side:
                continue
            q_in = qlo[0] if side > 0 else qhi[0]
            dq = outer + side * COLLAR_GAP - q_in
            if dq * side <= 0:
                continue
            for k in crecs:
                c.rec_shift(k, np.array([dq, 0, 0]))
            c.obj_shift(q, np.array([dq, 0, 0]))
            moved.append(f"{q['name']} {dq * 1000:+.1f} mm x ({len(crecs)} records)")
    return moved


def smith_squat_hooks(c: Clip, arm_out=.030, gap=.008):
    """Hook arms end `arm_out` behind the carriage, teeth start `gap` behind the arms, on the upright's face."""
    done = []
    for i, arm in c.objects(r"hook_arm"):
        alo, ahi = c.obj_box(arm)
        carr = min((c.obj_box(o) for _, o in c.objects(r"bearing_sleeve")),
                   key=lambda b: np.abs((b[0] + b[1]) / 2 - (alo + ahi) / 2)[:2].sum())
        toward = 1 if ahi[1] > carr[1][1] else -1
        back = carr[1][1] if toward > 0 else carr[0][1]
        end_now = ahi[1] if toward > 0 else alo[1]
        end_new = back + toward * arm_out
        delta = (end_now - end_new) * toward
        if delta > 1e-4:
            for k in c.records_in(alo, ahi):
                c.rec_trim(k, 1, toward, delta)
            c.obj_trim(arm, 1, toward, delta)
            done.append(f"{arm['name']} -{delta * 1000:.1f} mm")
            # an upturned hook tip at the arm's end (bench Smith clips) moves back with the end
            for _, tip in c.objects(r"hook_tip"):
                tlo, thi = c.obj_box(tip)
                if np.sign(tlo[0] + thi[0]) != np.sign(alo[0] + ahi[0]) or abs((thi[1] if toward > 0 else tlo[1]) - end_now) > .01:
                    continue
                d = np.array([0, -toward * delta, 0])
                for k in c.records_in(tlo, thi):
                    c.rec_shift(k, d)
                c.obj_shift(tip, d)
                done.append(f"{tip['name']} {-toward * delta * 1000:+.1f} mm y")
        side = np.sign(alo[0] + ahi[0])
        for j, t in c.objects(r"rack_tooth"):
            tlo, thi = c.obj_box(t)
            if np.sign(tlo[0] + thi[0]) != side:
                continue
            front_now = tlo[1] if toward > 0 else thi[1]
            front_new = end_new + toward * gap
            dt = (front_new - front_now) * toward
            if dt <= 1e-4:
                continue
            recs = c.records_in(tlo, thi)
            for k in recs:
                c.rec_trim(k, 1, -toward, dt)
            c.obj_trim(t, 1, -toward, dt)
            done.append(f"{t['name']} -{dt * 1000:.1f} mm ({len(recs)} rec)")
    return done


def tie_clears_stack(c: Clip, beam=r"mid_cross_beam|tower_tie_mid|tower_mid_tie|outlet_crossrail", gap=.008):
    """A frame tie laid out for an older stack position runs into the kit tower's moving plates. Its tower end is
    pulled back along the tie's own axis: into the tower's inner side panel when one stands between the tie and
    the plates (the thin static full-height sheet), else to `gap` off the plates' face (a tower open on that side).
    Other ends, the tie's section and its height stay."""
    done = []
    plates = [c.rec_box0(k) for _, o in c.objects(r"selected_plate_\d+") for k in c.records_in(*c.obj_box(o))]
    assert plates, f"{c.key}: no selected plates"
    for _, o in c.objects(beam):
        blo, bhi = c.obj_box(o)
        recs = c.records_like(blo, bhi)
        assert recs, f"{c.key}: no overlay record for {o['name']}"
        w = np.asarray(o["verts"], float).reshape(-1, 3) @ np.asarray(o["m"][0], float).reshape(4, 4)[:3, :3]
        u = np.linalg.svd(w - w.mean(0))[2][0]
        u = u * np.sign(u[0])                                        # +x pointing
        # a cable run laid inside the tie (same length, along it) is cut back with it
        span = lambda lo, hi: float(np.abs(hi - lo) @ np.abs(u))
        recs += [k for k in c.records_in(blo, bhi) if k not in recs and span(*c.rec_box0(k)) > .8 * span(blo, bhi)]
        for side in (1, -1):
            stack = [(l, h) for l, h in plates if np.sign(l[0] + h[0]) == side and l[2] < bhi[2] + .5]
            if not stack:
                continue
            slo, shi = np.min([l for l, _ in stack], 0), np.max([h for _, h in stack], 0)
            # small parts riding on the stack's face (selector pin knobs) count as the stack
            for k in range(len(c.spans)):
                l, h = c.rec_box0(k)
                if (np.all(l[:2] > slo[:2] - .03) and np.all(h[:2] < shi[:2] + .03) and
                        l[2] > slo[2] - .01 and h[2] < shi[2] + .01):
                    slo, shi = np.minimum(slo, l), np.maximum(shi, h)
            inner = abs(slo[0] if side > 0 else shi[0])               # the stack's face toward the middle
            end = abs(bhi[0] if side > 0 else blo[0])
            if end <= inner - gap or not (blo[1] < shi[1] and bhi[1] > slo[1]):
                continue
            panel = None
            for k in range(len(c.spans)):
                l, h = c.rec_box0(k)
                cx = (l[0] + h[0]) / 2 * side
                if (h[0] - l[0] < .03 and h[2] - l[2] > 1. and .3 < cx < inner and
                        l[1] <= blo[1] + .004 and h[1] >= bhi[1] - .004 and l[2] <= blo[2] and h[2] >= bhi[2]):
                    panel = cx if panel is None else max(panel, cx)
            target = panel if panel is not None else inner - gap
            if end <= target + 1e-4:
                continue
            along = (end - target) / abs(u[0])
            for k in recs:
                c.rec_trim(k, u, side, along)
            c.obj_trim(o, u, side, along)
            done.append(f"{o['name']} {'+x' if side > 0 else '-x'} end -{along * 1000:.1f} mm along the tie "
                        f"(to {'the panel' if panel is not None else 'the stack face'} at x {side * target:+.3f})")
    return done


FIXES = {
    "smith_shoulder_press": seat_plates_outboard,
    "smith_squat": smith_squat_hooks,
    "chest_press_variants~m=incline_pin": tie_clears_stack,
    "seated_cable_row~m=fix3": tie_clears_stack,
    "seated_cable_row_neutral15": tie_clears_stack,
    "shoulder_press_machine~m=pin": tie_clears_stack,
    "dip_machine": tie_clears_stack,
    "smith_jm_press": smith_squat_hooks,
    "smith_flat_bench_press": smith_squat_hooks,
}


def convert(view: Path, keys):
    manifest_path = view / "data" / "wgm_manifest.json"
    manifest = json.loads(manifest_path.read_text())
    cat = Catalog(view / "data" / "parts.bin")
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        if overlay.get("clashFixes"):
            print(f"{key}: clash fixes already applied")
            continue
        c = Clip(view, key, cat)
        done = FIXES[key](c)
        if not done:
            print(f"{key}: nothing to fix")
            continue
        c.save()
        overlay["clashFixes"] = len(done)
        print(f"{key}: " + "; ".join(done))
    cat.save()
    manifest_path.write_text(json.dumps(manifest, separators=(",", ":")))


# pairs that must not intersect at any frame after the fix (sweep part names are JSON base names)
MUST_CLEAR = {
    "smith_shoulder_press": [(r"plate|detail", r"vertical_rail|rail_mount|bearing|post|base")],
    "smith_squat": [(r"hook_arm|bearing_sleeve", r"rack_tooth")],
    "chest_press_variants~m=incline_pin": [(r"selected_plate_\d+", r"mid_cross_beam")],
    "seated_cable_row~m=fix3": [(r"selected_plate_\d+", r"outlet_crossrail")],
    "seated_cable_row_neutral15": [(r"selected_plate_\d+", r"outlet_crossrail")],
    "shoulder_press_machine~m=pin": [(r"selected_plate_\d+", r"tower_tie_mid")],
    "dip_machine": [(r"selected_plate_\d+", r"tower_mid_tie")],
    "smith_jm_press": [(r"hook_arm|hook_tip|bearing_sleeve", r"rack_tooth")],
    "smith_flat_bench_press": [(r"hook_arm|hook_tip|bearing_sleeve", r"rack_tooth")],
}


def check(view: Path, keys):
    import sweep_app3d_clashes as sweep
    bad = []
    for key in keys:
        _, res = sweep.sweep_clip((str(view), key))
        for f in res["findings"]:
            if f["kind"] != "part":
                continue
            a, b = (base(x.split("#")[0]) for x in (f["a"], f["b"]))
            for pa, pb in MUST_CLEAR.get(key, []):
                if (re.fullmatch(pa, a) and re.fullmatch(pb, b)) or (re.fullmatch(pa, b) and re.fullmatch(pb, a)):
                    bad.append(f"{key}: {f['a']} x {f['b']} {f['depth_mm']} mm at frame {f['frame']}")
                    break
    for line in bad:
        print("FAIL", line)
    if bad:
        raise SystemExit(f"clash fix check failed on {len(bad)} pair(s)")
    print(f"clash fix check: {len(keys)} clips clear")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--only", nargs="*")
    args = ap.parse_args()
    keys = [k for k in FIXES if not args.only or k in args.only]
    if not args.check:
        convert(args.view, keys)
    check(args.view, keys)


if __name__ == "__main__":
    main()
