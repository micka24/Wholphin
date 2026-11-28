"""
Wholphin Micka app icon: builds the launcher icons and the Android TV banner
from micka/branding/logo.webp.b64 (the logo on a white background, base64).

Usage: python3 make_icons.py <logo.webp.b64> <app/src/main/res>
"""

import base64
import glob
import io
import os
import sys

from PIL import Image, ImageDraw, ImageFont

WHITE = (255, 255, 255, 255)
DARK = (28, 16, 48, 255)
PURPLE = (138, 28, 245, 255)
DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}
# The play triangle looks centered when shifted a bit to the right of its box
OPTICAL_SHIFT = 0.04


def load_logo(path):
    with open(path, "rb") as f:
        data = base64.b64decode(f.read())
    return Image.open(io.BytesIO(data)).convert("RGBA")


def place(canvas, logo, height, center_x=None, center_y=None):
    w = round(logo.width * height / logo.height)
    scaled = logo.resize((w, height), Image.LANCZOS)
    cx = canvas.width / 2 if center_x is None else center_x
    cy = canvas.height / 2 if center_y is None else center_y
    x = round(cx - w / 2 + OPTICAL_SHIFT * w)
    y = round(cy - height / 2)
    canvas.alpha_composite(scaled, (x, y))
    return canvas


def masked(img, shape, radius_ratio=0.0):
    mask = Image.new("L", img.size, 0)
    d = ImageDraw.Draw(mask)
    box = (0, 0, img.width - 1, img.height - 1)
    if shape == "circle":
        d.ellipse(box, fill=255)
    else:
        d.rounded_rectangle(box, radius=round(img.width * radius_ratio), fill=255)
    out = Image.new("RGBA", img.size, (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out


def font(size):
    for path in (
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
    ):
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return None


def banner(logo, size=(320, 180)):
    img = Image.new("RGBA", size, WHITE)
    logo_h = round(size[1] * 0.62)
    if font(30) is None:
        return place(img, logo, logo_h)
    place(img, logo, logo_h, center_x=size[0] * 0.24)
    d = ImageDraw.Draw(img)
    x = round(size[0] * 0.44)
    # Biggest text that fits on the right side
    font_size = 34
    while font_size > 12 and d.textlength("Wholphin", font=font(font_size)) > size[0] * 0.52:
        font_size -= 1
    f = font(font_size)
    d.text((x, size[1] / 2 - 4), "Wholphin", font=f, fill=DARK, anchor="ls")
    d.text((x, size[1] / 2 + 4), "Micka", font=f, fill=PURPLE, anchor="lt")
    return img


def main(logo_path, res):
    logo = load_logo(logo_path)
    # Replace the official icons (webp) by ours (png)
    for old in glob.glob(os.path.join(res, "mipmap-*", "ic_launcher*.webp")):
        os.remove(old)
    for name, scale in DENSITIES.items():
        folder = os.path.join(res, f"mipmap-{name}")
        os.makedirs(folder, exist_ok=True)
        # Adaptive icon foreground: 108dp canvas, safe zone is the central 66dp
        fg_size = round(108 * scale)
        fg = Image.new("RGBA", (fg_size, fg_size), WHITE)
        place(fg, logo, round(fg_size * 0.52)).save(os.path.join(folder, "ic_launcher_foreground.png"))
        # Legacy icons: 48dp
        size = round(48 * scale)
        square = place(Image.new("RGBA", (size, size), WHITE), logo, round(size * 0.70))
        masked(square, "rounded", 0.18).save(os.path.join(folder, "ic_launcher.png"))
        round_icon = place(Image.new("RGBA", (size, size), WHITE), logo, round(size * 0.62))
        masked(round_icon, "circle").save(os.path.join(folder, "ic_launcher_round.png"))

    xhdpi = os.path.join(res, "mipmap-xhdpi")
    b = banner(logo)
    b.save(os.path.join(xhdpi, "ic_banner.png"))
    b.save(os.path.join(xhdpi, "ic_banner_foreground.png"))
    for name in ("ic_launcher_background", "ic_banner_background"):
        with open(os.path.join(res, "values", f"{name}.xml"), "w") as f:
            f.write(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                f'    <color name="{name}">#FFFFFF</color>\n'
                "</resources>\n"
            )
    print("Micka icons generated")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
