# Centralized icons
This is a Readme before the show how to re-skin

Everything in this folder exists so that **changing an icon means editing one file in one
place**, instead of hunting through `drawable-mdpi/ … drawable-xxxhdpi/` across the project.

## Where icons live now

```
app/src/main/res/drawable/          <-- ALL ic_xpl_* icons live here (vectors, one copy each)
app/src/main/res/values/styles.xml  <-- the single mapping: theme attr -> drawable
tools/icons/verify_icons.py         <-- checks every slot resolves
tools/icons/make_launcher_icons.py  <-- builds the launcher icon from one source image
```

Vector drawables are **density-independent**, so there is exactly one copy per icon and no
`mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi` duplication. That is why they all sit in the plain
`drawable/` folder. Density folders are only needed for raster artwork, which this app no
longer uses for these slots.

## The slots (replace these files)

| UI element | Files to replace | Notes |
|---|---|---|
| Expander arrow, **collapsed** | `ic_xpl_chevron_down_black.xml` + `ic_xpl_chevron_down_white.xml` | |
| Expander arrow, **expanded** | `ic_xpl_chevron_up_black.xml` + `ic_xpl_chevron_up_white.xml` | |
| "Persistent" / keep-settings icon | `ic_xpl_persistent_black.xml` + `ic_xpl_persistent_white.xml` | |
| **Settings gear** | `ic_xpl_settings_black.xml` + `ic_xpl_settings_white.xml` | main page row, `ivSettings` |
| App's own launcher icon | *(generated)* `python3 tools/icons/make_launcher_icons.py logo.png` | see below |

`_black` is used by the light theme, `_white` by the dark theme. If your artwork is a single
colour drawn with `#FF000000` in both files, both themes just work — keep them identical and
the theme does the right thing via the views' alpha.

The `ic_xpl_expander_black/white.xml` files are `level-list`s (level 0 = collapsed, level 1 =
expanded). You normally never touch them — swap the chevrons instead.

## What "one place" means in practice

`values/styles.xml` maps three theme attributes to drawables:

```xml
<item name="expander">@drawable/ic_xpl_expander_black</item>
<item name="appPersistent">@drawable/ic_xpl_persistent_black</item>
<item name="settingMenu">@drawable/ic_xpl_settings_black</item>
```

Layouts reference the **attribute** (`android:src="?attr/settingMenu"`), never the file. So a
re-skin is: replace the vector, run `verify_icons.py`, rebuild. No layout edits.

> **Blast radius warning.** `?attr/expander` is used by **22 layouts** across the app, and
> `?attr/appPersistent` by 3 (`app.xml`, `help.xml`, `prop.xml`). Changing those changes them
> everywhere — usually what you want for visual consistency. `?attr/settingMenu` is used by
> `app.xml` only, so that one is main-page-only. If you specifically want a *different*
> expander on the main page while leaving other screens alone, say so and I'll add
> main-page-specific attributes instead.

## Getting artwork in

Target spec for a slot:

- **24 × 24 dp**, `viewportWidth`/`viewportHeight` = `24`
- Single-colour path, `android:fillColor="#FF000000"` (or `#FFFFFFFF`)
- Keep ~1dp padding inside the grid so the icon does not touch its bounds

From a design tool: Figma/Inkscape both export **Android Vector Drawable** directly
(Android Studio: *File → New → Vector Asset* also works). If you only have SVG, take the
`<path d="...">` values and drop them into the existing file structure:

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    <path android:fillColor="#FF000000" android:pathData="M..."/>
</vector>
```

Alternatively drop raw SVG/PNG files here in `tools/icons/source/` and tell me — I'll convert
them to correctly named vector drawables and wire them up.

## Launcher icon

```bash
python3 tools/icons/make_launcher_icons.py path/to/logo.png
python3 tools/icons/make_launcher_icons.py logo.svg --background "#1E1E24"
```

Generates, from one square image with a transparent background:

- `mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher.png` — 48/72/96/144/192 px (API < 26; minSdk is 23)
- `…/ic_launcher_round.png` — circular masked
- `…/ic_launcher_foreground.png` — 108dp canvas with the logo at 62 % (adaptive-icon safe zone)

The adaptive icon itself (`mipmap-anydpi-v26/ic_launcher.xml`) needs no change:

```xml
<adaptive-icon …>
    <background android:drawable="@color/ic_launcher_background"/>
    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
</adaptive-icon>
```

Use `--background "#RRGGBB"` to also rewrite `@color/ic_launcher_background`, or edit that
colour in `values/colors.xml` directly.

## Verify

```bash
python3 tools/icons/verify_icons.py
```

Checks: every slot exists, is valid XML, uses the 24 dp grid, has non-empty paths,
`level-list`s point at real drawables, theme attributes resolve, and no `ic_xpl_*` file
strays into a density folder. Exit code 1 if anything is wrong.

## Sending PNG instead of vector

`png2vector.py` traces a PNG into a vector drawable, so you do not have to produce
vector artwork yourself:

```bash
pip install vtracer pillow        # one-off

python3 tools/icons/png2vector.py art/gear.png     --slot settings    --mode mono --both-themes
python3 tools/icons/png2vector.py art/chevron.png  --slot chevron_down --mode mono --both-themes
python3 tools/icons/png2vector.py art/logo.png     --slot brand       --mode colour
```

- `--mode mono` — thresholds to one colour, emits a single path. Best for UI glyphs.
  Holes are preserved as transparent cut-outs (vtracer traces them as self-intersecting
  contours, which render correctly under the default nonZero fill rule).
- `--mode colour` — keeps the source colours as multiple filled paths. Use for flat
  multi-colour art. Gradients and soft shading are flattened into bands.
- `--both-themes` — writes `_black` and `_white` variants in one go.

Input guidance: PNG, transparent background, square, **256 px or larger**, artwork
facing straight on. Below ~128 px the trace gets lumpy.

What tracing cannot do: it rebuilds shapes, it does not recover your true curves. A
traced 72 px PNG will look faintly soft next to hand-authored geometry. **If you have
the original SVG / AI / Figma export, send that instead** — it is exact, and the
conversion is lossless.

## Should an icon stay PNG?

| Artwork | Do this | Why |
|---|---|---|
| Flat glyph, one or two colours | trace → vector | sharp at every density, one file |
| Detailed multi-colour, gradients, mascot | keep PNG at 4× (96 px for 24 dp) and tell me the slot | tracing destroys soft shading |
| Launcher / app icon | always PNG | needs the 48–192 px density set + adaptive foreground; `make_launcher_icons.py` does it from one file |
