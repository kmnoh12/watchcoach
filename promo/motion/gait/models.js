import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';

export const beltCenter = -.17;
const loader = new GLTFLoader();
const assets = new URL('../../sim/public/assets/', import.meta.url);

// Isolate the original machine before parsing. The gym's other meshes and
// embedded images should never be instantiated for this preview.
export async function treadmill() {
  const response = await fetch(new URL('gym_world.glb', assets));
  const raw = await response.arrayBuffer();
  const length = new DataView(raw).getUint32(12, true);
  const gltf = JSON.parse(new TextDecoder().decode(new Uint8Array(raw, 20, length)));
  const id = gltf.nodes.findIndex(n => n.name === 'P_treadmill');
  gltf.scenes = [{ nodes: [id] }];
  gltf.scene = 0;
  gltf.animations = [];
  const buffer = URL.createObjectURL(new Blob([new Uint8Array(raw, 28 + length)]));
  gltf.buffers[0].uri = buffer;
  try {
    const { scene } = await loader.parseAsync(gltf, '');
    const model = scene.getObjectByName('P_treadmill');
    model.position.set(0, 0, 0);
    model.quaternion.identity();
    return model;
  } finally {
    URL.revokeObjectURL(buffer);
  }
}

export async function player() {
  const response = await fetch(new URL('player_v5.glb', assets));
  const { scene, animations } = await loader.parseAsync(await response.arrayBuffer(), '');
  const bones = {};
  scene.traverse(node => {
    if (node.isBone) bones[node.name] = node;
    if (node.isSkinnedMesh) node.frustumCulled = false;
  });
  return { scene, bones, animations };
}

export function applyPose(player, pose) {
  player.bones.pelvis.position.copy(pose.root);
  for (const [name, rotation] of Object.entries(pose.bones)) {
    player.bones[name].quaternion.copy(rotation);
  }
  player.scene.updateMatrixWorld(true);
}

export const rest = hero => Object.fromEntries(Object.entries(hero.bones).map(([n, b]) => [n, b.quaternion.clone()]));
