"""Tileable PBR fabric detail (normal + roughness) and the two prints. Height fields are drawn at real scale, see SIZE (metres per tile)."""
import numpy as np, math, random, os
from PIL import Image, ImageDraw, ImageFilter
O = os.path.join(os.path.abspath(__file__).split("/promo/tools/")[0].split("/work/")[0], "work/wardrobe_tex"); os.makedirs(O, exist_ok=True); N = 1024
SIZE = dict(jersey=.06, rib=.06, twill=.05, fleece=.10, leather=.08, leopard=.215, floral=.40, melange=.16)
U, V = np.meshgrid(np.arange(N) / N, np.arange(N) / N); rng = np.random.default_rng(3)
def fnoise(beta, lo=1, hi=512, seed=0):
    r = np.random.default_rng(seed); f = np.fft.fft2(r.normal(size=(N, N))); k = np.hypot(np.fft.fftfreq(N) [:, None] * N, np.fft.fftfreq(N)[None] * N); k[0, 0] = 1; f *= np.where((k >= lo) & (k <= hi), k ** -beta, 0); h = np.fft.ifft2(f).real; return h / h.std()
def save(name, h, mm, rough):
    """h in 0..1, mm = relief height; normal map tangent space, OpenGL"""
    d = SIZE[name] / N; hh = h * mm / 1000; gx = (np.roll(hh, -1, 1) - np.roll(hh, 1, 1)) / (2 * d); gy = -(np.roll(hh, -1, 0) - np.roll(hh, 1, 0)) / (2 * d); n = np.stack([-gx, -gy, np.ones_like(gx)], -1); n /= np.linalg.norm(n, axis=-1, keepdims=True)
    Image.fromarray(((n * .5 + .5) * 255).round().astype(np.uint8)).save(f"{O}/{name}_n.png"); Image.fromarray((np.clip(rough, 0, 1) * 255).astype(np.uint8)).save(f"{O}/{name}_r.png")
def wales(nu, nv):                                      # knit V-stitches
    a = (U * nu) % 1; s = np.abs(a - .5) * 2; b = (V * nv + s * .55) % 1; return np.clip(np.sin(np.pi * np.clip(s * 1.05, 0, 1)) ** .6, 0, 1) * (.45 + .55 * np.sin(np.pi * b) ** .8)
h = wales(48, 56); save("jersey", h * .85 + .08 * fnoise(.5, seed=1), .22, .86 - .08 * h + .02 * fnoise(1, seed=2))
r = np.abs(np.sin(np.pi * U * 16)) ** .55; save("rib", r * .8 + .2 * wales(64, 56), 1.0, .84 - .06 * r)
t = (.5 + .5 * np.sin(2 * np.pi * (U * 40 + V * 40))) ** .7 * (.7 + .3 * np.sin(2 * np.pi * V * 80)); save("twill", t + .1 * fnoise(.6, seed=4), .16, .80 - .07 * t + .025 * fnoise(1, seed=5))
f = fnoise(1.1, 14, 400, 6); f = (f - f.min()) / np.ptp(f); save("fleece", f, 1.5, .93 - .05 * f)
l = fnoise(1.5, 20, 300, 7); l = (l - l.min()) / np.ptp(l); save("leather", l, .35, .62 + .10 * (l - .5) + .02 * fnoise(1, seed=8))

def wrap(d, fn, x, y, r):
    for dx in (-N * 2, 0, N * 2):
        for dy in (-N * 2, 0, N * 2):
            if -r < x + dx < 2 * N + r and -r < y + dy < 2 * N + r: fn(d, x + dx, y + dy)
def poisson(rg, dm, n):
    P = np.zeros((0, 2)); M = 2 * N
    for _ in range(n):
        p = np.array([rg.random() * M, rg.random() * M])
        if len(P): q = np.abs(P - p); q = np.minimum(q, M - q)
        if not len(P) or np.hypot(*q.T).min() > dm: P = np.vstack([P, p])
    return P
def blob(rg, r, j=.18, k=40):
    ph = [(rg.uniform(0, 6.28), rg.uniform(0, 1) / m) for m in (2, 3, 4, 5)]; return [(r * (1 + j * sum(a * math.cos(m * t + p) for m, (p, a) in zip((2, 3, 4, 5), ph))) * math.cos(t), r * (1 + j * sum(a * math.cos(m * t + p) for m, (p, a) in zip((2, 3, 4, 5), ph))) * math.sin(t)) for t in np.linspace(0, 6.283, k, endpoint=False)]
def leopard():
    from scipy.spatial import cKDTree
    rg = random.Random(4); P = poisson(rg, 2 * N / 14.5, 9000) / (2 * N); r = np.random.default_rng(5); T = np.concatenate([P + [i, j] for i in (-1, 0, 1) for j in (-1, 0, 1)]); m = len(P)
    wx, wy = fnoise(1.6, 3, 40, 21) * .009, fnoise(1.6, 3, 40, 22) * .009; Q = np.stack([U + wx, V + wy], -1).reshape(-1, 2); d, i = cKDTree(T).query(Q, k=2); c = i[:, 0] % m; e = (d[:, 1] - d[:, 0]) / 2 * 14.5; rad = d[:, 0] * 14.5
    v = Q - T[i[:, 0]]; th = np.arctan2(v[:, 1], v[:, 0]); ph, sz, k = r.uniform(0, 6.28, m)[c], r.uniform(.40, .52, m)[c], r.integers(2, 4, m)[c]; e = np.minimum(e, 1); n1 = fnoise(1, 8, 120, 23).ravel() * .035
    sm = lambda x, w=.05: np.clip(x / w + .5, 0, 1); body = sm(e - .075 + n1) * sm(sz * 1.22 - rad + n1); core = sm(e - .17 + n1) * sm(sz * .68 - rad + n1); gap = sm(np.cos(k * th + ph) - .74 + n1 * 3, .25)
    base = np.array([100, 73, 84.]); dark = np.array([[66, 31, 40], [76, 34, 43], [60, 30, 39]])[r.integers(0, 3, m)][c]; hot = np.array([[120, 48, 57], [110, 44, 54], [102, 42, 51], [124, 53, 60]])[r.integers(0, 4, m)][c]
    a = base[None] + (dark - base) * (body * (1 - .85 * gap))[:, None]; a += (hot - a) * core[:, None]; a = a.reshape(N, N, 3) * (1 + .05 * fnoise(.6, 40, 500, 11))[..., None]; Image.fromarray(np.clip(a, 0, 255).astype(np.uint8)).save(O + "/leopard.png")
def floral():
    rg = random.Random(9); im = Image.new("RGB", (2 * N, 2 * N), (38, 35, 32)); d = ImageDraw.Draw(im)
    for x, y in poisson(rg, 90, 5000):                   # leaves
        a = rg.random() * 6.3; Ln = rg.uniform(50, 95); c = rg.choice([(50, 52, 46), (56, 50, 45), (46, 45, 41), (60, 47, 43)]); u = (math.cos(a), math.sin(a)); P = [(t * Ln, math.sin(math.pi * (t + 1) / 2) * Ln * .3) for t in np.linspace(-1, 1, 14)]; P += [(p, -q) for p, q in P[::-1]]
        def f(d, x, y): d.polygon([(x + p * u[0] - q * u[1], y + p * u[1] + q * u[0]) for p, q in P], fill=c); d.line([x - u[0] * Ln, y - u[1] * Ln, x + u[0] * Ln, y + u[1] * Ln], fill=tuple(int(v * .8) for v in c), width=2)
        wrap(d, f, x, y, 110)
    pal = [(80, 46, 48), (72, 40, 44), (68, 68, 68), (78, 58, 53), (74, 64, 62), (86, 49, 50), (78, 44, 47)]
    for x, y in poisson(rg, 186, 9000):                  # layered roses with shaded petal rims
        R = rg.choice([rg.uniform(62, 85), rg.uniform(95, 130), rg.uniform(110, 145)]); base = np.array(rg.choice(pal), float); sh = []
        for r, k, s in ((1, 5, .80), (.66, 5, .98), (.36, 4, 1.10), (.16, 3, .85)):
            o = rg.random() * 6
            for q in range(k): t = o + 6.283 * q / k; sh.append((math.cos(t) * R * r * .58, math.sin(t) * R * r * .58, blob(rg, R * r * .60, .16, 30), base * s * rg.uniform(.9, 1.08)))
        def f(d, x, y):
            for a, b, B, c in sh:
                for z, m in ((1, .74), (.94, .92), (.80, 1), (.5, 1.05)): d.polygon([(x + a + p * z, y + b + q * z) for p, q in B], fill=tuple(int(min(v * m, 255)) for v in c))
        wrap(d, f, x, y, 190)
    a = np.asarray(im.filter(ImageFilter.GaussianBlur(1.8)).resize((N, N), 1), float); a = a * 1.03 + 4; a *= (1 + .05 * fnoise(.5, 40, 500, 12))[..., None]; Image.fromarray(np.clip(a, 0, 255).astype(np.uint8)).save(O + "/floral.png")
leopard(); floral()
def melange():                                           # heather grey yarn: short streaks across the piece
    r = np.random.default_rng(31); f = np.fft.fft2(r.normal(size=(N, N))); kx, ky = np.fft.fftfreq(N)[None] * N, np.fft.fftfreq(N)[:, None] * N; h = np.fft.ifft2(f * np.exp(-(kx / 34) ** 2 - (ky / 190) ** 2) * (np.hypot(kx, ky) > 5)).real; h /= h.std(); g_ = np.fft.ifft2(f * np.exp(-(kx / 160) ** 2 - (ky / 300) ** 2)).real; g_ /= g_.std()
    v = 1 + .075 * np.clip(h, -2.5, 2.5) + .05 * np.clip(g_, -2, 2); Image.fromarray(np.clip(np.array([84, 84, 87.]) * v[..., None], 0, 255).astype(np.uint8)).resize((512, 512), 3).save(O + "/melange.png")
melange()
