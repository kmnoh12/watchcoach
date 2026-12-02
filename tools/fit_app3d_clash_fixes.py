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
  * leg_press_horizontal, chest_press plate/incline_plate, tbar_row_machine, smith close-grip/incline bench,
    standing_leg_curl (2026-12-01 S4): front end stepped forward, slanted columns re-aimed behind the arm swing,
    rest pad stepped back (and 12 mm lower, so the bar sits on it instead of in it), safety handles shortened,
    pivot post re-aimed forward. A re-aim swings one end of a straight member (the other end fixed).
  * FIXES below: clips whose loaded plates or small parts cross a frame member, same operations.
  * STRUCTURAL_FIXES (fit_app3d_structural.py, flag overlay["structuralClashFix"]): incline_pin top beam, standing
    calf carriage top, viking press rest post, seated calf lever, hip adductor floor runners (frame redesigns).
  * SEAT_DROPS (fit_app3d_seats.py, flag manifest["seatDrops"]): seats lowered to the seated body, nordic rollers up.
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

from fit_app3d_seats import PAD_SHIFTS, SEAT_DROPS, apply as apply_seat, apply_pad_shift  # noqa: E402
from fit_app3d_structural import STRUCTURAL_FIXES  # noqa: E402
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
    record_spans = staticmethod(record_spans)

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

    def rec_reaim(self, k, axis, end, vec):
        """Swing the record's end at world +axis (end=1) / -axis (end=-1) by world `vec`, the other end fixed
        (a straight member re-aimed: each vertex moves by vec times its fraction along the axis)."""
        off, pid, mat, nf, b0 = self.rec(k)
        rot, s = Rotation.from_quat(b0[3:7]), b0[7:]
        v = self.cat.verts(pid)
        u = _axis(axis)
        c = rot.apply(v * s) @ u * end
        t = ((c - c.min()) / max(np.ptp(c), 1e-9))[:, None]
        v = v + rot.inv().apply(t * np.asarray(vec, float)) / s
        struct.pack_into("<H", self.blob, off, self.cat.add_like(pid, v))

    @staticmethod
    def obj_reaim(o, axis, end, vec):
        v = np.asarray(o["verts"], float).reshape(-1, 3)
        M3 = np.asarray(o["m"][0], float).reshape(4, 4)[:3, :3]
        c = (v @ M3) @ _axis(axis) * end
        t = ((c - c.min()) / max(np.ptp(c), 1e-9))[:, None]
        v = v + (t * np.asarray(vec, float)) @ np.linalg.inv(M3)
        o["verts"] = np.round(v, 6).ravel().tolist()

    def static_in(self, lo, hi):
        """Static records lying wholly inside the world box."""
        return [k for k in self.records_in(np.asarray(lo, float), np.asarray(hi, float), 0.) if self.rec(k)[3] <= 1]

    def static_objs_in(self, lo, hi):
        lo, hi = np.asarray(lo, float), np.asarray(hi, float)
        return [o for o in self.raw["objects"] if o.get("verts") and len(o["m"]) == 1 and
                np.all(self.obj_box(o)[0] > lo) and np.all(self.obj_box(o)[1] < hi)]

    def member(self, pattern):
        """(JSON object, its redrawing records, world long axis) for each object matching `pattern`."""
        out = []
        for _, o in self.objects(pattern):
            recs = self.records_like(*self.obj_box(o))
            assert recs, f"{self.key}: no overlay record for {o['name']}"
            w = np.asarray(o["verts"], float).reshape(-1, 3) @ np.asarray(o["m"][0], float).reshape(4, 4)[:3, :3]
            u = np.linalg.svd(w - w.mean(0))[2][0]
            out.append((o, recs, u * np.sign(u[np.argmax(np.abs(u))])))
        return out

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


def shift_box(c: Clip, lo, hi, d):
    """Static records and JSON objects wholly inside the box move by d."""
    d = np.asarray(d, float)
    recs, objs = c.static_in(lo, hi), c.static_objs_in(lo, hi)
    for k in recs:
        c.rec_shift(k, d)
    for o in objs:
        c.obj_shift(o, d)
    return recs, objs


def stretch(c: Clip, pattern, axis, end, delta):
    """Members matching `pattern`: the end at world axis*end grows by delta (negative: shrinks)."""
    done = []
    for o, recs, _ in c.member(pattern):
        for k in recs:
            c.rec_trim(k, axis, end, -delta)
        c.obj_trim(o, axis, end, -delta)
        done.append(f"{o['name']} {'+' if delta > 0 else ''}{delta * 1000:.0f} mm")
    return done


def reaim_foot(c: Clip, pattern, vec):
    """Members matching `pattern`: the low (floor) end swings by vec, the top end stays."""
    done = []
    for o, recs, u in c.member(pattern):
        end = -1 if u[2] > 0 else 1                       # the end with the lower z
        for k in recs:
            c.rec_reaim(k, u, end, vec)
        c.obj_reaim(o, u, end, vec)
        done.append(f"{o['name']} foot {np.round(np.asarray(vec) * 1000).astype(int).tolist()} mm")
    return done


def leg_press_front_stop(c: Clip, dy=-.045):
    """leg_press_horizontal: the rail sleeves ran 38 mm into the front posts / stops / cross at full extension.
    The whole front end (posts, stops, rail cross, base cross, feet, caps, bolts) steps 45 mm forward; the base
    rails, guide rails and spine grow by the same at their front ends."""
    recs, objs = shift_box(c, (-.6, -1.26, -.01), (.6, -1.05, .40), (0, dy, 0))
    done = [f"front end {len(recs)} records / {len(objs)} objects {dy * 1000:+.0f} mm y"]
    done += stretch(c, r"base_rail_[lr]|guide_rail_[lr]|base_spine", 1, -1, -dy)
    return done


def plate_press_columns(c: Clip):
    """chest_press plate / incline_plate: the slanted front column crossed the arm's swing (28-31 mm). Its foot
    moves back along the base side rail (top at the bearing stays) until the column clears the arm's rest
    position; the foot gussets follow and the mid side rail's front stub (with its cap) is cut back to it."""
    done = []
    foot_y = {"chest_press_variants~m=plate": .30, "chest_press_variants~m=incline_plate": .42}[c.key]
    for o, recs, u in c.member(r"tower_front_[lr]"):
        lo, hi = c.obj_box(o)
        w = np.asarray(o["verts"], float).reshape(-1, 3) @ np.asarray(o["m"][0], float).reshape(4, 4)[:3, :3] + \
            np.asarray(o["m"][0], float).reshape(4, 4)[3, :3]
        foot = w[w[:, 2] < lo[2] + .02].mean(0)
        top = w[w[:, 2] > hi[2] - .02].mean(0)
        dy = foot_y - foot[1]
        side = np.sign(foot[0])
        # gussets around the old foot ride along
        g_lo, g_hi = (min(side * .47, side * .61), foot[1] - .15, .06), (max(side * .47, side * .61), foot[1] + .15, .175)
        g = c.static_in(g_lo, g_hi)
        g = [k for k in g if k not in recs]
        for k in g:
            c.rec_shift(k, np.array([0, dy, 0]))
        done += reaim_foot(c, re.escape(o["name"]), (0, dy, 0))
        done.append(f"{len(g)} foot gusset records {dy * 1000:+.0f} mm y")
        # the mid side rail at this side: front end back to 45 mm in front of the column's new centre line
        for m, mrecs, mu in c.member(r"tower_mid_side_[lr]"):
            mlo, mhi = c.obj_box(m)
            if np.sign(mlo[0] + mhi[0]) != side:
                continue
            zc = (mlo[2] + mhi[2]) / 2
            f = (top[2] - zc) / (top[2] - foot[2])
            col_y = top[1] + f * (foot_y - top[1])
            cut = col_y - .045 - mlo[1]
            if cut <= 0:
                continue
            cap = [k for k in c.static_in((mlo[0] - .03, mlo[1] - .02, mlo[2] - .01), (mhi[0] + .03, mlo[1] + .02, mhi[2] + .01))
                   if k not in mrecs]
            for k in cap:
                c.rec_shift(k, np.array([0, cut, 0]))
            done += stretch(c, re.escape(m["name"]), 1, -1, -cut)
            done.append(f"{len(cap)} end cap records {cut * 1000:+.0f} mm y")
    return done


def tbar_rest_back(c: Clip, dy=.05):
    """tbar_row_machine: the loaded plate passed through the rest pad's front edge (25 mm). Pedestal and pad step
    back 50 mm under the bar (the bar still lies on the pad)."""
    recs, objs = shift_box(c, (-.09, -.93, .03), (.09, -.74, .49), (0, dy, 0))
    done = [f"rest pedestal + pad {len(recs)} records / {len(objs)} objects {dy * 1000:+.0f} mm y"]
    # further back the resting bar sits lower: pad down 12 mm, pedestal top with it
    for o, prs, _ in c.member(r"rest_rubber_pad"):
        for k in prs:
            c.rec_shift(k, np.array([0, 0, -.012]))
        c.obj_shift(o, np.array([0, 0, -.012]))
    done += stretch(c, r"rest_pedestal", 2, 1, -.012)
    return done


def smith_safety_handles(c: Clip, cut=.020):
    """smith close-grip / incline bench: the safety-stop handles stuck out into the loaded plates (14 mm)."""
    done = []
    for o, recs, _ in c.member(r"safety_handle_[lr]"):
        lo, hi = c.obj_box(o)
        out = 1 if lo[0] + hi[0] > 0 else -1
        for k in recs:
            c.rec_trim(k, 0, out, cut)
        c.obj_trim(o, 0, out, cut)
        done.append(f"{o['name']} -{cut * 1000:.0f} mm")
    return done


def leg_curl_post(c: Clip):
    """standing_leg_curl: the pivot post leaned back through the shin lever and roller axle (38 mm). Its foot
    moves forward onto the front crossmember (y -0.34); the top at the pivot stays."""
    (o, recs, u), = c.member(r"pivot_post")
    lo, hi = c.obj_box(o)
    w = np.asarray(o["verts"], float).reshape(-1, 3) @ np.asarray(o["m"][0], float).reshape(4, 4)[:3, :3] + \
        np.asarray(o["m"][0], float).reshape(4, 4)[3, :3]
    foot = w[w[:, 2] < lo[2] + .02].mean(0)
    return reaim_foot(c, "pivot_post", (0, -.34 - foot[1], 0))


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
    "leg_press_horizontal": leg_press_front_stop,
    "chest_press_variants~m=plate": plate_press_columns,
    "chest_press_variants~m=incline_plate": plate_press_columns,
    "tbar_row_machine": tbar_rest_back,
    "smith_close_grip_bench_press": smith_safety_handles,
    "smith_incline_bench_press": smith_safety_handles,
    "standing_leg_curl": leg_curl_post,
}


def convert(view: Path, keys):
    manifest_path = view / "data" / "wgm_manifest.json"
    manifest = json.loads(manifest_path.read_text())
    cat = Catalog(view / "data" / "parts.bin")
    seats = manifest.setdefault("seatDrops", {})
    pads = manifest.setdefault("padShifts", {})
    for key in keys:
        overlay = manifest["machineOverlays"].get(key, {})
        simple = key in FIXES and not overlay.get("clashFixes")
        structural = key in STRUCTURAL_FIXES and not overlay.get("structuralClashFix")
        seat = key in SEAT_DROPS and key not in seats
        pad = key in PAD_SHIFTS and key not in pads
        if not (simple or structural or seat or pad):
            print(f"{key}: clash fixes already applied")
            continue
        c = Clip(view, key, cat)
        done = []
        if simple:
            done = FIXES[key](c)
            if done:
                overlay["clashFixes"] = len(done)
                print(f"{key}: " + "; ".join(done))
        if structural:
            STRUCTURAL_FIXES[key](c, overlay)
            overlay["structuralClashFix"] = True
            print(f"{key}: structural clash fix applied")
        if seat:
            print(f"{key}: " + "; ".join(apply_seat(c, key)))
            seats[key] = round(SEAT_DROPS[key]["drop"] * 1000)
        if pad:
            print(f"{key}: " + "; ".join(apply_pad_shift(c, key)))
            sp = PAD_SHIFTS[key]
            pads[key] = [round(x * 1000, 1) for x in (sp[0] if isinstance(sp, list) else sp)["shift"]]
        if structural or done or seat or pad:
            c.save()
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
    "leg_press_horizontal": [(r"rail_sleeve_[lr]", r"rail_post_f_[lr]|rail_stop_f_[lr]|rail_cross_f")],
    "chest_press_variants~m=plate": [(r"tower_front_[lr]", r"arm_lower_[lr]|handle_yoke_a_[lr]")],
    "chest_press_variants~m=incline_plate": [(r"tower_front_[lr]", r"arm_lower_[lr]|handle_yoke_a_[lr]")],
    "tbar_row_machine": [(r"loaded_plate", r"rest_rubber_pad")],
    "smith_close_grip_bench_press": [(r"plate", r"safety_handle_[lr]")],
    "smith_incline_bench_press": [(r"plate", r"safety_handle_[lr]")],
    "standing_leg_curl": [(r"pivot_post", r"roller_axle|shin_lever|roller_pin|ankle_roller")],
}


def check(view: Path, keys):
    import sweep_app3d_clashes as sweep
    bad = []
    for key in keys:
        rules = MUST_CLEAR.get(key, [])
        if not rules:
            continue  # nothing to hold this clip to: sweeping it could not fail the check

        def wanted(na, nb, rules=rules):
            a, b = (base(x.split("#")[0]) for x in (na, nb))
            return any((re.fullmatch(pa, a) and re.fullmatch(pb, b)) or (re.fullmatch(pa, b) and re.fullmatch(pb, a))
                       for pa, pb in rules)
        # Only the MUST_CLEAR pairs and no body sweep: the findings below are exactly the ones the full sweep
        # gives for those pairs (same order after the depth sort), the rest were never looked at.
        _, res = sweep.sweep_clip((str(view), key), pair_filter=wanted, body=False)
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
    keys = [k for k in dict.fromkeys((*FIXES, *STRUCTURAL_FIXES, *SEAT_DROPS, *PAD_SHIFTS)) if not args.only or k in args.only]
    if not args.check:
        convert(args.view, keys)
    check(args.view, keys)


if __name__ == "__main__":
    main()
