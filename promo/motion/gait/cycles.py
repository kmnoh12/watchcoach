# Four seamless step cycles: a periodic curve fitted over several strides of each video segment.
import json,math,sys
import numpy as np
d=json.load(open('follow-data.json'))
# clip, strike frame that is phase 0, frames used, period search range
spec={'walk':('flat',30,(4,62),(27,33)),'run':('flat',114,(96,143),(14,18)),
      'walkUp':('inc',10,(4,44),(25,31)),'runUp':('inc',120,(96,143),(13,17))}
K=4; N=64; out={}
for name,(clip,zero,(a,b),(lo,hi)) in spec.items():
    r=d[clip]['r']; t=np.arange(a,b+1)
    ch={k:np.unwrap(np.array(r[k])[a:b+1]) for k in ('thigh','shank','upper','fore','reach')}
    ch['torso']=np.unwrap(np.array(d[clip]['torso'])[a:b+1]); ch['lift']=np.array(d[clip]['lift'])[a:b+1]
    basis=lambda x,P: np.stack([np.ones_like(x)]+[f(2*math.pi*k*x/P) for k in range(1,K+1) for f in (np.cos,np.sin)],1)
    def error(P):
        B=basis(t-zero,P)
        return sum(np.mean((B@np.linalg.lstsq(B,ch[k],rcond=None)[0]-ch[k])**2) for k in ('thigh','shank','upper','fore'))
    P=min(np.arange(lo,hi+.01,.1),key=error)
    phase=np.arange(N)/N*P
    B=basis(t-zero,P)
    out[name]={k:[round(float(x),4) for x in basis(phase,P)@np.linalg.lstsq(B,v,rcond=None)[0]] for k,v in ch.items()}
    print(name,'period',round(float(P),1),'rms deg',round(math.degrees(math.sqrt(error(P)/4)),1),'upper range',[round(math.degrees(f(out[name]['upper']))) for f in (min,max)])
json.dump(out,open('cycles.json','w'))
