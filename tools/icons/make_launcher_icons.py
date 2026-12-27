#!/usr/bin/env python3
"""
make_launcher_icons.py — build every launcher-icon asset from ONE source image.

    python3 tools/icons/make_launcher_icons.py path/to/logo.png
    python3 tools/icons/make_launcher_icons.py logo.svg --keep-old

Input : one square image (1024x1024 recommended) with a transparent background.
        PNG is used directly; SVG/PDF are rasterised first if ImageMagick or
        rsvg-convert is installed.

Output: every density of ic_launcher.png and ic_launcher_round.png, plus
        ic_launcher_foreground.png for the adaptive icon (API 26+), written
        straight into app/src/main/res/.

Requirements: pip install pillow   (and ImageMagick only if the input is SVG)
"""

import argparse
import glob
import os
import shutil
import subprocess
import sys
import tempfile

try:
    from PIL import Image, ImageChops, ImageDraw
except ImportError:
    sys.exit("Pillow is required:  pip install pillow   (or: sudo apt install python3-pil)")

# density bucket -> legacy launcher icon size in px (48dp)
LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
# adaptive foreground canvas is 108dp; the visible mask covers the inner 72dp,
# and only 66dp is guaranteed visible, so the logo is drawn at ~62%.
FOREGROUND = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
LOGO_RATIO = 0.57      # adaptive foreground: 61.6dp inside the 66dp safe zone (2.2dp margin)
LEGACY_RATIO = 0.86    # legacy tile: keeps art off the edges so it is not clamped


def find_res_dir():
    for candidate in ("app/src/main/res", "../app/src/main/res", "res"):
        if os.path.isdir(os.path.join(candidate, "mipmap-anydpi-v26")) or \
           os.path.isdir(os.path.join(candidate, "values")):
            return candidate
    sys.exit("Could not find app/src/main/res — run this from the project root.")


def load_source(path):
    """Return an RGBA PIL image, rasterising via ImageMagick if needed."""
    if path.lower().endswith((".svg", ".pdf")):
        for tool in (["rsvg-convert", "-w", "1024", "-h", "1024", path],
                     ["convert", "-background", "none", "-density", "384", path,
                      "-resize", "1024x1024", "png:-"]):
            if shutil.which(tool[0]):
                tmp = tempfile.NamedTemporaryFile(suffix=".png", delete=False)
                out = tmp.name
                tmp.close()
                with open(out, "wb") as fh:
                    subprocess.run(tool, stdout=fh, check=True)
                img = Image.open(out).convert("RGBA")
                os.unlink(out)
                return img
        sys.exit("SVG input needs ImageMagick (convert) or librsvg (rsvg-convert).\n"
                 "Ubuntu: sudo apt install imagemagick   |   or export a PNG instead.")

    if not os.path.isfile(path):
        sys.exit(f"No such file: {path}")
    return Image.open(path).convert("RGBA")


def square(img):
    """Centre-crop to a square, then trim fully transparent borders."""
    bbox = img.getbbox()
    if bbox:
        img = img.crop(bbox)
    w, h = img.size
    side = max(w, h)
    canvas = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    canvas.paste(img, ((side - w) // 2, (side - h) // 2), img)
    return canvas


def fast_resize(img, size):
    """High quality downscale."""
    return img.resize((size, size), Image.LANCZOS)


def circular(img):
    """Clip to a circle, preserving the artwork's own transparency.

    The mask is *intersected* with the existing alpha rather than replacing it —
    replacing would paint the transparent padding as an opaque disk.
    """
    size = img.size[0]
    mask = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
    mask = mask.resize((size, size), Image.LANCZOS)
    out = img.copy()
    out.putalpha(ImageChops.multiply(img.getchannel("A"), mask))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("source", help="source image (.png/.svg) — square, transparent bg")
    ap.add_argument("--keep-old", action="store_true",
                    help="keep existing legacy mipmap PNGs, only write the foreground")
    ap.add_argument("--background", default=None,
                    help="also set @color/ic_launcher_background to this hex, e.g. #1E1E24")
    args = ap.parse_args()

    res = find_res_dir()
    logo = square(load_source(args.source))
    written = []

    # --- legacy square + round icons (needed for API < 26, minSdk is 23) ---
    if not args.keep_old:
        for bucket, px in LEGACY.items():
            d = os.path.join(res, f"mipmap-{bucket}")
            os.makedirs(d, exist_ok=True)
            tile = Image.new("RGBA", (px, px), (0, 0, 0, 0))
            inner = max(1, int(round(px * LEGACY_RATIO)))
            scaled = fast_resize(logo, inner)
            off = (px - inner) // 2
            tile.paste(scaled, (off, off), scaled)
            icon = tile
            path = os.path.join(d, "ic_launcher.png")
            icon.save(path, optimize=True)
            written.append(path)
            rpath = os.path.join(d, "ic_launcher_round.png")
            circular(icon).save(rpath, optimize=True)
            written.append(rpath)

    # --- adaptive foreground (API 26+) ---
    for bucket, canvas_px in FOREGROUND.items():
        d = os.path.join(res, f"mipmap-{bucket}")
        os.makedirs(d, exist_ok=True)
        canvas = Image.new("RGBA", (canvas_px, canvas_px), (0, 0, 0, 0))
        logo_px = int(canvas_px * LOGO_RATIO)
        scaled = fast_resize(logo, logo_px)
        off = (canvas_px - logo_px) // 2
        canvas.paste(scaled, (off, off), scaled)
        path = os.path.join(d, "ic_launcher_foreground.png")
        canvas.save(path, optimize=True)
        written.append(path)

    # --- optional background colour ---
    # The colour is not necessarily in values/colors.xml (this app keeps it in
    # values/ic_launcher_background.xml), so scan every values XML for it.
    if args.background:
        import re
        pattern = re.compile(r'(<color name="ic_launcher_background">)[^<]*(</color>)')
        hits = 0
        for vfile in sorted(glob.glob(os.path.join(res, "values*", "*.xml"))):
            txt = open(vfile, encoding="utf-8").read()
            if pattern.search(txt):
                open(vfile, "w", encoding="utf-8").write(
                    pattern.sub(r'\g<1>' + args.background + r'\g<2>', txt))
                written.append(vfile + " (background)")
                hits += 1
        if hits == 0:
            print("warning: no '@color/ic_launcher_background' definition found — "
                  "set the colour by hand in values/", file=sys.stderr)

    print(f"Wrote {len(written)} files:")
    for w in written:
        print("  " + w)
    print("\nAdaptive icon stays wired via mipmap-anydpi-v26/ic_launcher.xml.")
    print("Verify with:  python3 tools/icons/verify_icons.py")


if __name__ == "__main__":
    main()
