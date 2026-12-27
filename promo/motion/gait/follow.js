// The character copies the video joint by joint, frame by frame. No cycle fitting, no blending.
import * as THREE from 'three';
import { player, rest } from './models.js';
import data from './follow-data.json' with { type: 'json' };
import { rig } from './rig.js';

const video = document.getElementById('src'), canvas = document.getElementById('view');
const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, preserveDrawingBuffer: true });
renderer.setPixelRatio(Math.min(2, devicePixelRatio));
const scene = new THREE.Scene();
scene.background = new THREE.Color(0xf4f6f6);
const sun = new THREE.DirectionalLight(0xfff8ed, 2.6); sun.position.set(-5, 3, 2);
scene.add(sun, new THREE.HemisphereLight(0xf4faff, 0x708890, 1.5));
const belt = new THREE.Mesh(new THREE.BoxGeometry(.5, .05, 1.9), new THREE.MeshStandardMaterial({ color: 0x23282c }));
const hero = await player(), bind = rest(hero);
const deck = new THREE.Group(); deck.add(belt, hero.scene); belt.position.y = -.025; scene.add(deck);
const camera = new THREE.OrthographicCamera(-.8, .8, 1.15, -1.15, .1, 20);
camera.position.set(-5, .95, 0); camera.lookAt(0, .95, 0);
const paint = c => new THREE.MeshStandardMaterial({ color: c, roughness: .8, flatShading: true });
hero.scene.traverse(n => { if (n.isSkinnedMesh && !n.material.name) n.material = paint(0x4bc1cb); });

const body = rig(hero, bind, deck), at = body.at;
const mixAngle = (x, y, t) => x + Math.atan2(Math.sin(y - x), Math.cos(y - x)) * t;
export function pose(name, frame) {
  const d = data[name], last = d.torso.length - 1, i = Math.max(0, Math.min(last, frame));
  const i0 = Math.floor(i), i1 = Math.min(last, i0 + 1), v = l => mixAngle(l[i0], l[i1], i - i0);
  const side = s => ({ thigh: v(d[s].thigh), shank: v(d[s].shank), upper: v(d[s].upper), fore: v(d[s].fore), reach: d[s].reach[i0] });
  deck.rotation.x = -d.slope;
  body.pose({ r: side('r'), l: side('l'), torso: v(d.torso), lift: v(d.lift), slope: d.slope });
  renderer.render(scene, camera);
}
window.pose = pose;
window.hero = { at };

let clip = new URLSearchParams(location.search).get('clip') ?? 'flat';
const size = () => { renderer.setSize(canvas.clientWidth, canvas.clientHeight, false);
  const a = canvas.clientWidth / canvas.clientHeight; camera.left = -1.15 * a; camera.right = 1.15 * a; camera.updateProjectionMatrix(); };
new ResizeObserver(size).observe(canvas); size();
const load = async name => { clip = name; video.src = URL.createObjectURL(await (await fetch(`./src-${name}.mp4`)).blob()); await video.play(); };
for (const id of ['flat', 'inc']) document.getElementById(id).onclick = () => load(id);
document.getElementById('slow').onclick = () => { video.playbackRate = video.playbackRate === 1 ? .25 : 1; };
document.getElementById('pause').onclick = () => (video.paused ? video.play() : video.pause());
load(clip);
(function tick() { if (!video.paused) pose(clip, video.currentTime * 24 - .5); requestAnimationFrame(tick); })();

// frozen check: video frames on top, the character at the same frames below
window.check = async (frames) => {
  video.pause(); const out = document.createElement('canvas'); out.width = frames.length * 300; out.height = 800;
  const g = out.getContext('2d'); g.fillStyle = '#fff'; g.fillRect(0, 0, out.width, out.height);
  const rows = [];
  for (const [i, f] of frames.entries()) {
    video.currentTime = (f + .5) / 24; await new Promise(r => video.onseeked = r); video.pause();
    const wide = video.videoWidth > video.videoHeight, sw = video.videoWidth * (wide ? .36 : .62);
    g.drawImage(video, video.videoWidth * (wide ? .25 : .2), video.videoHeight * .08, sw, video.videoHeight * .84, i * 300, 0, 300, 400);
    renderer.setScissor(0, 0, 0, 0); pose(clip, f);
    const h = canvas.height, w = h * .75; g.drawImage(canvas, (canvas.width - w) / 2, 0, w, h, i * 300, 400, 300, 400);
    const deg = (a, b) => { const p = at(a), q = at(b); return Math.round(Math.atan2(q.z - p.z, p.y - q.y) * 180 / Math.PI); };
    rows.push({ f, got: [deg('upperarm_r', 'lowerarm_r'), deg('lowerarm_r', 'hand_r')],
      want: ['upper', 'fore'].map(k => Math.round(data[clip].r[k][f] * 180 / Math.PI)) });
  }
  out.style.cssText = 'position:fixed;left:0;top:0;width:100vw;z-index:9';
  document.body.appendChild(out);
  return JSON.stringify(rows);
};

// close-up of the near hand
window.hand = () => {
  video.pause(); pose(clip, 45);
  const p = at('hand_r'), keep = [camera.zoom, camera.position.clone()];
  camera.zoom = 7; camera.position.set(-5, p.y, p.z); camera.lookAt(0, p.y, p.z); camera.updateProjectionMatrix();
  renderer.render(scene, camera);
};
window.hand4 = () => {
  video.pause(); pose(clip, 45);
  const p = at('hand_r'); p.y -= .05;
  const w = canvas.clientWidth, h = canvas.clientHeight;
  renderer.setScissorTest(true);
  [[-1, 0, 0], [0, 0, 1], [1, 0, 0], [0, -.3, -1]].forEach((d, i) => {
    const c = new THREE.PerspectiveCamera(20, w / h, .01, 9);
    c.position.copy(p).addScaledVector(new THREE.Vector3(...d).normalize(), .8); c.lookAt(p);
    renderer.setViewport((i % 2) * w / 2, (i < 2 ? 1 : 0) * h / 2, w / 2, h / 2);
    renderer.setScissor((i % 2) * w / 2, (i < 2 ? 1 : 0) * h / 2, w / 2, h / 2);
    renderer.render(scene, c);
  });
  renderer.setScissorTest(false); renderer.setViewport(0, 0, w, h);
};
// wrists up close: two moments, seen from the side and from the front
window.wrists = () => {
  video.pause();
  const w = canvas.clientWidth, h = canvas.clientHeight;
  renderer.setScissorTest(true);
  [[45, [-1, 0, 0]], [118, [-1, 0, 0]], [45, [0, 0, 1]], [118, [-.5, .2, 1]]].forEach(([f, d], i) => {
    renderer.setScissor(0, 0, 0, 0); pose(clip, f);
    const p = at('hand_r');
    const c = new THREE.PerspectiveCamera(26, w / h, .01, 9);
    c.position.copy(p).addScaledVector(new THREE.Vector3(...d).normalize(), .85); c.lookAt(p);
    renderer.setViewport((i % 2) * w / 2, (i < 2 ? 1 : 0) * h / 2, w / 2, h / 2);
    renderer.setScissor((i % 2) * w / 2, (i < 2 ? 1 : 0) * h / 2, w / 2, h / 2);
    renderer.render(scene, c);
  });
  renderer.setScissorTest(false); renderer.setViewport(0, 0, w, h);
};
// the character drawn half transparent over the video frame, hip on hip
window.overlay = async (frames) => {
  video.pause(); const out = document.createElement('canvas'); out.width = 1200; out.height = 700 * Math.ceil(frames.length / 4) * .5 * 2;
  const g = out.getContext('2d'); g.fillStyle = '#fff'; g.fillRect(0, 0, out.width, out.height);
  const hips = await (await fetch('./hips.json')).json(); scene.background = null; belt.visible = false; renderer.setClearColor(0, 0);
  for (const [i, f] of frames.entries()) {
    video.currentTime = (f + .5) / 24; await new Promise(r => video.onseeked = r); video.pause(); pose(clip, f);
    const hip = at('thigh_l').add(at('thigh_r')).multiplyScalar(.5), torso = at('neck_01').distanceTo(hip);
    const s = hero.scene.localToWorld(hip.clone().setX(0)).project(camera);
    const [vx, vy, vt] = hips[clip][f], k = 190 / vt, x = (i % 4) * 300 + 150, y = Math.floor(i / 4) * 700 + 380;
    g.save(); g.beginPath(); g.rect(x - 150, y - 380, 300, 700); g.clip();
    g.drawImage(video, x - vx * k, y - vy * k, video.videoWidth * k, video.videoHeight * k);
    const c = 190 / (torso / 2.3 * canvas.height * camera.zoom);
    g.globalAlpha = .55; g.drawImage(canvas, x - (s.x + 1) / 2 * canvas.width * c, y - (1 - s.y) / 2 * canvas.height * c, canvas.width * c, canvas.height * c);
    g.restore(); g.globalAlpha = 1;
  }
  out.style.cssText = 'position:fixed;left:0;top:0;width:100vw;z-index:9';
  document.body.appendChild(out);
};
