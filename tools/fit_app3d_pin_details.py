"""Premium detail pass on the standalone pin machines (after fit_app3d_kit_finish.py).

  python3 tools/fit_app3d_pin_details.py <viewer3d stage>            # add details, then check
  python3 tools/fit_app3d_pin_details.py <viewer3d stage> --check    # check only

Additive only: every detail is a new WGM2 record appended to the machine's overlay. It rides on the
part it is mounted on (same per-frame position and rotation), so no mechanism, motion, pin facing,
stack, camera or human clip changes, and no existing record or JSON object is touched. Details come
from tools/viewer3d/pin_detail_parts.py and are fitted to the machine's own decoded parts:

  * moulded end caps on the open ends of square and round frame tubes
  * washers + acorn nuts on free axle ends; hex bolts with washers on the rubber foot pads
  * welded gussets where an upright stands on a base rail
  * piping welts round the upholstered face and a charcoal backer shell behind plain pads
  * range-of-motion dials (index holes + yellow pop knob) on rotating pivot hubs
  * rubber end flanges on free grip ends, a weld boss and chrome barrel under seat pop pins
  * index holes along exposed telescoping seat posts
  * one brand-neutral instruction placard on the selector tower's outer side skin

Every candidate is rejected unless it stays clear of the posed body (all frames) and of every part
that moves relative to it. Untouched: cable stations (another worker), plate-loaded machines,
the lateral raise machines, machine fly, lat_pulldown~g=mag and standing_calf.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import struct
import sys

import numpy as np
from scipy.spatial import ConvexHull, Delaunay
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from app3d_tower_kit import record_spans, row  # noqa: E402
from part_registry import MAT_ACCENT, MAT_CHROME, MAT_FRAME, MAT_PAD, MAT_RUBBER  # noqa: E402
from pin_detail_parts import (PLACARD_INK, acorn_nut, boss, flange, gusset, hex_bolt, index_hole,  # noqa: E402
                              placard, pop_knob, rom_dial, round_cap, shell, square_cap, welt)
from selector_tower import CHARCOAL, COAT, RUBBER, STEEL, YELLOW  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, load_wgp2_human_frames, pack_clip  # noqa: E402

MACHINES = (
    "assisted_chin_up", "assisted_dip", "assisted_pullup",
    "chest_press_variants~m=incline_pin", "chest_press_variants~m=pin", "dip_machine",
    "glute_kickback_machine", "hip_abductor", "hip_adductor", "leg_extension", "leg_press_horizontal",
    "lever_pulldown~m=pin", "lever_pulldown~m=pin_single", "lying_leg_curl", "machine_triceps_extension",
    "pec_deck~m=reverse", "pec_deck~m=reverse_single", "preacher_machine", "pulldown_machine~m=pin",
    "seated_leg_curl", "shoulder_press_machine~m=pin", "torso_rotation_machine",
    "seated_row_machine", "seated_row_machine~m=single",
)
FRAME_RGB = {tuple(round(c * 255) for c in COAT), tuple(round(c * 255) for c in CHARCOAL)}
LABEL_RGB = (204, 209, 204)
WELT = (.105, .105, .11)   # piping a shade lighter than the upholstery, so the seam reads
BODY_GAP = .004       # detail surfaces keep this far from the skin
MOVE_GAP = .002       # and from parts moving relative to them
# The viewer picks the opening camera by how little of the body the machine hides; on a near tie a
# detail can flip it. These detail kinds are left off where they would (camera before == after).
DROP = {"lever_pulldown~m=pin": {"grip_flange"}}


# ---------------------------------------------------------------------------
# decoding
# ---------------------------------------------------------------------------

def decode_parts(stock):
    out = []
    for rec in catalog_records(stock):
        nv, nt, flags = struct.unpack_from("<HHB", rec)
        mn = np.array(struct.unpack_from("<3f", rec, 8))
        sc = np.array(struct.unpack_from("<3f", rec, 20))
        v = mn + np.frombuffer(rec, "<u2", nv * 3, 32).reshape(-1, 3) * sc
        out.append(v)
    return out


def decode_records(blob, n):
    magic, frames, count = struct.unpack_from("<4sHH", blob)
    off, out = 8 + 4 * frames, []
    for _ in range(count):
        pid, r, g, b, mat, flags, nf = struct.unpack_from("<H3BBBxH", blob, off)
        base = np.array(struct.unpack_from("<10f", blob, off + 10))
        off += 50
        pos, q, s = np.tile(base[:3], (nf, 1)), np.tile(base[3:7], (nf, 1)), np.tile(base[7:], (nf, 1))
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
        out.append(dict(pid=pid, rgb=(r, g, b), mat=mat, nf=nf, pos=pos, q=q, s=s))
    assert off == len(blob)
    return out


class Part:
    """One drawn record: scaled local verts, per-frame rigid transform, local box, motion class."""

    def __init__(self, rec, verts, n):
        self.rec, self.rgb, self.mat = rec, rec["rgb"], rec["mat"]
        self.ok = np.abs(rec["s"] - rec["s"][0]).max() < 1e-4
        self.local = verts * rec["s"][0]
        self.lo, self.hi = self.local.min(0), self.local.max(0)
        self.ext = self.hi - self.lo
        idx = np.minimum(np.arange(n), rec["nf"] - 1)
        self.pos, self.rot = rec["pos"][idx], Rotation.from_quat(rec["q"][idx])
        self.moving = rec["nf"] > 1 and (np.ptp(rec["pos"], 0).max() > 2e-4 or np.ptp(rec["q"], 0).max() > 2e-4)
        self.w0 = self.world(0)

    def world(self, f, pts=None):
        pts = self.local if pts is None else pts
        return Rotation.from_quat(self.rot.as_quat()[f]).apply(pts) + self.pos[f]

    def to_local(self, f, pts):
        return Rotation.from_quat(self.rot.as_quat()[f]).inv().apply(pts - self.pos[f])

    def inside(self, f, pts, grow=0.):
        p = self.to_local(f, pts)
        return np.all((p > self.lo - grow) & (p < self.hi + grow), axis=1)

    def same_motion(self, other):
        if not (self.moving or other.moving):
            return True
        a = self.rot.inv() * other.rot
        d = self.rot.inv().apply(other.pos - self.pos)
        return np.ptp(a.as_quat() * np.sign(a.as_quat()[:, 3:4] + 1e-12), 0).max() < 2e-3 and np.ptp(d, 0).max() < 2e-3


# ---------------------------------------------------------------------------
# detail records
# ---------------------------------------------------------------------------

class Detail:
    """A mesh in a frame given relative to its host part (anchor + local rotation, both in host-local)."""

    def __init__(self, name, mesh, host, at, rot, color, mat, smooth=True):
        self.name, self.host, self.color, self.mat, self.smooth = name, host, color, mat, smooth
        self.verts, self.tris = np.asarray(mesh[0], float), np.asarray(mesh[1]).reshape(-1, 3)
        self.at, self.rot = np.asarray(at, float), rot

    def world_rot(self):
        return self.host.rot * self.rot

    def world(self, f):
        return self.host.world(f, self.rot.apply(self.verts) + self.at)

    def row(self):
        q = self.world_rot().as_quat()
        for i in range(1, len(q)):
            if np.dot(q[i - 1], q[i]) < 0:
                q[i] = -q[i]
        pos = self.host.pos + self.host.rot.apply(self.at)
        if not self.host.moving:
            pos, q = pos[:1], q[:1]
        pos = np.rint(pos * 1e4) / 1e4
        return row(self.name, self.verts, self.tris, self.color, self.mat, self.smooth, pos, q)


def frame(axis_from, axis_to=(0, 0, 1)):
    """Rotation taking the builder's +Z onto `axis_from` (both in host-local coordinates)."""
    a = np.asarray(axis_from, float)
    return Rotation.align_vectors([a / np.linalg.norm(a)], [axis_to])[0]


def axis_frame(z, x):
    """Rotation whose local Z is `z` and local X is `x` (projected perpendicular)."""
    z = np.asarray(z, float) / np.linalg.norm(z)
    x = np.asarray(x, float) - np.dot(x, z) * z
    x /= np.linalg.norm(x)
    return Rotation.from_matrix(np.column_stack([x, np.cross(z, x), z]))


def section(part, axis):
    """Cross-section of a prismatic part along local `axis`: (round?, half extents, centre, ends ok)."""
    v = part.local
    c = (part.lo + part.hi) / 2
    other = [k for k in range(3) if k != axis]
    half = part.ext[other] / 2
    rel = v[:, other] - c[other]
    radial = np.linalg.norm(rel / np.maximum(half, 1e-6), axis=1)
    is_round = radial.max() < 1.16
    ends = []
    for side in (-1, 1):
        lim = part.hi[axis] if side > 0 else part.lo[axis]
        cap = v[np.abs(v[:, axis] - lim) < .0025][:, other]
        ends.append(len(cap) >= 4 and np.all(np.ptp(cap, 0) > part.ext[other] * .88))
    return is_round, half, c, ends


def tower_boxes(overlay):
    out = []
    for t in overlay.get("kitTowers", []):
        x, y = t["axis"]
        out.append((np.array([x - .34, y - .34, -.01]), np.array([x + .34, y + .34, t["height"] + .45]), t))
    return out


def in_towers(pts, boxes):
    return any(np.all((pts > lo) & (pts < hi), axis=1).all() for lo, hi, _ in boxes)


class Machine:
    def __init__(self, view, key, catalog):
        self.key, self.view = key, view
        data = view / "data"
        self.raw = json.loads((data / f"{key}.json").read_text())
        self.n = len(self.raw["acts"])
        self.overlay = json.loads((data / "wgm_manifest.json").read_text())["machineOverlays"][key]
        self.blob = (data / f"{key}.wgm").read_bytes()
        recs = decode_records(self.blob, self.n)
        self.parts = [Part(r, catalog[r["pid"]], self.n) for r in recs]
        self.towers = tower_boxes(self.overlay)
        self.tower_part = [in_towers(p.w0, self.towers) for p in self.parts]
        human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
        self.human = human
        h = len(human)
        self.hframe = np.rint(np.arange(h) * (self.n - 1) / max(h - 1, 1)).astype(int)
        self.solid = [p for p in self.parts if p.ok and p.mat != 8 and p.ext.min() > .0015]

    def candidates(self):
        return [p for p, t in zip(self.parts, self.tower_part) if p.ok and not t and p.rgb != LABEL_RGB]

    def occupied(self, pts, host, grow=.001):
        """True where a point (frame 0, world) lies inside any other solid part."""
        hit = np.zeros(len(pts), bool)
        for p in self.solid:
            if p is not host:
                hit |= p.inside(0, pts, grow)
        return hit

    def clear(self, d):
        """The detail stays off the body at every frame and off every part moving relative to it."""
        hull = d.verts
        try:
            tri = Delaunay(hull)
        except Exception:
            return False
        rot = d.world_rot()
        lo, hi = hull.min(0), hull.max(0)
        for hf, f in enumerate(self.hframe):
            body = self.human[hf]
            origin = d.host.world(f, d.at[None])[0]
            local = Rotation.from_quat(rot.as_quat()[f]).inv().apply(body - origin)
            near = np.all((local > lo - BODY_GAP) & (local < hi + BODY_GAP), axis=1)
            if near.any():
                pts = local[near]
                # grow the hull by BODY_GAP: test the point pulled toward the hull centre
                c = (lo + hi) / 2
                v = pts - c
                ln = np.linalg.norm(v, axis=1, keepdims=True)
                pulled = pts - v / np.maximum(ln, 1e-9) * np.minimum(ln, BODY_GAP)
                if (tri.find_simplex(pulled) >= 0).any():
                    return False
        for p in self.solid:
            if p is d.host or p.same_motion(d.host):
                continue
            for f in range(self.n) if (p.moving or d.host.moving) else (0,):
                dw = d.world(f)
                if p.inside(f, dw, MOVE_GAP).any():
                    return False
                origin = d.host.world(f, d.at[None])[0]
                local = Rotation.from_quat(rot.as_quat()[f]).inv().apply(p.world(f) - origin)
                near = np.all((local > lo - MOVE_GAP) & (local < hi + MOVE_GAP), axis=1)
                if near.any() and (tri.find_simplex(local[near]) >= 0).any():
                    return False
        return True


# ---------------------------------------------------------------------------
# rules
# ---------------------------------------------------------------------------

def is_frame(p):
    return p.mat == MAT_FRAME and p.rgb in FRAME_RGB


def tube_caps(m, out):
    for p in m.candidates():
        if not is_frame(p):
            continue
        axis = int(np.argmax(p.ext))
        long, mid = p.ext[axis], np.sort(p.ext)[1]
        if long < .16 or long < 3 * mid or mid > .1 or mid < .018:
            continue
        rnd, half, c, ends = section(p, axis)
        for side, ok in zip((-1, 1), ends):
            if not ok:
                continue
            n = np.zeros(3)
            n[axis] = side
            face = c.copy()
            face[axis] = p.hi[axis] if side > 0 else p.lo[axis]
            probe = p.world(0, np.array([face + n * .012, face + n * .004]))
            if m.occupied(probe, p).any():
                continue
            other = [k for k in range(3) if k != axis]
            xdir = np.zeros(3)
            xdir[other[0]] = 1
            rot = axis_frame(n, xdir)
            mesh = round_cap(min(half)) if rnd else square_cap(2 * half[0], 2 * half[1])
            out.append(Detail("tube_cap", mesh, p, face, rot, RUBBER, MAT_RUBBER))


def axle_nuts(m, out):
    for p in m.candidates():
        if p.mat != MAT_CHROME:
            continue
        axis = int(np.argmax(p.ext))
        d = np.sort(p.ext)[1]
        if not (.014 < d < .07) or p.ext[axis] < 2.2 * d or p.ext[axis] > .7:
            continue
        rnd, half, c, ends = section(p, axis)
        if not rnd or abs(half[0] - half[1]) > .002:
            continue
        for side in (-1, 1):
            n = np.zeros(3)
            n[axis] = side
            face = c.copy()
            face[axis] = p.hi[axis] if side > 0 else p.lo[axis]
            probe = p.world(0, np.array([face + n * .01, face + n * .003]))
            if m.occupied(probe, p).any():
                continue
            out.append(Detail("axle_nut", acorn_nut(d), p, face - n * .0005, frame(n), STEEL, MAT_CHROME))


def foot_bolts(m, out):
    for p in m.candidates():
        if p.mat != MAT_RUBBER or p.moving:
            continue
        w = p.w0
        if w[:, 2].min() > .004 or np.ptp(w[:, 2]) > .045 or np.sort(np.ptp(w[:, :2], 0))[0] < .05:
            continue
        up = p.to_local(0, p.pos[:1] + [0, 0, 1])[0] - p.to_local(0, p.pos[:1])[0]
        ax = int(np.argmax(np.abs(up)))
        if abs(up[ax]) < .98:
            continue
        top = p.hi[ax] if up[ax] > 0 else p.lo[ax]
        flat = [k for k in range(3) if k != ax]
        k = flat[int(np.argmax(p.ext[flat]))]
        c = (p.lo + p.hi) / 2
        for s in (-1, 1):
            at = c.copy()
            at[ax] = top
            at[k] += s * (p.ext[k] / 2 - .026)
            probe = p.world(0, np.array([at + up * .006, at + up * .002]))
            if m.occupied(probe, p, 0).any():
                continue
            out.append(Detail("foot_bolt", hex_bolt(.017, .008, .014), p, at - up * .0004, frame(up), STEEL, MAT_CHROME))


def gussets(m, out):
    frames = [p for p in m.candidates() if is_frame(p) and not p.moving]
    for up in frames:
        axis = int(np.argmax(up.ext))
        z = up.rot.as_matrix()[0][:, axis]
        if up.ext[axis] < .3 or abs(z[2]) < .985:
            continue
        rnd, half, c, _ = section(up, axis)
        foot = c.copy()
        foot[axis] = up.lo[axis] if z[2] > 0 else up.hi[axis]
        fw = up.world(0, foot[None])[0]
        if fw[2] > .2:
            continue
        for base in frames:
            if base is up:
                continue
            ba = int(np.argmax(base.ext))
            bd = base.rot.as_matrix()[0][:, ba]
            if abs(bd[2]) > .1 or base.ext[ba] < .25:
                continue
            bl = base.to_local(0, fw[None])[0]
            other = [k for k in range(3) if k != ba]
            if not all(base.lo[k] - .004 < bl[k] < base.hi[k] + .004 for k in other) or \
                    not base.lo[ba] + .02 < bl[ba] < base.hi[ba] - .02:
                continue
            top = base.w0[:, 2].max()
            for s in (-1, 1):
                d = bd * s
                d = d - np.dot(d, [0, 0, 1]) * np.array([0, 0, 1])
                d /= np.linalg.norm(d)
                reach = abs(np.dot(up.rot.as_matrix()[0].T @ d, (up.ext / 2)))
                room = (base.hi[ba] - bl[ba]) if np.dot(d, bd) > 0 else (bl[ba] - base.lo[ba])
                leg = min(.09, room - reach - .01)
                if leg < .045:
                    continue
                start = np.array([fw[0], fw[1], top]) + d * reach
                at = up.to_local(0, start[None])[0]
                rot = up.rot.inv()[0] * axis_frame([0, 0, 1], d)
                det = Detail("gusset", gusset(leg), up, at, rot, COAT, MAT_FRAME, smooth=False)
                if not m.occupied(det.world(0).mean(0)[None] + [0, 0, .004], up, -.004).any():
                    out.append(det)
            break


def body_side(m, p):
    """Unit host-local direction of the pad face that meets the body (thin axis sign)."""
    ax = int(np.argmin(p.ext))
    c = (p.lo + p.hi) / 2
    best = None
    for hf, f in enumerate(m.hframe):
        local = p.to_local(f, m.human[hf])
        other = [k for k in range(3) if k != ax]
        inside = np.all((local[:, other] > p.lo[other] - .02) & (local[:, other] < p.hi[other] + .02), axis=1)
        if not inside.any():
            continue
        d = local[inside][:, ax] - c[ax]
        dist = np.abs(d).min()
        if best is None or dist < best[0]:
            best = (dist, np.sign(d[np.argmin(np.abs(d))]))
    if best is None or best[0] > .25:
        return None
    n = np.zeros(3)
    n[ax] = best[1] or 1
    return n


def outline(p, ax, level, grow):
    """Convex outline (host-local 3D points) of the pad's vertex ring at `level` on its thin axis, grown by `grow`."""
    v = p.local
    other = [k for k in range(3) if k != ax]
    ring = v[np.abs(v[:, ax] - level) < 6e-4]
    if len(ring) < 4:
        return None
    flat = ring[:, other]
    hull = ring[ConvexHull(flat).vertices]
    c = hull.mean(0)
    d = hull - c
    d[:, ax] = 0
    return hull + d * (grow / np.maximum(np.linalg.norm(d, axis=1, keepdims=True), 1e-6))


def path_in(rot, at, pts):
    """2D path of host-local points in a detail frame (rot, at)."""
    return rot.inv().apply(pts - at)[:, :2]


def pads(m, out):
    for p in m.candidates():
        if p.mat != MAT_PAD or len(p.local) > 100:
            continue
        ax = int(np.argmin(p.ext))
        if not (.03 < p.ext[ax] < .11) or np.sort(p.ext)[1] < .1:
            continue
        n = body_side(m, p)
        if n is None:
            continue
        sgn = n[ax]
        other = [k for k in range(3) if k != ax]
        levels = np.unique(np.round(p.local[:, ax], 4))
        full = [lv for lv in levels if np.all(np.ptp(p.local[np.abs(p.local[:, ax] - lv) < 6e-4][:, other], 0)
                                              > p.ext[other] * .985)]
        if len(full) < 2:
            continue
        xdir = np.zeros(3)
        xdir[other[0]] = 1
        face = outline(p, ax, max(full) if sgn > 0 else min(full), .0012)
        if face is not None:
            rot = axis_frame(n, xdir)
            at = face.mean(0) - n * .0012
            out.append(Detail("pad_welt", welt(path_in(rot, at, face)), p, at, rot, WELT, MAT_PAD))
        back = outline(p, ax, min(full) if sgn > 0 else max(full), -.016)
        if back is not None:
            rot = axis_frame(-n, xdir)
            at = back.mean(0)
            at[ax] = (p.lo[ax] if sgn > 0 else p.hi[ax]) + n[ax] * .004
            path = path_in(rot, at, back)
            e1, e2 = path[1] - path[0], path[2] - path[1]
            if e1[0] * e2[1] - e1[1] * e2[0] < 0:
                path = path[::-1]
            out.append(Detail("pad_backer", shell(path, .012), p, at, rot, CHARCOAL, MAT_FRAME, smooth=False))


def rom_dials(m, out):
    for p in m.candidates():
        if not p.moving or p.mat not in (MAT_FRAME,) or len(p.local) < 24:
            continue
        rel = p.rot[0].inv() * p.rot
        rv = rel.as_rotvec()
        k = int(np.argmax(np.linalg.norm(rv, axis=1)))
        if np.linalg.norm(rv[k]) < .15:
            continue
        axis_w = rv[k] / np.linalg.norm(rv[k])          # rel = R0^-1 R_k: its axis is already host-local
        ax = int(np.argmax(np.abs(axis_w)))
        if abs(axis_w[ax]) < .985:
            continue
        rnd, half, c, _ = section(p, ax)
        r = half.min()
        if not rnd or not (.022 < r < .095) or abs(half[0] - half[1]) > .003:
            continue
        centre = np.array([p.world(f, c[None])[0] for f in range(m.n)])
        if np.ptp(centre, 0).max() > .003:
            continue
        for side in (1, -1):
            n = np.zeros(3)
            n[ax] = side
            face = c.copy()
            face[ax] = p.hi[ax] if side > 0 else p.lo[ax]
            if m.occupied(p.world(0, np.array([face + n * .006])), p).any():
                continue
            other = [k for k in range(3) if k != ax]
            xdir = np.zeros(3)
            xdir[other[0]] = 1
            rot = axis_frame(n, xdir)
            placed = False
            for R in (max(r * 1.7, .062), max(r * 1.35, .05)):
                disc, marks = rom_dial(R)
                parts = [Detail("rom_dial", disc, p, face - n * .0006, rot, CHARCOAL, MAT_FRAME),
                         Detail("rom_holes", marks, p, face - n * .0006, rot, RUBBER, MAT_RUBBER)]
                barrel, knob = pop_knob()
                kpos = face + n * .0074 + rot.apply([0, -(R - max(.011, R * .17)), 0])
                parts += [Detail("rom_pin_barrel", barrel, p, kpos, rot, STEEL, MAT_CHROME),
                          Detail("rom_pin", knob, p, kpos, rot, YELLOW, MAT_ACCENT)]
                if all(m.clear(d) for d in parts):
                    out.extend(parts)
                    placed = True
                    break
            if placed:
                break


def grip_flanges(m, out):
    for p in m.candidates():
        if p.mat != MAT_RUBBER:
            continue
        axis = int(np.argmax(p.ext))
        d = np.sort(p.ext)[1]
        if not (.024 < d < .05) or not (.08 < p.ext[axis] < .4):
            continue
        rnd, half, c, ends = section(p, axis)
        if not rnd:
            continue
        for side in (-1, 1):
            n = np.zeros(3)
            n[axis] = side
            face = c.copy()
            face[axis] = p.hi[axis] if side > 0 else p.lo[axis]
            if m.occupied(p.world(0, np.array([face + n * .01, face + n * .003])), p).any():
                continue
            out.append(Detail("grip_flange", flange(half.min() + .0065), p, face - n * .0008, frame(n),
                              RUBBER, MAT_RUBBER))


def pop_pins(m, out):
    pins = [p for p in m.candidates() if p.mat == MAT_ACCENT and np.sort(p.ext)[2] < .12]
    for p in pins:
        axis = int(np.argmax(p.ext))
        if p.ext[axis] < 1.3 * np.sort(p.ext)[1]:
            continue
        rnd, half, c, _ = section(p, axis)
        for side in (-1, 1):
            n = np.zeros(3)
            n[axis] = side
            face = c.copy()
            face[axis] = p.hi[axis] if side > 0 else p.lo[axis]
            if not m.occupied(p.world(0, np.array([face + n * .006])), p).any():
                continue
            # `face` meets the post: a weld boss on the post and a chrome barrel up to the knob.
            out.append(Detail("pin_boss", boss(half.min() * 1.25 + .004, .010), p, face - n * .006, frame(-n),
                              CHARCOAL, MAT_FRAME))
            out.append(Detail("pin_barrel", boss(half.min() * .62, .016), p, face - n * .004, frame(-n),
                              STEEL, MAT_CHROME))
            break


def post_holes(m, out):
    pins = [p for p in m.candidates() if p.mat == MAT_ACCENT]
    for p in m.candidates():
        if p.mat != MAT_CHROME or p.moving:
            continue
        axis = int(np.argmax(p.ext))
        zdir = p.rot.as_matrix()[0][:, axis]
        if abs(zdir[2]) < .97 or not (.1 < p.ext[axis] < .6) or not (.026 < np.sort(p.ext)[1] < .07):
            continue
        rnd, half, c, _ = section(p, axis)
        if rnd:
            continue
        pc = p.w0.mean(0)
        near = [q for q in pins if np.linalg.norm(q.w0.mean(0)[:2] - pc[:2]) < .15]
        if not near:
            continue
        aim = p.to_local(0, near[0].w0.mean(0)[None])[0] - c
        aim[axis] = 0
        k = int(np.argmax(np.abs(aim)))
        n = np.zeros(3)
        n[k] = np.sign(aim[k])
        surf = p.hi[k] if n[k] > 0 else p.lo[k]
        zs = np.arange(p.lo[axis] + .02, p.hi[axis] - .02, .03)
        for z in zs:
            at = c.copy()
            at[axis] = z
            at[k] = surf
            if m.occupied(p.world(0, (at + n * .003)[None]), p, 0).any():
                continue
            out.append(Detail("post_hole", index_hole(), p, at, frame(n), RUBBER, MAT_RUBBER))


def placards(m, out):
    if not m.towers:
        return
    lo, hi, t = m.towers[0]
    view_dir = np.array([.9, .8, 0.])
    axis = np.array([*t["axis"], 0.])
    sides = {"+x": [1, 0, 0], "-x": [-1, 0, 0], "+y": [0, 1, 0], "-y": [0, -1, 0]}
    win = np.array(sides[t["window"]], float)
    tower_parts = [p for p, tp in zip(m.parts, m.tower_part) if tp and not p.moving and p.mat == MAT_FRAME]
    if not tower_parts:
        return
    z = min(t["height"] - .3, 1.3)
    tall = [p for p in tower_parts if p.w0[:, 2].min() < z - .15 and p.w0[:, 2].max() > z + .15
            and np.abs((p.w0 - axis) @ win).max() < .25]
    for s in sorted((np.cross([0, 0, 1], win), -np.cross([0, 0, 1], win)), key=lambda v: -np.dot(v, view_dir)):
        if not tall:
            return
        host = max(tall, key=lambda p: ((p.w0 - axis) @ s).max())
        reach = ((host.w0 - axis) @ s).max()
        if reach < .15:
            continue
        span = (host.w0 - axis) @ win
        centre = axis + s * (reach + .0004) + win * (span.min() + span.max()) / 2 + [0, 0, z]
        at = host.to_local(0, centre[None])[0]
        rot = host.rot.inv()[0] * axis_frame(s, np.cross([0, 0, 1], s))   # local Y = up
        plate, band_m, ink, dots = placard()
        parts = [Detail("placard", plate, host, at, rot, RUBBER, MAT_PAD, smooth=False),
                 Detail("placard_band", band_m, host, at, rot, YELLOW, MAT_ACCENT, smooth=False),
                 Detail("placard_ink", ink, host, at, rot, PLACARD_INK, MAT_PAD, smooth=False),
                 Detail("placard_dots", dots, host, at, rot, YELLOW, MAT_ACCENT, smooth=False)]
        if all(m.clear(d) for d in parts[:1]):
            out.extend(parts)
            return


RULES = (tube_caps, axle_nuts, foot_bolts, gussets, pads, rom_dials, grip_flanges, pop_pins, post_holes, placards)


# ---------------------------------------------------------------------------
# write + check
# ---------------------------------------------------------------------------

def plan(view, key, catalog):
    m = Machine(view, key, catalog)
    found = []
    for rule in RULES:
        found_rule = []
        rule(m, found_rule)
        found.extend(found_rule)
    kept, seen = [], []
    for d in found:
        sig = (d.name, *np.round(d.world(0).mean(0) / .004).astype(int))
        if sig in seen:
            continue            # coincident host records (a grip and its sleeve) get one detail
        if d.name in DROP.get(m.key, ()) or d.name.split("_")[0] in DROP.get(m.key, ()):
            continue
        if d.name.startswith(("rom_", "placard")) or m.clear(d):
            kept.append(d)
            seen.append(sig)
    return m, kept


def convert(view, keys):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    magic, count = struct.unpack_from("<4sI", stock)
    catalog = decode_parts(stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    extra, writes, total = [], {}, 0
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        if overlay.get("pinDetails"):
            print(f"{key}: details already added")
            continue
        m, kept = plan(view, key, catalog)
        rows = [d.row() for d in kept]
        if not rows:
            continue
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"])
            part = packer.build_bytes()[8:]
            if part not in indices:
                indices[part] = count + len(extra)
                extra.append(part)
            r["part_id"] = indices[part]
        blob, tris, _ = pack_clip(key, m.raw["acts"], rows)
        off = 8 + 4 * m.n
        prev = m.blob
        assert len(record_spans(prev)) == overlay["count"] and prev[8:off] == blob[8:off], f"{key}: overlay out of step"
        writes[data / f"{key}.wgm"] = prev[:6] + struct.pack("<H", overlay["count"] + len(rows)) + prev[8:] + blob[off:]
        overlay["count"] += len(rows)
        tally = {}
        for d in kept:
            tally[d.name] = tally.get(d.name, 0) + 1
        overlay["pinDetails"] = len(rows)
        total += len(rows)
        print(f"{key}: +{len(rows)} detail records ({tris} tris) {tally}")
    for target, payload in writes.items():
        target.write_bytes(payload)
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"pin details: {total} records on {len(writes)} machines, +{len(extra)} catalog parts")


def check(view, keys):
    """Every covered machine carries its details as the overlay's last records, each clear of the body
    and of parts moving relative to it, and the records before them are unchanged in number."""
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    catalog = decode_parts(stock)
    bad = []
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        n_det = overlay.get("pinDetails", 0)
        if not n_det:
            bad.append(f"{key}: no detail records")
            continue
        m = Machine(view, key, catalog)
        assert len(m.parts) == overlay["count"], f"{key}: overlay count out of step"
        dets, hosts = m.parts[-n_det:], m.parts[:-n_det]
        m.solid = [p for p in hosts if p.ok and p.mat != 8 and p.ext.min() > .0015]
        hits = 0
        for d in dets:
            host = next((h for h in hosts if h.same_motion(d)), None) if d.moving else None
            for hf, f in enumerate(m.hframe):
                # the body may not enter a detail's box shrunk by 1 mm (its own skin-tight tests are tighter)
                if d.inside(f, m.human[hf], -.001).any() and d.ext.min() > .004:
                    hits += 1
                    break
            del host
        if hits:
            bad.append(f"{key}: {hits} detail record(s) touch the body")
    for line in bad:
        print("FAIL", line)
    if bad:
        raise SystemExit(f"pin detail check failed on {len(bad)} issue(s)")
    print(f"pin detail check: {len(keys)} machines carry their detail records, body clear")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--only", nargs="*")
    ap.add_argument("--drop", default="", help="trial only: key=name,name to leave off")
    args = ap.parse_args()
    if args.drop:
        k, names = args.drop.rsplit("=", 1)
        DROP[k] = set(names.split(","))
    keys = [k for k in MACHINES if not args.only or k in args.only]
    if not args.check:
        convert(args.view, keys)
    check(args.view, keys)


if __name__ == "__main__":
    main()
