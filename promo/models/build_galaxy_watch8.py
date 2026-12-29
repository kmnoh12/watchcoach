"""ep02 장면의 갤럭시 워치8에서 줄만 매끈하게 다시 만들어 워치만 담은 .blend로 저장한다.

  Blender -b --factory-startup --python promo/models/build_galaxy_watch8.py -- <저장할 galaxy_watch8.blend>

원래 줄은 로우폴리 캐릭터의 각진 팔뚝 단면에 맞춰 만들어서 폭 방향으로 비틀리고 꺾여 보였다.
여기서는 폭 전체가 같은 옆모습 곡선을 따라간다. 곡선과 폭은 제품 사진(정면, 옆면) 비율이고 고리만 손목에 맞게 조금 작다.
본체, 베젤, 화면, 버튼 메시는 그대로 옮긴다. 원본 장면은 저장하지 않는다.
"""
import math
import os
import sys
from pathlib import Path

import bmesh
import bpy
from mathutils import Matrix, Vector

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "promo/episodes/ep02"))
import replace_watch as rw  # noqa: E402  ep02 줄의 구멍 뚫기, 버클 만들기를 다시 쓴다

SOURCE = REPO / "promo/scenes/reels/ep02_superset_trio.blend"
KEEP = ["Aqua_Watch_Case.001", "Aqua_Watch_ButtonA.001", "Aqua_Watch_ButtonB.001", "Aqua_Watch_Display.001"]
OLD = ["Aqua_Watch_Strap.001", "Aqua_Watch_Buckle"]
COLLECTION = "Watch8_Fixed"
CY, CZ = 0.0, -0.0330     # 줄 고리의 중심 (y, z)
# 줄 바깥면의 옆모습 (y, z) mm. 앞 네 점은 제품 옆면 사진에서 잰 러그 쪽 어깨다.
OUTER = [(16.5, -2.3), (23.0, -3.2), (26.6, -6.9), (30.2, -13.6), (33.0, -23.0), (34.0, -32.5), (33.0, -42.0),
         (29.8, -50.6), (24.8, -57.4), (18.2, -62.3), (9.6, -65.4), (0.0, -66.4)]
BASE_THICK = 0.0027
smooth = rw._smoothstep


class SmoothLoop:
    """replace_watch.WristEnvelope 자리에 끼우는 매끈한 고리. x와 상관없이 같은 곡선이다."""

    def __init__(self, *_):
        self.cy, self.cz = CY, CZ
        pts = sorted((math.degrees(math.atan2(y / 1000 - CY, z / 1000 - CZ)), math.hypot(y / 1000 - CY, z / 1000 - CZ))
                     for y, z in OUTER)
        raw = []
        for deg in range(360):
            d = min(deg, 360 - deg)
            if d <= pts[0][0]:
                raw.append(pts[0][1])
                continue
            for (d0, r0), (d1, r1) in zip(pts, pts[1:]):
                if d0 <= d <= d1 + 1e-6:
                    raw.append(r0 + (r1 - r0) * (d - d0) / (d1 - d0))
                    break
        for _ in range(3):   # 점 사이 꺾임을 없앤다
            raw = [sum(raw[(i + k) % 360] for k in range(-4, 5)) / 9 for i in range(360)]
        self.r = [v - BASE_THICK for v in raw]

    def base_inner_radius(self, theta, x=0.0):
        """도 단위 표를 Catmull-Rom으로 이어 기울기까지 매끈하게 한다."""
        deg = math.degrees(theta) % 360
        i, t = int(deg), deg - int(deg)
        a, b, c, d = (self.r[(i + k) % 360] for k in (-1, 0, 1, 2))
        return b + .5 * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)))

    point_and_normal = rw.WristEnvelope.point_and_normal


def half_width(deg):
    """러그 30.7mm에서 오목하게 줄어 22.3mm로 이어진다."""
    t = max(0.0, (54.0 - deg) / 22.5)
    return rw.STRAP_HALF_W + (rw.LUG_HALF_W - rw.STRAP_HALF_W) * min(1.0, t) ** 2.1


def rows(start, end, step, exact):
    """일정한 간격에 꼭 있어야 하는 각도를 넣되, 너무 붙는 행은 뺀다."""
    out = list(exact)
    d = start
    while d <= end + 1e-9:
        if all(abs(d - e) > step * .45 for e in exact):
            out.append(d)
        d += step
    return sorted(out)


def stadium(deg, spans, base):
    """구멍 끝으로 갈수록 폭을 줄여 네 모서리를 둥글게 한다."""
    for a, b, lo in spans:
        if a - 1e-6 <= deg <= b + 1e-6:
            p = abs(2 * (deg - a) / (b - a) - 1)
            return base * (lo + (1 - lo) * math.sqrt(max(0.0, 1 - p ** 3)))
    return base


NOTCH = (47.4, 49.2)      # 러그 옆 짙은 장식. 줄 윤곽은 파내지 않고 색만 다르다. 칸의 색은 왼쪽 점이 정한다
LUG_START = 31.5


def lug_shape(deg):
    """본체 안으로 들어가는 쪽은 두껍게."""
    k = 1 - smooth(33.0, 50.0, deg)
    return 0.0012 * k, 0.0012 * k      # (안쪽으로, 더할 두께)


def strap_mesh(env):
    bm = bmesh.new()

    # 12시 쪽: 버클 줄
    slot, hinge = (152.5, 161.5), (170.4, 173.5)
    b_deg = rows(LUG_START, 173.5, 1.5, [LUG_START, *NOTCH, slot[0], 153.2, 154.6, 157.0, 159.4, 160.8, slot[1], hinge[0], 172.0, hinge[1]])
    b_u = [-1.0, -.90, -.81, -.48, -.15, .15, .48, .81, .90, 1.0]

    def buckle_side(th, u):
        deg = math.degrees(th)
        hw = half_width(deg)
        if deg > 134:
            flare = rw.BUCKLE_FLARE_HALF_W + .0002
            hw = hw + (flare - hw) * smooth(134, 154, deg) if deg < 158 else flare + (.0114 - flare) * smooth(158, 173.5, deg)
        if abs(abs(u) - .81) < 1e-6:
            u = math.copysign(stadium(deg, [(*slot, .80)], .81), u)
        down = smooth(147, 163, deg)
        lane = .00405 * smooth(100, 132, deg) * (1 - down) + .00025 * down
        inward, extra = lug_shape(deg)
        pi, _, n = env.point_and_normal(th, u * hw, lane - inward)
        dark = 1 if NOTCH[0] - .01 <= deg < NOTCH[1] - .01 and not -.85 < u < .78 else 0
        return pi, pi + n * (BASE_THICK + extra), dark, 0

    index = {round(d, 3): i for i, d in enumerate(b_deg)}
    rw._build_perforated_strap_strip(
        bm, [math.radians(d) for d in b_deg], b_u, buckle_side,
        [(index[slot[0]], index[slot[1]], 2, 7, 0, 0), (index[hinge[0]], len(b_deg) - 1, 4, 5, 0, 0)])

    # 6시 쪽: 구멍 줄. 버클 위를 지나 고리 안쪽으로 들어간다
    holes = [(152 + 7 * k - 1.95, 152 + 7 * k + 1.95) for k in range(10)]
    exact = [LUG_START, *NOTCH]
    for a, b in holes:
        exact += [a, a + .5, a + 1.3, b - 1.3, b - .5, b]
    tip = [219.0, 221.5, 224.0, 226.2, 228.2, 230.0, 231.6, 233.0, 234.2, 235.2]
    h_deg = rows(LUG_START, 217.5, 1.5, exact) + tip
    h_u = [-1.0, -.80, -.50, -.20, .20, .50, .80, 1.0]

    def hole_side(th, u):
        deg = -math.degrees(th)
        hw = half_width(deg) - .00115 * smooth(190, 200, deg)
        if abs(abs(u) - .20) < 1e-6:
            u = math.copysign(stadium(deg, [(a, b, .45) for a, b in holes], .20), u)
        dive = smooth(198, 211, deg)
        lane = .00455 * smooth(160, 181, deg) * (1 - dive) + .0001 * dive
        inward, extra = lug_shape(deg)
        pi, _, n = env.point_and_normal(th, u * hw, lane - inward)
        dark = 1 if NOTCH[0] - .01 <= deg < NOTCH[1] - .01 and not -.90 < u < .75 else 0
        return pi, pi + n * (.0025 - .00025 * smooth(196, 206, deg) + extra), dark, 0

    index = {round(d, 3): i for i, d in enumerate(h_deg)}
    rw._build_perforated_strap_strip(
        bm, [-math.radians(d) for d in h_deg], h_u, hole_side,
        [(index[round(a, 3)], index[round(b, 3)], 3, 4, 0, 1) for a, b in holes], round_tip_end=True)
    return bm


def main():
    out = Path(sys.argv[sys.argv.index("--") + 1]).resolve()
    with bpy.data.libraries.load(str(SOURCE), link=False) as (_, dst):
        dst.objects = KEEP + OLD
    old = {o.name: o for o in dst.objects}
    for scene_obj in list(bpy.context.scene.collection.all_objects):
        bpy.data.objects.remove(scene_obj)
    col = bpy.data.collections.new(COLLECTION)
    bpy.context.scene.collection.children.link(col)
    root = bpy.data.objects.new("Watch8_Root", None)
    root.empty_display_size = .01
    col.objects.link(root)

    before = {}
    for name in KEEP:
        o = old[name]
        before[name] = len(o.data.vertices)
        o.animation_data_clear()
        local = o.matrix_basis.copy()
        o.parent, o.matrix_parent_inverse = root, Matrix()
        o.matrix_basis = local
        o.hide_render = o.hide_viewport = False
        col.objects.link(o)

    strap_mats = [s.material for s in old[OLD[0]].material_slots]
    buckle_mat = old[OLD[1]].material_slots[0].material
    for name in OLD:
        bpy.data.objects.remove(old[name])

    # 버클 금속은 원래 만드는 코드를 새 고리 위에서 그대로 돌려 얻는다
    rw.WristEnvelope = SmoothLoop
    mats = dict(strap_hnbr=strap_mats[0], strap_notch=strap_mats[1], sensor_silver=strap_mats[2], buckle_graphite=buckle_mat)
    drop, buckle, _ = rw.build_sport_band_and_buckle(root, None, [col], mats)
    bpy.data.objects.remove(drop)
    buckle.name = OLD[1]

    strap = rw.finalize_bmesh_object(strap_mesh(SmoothLoop()), OLD[0], strap_mats[:2], root, [col], sharp_angle_deg=180.0)
    strap.name = OLD[0]
    rw.unwrap_smart_uv(strap)
    bevel = strap.modifiers.new("SoftEdge", "BEVEL")
    bevel.width, bevel.segments, bevel.limit_method, bevel.angle_limit = .00055, 3, "ANGLE", math.radians(50)
    bevel.harden_normals = False
    normals = strap.modifiers.new("Normals", "WEIGHTED_NORMAL")
    normals.keep_sharp = False
    for o in (strap, buckle):
        o.parent, o.matrix_parent_inverse, o.matrix_basis = root, Matrix(), Matrix()

    # 화면: 이미지만 바꿔 끼우는 발광 재질
    screen = bpy.data.materials.new("Watch8_Screen")
    screen.use_nodes = True
    nt = screen.node_tree
    nt.nodes.clear()
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.name = tex.label = "SCREEN_IMAGE"
    emit = nt.nodes.new("ShaderNodeEmission")
    end = nt.nodes.new("ShaderNodeOutputMaterial")
    nt.links.new(tex.outputs["Color"], emit.inputs["Color"])
    nt.links.new(emit.outputs["Emission"], end.inputs["Surface"])
    display = old["Aqua_Watch_Display.001"]
    display.data.materials.clear()
    display.data.materials.append(screen)
    screen.use_fake_user = False

    assert all(len(bpy.data.objects[n].data.vertices) == v for n, v in before.items())
    bpy.context.view_layer.update()
    bpy.ops.outliner.orphans_purge(do_recursive=True)
    tmp = out.with_name(out.stem + ".tmp.blend")
    bpy.ops.wm.save_as_mainfile(filepath=str(tmp), compress=True, copy=True)
    os.replace(tmp, out)
    lo = Vector((9, 9, 9))
    hi = -lo
    for o in col.objects:
        if o.type == "MESH":
            for v in o.data.vertices:
                p = o.matrix_world @ v.co
                lo, hi = Vector(map(min, lo, p)), Vector(map(max, hi, p))
    print("SAVED", out, "mm", [round(v * 1000, 1) for v in lo], [round(v * 1000, 1) for v in hi])


main()
