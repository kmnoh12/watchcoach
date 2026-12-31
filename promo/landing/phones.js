// 홍보 페이지 루틴 장면: 폰 두 대가 뒷면을 보이며 날아와 돌아서고, 그 뒤로 살짝 떠 있는다. runner.py가 web/run/phones.js로 묶는다
import * as THREE from "three";
import { GLTFLoader } from "gltf-loader";

const mix = (a, b, k) => a + (b - a) * k, span = (v, a, b) => Math.min(1, Math.max(0, (v - a) / (b - a)));
const land = k => 1 - Math.pow(1 - k, 4);                 // 빠르게 들어와 부드럽게 멎는다
const AQUA = 0x63d6de, TURN = Math.PI / 180;
// [가로, 세로, 앞뒤, 끄덕, 돌기, 기울기]. 가로세로는 폰 높이가 1일 때의 거리, 각도는 도
const POSES = [
  { from: [-1.5, .35, -1.6, -24, 205, 26], to: [-.215, .045, -.22, 3, 24, -3], delay: 0 },
  { from: [1.15, -1.25, 1.1, 34, -215, -30], to: [.215, -.045, .16, 3, -19, 3], delay: .16 },
];
export const LENGTH = 2.2;

function room() { // 스튜디오처럼 큰 창 둘과 청록 테두리 빛
  const s = new THREE.Scene();
  const add = (color, power, w, h, x, y, z) => {
    const m = new THREE.Mesh(new THREE.PlaneGeometry(w, h), new THREE.MeshBasicMaterial({ color: new THREE.Color(color).multiplyScalar(power), side: THREE.DoubleSide }));
    m.position.set(x, y, z); m.lookAt(0, 0, 0); s.add(m);
  };
  s.background = new THREE.Color(0x0b0f11);
  add(0xffffff, 9, 5, 9, -8, 4, 5); add(0xffffff, 5, 9, 2.5, 1, 9, 1); add(0xcdf7fa, 7, 2, 10, 9, 0, -2); add(0xffffff, 3.5, 6, 6, 3, 2, -9); add(0xffffff, 1.2, 8, 3, 0, -8, 4);
  return s;
}

const breath = () => new Promise(r => setTimeout(r, 40)); // 준비를 잘게 나눠 스크롤이 멈칫하지 않게
export async function open(canvas, screens) {
  const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true });
  renderer.toneMapping = THREE.NeutralToneMapping;
  await breath();
  const scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera(24, 1, .1, 40), DIST = 1 / Math.tan(12 * TURN);
  camera.position.z = DIST;                                // z=0에서 화면 높이가 2
  const pm = new THREE.PMREMGenerator(renderer), env = pm.fromScene(room(), .02);
  scene.environment = env.texture;
  await breath();
  const load = new THREE.TextureLoader();
  const [glb, ...maps] = await Promise.all([new GLTFLoader().loadAsync(new URL("./phone.glb", import.meta.url).href), ...screens.map(u => load.loadAsync(u))]);
  const mats = {
    paint: new THREE.MeshPhysicalMaterial({ color: AQUA, roughness: .42, metalness: .15, clearcoat: .5, clearcoatRoughness: .3 }),
    metal: new THREE.MeshStandardMaterial({ color: AQUA, roughness: .24, metalness: .85 }),
    black: new THREE.MeshPhysicalMaterial({ color: 0x050607, roughness: .22, metalness: 0, clearcoat: .6, clearcoatRoughness: .1 }),
  };
  const phones = POSES.map((pose, i) => {
    const model = glb.scene.clone(), map = maps[i], g = new THREE.Group();
    map.colorSpace = THREE.SRGBColorSpace; map.flipY = false; map.anisotropy = Math.min(8, renderer.capabilities.getMaxAnisotropy());
    const glass = new THREE.MeshBasicMaterial({ map, toneMapped: false });
    model.traverse(o => { if (o.isMesh) o.material = o.name.startsWith("screen") ? glass : mats[o.material.name]; });
    model.scale.setScalar(1 / .1628);                      // 폰 높이를 1로
    g.add(model); scene.add(g);
    return { g, glass, ...pose };
  });
  for (const p of phones) { await breath(); renderer.initTexture(p.glass.map); }
  await breath();
  await renderer.compileAsync(scene, camera);              // 날아오는 순간에 멈칫하지 않게 미리 준비한다
  let W = 0, H = 0;
  return {
    size(w, h) { if (w !== W || h !== H) { W = w; H = h; renderer.setSize(w, h, false); camera.aspect = w / h; camera.updateProjectionMatrix(); } },
    // time: 등장한 뒤 초. x, y: 두 폰의 가운데(화면 비율 0~1). tall: 폰 높이(화면 높이 비율). drift: 스크롤, aim: 마우스 [-1~1]
    draw({ time, x, y, tall, drift = 0, aim = [0, 0], calm = false }) {
      const S = tall * 2, cx = (x * 2 - 1) * camera.aspect, cy = 1 - y * 2;
      phones.forEach((p, i) => {
        const k = calm ? 1 : span(time - p.delay, 0, LENGTH - .16), e = land(k), turn = 1 - Math.pow(1 - k, 2.7), v = p.from.map((a, j) => mix(j ? a : a * Math.min(1, camera.aspect * 1.25), p.to[j], j > 2 ? turn : e));
        const live = calm ? 0 : span(time, 1.3, 2.9), w = time * .9 + i * 1.9;
        const side = i ? 1 : -1;
        p.g.position.set(cx + S * (v[0] + side * drift * .1), cy + S * (v[1] + live * Math.sin(w) * .011 + drift * (i ? .16 : .05)), S * v[2]);
        p.g.rotation.set((v[3] + live * Math.sin(w * .8 + 1) * 1.3 + aim[1] * 4 * live - drift * 7) * TURN, (v[4] + live * Math.sin(w * .7) * 3 + aim[0] * 6 * live - side * drift * 14) * TURN, v[5] * TURN, "YXZ");
        p.g.scale.setScalar(S);
        p.glass.color.setScalar(mix(.0, 1, span(k, .2, .42)));  // 돌아서며 화면이 켜진다
      });
      renderer.render(scene, camera);
    },
    lost: () => renderer.getContext().isContextLost(),
    close() { maps.forEach(m => m.dispose()); env.dispose(); pm.dispose(); renderer.dispose(); renderer.forceContextLoss(); },
  };
}
