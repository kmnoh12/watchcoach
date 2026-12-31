"""통계 캡처에서 검게 비는 인체 칸에 앱 뷰어로 찍은 인체를 넣는다. 저장소 맨 위에서 capture.sh가 부른다."""
from pathlib import Path

import numpy as np
from PIL import Image

pic = Image.open("promo/landing/screens/body.png").convert("RGB")
for code in ("de", "es", "ja", "pt-BR", "zh-Hans", "zh-Hant"):
    path = Path(f"promo/store/C/raw/phone/store_{code}_05_stats.png")
    a = np.asarray(Image.open(path).convert("RGB")).copy()
    black = a.max(-1) == 0
    y0 = next(y for y in range(1500, 2600) if black[y:y + 200, 200:1240].all())
    row = black[y0 + 60]                                    # 카드 안쪽 칸만. 카드 밖의 검은 바탕은 건드리지 않는다
    x0 = x1 = 720
    while row[x0 - 1]:
        x0 -= 1
    while row[x1]:
        x1 += 1
    body = np.asarray(pic.resize((x1 - x0, round(pic.height * (x1 - x0) / pic.width)), Image.LANCZOS))
    n = min(len(body), a.shape[0] - y0)
    spot = a[y0:y0 + n, x0:x1]
    spot[:] = np.where(black[y0:y0 + n, x0:x1, None], body[:n], spot)
    Image.fromarray(a).save(path)
