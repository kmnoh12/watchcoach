#!/usr/bin/env python3
"""구글 플레이 시안 C: 바닥과 기기는 앱 색 하나, 읽을 것(제목과 앱 화면)만 검게.

  python3 promo/store/C/make.py                       # 여덟 언어 전부 최종 품질
  python3 promo/store/C/make.py --only 01_ko --draft  # 작은 크기로 구도만
  python3 promo/store/C/make.py --no-render           # 지난 렌더에 글자만 다시

입력: raw/의 실제 앱 캡처, promo/models/galaxy_watch8.blend, galaxy_s25_ultra.blend. tmp/는 다시 만들어지는 중간 렌더.
한국어·영어 밖의 화면은 capture.sh가 찍는다.
"""
import argparse
import json
import math
import subprocess
import sys
import zipfile
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

REPO = Path(__file__).resolve().parents[3]
WORK = REPO / "promo/store/C"
RAW, TMP, OUT = WORK / "raw", WORK / "tmp", WORK / "out"
BLENDER = "/Applications/Blender.app/Contents/MacOS/Blender" if sys.platform == "darwin" else r"C:\Program Files\Blender Foundation\Blender 5.2\blender.exe"
FONT = REPO / "promo/parts/fonts/NotoSansKR.ttf"
CJK = {"ja": 0, "zh-Hans": 2, "zh-Hant": 3}   # 같은 집안 글꼴 Noto Sans CJK에서 언어별 글자 모양의 번호

SUB = 48
AQUA, YELLOW, INK = "63d6de", "ffd75f", (8, 12, 14)
MARGIN, TITLE, LEAD = 84, 160, 1.12          # 모든 폰 장이 같은 여백·글자 크기·줄 간격

WEAR, PHONE = RAW / "wear", RAW / "phone"
# 언어마다 다른 것: 화면 캡처(pair는 워치 1장 화면과 운동·횟수가 같은 폰 화면), 세트 표의 자리, 통계 그래프의 자리, 문구
LANG = {
    "ko": dict(
        count=WEAR / "wear_ko_01_counting_hi.png", rest=WEAR / "wear_ko_02_rest_hi.png", cardio=WEAR / "wear_ko_03_cardio_hi.png",
        sets=PHONE / "store_ko_06_watch_phone.png", pair=PHONE / "store_ko_06_watch_phone.png", form=PHONE / "store_ko_02_workout_3d.png", stats=PHONE / "store_ko_05_stats.png",
        table=(63, 1284, 1377, 2200), table_w=884, chart=1030,
        text={"01": ("자동 횟수 측정", "손목 움직임 인식 · 실시간 심박"), "02": ("세트 기록", "무게 · 횟수 · 지난 기록 · 볼륨"),
              "03": ("3D 자세 안내", "동작 순서 · 자극 부위 · 운동 기구"), "04": ("휴식 타이머", "남은 시간 · 다음 세트 · 10초 조절"),
              "05": ("유산소", "시간 · 속도 · 경사 · 칼로리 · 심박"), "06": ("통계", "주간 볼륨 · 지난주 비교 · 근육 피로도")},
        feature=(("워치코치", 56, 166, 96), ("워치가 세고\n폰에 기록", 59, 290, 40, 700, -.02))),
    "en": dict(
        count=WEAR / "wear_en_01_counting_hi.png", rest=WEAR / "wear_en_02_rest_hi.png", cardio=WEAR / "wear_en_03_cardio_hi.png",
        sets=PHONE / "store_en_06_watch_phone.png", pair=PHONE / "store_en_02_workout_3d.png", form=PHONE / "store_en_02_workout_3d.png", stats=PHONE / "store_en_05_stats.png",
        table=(63, 1307, 1377, 2223), table_w=846, chart=1090,
        text={"01": ("Rep Counter", "Automatic · Wrist motion · Heart rate"), "02": ("Set Log", "Weight · Reps · Last time · Volume"),
              "03": ("3D Form", "Motion · Target muscles · Equipment"), "04": ("Rest Timer", "Time left · Next set · ±10 seconds"),
              "05": ("Cardio", "Time · Speed · Incline · Heart rate"), "06": ("Stats", "Weekly volume · Muscle fatigue")},
        feature=(("WatchCoach", 56, 190, 61), ("Watch counts\nPhone logs", 58, 280, 40, 700, -.02))),
}


def more(code, table, chart, tagline, *text):
    """capture.sh로 찍은 언어. 숫자는 한국어 캡처와 같고 글자 배치는 영어를 따른다."""
    LANG[code] = dict(
        count=WEAR / f"wear_{code}_01_counting_hi.png", rest=WEAR / f"wear_{code}_02_rest_hi.png", cardio=WEAR / f"wear_{code}_03_cardio_hi.png",
        sets=PHONE / f"store_{code}_06_watch_phone.png", pair=PHONE / f"store_{code}_06_watch_phone.png", form=PHONE / f"store_{code}_02_workout_3d.png", stats=PHONE / f"store_{code}_05_stats.png",
        table=(63, table, 1377, table + 916), table_w=884, chart=chart, text={f"{i:02}": t for i, t in enumerate(text, 1)},
        feature=(("WatchCoach", 56, 190, 61), (tagline, 58, 280, 40, 700, -.02)))


more("de", 1307, 991, "Uhr zählt\nHandy speichert",
     ("Rep-Zähler", "Automatisch · Handgelenk · Puls"), ("Satzprotokoll", "Gewicht · Wdh. · Letztes Mal · Volumen"),
     ("3D-Übungen", "Bewegung · Zielmuskeln · Geräte"), ("Pausentimer", "Restzeit · Nächster Satz · ±10 s"),
     ("Cardio", "Zeit · Tempo · Steigung · Puls"), ("Statistik", "Wochenvolumen · Muskelermüdung"))
more("es", 1307, 991, "El reloj cuenta\nEl móvil registra",
     ("Conteo auto", "Repeticiones · Movimiento · Pulso"), ("Registro", "Series · Peso · Reps · Última vez"),
     ("Técnica 3D", "Movimiento · Músculos · Equipo"), ("Descanso", "Tiempo · Próxima serie · ±10 s"),
     ("Cardio", "Tiempo · Velocidad · Pendiente · Pulso"), ("Estadísticas", "Volumen semanal · Fatiga muscular"))
more("ja", 1284, 1030, "ウォッチで数えて\nスマホに記録",
     ("自動カウント", "手首の動き · 回数 · 心拍数"), ("セット記録", "重量 · 回数 · 前回 · ボリューム"),
     ("3Dフォーム", "動き · 使う筋肉 · 器具"), ("休憩タイマー", "残り時間 · 次のセット · ±10秒"),
     ("有酸素", "時間 · 速度 · 傾斜 · 心拍数"), ("統計", "週間ボリューム · 筋肉疲労"))
more("pt-BR", 1307, 1057, "O relógio conta\nO celular registra",
     ("Contagem auto", "Repetições · Movimento · Batimentos"), ("Registro", "Séries · Carga · Reps · Última vez"),
     ("Técnica 3D", "Movimento · Músculos · Equipamento"), ("Descanso", "Tempo · Próxima série · ±10 s"),
     ("Cardio", "Tempo · Velocidade · Inclinação"), ("Estatísticas", "Volume semanal · Fadiga muscular"))
more("zh-Hans", 1284, 1030, "手表计数\n手机记录",
     ("自动计数", "手腕动作 · 次数 · 心率"), ("组数记录", "重量 · 次数 · 上次 · 容量"),
     ("3D动作", "动作过程 · 目标肌肉 · 器械"), ("休息计时", "剩余时间 · 下一组 · ±10秒"),
     ("有氧", "时间 · 速度 · 坡度 · 心率"), ("统计", "每周容量 · 肌肉疲劳度"))
more("zh-Hant", 1284, 1030, "手錶計數\n手機記錄",
     ("自動計數", "手腕動作 · 次數 · 心率"), ("組數記錄", "重量 · 次數 · 上次 · 容量"),
     ("3D動作", "動作過程 · 目標肌肉 · 器材"), ("休息計時", "剩餘時間 · 下一組 · ±10秒"),
     ("有氧", "時間 · 速度 · 坡度 · 心率"), ("統計", "每週容量 · 肌肉疲勞度"))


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


def chart_lines(source, top):
    """통계 화면의 이번 주 선과 지난주 선을 캡처에서 그대로 읽는다. 각각 [(x, y)] 캡처 px, 이번 주의 마지막은 오늘 점."""
    img, now, last = Image.open(source).convert("RGB"), [], []
    for x in [*range(268, 748, 6), 751, *range(754, 1258, 6)]:
        column = [img.getpixel((x, y)) for y in range(top, top + 420)]
        aqua = [i for i, c in enumerate(column) if c[1] > 180 and c[0] < 140]
        gray = [i for i, c in enumerate(column) if 55 < c[0] < 72 and c[1] < 100]
        gray = [i for i in gray if gray[-1] - i < 11]          # 이번 주 선의 번진 가장자리는 뺀다
        if aqua and x < 754:
            now.append((x, top + sum(aqua) / len(aqua)))
        if len(gray) > 3:
            last.append((x, top + sum(gray) / len(gray)))
    return now, last


def form(lang, code, text):
    """폰의 3D 카드 아래로 한 동작이 시작, 중간, 끝 세 장으로 펼쳐진다."""
    page, w, gap = Page([1080, 1920], AQUA, title=text[0], sub=text[1]), 300, 6
    screen = Image.open(lang["form"]).convert("RGB")
    x0, y0, x1, y1 = lang["table"]                               # 카드 뒤에 가려지는 세트 표. 카드 틈으로 글자 조각이 보이지 않게 비운다
    screen.paste(screen.getpixel((720, y0 + 12)), (x0 + 30, y0 + 12, x1 - 30, y1 - 30))
    screen.save(TMP / f"form_{code}.png")
    page.phone(540, 440, 690, TMP / f"form_{code}.png")
    for i, step in enumerate(("start", "middle", "end")):
        cut = piece(f"form_{step}", RAW / f"3d/lat_pull_down_{step}.png", (0, 0, 920, 1600))
        page.slab(MARGIN + w / 2 + i * (w + gap), on_phone(440, 690, y0) + 264, w, cut, 18, 32)
    return page.done()


def cardio(lang, text):
    """워치를 운동장 한가운데 두고 트랙이 감싼다."""
    page = Page([1080, 1920], AQUA, title=text[0], sub=text[1], deep="35b4be")
    cy, lane, r, straight = 1146, 40, 456, 500
    page.flat("band", 540, cy, 0, lambda k: dict(r=r / k, width=3 * lane / k, straight=straight / k, depth=2.5, tone="deep"))
    for i in range(4):
        page.flat("band", 540, cy, 0, lambda k: dict(r=(r - i * lane + 3) / k, width=7 / k, straight=straight / k, depth=2.9, edge=.1))
    page.flat("tube", MARGIN + 1.5 * lane, cy, 2.9, lambda k: dict(pts=[[-1.5 * lane / k, 0], [1.5 * lane / k, 0]], radius=5 / k, tone="ink"))   # 출발선
    return page.watch(540, cy, 610, lang["cardio"], .6).done()


def stats(lang, text):
    """그래프의 두 선이 폰 화면에서 굵은 줄로 솟아오른다. 이번 주는 앱 색, 지난주는 회색."""
    page, top, w = Page([1080, 1920], AQUA, title=text[0], sub=text[1]), 440, 912
    page.phone(540, top, w, lang["stats"])
    s = w / 77.6 / page.ppm
    glass = 8.5 * s                                              # 폰 화면의 높이
    grow = (DIST - 4.3 * s) / (DIST - glass)
    now, last = chart_lines(lang["stats"], lang["chart"])
    for line, radius, lift, tone in ((last, 8, 0, "gray"), (now, 15, 1.5, "paint")):
        z = glass + lift + radius / page.ppm
        k = page.ppm * DIST / (DIST - z)
        pts = [((x - 720) * 158.2 / 3120 * w / 77.6 * grow / k, (960 - on_phone(top, w, y)) * grow / k) for x, y in line]
        page.items.append(dict(kind="tube", at=[0, 0, z], pts=pts, radius=radius / k, tone=tone))
        if tone == "paint":
            page.items.append(dict(kind="ball", at=[*pts[-1], z], radius=2.1 * radius / k))
    return page.done()


def shots(code):
    lang = LANG[code]
    table, middle = piece(f"table_{code}", lang["sets"], lang["table"]), (lang["table"][1] + lang["table"][3]) / 2 + 48
    page, t = [1080, 1920], lang["text"]
    p2, w2 = 440, 690
    made = {
        "phone_01": Page(page, AQUA, title=t["01"][0], sub=t["01"][1])
            .reps(1694, 54, 180, 7, 10).watch(540, 960, 750, lang["count"], .6).done(),
        "phone_02": Page(page, AQUA, title=t["02"][0], sub=t["02"][1])
            .phone(540, p2, w2, lang["sets"])
            .slab(540, on_phone(p2, w2, middle), lang["table_w"], table, 18, 40).done(),
        "phone_03": form(lang, code, t["03"]),
        "phone_04": Page(page, YELLOW, title=t["04"][0], sub=t["04"][1], ambient=.8, key=11, exposure=-.87, deep="f0a928")
            .dial(540, 1150, 600, 70 / 90).watch(540, 1150, 740, lang["rest"], .6).done(),
        "phone_05": cardio(lang, t["05"]),
        "phone_06": stats(lang, t["06"]),
        "feature": Page([1024, 500], AQUA, ppm=5, draw=lang["feature"])
            .phone(858, 44, 280, lang["pair"]).watch(572, 250, 250, lang["count"], .6).done(),
    }
    return {f"{n}_{code}": s for n, s in made.items()}


def tracked(draw, xy, text, font, fill, tracking):
    """자간을 좁힌 한 줄. 끝난 자리의 x를 돌려준다."""
    x, y = xy
    for ch in text:
        draw.text((x, y), ch, font=font, fill=fill)
        x += draw.textlength(ch, font=font) + tracking
    return x


def cjk(style):
    """Noto Sans CJK는 커서 저장소에 두지 않고, 앱 테스트가 받아 둔 Robolectric 묶음에서 꺼낸다."""
    out = TMP / f"NotoSansCJK-{style}.ttc"
    if not out.is_file():
        jars = sorted(Path.home().glob(".gradle/caches/modules-2/files-2.1/org.robolectric/nativeruntime-dist-compat/*/*/*.jar"))
        if not jars:
            raise SystemExit("Noto Sans CJK가 없어: 앱 테스트를 한 번 돌리면 Robolectric 묶음이 받아진다")
        TMP.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(jars[-1]) as jar:
            out.write_bytes(jar.read(f"fonts/{out.name}"))
    return str(out)


def black(size, weight=900, code="ko"):
    if code in CJK:
        return ImageFont.truetype(cjk("Black" if weight == 900 else "Bold"), size, index=CJK[code])
    f = ImageFont.truetype(str(FONT), size)
    f.set_variation_by_axes([weight])
    return f


def title(img, text, x, top, size, weight=900, tracking=-.045, code="ko"):
    """첫 줄 글자의 실제 위쪽을 top에, 왼쪽 획을 x에 맞춘다."""
    d, f = ImageDraw.Draw(img), black(size, weight, code)
    for i, line in enumerate(text.split("\n")):
        box = f.getbbox(line[0])
        tracked(d, (x - box[0], top - f.getbbox("횟")[1] + round(i * size * LEAD)), line, f, INK, size * tracking)


def compose(name, shot):
    code = name.rsplit("_", 1)[1]
    img = Image.open(TMP / f"C_{name}.png").convert("RGB")
    if img.size != tuple(shot["size"]):
        img = img.resize(shot["size"], Image.LANCZOS)
    if "title" in shot:
        size, room = TITLE, img.width - 2 * MARGIN
        while black(size, code=code).getlength(shot["title"]) - .045 * size * len(shot["title"]) > room:
            size -= 1
        title(img, shot["title"], MARGIN, 104, size, code=code)
        title(img, shot["sub"], MARGIN + 4, 296, SUB, 700, -.02, code)
        if black(SUB, 700, code).getlength(shot["sub"]) - .02 * SUB * len(shot["sub"]) > room:
            raise SystemExit(f"{name}: 둘째 줄이 넘쳐: {shot['sub']}")
    if "draw" in shot:
        for line in shot["draw"]:
            title(img, *line, code=code)
    OUT.mkdir(parents=True, exist_ok=True)
    img.save(OUT / f"{name}.png", optimize=True)


def sheet(code, names):
    """폰 장은 한 줄에 셋, 맨 아래에 대표 그림."""
    gap, w, h = 40, 630, 1120
    ims = [Image.open(OUT / f"{n}.png") for n in names]
    phones = [i.resize((w, h), Image.LANCZOS) for i in ims if i.height == 1920]
    width, rows = gap + 3 * (w + gap), -(-len(phones) // 3)
    fw = width - 2 * gap
    fh = round(fw * 500 / 1024)
    out = Image.new("RGB", (width, gap + rows * (h + gap) + fh + gap), (250, 250, 250))
    for i, p in enumerate(phones):
        out.paste(p, (gap + i % 3 * (w + gap), gap + i // 3 * (h + gap)))
    for i in ims:
        if i.height == 500:
            out.paste(i.resize((fw, fh), Image.LANCZOS), (gap, gap + rows * (h + gap)))
    out.save(OUT / f"sheet_C_{code}.png", optimize=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", nargs="+")
    ap.add_argument("--draft", action="store_true")
    ap.add_argument("--no-render", action="store_true")
    ap.add_argument("--scale", type=float, default=1.5)
    a = ap.parse_args()
    every = {n: s for code in LANG for n, s in shots(code).items()}
    todo = {n: s for n, s in every.items() if not a.only or any(o in n for o in a.only)}
    if not a.no_render:
        TMP.mkdir(parents=True, exist_ok=True)
        jobs = [{**{k: v for k, v in s.items() if k not in ("title", "sub", "draw")}, "out": str(TMP / f"C_{n}.png")} for n, s in todo.items()]
        path = TMP / "C_jobs.json"
        path.write_text(json.dumps(jobs, ensure_ascii=False), encoding="utf-8")
        run = subprocess.run([BLENDER, "-b", "--factory-startup", "--python-exit-code", "1", "--python", str(WORK / "render.py"),
                              "--", str(path), *(("0.4", "48") if a.draft else (str(a.scale), "80"))], capture_output=True, text=True, encoding="utf-8", errors="replace")
        if run.returncode or run.stdout.count("RENDERED") != len(jobs):
            raise SystemExit(run.stdout[-2500:] + run.stderr[-2500:])
    for n, s in todo.items():
        compose(n, s)
        print(OUT / f"{n}.png")
    for code in LANG:
        names = [n for n in every if n.endswith("_" + code)]
        if any(n in todo for n in names) and all((OUT / f"{n}.png").is_file() for n in names):
            sheet(code, names)


if __name__ == "__main__":
    main()
