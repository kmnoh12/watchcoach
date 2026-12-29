#!/usr/bin/env python3
"""구글 플레이 시안 C: 바닥과 기기는 앱 색 하나, 읽을 것(제목과 앱 화면)만 검게.

  python3 promo/store/C/make.py                       # 네 장 전부 최종 품질
  python3 promo/store/C/make.py --only 01 --draft     # 작은 크기로 구도만
  python3 promo/store/C/make.py --no-render           # 지난 렌더에 글자만 다시

입력: raw/의 실제 앱 캡처, promo/models/galaxy_watch8.blend, galaxy_s25_ultra.blend. tmp/는 다시 만들어지는 중간 렌더.
"""
import argparse
import json
import math
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

REPO = Path(__file__).resolve().parents[3]
WORK = REPO / "promo/store/C"
RAW, TMP, OUT = WORK / "raw", WORK / "tmp", WORK / "out"
BLENDER = "/Applications/Blender.app/Contents/MacOS/Blender"
FONT = REPO / "promo/parts/fonts/NotoSansKR.ttf"

SUB = 48
AQUA, YELLOW, INK = "63d6de", "ffd75f", (8, 12, 14)
MARGIN, TITLE, LEAD = 84, 160, 1.12          # 모든 폰 장이 같은 여백·글자 크기·줄 간격

COUNT, REST = RAW / "wear/wear_ko_01_counting_hi.png", RAW / "wear/wear_ko_02_rest_hi.png"
TABLE = (63, 1284, 1377, 2200)          # 세트 표 전체
SETS = RAW / "phone/store_ko_06_watch_phone.png"


def piece(name, source, box, pad=(0, 0)):
    """앱 캡처에서 그대로 잘라 낸 조각. pad는 위아래에 같은 바탕색으로 두는 여백. 크기 비율(높이/폭)도 돌려준다."""
    out = TMP / f"piece_{name}.png"
    TMP.mkdir(parents=True, exist_ok=True)
    cut = Image.open(source).convert("RGB").crop(box)
    img = Image.new("RGB", (cut.width, cut.height + sum(pad)), cut.getpixel((cut.width // 2, 2)))
    img.paste(cut, (0, pad[0]))
    img.save(out)
    return str(out), img.height / img.width


UP = [-90, 0, 0]          # 기기 화면이 카메라를 똑바로 본다
DIST = 900


class Page:
    """그림 좌표(px)로 놓으면 높이에 따른 원근을 되돌려, 지시한 자리와 크기 그대로 찍히게 한다."""

    def __init__(self, size, color, ppm=10, **text):
        self.size, self.ppm, self.items = size, ppm, []
        self.job = dict(size=size, color=color, cam=dict(at=[0, 0, 0], dist=DIST, ppm=ppm, px=[size[0] / 2, size[1] / 2]), **text)

    def put(self, kind, cx, cy, z, scale, **more):
        k = self.ppm * DIST / (DIST - z)
        self.items.append(dict(kind=kind, at=[(cx - self.size[0] / 2) / k, (self.size[1] / 2 - cy) / k, z], rot=UP, **scale(k), **more))
        return self

    def flat(self, kind, cx, cy, z, make):
        """바닥에 놓는 도형. make(k)는 px를 mm로 바꾸는 k를 받아 치수를 돌려준다."""
        k = self.ppm * DIST / (DIST - z)
        self.items.append(dict(kind=kind, at=[(cx - self.size[0] / 2) / k, (self.size[1] / 2 - cy) / k, z], **make(k)))
        return self

    def reps(self, cy, width, height, done, total):
        """막대 하나가 한 번. 센 만큼은 제목과 같은 검정, 남은 만큼은 바닥색. 제목과 같은 여백 안을 고르게 채운다."""
        step = (self.size[0] - 2 * MARGIN - width) / (total - 1)
        half = (height - width) / 2
        for i in range(total):
            self.flat("tube", MARGIN + width / 2 + step * i, cy, width / 2 / self.ppm, lambda k: dict(
                pts=[[0, half / k], [0, -half / k]], radius=width / 2 / k, tone="ink" if i < done else "paint"))
        return self

    def dial(self, cx, cy, radius, left):
        """남은 시간만큼 남아 있는 원판. left는 0~1."""
        return self.flat("pie", cx, cy, 0, lambda k: {"r": radius / k, "depth": 5, "from": 0, "to": 360 * left, "tone": "deep"})

    def watch(self, cx, cy, width, screen, sink=.92):
        s = width / 43.7 / self.ppm
        return self.put("watch", cx, cy, 73.6 * s * sink, lambda k: dict(scale=width / 43.7 / k), screen=str(screen))

    def phone(self, cx, top, width, screen):
        return self.put("phone", cx, top + 81.4 * width / 77.6, 4.3 * width / 77.6 / self.ppm, lambda k: dict(scale=width / 77.6 / k), screen=str(screen))

    def slab(self, cx, cy, width, cut, z, radius):
        img, ratio = cut
        return self.put("slab", cx, cy, z, lambda k: dict(w=width / k, h=width * ratio / k, depth=3, radius=radius / k), screen=img)

    def done(self):
        return dict(self.job, items=self.items)


def on_phone(top, width, y):
    """폰 화면 캡처의 세로 y(px)가 그림에서 놓이는 높이."""
    return top + (81.4 - (.5 - y / 3120) * 158.2) * width / 77.6


def shots():
    table = piece("table", SETS, TABLE)
    page = [1080, 1920]
    p2, w2 = 440, 690
    return {
        "phone_01_ko": Page(page, AQUA, title="자동 횟수 측정", sub="손목 움직임 인식 · 실시간 심박")
            .reps(1694, 54, 180, 7, 10).watch(540, 960, 750, COUNT, .6).done(),
        "phone_02_ko": Page(page, AQUA, title="세트 기록", sub="무게 · 횟수 · 지난 기록 · 볼륨")
            .phone(540, p2, w2, SETS)
            .slab(540, on_phone(p2, w2, 1790), 884, table, 18, 40).done(),
        "phone_04_ko": Page(page, YELLOW, title="휴식 타이머", sub="남은 시간 · 다음 세트 · 10초 조절", ambient=.8, key=11, exposure=-.87, deep="f0a928")
            .dial(540, 1150, 600, 70 / 90).watch(540, 1150, 740, REST, .6).done(),
        "feature_ko": Page([1024, 500], AQUA, ppm=5, draw=feature_text)
            .phone(858, 44, 280, SETS).watch(572, 250, 250, COUNT, .6).done(),
    }


def feature_text(img):
    title(img, "워치코치", 56, 166, 96)
    title(img, "워치가 세고\n폰에 기록", 59, 290, 40, 700, -.02)


def tracked(draw, xy, text, font, fill, tracking):
    """자간을 좁힌 한 줄. 끝난 자리의 x를 돌려준다."""
    x, y = xy
    for ch in text:
        draw.text((x, y), ch, font=font, fill=fill)
        x += draw.textlength(ch, font=font) + tracking
    return x


def black(size, weight=900):
    f = ImageFont.truetype(str(FONT), size)
    f.set_variation_by_axes([weight])
    return f


def title(img, text, x, top, size, weight=900, tracking=-.045):
    """첫 줄 글자의 실제 위쪽을 top에, 왼쪽 획을 x에 맞춘다."""
    d, f = ImageDraw.Draw(img), black(size, weight)
    for i, line in enumerate(text.split("\n")):
        box = f.getbbox(line[0])
        tracked(d, (x - box[0], top - f.getbbox("횟")[1] + round(i * size * LEAD)), line, f, INK, size * tracking)


def compose(name, shot):
    img = Image.open(TMP / f"C_{name}.png").convert("RGB")
    if img.size != tuple(shot["size"]):
        img = img.resize(shot["size"], Image.LANCZOS)
    if "title" in shot:
        title(img, shot["title"], MARGIN, 104, TITLE)
        title(img, shot["sub"], MARGIN + 4, 296, SUB, 700, -.02)
    if "draw" in shot:
        shot["draw"](img)
    OUT.mkdir(parents=True, exist_ok=True)
    img.save(OUT / f"{name}.png", optimize=True)


def sheet(names):
    gap, h = 40, 1120
    ims = [Image.open(OUT / f"{n}.png") for n in names]
    phones = [i.resize((630, h), Image.LANCZOS) for i in ims if i.height == 1920]
    width = gap + len(phones) * (630 + gap)
    fw = width - 2 * gap
    fh = round(fw * 500 / 1024)
    out = Image.new("RGB", (width, h + fh + 3 * gap), (250, 250, 250))
    for i, p in enumerate(phones):
        out.paste(p, (gap + i * (630 + gap), gap))
    for i in ims:
        if i.height == 500:
            out.paste(i.resize((fw, fh), Image.LANCZOS), (gap, h + 2 * gap))
    out.save(OUT / "sheet_C.png", optimize=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", nargs="+")
    ap.add_argument("--draft", action="store_true")
    ap.add_argument("--no-render", action="store_true")
    ap.add_argument("--scale", type=float, default=1.5)
    a = ap.parse_args()
    every = shots()
    todo = {n: s for n, s in every.items() if not a.only or any(o in n for o in a.only)}
    if not a.no_render:
        TMP.mkdir(parents=True, exist_ok=True)
        jobs = [{**{k: v for k, v in s.items() if k not in ("title", "sub", "draw")}, "out": str(TMP / f"C_{n}.png")} for n, s in todo.items()]
        path = TMP / "C_jobs.json"
        path.write_text(json.dumps(jobs, ensure_ascii=False))
        run = subprocess.run([BLENDER, "-b", "--factory-startup", "--python-exit-code", "1", "--python", str(WORK / "render.py"),
                              "--", str(path), *(("0.4", "48") if a.draft else (str(a.scale), "80"))], capture_output=True, text=True)
        if run.returncode or run.stdout.count("RENDERED") != len(jobs):
            raise SystemExit(run.stdout[-2500:] + run.stderr[-2500:])
    for n, s in todo.items():
        compose(n, s)
        print(OUT / f"{n}.png")
    if all((OUT / f"{n}.png").is_file() for n in every):
        sheet(every)


if __name__ == "__main__":
    main()
