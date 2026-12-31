"""3D 운동 벽 재료: 앱 목록 그림 256장의 첫 장면을 한 장으로 모으고, 누르면 움직일 그림은 그대로 복사한다.
저장소 맨 위에서: python promo/landing/wall.py   (운동 정보는 promo/landing/exercises.tsv, 만드는 법은 HANDOFF.md)
"""
import json, shutil
from pathlib import Path
from PIL import Image
S, COLS = 192, 16
rows = [l.split("\t") for l in Path("promo/landing/exercises.tsv").read_text(encoding="utf-8").splitlines()]
rows = [r for r in rows if r[6] != ""]
# 부위가 흩어져 있어야 고를 때 벽 전체에서 불이 켜진다
rows.sort(key=lambda r: __import__("hashlib").md5(r[0].encode()).hexdigest())
first = next(i for i, r in enumerate(rows) if r[0] == "lat_pull_down")
mid = 7 * COLS + 7
rows[first], rows[mid] = rows[mid], rows[first]
sheet = Image.new("RGB", (COLS * S, -(-len(rows) // COLS) * S), (52, 50, 46))
out = Path("web/moves"); out.mkdir(exist_ok=True)
for i, r in enumerate(rows):
    src = Path(f"phone/src/main/assets/previews/{r[0]}.webp")
    sheet.paste(Image.open(src).convert("RGB").resize((S, S), Image.LANCZOS), (i % COLS * S, i // COLS * S))
    shutil.copyfile(src, out / src.name)
sheet.save("web/img/wall.webp", quality=74, method=6)
data = [[r[0], r[1], r[2] or "유산소", r[3], 1 if r[5] == "auto" else 0] for r in rows]
Path("web/moves.js").write_text("window.MOVES=" + json.dumps(data, ensure_ascii=False, separators=(",", ":")) + ";\n", encoding="utf-8", newline="\n")
print(len(rows), "auto", sum(d[4] for d in data), sheet.size, Path("web/img/wall.webp").stat().st_size)
