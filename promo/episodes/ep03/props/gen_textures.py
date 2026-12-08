"""Generate crisp PIL textures for WatchCoach EP03 3D props."""
import os
from PIL import Image, ImageDraw, ImageFont

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
TEX_DIR = os.path.join(BASE_DIR, "tex")
os.makedirs(TEX_DIR, exist_ok=True)

FONT_BOLD = r"C:\Windows\Fonts\malgunbd.ttf"
FONT_REG = r"C:\Windows\Fonts\malgun.ttf"


def load_font(path, size):
    try:
        return ImageFont.truetype(path, size)
    except Exception:
        return ImageFont.load_default()


def make_water_bottle_label():
    """2048x512 wrap-around label for Korean 2L water bottle ('맑은샘물 2L')."""
    W, H = 2048, 512
    img = Image.new("RGBA", (W, H), (242, 249, 255, 255))
    draw = ImageDraw.Draw(img)

    # Top and bottom crisp sky-blue accent bands
    draw.rectangle([0, 0, W, 38], fill=(18, 112, 212, 255))
    draw.rectangle([0, H - 38, W, H], fill=(18, 112, 212, 255))
    draw.rectangle([0, 38, W, 48], fill=(110, 188, 245, 255))
    draw.rectangle([0, H - 48, W, H - 38], fill=(110, 188, 245, 255))

    # Subtle stylized mountain & water wave across the entire wrap
    pts_bg = [
        (0, 380), (220, 260), (420, 340), (680, 220), (960, 350),
        (1240, 230), (1520, 330), (1800, 240), (W, 370), (W, H - 48), (0, H - 48)
    ]
    draw.polygon(pts_bg, fill=(214, 237, 255, 255))

    pts_fg = [
        (0, 415), (300, 340), (620, 405), (1024, 330),
        (1400, 400), (1750, 340), (W, 410), (W, H - 48), (0, H - 48)
    ]
    draw.polygon(pts_fg, fill=(166, 214, 250, 255))

    # Front panel centered at X = 512 (and repeated slightly smaller on opposite face X = 1536)
    f_title = load_font(FONT_BOLD, 118)
    f_sub = load_font(FONT_BOLD, 44)
    f_vol = load_font(FONT_BOLD, 66)
    f_small = load_font(FONT_REG, 28)

    for cx in (512, 1536):
        # Clean white pill backdrop behind brand text for maximum readability
        draw.rounded_rectangle(
            [cx - 330, 82, cx + 330, 380],
            radius=36,
            fill=(255, 255, 255, 238),
            outline=(30, 130, 225, 255),
            width=6,
        )
        # Water drop icon above title
        draw.ellipse([cx - 22, 104, cx + 22, 148], fill=(24, 132, 230, 255))
        draw.polygon([(cx, 88), (cx - 20, 122), (cx + 20, 122)], fill=(24, 132, 230, 255))

        # Main Korean brand title
        title = "맑은샘물"
        bbox = draw.textbbox((0, 0), title, font=f_title)
        tw = bbox[2] - bbox[0]
        draw.text((cx - tw // 2, 152), title, font=f_title, fill=(10, 74, 158, 255))

        # Subtitle + 2L badge
        sub = "자연이 빚은 먹는샘물"
        sb = draw.textbbox((0, 0), sub, font=f_sub)
        sw = sb[2] - sb[0]
        draw.text((cx - sw // 2 - 68, 304), sub, font=f_sub, fill=(58, 108, 158, 255))

        # 2L pill badge
        draw.rounded_rectangle([cx + 150, 290, cx + 292, 362], radius=16, fill=(18, 112, 212, 255))
        vb = draw.textbbox((0, 0), "2L", font=f_vol)
        vw = vb[2] - vb[0]
        draw.text((cx + 221 - vw // 2, 286), "2L", font=f_vol, fill=(255, 255, 255, 255))

    # Side info blocks (X = 1024) - subtle nutrition & barcode graphic
    bx = 1024
    draw.rounded_rectangle([bx - 135, 115, bx + 135, 370], radius=14, fill=(255, 255, 255, 225), outline=(140, 185, 220, 255), width=3)
    draw.text((bx - 110, 132), "무기물질 함량(mg/L)", font=f_small, fill=(35, 75, 120, 255))
    draw.text((bx - 110, 174), "칼슘(Ca)  2.5 ~ 4.0", font=f_small, fill=(60, 85, 110, 255))
    draw.text((bx - 110, 208), "나트륨(Na) 4.0 ~ 7.2", font=f_small, fill=(60, 85, 110, 255))
    draw.text((bx - 110, 242), "마그네슘  1.7 ~ 3.5", font=f_small, fill=(60, 85, 110, 255))
    # Faux barcode
    for i in range(28):
        x0 = bx - 98 + i * 7
        w_bar = 2 if (i % 3 == 0) else 4
        if i % 5 != 0:
            draw.rectangle([x0, 292, x0 + w_bar, 352], fill=(25, 35, 50, 255))

    out_path = os.path.join(TEX_DIR, "water_bottle_label.png")
    img.save(out_path)
    print("Saved:", out_path)


def make_power_bank_top():
    """1024x512 transparent decal texture for top of power bank."""
    W, H = 1024, 512
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    fg_main = (210, 222, 238, 220)
    fg_sub = (155, 172, 195, 185)
    accent = (55, 225, 190, 230)

    f_big = load_font(FONT_BOLD, 92)
    f_sub = load_font(FONT_BOLD, 34)
    f_tiny = load_font(FONT_REG, 24)

    # Subtle framing line
    draw.rounded_rectangle([54, 54, W - 54, H - 54], radius=48, outline=(120, 145, 175, 65), width=4)

    # Battery icon on left
    bx, by = 115, 195
    draw.rounded_rectangle([bx, by, bx + 115, by + 64], radius=10, outline=accent, width=6)
    draw.rectangle([bx + 115, by + 18, bx + 127, by + 46], fill=accent)
    # 3 charge bars inside
    for i in range(3):
        draw.rounded_rectangle([bx + 12 + i * 31, by + 12, bx + 35 + i * 31, by + 52], radius=4, fill=accent)

    # Main "10000mAh" text
    draw.text((268, 172), "10000mAh", font=f_big, fill=fg_main)
    draw.text((272, 282), "PD 20W  ·  FAST CHARGE", font=f_sub, fill=fg_sub)
    draw.text((118, 392), "LI-POLYMER  3.7V / 37Wh   USB-C IN/OUT", font=f_tiny, fill=(140, 155, 175, 150))

    out_path = os.path.join(TEX_DIR, "power_bank_top.png")
    img.save(out_path)
    print("Saved:", out_path)


def make_power_strip_label():
    """1024x256 transparent decal texture for front of Korean power strip."""
    W, H = 1024, 256
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    f_main = load_font(FONT_BOLD, 48)
    f_sub = load_font(FONT_REG, 32)

    draw.text((64, 72), "안전 개별멀티탭 4구", font=f_main, fill=(75, 80, 90, 210))
    draw.text((64, 142), "16A 250V~  ·  과부하차단  ·  KC 인증", font=f_sub, fill=(115, 120, 130, 190))

    # Red lightning / safety badge on right
    draw.rounded_rectangle([830, 74, 960, 176], radius=16, outline=(215, 65, 40, 210), width=5)
    draw.text((854, 96), "2800W", font=load_font(FONT_BOLD, 30), fill=(215, 65, 40, 220))

    out_path = os.path.join(TEX_DIR, "power_strip_label.png")
    img.save(out_path)
    print("Saved:", out_path)


if __name__ == "__main__":
    make_water_bottle_label()
    make_power_bank_top()
    make_power_strip_label()
