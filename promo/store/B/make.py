"""Korean store studies. Run from the project root with the supplied raw captures.

For the phone use StoreCaptureKoTempTest.capture02Workout3d at 360x780 xxxhdpi
and put the result in promo/store/B/raw/phone/store_ko_02_retake.png. Wear takes the
900px counting and rest captures in promo/store/B/raw/wear. Place the originals
store_ko_03_sets_rest.png and store_ko_05_stats.png with the phone capture.
The callouts describe this particular set (7 of 10, 50 to 55 kg).

mkdir -p promo/store/B/art
blender -b --factory-startup -t 3 --python-exit-code 1 -P promo/store/B/render_devices.py -- phone
for kind in watch_a watch_b; do
    blender -b --factory-startup -t 3 --python-exit-code 1 -P promo/store/B/render_devices.py -- "$kind" promo/models/galaxy_watch8.blend
done
python3 promo/store/B/make.py B  # macOS, Pillow 11 + numpy
"""
from math import sin, cos, radians
from pathlib import Path
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter

OUT = Path(__file__).resolve().parent
L = Image.Resampling.LANCZOS
AQUA, WHITE, GOLD = '#63d6de', '#f6fafc', '#ffde70'
INK, TEAL = '#07232b', '#007a83'
PORTRAIT, WIDE = (1080,1920), (1024,500)
PHONE = OUT / 'raw/phone/store_ko_02_workout_3d.png'
RETAKE = OUT / 'raw/phone/store_ko_02_retake.png'
if RETAKE.exists():
    PHONE = RETAKE


def fit(im, width):
    return im.resize((width, round(im.height*width/im.width)), L)


def title(line, pt, weight=16):
    # Typeset on a 3x grid and align to the ink instead of the em box.
    font = ImageFont.truetype('/System/Library/Fonts/AppleSDGothicNeo.ttc', 3*pt, index=weight)
    width = int(font.getlength(''.join(s for s, _ in line))) + pt
    im = Image.new('RGBA', (width, pt*5))
    pen, x = ImageDraw.Draw(im), pt//3
    for phrase, color in line:
        for c in phrase:
            pen.text((round(x), pt//3), c, fill=color, font=font)
            x += font.getlength(c) - .073*pt
    im = im.crop(im.getbbox())
    return fit(im,round(im.width/3))


def stage(side, size=PORTRAIT, rest=False):
    w,h = size
    y,x = np.mgrid[0:h,0:w].astype('float32')
    x, y = x/w, y/h
    if side == 'A':
        t = np.clip(.34*x + .85*y - .12,0,1)
        ramp = [(0,'f2fcfc'),(.5,'a0eef0'),(1,'42bbc9')]
        if rest:
            ramp = [(0,'f4fcfb'),(.5,'fff5d4'),(1,'ffde70')]
    else:
        t = np.exp(-((x-.5)**2*2.5+(y-.62)**2*4.5))
        ramp = [(0,'06090b'),(.48,'0d171d'),(1,'234954')]
        if rest:
            ramp = [(0,'06090d'),(.48,'191c20'),(1,'554c30')]
    rgb = np.array([list(bytes.fromhex(c)) for _,c in ramp])
    return Image.fromarray(np.stack([np.interp(t,[k for k,_ in ramp],ch) for ch in rgb.T],-1).round().astype('uint8'))


def place(bg, art, cx, cy, shadow=False):
    x,y = round(cx-art.width/2), round(cy-art.height/2)
    assert x>=0 and y>=0 and x+art.width<=bg.width and y+art.height<=bg.height, (art.size,x,y)
    if shadow:
        k = min(1,art.width/580)
        for radius,dx,dy,alpha in [(31,10,23,.23),(6,2,5,.26)]:
            depth = Image.new('L',bg.size)
            depth.paste(art.getchannel('A'), (x+round(dx*k),y+round(dy*k)))
            depth = depth.filter(ImageFilter.GaussianBlur(radius*k))
            bg.paste('#011119',(0,0,*bg.size),depth.point(lambda v:v*alpha))
    bg.paste(art,(x,y),art)


def device(side, kind, width, angle=0):
    phone = kind == 'phone'
    name = 'phone' if phone else 'watch_'+side.lower()
    product = Image.open(OUT/f'art/{name}.png').convert('RGBA')
    if phone:
        screen = Image.open(PHONE).convert('RGB')
        assert screen.size == (1440,3120)
        screen = fit(screen,944)
        mask = Image.new('L',screen.size)
        d = ImageDraw.Draw(mask)
        d.rounded_rectangle((0,0,943,screen.height-1),47,fill=255)
        d.ellipse((450,42,494,84),fill=0)
        product.paste(screen,(78,(2200-screen.height)//2),mask)
    else:
        fname = '01_counting' if kind=='count' else '02_rest'
        screen = Image.open(OUT/f'raw/wear/wear_ko_{fname}_hi.png').convert('RGB')
        assert screen.size == (900,900)
        # 37.3 mm at 25 px/mm plus a 2 px bleed under the glass.
        yaw = .085 if side=='A' else 0
        dims = (round(936/(1+yaw*yaw)**.5),936)
        mask = Image.new('L',dims)
        ImageDraw.Draw(mask).ellipse((0,0,dims[0]-1,dims[1]-1),fill=255)
        product.paste(screen.resize(dims,L),(950-dims[0]//2,482),mask)
    if angle:
        product = product.rotate(angle,Image.Resampling.BICUBIC,expand=True)
    return fit(product.crop(product.getbbox()),width)


# A keeps the paired, tilted product shots. The questions and pen marks sit
# outside the screens, like a coach's notes on a training photo.
BLUE = '#2144cc'
ROOT = OUT.parents[2]
REST = OUT/'raw/phone/store_ko_03_sets_rest.png'
STATS = OUT/'raw/phone/store_ko_05_stats.png'
ICON = ROOT/'phone/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png'


def lettering(text, size, color, tracking=-.035):
    path = ROOT/'promo/parts/fonts/Cafe24Ssurround.ttf'
    font = ImageFont.truetype(str(path), size*3)
    im = Image.new('RGBA', (int(font.getlength(text)+size*4), size*5))
    x, pen = size, ImageDraw.Draw(im)
    for letter in text:
        pen.text((round(x),0),letter,font=font,fill=color)
        x += font.getlength(letter) + tracking*size*3
    im = im.crop(im.getbbox())
    return fit(im,round(im.width/3))


def turn(im, angle):
    im = im.rotate(angle,Image.Resampling.BICUBIC,expand=True)
    return im.crop(im.getbbox())


def left(bg, im, x, y):
    place(bg,im,x+im.width/2,y)


def stroke(bg, paths, color=BLUE, width=9):
    # Bezier pen strokes in poster coordinates, drawn at 3x for smooth curves.
    for path in paths:
        pts = np.array(path,float)
        if len(pts)==4:
            u = np.linspace(0,1,81)[:,None]
            pts = ((1-u)**3*pts[0]+3*u*(1-u)**2*pts[1]
                   +3*u*u*(1-u)*pts[2]+u**3*pts[3])
        origin = np.floor(pts.min(0)-width).astype(int)
        extent = np.ceil(pts.max(0)+width-origin).astype(int)
        img = Image.new('RGBA', tuple(extent*3))
        d = ImageDraw.Draw(img)
        xy = [tuple(p) for p in (pts-origin)*3]
        d.line(xy,fill=color,width=3*width,joint='curve')
        r=width*1.5
        for x,y in (xy[0], xy[-1]):
            d.ellipse((x-r,y-r,x+r,y+r),fill=color)
        img=img.resize(tuple(extent),L)
        bg.paste(img,tuple(origin),img)


def question(text):
    words = lettering(text,54,WHITE)
    w = words.width+88
    bubble = Image.new('RGBA',(w*3,396))
    d = ImageDraw.Draw(bubble)
    d.rounded_rectangle((0,0,w*3-1,314),radius=156,fill=INK)
    d.polygon([(156,273),(282,277),(166,395)],fill=INK)
    bubble = fit(bubble,w)
    place(bubble,words,w/2,53)
    return turn(bubble,4)


def heading_a(bg, n):
    question_text, first, second = {
        1: ('몇 개 했더라?', '손목 움직임으로', '횟수 자동 측정'),
        2: ('오늘은 몇 kg 들까?', '지난번과 오늘의', '무게·횟수 비교'),
        4: ('다음 세트는 언제?', '세트가 끝나면', '휴식 타이머 시작'),
    }[n]
    left(bg,question(question_text),68,145)
    main = lettering(first,119,INK)
    accent = lettering(second,133,BLUE)
    left(bg,main,72,304)
    left(bg,accent,72,450)
    x = 72+accent.width
    stroke(bg,[[(82,549),(x*.4,521),(x*.76,521),(x,538)]],BLUE,9)


def note(bg, text, cx, cy, size=62, angle=7):
    place(bg,turn(lettering(text,size,BLUE),angle),cx,cy)


def panel(src, bounds, width, radius=34):
    # Use only the original pixels of the Compose capture, including its labels.
    im = Image.open(src).convert('RGBA').crop(bounds)
    mask = Image.new('L',im.size)
    ImageDraw.Draw(mask).rounded_rectangle((0,0,im.width-1,im.height-1),radius,fill=255)
    im.putalpha(mask)
    return fit(im,width)


def set_phone(bg, side, cx, y, width, angle, row_width):
    phone = device(side,'phone',width,angle)
    place(bg,phone,cx,y,True)
    row = panel(PHONE,(64,1786,1376,1994),row_width)
    # The 3120px screenshot is 2045px high in the 2200px device render.
    k = width / (1022*cos(radians(angle))+2115*sin(radians(angle)))
    offset = ((1890-1560)*2045/3120-2.5)*k
    if angle:
        row = turn(row,angle)
    place(bg,row,cx-6*k+offset*sin(radians(angle)),y+offset*cos(radians(angle)),True)


def poster_a(n):
    bg = stage('A',rest=n==4)
    heading_a(bg,n)
    if n==1:
        place(bg,device('A','phone',655,-7),688,1194,True)
        place(bg,device('A','count',525,10),362,1450,True)
        note(bg,'목표 10회까지',220,732,46)
        note(bg,'3회만 더!',233,824,80)
        stroke(bg,[[(137,902),(41,1023),(47,1143),(121,1201)],
                   [(73,1204),(125,1205),(128,1155)]])
    elif n==2:
        set_phone(bg,'A',630,1216,708,7,740)
        note(bg,'3세트 중량',157,994,45)
        note(bg,'+5kg',167,1083,84)
        stroke(bg,[[(86,1164),(49,1294),(120,1396),(237,1381)],
                   [(196,1349),(242,1381),(205,1420)]])
    else:
        place(bg,device('A','rest',644,9),662,1074,True)
        note(bg,'10초씩',214,870,67)
        note(bg,'조절',235,957,78)
        stroke(bg,[[(137,1033),(100,1134),(208,1194),(325,1167)],
                   [(287,1135),(330,1167),(302,1209)]])
        place(bg,panel(REST,(0,2459,1440,3064),864,54),540,1658,True)
    return bg


def feature_a():
    bg = stage('A',WIDE)
    place(bg,fit(Image.open(ICON).convert('RGBA'),90),102,123,True)
    left(bg,title([('워치코치',INK)],69),166,123)
    left(bg,lettering('횟수는 자동으로',70,INK),58,258)
    left(bg,lettering('기록은 세트별로',70,BLUE),58,346)
    stroke(bg,[[(66,401),(191,384),(375,385),(524,395)]],BLUE,6)
    place(bg,device('A','phone',232,-7),850,236,True)
    place(bg,device('A','count',207,9),710,305,True)
    return bg


# B keeps each device face-on and frames it as a precision instrument. The
# outer graduations belong to the backdrop, never to the app screenshot.
SILVER = '#dde9ed'


def dial(bg, center, radius, accent, scale=1):
    cx,cy = center
    S = 3
    r = round(radius*1.16)
    ring = Image.new('RGBA',(2*r*S,2*r*S))
    d = ImageDraw.Draw(ring)
    for i in range(180):
        t = radians(i*2)
        # Leave the vertical axis open for strap and headline.
        f = abs(cos(t))**2
        if f < .23:
            continue
        major = i%5==0
        length = (33 if major else 13)*scale
        alpha = round(f*(165 if major else 90))
        rgb = bytes.fromhex(accent[1:]) if major else (178,204,213)
        pts = [((r+x*cos(t))*S,(r+x*sin(t))*S) for x in (radius,radius+length)]
        d.line(pts,fill=(*rgb,alpha),width=round(S*scale*(3.25 if major else 2)))
    ring = fit(ring,2*r)
    bg.paste(ring,(cx-r,cy-r),ring)


def heading_b(bg, n):
    accent = GOLD if n == 4 else AQUA
    pre, key, detail = {
        1: ('횟수 ', '자동 측정', '워치로 세고 폰에서 바로 확인'),
        2: ('기록과 ', '통계', '무게와 횟수를 세트별로 비교'),
        4: ('휴식 ', '타이머', '세트 후 자동 시작 · 10초씩 조절'),
    }[n]
    place(bg, title([(pre, WHITE), (key, accent)], 145), 540, 158)
    place(bg, title([(detail, SILVER)], 69, 6), 540, 310)


def evidence(bg, crop, cx, cy, radius=34):
    # A thin editorial keyline around the original capture.
    w, h = crop.width+6, crop.height+6
    border = Image.new('RGBA',(3*w,3*h))
    ImageDraw.Draw(border).rounded_rectangle((0,0,3*w-1,3*h-1),
                                             3*(radius+3),fill='#475760')
    plate = fit(border,w)
    plate.alpha_composite(crop,(3,3))
    place(bg,plate,cx,cy,True)


def poster_b(n):
    bg = stage('B', rest=n == 4)
    heading_b(bg, n)
    # Keep the dial centred across the three posters.
    dial(bg, (540, 895), 428, GOLD if n == 4 else AQUA)
    if n == 2:
        # Enlarge the log and let the lower controls recede behind the stats.
        # Finish the fade before the gap between cards so no text peeks through.
        backdrop = bg.copy()
        set_phone(bg, 'B', 540, 1084, 650, 0, 793)
        fade = np.clip((np.arange(bg.height) - 1320) / 78, 0, 1)
        fade = fade * fade * (3 - 2 * fade)
        mask = Image.fromarray(np.rint(fade * 255).astype('uint8')[:, None])
        bg.paste(backdrop, mask=mask.resize(bg.size))
        # Match the two original stats cards by height, preserving their aspect.
        volume = panel(STATS, (80, 496, 1360, 1729), 407, 48)
        muscles = panel(STATS, (80, 1785, 1360, 2790), 499, 48)
        evidence(bg, volume, 273, 1643, 16)
        evidence(bg, muscles, 760, 1643, 20)
    else:
        watch = device('B', 'count' if n == 1 else 'rest', 642)
        place(bg, watch, 540, 895, True)
        if n == 1:
            crop = panel(PHONE, (64, 401, 1376, 1036), 872, 42)
        else:
            crop = panel(REST, (0, 2459, 1440, 3064), 928, 54)
        evidence(bg, crop, 540, 1643, round(crop.width * .034))
    return bg


def feature_b():
    bg = stage('B', WIDE)
    dial(bg, (650, 278), 149, AQUA, .38)
    left(bg, title([('워치', WHITE), ('코치', AQUA)], 122), 54, 144)
    for i, text in enumerate(('횟수 자동 측정', '세트 기록과 통계')):
        left(bg, title([(text, SILVER)], 60, 6), 58, 270 + 75*i)
    place(bg, device('B', 'phone', 207), 865, 250, True)
    place(bg, device('B', 'count', 243), 650, 278, True)
    return bg


def publish(side):
    dest = OUT/'out'/side
    dest.mkdir(parents=True, exist_ok=True)
    sheet = Image.new('RGB',(948,1012),'#dfe4e6')
    poster, feature = (poster_a,feature_a) if side=='A' else (poster_b,feature_b)
    for i,n in enumerate((1,2,4,0)):
        file = f'phone_{n:02}' if n else 'feature'
        im = poster(n) if n else feature()
        im.save(dest/(file+'_ko.png'))
        if i<3:
            sheet.paste(fit(im,300),(12+i*312,12))
        else:
            sheet.paste(fit(im,924),(12,557))
    sheet.save(OUT/f'out/sheet_{side}.png')


if __name__=='__main__':
    for side in sys.argv[1:] or ['A','B']:
        publish(side)
