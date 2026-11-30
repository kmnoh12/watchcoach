"""Reusable additive detail parts for the app's gym machines (premium commercial look).

Every builder returns Detail meshes in a canonical frame; `orient()` places them in a parent
object's LOCAL frame (normal = which way the part faces, origin = where it sits). Nothing here
knows exercise ids: fit_app3d_cable_detail.py decides where parts go and proves clearance.

Parts (metres, finish from the lat station kit, selector_tower.py / scene_lat_parts palette):
  hex_bolt        chrome hex head on a washer (anchors, flange bolts)
  button_head     low chrome dome (carriage and bracket screws)
  end_cap         black plastic tube plug, a little proud of the tube with a rolled lip
  flange_plate    charcoal welded base plate under a column
  gusset          clipped triangular welded web, 6 mm
  pulley_cheek    teardrop steel side plate from the axle toward the mount (wheel rim stays visible)
  pull_knob       yellow ball knob for pop pins, with a short chrome neck
  pin_barrel      charcoal spring barrel the pop pin runs through
  placard         brand-neutral instruction decal: slate plate, yellow band, ink lines, round icon
  tick            ink height mark beside an adjustment track
  stitch_run      dashed seam (6 mm stitches, 3.5 mm gaps) for upholstery
"""
from __future__ import annotations

from dataclasses import dataclass
import sys
from pathlib import Path

import numpy as np
from scipy.spatial import ConvexHull

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS / "viewer3d"))

from part_catalog import _merge_meshes, make_box, make_chamfered_box, make_revolved_profile  # noqa: E402
from part_registry import MAT_ACCENT, MAT_CHROME, MAT_FRAME, MAT_PAD, MAT_RUBBER  # noqa: E402
from scene_lat_parts import palette  # noqa: E402
from selector_tower import CHARCOAL, COAT, RUBBER, STEEL, YELLOW, side_profile  # noqa: E402

INK = tuple(palette()["ink"])
STITCH = tuple(palette()["stitch"])
SLATE = (.11, .115, .12)


@dataclass
class Detail:
    kind: str
    verts: np.ndarray
    tris: np.ndarray
    color: tuple
    mat: int
    smooth: bool


def frame_for(normal, up=None):
    """3x3 matrix whose columns map canonical X, Y, Z to (tangent, bitangent, normal)."""
    n = np.asarray(normal, float)
    n = n / np.linalg.norm(n)
    u = np.asarray(up if up is not None else ([0, 0, 1] if abs(n[2]) < .9 else [0, 1, 0]), float)
    x = np.cross(u, n)
    x /= np.linalg.norm(x)
    y = np.cross(n, x)
    return np.column_stack([x, y, n])


def orient(details, normal, origin, up=None):
    """Canonical (+Z = facing) details -> parent-local, facing `normal`, canonical +Y toward `up`."""
    basis = frame_for(normal, up)
    origin = np.asarray(origin, float)
    out = []
    for d in details:
        v = d.verts @ basis.T + origin
        t = d.tris.reshape(-1, 3)
        if np.linalg.det(basis) < 0:
            t = t[:, ::-1]
        out.append(Detail(d.kind, v, t.ravel(), d.color, d.mat, d.smooth))
    return out


def _d(kind, mesh, color, mat, smooth=False):
    v, t = mesh
    return Detail(kind, np.asarray(v, float), np.asarray(t, int).ravel(), tuple(color), mat, smooth)


def hex_bolt(r=.0065, height=.0055, sink=.0006):
    """Hex head over a washer, sitting on z=0 (sunk `sink` into the surface)."""
    washer = make_revolved_profile([(r * 1.55, -sink), (r * 1.55, .0012), (r * 1.4, .0016)], 18, 2)
    head = make_revolved_profile([(r, .0014), (r, height - .0012), (r * .82, height)], 6, 2)
    return [_d("hex_bolt", _merge_meshes([washer, head]), STEEL, MAT_CHROME)]


def button_head(r=.0052, sink=.0006):
    prof = [(r, -sink)] + [(r * np.cos(a), .45 * r * np.sin(a)) for a in np.linspace(0, np.pi / 2 - .15, 5)]
    return [_d("button_head", make_revolved_profile(prof, 14, 2), STEEL, MAT_CHROME, True)]


def end_cap(w, h, proud=.0045, insert=.003, lip=.0012):
    """Plug for a w x h box tube end; z=0 is the tube's end face, +Z points out of the tube."""
    lo = np.array([-w / 2 - lip, -h / 2 - lip, -insert])
    hi = np.array([w / 2 + lip, h / 2 + lip, proud])
    bevel = min(.0035, .3 * min(w, h))
    return [_d("end_cap", make_chamfered_box(lo, hi, bevel), RUBBER, MAT_RUBBER)]


def flange_plate(w, h, t=.008, bolts=True, inset=.013):
    out = [_d("flange_plate", make_chamfered_box(np.array([-w / 2, -h / 2, -.0004]),
                                                 np.array([w / 2, h / 2, t]), .0022), CHARCOAL, MAT_FRAME)]
    if bolts:
        for sx in (-1, 1):
            for sy in (-1, 1):
                b = hex_bolt(.0058, .005)[0]
                out.append(Detail(b.kind, b.verts + [sx * (w / 2 - inset), sy * (h / 2 - inset), t], b.tris,
                                  b.color, b.mat, b.smooth))
    return out


def gusset(base, height, t=.006, clip=.012):
    """Welded web: right angle at the origin, base along +Y, height along +Z, thickness along X."""
    yz = [(0, 0), (base, 0), (base, clip * .6), (clip, height), (0, height)]
    return [_d("gusset", side_profile(yz, t), COAT, MAT_FRAME)]


def pulley_cheek(r_hub, r_tip, reach, t=.004, n=24):
    """Teardrop plate in the XY plane (z 0..t): round end around the axle, tip `reach` along +X."""
    a = np.linspace(0, 2 * np.pi, n, endpoint=False)
    pts = np.vstack([np.column_stack([r_hub * np.cos(a), r_hub * np.sin(a)]),
                     np.column_stack([reach + r_tip * np.cos(a), r_tip * np.sin(a)])])
    hull = pts[ConvexHull(pts).vertices]
    v, tr = side_profile([(x, y) for x, y in hull], t)       # extruded along X; cyclic swap puts it on Z
    return [_d("pulley_cheek", (v[:, [1, 2, 0]] + [0, 0, t / 2], tr), CHARCOAL, MAT_FRAME)]


def pull_knob(r=.017, neck=.012, neck_r=.0065):
    """Ball knob on +Z; z=0 is where the neck leaves the pin end."""
    prof = [(neck_r, -.002), (neck_r, neck)]
    ball = [(r * np.sin(a) + 1e-5, neck + r - r * np.cos(a)) for a in np.linspace(.35, np.pi, 11)]
    stem = make_revolved_profile(prof, 12, 2)
    knob = make_revolved_profile(ball, 18, 2, cap_top=False)
    return [_d("knob_neck", stem, STEEL, MAT_CHROME, True), _d("pull_knob", knob, YELLOW, MAT_ACCENT, True)]


def pin_barrel(r, length):
    prof = [(r * .9, 0), (r, .002), (r, length - .002), (r * .9, length)]
    collar = [(r * 1.18, 0), (r * 1.18, .004), (r * 1.05, .005)]
    return [_d("pin_barrel", _merge_meshes([make_revolved_profile(prof, 18, 2),
                                            make_revolved_profile(collar, 18, 2)]), CHARCOAL, MAT_FRAME, True)]


def placard(w=.058, h=.13, t=.0012):
    """Brand-neutral instruction decal facing +Z; canonical +Y is up."""
    out = [_d("placard", make_chamfered_box(np.array([-w / 2, -h / 2, -.0003]), np.array([w / 2, h / 2, t]),
                                            .0006), SLATE, MAT_FRAME)]
    band = make_chamfered_box(np.array([-w / 2 + .003, h / 2 - .021, t - .0002]),
                              np.array([w / 2 - .003, h / 2 - .004, t + .0005]), .0002)
    out.append(_d("placard_band", band, YELLOW, MAT_ACCENT))
    icon = make_revolved_profile([(.0085, t - .0002), (.0085, t + .0005)], 20, 2)
    icon = (icon[0] + [0, h / 2 - .038, 0], icon[1])
    lines = []
    for i, frac in enumerate((.92, .7, .84, .6, .88, .5)):
        y = h / 2 - .056 - i * .0105
        lines.append(make_chamfered_box(np.array([-w / 2 + .006, y - .0013, t - .0002]),
                                        np.array([-w / 2 + .006 + frac * (w - .012), y + .0013, t + .0004]), .0002))
    out.append(_d("placard_ink", _merge_meshes([icon, *lines]), INK, MAT_PAD))
    return out


def tick(length=.014, height=.0024, t=.0009):
    return [_d("tick", make_chamfered_box(np.array([0, -height / 2, -.0003]), np.array([length, height / 2, t]),
                                          .0002), INK, MAT_PAD)]


def stitch_run(a, b, normal, dash=.006, gap=.0035, width=.0016, proud=.0007, color=STITCH, mat=MAT_PAD, kind="stitch"):
    """Dashed seam from a to b lying on a surface with outward `normal` (all parent-local).

    Also draws rubber strips (one long dash) for treads and lips."""
    a, b, n = (np.asarray(p, float) for p in (a, b, normal))
    span = np.linalg.norm(b - a)
    d = (b - a) / span
    side = np.cross(n, d)
    meshes = []
    count = max(1, int((span + gap) // (dash + gap)))
    start = (span - (count * (dash + gap) - gap)) / 2
    for k in range(count):
        s0 = start + k * (dash + gap)
        lo = np.array([s0, -width / 2, -.0004])
        hi = np.array([s0 + dash, width / 2, proud])
        v, t = make_chamfered_box(lo, hi, min(.0025, .3 * width)) if width > .004 else make_box(lo, hi)
        meshes.append((a + v[:, :1] * d + v[:, 1:2] * side + v[:, 2:3] * n, t))
    v, t = _merge_meshes(meshes)
    return [_d(kind, (v, t), color, mat)]
