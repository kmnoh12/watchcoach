import {readFile} from 'node:fs/promises';
import {Vector3} from 'three';
import {gait} from './gait.js';
import {player,applyPose,treadmill} from './models.js';
globalThis.fetch = async url => new Response(await readFile(url));
const hero = await player();
const body = hero.scene.getObjectByName('V5_Player').children[0];
const pos = body.geometry.attributes.position;
const sole = [];
for (let i = 0; i < pos.count; i++) {
  if (pos.getY(i) < .15 && pos.getX(i) > 0) sole.push(i);
}
const v = new Vector3();
let min = Infinity, max = -Infinity, slip = 0, error = 0, edge = -Infinity, maxMove = 0;
const samples = 240;
for (const speed of [.3, 2, 4.5, 6.4, 7, 7.5, 8, 8.6, 10, 14, 18, 20]) {
  for (const grade of [0, 7.5, 15, 25, 50]) {
    let prev;
    for (let i = 0; i <= samples; i++) {
      const pose = gait(speed, grade, i / samples);
      applyPose(hero, pose);
      const foot = pose.feet[0];
      const actual = hero.bones.foot_l.getWorldPosition(v);
      error = Math.max(error, actual.distanceTo(foot.ankle));
      let y = Infinity, z = 0, contact;
      const points = new Map();
      for (const index of sole) {
        body.getVertexPosition(index, v);
        points.set(index, v.clone());
        if (v.y < y) { y = v.y; z = v.z; contact = index; }
        edge = Math.max(edge, Math.abs(v.z - .01) - .775);
      }
      min = Math.min(min, y);
      if (foot.planted) {
        max = Math.max(max, y);
        if (prev?.planted) {
          const a = prev.points.get(contact), b = points.get(contact);
          slip = Math.max(slip, Math.abs(b.z - a.z + pose.stride / samples));
        }
      }
      if (prev) maxMove = Math.max(maxMove, Math.abs(pose.root.y - prev.root));
      prev = {points, z, planted: foot.planted, root: pose.root.y};
    }
  }
}
console.log({min,max,slip,error,edge,maxMove});
