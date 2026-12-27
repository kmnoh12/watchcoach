import * as THREE from 'three';
import { setupInclineTreadmill, applyTreadmillGeometry } from '../../sim/src/treadmill.js';
import { motion as gait, advance, retarget } from './mocap.js';
import { player, rest, treadmill } from './models.js';

const byId = id => document.getElementById(id);
const canvas = byId('view');
const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, preserveDrawingBuffer: true });
renderer.setPixelRatio(Math.min(2, devicePixelRatio));
renderer.shadowMap.enabled = true;
renderer.shadowMap.type = THREE.PCFSoftShadowMap;
const scene = new THREE.Scene();
scene.background = new THREE.Color(0xe3edee);
const camera = new THREE.OrthographicCamera(-1.4, 1.4, 1.2, -1.2, .1, 20);
const sun = new THREE.DirectionalLight(0xfff8ed, 2.4);
sun.position.set(-3, 5, 3);
sun.castShadow = true;
sun.shadow.mapSize.set(1024, 1024);
sun.shadow.normalBias = .001;
scene.add(sun, new THREE.HemisphereLight(0xf4faff, 0xa0b9c2, 1.75));
const floor = new THREE.Mesh(new THREE.PlaneGeometry(20, 20), new THREE.MeshStandardMaterial({ color: 0xc7d6d9 }));
floor.rotation.x = -Math.PI / 2;
floor.receiveShadow = true;
scene.add(floor);

const [hero, model] = await Promise.all([player(), treadmill()]);
hero.bind = rest(hero);
scene.add(model);
const machine = setupInclineTreadmill(model, new Set());
const belt = model.getObjectByProperty('name', 'Running_belt');
const surface = belt.geometry.attributes.position;
const uv = belt.geometry.attributes.uv;
for (let i = 0; i < surface.count; i++) {
  uv.setXY(i, surface.getX(i) * 1.6 + .5, surface.getZ(i) * .65);
}
machine.deckPivot.add(hero.scene);
hero.scene.position.set(0, .1705 - .055, .94 - .14);
scene.traverse(node => {
  if (node.isMesh && node !== floor) node.castShadow = node.receiveShadow = true;
  if (node.isSkinnedMesh && !node.material.name) {
    node.material = new THREE.MeshStandardMaterial({ color: 0x4bc1cb, roughness: .8, flatShading: true });
  }
});

let angled = false;
export function frame(pose, distance) {
  machine.currentInclineDeg = THREE.MathUtils.radToDeg(pose.slope);
  applyTreadmillGeometry(machine);
  machine.beltTex.offset.y = (distance * .65) % 1;
  retarget(hero, pose);
  const center = 1 + .46 * Math.sin(pose.slope);
  const height = 2.25 + .89 * Math.sin(pose.slope);
  const aspect = canvas.clientWidth / canvas.clientHeight;
  camera.top = height / 2;
  camera.bottom = -height / 2;
  camera.right = height * aspect / 2;
  camera.left = -camera.right;
  camera.updateProjectionMatrix();
  camera.position.set(-5, center + (angled ? 1.4 : .1), angled ? 3.4 : 0);
  camera.lookAt(0, center, -.05);
  renderer.render(scene, camera);
}

const chart = byId('chart');
let speed = 4.5, grade = 0;
function select(x, y) {
  speed = Math.round(10 * THREE.MathUtils.clamp(x, .3, 20)) / 10;
  grade = Math.round(2 * THREE.MathUtils.clamp(y, 0, 50)) / 2;
  byId('dot').style.left = (speed - .3) / 19.7 * 100 + '%';
  byId('dot').style.top = (100 - grade * 2) + '%';
  byId('speed').textContent = speed.toFixed(1);
  byId('grade').textContent = grade;
}
function drag(event) {
  const rect = chart.getBoundingClientRect();
  select(.3 + 19.7 * (event.clientX - rect.left) / rect.width, 50 * (rect.bottom - event.clientY) / rect.height);
}
chart.onpointerdown = event => {
  chart.setPointerCapture(event.pointerId);
  drag(event);
};
chart.onpointermove = event => {
  if (chart.hasPointerCapture(event.pointerId)) drag(event);
};
chart.onkeydown = event => {
  const offset = { ArrowUp: [0, .5], ArrowDown: [0, -.5], ArrowLeft: [-.1, 0], ArrowRight: [.1, 0] }[event.key];
  if (offset) {
    event.preventDefault();
    select(speed + offset[0], grade + offset[1]);
  }
};
const query = new URLSearchParams(location.search);
select(+(query.get('v') ?? speed), +(query.get('g') ?? grade));
let state = { pose: gait(speed, grade, 0), distance: 0 };
let paused = false;
byId('pause').onclick = () => {
  paused = !paused;
  byId('pause').textContent = paused ? '재생' : '일시정지';
};
for (const id of ['side', 'angled']) {
  byId(id).onclick = () => {
    angled = id === 'angled';
    byId('angled').setAttribute('aria-pressed', angled);
    byId('side').setAttribute('aria-pressed', !angled);
    frame(state.pose, state.distance);
  };
}
new ResizeObserver(() => {
  renderer.setSize(canvas.clientWidth, canvas.clientHeight, false);
  frame(state.pose, state.distance);
}).observe(canvas);
let last = performance.now();
function tick(now) {
  const dt = Math.min(.08, (now - last) / 1000);
  last = now;
  if (!paused) {
    state = advance(state, speed, grade, dt);
    const pose = state.pose;
    byId('cadence').textContent = Math.round(pose.cadence) + ' 걸음/분';
    byId('step').textContent = '보폭 ' + Math.round(pose.stride * 50) + ' cm';
    byId('contact').textContent = '접지 ' + Math.round(pose.duty * 100) + '%';
    frame(pose, state.distance);
  }
  requestAnimationFrame(tick);
}
requestAnimationFrame(tick);

// capture sheet: rows of eight phases for [speed, grade] pairs
window.sheet = rows => {
  paused = true;
  const w = 300, h = Math.round(w * canvas.height / canvas.width);
  const out = document.createElement('canvas');
  out.width = w * 8; out.height = h * rows.length;
  const g = out.getContext('2d');
  rows.forEach(([v, s], row) => {
    for (let i = 0; i < 8; i++) {
      frame(gait(v, s, i / 8), 0);
      g.drawImage(canvas, i * w, row * h, w, h);
      g.fillStyle = '#000'; g.font = '16px system-ui'; g.fillText(`${v} km/h ${s}%`, i * w + 8, row * h + 18);
    }
  });
  out.style.cssText = 'position:fixed;left:0;top:0;width:100vw;z-index:9;background:#fff';
  document.body.appendChild(out);
  return [out.width, out.height];
};

// source frames above, the character at the same eight phases below
window.compare = async (name, speed, grade = 0) => {
  paused = true;
  const src = new Image(); src.src = `./${name}-src.png?${Date.now()}`; await src.decode();
  document.getElementById('cmp')?.remove();
  const out = document.createElement('canvas'); out.id = 'cmp';
  const w = src.width / 8; out.width = src.width; out.height = src.height * 2;
  const g = out.getContext('2d'); g.drawImage(src, 0, 0);
  const sw = canvas.width, sh = canvas.height;
  const measured = [];
  for (let i = 0; i < 8; i++) {
    const pose = gait(speed, grade, i / 8); frame(pose, 0);
    g.drawImage(canvas, sw * .22, 0, sw * .46, sh, i * w, src.height, w, src.height);
    measured.push(['r', 'l'].map(side => ['upperarm', 'lowerarm', 'hand'].map(n => {
      const p = hero.bones[`${n}_${side}`].getWorldPosition(new THREE.Vector3()); hero.scene.worldToLocal(p); return p; }))
      .map(([s, e, h]) => [Math.atan2(e.z - s.z, s.y - e.y), Math.atan2(h.z - e.z, e.y - h.y), h.x - s.x].map((v, k) => k < 2 ? Math.round(v * 180 / Math.PI) : +v.toFixed(2))));
  }
  out.style.cssText = 'position:fixed;left:0;top:0;width:100vw;z-index:9;background:#fff';
  document.body.appendChild(out);
  return JSON.stringify(measured);
};
