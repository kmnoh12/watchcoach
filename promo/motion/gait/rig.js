// Aims every limb of the character at measured side-view angles.
import * as THREE from 'three';
import gripped from './body.json' with { type: 'json' };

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
// rotate a bone about its own length
function roll(name, child, amount) {
  const bone = hero.bones[name], axis = at(child).sub(at(name)).normalize();
  const turn = new THREE.Quaternion().setFromAxisAngle(axis, amount);
  const frame = hero.scene.getWorldQuaternion(new THREE.Quaternion()).invert().multiply(bone.parent.getWorldQuaternion(new THREE.Quaternion()));
  bone.quaternion.premultiply(frame.clone().invert().multiply(turn).multiply(frame));
  deck.updateWorldMatrix(true, true);
}
// how far the palm is from facing inward, measured around the forearm
function palmError(side, sign) {
  const axis = at(`hand_${side}`).sub(at(`lowerarm_${side}`)).normalize();
  const along = at(`middle_01_${side}`).sub(at(`hand_${side}`));
  const palm = at(`index_01_${side}`).sub(at(`pinky_01_${side}`)).cross(along);
  if (palm.dot(at(`thumb_01_${side}`).sub(at(`hand_${side}`))) < 0) palm.negate();
  const want = new THREE.Vector3(-sign, 0, 0); // left arm is on +x, right on -x
  palm.addScaledVector(axis, -palm.dot(axis)).normalize();
  want.addScaledVector(axis, -want.dot(axis)).normalize();
  return Math.atan2(axis.dot(new THREE.Vector3().crossVectors(palm, want)), palm.dot(want));
}
// Body: the app viewer's mesh with its hands closed. One continuous skin, so there is no wrist seam.
let body = null;
hero.scene.traverse(mesh => { if (mesh.isSkinnedMesh && mesh.name === 'V5_Body') body = mesh; });
if (body && !body.userData.gripped) {
  const order = body.skeleton.bones.map(b => b.name), joints = [], weights = [];
  gripped.joints.forEach((row, v) => {
    const top = row.map((j, k) => [gripped.weights[v][k], order.indexOf(gripped.bones[j])])
      .filter(([w, j]) => w > 0 && j >= 0).sort((x, y) => y[0] - x[0]).slice(0, 4);
    const sum = top.reduce((t, [w]) => t + w, 0);
    for (let k = 0; k < 4; k++) { weights.push(top[k] ? top[k][0] / sum : 0); joints.push(top[k] ? top[k][1] : 0); }
  });
  const geometry = new THREE.BufferGeometry();
  geometry.setAttribute('position', new THREE.Float32BufferAttribute(gripped.points.flatMap(([x, y, z]) => [x, z, -y]), 3));
  geometry.setAttribute('skinIndex', new THREE.Uint16BufferAttribute(joints, 4));
  geometry.setAttribute('skinWeight', new THREE.Float32BufferAttribute(weights, 4));
  geometry.setIndex(gripped.triangles.flat());
  geometry.computeVertexNormals();
  body.geometry = geometry;
  body.userData.gripped = true;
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
    // turn the forearm so the palm faces the body (thumb up); the upper arm takes half so no single joint wrings
    roll(`upperarm_${side}`, `lowerarm_${side}`, palmError(side, sign) * .5);
    aim(`lowerarm_${side}`, `hand_${side}`, local(v(s.fore)), sign * .04);
    roll(`lowerarm_${side}`, `hand_${side}`, palmError(side, sign));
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
