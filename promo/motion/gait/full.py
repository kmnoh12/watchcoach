import math,json,sys
import numpy as np
exec(open('cyc.py').read().split("for n in ['flat','inc']:")[0])
out={}
for n in ['flat','inc']:
    d,tr=load(n)
    def smooth(v): return np.convolve(np.pad(v,1,mode='edge'),[.25,.5,.25],'valid')
    def ang(p,q):
        a=np.unwrap(np.arctan2(tr(q)[:,0]-tr(p)[:,0],tr(q)[:,1]-tr(p)[:,1])); return smooth(a)
    o={}
    for s,side in (('r','right'),('l','left')):
        j=lambda k:f'{side}_{k}_joint'
        o[s]={'thigh':ang(j('upLeg'),j('leg')),'shank':ang(j('leg'),j('foot')),'upper':ang(j('shoulder_1'),j('forearm')),'fore':ang(j('forearm'),j('hand'))}
    mid=(tr('right_upLeg_joint')+tr('left_upLeg_joint'))/2; up=tr('neck_1_joint')-mid
    o['torso']=smooth(np.unwrap(np.arctan2(up[:,0],up[:,1])))
    # arm samples that were guessed (far arm hidden behind the body) borrow the near arm half a stride away
    conf=np.array([min(r.get('left_forearm_joint',[0,0,0])[2],r.get('left_hand_joint',[0,0,0])[2]) for r in d])
    per=np.array([30 if i<60 else 22 if i<85 else 15 for i in range(len(d))])
    for k in ('upper','fore'):
        near=o['r'][k]
        mir=np.array([np.interp(i+per[i]/2 if i+per[i]/2<len(d) else i-per[i]/2,np.arange(len(d)),near) for i in range(len(d))])
        w=np.clip((conf-.25)/.35,0,1)
        far=o['l'][k]; far=mir+np.angle(np.exp(1j*(far-mir)))*w
        o['l'][k]=smooth(far)
    # how far the shoulder travels ahead of / behind the neck, in torso lengths
    hip=(tr('right_upLeg_joint')+tr('left_upLeg_joint'))/2; neck=tr('neck_1_joint'); L=np.median(np.linalg.norm(neck-hip,axis=1))
    near=smooth(np.clip((tr('right_shoulder_1_joint')[:,0]-neck[:,0])/L,-.12,.12))
    o['r']['reach']=near
    o['l']['reach']=np.array([np.interp(i+per[i]/2 if i+per[i]/2<len(d) else i-per[i]/2,np.arange(len(d)),near) for i in range(len(d))])
    ankles=np.maximum(tr('right_foot_joint')[:,1],tr('left_foot_joint')[:,1])
    leg=np.median(np.linalg.norm(tr('right_leg_joint')-tr('right_upLeg_joint'),axis=1)+np.linalg.norm(tr('right_foot_joint')-tr('right_leg_joint'),axis=1))
    if n=='inc':
        t=math.tan(math.radians(9.3)); ankles=np.maximum(tr('right_foot_joint')[:,1]+t*tr('right_foot_joint')[:,0],tr('left_foot_joint')[:,1]+t*tr('left_foot_joint')[:,0])
    o['lift']=smooth(np.clip((np.percentile(ankles,85)-ankles)/leg,0,.25))
    r4=lambda v:[round(float(x),4) for x in v]
    out[n]={'r':{k:r4(v) for k,v in o['r'].items()},'l':{k:r4(v) for k,v in o['l'].items()},'torso':r4(o['torso']),'lift':r4(o['lift']),'slope':0 if n=='flat' else math.radians(9.3)}
json.dump(out,open(sys.argv[1],'w'))
