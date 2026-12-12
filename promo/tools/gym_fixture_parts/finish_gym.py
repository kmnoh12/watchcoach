"""Local fixture finish pass. Run after the gym builders, on an opened gym set.
Keeps authored transforms and appliance control names. Never saves the current file.
"""
import math
from pathlib import Path
import bpy
from mathutils import Vector

O = bpy.data.objects
M = bpy.data.materials
KIT = Path(__file__).with_name('fittings.blend')


def finish(name, color, rough=.42, metal=0., glow=0., coat=0.):
    m = M.get('Fit.'+name)
    if m:
        return m
    m = M.new('Fit.'+name)
    m.diffuse_color = (*color,1)
    b = next(n for n in m.node_tree.nodes if n.type=='BSDF_PRINCIPLED')
    for key, val in (('Base Color', (*color,1)), ('Roughness',rough),
                     ('Metallic',metal), ('Coat Weight',coat),
                     ('Emission Color', (*color,1)), ('Emission Strength',glow)):
        b.inputs[key].default_value=val
    return m


def remove(ob):
    me=ob.data
    O.remove(ob,do_unlink=True)
    if me and me.users==0 and isinstance(me,bpy.types.Mesh):
        bpy.data.meshes.remove(me)
    elif me and me.users==0 and isinstance(me,bpy.types.Curve):
        bpy.data.curves.remove(me)


def wire(root, name, points, radius, mat):
    curve=bpy.data.curves.new('Fit.'+name,'CURVE')
    curve.dimensions='3D'
    curve.bevel_depth=radius
    curve.bevel_resolution=2
    curve.use_fill_caps=True
    path=curve.splines.new('BEZIER')
    path.bezier_points.add(len(points)-1)
    for p,co in zip(path.bezier_points,points):
        p.co=co
        p.handle_left_type=p.handle_right_type='AUTO'
    curve.materials.append(mat)
    ob=O.new(curve.name,curve)
    root.users_collection[0].objects.link(ob)
    ob['gym_fitting']=True
    ob.parent=root


def label(root, name, text, xyz, size, mat):
    font=O['Temperature'].data.copy()
    font.body=text
    font.size=size
    font.materials.clear()
    font.materials.append(mat)
    ob=O.new('Fit.'+name,font)
    root.users_collection[0].objects.link(ob)
    ob['gym_fitting']=True
    ob.parent=root
    ob.location=xyz
    ob.rotation_euler.x=math.pi/2


def apply():
    # The library contains only the inspected CAD parts. Re-use the same meshes for
    # paired components and the nineteen light heads, with no external links.
    if O['Cup push lever'].parent != O['Water dispenser']:
        raise ValueError('Open the base gym set, not a keyed episode.')
    if not KIT.is_file():
        raise FileNotFoundError(KIT)
    # Refresh only our own meshes. Preserve the animated object IDs and their
    # original local transforms, even on a second application.
    for ob in list(bpy.context.scene.objects):
        if ob.get('gym_fitting'):
            remove(ob)
    for name in ('Upper cabinet','Tray fascia','Cup push lever','Cup push lever.001'):
        me=O[name].data
        if me.name.startswith('Fit.'):
            me.name='Replaced.'+me.name
    with bpy.data.libraries.load(str(KIT),link=False) as (src,dst):
        dst.meshes=list(src.meshes)
    meshes={me.name:me for me in dst.meshes}
    ink=finish('Graphite',(.018,.023,.027),.46,.12)
    satin=finish('Satin',(.066,.078,.086),.32,.47)
    nickel=finish('Nickel',(.48,.53,.56),.28,.65)
    inox=finish('Conductive steel',(.64,.7,.72),.24,.48)
    # Fine rolled grain along the contact plates. Object coordinates keep
    # the pitch consistent regardless of the size of each electrode.
    nt=inox.node_tree
    if not nt.nodes.get('Steel grain'):
        bs=next(n for n in nt.nodes if n.type=='BSDF_PRINCIPLED')
        tex=nt.nodes.new('ShaderNodeTexCoord')
        stretch=nt.nodes.new('ShaderNodeVectorMath')
        stretch.operation='MULTIPLY'
        stretch.inputs[1].default_value=(13,340,230)
        grain=nt.nodes.new('ShaderNodeTexNoise')
        grain.name='Steel grain'
        grain.inputs['Scale'].default_value=1.3
        ramp=nt.nodes.new('ShaderNodeValToRGB')
        ramp.color_ramp.elements[0].color=(.10,.14,.16,1)
        ramp.color_ramp.elements[1].color=(.76,.82,.84,1)
        nt.links.new(tex.outputs['Object'],stretch.inputs[0])
        nt.links.new(stretch.outputs[0],grain.inputs['Vector'])
        nt.links.new(grain.outputs['Fac'],ramp.inputs['Fac'])
        nt.links.new(ramp.outputs[0],bs.inputs['Base Color'])
    white=finish('Ceramic ABS',(.79,.81,.80),.28,coat=.24)
    rubber=finish('Elastomer',(.012,.016,.018),.65)
    recess=finish('Recess',(.006,.009,.011),.84)
    cold=finish('Cold',(.035,.27,.57),.4,glow=.25)
    hot=finish('Hot',(.64,.093,.042),.4,glow=.2)
    lead=finish('Silicone',(.027,.032,.034),.38)
    def parts(key, root, materials, loc=(0,0,0), yaw=0, collection=None):
        for k,mat in materials.items():
            nm='Fit.'+key+'.'+k
            me=meshes[nm]
            if not me.materials:
                me.materials.append(mat)
            ob=O.new(nm,me)
            (collection or root.users_collection[0]).objects.link(ob)
            ob['gym_fitting']=True
            ob.parent=root
            ob.location=loc
            ob.rotation_euler.z=yaw

    water=O['Water dispenser']
    for ob in list(water.children):
        if ob.name.startswith(('Tap escutcheon','Paddle hinge','Tray surround','Tray drain slot')):
            remove(ob)
    for obj,key in (('Upper cabinet','upper'),('Tray fascia','apron')):
        shell=O[obj]
        old=shell.data
        shell.data=meshes['Fit.shell.'+key]
        shell.data.materials.append(M['Purifier pearl ABS'])
        if not old.users:
            bpy.data.meshes.remove(old)
    parts('spout',water,dict(fascia=white,button=white,gasket=satin,
                              ferrule=nickel,seat=ink,outlet=recess,pin=nickel))
    parts('tray',water,dict(rim=nickel,grate=finish('Drain',(.53,.56,.56),.36,.32),
                            basin=recess,rail=ink))
    parts('well',water,dict(mount=satin,foot=rubber,vent=satin,intake=satin,
                            seam=finish('Door seam',(.21,.23,.23)),
                            warning=white,stripe=finish('Amber',(.96,.50,.036))))
    label(water,'warning','화상 주의',(0,-.068,.834),.0085,ink)
    label(water,'warning copy','온수 사용 시\n주의하세요',(0,-.0678,.814),.0076,ink)
    label(water,'warning icon','▲',(0,-.0678,.799),.011,hot)
    paddle=meshes['Fit.fork.paddle']
    polymer=finish('Smoke polymer',(.38,.48,.51),.19,.14,coat=.6)
    shader=next(n for n in polymer.node_tree.nodes if n.type=='BSDF_PRINCIPLED')
    shader.inputs['Alpha'].default_value=.79
    paddle.materials.append(polymer)
    for x,suffix,title,tint in ((-.064,'','온',hot),(.064,'.001','냉',cold)):
        lever=O['Cup push lever'+suffix]
        old=lever.data
        lever.data=paddle
        lever.modifiers.clear()
        if not old.users:
            bpy.data.meshes.remove(old)
        label(water,'button',title,(x,-.2287,.982),.0125,tint)
        label(water,'indicator','●',(x,-.225,1.05),.008,tint)
    O['Recess liner'].active_material=finish('Liner',(.31,.36,.39),.38,.17)
    O['Dark indicator fascia'].active_material=finish('Glass',(.006,.012,.018),.16,.12,coat=.52)
    parts('mount',water,dict(plug=ink,relief=lead,button=satin),(.520,-.09,0))
    wire(water,'cooler cable',[(.494,.274,.34),(.494,.246,.335),(.484,.24,.278),
         (.452,.249,.186),(.372,.258,.138),(.256,.269,.125),(.155,.255,.14),
         (.116,.210,.149)],.0039,lead)
    bin_root=O['Gym trash bin']
    for ob in list(bin_root.children):
        if ob.name in ('Trash bin chute','Trash bin hood'):
            remove(ob)
    parts('bin',bin_root,dict(hood=M['Trash bin satin lid'],flap=recess,hinge=satin,lip=satin))
    label(bin_root,'return','종이컵',(0,-.1364,.575),.018,white)

    scan=O['Body composition analyzer']
    for ob in list(scan.children):
        if ob.name.startswith(('Bare metal contact','270 hinge axle','270 pedestal shoe','Hanging black lead')):
            remove(ob)
    parts('deck',scan,dict(heel=inox,toe=inox,grommet=ink,spine=rubber,ribs=satin,
          knuckle=ink,bearing=satin,cap=nickel,collar=ink,shoe=ink))
    O['270 beveled deck'].active_material=finish('Deck',(.018,.024,.027),.36,.16)
    for sign in (-1,1):
        x=sign*.164
        parts('grip',scan,dict(ferrule=ink,ring=nickel,swivel=satin,pin=nickel,
              boot=lead,seal=nickel,pad=inox,back=ink,band=nickel),(x,0,0))
        wire(scan,'electrode',[(x,.14,1.23),(x,.139,1.205),(x+sign*.004,.126,1.08),
             (x,.120,.983),(x,.12,.952)],.0058,lead)
    parts('mount',scan,dict(plug=ink,relief=lead,button=satin))
    wire(scan,'mains',[(-.026,.37,.34),(-.026,.34,.333),(-.036,.324,.284),
          (-.048,.305,.085),(-.07,.289,.04),(-.07,.257,.05)],.0036,lead)

    for key in ('price','hours'):
        base='Dgym_counter_Frame '+key+' '
        panel=O[base+'backing']
        parts('frame',panel,dict(clips=ink,studs=nickel,channel=ink,mounts=rubber),(0,-.005,0))
        for edge in ('top','bottom','left','right'):
            O[base+edge].active_material=satin
    for ob in list(O['Front wall fittings'].children):
        if ob.name.startswith('Aluminum snap frame'):
            parts('hanger',ob,dict(backer=rubber,edge=satin,snap=satin),(0,.017,0))

    ceiling=bpy.data.collections['DETAIL_gym_ceiling']
    spots=[o for o in ceiling.objects if o.type=='LIGHT' and o.name.startswith('Dgym_ceiling_TrackSpot_')]
    assert len(spots)==19
    for name in ('TrackSpotHeads','TrackSpotLenses'):
        original=O.get('Dgym_ceiling_'+name)
        if original:
            remove(original)
    ceramic=finish('Reflector',(.58,.48,.35),.29,.45,.35)
    optic=finish('Opal', (1,.83,.60),.34,glow=5.4)
    black=finish('Track enamel',(.059,.067,.079),.37,.33,glow=.10)
    for lamp in spots:
        back=lamp.rotation_euler.x>0
        anchor=lamp.location-lamp.rotation_euler.to_matrix()@Vector((0,0,-.103))+Vector((0,0,.1))
        parts('spot',None,dict(adapter=black,tongue=ink,catch=nickel,stem=satin,
              axisPin=satin,endcap=nickel,can=black,rear=ink,rim=ink,trim=nickel,
              optic=optic,baffle=ceramic),anchor,0 if back else math.pi,ceiling)
    bpy.context.view_layer.update()

if __name__ == '__main__':
    apply()
    print('Gym fixtures refreshed in memory.')
