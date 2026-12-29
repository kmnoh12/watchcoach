// The cardio exercises inside the exercise viewer: the same body, watch, lights, backdrop and camera as
// every other exercise. Poses are computed live because speed and incline are free values.
import * as THREE from "three";
import { GLTFLoader } from './loaders/GLTFLoader.js';
import { rig } from './rig.js';
import { advance } from './walk.js';
import { setupInclineTreadmill, applyTreadmillGeometry } from './treadmill.js';

const V = (x, y, z) => new THREE.Vector3(x, y, z), TAU = Math.PI * 2;
const url = file => new URL(file, import.meta.url).href;
const json = async file => (await fetch(url(file))).json();
const yUp = list => { const out = new Float32Array(list.length); for (let i = 0; i < list.length; i += 3) { out[i] = list[i]; out[i + 1] = list[i + 2]; out[i + 2] = -list[i + 1]; } return out; };
export const CARDIO_MUSCLES = {
  treadmill: { "대퇴사두": 1, "둔근": 0.9, "햄스트링": 0.9, "종아리": 0.9 },
  incline: { "둔근": 1, "햄스트링": 0.9, "종아리": 0.9, "대퇴사두": 0.6 },
  stairs: { "둔근": 1, "대퇴사두": 1, "종아리": 0.6, "햄스트링": 0.5 },
  stairwell: { "둔근": 1, "대퇴사두": 1, "종아리": 0.6, "햄스트링": 0.5 },
  bike: { "대퇴사두": 1, "둔근": 0.6, "햄스트링": 0.5, "종아리": 0.5 },
};

/**
 * `figure` and `bindHeads` are the viewer's own (Z-up). Everything here is built Y-up like the machine models
 * and the whole group is stood up at the end.
 */
export async function createCardio(kind, figure, bindHeads, watch, first, second) {
  const group = new THREE.Group();
  const lang = new URLSearchParams(location.search).get('lang');
  const machines = !lang || lang.startsWith('ko') ? './machines.glb' : './machines_en.glb'; // Korean consoles for Korean only
  const [hands, gym] = await Promise.all([json('./hands.json'), new GLTFLoader().loadAsync(url(machines))]);

  // skeleton from the viewer's bind heads; identity rest rotations
  const bones = {}, heads = {}, order = figure.names;
  for (const [name, [parent, p]] of Object.entries(bindHeads)) {
    heads[name] = V(p[0], p[2], -p[1]);
    bones[name] = new THREE.Bone(); bones[name].name = name;
    bones[name].position.copy(heads[name]).sub(parent ? heads[parent] : V(0, 0, 0));
    if (parent) bones[parent].add(bones[name]);
  }
  const person = new THREE.Group(); person.add(bones.pelvis);
  const geometry = new THREE.BufferGeometry(), count = figure.points.length / 3;
  geometry.setAttribute('position', new THREE.BufferAttribute(yUp(hands), 3));
  geometry.setIndex(new THREE.BufferAttribute(figure.tris.slice(), 1));
  const skinIndex = new Uint16Array(count * 4), skinWeight = new Float32Array(count * 4), per = figure.joints.length / count;
  for (let v = 0; v < count; v++) {
    const top = [];
    for (let k = 0; k < per; k++) if (figure.weights[v * per + k] > 0) top.push([figure.weights[v * per + k], figure.joints[v * per + k]]);
    top.sort((a, b) => b[0] - a[0]).length = Math.min(top.length, 4);
    const sum = top.reduce((t, [w]) => t + w, 0);
    top.forEach(([w, j], k) => { skinIndex[v * 4 + k] = j; skinWeight[v * 4 + k] = w / sum; });
  }
  geometry.setAttribute('skinIndex', new THREE.BufferAttribute(skinIndex, 4));
  geometry.setAttribute('skinWeight', new THREE.BufferAttribute(skinWeight, 4));
  const mesh = new THREE.SkinnedMesh(geometry, new THREE.MeshLambertMaterial({ color: 0x63d6de, flatShading: true }));
  mesh.name = 'V5_Body'; mesh.frustumCulled = false;
  person.add(mesh); person.updateMatrixWorld(true);
  mesh.bind(new THREE.Skeleton(order.map(name => bones[name])));
  for (const part of watch?.parts ?? []) {
    const shape = part.geom.clone().rotateX(-Math.PI / 2).translate(-heads.lowerarm_l.x, -heads.lowerarm_l.y, -heads.lowerarm_l.z);
    const piece = new THREE.Mesh(shape, new THREE.MeshLambertMaterial({ color: new THREE.Color(...part.color), flatShading: true }));
    piece.frustumCulled = false; bones.lowerarm_l.add(piece);
  }

  const hero = { scene: person, bones };
  const bind = Object.fromEntries(Object.entries(bones).map(([n, b]) => [n, b.quaternion.clone()]));
  group.add(person); group.updateMatrixWorld(true);
  const walker = rig(hero, bind, person);
  const home = bones.pelvis.position.clone();
  const ROOT = { treadmill: 'P_treadmill', incline: 'P_treadmill', stairs: 'Rotating stair climber', bike: 'Upright exercise cycle' };
  const equipment = kind === 'stairwell' ? new THREE.Group() : gym.scene.getObjectByProperty('name', THREE.PropertyBinding.sanitizeNodeName(ROOT[kind]));
  equipment.position.set(0, 0, 0); equipment.quaternion.identity(); group.add(equipment);
  equipment.traverse(n => { if (n.isMesh) n.frustumCulled = false; });
  group.updateMatrixWorld(true);
  const parts = (root, prefix) => { const list = []; root.traverse(o => { if (o.name.startsWith(prefix)) list.push(o); }); return list; };

  const at = n => hero.bones[n].getWorldPosition(V());
  function turnBone(name, turn) {
    const bone = hero.bones[name], parent = bone.parent.getWorldQuaternion(new THREE.Quaternion());
    bone.quaternion.premultiply(parent.clone().invert().multiply(turn).multiply(parent));
    hero.scene.updateMatrixWorld(true);
  }
  const aim = (name, child, dir) => turnBone(name, new THREE.Quaternion().setFromUnitVectors(at(child).sub(at(name)).normalize(), dir.clone().normalize()));
  // two bones reaching a target, the middle joint bending toward `pole`
  function reach(a, b, c, target, pole) {
    const A = at(a), l1 = at(b).distanceTo(A), l2 = at(c).distanceTo(at(b));
    const to = target.clone().sub(A), d = Math.min(to.length(), (l1 + l2) * .999), u = to.normalize();
    const side = pole.clone().addScaledVector(u, -pole.dot(u)).normalize();
    const x = (l1 * l1 - l2 * l2 + d * d) / (2 * d), h = Math.sqrt(Math.max(0, l1 * l1 - x * x));
    const mid = A.clone().addScaledVector(u, x).addScaledVector(side, h);
    aim(a, b, mid.sub(A));
    aim(b, c, A.clone().addScaledVector(u, d).sub(at(b)));
  }
  function body(hip, lean, look) {
    for (const [n, q] of Object.entries(bind)) hero.bones[n].quaternion.copy(q);
    hero.bones.pelvis.position.copy(home);
    hero.scene.updateMatrixWorld(true);
    const middle = () => at('thigh_l').add(at('thigh_r')).multiplyScalar(.5);
    const up = at('neck_01').sub(middle());
    turnBone('pelvis', new THREE.Quaternion().setFromAxisAngle(V(1, 0, 0), lean - Math.atan2(up.z, up.y)));
    const goal = at('pelvis').add(hip.clone().sub(middle()));
    hero.bones.pelvis.position.copy(hero.bones.pelvis.parent.worldToLocal(goal));
    hero.scene.updateMatrixWorld(true);
    aim('neck_01', 'head', V(0, Math.cos(look), Math.sin(look)));
  }
  function roll(name, child, amount) {
    turnBone(name, new THREE.Quaternion().setFromAxisAngle(at(child).sub(at(name)).normalize(), amount));
  }
  // Where the closed fist really holds a bar: measured on the mesh, not on the (still open) finger bones.
  const skin = mesh;
  const fists = Object.fromEntries(['l', 'r'].map(s => {
    const hand = hero.bones[`hand_${s}`], wrist = at(`hand_${s}`);
    const axis = at(`index_01_${s}`).sub(at(`pinky_01_${s}`)).normalize(), knuckle = at(`middle_01_${s}`).sub(wrist);
    knuckle.addScaledVector(axis, -knuckle.dot(axis)).normalize();
    const side = axis.clone().cross(knuckle).normalize();
    const mine = new Set(skin.skeleton.bones.map((b, i) => [b.name, i]).filter(([n]) => n.endsWith(`_${s}`) && /^(hand|thumb|index|middle|ring|pinky)/.test(n)).map(([, i]) => i));
    const { skinIndex, skinWeight, position } = skin.geometry.attributes, points = [];
    for (let i = 0; i < position.count; i++) {
      let w = 0; for (let k = 0; k < 4; k++) if (mine.has(skinIndex.getComponent(i, k))) w += skinWeight.getComponent(i, k);
      if (w < .5) continue;
      const p = skin.localToWorld(skin.getVertexPosition(i, V())).sub(wrist);
      points.push([p.dot(knuckle), p.dot(side), p.dot(axis)]);
    }
    const span = [at(`pinky_01_${s}`).sub(wrist).dot(axis), at(`index_01_${s}`).sub(wrist).dot(axis)];
    const slice = points.filter(p => p[2] > span[0] - .005 && p[2] < span[1] + .005);
    // the hole is the biggest empty circle that has hand surface all around it
    let best = [0, 0, 0];
    for (let x = .02; x <= .13; x += .002) for (let y = -.07; y <= .07; y += .002) {
      let near = 1, around = new Set();
      for (const p of slice) { const d = Math.hypot(p[0] - x, p[1] - y); near = Math.min(near, d); if (d < .045) around.add(Math.floor((Math.atan2(p[1] - y, p[0] - x) + Math.PI) / (Math.PI / 4))); }
      if (around.size >= 7 && near > best[2]) best = [x, y, near];
    }
    const centre = knuckle.clone().multiplyScalar(best[0]).addScaledVector(side, best[1]).addScaledVector(axis, (span[0] + span[1]) / 2);
    const inverse = hand.getWorldQuaternion(new THREE.Quaternion()).invert();
    return [s, { radius: best[2], centre: centre.applyQuaternion(inverse), axis: axis.applyQuaternion(inverse), knuckle: knuckle.applyQuaternion(inverse) }];
  }));
  const frameOf = (axis, knuckle) => new THREE.Quaternion().setFromRotationMatrix(new THREE.Matrix4().makeBasis(axis, knuckle, axis.clone().cross(knuckle)));
  const holeAt = s => at(`hand_${s}`).add(fists[s].centre.clone().applyQuaternion(hero.bones[`hand_${s}`].getWorldQuaternion(new THREE.Quaternion())));
  // wrap the fist round a bar: `centre` on the bar, `along` its direction (thumb end)
  function hold(s, centre, along, pole) {
    const f = fists[s], bar = along.clone().normalize(), hand = hero.bones[`hand_${s}`];
    let forward = centre.clone().sub(at(`upperarm_${s}`)), want;
    for (let i = 0; i < 4; i++) {
      for (const n of [`upperarm_${s}`, `lowerarm_${s}`, `hand_${s}`]) hero.bones[n].quaternion.copy(bind[n]);
      hero.scene.updateMatrixWorld(true);
      const knuckle = forward.clone().addScaledVector(bar, -forward.dot(bar)).normalize();
      want = frameOf(bar, knuckle).multiply(frameOf(f.axis, f.knuckle).invert());
      const wrist = centre.clone().sub(f.centre.clone().applyQuaternion(want));
      reach(`upperarm_${s}`, `lowerarm_${s}`, `hand_${s}`, wrist, pole);
      forward = at(`hand_${s}`).sub(at(`lowerarm_${s}`));
    }
    // the forearm takes most of the turn so the wrist does not wring
    const axis = at(`hand_${s}`).sub(at(`lowerarm_${s}`)).normalize();
    const delta = want.clone().multiply(hand.getWorldQuaternion(new THREE.Quaternion()).invert());
    const twist = 2 * Math.atan2(V(delta.x, delta.y, delta.z).dot(axis), delta.w);
    roll(`lowerarm_${s}`, `hand_${s}`, Math.atan2(Math.sin(twist), Math.cos(twist)) * .85);
    turnBone(`hand_${s}`, want.multiply(hand.getWorldQuaternion(new THREE.Quaternion()).invert()));
  }
  // free arm, `t` from -1 (back) to 1 (forward), palm toward the body
  function swing(s, sign, t) {
    const dir = a => V(sign * .13, -Math.cos(a), Math.sin(a)), fore = .75 + .5 * t;
    aim(`upperarm_${s}`, `lowerarm_${s}`, dir(.05 + .42 * t));
    const turn = () => {
      const axis = at(`hand_${s}`).sub(at(`lowerarm_${s}`)).normalize();
      const palm = at(`index_01_${s}`).sub(at(`pinky_01_${s}`)).cross(at(`middle_01_${s}`).sub(at(`hand_${s}`)));
      if (palm.dot(at(`thumb_01_${s}`).sub(at(`hand_${s}`))) < 0) palm.negate();
      const want = V(-sign, 0, 0);
      palm.addScaledVector(axis, -palm.dot(axis)).normalize(); want.addScaledVector(axis, -want.dot(axis)).normalize();
      return Math.atan2(axis.dot(palm.clone().cross(want)), palm.dot(want));
    };
    aim(`lowerarm_${s}`, `hand_${s}`, dir(fore));
    roll(`upperarm_${s}`, `lowerarm_${s}`, turn() * .5);
    aim(`lowerarm_${s}`, `hand_${s}`, dir(fore));
    roll(`lowerarm_${s}`, `hand_${s}`, turn());
  }
  // foot whose ball rests on `sole`, toes pitched down by `pitch`
  function step(s, sole, pitch) {
    const length = at(`ball_${s}`).distanceTo(at(`foot_${s}`));
    const dir = V(0, -Math.sin(pitch + .45), Math.cos(pitch + .45));
    const ankle = sole.clone().add(V(0, .028, 0)).addScaledVector(dir, -length);
    reach(`thigh_${s}`, `calf_${s}`, `foot_${s}`, ankle, V(0, 0, 1));
    aim(`foot_${s}`, `ball_${s}`, dir);
  }

  function bikeScene() {
    const bike = equipment, crank = parts(bike, 'Crank_axle')[0], pedals = parts(bike, 'Pedal_bearing');
    // --- bike
    const bars = (() => {
      bike.updateMatrixWorld(true);
      const tube = [];
      for (const part of parts(bike, 'Multi_position_cycle_grip')) part.traverse(n => {
        if (!n.isMesh) return;
        const p = n.geometry.attributes.position;
        for (let i = 0; i < p.count; i++) tube.push(V().fromBufferAttribute(p, i).applyMatrix4(n.matrixWorld));
      });
      const slice = (sign, y) => { const list = tube.filter(v => v.x * sign > .18 && v.z < .52 && Math.abs(v.y - y) < .012); return list.reduce((t, v) => t.add(v), V()).divideScalar(list.length); };
      return Object.fromEntries([['l', 1], ['r', -1]].map(([s, sign]) => [s, { centre: slice(sign, 1.255), along: slice(sign, 1.29).sub(slice(sign, 1.22)).normalize() }]));
    })();
    function cycle(turns) {
      const angle = turns * TAU;
      crank.rotation.x = angle; for (const p of pedals) p.rotation.x = -angle;
      bike.updateMatrixWorld(true);
      const sway = Math.sin(angle);
      body(V(0, 1.035, -.305), .56 + .012 * Math.cos(angle * 2), .2);
      for (const [s, sign] of [['l', 1], ['r', -1]]) {
        const pedal = pedals.map(p => p.getWorldPosition(V())).find(p => p.x * sign > 0);
        step(s, pedal.clone().add(V(-sign * .03, .016, 0)), .06 + .2 * Math.cos(Math.atan2(pedal.z + .23, pedal.y - .34) - 2.4));
      }
      for (const [s, sign] of [['l', 1], ['r', -1]]) hold(s, bars[s].centre, bars[s].along, V(sign * .45, -1, -.2));
    }
    return cycle;
  }
  // Real stairs without an end: a flight up, a landing, a flight down, a landing. The person stays in the middle of the
  // picture and the stairs pass by; `second` = 1 goes up only (the list picture, which loops after two steps).
  function stairwellScene() {
    const rise = .18, run = .28, FLIGHT = 8, LANDING = 2, PERIOD = 2 * (FLIGHT + LANDING), STANCE = .6;
    const height = n => {
      if (second === 1) return n;
      const m = ((n % PERIOD) + PERIOD) % PERIOD;
      return m <= FLIGHT ? m : m <= FLIGHT + LANDING ? FLIGHT : Math.max(0, 2 * FLIGHT + LANDING - m);
    };
    const between = x => { const n = Math.floor(x); return height(n) + (height(n + 1) - height(n)) * (x - n); };
    // the line the body follows: the steps averaged over a stride, so flights and landings run into each other
    const line = x => { let sum = 0; for (let k = -4; k <= 4; k++) sum += between(x + k * .4); return sum / 9; };
    const stone = new THREE.MeshLambertMaterial({ color: 0x8d9298, flatShading: true });
    const edge = new THREE.MeshLambertMaterial({ color: 0xc3c8cd, flatShading: true });
    const steps = Array.from({ length: 26 }, () => {
      const step = new THREE.Group(), block = new THREE.Mesh(new THREE.BoxGeometry(1.1, rise * 2, run * 1.01), stone);
      const nose = new THREE.Mesh(new THREE.BoxGeometry(1.1, .022, .035), edge);
      block.position.y = -rise; block.frustumCulled = nose.frustumCulled = false;
      step.add(block, nose); equipment.add(step);
      return { step, nose };
    });
    const leg = at('thigh_l').distanceTo(at('calf_l')) + at('calf_l').distanceTo(at('foot_l'));
    const smooth = t => t * t * (3 - 2 * t), mix = (a, b, t) => a + (b - a) * t;
    // `x` counts steps; `still` is 1 for a person standing. `ground` and `slope` are the line the body follows.
    function pose(x, height, ground, slope, still = 0, soft = .02) {
      const cycles = (x - 2) / 2, up = Math.max(0, slope), down = Math.max(0, -slope), moving = 1 - still;
      const spot = (n, h = height(n)) => V(0, (h - ground) * rise, (n - x) * run);
      const feet = {};
      for (const [s, offset, first] of [['l', 0, 3], ['r', .5, 2]]) {
        const v = cycles + offset, u = v - Math.floor(v), n = first + 2 * Math.floor(v);
        let sole = spot(n), pitch = 0;
        // going down the front of the foot meets the step first and the heel follows
        if (u < STANCE) pitch = (down * .4 * Math.max(0, 1 - u / .12) + .25 * smooth(Math.max(0, (u - .45) / (STANCE - .45)))) * moving;
        else {
          const t = (u - STANCE) / (1 - STANCE);
          sole = sole.lerp(spot(n + 2), smooth(t));
          const over = Math.max(0, height(n + 1) - Math.max(height(n), height(n + 2))) * rise; // a lone higher step between
          sole.y += (.17 - .03 * down + over) * Math.sin(Math.PI * t);
          pitch = mix(.25, down * .4, t) + .2 * Math.sin(Math.PI * t);
        }
        const t = Math.max(0, (u - STANCE) / (1 - STANCE));
        // what the hip has to reach: the step being left, then the one coming
        const held = u < STANCE ? { sole, pitch } : t < .5 ? { sole: spot(n), pitch: .25 } : { sole: spot(n + 2), pitch: down * .4 };
        feet[s] = { sole, pitch, held, slack: Math.min(t, 1 - t) ** 2 * 1.4 };
      }
      const wave = Math.cos(cycles * TAU * 2) * moving, shift = Math.sin(cycles * TAU) * moving;
      const forward = .085 * down;
      const limits = [.93 - .05 * down + .014 * wave];
      // never higher than a leg on a step reaches; the hip starts down before the next foot lands
      for (const s of ['l', 'r']) {
        const { sole, pitch } = feet[s].held, ankle = sole.y + .028 + .13 * Math.sin(pitch + .45), back = sole.z - .11 - forward;
        limits.push(ankle + Math.sqrt(Math.max(.1, (leg * .985) ** 2 - back * back)) + feet[s].slack);
      }
      const hip = -soft * Math.log(limits.reduce((sum, limit) => sum + Math.exp(-limit / soft), 0)); // the lowest, without a corner
      body(V(.02 * shift, hip, forward), .06 + (.2 * up - .02 * down) * (1 - .6 * still), .06 - .3 * down * moving);
      for (const [s, sign] of [['l', 1], ['r', -1]]) step(s, feet[s].sole.clone().add(V(sign * .11, 0, 0)), feet[s].pitch);
      for (const [s, sign] of [['l', 1], ['r', -1]]) swing(s, sign, mix(-Math.cos(cycles * TAU) * sign * (1 - .35 * down), -.25, still));
      return spot;
    }
    const endless = cycles => {
      const x = cycles * 2 + 2, ground = line(x), slope = line(x + .5) - line(x - .5);
      const spot = pose(x, height, ground, slope);
      steps.forEach(({ step, nose }, i) => {
        const n = Math.floor(x) - 11 + i, before = height(n - 1) < height(n), after = height(n + 1) < height(n);
        step.visible = true; step.scale.setScalar(1); step.position.copy(spot(n));
        nose.visible = before || after; nose.position.set(0, -.009, (before ? -1 : 1) * (run / 2 - .015));
      });
    };

    // --- live: the way ahead is not known, so there is no step there. Each one comes up under the foot that takes it.
    // Foot n lands at x = n - 1; standing is REST later, with both feet down.
    const REST = .1, FASTEST = 2.8, FAR = 20;
    let walk = null;
    const heightAt = n => walk.heights[Math.min(Math.max(n - walk.first, 0), walk.heights.length - 1)];
    const told = () => walk.first + walk.heights.length - 1; // the last step known
    function follow(x) { // a straight line through the steps around x, none of them still to come
      const between = at => { const n = Math.floor(at); return mix(heightAt(n), heightAt(n + 1), at - n); };
      const spread = [-1.5, -1.2, -.9, -.6, -.3, 0, .3, .6, .9], w = spread.map(d => 1 - Math.abs(d + .3) / 1.8);
      let W = 0, D = 0, H = 0, DD = 0, DH = 0;
      spread.forEach((d, i) => { const h = between(x + d); W += w[i]; D += w[i] * d; H += w[i] * h; DD += w[i] * d * d; DH += w[i] * d * h; });
      const slope = (W * DH - D * H) / (W * DD - D * D);
      return [(H - slope * D) / W, Math.max(-1, Math.min(1, slope))];
    }
    function live(total, tail, restart) {
      if (total === null) { walk = null; return; }
      const known = walk && !restart && total >= told() ? total - told() : Infinity;
      if (known > tail.length || (walk && told() - walk.x > FAR)) { // the first look, or too far gone to walk after
        const heights = [0];
        for (const way of tail) heights.push(heights.at(-1) + (way === 'u' ? 1 : way === 'd' ? -1 : 0));
        walk = { heights, first: total - tail.length, x: total - 1 + REST, pace: 1.7, speed: 0, still: 1, quiet: 0 };
        [walk.ground, walk.slope] = follow(walk.x);
        return;
      }
      if (!known) return;
      for (const way of tail.slice(-known)) walk.heights.push(walk.heights.at(-1) + (way === 'u' ? 1 : way === 'd' ? -1 : 0));
      if (walk.quiet > .2 && walk.quiet < 3) walk.pace = mix(walk.pace, Math.min(2.6, Math.max(1.1, known / walk.quiet)), .3);
      walk.quiet = 0;
      const drop = walk.heights.length - 80;
      if (drop > 0) { walk.heights.splice(0, drop); walk.first += drop; }
    }
    function liveFrame(dt) {
      walk.quiet += dt;
      const goal = told() - 1 + REST, left = goal - walk.x;
      if (left > 1e-6) {
        // about two steps stay in hand, so he walks on evenly although the steps come in lumps
        const want = Math.min(FASTEST, walk.pace * (1 + Math.max(-.35, (left - 2) * .22)));
        walk.speed += (want - walk.speed) * Math.min(1, dt * 5);
        walk.x = Math.min(goal, walk.x + walk.speed * dt);
      } else walk.speed = 0;
      walk.still = walk.x < goal ? Math.max(0, walk.still - dt * 4) : Math.min(1, walk.still + dt * 3);
      const [ground, slope] = follow(walk.x);
      const spot = pose(walk.x, heightAt, ground, slope, smooth(walk.still), .045); // his speed changes: a softer hip
      const start = Math.max(walk.first, -1); // he starts on level ground
      steps.forEach(({ step, nose }, i) => {
        const n = Math.floor(walk.x) + 2 - i, out = Math.min(1, Math.max(0, (walk.x - (n - 1)) / .3 + 1));
        step.visible = n <= told() && n >= start - 2 && out > 0;
        if (!step.visible) return;
        const come = smooth(out), next = n < told() && walk.x > n - .3;
        const before = heightAt(n - 1) < heightAt(n), after = next && heightAt(n + 1) < heightAt(n);
        step.position.copy(spot(n)); step.position.y -= (1 - come) * .12; step.scale.set(mix(.55, 1, come), 1, mix(.55, 1, come));
        nose.visible = before || after; nose.position.set(0, -.009, (before ? -1 : 1) * (run / 2 - .015));
      });
    }
    return Object.assign(cycles => endless(cycles), { live, frame: dt => { if (!walk) return false; liveFrame(dt); return true; }, state: () => walk });
  }
  function stairScene() {
    // --- stair climber: seven treads on a closed chain (same path as the reel machine)
    const track = [[.52, .267], [.245, .463], [-.03, .659], [-.305, .855], [-.57, 1.045], [-.53, .76], [.29, .18]];
    const place = p => { p = ((p % 7) + 7) % 7; const i = Math.floor(p), f = p - i, a = track[i], b = track[(i + 1) % 7];
      return V(0, a[1] + (b[1] - a[1]) * f, -(a[0] + (b[0] - a[0]) * f)); };
    const stairs = equipment, treads = parts(stairs, 'Step_carrier');
    // see-through side covers so the feet on the steps stay visible
    for (const part of [...parts(stairs, 'Stair_drive_fairing'), ...parts(stairs, 'Swept_silver_insert')])
      part.traverse(n => { if (n.isMesh) { n.material = n.material.clone(); Object.assign(n.material, { transparent: true, opacity: .22, depthWrite: false }); } });
    const smooth = t => t * t * (3 - 2 * t), STANCE = .6, LAND = 2.75;
    function climb(cycles) {
      const moved = cycles * 2 + .25; // two treads pass per left+right step
      treads.forEach((t, i) => { t.position.copy(place(i - moved)); const p = (((i - moved) % 7) + 7) % 7; t.visible = p < 4.3 || p > 6.7; }); // hide the return run
      stairs.updateMatrixWorld(true);
      const feet = {};
      for (const [s, offset] of [['l', 0], ['r', .5]]) {
        const u = (((cycles + offset) % 1) + 1) % 1, top = place(LAND), off = place(LAND - 2 * STANCE);
        let p, pitch = 0;
        if (u < STANCE) p = place(LAND - 2 * u);
        else { const t = (u - STANCE) / (1 - STANCE); p = off.clone().lerp(top, smooth(t)); p.y += .15 * Math.sin(Math.PI * t); pitch = .35 * Math.sin(Math.PI * t); }
        feet[s] = { p: p.add(V(0, .03, 0)), pitch };
      }
      const wave = Math.cos(cycles * TAU * 2), shift = Math.sin(cycles * TAU);
      body(V(.02 * shift, 1.54 + .016 * wave, -.04), .26, .08);
      for (const [s, sign] of [['l', 1], ['r', -1]]) step(s, feet[s].p.clone().add(V(sign * .11, 0, 0)), feet[s].pitch);
      // hands off the rails: the arms swing against the legs
      for (const [s, sign] of [['l', 1], ['r', -1]]) swing(s, sign, -Math.cos(cycles * TAU) * sign);
    }
    return climb;
  }
  function treadmillScene() {
    const tm = setupInclineTreadmill(equipment, new Set());
    const belt = equipment.getObjectByProperty('name', 'Running_belt'), points = belt.geometry.attributes.position, uv = belt.geometry.attributes.uv;
    for (let i = 0; i < points.count; i++) uv.setXY(i, points.getX(i) * 1.6 + .5, points.getZ(i) * .65);
    tm.deckPivot.add(hero.scene);
    hero.scene.position.set(0, .1705 - .055, .94 - .14);
    return (pose, distance) => {
      tm.currentInclineDeg = THREE.MathUtils.radToDeg(pose.slope);
      applyTreadmillGeometry(tm);
      tm.beltTex.offset.y = (distance * .65) % 1;
      group.updateMatrixWorld(true);
      walker.pose({ ...pose.sides, torso: pose.torso, lift: pose.lift, slope: pose.slope });
    };
  }

  const treadmill = kind === 'treadmill' || kind === 'incline';
  const run = treadmill ? treadmillScene() : kind === 'bike' ? bikeScene() : kind === 'stairwell' ? stairwellScene() : stairScene();
  const rate = () => kind === 'bike' ? (60 + first * 2) / 60 : (20 + first * 7) / 120; // turns or step pairs per second
  let phase = 0, state = { speed: first, grade: second, phase: 0, distance: 0 };
  function update(dt) {
    group.rotation.x = 0; group.updateMatrixWorld(true); // the solvers work Y-up
    if (treadmill) { state = advance(state, first, second, dt); run(state.pose, state.distance); }
    else if (!run.frame?.(dt)) { phase += dt * rate(); run(phase); }
    group.rotation.x = Math.PI / 2; group.updateMatrixWorld(true);
  }
  update(0);
  // corners to frame: the machine and a standing person on it, wherever the incline puts them
  const corners = () => {
    // endless stairs would push the person into the distance: frame the person alone, with a few steps around
    const box = kind === 'stairwell' ? new THREE.Box3() : new THREE.Box3().setFromObject(equipment), top = new THREE.Box3();
    for (const n of ['head', 'foot_l', 'foot_r', 'hand_l', 'hand_r']) top.expandByPoint(bones[n].getWorldPosition(V(0, 0, 0)));
    box.union(top.expandByScalar(kind === 'stairwell' ? .3 : .16));
    return [0, 1, 2, 3, 4, 5, 6, 7].map(i => V(i & 1 ? box.max.x : box.min.x, i & 2 ? box.max.y : box.min.y, i & 4 ? box.max.z : box.min.z));
  };
  const human = { base: { tris: figure.tris, points: figure.points } };
  return {
    group, update, corners, model: { name: `cardio_${kind}`, group, humanMesh: mesh, human },
    // view direction in the viewer's Z-up world: the person faces -y
    direction: treadmill ? [-1, -0.45, 0.22] : kind === 'stairwell' ? [0.95, 0.3, 0.32] : [0.95, -0.6, 0.3],
    set(a, b) { first = a; second = b; },
    live(total, tail, restart) { run.live?.(total, tail, restart); },
  };
}
