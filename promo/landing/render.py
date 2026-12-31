"""홍보 페이지용 기기 렌더: 워치8과 S25 울트라를 투명 배경으로 뽑는다. 앱 화면만 원래 색으로 켠다.

저장소 맨 위에서: Blender -b --factory-startup --python promo/landing/render.py -- promo/landing/jobs.json [배율] [샘플]
결과는 promo/landing/tmp/dev/. 이어서 python promo/landing/shadow.py 로 그림자를 다듬어 web/img에 넣는다.
단위는 mm. 바닥은 z=0이고 카메라가 바로 위에서 내려다본다. 그림의 위쪽이 +Y다. 원본 .blend는 append만 한다.
작업: {out, size, color(sRGB 16진수), cam:{at, dist, elev, azim, ppm(기준점 1mm당 px), px(기준점이 놓일 그림 좌표)}, items:[...]}
"""
import json
import math
import sys
from pathlib import Path

import bpy
from mathutils import Matrix, Vector

REPO = Path(__file__).resolve().parents[2]
WORK = REPO / "promo/store/C"
PHONE_BLEND = REPO / "promo/models/galaxy_s25_ultra.blend"
WATCH_BLEND = REPO / "promo/models/galaxy_watch8.blend"
WATCH_PARTS = ["Aqua_Watch_Case.001", "Aqua_Watch_Buckle", "Aqua_Watch_ButtonA.001", "Aqua_Watch_ButtonB.001",
               "Aqua_Watch_Strap.001", "Aqua_Watch_Display.001"]
MM = 0.001


def linear(hexcolor):
    out = []
    for i in (0, 2, 4):
        c = int(hexcolor[i:i + 2], 16) / 255
        out.append(c / 12.92 if c <= .04045 else ((c + .055) / 1.055) ** 2.4)
    return (*out, 1)


def principled(name, color, rough, metal=0.0, spec=0.5, sheen=0.0):
    mat = bpy.data.materials.get(name)
    if mat:
        return mat
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    b = next(n for n in mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED")
    b.inputs["Base Color"].default_value = color
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    b.inputs["Specular IOR Level"].default_value = spec
    if sheen:
        b.inputs["Sheen Weight"].default_value = sheen
    return mat


def screen_material(path, exposure=0.0):
    """앱 색을 그대로 내는 발광 면 + 유리의 아주 옅은 반사."""
    image = bpy.data.images.load(str(REPO / path), check_existing=True)
    mat = bpy.data.materials.new("Screen")
    mat.use_nodes = True
    t = mat.node_tree
    t.nodes.clear()
    tex = t.nodes.new("ShaderNodeTexImage")
    tex.image, tex.interpolation, tex.extension = image, "Cubic", "EXTEND"
    emit = t.nodes.new("ShaderNodeEmission")
    emit.inputs["Strength"].default_value = 2 ** -exposure   # 장면 노출을 바꿔도 앱 색은 원본 그대로
    out = t.nodes.new("ShaderNodeOutputMaterial")
    t.links.new(tex.outputs["Color"], emit.inputs["Color"])
    t.links.new(emit.outputs["Emission"], out.inputs["Surface"])
    return mat


class Stage:
    def __init__(self, job, scale, samples):
        self.job, c, self.spots = job, linear(job["color"]), []
        bpy.ops.wm.read_factory_settings(use_empty=True)
        self.scene = s = bpy.context.scene
        self.paint = principled("paint", c, .62, spec=.35)
        self.wall = principled("wall", c, .9, spec=.0)
        self.rubber = principled("rubber", c, .5, spec=.45)
        self.metal = principled("metal", c, .34, metal=.55)
        self.black = principled("black", (.004, .005, .006, 1), .3, spec=.08)
        self.ink = principled("ink", linear("080c0e"), .42, spec=.4)
        self.deep = principled("deep", linear(job.get("deep", job["color"])), .8, spec=.1)
        self.gray = principled("gray", linear("70787c"), .5, spec=.3)
        s.render.engine = "CYCLES"
        prefs = bpy.context.preferences.addons["cycles"].preferences
        prefs.compute_device_type = "METAL" if sys.platform == "darwin" else "OPTIX"
        prefs.get_devices()
        for d in prefs.devices:
            d.use = True
        s.cycles.device = "GPU"
        s.cycles.samples = samples
        s.cycles.use_adaptive_sampling = True
        s.cycles.adaptive_threshold = .015
        s.cycles.use_denoising = True
        s.cycles.max_bounces, s.cycles.diffuse_bounces = 6, 4
        s.cycles.caustics_reflective = s.cycles.caustics_refractive = False
        r = s.render
        r.resolution_x, r.resolution_y = job["size"]
        r.resolution_percentage = round(100 * scale)
        s.cycles.filter_width = 1.2
        r.image_settings.file_format, r.image_settings.color_mode = "PNG", "RGBA"
        r.film_transparent = True
        s.view_settings.view_transform = "Standard"
        s.view_settings.exposure = job.get("exposure", -.72)
        w = bpy.data.worlds.new("w")
        w.use_nodes = True
        bg = next(n for n in w.node_tree.nodes if n.type == "BACKGROUND")
        bg.inputs["Color"].default_value = (1, 1, 1, 1)
        bg.inputs["Strength"].default_value = job.get("ambient", .58)
        s.world = w
        self.lights()
        self.floor()
        self.camera()

    def link(self, obj, mat=None):
        self.scene.collection.objects.link(obj)
        if mat:
            obj.data.materials.clear()
            obj.data.materials.append(mat)
        return obj

    def lights(self):
        # 왼쪽 위의 큰 창 하나. 모든 장의 그림자가 오른쪽 아래로 진다.
        job_key = self.job.get("key", 11.5)
        for name, loc, size, power in self.job.get("lights", [["key", [-260, 330, 900], 420, job_key]]):
            d = bpy.data.lights.new(name, "AREA")
            d.shape, d.size, d.energy = "SQUARE", size * MM, power
            o = self.link(bpy.data.objects.new(name, d))
            o.location = Vector(loc) * MM
            o.rotation_euler = (-o.location).to_track_quat("-Z", "Y").to_euler()

    def floor(self):
        """모든 장이 같은 평평한 면 위에 놓인다."""
        me = bpy.data.meshes.new("floor")
        me.from_pydata([(-3, -3, 0), (3, -3, 0), (3, 3, 0), (-3, 3, 0)], [], [(0, 1, 2, 3)])
        self.link(bpy.data.objects.new("floor", me), self.wall).is_shadow_catcher = True

    def camera(self):
        c, (w, h) = self.job["cam"], self.job["size"]
        at, dist = Vector(c["at"]), c["dist"]
        pos = at + Vector((0, 0, dist))
        d = bpy.data.cameras.new("cam")
        d.sensor_fit, d.sensor_width = "HORIZONTAL", 36
        d.lens = 36 * dist * c["ppm"] / w
        d.shift_x = (w / 2 - c["px"][0]) / w
        d.shift_y = (c["px"][1] - h / 2) / w
        d.clip_start = .01
        o = self.link(bpy.data.objects.new("cam", d))
        o.location = pos * MM
        self.scene.camera = o

    # ---- 물건 ----
    def place(self, item):
        p = item.get("at", [0, 0, 0])
        pitch, yaw, roll = (math.radians(v) for v in item.get("rot", [0, 0, 0]))
        return (Matrix.Translation(Vector(p) * MM) @ Matrix.Rotation(yaw, 4, "Z") @ Matrix.Rotation(roll, 4, "Y")
                @ Matrix.Rotation(pitch, 4, "X") @ Matrix.Scale(item.get("scale", 1), 4))

    def device(self, blend, want, base, item, choose):
        with bpy.data.libraries.load(str(blend), link=False) as (src, dst):
            dst.objects = [n for n in src.objects if want(n)]
        put = self.place(item) @ base
        for o in dst.objects:
            if o.type != "MESH":
                continue
            o.animation_data_clear()
            local = o.matrix_basis.copy()
            o.parent = None
            self.link(o)
            o.hide_render = False
            o.matrix_world = put @ local
            if "Display" in o.name:
                import bpy_extras
                bpy.context.view_layer.update()
                # 화면이 그림의 어디에 놓이는지 적어 둔다. screens.py가 여기에 앱 화면을 끼운다: [그림 x, y, 화면 u, v]
                view = lambda v: bpy_extras.object_utils.world_to_camera_view(self.scene, self.scene.camera, o.matrix_world @ o.data.vertices[v].co)
                uv = o.data.uv_layers.active.data
                spots = {(round(p.x, 6), round(1 - p.y, 6), round(uv[l.index].uv.x, 5), round(1 - uv[l.index].uv.y, 5)) for l in o.data.loops for p in [view(l.vertex_index)]}
                self.spots.append(sorted(spots))
                o.data.materials.clear()
                o.data.materials.append(screen_material(item["screen"], self.scene.view_settings.exposure))
                continue
            for i, m in enumerate(o.data.materials):
                o.data.materials[i] = choose(o.name, m.name if m else "")

    def watch(self, item):
        def choose(obj, mat):
            if "Bezel" in mat or "DarkRecess" in mat or "Sensor" in mat:
                return self.black
            return self.rubber if "Strap" in mat else self.metal
        self.device(WATCH_BLEND, lambda n: n in WATCH_PARTS, Matrix.Rotation(math.pi / 2, 4, "X"), item, choose)

    def phone(self, item):
        def choose(obj, mat):
            if any(k in mat for k in ("Bezel", "Lens", "Port_Dark")):
                return self.black
            return self.paint if "Back" in mat or "Antenna" in mat else self.metal
        self.device(PHONE_BLEND, lambda n: n.startswith("S25U_") and "Logo" not in n, Matrix(), item, choose)

    def slab(self, item):
        """폰 화면에서 떼어 낸 앱 조각. 앞면은 실제 캡처, 옆면은 세상의 색."""
        w, h, d, r = item["w"], item["h"], item["depth"], item["radius"]
        ring = []
        for cx, cz, a0 in ((w / 2 - r, h / 2 - r, 0), (-w / 2 + r, h / 2 - r, 90), (-w / 2 + r, -h / 2 + r, 180), (w / 2 - r, -h / 2 + r, 270)):
            for i in range(17):
                a = math.radians(a0 + i / 16 * 90)
                ring.append((cx + r * math.cos(a), cz + r * math.sin(a)))
        n, lip = len(ring), item.get("lip", .7)
        inner = [(x * (1 - 2 * lip / w), z * (1 - 2 * lip / h)) for x, z in ring]
        rows = [(ring, d), (ring, lip * .6), (inner, 0)]
        verts = [(x * MM, y * MM, z * MM) for pts, y in rows for x, z in pts]
        faces = [tuple(range(n))]
        for k in range(2):
            faces += [(k * n + i, (k + 1) * n + i, (k + 1) * n + (i + 1) % n, k * n + (i + 1) % n) for i in range(n)]
        faces.append(tuple(range(2 * n, 3 * n))[::-1])
        me = bpy.data.meshes.new("slab")
        me.from_pydata(verts, [], faces)
        me.validate()
        me.materials.append(self.paint)
        me.materials.append(screen_material(item["screen"], self.scene.view_settings.exposure))
        me.polygons[len(faces) - 1].material_index = 1
        uv = me.uv_layers.new()
        for loop in me.loops:
            x, _, z = me.vertices[loop.vertex_index].co / MM
            uv.data[loop.index].uv = (x / w + .5, z / h + .5)
        import bmesh
        bm = bmesh.new()
        bm.from_mesh(me)
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        bm.to_mesh(me)
        o = self.link(bpy.data.objects.new("slab", me))
        o.matrix_world = self.place(item)

    def tone(self, item):
        """ink는 제목과 같은 검정, deep은 바닥색의 짙은 단계, gray는 앱의 지난 기록 회색, 나머지는 바닥과 같은 색."""
        return {"ink": self.ink, "deep": self.deep, "gray": self.gray}.get(item.get("tone"), self.paint)

    def tube(self, item):
        """바닥에 놓인 둥근 줄. pts는 at을 기준으로 한 [x, y]."""
        cu = bpy.data.curves.new("tube", "CURVE")
        cu.dimensions, cu.bevel_depth, cu.bevel_resolution, cu.use_fill_caps = "3D", item["radius"] * MM, 10, True
        sp = cu.splines.new("POLY")
        sp.points.add(len(item["pts"]) - 1)
        for p, (x, y) in zip(sp.points, item["pts"]):
            p.co = (x * MM, y * MM, 0, 1)
        o = self.link(bpy.data.objects.new("tube", cu), self.tone(item))
        o.location = Vector(item["at"]) * MM
        for x, y in (item["pts"][0], item["pts"][-1]):       # 둥근 끝
            bpy.ops.mesh.primitive_uv_sphere_add(segments=48, ring_count=24, radius=item["radius"] * MM,
                                                 location=(Vector(item["at"]) + Vector((x, y, 0))) * MM)
            ball = bpy.context.object
            ball.data.materials.append(self.tone(item))
            bpy.ops.object.shade_smooth()

    def ball(self, item):
        bpy.ops.mesh.primitive_uv_sphere_add(segments=64, ring_count=32, radius=item["radius"] * MM, location=Vector(item["at"]) * MM)
        bpy.context.object.data.materials.append(self.tone(item))
        bpy.ops.object.shade_smooth()

    def band(self, item):
        """운동장 트랙처럼 가운데가 빈 띠. 가운데 직선 길이 straight, 바깥 반지름 r, 띠 폭 width."""
        def ring(r):
            half = item["straight"] / 2
            return [(r * math.cos(a), r * math.sin(a) + (half if i <= 96 else -half))
                    for i, a in ((i, math.pi * (i if i <= 96 else i - 1) / 96) for i in range(194))]
        outer, inner, d = ring(item["r"]), ring(item["r"] - item["width"]), item["depth"]
        n = len(outer)
        verts = [(x * MM, y * MM, z * MM) for pts, z in ((outer, 0), (outer, d), (inner, d), (inner, 0)) for x, y in pts]
        faces = [(k * n + i, k * n + (i + 1) % n, (k + 1) * n + (i + 1) % n, (k + 1) * n + i) for k in range(3) for i in range(n)]
        me = bpy.data.meshes.new("band")
        me.from_pydata(verts, [], faces)
        o = self.link(bpy.data.objects.new("band", me), self.tone(item))
        o.location = Vector(item["at"]) * MM
        b = o.modifiers.new("edge", "BEVEL")
        b.width, b.segments, b.limit_method, b.angle_limit = item.get("edge", .8) * MM, 4, "ANGLE", math.radians(40)

    def pie(self, item):
        """두께가 있는 부채꼴 판. from/to는 12시에서 시계 방향으로 잰 각도."""
        r, d = item["r"], item["depth"]
        a0, a1 = item["from"], item["to"]
        n = max(8, round(abs(a1 - a0)))
        pts = [(0, 0)] + [(r * math.sin(math.radians(a0 + (a1 - a0) * i / n)), r * math.cos(math.radians(a0 + (a1 - a0) * i / n))) for i in range(n + 1)]
        m = len(pts)
        verts = [(x * MM, y * MM, z * MM) for z in (0, d) for x, y in pts]
        faces = [tuple(range(m, 2 * m))[::-1]] + [(i, m + i, m + (i + 1) % m, (i + 1) % m) for i in range(m)]
        me = bpy.data.meshes.new("pie")
        me.from_pydata(verts, [], faces)
        o = self.link(bpy.data.objects.new("pie", me), self.tone(item))
        o.location = Vector(item["at"]) * MM
        b = o.modifiers.new("edge", "BEVEL")
        b.width, b.segments, b.limit_method, b.angle_limit = item.get("edge", .8) * MM, 5, "ANGLE", math.radians(40)


def main():
    args = sys.argv[sys.argv.index("--") + 1:]
    scale = float(args[1]) if len(args) > 1 else 1
    samples = int(args[2]) if len(args) > 2 else 256
    for job in json.loads(Path(args[0]).read_text(encoding="utf-8")):
        stage = Stage(job, scale, samples)
        for item in job["items"]:
            getattr(stage, item["kind"])(item)
        stage.scene.render.filepath = str(REPO / job["out"])
        (REPO / job["out"]).with_suffix(".json").write_text(json.dumps(stage.spots))
        bpy.ops.render.render(write_still=True)
        print("RENDERED", job["out"], flush=True)


main()
