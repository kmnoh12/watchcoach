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
    m = bpy.data.materials.new(nm); nt = m.node_tree; b = next(x for x in nt.nodes if x.type == "BSDF_PRINCIPLED"); col, det, st, sheen = MATS[n]; b.inputs["Roughness"].default_value = {"button": .16, "fl_metal": .35, "tk_eye": .35, "fl_zip": .45}.get(n, .85); b.inputs["Specular IOR Level"].default_value = {"button": .5, "fl_metal": .5, "fl_zip": .5, "tk_eye": .5, "hk_cloth": .2, "tk_upper": .2, "tk_overlay": .35}.get(n, .08); b.inputs["Sheen Weight"].default_value = sheen * .3; b.inputs["Sheen Roughness"].default_value = .5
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

def shoe_master(B, trek=False):
    """slip-on walking shoe: moulded wedge sole, padded topline, tongue, elastic gores, heel counter. Rigid, built once and scaled to the foot"""
    m = g.measure(B); ce, d, Ln, Wd, _ = m["foot"]; ce, d = np.array(ce), np.array(d); l = np.array([-d[1], d[0]]); K = 72 if trek else 60; t = np.arange(K) * 2 * math.pi / K; c, s = np.cos(t), np.sin(t)      # t=0 toe, pi heel, +s = lateral axis l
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
    rad = np.linalg.norm(base, axis=1); U_ = base / rad[:, None]; need = np.array([ray(u) for u in U_]) + .0045
    if trek: base = np.stack([c * (hl + .003), np.sign(s) * np.abs(s) ** .88 * np.interp(c, [-1, -.75, -.25, .3, .62, .85, 1], [.80, .88, .80, .97, .90, .72, .5]) * Wd / 2 + inner * .007 * np.clip(c, 0, 1) ** 2], 1); rad = np.linalg.norm(base, axis=1); U_ = base / rad[:, None]; need = need * 0     # the foot itself is hidden, so the last alone decides the shape
    rad = np.maximum(rad, need)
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
    if trek: zt = f(x0, .033, .030, .024, .019, .018, .022, .034); zb = zb + .0030 * (np.sin(np.arange(K) * 2 * math.pi / 5) > .35) * (np.abs(s) > .25)     # lugs cut into the tread edge
    S = [np.column_stack([P(outline(-.010), 0)[:, :2] * q_ + ce * (1 - q_), zb * 0 - .004]) for q_ in (.12, .3, .5, .7, .86)] + [P(outline(-.010), zb + .0003), P(outline(-.002), zb), P(outline(.0005, waist=.96), zb + .0015), P(outline(.0015, waist=.95), zb + .004)]; loft(S, 3, True)                 # dark tread
    h = zt - zb - .004; bul = [(v_, e_ * (.45 if trek and e_ > 0 else 1)) for v_, e_ in [(0, .0015), (.12, .0035), (.35, .0045), (.55, .0032), (.62, .0022), (.68, .0032), (.85, .0030), (.96, .0012), (1.0, -.001), (.99, -.004), (.9, -.007)]]; loft([P(outline(e, waist=.95 + .05 * v), zb + .004 + h * v) for v, e in bul], 2)
    # upper: horizontal sections morph from last outline to the topline
    ankx, anky = (ax.min() + ax.max()) / 2, (ay.min() + ay.max()) / 2; rx, ry = np.ptp(ax) / 2 + .0055, np.ptp(ay) / 2 + .0055; ox = ankx + np.where(c > 0, c * (rx + .010), c * (rx + .002)); oy = anky + s * ry; top = np.stack([ox, oy], 1); q = (1 - c) / 2     # 0 toe side .. 1 heel
    ztop = np.interp(q, [0, .10, .22, .34, .5, .72, .90, 1], [.108, .106, .095, .080, .073, .075, .086, .090] if trek else [.100, .098, .086, .068, .061, .065, .077, .081]); lo = outline(-.0025); R = []; z0 = zt - .006
    for _ in range(6): ztop = (np.roll(ztop, 1) + 2 * ztop + np.roll(ztop, -1)) / 4
    for v in np.linspace(0, 1, 18):
        e = v ** 1.0; w = np.where(c > 0, np.interp(v, [0, .18, .36, .56, .78, 1], [0, .05, .20, .46, .76, 1] if trek else [0, .03, .15, .42, .74, 1]), np.interp(v, [0, .25, .5, .75, 1], [0, .04, .16, .46, 1])); xy = lo * (1 - w[:, None]) + top * w[:, None]; zz = z0 + (ztop - z0) * np.where(c > 0, np.interp(v, [0, .18, .36, .56, .78, 1], [0, .15, .27, .44, .69, 1] if trek else [0, .19, .31, .47, .70, 1]), np.interp(v, [0, .25, .5, .75, 1], [0, .25, .5, .76, 1])); R.append(P(xy, zz))
    A = np.stack(R, 1)
    for _ in range(6): B_ = A.copy(); B_[:, 1:-1] = A[:, 1:-1] * .5 + (np.roll(A, 1, 0) + np.roll(A, -1, 0))[:, 1:-1] * .125 + (A[:, :-2] + A[:, 2:]) * .125; A = B_
    F = []; n, k = A.shape[:2]; I = np.arange(n * k).reshape(n, k); J = np.roll(I, -1, 0); F = np.stack([I[:, :-1], J[:, :-1], J[:, 1:], I[:, 1:]], -1).reshape(-1, 4); W, left = (A.reshape(-1, 3), 0) if trek else rc.push_out(A.reshape(-1, 3), F, B.bvh, .003); A = W.reshape(n, k, 3); print("shoe push left", left); A = loft(list(A.transpose(1, 0, 2)), 0)
    N = rc.vnormals(W, F if (np.cross(W[F[:, 2]] - W[F[:, 0]], W[F[:, 3]] - W[F[:, 1]]) * (W[F].mean(1) - [*ce, .02])).sum() > 0 else F[:, ::-1]).reshape(n, k, 3)
    e = A[:, -1]; T = np.roll(e, -1, 0) - np.roll(e, 1, 0); T /= np.linalg.norm(T, axis=1, keepdims=True); dn = A[:, -3] - e; dn /= np.linalg.norm(dn, axis=1, keepdims=True); nn = N[:, -2]; pr = [(.008, .0003), (.007, .0016), (.004, .0026), (.0005, .0022), (-.0016, .0002), (-.0012, -.0022), (.002, -.0032), (.014, -.0028), (.014, -.0014)]; D.sweep(np.stack([e + dn * a_ + nn * b_ for a_, b_ in pr], 1), True, 0, e)      # padded topline
    def line(pts, r=.0008, m=0, lift=.1):               # seam cord through (column angle deg, row fraction) points on the upper
        pts = np.array(pts, float); u = np.linspace(0, len(pts) - 1, 60); a_ = np.interp(u, range(len(pts)), pts[:, 0]) / 360 * n; b_ = np.interp(u, range(len(pts)), pts[:, 1]) * (k - 1)
        for _ in range(40): a_[1:-1] = (a_[:-2] + 2 * a_[1:-1] + a_[2:]) / 4; b_[1:-1] = (b_[:-2] + 2 * b_[1:-1] + b_[2:]) / 4
        i, j = np.floor(a_).astype(int), np.clip(np.floor(b_).astype(int), 0, k - 2); fa, fb = (a_ - i)[:, None], (b_ - j)[:, None]; G = lambda X: (X[i % n, j] * (1 - fa) + X[(i + 1) % n, j] * fa) * (1 - fb) + (X[i % n, j + 1] * (1 - fa) + X[(i + 1) % n, j + 1] * fa) * fb; D.cord(G(A), G(N), r, m, lift=lift, seg=6); return G(A), G(N)
    if trek:
        _trek(D, A, N, line, np.array([*l, 0.])); R = []; an_ = np.arange(28) * math.pi / 14      # ribbed sock: rides on the ankle, so no bare skin between hem and shoe
        for j, z in enumerate(np.linspace(.062, .165, 9)):
            S = B.section(np.array([0, 0, z]), np.array([0, 0, 1.]), fm)[:, :2]; o = (S.min(0) + S.max(0)) / 2; u = np.stack([np.cos(an_), np.sin(an_)], 1); R.append(np.column_stack([o + u * (np.array([((S - o) @ q).max() for q in u]) + float(np.interp(z, [.062, .080, .095], [-.006, -.001, .0032])) + .0006 * (np.arange(28) % 2))[:, None], np.full(28, z)]))
        loft(R, 6)
    for sg in () if trek else (1, -1):
        w = lambda a_: a_ if sg > 0 else 360 - a_
        line([(w(62), .97), (w(58), .72), (w(64), .52), (w(84), .46), (w(92), .30), (w(88), .06)]); line([(w(128), .05), (w(138), .45), (w(150), .80), (w(156), .96)])
        rows = np.linspace(.95, .60, 14); G_ = [np.array([_bil(A, w(a_) / 360 * n, b_ * (k - 1)) + _bil(N, w(a_) / 360 * n, b_ * (k - 1)) * (.0012 + .0004 * (j_ % 2)) for j_, a_ in enumerate(np.linspace(66 + (1 - (b_ - .6) / .35) * 5, 90 - (1 - (b_ - .6) / .35) * 12, 17))]) for b_ in rows]; G_ = np.array(G_); I_ = np.arange(14 * 17).reshape(14, 17); F_ = np.stack([I_[:-1, :-1], I_[:-1, 1:], I_[1:, 1:], I_[1:, :-1]], -1).reshape(-1, 4); p = G_.reshape(-1, 3)[F_]; ok = (np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]) * _bil(N, w(78) / 360 * n, .8 * (k - 1))).sum() > 0; D.add(G_.reshape(-1, 3), F_ if ok else F_[:, ::-1], np.zeros((len(F_), 4, 2)), 1, G_.reshape(-1, 3))
    V_, F_, UV_, M_ = np.vstack(D.S), np.vstack(D.F), np.vstack(D.UV), np.concatenate(D.M); q = len(V_); return np.vstack([V_, V_ * [-1, 1, 1]]), np.vstack([F_, F_[:, ::-1] + q]), np.vstack([UV_, UV_[:, ::-1]]), np.r_[M_, M_]
def _trek(D, A, N, line, lv):
    """trekking shoe upper: toe cap, heel counter, eyestays, tongue, eyelets, crossed laces with a bow"""
    n, k = A.shape[:2]; pt = lambda a, b: (_bil(A, a / 360 * n, min(b, 1) * (k - 1)), (lambda x: x / np.linalg.norm(x))(_bil(N, a / 360 * n, min(b, 1) * (k - 1))))
    def lat(b, off):                                     # column angle whose sideways distance from the centre line is off
        if abs(off) < 1e-6: return 0.
        g_ = np.linspace(0, 100, 60) * (1 if (pt(20, b)[0] - pt(0, b)[0]) @ lv > 0 else -1) * np.sign(off); d = np.array([abs((pt(a, b)[0] - pt(0, b)[0]) @ lv) for a in g_]); return float(np.interp(abs(off), np.maximum.accumulate(d) + np.arange(60) * 1e-7, g_))
    def sheet(fn, nu, nv, m, lift, top=None):
        G = np.zeros((nv, nu, 3)); B_ = G.copy()
        for j in range(nv):
            for i in range(nu): u, v = i / (nu - 1), j / (nv - 1); p, q = pt(*fn(u, v)); e = min(i, nu - 1 - i, j, nv - 1 - j); G[j, i] = p + q * (lift if e >= 1 else -.0006); B_[j, i] = p
        for j in range(nv):                              # rounded lip: second ring almost on top of the rim
            for i in range(nu):
                e = min(i, nu - 1 - i, j, nv - 1 - j)
                if e == 0: ii, jj = min(max(i, 1), nu - 2), min(max(j, 1), nv - 2); G[j, i] = B_[j, i] * .18 + B_[jj, ii] * .82 + (G[j, i] - B_[j, i])
        I = np.arange(nu * nv).reshape(nv, nu); F = np.stack([I[:-1, :-1], I[:-1, 1:], I[1:, 1:], I[1:, :-1]], -1).reshape(-1, 4); V = G.reshape(-1, 3); q = V[F]; ref = pt(*fn(.5, .5))[1]
        if (np.cross(q[:, 2] - q[:, 0], q[:, 3] - q[:, 1]) @ ref).sum() < 0: F = F[:, ::-1]
        U = np.stack(np.meshgrid(np.arange(nu) * .004, np.arange(nv) * .004), -1).reshape(-1, 2); D.add(V, F, U[F], m, B_.reshape(-1, 3))
    sheet(lambda u, v: (-80 + 160 * u, .015 + (.30 * (1 - (2 * u - 1) ** 2 * .42) - .015) * v), 34, 9, 1, .0015)
    sheet(lambda u, v: (122 + 116 * u, .015 + ((.40 + .36 * math.sin(math.pi * u) ** .8) - .015) * v), 26, 11, 1, .0014)
    B0, B1 = .43, .965
    for sg in (1, -1): sheet(lambda u, v: (lat(B0 + (B1 - B0) * v, sg * (.0085 + (.017 + .004 * v) * u)), B0 - .035 * (1 - v) * math.sin(math.pi * u) + (B1 - B0) * v), 7, 20, 1, .0024)
    sheet(lambda u, v: (lat(B0 + .02 + (1 - B0 - .02) * v, (2 * u - 1) * .0098), B0 + .02 + (1 - B0 - .02) * v), 9, 18, 0, .0016)
    T0 = [pt(lat(1, x), 1.0) for x in np.linspace(-.0125, .0125, 9)]; up = np.array([0, 0, 1.]); c0 = np.array([q[0] for q in T0]); nn = np.array([q[1] for q in T0]); prof = []      # padded tongue standing out of the opening
    dome = (1 - np.linspace(-1, 1, 9) ** 2)[:, None]; bw = -nn * .004
    for h, o in ((-.012, .003), (0, .0045), (.0015, .0038), (.0045, .0022), (.0055, -.0002), (.004, -.0026), (.000, -.0034), (-.012, -.0034)): prof.append(c0 + up * (h + (.003 * dome if h > .003 else 0)) + nn * o + bw)
    D.sweep(np.stack(prof, 1), False, 0, c0)
    for sg in (1, -1):
        w = lambda a_: a_ * sg
        line([(w(44), .60), (w(66), .46), (w(84), .24), (w(88), .03)], .0010, 1); line([(w(60), .93), (w(86), .60), (w(112), .40), (w(122), .22)], .0010, 1); line([(w(92), .96), (w(104), .62), (w(124), .42)], .0010, 1); line([(w(80), .06), (w(100), .16), (w(125), .10)], .0008, 1)
    bs = np.linspace(.47, .92, 6); off = .0165; ey = {sg: [pt(lat(b, sg * off), b) for b in bs] for sg in (1, -1)}
    for sg in (1, -1):
        for p, q in ey[sg]: D.lathe(p + q * .0022, q, [(.0034, -.0006), (.0034, .0008), (.0026, .0013), (.0018, .0006), (.0016, -.0004)], 8, 5)
    def lace(b0, o0, b1, o1, h):
        X, Q = [], []
        for t in np.linspace(0, 1, 11): b = b0 + (b1 - b0) * t; p, q = pt(lat(b, o0 + (o1 - o0) * t), b); X.append(p + q * (.0030 + (h + .0016) * math.sin(math.pi * t) ** .6)); Q.append(q)
        X = np.array(X)
        for _ in range(3): X[1:-1] = (X[:-2] + 2 * X[1:-1] + X[2:]) / 4
        D.cord(X, np.array(Q), .0017, 4, lift=0, flat=.75, seg=6)
    lace(bs[0], -off, bs[0], off, .0012)
    for i in range(5): lace(bs[i], -off, bs[i + 1], off, .0012); lace(bs[i], off, bs[i + 1], -off, .0036)
    p, q = pt(0, .85); fw = np.cross(q, lv); fw /= np.linalg.norm(fw); fw *= -1 if fw[2] > 0 else 1; c = p + q * .0085; D.lathe(c - q * .003, q, [(.0040, 0), (.0046, .002), (.0036, .0045), (.0015, .0056)], 12, 4)
    for sg in (1, -1):
        t = np.linspace(0, 1, 20); a = t * 2 * math.pi; r = np.sin(math.pi * t); L_ = c + np.outer(sg * (.016 * (1 - np.cos(a)) * .75), lv) + np.outer(.0075 * np.sin(a) + .010 * (1 - np.cos(a)) / 2, fw) - np.outer(.0045 * (1 - np.cos(a)) / 2, q); D.cord(L_, np.repeat(q[None], 20, 0), .0016, 4, lift=0, seg=6)
        E_ = rc.curve([c, c + lv * sg * .009 + fw * .006 + q * .001, c + lv * sg * .017 + fw * .020 - q * .003, c + lv * sg * .019 + fw * .031 - q * .0065], .002, 6); D.cord(E_, np.repeat(q[None], len(E_), 0), .0016, 4, lift=0, seg=6)
def trek_master(B): return shoe_master(B, True)
def _bil(X, a, b): i, j = int(math.floor(a)), min(int(math.floor(b)), X.shape[1] - 2); fa, fb = a - i, b - j; n = X.shape[0]; return (X[i % n, j] * (1 - fa) + X[(i + 1) % n, j] * fa) * (1 - fb) + (X[i % n, j + 1] * (1 - fa) + X[(i + 1) % n, j + 1] * fa) * fb
# ================================================================ grandpa: half-zip fleece, hiking trousers, trekking shoes (form body: Extra_grandpa)
MATS.update({"fl_navy": (L(43, 48, 74), "fleece", 1.0, .10), "fl_char": (L(50, 51, 52), "fleece", .8, .06), "fl_sky": (L(70, 174, 226), "fleece", .9, .10), "fl_film": (L(112, 116, 126), "twill", .35, .0), "fl_orange": (L(236, 98, 46), "twill", .5, .03), "fl_zip": (L(222, 80, 34), None, 0, 0), "fl_metal": (L(150, 152, 156), None, 0, 0), "fl_welt": (L(84, 92, 122), "twill", .5, .02), "fl_dark": (L(16, 18, 26), "twill", .5, 0),
             "hk_cloth": (L(53, 53, 54), "twill", 1.0, .02), "hk_trim": (L(17, 17, 18), "twill", .8, .02), "tk_upper": (L(35, 36, 37), "twill", 1.0, .02), "tk_overlay": (L(26, 27, 28), "leather", .7, 0), "tk_sole": (L(72, 73, 76), "leather", .35, 0), "tk_tread": (L(26, 26, 27), "leather", .5, 0), "tk_sock": (L(58, 60, 66), "rib", .8, .04), "tk_lace": (L(12, 12, 13), "rib", .5, 0), "tk_eye": (L(84, 86, 90), None, 0, 0)})
SH = lambda X, Y: ((230 + X / 4 - 346.5) * .001805, (918 - 120 - Y / 4) * .001805 - .004)      # reference sheet, front torso crop -> metres on the figure
SHM = lambda *P: [SH(*p) for p in P]
GCY = [[.74, -.096], [.855, -.105], [.945, -.120], [1.03, -.138], [1.12, -.138], [1.21, -.148]]
g_axis = lambda z: float(np.interp(z, [a for a, _ in GCY], [b for _, b in GCY]))
# belly of the reference: half width, front and back reach of the trunk by height
BZ = [.80, .855, .882, .908, .932, .955, .985, 1.015, 1.055, 1.095, 1.14, 1.18]; BX = [.163, .1615, .164, .1735, .1625, .1655, .1800, .1770, .154, .1385, .144, .147]; BF = [-.258, -.262, -.270, -.281, -.291, -.300, -.309, -.309, -.300, -.286, -.273, -.266]; BB = [.012, .012, .010, .011, .008, .006, .001, -.006, -.014, -.019, -.022, -.026]
def fleece_cage(B):
    C = g.torso(B, dict(hull_z=(.87, 1.375), hull_x=.165, zs=1.083, d=.010, za=1.185, py=-.172, py_out=-.142, cols=4, under=4, cy=GCY, sag=.012,
        phi=[(0, 0, .135), (22, 0, .134), (40, 0, .137), (55, 0, .143), (66, 0, .148), (71, .032, .151), (79, .049, .154), (90, .060, .157), (102, .055, .156), (112, .034, .153), (116, 0, .150), (128, 0, .145), (142, 0, .139), (160, 0, .135), (180, 0, .134)],
        rows=[1.140, 1.095, 1.055, 1.015, .985, .955, .932, .908, .884, .861], flare=[[.8, 0, 0, 0], [1.3, 0, 0, 0]]))
    n0 = len(C.V)
    for i in range(n0):                                  # trunk rows take the outline of the reference: chest hangs from the bust, belly stands out, hem tucks in
        x, y, z = C.V[i]
        if z > 1.184: continue
        c = g_axis(z); a, b = np.interp(z, BZ, BX), (c - np.interp(z, BZ, BF)) if y < c else (np.interp(z, BZ, BB) - c); t = np.array([x, y - c]); r = np.hypot(*t)
        if r < 1e-6: continue
        u = t / r; e = 2.25; R_ = (abs(u[0] / a) ** e + abs(u[1] / b) ** e) ** (-1 / e); k = float(np.clip((1.205 - z) / .045, 0, 1)); q = r * (1 - k) + R_ * k; C.V[i][:2] = u * q + [0, c]
    for i in range(n0):                                  # the front hem hangs a little lower under the belly
        x, y, z = C.V[i]; C.V[i][2] -= .040 * float(np.clip((.97 - z) / .10, 0, 1)) * max(0., (g_axis(z) - y) / max(np.hypot(x, y - g_axis(z)), 1e-6)) ** 1.5
    C.P["armseam"] = (list(C.P["armhole"][0]), True)
    g.sleeve(C, B, [(.14, .058, .014), (.21, .0525, .013), (.28, .0490, .012), (.36, .0465, .011), (.43, .0455, .010), (.50, .0465, .012), (.57, .045, .011), (.65, .043, .010), (.73, .041, .010), (.81, .0395, .010), (.88, .038, .009), (.935, .0365, .007), (.955, .0360, .006)])
    C.mirror(); C.orient(B); C.relax(B.bvh, .008); C.clear_overlap([(B.V, B.T)]); return C
FLEECE_FOLDS = [(.425, -118, .034, .0175, .0060, 58, 0), (.500, -126, -.022, .0190, .0062, 62, 0), (.835, -88, .024, .0155, .0042, 58, 0)]
# soft pulls of the trunk: (front 1/back -1, x0, z0, x1, z1, width, height)
TRUNK_FOLDS = [(1, -.135, 1.150, -.080, 1.105, .017, .0040), (1, .135, 1.150, .085, 1.100, .017, .0040), (-1, -.125, 1.085, -.005, 1.030, .019, .0050), (-1, .13, 1.060, .02, 1.000, .019, .0045), (-1, -.115, 1.185, -.07, 1.13, .017, .0036), (-1, .115, 1.185, .07, 1.13, .017, .0036)]
# creases under the belly: a groove with the cloth rolling over it, from the pinched side down to the middle of the hem. (front 1/back -1, points, depth at the side, depth in the middle)
ROLLS = [(1, [(-.20, .950), (-.160, .936), (-.125, .912), (-.080, .890), (-.030, .874), (.02, .868)], .0026, .0008), (1, [(-.02, .866), (.035, .876), (.085, .893), (.130, .915), (.162, .938), (.20, .952)], .0026, .0008),
         (1, [(-.20, .905), (-.150, .895), (-.105, .878), (-.055, .860)], .0034, .0), (1, [(.045, .858), (.100, .876), (.150, .893), (.20, .903)], .0034, .0), (-1, [(-.20, .946), (-.150, .934), (-.090, .920), (-.010, .926)], .0040, .0012), (-1, [(.03, .938), (.095, .928), (.150, .934), (.20, .944)], .0040, .0014)]
def fleece_drape(V, F, R, ma, B, form):
    E = rc.edges_of(F); n = rc.smooth(np.random.default_rng(21).normal(size=(len(V), 1)), E, 240)[:, 0]; n /= np.abs(n).max(); N = rc.vnormals(V, F); z = V[:, 2]; tr = 1 - R[:, 1]; h = n * .0050 * np.clip((1.17 - z) / .1, 0, 1) * tr
    for sd, x0, z0, x1, z1, w, amp in TRUNK_FOLDS:
        a, b = np.array([x0, z0]), np.array([x1, z1]); e = b - a; L_ = np.linalg.norm(e); e /= L_; q = V[:, [0, 2]] - a; t = (q @ e) / L_; d = q @ [-e[1], e[0]] - .008 * np.sin(t * 3.1); env = rc.ss((t + .15) / .35) * rc.ss((1.15 - t) / .45) * np.clip(-N[:, 1] * sd * 1.6, 0, 1); h += amp * tr * env * (np.exp(-(d / w) ** 2) - .6 * np.exp(-((d - 1.5 * w) / (.7 * w)) ** 2))
    for sd, pts, a1, a0 in ROLLS:
        P_ = rc.curve(pts, .006, 8); x_ = V[:, 0]; d = z - np.interp(x_, P_[:, 0], P_[:, 1]); wd = np.clip(np.abs(N[:, 0]) * 1.3 + np.clip(-N[:, 1] * sd * 1.6, 0, 1), 0, 1) * (N[:, 1] * sd < .15); en = np.interp(np.abs(x_), [0, .05, .155], [a0, a0 * .3 + a1 * 1.35, a1]) * wd * rc.ss((x_ - P_[0, 0]) / .03 + .2) * rc.ss((P_[-1, 0] - x_) / .03 + .2); h += tr * en * (.75 * np.exp(-((d - .017) / .013) ** 2) - np.exp(-(d / .0075) ** 2) + .25 * np.exp(-((d + .014) / .010) ** 2))
    rise = .040 * np.clip((g_axis_v(z) - V[:, 1]) / .17, 0, 1) ** 1.5; return V + N * (h * rc.ss((z + rise - .872) / .020))[:, None]
g_axis_v = lambda z: np.interp(z, [a for a, _ in GCY], [b for _, b in GCY])
def fleece_shape(V, UV, F, P):
    V = rc.fair_edge(V, F, P["neck"][0], True, .022, 12); E = rc.edges_of(F); m = rc.ss((.088 - np.linalg.norm((V - [0, -.145, 1.318]) * [0, 1, 1] + np.stack([np.abs(V[:, 0]) - .158, V[:, 0] * 0, V[:, 0] * 0], 1), axis=1)) / .05); V = rc.smooth(V, E, 15, .5, m)      # round shoulder point instead of the square corner of the body
    V = rc.fair_edge(V, F, P["hem"][0], True, .030, 10); c = np.array([g_axis(q) for q in V[:, 2]]); f = np.clip((c - V[:, 1]) / np.maximum(np.hypot(V[:, 0], V[:, 1] - c), 1e-6), 0, 1) ** 1.5 * (np.abs(V[:, 0]) < .20)
    V[:, 1] += f * np.interp(V[:, 2], [.825, .845, .865, .89, .92, .95], [.024, .016, .010, .007, .003, 0]); return V         # the front hem tucks back under the belly
YOKE_F = SHM((372, 130), (352, 215), (250, 300), (175, 388), (148, 440), (120, 520)); YOKE_B = [(-.050, 1.40), (-.050, 1.350), (-.078, 1.285), (-.108, 1.235), (-.128, 1.195), (-.150, 1.15)]
CHAR = SHM((622, 150), (622, 240), (530, 625), (205, 700), (186, 645)) + [(-.1345, 1.1865), (-.175, 1.196), (-.175, 1.35)]; FILM = SHM((262, 40), (285, 205), (212, 283), (112, 262), (60, 240), (60, 40))
D2 = math.pi / 180; SIDE = [(53, 1.087), (56, 1.045), (59, 1.0), (58, .955), (55, .925), (57, .900), (57, .870), (57, .5), (123, .5), (123, .87), (123, .905), (121, .940), (123, .985), (118, 1.025), (103, 1.045), (82, 1.062), (65, 1.080)]
def _reg(V, R): return R[:, 1] < .5
def fleece_fields(Vm):
    """panel seams on the master: yoke, shoulder film, charcoal chest, side panels"""
    fr = lambda V: V[:, 1] < -.150 + np.clip((1.28 - V[:, 2]) / .1, 0, 1) * .03
    yf, yb = rc.poly_field(rc.curve(YOKE_F, .01, 3), False), rc.poly_field(rc.curve(YOKE_B, .01, 3), False); ch = rc.poly_field(rc.curve(CHAR + CHAR[:1], .006, 3)[:-1]); fi = rc.poly_field(FILM); sp = rc.poly_field(rc.curve([(a * D2 * .16, z) for a, z in SIDE + SIDE[:1]], .008, 2)[:-1])
    def yoke(V): q = np.stack([-np.abs(V[:, 0]), V[:, 2]], 1); f = np.where(fr(V), -yf(q), -yb(q)); return np.where((V[:, 2] > np.where(fr(V), 1.226, 1.198)) & (np.abs(V[:, 0]) < .175), f, np.nan)
    def film(V): q = np.stack([-np.abs(V[:, 0]), np.where(fr(V), V[:, 2], V[:, 2] - .004)], 1); return np.where((V[:, 2] > 1.20) & (np.abs(V[:, 0]) < .185), fi(q), np.nan)
    def char(V): return np.where((V[:, 1] < -.125) & (V[:, 2] > 1.05) & (np.abs(V[:, 0]) < .16), ch(V[:, [0, 2]]), np.nan)
    def side(V): c = np.interp(V[:, 2], *zip(*GCY)); th = np.arctan2(np.abs(V[:, 0]), c - V[:, 1]); return np.where(V[:, 2] < 1.13, sp(np.stack([th * .16, V[:, 2]], 1)), np.nan)
    return dict(yoke=yoke, film=film, char=char, side=side)
def fleece_cut(Vm): f = fleece_fields(Vm); return [f["yoke"], f["char"], f["side"], f["film"]]
def fleece_panels(P, arm):
    f = fleece_fields(P); n0 = lambda x: np.nan_to_num(x, nan=-1); M = np.zeros(len(P), int); M[n0(f["char"](P)) > 0] = 1; y = n0(f["yoke"](P)) > 0; M[y] = 2; q = n0(f["film"](P)); M[y & (q > 0)] = 3; M[n0(f["side"](P)) > 0] = 2; M[arm] = 0; return M
def fleece_parts(D, P, gu, gl):
    pin = D.pins; NAVY, ORANGE, ZIP, METAL, WELT, DARK, SKY = 0, 4, 5, 6, 7, 8, 2
    def pipe(q, r=.0017, m=ORANGE, flat=1., taper=False):
        p, n = pin.fair(*q); D.cord(p, _sm(n), r if not taper else (r * np.interp(np.arange(len(p)), [0, 2, len(p) - 8, len(p) - 1], [1, 1, 1, .15]))[:, None], m, lift=.25, seg=6, flat=flat)
    mir = lambda L_, s: [(x * s, z) for x, z in L_]
    # --- hem and cuffs: turned band with a stitch groove; the hem changes colour with the side panels
    for k, w in (("hem", .021), ("cuff", .020), ("cuff_r", .020)):
        D.binding(P[k][0], True, w, .0016, .0016, NAVY)
        if k == "hem":
            Vb, Fb = D.S[-1], D.F[-1] - (D.off - len(D.S[-1])); c = Vb[Fb].mean(1); t_ = rc.BVHTree.FromPolygons(D.V.tolist(), D.F[0].tolist()); D.M[-1][[D.M[0][t_.find_nearest(rc.Vector(q))[2]] == SKY for q in c]] = SKY
    # --- piping
    for s in (1, -1):
        pipe(pin.front(rc.curve(mir(YOKE_F[:5], s), .004, 12))); pipe(pin.back(rc.curve(mir(YOKE_B[:5], s), .004, 12)))
        a = np.array(SIDE[:7] + [(58, .853)]); q = rc.curve(np.stack([a[:, 0] * D2 * .16, a[:, 1]], 1), .004, 20); pipe(pin.ring([(x / .16, z) for x, z in q], s)); a = np.array([SIDE[0], SIDE[-1], SIDE[-2], SIDE[-3], SIDE[-4]] + SIDE[-5:-9:-1] + [(124, .853)]); q = rc.curve(np.stack([a[:, 0] * D2 * .16, a[:, 1]], 1), .004, 16); pipe(pin.ring([(x / .16, z) for x, z in q], s))
        q = rc.curve([(.455 * .55, -.62 * .045), (.43 * .55, -.40 * .045), (.45 * .55, -.18 * .045), (.52 * .55, -.05 * .045), (.70 * .55, .05 * .045), (.945 * .55, .10 * .045)], .004, 14); pipe(pin.sleeve([(a_ / .55, b_ / .045) for a_, b_ in q], s), .0015)
    for k in ("armseam", "armseam_r"):                   # tonal seam all the way round; the piping lies on it and runs out into it at the armpit
        p, T, N, _ = D.frames(P[k][0], True, .0055, 3); D.cord(p, N, .0008, NAVY, True, lift=0, seg=5); i = int(np.argmin(p[:, 2])); p, N = np.roll(p, -i, 0), np.roll(N, -i, 0); z_ = pin.ma["arm"][0][2]; ok = np.flatnonzero(p[:, 2] > z_ - .1085 * gl); q, n = p[ok[0]:ok[-1] + 1], N[ok[0]:ok[-1] + 1]; D.cord(q, n, (.0016 * np.interp(np.minimum(np.arange(len(q)), np.arange(len(q))[::-1]), [0, 7], [.3, 1]))[:, None], ORANGE, lift=.25, seg=6)
    for s in (1, -1):                                    # thin line inside the shoulder film, front over the shoulder to the back
        a = pin.front(rc.curve([(x * -s, z) for x, z in SHM((130, 246), (206, 262), (270, 206), (262, 178))], .004, 2)); b = pin.back(rc.curve([(x * -s, z - .004) for x, z in SHM((262, 178), (270, 206), (206, 262), (130, 246))], .004, 2)); q = np.vstack([a[0], b[0]]); n = np.vstack([a[1], b[1]]); L_ = rc.curve(q, .0045, 2); L_, n = pin.snap(L_); D.cord(L_, _sm(n), .0015, SKY, lift=.75, flat=.45, seg=6)
    pipe(pin.belly(SHM((318, 677), (300, 740), (272, 790), (222, 900), (180, 1000), (160, 1070)), (-57 * D2, .925))); pipe(pin.belly(SHM((566, 530), (612, 625), (640, 715), (680, 800), (735, 920), (768, 1010), (779, 1060)), (57 * D2, .925)))
    for q in (SHM((205, 698), (532, 626)), SHM((532, 626), (560, 510)), SHM((205, 698), (186, 645)) + [(-.1345, 1.1865)]): D.cord(*pin.fair(*pin.front(rc.curve(q, .005, 0)), 2), .0009, DARK, lift=0, seg=5)
    # --- standing collar: outer cloth, turned orange edge, orange lining
    p, T, N, Bn = D.frames(P["neck"][0], True, .0042, 6); i0 = int(np.argmin(p[:, 1] + np.abs(p[:, 0]))); p, N, Bn = (np.roll(x, -i0, 0) for x in (p, N, Bn)); ce = p.mean(0); ang = np.abs(np.arctan2(p[:, 0], -(p[:, 1] - ce[1]))); hh = np.interp(ang, [0, .5, 1.3, 2.2, math.pi], [.043, .045, .052, .058, .060]) * gl; up = np.array([0, -.22, 1.0]); up /= np.linalg.norm(up); o = (p - ce); o -= np.outer(o @ up, up); o /= np.linalg.norm(o, axis=1, keepdims=True)
    hs = hh[:, None]; ln = lambda t, e: p + up * hs * t + o * (e + .020 * t * np.clip(np.cos(ang), -.2, 1)[:, None] - .009 * t); th = .0034
    prof = [p + Bn * .006 + N * .0004, p + Bn * .003 + N * .0016, ln(.06, .0022), ln(.25, .0034), ln(.45, .0036), ln(.65, .0032), ln(.82, .0026), ln(.90, .0022), ln(.905, .0036), ln(.96, .0040), ln(1.0, .0028), ln(1.015, .0008), ln(1.0, -.0014), ln(.95, -.0024), ln(.89, -.0020), ln(.6, .0032 - th), ln(.3, .0034 - th), ln(.05, .0022 - th), p + Bn * .006 - N * .002]
    D.collar = [[float(x) for x in q_] for q_ in prof[11][::3]]; D.sweep(np.stack(prof, 1), True, NAVY, p); D.extra.append((D.off - len(D.S[-1]), 'neck_01', np.tile(np.clip([0, 0, .06, .22, .4, .55, .68, .74, .74, .78, .8, .8, .8, .78, .72, .5, .28, .06, 0], 0, 1) * .75, len(p)))); K_ = len(prof); Fk = D.F[-1] - (D.off - len(D.S[-1])); kk = np.sort(Fk % K_, 1)[:, 1]; lowk = (Fk % K_).min(1); D.M[-1][(lowk >= 8) & (lowk < 17) & ((Fk % K_).max(1) <= 17)] = ORANGE
    D.cord(p + N * .0010 + Bn * .0005, N, .0011, DARK, True, lift=0, seg=6)
    # --- half zip: tape, teeth, two cloth lips, slider with puller, garage at the lower end
    col = np.array([prof[j][0] for j in (2, 3, 4, 5, 6, 7)])[::-1]; cn = np.repeat(o[:1], len(col), 0); zt = SH(467, 262)[1]; zb = SH(467, 552)[1]; q, n = pin.front([(0, z) for z in np.linspace(zt, zb, 60)]); X = np.vstack([col, q]); Nn = np.vstack([cn, n]); s_ = np.r_[0, np.cumsum(np.linalg.norm(np.diff(X, axis=0), axis=1))]; m = int(s_[-1] / .0037); t_ = np.linspace(0, s_[-1], m); X, Nn = (np.stack([np.interp(t_, s_, A[:, j]) for j in range(3)], 1) for A in (X, Nn))
    for _ in range(14): X[1:-1] = (X[:-2] + 2 * X[1:-1] + X[2:]) / 4; Nn[1:-1] = (Nn[:-2] + 2 * Nn[1:-1] + Nn[2:]) / 4
    Nn /= np.linalg.norm(Nn, axis=1, keepdims=True); S_ = np.array([1., 0, 0]); X = X + Nn * .0012; w = .0068
    nk = np.interp(s_[-1] - t_ * 0 - (s_[-1] - t_), [0, s_[len(col) - 1]], [.60, 0]); z0_ = D.off
    D.sweep(np.stack([X + S_ * w - Nn * .002, X + S_ * w + Nn * .0010, X + S_ * .003 + Nn * .0014, X - S_ * .003 + Nn * .0014, X - S_ * w + Nn * .0010, X - S_ * w - Nn * .002], 1), False, ORANGE, X)
    for sg in (1, -1): D.cord(X + S_ * sg * (w + .0012), Nn, .0022, NAVY, lift=.1)
    _teeth(D, X + Nn * .0014, Nn, S_, .0026, ZIP); ks = int(np.argmin(np.abs(X[:, 2] - SH(467, 300)[1]))); _slider(D, X[ks] + Nn[ks] * .0026, Nn[ks], S_, METAL, ORANGE)
    Q_ = np.vstack(D.S[-(len(D.S) - next(i for i in range(len(D.S)) if sum(len(x) for x in D.S[:i]) == z0_)):]); D.extra.append((z0_, 'neck_01', nk[np.argmin(((Q_[:, None, :] - X[None]) ** 2).sum(-1), 1)]))
    G0 = SH(467, 560)[1]; _slab(D, pin, (0, G0 - .010), 0, .0095, .0125, .0030, NAVY, DARK, .003)
    # --- chest pocket: raised welt frame, recessed zip, small slider
    c = np.array(SH(562, 447)); rot = math.radians(-14.5); _slab(D, pin, c, rot, .0125, .068, .0034, WELT, DARK, .007); ax = np.array([-math.sin(rot), math.cos(rot)]); L2 = np.linspace(.056, -.056, 36); q, n = pin.front([c + ax * v for v in L2]); s2 = np.array([math.cos(rot), 0, math.sin(rot)]); q = q + n * .0040
    D.sweep(np.stack([q + s2 * .0042 - n * .002, q + s2 * .0042 + n * .0004, q - s2 * .0042 + n * .0004, q - s2 * .0042 - n * .002], 1), False, DARK, q); _teeth(D, q + n * .0004, n, s2, .0018, METAL)
    for sg in (1, -1): D.cord(q + s2 * sg * .0050, n, .0012, WELT, lift=.2, seg=6)
    _slider(D, q[6] + n[6] * .0016, n[6], s2, METAL, METAL, .72)
    # --- own mark in place of the brand lettering: three peaks in satin stitch
    c = np.array(SH(652, 418)); e = np.array([math.cos(.72), math.sin(.72)]); f = np.array([-e[1], e[0]]); Z = [(-.020, -.004), (-.012, .007), (-.007, .000), (.001, .012), (.007, .002), (.012, .008), (.020, -.004)]; q, n = pin.front(rc.curve([c + e * a_ + f * b_ for a_, b_ in Z], .0012, 1)); D.cord(q, n, .0011, ORANGE, lift=.1, flat=.6, seg=6)
def _sm(N):
    N = N.copy()
    for _ in range(6): N[1:-1] = (N[:-2] + 2 * N[1:-1] + N[2:]) / 4
    return N / np.linalg.norm(N, axis=1, keepdims=True)
def _box(D, c, a, b, n, m, anchor):
    """boxes with half axes a, b, n (arrays k,3)"""
    c, a, b, n = (np.atleast_2d(np.asarray(x, float)) for x in (c, a, b, n)); k = len(c); sg = np.array([(x, y, z) for z in (-1, 1) for x, y in ((-1, -1), (1, -1), (1, 1), (-1, 1))]); a, b, n = (np.broadcast_to(x, (k, 3)) for x in (a, b, n)); V = c[:, None] + sg[None, :, :1] * a[:, None] + sg[None, :, 1:2] * b[:, None] + sg[None, :, 2:] * n[:, None]; F = np.array([(4, 5, 6, 7), (0, 1, 5, 4), (1, 2, 6, 5), (2, 3, 7, 6), (3, 0, 4, 7)])
    if np.dot(np.cross(a[0], b[0]), n[0]) < 0: F = F[:, ::-1]
    D.add(V.reshape(-1, 3), (F[None] + np.arange(k)[:, None, None] * 8).reshape(-1, 4), np.zeros((k * 5, 4, 2)), m, np.repeat(np.atleast_2d(anchor), 8, 0) if len(np.atleast_2d(anchor)) == k else np.repeat(np.atleast_2d(anchor)[:1], 8 * k, 0))
def _teeth(D, X, N, S, half, m):
    T = np.gradient(X, axis=0); T /= np.linalg.norm(T, axis=1, keepdims=True); sg = np.where(np.arange(len(X)) % 2, 1., -1.)[:, None]; _box(D, X + S * sg * half * .42, np.broadcast_to(S * half * .62, X.shape), T * .00115, N * .0008, m, X)
def _slider(D, c, n, s, m, mp, k=1.0):
    d = np.cross(s, n); d /= np.linalg.norm(d); d *= -np.sign(d[2]); _box(D, c, s * .0052 * k, d * .0062 * k, n * .0016 * k, m, c); _box(D, c + n * .0026 * k, s * .0016 * k, d * .0040 * k, n * .0012 * k, m, c); p = c + n * .0034 * k + d * .004 * k; _box(D, p + d * .0095 * k, s * .0030 * k, d * .0095 * k, n * .0009 * k, mp, c)
def _slab(D, pin, c, rot, hw, hl, lift, m, edge, rc_, n=14):
    """raised, rounded-corner patch in the front view plane"""
    c = np.asarray(c, float); ex, ey = np.array([math.cos(rot), math.sin(rot)]), np.array([-math.sin(rot), math.cos(rot)]); K = 9; a = np.concatenate([np.linspace(0, 90, K) + q for q in (0, 90, 180, 270)]) * D2; cx = np.repeat([hw - rc_, -(hw - rc_), -(hw - rc_), hw - rc_], K); cy = np.repeat([hl - rc_, hl - rc_, -(hl - rc_), -(hl - rc_)], K); O = np.stack([cx + rc_ * np.cos(a), cy + rc_ * np.sin(a)], 1); O = rc.curve(np.vstack([O, O[:1]]), .004, 0)[:-1]; R_ = []
    for f, h in ((1.0, -.0010), (1.0, .72), (.93, 1.0), (.55, 1.0), (.12, 1.0)):
        q, nn = pin.front([c + ex * x + ey * y for x, y in O * [f, 1 - (1 - f) * hw / hl]]); R_.append(q + nn * (h * lift if h > 0 else h)); nn0 = nn if f == 1.0 else None
        if h == .72: rim = (q + nn * lift * .72, nn)
    R_ = np.stack(R_, 1); k, r = R_.shape[:2]; I = np.arange(k * r).reshape(k, r); J = np.roll(I, -1, 0); F = np.stack([I[:, :-1], J[:, :-1], J[:, 1:], I[:, 1:]], -1).reshape(-1, 4); V = np.vstack([R_.reshape(-1, 3), R_[:, -1].mean(0)]); F = np.vstack([F, [(I[i, -1], J[i, -1], k * r, k * r) for i in range(k)]]); p = V[F]
    if (np.cross(p[:, 2] - p[:, 0], p[:, 3] - p[:, 1]) @ rim[1].mean(0)).sum() < 0: F = F[:, ::-1]
    loc = np.vstack([(O[:, None] * [1, 1]).repeat(r, 1).reshape(-1, 2) * .9, [[0, 0]]]); D.add(V, F, loc[F], m, V); D.cord(rim[0], rim[1], .0009, edge, True, lift=.2, seg=6)

LEGZ = [.715, .62, .54, .475, .40, .30, .20, .130, .084]; LEGR = [[.082, .0665, .0580, .0580, .0545, .0530, .0515, .0535, .0565], [.100, .087, .077, .072, .067, .0630, .0620, .0735, .0775], [.004, .004, .004, .005, .005, .005, .005, .005, .005]]
def hike_cage(B):
    C = g.pants(B, dict(hull_z=(.755, 1.03), d=.004, half=8, crotch_pts=3, cy=GCY, hip_rows=[.985, .945, .90, .855, .81], crotch_z=.752, leg_dx=[[0, 0], [1, 0]], leg_dy=[[.09, -.0165], [.13, -.007], [.43, -.002], [.64, -.008], [.75, -.006]],
        leg_rows=[(z, *(float(np.interp(z, LEGZ[::-1], c[::-1])) for c in LEGR)) for z in (.715, .665, .62, .58, .545, .512, .480, .448, .416, .38, .34, .30, .262, .228, .196, .166, .136, .108, .084)]))
    for i, v in enumerate(C.V):                          # the hem breaks over the instep and drops at the heel
        k = float(np.clip((.17 - v[2]) / .08, 0, 1)); cy = -.050; C.V[i][2] += k * (lambda q: q * (.022 if q > 0 else .016))(float(np.clip((cy - v[1]) / .06, -1, 1)))
    C.mirror(); C.orient(B); C.relax(B.bvh, .004, smooth=1); C.clear_overlap([(B.V, B.T)]); return C
# few, large, irregular folds. (leg 0 both/1 left/-1 right, [(angle deg: 0 front, 90 outer, 180 back, -90 inner; height)...], width, height, sharpness side)
LEG_FOLDS = [(0, [(-42, .764), (-10, .786), (25, .806), (55, .818)], .011, .0042, 1), (1, [(-50, .728), (-15, .738), (30, .762), (58, .782)], .013, .0056, 1), (-1, [(-48, .716), (-10, .722), (30, .742), (60, .756)], .013, .0056, 1),
             (1, [(-52, .690), (-25, .650), (15, .590), (45, .560)], .013, .0056, -1), (-1, [(-55, .655), (-30, .625), (5, .575), (40, .530)], .013, .0056, 1),
             (1, [(75, .580), (115, .568), (165, .588), (215, .606)], .017, .0060, 1), (-1, [(70, .560), (110, .556), (160, .578), (210, .600)], .018, .0060, 1), (1, [(125, .515), (175, .530), (235, .512)], .017, .0068, 1), (-1, [(120, .500), (175, .518), (240, .532)], .017, .0068, -1),
             (1, [(115, .492), (55, .455), (-5, .428), (-60, .440)], .013, .0058, 1), (-1, [(120, .468), (60, .456), (0, .424), (-70, .446)], .014, .0058, 1), (1, [(140, .452), (190, .428), (235, .446)], .016, .0036, 1), (-1, [(150, .430), (200, .410), (245, .425)], .016, .0036, 1),
             (1, [(75, .385), (45, .345), (5, .300), (-35, .280)], .013, .0046, 1), (-1, [(-70, .355), (-35, .318), (15, .272), (50, .262)], .013, .0046, 1), (1, [(-90, .232), (-30, .208), (30, .216), (90, .242)], .014, .0050, 1), (-1, [(-95, .214), (-40, .222), (20, .202), (85, .226)], .014, .0050, 1),
             (1, [(80, .170), (10, .160), (-60, .176)], .012, .0046, -1), (-1, [(95, .176), (30, .168), (-50, .157)], .012, .0046, 1), (1, [(130, .190), (185, .170), (240, .185)], .013, .0040, 1), (-1, [(135, .178), (190, .195), (240, .180)], .013, .0040, -1)]
# outline of the reference: height, front y, back y, how far the outer edge moves out
LEG_FIT = [(.90, -.222, 0, 0), (.85, -.218, -.006, .002), (.81, -.218, -.007, .009), (.75, -.209, -.018, .011), (.71, -.202, -.023, .010), (.67, -.196, -.028, .009), (.63, -.189, -.032, .007), (.59, -.182, -.037, .006), (.55, -.175, -.038, .005), (.51, -.168, -.036, .002), (.47, -.159, -.030, .002), (.43, -.148, -.024, .002), (.39, -.137, -.017, 0), (.35, -.130, -.011, 0), (.31, -.124, -.007, .003), (.27, -.119, -.002, .004), (.23, -.115, .002, .003), (.19, -.113, .003, 0)]
def leg_fit(V):
    """scale each height of the smoothed trousers onto the outline; the front line stays straight"""
    A = np.array(LEG_FIT)[::-1]; z = V[:, 2]; ax = np.abs(V[:, 0]); g_ = np.arange(.16, .92, .01); E = []
    for q in g_: m = np.abs(z - q) < .012; E.append((V[m, 1].min(), V[m, 1].max(), ax[m].min() if q < .74 else 0, ax[m].max()))
    E = np.array(E)
    for _ in range(4): E[1:-1] = (E[:-2] + 2 * E[1:-1] + E[2:]) / 4
    f0, b0, i0, o0 = (np.interp(z, g_, E[:, j]) for j in range(4)); f1, b1, do = (np.interp(z, A[:, 0], A[:, j]) for j in (1, 2, 3)); k = rc.ss((z - .16) / .06) * rc.ss((.90 - z) / .05); W = V.copy()
    W[:, 1] += k * ((f1 + (V[:, 1] - f0) / (b0 - f0) * (b1 - f1)) - V[:, 1]); W[:, 0] += k * np.sign(V[:, 0]) * do * np.clip((ax - i0) / (o0 - i0), 0, 1); return W
def hike_drape(V, F, R, ma, B, form):
    A = np.array(ma["leg"]); z = V[:, 2]; ax = np.abs(V[:, 0]); cx, cy = (np.interp(z, A[::-1, 2], A[::-1, j]) for j in (0, 1)); th = np.degrees(np.arctan2(ax - cx, -(V[:, 1] - cy))); V = rc.smooth(V, rc.edges_of(F), 60, .5, rc.ss((.84 - z) / .06) * rc.ss((z - .12) / .04)); V = leg_fit(V); N = rc.vnormals(V, F); h = np.zeros(len(V))
    for sd, pts, w, amp, sh in LEG_FOLDS:
        c = rc.curve([(a * .001, q) for a, q in pts], .004, 6); a_, z_ = c[:, 0] * 1000, c[:, 1]
        if a_[0] > a_[-1]: a_, z_ = a_[::-1], z_[::-1]
        t = np.where(th < a_[0] - 40, th + 360, th); u = (z - np.interp(t, a_, z_)) * sh; en = rc.ss((t - a_[0]) / 40 + .35) * rc.ss((a_[-1] - t) / 40 + .35) * (1 if sd == 0 else V[:, 0] * sd > 0) * (1 - .65 * np.exp(-(th / 30) ** 2) * rc.ss((z - .46) / .05)); amp = amp * 1.4; h += amp * en * np.where(u > 0, np.exp(-(u / (w * 1.35)) ** 2), np.exp(-(u / (w * .72)) ** 2)) - .35 * amp * en * np.exp(-((u + 1.7 * w) / w) ** 2)
    n = rc.smooth(np.random.default_rng(5).normal(size=(len(V), 1)), rc.edges_of(F), 260)[:, 0]; k = rc.ss((.80 - z) / .04) * rc.ss((z - .100) / .02); return V + N * ((h + n / np.abs(n).max() * .0025) * k)[:, None]
def hike_parts(D, P, gu, gl):
    D.binding(P["waist"][0], True, .030, .0016, .0012, 1)
    for k in ("cuff", "cuff_r"): D.binding(P[k][0], True, .024, .0015, .0014, 0); p, T, N, Bn = D.frames(P[k][0], True, .005, 2); q, n = D.pins.snap(p + Bn * .0255); D.cord(q, _sm(n), .0009, 1, True, lift=.35, seg=6)
    for k in ("side", "side_r"): p, T, N, _ = D.frames(P[k][0], False, .006, 2); p, N = p[3:-3], N[3:-3]; D.cord(p, N, .0013, 1, lift=.1, seg=6)
    pin = D.pins
    for s in (1, -1):                                    # slanted front pockets: the mouth gapes, dark lining behind a turned, stitched edge
        q, n = pin.ring([(a * .01, z) for a, z in rc.curve([(.62, .915), (.80, .872), (1.02, .820), (1.20, .772)], .02, 6) * [100, 1]], s); q = rc.curve(q, .005, 4); q, n = pin.snap(q); n = _sm(n); T_ = np.gradient(q, axis=0); T_ /= np.linalg.norm(T_, axis=1, keepdims=True); b = np.cross(T_, n); b *= np.sign(b[:, :1] * s); g_ = np.interp(np.linspace(0, 1, len(q)), [0, .55, 1], [1, 1, .15])[:, None]
        D.sweep(np.stack([q - b * .0010 - n * .001, q + n * .0010, q + b * .0065 * g_ + n * .0009, q + b * .0070 * g_ - n * .001], 1), False, 1, q); D.cord(q - b * .0010, n, .0024, 0, lift=.35, seg=6); D.cord(q - b * .0075, n, .0007, 1, lift=.25, seg=5); D.cord(q + b * .0072 * g_, n, .0012, 0, lift=.2, seg=5)
    fz = np.linspace(.868, .776, 20); f0, n0 = pin.front([(.0012, z) for z in fz]); D.cord(f0, _sm(n0), .0011, 1, lift=.05, seg=5)      # fly: centre seam, turned edge and the curved row of stitching
    lo = np.linspace(.776, .757, 6); q, n = pin.front([(.0012, z) for z in lo]); D.cord(q, _sm(n), .0010, 1, lift=.05, seg=5); q, n = pin.front(rc.curve([(.030, .868), (.0295, .815), (.026, .795), (.014, .780), (.0015, .775)], .004, 5)); D.cord(q, _sm(n), .0009, 1, lift=.2, seg=5)

TORSO = ["pelvis", "spine", "clavicle"]
GARMENTS = {
    "grandma_shirt": dict(cage=shirt_cage, levels=2, keep=12, drape=shirt_drape, crease=True, parts=shirt_parts, mats=["burgundy", "burgundy_rib"], clear=.004, after=.0045, weights=dict(allow=TORSO + ["upperarm", "lowerarm"], smooth=3, under="Vest")),
    "grandma_vest": dict(cage=vest_cage, levels=2, sim=2, keep=6, drape=vest_drape, shape=vest_shape, parts=vest_parts, sharp="front", mats=["leopard", "vest_trim", "vest_red", "button", "vest_pipe"], clear=.013, layers=["Shirt", "Pants"], weights=dict(allow=TORSO + ["upperarm", "thigh"], smooth=8, scale={"thigh": .2, "upperarm": .08})),
    "grandma_pants": dict(cage=pants_cage, levels=2, sim=2, keep=12, drape=pants_drape, parts=pants_parts, mats=["floral", "pants_trim"], clear=.003, weights=dict(allow=["pelvis", "spine_01", "thigh", "calf"], smooth=1)),
    "grandma_shoes": dict(rigid=shoe_master, mats=["shoe_upper", "shoe_gore", "shoe_sole", "shoe_tread"], weights=dict(allow=["foot", "ball"])),
    "grandpa_fleece": dict(form="extra_grandpa", covers="Pants", cover_margin=.085, handover=dict(top=(-.085, .058), mid=(-.034, .050)), part="Top", cage=fleece_cage, levels=2, sim=2, keep=12, drape=fleece_drape, folds=FLEECE_FOLDS, shape=fleece_shape, cut=fleece_cut, panels=fleece_panels, parts=fleece_parts, mats=["fl_navy", "fl_char", "fl_sky", "fl_film", "fl_orange", "fl_zip", "fl_metal", "fl_welt", "fl_dark"], clear=.006, layers=["Pants"], weights=dict(allow=TORSO + ["upperarm", "lowerarm", "thigh"], smooth=8, scale={"thigh": .2})),
    "hiking_pants": dict(form="extra_grandpa", part="Pants", hide_legs=.93, hem_foot=(.72, .165, .105), cage=hike_cage, levels=2, sim=2, keep=12, drape=hike_drape, parts=hike_parts, mats=["hk_cloth", "hk_trim"], clear=.004, weights=dict(allow=["pelvis", "spine_01", "thigh", "calf"], smooth=1)),
    "trek_shoes": dict(form="extra_grandpa", part="Shoes", rigid=lambda B: trek_master(B), skin_mat=6, sock_top=.150, soft=[4], mats=["tk_upper", "tk_overlay", "tk_sole", "tk_tread", "tk_lace", "tk_eye", "tk_sock"], weights=dict(allow=["foot", "ball"]))}
