import json,struct,sys,re
import numpy as np
root='phone/src/main/assets/viewer3d/human_v5/'
b=json.load(open(root+'base.json'))
names=b['bone_names']; J=np.array(b['joints']); W=np.array(b['weights'],float)
rest=np.array(b['rest'],float).reshape(-1,3); tris=np.array(b['triangles']).reshape(-1,3)
if J.ndim==1: J=J.reshape(len(rest),-1); W=W.reshape(len(rest),-1)
print('bones',len(names),[n for n in names if n.endswith('_r')][:40])
a=open(root+'lat_pulldown~g=rope.bin','rb').read()
magic,n,v=struct.unpack_from('<III',a,0); mn=np.array(struct.unpack_from('<3f',a,16)); sc=np.array(struct.unpack_from('<3f',a,28))
d=np.frombuffer(a,'<u2',offset=40+n*4,count=n*v*3).reshape(n,v*3)
q=np.cumsum(d.astype(np.uint32),axis=0).astype(np.uint16)
P=(mn+q[n//2].reshape(v,3)*sc)
out={}
for s in 'lr':
    def weight(pat): 
        ids=[i for i,nm in enumerate(names) if re.match(pat+'_'+s+'$',nm)]
        return np.where(np.isin(J,ids),W,0).sum(1)
    hw=weight(r'(hand|(index|middle|ring|pinky|thumb)(_\d+|_metacarpal)?)')
    keep=hw>.15
    f=tris[keep[tris].sum(1)>=2]; used=np.unique(f)
    core=lambda pat: (P[weight(pat)>.3]).mean(0)
    wrist=P[(weight('hand')>.2)&(weight('lowerarm')>.2)]
    W0=wrist.mean(0) if len(wrist) else core('hand')
    idx,pk,mid,th=(core(x+'(_01|_02)') for x in ('index','pinky','middle','thumb'))
    base=core('middle_01')
    along=base-W0; L=np.linalg.norm(along); along/=L
    across=idx-pk; across-=along*(across@along); across/=np.linalg.norm(across)
    palm=np.cross(across,along); palm/=np.linalg.norm(palm)
    if palm@(th-W0)<0: palm=-palm
    B=np.stack([across,along,palm])
    local=(P[used]-W0)@B.T
    remap={int(x):i for i,x in enumerate(used)}
    faces=[[remap[int(x)] for x in t] if all(int(x) in remap for x in t) else None for t in f]
    out[s]={'points':np.round(local,5).tolist(),'faces':[t for t in faces if t],'knuckle':float(L)}
    print(s,'verts',len(used),'tris',len(out[s]['faces']),'knuckle',round(float(L),3),'wrist ring',len(wrist),'extent',np.round(local.max(0)-local.min(0),3))
json.dump(out,open(sys.argv[1],'w'))
