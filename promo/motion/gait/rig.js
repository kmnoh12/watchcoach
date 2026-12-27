// Aims every limb of the character at measured side-view angles.
import * as THREE from 'three';

export function rig(hero, bind, deck) {
const X = new THREE.Vector3(1, 0, 0), at = name => hero.scene.worldToLocal(hero.bones[name].getWorldPosition(new THREE.Vector3()));
// point the bone so its side view matches the angle exactly; `out` keeps it slightly away from the body
function aim(name, child, angle, out) {
  const bone = hero.bones[name];
  const now = at(child).sub(at(name)).normalize();
  const want = new THREE.Vector3(out, -Math.cos(angle), Math.sin(angle)).normalize();
  const turn = new THREE.Quaternion().setFromUnitVectors(now, want);
  const frame = hero.scene.getWorldQuaternion(new THREE.Quaternion()).invert().multiply(bone.parent.getWorldQuaternion(new THREE.Quaternion()));
  bone.quaternion.premultiply(frame.clone().invert().multiply(turn).multiply(frame));
  deck.updateWorldMatrix(true, true);
}
// Fist: bend every finger joint about the local axis that brings the fingertips to the palm side.
const grip = {};
const fingers = ['index', 'middle', 'ring', 'pinky'];
for (const side of ['l', 'r']) {
  for (const [n, q] of Object.entries(bind)) hero.bones[n].quaternion.copy(q);
  const chains = fingers.map(f => [1, 2, 3].map(i => `${f}_0${i}_${side}`).filter(n => hero.bones[n])).filter(c => c.length);
  const bends = [80, 95, 70].map(d => d * Math.PI / 180);
  const bent = (axis, chain) => chain.map((n, i) => bind[n].clone().multiply(new THREE.Quaternion().setFromAxisAngle(axis, bends[i])));
  const gap = axis => {
    for (const chain of chains) bent(axis, chain).forEach((q, i) => hero.bones[chain[i]].quaternion.copy(q));
    hero.scene.updateMatrixWorld(true);
    return at(chains[0].at(-1)).distanceTo(at(`thumb_02_${side}`));
  };
  const axes = [[1, 0, 0], [-1, 0, 0], [0, 0, 1], [0, 0, -1]].map(v => new THREE.Vector3(...v));
  const best = axes.map(axis => [gap(axis), axis]).sort((x, y) => x[0] - y[0])[0][1];
  for (const chain of chains) bent(best, chain).forEach((q, i) => { grip[chain[i]] = q; });
  // the thumb folds over the curled index finger
  for (const [n, q] of Object.entries(grip)) hero.bones[n].quaternion.copy(q);
  const thumb = [`thumb_02_${side}`, `thumb_03_${side}`];
  const fold = axis => thumb.map(n => bind[n].clone().multiply(new THREE.Quaternion().setFromAxisAngle(axis, .7)));
  const reach = axis => {
    fold(axis).forEach((q, i) => hero.bones[thumb[i]].quaternion.copy(q));
    hero.scene.updateMatrixWorld(true);
    return at(thumb[1]).distanceTo(at(chains[0][1]));
  };
  const over = axes.map(axis => [reach(axis), axis]).sort((x, y) => x[0] - y[0])[0][1];
  fold(over).forEach((q, i) => { grip[thumb[i]] = q; });
}
let home;
// sample: { r, l: { thigh, shank, upper, fore }, torso, lift, slope } in radians
function pose(d) {
  const v = x => x;
  for (const [n, q] of Object.entries(bind)) hero.bones[n].quaternion.copy(q);
  home ??= hero.bones.pelvis.position.clone();
  hero.bones.pelvis.position.copy(home);
  deck.updateWorldMatrix(true, true);
  const local = a => a - d.slope;
  const lean = local(v(d.torso));
  aim('spine_01', 'spine_02', lean, 0); aim('spine_02', 'spine_03', lean, 0); aim('spine_03', 'neck_01', lean, 0);
  aim('neck_01', 'head', Math.PI - .2 - d.slope, 0);
  for (const [side, sign] of [['l', 1], ['r', -1]]) {
    const s = d[side];
    aim(`thigh_${side}`, `calf_${side}`, local(v(s.thigh)), 0);
    aim(`calf_${side}`, `foot_${side}`, local(v(s.shank)), 0);
    aim(`upperarm_${side}`, `lowerarm_${side}`, local(v(s.upper)), sign * .14);
    aim(`lowerarm_${side}`, `hand_${side}`, local(v(s.fore)), sign * .04);
    const middle = [`middle_01_${side}`, `middle_metacarpal_${side}`].find(n => hero.bones[n]);
    if (middle) aim(`hand_${side}`, middle, local(v(s.fore)), 0);
  }
  const floor = Math.min(at('foot_l').y, at('foot_r').y);
  for (const side of ['l', 'r']) {
    const height = at(`foot_${side}`).y - floor, trail = Math.min(0, local(v(d[side].shank)));
    aim(`foot_${side}`, `ball_${side}`, 1.15 + trail * .8 * Math.min(1, height / .12), 0);
  }
  const move = .085 + v(d.lift) * .85 - Math.min(at('foot_l').y, at('foot_r').y);
  const pelvis = hero.bones.pelvis, goal = at('pelvis'); goal.y += move;
  pelvis.position.copy(pelvis.parent.worldToLocal(hero.scene.localToWorld(goal)));
  for (const [n, q] of Object.entries(grip)) hero.bones[n].quaternion.copy(q);
  deck.updateWorldMatrix(true, true);
}
return { pose, at };
}
