// Walking/running taken from two generated side videos: four measured step cycles, blended by speed and grade.
import follow from './follow-data.json' with { type: 'json' };
import { rig } from './rig.js';
import { gait } from './gait.js';

const tau = Math.PI * 2, wrap = p => p - Math.floor(p), mix = (a, b, t) => a + (b - a) * t;
const smooth = t => { t = Math.max(0, Math.min(1, t)); return t * t * (3 - 2 * t); };
const base = gait(4, 0, 0);
// four real step cycles cut out of the two videos, kept sample for sample
const cycles = { walk: ['flat', 30, 60], run: ['flat', 114, 129], walkUp: ['inc', 10, 38], runUp: ['inc', 120, 134] };
const turn = a => Math.atan2(Math.sin(a), Math.cos(a));
const mixAngle = (a, b, t) => a + turn(b - a) * t;
function read(name, list, phase) {
  const [clip, from, to] = cycles[name], v = list(follow[clip]), n = to - from;
  const at = wrap(phase) * n, i = Math.floor(at);
  const sample = k => v[from + k] - turn(v[to] - v[from]) * k / n; // close the loop
  return mixAngle(sample(i), i + 1 < n ? sample(i + 1) : sample(0), at - i);
}

export function motion(speed, grade, phase) {
  const slope = Math.atan(grade / 100), run = smooth((speed - 6) / 3);
  const up = Math.min(1, slope / follow.inc.slope);
  const at = (list, p) => mixAngle(
    mixAngle(read('walk', list, p), read('walkUp', list, p), up),
    mixAngle(read('run', list, p), read('runUp', list, p), up), run);
  const sides = {};
  for (const [side, offset] of [['r', 0], ['l', .5]]) // the near limbs, half a stride apart
    sides[side] = Object.fromEntries(['thigh', 'shank', 'upper', 'fore', 'reach'].map(k => [k, at(d => d.r[k], phase + offset)]));
  const hz = mix(.55 + .07 * speed, 1.3 + .022 * speed, run);
  return { bones: base.bones, root: base.root.clone(), slope, sides, torso: at(d => d.torso, phase),
    lift: Math.max(0, at(d => d.lift, phase)) * run, hz, cadence: hz * 120, stride: speed / 3.6 / hz, duty: mix(.62, .38, run) };
}

export function advance(state, speed, grade, dt) {
  const k = 1 - Math.exp(-6 * dt);
  const s = mix(state.speed ?? speed, speed, k), g = mix(state.grade ?? grade, grade, k);
  const phase = wrap((state.phase ?? 0) + dt * motion(s, g, 0).hz);
  return { speed: s, grade: g, phase, distance: state.distance + s / 3.6 * dt, pose: motion(s, g, phase) };
}

const rigs = new WeakMap();
export function retarget(hero, pose) {
  let body = rigs.get(hero);
  if (!body) rigs.set(hero, body = rig(hero, hero.bind, hero.scene.parent));
  body.pose({ r: pose.sides.r, l: pose.sides.l, torso: pose.torso, lift: pose.lift, slope: pose.slope });
}
