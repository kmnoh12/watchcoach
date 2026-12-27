"""Kimodo 결과 하나를 v6 캐릭터에 입혀 옆모습 PNG 연속 프레임으로 렌더한다.

blender -b promo/models/v6.blend -P render_side.py -- <motion_dir> <frames_dir>
진행 방향은 화면 오른쪽. 골반 높이가 거리에 따라 올라가면 바닥도 같은 기울기로 기울인다.
"""
import math
import sys
from pathlib import Path

import bpy
import numpy as np
from mathutils import Vector

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "promo" / "tools"))
import kimodo_motion as k  # noqa: E402

motion, frames = map(Path, sys.argv[sys.argv.index("--") + 1:])
root = np.fromfile(motion / "root_positions.f32", dtype=np.float32).reshape(-1, 3)

scene = bpy.context.scene
arm = bpy.data.objects["V5_CommonRig"]
# 앞 1초(출발)는 버리고, 그 뒤의 진행 방향을 Blender -Y 에 맞춘다
dx, dz = root[-1, 0] - root[30, 0], root[-1, 2] - root[30, 2]
rot_z = -math.atan2(dx, dz)
for pb in arm.pose.bones:
    pb.rotation_mode = "QUATERNION"
    pb.location = (0, 0, 0)
    pb.rotation_quaternion = (1, 0, 0, 0)
n = k.apply_kimodo_to_armature(arm, motion, rot_z=rot_z)

body = bpy.data.objects["V5_Body"]
pelvis, lows = [], []
for f in range(1, n + 1):
    scene.frame_set(f)
    pelvis.append(arm.matrix_world @ arm.pose.bones["pelvis"].head)
    ev = body.evaluated_get(bpy.context.evaluated_depsgraph_get())
    mesh = ev.to_mesh()
    lows.append(min((ev.matrix_world @ v.co for v in mesh.vertices), key=lambda p: p.z))
    ev.to_mesh_clear()

# 바닥: 매 프레임 가장 낮은 점(발)에 직선을 맞춘다. s = 진행 거리(-Y)
s = np.array([-p.y for p in lows])
z = np.array([p.z for p in lows])
grade = float(np.polyfit(s[30:], z[30:], 1)[0]) if np.ptp(s[30:]) > 0.5 else 0.0
if abs(grade) < 0.02:
    grade = 0.0
base = float(np.percentile(z - grade * s, 8))
print(f"GRADE {grade:.3f}")


for slot in body.material_slots:  # 앱 아쿠아 #63d6de
    slot.material.diffuse_color = (0.125, 0.672, 0.730, 1)


def mat(name, rgb):
    m = bpy.data.materials.new(name)
    m.diffuse_color = (*rgb, 1)
    return m


stripes = [mat("g0", (0.20, 0.20, 0.22)), mat("g1", (0.30, 0.30, 0.33))]
step = 0.5
for i in range(-10, int(s.max() / step) + 14):
    s0, s1 = i * step, (i + 1) * step
    z0, z1 = base + grade * s0, base + grade * s1
    verts = [(x, -a, b) for a, b in ((s0, z0), (s1, z1)) for x in (-0.7, 0.7)]
    verts += [(x, y, q - 0.12) for x, y, q in verts]
    me = bpy.data.meshes.new(f"ground{i}")
    me.from_pydata(verts, [], [(0, 1, 3, 2), (4, 6, 7, 5), (0, 2, 6, 4), (1, 5, 7, 3)])
    me.materials.append(stripes[i % 2])
    scene.collection.objects.link(bpy.data.objects.new(me.name, me))

for o in list(scene.objects):
    if o.type in {"CAMERA", "LIGHT"}:
        bpy.data.objects.remove(o)
cam = bpy.data.objects.new("side", bpy.data.cameras.new("side"))
scene.collection.objects.link(cam)
scene.camera = cam
cam.data.type = "ORTHO"
cam.data.ortho_scale = 2.5
cam.rotation_euler = (math.radians(90), 0, math.radians(-90))  # -X 에서 +X 를 본다
for f in range(1, n + 1):
    y = pelvis[f - 1].y
    cam.location = (-6, y, base + grade * -y + 0.95)
    cam.keyframe_insert("location", frame=f)

scene.render.engine = "BLENDER_WORKBENCH"
scene.display.shading.light = "STUDIO"
scene.display.shading.color_type = "MATERIAL"
scene.display.shading.background_type = "VIEWPORT"
scene.display.shading.background_color = (0.82, 0.84, 0.86)
scene.view_settings.view_transform = "Standard"
scene.render.resolution_x = scene.render.resolution_y = 480
scene.render.image_settings.media_type = "IMAGE"
scene.render.image_settings.file_format = "PNG"
scene.frame_start, scene.frame_end = 1, n
scene.render.filepath = str(frames / "f")
bpy.ops.render.render(animation=True)
