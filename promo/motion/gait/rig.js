// Aims every limb of the character at measured side-view angles.
import * as THREE from 'three';
import hands from './hands.json' with { type: 'json' };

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
// Hands: the app viewer's gripping hand (the one that holds dumbbell handles) replaces this model's open hand.
for (const [n, q] of Object.entries(bind)) hero.bones[n].quaternion.copy(q);
hero.scene.updateMatrixWorld(true);
let skin = null;
hero.scene.traverse(mesh => {
  if (!mesh.isSkinnedMesh) return;
  const names = mesh.skeleton.bones.map(b => b.name), geo = mesh.geometry;
  const j = geo.attributes.skinIndex, w = geo.attributes.skinWeight;
  const handy = v => [0, 1, 2, 3].reduce((sum, k) =>
    sum + (/^(hand|index|middle|ring|pinky|thumb)_/.test(names[j.getComponent(v, k)]) ? w.getComponent(v, k) : 0), 0) > .6;
  const index = geo.index ? Array.from(geo.index.array) : Array.from({ length: geo.attributes.position.count }, (_, i) => i);
  const keep = [];
  for (let t = 0; t < index.length; t += 3) {
    const tri = index.slice(t, t + 3);
    if (tri.filter(handy).length < 3) keep.push(...tri); else skin = mesh.material;
  }
  if (keep.length !== index.length) geo.setIndex(keep);
});
for (const side of ['l', 'r']) {
  const hand = hero.bones[`hand_${side}`];
  const local = n => hand.worldToLocal(hero.bones[`${n}_${side}`].getWorldPosition(new THREE.Vector3()));
  const middle = local('middle_01'), along = middle.clone().normalize();
  const across = local('index_01').sub(local('pinky_01')); across.addScaledVector(along, -across.dot(along)).normalize();
  const palm = new THREE.Vector3().crossVectors(across, along).normalize();
  if (palm.dot(local('thumb_01')) < 0) palm.negate();
  const source = hands[side], scale = middle.length() / source.knuckle;
  const points = source.points.map(([x, y, z]) => across.clone().multiplyScalar(x).addScaledVector(along, y).addScaledVector(palm, z).multiplyScalar(scale));
  const geometry = new THREE.BufferGeometry().setFromPoints(source.faces.flatMap(f => f.map(i => points[i])));
  geometry.computeVertexNormals();
  const mesh = new THREE.Mesh(geometry, skin);
  mesh.castShadow = mesh.receiveShadow = true;
  hand.add(mesh);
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
  deck.updateWorldMatrix(true, true);
}
return { pose, at };
}
