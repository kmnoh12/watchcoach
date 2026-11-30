# 3D viewer load performance (2026-12-01)

Scope: `tools/viewer3d/index.html` (copied to `phone/src/main/assets/viewer3d/index.html` by the refresh
pipeline). No asset, triangle or texture changes; every change is load/runtime only.

Commits: `d07c57e` (any-hit raycast, lazy part decode, off-thread texture decode), `ee1d141` (chunk-boxed
rays, parallel shader compile).

## How it was measured
- Headless Chromium 151 (Playwright build, Metal/ANGLE GPU), page served from a copy of the phone bundle
  over local HTTP, **CPU throttled 4x** (mid-range phone stand-in), HTTP cache off, fresh browser context
  per open (each app WebView also starts cold), 400x520 viewport at DPR 2.
- Time to first frame = `performance.now()` when the page sets `window.__ready` (first `render()` done) plus
  one animation frame. Memory = `performance.memory.usedJSHeapSize` after the first frame. Jank = longest
  main-thread task (`longtask` observer).
- Process RSS (renderer + GPU) was sampled too, but varied 340-450 MB run to run for the same page, so no
  RSS difference could be measured either way. Steady playback was vsync-capped (16.7 ms/frame) before
  and after, so per-frame cost is not a bottleneck on this machine.
- A real phone was not measured. Absolute numbers on a device will differ; the ratios are the useful part.

## Bundle size (unchanged)
| part | raw | deflated (APK zips assets) |
|---|---|---|
| `human_v5/*.bin` (249 motion caches) | 110.5 MB | ~37.7 MB |
| `data/*.json` (293, raw equipment + fit data) | 33.5 MB | ~4.8 MB |
| `data/*.wgm` (246 clips) | 3.3 MB | ~0.6 MB |
| `data/parts.bin` (part catalog) | 2.5 MB | ~0.7 MB |
| `three/` | 2.0 MB | - |
| whole `viewer3d/` | 148 MB | ~44 MB |

One open reads about 1.5-4 MB: index.html + three.js (2.1 MB), the two manifests (0.4 MB), parts.bin
(2.5 MB), the clip's .wgm, its raw .json when it has an overlay (238 of 246 clips, up to 0.8 MB), its
human .bin (~0.55 MB) and base.json.

## Bottlenecks found (before)
Profiled cold opens and transitions under 4x throttle:
1. **First-view camera search** (`qViewDir`): ~1,000 rays per view (10 candidate directions x ~105 body
   points) through `Raycaster.intersectObjects`, which tests every triangle of every merged machine mesh and
   sorts all hits only to check "any hit?". 140 ms (lat pulldown) to 710 ms (barbell squat) of a 0.9-1.8 s
   open, and the same again inside every exercise transition (the 0.7-1.0 s freezes mid-rep).
2. **Shader compile on first render**: 120-250 ms blocked in `getProgramInfoLog`/`setProgram`.
3. **Plate texture decode on first upload**: two 2048x1024 WebP tiles decoded by `<img>` on the main thread
   inside `texSubImage2D`, ~170 ms.
4. **Whole part catalog decoded up front**: every part in parts.bin built and normal-computed (~115 ms,
   ~10 MB JS heap) although a clip uses a few dozen.
5. three.js parse/compile (~230 ms throttled) and manifest JSON: not changed (see "Left").

## Changes
- `rayHits` replaces `intersectObjects(...).length`: same sphere/box early-outs, same
  `Ray.intersectTriangle` call, same face culling and near/far window as three.js `Mesh.raycast`, but stops
  at the first accepted triangle, skips runs of 32 triangles whose padded box the ray misses, and tries the
  last blocker that hid a point first. Instanced/skinned/morphed/interleaved meshes fall back to three.js.
- `fetchWgmParts` indexes part offsets once; a part is decoded (same code) on first use and memoised.
- Plate faces and plyo wood decode with `createImageBitmap` (flipped at decode, straight alpha, default
  colour conversion, `texture.flipY = false`); `<img>` loader is the fallback.
- `renderer.compileAsync` starts right after the models are built: on a cold open it compiles on the GPU
  while the first view is computed; on a transition it compiles while the current rep keeps playing, and the
  morph starts once programs are ready.

## Proof of no visual change
- **Pixels**: `?snap=` frames at rep progress 0, 0.5 and 1 for **all 251 exercises**, PNG-hashed, before vs
  after: **753/753 identical** (rerun after each batch). Two baseline runs were identical to each other, so
  the comparison is deterministic.
- **Raycast equivalence**: an instrumented copy compared `rayHits` with three.js `intersectObject(o,false)`
  on every object/ray of every exercise's first view: **4,440,080 tests, 0 mismatches**.
- No new console errors or warnings on any exercise. `phase-playback.test.mjs` 20/20 pass;
  `load-motion.test.mjs` fails 4 of 6 both before and after this work (pre-existing, unrelated).

## Results (4x CPU throttle)
All 251 exercises, one cold open each, before/after alternated in the same browser:

| | before | after |
|---|---|---|
| time to first frame, median | 963 ms | **554 ms** |
| time to first frame, p90 | 1,860 ms | **690 ms** |
| time to first frame, worst | 5,682 ms | **1,080 ms** |
| JS heap after first frame, median | 25.9 MB | **14.6 MB** |
| longest main-thread block, median | 452 ms | **158 ms** |
| longest main-thread block, p90 / worst | 1,244 / 5,093 ms | **216 / 335 ms** |

Ten exercises, median of 3 cold opens:

| exercise | first frame before | after | heap MB before | after | longest block before | after |
|---|---|---|---|---|---|---|
| barbell_squat | 2031 | 760 | 26.3 | 15.2 | 1334 | 199 |
| lat_pull_down | 1014 | 714 | 29.6 | 15.5 | 415 | 150 |
| cable_fly_high | 1804 | 561 | 31.7 | 18.9 | 1202 | 184 |
| machine_chest_press_plate | 1139 | 610 | 25.8 | 14.1 | 569 | 175 |
| machine_shoulder_press_plate | 2191 | 609 | 28.2 | 16.7 | 1450 | 209 |
| dumbbell_curl | 634 | 398 | 25.2 | 12.8 | 176 | 89 |
| smith_flat_bench_press | 2064 | 709 | 25.7 | 17.3 | 1494 | 198 |
| leg_press | 1755 | 740 | 27.5 | 14.3 | 1180 | 240 |
| rope_lat_pulldown | 991 | 794 | 26.2 | 15.9 | 419 | 159 |
| machine_fly | 983 | 570 | 27.0 | 15.1 | 458 | 145 |

In-page transitions (one page morphing through the same list), longest main-thread block while the rep
plays: before 71-1,052 ms (cable fly 989, shoulder press 1,052, smith bench 973, leg press 746); after
**0-96 ms** for every step.

## Left / not done
- three.js (2.1 MB unminified) parse/compile is now the largest fixed cost (~230 ms throttled, before any
  data arrives). Android WebView does not keep V8 code cache for `shouldInterceptRequest` responses, so
  this is paid on every new viewer. Shipping the minified three.js build would cut parse time; not done here
  because it swaps vendor files the pipeline copies.
- 238 clips still fetch and `JSON.parse` their raw equipment JSON (up to 0.8 MB) for the plate/machine
  overlay merge. Moving those parts into the binary .wgm is an asset-pipeline change (outside this stream).
- JS heap grows across a long chain of transitions (about 21 -> 68 MB over 9 morphs) before and after this
  work; not investigated whether that is a leak or uncollected garbage.
- Not verified on a physical phone; the Android host (`Exercise3DView`) was left unchanged.
