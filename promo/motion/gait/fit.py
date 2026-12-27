import json,math,sys
import numpy as np
exec(open('cyc.py').read().split("for n in ['flat','inc']:")[0])
clips={'walk':('flat',30,60),'run':('flat',114,129),'walkUp':('inc',10,38),'runUp':('inc',120,134)}
out={}
for name,(n,a,b) in clips.items():
    d,tr=load(n)
    J={k:tr(f'right_{k}_joint') for k in ['upLeg','leg','foot','shoulder_1','forearm','hand']}
    J['root'],J['neck']=tr('root'),tr('neck_1_joint')
    ang=lambda p,q: np.unwrap(np.arctan2(J[q][:,0]-J[p][:,0],J[q][:,1]-J[p][:,1]))
    ch={'thigh':ang('upLeg','leg'),'shank':ang('leg','foot'),'upper':ang('shoulder_1','forearm'),'fore':ang('forearm','hand'),'torso':ang('root','neck')}
    leg=np.median(np.linalg.norm(J['leg']-J['upLeg'],axis=1)+np.linalg.norm(J['foot']-J['leg'],axis=1))
    # belt line from the lowest ankle positions of the whole video
    both=np.concatenate([tr('right_foot_joint'),tr('left_foot_joint')])
    best=None
    for deg in np.arange(-2,16.01,.25):
        t=math.tan(math.radians(deg)); h=both[:,1]+t*both[:,0]   # image y grows downward; uphill to the right
        top=np.sort(h)[-60:]; sp=np.std(top)
        if best is None or sp<best[0]: best=(sp,deg,np.percentile(h,95))
    beta=0 if n=='flat' else best[1]
    t=math.tan(math.radians(beta))
    la=tr('left_foot_joint')
    low=np.maximum(J['foot'][:,1]+t*J['foot'][:,0],la[:,1]+t*la[:,0])[a:b]
    lift=np.clip((np.percentile(low,90)-low)/leg,0,.25)
    ch['lift']=lift
    ph=np.arange(b-a)/(b-a)
    basis=np.stack([np.ones_like(ph)]+[f(2*math.pi*k*ph) for k in (1,2,3) for f in (np.cos,np.sin)],1)
    c={}
    for k,v in ch.items():
        seg=v if k=='lift' else v[a:b]
        if k!='lift': seg=np.angle(np.exp(1j*seg)) if k!='torso' else seg
        seg=np.unwrap(seg) if k!='lift' else seg
        c[k]=[round(float(x),4) for x in np.linalg.lstsq(basis,seg,rcond=None)[0]]
    out[name]=c; out[name]['seconds']=(b-a)/24
    out[name]['beta']=float(math.radians(beta))
    print(name,'belt deg',beta,'mean deg',{k:round(math.degrees(v[0])) for k,v in c.items() if isinstance(v,list) and k!='lift'})
json.dump(out,open(sys.argv[1],'w'))
