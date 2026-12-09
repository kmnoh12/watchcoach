"""EP03 EEVEE: render contiguous camera runs in persistent workers, then encode at 30 fps.

    python promo/episodes/ep03/render_ep03_eevee.py --workers 4
    python promo/episodes/ep03/render_ep03_eevee.py --start 150 --end 150
    python promo/episodes/ep03/render_ep03_eevee.py --frames 40 150 360 440 530

Ranges and explicit stills only write PNGs. Only a full continuous range writes the MP4.
The source blend is never saved. Each resolution has its own resumable sequence.
"""
import argparse
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import time
from collections import Counter
from contextlib import ExitStack
from datetime import datetime
from itertools import groupby

SCRIPT = Path(__file__).resolve()
ROOT = SCRIPT.parents[3]
SOURCE = ROOT / 'promo/scenes/reels/ep03_gym_hacks.blend'
WORK = ROOT / 'work'
BAKED = WORK / 'ep03_eevee_lighting.blend'
TOTAL = 735
SIZE = (1080, 1920)
LIGHTING_REV = 1
RENDER_REV = 4
PRIMARY = {'StripArea_Back', 'StripArea_Front', 'StripArea_Locker', 'Window daylight'}
# Preserve the extra highlight protection of the two white porcelain sets.
CUT_EXPOSURE = {'Cam_2': -0.65, 'Cam_5': -0.85, 'Cam_6': -0.85}


def fix_water_cutters(scene):
    for obj in scene.objects:
        if 'Water_Fill_Cutter' not in obj.name:
            continue
        action = obj.animation_data.action if obj.animation_data else None
        if action:
            if hasattr(action, 'layers'):
                curves = [bag.fcurves for layer in action.layers for strip in layer.strips
                          for bag in strip.channelbags]
            else:
                curves = [action.fcurves]
            for group in curves:
                for fc in list(group):
                    if fc.data_path in ('hide_viewport', 'hide_render'):
                        group.remove(fc)
        obj.hide_viewport = obj.hide_render = True


def bake_lighting(scene):
    # Bake indirect illumination from the authored set. Shot overrides are applied
    # only after loading this reusable cache; never bake the lighting of one camera.
    scene.render.engine = 'BLENDER_EEVEE'
    scene.eevee.use_shadows = True
    scene.eevee.use_raytracing = True
    scene.eevee.ray_tracing_method = 'SCREEN'  # required for planar reflections
    scene.eevee.taa_render_samples = 8
    scene.eevee.shadow_resolution_scale = 0.5
    scene.eevee.shadow_pool_size = '512'
    fix_water_cutters(scene)


def prepare():
    import bpy
    scene = bpy.context.scene
    bake_lighting(scene)
    # Images are packed. The source's Mac Arial Bold is also installed on Windows.
    win_font = Path(os.environ.get('WINDIR', 'C:/Windows')) / 'Fonts/arialbd.ttf'
    font = bpy.data.fonts.get('Arial Bold')
    if font and not font.packed_file and not Path(bpy.path.abspath(font.filepath)).is_file() and win_font.is_file():
        font.filepath = str(win_font)
        font.pack()
    lights = [o for o in scene.objects if o.type == 'LIGHT' and not o.hide_render]
    probes = Counter(o.data.type for o in scene.objects if o.type == 'LIGHT_PROBE' and not o.hide_render)
    print(f'EP03 lighting: {len(lights)} lights, {sum(o.data.use_shadow for o in lights)} casting shadows; {dict(probes)}', flush=True)
    # Spheres capture the scene during rendering; visible planes capture the reflected
    # camera. Only volumes store static irradiance and require the explicit bake.
    if probes['VOLUME']:
        scene.frame_set(1)  # the animated cast is outside both locker volumes here
        print('EP03 baking locker volume lighting', flush=True)
        if bpy.ops.object.lightprobe_cache_bake(subset='ALL') != {'FINISHED'}:
            raise RuntimeError('EEVEE volume bake did not finish')
    bpy.context.preferences.filepaths.save_version = 0
    tmp = BAKED.with_name(f'{BAKED.stem}.{os.getpid()}.blend')
    if bpy.ops.wm.save_as_mainfile(filepath=str(tmp), copy=True, compress=True,
                                   relative_remap=True, check_existing=False) != {'FINISHED'}:
        raise RuntimeError('Could not save baked lighting')
    tmp.replace(BAKED)
    print(f'EP03 baked copy ready: {BAKED}', flush=True)


def frames_dir(scale):
    suffix = '' if scale == 100 else f'_{scale}pct'
    return WORK / f'ep03_eevee_fast_frames{suffix}'


def path_for(frame, scale):
    return frames_dir(scale) / f'f{frame:04d}.png'


def complete(frame, scale):
    # A killed Blender process must never poison a resume or an encode.
    p = path_for(frame, scale)
    try:
        if p.stat().st_mtime_ns < (p.parent / 'source.txt').stat().st_mtime_ns:
            return False
        with p.open('rb') as fp:
            head = fp.read(24)
            fp.seek(-12, 2)
            return (head[:8] == b'\x89PNG\r\n\x1a\n' and head[12:16] == b'IHDR'
                    and struct.unpack('>II', head[16:24]) == tuple(x*scale//100 for x in SIZE)
                    and fp.read() == b'\x00\x00\x00\x00IEND\xaeB\x60\x82')
    except (OSError, struct.error):
        return False


def room(p):
    # The apartment is a separate set, translated 40 m from the gym. The two
    # locker suites share a solid side wall. The open gym can see through doors.
    if p.y > 25:
        return 'home'
    if p.y < -6.9:
        if 7.35 < p.x < 11.6:
            return 'men'
        if 11.6 < p.x < 16:
            return 'women'
        if -3.4 < p.x < .4 and -10.7 < p.y:
            return 'posing'
    return 'open'


def separate(a, b):
    return ((a == 'home') != (b == 'home') or
            (a != b and a in {'men', 'women', 'posing'} and b in {'men', 'women', 'posing'}))


def clip_polygon(points, distance):
    # Half-space clip, including mirrors crossing an edge or enclosing the whole
    # screen with none of their four corners on-screen.
    result = []
    a, da = points[-1], distance(points[-1])
    for b in points:
        db = distance(b)
        if (da >= 0) != (db >= 0):
            result.append(a.lerp(b, da / (da-db)))
        if db >= 0:
            result.append(b)
        a, da = b, db
    return result


def architectural_blockers(scene, depsgraph):
    # Trace the real evaluated doors/walls (including openings), never their
    # boxes. Exclude glass and anything that moves so actors cannot flicker RT.
    from mathutils.bvhtree import BVHTree
    parts = ('wall','door','partition','ceiling','floor','shelf','shelves','cabinet','locker','panel')
    transparent = ('glass','frost','clear','mirror','glow','diffuser','curtain','acrylic')
    vertices, faces = [], []
    for o in scene.objects:
        name = o.name.lower()
        if (o.type != 'MESH' or o.hide_render or max(o.dimensions) < .35 or
                not any(p in name for p in parts) or any(p in name for p in transparent)):
            continue
        ancestor = o
        while ancestor and not (ancestor.animation_data or ancestor.constraints or ancestor.type == 'ARMATURE'):
            ancestor = ancestor.parent
        if ancestor is not None:
            continue
        ob = o.evaluated_get(depsgraph); mesh = ob.data
        if not mesh.polygons:
            continue
        solid = set()
        for i, mat in enumerate(mesh.materials):
            if not mat or any(p in mat.name.lower() for p in transparent):
                continue
            nodes = mat.node_tree.nodes if mat.node_tree else ()
            if any(n.type in ('BSDF_GLASS','BSDF_TRANSPARENT','BSDF_REFRACTION') or
                   (n.type == 'BSDF_PRINCIPLED' and (n.inputs['Alpha'].is_linked or n.inputs['Alpha'].default_value < .99 or
                    n.inputs['Transmission Weight'].is_linked or n.inputs['Transmission Weight'].default_value > .01)) for n in nodes):
                continue
            solid.add(i)
        if solid:
            offset = len(vertices); mw = ob.matrix_world
            vertices.extend(mw @ v.co for v in mesh.vertices)
            faces.extend(tuple(offset+i for i in face.vertices) for face in mesh.polygons if face.material_index in solid)
    return BVHTree.FromPolygons(vertices,faces)


def aperture_visible(tree, eye, poly):
    # Sample the *clipped aperture*, including its boundary, rather than a grid
    # over the screen: even the sliver of full-length mirror in F150 gets tested.
    center = sum(poly[1:],poly[0].copy()) / len(poly)
    def clear(p):
        ray = p-eye
        return tree.ray_cast(eye,ray.normalized(),max(0,ray.length-.04))[0] is None
    if clear(center):
        return True
    for i,p in enumerate(poly):
        for j in range(8):
            edge = p.lerp(poly[i-1],j/8)
            if any(clear(center.lerp(edge,k)) for k in (1.,.8,.6,.4,.2)):
                return True
    return False


class ShotLighting:
    def __init__(self, scene):
        import bpy
        from mathutils import Vector
        self.scene = scene
        self.lights, self.probes, self.rects = [], [], []
        for o in scene.objects:
            if o.hide_render:
                continue
            loc = o.matrix_world.translation.copy()
            if o.type == 'LIGHT':
                # Suites and ceiling spots share datablocks; otherwise changing
                # one actual fixture changes several others, even across walls.
                if o.data.users > 1:
                    o.data = o.data.copy()
                self.lights.append((o, loc, room(loc), o.data.energy, o.data.use_shadow))
            elif o.type == 'LIGHT_PROBE':
                self.probes.append((o, room(loc)))
                if o.data.type == 'PLANE':
                    mw = o.matrix_world.copy()
                    normal = mw.to_3x3().inverted().transposed() @ Vector((0,0,1))
                    corners = [mw @ Vector((x,y,0)) for x,y in ((-1,-1),(1,-1),(1,1),(-1,1))]
                    self.rects.append((o.name,room(loc),loc,normal,corners))
        if not PRIMARY <= {o.name for o,*_ in self.lights}:
            raise RuntimeError('EP03 primary area lights are missing or disabled')
        self.blockers = architectural_blockers(scene, bpy.context.evaluated_depsgraph_get())
        self.home_geo = [bpy.data.collections[n] for n in ('OR','EP03_FridgeInterior')]
        # These fixed gym-only groups cannot be seen from the separate apartment.
        # Never hide SET: it contains the four protected lights.
        self.gym_geo = [c for c in bpy.data.collections if not c.hide_render and
                        (c.name.startswith(('DETAIL','Annex - ')) or c.name in
                         {'Extra Gym Equipment','Right Side Equipment','Gym Doors','Reel gym fixtures'})
                        and not any(n in c.all_objects for n in PRIMARY)]
        self.cut = None
        self.keys = {}

    def visible_planes(self, cam):
        mw = cam.matrix_world.normalized(); inv = mw.inverted(); eye = mw.translation
        fr = cam.data.view_frame(scene=self.scene)
        xs, ys = zip(*[(p.x/-p.z, p.y/-p.z) for p in fr]); l,r,b,t = min(xs),max(xs),min(ys),max(ys)
        planes = (lambda p: -p.z-cam.data.clip_start, lambda p: cam.data.clip_end+p.z,
                  lambda p: p.x+l*p.z, lambda p: -r*p.z-p.x,
                  lambda p: p.y+b*p.z, lambda p: -t*p.z-p.y)
        visible = []
        for name, zone, center, normal, corners in self.rects:
            if separate(room(eye),zone) or (eye-center).dot(normal) <= 0:
                continue
            poly = [inv @ p for p in corners]
            for plane in planes:
                poly = clip_polygon(poly, plane)
                if not poly:
                    break
            if poly and aperture_visible(self.blockers, eye, [mw @ p for p in poly]):
                visible.append(name)
        return tuple(visible)

    def choose_keys(self, cam):
        from mathutils import Vector
        eye = cam.matrix_world.translation
        focus = eye + cam.matrix_world.to_quaternion() @ Vector((0,0,-1.8))
        zone = room(eye)
        near = sorted((min((pos-eye).length_squared,(pos-focus).length_squared),o.name,energy,shadow)
                      for o,pos,z,energy,shadow in self.lights if o.data.type != 'SUN' and energy > 0
                      and o.name not in PRIMARY and z == zone)
        keys = {row[1] for row in near[:4]}
        # Up to two nearby high-power practicals (e.g. the 630 W locker key)
        # also need shadows to keep their light from crossing the partition.
        keys.update(name for _,name in sorted((-power,n) for dist,n,power,casts in near
                    if dist < 12.25 and casts and power >= 600 and n not in keys)[:2])
        return zone, PRIMARY | keys

    def apply(self, camera, mirrors):
        s = self.scene
        zone, keys = self.keys[camera]
        if self.cut != camera:
            for c in self.home_geo:
                c.hide_render = zone != 'home'
            for c in self.gym_geo:
                c.hide_render = zone == 'home'
            for o,_,z,power,shadow in self.lights:
                key = o.name in keys
                o.hide_render = not key and o.data.type != 'SUN' and separate(zone,z)
                o.data.use_shadow = key
                # Work from the authored power on EVERY cut; never compound dimming.
                o.data.energy = power if key or o.data.type == 'SUN' else power*.45
            s.view_settings.exposure = CUT_EXPOSURE.get(camera,-.45)
            self.cut = camera
        s.eevee.use_raytracing = bool(mirrors)
        for o,z in self.probes:
            # Local baked volumes still light diffuse surfaces without ray tracing.
            active = (o.name in mirrors if o.data.type == 'PLANE' else
                      z == zone and z != 'open' and (o.data.type == 'VOLUME' or bool(mirrors)))
            if o.hide_render == active:
                o.hide_render = not active
        print(f'EP03 shot={camera} zone={zone} shadows={sorted(keys)} mirrors={mirrors}', flush=True)


def render(frames, scale, time_stills=False):
    import bpy
    import gpu
    scene = bpy.context.scene
    if (scene.frame_start, scene.frame_end, scene.render.fps) != (1, TOTAL, 30):
        raise ValueError('Expected the 735-frame, 30 fps EP03 camera timeline')
    scene.render.resolution_x, scene.render.resolution_y = SIZE
    scene.render.resolution_percentage = scale
    scene.render.image_settings.file_format = 'PNG'
    scene.render.image_settings.color_mode = 'RGB'
    scene.render.image_settings.color_depth = '8'
    scene.render.image_settings.compression = 15
    scene.render.use_file_extension = True
    scene.render.use_persistent_data = scene.render.use_simplify = True
    scene.render.use_motion_blur = False
    scene.render.simplify_subdivision_render = 2
    ee = scene.eevee
    ee.use_shadows, ee.ray_tracing_method = True, 'SCREEN'
    ee.taa_render_samples, ee.shadow_pool_size, ee.shadow_resolution_scale = 8, '512', .25
    ee.shadow_ray_count, ee.shadow_step_count = 1, 4
    setup = ShotLighting(scene)
    todo = [f for f in frames if not complete(f,scale)]
    cuts = sorted((m.frame,m.camera.name) for m in scene.timeline_markers if m.camera)
    for (start,name), stop in zip(cuts,[f for f,_ in cuts[1:]]+[TOTAL+1]):
        if any(start <= f < stop for f in todo):
            # Same four fixtures for a given cut, including partial/resumed runs.
            scene.frame_set((start+stop-1)//2)
            setup.keys[name] = setup.choose_keys(scene.camera)
    plan = []
    for f in todo:
        scene.frame_set(f)
        plan.append((f,scene.camera.name,setup.visible_planes(scene.camera)))
    pid = os.getpid()
    scene.render.filepath = str(frames_dir(scale) / f'.w{pid}_####')
    scene.render.use_overwrite = True
    scene.render.use_placeholder = False
    print(f'EP03 pid={pid} frames={len(todo)}', flush=True)
    last = 0.0
    def written(s):
        nonlocal last
        f = s.frame_current
        Path(s.render.frame_path(frame=f)).replace(path_for(f,scale))
        now = time.perf_counter()
        print(f'EP03 frame={f} camera={s.camera.name} seconds={now-last:.3f} epoch={time.time():.3f}', flush=True)
        last = now

    bpy.app.handlers.render_write.append(written)
    try:
        # A single native animation call per uninterrupted run keeps EEVEE's
        # render resources alive between frames; PNGs become resumable one at a time.
        for (_,camera,mirrors), group in groupby(enumerate(plan),lambda x:(x[1][0]-x[0],*x[1][1:])):
            seq = [row[0] for _,row in group]
            scene.frame_set(seq[0]); setup.apply(camera,mirrors)
            if time_stills:
                t0 = time.perf_counter()
                if bpy.ops.render.render(write_still=False) != {'FINISHED'}:
                    raise RuntimeError('EEVEE full-resolution warm-up failed')
                print(f'EP03 warmup={time.perf_counter()-t0:.3f}s', flush=True)
                time_stills = False
            scene.frame_start, scene.frame_end, scene.frame_step = seq[0], seq[-1], 1
            last = time.perf_counter()
            print(f'EP03 run={seq[0]}:{seq[-1]} epoch={time.time():.3f}', flush=True)
            if bpy.ops.render.render(animation=True) != {'FINISHED'} or not all(complete(f,scale) for f in seq):
                raise RuntimeError(f'Incomplete EEVEE render: {seq[0]}..{seq[-1]}')
    finally:
        bpy.app.handlers.render_write.remove(written)
    if todo:
        print(f'EP03 device={gpu.platform.renderer_get()} backend={gpu.platform.backend_type_get()}', flush=True)


def blender_command():
    exe = os.environ.get('BLENDER_EXE') or shutil.which('blender')
    if not exe:
        exe = r'C:\Program Files\Blender Foundation\Blender 5.2\blender.exe'
    return [exe, '-b', '--factory-startup']


def run(args):
    start = time.perf_counter()
    frames = sorted(set(args.frames)) if args.frames else list(range(args.start or 1, (args.end or TOTAL)+1))
    folder = frames_dir(args.scale)
    folder.mkdir(parents=True, exist_ok=True)
    # Invalidate PNGs and baked copy if the source or renderer subsequently changes.
    source_stat = SOURCE.stat()
    fingerprint = f'{source_stat.st_size}:{source_stat.st_mtime_ns}:lights{LIGHTING_REV}'
    stamp = folder / 'source.txt'
    signature = f'{fingerprint}:render{RENDER_REV}'
    if not stamp.is_file() or stamp.read_text() != signature:
        stamp.write_text(signature)
    todo = [f for f in frames if not complete(f, args.scale)]
    if todo:
        logs = WORK / 'ep03_eevee_logs' / datetime.now().strftime('%Y%m%d_%H%M%S_%f')
        logs.mkdir(parents=True)
        print(f'EP03 {len(todo)} frames pending; logs: {logs}', flush=True)
        blender = blender_command()
        script = ['--python-exit-code', '1', '-P', str(SCRIPT), '--']
        bake_stamp = BAKED.with_suffix('.stamp')
        if not (BAKED.is_file() and bake_stamp.is_file() and bake_stamp.read_text() == fingerprint):
            with (logs / 'bake.log').open('wb') as log:
                subprocess.run([*blender, str(SOURCE), *script, '--prepare'], stdout=log,
                               stderr=subprocess.STDOUT, check=True)
            bake_stamp.write_text(fingerprint)
        n = min(args.workers, len(todo))
        workers = []
        with ExitStack() as stack:
            for i in range(n):
                shard = todo[i*len(todo)//n:(i+1)*len(todo)//n]
                logpath = logs / f'w{i+1}.log'
                log = stack.enter_context(logpath.open('wb'))
                cmd = [*blender, '-t', str(max(1, (os.cpu_count() or n)//n)), str(BAKED),
                       *script, '--worker', '--scale', str(args.scale), '--frames', *map(str, shard)]
                if args.time_stills:
                    cmd.append('--time-stills')
                proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT)
                workers.append((proc, logpath))
                print(f'EP03 worker {i+1}: pid={proc.pid}, {len(shard)} frames, first={shard[0]}', flush=True)
            failures = [(str(p), rc) for proc, p in workers if (rc := proc.wait()) != 0]
        if failures:
            raise RuntimeError(f'Blender workers failed: {failures}. Completed PNGs are resumable.')
    missing = [f for f in frames if not complete(f, args.scale)]
    if missing:
        raise RuntimeError(f'Missing/incomplete PNG: {missing[:10]}')
    if not args.frames and frames[0] == 1 and frames[-1] == TOTAL:
        movie = WORK / ('ep03_eevee.mp4' if args.scale == 100 else f'ep03_eevee_{args.scale}pct.mp4')
        tmp = movie.with_suffix('.partial.mp4')
        subprocess.run(['ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-framerate', '30',
                        '-start_number', '1', '-i', str(folder / 'f%04d.png'), '-frames:v', str(TOTAL),
                        '-vf', 'pad=ceil(iw/2)*2:ceil(ih/2)*2', '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
                        '-crf', '18', '-movflags', '+faststart', str(tmp)], check=True)
        tmp.replace(movie)
    print(f'EP03 completed: {len(todo)} rendered, {len(frames)-len(todo)} reused, {time.perf_counter()-start:.2f}s', flush=True)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--workers', type=int, default=4)
    p.add_argument('--scale', type=int, default=100, help='resolution percentage (1..100)')
    p.add_argument('--start', type=int, help='first frame (inclusive)')
    p.add_argument('--end', type=int, help='last frame (inclusive)')
    p.add_argument('--frames', type=int, nargs='+', help='specific stills; no video encode')
    p.add_argument('--time-stills', action='store_true', help='prime shaders before timing explicit stills')
    p.add_argument('--prepare', action='store_true', help=argparse.SUPPRESS)
    p.add_argument('--worker', action='store_true', help=argparse.SUPPRESS)
    a = p.parse_args(sys.argv[sys.argv.index('--')+1:] if '--' in sys.argv else sys.argv[1:])
    if a.workers < 1 or not 1 <= a.scale <= 100:
        p.error('workers must be positive and scale must be 1..100')
    if a.frames and (a.start is not None or a.end is not None):
        p.error('use either --frames or --start/--end')
    if a.time_stills and not a.frames:
        p.error('--time-stills requires --frames')
    if any(not 1 <= f <= TOTAL for f in (a.frames or []) + [x for x in (a.start,a.end) if x is not None]):
        p.error(f'frames must be 1..{TOTAL}')
    if a.start and a.end and a.start > a.end:
        p.error('start must not exceed end')
    if a.prepare:
        prepare()
    elif a.worker:
        render(a.frames, a.scale, a.time_stills)
    else:
        run(a)


if __name__ == '__main__':
    main()
