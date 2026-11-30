"""Phone-mockup versions of the README screenshots, drawn like the website's .phone frame:
a near-black bezel with a thin lighter rim, rounded corners and a soft shadow.

Usage: python tools/frame_screenshots.py docs/screenshots docs/screenshots/framed home queue ...
"""
import os
import sys
from PIL import Image, ImageDraw, ImageFilter

src_dir, out_dir = sys.argv[1], sys.argv[2]
os.makedirs(out_dir, exist_ok=True)

SCREEN_W = 540
PAD = 20          # bezel thickness
R_OUT = 84        # outer corner radius
R_IN = 66         # screen corner radius
RIM = 4           # lighter rim width
MARGIN = 28       # room for the shadow

for name in sys.argv[3:]:
    shot = Image.open(os.path.join(src_dir, name + '.png')).convert('RGBA')
    shot = shot.resize((SCREEN_W, round(shot.height * SCREEN_W / shot.width)), Image.LANCZOS)
    sw, sh = shot.size
    fw, fh = sw + PAD * 2, sh + PAD * 2
    W, H = fw + MARGIN * 2, fh + MARGIN * 2

    canvas = Image.new('RGBA', (W, H), (0, 0, 0, 0))

    # Soft shadow, a little lower than the phone.
    shadow = Image.new('L', (W, H), 0)
    ImageDraw.Draw(shadow).rounded_rectangle((MARGIN + 6, MARGIN + 14, MARGIN + fw - 6, MARGIN + fh + 4), R_OUT, fill=110)
    shadow = shadow.filter(ImageFilter.GaussianBlur(14))
    canvas.paste(Image.new('RGBA', (W, H), (20, 30, 70, 255)), (0, 0), shadow)

    # Rim, then bezel.
    d = ImageDraw.Draw(canvas)
    d.rounded_rectangle((MARGIN, MARGIN, MARGIN + fw - 1, MARGIN + fh - 1), R_OUT, fill=(43, 45, 51, 255))
    d.rounded_rectangle((MARGIN + RIM, MARGIN + RIM, MARGIN + fw - 1 - RIM, MARGIN + fh - 1 - RIM), R_OUT - RIM, fill=(16, 17, 20, 255))

    # Screen with rounded corners.
    mask = Image.new('L', (sw, sh), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, sw - 1, sh - 1), R_IN, fill=255)
    canvas.paste(shot, (MARGIN + PAD, MARGIN + PAD), mask)

    canvas.save(os.path.join(out_dir, name + '.png'), optimize=True)
    print(name, canvas.size)
