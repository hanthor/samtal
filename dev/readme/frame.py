#!/usr/bin/env python3
"""Frames ShowcaseTest's screenshots for the README, the docs and the store listing.

    dev/readme/frame.py <folder with the raw PNGs> [repository root]

The screens are what the app draws; the phone around them, its status bar and its gesture bar are drawn here.
A picture is only rewritten when it looks different, so that a run without design changes changes no file.
Needs Pillow.
"""
import pathlib
import sys
from concurrent.futures import ThreadPoolExecutor

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

SCREENS = ["chats", "conversation", "group", "theme", "details", "settings", "welcome", "incoming-call", "video-call", "photo-editor"]
THEMES = ["light", "dark"]
STORE = [
    ("conversation-light", "Messages that\nstay yours"),
    ("chats-light", "Everything\nin its place"),
    ("group-light", "Read a voice\nmessage"),
    ("video-call-light", "Calls, together"),
    ("theme-light", "A color for\neveryone"),
    ("photo-editor-light", "Edit, then send"),
    ("chats-dark", "Dark, done right"),
]
FONTS = "app/src/main/res/font"
STATUS, GESTURES = 34, 20  # dp
DRAW = 2  # Shapes are drawn larger, then scaled down, for smooth edges.


def rounded(size, radius):
    big = Image.new("L", (size[0] * DRAW, size[1] * DRAW), 0)
    ImageDraw.Draw(big).rounded_rectangle((0, 0, big.width - 1, big.height - 1), radius * DRAW, fill=255)
    return big.resize(size, Image.LANCZOS)


def ink(color):
    """Black or white, whichever shows on [color]."""
    return (255, 255, 255) if sum(color[:3]) < 384 else (28, 28, 32)


def with_bars(raw, font):
    """The screenshot between a status bar and a gesture bar, in the colours of its own edges."""
    dp = raw.width / 411
    top, bottom = round(STATUS * dp), round(GESTURES * dp)
    above, below = raw.getpixel((raw.width // 2, 2)), raw.getpixel((raw.width // 2, raw.height - 3))
    screen = Image.new("RGB", (raw.width, raw.height + top + bottom), above)
    screen.paste(raw, (0, top))
    draw = ImageDraw.Draw(screen)
    draw.rectangle((0, top + raw.height, screen.width, screen.height), fill=below)
    color, middle = ink(above), round(20 * dp)
    draw.text((26 * dp, middle), "5:55", font=ImageFont.truetype(str(font), round(14 * dp)), fill=color, anchor="lm")
    draw.ellipse((raw.width / 2 - 8 * dp, middle - 8 * dp, raw.width / 2 + 8 * dp, middle + 8 * dp), fill=(0, 0, 0))
    right = raw.width - 26 * dp
    draw.rounded_rectangle((right - 8 * dp, middle - 6 * dp, right, middle + 7 * dp), 2 * dp, fill=color)
    draw.rectangle((right - 5.5 * dp, middle - 7.5 * dp, right - 2.5 * dp, middle - 5 * dp), fill=color)
    draw.pieslice((right - 29 * dp, middle - 7 * dp, right - 11 * dp, middle + 19 * dp - 7 * dp + 2 * dp), 225, 315, fill=color)
    pill = ink(below)
    y = screen.height - 9 * dp
    draw.rounded_rectangle((raw.width / 2 - 54 * dp, y - 2 * dp, raw.width / 2 + 54 * dp, y + 2 * dp), 2 * dp, fill=pill)
    return screen


def device(screen, width, radius=0.105):
    """[screen] in a thin dark frame, [width] wide in all, on transparency."""
    edge = max(3, round(width * 0.02))
    inner = width - 2 * edge
    shown = screen.resize((inner, round(screen.height * inner / screen.width)), Image.LANCZOS)
    size = (width, shown.height + 2 * edge)
    corner = round(width * radius)
    out = Image.new("RGBA", size, (0, 0, 0, 0))
    out.paste((92, 95, 104, 255), (0, 0), rounded(size, corner))
    rim = max(1, edge // 5)
    body = (size[0] - 2 * rim, size[1] - 2 * rim)
    out.paste((14, 15, 18, 255), (rim, rim), rounded(body, corner - rim))
    out.paste(shown, (edge, edge), rounded(shown.size, corner - edge))
    return out


def shadow(canvas, thing, at, blur, strength):
    layer = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    layer.paste((20, 28, 56, strength), (at[0], at[1] + blur // 2), thing.getchannel("A"))
    canvas.alpha_composite(layer.filter(ImageFilter.GaussianBlur(blur)))
    canvas.alpha_composite(thing, at)


def gradient(size, start, end):
    """From the top left corner to the bottom right one."""
    down = Image.linear_gradient("L")
    ramp = Image.blend(down, down.transpose(Image.ROTATE_90), 0.5).resize(size, Image.BICUBIC)
    return Image.composite(Image.new("RGB", size, end), Image.new("RGB", size, start), ramp)


def hero(screens, theme):
    """Three phones on a soft panel: the README's first picture."""
    size = (1800, 1120)
    colors = ((217, 226, 255), (245, 217, 238)) if theme == "light" else ((27, 35, 64), (55, 33, 58))
    panel = gradient(size, *colors).convert("RGBA")
    panel.putalpha(rounded(size, 72))
    side = {name: device(screens[f"{name}-{theme}"], 440) for name in ("chats", "group")}
    middle = device(screens[f"conversation-{theme}"], 500)
    layer = Image.new("RGBA", size, (0, 0, 0, 0))
    strength = 90 if theme == "light" else 190
    shadow(layer, side["chats"], (150, 205), 34, strength)
    shadow(layer, side["group"], (size[0] - 150 - 440, 205), 34, strength)
    shadow(layer, middle, ((size[0] - 500) // 2, 62), 40, strength)
    layer.putalpha(ImageChops.multiply(layer.getchannel("A"), panel.getchannel("A")))
    panel.alpha_composite(layer)
    return panel


def store(screen, title, font):
    """1080x1920 with a headline, for F-Droid and Google Play."""
    canvas = gradient((1080, 1920), (76, 108, 163), (47, 74, 120)).convert("RGBA")
    draw = ImageDraw.Draw(canvas)
    lines = title.count("\n") + 1
    draw.multiline_text((540, 170 + (2 - lines) * 20), title, font=ImageFont.truetype(str(font), 92), fill="white", anchor="ma", align="center", spacing=14)
    shadow(canvas, device(screen, 800), (140, 460), 40, 120)
    return canvas.convert("RGB")


def differs(old, new):
    """Whether more than a five-hundredth of the picture changed visibly; less is a date or a rounding."""
    if old.size != new.size:
        return True
    backdrop = lambda image: Image.alpha_composite(Image.new("RGBA", image.size, (128, 128, 128, 255)), image.convert("RGBA")).convert("RGB")
    channels = ImageChops.difference(backdrop(old), backdrop(new)).split()
    change = ImageChops.lighter(ImageChops.lighter(channels[0], channels[1]), channels[2]).point(lambda v: 255 if v > 32 else 0)
    return change.histogram()[255] > change.width * change.height / 500


def save(image, path):
    if path.exists():
        with Image.open(path) as old:
            if not differs(old, image):
                return False
    path.parent.mkdir(parents=True, exist_ok=True)
    image.save(path, **({"quality": 88, "method": 6} if path.suffix == ".webp" else {"optimize": True}))
    print(f"updated {path}")
    return True


def main(raw, root):
    fonts = root / FONTS
    medium, bold = fonts / "google_sans_flex_medium.ttf", fonts / "google_sans_flex_bold.ttf"
    screens = {}
    for name in (f"{screen}-{theme}" for screen in SCREENS for theme in THEMES):
        with Image.open(raw / f"{name}.png") as image:
            screens[name] = with_bars(image.convert("RGB"), medium)
    docs = root / "docs/screenshots"
    listing = root / "fastlane/metadata/android/en-US/images"
    tablets = {}
    for theme in THEMES:
        with Image.open(raw / f"tablet-{theme}.png") as image:
            tablets[theme] = image.convert("RGB")
    jobs = [lambda n=name, s=screen: save(device(s, 540), docs / f"{n}.webp") for name, screen in screens.items()]
    for theme in THEMES:
        jobs.append(lambda t=theme: save(hero(screens, t), docs / f"hero-{t}.webp"))
        jobs.append(lambda t=theme: save(device(tablets[t], 1600, radius=0.022), docs / f"tablet-{t}.webp"))
    jobs.append(lambda: save(tablets["light"], listing / "tenInchScreenshots/1.png"))
    for number, (name, title) in enumerate(STORE, 1):
        jobs.append(lambda n=number, s=name, t=title: save(store(screens[s], t, bold), listing / f"phoneScreenshots/{n}.png"))
    with ThreadPoolExecutor() as pool:
        for job in [pool.submit(job) for job in jobs]:
            job.result()


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit(__doc__)
    main(pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]) if len(sys.argv) == 3 else pathlib.Path(__file__).resolve().parents[2])
