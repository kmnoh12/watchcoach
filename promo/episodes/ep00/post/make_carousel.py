"""Generate 10-slide 4:5 (1080x1350) Instatoon carousel for EP00.

Reads raw/f01~f12.png (read-only) and writes 4x5/01.jpg~10.jpg + preview.png.
Run: ~/.venvs/pdf/bin/python -I promo/episodes/ep00/post/make_carousel.py
"""
import math
import os
import random
from PIL import Image, ImageDraw, ImageFilter, ImageFont

D = "/Users/kmnoh/Documents/Default Project/워치코치/promo/episodes/ep00/post"
F_KO = "/System/Library/Fonts/AppleSDGothicNeo.ttc"
F_EN = "/System/Library/Fonts/Supplemental/Arial Black.ttf"
F_SERIF = "/System/Library/Fonts/Supplemental/AppleMyungjo.ttf"
if not os.path.exists(F_SERIF):
    F_SERIF = "/Library/Fonts/NanumMyeongjo.otf"

W, H = 1080, 1350


def ko_font(size, weight="heavy"):
    # AppleSDGothicNeo indices: 0=Regular, 4=Medium, 6=SemiBold, 8=Bold, 12=ExtraBold, 14=Heavy
    idx = {"regular": 0, "medium": 4, "semibold": 6, "bold": 8, "extrabold": 12, "heavy": 14}[weight]
    return ImageFont.truetype(F_KO, size, index=idx)


def en_font(size):
    return ImageFont.truetype(F_EN, size)


def serif_font(size):
    return ImageFont.truetype(F_SERIF, size)


def draw_text_centered(draw, text, cx, y, font, fill, stroke_w=0, stroke_fill=(0, 0, 0, 255)):
    w = draw.textlength(text, font=font)
    draw.text((cx - w / 2, y), text, font=font, fill=fill, stroke_width=stroke_w, stroke_fill=stroke_fill)
    return w


def draw_narration_box(img, lines, x, y, font_size=40, align="left", bg=(255, 252, 235, 242), border=(25, 25, 25, 255), text_fill=(20, 20, 20, 255)):
    """Classic Instatoon rectangular narration caption box with crisp border and offset shadow."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    font = ko_font(font_size, "extrabold")
    pad_x, pad_y = 28, 18
    lh = int(font_size * 1.32)
    max_w = max(d.textlength(l, font=font) for l in lines)
    bw = int(max_w + pad_x * 2)
    bh = int(lh * len(lines) + pad_y * 2 - (lh - font_size) * 0.4)

    if align == "center":
        bx = int(x - bw / 2)
    elif align == "right":
        bx = int(x - bw)
    else:
        bx = int(x)
    by = int(y)

    # Offset drop shadow
    d.rounded_rectangle((bx + 7, by + 7, bx + bw + 7, by + bh + 7), radius=10, fill=(0, 0, 0, 120))
    d.rounded_rectangle((bx, by, bx + bw, by + bh), radius=10, fill=bg, outline=border, width=5)

    ty = by + pad_y - 2
    for l in lines:
        lw = d.textlength(l, font=font)
        tx = bx + (bw - lw) / 2 if align == "center" else bx + pad_x
        d.text((tx, ty), l, font=font, fill=text_fill)
        ty += lh

    img.alpha_composite(layer)


def draw_speech_bubble(img, lines, cx, cy, tail_tip=None, font_size=44, highlight_last=False,
                       bg=(255, 255, 255, 248), border=(20, 20, 20, 255), style="normal"):
    """Draw a clean comic speech bubble with optional directional tail."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    fonts = []
    for idx, _ in enumerate(lines):
        if highlight_last and idx == len(lines) - 1:
            fonts.append(ko_font(int(font_size * 1.22), "heavy"))
        else:
            fonts.append(ko_font(font_size, "bold"))

    widths = [d.textlength(l, font=f) for l, f in zip(lines, fonts)]
    heights = [int(f.size * 1.32) for f in fonts]
    pad_x, pad_y = 42, 28
    bw = int(max(widths) + pad_x * 2)
    bh = int(sum(heights) + pad_y * 2 - 10)
    bx0, by0 = int(cx - bw / 2), int(cy - bh / 2)
    bx1, by1 = bx0 + bw, by0 + bh
    rad = 34 if style == "normal" else 22

    # Soft shadow
    d.rounded_rectangle((bx0 + 6, by0 + 8, bx1 + 6, by1 + 8), radius=rad, fill=(0, 0, 0, 90))

    # Tail polygon (drawn before fill so inner stroke merges seamlessly)
    if tail_tip is not None:
        tx, ty = tail_tip
        # Anchor tail on nearest horizontal edge (bottom or top)
        if ty > cy:
            base_y = by1 - 6
            base_x = max(bx0 + 55, min(bx1 - 55, int((cx + tx) / 2)))
            poly = [(base_x - 24, base_y), (base_x + 24, base_y), (tx, ty)]
        else:
            base_y = by0 + 6
            base_x = max(bx0 + 55, min(bx1 - 55, int((cx + tx) / 2)))
            poly = [(base_x - 24, base_y), (base_x + 24, base_y), (tx, ty)]
        # Shadow for tail
        d.polygon([(px + 5, py + 6) for px, py in poly], fill=(0, 0, 0, 80))
        d.polygon(poly, fill=border)

    # Main bubble body
    d.rounded_rectangle((bx0, by0, bx1, by1), radius=rad, fill=bg, outline=border, width=6)

    # Re-fill tail interior in bg so border line doesn't cut across the tail base
    if tail_tip is not None:
        tx, ty = tail_tip
        if ty > cy:
            base_y = by1 - 8
            base_x = max(bx0 + 55, min(bx1 - 55, int((cx + tx) / 2)))
            inner = [(base_x - 17, base_y - 2), (base_x + 17, base_y - 2), (tx, ty - 7)]
        else:
            base_y = by0 + 8
            base_x = max(bx0 + 55, min(bx1 - 55, int((cx + tx) / 2)))
            inner = [(base_x - 17, base_y + 2), (base_x + 17, base_y + 2), (tx, ty + 7)]
        d.polygon(inner, fill=bg)

    # Text lines
    ty = by0 + pad_y
    for l, f, w, h in zip(lines, fonts, widths, heights):
        color = (20, 20, 20, 255)
        d.text((cx - w / 2, ty), l, font=f, fill=color)
        ty += h

    img.alpha_composite(layer)


def draw_thought_bubble(img, lines, cx, cy, trail_points, font_size=46):
    """Cloud-like thought bubble with trailing circles for inner voice."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    font = ko_font(font_size, "bold")
    widths = [d.textlength(l, font=font) for l in lines]
    lh = int(font_size * 1.32)
    bw = int(max(widths) + 110)
    bh = int(lh * len(lines) + 74)
    bx0, by0 = int(cx - bw / 2), int(cy - bh / 2)

    # Cloud puffs around perimeter (even, cozy comic cloud)
    puffs = [
        (cx - bw * 0.34, cy - bh * 0.24, 56),
        (cx - bw * 0.12, cy - bh * 0.30, 60),
        (cx + bw * 0.12, cy - bh * 0.30, 60),
        (cx + bw * 0.34, cy - bh * 0.24, 56),
        (cx - bw * 0.42, cy + 2, 52),
        (cx + bw * 0.42, cy + 2, 52),
        (cx - bw * 0.32, cy + bh * 0.26, 54),
        (cx - bw * 0.10, cy + bh * 0.30, 56),
        (cx + bw * 0.10, cy + bh * 0.30, 56),
        (cx + bw * 0.32, cy + bh * 0.26, 54),
    ]
    # Trailing thought dots
    for px, py, r in trail_points:
        d.ellipse((px - r + 4, py - r + 5, px + r + 4, py + r + 5), fill=(0, 0, 0, 80))
        d.ellipse((px - r, py - r, px + r, py + r), fill=(240, 248, 255, 246), outline=(35, 50, 70, 255), width=5)

    # Outer outline for cloud
    for px, py, r in puffs:
        d.ellipse((px - r - 5, py - r - 5, px + r + 5, py + r + 5), fill=(35, 50, 70, 255))
    d.rounded_rectangle((bx0 + 18, by0 + 12, bx0 + bw - 18, by0 + bh - 12), radius=40, fill=(35, 50, 70, 255))

    # Inner white-blue fill for cloud
    for px, py, r in puffs:
        d.ellipse((px - r, py - r, px + r, py + r), fill=(242, 249, 255, 248))
    d.rounded_rectangle((bx0 + 22, by0 + 16, bx0 + bw - 22, by0 + bh - 16), radius=36, fill=(242, 249, 255, 248))

    ty = cy - (lh * len(lines)) / 2 + 4
    for l, w in zip(lines, widths):
        d.text((cx - w / 2, ty), l, font=font, fill=(35, 55, 80, 255))
        ty += lh

    img.alpha_composite(layer)


def draw_sweat_drop(img, cx, cy, scale=1.0):
    """Crisp anime/webtoon blue sweat drop."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    pts = []
    for i in range(40):
        t = i / 40.0 * 2 * math.pi
        # Teardrop parametric
        x = 20 * math.sin(t) * (0.55 + 0.45 * math.sin(t / 2))
        y = -32 * math.cos(t)
        pts.append((cx + x * scale, cy + y * scale))
    # Simpler clean teardrop polygon
    top = (cx, cy - 34 * scale)
    r = 18 * scale
    d.polygon([top, (cx - r * 0.95, cy + 4 * scale), (cx + r * 0.95, cy + 4 * scale)], fill=(120, 215, 255, 245))
    d.ellipse((cx - r, cy - 10 * scale, cx + r, cy + 26 * scale), fill=(120, 215, 255, 245))
    # Outline
    d.line([top, (cx - r * 0.96, cy + 4 * scale)], fill=(20, 45, 75, 255), width=max(3, int(4 * scale)))
    d.line([top, (cx + r * 0.96, cy + 4 * scale)], fill=(20, 45, 75, 255), width=max(3, int(4 * scale)))
    d.arc((cx - r, cy - 10 * scale, cx + r, cy + 26 * scale), start=10, end=170, fill=(20, 45, 75, 255), width=max(3, int(4 * scale)))
    # Gloss highlight
    d.ellipse((cx - 7 * scale, cy + 2 * scale, cx - 1 * scale, cy + 12 * scale), fill=(255, 255, 255, 230))
    img.alpha_composite(layer)


def draw_gloom_lines(img, x0, y0, width=180, height=160, count=7):
    """Classic manga vertical depression/gloom lines."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    # Dark blue-gray subtle gradient backdrop
    for row in range(height):
        alpha = int(115 * (1.0 - row / height))
        d.line([(x0 - 15, y0 + row), (x0 + width + 15, y0 + row)], fill=(25, 40, 65, alpha))
    for i in range(count):
        lx = x0 + int(width * i / max(1, count - 1))
        seg_h = int(height * (0.72 + 0.28 * ((i * 37) % 5) / 4))
        for row in range(seg_h):
            alpha = int(220 * (1.0 - row / seg_h))
            d.line([(lx, y0 + row), (lx, y0 + row + 1)], fill=(20, 30, 50, alpha), width=5)
    img.alpha_composite(layer)


def draw_speedlines(img, cx, cy, color=(255, 242, 117, 150), count=38, inner_r=360, outer_r=860):
    """Radial comic focus lines around screen edges."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    rng = random.Random(42)
    for i in range(count):
        ang = (i / count) * 2 * math.pi + rng.uniform(-0.03, 0.03)
        r0 = inner_r + rng.uniform(-35, 55)
        r1 = outer_r
        w = rng.uniform(0.010, 0.022)
        p0 = (cx + r0 * math.cos(ang), cy + r0 * math.sin(ang))
        p1 = (cx + r1 * math.cos(ang - w), cy + r1 * math.sin(ang - w))
        p2 = (cx + r1 * math.cos(ang + w), cy + r1 * math.sin(ang + w))
        d.polygon([p0, p1, p2], fill=color)
    img.alpha_composite(layer)


def draw_sound_waves(img, cx, cy, radii, start_deg, end_deg, color, width=10):
    """Draw pulsing comic soundwave arcs."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    for idx, r in enumerate(radii):
        a = max(90, color[3] - idx * 35)
        c = (color[0], color[1], color[2], a)
        d.arc((cx - r, cy - r, cx + r, cy + r), start=start_deg, end=end_deg, fill=(0, 0, 0, min(180, a)), width=width + 6)
        d.arc((cx - r, cy - r, cx + r, cy + r), start=start_deg, end=end_deg, fill=c, width=width)
    img.alpha_composite(layer)


def draw_yellow_lyric(img, text, cy, size=56):
    """Bold Arial Black yellow pop-song lyric with crisp black outline & subtle glow."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    f = en_font(size)
    while d.textlength(text, font=f) > 940 and size > 32:
        size -= 2
        f = en_font(size)
    # Note prefix in Korean gothic (Arial Black lacks musical note glyph)
    note_f = ko_font(size, "heavy")
    note = "♪ "
    nw = d.textlength(note, font=note_f)
    tw = d.textlength(text, font=f)
    x0 = (W - (nw + tw)) / 2
    d.text((x0, cy), note, font=note_f, fill=(255, 242, 117, 255), stroke_width=8, stroke_fill=(15, 15, 15, 255))
    d.text((x0 + nw, cy + 2), text, font=f, fill=(255, 242, 117, 255), stroke_width=8, stroke_fill=(15, 15, 15, 255))
    img.alpha_composite(layer)


def draw_crumbling_mission_and_ballad(img):
    """Slide 6 signature comic panel:
    'I'm a man on a mission' shatters & dissolves into yellow dust particles downward,
    while pink-white ballad lyric '♪ 꿈꾸던 어른이 되었나요~' invades right over it!
    """
    # 1. Soft pink ballad wave invading from top-left / outside earcup
    draw_sound_waves(img, cx=780, cy=560, radii=[250, 320, 395], start_deg=115, end_deg=235,
                     color=(255, 185, 218, 225), width=11)

    # 2. Crumbling yellow 'I'm a man on a mission' breaking apart below
    words = [
        ("I'm", 175, 1025, -14, 150),
        ("a", 315, 1058, 12, 130),
        ("man", 390, 1072, -9, 125),
        ("on", 565, 1096, 18, 105),
        ("a", 675, 1082, -16, 95),
        ("mission", 735, 1118, 11, 115),
    ]
    f_en = en_font(44)
    rng = random.Random(7)
    for word, wx, wy, angle, alpha in words:
        tmp = Image.new("RGBA", (320, 110), (0, 0, 0, 0))
        td = ImageDraw.Draw(tmp)
        td.text((20, 22), word, font=f_en, fill=(255, 242, 117, alpha), stroke_width=5, stroke_fill=(20, 20, 20, alpha))
        rot = tmp.rotate(angle, resample=Image.BICUBIC, expand=True)
        img.alpha_composite(rot, (int(wx - 20), int(wy - 20)))

    # Yellow dust / crumbling particles drifting off the broken words
    dust = Image.new("RGBA", img.size, (0, 0, 0, 0))
    dd = ImageDraw.Draw(dust)
    for _ in range(95):
        px = rng.randint(140, 940)
        py = rng.randint(995, 1215)
        r = rng.randint(2, 7)
        a = rng.randint(65, 210)
        dd.ellipse((px - r, py - r, px + r, py + r), fill=(255, 242, 117, a))
    # Subtle comic "파사삭..." SFX next to crumbling letters
    dd.text((760, 1030), "파사삭...", font=ko_font(30, "bold"), fill=(255, 242, 117, 200),
            stroke_width=4, stroke_fill=(20, 20, 20, 200))
    img.alpha_composite(dust)

    # 3. Invading ballad lyric right on top with warm pink glow
    glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    ballad = "♪ 꿈꾸던 어른이 되었나요~"
    bf = serif_font(62)
    bw = gd.textlength(ballad, font=bf)
    bx = (W - bw) / 2
    by = 930
    gd.text((bx, by), ballad, font=bf, fill=(255, 130, 190, 220), stroke_width=14, stroke_fill=(255, 130, 190, 180))
    glow = glow.filter(ImageFilter.GaussianBlur(10))
    img.alpha_composite(glow)

    top = Image.new("RGBA", img.size, (0, 0, 0, 0))
    td = ImageDraw.Draw(top)
    td.text((bx, by), ballad, font=bf, fill=(255, 232, 244, 255), stroke_width=8, stroke_fill=(75, 18, 48, 255))
    # Shock "!!" comic mark near Aqua's head/earcup
    td.text((195, 420), "?!", font=ko_font(120, "heavy"), fill=(255, 242, 117, 255),
            stroke_width=10, stroke_fill=(20, 20, 20, 255))
    img.alpha_composite(top)

    # Comic footnote box at top-left explaining what just happened
    draw_narration_box(img, ["※ 노캔 뚫고 들어온 헬스장 발라드"], x=70, y=75, font_size=36,
                       bg=(255, 240, 248, 242), border=(110, 30, 70, 255), text_fill=(85, 20, 55, 255))


def draw_cover_title(img):
    """Slide 1: Instatoon cover title banner at top + swipe badge."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    # Top dark vignette gradient for crisp title contrast
    for y in range(440):
        a = int(165 * (1.0 - y / 440))
        d.line([(0, y), (W, y)], fill=(10, 15, 22, a))

    # EP.00 pill badge
    badge_text = "워치코치 EP.00"
    bf = ko_font(30, "extrabold")
    bw = int(d.textlength(badge_text, font=bf) + 46)
    bx0 = int((W - bw) / 2)
    d.rounded_rectangle((bx0, 70, bx0 + bw, 124), radius=27, fill=(255, 242, 117, 255), outline=(15, 15, 15, 255), width=4)
    d.text((bx0 + 23, 80), badge_text, font=bf, fill=(18, 18, 18, 255))

    # Main 2-line punchy title
    f1 = ko_font(78, "heavy")
    f2 = ko_font(96, "heavy")
    draw_text_centered(d, "고중량 스쿼트 직전", W / 2, 152, f1, fill=(255, 255, 255, 255), stroke_w=10, stroke_fill=(15, 15, 15, 255))
    draw_text_centered(d, "헬스장 대참사", W / 2, 248, f2, fill=(255, 242, 117, 255), stroke_w=12, stroke_fill=(15, 15, 15, 255))

    # Bottom-right subtle swipe cue (kept well inside safe area)
    cue = "밀어서 보기 ▶"
    cf = ko_font(30, "bold")
    cw = int(d.textlength(cue, font=cf) + 34)
    cx0 = W - cw - 70
    cy0 = H - 145
    d.rounded_rectangle((cx0, cy0, cx0 + cw, cy0 + 52), radius=26, fill=(15, 15, 15, 195), outline=(255, 255, 255, 180), width=3)
    d.text((cx0 + 17, cy0 + 10), cue, font=cf, fill=(255, 255, 255, 245))
    img.alpha_composite(layer)


def build_slides():
    os.makedirs(f"{D}/4x5", exist_ok=True)
    specs = [
        ("f01", 440, "slide1"),
        ("f02", 280, "slide2"),
        ("f03", 250, "slide3"),
        ("f04", 220, "slide4"),
        ("f05", 150, "slide5"),
        ("f06", 120, "slide6"),
        ("f08", 280, "slide7"),
        ("f09", 180, "slide8"),
        ("f10", 140, "slide9"),
        ("f12", 120, "slide10"),
    ]

    thumbs = []
    for idx, (raw_name, crop_y, kind) in enumerate(specs, 1):
        im = Image.open(f"{D}/raw/{raw_name}.png").convert("RGBA").crop((0, crop_y, W, crop_y + H))

        if kind == "slide1":
            draw_cover_title(im)

        elif kind == "slide2":
            draw_narration_box(im, ["고중량 스쿼트 직전, 노캔 풀가동"], x=70, y=75, font_size=38)
            draw_sweat_drop(im, 415, 260, scale=0.85)
            draw_yellow_lyric(im, "I'm never gonna ever stop", cy=1110, size=50)

        elif kind == "slide3":
            draw_sound_waves(im, cx=780, cy=520, radii=[210, 275, 345], start_deg=125, end_deg=235,
                             color=(255, 242, 117, 235), width=10)
            layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
            d = ImageDraw.Draw(layer)
            d.text((130, 390), "둥— 둥—", font=ko_font(54, "heavy"), fill=(255, 242, 117, 245),
                   stroke_width=8, stroke_fill=(15, 15, 15, 255))
            im.alpha_composite(layer)
            draw_yellow_lyric(im, "I won't waste another minute", cy=1110, size=48)

        elif kind == "slide4":
            draw_speedlines(im, W / 2, H / 2 - 40, color=(255, 242, 117, 115), count=34, inner_r=380, outer_r=860)
            layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
            d = ImageDraw.Draw(layer)
            d.text((735, 310), "흡—!!", font=ko_font(68, "heavy"), fill=(255, 255, 255, 255),
                   stroke_width=9, stroke_fill=(15, 15, 15, 255))
            im.alpha_composite(layer)
            draw_yellow_lyric(im, "No, I won't", cy=1110, size=58)

        elif kind == "slide5":
            draw_speedlines(im, W / 2, H / 2, color=(255, 242, 117, 150), count=44, inner_r=370, outer_r=860)
            draw_yellow_lyric(im, "I'm a man on a mission", cy=1110, size=54)

        elif kind == "slide6":
            draw_crumbling_mission_and_ballad(im)

        elif kind == "slide7":
            draw_gloom_lines(im, x0=235, y0=120, width=185, height=160, count=7)
            draw_sweat_drop(im, 455, 255, scale=0.95)
            draw_narration_box(im, ["결국 한 번도 못 앉고 도로 걸었다…"], x=70, y=75, font_size=38)
            # Lingering faint pink ballad lyric
            layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
            d = ImageDraw.Draw(layer)
            bf = serif_font(44)
            draw_text_centered(d, "♪ 꿈꾸던 어른이 되었나요~", W / 2, 1120, bf,
                               fill=(255, 218, 238, 235), stroke_w=6, stroke_fill=(75, 18, 48, 230))
            im.alpha_composite(layer)

        elif kind == "slide8":
            draw_sweat_drop(im, 710, 445, scale=0.95)
            draw_speech_bubble(
                im,
                ["저기요, 죄송한데…", "헬스장에서 발라드 좀", "안 틀어주시면 안 돼요?"],
                cx=540, cy=1050,
                tail_tip=(795, 865),
                font_size=42,
            )

        elif kind == "slide9":
            layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
            d = ImageDraw.Draw(layer)
            d.text((640, 825), "타닥 타닥…", font=ko_font(34, "bold"), fill=(255, 255, 255, 235),
                   stroke_width=6, stroke_fill=(25, 25, 25, 235))
            im.alpha_composite(layer)
            draw_speech_bubble(
                im,
                ["이거 인기가요 1위 한 노래인데,", "그냥 들으세요."],
                cx=540, cy=1075,
                tail_tip=(375, 885),
                font_size=42,
                highlight_last=True,
                bg=(255, 248, 252, 248),
            )

        elif kind == "slide10":
            draw_gloom_lines(im, x0=275, y0=485, width=360, height=225, count=10)
            draw_sweat_drop(im, 710, 560, scale=1.05)
            draw_thought_bubble(
                im,
                ["아… 환불해야 하나.."],
                cx=540, cy=1065,
                trail_points=[(520, 880, 18), (505, 830, 11)],
                font_size=48,
            )

        out_rgb = im.convert("RGB")
        out_path = f"{D}/4x5/{idx:02d}.jpg"
        out_rgb.save(out_path, quality=95)
        thumbs.append(out_rgb.resize((360, 450), Image.LANCZOS))
        print(f"SAVED {out_path}")

    # Build 5x2 contact sheet preview.png
    sheet = Image.new("RGB", (360 * 5, 450 * 2), (20, 20, 20))
    for i, th in enumerate(thumbs):
        sheet.paste(th, ((i % 5) * 360, (i // 5) * 450))
    sheet.save(f"{D}/preview.png")
    print(f"SAVED {D}/preview.png")


if __name__ == "__main__":
    build_slides()
