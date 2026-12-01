"""preacher_curl_dumbbell: move the whole bench (arm pads + seat + posts together) by (dy, dz) and find the
smallest move that leaves <= 8 mm everywhere (read-only)."""
import json, numpy as np, measure as M
key = 'preacher_curl_dumbbell'
man = json.loads((M.VIEW / 'data/wgm_manifest.json').read_text()); cat = M.S.catalog((M.VIEW / 'data/parts.bin').read_bytes())
_, n, parts = M.S.load_parts(M.VIEW, key, cat, man)
human, reg, btri, ti, u1, u2, sreg = M.body_setup(key)
h = len(human); hframe = np.rint(np.arange(h) * (n - 1) / max(h - 1, 1)).astype(int)
names = ['arm_pad#r9', 'arm_pad.001#r10', 'seat#r13', 'seat_post#r14', 'pad_post#r11', 'pad_post.001#r12']
P = [p for p in parts if p.name in names]
FR = {i: M.Frame(human[i], reg, btri, ti, u1, u2, sreg, set()) for i in range(0, h, 4)}
def worst(sh, frs, stop=None):
    w = 0.
    for p in P:                     # pads first: they fail fastest
        for i in frs:
            w = max(w, FR[i].depth(p, hframe[i], sh)[0] * 1000)
            if stop is not None and w > stop:
                return w
    return w
best = None
for dz in range(0, -125, -10):
    for dy in range(-100, 101, 20):
        w = worst(np.array([0, dy, dz]) / 1000, list(FR), 8)
        if w <= 8:
            d = (dy * dy + dz * dz) ** .5
            if best is None or d < best[0]:
                best = (d, dy, dz, w)
print('grid best (every 4th frame)', best)
if best:
    _, dy, dz, _ = best
    FR = {i: M.Frame(human[i], reg, btri, ti, u1, u2, sreg, set()) for i in range(h)}
    sh = np.array([0, dy, dz]) / 1000
    w = worst(sh, range(h))
    gaps = {p.name: max(FR[i].gap(p, hframe[i], sh) for i in range(h)) * 1000 for p in P if 'post' not in p.name}
    print('all frames worst', round(w, 1), 'body gap max per pad', {k: round(v, 1) for k, v in gaps.items()})

# no move cleared it: report the move with the smallest remaining depth (pads + seat only, posts left out)
P = [p for p in P if 'post' not in p.name]
FR = {i: M.Frame(human[i], reg, btri, ti, u1, u2, sreg, set()) for i in range(0, h, 4)}
low = (1e9, None)
for dz in range(0, -165, -15):
    for dy in range(-150, 151, 25):
        w = worst(np.array([0, dy, dz]) / 1000, list(FR), low[0])
        if w < low[0]:
            low = (w, (dy, dz))
print('smallest remaining depth over the grid (pads + seat):', round(low[0], 1), 'mm at dy, dz =', low[1])
