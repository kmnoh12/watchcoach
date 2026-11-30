"""Small commercial-gym detail parts for the pin machines (tube caps, bolts, welts, dials, placards).

Every builder returns (verts, tris) in metres in its own frame, Z up, with the part's mounting
face at z=0 and the part rising toward +Z (caps and nuts sit on an end face, gussets stand on a
base, placards lie on a skin). fit_app3d_pin_details.py places them on the machines' own parts.
No brand names or logos: the placard carries neutral instruction bars only.
"""
from __future__ import annotations

import numpy as np

from part_catalog import _ensure_outward, _merge_meshes, make_revolved_profile
from selector_tower import block, side_profile

# Linear RGB swatches on top of selector_tower's palette.
PLACARD_INK = (.50, .51, .52)


def hex_bolt(af, height, washer=None):
    """Hex head (across flats `af`) on a flat washer; base at z=0."""
    r = af / np.sqrt(3)
    w = washer or af * .95
    wt = max(.0012, af * .12)
    washer_mesh = make_revolved_profile([(w, 0), (w, wt)], 16, 2, cap_bottom=True)
    head = make_revolved_profile([(r, wt), (r, wt + height * .82), (r * .82, wt + height)], 6, 2)
    return _merge_meshes([washer_mesh, head])


def acorn_nut(diameter):
    """Washer, hex nut and domed crown for an axle end of `diameter`; base at z=0."""
    af = diameter * 1.25
    r = af / np.sqrt(3)
    wt = diameter * .09
    washer_mesh = make_revolved_profile([(diameter * .78, 0), (diameter * .78, wt)], 20, 2)
    nut = make_revolved_profile([(r, wt), (r, wt + diameter * .42)], 6, 2)
    z = wt + diameter * .42
    dome = make_revolved_profile([(af * .46, z)] + [(af * .46 * np.cos(a), z + af * .40 * np.sin(a))
                                                    for a in np.linspace(.35, 1.35, 4)], 14, 2, cap_top=True)
    return _merge_meshes([washer_mesh, nut, dome])


def square_cap(w, h, depth=.007, lip=.0016, plug=.004):
    """Moulded square tube end cap: a beveled lid `lip` proud of the tube, z from -plug to depth."""
    k = min(.0035, depth * .45)
    a, b = w / 2 + lip, h / 2 + lip
    c = min(.004, a * .3, b * .3)
    outline = [(-a + c, -b), (a - c, -b), (a, -b + c), (a, b - c), (a - c, b), (-a + c, b), (-a, b - c), (-a, -b + c)]
    v, t = _lid(outline, depth, k)
    plug_v, plug_t = block((w - .004, h - .004, plug + .001), 0, (0, 0, -plug / 2))
    return _merge_meshes([(v, t), (plug_v, plug_t)])


def round_cap(r, depth=.007, lip=.0016):
    """Domed round tube end cap, z from -0.003 (plug) to depth."""
    R = r + lip
    prof = [(r - .002, -.003), (r - .002, 0), (R, 0), (R, depth * .55), (R * .80, depth * .92), (R * .45, depth)]
    return make_revolved_profile(prof, 20, 2, cap_bottom=True, cap_top=True)


def _lid(outline, depth, bevel):
    """Convex outline (x, y) extruded 0..depth with its top edge chamfered by `bevel`."""
    o = np.asarray(outline, float)
    c = o.mean(0)
    inner = c + (o - c) * (1 - bevel / max(np.linalg.norm(o - c, axis=1).min(), 1e-6))
    n = len(o)
    v = np.vstack([np.column_stack([o, np.zeros(n)]), np.column_stack([o, np.full(n, depth - bevel)]),
                   np.column_stack([inner, np.full(n, depth)])])
    t = [(0, i + 1, i) for i in range(1, n - 1)] + [(2 * n, 2 * n + i, 2 * n + i + 1) for i in range(1, n - 1)]
    for ring in (0, n):
        for i in range(n):
            j = (i + 1) % n
            t.extend([(ring + i, ring + j, ring + n + j), (ring + i, ring + n + j, ring + n + i)])
    return v, _ensure_outward(v, np.asarray(t))


def welt(path, r=.0034, sides=6):
    """Closed piping cord of radius r along a closed 2D path in the z=0 plane."""
    p = np.asarray(path, float)
    n = len(p)
    ring = []
    for i in range(n):
        d = p[(i + 1) % n] - p[i - 1]
        d /= np.linalg.norm(d)
        out = np.array([d[1], -d[0]])
        for k in range(sides):
            a = 2 * np.pi * k / sides
            ring.append([*(p[i] + out * r * np.cos(a)), r * np.sin(a)])
    v = np.asarray(ring)
    t = []
    for i in range(n):
        j = (i + 1) % n
        for k in range(sides):
            m = (k + 1) % sides
            t.extend([(i * sides + k, j * sides + k, j * sides + m), (i * sides + k, j * sides + m, i * sides + m)])
    t = np.asarray(t)
    # A torus-like loop: orient outward by the local tube centre, not by signed volume.
    cen = np.repeat(np.column_stack([p, np.zeros(n)]), sides, axis=0)
    a, b, c = v[t[:, 0]], v[t[:, 1]], v[t[:, 2]]
    nrm = np.cross(b - a, c - a)
    flip = np.einsum("ij,ij->i", nrm, (a + b + c) / 3 - cen[t[:, 0]]) < 0
    t[flip] = t[flip][:, ::-1]
    return v, t


def shell(path, thickness, bevel=.003):
    """Pad backer shell: convex 2D outline extruded 0..thickness with a chamfered top edge."""
    return _lid(path, thickness, bevel)


def gusset(leg, thickness=.006, chamfer=.012):
    """Triangular weld gusset in the X-Z plane (legs along +X and +Z), clipped corner, centred on y=0."""
    yz = [(0, 0), (leg, 0), (leg, chamfer * .4), (chamfer * .4, leg), (0, leg)]
    v, t = side_profile(yz, thickness)       # profile in (y, z), extruded along x
    v = v[:, [1, 0, 2]]                      # profile in (x, z), thickness along y
    return v, _ensure_outward(v, t)


def rom_dial(radius, thickness=.008, holes=9):
    """Range-of-motion dial: a disc (z 0..thickness) with a ring of dark index holes, returned separately."""
    disc = make_revolved_profile([(radius, 0), (radius, thickness * .8), (radius - .003, thickness)], 32, 2)
    ring_r = radius - max(.011, radius * .17)
    marks = []
    for a in np.linspace(-.75 * np.pi, .75 * np.pi, holes):
        c = np.array([ring_r * np.cos(a), ring_r * np.sin(a), thickness])
        marks.append(make_revolved_profile([(.0052, -.0006), (.0052, .0007)], 10, 2, c))
    return disc, _merge_meshes(marks)


def pop_knob(radius=.0105, length=.026):
    """Spring pop-pin pull knob standing on z=0 (yellow) with a chrome barrel beneath it."""
    barrel = make_revolved_profile([(radius * .62, 0), (radius * .62, length * .38)], 12, 2)
    knob = make_revolved_profile([(radius * .78, length * .38), (radius, length * .5), (radius, length * .9),
                                  (radius * .7, length)], 14, 2)
    return barrel, knob


def flange(r, depth=.007):
    """Rubber grip end flange (z 0..depth), rounded outer edge."""
    return make_revolved_profile([(r * .7, 0), (r, 0), (r, depth * .6), (r * .85, depth), (r * .5, depth)], 18, 2)


def boss(r, depth):
    """Weld boss / pin housing collar standing on z=0."""
    return make_revolved_profile([(r, 0), (r, depth * .8), (r * .88, depth)], 12, 2)


def index_hole(r=.0042, depth=.0012):
    return make_revolved_profile([(r, -depth), (r, depth * .6)], 10, 2)


def placard(w=.15, h=.22):
    """Brand-neutral instruction placard on z=0: (plate, header band, ink bars and step dots)."""
    plate = _lid([(-w / 2 + .008, -h / 2), (w / 2 - .008, -h / 2), (w / 2, -h / 2 + .008), (w / 2, h / 2 - .008),
                  (w / 2 - .008, h / 2), (-w / 2 + .008, h / 2), (-w / 2, h / 2 - .008), (-w / 2, -h / 2 + .008)],
                 .0026, .0009)
    band = block((w - .016, .026, .0012), 0, (0, h / 2 - .024, .0029))
    bars, dots = [], []
    y = h / 2 - .056
    for step in range(3):
        dots.append(block((.012, .012, .0012), 0, (-w / 2 + .021, y - .004, .0029)))
        for k, frac in enumerate((.70, .56)):
            bw = (w - .05) * frac
            bars.append(block((bw, .0042, .0009), 0, (-w / 2 + .034 + bw / 2, y - k * .009, .0029)))
        y -= .034
    # Simple pictogram frame (muscle chart area) at the bottom.
    pict = [block((w - .05, .0022, .0009), 0, (0, -h / 2 + .052, .0029)),
            block((w - .05, .0022, .0009), 0, (0, -h / 2 + .016, .0029)),
            block((.0022, .036, .0009), 0, (-(w - .05) / 2, -h / 2 + .034, .0029)),
            block((.0022, .036, .0009), 0, ((w - .05) / 2, -h / 2 + .034, .0029)),
            block((.018, .022, .0009), 0, (-.022, -h / 2 + .034, .0029)),
            block((.018, .022, .0009), 0, (.022, -h / 2 + .034, .0029))]
    return plate, band, _merge_meshes(bars + pict), _merge_meshes(dots)
