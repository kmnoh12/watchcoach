import { Quaternion, Vector3 } from 'three';
import locomotion from '../../poses/v6_locomotion.json' with { type: 'json' };

const tau = Math.PI * 2;
const wrap = p => p - Math.floor(p);
const mix = (a, b, t) => a + (b - a) * t;
const smooth = t => {
  t = Math.max(0, Math.min(1, t));
  return t * t * (3 - 2 * t);
};
const pitch = a => new Quaternion(Math.sin(a / 2), 0, 0, Math.cos(a / 2));
const clips = ['walk', 'run'].map(name => locomotion.clips.find(c => c.name === name));
const tracks = clips.map(clip => clip.tracks.filter(t => t.name.endsWith('.quaternion')));
const legs = ['l', 'r'];

// Player GLB bind transforms. The spreading rest pose is not a vertical T-pose.
const bind = legs.map((_, i) => {
  const side = 1 - 2 * i;
  const world = (x, y, z, w) => new Quaternion(x, side * y, side * z, w).normalize();
  return {
    thigh: world(.986359, .113804, .113803, -.034547),
    calf: world(.995941, .063582, .063582, -.004059),
    foot: world(.810934, .302528, .302527, .399175),
    hip: new Vector3(.1 * side, -.017911, .021891)
  };
});
const upper = .473392;
const lower = .393192;
const down = new Vector3(0, 1, 0); // bone-local +Y points towards the child

export function parameters(speedKmh, inclinePct) {
  if (!Number.isFinite(speedKmh) || !Number.isFinite(inclinePct)) {
    throw new RangeError('Expected finite speed and grade');
  }
  const speed = Math.max(.3, Math.min(20, speedKmh));
  const grade = Math.max(0, Math.min(50, inclinePct));
  const slope = Math.atan(grade / 100);
  const run = smooth((speed - 6.4) / 2.2);
  const fast = smooth((speed - 8) / 12);
  const cadence = 61 + 10.5 * speed + 23 * run - 8.1 * Math.max(0, speed - 8) + grade * .13;
  const duty = mix(.73 - .025 * speed, .405 - .155 * fast, run);
  return { speed, grade, slope, run, fast, cadence, duty, stride: speed / 3.6 * 120 / cadence };
}

function sample(track, seconds) {
  const frame = seconds / track.times.at(-1) * (track.times.length - 1);
  const i = Math.min(track.times.length - 2, Math.floor(frame));
  const a = new Quaternion().fromArray(track.values, i * 4);
  const b = new Quaternion().fromArray(track.values, i * 4 + 4);
  return a.slerp(b, frame - i);
}

// Align the two source clips by left foot strike and toe-off, not by frame number.
function upperBody(p, phase) {
  const time = clips.map((c, i) => {
    const contact = i ? .27 : .62;
    const strike = i ? .08 : 0;
    const t = phase < p.duty
      ? phase / p.duty * contact
      : contact + (phase - p.duty) / (1 - p.duty) * (1 - contact);
    return wrap(strike + t) * c.duration;
  });
  const bones = {};
  for (const [i, t] of tracks[0].entries()) {
    const name = t.name.split('.')[0];
    if (/^(thigh|calf|foot|ball)_/.test(name)) continue;
    const walk = sample(t, time[0]);
    bones[name] = walk.slerp(sample(tracks[1][i], time[1]), p.run);
  }
  // Work in deck coordinates. Cancel the deck tilt and add a smaller forward lean.
  const lean = .07 + .10 * p.run + .05 * p.fast + .43 * p.slope;
  bones.pelvis.premultiply(pitch(lean + p.slope - .15 - .10 * p.run));
  bones.neck_01.premultiply(pitch(-lean * .55));
  return bones;
}

function footTarget(p, phase, side) {
  const planted = phase < p.duty;
  const u = planted ? phase / p.duty : (phase - p.duty) / (1 - p.duty);
  const span = p.stride * p.duty;
  const front = span * (.54 - .14 * p.run - .04 * p.fast) - .04 * p.slope;
  const back = front - span;
  const lift = Math.sin(Math.PI * u);
  const heel = (.23 - .18 * p.run) * smooth(p.speed / 4);
  const toe = (.54 + .24 * p.run) * smooth(p.speed / 4);
  let z, angle, height;
  if (planted) {
    z = front - phase * p.stride;
    angle = -heel * (1 - smooth(u / .19)) + toe * smooth((u - .67) / .33);
    height = 0;
  } else {
    // Hermite endpoints share the belt velocity, including through toe-off.
    z = mix(back, front, smooth(u)) - p.stride * (1 - p.duty) * u * (1 - u) * (1 - 2 * u);
    angle = mix(toe, -heel, smooth(u)) + (.14 + .34 * p.run) * lift * (1 - u);
    height = lift * lift * (.105 + .19 * p.run + .08 * p.fast + .10 * p.slope)
      * (1 + .4 * p.run * (1 - 2 * u)) * (.17 + .83 * smooth(p.speed / 4));
  }
  // Roll around the leading or trailing edge of the V6 sole, not the ankle.
  const pivot = angle < 0 ? -.0876 : .18839;
  const c = Math.cos(angle), s = Math.sin(angle);
  const ankle = new Vector3(side * .103, height + .1 * c + pivot * s, z + pivot * (1 - c) + .1 * s);
  return { ankle, angle, planted, height, z };
}

function orient(bindRotation, direction) {
  const rest = down.clone().applyQuaternion(bindRotation);
  return new Quaternion().setFromUnitVectors(rest, direction).multiply(bindRotation);
}

function solveLeg(bones, i, hip, foot) {
  const name = legs[i];
  const target = foot.ankle.clone().sub(hip);
  const length = target.length();
  const axis = target.divideScalar(length);
  const pole = new Vector3(i ? -.065 : .065, 0, 1);
  pole.addScaledVector(axis, -pole.dot(axis)).normalize();
  const along = (length * length + upper * upper - lower * lower) / (2 * length);
  const knee = hip.clone().addScaledVector(axis, along)
    .addScaledVector(pole, Math.sqrt(Math.max(0, upper * upper - along * along)));
  const thigh = orient(bind[i].thigh, knee.clone().sub(hip).normalize());
  const calf = orient(bind[i].calf, foot.ankle.clone().sub(knee).normalize());
  const ankle = pitch(foot.angle).multiply(bind[i].foot);
  bones['thigh_' + name] = bones.pelvis.clone().invert().multiply(thigh);
  bones['calf_' + name] = thigh.invert().multiply(calf);
  bones['foot_' + name] = calf.invert().multiply(ankle);
  // Ball is rigidly attached to the foot, as in the GLB bind pose.
}

// One cycle = left strike to the next left strike. Distances are metres in
// belt coordinates (+Z forward, +Y normal to the deck). Rotations are local.
export function gait(speedKmh, inclinePct, phase) {
  return solve(parameters(speedKmh, inclinePct), phase);
}

function solve(p, phase, previous, travel) {
  if (!Number.isFinite(phase)) throw new RangeError('Expected finite phase');
  phase = wrap(phase);
  const bones = upperBody(p, phase);
  const feet = legs.map((_, i) => footTarget(p, wrap(phase + i * .5), 1 - 2 * i));
  for (const [i, foot] of feet.entries()) {
    const before = previous?.feet[i];
    const t = wrap(phase + i * .5);
    const swing = smooth((t - p.duty) / (1 - p.duty));
    // Keep the contact in belt space during acceleration. Release the offset
    // in the air, so the next landing is at the new stride's target.
    let offset = 0;
    if (before?.planted && foot.planted) {
      offset = before.z - travel - foot.z;
    } else if (before && !foot.planted) {
      const oldT = wrap(previous.phase + i * .5);
      const oldSwing = smooth((oldT - previous.duty) / (1 - previous.duty));
      offset = before.offset * (1 - swing) / (1 - oldSwing);
    }
    foot.offset = offset;
    foot.z += offset;
    foot.ankle.z += offset;
  }
  const hips = bind.map(b => b.hip.clone().applyQuaternion(bones.pelvis));
  const wave = Math.cos(2 * tau * (phase - p.duty * .5));
  const root = new Vector3(
    ((.012 + .019 * smooth(p.speed / 4)) - .021 * p.run) * Math.cos(tau * (phase - p.duty * .5)),
    .953 - .015 * p.run - .063 * p.slope + ((.006 + .013 * smooth(p.speed / 4)) - (.057 - .018 * p.fast) * p.run) * wave,
    .005 - .035 * p.slope
  );
  // Keep both legs reachable even at the extremes, without stretching bones.
  for (const [i, foot] of feet.entries()) {
    const dx = foot.ankle.x - root.x - hips[i].x;
    const dz = foot.ankle.z - root.z - hips[i].z;
    const ceiling = foot.ankle.y - hips[i].y + Math.sqrt(Math.max(0, .862 ** 2 - dx * dx - dz * dz));
    const excess = root.y - ceiling;
    root.y -= .5 * (excess + Math.sqrt(excess * excess + .0001));
  }
  hips.forEach((hip, i) => solveLeg(bones, i, hip.add(root), feet[i]));
  return { ...p, phase, root, bones, feet };
}

// Advance phase and belt distance together using the mean speed of each step.
// Small substeps keep contact transitions ordered even on a slow display.
export function advance(state, speedKmh, inclinePct, dt) {
  const target = parameters(speedKmh, inclinePct);
  let { pose, distance } = state;
  const count = Math.ceil(dt * 120);
  const h = dt / count;
  const approach = (a, b, limit) => a + Math.max(-limit, Math.min(limit, b - a));
  for (let i = 0; i < count; i++) {
    const next = parameters(approach(pose.speed, target.speed, h * 3),
      approach(pose.grade, target.grade, h * 18));
    const travel = (pose.speed + next.speed) * h / 7.2;
    const phase = pose.phase + (pose.cadence + next.cadence) * h / 240;
    pose = solve(next, phase, pose, travel);
    distance += travel;
  }
  return { pose, distance };
}
