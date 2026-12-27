import json,math
import numpy as np
from PIL import Image,ImageDraw
def load(n):
    d=json.load(open(n+'.json'))
    def tr(k):
        a=np.array([r.get(k,[np.nan,np.nan,0]) for r in d],float)
        x=a[:,:2].copy(); x[a[:,2]<.15]=np.nan
        for c in (0,1):
            m=~np.isnan(x[:,c]); x[:,c]=np.interp(np.arange(len(x)),np.flatnonzero(m),x[m,c])
        return x
    return d,tr
def med(v,k=3): return np.array([np.median(v[max(0,i-k//2):i+k//2+1]) for i in range(len(v))])
for n in ['flat','inc']:
    d,tr=load(n)
    hip,an=tr('right_upLeg_joint'),tr('right_foot_joint')
    s=med(an[:,0]-hip[:,0])
    pk=[i for i in range(3,len(s)-3) if s[i]==s[i-5 if i>=5 else 0:i+6].max() and s[i]>np.percentile(s,65)]
    q=[pk[0]]
    for i in pk[1:]:
        if i-q[-1]>8: q.append(i)
    print(n,'strike frames',q,'periods',list(np.diff(q)))
    # overlay check
    ims=[]
    for f in range(12,144,12):
        im=Image.open(f'f_{n}/{f+1:04d}.png').convert('RGB'); g=ImageDraw.Draw(im)
        for side,col in (('right',(255,0,0)),('left',(0,90,255))):
            for chain in (['shoulder_1','forearm','hand'],['upLeg','leg','foot']):
                p=[tuple(tr(f'{side}_{c}_joint')[f]) for c in chain]
                g.line(p,fill=col,width=4)
        g.line([tuple(tr('root')[f]),tuple(tr('neck_1_joint')[f]),tuple(tr('head_joint')[f])],fill=(0,170,0),width=4)
        ims.append(im.resize((im.width//2,im.height//2)))
    w,h=ims[0].size; sh=Image.new('RGB',(w*4,h*3),'white')
    for i,im in enumerate(ims): sh.paste(im,((i%4)*w,(i//4)*h))
    sh.save(n+'-overlay.jpg',quality=85)
