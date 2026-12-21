"""Orthographic, flat-shaded CPU rasterizer for Blender evaluated poses."""

from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

D = Path(__file__).resolve().parents[1] / "cast/renders/head_v2_review"
db = dict(np.load(D / "surfaces.npz"))
names = ["aqua", "red", "grandpa", "pink"]
colors = {
    "trainer": [156, 165, 164],
    "aqua": [89, 201, 207],
    "red": [224, 96, 94],
    "grandpa": [186, 202, 207],
    "pink": [228, 165, 184],
}


def tile(k, pose="before", az=0, el=0, stress=False):
    b = k + "_"
    prefix = b + ("" if pose == "before" else "new")
    t = db[b + pose + "t"] if pose.startswith("p") else db[prefix + "t"]
    ids = db[prefix + "ids"]
    x = (db[b + pose] - db[b + "center"]) * db[b + "scale"]
    a, e = np.radians([az, el])
    c, s = np.cos(a), np.sin(a)
    ce, se = np.cos(e), np.sin(e)
    R = np.array([[c, s, 0], [-s * se, c * se, ce], [s * ce, -c * ce, se]])
    if stress:
        x[:, 2] += 0.102
        x[:, 1] += 0.016
    else:
        x[:, 2] += 0.038
    v = np.einsum("ij,kj->ik", x, R)
    w, h = 520, 612
    z = np.full((h, w), -2.0)
    out = np.full((h, w, 3), [233, 237, 239], np.uint8)
    tri = v[t]
    normals = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
    fn = np.zeros((ids.max() + 1, 3))
    np.add.at(fn, ids, normals)
    fn /= np.maximum(np.linalg.norm(fn, axis=1, keepdims=True), 1e-15)
    light = (
        0.52
        + 0.42 * np.maximum(0, np.einsum("ij,j->i", fn, [-0.47, 0.65, 0.59]))
        + 0.17 * np.maximum(0, np.einsum("ij,j->i", fn, [0.85, 0.4, -0.3]))
        + 0.13 * fn[:, 1]
    )
    rgb = np.clip(light[:, None] * colors[k], 0, 255).astype(np.uint8)
    tri[:, :, :2] *= w / (0.299 if stress else 0.334)
    tri[:, :, 0] += w / 2
    tri[:, :, 1] = h / 2 - tri[:, :, 1]
    low = np.maximum(np.floor(tri[:, :, :2].min(1)).astype(int), 0)
    high = np.minimum(np.ceil(tri[:, :, :2].max(1)).astype(int) + 1, [w, h])
    for j in np.where((low < high).all(1) & (normals[:, 2] > 0))[0]:
        l, u = low[j]
        r, d = high[j]
        p, q, f = tri[j]
        A, B, C = q - p
        E, F, G = f - p
        if abs(A * F - B * E) < 1e-9:
            continue
        y, xg = np.ogrid[u:d, l:r]
        X = xg - p[0]
        Y = y - p[1]
        i = (X * F - Y * E) / (A * F - B * E)
        m = (A * Y - B * X) / (A * F - B * E)
        Z = p[2] + i * C + m * G
        mask = (i >= 0) & (m >= 0) & (i + m <= 1) & (Z > z[u:d, l:r])
        z[u:d, l:r][mask] = Z[mask]
        out[u:d, l:r][mask] = rgb[ids[j]]
    return Image.fromarray(out).resize((360, 424), Image.Resampling.LANCZOS)


def sheet(file, title, cols, rows):
    im = Image.new("RGB", (132 + 368 * len(cols), 122 + 432 * len(rows)), (19, 30, 41))
    draw = ImageDraw.Draw(im)

    def text(x, y, msg, size=22, color="#d9e4eb"):
        draw.text(
            (x, y),
            msg,
            font=ImageFont.truetype(
                "/System/Library/Fonts/Supplemental/Arial Bold.ttf", size
            ),
            fill=color,
        )

    text(18, 14, title, 31, "#78e6dc")
    for j, col in enumerate(cols):
        text(138 + 368 * j, 74, col)
    for i, (label, cells) in enumerate(rows):
        text(10, 293 + i * 432, label, 20)
        for j, args in enumerate(cells):
            im.paste(tile(*args), (124 + 368 * j, 110 + 432 * i))
    im.save(D / (file + ".png"))


sheet(
    "compare_front_5cast",
    "01   /   HEAD STUDY     +     ORTHOGRAPHIC FRONT",
    ["188   /   CONTROL", "AQUA", "RED", "GRANDPA", "PINK"],
    [
        (p.upper(), [("trainer",)] + [(k, p) for k in names])
        for p in ("before", "after")
    ],
)
sheet(
    "angles_master_4cast",
    "02   /   SILHOUETTE     +     REST",
    ["FRONT", "THREE QUARTER", "PROFILE", "BACK", "UNDER CHIN"],
    [
        (
            k.upper(),
            [
                (k, "after", a, e)
                for a, e in [(0, 0), (45, 0), (90, 0), (180, 0), (0, -32)]
            ],
        )
        for k in names
    ],
)
sheet(
    "stress_neck_deform",
    "03   /   NECK     +     ACTIVE RANGE",
    ["TURN +45", "TURN -45", "FLEX 25", "EXTEND 20", "TILT +15", "TILT -15"],
    [
        (
            k.upper(),
            [(k, "p" + str(i), a, 0, True) for i, a in enumerate([0, 0, 85, 85, 0, 0])],
        )
        for k in names
    ],
)
