"""Garment patterns (metres, common-body rest pose): sewn cage -> simulated drape -> modelled parts, plus PBR fabrics."""
import bpy, os, math
import numpy as np, garment_kit as g, realcloth as rc
TEX = os.path.join(g.REPO, "work/wardrobe_tex")      # tiles made by textures.py; the .blend files carry packed copies
SIZE = dict(jersey=.06, rib=.06, twill=.05, fleece=.10, leather=.08, leopard=.215, floral=.40)
L = lambda *c: tuple(((x / 255) / 12.92 if x / 255 <= .04045 else ((x / 255 + .055) / 1.055) ** 2.4) for x in c) + (1,)
# name: (colour or print, fabric detail, normal strength, sheen)
MATS = {"burgundy": (L(104, 36, 54), "jersey", 1.0, .06), "burgundy_rib": (L(94, 32, 48), "jersey", .7, .05), "leopard": ("leopard", "fleece", 1.0, .08), "vest_trim": (L(98, 56, 65), "twill", .9, .05), "vest_red": (L(138, 38, 48), "twill", .7, .05),
        "button": (L(96, 14, 34), None, 0, 0), "vest_pipe": (L(62, 26, 34), "twill", .7, .03), "floral": ("floral", "twill", .9, .04), "pants_trim": (L(44, 38, 36), "twill", .9, .04), "shoe_upper": (L(66, 52, 49), "leather", .6, .03), "shoe_gore": (L(48, 40, 39), "rib", .8, 0), "shoe_sole": (L(62, 63, 64), "leather", .35, 0), "shoe_tread": (L(30, 30, 31), "leather", .5, 0)}
def material(n):
    nm = "WD_" + n; m = bpy.data.materials.get(nm)
    if m: return m
    m = bpy.data.materials.new(nm); nt = m.node_tree; b = next(x for x in nt.nodes if x.type == "BSDF_PRINCIPLED"); col, det, st, sheen = MATS[n]; b.inputs["Roughness"].default_value = .16 if n == "button" else .85; b.inputs["Specular IOR Level"].default_value = .5 if n == "button" else .08; b.inputs["Sheen Weight"].default_value = sheen * .3; b.inputs["Sheen Roughness"].default_value = .5
    uv = nt.nodes.new("ShaderNodeUVMap"); uv.uv_map = "UVMap"
    def img(f, size, data):
        t = nt.nodes.new("ShaderNodeTexImage"); t.image = bpy.data.images.load(os.path.join(TEX, f), check_existing=True); mp = nt.nodes.new("ShaderNodeMapping"); mp.inputs["Scale"].default_value = (1 / size,) * 3
        if data: t.image.colorspace_settings.name = "Non-Color"
        nt.links.new(uv.outputs[0], mp.inputs[0]); nt.links.new(mp.outputs[0], t.inputs[0]); return t
    if isinstance(col, str): t = img(col + ".png", SIZE[col], False); nt.links.new(t.outputs[0], b.inputs["Base Color"]); nt.nodes.active = t
    else: b.inputs["Base Color"].default_value = col; m.diffuse_color = col
    if det:
        t = img(det + "_n.png", SIZE[det], True); nm_ = nt.nodes.new("ShaderNodeNormalMap"); nm_.uv_map = "UVMap"; nm_.inputs["Strength"].default_value = st; nt.links.new(t.outputs[0], nm_.inputs["Color"]); nt.links.new(nm_.outputs[0], b.inputs["Normal"]); nt.links.new(img(det + "_r.png", SIZE[det], True).outputs[0], b.inputs["Roughness"])
    return m

CY = [[.70, -.085], [.85, -.095], [1.0, -.135], [1.10, -.155]]
# ---------------------------------------------------------------- cages
def shirt_cage(B):
    C = g.torso(B, dict(hull_z=(.80, 1.275), hull_x=.15, zs=1, d=.006, za=1.10, py=-.185, py_out=-.145, cols=3, under=3, cy=CY, sag=.010,
        phi=[(0, 0, .108), (22, 0, .110), (40, 0, .118), (55, 0, .125), (68, 0, .129), (72, .034, .131), (79, .052, .132), (90, .062, .134), (103, .056, .133), (113, 0, .130), (126, 0, .124), (140, 0, .116), (160, 0, .110), (180, 0, .108)],
        rows=[1.04, .97, .90, .84], flare=[[.8, .008, .008, .008], [.92, .004, .004, .004], [1.0, 0, 0, 0]]))
    g.sleeve(C, B, [(.16, .046, .008), (.24, .048, .012), (.32, .049, .014), (.40, .046, .011), (.49, .044, .010), (.58, .042, .009), (.68, .0395, .008), (.78, .0375, .008), (.86, .0365, .008), (.90, .0355, .006), (.912, .0345, .005)])
    C.mirror(); C.orient(B); C.relax(B.bvh, .005, smooth=1); C.clear_overlap([(B.V, B.T)]); return C
def vest_cage(B):
    C = g.torso(B, dict(hull_z=(.80, 1.275), hull_x=.15, zs=1, d=.020, za=1.06, py=-.185, py_out=-.145, cols=4, under=3, cy=CY, sag=.022,
        phi=[(0, 0, .143), (22, 0, .139), (42, .024, .139), (60, .043, .143), (76, .058, .146), (90, .066, .146), (100, .058, .146), (107, .036, .146), (109, 0, .146), (120, 0, .146), (136, 0, .142), (158, 0, .143), (180, 0, .146)],
        rows=[1.0, .94, .88, .82, .76], flare=[[.76, .058, .040, .010], [.85, .030, .021, .006], [.95, 0, .006, 0], [1.06, 0, 0, 0]]))
    C.mirror(); C.orient(B); C.relax(B.bvh, .015, smooth=1); return C
def pants_cage(B):
    C = g.pants(B, dict(hull_z=(.70, .96), d=.006, half=8, crotch_pts=3, cy=CY, hip_rows=[.93, .89, .845, .80, .755], crotch_z=.705, leg_dx=[[0, 0], [1, 0]], leg_dy=[[.12, 0], [.4, -.002], [.6, -.008], [.7, -.006]],
        leg_rows=[(.665, .081, .094, .009), (.58, .075, .094, .010), (.50, .070, .087, .011), (.43, .067, .080, .012), (.36, .066, .075, .014), (.28, .061, .069, .013), (.20, .056, .063, .012), (.125, .050, .058, .010)]))
    C.mirror(); C.orient(B); C.relax(B.bvh, .008, smooth=1, clear_fn=lambda p: .004 if p[2] > .79 else .008); C.clear_overlap([(B.V, B.T)]); return C

# ---------------------------------------------------------------- drape (master only, applied)
def arm_param(P, ma):
    A = np.array(ma["arm"]); p = P * np.where(P[:, :1] < 0, [[-1, 1, 1]], [[1, 1, 1]]); l1, l2 = np.linalg.norm(A[1] - A[0]), np.linalg.norm(A[2] - A[1]); d1, d2 = (p - A[0]) @ (A[1] - A[0]) / l1, (p - A[1]) @ (A[2] - A[1]) / l2; return np.where(d1 < l1, d1, l1 + d2) / (l1 + l2)
def seed(F, V, amp, sd, it): E = rc.edges_of(F); n = rc.smooth(np.random.default_rng(sd).normal(size=(len(V), 1)), E, it)[:, 0]; return V + rc.vnormals(V, F) * (n / np.abs(n).max() * amp)[:, None]
def shirt_drape(V, F, R, ma, B, form):
    """sleeve cut 3 % long and pushed up from the cuff"""
    q = {k: 1.0 for k in g.SIZES}; q["sleeve_len"] = 1.03; q["sleeve_girth"] = 1.0; s = arm_param(V, ma); a = R[:, 1]; pin = np.maximum(np.where(a < .5, 1, np.clip(1 - (s - .10) / .10, 0, 1)), np.clip((s - .875) / .02, 0, 1) * a)
    return rc.simulate(V, seed(F, rc.map_points(V, R, ma, ma, q), .002, 3, 12), F, pin, [form], frames=60, tension=15, bending=2.5, mass=.12, thick=.002, dist=.002, gravity=.1)
def arm_angle(P, ma):
    """0 = outer/top line of the sleeve, + towards the back, radians; and distance from the arm axis"""
    A = np.array(ma["arm"]); p = P * np.where(P[:, :1] < 0, [[-1, 1, 1]], [[1, 1, 1]]); first = (p - A[0]) @ (A[1] - A[0]) < ((A[1] - A[0]) ** 2).sum(); th = np.zeros(len(P)); rr = np.zeros(len(P))
    for k in (0, 1): m = first if k == 0 else ~first; x = (A[k + 1] - A[k]) / np.linalg.norm(A[k + 1] - A[k]); u = np.array([.8, 0, .6]); u -= x * (u @ x); u /= np.linalg.norm(u); w = np.cross(x, u); w *= np.sign(w[1]); r = p[m] - A[k]; a, b = r @ u, r @ w; th[m] = np.arctan2(b, a); rr[m] = np.hypot(a, b)
    return th, rr
def creases(V, F, s, th, rr, L, folds):
    """tailored folds. fold: (position along limb 0..1, angle deg, slant m per rad, width m, height m, reach deg, side 0 both/1/-1)"""
    N = rc.vnormals(V, F); h = np.zeros(len(V))
    for s0, a0, sl, w, amp, ext, sd in folds:
        da = (th - math.radians(a0) + math.pi) % (2 * math.pi) - math.pi; u = (s - s0) * L - sl * da - .006 * np.sin(da * 2.3 + s0 * 40); env = np.exp(-(da / math.radians(ext)) ** 2) * (1 if sd == 0 else (V[:, 0] * sd > 0)); h += amp * env * (np.exp(-(u / w) ** 2) - .75 * np.exp(-((u - 1.5 * w) / (.62 * w)) ** 2))
    return V + N * h[:, None]
# a few pulled creases, front/inner side of the elbow (angle -90 = front, 180 = under the arm) and two above the cuff
SLEEVE_FOLDS = [(.43, -110, .034, .0125, .0056, 55, 0), (.49, -120, .030, .0120, .0076, 60, 0), (.55, -110, .024, .0115, .0056, 52, 0), (.80, -95, .022, .0100, .0044, 62, 0), (.855, -80, -.016, .0085, .0046, 65, 0)]
def pants_drape(V, F, R, ma, B, form):
    """legs cut 1.5 % long, hung from the hip and resting on the ankle hem"""
    q = {k: 1.0 for k in g.SIZES}; q["leg_len"] = 1.015; z = V[:, 2]; pin = np.maximum(np.clip((z - .76) / .04, 0, 1), np.clip((.150 - z) / .012, 0, 1))
    return rc.simulate(V, seed(F, rc.map_points(V, R, ma, ma, q), .002, 3, 12), F, pin, [form], frames=60, tension=15, bending=2, mass=.12, thick=.002, dist=.002, gravity=.1)
def vest_drape(V, F, R, ma, B, form):
    """quilted fleece: heavy and stiff, only soft swells. Low-frequency relief instead of a full simulation"""
    E = rc.edges_of(F); r = np.random.default_rng(12); n = rc.smooth(r.normal(size=(len(V), 1)), E, 260); n = (n / np.abs(n).max())[:, 0]; N = rc.vnormals(V, F); z = V[:, 2]; am = np.clip((1.13 - z) / .1, 0, 1); side = np.clip((np.abs(V[:, 0]) - .06) / .06, 0, 1)
    sag = np.sin(z * 46 + V[:, 1] * 20) * side * np.exp(-((z - .93) / .07) ** 2) * .0022; return V + N * (n * .0035 * am + sag)[:, None]

# ---------------------------------------------------------------- modelled parts (after sizing, real size)
def shirt_parts(D, P, gu, gl):
    for k in ("cuff", "cuff_r"): D.rib(P[k][0], True, .046, .0022, .0016, 1, 46, rows=4)
    D.rib(P["neck"][0], True, .017, .0016, .0014, 1, 80, rows=3); D.binding(P["hem"][0], True, .018, .0012, .001, 0)
def vest_shape(V, UV, F, P):
    """front opening: the wearer's right front laps over the left, and the lower corners are cut round"""
    top = V[P["front"][0][0]][2]; bot = V[P["hem"][0], 2].mean(); N = rc.vnormals(V, F); x = V[:, 0]; fr = (V[:, 1] < np.interp(V[:, 2], [bot, top], [V[P["front"][0][-1]][1], V[P["front"][0][0]][1]]) + .05); lap = np.clip((x + .055) / .04, 0, 1) * (x < .0095) * np.clip((top + .005 - V[:, 2]) / .02, 0, 1) * fr; V = V + N * (.0030 * lap)[:, None]
    h = np.clip(1 - np.abs(x - .009) / .032, 0, 1) ** 1.8 * np.clip(1 - (V[:, 2] - bot) / .06, 0, 1) * fr; z = V[:, 2]
    # the side runs straight from armhole to waist: take out the step that the armpit left in the outline
    ax = np.abs(x); lim = np.interp(z, [.90, .96, 1.00, 1.04, 1.075, 1.11], [.2, .1545, .1515, .1485, .1455, .2]); knee = lim - .012; over = np.maximum(ax - knee, 0); V[:, 0] = np.where(ax > knee, np.sign(x) * (knee + .012 * (1 - np.exp(-over / .012))), x)
    tip = V[P["front"][0][0]]; V = rc.fair_edge(V, F, P["neck"][0], True, .027, 14, [tip])
    for k in ("armhole", "armhole_r"): V = rc.fair_edge(V, F, P[k][0], True, .018, 10)
    return rc.fair_edge(V, F, P["hem"][0], True, .030, 12)
def vest_parts(D, P, gu, gl):
    at = D.uvmap(); fr = P["front"][0]; f = D.F[0]; 
    uvv = {}; 
    for q, c in zip(f, D.UV[0]):
        for i, u in zip(q, c): uvv[int(i)] = u
    v1, v0 = uvv[fr[0]][1], uvv[fr[-1]][1]
    D.binding(P["armhole"][0], True, .011, .0022, .0022, 1); D.binding(P["armhole_r"][0], True, .011, .0022, .0022, 1); D.binding(P["hem"][0], True, .012, .0024, .0024, 1)
    D.binding(P["neck"][0], True, .0105, .0020, .0022, 1, lap=.001); p, T, N, Bn = D.frames(P["neck"][0], True, .004, 1); D.cord(p - Bn * .0012 + N * .0008, N, .0024, 2, True)
    vs = np.linspace(v1 - .001, v0 + .004, 110); X = np.array([at(.0095, v) for v in vs]); p, n = X[:, 0], X[:, 1]; Y = [np.array([at(u, v)[0] for v in vs]) for u in (.0085, .006, .001, -.002)]
    D.sweep(np.stack([Y[0] + n * .0002, Y[0] + n * .0022, Y[1] + n * .0026, Y[2] + n * .0024, Y[3] + n * .0012, Y[3] - n * .001, Y[1] - n * .001], 1), False, 1, p); D.cord(p + n * .0012, n, .0024, 2)
    for t in (.035, .245, .455, .665, .855): c, nn = at(-.0085, v1 + (v0 - v1) * t); D.lathe(c + nn * .0015, nn, [(.0082, -.003), (.0100, .0006), (.0108, .0026), (.0108, .0042), (.0101, .0056), (.0090, .0061), (.0080, .0056), (.0074, .0044), (.0066, .0042), (.0050, .0050), (.0026, .0055), (.0007, .0056)], 28, 3); D.lathe(c + nn * .0008, nn, [(.0128, -.002), (.0127, .0012), (.0118, .0018), (.0090, .0018)], 24, 4)
    for sg in (1, -1): D.patch(at, sg, .049 * gu, .049 * gu + .086, .905 * gl - .121, .905 * gl, .0062, 0, 1, rc=.022, cord=.0026, topw=.012, pipe=4)
def pants_parts(D, P, gu, gl):
    D.binding(P["waist"][0], True, .022, .0012, .0008, 1)
    for k in ("cuff", "cuff_r"):
        D.binding(P[k][0], True, .018, .0018, .0012, 0)
    for k in ("side", "side_r"): p, T, N, _ = D.frames(P[k][0], False, .006, 1); p, N = p[:-4], N[:-4]; D.cord(p, N, .0011, 1, lift=0, seg=6)

def shoe_master(B):
    """slip-on walking shoe: moulded wedge sole, padded topline, tongue, elastic gores, heel counter. Rigid, built once and scaled to the foot"""
    m = g.measure(B); ce, d, Ln, Wd, _ = m["foot"]; ce, d = np.array(ce), np.array(d); l = np.array([-d[1], d[0]]); K = 60; t = np.arange(K) * 2 * math.pi / K; c, s = np.cos(t), np.sin(t)      # t=0 toe, pi heel, +s = lateral axis l
    V = B.V; fm = (V[:, 0] > 0) & (B.wsum(["foot", "ball", "calf"]) > .5); an = B.section(np.array([0, 0, .078]), np.array([0, 0, 1.]), fm)[:, :2]; ax, ay = (an - ce) @ d, (an - ce) @ l; hl = Ln / 2 + .012; inner = 1 if (l[0] < 0) else -1
    from mathutils.geometry import convex_hull_2d
    ft = V[fm & (V[:, 2] < .05)][:, :2]; ft = np.stack([(ft - ce) @ d, (ft - ce) @ l], 1); hp = ft[convex_hull_2d([tuple(p) for p in ft])]; w = np.interp(c, [-1, -.75, -.25, .3, .65, 1], [.80, .86, .84, 1.0, .97, .80]) * (Wd / 2 + .003); base = np.stack([c * hl, np.sign(s) * np.abs(s) ** .80 * w + inner * .006 * np.clip(c, 0, 1) ** 2], 1)
    def ray(u):                                          # how far the foot reaches in direction u
        r = 0
        for a_, b_ in zip(hp, np.roll(hp, -1, 0)):
            M_ = np.array([u, a_ - b_]).T
            if abs(np.linalg.det(M_)) > 1e-12:
                q_, t_ = np.linalg.solve(M_, a_)
                if -1e-6 <= t_ <= 1 + 1e-6: r = max(r, q_)
        return r
    rad = np.linalg.norm(base, axis=1); U_ = base / rad[:, None]; need = np.array([ray(u) for u in U_]) + .0045; rad = np.maximum(rad, need)
    for _ in range(12): rad = np.maximum((np.roll(rad, 1) + 2 * rad + np.roll(rad, -1)) / 4, need)
    for _ in range(3): rad = (np.roll(rad, 1) + 2 * rad + np.roll(rad, -1)) / 4 + .0002
    def outline(e, waist=1.0): return U_ * (rad + e)[:, None]
    P = lambda xy, z: np.column_stack([ce + np.outer(xy[:, 0], d) + np.outer(xy[:, 1], l), np.broadcast_to(z, len(xy))]); f = lambda x, *k: np.interp(x, [-1, -.7, -.3, .1, .5, .8, 1], k)
    D = rc.Dense(np.zeros((1, 3)), np.zeros((1, 4), int), np.zeros((1, 4, 2)), [0]); D.S, D.F, D.UV, D.M, D.off = [], [], [], [], 0
    def loft(R, m, cap0=False):
        R = np.stack(R, 1); D.anchor = []; n, k = R.shape[:2]; I = np.arange(n * k).reshape(n, k); J = np.roll(I, -1, 0); F = np.stack([I[:, :-1], J[:, :-1], J[:, 1:], I[:, 1:]], -1).reshape(-1, 4); per = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.vstack([R[:, k // 2], R[:1, k // 2]]), axis=0), axis=1))]; h = np.r_[0, np.cumsum(np.linalg.norm(np.diff(R, axis=1), axis=2).mean(0))]; U = np.stack(np.broadcast_arrays(per[:, None], h[None]), -1); UV = np.stack([U[:-1, :-1], U[1:, :-1], U[1:, 1:], U[:-1, 1:]], 2).reshape(-1, 4, 2); V_ = R.reshape(-1, 3)
        if cap0: V_ = np.vstack([V_, R[:, 0].mean(0)]); q = len(V_) - 1; F = np.vstack([F, [(J[i, 0], I[i, 0], q, q) for i in range(n)]]); UV = np.vstack([UV, np.repeat(R[:, 0, :2].mean(0)[None, None], 4, 1).repeat(n, 0)])
        p = V_[F[: n * (k - 1)]]; o = (np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]) * (p.mean(1) - [*ce, .02])).sum()
        if o < 0: F, UV = F[:, ::-1], UV[:, ::-1]
        D.add(V_, F, UV, m, V_); return R
    x0 = c; zb = -.004 + .002 * np.clip((x0 - .62) / .38, 0, 1) ** 2 + .0015 * np.clip((-x0 - .8) / .2, 0, 1) ** 2 + .0015 * np.exp(-((x0 + .22) / .2) ** 2); zt = f(x0, .034, .033, .024, .019, .019, .023, .030)
    S = [np.column_stack([P(outline(-.010), 0)[:, :2] * q_ + ce * (1 - q_), zb * 0 - .004]) for q_ in (.12, .3, .5, .7, .86)] + [P(outline(-.010), zb + .0003), P(outline(-.002), zb), P(outline(.0005, waist=.96), zb + .0015), P(outline(.0015, waist=.95), zb + .004)]; loft(S, 3, True)                 # dark tread
    h = zt - zb - .004; bul = [(0, .0015), (.12, .0035), (.35, .0045), (.55, .0032), (.62, .0022), (.68, .0032), (.85, .0030), (.96, .0012), (1.0, -.001), (.99, -.004), (.9, -.007)]; loft([P(outline(e, waist=.95 + .05 * v), zb + .004 + h * v) for v, e in bul], 2)
    # upper: horizontal sections morph from last outline to the topline
    ankx, anky = (ax.min() + ax.max()) / 2, (ay.min() + ay.max()) / 2; rx, ry = np.ptp(ax) / 2 + .0055, np.ptp(ay) / 2 + .0055; ox = ankx + np.where(c > 0, c * (rx + .010), c * (rx + .002)); oy = anky + s * ry; top = np.stack([ox, oy], 1); q = (1 - c) / 2     # 0 toe side .. 1 heel
    ztop = np.interp(q, [0, .10, .22, .34, .5, .72, .90, 1], [.100, .098, .086, .068, .061, .065, .077, .081]); lo = outline(-.0025); R = []; z0 = zt - .006
    for _ in range(6): ztop = (np.roll(ztop, 1) + 2 * ztop + np.roll(ztop, -1)) / 4
    for v in np.linspace(0, 1, 18):
        e = v ** 1.0; w = np.where(c > 0, np.interp(v, [0, .18, .36, .56, .78, 1], [0, .03, .15, .42, .74, 1]), np.interp(v, [0, .25, .5, .75, 1], [0, .04, .16, .46, 1])); xy = lo * (1 - w[:, None]) + top * w[:, None]; zz = z0 + (ztop - z0) * np.where(c > 0, np.interp(v, [0, .18, .36, .56, .78, 1], [0, .19, .31, .47, .70, 1]), np.interp(v, [0, .25, .5, .75, 1], [0, .25, .5, .76, 1])); R.append(P(xy, zz))
    A = np.stack(R, 1)
    for _ in range(6): B_ = A.copy(); B_[:, 1:-1] = A[:, 1:-1] * .5 + (np.roll(A, 1, 0) + np.roll(A, -1, 0))[:, 1:-1] * .125 + (A[:, :-2] + A[:, 2:]) * .125; A = B_
    F = []; n, k = A.shape[:2]; I = np.arange(n * k).reshape(n, k); J = np.roll(I, -1, 0); F = np.stack([I[:, :-1], J[:, :-1], J[:, 1:], I[:, 1:]], -1).reshape(-1, 4); W, left = rc.push_out(A.reshape(-1, 3), F, B.bvh, .003); A = W.reshape(n, k, 3); print("shoe push left", left); A = loft(list(A.transpose(1, 0, 2)), 0)
    N = rc.vnormals(W, F if (np.cross(W[F[:, 2]] - W[F[:, 0]], W[F[:, 3]] - W[F[:, 1]]) * (W[F].mean(1) - [*ce, .02])).sum() > 0 else F[:, ::-1]).reshape(n, k, 3)
    e = A[:, -1]; T = np.roll(e, -1, 0) - np.roll(e, 1, 0); T /= np.linalg.norm(T, axis=1, keepdims=True); dn = A[:, -3] - e; dn /= np.linalg.norm(dn, axis=1, keepdims=True); nn = N[:, -2]; pr = [(.008, .0003), (.007, .0016), (.004, .0026), (.0005, .0022), (-.0016, .0002), (-.0012, -.0022), (.002, -.0032), (.014, -.0028), (.014, -.0014)]; D.sweep(np.stack([e + dn * a_ + nn * b_ for a_, b_ in pr], 1), True, 0, e)      # padded topline
    def line(pts, r=.0008, m=0, lift=.1):               # seam cord through (column angle deg, row fraction) points on the upper
        pts = np.array(pts, float); u = np.linspace(0, len(pts) - 1, 60); a_ = np.interp(u, range(len(pts)), pts[:, 0]) / 360 * n; b_ = np.interp(u, range(len(pts)), pts[:, 1]) * (k - 1)
        for _ in range(40): a_[1:-1] = (a_[:-2] + 2 * a_[1:-1] + a_[2:]) / 4; b_[1:-1] = (b_[:-2] + 2 * b_[1:-1] + b_[2:]) / 4
        i, j = np.floor(a_).astype(int), np.clip(np.floor(b_).astype(int), 0, k - 2); fa, fb = (a_ - i)[:, None], (b_ - j)[:, None]; G = lambda X: (X[i % n, j] * (1 - fa) + X[(i + 1) % n, j] * fa) * (1 - fb) + (X[i % n, j + 1] * (1 - fa) + X[(i + 1) % n, j + 1] * fa) * fb; D.cord(G(A), G(N), r, m, lift=lift, seg=6); return G(A), G(N)
    for sg in (1, -1):
        w = lambda a_: a_ if sg > 0 else 360 - a_
        line([(w(62), .97), (w(58), .72), (w(64), .52), (w(84), .46), (w(92), .30), (w(88), .06)]); line([(w(128), .05), (w(138), .45), (w(150), .80), (w(156), .96)])
        rows = np.linspace(.95, .60, 14); G_ = [np.array([_bil(A, w(a_) / 360 * n, b_ * (k - 1)) + _bil(N, w(a_) / 360 * n, b_ * (k - 1)) * (.0012 + .0004 * (j_ % 2)) for j_, a_ in enumerate(np.linspace(66 + (1 - (b_ - .6) / .35) * 5, 90 - (1 - (b_ - .6) / .35) * 12, 17))]) for b_ in rows]; G_ = np.array(G_); I_ = np.arange(14 * 17).reshape(14, 17); F_ = np.stack([I_[:-1, :-1], I_[:-1, 1:], I_[1:, 1:], I_[1:, :-1]], -1).reshape(-1, 4); p = G_.reshape(-1, 3)[F_]; ok = (np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]) * _bil(N, w(78) / 360 * n, .8 * (k - 1))).sum() > 0; D.add(G_.reshape(-1, 3), F_ if ok else F_[:, ::-1], np.zeros((len(F_), 4, 2)), 1, G_.reshape(-1, 3))
    V_, F_, UV_, M_ = np.vstack(D.S), np.vstack(D.F), np.vstack(D.UV), np.concatenate(D.M); q = len(V_); return np.vstack([V_, V_ * [-1, 1, 1]]), np.vstack([F_, F_[:, ::-1] + q]), np.vstack([UV_, UV_[:, ::-1]]), np.r_[M_, M_]
def _bil(X, a, b): i, j = int(math.floor(a)), min(int(math.floor(b)), X.shape[1] - 2); fa, fb = a - i, b - j; n = X.shape[0]; return (X[i % n, j] * (1 - fa) + X[(i + 1) % n, j] * fa) * (1 - fb) + (X[i % n, j + 1] * (1 - fa) + X[(i + 1) % n, j + 1] * fa) * fb
TORSO = ["pelvis", "spine", "clavicle"]
GARMENTS = {
    "grandma_shirt": dict(cage=shirt_cage, levels=2, keep=12, drape=shirt_drape, crease=True, parts=shirt_parts, mats=["burgundy", "burgundy_rib"], clear=.004, after=.0045, weights=dict(allow=TORSO + ["upperarm", "lowerarm"], smooth=3, under="Vest")),
    "grandma_vest": dict(cage=vest_cage, levels=2, sim=2, keep=6, drape=vest_drape, shape=vest_shape, parts=vest_parts, sharp="front", mats=["leopard", "vest_trim", "vest_red", "button", "vest_pipe"], clear=.013, layers=["Shirt", "Pants"], weights=dict(allow=TORSO + ["upperarm", "thigh"], smooth=8, scale={"thigh": .2, "upperarm": .08})),
    "grandma_pants": dict(cage=pants_cage, levels=2, sim=2, keep=12, drape=pants_drape, parts=pants_parts, mats=["floral", "pants_trim"], clear=.003, weights=dict(allow=["pelvis", "spine_01", "thigh", "calf"], smooth=1)),
    "grandma_shoes": dict(rigid=shoe_master, mats=["shoe_upper", "shoe_gore", "shoe_sole", "shoe_tread"], weights=dict(allow=["foot", "ball"]))}
