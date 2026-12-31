# 기기 렌더의 그림자만 골라 색을 입히고, 네모난 가장자리를 없앤다
import sys
from PIL import Image,ImageDraw,ImageFilter,ImageChops
W="promo/landing/tmp/dev/"
def go(n,tint):
    i=Image.open(W+n+".png").convert("RGBA");r,g,b,a=i.split();w,h=i.size
    hot=ImageChops.lighter(ImageChops.lighter(r,g),b).point(lambda v:255 if v>38 else 0)
    solid=ImageChops.multiply(hot,a.point(lambda v:255 if v>200 else 0)).filter(ImageFilter.MaxFilter(5))
    c=Image.new("L",(w+2,h+2),0);c.paste(solid,(1,1));ImageDraw.floodfill(c,(0,0),128)
    body=c.point(lambda v:0 if v==128 else 255).crop((1,1,w+1,h+1)).filter(ImageFilter.MinFilter(5)).filter(ImageFilter.GaussianBlur(.8))
    # 가장자리 창: 바깥 22%에서 부드럽게 0
    e=Image.new("L",(w,h),0);m=int(min(w,h)*.10);ImageDraw.Draw(e).rectangle((m,m,w-m,h-m),fill=255);e=e.filter(ImageFilter.GaussianBlur(m*.42))
    sh=a.point(lambda v:int(max(0,(v/255-.13)/.87)*.62*255)).filter(ImageFilter.GaussianBlur(3));sh=ImageChops.multiply(sh,e)
    base=Image.merge("RGBA",(*Image.new("RGB",(w,h),tint).split(),sh))
    dev=Image.merge("RGBA",(r,g,b,ImageChops.multiply(body,a.point(lambda v:255 if v>150 else v))))
    base.alpha_composite(dev);base.save(("promo/landing/frames/" if n.startswith("pair") else "web/img/")+n+".webp",quality=92 if n.startswith("pair") else 88,method=5)
    print(n,[base.getpixel(p)[3] for p in ((0,0),(w//2,0),(w-1,h//2),(w//2,h-1))])
TINT={"watch_aqua":(6,62,70),"watch_gold":(112,66,0),"phone":(6,62,70),"pair_routine":(0,0,0),"pair_end":(6,62,70)}
for n in sys.argv[1:] or TINT: go(n,TINT[n])
