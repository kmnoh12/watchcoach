// Upright cycle and stair climber: the machine moves, feet and hands are solved onto its parts.
import * as THREE from 'three';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { player, rest } from './models.js';
import { rig } from './rig.js';

const V = (x, y, z) => new THREE.Vector3(x, y, z), TAU = Math.PI * 2;
const loader = new GLTFLoader(), assets = new URL('../../sim/public/assets/', import.meta.url);

async function machine(name) {
  const raw = await (await fetch(new URL('gym_world.glb', assets))).arrayBuffer();
  const length = new DataView(raw).getUint32(12, true);
  const gltf = JSON.parse(new TextDecoder().decode(new Uint8Array(raw, 20, length)));
  gltf.scenes = [{ nodes: [gltf.nodes.findIndex(n => n.name === name)] }];
  gltf.scene = 0; gltf.animations = [];
  const url = URL.createObjectURL(new Blob([new Uint8Array(raw, 28 + length)]));
  gltf.buffers[0].uri = url;
  const { scene } = await loader.parseAsync(gltf, '');
  URL.revokeObjectURL(url);
  const root = scene.children[0];
  root.position.set(0, 0, 0); root.quaternion.identity();
  return root;
}
const parts = (root, prefix) => { const list = []; root.traverse(o => { if (o.name.startsWith(prefix)) list.push(o); }); return list; };

const canvas = document.querySelector('canvas');
const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, preserveDrawingBuffer: true });
renderer.setPixelRatio(devicePixelRatio);
const scene = new THREE.Scene(); scene.background = new THREE.Color('#e4edee');
scene.add(new THREE.HemisphereLight('#ffffff', '#56666b', 2.2));
const sun = new THREE.DirectionalLight('#ffffff', 1.6); sun.position.set(3, 4, 2); scene.add(sun);
const floor = new THREE.Mesh(new THREE.PlaneGeometry(20, 20), new THREE.MeshStandardMaterial({ color: '#cfdcde' }));
floor.rotation.x = -Math.PI / 2; scene.add(floor);
const camera = new THREE.OrthographicCamera();

const hero = await player(), bind = rest(hero);
scene.add(hero.scene); hero.scene.updateMatrixWorld(true);
rig(hero, bind, hero.scene); // swaps in the body with closed hands
hero.scene.traverse(n => { if (n.isSkinnedMesh && !n.material.name) n.material = new THREE.MeshStandardMaterial({ color: 0x4bc1cb, roughness: .8, flatShading: true }); });
const home = hero.bones.pelvis.position.clone();
const [bike, stairs] = await Promise.all([machine('Upright exercise cycle'), machine('Rotating stair climber')]);
scene.add(bike, stairs);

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
let skin; hero.scene.traverse(n => { if (n.isSkinnedMesh && n.name === 'V5_Body') skin = n; });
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
const crank = parts(bike, 'Crank_axle')[0], pedals = parts(bike, 'Pedal_bearing');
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
// --- stair climber: seven treads on a closed chain (same path as the reel machine)
const track = [[.52, .267], [.245, .463], [-.03, .659], [-.305, .855], [-.57, 1.045], [-.53, .76], [.29, .18]];
const place = p => { p = ((p % 7) + 7) % 7; const i = Math.floor(p), f = p - i, a = track[i], b = track[(i + 1) % 7];
  return V(0, a[1] + (b[1] - a[1]) * f, -(a[0] + (b[0] - a[0]) * f)); };
const treads = parts(stairs, 'Step_carrier');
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

const modes = { cycle: { machine: bike, run: cycle, min: 40, max: 120, start: 70, unit: 'rpm', per: 60, center: V(0, .92, .04), size: 2.05 },
  stairs: { machine: stairs, run: climb, min: 20, max: 140, start: 55, unit: '계단/분', per: 120, center: V(0, 1.25, 0), size: 2.75 } };
const query = new URLSearchParams(location.search), $ = id => document.getElementById(id);
let mode, pace, view = query.get('view') ?? 'side', playing = true, phase = 0, last = performance.now();
function frame() {
  const w = canvas.clientWidth, h = canvas.clientHeight; renderer.setSize(w, h, false);
  const m = modes[mode], half = m.size / 2, dir = view === 'side' ? V(1, .03, 0) : view === 'front' ? V(0, .15, 1) : V(.8, .35, .6);
  camera.left = -half * w / h; camera.right = half * w / h; camera.top = half; camera.bottom = -half; camera.updateProjectionMatrix();
  camera.position.copy(dir.normalize().multiplyScalar(6).add(m.center)); camera.lookAt(m.center);
  renderer.render(scene, camera);
}
function choose(name) {
  mode = name; const m = modes[name];
  bike.visible = m.machine === bike; stairs.visible = m.machine === stairs;
  Object.assign($('pace'), { min: m.min, max: m.max }); $('pace').value = pace = m.start; $('unit').textContent = m.unit; $('value').textContent = pace;
  for (const b of document.querySelectorAll('[data-mode]')) b.classList.toggle('on', b.dataset.mode === name);
}
for (const b of document.querySelectorAll('[data-mode]')) b.onclick = () => choose(b.dataset.mode);
for (const b of document.querySelectorAll('[data-view]')) b.onclick = () => view = b.dataset.view;
$('pause').onclick = () => playing = !playing;
$('pace').oninput = e => { pace = +e.target.value; $('value').textContent = pace; };
choose(query.get('m') ?? 'cycle');
renderer.setAnimationLoop(now => { if (playing) phase += Math.min(.05, (now - last) / 1000) * pace / modes[mode].per; last = now; modes[mode].run(phase); frame(); });

// review helpers: a sheet of phases, and how far feet/hands miss their targets
window.sheet = (name, views = ['side', 'quarter']) => {
  playing = false; renderer.setAnimationLoop(null); choose(name);
  const out = document.createElement('canvas'); out.width = 1600; out.height = 500 * views.length;
  const g = out.getContext('2d');
  views.forEach((v, row) => { view = v; for (let i = 0; i < 4; i++) { modes[mode].run(i / 4 + .01); frame(); const c = canvas.width * .5; g.drawImage(canvas, (canvas.width - c) / 2, 0, c, canvas.height, i * 400, row * 500, 400, 500); } });
  out.style.cssText = 'position:fixed;left:0;top:0;width:100vw;z-index:9;background:#fff';
  document.body.appendChild(out);
};
window.debug = { hero, at, holeAt, fists, bars, cycle, climb, pedals, treads };
window.zoom = (name, phases, center, size, v = 'side') => {
  playing = false; renderer.setAnimationLoop(null); choose(name); view = v;
  const m = modes[name], keep = [m.center, m.size]; m.center = V(...center); m.size = size;
  const out = document.createElement('canvas'); out.width = 1200; out.height = 1200;
  const g = out.getContext('2d');
  phases.forEach((p, i) => { m.run(p); frame(); const c = Math.min(canvas.width, canvas.height); g.drawImage(canvas, (canvas.width - c) / 2, (canvas.height - c) / 2, c, c, (i % 2) * 600, Math.floor(i / 2) * 600, 600, 600); });
  [m.center, m.size] = keep;
  document.querySelectorAll('.zoom').forEach(e => e.remove()); out.className = 'zoom';
  out.style.cssText = 'position:fixed;left:0;top:0;height:100vh;z-index:9;background:#fff';
  document.body.appendChild(out);
};
