"""Build the furnished studio and its three camera plates. Run with Blender 5.2 -b -P."""
import math
import os
import random
import shutil
import subprocess
from pathlib import Path

import bpy
from mathutils import Vector

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "work"
WORK.mkdir(exist_ok=True)
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.context.preferences.filepaths.save_version = 0
scene = bpy.context.scene
scene.unit_settings.system = "METRIC"
scene.render.engine = "BLENDER_EEVEE"
scene.view_settings.view_transform = "AgX"
scene.eevee.taa_render_samples = 64
scene.eevee.use_raytracing = True
scene.view_settings.exposure = -.24
random.seed(54)
pi = math.pi
sin, cos = math.sin, math.cos

def group(name):
    global zone
    zone = bpy.data.collections.new(name)
    scene.collection.children.link(zone)
    return zone

def place(obj, name, mat=None):
    obj.name = name
    for col in list(obj.users_collection):
        col.objects.unlink(obj)
    zone.objects.link(obj)
    if mat:
        obj.data.materials.append(mat)
    return obj

def rgb(hexcode):
    return tuple(((int(hexcode[i:i+2],16)/255+.055)/1.055)**2.4 for i in (0,2,4))

def paint(name, color, rough=.52, metal=0, glow=0):
    m = bpy.data.materials.new(name)
    m.diffuse_color = (*rgb(color),1)
    p = m.node_tree.nodes.get("Principled BSDF")
    for key,val in [("Base Color",m.diffuse_color),("Metallic",metal),("Roughness",rough),
                    ("Emission Color",m.diffuse_color),("Emission Strength",glow)]:
        p.inputs[key].default_value = val
    return m

def grain(m, scale, dark, pale, bump=.002):
    tree = m.node_tree
    node, link = tree.nodes.new, tree.links.new
    coord = node("ShaderNodeTexCoord")
    vec = node("ShaderNodeVectorMath")
    vec.operation = 'MULTIPLY'
    vec.inputs[1].default_value = scale
    link(coord.outputs["Generated"],vec.inputs[0])
    n = node("ShaderNodeTexNoise")
    n.inputs["Scale"].default_value = 1
    n.inputs["Detail"].default_value = 3
    link(vec.outputs[0],n.inputs["Vector"])
    ramp = node("ShaderNodeValToRGB")
    for e,c in zip(ramp.color_ramp.elements,(dark,pale)):
        e.color = (*rgb(c),1)
    link(n.outputs["Fac"],ramp.inputs[0])
    p = tree.nodes.get("Principled BSDF")
    link(ramp.outputs[0],p.inputs["Base Color"])
    b = node("ShaderNodeBump")
    b.inputs["Strength"].default_value = .16
    b.inputs["Distance"].default_value = bump
    link(n.outputs["Fac"],b.inputs["Height"])
    link(b.outputs[0],p.inputs["Normal"])

white=paint("Warm enamel","eeeae2",.32)
paper=paint("Ivory wallpaper","e8e5db")
trim=paint("PVC","f8f6ed",.37)
coal=paint("Graphite","303538")
black=paint("Smoked glass","202d32",.16,.23)
steel=paint("Brushed nickel","acb5b5",.26,.72)
tile=paint("Glazed warm grey","d6d5cc",.26)
grout=paint("Cement grout","adaea6")
entry_tile=paint("Slate entry tile","858b89",.68)
oak=paint("Ash veneer","be9970")
grain(oak,(5,68,40),"a77e59","e4c6a1")
sage=paint("Celadon","7b9c92")
navy=paint("Indigo chambray","435c71")
linen=paint("Flax","ede5d3")
rust=paint("Burnt orange","bb6945")
mustard=paint("Ochre","d4a14f")
teal=paint("Deep teal","356b6b")
blue=paint("Blue grey","92adba")
led=paint("LED diffuser","fff1d8",.35,0,2.1)
sky=paint("Clouded afternoon","c6e0eb",.7,0,.80)
card=paint("Corrugated kraft","b18d66")
for m,a,b in [(linen,"cfc7b5","fff9e9"),(navy,"354f62","59788b"),(paper,"dedbd2","f2efe5")]:
    grain(m,(320,340,260),a,b,.0006)

def box(name,at,dims,mat,bevel=.004):
    bpy.ops.mesh.primitive_cube_add(size=1,location=at)
    obj=bpy.context.object
    for v in obj.data.vertices:
        for i,s in enumerate(dims):
            v.co[i]*=s
    if bevel:
        mod=obj.modifiers.new("Edge radius","BEVEL")
        mod.width=bevel
        mod.segments=3
        obj.modifiers.new("Normals","WEIGHTED_NORMAL")
    return place(obj,name,mat)

def cylinder(name,at,r,h,mat,axis="Z",top=None):
    bpy.ops.mesh.primitive_cone_add(vertices=48,radius1=r,radius2=r if top is None else top,
        depth=h,location=at,rotation=(pi/2 if axis=="Y" else 0,pi/2 if axis=="X" else 0,0))
    o=place(bpy.context.object,name,mat)
    for f in o.data.polygons:
        f.use_smooth=len(f.vertices)==4
    return o

def oval(name,at,dims,mat):
    bpy.ops.mesh.primitive_uv_sphere_add(segments=36,ring_count=20,location=at)
    o=place(bpy.context.object,name,mat)
    o.scale=tuple(v/2 for v in dims)
    for f in o.data.polygons:
        f.use_smooth=True
    return o

def wire(name,pts,r,mat,soft=True):
    c=bpy.data.curves.new(name,'CURVE')
    c.dimensions='3D'
    c.bevel_depth=r
    c.bevel_resolution=3
    s=c.splines.new('BEZIER' if soft else 'POLY')
    if soft:
        s.bezier_points.add(len(pts)-1)
        for p,xyz in zip(s.bezier_points,pts):
            p.co=xyz
            p.handle_left_type=p.handle_right_type='AUTO'
    else:
        s.points.add(len(pts)-1)
        for p,xyz in zip(s.points,pts):
            p.co=(*xyz,1)
    o=bpy.data.objects.new(name,c)
    return place(o,name,mat)

font=bpy.data.fonts.load(str(Path(os.environ.get("WINDIR","C:/Windows"))/"Fonts/malgun.ttf"))
def label(body,at,size,mat,wall=0):
    c=bpy.data.curves.new(body,'FONT')
    c.body, c.font,c.size=body,font,size
    o=place(bpy.data.objects.new(body,c),body,mat)
    o.rotation_euler=(pi/2,0,wall)
    o.location=at
    return o

# Keep CAD dimensions in the scene's metre coordinate system.
parts=[]
cad_mats={}
def cad(name,at,dims,mat,edge=.008,cut=""):
    key=f"p{len(parts):03d}_{name}"
    cad_mats[key]=(mat,zone)
    size=",".join(map(str,dims))
    pos=",".join(map(str,at))
    expr=f"box({size})"
    if edge:
        expr+=f" | bevel(all,{edge},1)"
    if cut:
        expr+=" | "+cut
    color=",".join(f"{c:.4f}" for c in mat.diffuse_color[:3])
    parts.append(f'{key} = {expr} | move({pos}) | mat("m{len(parts)}",color=({color}))')

group("01 | Shell and oak flooring")
box("Subfloor",(0,0,-.13),(3.30,5.4,.1),grout)
woods=[]
for i,(a,b) in enumerate([("bc9e7e","e2c9aa"),("c4a689","e5d1b6"),("bfa386","e1cbb1")]):
    m=paint("Vinyl oak "+str(i),a)
    grain(m,(15,2,8),a,b)
    woods.append(m)
for i in range(20):
    x=-1.55+(i+.5)*.155
    start=-1.84 if 5<=i<=12 else -2.6
    y=start
    end=y+.45+(i%4)*.24
    while y<2.599:
        end=min(end,2.6)
        box("Staggered vinyl plank",(x,(y+end)/2,-.04),(.1546,end-y-.0008,.08),random.choice(woods),.0005)
        y,end=end,end+1.18
for i in range(4):
    for j in range(3):
        box("Entry porcelain",(-.775+(i+.5)*.31,-2.6+(j+.5)*.76/3,-.072),(.308,.251,.016),entry_tile,.001)
box("Entry threshold",(-.155,-1.845,-.032),(1.24,.022,.07),steel)
for name,x in [("West • kitchen",-1.6),("East • entry",1.6)]:
    group(name)
    box("Wallpaper",(x,0,1.17),(.1,5.2,2.46),paper)
    box("White skirting",(x+(.06 if x<0 else -.06),0,.045),(.022,5.19,.09),trim)
group("South • entrance wall")
box("Entrance enclosure",(0,-2.65,1.17),(3.3,.1,2.46),paper)
group("Ceiling")
box("Plaster ceiling",(0,0,2.45),(3.3,5.4,.1),trim)
box("LED frame",(0,-.05,2.38),(.55,.82,.04),white)
box("LED diffuser",(0,-.05,2.354),(.515,.785,.014),led)
group("North • sash and street view")
for x,z,w,h in [(0,.47,3.3,.94),(0,2.28,3.3,.24),(-1.48,1.55,.34,1.22),(1.16,1.55,.98,1.22)]:
    box("Window reveal",(x,2.65,z),(w,.1,h),paper)
box("Window board",(-.32,2.54,.94),(2.08,.18,.04),trim)
def gym_sky_material():
    m=bpy.data.materials.new("D4win_SkyBackdrop")
    m.use_nodes=True
    tree=m.node_tree
    bsdf=tree.nodes.get("Principled BSDF")
    bsdf.inputs["Base Color"].default_value=(0.0,0.0,0.0,1.0)
    bsdf.inputs["Roughness"].default_value=1.0
    bsdf.inputs["Specular IOR Level"].default_value=0.0
    bsdf.inputs["Emission Strength"].default_value=1.85
    geom=tree.nodes.new("ShaderNodeNewGeometry")
    sep=tree.nodes.new("ShaderNodeSeparateXYZ")
    mr_z=tree.nodes.new("ShaderNodeMapRange")
    mr_z.inputs["From Min"].default_value=-5.0
    mr_z.inputs["From Max"].default_value=2.5
    mr_z.inputs["To Min"].default_value=0.0
    mr_z.inputs["To Max"].default_value=1.0
    ramp=tree.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].position=0.0
    ramp.color_ramp.elements[0].color=(0.91,0.94,0.97,1.0)
    ramp.color_ramp.elements[1].position=1.0
    ramp.color_ramp.elements[1].color=(0.48,0.70,0.94,1.0)
    mid=ramp.color_ramp.elements.new(0.38)
    mid.color=(0.70,0.83,0.96,1.0)
    vmul=tree.nodes.new("ShaderNodeVectorMath")
    vmul.operation="MULTIPLY"
    vmul.inputs[1].default_value=(0.12,0.022,0.38)
    noise=tree.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value=1.05
    noise.inputs["Detail"].default_value=5.0
    noise.inputs["Roughness"].default_value=0.56
    mr_c=tree.nodes.new("ShaderNodeMapRange")
    mr_c.inputs["From Min"].default_value=0.44
    mr_c.inputs["From Max"].default_value=0.72
    mr_c.inputs["To Min"].default_value=0.0
    mr_c.inputs["To Max"].default_value=0.72
    mix=tree.nodes.new("ShaderNodeMix")
    mix.data_type="RGBA"
    mix.inputs[7].default_value=(0.98,0.99,1.0,1.0)
    tree.links.new(geom.outputs["Position"],sep.inputs["Vector"])
    tree.links.new(sep.outputs["Z"],mr_z.inputs["Value"])
    tree.links.new(mr_z.outputs["Result"],ramp.inputs["Fac"])
    tree.links.new(geom.outputs["Position"],vmul.inputs[0])
    tree.links.new(vmul.outputs["Vector"],noise.inputs["Vector"])
    tree.links.new(noise.outputs["Fac"],mr_c.inputs["Value"])
    tree.links.new(mr_c.outputs["Result"],mix.inputs[0])
    tree.links.new(ramp.outputs["Color"],mix.inputs[6])
    tree.links.new(mix.outputs[2],bsdf.inputs["Emission Color"])
    return m

gym_sky=gym_sky_material()
box("D4win_SkyBackdrop",(-0.3,26.0,9.5),(80.0,0.2,36.0),gym_sky)
for x,y in [(-.815,2.595),(.175,2.55)]:
    glass=paint("Clear float glass","e0e9eb",.14,.18)
    tree=glass.node_tree
    mix=tree.nodes.new("ShaderNodeMixShader")
    mix.inputs[0].default_value=.065
    transparent=tree.nodes.new("ShaderNodeBsdfTransparent")
    tree.links.new(transparent.outputs[0],mix.inputs[1])
    tree.links.new(tree.nodes.get("Principled BSDF").outputs[0],mix.inputs[2])
    tree.links.new(mix.outputs[0],tree.nodes.get("Material Output").inputs["Surface"])
    box("Sliding glazing",(x,y+.008,1.55),(.937,.004,1.11),glass,.0004)
    for xx in [x-.49,x+.49]:
        box("PVC stile",(xx,y,1.55),(.046,.046,1.20),trim)
    for z in [.974,2.126]:
        box("Sliding rail",(x,y,z),(.98,.045,.046),trim)
box("Crescent latch",(-.315,2.509,1.54),(.026,.035,.135),steel)
group("02 | Entrance")
cad("steel_door",(-.16,-2.565,1.01),(.91,.064,2.14),paint("Powder coated steel","919c98",.35))
for x in [-.633,.313]:
    box("Door jamb",(x,-2.548,1.02),(.048,.10,2.16),white)
box("Lintel",(-.16,-2.548,2.10),(.99,.10,.054),white)
box("Digital deadbolt",(.16,-2.514,1.04),(.073,.045,.23),black)
box("Lever",(.108,-2.47,1.00),(.15,.045,.025),steel)
label("열림",(.132,-2.485,1.09),.024,white,pi)
cylinder("Peephole",(-.16,-2.525,1.53),.013,.018,steel,"Y")
wire("Rubber tipped kickstop",[(.19,-2.52,.24),(.19,-2.48,.19),(.19,-2.46,.11)],.011,steel)
cad("shoe_cupboard",(.99,-2.41,1.12),(.87,.36,1.89),white)
for x in [.772,1.208]:
    cad("shoe_front",(x,-2.213,1.12),(.429,.03,1.88),trim,.002)
for x in [.76,.89]:
    oval("Canvas sneaker",(x,-2.28,.055),(.115,.245,.11),linen)
for x in [-.36,-.21]:
    oval("Slipper sole",(x,-2.14,-.048),(.122,.245,.032),coal)
    oval("Slipper strap",(x,-2.18,-.021),(.123,.122,.053),sage)
cad("bath_door",(1.513,-1.46,1.02),(.066,.83,2.04),white)
for z,h in [(1.52,.69),(.64,.69)]:
    box("Moulded frosted inset",(1.474,-1.46,z),(.018,.66,h),tile,.012)
box("Bath handle",(1.436,-1.16,.96),(.07,.14,.022),steel)
for y,z,w,h in [(-.87,1.47,.22,.17),(-.87,1.22,.11,.12),(-.87,1.03,.09,.09)]:
    box("Wall controls",(1.526,y,z),(.045,w,h),white)
    box("Inset screen",(1.499,y,z+.008),(.012,w*.70,h*.46),black)
label("난방  22°",(1.491,-.827,1.224),.018,linen,-pi/2)
label("공동현관",(1.491,-.80,1.477),.029,blue,-pi/2)
for x,y,z,w,d,h in [(1.27,-.89,.132,.41,.30,.264),(1.28,-.89,.35,.32,.25,.172)]:
    box("Parcel",(x,y,z),(w,d,h),card)
    box("Packing tape",(x,y,z+h/2+.001),(.046,d,.002),mustard)
    box("Shipping label",(x-.086,y,z+h/2+.002),(.086,.11,.002),trim)

group("03 | Kitchen • worktop and appliances")
cad("fridge",(-1.246,-2.24,.72),(.56,.64,1.44),white,.021)
for z,h in [(.51,.98),(1.23,.42)]:
    cad("fridge_door",(-.945,-2.24,z),(.057,.634,h),white,.015)
    box("Recessed handle",(-.913,-2.475,z+h*.32),(.014,.023,.15),steel)
cad("microwave",(-1.24,-2.24,1.579),(.40,.52,.278),white,.014)
box("Microwave window",(-1.034,-2.29,1.583),(.018,.36,.202),black,.012)
for z in [1.526,1.604]:
    cylinder("Microwave dial",(-1.023,-2.036,z),.028,.032,steel,"X")
label("데우기",(-1.022,-2.066,1.663),.022,coal,pi/2)
box("Power efficiency sticker",(-.911,-2.075,1.33),(.004,.105,.146),linen)
label("에너지",(-.907,-2.119,1.359),.028,teal,pi/2)
for i,m in enumerate([sage,mustard,rust]):
    box("Grade bars",(-.907,-2.10+.008*i,1.335-.014*i),(.004,.043+.016*i,.01),m)
cad("washer",(-1.239,-1.578,.414),(.553,.604,.816),white,.012)
for x,r,dep,m in [(-.951,.226,.030,steel),(-.931,.203,.035,coal),(-.91,.164,.016,black)]:
    cylinder("Washer porthole",(x,-1.578,.401),r,dep,m,"X")
oval("Porthole reflection",(-.899,-1.598,.42),(.013,.222,.169),paint("Drum glass","46575c",.15,.4))
box("Detergent drawer",(-.956,-1.763,.718),(.022,.18,.09),tile)
cylinder("Program dial",(-.947,-1.56,.733),.044,.033,steel,"X")
box("Time display",(-.953,-1.384,.735),(.029,.115,.057),black)
label("0:48",(-.936,-1.423,.727),.030,sky,pi/2)
label("표준  ·  울",(-.939,-1.62,.655),.020,coal,pi/2)
cad("sink_carcass",(-1.266,-.603,.4),(.54,1.32,.80),white)
for y in [-.93,-.276]:
    cad("cupboard_front",(-.98,y,.437),(.033,.642,.738),white,.004)
    box("Handle",(-.953,y,.76),(.025,.18,.018),steel)
cad("stone_worktop",(-1.23,-.907,.855),(.625,1.953,.061),linen,.006,
    "cut(box(.38,.48,.15),at=(.015,-.006,0))")
# The basin drops through the actual opening in the worktop.
box("Basin bottom",(-1.215,-.913,.797),(.38,.48,.016),steel)
for x in [-1.399,-1.031]:
    box("Basin flange",(x,-.913,.84),(.018,.48,.091),steel,.003)
for y in [-1.147,-.679]:
    box("Basin flange",(-1.215,y,.84),(.38,.018,.091),steel,.003)
cylinder("Sink drain",(-1.215,-.913,.808),.035,.005,coal)
wire("Swan neck mixer",[(-1.462,-.90,.884),(-1.462,-.90,1.10),(-1.428,-.90,1.168),
    (-1.313,-.90,1.152),(-1.295,-.90,1.078)],.016,steel)
box("Ceramic induction",(-1.225,-.306,.892),(.446,.49,.014),black,.011)
for y,r in [(-.416,.105),(-.202,.083)]:
    wire("Induction coil",[(-1.23+r*cos(i*pi/30),y+r*sin(i*pi/30),.901) for i in range(61)],.0018,grout,False)
for i in range(8):
    for j in range(4):
        box("Gloss ceramic tile",(-1.54,-1.87+(i+.5)*.244,.89+(j+.5)*.151),
            (.019,.241,.148),tile,.002)
for i in range(4):
    y=-1.639+i*.484
    cad("wall_locker",(-1.374,y,1.84),(.34,.48,.65),white)
    cad("locker_door",(-1.192,y,1.84),(.024,.477,.644),oak if i<2 else white,.002)
cad("extractor",(-1.33,-.23,1.475),(.42,.48,.076),steel)
for i in range(8):
    box("Hood grille",(-1.12,-.409+i*.045,1.472),(.005,.026,.016),coal)
for y in [-1.78,-1.39]:
    wire("Drainboard feet",[(-1.43,y,.887),(-1.43,y,.914),(-1.07,y,.914),(-1.07,y,.887)],.006,steel,False)
for x in [-1.42,-1.28,-1.08]:
    wire("Drainboard rail",[(x,-1.80,.92),(x,-1.36,.92)],.005,steel,False)
for i in range(5):
    y=-1.72+i*.062
    wire("Drying slot",[(-1.42,y,.919),(-1.39,y,.99),(-1.30,y,1.01),(-1.08,y,.92)],.004,steel,False)
    if i<3:
        cylinder("Stoneware plate",(-1.28,y,.998),.086,.009,linen,"Y")
cylinder("Dish soap",(-1.447,-.598,.967),.036,.16,sage)
wire("Soap pump",[(-1.447,-.598,1.047),(-1.447,-.598,1.077),(-1.405,-.598,1.077)],.007,white)
for j in range(3):
    y=.17+j*.123
    cylinder("2 litre bottle",(-1.41,y,.137),.057,.274,blue)
    cylinder("Shoulder",(-1.41,y,.299),.057,.05,blue,top=.022)
    cylinder("Bottle cap",(-1.41,y,.336),.024,.024,white)
    cylinder("Mineral water label",(-1.41,y,.147),.058,.078,white)
    label("샘물",(-1.351,y-.023,.143),.025,teal,pi/2)

group("04 | Bedroom • textiles")
cad("storage_bed",(.954,1.526,.145),(1.13,2.055,.29),oak,.019)
cad("headboard",(.954,2.548,.385),(1.13,.061,.77),oak,.015)
for y in [1.01,2.015]:
    cad("storage_drawer",(.38,y,.146),(.025,.98,.246),oak,.004)
    box("Drawer pull",(.362,y,.216),(.019,.16,.014),coal)
box("Mattress",(.953,1.518,.394),(1.106,2.01,.21),linen,.073)
def surface(name,n,m,point,mat,thickness=0):
    verts=[point(i/n,j/m) for j in range(m+1) for i in range(n+1)]
    faces=[(a,a+1,a+n+2,a+n+1) for j in range(m) for i in range(n) for a in [j*(n+1)+i]]
    mesh=bpy.data.meshes.new(name)
    mesh.from_pydata(verts,[],faces)
    o=place(bpy.data.objects.new(name,mesh),name,mat)
    for f in mesh.polygons:
        f.use_smooth=True
    if thickness:
        mod=o.modifiers.new("Cloth thickness","SOLIDIFY")
        mod.thickness=thickness
    return o

def quilt(u,v):
    x=.328+1.207*u
    y=.421+1.626*v+.038*sin(7*u+1)*v**6
    drop=max(0,(.433-x)/.105,(x-1.474)/.061,(.546-y)/.125)
    ripple=.014*sin(19*u+8*v)+.008*cos(32*u-14*v)+.009*sin(15*v+7*u)
    z=.535+ripple-.169*drop**1.65+.024*v**5
    return (x,y,z)
duvet=surface("Rumpled indigo duvet",90,108,quilt,navy,.012)
duvet.data.materials.append(blue)
duvet.data.materials.append(linen)
for p in duvet.data.polygons:
    u,v=p.index%90,p.index//90
    if v%17 in (0,1) or u%22==0:
        p.material_index=1
    if v in (5,8,99,102):
        p.material_index=2
for i in range(7):
    wire("Quilted seam",[tuple(z+(.001 if k==2 else 0) for k,z in enumerate(quilt(i/7+.035,j/35))) for j in range(36)],.0013,navy)
def pillow_point(u,v):
    a=2*pi*u
    p=pi*(v-.5)
    def rounded(t,n): return math.copysign(abs(t)**n,t)
    return (.95+.396*rounded(cos(p),.55)*rounded(cos(a),.45),
            2.25+.205*rounded(cos(p),.55)*rounded(sin(a),.45),
            .569+.096*rounded(sin(p),.73)+.005*sin(8*a)*cos(p)**4)
surface("Washed cotton pillow",60,32,pillow_point,linen)
wire("Pillow piping",[pillow_point(i/90,.51) for i in range(91)],.003,white)
cad("bedside_shelf",(.157,2.357,.205),(.39,.40,.41),oak)
box("Tissue box",(.148,2.408,.467),(.22,.122,.114),linen)
surface("Tissue",14,12,lambda u,v:(.105+u*.087,2.412+.018*sin(8*u+2*v),.52+v*(.045+.035*sin(3*u))),white)
box("Phone",(.177,2.223,.418),(.077,.151,.014),black)
wire("Charging lead",[(.18,2.15,.42),(.111,2.145,.417),(-.04,2.19,.392),(-.054,2.28,.08),(-.06,2.57,.216)],.004,white)
for y in [.76,1.25]:
    box("Wall outlet",(-1.533,y,.27),(.032,.126,.091),trim)
    for dy in [-.029,.029]:
        cylinder("Socket recess",(-1.514,y+dy,.27),.02,.005,grout,"X")
# Roller and sheer muslin side panels.
wire("Curtain track",[(-1.44,2.44,2.267),(.82,2.44,2.267)],.013,steel,False)
for x,w in [(-1.45,.37),(.491,.32)]:
    surface("Gathered cotton curtain",66,60,lambda u,v:(x+w*u+.018*sin(4*v+6*u)*v,
        2.428+.039*cos(10*pi*u+.24*v),2.268-v*(1.53+.013*sin(10*pi*u))),linen,.002)
for i in range(7):
    box("Combi blind opaque band",(-.321,2.495,2.122-i*.081),(1.985,.006,.041),white,.001)
cad("split_ac",(1.065,2.482,2.075),(.826,.23,.282),white,.047)
box("Discharge opening",(1.065,2.364,2.014),(.70,.018,.064),coal,.012)
for i in range(3):
    box("Swing vane",(1.065,2.351,1.992+i*.017),(.70,.021,.009),white)
label("23°",(1.316,2.359,2.101),.035,teal)
wire("AC pipe trunking",[(1.468,2.50,2.09),(1.514,2.50,2.09),(1.522,2.52,2.27)],.025,white)

group("05 | Study • furniture and stationery")
cad("study_top",(-.837,2.057,.733),(1.2,.591,.034),oak)
for x in [-1.357,-.317]:
    for y in [1.822,2.293]:
        cad("desk_leg",(x,y,.358),(.035,.035,.716),white,.003)
cad("monitor_foot",(-.89,2.159,.76),(.22,.143,.02),coal)
cad("monitor_neck",(-.89,2.185,.858),(.042,.04,.18),coal)
cad("monitor",(-.89,2.162,1.085),(.551,.034,.321),coal)
screen=paint("Study screen","21494e",.28,0,.19)
box("Desktop",(-.89,2.141,1.085),(.526,.006,.291),screen)
label("16  42",(-1.112,2.135,1.082),.085,linen)
label("화요일    /    기말 과제",(-1.107,2.135,1.036),.021,linen)
box("Desk pad",(-.839,1.918,.753),(.648,.245,.006),sage)
box("Keyboard",(-.916,1.944,.768),(.365,.129,.024),white)
for j in range(4):
    for i in range(13):
        box("Key",(-1.081+.027*i,1.905+j*.026,.782),(.023,.021,.006),tile,.002)
oval("Mouse",(-.607,1.923,.775),(.061,.095,.037),white)
for j,m in enumerate([rust,teal,linen]):
    z=.769+j*.039
    box("Bound textbook",(-1.295,1.997,z),(.22,.274,.037),m)
    box("Book block",(-1.295,1.991,z+.001),(.211,.268,.028),linen)
    label(["운동생리학","기초 통계","강의 노트"][j],(-1.39,1.856,z-.006),.019,m if j==2 else coal)
cylinder("Pen cup",(-1.339,2.269,.819),.034,.138,teal)
for i in range(5):
    wire("Fineliner",[(-1.345+i*.004,2.27,.863),(-1.365+i*.014,2.27+.008*cos(i),.936+.01*sin(i))],.003,coal)
cylinder("Protein shaker",(-.348,1.924,.843),.042,.185,blue)
cylinder("Shaker lid",(-.348,1.924,.949),.045,.027,coal)
cylinder("Task lamp foot",(-.378,2.245,.762),.071,.023,rust)
wire("Enamel lamp arm",[(-.378,2.245,.773),(-.378,2.245,.956),(-.438,2.216,1.075)],.009,rust)
cylinder("Desk lampshade",(-.453,2.209,1.054),.06,.07,rust,top=.022)
cylinder("Desk bulb",(-.453,2.209,1.018),.048,.004,led)
box("Power bar",(-1.20,2.317,.77),(.221,.051,.039),white)
for x in [-1.27,-1.20,-1.135]:
    cylinder("Power outlet",(x,2.317,.792),.018,.004,coal)
wire("Monitor power",[(-.89,2.182,1.035),(-.96,2.235,.80),(-1.07,2.31,.76),(-1.135,2.317,.798)],.004,coal)
wire("Power bar cord",[(-1.309,2.317,.77),(-1.416,2.316,.74),(-1.462,2.10,.034),(-1.49,1.54,.024),(-1.512,1.279,.27)],.006,white)
cx,cy=-.848,1.497
cylinder("Gas lift",(cx,cy,.267),.028,.351,coal)
for i in range(5):
    a=i*2*pi/5
    x,y=cx+.238*cos(a),cy+.238*sin(a)
    wire("Chair spoke",[(cx,cy,.13),(x,y,.071)],.016,coal,False)
    oval("Caster",(x,y,.037),(.063,.064,.074),coal)
oval("Desk chair seat",(cx,cy,.46),(.454,.436,.106),coal)
wire("Lumbar bracket",[(cx,cy,.434),(cx,cy-.172,.441),(cx,cy-.219,.719)],.024,coal)
def chair_back(u,v):
    return (cx+(u-.5)*(.422-.039*v),cy-.222+.053*(2*u-1)**2-.043*v,.538+.397*v)
for i in range(36):
    wire("Mesh warp",[chair_back(i/35,j/8) for j in range(9)],.0021,coal)
for j in range(35):
    wire("Mesh weft",[chair_back(i/9,j/34) for i in range(10)],.0019,coal)
for side in [0,1]:
    wire("Chair frame",[chair_back(side,j/16) for j in range(17)],.012,coal)
    wire("Chair rim",[chair_back(i/16,side) for i in range(17)],.012,coal)
# A campus print and a handwritten study schedule add scale to the study wall.
box("Campus print paper",(-1.544,1.64,1.57),(.006,.46,.63),linen)
label("CAMPUS",(-1.537,1.44,1.79),.076,teal,pi/2)
label("산책 기록   /   05",(-1.536,1.441,1.726),.037,coal,pi/2)
for i in range(15):
    pts=[(-1.537,1.438+.39*t/35,1.307+i*.019+.044*sin(t/35*5+i*.13)+.025*cos(t/35*13+i*.21)) for t in range(36)]
    wire("Topographic ink",pts,.0021,teal)
for y in [1.48,1.80]:
    box("Washi tape",(-1.536,y,1.882),(.009,.071,.026),mustard)
group("06 | Clothes and everyday storage")
for y in [.68,1.31]:
    cad("rail_post",(-1.318,y,.785),(.029,.029,1.57),steel,.003)
    cad("rack_foot",(-1.318,y,.022),(.405,.055,.044),coal,.008)
wire("Clothes rail",[(-1.318,.68,1.552),(-1.318,1.31,1.552)],.014,steel,False)
for i,m in enumerate([linen,blue,navy,rust,white]):
    y=.761+i*.112
    wire("Hanger hook",[(-1.33,y,1.516),(-1.332,y,1.555),(-1.316,y,1.57),(-1.3,y,1.55),(-1.31,y,1.493)],.004,steel)
    wire("Hanger shoulders",[(-1.499,y,1.391),(-1.31,y,1.495),(-1.117,y,1.391)],.009,oak,False)
    def shirt(u,v):
        width=.17+.065*max(0,1-4*v)
        return (-1.31+(2*u-1)*width,y+.019*sin(5*pi*u+.9*v)+.009*sin(9*u+2*v),
                1.478-.094*abs(2*u-1)-v*(.484+.095*(i%2)-.13*abs(2*u-1)**5))
    def drape(u,v):
        a=2*pi*u
        sleeve=max(0,1-abs(v-.22)/.23)
        width=.125+.073*sleeve+.053*(1-v)**9
        fold=.009*sin(7*a+2*v)+.007*sin(11*a-v)
        return (-1.31+width*cos(a),y+(.027+.009*v+fold)*sin(a),
                1.489-.092*abs(cos(a))*(1-v)**4-v*(.52+.073*(i%2))+.012*cos(5*a)*v**4)
    surface("Draped jersey",52,35,drape,m,.004)
    wire("Ribbed collar",[(-1.31+.045*cos(t*pi/20),y+.019*sin(t*pi/20),1.47+.014*cos(t*pi/10)) for t in range(41)],.006,m)
box("Full length mirror frame",(1.532,-.23,1.14),(.035,.506,1.56),oak)
mirror=paint("Mirror silver","c7d2ce",.045,.98)
box("Mirror",(1.511,-.23,1.14),(.009,.471,1.521),mirror)
def basket(name,x,y,r,h,mat):
    cylinder(name,(x,y,h/2),r*.83,h,mat,top=r)
    cylinder("Dark lining",(x,y,h+.0008),r*.907,.002,coal)
    wire("Rolled rim",[(x+r*.97*cos(i*pi/40),y+r*.97*sin(i*pi/40),h) for i in range(81)],.009,mat)
basket("Laundry hamper",1.32,.208,.17,.426,linen)
oval("Laundry towel",(1.34,.206,.43),(.221,.184,.085),sage)
basket("Wastebasket",-1.31,1.574,.092,.235,grout)
box("Woven runner",(-.015,.834,.007),(.535,1.22,.014),linen,.006)
for j in range(11):
    y=.266+j*.112
    box("Tufted stripe",(-.015,y,.015),(.516,.009,.003),sage,.001)
for j in range(2):
    for i in range(27):
        x=-.259+i*.0187
        wire("Rug fringe",[(x,.225+j*1.218,.008),(x+.003,.225+j*1.218+(2*j-1)*.023,.006)],.002,linen,False)

group("Kitchen • cooking and linen")
cylinder("Saucepan body",(-1.228,-.416,.955),.104,.104,teal,top=.108)
cylinder("Pan lid rim",(-1.228,-.416,1.012),.109,.013,steel)
oval("Enamel lid",(-1.228,-.416,1.018),(.206,.206,.032),teal)
oval("Lid knob",(-1.228,-.416,1.042),(.051,.04,.027),oak)
wire("Pan handle",[(-1.224,-.314,.978),(-1.204,-.260,.99),(-1.187,-.188,1.005)],.013,coal)
def towel(u,v):
    return (-.935+.012*cos(5*pi*u+v)-.019*(1-v)**5,-.999+.143*u,.772-v*(.235+.009*sin(8*u)))
cloth=surface("Tea towel over pull",32,40,towel,linen,.003)
cloth.data.materials.append(rust)
for p in cloth.data.polygons:
    if p.index//32 in [4,6,34,36] or p.index%32 in [3,27]:
        p.material_index=1
for z,c in [(1.124,teal),(1.146,mustard)]:
    cylinder("Fridge magnet",(-.91,-2.365,z),.014,.012,c,"X")
box("Grocery list",(-.91,-2.318,1.043),(.003,.112,.145),linen)
label("장보기",(-.907,-2.365,1.083),.025,coal,pi/2)
label("우유  달걀",(-.907,-2.365,1.044),.019,teal,pi/2)
# A printed month sheet over the pillow, in dark ink on warm uncoated paper.
group("Bedroom • wall calendar")
box("Calendar sheet",(1.546,1.912,1.36),(.005,.397,.556),linen,.001)
box("Calendar binding",(1.537,1.912,1.638),(.016,.412,.013),oak)
label("05",(1.54,2.088,1.495),.142,rust,-pi/2)
label("오월   /   MAY",(1.54,2.079,1.446),.033,teal,-pi/2)
for row in range(5):
    for col in range(7):
        day=row*7+col-2
        if 1<=day<=31:
            label(str(day),(1.540,2.08-col*.052,1.37-row*.047),.031,rust if col==0 else coal,-pi/2)
# Keep the mirror's eye-level reflection available off screen as well.
probe=bpy.data.lightprobes.new("East wall mirror","PLANE")
reflect=place(bpy.data.objects.new("Mirror reflection plane",probe),"Mirror reflection plane")
reflect.location=(1.504,-.23,1.14)
reflect.rotation_euler=(0,-pi/2,0)
reflect.scale=(.76,.24,1)

def import_cad():
    source=WORK/"oneroom_fittings.forma"
    model=source.with_suffix(".glb")
    source.write_text('units("m")\n'+'\n'.join(parts)+'\n',encoding="utf-8")
    exe=shutil.which("forma-3d.cmd") or shutil.which("forma-3d")
    result=subprocess.run([exe,"eval","--scene","--strict","--critique","--out",str(model),str(source)],
        stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,errors="replace")
    if result.returncode:
        raise RuntimeError(result.stdout[-6000:])
    bpy.ops.import_scene.gltf(filepath=str(model))
    for key,(mat,col) in cad_mats.items():
        o=bpy.data.objects[key]
        for prev in list(o.users_collection):
            prev.objects.unlink(o)
        col.objects.link(o)
        o.data.materials.clear()
        o.data.materials.append(mat)
        o.name=key[5:].replace("_"," ").title()

import_cad()
group("07 | Interior cameras and practical lighting")
def aim(o,target):
    o.rotation_euler=(Vector(target)-o.location).to_track_quat("-Z","Y").to_euler()
def area(name,at,target,energy,size,color):
    data=bpy.data.lights.new(name,"AREA")
    data.energy,data.size,data.color=energy,size,color
    data.specular_factor=.12 if name=="Ceiling diffuser" else .28
    o=place(bpy.data.objects.new(name,data),name)
    o.location=at
    aim(o,target)

scene.world=bpy.data.worlds.new("Afternoon ambient")
scene.world.color=(.26,.29,.32)
area("Daylight through sash",(-.51,2.35,1.65),(.42,-.9,.35),128,1.38,(.81,.91,1))
area("Ceiling diffuser",(0,-.05,2.335),(0,-.05,0),125,.73,(1,.90,.77))
area("Window bounce",(.52,.12,1.72),(-.61,2.0,.85),32,1.7,(1,.92,.84))
area("Entry bounce",(.85,-1.41,1.83),(-1.35,-1.27,.91),48,1.5,(1,.88,.74))
area("Door bounce",(-.53,-.44,1.7),(.23,-2.55,1.1),33,1.25,(.91,.94,1))
area("Worktop task light",(-1.24,-.90,1.506),(-1.11,-.9,.82),10,.71,(1,.88,.69))
area("Desk pool",(-.453,2.207,1.007),(-.48,1.93,.75),4,.09,(1,.65,.32))
shots=[]
def camera(name,at,target,lens,w,h,slug):
    data=bpy.data.cameras.new(name)
    o=place(bpy.data.objects.new(name,data),name)
    o.location=at
    aim(o,target)
    data.lens=lens
    data.clip_start=.025
    o["resolution"]=(w,h)
    shots.append((o,w,h,slug))
camera("Cam_Wide_Entry",(.295,-2.51,1.56),(-.14,1.48,1.07),18,1280,720,"wide_entry")
camera("Cam_Reels_Bed",(-.32,-1.32,1.39),(.46,2.10,1.05),28,720,1280,"reels_bed")
camera("Cam_Reels_Kitchen",(1.27,.99,1.47),(-.99,-1.42,.96),23,720,1280,"reels_kitchen")

def select(shot):
    scene.camera,w,h,slug=shot
    scene.render.resolution_x=w
    scene.render.resolution_y=h
    scene.render.resolution_percentage=100
    scene.render.filepath="//../../work/oneroom_"+slug+".png"

select(shots[0])
for screen_layout in bpy.data.screens:
    for space_area in screen_layout.areas:
        if space_area.type=="VIEW_3D":
            space_area.spaces.active.region_3d.view_perspective="CAMERA"
bpy.ops.file.pack_all()
bpy.ops.wm.save_as_mainfile(filepath=str(ROOT/"promo/scenes/scene_oneroom.blend"),compress=True,relative_remap=False)
for shot in shots:
    select(shot)
    bpy.ops.render.render(write_still=True)

