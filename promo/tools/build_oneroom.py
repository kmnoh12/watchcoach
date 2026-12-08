"""Build and render the WatchCoach one-room set with Blender 5.2 in background mode."""
import math
from pathlib import Path

import bpy
from mathutils import Vector

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "work"
BLEND = ROOT / "promo/scenes/scene_oneroom.blend"
bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
scene.unit_settings.system = "METRIC"
scene.render.engine = "BLENDER_EEVEE"
scene.eevee.taa_render_samples = 16
scene.view_settings.view_transform = "AgX"
scene.render.resolution_percentage = 100
scene.render.image_settings.file_format = "PNG"
bpy.context.preferences.filepaths.save_version = 0


def group(name):
    collection = bpy.data.collections.new(name)
    scene.collection.children.link(collection)
    return collection


def finish(obj, name, material, collection, bevel=0):
    obj.name = name
    for previous in list(obj.users_collection):
        previous.objects.unlink(obj)
    collection.objects.link(obj)
    if material:
        obj.data.materials.append(material)
    if bevel:
        modifier = obj.modifiers.new("Soft edges", "BEVEL")
        modifier.width = bevel
        modifier.segments = 3
        obj.modifiers.new("Face normals", "WEIGHTED_NORMAL")
    return obj


def paint(name, value, rough=.65, metal=0, glow=0):
    mat = bpy.data.materials.new(name)
    rgb = [int(value[i:i+2], 16)/255 for i in (0, 2, 4)]
    rgba = [((v+.055)/1.055)**2.4 if v>.04045 else v/12.92 for v in rgb] + [1]
    mat.diffuse_color = rgba
    shader = mat.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Base Color"].default_value = rgba
    shader.inputs["Roughness"].default_value = rough
    shader.inputs["Metallic"].default_value = metal
    shader.inputs["Emission Color"].default_value = rgba
    shader.inputs["Emission Strength"].default_value = glow
    return mat


def box(name, at, dims, material, collection, bevel=.008):
    bpy.ops.mesh.primitive_cube_add(size=1, location=at)
    obj = bpy.context.object
    for vertex in obj.data.vertices:
        for axis, size in enumerate(dims):
            vertex.co[axis] *= size
    return finish(obj, name, material, collection, bevel)


def cone(name, at, bottom, top, height, material, collection):
    bpy.ops.mesh.primitive_cone_add(vertices=24, radius1=bottom, radius2=top,
                                    depth=height, location=at)
    return finish(bpy.context.object, name, material, collection, .002)


ivory = paint("Warm porcelain", "f6ead5")
cream = paint("Oat plaster", "e6d6b8")
sage = paint("Celadon plaster", "a7c0af")
green = paint("Deep jade", "38655c")
mint = paint("Sea glass", "82aa98")
oak = paint("Honey oak", "bd8759")
walnut = paint("Smoked oak", "785342")
ink = paint("Ink", "303e42")
clay = paint("Persimmon", "d26f50")
peach = paint("Apricot", "ebb38c")
gold = paint("Marigold", "d6a04e")
sky = paint("Morning sky", "a8d3d8", glow=.55)
metal = paint("Brushed steel", "b0bcba", .32, .66)
mirror = paint("Silvered glass", "bbd5d5", .18, .54)
linen = paint("Linen", "eee2c8")
striped = paint("Woven jade", "558e81")
room = group("Room_Structure")
cut = group("Cutaway_Walls")
bed = group("Bed_Zone")
desk = group("Desk_Zone")
entry = group("Entrance_Storage")
kitchen = group("Kitchenette")
studio = group("Lighting_and_Cameras")
box("Floor slab", (0,0,-.095),(4,4.8,.16),walnut,room,.028)
woods = [paint("Maple %d"%i,c) for i,c in enumerate(["dec49e","e4cba8","d7ba96"])]
for row in range(20):
    y = -2.4 + .24*(row+.5)
    seams = [-2, -.85 + (row%3)*.43, 1.0 + (row%3)*.24, 2]
    for i,(a,b) in enumerate(zip(seams,seams[1:])):
        box("Maple board",((a+b)/2,y,-.0075),(b-a-.002,.238,.015),woods[(row+i)%3],room,.001)
box("West wall",(-1.95,0,1.25),(.1,4.6,2.5),sage,room,.003)
# Build around a real window opening.
for name,x,z,w,h in [("Sill wall",0,.56,4,1.12),("Lintel",0,2.35,4,.30),
                      ("Left pier",-1.82,1.66,.36,1.08),("Right pier",1.015,1.66,1.97,1.08)]:
    box(name,(x,2.35,z),(w,.1,h),cream,room,.001)
box("West skirting",(-1.885,0,.052),(.03,4.6,.104),ivory,room)
box("North skirting",(0,2.285,.052),(3.8,.03,.104),ivory,room)
box("Daylight pane",(-.805,2.38,1.66),(1.67,.018,1.08),sky,room)
for x in (-1.62,-.805,.01):
    box("Window sash",(x,2.32,1.66),(.043,.06,1.08),ivory,room)
for z in (1.14,1.68,2.18):
    box("Window rail",(-.805,2.32,z),(1.67,.06,.04),ivory,room)
box("Window ledge",(-.805,2.245,1.105),(1.82,.21,.055),oak,room)
for i in range(5):
    box("Bamboo blind",(-.805,2.255,2.17-i*.038),(1.74,.04,.029),woods[i%3],room,.004)
for x in (-1.4,-.21):
    box("Blind tape",(x,2.228,2.096),(.012,.008,.18),linen,room,.001)
for name,at,dims in [("East enclosure",(1.95,0,1.25),(.1,4.6,2.5)),
                     ("South enclosure",(0,-2.35,1.25),(4,.1,2.5)),
                     ("Ceiling",(0,0,2.55),(4,4.8,.1))]:
    box(name,at,dims,cream,cut)
cut.hide_viewport = cut.hide_render = True

# Bedding has rounded, stepped hems and a turned-down cuff.
box("Mattress",(-1.13,1.16,.35),(1.12,2.03,.22),linen,bed,.085)
box("Quilt",(-1.13,.92,.47),(1.16,1.59,.145),striped,bed,.068)
box("Turned cuff",(-1.13,1.62,.54),(1.14,.19,.07),mint,bed,.032)
for y in (.27,.31,.38):
    box("Woven hem stripe",(-1.13,y,.543),(1.04,.015,.004),linen,bed,.002)
box("Pillow",(-1.13,1.94,.525),(.80,.39,.14),ivory,bed,.068)
box("Runner",(-.16,.67,.009),(.64,1.66,.018),peach,bed,.009)
for y in (-.084,-.04,1.38,1.424):
    box("Runner woven edge",(-.16,y,.019),(.615,.018,.003),clay,bed,.001)

def aim(obj, target):
    obj.rotation_euler = (Vector(target)-obj.location).to_track_quat("-Z","Y").to_euler()


def camera(name, at, target, ortho=None):
    data = bpy.data.cameras.new(name)
    obj = bpy.data.objects.new(name,data)
    studio.objects.link(obj)
    obj.location = at
    aim(obj,target)
    if ortho:
        data.type = "ORTHO"
        data.ortho_scale = ortho
    else:
        data.lens = 41
    return obj


def light(name, at, target, power, size, color):
    data = bpy.data.lights.new(name,"AREA")
    obj = bpy.data.objects.new(name,data)
    studio.objects.link(obj)
    obj.location = at
    aim(obj,target)
    data.energy, data.shape, data.size, data.color = power,"DISK",size,color


def render_set():
    world = bpy.data.worlds.new("Soft blue-grey surround")
    scene.world = world
    world.color = (.18,.22,.22)
    light("Window daylight",(-.82,2.18,1.9),(0,-1,0),65,1.4,(.85,.94,1))
    light("Warm open-side fill",(1.6,-3.5,5),(-.25,.3,.5),440,4,(1,.86,.73))
    light("Ceiling bounce",(-.7,.1,4.6),(0,0,0),220,3,(1,.93,.82))
    light("Bedside glow",(-.22,1.94,.77),(-.58,1.7,.35),3,.17,(1,.62,.28))
    iso = camera("Cam_Isometric",(6.8,-8.0,6.9),(0,0,.94),7.15)
    reels = camera("Cam_Reels_Bed",(.70,-2.17,1.63),(-.27,.76,.69))
    WORK.mkdir(exist_ok=True)
    for cam,w,h,label in [(iso,1024,1024,"iso"),(reels,720,1280,"reels")]:
        scene.camera = cam
        scene.render.resolution_x,scene.render.resolution_y = w,h
        scene.render.filepath = "//../../work/oneroom_%s_preview.png"%label
        if cam == reels:
            for screen in bpy.data.screens:
                for area in screen.areas:
                    if area.type == "VIEW_3D":
                        area.spaces.active.region_3d.view_perspective = "CAMERA"
            bpy.ops.wm.save_as_mainfile(filepath=str(BLEND),compress=True,relative_remap=False)
        bpy.context.view_layer.update()
        bpy.ops.render.render(write_still=False)
        bpy.data.images["Render Result"].save_render(str(WORK/("oneroom_%s_preview.png"%label)))

def art_face(name, coords, y, mat, collection):
    mesh = bpy.data.meshes.new(name)
    mesh.from_pydata([(x,y,z) for x,z in coords],[],[list(range(len(coords)))])
    obj = bpy.data.objects.new(name,mesh)
    collection.objects.link(obj)
    mesh.materials.append(mat)
    return obj


# A small screen-printed coastal landscape, made of simple flat color fields.
box("Print frame",(.99,2.266,1.73),(.64,.055,.80),walnut,desk,.012)
box("Paper border",(.99,2.233,1.73),(.602,.01,.76),ivory,desk,.002)
box("Apricot sky",(.99,2.224,1.73),(.49,.005,.61),peach,desk,.001)
art_face("Setting sun",[(1.07+.094*math.cos(a*math.tau/32),1.86+.094*math.sin(a*math.tau/32))
                        for a in range(32)],2.219,gold,desk)
for index,(color,points) in enumerate([
        (clay,[(.745,1.68),(.84,1.73),(.96,1.84),(1.06,1.74),(1.235,1.70)]),
        (green,[(.745,1.63),(.89,1.65),(1.02,1.59),(1.16,1.69),(1.235,1.67)]),
        (mint,[(.745,1.50),(.89,1.55),(1.06,1.54),(1.235,1.57)])]):
    art_face("Coastal ridge",[(.745,1.425),(1.235,1.425)]+list(reversed(points)),
             2.216-index*.003,color,desk)

# Shirts hang perpendicular to the rail. Extrude a tapered T silhouette for each one.
for index,material in enumerate([clay,linen,mint]):
    y = -1.44+index*.14
    profile = [(-.066,1.46),(-.18,1.40),(-.236,1.28),(-.158,1.24),
               (-.128,1.29),(-.135,.98),(.135,.98),(.128,1.29),
               (.158,1.24),(.236,1.28),(.18,1.40),(.066,1.46),(0,1.42)]
    verts = [(1.54+x,y+dy,z) for dy in (-.019,.019) for x,z in profile]
    count = len(profile)
    faces = [list(range(count)),list(reversed(range(count,2*count)))]
    faces += [(i,count+i,count+(i+1)%count,(i+1)%count) for i in range(count)]
    mesh = bpy.data.meshes.new("Cotton jersey")
    mesh.from_pydata(verts,[],faces)
    obj = bpy.data.objects.new("Hanging tee",mesh)
    finish(obj,"Hanging tee",material,entry,.009)
    cone("Hanger neck",(1.54,y,1.495),.011,.011,.10,walnut,entry)
for x in (.57,.75):
    box("Slipper sole",(x,-1.86,.037),(.14,.27,.034),linen,entry,.016)
    box("Slipper upper",(x,-1.81,.072),(.137,.148,.061),clay,entry,.029)

# Furniture is described once in metres with Blender's Z-up coordinates.



def panel(name, at, dims, mat, collection, bevel=.01):
    return box(name, at, dims, mat, collection, bevel)


def round_part(name, at, radius, height, mat, collection):
    return cone(name, at, radius, radius, height, mat, collection)


def table(name,x,y,width,depth,height,top,legs,collection):
    panel(name+" top",(x,y,height-.023),(width,depth,.046),top,collection)
    for dx in (-1,1):
        for dy in (-1,1):
            panel(name+" leg",(x+dx*(width/2-.054),y+dy*(depth/2-.054),(height-.046)/2),
                  (.05,.05,height-.046),legs,collection)


panel("Oak bed base",(-1.13,1.16,.12),(1.18,2.08,.24),oak,bed,.025)
panel("Headboard",(-1.13,2.225,.39),(1.20,.064,.78),oak,bed,.028)
table("Nightstand",-.23,2.0,.41,.41,.47,oak,walnut,bed)
round_part("Bed lamp base",(-.23,2,.488),.095,.036,clay,bed)
round_part("Bed lamp stem",(-.23,2,.595),.023,.18,clay,bed)
cone("Pleated bedside shade",(-.23,2,.751),.143,.082,.16,ivory,bed)

table("Writing desk",1.03,1.91,1.43,.64,.75,oak,green,desk)
table("Desk chair",1.04,1.29,.43,.43,.44,mint,oak,desk)
for x in (.875,1.205):
    panel("Chair back upright",(x,1.095,.588),(.039,.042,.30),oak,desk)
panel("Chair backrest",(1.04,1.095,.73),(.435,.048,.19),mint,desk,.023)
panel("Laptop keyboard deck",(.97,1.91,.764),(.44,.275,.028),ink,desk)
panel("Laptop display",(.97,2.045,.907),(.44,.024,.263),ink,desk)
panel("Laptop glass",(.97,2.03,.907),(.407,.005,.229),green,desk,.004)
for row in range(3):
    for col in range(10):
        panel("Laptop key",(.799+col*.037,1.905+row*.030,.780),(.029,.019,.004),mint,desk,.001)
panel("Trackpad",(.97,1.825,.780),(.12,.049,.004),metal,desk,.001)
round_part("Task light foot",(1.53,2.05,.764),.081,.028,gold,desk)
round_part("Task light stem",(1.53,2.05,.94),.014,.33,gold,desk)
panel("Task light arm",(1.485,2.05,1.10),(.11,.024,.02),gold,desk)
cone("Task light shade",(1.435,2.05,1.066),.066,.03,.075,gold,desk)
panel("Power strip",(.54,2.10,.771),(.23,.06,.042),ivory,desk)
for x in (.477,.54,.603):
    round_part("Recessed socket",(x,2.10,.793),.018,.003,ink,desk)

# Open sink rim and recessed basin, with an independent cooktop.
panel("Sink unit",(-1.58,-.68,.405),(.57,1.31,.81),ivory,kitchen,.018)
for y in (-.994,-.362):
    panel("Cabinet door",(-1.281,y,.403),(.023,.61,.72),linen,kitchen)
    panel("Finger pull",(-1.264,y,.68),(.015,.19,.019),walnut,kitchen,.004)
for name,y,depth in [("Cooking counter",-.997,.695),("Counter end",-.088,.127)]:
    panel(name,(-1.575,y,.84),(.62,depth,.06),ivory,kitchen)
for x in (-1.8225,-1.3275):
    panel("Sink rim",(x,-.40,.84),(.125,.501,.06),ivory,kitchen)
panel("Basin floor",(-1.575,-.4,.816),(.37,.50,.012),metal,kitchen)
for x in (-1.755,-1.395):
    panel("Basin side",(x,-.40,.842),(.012,.50,.042),metal,kitchen,.002)
for y in (-.643,-.157):
    panel("Basin lip",(-1.575,y,.842),(.35,.012,.042),metal,kitchen,.002)
round_part("Tap riser",(-1.819,-.40,.976),.018,.212,metal,kitchen)
panel("Tap spout",(-1.753,-.4,1.073),(.154,.036,.036),metal,kitchen)
panel("Induction hob",(-1.555,-.997,.887),(.405,.47,.034),ink,kitchen,.016)
round_part("Burner ring",(-1.555,-1.012,.905),.14,.004,metal,kitchen)
round_part("Ceramic centre",(-1.555,-1.012,.908),.132,.003,ink,kitchen)
panel("Refrigerator",(-1.58,-1.75,.55),(.56,.66,1.1),mint,kitchen,.033)
for z,h in ((.365,.69),(.91,.34)):
    panel("Fridge door",(-1.282,-1.75,z),(.044,.647,h),mint,kitchen,.016)
    panel("Fridge handle",(-1.248,-1.97,z+.08),(.026,.029,.13),ivory,kitchen)
for y in (-1.66,-1.82):
    round_part("Water bottle",(-1.60,y,1.21),.041,.22,sky,kitchen)
    cone("Bottle shoulder",(-1.60,y,1.333),.041,.021,.026,sky,kitchen)
    round_part("Bottle cap",(-1.60,y,1.356),.022,.02,green,kitchen)
    round_part("Bottle paper band",(-1.60,y,1.21),.042,.069,ivory,kitchen)

# Low shoe bench doubles as the base for the rail.
table("Rack shelf",1.54,-1.32,.52,.98,.20,oak,green,entry)
for y in (-1.76,-.88):
    panel("Rack upright",(1.54,y,.872),(.036,.036,1.344),green,entry)
panel("Clothes rail",(1.54,-1.32,1.55),(.036,.92,.035),green,entry)
panel("Entry mat",(.66,-1.86,.01),(.79,.61,.02),green,entry,.01)
panel("Mirror surround",(-1.874,.55,1.32),(.048,.53,1.44),oak,entry,.02)
panel("Mirror glass",(-1.846,.55,1.32),(.01,.478,1.38),mirror,entry,.004)
# Open bins use ring geometry, leaving a visible dark interior.
def vessel(name,x,y,h,r,material,collection):
    verts = []
    n = 20
    for radius,z in [(r*.84,0),(r,h),(r-.014,h),(r*.84-.014,.018)]:
        verts += [(x+radius*math.cos(i*math.tau/n),y+radius*math.sin(i*math.tau/n),z)
                  for i in range(n)]
    faces = [list(reversed(range(n))),list(range(3*n,4*n))]
    for ring in range(3):
        for i in range(n):
            j = (i+1)%n
            faces.append((ring*n+i,ring*n+j,(ring+1)*n+j,(ring+1)*n+i))
    mesh = bpy.data.meshes.new(name)
    mesh.from_pydata(verts,[],faces)
    obj = bpy.data.objects.new(name,mesh)
    finish(obj,name,material,collection,.002)


vessel("Canvas laundry hamper",1.55,-.45,.51,.204,linen,entry)
vessel("Desk wastebasket",1.71,1.27,.28,.114,green,desk)

render_set()


