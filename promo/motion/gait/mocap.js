// Walking/running taken from two generated side videos: four measured step cycles, blended by speed and grade.
import { Quaternion, Vector3 } from 'three';
import data from './mocap-data.json' with { type: 'json' };
import { gait } from './gait.js';

const tau = Math.PI * 2, wrap = p => p - Math.floor(p), mix = (a, b, t) => a + (b - a) * t;
const smooth = t => { t = Math.max(0, Math.min(1, t)); return t * t * (3 - 2 * t); };
const wave = (c, p) => c[0] + [1, 2, 3].reduce((s, k) => s + c[2 * k - 1] * Math.cos(tau * k * p) + c[2 * k] * Math.sin(tau * k * p), 0);
const base = gait(4, 0, 0); // arms-down upper body; limbs are re-aimed below

export function motion(speed, grade, phase) {
  const slope = Math.atan(grade / 100), run = smooth((speed - 6) / 3);
  const up = Math.min(1, slope / data.walkUp.beta);
  const at = (key, p) => mix(
    mix(wave(data.walk[key], p), wave(data.walkUp[key], p), up),
    mix(wave(data.run[key], p), wave(data.runUp[key], p), up), run);
  const slow = Math.min(1, .35 + speed / 6); // shorter steps when creeping
  const limb = (key, p) => { const mean = at(key, .0) * 0 + mix(
    mix(data.walk[key][0], data.walkUp[key][0], up), mix(data.run[key][0], data.runUp[key][0], up), run);
    return mean + (at(key, p) - mean) * slow; };
  const sides = {};
  for (const [side, offset] of [['r', 0], ['l', .5]]) {
    const p = wrap(phase + offset);
    sides[side] = Object.fromEntries(['thigh', 'shank', 'upper', 'fore'].map(k => [k, limb(k, p)]));
  }
  const hz = mix(.55 + .07 * speed, 1.3 + .022 * speed, run);
  return { bones: base.bones, root: base.root.clone(), slope, sides, torso: at('torso', phase),
    lift: Math.max(0, at('lift', phase)) * run, hz, cadence: hz * 120, stride: speed / 3.6 / hz, duty: mix(.62, .38, run) };
}

export function advance(state, speed, grade, dt) {
  const k = 1 - Math.exp(-6 * dt);
  const s = mix(state.speed ?? speed, speed, k), g = mix(state.grade ?? grade, grade, k);
  const phase = wrap((state.phase ?? 0) + dt * motion(s, g, 0).hz);
  return { speed: s, grade: g, phase, distance: state.distance + s / 3.6 * dt, pose: motion(s, g, phase) };
}

const X = new Vector3(1, 0, 0), a = new Vector3(), b = new Vector3();
function aim(hero, name, child, target) {
  const bone = hero.bones[name];
  bone.getWorldPosition(a); hero.bones[child].getWorldPosition(b);
  hero.scene.worldToLocal(a); hero.scene.worldToLocal(b);
  const now = Math.atan2(b.z - a.z, -(b.y - a.y));
  const turn = new Quaternion().setFromAxisAngle(X, Math.atan2(Math.sin(now - target), Math.cos(now - target)));
  const frame = hero.scene.getWorldQuaternion(new Quaternion()).invert()
    .multiply(bone.parent.getWorldQuaternion(new Quaternion()));
  bone.quaternion.premultiply(frame.clone().invert().multiply(turn).multiply(frame));
  hero.scene.updateMatrixWorld(true);
}

let standing; // ankle height in the bind stance
export function retarget(hero, pose) {
  const low = () => Math.min(...['foot_l', 'foot_r'].map(n => hero.scene.worldToLocal(hero.bones[n].getWorldPosition(a)).y));
  // angles are measured against the real vertical; the character stands in the tilted deck frame
  const local = angle => angle - pose.slope;
  aim(hero, 'spine_01', 'neck_01', local(pose.torso));
  aim(hero, 'neck_01', 'head', local(Math.PI - .25));
  for (const side of ['l', 'r']) {
    const s = pose.sides[side];
    aim(hero, `thigh_${side}`, `calf_${side}`, local(s.thigh));
    aim(hero, `calf_${side}`, `foot_${side}`, local(s.shank));
    aim(hero, `upperarm_${side}`, `lowerarm_${side}`, local(s.upper));
    aim(hero, `lowerarm_${side}`, `hand_${side}`, local(s.fore));
  }
  const floor = low();
  for (const side of ['l', 'r']) {
    // flat on the belt while loaded, toe drops as the lifted shin trails behind
    const height = hero.scene.worldToLocal(hero.bones[`foot_${side}`].getWorldPosition(a)).y - floor;
    const trail = Math.min(0, pose.sides[side].shank - pose.slope);
    aim(hero, `foot_${side}`, `ball_${side}`, 1.15 + trail * .8 * smooth(height / .12));
  }
  standing ??= .085;
  const move = standing + pose.lift * .85 - low();
  const pelvis = hero.bones.pelvis;
  const world = pelvis.getWorldPosition(new Vector3());
  const goal = hero.scene.worldToLocal(world.clone()); goal.y += move;
  pelvis.position.copy(pelvis.parent.worldToLocal(hero.scene.localToWorld(goal)));
  hero.scene.updateMatrixWorld(true);
}
