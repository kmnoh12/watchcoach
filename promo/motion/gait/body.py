import json,struct,re,sys
import numpy as np
root='phone/src/main/assets/viewer3d/human_v5/'
b=json.load(open(root+'base.json'))
names=b['bone_names']; rest=np.array(b['rest'],float).reshape(-1,3); n=len(rest)
J=np.array(b['joints']).reshape(n,-1); W=np.array(b['weights'],float).reshape(n,-1)
a=open(root+'lat_pulldown~g=rope.bin','rb').read(); _,F,v=struct.unpack_from('<III',a,0)
mn=np.array(struct.unpack_from('<3f',a,16)); sc=np.array(struct.unpack_from('<3f',a,28))
d=np.frombuffer(a,'<u2',offset=40+F*4,count=F*v*3).reshape(F,v*3)
P=mn+d[:F//2+1].astype(np.uint32).sum(0).astype(np.uint16).reshape(v,3)*sc
out=rest.copy()
for s in 'lr':
    weight=lambda pat: np.where(np.isin(J,[i for i,nm in enumerate(names) if re.match(pat+'_'+s+'$',nm)]),W,0).sum(1)
    w=weight(r'(hand|(index|middle|ring|pinky|thumb)(_\d+|_metacarpal)?)')
    palm=weight('hand')>.85
    A,B=P[palm],rest[palm]; ca,cb=A.mean(0),B.mean(0)
    U,_,Vt=np.linalg.svd((A-ca).T@(B-cb)); D=np.diag([1,1,np.sign(np.linalg.det(U@Vt))]); R=U@D@Vt
    moved=(P-ca)@R+cb            # the gripping hand, laid back onto the rest-pose wrist
    out+= w[:,None]*(moved-rest)
    print(s,'palm verts',int(palm.sum()),'fit error mm',round(float(np.linalg.norm(moved[palm]-rest[palm],axis=1).mean()*1000),2))
print('rest bounds',np.round(rest.min(0),3),np.round(rest.max(0),3))
json.dump({'points':np.round(out,5).tolist(),'triangles':np.array(b['triangles']).reshape(-1,3).tolist(),'bones':names,'joints':J.tolist(),'weights':np.round(W,4).tolist()},open(sys.argv[1],'w'))
