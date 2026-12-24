// Checks the 60 fps gate on 60/90/120 Hz frame timestamps without opening a browser.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('./index.html', import.meta.url), 'utf8');
const section = (from, to) => source.slice(source.indexOf(from), source.indexOf(to));

function gate() {
  const context = vm.createContext({});
  const helpers = section('const REP_FRAME_INTERVAL', 'renderer.domElement.addEventListener("webglcontextrestored"');
  assert.ok(helpers.includes('function frameAllowed'), 'missing viewer frame gate');
  vm.runInContext(`let nextRepFrame = null, limitRepFps = true;\n${helpers}\n` +
    'globalThis.reset = () => { nextRepFrame = null; limitRepFps = true; };\n' +
    'globalThis.disable = () => { limitRepFps = false; };\n', context);
  return context;
}

test('60 Hz frames with timing jitter are all drawn', () => {
  const g = gate();
  const jitter = [0, -1.4, 1.1, -0.7, 1.8, -1.9, 0.6, 1.3, -1.2, 0.2];
  let drawn = 0;
  const frames = 600;
  for (let i = 0; i < frames; i++) {
    const now = i * 1000 / 60 + jitter[i % jitter.length];
    if (g.frameAllowed(now, false)) drawn++;
  }
  assert.equal(drawn, frames, '60 Hz phone must not fall to 30 or 45 fps');
});

test('90 Hz and 120 Hz displays draw about 60 frames per second', () => {
  for (const hz of [90, 120]) {
    const g = gate();
    let drawn = 0;
    let first = null, last = null;
    for (let i = 0; ; i++) {
      const now = i * 1000 / hz;
      if (now > 10_000) break;
      if (g.frameAllowed(now, false)) {
        drawn++;
        if (first === null) first = now;
        last = now;
      }
    }
    const fps = (drawn - 1) * 1000 / (last - first);
    assert.ok(fps <= 60.01, `${hz} Hz display drew ${fps.toFixed(2)} fps`);
    assert.ok(fps >= 59.5, `${hz} Hz display dropped to ${fps.toFixed(2)} fps`);
  }
});

test('a touch frame is drawn immediately and later frames stay capped', () => {
  const g = gate();
  assert.equal(g.frameAllowed(0, false), true);
  assert.equal(g.frameAllowed(8.33, false), false);
  assert.equal(g.frameAllowed(4, true), true, 'first touch frame must not wait for the cadence deadline');
  assert.equal(g.frameAllowed(12, false), false);
  assert.equal(g.frameAllowed(20.667, false), true);
});

test('the cap can still be turned off explicitly', () => {
  const g = gate();
  g.disable();
  assert.equal(g.frameAllowed(0, false), true);
  assert.equal(g.frameAllowed(1, false), true);
  assert.equal(g.frameAllowed(2, false), true);
});
