from PIL import Image
import glob,os
from concurrent.futures import ThreadPoolExecutor
W="promo/landing/tmp/";O="web/img/"
def go(a):
    n,d,cols,w,h=a
    fs=[Image.open(f).convert("RGBA") for f in sorted(glob.glob(W+f"{d}/frames/{n}__*.png"))]
    b=[f.getbbox() for f in fs]; b=(min(x[0] for x in b),min(x[1] for x in b),max(x[2] for x in b),max(x[3] for x in b))
    H=len(fs)//2;kb=0
    for s in (0,1):
        g=fs[s*H:(s+1)*H];S=Image.new("RGBA",(w*cols,h*-(-H//cols)))
        for i,f in enumerate(g): S.paste(f.crop(b).resize((w,h),Image.LANCZOS),(i%cols*w,i//cols*h))
        S.save(O+f"{n}_{s}.webp",quality=74,method=5,alpha_quality=85);kb+=os.path.getsize(O+f"{n}_{s}.webp")//1024
    if os.path.exists(O+n+".webp"): os.remove(O+n+".webp")
    r=(b[2]-b[0])/(b[3]-b[1]);return n,len(fs),b,"비율",round(r,3),round(w/h,3),kb,S.size
with ThreadPoolExecutor(4) as e:
    for r in e.map(go,[("hammer_curl","f2",6,423,1000),("lat_pull_down","f2",4,436,640),("barbell_squat","f2",4,585,640),("cardio_treadmill","f3",6,554,583),("conventional_deadlift","f3",4,406,595),("dumbbell_lateral_raise","f3",4,299,602)]): print(r)
