// 홍보 페이지 유산소 장면. runner.py가 앱 뷰어 코드를 끼워 web/run/run.js로 묶는다. 조명, 몸, 근육 색, 걸음은 앱과 같다.
import * as THREE from "three";
import { createCardio, CARDIO_MUSCLES } from "cardio";

const store = await (await fetch(new URL("./body.json", import.meta.url))).json();
const UP = new THREE.Vector3(0, 0, 1), camera = new THREE.PerspectiveCamera(40, 1, .05, 100);
let FRAME_FILL_X = .86, FRAME_FILL_Y = .8;
const base = { points: new Float32Array(store.base.rest), tris: new Uint16Array(store.base.triangles), names: store.base.bone_names,
  joints: store.base.joints.flat(), weights: store.base.weights.flat() };
const fetchHumanBase = async () => base, MAX_EQ_PULLBACK = 1.15;
let musclePromise = null, watchPromise = null;
const e1 = new THREE.Vector3(), e2 = new THREE.Vector3(), e3 = new THREE.Vector3();
/*VIEWER*/

const GRADES = [0, 10, 20, 30, 40, 50];
// views: [{ canvas, bg, follow }]. `follow`는 앱 카드처럼 경사마다 구도를 맞추고, 아니면 모든 경사가 들어오는 한 구도로 둔다
export async function start(speed, grade, views) {
  const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true });
  const scene = new THREE.Scene(), world = new THREE.Group();
  camera.up.copy(UP);
  scene.add(camera, world, new THREE.HemisphereLight(0xdfe6ff, 0x16161a, .3));
  for (const [color, power, x, y, z] of [[0xffffff, 1.7, -3, 4, 2], [0x9fb4ff, .4, 4, -1, 1], [0xffffff, .9, 1, 2, -4]]) {
    const l = new THREE.DirectionalLight(color, power); l.position.set(x, y, z); l.target.position.set(0, 0, -5); camera.add(l, l.target);
  }
  const [watch, muscles] = await Promise.all([fetchWatch(), fetchMuscles()]);
  const cardio = await createCardio("incline", base, transitionBind, watch, speed, grade);
  if (muscles) { muscles.targets.run = CARDIO_MUSCLES.incline; paintMuscles(cardio.model, "run", muscles); }
  world.add(cardio.group);
  const boxes = GRADES.map(g => { cardio.set(speed, g); cardio.update(5); return cardio.corners(); });
  const now = { grade };
  cardio.set(speed, grade); cardio.update(5);
  const look = new THREE.Vector3(...cardio.direction), centre = p => new THREE.Box3().setFromPoints(p).getCenter(new THREE.Vector3());
  const flat = p => p.flatMap(v => v.toArray());
  function frame(view) {
    const aspect = view.canvas.width / view.canvas.height;
    if (view.aspect === aspect) return;
    view.aspect = aspect;
    [FRAME_FILL_X, FRAME_FILL_Y] = view.follow ? [1.1, 1.14] : [.99, .99];
    view.fits = view.follow ? boxes.map(p => fitViewToPoints([flat(p)], centre(p), look, aspect, 1))
      : [fitViewToPoints([flat(boxes.flat())], centre(boxes.flat()), look, aspect, 1)];
  }
  function draw() {
    const w = Math.max(...views.map(v => v.canvas.width)), h = Math.max(...views.map(v => v.canvas.height));
    if (renderer.domElement.width < w || renderer.domElement.height < h) renderer.setSize(w, h, false);
    const H = renderer.domElement.height;
    for (const view of views) {
      const { canvas, bg } = view;
      if (!canvas.width || !canvas.height) continue;
      frame(view);
      const at = Math.min(view.fits.length - 1, now.grade / 10), i = Math.min(Math.floor(at), Math.max(0, view.fits.length - 2));
      const a = view.fits[i], b = view.fits[i + 1] || a, target = a.target.clone().lerp(b.target, at - i);
      camera.position.copy(target).add(a.offset.clone().lerp(b.offset, at - i));
      camera.aspect = view.aspect; camera.lookAt(target); camera.updateProjectionMatrix();
      renderer.setViewport(0, H - canvas.height, canvas.width, canvas.height);
      renderer.setScissor(0, H - canvas.height, canvas.width, canvas.height); renderer.setScissorTest(true);
      renderer.setClearColor(bg ?? 0, bg === undefined ? 0 : 1);
      renderer.render(scene, camera);
      const c = canvas.getContext("2d");
      c.clearRect(0, 0, canvas.width, canvas.height);
      c.drawImage(renderer.domElement, 0, 0, canvas.width, canvas.height, 0, 0, canvas.width, canvas.height);
    }
  }
  draw();
  return {
    set(s, g) { speed = s; grade = g; cardio.set(s, g); },
    step(dt) { now.grade += (grade - now.grade) * (1 - Math.exp(-6 * dt)); cardio.update(dt); draw(); },
    lost: () => renderer.getContext().isContextLost(),
  };
}
