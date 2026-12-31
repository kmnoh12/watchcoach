"""앱 화면을 페이지에 끼운다. 저장소 맨 위에서: python promo/landing/screens.py [언어...]
먼저 capture_screens.sh로 화면을 찍는다. 폰 틀(web/img/phone.webp, promo/landing/frames)은 그대로 두고 화면만 갈아 끼운다.
결과: web/img/<언어>/, web/lang/<언어>.js (번역 원본은 lang/<언어>.json, 앱 낱말은 앱 문자열에서 읽는다)
"""
import json, re, subprocess, sys
import xml.etree.ElementTree as ET
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw

RES = {"ko": "ko", "en": "en", "ja": "ja", "es": "es", "de": "de", "pt-BR": "b+pt+BR", "zh-Hans": "b+zh+Hans", "zh-Hant": "b+zh+Hant"}
HERE, CAP = Path("promo/landing"), Path("work/landing/cap")
CARD, ROW, CELL, AQUA = (52, 50, 46), (21, 22, 23), (11, 42, 45), (99, 214, 222)
near = lambda a, c, d=14: (np.abs(a[..., :3].astype(int) - c).max(-1) <= d)


def words(module, lang):
    out = {}
    for e in ET.parse(f"{module}/src/main/res/values-{RES[lang]}/strings_i18n.xml").getroot():
        # 한국어는 같은 이름의 string과 plurals가 있다. 여럿일 때의 말을 쓴다
        text = e.text if e.tag == "string" else {i.get("quantity"): i.text for i in e}["other"]
        out[e.get("name")] = (text or "").strip().strip('"').replace("\\'", "'")
    return out


def fill(s, *a):
    for i, v in enumerate(a, 1):
        s = re.sub(rf"%{i}\$[sd]", str(v), s)
    return s


def rows(lang, name):
    return [(r[0], r[1], r[2][0], r[-1][1]) for r in json.loads((CAP / lang / f"{name}.json").read_text(encoding="utf-8")) if len(r) > 2]


def find(rs, text, n=0):
    return [r for r in rs if r[0] == text][n]


def save(im, path):
    """폰 앞카메라 자리를 비워 틀의 렌즈가 보이게 한다"""
    im = im.convert("RGB").resize((1080, 2340), Image.LANCZOS)
    a = Image.new("L", (4320, 9360), 255)
    x, y, r = LENS[0] * 4320, LENS[1] * 9360, LENS[2] * 4320
    ImageDraw.Draw(a).ellipse((x - r, y - r, x + r, y + r), fill=0)
    im.putalpha(a.resize(im.size, Image.LANCZOS))
    im.save(path, quality=84, method=6)


def lens():
    im = np.asarray(Image.open("web/img/phone.webp").convert("RGB")).astype(int)
    h, w = im.shape[:2]
    x0, y0, sw, sh = .14181 * w, .0506 * h, .71638 * w, .8988 * h
    top = im[int(y0 + sh * .008):int(y0 + sh * .06), int(x0 + sw * .4):int(x0 + sw * .6)].max(-1) > 14
    ys, xs = np.nonzero(top)
    return ((xs.min() + xs.max()) / 2 + int(x0 + sw * .4) - x0) / sw, ((ys.min() + ys.max()) / 2 + int(y0 + sh * .008) - y0) / sh, (xs.max() - xs.min() + 3) / 2 / sw


def homography(pts):  # 화면 좌표(u,v) → 그림 좌표
    A, b = [], []
    for x, y, u, v in pts:
        A += [[u, v, 1, 0, 0, 0, -u * x, -v * x], [0, 0, 0, u, v, 1, -u * y, -v * y]]
        b += [x, y]
    s = np.linalg.lstsq(np.array(A, float), np.array(b, float), rcond=None)[0]
    H = np.append(s, 1).reshape(3, 3)
    uv = np.array([[u, v, 1] for _, _, u, v in pts]) @ H.T
    err = np.abs(uv[:, :2] / uv[:, 2:] - np.array(pts)[:, :2]).max()
    assert err < .002, err
    return H


def pair(name, screens, path):
    base = Image.open(HERE / f"frames/{name}.webp").convert("RGBA")
    w, h = base.size
    out = np.asarray(base).copy()
    for pts, scr in zip(json.loads((HERE / f"frames/{name}.json").read_text()), screens):
        if scr.width == scr.height:
            # 둥근 워치 화면은 가장자리 점의 무늬 좌표가 엉켜 있어 가운데와 상하좌우 끝만 믿는다
            pts = [p for p in pts if p[2] in (0, .5, 1) and p[3] in (0, .5, 1)]
        sw, sh = scr.size
        S = 2  # 두 배로 펴서 줄인다
        inv = np.linalg.inv(np.diag([w * S, h * S, 1]) @ homography(pts) @ np.diag([1 / sw, 1 / sh, 1]))
        inv /= inv[2, 2]
        # 기울이며 작아지는 만큼 먼저 줄여 글자가 깨지지 않게
        got = scr.convert("RGB").transform((w * S, h * S), Image.PERSPECTIVE, inv.ravel()[:8], Image.BICUBIC).resize((w, h), Image.LANCZOS)
        out[..., :3] = np.maximum(out[..., :3], np.asarray(got) * (out[..., 3:] > 0))
    Image.fromarray(out).save(path, quality=84, method=6)


def body(im):
    """시험 화면에서 비는 근육 피로도 칸에 인체 그림을 넣는다. 아래 메뉴는 그대로 위에 남는다"""
    a = np.asarray(im).copy()
    black = (a.max(-1) == 0)
    ys = [y for y in range(1500, 2600) if black[y:y + 200, 200:1240].all()]
    y0, x = ys[0], np.nonzero(black[ys[60]])[0]
    x = x[(x > 60) & (x < 1380)]
    pic = Image.open(HERE / "screens/body.png").convert("RGB")
    W = x.max() - x.min() + 1
    pic = np.asarray(pic.resize((W, round(pic.height * W / pic.width)), Image.LANCZOS))
    n = min(len(pic), a.shape[0] - y0)
    hole = black[y0:y0 + n, x.min():x.max() + 1][..., None]
    spot = a[y0:y0 + n, x.min():x.max() + 1]
    a[y0:y0 + n, x.min():x.max() + 1] = np.where(hole, pic[:n], spot)
    return Image.fromarray(a)


def box(d, x0, y0, x1, y1, c):
    d.rectangle((x0, y0, x1, y1), fill=c)


def make(lang):
    out = Path(f"web/img/{lang}")
    out.mkdir(parents=True, exist_ok=True)
    P, W = words("phone", lang), words("wear", lang)
    ex = {r[0]: r for r in (l.split("\t") for l in (CAP / lang / "exercises.tsv").read_text(encoding="utf-8").splitlines())}
    shot = {n: Image.open(CAP / lang / f"{n}.png").convert("RGB") for n in ("sets", "cardio", "stats", "home", "routine")}

    # 세트 화면: 움직이는 숫자만 지우고 자리를 적는다
    rs, im = rows(lang, "sets"), shot["sets"].copy()
    a, d = np.asarray(shot["sets"]), ImageDraw.Draw(im)
    card = np.nonzero(near(a[200:1400, 110], CARD, 1))[0] + 200
    head = fill(P["workout_heading_set_in_progress"], 3)
    h = find(rs, head)
    box(d, h[2] - 4, h[1] - 72, h[3] + 6, h[1] + 24, (0, 0, 0))
    n = [r for r in rs if r[0] == "7"]
    live, cell = max(n, key=lambda r: r[3] - r[2]), min(n, key=lambda r: r[3] - r[2])
    def foot(r):  # 7의 실제 밑선과 키
        x0, x1 = int(r[2]) - 6, int(r[3]) + 6
        ys = np.nonzero((near(a[int(r[1]) - 130:int(r[1]) + 50, x0:x1], AQUA, 40)).any(1))[0] + int(r[1]) - 130
        return int(ys.max()) + 1, (int(ys.max()) - int(ys.min()) + 1) / .711
    cy, cs = foot(live)
    box(d, live[2] - 6, cy - 120, live[3] - 1, cy + 8, CARD)
    sy, ss = foot(cell)
    box(d, 868, sy - 78, 1106, sy + 22, CELL)
    # 완료 칸과 그 아래 '자동'
    col = np.nonzero(near(a[sy - 120:sy + 80, 1245], AQUA, 6))[0] + sy - 120
    top = int(col[0])
    total = [i for i, r in enumerate(rs) if r[0].strip() == "2" and i and rs[i + 1][0] == "0" and r[2] > 1000 and r[1] > 2400][0]
    t = rs[total]
    box(d, t[2] - 2, t[1] - 50, rs[total + 1][3] + 1, t[1] + 6, (0, 0, 0))
    k = [i for i, r in enumerate(rs) if r[0] == "2" and rs[i + 1][0] == "8"][0]
    v = rs[k]
    box(d, v[2] - 2, v[1] - 50, rs[k + 2][3] + 1, v[1] + 6, (0, 0, 0))
    bar = int((np.nonzero(near(a[int(v[1]) + 10:int(v[1]) + 90, 100], AQUA, 6))[0] + int(v[1]) + 10).min())
    box(d, 64, bar, 1376, bar + 12, (0, 0, 0))
    box(d, 64, bar, 1376, bar + 11, tuple(int(c) for c in a[bar + 5, 1300]))
    save(im, out / "sets.webp")
    ch, z = int(card.max() - card.min() + 1), max(1, (card.max() - card.min() + 1) / 634)
    beside = [r[2] for r in rs if r[2] > h[3] and abs(r[1] - h[1]) < 40]
    at = dict(head=[64, round(h[1]), round(min(beside, default=1376) - 64 - 90)], count=[round(live[3] - 2), cy, round(cs)], cell=[sy, round(ss)], done=top,
              total=[round(t[2]), round(t[1])], vol=[round(v[2]), round(v[1])], bar=bar,
              man=[round(720 - 130 * z), round(int(card.min()) + ch / 2 - 268 * z), round(250 * z), round(540 * z)])

    # 유산소 화면: 숫자와 단추를 지운다. 사람은 페이지가 직접 그린다
    rs, im = rows(lang, "cardio"), shot["cardio"].copy()
    a, d = np.asarray(shot["cardio"]), ImageDraw.Draw(im)
    ys = np.nonzero(near(a[200:1400, 110], CARD, 1))[0] + 200
    dy = int(ys.min()) - 401
    box(d, 970, 200, 1190, 300, (0, 0, 0))
    for y in (1406, 1682):
        box(d, 846, y + dy - 62, 1102, y + dy + 22, ROW)
    box(d, 100, 1815 + dy, 1340, 2040 + dy, ROW)
    save(im, out / "run.webp")
    title = find(rs, ex["cardio_incline"][1])
    at.update(dy=dy, title=round(title[1]))

    save(body(shot["stats"]), out / "stats.webp")
    pair("pair_routine", [shot["home"], shot["routine"]], out / "pair_routine.webp")
    save(shot["home"], out / "home.webp")        # 루틴 장면의 3D 폰에 입힌다
    save(shot["routine"], out / "routine.webp")

    data = {} if lang == "ko" else json.loads((HERE / f"lang/{lang}.json").read_text(encoding="utf-8"))
    app = dict(name=P["app_name"], head=head, rest=fill(P["workout_heading_rest_after_set"], 3), curl=ex["hammer_curl"][1], incline=ex["cardio_incline"][1],
               line=f'{fill(W["watch_set_number"], 3)} · 14kg', auto=W["watch_auto_count"], goal=fill(W["watch_target_reps_slash"], 10),
               next=f'{fill(W["watch_set_number"], 4)} · 14kg × {fill(W["watch_target_reps_slash"], 8).lstrip("/ ")}', resting=W["watch_rest"], skip=W["watch_skip"], done=W["watch_done"],
               set1=fill(W["watch_set_number"], 1), speed=W["cardio_speed"], grade=W["cardio_grade"], steps=W["cardio_steps"].replace("%1$s", "#"),
               pause=P["notif_action_pause"], resume=P["notif_action_resume"], end=P["cardio_end"],
               kmh=find(rs, [r[0] for r in rs if "km/h" in r[0]][0])[0], pct=[r[0] for r in rs if r[0].endswith("%")][0])
    data.update(app=app, at=at)
    if lang != "ko":
        data["moves"] = {i: [r[1], r[2]] if r[2] else [r[1]] for i, r in ex.items()}
    dst = Path(f"web/lang/{lang}.js")
    dst.parent.mkdir(exist_ok=True)
    dst.write_text("window.L=" + json.dumps(data, ensure_ascii=False, separators=(",", ":")) + ";\n", encoding="utf-8", newline="\n")
    print(lang, at, app)


def end(langs):
    """마지막 그림의 워치 화면은 페이지의 워치 글자를 그대로 찍어 끼운다. 페이지를 띄운 주소를 PAGE로 준다"""
    subprocess.run(["node", "face.mjs", *langs], cwd=HERE, check=True)
    from concurrent.futures import ThreadPoolExecutor
    def one(l):
        pair("pair_end", [Image.open(CAP / l / "sets.png").convert("RGB"), Image.open(HERE / f"tmp/face/{l}.png").convert("RGB")], f"web/img/{l}/pair_end.webp")
    with ThreadPoolExecutor(3) as pool:
        list(pool.map(one, langs))


if __name__ == "__main__":
    LENS = lens()
    langs = [a for a in sys.argv[1:] if a != "--end"] or list(RES)
    if "--end" in sys.argv:
        end(langs)
    else:
        from concurrent.futures import ThreadPoolExecutor
        print("lens", LENS)
        with ThreadPoolExecutor(3) as pool:
            list(pool.map(make, langs))
