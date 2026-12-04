#!/usr/bin/env python3
"""Multi-exercise web viewer serving the latest phone 3D bundle live.

  python3 tools/serve_phone_viewer.py [--port 8766]

Serves phone/src/main/assets/viewer3d/ with Cache-Control: no-store so every
refresh_app3d_newhand.py rebuild is immediately visible, and provides a
multi-exercise searchable browser UI at `/` wrapping the real phone index.html.
"""
from __future__ import annotations

import argparse
from datetime import datetime
from functools import partial
from http import HTTPStatus
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import os
import subprocess
import sys
import time
from urllib.parse import urlsplit
from urllib.request import urlopen

REPO = Path(__file__).resolve().parents[1]
VIEWER_DIR = REPO / "phone/src/main/assets/viewer3d"
WORKOUT_DATA = REPO / "phone/src/main/kotlin/dev/kyungmin/watchcoach/phone/WorkoutData.kt"

EXERCISE_RE = re.compile(
    r'exercise\(\s*"([^"]+)"\s*,\s*"([^"]+)"\s*,\s*"([^"]*)"\s*,\s*"([^"]*)"\s*,\s*"([^"]*)"'
)


def load_catalog(viewer_dir: Path) -> dict:
    models_path = viewer_dir / "exercise_models.json"
    models = json.loads(models_path.read_text(encoding="utf-8")) if models_path.exists() else {}

    meta = {}
    if WORKOUT_DATA.exists():
        text = WORKOUT_DATA.read_text(encoding="utf-8")
        for m in EXERCISE_RE.finditer(text):
            ex_id, name, muscles, body, equip = m.groups()
            meta[ex_id] = {
                "name": name,
                "muscles": muscles,
                "body": body,
                "equipment": equip,
            }

    items = []
    for ex_id, model_keys in models.items():
        info = meta.get(ex_id, {})
        items.append({
            "id": ex_id,
            "name": info.get("name", ex_id),
            "muscles": info.get("muscles", ""),
            "body": info.get("body", "기타"),
            "equipment": info.get("equipment", "기타"),
            "models": model_keys if isinstance(model_keys, list) else [model_keys],
        })
    items.sort(key=lambda x: (x["body"], x["name"], x["id"]))

    report_path = viewer_dir / "v5_bundle_report.json"
    updated = ""
    revision = ""
    if report_path.exists():
        mtime = datetime.fromtimestamp(report_path.stat().st_mtime)
        updated = mtime.strftime("%Y-%m-%d %H:%M:%S")
        try:
            rep = json.loads(report_path.read_text(encoding="utf-8"))
            revision = rep.get("revision", "")
        except Exception:
            pass

    return {
        "count": len(items),
        "updated": updated,
        "revision": revision,
        "items": items,
    }


BROWSER_HTML = r"""<!doctype html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>워치코치 최신 폰 3D 뷰어</title>
<style>
  :root {
    --bg: #1e1d1b;
    --panel: #262522;
    --panel2: #2f2d29;
    --border: #3c3a35;
    --text: #f0ece4;
    --muted: #a39e94;
    --accent: #63d6de;
    --accent-bg: rgba(99, 214, 222, 0.14);
  }
  * { box-sizing: border-box; }
  html, body { margin: 0; height: 100%; background: var(--bg); color: var(--text); font: 13px/1.4 -apple-system, "Apple SD Gothic Neo", system-ui, sans-serif; overflow: hidden; }
  .app { display: flex; height: 100vh; width: 100vw; }
  .sidebar { width: 320px; min-width: 260px; max-width: 420px; background: var(--panel); border-right: 1px solid var(--border); display: flex; flex-direction: column; height: 100%; }
  .sidebar.hidden { display: none; }
  .sb-head { padding: 12px 14px 10px; border-bottom: 1px solid var(--border); }
  .sb-title { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-weight: 700; font-size: 14px; }
  .badge { font-size: 11px; font-weight: 600; padding: 2px 7px; border-radius: 999px; background: var(--accent-bg); color: var(--accent); }
  .sb-meta { margin-top: 4px; font-size: 11px; color: var(--muted); }
  .search-wrap { padding: 10px 12px 6px; }
  .search { width: 100%; padding: 8px 10px; border-radius: 8px; border: 1px solid var(--border); background: var(--bg); color: var(--text); outline: none; font-size: 13px; }
  .search:focus { border-color: var(--accent); }
  .chips { display: flex; flex-wrap: wrap; gap: 5px; padding: 4px 12px 8px; border-bottom: 1px solid var(--border); }
  .chip { padding: 3px 8px; border-radius: 999px; border: 1px solid var(--border); background: transparent; color: var(--muted); cursor: pointer; font-size: 11px; }
  .chip.active { background: var(--accent-bg); border-color: var(--accent); color: var(--accent); font-weight: 600; }
  .list { flex: 1; overflow-y: auto; padding: 6px; }
  .item { padding: 8px 10px; border-radius: 8px; cursor: pointer; display: flex; flex-direction: column; gap: 2px; border: 1px solid transparent; }
  .item:hover { background: var(--panel2); }
  .item.active { background: var(--accent-bg); border-color: rgba(99, 214, 222, 0.45); }
  .item-top { display: flex; align-items: center; justify-content: space-between; gap: 6px; }
  .item-name { font-weight: 600; font-size: 13px; color: var(--text); }
  .item-tags { font-size: 10px; color: var(--muted); white-space: nowrap; }
  .item-id { font-size: 11px; color: var(--muted); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }

  .main { flex: 1; display: flex; flex-direction: column; min-width: 0; height: 100%; }
  .topbar { height: 48px; background: var(--panel); border-bottom: 1px solid var(--border); display: flex; align-items: center; justify-content: space-between; padding: 0 12px; gap: 10px; }
  .tb-left, .tb-right { display: flex; align-items: center; gap: 8px; min-width: 0; }
  .btn { padding: 5px 10px; border-radius: 7px; border: 1px solid var(--border); background: var(--panel2); color: var(--text); cursor: pointer; font-size: 12px; white-space: nowrap; }
  .btn:hover { border-color: var(--accent); }
  .btn.active { background: var(--accent-bg); border-color: var(--accent); color: var(--accent); }
  .cur-info { display: flex; flex-direction: column; min-width: 0; }
  .cur-name { font-weight: 700; font-size: 14px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .cur-sub { font-size: 11px; color: var(--muted); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .kg-input { width: 68px; padding: 5px 7px; border-radius: 7px; border: 1px solid var(--border); background: var(--bg); color: var(--text); font-size: 12px; text-align: right; }
  .stage-wrap { flex: 1; position: relative; background: #34322e; }
  iframe { position: absolute; inset: 0; width: 100%; height: 100%; border: 0; display: block; }
</style>
</head>
<body>
<div class="app">
  <aside class="sidebar" id="sidebar">
    <div class="sb-head">
      <div class="sb-title">
        <span>폰 3D 뷰어 (최신 번들)</span>
        <span class="badge" id="countBadge">로딩 중</span>
      </div>
      <div class="sb-meta" id="bundleMeta">phone/src/main/assets/viewer3d/</div>
    </div>
    <div class="search-wrap">
      <input class="search" id="search" type="search" placeholder="운동 이름, ID, 모델명 검색... (예: 레그 프레스, leg_press)" autocomplete="off">
    </div>
    <div class="chips" id="bodyChips"></div>
    <div class="list" id="list"></div>
  </aside>
  <main class="main">
    <header class="topbar">
      <div class="tb-left">
        <button class="btn" id="toggleSb" title="목록 열기/닫기">☰ 목록</button>
        <button class="btn" id="prevBtn" title="이전 운동 (↑)">◀</button>
        <button class="btn" id="nextBtn" title="다음 운동 (↓)">▶</button>
        <div class="cur-info">
          <div class="cur-name" id="curName">-</div>
          <div class="cur-sub" id="curSub">-</div>
        </div>
      </div>
      <div class="tb-right">
        <label style="font-size:12px;color:var(--muted);">무게(kg)</label>
        <input class="kg-input" id="kgInput" type="number" min="0" step="2.5" placeholder="기본">
        <button class="btn" id="kgClear">초기화</button>
        <button class="btn active" id="muscleToggle" title="회색 몸에 이 운동이 쓰는 근육만 아쿠아로 칠하기 (시제품)">자극 부위</button>
        <button class="btn active" id="morphToggle" title="부드러운 전환(transitionTo) 사용">전환 모션</button>
        <button class="btn" id="reloadBtn" title="최신 번들에서 다시 불러오기">새로고침</button>
        <a class="btn" id="directLink" target="_blank" style="text-decoration:none;">단건 열기</a>
      </div>
    </header>
    <div class="stage-wrap">
      <iframe id="viewer" allow="fullscreen"></iframe>
    </div>
  </main>
</div>

<script>
const $ = id => document.getElementById(id);
let allItems = [];
let filtered = [];
let activeId = null;
let selectedBody = "전체";
let useMorph = true;
let showMuscles = true;
let loadedOnce = false;

function getUrlEx() {
  return new URLSearchParams(location.search).get("ex");
}

function buildViewerUrl(exId) {
  const p = new URLSearchParams({ ex: exId, _t: Date.now() });
  const kg = $("kgInput").value.trim();
  if (kg !== "") p.set("kg", kg);
  if (showMuscles) p.set("muscles", "1");
  return "index.html?" + p.toString();
}

function selectExercise(exId, forceReload = false) {
  const item = allItems.find(x => x.id === exId) || filtered[0] || allItems[0];
  if (!item) return;
  const changed = activeId !== item.id;
  activeId = item.id;

  const url = new URL(location.href);
  url.searchParams.set("ex", item.id);
  history.replaceState(null, "", url);

  $("curName").textContent = item.name;
  $("curSub").textContent = `${item.id}  ·  ${item.models.join(", ")}  ·  ${item.body} / ${item.equipment}`;
  $("directLink").href = `index.html?ex=${encodeURIComponent(item.id)}${showMuscles ? "&muscles=1" : ""}`;

  renderListActive();

  const iframe = $("viewer");
  if (!forceReload && loadedOnce && useMorph && changed && iframe.contentWindow && typeof iframe.contentWindow.transitionTo === "function") {
    iframe.contentWindow.transitionTo(item.id).then(ok => {
      if (!ok) {
        iframe.src = buildViewerUrl(item.id);
      }
    }).catch(() => {
      iframe.src = buildViewerUrl(item.id);
    });
  } else {
    loadedOnce = true;
    iframe.src = buildViewerUrl(item.id);
  }
}

function renderListActive() {
  const list = $("list");
  for (const el of list.children) {
    const on = el.dataset.id === activeId;
    el.classList.toggle("active", on);
    if (on) el.scrollIntoView({ block: "nearest" });
  }
}

function applyFilter() {
  const q = $("search").value.trim().toLowerCase();
  filtered = allItems.filter(it => {
    if (selectedBody !== "전체" && it.body !== selectedBody) return false;
    if (!q) return true;
    return (
      it.name.toLowerCase().includes(q) ||
      it.id.toLowerCase().includes(q) ||
      it.body.toLowerCase().includes(q) ||
      it.equipment.toLowerCase().includes(q) ||
      it.models.some(m => m.toLowerCase().includes(q))
    );
  });
  $("countBadge").textContent = `${filtered.length} / ${allItems.length}개`;
  const list = $("list");
  list.innerHTML = "";
  const frag = document.createDocumentFragment();
  for (const it of filtered) {
    const div = document.createElement("div");
    div.className = "item" + (it.id === activeId ? " active" : "");
    div.dataset.id = it.id;
    div.innerHTML = `
      <div class="item-top">
        <span class="item-name"></span>
        <span class="item-tags"></span>
      </div>
      <div class="item-id"></div>
    `;
    div.querySelector(".item-name").textContent = it.name;
    div.querySelector(".item-tags").textContent = `${it.body} · ${it.equipment}`;
    div.querySelector(".item-id").textContent = `${it.id} (${it.models.join(", ")})`;
    div.addEventListener("click", () => selectExercise(it.id));
    frag.appendChild(div);
  }
  list.appendChild(frag);
}

function step(delta) {
  if (!filtered.length) return;
  const idx = filtered.findIndex(x => x.id === activeId);
  const next = idx < 0 ? 0 : (idx + delta + filtered.length) % filtered.length;
  selectExercise(filtered[next].id);
}

async function init() {
  const res = await fetch("/api/catalog", { cache: "no-store" });
  const data = await res.json();
  allItems = data.items || [];
  $("bundleMeta").textContent = `최신 번들 · ${data.updated || "실시간"} · ${data.revision || "v5"}`;

  const bodies = ["전체", ...Array.from(new Set(allItems.map(x => x.body))).filter(Boolean)];
  const chips = $("bodyChips");
  chips.innerHTML = "";
  for (const b of bodies) {
    const btn = document.createElement("button");
    btn.className = "chip" + (b === selectedBody ? " active" : "");
    btn.textContent = b;
    btn.addEventListener("click", () => {
      selectedBody = b;
      for (const c of chips.children) c.classList.toggle("active", c.textContent === b);
      applyFilter();
    });
    chips.appendChild(btn);
  }

  applyFilter();
  const initial = getUrlEx() || (allItems.some(x => x.id === "leg_press") ? "leg_press" : allItems[0]?.id);
  if (initial) selectExercise(initial, true);
}

$("search").addEventListener("input", applyFilter);
$("toggleSb").addEventListener("click", () => $("sidebar").classList.toggle("hidden"));
$("prevBtn").addEventListener("click", () => step(-1));
$("nextBtn").addEventListener("click", () => step(1));
$("muscleToggle").addEventListener("click", () => {
  showMuscles = !showMuscles;
  $("muscleToggle").classList.toggle("active", showMuscles);
  if (activeId) selectExercise(activeId, true);
});
$("morphToggle").addEventListener("click", () => {
  useMorph = !useMorph;
  $("morphToggle").classList.toggle("active", useMorph);
});
$("reloadBtn").addEventListener("click", async () => {
  const res = await fetch("/api/catalog", { cache: "no-store" });
  const data = await res.json();
  $("bundleMeta").textContent = `최신 번들 · ${data.updated || "실시간"} · ${data.revision || "v5"}`;
  if (activeId) selectExercise(activeId, true);
});
$("kgInput").addEventListener("change", () => {
  const val = $("kgInput").value.trim();
  const win = $("viewer").contentWindow;
  if (win && typeof win.setLoad === "function") {
    win.setLoad(val === "" ? null : Number(val), true);
  } else if (activeId) {
    selectExercise(activeId, true);
  }
});
$("kgClear").addEventListener("click", () => {
  $("kgInput").value = "";
  const win = $("viewer").contentWindow;
  if (win && typeof win.setLoad === "function") win.setLoad(null, true);
  else if (activeId) selectExercise(activeId, true);
});

window.addEventListener("keydown", e => {
  if (document.activeElement === $("search") || document.activeElement === $("kgInput")) return;
  if (e.key === "ArrowUp" || e.key === "k") { e.preventDefault(); step(-1); }
  else if (e.key === "ArrowDown" || e.key === "j") { e.preventDefault(); step(1); }
});

init();
</script>
</body>
</html>
"""


class PhoneViewerHandler(SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header("Cache-Control", "no-store, must-revalidate")
        super().end_headers()

    def do_GET(self):
        parsed = urlsplit(self.path)
        if parsed.path in ("/", "/browse.html"):
            body = BROWSER_HTML.encode("utf-8")
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if parsed.path == "/api/catalog":
            payload = json.dumps(load_catalog(Path(self.directory)), ensure_ascii=False).encode("utf-8")
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return
        super().do_GET()

    def log_message(self, format, *args):
        return


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8766)
    parser.add_argument("--dir", type=Path, default=VIEWER_DIR)
    parser.add_argument("--daemon", action="store_true", help="Start detached in background and verify HTTP 200")
    args = parser.parse_args()
    if args.daemon:
        url = f"http://{args.host}:{args.port}/api/catalog"
        try:
            with urlopen(url, timeout=1.5) as r:
                if r.status == 200:
                    data = json.loads(r.read().decode("utf-8"))
                    print(f"Already running at http://{args.host}:{args.port}/ ({data.get('count')} exercises, updated {data.get('updated')})")
                    return
        except Exception:
            pass
        log_path = Path("/tmp/watchcoach_phone_viewer.log")
        with log_path.open("ab") as log:
            subprocess.Popen(
                [sys.executable, str(Path(__file__).resolve()), "--host", args.host, "--port", str(args.port), "--dir", str(args.dir)],
                stdin=subprocess.DEVNULL,
                stdout=log,
                stderr=log,
                start_new_session=True,
                close_fds=True,
            )
        for _ in range(25):
            time.sleep(0.2)
            try:
                with urlopen(url, timeout=1.5) as r:
                    if r.status == 200:
                        data = json.loads(r.read().decode("utf-8"))
                        print(f"Started at http://{args.host}:{args.port}/ ({data.get('count')} exercises, updated {data.get('updated')})")
                        return
            except Exception:
                pass
        raise SystemExit(f"Server did not respond on {url}; check {log_path}")

    handler = partial(PhoneViewerHandler, directory=str(args.dir.resolve()))
    ThreadingHTTPServer.allow_reuse_address = True
    server = ThreadingHTTPServer((args.host, args.port), handler)
    print(f"Serving latest phone 3D viewer ({args.dir}) at http://{args.host}:{args.port}/", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
