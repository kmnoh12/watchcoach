// Browser test for switching exercises mid-morph (restart toward the newest request).
// Usage: node tools/viewer3d/morph-restart.test.cjs [OLD_INDEX_HTML]
//   Serves the phone bundle (phone/src/main/assets/viewer3d, or $VIEWER3D_BUNDLE) with index.html taken from
//   tools/viewer3d/index.html. With OLD_INDEX_HTML (e.g. `git show HEAD~1:tools/viewer3d/index.html > old.html`),
//   a single switch is also rendered with that page and must match frame for frame (pixels and vertices).
// Playwright comes from $PLAYWRIGHT_DIR or work/viewer_load_20261128/browser/node_modules/playwright.
// Time is driven by hand (the page's animation loop is stopped), so every run steps the same frames.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');

const REPO = path.resolve(__dirname, '../..');
const { chromium } = require(process.env.PLAYWRIGHT_DIR
  || path.join(REPO, 'work/viewer_load_20261128/browser/node_modules/playwright'));
const bundle = path.resolve(process.env.VIEWER3D_BUNDLE || path.join(REPO, 'phone/src/main/assets/viewer3d'));
const pages = { new: path.join(__dirname, 'index.html') };
if (process.argv[2]) pages.old = path.resolve(process.argv[2]);

const DT = 1000 / 60;
const hook = `
let qaCreated = 0, qaDisposed = 0, qaPrev = null;
{ const prepare = prepareModels, dispose = disposeModel;
  prepareModels = async names => { const models = await prepare(names); qaCreated += models.length; return models; };
  disposeModel = m => { qaDisposed++; return dispose(m); }; }
window.morphQA = {
  stop() { renderer.setAnimationLoop(null); playRep(0); qaPrev = null; },
  request(id) { const p = requestExercise(id); window.__qaResults ??= []; const r = {id}; window.__qaResults.push(r); p.then(ok => r.ok = ok); },
  live() { renderer.setAnimationLoop(now => { advanceViewer(now); controls.update(); renderer.render(scene, camera); }); },
  ready() { return !pendingExercise || !!pendingExercise.model; },
  // One frame at time now, then what moved since the last frame.
  step(now, shot = false) {
    advanceViewer(now); controls.update(); renderer.render(scene, camera);
    // Read the frame in the same task as its render: the drawing buffer is not kept after it is composited.
    const png = shot ? renderer.domElement.toDataURL('image/png') : undefined;
    const human = (transition ? transition.from : shown[0]).human.geom.attributes.position.array;
    const eq = new Map();
    world.traverseVisible(o => {
      if (!o.isMesh || o.material === undefined || o.geometry === undefined) return;
      if (o.material.color && o.material.color.getHex() === 0x63d6de && o.geometry.attributes.position.count > 1000) return;   // the person
      const e = o.matrixWorld.elements;
      eq.set(o.uuid, [e[12], e[13], e[14], o.material.opacity ?? 1]);
    });
    const cur = { human: Float32Array.from(human), pos: camera.position.clone(), target: controls.target.clone(), eq };
    const out = { now, transition: transition?.id ?? null, vMax: 0, cam: 0, tgt: 0, move: 0, popIn: 0, popOut: 0 };
    if (qaPrev) {
      const a = qaPrev.human, b = cur.human;
      for (let i = 0; i < b.length; i += 3) out.vMax = Math.max(out.vMax, Math.hypot(b[i]-a[i], b[i+1]-a[i+1], b[i+2]-a[i+2]));
      out.cam = cur.pos.distanceTo(qaPrev.pos); out.tgt = cur.target.distanceTo(qaPrev.target);
      for (const [id, [x, y, z, o]] of eq) {
        const p = qaPrev.eq.get(id), was = p ? p[3] : 0;
        out.popIn = Math.max(out.popIn, o - was);
        if (p && o > .05 && was > .05) out.move = Math.max(out.move, Math.hypot(x-p[0], y-p[1], z-p[2]));
      }
      for (const [id, p] of qaPrev.eq) out.popOut = Math.max(out.popOut, p[3] - (eq.get(id)?.[3] ?? 0));
    }
    qaPrev = cur;
    return shot ? { out, png } : out;
  },
  human() { return Array.from((transition ? transition.from : shown[0]).human.geom.attributes.position.array); },
  rotateAndZoom() {
    const offset = camera.position.clone().sub(controls.target).applyAxisAngle(UP, .85).multiplyScalar(.62);
    setView({ target: controls.target, offset });
  },
  state() {
    return { active: activeExercise, transition: transition?.id ?? null, pending: pendingExercise?.id ?? null,
      controls: controls.enabled, damping: controls.enableDamping, worldChildren: world.children.length,
      target: controls.target.toArray(), pos: camera.position.toArray(),
      view: defaultView && { t: defaultView.target.toArray(), o: defaultView.offset.toArray() },
      created: qaCreated, disposed: qaDisposed, results: window.__qaResults ?? [],
      geometries: renderer.info.memory.geometries };
  },
};`;

const types = { '.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json' };
const server = http.createServer((req, res) => {
  const url = new URL(req.url, 'http://localhost');
  const pathname = decodeURIComponent(url.pathname);
  if (pathname === '/index.html') {
    const body = fs.readFileSync(pages[url.searchParams.get('page') || 'new'], 'utf8');
    assert(body.includes('</script>\n</body>'));
    res.setHeader('Content-Type', 'text/html');
    res.end(body.replace('</script>\n</body>', hook + '\n</script>\n</body>'));
    return;
  }
  const file = path.resolve(bundle, '.' + pathname);
  if (!file.startsWith(bundle + path.sep) || !fs.existsSync(file)) { res.writeHead(404).end(); return; }
  res.setHeader('Content-Type', types[path.extname(file)] || 'application/octet-stream');
  fs.createReadStream(file).pipe(res);
});

let browser;
async function open(ex, page = 'new') {
  const tab = await browser.newPage({ viewport: { width: 540, height: 720 } });
  const errors = [];
  tab.on('pageerror', e => errors.push(String(e.message)));
  tab.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
  const url = new URL('/index.html', 'http://127.0.0.1:' + server.address().port);
  url.search = new URLSearchParams({ ex, page });
  await tab.goto(url.href, { waitUntil: 'domcontentloaded' });
  await tab.waitForFunction(() => window.__ready && window.morphQA, null, { timeout: 60000 });
  await tab.evaluate(() => morphQA.stop());
  return { tab, errors };
}

// Steps frames from `from` to `until` (ms of synthetic time); requests fire at their times, each waiting until the
// new target is prepared, so the restart lands on that exact frame.
async function run(tab, schedule, until, shots = []) {
  const frames = [], images = {}, humans = {};
  const queue = schedule.slice();
  for (let i = 0, now = 0; now <= until; i++, now = i * 1000 / 60) {   // exact on every 50 ms, so restarts and ends land alike
    while (queue.length && queue[0][0] <= now) {
      const [, id] = queue.shift();
      await tab.evaluate(id => morphQA.request(id), id);
      await tab.waitForFunction(() => morphQA.ready(), null, { timeout: 60000, polling: 20 });
    }
    if (shots.includes(i)) {
      const { out, png } = await tab.evaluate(now => morphQA.step(now, true), now);
      frames.push(out); images[i] = png;
      humans[i] = await tab.evaluate(() => morphQA.human());
    } else frames.push(await tab.evaluate(now => morphQA.step(now), now));
  }
  return { frames, images, humans, state: await tab.evaluate(() => morphQA.state()) };
}

// Pixels that differ between two PNG data URLs, and the largest channel difference.
async function pixelDiff(a, b) {
  if (a === b) return { pixels: 0, max: 0 };
  const tab = await browser.newPage();
  const out = await tab.evaluate(async ([a, b]) => {
    const load = src => new Promise(r => { const i = new Image(); i.onload = () => r(i); i.src = src; });
    const [x, y] = await Promise.all([load(a), load(b)]);
    const data = img => { const c = document.createElement('canvas'); c.width = img.width; c.height = img.height;
      const g = c.getContext('2d'); g.drawImage(img, 0, 0); return g.getImageData(0, 0, c.width, c.height).data; };
    const p = data(x), q = data(y);
    let pixels = 0, max = 0;
    for (let i = 0; i < p.length; i += 4) {
      const d = Math.max(Math.abs(p[i]-q[i]), Math.abs(p[i+1]-q[i+1]), Math.abs(p[i+2]-q[i+2]));
      if (d) { pixels++; max = Math.max(max, d); }
    }
    return { pixels, max };
  }, [a, b]);
  await tab.close();
  return out;
}

const START = 'chest_press';
const close = (a, b, tol) => a.every((x, i) => Math.abs(x - b[i]) <= tol);
const report = {};

async function main() {
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  browser = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  try {
    // 1. One switch: baseline motion per frame, and (with an old page) frame-identical to the previous viewer.
    const T0 = 300, END = T0 + 2000 + 200;
    const shots = [0, 18, 30, 60, 90, 120, 138, 150].map(i => i + Math.round(T0 / DT));
    const single = {};
    for (const page of Object.keys(pages)) {
      const { tab, errors } = await open(START, page);
      single[page] = await run(tab, [[T0, 'dumbbell_curl']], END, shots);
      single[page].errors = errors;
      await tab.close();
    }
    const one = single.new;
    console.log('single-switch state', JSON.stringify(one.state));
    assert.deepEqual(one.errors, []);
    assert.equal(one.state.active, 'dumbbell_curl');
    assert.equal(one.state.transition, null);
    assert.equal(one.state.controls, true);
    assert.equal(one.state.damping, true);
    assert.deepEqual(one.state.results, [{ id: 'dumbbell_curl', ok: true }]);
    if (single.old) {
      const diff = {};
      for (const i of shots) {
        assert.deepEqual(single.new.humans[i], single.old.humans[i], `frame ${i} vertices differ from the old viewer`);
        diff[i] = await pixelDiff(single.new.images[i], single.old.images[i]);
      }
      console.log('pixel diff vs old', JSON.stringify(diff));
      // Per-frame motion matches too (to 1e-9; the idle frames before the switch carry 1e-15 orbit-damping noise).
      single.new.frames.forEach((f, i) => {
        const g = single.old.frames[i];
        assert.equal(f.transition, g.transition, `frame ${i} state`);
        for (const key of ['vMax', 'cam', 'tgt', 'move', 'popIn', 'popOut']) assert.ok(Math.abs(f[key] - g[key]) < 1e-9, `frame ${i} ${key}`);
      });
      for (const i of shots) assert.equal(diff[i].pixels, 0, `frame ${i} pixels differ from the old viewer`);
      report.identicalToOld = shots.length + ' frames (pixels + vertices) and all ' + one.frames.length + ' frame deltas';
    }

    // Per-frame motion of an uninterrupted morph, leaving out the start and the final swap to the real model.
    const morphing = one.frames.filter(f => f.transition && f.now > T0 + DT * 1.5 && f.now < T0 + 2000 - DT * 1.5);
    const normal = key => Math.max(...morphing.map(f => f[key]));
    const limit = { vMax: normal('vMax'), cam: normal('cam'), tgt: normal('tgt'), move: normal('move'),
      popIn: normal('popIn'), popOut: normal('popOut') };
    report.normalPerFrameMax = limit;

    // A restart may not move anything more in one frame than a normal morph does (25% margin, and at least
    // 1 mm / 2 mm / 0.12 opacity so a still baseline does not flag ordinary small motion).
    const floor = { vMax: .001, cam: .002, tgt: .002, move: .002, popIn: .12, popOut: .12 };
    function noPop(frames, at, label) {
      const worst = {};
      for (const f of frames.filter(f => f.now >= at - DT / 2 && f.now <= at + 4 * DT)) {
        for (const key of Object.keys(limit)) {
          const bound = Math.max(limit[key] * 1.25, floor[key]);
          worst[key] = Math.max(worst[key] ?? 0, f[key]);
          assert.ok(f[key] <= bound, `${label}: ${key} ${f[key].toFixed(4)} at ${f.now.toFixed(0)} ms > ${bound.toFixed(4)}`);
        }
      }
      return worst;
    }

    // The final view and pose of each final exercise when reached by one direct switch.
    async function direct(id) {
      const { tab } = await open(START);
      const r = await run(tab, [[T0, id]], END);
      const human = await tab.evaluate(() => morphQA.human());
      await tab.close();
      return { state: r.state, human, frames: r.frames };
    }

    const scenarios = {
      twoQuick: [[T0, 'flat_bench'], [T0 + 400, 'lat_pull_down']],
      fiveApart: [[T0, 'barbell_squat'], [T0 + 300, 'dumbbell_lateral_raise'], [T0 + 600, 'leg_press'],
        [T0 + 900, 'conventional_deadlift'], [T0 + 1200, 'seated_row']],
      heldDumbbells: [[T0, 'dumbbell_shoulder_press'], [T0 + 1100, 'cable_curl']],
      backToMorphing: [[T0, 'flat_bench'], [T0 + 400, 'leg_press'], [T0 + 400, 'flat_bench']],
    };
    for (const [name, schedule] of Object.entries(scenarios)) {
      if (process.env.SCENARIO && process.env.SCENARIO !== name) continue;
      const last = schedule.at(-1);
      // Returning to the in-flight destination cancels the pending load and reuses the
      // first morph and its promise. The intermediate exercise never gets a frame.
      const resumed = name === 'backToMorphing';
      const start = resumed ? T0 : last[0];
      const { tab, errors } = await open(START);
      const r = await run(tab, schedule, start + 2000 + 200);
      const human = await tab.evaluate(() => morphQA.human());
      await tab.close();
      const want = await direct(last[1]);
      assert.deepEqual(errors, [], name + ' console errors');
      assert.equal(r.state.active, last[1], name + ' final exercise');
      assert.equal(r.state.transition, null);
      assert.equal(r.state.pending, null);
      assert.equal(r.frames.find(f => f.now >= T0).transition, schedule[0][1], name + ' starts during the rep');
      assert.equal(r.frames.find(f => f.now >= start + 1950).transition, last[1], name + ' morph still running');
      assert.equal(r.frames.find(f => f.now >= start + 2000).transition, null, name + ' ends after two seconds');
      assert.equal(r.state.controls, true, name + ' controls back on');
      assert.equal(r.state.damping, true);
      assert.ok(close(r.state.view.t, want.state.view.t, 1e-6) && close(r.state.view.o, want.state.view.o, 1e-6), name + ' default view');
      assert.ok(close(r.state.target, want.state.target, 1e-4) && close(r.state.pos, want.state.pos, 1e-4), name + ' camera at default view');
      const off = Math.max(...human.map((x, i) => Math.abs(x - want.human[i])));
      assert.ok(off <= 1e-5, `${name} final pose off by ${off}`);
      assert.deepEqual(r.state.results.map(x => x.ok), resumed ? [true, false, true] :
        schedule.map((_, i) => i === schedule.length - 1), name + ' promises');
      // Only the final model is still alive, nothing extra is in the scene, and GPU geometry is no higher than a direct switch.
      assert.equal(r.state.created - r.state.disposed, 1, name + ' live models');
      assert.equal(r.state.worldChildren, 1, name + ' scene children');
      assert.ok(r.state.geometries <= want.state.geometries + 2, `${name} geometries ${r.state.geometries} vs ${want.state.geometries}`);
      const worst = {};
      if (resumed) {
        // A cancelled load must not perturb even one frame of the original path.
        r.frames.forEach((frame, i) => {
          const directFrame = want.frames[i];
          assert.equal(frame.transition, directFrame.transition);
          for (const key of ['cam', 'tgt', 'vMax']) {
            assert.ok(Math.abs(frame[key] - directFrame[key]) < 1e-7, `${name} frame ${i} ${key}`);
          }
        });
      } else {
        for (const [at] of schedule.slice(1)) {
          for (const [k, v] of Object.entries(noPop(r.frames, at, name))) worst[k] = Math.max(worst[k] ?? 0, v);
        }
      }
      report[name] = { final: last[1], restarts: resumed ? 0 : schedule.length - 1, worstAtRestart: worst,
        geometries: [r.state.geometries, want.state.geometries], created: r.state.created, disposed: r.state.disposed };
    }

    // The trimmed Arnold press plays a short closing bridge. A switch in that bridge must start from the exact
    // frame and camera already on screen, just as the first switch starts from the camera the user moved.
    const lateAt = T0 + 1900;
    async function lateSwitch(page) {
      const { tab, errors } = await open(START, page);
      const sample = () => tab.evaluate(() => ({ state: morphQA.state(), human: morphQA.human() }));
      const requestAt = async (id, time) => {
        await tab.evaluate(id => morphQA.request(id), id);
        await tab.waitForFunction(() => morphQA.ready(), null, { timeout: 60000, polling: 20 });
        await tab.evaluate(time => morphQA.step(time), time);
        return sample();
      };
      await tab.evaluate(time => { morphQA.step(time); morphQA.rotateAndZoom(); }, T0 - DT);
      const adjusted = await sample();
      const first = await requestAt('arnold_press', T0);
      assert.ok(close(first.state.pos, adjusted.state.pos, 1e-7), 'initial morph starts at the rotated, zoomed camera');
      await tab.evaluate(time => morphQA.step(time), lateAt - DT);
      const bridge = await sample();
      assert.equal(bridge.state.transition, 'arnold_press');
      const restart = await requestAt('seated_row', lateAt);
      let time = lateAt;
      let state = restart.state;
      while (state.transition !== 'seated_row' && time < lateAt + 200) {
        time += 10;
        state = await tab.evaluate(time => { morphQA.step(time); return morphQA.state(); }, time);
      }
      if (page === 'new') {
        assert.equal(time, lateAt, 'restart takes the first frame of the new request');
        assert.ok(close(restart.state.pos, bridge.state.pos, 1e-7), 'closing bridge preserves the current camera');
        assert.ok(close(restart.state.target, bridge.state.target, 1e-7), 'closing bridge preserves the current aim');
        assert.deepEqual(restart.human, bridge.human, 'closing bridge preserves the current pose');
        assert.equal((await tab.evaluate(time => morphQA.step(time), lateAt + 1999)).transition, 'seated_row');
        assert.equal((await tab.evaluate(time => morphQA.step(time), lateAt + 2000)).transition, null);
        const end = await sample();
        assert.equal(end.state.active, 'seated_row');
        assert.equal(end.state.created - end.state.disposed, 1);
        assert.ok(close(end.state.pos, end.state.view.t.map((v, i) => v + end.state.view.o[i]), 1e-7));
      }
      assert.deepEqual(errors, []);
      await tab.close();
      return time - lateAt;
    }
    report.closingBridge = { delayMs: await lateSwitch('new') };
    if (pages.old) report.closingBridge.previousDelayMs = await lateSwitch('old');

    // Real time with the page's own loop: a burst inside one prepare (superseded while loading) plus restarts.
    const { tab, errors } = await open(START);
    await tab.evaluate(() => morphQA.live());
    await tab.evaluate(() => {
      const ids = ['flat_bench', 'hack_squat', 'cable_fly_mid', 'dumbbell_curl', 'machine_row_plate', 'pull_up', 'leg_extension'];
      const at = [0, 10, 20, 300, 600, 900, 1200];
      ids.forEach((id, i) => setTimeout(() => morphQA.request(id), at[i]));
    });
    await tab.waitForFunction(() => { const s = morphQA.state(); return s.results.length === 7 && s.results.every(r => r.ok !== undefined) && !s.transition && !s.pending; },
      null, { timeout: 60000, polling: 100 });
    const live = await tab.evaluate(() => morphQA.state());
    await tab.close();
    assert.deepEqual(errors, [], 'real-time console errors');
    assert.equal(live.active, 'leg_extension');
    assert.deepEqual(live.results.map(r => r.ok), [false, false, false, false, false, false, true]);
    assert.equal(live.created - live.disposed, 1);
    assert.equal(live.worldChildren, 1);
    assert.equal(live.controls, true);
    report.realTime = { final: live.active, created: live.created, disposed: live.disposed };
  } finally {
    await browser.close();
    server.close();
  }
  console.log(JSON.stringify(report, null, 1));
  console.log('PASS');
}
main().catch(error => { console.error(error); process.exitCode = 1; });
