"""Premium detail pass on the cable stations (additive kit parts, nothing moved or replaced).

  python3 tools/fit_app3d_cable_detail.py <viewer3d stage>            # add details, then check
  python3 tools/fit_app3d_cable_detail.py <viewer3d stage> --check    # check only
  python3 tools/fit_app3d_cable_detail.py <viewer3d stage> --only KEY ...

Runs after fit_app3d_kit_finish.py. On every cable station with a kit tower it adds the parts of
app3d_detail_kit.py to the machine's WGM2 overlay, each riding on its parent object's own track:
  - black end caps on open box-tube ends, chrome anchor bolts on floor members
  - a welded flange plate with bolts and gussets where a column stands on its base
  - teardrop steel cheeks on both sides of every pulley wheel (rim and axle stay in view)
  - pop-pin barrel + yellow ball knob on the carriage lock pin, button-head screws on the carriage
  - ink height marks beside the adjustment track and one brand-neutral instruction placard per column
  - dashed seams on pad side walls (and the top panel where the body never touches it)
Every part is dropped, never forced, when it would touch the posed body (any frame, 3 mm margin), a
moving part (handles, cables, stack, pin; any frame) or another part's rendered record. Nothing that
exists is moved, hidden or recoloured; selector names, mechanisms, pin facing and cameras are untouched.

The records go in just before the kit-finish block (fit_app3d_kit_finish.py --check reads the last
`kitFinish` records); machineOverlays[key]["cableDetail"] = {"at": first record, "count": n}.
"""
from __future__ import annotations

import argparse
import io
import json
from pathlib import Path
import re
import struct
import sys

import numpy as np

np.seterr(all="ignore")   # Accelerate matmul raises spurious FP flags on macOS
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from app3d_detail_kit import (Detail, button_head, end_cap, flange_plate, gusset, hex_bolt, orient,  # noqa: E402
                              pin_barrel, placard, pull_knob, pulley_cheek, stitch_run, tick)
from app3d_tower_kit import record_spans, row  # noqa: E402
from part_registry import MAT_RUBBER  # noqa: E402
from fit_app3d_kit_towers import CABLE_KEYS_PREFIX  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import (PartCatalogPacker, decompose_frames, load_wgp2_human_frames,  # noqa: E402
                                    pack_clip, strip_fake_animation)

SKIP = {"lat_pulldown~g=mag", "lateral_raise_machine", "lateral_raise_machine~m=single", "pec_deck~m=fly"}
BODY_MARGIN, PART_MARGIN = .003, .0006
FRAME = re.compile(r"rail|foot|brace|crossbar|link|column|base|top|arm|stabilizer|outrigger|spine|leg|post|crossrail"
                   r"|support|mount|shoe")
NOT_FRAME = re.compile(r"cap|rubber|plate|pad|pulley$|hub|grip|handle|rope|cable|pin|track|detent|slot|carriage|seat"
                       r"|bar_main|^bar$|pullup|eye|sleeve|swivel|carabiner|ferrule|stem|knob|disk|roller|axle")
PULLEY = re.compile(r"^(?:pulley|row_outlet_disk)$")
PAD = re.compile(r"^(?:\w*_)?(?:pad|seat|bench)$|^pad_bench$")
CAM = np.array([.9, -.8, 0.])
RUBBER_TREAD = (.028, .028, .028)


def base(name):
    return re.sub(r"\.\d+$", "", name)


# ------------------------------------------------------------------ scene: JSON objects + rendered records
class Obj:
    def __init__(self, i, o):
        self.i, self.name, self.base = i, o["name"], base(o["name"])
        m = strip_fake_animation(o["m"])
        self.pos, self.quats, sc = decompose_frames(m)
        self.rigid = np.abs(sc - 1).max() < 1e-3
        self.moving = len(m) > 1
        self.local = np.asarray(o["verts"], float).reshape(-1, 3) * sc[0]
        self.tris = np.asarray(o["tris"], int).reshape(-1, 3)
        self.lo, self.hi = self.local.min(0), self.local.max(0)
        self.R = Rotation.from_quat(self.quats).as_matrix()          # (nf, 3, 3)

    def to_world(self, p, f=0):
        f = min(f, len(self.pos) - 1)
        return np.asarray(p) @ self.R[f].T + self.pos[f]

    def to_local(self, p, f=0):
        f = min(f, len(self.pos) - 1)
        return (np.asarray(p) - self.pos[f]) @ self.R[f]

    def dir_local(self, d, f=0):
        return np.asarray(d) @ self.R[min(f, len(self.pos) - 1)]

    def world_box(self):
        w = self.to_world(self.local)
        return w.min(0), w.max(0)

    def contains(self, p, margin=0.):
        q = self.to_local(p)
        return np.all((q > self.lo - margin) & (q < self.hi + margin), axis=-1)

    def boxlike(self):
        if len(self.tris) not in (12, 44):
            return False
        tv = self.local[self.tris]
        vol = abs(np.einsum("ij,ij->i", tv[:, 0], np.cross(tv[:, 1], tv[:, 2])).sum()) / 6
        return vol > .8 * np.prod(self.hi - self.lo)


def read_parts(path):
    """Catalogue parts as (verts, surface samples) in part-local space."""
    f = io.BytesIO(path.read_bytes())
    magic, count = struct.unpack("<4sI", f.read(8))
    assert magic == b"WGC2"
    out = []
    for _ in range(count):
        nv, nt, flags = struct.unpack("<HHB3x", f.read(8))
        lo, scale = np.frombuffer(f.read(24), "<f4").reshape(2, 3).astype(float)
        v = lo + np.frombuffer(f.read(nv * 6), "<u2").reshape(nv, 3) * scale
        t = np.frombuffer(f.read(nt * 6), "<u2").reshape(nt, 3).astype(int)
        f.read(nv * 4 if flags & 2 else 0)
        out.append((v, t))
    return out


def surface_samples(v, t, step=.008):
    pts = [v, v[t].mean(1)]
    for a, b in ((0, 1), (1, 2), (2, 0)):
        p, q = v[t[:, a]], v[t[:, b]]
        n = np.maximum(1, (np.linalg.norm(q - p, axis=1) // step).astype(int))
        for k in np.unique(n):
            sel = n == k
            if k > 1:
                s = (np.arange(1, k) / k)[None, :, None]
                pts.append((p[sel][:, None] + (q[sel] - p[sel])[:, None] * s).reshape(-1, 3))
    return np.vstack(pts)


class Records:
    """Every rendered WGM2 record of a clip: world samples per frame and frame-0 box."""

    def __init__(self, blob, parts, cache):
        f = io.BytesIO(blob)
        _, n, count = struct.unpack("<4sHH", f.read(8))
        f.read(4 * n)
        self.items = []
        for _ in range(count):
            pid, r, g, b, mat, flags, nf = struct.unpack("<H3BBBxH", f.read(10))
            first = np.frombuffer(f.read(40), "<f4").astype(float)

            def track(start, step, variable):
                t = np.broadcast_to(start, (nf, len(start))).copy()
                if nf > 1 and variable:
                    t[1:] += np.frombuffer(f.read((nf - 1) * 2 * len(start)), "<i2").reshape(nf - 1, -1).cumsum(0) * step
                return t
            pos = track(first[:3], 1e-4, True)
            quat = track(first[3:7], 1 / 32767, not flags & 2)
            sc = track(first[7:], 1e-4, not flags & 1)
            if pid not in cache:
                cache[pid] = surface_samples(*parts[pid])
            lin = Rotation.from_quat(quat).as_matrix() * sc[:, None, :]
            w = cache[pid] @ lin.transpose(0, 2, 1) + pos[:, None, :]
            moving = nf > 1 and np.abs(w - w[0]).max() > 1e-4
            self.items.append(dict(world=w if moving else w[:1], moving=moving, lo=w.min((0, 1)), hi=w.max((0, 1)),
                                   lo0=w[0].min(0), hi0=w[0].max(0), pid=pid, pos=pos, lin=lin))


# ------------------------------------------------------------------ candidates
class Group:
    """Details that live or die together, on one parent; `allow` = objects whose records it may touch."""

    def __init__(self, label, parent, details, allow=()):
        self.label, self.parent, self.details, self.allow = label, parent, details, set(allow) | {parent.i}


def frame_tubes(objs):
    return [o for o in objs if not o.moving and o.rigid and FRAME.search(o.base) and not NOT_FRAME.search(o.base)
            and o.boxlike()]


def long_axis(o):
    ext = o.hi - o.lo
    a = int(np.argmax(ext))
    cross = np.delete(ext, a)
    return a, ext, cross


def end_is_closed(o, a, s, statics, records):
    ext = o.hi - o.lo
    c = (o.lo + o.hi) / 2
    face = c.copy()
    face[a] = o.hi[a] if s > 0 else o.lo[a]
    probes = [face]
    others = [k for k in range(3) if k != a]
    for u in (-.25, .25):
        for v in (-.25, .25):
            p = face.copy()
            p[others[0]] += u * ext[others[0]]
            p[others[1]] += v * ext[others[1]]
            probes.append(p)
    n = np.zeros(3)
    n[a] = s
    w = o.to_world(np.asarray(probes) + n * .008)
    if (w[:, 2] < .004).any():
        return True
    for q in statics:
        if q is not o and q.contains(w, .002).any():
            return True
    for r in records:
        if np.all((w > r["lo0"] - .001) & (w < r["hi0"] + .001), axis=1).any() and not r["moving"]:
            inside_self = np.all((r["lo0"] > o.world_box()[0] - .004) & (r["hi0"] < o.world_box()[1] + .004))
            if not inside_self:
                return True
    return False


def cap_groups(objs, statics, records):
    out = []
    for o in frame_tubes(objs):
        a, ext, cross = long_axis(o)
        if ext[a] < 2.2 * cross.max() or cross.min() < .02 or cross.max() > .13:
            continue
        c = (o.lo + o.hi) / 2
        others = [k for k in range(3) if k != a]
        for s in (-1, 1):
            if end_is_closed(o, a, s, statics, records):
                continue
            n = np.zeros(3)
            n[a] = s
            up = np.zeros(3)
            up[others[1]] = 1
            origin = c.copy()
            origin[a] = o.hi[a] if s > 0 else o.lo[a]
            # canonical X -> others[0] extent, Y -> others[1]
            out.append(Group(f"{o.name} end cap", o, orient(end_cap(ext[others[0]], ext[others[1]]), n, origin, up)))
    return out


def world_axis(o, d):
    """Local axis index and sign closest to world direction d."""
    loc = o.dir_local(d)
    a = int(np.argmax(np.abs(loc)))
    return a, float(np.sign(loc[a])), abs(loc[a])


def column_groups(objs, statics):
    out = []
    for o in frame_tubes(objs):
        a, ext, cross = long_axis(o)
        az, sz, align = world_axis(o, [0, 0, 1])
        if az != a or align < .98 or ext[a] < .8:
            continue
        bottom = (o.lo + o.hi) / 2
        bottom[a] = o.lo[a] if sz > 0 else o.hi[a]
        wb = o.to_world(bottom)
        support = None
        for q in statics:
            if q is o or not FRAME.search(q.base):
                continue
            qlo, qhi = q.world_box()
            if abs(qhi[2] - wb[2]) < .012 and np.all((wb[:2] > qlo[:2]) & (wb[:2] < qhi[:2])):
                support = q
        if support is None:
            continue
        up = np.zeros(3)
        up[a] = sz
        h1, h2 = [k for k in range(3) if k != a]
        e1 = np.zeros(3)
        e1[h2] = 1
        corners = np.array([[x, y, z] for x in (support.lo[0], support.hi[0]) for y in (support.lo[1], support.hi[1])
                            for z in (support.lo[2], support.hi[2])])
        sl = o.to_local(support.to_world(corners))
        slo, shi = sl.min(0) + .0015, sl.max(0) - .0015
        c = (o.lo + o.hi) / 2
        # orient(normal=up, up=e1) maps canonical X to local axis h1 and canonical Y to h2
        half_x = min(cross[0] / 2 + .024, c[h1] - slo[h1], shi[h1] - c[h1])
        half_y = min(cross[1] / 2 + .024, c[h2] - slo[h2], shi[h2] - c[h2])
        plate = flange_plate(2 * half_x, 2 * half_y, bolts=False)
        bolts = []
        for bx in (-1, 1):
            for by in (-1, 1):
                x, y = bx * (half_x - .013), by * (half_y - .013)
                if abs(x) - .009 > cross[0] / 2 or abs(y) - .009 > cross[1] / 2:
                    b = hex_bolt(.0058, .005)[0]
                    bolts.append(Detail(b.kind, b.verts + [x, y, .008], b.tris, b.color, b.mat, b.smooth))
        out.append(Group(f"{o.name} flange", o, orient(plate + bolts, up, bottom, e1), allow=[support.i]))
        for k in (h1, h2):
            for s in (-1, 1):
                d = np.zeros(3)
                d[k] = s
                face = c[k] + s * ext[k] / 2
                room = (shi[k] - face) if s > 0 else (face - slo[k])
                if room < .05:
                    continue
                origin = bottom + up * .008
                origin[k] = face
                g = gusset(min(.075, room - .004), .11)
                out.append(Group(f"{o.name} gusset", o, orient(g, up, origin, d), allow=[support.i]))
    return out


def anchor_groups(objs):
    out = []
    for o in frame_tubes(objs):
        a, ext, cross = long_axis(o)
        lo, hi = o.world_box()
        if lo[2] > .004 or ext[a] < .25:
            continue
        az, sz, align = world_axis(o, [0, 0, 1])
        if az == a or align < .98:
            continue
        top = (o.lo + o.hi) / 2
        top[az] = o.hi[az] if sz > 0 else o.lo[az]
        n = np.zeros(3)
        n[az] = sz
        for s in (-1, 1):
            p = top.copy()
            p[a] += s * (ext[a] / 2 - .045)
            out.append(Group(f"{o.name} anchor bolt", o, orient(hex_bolt(.0068, .006), n, p)))
    return out


def nearest(objs, o, pred):
    best, bd = None, 1e9
    c = o.to_world((o.lo + o.hi) / 2)
    for q in objs:
        if q is o or not pred(q):
            continue
        p = np.clip(q.to_local(c), q.lo, q.hi)
        d = np.linalg.norm(q.to_world(p) - c)
        if d < bd:
            best, bd = q, d
    return best, bd


def pulley_groups(objs):
    out = []
    for o in objs:
        if not PULLEY.match(o.base) or not o.rigid:
            continue
        ext = o.hi - o.lo
        ax = int(np.argmin(ext))
        rw = np.delete(ext, ax).mean() / 2
        half_t = ext[ax] / 2
        c = (o.lo + o.hi) / 2
        hubs = [q.i for q in objs if re.search(r"hub", q.base)
                and np.linalg.norm(q.to_world((q.lo + q.hi) / 2) - o.to_world(c)) < .012]
        mount, _ = nearest(objs, o, lambda q: not q.moving and (FRAME.search(q.base) or q.base in ("carriage", "pulley_fork"))
                           and not re.search(r"hub|cable|pulley$", q.base))
        if mount is None:
            continue
        wc = o.to_world(c)
        p = mount.to_world(np.clip(mount.to_local(wc), mount.lo, mount.hi))
        d = o.dir_local(p - wc)
        d[ax] = 0
        if np.linalg.norm(d) < .3 * rw:
            d = o.dir_local(mount.to_world((mount.lo + mount.hi) / 2) - wc)
            d[ax] = 0
        if np.linalg.norm(d) < 1e-6:
            continue
        reach = float(np.clip(np.linalg.norm(d), .55 * rw, 1.02 * rw))
        d /= np.linalg.norm(d)
        details = []
        for s in (-1, 1):
            n = np.zeros(3)
            n[ax] = s
            cheek = pulley_cheek(max(.42 * rw, .026), .3 * rw, reach)
            details += orient(cheek, n, c + n * (half_t + .0015), np.cross(n, d))
        out.append(Group(f"{o.name} cheeks", o, details, allow=hubs))
    return out


def carriage_groups(objs):
    out = []
    for o in objs:
        if o.base != "carriage" or o.moving:
            continue
        az, _, _ = world_axis(o, [0, 0, 1])
        ext = o.hi - o.lo
        c = (o.lo + o.hi) / 2
        for k in range(3):
            if k == az:
                continue
            j = 3 - az - k
            for s in (-1, 1):
                n = np.zeros(3)
                n[k] = s
                for u in (-1, 1):
                    for v in (-1, 1):
                        p = c.copy()
                        p[k] = o.hi[k] if s > 0 else o.lo[k]
                        p[j] += u * (ext[j] / 2 - .017)
                        p[az] += v * (ext[az] / 2 - .017)
                        out.append(Group(f"{o.name} screw", o, orient(button_head(), n, p)))
    for o in objs:
        if o.base != "lock_pin" or o.moving:
            continue
        car, dist = nearest(objs, o, lambda q: q.base == "carriage")
        if car is None or dist > .09:
            continue
        a, ext, cross = long_axis(o)
        c = (o.lo + o.hi) / 2
        cc = o.to_local(car.to_world((car.lo + car.hi) / 2))
        s = 1 if c[a] > cc[a] else -1
        n = np.zeros(3)
        n[a] = s
        end = c.copy()
        end[a] = o.hi[a] if s > 0 else o.lo[a]
        r_pin = cross.max() / 2
        out.append(Group(f"{o.name} knob", o, orient(pull_knob(), n, end - n * .001)))
        corners = np.array([[x, y, z] for x in (car.lo[0], car.hi[0]) for y in (car.lo[1], car.hi[1])
                            for z in (car.lo[2], car.hi[2])])
        cl = o.to_local(car.to_world(corners))[:, a]
        face = cl.max() if s > 0 else cl.min()
        length = min(.03, abs(end[a] - face) - .025)
        if length > .012:
            start = c.copy()
            start[a] = face
            out.append(Group(f"{o.name} barrel", o, orient(pin_barrel(r_pin + .006, length), n, start),
                             allow=[car.i]))
    return out


def rail_groups(objs):
    out = []
    rails = [o for o in frame_tubes(objs) if long_axis(o)[1].max() > 1.2 and world_axis(o, [0, 0, 1])[2] > .98
             and world_axis(o, [0, 0, 1])[0] == long_axis(o)[0]]
    tracks = [o for o in objs if o.base == "adjustment_track"]
    for rail in rails:
        a = long_axis(rail)[0]
        c = (rail.lo + rail.hi) / 2
        track_face = None
        for t in tracks:
            tc = rail.to_local(t.to_world((t.lo + t.hi) / 2))
            off = tc - c
            off[a] = 0
            k = int(np.argmax(np.abs(off)))
            if abs(off[k]) < (rail.hi[k] - rail.lo[k]) / 2 + .03 and np.all(np.abs(np.delete(off, k)) < .02):
                track_face = (k, np.sign(off[k]), t)
        if track_face:
            k, s, t = track_face
            j = 3 - a - k
            tl = rail.to_local(t.to_world(np.array([[x, y, z] for x in (t.lo[0], t.hi[0]) for y in (t.lo[1], t.hi[1])
                                                    for z in (t.lo[2], t.hi[2])])))
            half = max(abs(tl[:, j] - c[j]).max(), .008)
            n = np.zeros(3)
            n[k] = s
            for d in objs:
                if d.base != "height_detent":
                    continue
                dc = rail.to_local(d.to_world((d.lo + d.hi) / 2))
                if not (rail.lo[a] < dc[a] < rail.hi[a]) or abs(dc[j] - c[j]) > .03:
                    continue
                details = []
                for side in (-1, 1):
                    e = np.zeros(3)
                    e[j] = side
                    p = c.copy()
                    p[k] = rail.hi[k] if s > 0 else rail.lo[k]
                    p[a] = dc[a]
                    p[j] += side * (half + .005)
                    details += orient(tick(.013 if (side > 0) else .009), n, p, np.cross(n, e))
                out.append(Group(f"{rail.name} height marks", rail, details))
        # placard on the most visible side face that does not carry the track
        cands = []
        for k in range(3):
            if k == a:
                continue
            for s in (-1, 1):
                if track_face and track_face[0] == k and track_face[1] == s:
                    continue
                n = np.zeros(3)
                n[k] = s
                cands.append((float(rail.to_world(n) @ CAM - rail.to_world(np.zeros(3)) @ CAM), k, s))
        up = np.zeros(3)
        up[a] = world_axis(rail, [0, 0, 1])[1]
        for _, k, s in sorted(cands, reverse=True):
            n = np.zeros(3)
            n[k] = s
            width = rail.hi[3 - a - k] - rail.lo[3 - a - k]
            if width < .062:
                continue
            for z in (1.05, .78, 1.35):
                p = c.copy()
                p[k] = rail.hi[k] if s > 0 else rail.lo[k]
                p[a] = c[a] + up[a] * (z - rail.to_world(c)[2])
                out.append(Group(f"{rail.name} placard", rail, orient(placard(), n, p, up), allow=()))
    return out


def pad_groups(objs, human, owned):
    out = []
    for o in objs:
        # a cushion already drawn with its own stitch record (lat seat kit) keeps its seams
        if not PAD.match(o.base) or o.moving or not o.boxlike() or len(owned[o.i]) > 1:
            continue
        ext = o.hi - o.lo
        top = int(np.argmin(ext))
        if ext[top] < .035:
            continue
        c = (o.lo + o.hi) / 2
        hc = o.to_local(human[0].mean(0))
        s = 1 if hc[top] > c[top] else -1
        n = np.zeros(3)
        n[top] = s
        topz = o.hi[top] if s > 0 else o.lo[top]
        seam = topz - s * .012
        sides = [k for k in range(3) if k != top]
        for k in sides:
            j = 3 - top - k
            for sk in (-1, 1):
                nn = np.zeros(3)
                nn[k] = sk
                a = c.copy()
                a[top] = seam
                a[k] = o.hi[k] if sk > 0 else o.lo[k]
                b = a.copy()
                a[j] = o.lo[j] + .016
                b[j] = o.hi[j] - .016
                out.append(Group(f"{o.name} side seam", o, stitch_run(a, b, nn)))
        # top panel: inset rectangle
        inset = .022
        pts = []
        for u, v in ((-1, -1), (1, -1), (1, 1), (-1, 1)):
            p = c.copy()
            p[top] = topz
            p[sides[0]] = c[sides[0]] + u * (ext[sides[0]] / 2 - inset)
            p[sides[1]] = c[sides[1]] + v * (ext[sides[1]] / 2 - inset)
            pts.append(p)
        details = []
        for i in range(4):
            details += stitch_run(pts[i], pts[(i + 1) % 4], n, proud=.0005)
        out.append(Group(f"{o.name} top seam", o, details))
    return out


def foot_plate_groups(objs, human, owned):
    """Rubber tread strips across a foot plate, and a rubber toe lip on its upper edge."""
    out = []
    for o in objs:
        # a plate already drawn with its own tread records (earlier upgrade) keeps them
        if o.base != "foot_plate" or o.moving or not o.boxlike() or len(owned[o.i]) > 1:
            continue
        ext = o.hi - o.lo
        top = int(np.argmin(ext))
        c = (o.lo + o.hi) / 2
        s = 1 if o.to_local(human[0].mean(0))[top] > c[top] else -1
        n = np.zeros(3)
        n[top] = s
        k, j = sorted((a for a in range(3) if a != top), key=lambda a: -ext[a])   # k: plate length, j: width
        face = o.hi[top] if s > 0 else o.lo[top]
        for t in np.linspace(-.36, .36, 7):
            a, b = c.copy(), c.copy()
            a[top] = b[top] = face
            a[k] = b[k] = c[k] + t * ext[k]
            a[j], b[j] = o.lo[j] + .02, o.hi[j] - .02
            out.append(Group(f"{o.name} tread", o, stitch_run(a, b, n, dash=ext[j] - .04, gap=.001, width=.011,
                                                               proud=.0018, color=RUBBER_TREAD, mat=MAT_RUBBER, kind="tread")))
        hi_end = 1 if o.to_world(c + np.eye(3)[k] * ext[k] / 2)[2] > o.to_world(c - np.eye(3)[k] * ext[k] / 2)[2] else -1
        a, b = c.copy(), c.copy()
        a[top] = b[top] = face
        a[k] = b[k] = c[k] + hi_end * (ext[k] / 2 - .008)
        a[j], b[j] = o.lo[j] + .004, o.hi[j] - .004
        out.append(Group(f"{o.name} toe lip", o, stitch_run(a, b, n, dash=ext[j] - .008, gap=.001, width=.016,
                                                            proud=.012, color=RUBBER_TREAD, mat=MAT_RUBBER, kind="toe_lip")))
    return out


# ------------------------------------------------------------------ clearance
def group_clear(g, records, owned, human, objs):
    """None when clear, else the reason."""
    p = g.parent
    nf = len(p.pos)
    boxes = [(d.verts.min(0) + PART_MARGIN, d.verts.max(0) - PART_MARGIN) for d in g.details]
    glo = np.min([b[0] for b in boxes], 0)
    ghi = np.max([b[1] for b in boxes], 0)
    wl = np.array([p.to_world(np.array([[x, y, z] for x in (glo[0], ghi[0]) for y in (glo[1], ghi[1])
                                         for z in (glo[2], ghi[2])]), f) for f in range(nf)]).reshape(-1, 3)
    wlo, whi = wl.min(0) - .005, wl.max(0) + .005

    def hits(points, f, margin):
        q = p.to_local(points, f)
        return any(np.all((q > lo - margin) & (q < hi + margin), axis=1).any() for lo, hi in boxes)

    for f in range(len(human)):
        h = human[f]
        sel = np.all((h > wlo - BODY_MARGIN) & (h < whi + BODY_MARGIN), axis=1)
        if sel.any() and hits(h[sel], f if p.moving else 0, BODY_MARGIN):
            return "body"
    allowed = set().union(*(owned[i] for i in g.allow))
    for ri, r in enumerate(records.items):
        if ri in allowed or np.any(r["hi"] < wlo) or np.any(r["lo"] > whi):
            continue
        for f, w in enumerate(r["world"]):
            sel = np.all((w > wlo) & (w < whi), axis=1)
            if sel.any() and hits(w[sel], f if p.moving else 0, 0):
                return "moving part" if r["moving"] else "rendered part"
    return None


def owned_records(objs, records):
    """Records drawn for each JSON object: same motion, box inside the object's box (4 mm)."""
    out = {o.i: set() for o in objs}
    for o in objs:
        lo, hi = o.world_box()
        for ri, r in enumerate(records.items):
            if r["moving"] != o.moving:
                continue
            if np.all(r["lo0"] > lo - .004) and np.all(r["hi0"] < hi + .004):
                out[o.i].add(ri)
    return out


# ------------------------------------------------------------------ apply
def detail_rows(g):
    p = g.parent
    rows = []
    for k, d in enumerate(g.details):
        c = (d.verts.min(0) + d.verts.max(0)) / 2
        pos = np.asarray([p.to_world(c, f) for f in range(len(p.pos))])
        rows.append(row(f"{p.name}_{d.kind}", d.verts - c, d.tris, d.color, d.mat, d.smooth, pos, p.quats))
    return rows


def cable_keys(view, only=None):
    overlays = json.loads((view / "data/wgm_manifest.json").read_text()).get("machineOverlays", {})
    keys = sorted(k for k, o in overlays.items() if o.get("kitTowers") and k.startswith(CABLE_KEYS_PREFIX)
                  and k not in SKIP)
    return [k for k in keys if not only or k in only]


def convert(view, only=None, verbose=False):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    magic, count = struct.unpack_from("<4sI", stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    parts = read_parts(data / "parts.bin")
    cache, extra, writes, summary = {}, [], {}, {}
    for key in cable_keys(view, only):
        overlay = manifest["machineOverlays"][key]
        assert "cableDetail" not in overlay, f"{key}: details already added"
        raw = json.loads((data / f"{key}.json").read_text())
        objs = [Obj(i, o) for i, o in enumerate(raw["objects"]) if o["tris"]]
        statics = [o for o in objs if not o.moving and not re.search(r"cable|rope", o.base)]
        wgm = data / f"{key}.wgm"
        prev = wgm.read_bytes()
        records = Records(prev, parts, cache)
        human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
        assert human is not None, f"{key}: no posed body"
        owned = owned_records(objs, records)
        groups = (cap_groups(objs, statics, records.items) + column_groups(objs, statics) + anchor_groups(objs)
                  + pulley_groups(objs) + carriage_groups(objs) + rail_groups(objs) + pad_groups(objs, human, owned)
                  + foot_plate_groups(objs, human, owned))
        kept, dropped, placards = [], {}, set()
        for g in groups:
            if "placard" in g.label and g.parent.i in placards:
                continue
            why = group_clear(g, records, owned, human, objs)
            if why:
                dropped[why] = dropped.get(why, 0) + 1
                if verbose:
                    print(f"   drop {g.label}: {why}")
                continue
            if "placard" in g.label:
                placards.add(g.parent.i)
            kept.append(g)
        rows = [r for g in kept for r in detail_rows(g)]
        if not rows:
            print(f"{key}: nothing to add")
            continue
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"])
            part = packer.build_bytes()[8:]
            if part not in indices:
                indices[part] = count + len(extra)
                extra.append(part)
            r["part_id"] = indices[part]
        blob, tris, _ = pack_clip(key, raw["acts"], rows)
        off = 8 + 4 * len(raw["acts"])
        spans = record_spans(prev)
        assert len(spans) == overlay["count"] and prev[8:off] == blob[8:off], f"{key}: overlay out of step"
        at = len(spans) - overlay.get("kitFinish", 0)
        cut = spans[at][0] if at < len(spans) else len(prev)
        writes[wgm] = (prev[:6] + struct.pack("<H", overlay["count"] + len(rows)) + prev[8:cut] + blob[off:]
                       + prev[cut:])
        overlay["count"] += len(rows)
        overlay["cableDetail"] = {"at": at, "count": len(rows)}
        kinds = {}
        for g in kept:
            kind = re.sub(r"^\S+ ", "", g.label)
            kinds[kind] = kinds.get(kind, 0) + 1
        summary[key] = kinds
        print(f"{key}: +{len(rows)} detail records ({tris} tris) {kinds}; dropped {dropped}")
    for target, payload in writes.items():
        target.write_bytes(payload)
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"cable detail: {sum(len(v) for v in summary.values())} groups on {len(summary)} machines, "
          f"+{len(extra)} catalog parts")


def check(view, only=None):
    """Every cable station carries details; none of them touches the body or a moving part at any frame."""
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    parts = read_parts(data / "parts.bin")
    cache, bad, total = {}, [], 0
    for key in cable_keys(view, only):
        overlay = manifest["machineOverlays"][key]
        info = overlay.get("cableDetail")
        if not info or not info["count"]:
            bad.append(f"{key}: no detail records")
            continue
        records = Records((data / f"{key}.wgm").read_bytes(), parts, cache)
        assert len(records.items) == overlay["count"], f"{key}: overlay count out of step"
        mine = range(info["at"], info["at"] + info["count"])
        human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
        movers = [r for i, r in enumerate(records.items) if r["moving"] and i not in mine]
        for i in mine:
            d = records.items[i]
            v = parts[d["pid"]][0]
            lo, hi = v.min(0), v.max(0)
            nf = len(d["pos"])
            wlo, whi = d["lo"] - .01, d["hi"] + .01
            near = [r for r in movers if np.all(r["hi"] > wlo) and np.all(r["lo"] < whi)]
            for f in range(len(human)):
                k = min(f, nf - 1)
                inv = np.linalg.inv(d["lin"][k])

                def inside(pts, margin):
                    pts = pts[np.all((pts > wlo) & (pts < whi), axis=1)]
                    if not len(pts):
                        return False
                    q = (pts - d["pos"][k]) @ inv.T
                    return np.all((q > lo - margin) & (q < hi + margin), axis=1).any()
                if inside(human[f], BODY_MARGIN - .0005):
                    bad.append(f"{key}: detail record {i} touches the body (frame {f})")
                    break
                hit = next((r for r in near if inside(r["world"][min(f, len(r["world"]) - 1)], -PART_MARGIN)), None)
                if hit is not None:
                    bad.append(f"{key}: detail record {i} hits a moving part (frame {f})")
                    break
        total += info["count"]
    for line in bad[:30]:
        print("FAIL", line)
    if bad:
        raise SystemExit(f"cable detail check failed on {len(bad)} issue(s)")
    print(f"cable detail check: {len(cable_keys(view, only))} cable stations, {total} detail records clear of the "
          f"body and moving parts at every frame")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--only", nargs="*")
    ap.add_argument("-v", "--verbose", action="store_true")
    args = ap.parse_args()
    if not args.check:
        convert(args.view, args.only, args.verbose)
    check(args.view, args.only)


if __name__ == "__main__":
    main()
