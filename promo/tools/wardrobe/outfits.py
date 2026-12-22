"""Outfits of Extra_red and Trainer_188, built on the shared garment kit. Outlines are read off the reference sheets, metres in rest pose.
GARMENTS here is the full list (garments.py + this file): the build and wear tools read it from this module."""
import bpy, os, math
import numpy as np, garment_kit as g, realcloth as rc
import garments as gm
from garments import L, D2, TEX, SIZE
from garments import GARMENTS as BASE
ss = rc.ss
# name: (colour, fabric detail, normal strength, roughness, specular, sheen)
MAT = {}
def material(n):
    if n not in MAT: return gm.material(n)
    nm = "WD_" + n; m = bpy.data.materials.get(nm)
    if m: return m
    col, det, st, rough, spec, sheen = MAT[n]; m = bpy.data.materials.new(nm); nt = m.node_tree; b = next(x for x in nt.nodes if x.type == "BSDF_PRINCIPLED"); b.inputs["Base Color"].default_value = col; m.diffuse_color = col; b.inputs["Roughness"].default_value = rough; b.inputs["Specular IOR Level"].default_value = spec; b.inputs["Sheen Weight"].default_value = sheen; b.inputs["Sheen Roughness"].default_value = .5
    if det:
        uv = nt.nodes.new("ShaderNodeUVMap"); uv.uv_map = "UVMap"; t = nt.nodes.new("ShaderNodeTexImage"); t.image = bpy.data.images.load(os.path.join(TEX, det + "_n.png"), check_existing=True); t.image.colorspace_settings.name = "Non-Color"; mp = nt.nodes.new("ShaderNodeMapping"); mp.inputs["Scale"].default_value = (1 / SIZE[det],) * 3
        nt.links.new(uv.outputs[0], mp.inputs[0]); nt.links.new(mp.outputs[0], t.inputs[0]); q = nt.nodes.new("ShaderNodeNormalMap"); q.uv_map = "UVMap"; q.inputs["Strength"].default_value = st; nt.links.new(t.outputs[0], q.inputs["Color"]); nt.links.new(q.outputs[0], b.inputs["Normal"])
    return m


# ---------------------------------------------------------------- shared shaping
def tab(rows):
    a = np.array(sorted(rows)); return lambda z: [np.interp(z, a[:, 0], a[:, k]) for k in range(1, a.shape[1])]


def fit_rows(C, n0, axis, T, top, e=2.3):
    """trunk rows take the outline of the sheet (half width, front y, back y by height), fading out below `top`"""
    for i in range(n0):
        x, y, z = C.V[i]; k = float(np.clip((top - z) / .04, 0, 1))
        if k <= 0: continue
        c = float(axis(z)); a, f, b = (float(q) for q in T(z)); t = np.array([x, y - c]); r = np.hypot(*t)
        if r < 1e-6: continue
        u = t / r; B_ = c - f if u[1] < 0 else b - c; R_ = (abs(u[0] / a) ** e + abs(u[1] / B_) ** e) ** (-1 / e); C.V[i][:2] = u * (r * (1 - k) + R_ * k) + [0, c]


def polar(V, cx, cy):
    """angle about a vertical axis in degrees: 0 front, + towards x, 180 back; and radius"""
    x, y = V[:, 0] - cx, V[:, 1] - cy; return np.degrees(np.arctan2(x, -y)), np.hypot(x, y)


def fold(th, z, rad, pts, w, amp, sharp=.55, groove=.45, fade=.05):
    """one crease drawn on the unrolled cloth. pts: (angle deg, height) with rising angle. The crest rolls softly upwards and breaks sharply into a groove below"""
    P = rc.curve([(a * D2 * rad, q) for a, q in pts], .003, 14); s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(P, axis=0), axis=1))]
    best = np.full(len(z), 1e9); sd = best.copy(); sp = best.copy()
    for wrap in (-360, 0, 360):
        X = np.stack([(th + wrap) * D2 * rad, z], 1); near = (X[:, 0] > P[:, 0].min() - .06) & (X[:, 0] < P[:, 0].max() + .06) & (z > P[:, 1].min() - .06) & (z < P[:, 1].max() + .06); j = np.flatnonzero(near)
        if not len(j): continue
        d2 = ((X[j][:, None] - P[None]) ** 2).sum(-1); k = np.clip(d2.argmin(1), 0, len(P) - 2); a, b = P[k], P[k + 1]; e = b - a; Ln = np.linalg.norm(e, axis=1); e = e / Ln[:, None]; r = X[j] - a; t = (r * e).sum(1)
        d = np.sqrt(d2.min(1)); si = e[:, 0] * r[:, 1] - e[:, 1] * r[:, 0]; better = d < best[j]; jj = j[better]
        best[jj] = d[better]; sd[jj] = si[better]; sp[jj] = (s[k] + np.clip(t, -.05, Ln))[better]
    env = ss(sp / fade) * ss((s[-1] - sp) / fade); env = np.where(best > .055, 0, env); u = np.clip(sd / w, -20, 20)
    return amp * env * (np.where(u > 0, np.exp(-(u / 1.25) ** 2), np.exp(-(u / sharp) ** 2)) - groove * np.exp(-((u + 1.25) / .62) ** 2))


def folds(th, z, rad, L_, V=None, **k):
    h = np.zeros(len(z))
    for f in L_:
        sd, p, w, a = f if len(f) == 4 else (0, *f); p = p if p[0][0] < p[-1][0] else p[::-1]; h += fold(th, z, rad, p, w, a, **k) * (1 if sd == 0 else V[:, 0] * sd > 0)
    return h


def even(V, F, it, mask):
    """take the flat facets of the body out of the cloth without shrinking it"""
    return rc.taubin(V, F, it, mask)


def hang(V, F, bvh, clear, it, mask, rounds=5):
    """tight cloth over a faceted body: smooth it, then lift it as a whole until it clears the skin, so no facet prints through"""
    E = rc.edges_of(F); V = rc.smooth(V, E, it, .5, mask)
    for _ in range(rounds):
        W, bad = rc.push_out(V, F, bvh, clear, iters=1, sm=0); q = np.linalg.norm(W - V, axis=1)
        if not bad: break
        for _ in range(6): m = q.copy(); np.maximum.at(m, E[:, 0], q[E[:, 1]]); np.maximum.at(m, E[:, 1], q[E[:, 0]]); q = m
        V = V + rc.vnormals(V, F) * (rc.smooth(q[:, None], E, 60)[:, 0] * np.maximum(mask, .0))[:, None]
    return V


def shoulder(V, F, B, r=.062, it=26, drop=.014):
    """round shoulder point instead of the square corner of the low-poly body"""
    c = np.array(B.bone("upperarm_l")) + [.022, 0, .025]; m = ss((r - np.linalg.norm(np.stack([np.abs(V[:, 0]), V[:, 1], V[:, 2]], 1) - c, axis=1)) / .045); V = V - np.outer(m * drop, [0, 0, 1]); return rc.smooth(V, rc.edges_of(F), it, .5, np.maximum(m, ss((.10 - np.linalg.norm(np.stack([np.abs(V[:, 0]), V[:, 1], V[:, 2]], 1) - c, axis=1)) / .05) * .6))


def noise(V, F, sd, it=220):
    n = rc.smooth(np.random.default_rng(sd).normal(size=(len(V), 1)), rc.edges_of(F), it)[:, 0]; return n / np.abs(n).max()


def stitch(D, P, k, width, m, r=.0006, step=.009, closed=True):
    """row of stitching parallel to an edge"""
    p, T, N, Bn = D.frames(P[k][0], closed, step, 2); q, n = D.pins.snap(p + Bn * width); D.cord(q, gm._sm(n), r, m, closed, lift=.35, seg=4)


def seam(D, q, m, r=.0008, lift=.25):
    p, n = D.pins.fair(*q, 3); D.cord(p, gm._sm(n), r, m, lift=lift, seg=5)


def leg_rows(B, T, zs, cl):
    """rows for g.pants from an outline table: widths centred on the leg, depth from the side view"""
    m = (B.wsum(["thigh", "calf", "foot"]) > .3) & (B.V[:, 0] > 0); rows, dx, dy = [], [], []
    for z in zs:
        S = B.section(np.array([0, 0, z]), np.array([0, 0, 1.]), m); w, f, b = (float(q) for q in T(z)); w += T.extra(z); rows.append((z, w / 2, (b - f) / 2, cl)); dy.append([z, (f + b) / 2 - (S[:, 1].min() + S[:, 1].max()) / 2]); dx.append([z, -.5 * T.extra(z)])
    return rows, dx[::-1], dy[::-1]


def leg_polar(V, ma):
    A = np.array(ma["leg"]); z = V[:, 2]; cx, cy = (np.interp(z, A[::-1, 2], A[::-1, j]) for j in (0, 1)); x = np.abs(V[:, 0]) - cx; return np.degrees(np.arctan2(x, -(V[:, 1] - cy))) % 360


def gathers(V, F, axis, zt, zb, amp, sd=0, n=17, pw=24):
    """elastic waist: short uneven pleats fanning out below the band"""
    N = rc.vnormals(V, F); z = V[:, 2]; th, _ = polar(V, 0, axis(z)); t = np.radians(th); ph = n * t + 1.3 * np.sin(3 * t + sd) + .9 * np.sin(5 * t + 2 * sd); w = np.abs(np.sin(ph)) ** .7 * (.6 + .4 * np.sin(7 * t + sd)); ln = .5 + .5 * np.sin(6 * t + 1.7 + sd); env = ss((z - (zb + .035 * ln)) / .06) * ss((zt - .035 - z) / .02) * (1 - .85 * np.exp(-((np.abs(th) - 70) / pw) ** 2))
    return V + N * (amp * env * (w - .5))[:, None]


def drawstring(D, pin, pts, r, m, tip, off):
    """hanging cord with a metal tip; off: stand-off from the cloth along its length"""
    p, n = pin.front(rc.curve(pts, .004, 10)); t = np.linspace(0, 1, len(p)); n = gm._sm(n); q = p + n * (r + np.interp(t, *off))[:, None]
    for _ in range(4): q[1:-1] = (q[:-2] + 2 * q[1:-1] + q[2:]) / 4
    D.cord(q, n, r, m, lift=0, seg=8); e = np.linspace(0, 1, 6)[:, None]; d = q[-1] - q[-2]; d /= np.linalg.norm(d); D.cord(q[-1] + d * e * .013 - d * .002, np.repeat(n[-1:], 6, 0), r * 1.12, tip, lift=0, seg=8)


def slant_pocket(D, pts, s, m_edge, m_cloth, m_dark):
    """slanted side pocket: the mouth gapes a little, turned and stitched edge"""
    q, n = D.pins.ring([(a * D2, z) for a, z in rc.curve([(a * .01, z) for a, z in pts], .02, 6) * [100, 1]], s); q = rc.curve(q, .005, 4); q, n = D.pins.snap(q); n = gm._sm(n); T_ = np.gradient(q, axis=0); T_ /= np.linalg.norm(T_, axis=1, keepdims=True); b = np.cross(T_, n); b *= np.sign(b[:, :1] * s); w = np.interp(np.linspace(0, 1, len(q)), [0, .55, 1], [1, 1, .2])[:, None]
    D.sweep(np.stack([q - b * .001 - n * .001, q + n * .0008, q + b * .0060 * w + n * .0008, q + b * .0066 * w - n * .001], 1), False, m_dark, q); D.cord(q - b * .001, n, .0022, m_cloth, lift=.35, seg=6); D.cord(q - b * .0072, n, .0006, m_edge, lift=.3, seg=5)


# ================================================================ Extra_red: compression V-neck, sweatpants, slip-on trainers
MAT.update({"rd_comp": (L(47, 46, 45), "jersey", .12, .47, .42, .04), "rd_seam": (L(27, 27, 28), None, 0, .6, .3, 0), "rd_band": (L(41, 40, 39), "jersey", .15, .46, .4, .05),
            "rd_sweat": (L(42, 41, 40), "twill", .36, .55, .30, .08), "rd_trim": (L(25, 25, 26), "twill", .3, .65, .2, .03), "rd_cord": (L(20, 20, 21), "rib", .4, .7, .2, 0), "rd_tip": (L(58, 58, 60), None, 0, .35, .5, 0),
            "rd_upper": (L(44, 44, 45), "twill", .45, .66, .2, .03), "rd_over": (L(37, 37, 38), "leather", .3, .5, .35, 0), "rd_sole": (L(50, 50, 51), "leather", .3, .62, .3, 0), "rd_tread": (L(25, 25, 26), "leather", .4, .75, .2, 0), "rd_sock": (L(34, 34, 35), "rib", .6, .8, .1, 0)})
RCY = [[.80, -.0815], [1.0, -.083], [1.10, -.0855], [1.20, -.081], [1.30, -.070], [1.40, -.055]]
raxis = lambda z: np.interp(z, [a for a, _ in RCY], [b for _, b in RCY])
# height, half width, front y, back y
RS = tab([(1.005, .1240, -.1815, .0110), (1.03, .1175, -.1785, .0065), (1.06, .1105, -.1750, .0020), (1.10, .1015, -.1690, -.0020), (1.14, .0965, -.1665, -.0030), (1.18, .0960, -.1655, -.0015), (1.21, .1000, -.1680, .0040), (1.25, .1085, -.1720, .0145), (1.28, .1175, -.1735, .0235), (1.32, .1290, -.1725, .0330)])


FORM = [None]
def red_shirt_cage(B):
    FORM[0] = B
    C = g.torso(B, dict(hull_z=(.97, 1.475), hull_x=.140, zs=1.18, d=.005, za=1.318, py=-.066, py_out=-.055, cols=2, under=2, cy=RCY, sag=0,
        phi=[(0, 0, .112), (27, 0, .114), (50, 0, .123), (67, 0, .130), (75, .020, .132), (82.5, .036, .134), (90, .049, .135), (99, .051, .134), (107, .039, .132), (114, 0, .130), (133, 0, .124), (156, 0, .116), (180, 0, .112)],
        rows=[1.250, 1.200, 1.150, 1.100, 1.050, 1.006], flare=[[.9, 0, 0, 0], [1.5, 0, 0, 0]]))
    fit_rows(C, len(C.V), raxis, RS, 1.345)
    g.sleeve(C, B, [(.105, .0395, .0055), (.180, .0368, .0042)])
    C.mirror(); C.orient(B); C.relax(B.bvh, .004, smooth=1); return C


# creases of the sheet, (angle, height)
RED_FOLDS = [([(-106, 1.152), (-60, 1.139), (-30, 1.121), (4, 1.112)], .0085, .0036), ([(105, 1.158), (55, 1.143), (25, 1.123), (-14, 1.103)], .0085, .0042), ([(-106, 1.088), (-58, 1.073), (-22, 1.055), (10, 1.050)], .0090, .0042), ([(105, 1.083), (62, 1.065), (30, 1.050)], .0085, .0038), ([(-70, 1.045), (-38, 1.032), (-8, 1.031)], .0070, .0020),
             ([(82, 1.128), (122, 1.120), (150, 1.103), (186, 1.090)], .0085, .0042), ([(-84, 1.140), (-125, 1.126), (-150, 1.114), (-172, 1.109)], .0085, .0036), ([(82, 1.071), (125, 1.062), (155, 1.045), (180, 1.040)], .0090, .0044), ([(-84, 1.086), (-128, 1.064), (-158, 1.049), (-176, 1.044)], .0090, .0042), ([(-125, 1.035), (-150, 1.029)], .0070, .0018),
             ([(-12, 1.326), (14, 1.334)], .0060, .0015), ([(-34, 1.294), (-6, 1.297)], .0070, .0014), ([(66, 1.302), (46, 1.318), (30, 1.326)], .0075, .0022), ([(-66, 1.296), (-48, 1.316), (-34, 1.330)], .0075, .0022), ([(112, 1.310), (134, 1.330)], .0080, .0022), ([(-112, 1.304), (-138, 1.318)], .0080, .0022)]


ARM = [None]
def close_fit(V, F, P, B, gap, z0, z1, rounds=14):
    """shoulders and short sleeves lie on the body: every point is drawn to the skin plus its ease, the facets are smoothed out in between.
    Sleeve points only see the arm of their side, the neckline stays put, the cuff may close on the arm but never slides up it"""
    from mathutils import Vector
    from mathutils.bvhtree import BVHTree
    E = rc.edges_of(F); arm = ARM[0]; T = np.array(B.T); aw = B.wsum(["clavicle", "upperarm", "lowerarm"]); cx = B.V[T][:, :, 0].mean(1)
    side = {s: BVHTree.FromPolygons(B.V.tolist(), T[(aw[T].mean(1) > .55) & (cx * s > 0)].tolist()) for s in (1, -1)}
    away = lambda ks: np.min([np.linalg.norm(V[:, None] - V[P[k][0]][None], axis=2).min(1) for k in ks], 0); dn, dc = away(["neck"]), away(["cuff", "cuff_r"])
    k = np.maximum(arm, ss((V[:, 2] - z0) / (z1 - z0))) * ss((dn - .002) / .030); N = rc.vnormals(V, F); free = ss((-N[:, 0] * np.sign(V[:, 0]) - .35) / .4) * arm; km = k * (1 - .4 * free); ks = k * ss((dc - .002) / .022); I = np.flatnonzero(km > .01)
    for r_ in range(rounds):
        mv = np.zeros_like(V); end = r_ >= rounds - 3
        for i in I:
            p, n, _, d = (side[1 if V[i, 0] > 0 else -1] if arm[i] > .5 else B.bvh).find_nearest(Vector(V[i]), .12)
            if p is None: continue
            q = Vector(V[i]) - p; sg = q.dot(n); u = np.array(q) / q.length * (1 if sg >= 0 else -1) if q.length > .002 else np.array(n); mv[i] = u * np.clip(gap[i] - (d if sg >= 0 else -d), -.02, .02)
        V = V + mv * (km * .65)[:, None]; V = rc.smooth(V, E, 12 if end else 10, .5, ks * (.85 if end else .9))
    zs = B.bone('upperarm_l')[2]; return rc.smooth(V, E, 40, .5, ss((V[:, 2] - (zs - .11)) / .05) * ss((dn - .006) / .03) * (1 - arm) * .9)


def cuff_clear(V, F, P, c=.0038, w=.035):
    """the short sleeve stands clear of the arm all round its opening"""
    from mathutils import Vector
    d = np.min([np.linalg.norm(V[:, None] - V[P[k][0]][None], axis=2).min(1) for k in ("cuff", "cuff_r")], 0); I = np.flatnonzero(d < w); E = rc.edges_of(F)
    for _ in range(4):
        D = np.zeros_like(V)
        for i in I:
            p = Vector(V[i]); q, n, _, r = BVH[0].find_nearest(p, .03)
            if q is None: continue
            t = c * float(ss((w - d[i]) / .015)) - (p - q).dot(n)
            if t > 0: D[i] = np.array(n) * min(t, .006)
        for _ in range(8):
            A = np.zeros_like(D); m = np.zeros(len(V)); np.add.at(A, E[:, 0], D[E[:, 1]]); np.add.at(A, E[:, 1], D[E[:, 0]]); np.add.at(m, E.ravel(), 1); A /= np.maximum(m, 1)[:, None]; D = np.where((np.linalg.norm(A, axis=1) > np.linalg.norm(D, axis=1))[:, None], A, D)
        for _ in range(6):
            A = np.zeros_like(D); np.add.at(A, E[:, 0], D[E[:, 1]]); np.add.at(A, E[:, 1], D[E[:, 0]]); D = .5 * D + .5 * A / np.maximum(m, 1)[:, None]
        V = V + D * (d < w + .01)[:, None]
    return V


BVH = [None]
def red_shirt_drape(V, F, R, ma, B, form):
    BVH[0] = B.bvh; ARM[0] = R[:, 1].copy()
    V = hang(V, F, B.bvh, .0025, 110, ss((V[:, 2] - 1.03) / .05) * ss((1.43 - V[:, 2]) / .05) * ss((.125 - np.abs(V[:, 0])) / .03))
    N = rc.vnormals(V, F); z = V[:, 2]; th, r = polar(V, 0, raxis(z)); tr = 1 - R[:, 1]; h = noise(V, F, 4) * .0012 * tr; ax = np.abs(V[:, 0]); front = np.clip(-N[:, 1] * 1.5, 0, 1)
    h += tr * front * .0050 * np.exp(-((ax - .048) / .052) ** 2) * np.where(z > 1.325, np.exp(-((z - 1.325) / .055) ** 2), np.exp(-((z - 1.325) / .026) ** 2))      # the chest under tight cloth
    h -= tr * np.clip(N[:, 1] * 1.5, 0, 1) * .0030 * np.exp(-(ax / .020) ** 2) * ss((z - 1.12) / .05) * ss((1.42 - z) / .05)      # spine
    h += tr * (1.7 - .75 * np.exp(-((np.abs(th) - 92) / 26) ** 2)) * folds(th, z, .135, [(p, w * 1.3, a) for p, w, a in RED_FOLDS]); V = V + N * (h * ss((z - 1.022) / .012))[:, None]
    s = gm.arm_param(V, ma); ta, rr = gm.arm_angle(V, ma); A = np.array(ma["arm"]); X = gm.creases(V, F, s, ta, rr, np.linalg.norm(A[1] - A[0]) + np.linalg.norm(A[2] - A[1]), [(.100, -120, .020, .0095, .0024, 40, 0), (.120, 128, -.018, .0100, .0022, 42, 0)])
    k = (R[:, 1] * ss((.168 - s) / .012))[:, None]; return V * (1 - k) + X * k


def red_shirt_shape(V, UV, F, P):
    V = close_fit(V, F, P, FORM[0], np.full(len(V), .0045), 1.340, 1.455)
    V = rc.fair_edge(V, F, P["neck"][0], True, .010, 10, [V[P["front"][0][0]]], .022)
    for k in ("cuff", "cuff_r"): V = rc.fair_edge(V, F, P[k][0], True, .014, 8)
    V = cuff_clear(V, F, P); return rc.fair_edge(V, F, P["hem"][0], True, .035, 10)


def red_shirt_parts(D, P, gu, gl):
    pin = D.pins
    D.binding(P["neck"][0], True, .0125, .0013, .0011, 2, step=.006, sm=1); D.binding(P["hem"][0], True, .0195, .0012, .0010, 2, step=.009); stitch(D, P, "hem", .0225, 1, .0006); stitch(D, P, "neck", .0145, 1, .0005, .007)
    for k in ("cuff", "cuff_r"): D.binding(P[k][0], True, .0135, .0012, .0010, 2, step=.007); stitch(D, P, k, .0165, 1, .0005)
    for s in (1, -1):
        seam(D, pin.front(rc.curve([(s * x, z) for x, z in ((.069, 1.448), (.083, 1.432), (.110, 1.395), (.124, 1.356), (.127, 1.322))], .004, 10)), 1); seam(D, pin.back(rc.curve([(s * x, z) for x, z in ((.058, 1.474), (.092, 1.440), (.122, 1.387), (.131, 1.352), (.130, 1.322))], .004, 10)), 1)
        seam(D, pin.ring([(math.radians(97), z) for z in np.linspace(1.275, 1.027, 32)], s), 1, .0007)


# height, half width, front y, back y of the hips
RH = tab([(1.05, .1080, -.1700, -.0010), (1.01, .1170, -.1745, .0040), (.98, .1295, -.1800, .0130), (.94, .1465, -.1815, .0185), (.90, .1565, -.1800, .0185), (.86, .1610, -.1785, .0135), (.80, .1750, -.1745, .0085)])
# leg: height, width, front y, back y
RL = lambda z: _RL(z)
RL.extra = lambda z: float(np.interp(z, [.50, .60, .70, .77], [0, .010, .016, .018]))      # the thighs of the sheet stand closer than the rest pose: more cloth inside
_RL = tab([(.77, .152, -.1725, .0080), (.74, .149, -.1705, .0075), (.68, .145, -.1625, .0080), (.62, .139, -.1550, .0085), (.56, .126, -.1480, .0180), (.50, .124, -.1365, .0265), (.44, .126, -.1250, .0345), (.38, .122, -.1160, .0385), (.32, .123, -.1080, .0405), (.26, .119, -.1000, .0415), (.21, .130, -.1090, .0430), (.17, .129, -.1100, .0400), (.115, .108, -.1040, .0270)])


def red_pants_cage(B):
    rows, dx, dy = leg_rows(B, RL, [.768, .675, .590, .520, .455, .385, .305, .240, .193, .147, .101], .003)
    C = g.pants(B, dict(hull_z=(.84, 1.08), d=.004, half=6, crotch_pts=2, cy=RCY, hip_rows=[1.045, 1.000, .955, .905, .858], crotch_z=.795, leg_dx=dx, leg_dy=dy, leg_rows=rows))
    fit_rows(C, 5 * 7, raxis, RH, 1.2, 2.2)
    for i, v in enumerate(C.V):
        k = float(np.clip((.17 - v[2]) / .05, 0, 1)); q = float(np.clip((-.040 - v[1]) / .06, -1, 1)); C.V[i][2] += k * q * (.005 if q > 0 else .006)
    C.mirror(); C.orient(B); C.relax(B.bvh, .003, smooth=1); return C


# (leg 1 wearer's left / -1 right, points (angle 0 front 90 outer 180 back 270 inner, height), width, height of the fold)
RED_LEG = [(1, [(78, .672), (118, .634), (160, .588), (200, .556), (236, .552)], .0210, .0095), (-1, [(100, .566), (140, .560), (182, .580), (222, .622), (256, .668)], .0210, .0095),
           (1, [(60, .548), (100, .512), (140, .490)], .0190, .0052), (-1, [(190, .500), (228, .478), (262, .486)], .0190, .0052),
           (1, [(-50, .492), (-12, .456), (34, .447), (66, .462)], .0130, .0088), (-1, [(-48, .432), (-4, .420), (38, .446), (68, .470)], .0130, .0088), (1, [(10, .372), (50, .352)], .0140, .0044), (-1, [(-25, .390), (12, .382)], .0140, .0044),
           (1, [(160, .372), (115, .325), (74, .268), (35, .222), (-5, .206)], .0180, .0092), (-1, [(150, .330), (108, .292), (72, .246), (30, .211), (-8, .200)], .0180, .0092), (1, [(-88, .270), (-48, .232), (-8, .203)], .0150, .0068), (-1, [(-92, .246), (-50, .218), (-12, .198)], .0150, .0068),
           (1, [(-62, .160), (-15, .178), (28, .180), (76, .164)], .0120, .0085), (-1, [(-70, .172), (-25, .176), (22, .168), (72, .176)], .0120, .0085), (1, [(112, .218), (158, .178), (205, .172), (255, .200)], .0150, .0080), (-1, [(105, .190), (150, .172), (205, .184), (255, .214)], .0150, .0080),
           (1, [(-100, .800), (-62, .812), (-24, .838), (12, .866)], .0160, .0032), (-1, [(-100, .796), (-55, .818), (-12, .850)], .0160, .0032), (1, [(262, .775), (228, .752), (195, .742)], .0150, .0046), (-1, [(262, .765), (222, .742), (188, .738)], .0150, .0046)]


def red_pants_drape(V, F, R, ma, B, form):
    V = even(V, F, 60, ss((V[:, 2] - .66) / .06) * ss((1.0 - V[:, 2]) / .04))
    N = rc.vnormals(V, F); z = V[:, 2]; th = leg_polar(V, ma); h = noise(V, F, 9) * .0022 * ss((.92 - z) / .1) + (z < .90) * (1.25 + .25 * ss((.31 - z) / .06)) * folds(th, z, .064, RED_LEG, V, fade=.035)
    V = V + N * (h * ss((z - .140) / .014))[:, None]; V = rc.smooth(V, rc.edges_of(F), 4, .5, ss((.53 - z) / .04) * ss((z - .115) / .02)); return gathers(V, F, raxis, 1.045, .865, .0210, .7, 19, 30)


def red_pants_shape(V, UV, F, P):
    for k in ("cuff", "cuff_r"): V = rc.fair_edge(V, F, P[k][0], True, .018, 10)
    return V


def red_pants_parts(D, P, gu, gl):
    pin = D.pins; D.binding(P["waist"][0], True, .034, .0016, .0012, 0, step=.02)
    for k in ("cuff", "cuff_r"): D.binding(P[k][0], True, .0200, .0014, .0013, 0, step=.008); stitch(D, P, k, .0225, 1, .0007)
    for k in ("side", "side_r"): p, T, N, _ = D.frames(P[k][0], False, .009, 3); p, N = p[2:-2], N[2:-2]; D.cord(p, gm._sm(N), .0009, 1, lift=.15, seg=6)
    seam(D, pin.front([(.0005, z) for z in np.linspace(1.00, .825, 24)]), 1, .0009); seam(D, pin.back([(.0005, z) for z in np.linspace(1.00, .825, 24)]), 1, .0009)
    for s in (1, -1): slant_pocket(D, [(54, 1.000), (61, .972), (73, .932), (86, .895)], s, 1, 0, 1)
    drawstring(D, pin, [(-.012, 1.022), (-.013, .985), (-.0145, .950), (-.0145, .918)], .0019, 2, 3, ([0, .3, .7, 1], [.001, .001, .003, .005])); drawstring(D, pin, [(.021, 1.022), (.0225, .985), (.028, .940), (.033, .895)], .0019, 2, 3, ([0, .3, .7, 1], [.001, .001, .004, .007]))

# ---------------------------------------------------------------- trainers: rigid, built on the character's own last
def trainer_shoe(B, st):
    """moulded midsole and tread, stretched upper, padded collar, overlays. st: outline and heights read from the sheet"""
    from mathutils.geometry import convex_hull_2d
    m = g.measure(B); ce, d, Ln, Wd, _ = m["foot"]; ce, d = np.array(ce), np.array(d); l = np.array([-d[1], d[0]]); K = 48; t = np.arange(K) * 2 * math.pi / K; c, s = np.cos(t), np.sin(t); ce = ce + d * st.get("shift", 0)
    V = B.V; fm = (V[:, 0] > 0) & (B.wsum(["foot", "ball", "calf"]) > .5); an = B.section(np.array([0, 0, st["ankle_z"]]), np.array([0, 0, 1.]), fm)[:, :2]; ax, ay = (an - ce) @ d, (an - ce) @ l; hl = st["length"] / 2; inner = 1 if l[0] < 0 else -1
    base = np.stack([c * hl, np.sign(s) * np.abs(s) ** .86 * np.interp(c, [-1, -.75, -.25, .3, .62, .85, 1], st.get("plan", [.70, .74, .74, .98, .96, .80, .6])) * st["width"] / 2 + inner * .006 * np.clip(c, 0, 1) ** 2], 1); rad = np.linalg.norm(base, axis=1); U_ = base / rad[:, None]
    for _ in range(3): rad = (np.roll(rad, 1) + 2 * rad + np.roll(rad, -1)) / 4 + .0002
    outline = lambda e: U_ * (rad + e)[:, None]; P = lambda xy, z: np.column_stack([ce + np.outer(xy[:, 0], d) + np.outer(xy[:, 1], l), np.broadcast_to(z, len(xy))]); f = lambda k: np.interp(c, [-1, -.7, -.3, .1, .5, .8, 1], k)
    D = rc.Dense(np.zeros((1, 3)), np.zeros((1, 4), int), np.zeros((1, 4, 2)), [0]); D.S, D.F, D.UV, D.M, D.off = [], [], [], [], 0
    def loft(R, m_, cap0=False):
        R = np.stack(R, 1); D.anchor = []; n, k = R.shape[:2]; I = np.arange(n * k).reshape(n, k); J = np.roll(I, -1, 0); F = np.stack([I[:, :-1], J[:, :-1], J[:, 1:], I[:, 1:]], -1).reshape(-1, 4); per = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.vstack([R[:, k // 2], R[:1, k // 2]]), axis=0), axis=1))]; h = np.r_[0, np.cumsum(np.linalg.norm(np.diff(R, axis=1), axis=2).mean(0))]
        U = np.stack(np.broadcast_arrays(per[:, None], h[None]), -1); UV = np.stack([U[:-1, :-1], U[1:, :-1], U[1:, 1:], U[:-1, 1:]], 2).reshape(-1, 4, 2); V_ = R.reshape(-1, 3)
        if cap0: V_ = np.vstack([V_, R[:, 0].mean(0)]); q = len(V_) - 1; F = np.vstack([F, [(J[i, 0], I[i, 0], q, q) for i in range(n)]]); UV = np.vstack([UV, np.repeat(R[:, 0, :2].mean(0)[None, None], 4, 1).repeat(n, 0)])
        p = V_[F[: n * (k - 1)]]; o = (np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]) * (p.mean(1) - [*ce, .02])).sum()
        if o < 0: F, UV = F[:, ::-1], UV[:, ::-1]
        D.add(V_, F, UV, m_, V_); return R
    zb = -.004 + st["spring"] * np.clip((c - .45) / .55, 0, 1) ** 2 + .003 * np.clip((-c - .8) / .2, 0, 1) ** 2; zt = f(st["sole"])
    loft([np.column_stack([P(outline(-.010), 0)[:, :2] * q_ + ce * (1 - q_), zb * q_ ** 4 - .004 * (1 - q_ ** 4)]) for q_ in (.12, .4, .7, .86)] + [P(outline(-.010), zb + .0003), P(outline(-.002), zb), P(outline(.0010), zb + .002), P(outline(.0014), zb + .0055), P(outline(-.0005), zb + .0060)], 3, True)
    h = zt - zb - .006; loft([P(outline(e), zb + .006 + h * v) for v, e in st["mid"]], 2)
    ankx, anky = (ax.min() + ax.max()) / 2 + st.get("open_shift", 0), (ay.min() + ay.max()) / 2; rx, ry = np.ptp(ax) / 2 + .0045, np.ptp(ay) / 2 + .0045; top = np.stack([ankx + np.where(c > 0, c * (rx + st["throat"]), c * (rx + .003)), anky + s * ry], 1); q = (1 - c) / 2
    ztop = np.interp(q, [0, .10, .22, .34, .5, .72, .90, 1], st["collar"]); lo = outline(-.0025); R = []; z0 = zt - .005
    for _ in range(6): ztop = (np.roll(ztop, 1) + 2 * ztop + np.roll(ztop, -1)) / 4
    vf = [0, .10, .22, .40, .60, .80, 1]
    for v in np.linspace(0, 1, 17):
        w = np.where(c > 0, np.interp(v, vf, st["vamp_w"]), np.interp(v, [0, .25, .5, .75, 1], [0, .03, .12, .44, 1])); zz = z0 + (ztop - z0) * np.where(c > 0, np.interp(v, vf, st["vamp_z"]), np.interp(v, [0, .25, .5, .75, 1], [0, .25, .5, .77, 1])); R.append(P(lo * (1 - w[:, None]) + top * w[:, None], zz))
    A = np.stack(R, 1)
    for _ in range(5): B_ = A.copy(); B_[:, 1:-1] = A[:, 1:-1] * .5 + (np.roll(A, 1, 0) + np.roll(A, -1, 0))[:, 1:-1] * .125 + (A[:, :-2] + A[:, 2:]) * .125; A = B_
    A = loft(list(A.transpose(1, 0, 2)), 0); n, k = A.shape[:2]; I = np.arange(n * k).reshape(n, k); J = np.roll(I, -1, 0); F = np.stack([I[:, :-1], J[:, :-1], J[:, 1:], I[:, 1:]], -1).reshape(-1, 4); W = A.reshape(-1, 3)
    N = rc.vnormals(W, F if (np.cross(W[F[:, 2]] - W[F[:, 0]], W[F[:, 3]] - W[F[:, 1]]) * (W[F].mean(1) - [*ce, .02])).sum() > 0 else F[:, ::-1]).reshape(n, k, 3)
    e = A[:, -1]; T = np.roll(e, -1, 0) - np.roll(e, 1, 0); dn = A[:, -3] - e; dn /= np.linalg.norm(dn, axis=1, keepdims=True); nn = N[:, -2]
    D.sweep(np.stack([e + dn * a_ + nn * b_ for a_, b_ in [(.010, .0002), (.008, .0018), (.004, .0030), (0, .0026), (-.0022, .0002), (-.0016, -.0026), (.002, -.0040), (.018, -.0036), (.018, -.0018)]], 1), True, 0, e)      # padded collar
    if st.get("lining"): o_ = e.mean(0); o_[2] = 0; hz = e[:, 2].min() + .0005; loft([np.column_stack([(e * q_ + o_ * (1 - q_))[:, :2], (e[:, 2] - .0045) * w_ + hz * (1 - w_)]) for q_, w_ in ((1.0, 1), (.90, .8), (.78, .45), (.60, .15), (.35, 0), (.05, 0))][::-1], 0)      # soft lining round the ankle
    def line(pts, r=.0008, m_=0, lift=.1):
        pts = np.array(pts, float); u = np.linspace(0, len(pts) - 1, 26); a_ = np.interp(u, range(len(pts)), pts[:, 0]) / 360 * n; b_ = np.interp(u, range(len(pts)), pts[:, 1]) * (k - 1)
        for _ in range(40): a_[1:-1] = (a_[:-2] + 2 * a_[1:-1] + a_[2:]) / 4; b_[1:-1] = (b_[:-2] + 2 * b_[1:-1] + b_[2:]) / 4
        i, j = np.floor(a_).astype(int), np.clip(np.floor(b_).astype(int), 0, k - 2); fa, fb = (a_ - i)[:, None], (b_ - j)[:, None]; G = lambda X: (X[i % n, j] * (1 - fa) + X[(i + 1) % n, j] * fa) * (1 - fb) + (X[i % n, j + 1] * (1 - fa) + X[(i + 1) % n, j + 1] * fa) * fb; D.cord(G(A), G(N), r, m_, lift=lift, seg=5)
    st["upper"](D, A, N, line, np.array([*l, 0.]))
    if st.get("sock"):
        R = []; an_ = np.arange(28) * math.pi / 14
        for z in np.linspace(.096, st["sock"], 6):
            S = B.section(np.array([0, 0, z]), np.array([0, 0, 1.]), fm)[:, :2]; o = (S.min(0) + S.max(0)) / 2; u = np.stack([np.cos(an_), np.sin(an_)], 1); R.append(np.column_stack([o + u * (np.array([((S - o) @ q_).max() for q_ in u]) + float(np.interp(z, [.096, .110, .120], [-.006, -.001, .0025])))[:, None], np.full(28, z)]))
        loft(R, 6)
    V_, F_, UV_, M_ = np.vstack(D.S), np.vstack(D.F), np.vstack(D.UV), np.concatenate(D.M); q = len(V_); return np.vstack([V_, V_ * [-1, 1, 1]]), np.vstack([F_, F_[:, ::-1] + q]), np.vstack([UV_, UV_[:, ::-1]]), np.r_[M_, M_]


def overlay(D, A, N, lv):
    """helpers on the shoe upper: point at (angle deg, row 0..1), angle for a sideways offset, raised panel with a turned edge"""
    n, k = A.shape[:2]; un = lambda x: x / np.linalg.norm(x); pt = lambda a, b: (gm._bil(A, a / 360 * n, min(b, 1) * (k - 1)), un(gm._bil(N, a / 360 * n, min(b, 1) * (k - 1))))
    def lat(b, off):
        if abs(off) < 1e-6: return 0.
        g_ = np.linspace(0, 100, 60) * (1 if (pt(20, b)[0] - pt(0, b)[0]) @ lv > 0 else -1) * np.sign(off); d = np.array([abs((pt(a, b)[0] - pt(0, b)[0]) @ lv) for a in g_]); return float(np.interp(abs(off), np.maximum.accumulate(d) + np.arange(60) * 1e-7, g_))
    def sheet(fn, nu, nv, m, lift):
        G = np.zeros((nv, nu, 3)); B_ = G.copy()
        for j in range(nv):
            for i in range(nu): p, q = pt(*fn(i / (nu - 1), j / (nv - 1))); e = min(i, nu - 1 - i, j, nv - 1 - j); G[j, i] = p + q * (lift if e >= 1 else -.0006); B_[j, i] = p
        for j in range(nv):
            for i in range(nu):
                if min(i, nu - 1 - i, j, nv - 1 - j) == 0: ii, jj = min(max(i, 1), nu - 2), min(max(j, 1), nv - 2); G[j, i] = B_[j, i] * .18 + B_[jj, ii] * .82 + (G[j, i] - B_[j, i])
        I = np.arange(nu * nv).reshape(nv, nu); F = np.stack([I[:-1, :-1], I[:-1, 1:], I[1:, 1:], I[1:, :-1]], -1).reshape(-1, 4); V = G.reshape(-1, 3); q = V[F]
        if (np.cross(q[:, 2] - q[:, 0], q[:, 3] - q[:, 1]) @ pt(*fn(.5, .5))[1]).sum() < 0: F = F[:, ::-1]
        U = np.stack(np.meshgrid(np.arange(nu) * .004, np.arange(nv) * .004), -1).reshape(-1, 2); D.add(V, F, U[F], m, B_.reshape(-1, 3))
    return pt, lat, sheet


def red_upper(D, A, N, line, lv):
    """slip-on: moulded vamp, raised throat strip between two dark slits, heel counter"""
    pt, lat, sheet = overlay(D, A, N, lv); sheet(lambda u, v: (-92 + 184 * u, .012 + (.03 + .40 * math.sin(math.pi * u) ** .75) * v), 30, 8, 1, .0015); sheet(lambda u, v: (112 + 136 * u, .012 + (.05 + .75 * math.sin(math.pi * u) ** .7) * v), 24, 9, 1, .0014)
    sheet(lambda u, v: (lat(.47 + .53 * v, (2 * u - 1) * (.0115 + .004 * v)), .47 + .53 * v), 9, 16, 0, .0026)
    for sg in (1, -1):
        w = lambda b: lat(b, sg * (.0125 + .004 * (b - .47) / .53)); line([(w(b), b) for b in np.linspace(.46, .985, 9)], .0015, 3, .15)
        line([(sg * 40, .50), (sg * 62, .58), (sg * 84, .54), (sg * 104, .64), (sg * 118, .86)], .0009, 3)
    T0 = [pt(lat(1, x), 1.0) for x in np.linspace(-.015, .015, 9)]; c0 = np.array([q[0] for q in T0]); nn = np.array([q[1] for q in T0]); up = np.array([0, 0, 1.]); dome = (1 - np.linspace(-1, 1, 9) ** 2)[:, None]
    D.sweep(np.stack([c0 + up * (h + (.004 * dome if h > .003 else 0)) + nn * (o - .003) for h, o in ((-.012, .004), (0, .005), (.003, .0042), (.007, .0024), (.008, -.0002), (.006, -.0028), (0, -.0036), (-.012, -.0036))], 1), False, 0, c0)


MIDSOLE = [(0, 0), (.06, .0024), (.25, .0042), (.50, .0036), (.70, .0030), (.76, .0012), (.80, .0012), (.86, .0026), (.95, .0018), (1.0, -.0004), (.99, -.004), (.9, -.007)]
SLIM = [(v, e * .6 if e > 0 else e) for v, e in MIDSOLE]
PLAN = [.66, .72, .72, .95, .87, .66, .44]
RED_SHOE = dict(plan=PLAN, length=.310, width=.107, shift=-.002, ankle_z=.085, spring=.011, sole=[.037, .035, .030, .025, .022, .021, .027], mid=SLIM, throat=.012, collar=[.121, .118, .105, .094, .088, .090, .096, .099], vamp_w=[0, .02, .07, .20, .44, .74, 1], vamp_z=[0, .13, .26, .40, .55, .76, 1], sock=.170, upper=red_upper)


# ================================================================ Trainer_188: black crew-neck training tee, charcoal shorts, laced black runners
MAT.update({"t1_tee": (L(40, 40, 41), "jersey", .28, .78, .22, .10), "t1_seam": (L(24, 24, 25), None, 0, .7, .2, 0), "t1_rib": (L(36, 36, 37), "rib", .5, .8, .2, .08),
            "t1_short": (L(66, 66, 67), "twill", .30, .72, .25, .08), "t1_trim": (L(44, 44, 45), None, 0, .75, .2, 0), "t1_band": (L(60, 60, 61), "rib", .4, .75, .2, .05),
            "t1_upper": (L(42, 42, 43), "twill", .8, .72, .22, .05), "t1_over": (L(33, 33, 34), "leather", .35, .62, .28, 0), "t1_sole": (L(56, 56, 57), "leather", .3, .65, .25, 0), "t1_tread": (L(27, 27, 28), "leather", .4, .75, .2, 0), "t1_lace": (L(30, 30, 31), "rib", .5, .75, .2, 0), "t1_eye": (L(20, 20, 21), None, 0, .4, .4, 0)})
TCY = [[.88, -.099], [.94, -.0985], [1.00, -.107], [1.06, -.114], [1.12, -.1155], [1.18, -.1125], [1.24, -.105], [1.30, -.099], [1.40, -.070]]
taxis = lambda z: np.interp(z, [a for a, _ in TCY], [b for _, b in TCY])
TS = tab([(.895, .1945, -.2320, .0355), (.94, .1850, -.2290, .0350), (.97, .1755, -.2275, .0250), (1.00, .1660, -.2265, .0140), (1.03, .1595, -.2270, .0065), (1.06, .1555, -.2280, .0015), (1.09, .1515, -.2295, -.0005), (1.12, .1500, -.2310, .0005), (1.15, .1515, -.2325, .0035), (1.18, .1555, -.2335, .0085), (1.21, .1590, -.2340, .0165), (1.27, .1630, -.2330, .0290), (1.32, .1680, -.2320, .0380)])


def tee_cage(B):
    FORM[0] = B
    C = g.torso(B, dict(hull_z=(.86, 1.505), hull_x=.205, zs=1.22, d=.006, za=1.262, py=-.090, py_out=-.070, cols=2, under=2, cy=TCY, sag=0,
        phi=[(0, 0, .140), (22, 0, .146), (42, 0, .155), (58, 0, .164), (74, 0, .168), (79, .027, .170), (84.5, .044, .171), (90, .053, .172), (97, .050, .171), (104, .032, .169), (110, 0, .166), (128, 0, .160), (152, 0, .149), (180, 0, .140)],
        rows=[1.200, 1.140, 1.080, 1.020, .960, .899], flare=[[.8, 0, 0, 0], [1.5, 0, 0, 0]]))
    fit_rows(C, len(C.V), taxis, TS, 1.30)
    g.sleeve(C, B, [(.085, .052, .0035), (.150, .052, .0035), (.222, .052, .0045)])
    C.mirror(); C.orient(B); C.relax(B.bvh, .005, smooth=1); return C


# soft drags of the sheet: from the sides down towards the middle, more of them low on the back
TEE_FOLDS = [([(-104, 1.075), (-62, 1.040), (-30, 1.012), (-4, 1.000)], .0150, .0042), ([(104, 1.050), (70, 1.010), (38, .984), (10, .976)], .0150, .0050), ([(-100, 1.000), (-66, .968), (-34, .952)], .0140, .0040), ([(98, .985), (70, .952), (44, .940)], .0130, .0034),
             ([(92, 1.105), (120, 1.066), (150, 1.034), (182, 1.022)], .0150, .0050), ([(-90, 1.080), (-120, 1.036), (-148, 1.000), (-172, .990)], .0150, .0048), ([(100, 1.020), (130, .984), (160, .962)], .0140, .0044), ([(-104, 1.010), (-134, .972), (-160, .952)], .0140, .0036),
             ([(78, 1.215), (58, 1.246), (40, 1.262)], .0130, .0030), ([(-80, 1.200), (-60, 1.236), (-44, 1.258)], .0130, .0032), ([(104, 1.220), (128, 1.262), (146, 1.290)], .0130, .0034), ([(-102, 1.228), (-126, 1.254), (-150, 1.272)], .0130, .0030)]


def snug(V, F, arm, B, gap=.0055, most=.013):
    """the sleeve head lies on the shoulder instead of standing off it; the armpit side stays free"""
    from mathutils import Vector
    E = rc.edges_of(F)
    for _ in range(3):
        N = rc.vnormals(V, F); out = ss((N[:, 0] * np.sign(V[:, 0]) + .15) / .5) * arm; q = np.zeros(len(V))
        for i in np.flatnonzero(out > .02): p, n, _, d = B.bvh.find_nearest(Vector(V[i]), .06); q[i] = 0 if p is None else np.clip((Vector(V[i]) - p).dot(n) - gap, 0, most)
        V = V - N * (rc.smooth((q * out)[:, None], E, 30)[:, 0] * .6)[:, None]
    return V


def tee_drape(V, F, R, ma, B, form):
    BVH[0] = B.bvh; ARM[0] = R[:, 1].copy(); tr = 1 - R[:, 1]; V = hang(V, F, B.bvh, .0040, 130, ss((V[:, 2] - .93) / .06) * ss((1.43 - V[:, 2]) / .06) * ss((.160 - np.abs(V[:, 0])) / .035))
    N = rc.vnormals(V, F); z = V[:, 2]; th, r = polar(V, 0, taxis(z)); h = noise(V, F, 14) * .0022 * tr + tr * 1.55 * (1 - .5 * np.exp(-((np.abs(th) - 92) / 22) ** 2)) * folds(th, z, .160, TEE_FOLDS); V = V + N * (h * ss((z - .915) / .025))[:, None]
    s = gm.arm_param(V, ma); ta, rr = gm.arm_angle(V, ma); A = np.array(ma["arm"]); X = gm.creases(V, F, s, ta, rr, np.linalg.norm(A[1] - A[0]) + np.linalg.norm(A[2] - A[1]), [(.120, -118, .026, .0130, .0034, 46, 0), (.150, 126, -.024, .0135, .0032, 46, 0)])
    k = (R[:, 1] * ss((.205 - s) / .015))[:, None]; return V * (1 - k) + X * k


NECK = [(0, 1.4570), (30, 1.4600), (55, 1.4730), (80, 1.4960), (105, 1.5130), (130, 1.5210), (155, 1.5230), (180, 1.5230)]      # angle from the front, height of the neckline


def neck_ring(V, F, path, gap=.0036, reach=.105):
    """crew neckline seated where the neck starts: a round level curve just clear of the skin; the cloth beside it follows"""
    from mathutils import Vector
    E = rc.edges_of(F); B = BVH[0]; p = V[path].copy(); n = len(p); t = np.linspace(0, 2 * np.pi, 361)[:-1]; a = np.degrees(t); z = np.interp(np.abs((a + 180) % 360 - 180), *np.array(NECK).T)
    for _ in range(250): z = (np.roll(z, 1) + 2 * z + np.roll(z, -1)) / 4
    u = np.stack([np.sin(t), -np.cos(t), 0 * t], 1); c = np.stack([0 * z, np.full(360, -.078), z], 1); R = np.array([(lambda h: h[3] if h[0] is not None else .07)(B.ray_cast(Vector(c[i]), Vector(u[i]), .16)) for i in range(360)]); r0 = R + gap; R = r0.copy()
    for _ in range(500): R = np.maximum((np.roll(R, 1) + 2 * R + np.roll(R, -1)) / 4, r0)          # tight round band over the facets
    for _ in range(80): R = (np.roll(R, 1) + 2 * R + np.roll(R, -1)) / 4
    C = c + u * np.maximum(R, r0 - .0012)[:, None]; L = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.vstack([C, C[:1]]), axis=0), axis=1))]; g_ = np.vstack([C, C[:1]])
    s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.vstack([p, p[:1]]), axis=0), axis=1))]; th = np.arctan2(p[:, 0], -(p[:, 1] - p[:, 1].mean())); i0 = int(np.abs(th).argmin()); sg = 1 if np.sin(th[(i0 + 3) % n] - th[i0]) > 0 else -1; q = ((s[:n] - s[i0]) * sg / s[-1]) % 1 * L[-1]; q = np.stack([np.interp(q, L, g_[:, k]) for k in range(3)], 1)
    mv = q - p; print("NECK moved mm max %.1f mean %.1f, stands off skin mm max %.1f, length %.0f -> %.0f" % (np.linalg.norm(mv, axis=1).max() * 1000, np.linalg.norm(mv, axis=1).mean() * 1000, (R - r0 + gap).max() * 1000, s[-1] * 1000, L[-1] * 1000))
    D_ = np.linalg.norm(V[:, None] - p[None], axis=2); d = D_.min(1); near = np.argsort(D_, 1)[:, :10]; w = 1 / np.maximum(np.take_along_axis(D_, near, 1), 1e-4) ** 2; w /= w.sum(1, keepdims=True); V = V + (mv[near] * w[..., None]).sum(1) * ss(1 - d / reach)[:, None]; V[path] = q
    m = ss((.060 - d) / .035); m[path] = 0; band = ss((.036 - d) / .014); band[path] = 0; I = np.flatnonzero(band > .02)
    for k in range(20):
        V = rc.smooth(V, E, 8, .5, m * .9); mv = np.zeros((len(V), 1)); nn_ = np.zeros_like(V)
        for i in I:
            a_, nn, _, dd = B.find_nearest(Vector(V[i]), .05)
            if a_ is None: continue
            x = .0036 * band[i] - (Vector(V[i]) - a_).dot(nn); nn_[i] = nn
            if x > 0: mv[i] = min(x, .008)
        V = V + nn_ * mv
    return V


def tee_shape(V, UV, F, P):
    A_ = [np.array(FORM[0].bone(b)) for b in ('upperarm_l', 'lowerarm_l')]; u_ = (A_[1] - A_[0]) / np.linalg.norm(A_[1] - A_[0]); s_ = (V * np.where(V[:, :1] < 0, [[-1, 1, 1]], [[1, 1, 1]]) - A_[0]) @ u_; o_ = ss((rc.vnormals(V, F)[:, 0] * np.sign(V[:, 0]) + .35) / .55) * ARM[0]; e_ = ss((s_ - .095) / .050); V = close_fit(V, F, P, FORM[0], .0045 + o_ * (-.0110 * np.exp(-((s_ - .045) / .052) ** 2) + .0045 * e_), 1.360, 1.425)
    E_ = rc.edges_of(F); q_ = ss((np.abs(V[:, 0]) - .105) / .03) * ss((V[:, 2] - 1.180) / .04) * ss((1.330 - V[:, 2]) / .03) * (1 - ARM[0]); V = rc.smooth(V, E_, 40, .5, q_ * .9)
    V = neck_ring(V, F, P["neck"][0])
    for k in ("cuff", "cuff_r"): V = rc.fair_edge(V, F, P[k][0], True, .018, 10)
    V = cuff_clear(V, F, P, .0045); return rc.fair_edge(V, F, P["hem"][0], True, .040, 12)


def tee_parts(D, P, gu, gl):
    pin = D.pins
    D.binding(P["neck"][0], True, .0180, .0020, .0014, 2, step=.006, sm=1); stitch(D, P, "neck", .0215, 1, .0006, .007)
    D.binding(P["hem"][0], True, .0200, .0012, .0011, 0, step=.010); stitch(D, P, "hem", .0225, 1, .0008)
    for k in ("cuff", "cuff_r"): D.binding(P[k][0], True, .0170, .0013, .0011, 0, step=.008); stitch(D, P, k, .0195, 1, .0008)
    for s in (1, -1):
        a_, b_ = (f_(rc.curve([(s * x, z) for x, z in c_], .004, 10))[0] for f_, c_ in ((pin.front, ((.167, 1.435), (.165, 1.400), (.159, 1.350), (.154, 1.310), (.153, 1.288))), (pin.back, ((.169, 1.435), (.169, 1.400), (.164, 1.350), (.159, 1.310), (.157, 1.288)))))
        t_ = np.linspace(0, 1, 34)[1:-1, None]; m_ = a_[0] * (1 - t_) + b_[0] * t_ + np.sin(t_ * np.pi) * [0, 0, .045]; q_ = np.vstack([a_[::-1], m_, b_]); q_, n_ = pin.snap(q_); seam(D, pin.fair(q_, n_, 8), 1, .0011)


# shorts: height, half width, front y, back y (hips); width, front y, back y, centre x (legs)
TH = tab([(.86, .2030, -.2170, .0290), (.89, .1890, -.2200, .0310), (.92, .1700, -.2140, .0320), (.955, .1480, -.2060, .0270), (1.0, .1290, -.2010, .0040)])
TL = tab([(0.78, 0.224, -0.2100, 0.0230, 0.1000), (0.74, 0.224, -0.2030, 0.0215, 0.1017), (0.70, 0.216, -0.1980, 0.0200, 0.1090), (0.67, 0.207, -0.1930, 0.0190, 0.1158), (0.64, 0.200, -0.1890, 0.0180, 0.1220), (0.60, 0.192, -0.1850, 0.0180, 0.1300)])


def shorts_cage(B):
    m = (B.wsum(["thigh", "calf", "foot"]) > .3) & (B.V[:, 0] > 0); rows, dx, dy = [], [], []
    for z in (.752, .715, .678, .642, .612):
        S = B.section(np.array([0, 0, z]), np.array([0, 0, 1.]), m); w, f, b, cx = (float(q) for q in TL(z)); rows.append((z, w / 2, (b - f) / 2, .007)); dy.append([z, (f + b) / 2 - (S[:, 1].min() + S[:, 1].max()) / 2]); dx.append([z, cx - (S[:, 0].min() + S[:, 0].max()) / 2])
    C = g.pants(B, dict(hull_z=(.80, 1.04), d=.005, half=6, crotch_pts=2, cy=TCY, hip_rows=[1.000, .955, .915, .870, .828], crotch_z=.768, leg_dx=dx[::-1], leg_dy=dy[::-1], leg_rows=rows))
    fit_rows(C, 5 * 7, taxis, TH, 1.2, 2.2); C.mirror(); C.orient(B); C.relax(B.bvh, .005, smooth=1); return C


SHORT_FOLDS = [(1, [(-60, .800), (-25, .778), (12, .748), (40, .722)], .0170, .0050), (-1, [(-62, .790), (-28, .772), (6, .752)], .0170, .0046), (1, [(-40, .706), (0, .692), (36, .670)], .0170, .0030), (-1, [(30, .700), (62, .676), (92, .664)], .0170, .0034),
               (1, [(262, .806), (226, .780), (186, .752), (150, .738)], .0170, .0052), (-1, [(262, .796), (230, .776), (196, .744)], .0170, .0052), (1, [(196, .690), (160, .672), (128, .666)], .0170, .0030), (-1, [(236, .712), (204, .686), (170, .668)], .0170, .0034)]


def shorts_drape(V, F, R, ma, B, form):
    V = even(V, F, 60, ss((V[:, 2] - .64) / .04) * ss((.98 - V[:, 2]) / .04)); N = rc.vnormals(V, F); z = V[:, 2]; th = leg_polar(V, ma)
    h = noise(V, F, 21) * .0025 * ss((.93 - z) / .06) + (z < .86) * 1.35 * folds(th, z, .098, SHORT_FOLDS, V, fade=.040); return gathers(V + N * (h * ss((z - .625) / .025))[:, None], F, taxis, .990, .830, .0085, 1.9, 13)


def shorts_shape(V, UV, F, P):
    x, z = np.abs(V[:, 0]), V[:, 2]; zc = float(z[x < .004].min()) if (x < .004).any() else .768; zb = float(V[P["cuff"][0], 2].mean()); lv = np.linspace(zb, zc, 24); xi = np.array([np.percentile(x[np.abs(z - q) < .010], 1) for q in lv])
    for _ in range(3): xi = (np.r_[xi[:1], xi[:-1]] + 2 * xi + np.r_[xi[1:], xi[-1:]]) / 4
    e_ = np.interp(z, lv, xi); tg = .0015 + .036 * np.clip((zc - z) / (zc - zb), 0, 1); w_ = ss(1 - (x - e_) / .075) * (z < zc) * ss((zc - z) / .006); V = V + np.stack([np.sign(V[:, 0]) * np.minimum(tg - e_, .004) * w_, 0 * z, 0 * z], 1); print("CROTCH", round(zc, 3), round(zb, 3), np.round(xi[::4], 3)); V = rc.smooth(V, rc.edges_of(F), 6, .5, w_ * ss((zc - z) / .02) * ss((z - zb) / .02) * .8)
    for k in ("cuff", "cuff_r"): V = rc.fair_edge(V, F, P[k][0], True, .026, 12)
    return V


def shorts_parts(D, P, gu, gl):
    pin = D.pins; D.binding(P["waist"][0], True, .036, .0018, .0012, 2, step=.012)
    for k in ("cuff", "cuff_r"): D.binding(P[k][0], True, .0220, .0014, .0013, 0, step=.010); stitch(D, P, k, .0245, 1, .0009); stitch(D, P, k, .0280, 1, .0006)
    for k in ("side", "side_r"): p, T, N, _ = D.frames(P[k][0], False, .009, 3); p, N = p[2:-2], N[2:-2]; D.cord(p, gm._sm(N), .0012, 1, lift=.15, seg=6)
    seam(D, pin.front([(.0005, z) for z in np.linspace(.965, .800, 24)]), 1, .0011); seam(D, pin.back([(.0005, z) for z in np.linspace(.965, .800, 24)]), 1, .0011)


RUNNER = dict(plan=[.66, .72, .72, .95, .90, .73, .53], lining=1, length=.300, width=.113, shift=-.002, ankle_z=.100, open_shift=-.004, spring=.010, sole=[.033, .031, .026, .022, .020, .019, .025], mid=SLIM, throat=.020, collar=[.126, .121, .107, .096, .091, .093, .098, .101], vamp_w=[0, .02, .07, .20, .44, .74, 1], vamp_z=[0, .13, .26, .40, .55, .76, 1], upper=gm._trek)


# ================================================================ garment list
TORSO = gm.TORSO
RED = {
    "red_compression": dict(form="extra_red", part="Shirt", round=1, handover=dict(top=(-.090, .030), mid=(-.036, .040), clav=.85, follow=1.0), raised=dict(reach=(.060, .090), scale_free=True), hide_points=[(0.1563, -0.0722, 1.3175), (0.1177, -0.0588, 1.3701), (0.1155, -0.0587, 1.3409)], covers="Pants", cover_margin=.030, cage=red_shirt_cage, levels=3, sim=3, keep=4, sharp="front", drape=red_shirt_drape, shape=red_shirt_shape, parts=red_shirt_parts, mats=["rd_comp", "rd_seam", "rd_band"], after=.0012, clear=.0032, layers=["Pants"], weights=dict(allow=TORSO + ["upperarm", "lowerarm", "thigh"], smooth=6, scale={"thigh": .2})),
    "red_sweatpants": dict(form="extra_red", part="Pants", hide_legs=1.07, hem_foot=(.45, .175, .118), hem_all=1, cage=red_pants_cage, levels=3, sim=3, keep=12, drape=red_pants_drape, shape=red_pants_shape, parts=red_pants_parts, mats=["rd_sweat", "rd_trim", "rd_cord", "rd_tip"], clear=.003, weights=dict(allow=["pelvis", "spine_01", "thigh", "calf"], smooth=1)),
    "red_shoes": dict(form="extra_red", part="Shoes", rigid=lambda B: trainer_shoe(B, RED_SHOE), skin_mat=6, sock_top=.150, soft=[], mats=["rd_upper", "rd_over", "rd_sole", "rd_tread", "rd_cord", "rd_tip", "rd_sock"], weights=dict(allow=["foot", "ball"]))}
T188 = {
    "t188_tee": dict(form="trainer_188", part="Shirt", round=2, handover=dict(top=(-.090, .030), mid=(-.036, .040), clav=.85, follow=1.0), neck_follow=(.012, .050, .75), raised=dict(reach=(.080, .125), cuff=.0038, most=.060, soft=.8, scale_free=True), tuck_points=[(0, -.0020, 1.4590, .6)], covers="Shorts", cover_margin=.030, cage=tee_cage, levels=3, sim=3, keep=4, drape=tee_drape, shape=tee_shape, parts=tee_parts, mats=["t1_tee", "t1_seam", "t1_rib"], after=.0025, clear=.004, layers=["Shorts"], weights=dict(allow=TORSO + ["upperarm", "lowerarm", "thigh"], smooth=6, scale={"thigh": .35})),
    "t188_shorts": dict(form="trainer_188", part="Shorts", cage=shorts_cage, levels=3, sim=3, keep=12, drape=shorts_drape, shape=shorts_shape, parts=shorts_parts, mats=["t1_short", "t1_trim", "t1_band"], clear=.004, weights=dict(allow=["pelvis", "spine_01", "thigh", "calf"], smooth=4)),
    "t188_shoes": dict(form="trainer_188", part="Shoes", rigid=lambda B: trainer_shoe(B, RUNNER), sock_top=.083, ankle={160: 11, 161: 13, 163: 40, 167: 9, 172: 40, 173: 14, 181: 40, 182: 10, 188: 40}, flex=(.040, .108, .75), soft=[], mats=["t1_upper", "t1_over", "t1_sole", "t1_tread", "t1_lace", "t1_eye"], weights=dict(allow=["foot", "ball"]))}
GARMENTS = {**BASE, **RED, **T188}
