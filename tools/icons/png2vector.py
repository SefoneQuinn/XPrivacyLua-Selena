#!/usr/bin/env python3
"""
png2vector.py — trace a PNG into an Android vector drawable.

    python3 tools/icons/png2vector.py artwork.png --slot settings --mode mono
    python3 tools/icons/png2vector.py artwork.png --slot persistent --out res/drawable

Why "mono" vs "colour":
  mono    threshold to a single colour, one path per connected blob.
          Best for UI glyphs. Produces small, clean paths that tint well and
          match the 24dp grid. This is what you want for the gear/chevrons.
  colour  keeps the source colours as multiple filled paths. Faithful for flat
          multi-colour art (badges, logos), but file size and path count explode
          and gradients/shading are lost — they become flat bands.

Honest limits: tracing reconstructs shapes, it does not recover true curves. A
72px PNG traced upwards will look slightly soft at high dp. If you have the
original SVG/AI/Figma export, always prefer that.

Requires: pip install vtracer pillow
"""

import argparse
import os
import re
import sys
import tempfile
import xml.etree.ElementTree as ET

try:
    import vtracer
    from PIL import Image
except ImportError:
    sys.exit("Needs:  pip install vtracer pillow")

SVG_NS = "{http://www.w3.org/2000/svg}"
GRID = 24.0
DEFAULT_PADDING = 1.0 / 12.0   # 2dp on a 24dp grid


def load_alpha_mask(path, size=512):
    """Flatten the image onto a white background and size it to a square."""
    img = Image.open(path).convert("RGBA")
    bbox = img.getbbox()
    if bbox:
        img = img.crop(bbox)
    w, h = img.size
    side = max(w, h)
    canvas = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    canvas.paste(img, ((side - w) // 2, (side - h) // 2), img)
    canvas = canvas.resize((size, size), Image.LANCZOS)
    return canvas


def prepared_for_tracing(img, mode, pad=DEFAULT_PADDING):
    """Place the artwork on a white square with an even margin on all 4 sides.

    `pad` is the fraction of the canvas reserved on each edge. The traced path is
    then scaled to a 24dp grid, so pad=0.0833 puts the artwork at 20dp inside
    24dp — the same optical size Material filled icons use. Larger pad = more
    breathing room, smaller = tighter.
    """
    side = img.size[0]
    inner = max(1, int(round(side * (1.0 - 2.0 * pad))))
    canvas = Image.new("RGBA", (side, side), (255, 255, 255, 255))
    scaled = img.resize((inner, inner), Image.LANCZOS)
    off = (side - inner) // 2
    canvas.paste(scaled, (off, off), scaled)

    rgb = Image.new("RGB", canvas.size, (255, 255, 255))
    rgb.paste(canvas.convert("RGB"))
    if mode == "mono":
        rgb = rgb.convert("L").point(lambda v: 0 if v < 128 else 255).convert("RGB")
    return rgb


def trace_to_svg(rgb, mode):
    """Trace via vtracer.convert_file (v1.x API)."""
    png = _write_temp_png(rgb)
    tmp = tempfile.NamedTemporaryFile(suffix=".svg", delete=False).name
    cfg = vtracer.Config(
        mode="spline",
        hierarchical="cutout",
        filter_speckle=4 if mode == "mono" else 2,
        corner_threshold=60,
        length_threshold=3.5,
        max_iterations=10,
        splice_threshold=45,
        path_precision=3,
        # keep precision high: the mono image is already thresholded on disk,
        # and a low precision collapses it to one averaged colour (single blob)
        color_precision=8,
    )
    vtracer.convert_file(png, tmp, cfg)
    os.unlink(png)
    return tmp


def _write_temp_png(rgb):
    f = tempfile.NamedTemporaryFile(suffix=".png", delete=False)
    rgb.save(f.name)
    f.close()
    return f.name


def parse_svg(path):
    """Return (viewport_size, [(fill, pathData), ...]) in SVG user units."""
    tree = ET.parse(path).getroot()
    vb = tree.get("viewBox")
    if vb:
        parts = re.split(r"[\s,]+", vb.strip())
        w, h = float(parts[2]), float(parts[3])
    else:
        w = float(re.sub(r"[a-z%]", "", tree.get("width", "512")))
        h = float(re.sub(r"[a-z%]", "", tree.get("height", "512")))
    paths = []
    for el in tree.iter():
        if not el.tag.endswith("path"):
            continue
        d = el.get("d")
        if not d:
            continue
        fill = el.get("fill", "#000000")
        paths.append((fill, " ".join(d.split())))
    return (w, h), paths


def to_android_vector(viewport, paths, scale_to=GRID, force_color=None):
    """Assemble traced regions into drawable paths.

    vtracer traces a glyph that has holes as a single self-intersecting contour
    (a "keyhole"), so the hole already comes out transparent under the default
    nonZero fill rule. The light-coloured companion paths are the *filled* inner
    regions — keeping them would plug the hole back in, so they are dropped.
    """
    w, h = viewport
    k = scale_to / max(w, h)
    bg = _find_background(paths)
    rest = [p for i, p in enumerate(paths) if i != bg]

    if force_color:
        keep = [(f, d) for f, d in rest if not _is_white(f)]
        if not keep:                      # glyph is light on a dark backdrop
            keep = rest
        return [(force_color, " ".join(_scale_path(d, k) for _f, d in keep), False)]

    return [(_normalise_colour(fill), _scale_path(d, k), False) for fill, d in rest]


def _find_background(paths):
    """Index of the path that fills the whole canvas, or -1."""
    for i, (fill, d) in enumerate(paths):
        if not _is_white(fill):
            continue
        head = d.lstrip()[:12].replace(" ", "")
        if head.startswith("M0,0") or head.startswith("M0.0,0"):
            return i
    # fallback: the longest light-coloured path is the backdrop
    best, best_len = -1, 0
    for i, (fill, d) in enumerate(paths):
        if _is_white(fill) and len(d) > best_len:
            best, best_len = i, len(d)
    return best


def _is_white(colour):
    c = colour.strip().lower()
    return c in ("#ffffff", "#fff", "white", "rgb(255,255,255)")


def _normalise_colour(colour):
    c = colour.strip().lower()
    if re.fullmatch(r"#[0-9a-f]{3}", c):
        return "#FF" + "".join(ch * 2 for ch in c[1:]).upper()
    if re.fullmatch(r"#[0-9a-f]{6}", c):
        return "#FF" + c[1:].upper()
    if re.fullmatch(r"#[0-9a-f]{8}", c):
        return "#" + c[1:].upper()
    return "#FF000000"


def _scale_path(d, k):
    """Multiply every absolute coordinate in an SVG path by k."""
    if k == 1.0:
        return d
    # split into commands, scale numeric pairs
    tokens = re.findall(r"[MmLlHhVvCcSsQqTtAaZz]|-?\d*\.?\d+(?:e-?\d+)?", d)
    out = []
    cmd = None
    nums = []

    def flush():
        nonlocal nums
        if cmd is None:
            nums = []
            return
        rel = cmd.islower()
        scaled = []
        if cmd.upper() in ("H", "V"):
            # single-axis: relative stays a delta (scale), absolute scales too
            scaled = [round(n * k, 3) for n in nums]
        elif cmd.upper() == "A":
            i = 0
            while i + 6 < len(nums) + 1 and i + 7 <= len(nums):
                rx, ry, rot, laf, sf, x, y = nums[i:i + 7]
                scaled += [round(rx * k, 3), round(ry * k, 3), rot, laf, sf,
                           round(x * k, 3), round(y * k, 3)]
                i += 7
            if i < len(nums):  # malformed tail, scale blindly
                scaled += [round(n * k, 3) for n in nums[i:]]
        else:
            for i, n in enumerate(nums):
                # rotation flags (arc) and relative deltas both scale by k here
                scaled.append(round(n * k, 3))
        out.append(cmd + " " + " ".join(_fmt(n) for n in scaled))
        nums = []

    for t in tokens:
        if re.fullmatch(r"[A-Za-z]", t):
            flush()
            cmd = t
        else:
            nums.append(float(t))
    flush()
    return "".join(out)


def _fmt(n):
    if isinstance(n, float) and n.is_integer():
        return str(int(n))
    return str(n)


def build_xml(paths, size_dp=24):
    body = "\n".join(
        '    <path\n        android:fillColor="%s"%s\n        android:pathData="%s" />'
        % (c, '\n        android:fillType="evenOdd"' if even else "", d)
        for c, d, even in paths
    )
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!-- Traced from PNG by tools/icons/png2vector.py -->\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="%ddp"\n'
        '    android:height="%ddp"\n'
        '    android:viewportWidth="24"\n'
        '    android:viewportHeight="24">\n'
        "%s\n"
        "</vector>\n" % (size_dp, size_dp, body)
    )


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("png")
    ap.add_argument("--slot", required=True,
                    help="target slot, e.g. settings / persistent / chevron_down")
    ap.add_argument("--mode", choices=["mono", "colour"], default="mono")
    ap.add_argument("--colour", default=None,
                    help="force a fill colour, e.g. #FF000000 (mono mode)")
    ap.add_argument("--out", default="app/src/main/res/drawable")
    ap.add_argument("--both-themes", action="store_true",
                    help="write _black and _white variants")
    ap.add_argument("--padding", type=float, default=DEFAULT_PADDING,
                    help="margin as a fraction of each edge (default 0.0833 = 2dp on 24dp)")
    args = ap.parse_args()

    fills = {"mono": args.colour or "#FF000000", "colour": None}
    img = load_alpha_mask(args.png)
    rgb = prepared_for_tracing(img, args.mode, args.padding)

    svg_tmp = trace_to_svg(rgb, args.mode)
    viewport, raw_paths = parse_svg(svg_tmp)
    os.unlink(svg_tmp)

    if not raw_paths:
        sys.exit("Tracing produced no paths — is the image empty or fully transparent?")

    force = fills[args.mode]
    vector_paths = to_android_vector(viewport, raw_paths, force_color=force)

    targets = []
    if args.both_themes:
        targets = [(args.slot + "_black", "#FF000000"), (args.slot + "_white", "#FFFFFFFF")]
    else:
        targets = [(args.slot, force or "#FF000000")]

    os.makedirs(args.out, exist_ok=True)
    for name, colour in targets:
        coloured = [(colour, d, even) for _c, d, even in vector_paths]
        dest = os.path.join(args.out, name + ".xml")
        open(dest, "w", encoding="utf-8").write(build_xml(coloured))
        size = os.path.getsize(dest)
        print(f"  {dest}   ({len(coloured)} path(s), {size} bytes)")

    print("\nNext:  python3 tools/icons/verify_icons.py")


if __name__ == "__main__":
    main()
