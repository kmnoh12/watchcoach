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
- JS heap growth across transitions: investigated and fixed in round 2 (below).
- Not verified on a physical phone; the Android host (`Exercise3DView`) was left unchanged.

## Round 2 (2026-12-01): memory across exercise switches
Measured in one page morphing through exercises (`transitionTo`), heap read after two forced GCs, GPU
geometry count from `renderer.info.memory` (debug copy only). Same frozen bundle for before and after.

What was growing:
- **Real GPU leak**: with a set load (`?kg=`, as the workout screen uses) every morph left the old model's
  load-rig geometries, instanced-track buffers and the morph's per-part pieces uploaded. 10 exercises x 3
  rounds: GPU geometries 31 -> 707 and still rising on revisits.
- **Unbounded caches**: every exercise ever shown kept its parsed machine and decoded human motion
  (`cache`, `humanCache`), about 1 MB heap each. The earlier "21 -> 68 MB" was mostly this plus garbage not
  yet collected (no forced GC in that run).

Fix (`tools/viewer3d/index.html`, runtime only):
- `disposeModel` now frees the GPU buffers of everything the leaving model drew (machine parts, load rig,
  instanced meshes, parts drawn alone during the morph), skipping any geometry another live model or the
  screen still draws. A cached/shared geometry drawn again later is simply re-uploaded by three.js.
- Parsed clips and human motion are kept for the last 4 exercises only (`KEEP_CLIPS`); older ones are
  refetched if shown again.

| run | before (heap MB / GPU geometries) | after |
|---|---|---|
| 40 distinct exercises, step 0 | 10.1 / 11 | 10.1 / 11 |
| step 10 | 23.3 / 218 | 17.0 / 26 |
| step 20 | 34.4 / 411 | 17.3 / 24 |
| step 30 | 43.0 / 490 | 16.7 / 10 |
| step 40 | 54.0 / 586 | **18.9 / 11** |
| 10 exercises x 3 rounds with kg=40, last step | 27.8 / 707 | **18.5 / 39** |

After the fix both heap and GPU geometry count plateau (per-exercise counts are identical on every
revisit). All 70 morphs returned true; no console errors besides a favicon 404 from the test server.
Cold-open pixels: `?snap=` frames (0, 0.5, 1) of the 10-exercise list, before vs after: 30/30 identical.
Not done: the full 251-exercise pixel rerun for this change (the change only touches disposal and cache
eviction, which a cold open never reaches), and no pixel comparison of frames after a morph.

## Left after round 2 (quota stop)
- ~~Minified three.js not switched yet.~~ Done in round 3 (below).
- Android host (`Exercise3DView`, not edited), from reading the code:
  - Routine and exercise-info screens (`MainActivity.exerciseAnimationView` without `keepAlive`) build a new
    `WebView` and cold-load the whole viewer on every open; only the workout screen keeps and morphs one
    viewer. Reusing a kept viewer there (morph via `transitionTo`) would skip WebView creation, three.js parse
    and shader compile.
  - `shouldInterceptRequest` serves every asset from `context.assets` with no cache: each new viewer re-reads
    and re-inflates three.js and parts.bin, and V8 keeps no code cache for intercepted responses, so three.js
    is parsed again every time (the reason the minified build matters).
  - `TabScreens.kt` creates its own stats-figure viewer while `MainActivity` keeps `statsFigureView`; if both
    paths are reachable the stats page is loaded twice.
  - Not measured on a device.

## Round 3 (2026-12-01): minified three.js
- Same three.js release (r184, npm `three@0.184.0`; the shipped unminified files were byte-identical to it).
  `three.module.min.js` (365 KB) and `three.core.min.js` (384 KB) are vendored in `tools/viewer3d/three/`;
  `tools/build_app3d_v5.py` and `tools/build_v5_hand_viewer_copy.py` copy them into the bundle's `three/`;
  the importmaps of `index.html` and `human_stats.html` point `three` at `three.module.min.js`.
  `OrbitControls.js` (addons) is unchanged and resolves `three` through the importmap, so it uses the
  minified build too. The unminified files stay in the bundle (unused, nothing else references them).
- The phone bundle and `work/viewer3d-oldhand` got the two files and the importmap line only (the rest of
  their html was left as it was; the next refresh copies the current pages anyway).
- Bytes read per open for three.js: 2.08 MB -> 0.75 MB.

Proof of no visual change (same harness as above, page served from the phone bundle, before/after html
differing only in the importmap): `__snap` frames 0, 0.5, 1 of 26 exercises (every 10th of the 251) =
**78/78 identical**, plus the `human_stats.html` page screenshot identical. Network check: before loaded
`three.module.js`, after `three.module.min.js` on every page. No console errors or page errors.

Cold open, 4x CPU throttle, median of 3 per exercise (10 exercises of the table above, alternated):
time to first frame median **386 -> 369 ms** (per-exercise gain -2 to +20 ms, about one frame).
`human_stats.html` to painted figure, median of 5: **200 -> 192 ms**. On this desktop V8 the gain is
much smaller than the ~230 ms parse estimate (lazy parsing already skips most function bodies); a phone
WebView without code cache may gain more but was not measured.

## Android host (2026-12-01, S1a)
Scope: `phone/.../Exercise3DView.kt`, `MainActivity.kt` (detail viewer, `onTrimMemory`), `ui/TabScreens.kt` +
`ui/StatsCharts.kt` (stats figure). No page/asset change. Verified by Robolectric/unit tests and debug builds
only; **no device or emulator run, so no on-device timing**.

1. **Detail screens cold-loaded a new WebView on every open** (confirmed). The non-workout callers of
   `exerciseAnimationView` are the exercise record screen and the exercise info screen (the routine list rows only
   ever use the light `ExercisePreviewView`). Record -> info -> back to record built three WebViews for one exercise.
   Now both screens share one activity-owned kept viewer (`MainActivity.detailViewer`):
   - same exercise again (record <-> info hops, reopening it): the running page is moved to the new screen as is
     (no WebView, no page load, no three.js parse, no shader compile);
   - another exercise: `Exercise3DView.reload(id)` loads the page fresh **in the same WebView** (the same cold open
     as before, so the same first frame; only WebView construction is saved). A cover in the viewer background
     colour hides the previous exercise's last frame until the new page finishes loading, and the old page is
     dropped from history. A morph (`transitionTo`) was not used here because it animates from the old exercise and
     would change what the screen shows.
   - Lifecycle/memory: off screen the kept viewer is paused (as every kept viewer), and it tears itself down after
     30 s off screen (`releaseWhenDetachedMs`, main-thread Handler, cancelled on re-attach), on
     `onTrimMemory` (UI hidden / running low) and in `onDestroy`. If the kept viewer is still on screen when another
     detail view is asked for, that screen gets its own throwaway viewer as before. The workout screen's viewer is
     unchanged.
2. **Assets were re-read and re-inflated from the APK for every page** (confirmed). `shouldInterceptRequest` now
   serves from an in-process LRU of inflated bytes (`Exercise3DView.openAsset`: files up to 4 MB, 12 MB budget,
   larger files stream as before; cleared by `trimAssetCache()` on memory pressure). It cannot serve a stale file:
   bundled assets only change with an app update, which restarts the process. No HTTP cache headers were added:
   intercepted responses do not go through the WebView HTTP/code cache, and a URL-keyed disk cache would be the one
   thing that could outlive an update. V8 still re-parses three.js on each new page (that is what the minified build
   from round 3 reduces).
3. **Stats figure loaded twice?** Not in the app: the only `StatsUi` built in production passes `statsFigure()`
   (the one kept `human_stats.html` view), and the AndroidView factory reuses and re-parents it. The second path was
   `StatsUi.figure`'s default, which built a new non-kept viewer for any caller that did not pass one (used by the
   screenshot tests). The default is now `null` and the stats chart draws an empty black panel instead, so no caller
   can load the page a second time by omission.

Tests: `ExerciseViewerHostTest` (6): cached bytes equal the APK bytes and each request gets its own stream; the
cache stays within budget over 40 motion files; `reload` switches a kept viewer and a destroyed one ignores it; a
parked viewer survives 10 s off screen and a re-attach cancels the countdown, then is torn down 30 s after leaving
(abandon callback once); a viewer without release stays parked; `StatsUi` builds no figure of its own. Full runs:
phone 472 passed / 1 skipped (`CameraEndFieldReplayTest`, needs field data), wear 206 passed, phone and wear
`assembleDebug` OK (built over Codex's uncommitted `core/` edits in the same tree).

Not measured / left: the actual time saved per detail open on a phone (WebView construction and APK inflate are
not reproducible on the desktop harness); whether the same-WebView reload also lets V8 reuse its in-isolate
compilation for three.js was not checked.
