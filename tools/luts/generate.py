# SPDX-License-Identifier: GPL-3.0-or-later
"""
Generates Photograin's own creative LUTs (.cube), written from scratch as tone and color
transforms on sRGB-encoded values: none is sampled from, or derived from, another program's
LUTs, film stocks or presets. They are released under the GPL-3.0-or-later, like the app.

    python3 tools/luts/generate.py --assets app/src/main/assets/luts   # the looks in the app
    python3 tools/luts/generate.py --pack photograin-luts.zip          # the downloadable pack

The looks bundled with the app are 17x17x17 tables (a few dozen KB each in the APK); the pack's
are 33x33x33. Output is deterministic: the same script always writes the same bytes.
"""

import argparse
import io
import os
import zipfile

import numpy as np

# --- Building blocks, on sRGB-encoded values in 0..1, arrays of shape (..., 3) ---------------

LUMA = np.array([0.2126, 0.7152, 0.0722])


def luma(c):
    return c @ LUMA


def clip(c):
    return np.clip(c, 0.0, 1.0)


def smooth(x):
    x = np.clip(x, 0.0, 1.0)
    return x * x * (3 - 2 * x)


def contrast(c, k, pivot=0.5):
    """S-curve around [pivot]: k > 0 adds contrast, k < 0 flattens. Keeps 0 and 1 in place."""
    if k == 0:
        return c
    x = clip(c)
    s = np.where(x < pivot, pivot * (x / pivot) ** (1 + k), 1 - (1 - pivot) * ((1 - x) / (1 - pivot)) ** (1 + k))
    return s


def saturate(c, s):
    y = luma(c)[..., None]
    return y + (c - y) * s


def fade(c, black, white=1.0):
    """Lifts the blacks to [black] and brings the whites to [white]."""
    return black + c * (white - black)


def tint(c, shadows=(0, 0, 0), mids=(0, 0, 0), highlights=(0, 0, 0)):
    """Adds a color to shadows, midtones and highlights, weighted by luma."""
    y = luma(clip(c))[..., None]
    ws = (1 - smooth(y / 0.55)) ** 1.2
    wh = smooth((y - 0.45) / 0.55) ** 1.2
    wm = np.clip(1 - ws - wh, 0, 1)
    return c + ws * np.array(shadows) + wm * np.array(mids) + wh * np.array(highlights)


def gamma(c, g):
    """Per-channel gamma: values below 1 brighten."""
    return clip(c) ** np.array(g, dtype=float)


def mix(c, m):
    """Channel mixer: each output channel is a row of [m] times the input."""
    return c @ np.array(m, dtype=float).T


def rolloff(c, start=0.8):
    """Soft shoulder: values above [start] compress toward 1 instead of clipping."""
    x = c
    over = np.maximum(x - start, 0)
    room = 1 - start
    return np.where(x > start, start + room * (1 - np.exp(-over / room)) / (1 - np.exp(-1.0)), x)


def lift_blacks_toward(c, color, amount):
    """Shadows lean toward [color], fading by luma (the color of a toned print's paper base)."""
    y = luma(clip(c))[..., None]
    w = (1 - y) ** 2 * amount
    return c * (1 - w) + np.array(color) * w


def to_hsv(c):
    c = clip(c)
    r, g, b = c[..., 0], c[..., 1], c[..., 2]
    mx = c.max(-1)
    mn = c.min(-1)
    d = mx - mn
    h = np.zeros_like(mx)
    safe = np.where(d > 1e-9, d, 1)
    h = np.where(mx == r, ((g - b) / safe) % 6, h)
    h = np.where(mx == g, (b - r) / safe + 2, h)
    h = np.where(mx == b, (r - g) / safe + 4, h)
    h = np.where(d > 1e-9, h * 60.0, 0.0)
    s = np.where(mx > 1e-9, d / np.where(mx > 1e-9, mx, 1), 0)
    return h, s, mx


def from_hsv(h, s, v):
    h = (h % 360) / 60.0
    i = np.floor(h)
    f = h - i
    p = v * (1 - s)
    q = v * (1 - s * f)
    t = v * (1 - s * (1 - f))
    i = i.astype(int) % 6
    r = np.choose(i, [v, q, p, p, t, v])
    g = np.choose(i, [t, v, v, q, p, p])
    b = np.choose(i, [p, p, t, v, v, q])
    return np.stack([r, g, b], -1)


def band(h, center, width):
    """1 at hue [center], falling smoothly to 0 at +-[width] degrees."""
    d = np.abs((h - center + 180) % 360 - 180)
    return smooth(1 - d / width)


def hue_select(c, fn):
    """Applies fn(h, s, v) -> (h, s, v) and blends it in by saturation, so grays stay put."""
    h, s, v = to_hsv(c)
    h2, s2, v2 = fn(h, s, v)
    out = from_hsv(h2, np.clip(s2, 0, 1), np.clip(v2, 0, 1))
    w = smooth(s / 0.12)[..., None]
    return c * (1 - w) + out * w


def gray(c, r, g, b):
    y = c @ np.array([r, g, b])
    return np.repeat(y[..., None], 3, -1)


def duotone(c, dark, light, weights=(0.3, 0.59, 0.11)):
    y = smooth(gray(c, *weights)[..., :1])
    return np.array(dark) * (1 - y) + np.array(light) * y


def split(c, shadow_hue, highlight_hue, amount):
    """Teal-orange style split: highlights and warm tones toward one hue, shadows to another."""
    def rgb_of(hue):
        return from_hsv(np.array(hue, float), np.array(1.0), np.array(1.0)) - 0.5

    y = luma(clip(c))[..., None]
    ws = 1 - smooth(y / 0.6)
    wh = smooth((y - 0.4) / 0.6)
    return c + amount * (ws * rgb_of(shadow_hue) + wh * rgb_of(highlight_hue))


# --- The looks ----------------------------------------------------------------------------------


def teal_orange(c):
    def fn(h, s, v):
        skin = band(h, 28, 40)
        cool = 0.4 * band(h, 190, 100)
        # Warm hues lean to orange, cool ones to teal: a classic two-color film grade.
        dh = 0.5 * skin * (((30 - h + 180) % 360) - 180) + cool * (((190 - h + 180) % 360) - 180)
        return h + dh, s * (1 + 0.15 * skin), v
    c = hue_select(contrast(c, 0.18), fn)
    c = split(c, 195, 30, 0.07)
    return saturate(rolloff(c, 0.85), 1.05)


def golden_hour(c):
    c = tint(contrast(c, 0.08), shadows=(0.02, 0.0, -0.03), mids=(0.05, 0.02, -0.04), highlights=(0.06, 0.03, -0.06))
    c = hue_select(c, lambda h, s, v: (h, s * (1 + 0.2 * band(h, 35, 45)), v))
    return rolloff(saturate(c, 1.08), 0.82)


def nordic(c):
    c = saturate(contrast(c, -0.08), 0.7)
    c = tint(c, shadows=(-0.015, 0.0, 0.025), highlights=(-0.01, 0.005, 0.015))
    c = fade(c, 0.05, 0.98)
    return hue_select(c, lambda h, s, v: (h, s * (1 - 0.35 * band(h, 30, 40)), v))


def faded_film(c):
    c = saturate(contrast(c, 0.1), 0.8)
    c = tint(c, shadows=(0.0, 0.015, 0.03), highlights=(0.03, 0.02, -0.02))
    c = fade(c, 0.09, 0.95)
    return gamma(c, (0.98, 1.0, 1.03))


def bleach_bypass(c):
    y = luma(c)[..., None]
    c = c * 0.55 + contrast(np.repeat(y, 3, -1), 0.45) * 0.45
    return saturate(contrast(c, 0.25), 0.55)


def noir(c):
    g = contrast(gray(c, 0.45, 0.45, 0.1), 0.55)
    g = rolloff(g, 0.9)
    return tint(g, shadows=(-0.01, 0.0, 0.015))


def pastel(c):
    c = saturate(contrast(c, -0.3), 0.7)
    c = fade(gamma(c, (0.9, 0.9, 0.88)), 0.12, 1.0)
    c = tint(c, shadows=(0.03, 0.0, 0.04), highlights=(0.03, 0.01, 0.01))
    return hue_select(c, lambda h, s, v: (h + 6 * band(h, 120, 50), s, v))


def cross_process(c):
    c = gamma(c, (0.85, 0.95, 1.35))
    c = contrast(c, 0.22)
    c = mix(c, [[1.05, 0.0, -0.05], [0.0, 1.0, 0.0], [-0.04, 0.06, 0.98]])
    return tint(c, shadows=(0.0, 0.02, 0.06), highlights=(0.02, 0.03, -0.08))


def soft_portrait(c):
    c = contrast(c, -0.12)
    c = hue_select(c, lambda h, s, v: (h + 3 * band(h, 0, 25), s * (1 - 0.15 * band(h, 25, 30)), v * (1 + 0.04 * band(h, 25, 30))))
    c = tint(c, mids=(0.015, 0.005, -0.005), highlights=(0.01, 0.005, 0.0))
    return fade(saturate(c, 0.94), 0.03, 0.99)


def moody_green(c):
    c = contrast(c, 0.15)
    c = hue_select(c, lambda h, s, v: (h + 0.4 * (((150 - h + 180) % 360) - 180) * band(h, 110, 60),
                                       s * (1 - 0.25 * band(h, 110, 60)), v * (1 - 0.1 * band(h, 110, 60))))
    c = tint(c, shadows=(-0.01, 0.015, 0.01), highlights=(0.02, 0.01, -0.02))
    return fade(saturate(c, 0.85), 0.04, 0.97)


# The downloadable pack.

def autumn(c):
    c = hue_select(contrast(c, 0.12), lambda h, s, v: (h - 25 * band(h, 90, 50), s * (1 + 0.25 * band(h, 35, 50)), v))
    return tint(c, mids=(0.03, 0.01, -0.03))


def desert(c):
    c = saturate(contrast(c, 0.1), 0.85)
    c = tint(c, shadows=(0.03, 0.01, -0.02), mids=(0.05, 0.025, -0.04), highlights=(0.04, 0.03, -0.02))
    return rolloff(fade(c, 0.03), 0.85)


def tropical(c):
    c = hue_select(c, lambda h, s, v: (h + 10 * band(h, 160, 60), s * (1 + 0.3 * band(h, 170, 70)), v))
    return saturate(contrast(c, 0.12), 1.2)


def arctic(c):
    c = saturate(contrast(c, 0.05), 0.6)
    c = tint(c, shadows=(-0.03, 0.0, 0.05), mids=(-0.02, 0.005, 0.03), highlights=(-0.01, 0.01, 0.02))
    return rolloff(c, 0.85)


def neon_night(c):
    c = contrast(c, 0.25)
    c = hue_select(c, lambda h, s, v: (h + 0.5 * (((310 - h + 180) % 360) - 180) * band(h, 340, 25)
                                       + 0.5 * (((190 - h + 180) % 360) - 180) * band(h, 210, 60), s * (1 + 0.3 * (1 - band(h, 28, 35))), v))
    return tint(c, shadows=(0.03, -0.01, 0.06))


def day_for_night(c):
    c = gamma(c, (1.6, 1.45, 1.15))
    c = saturate(c, 0.5)
    return tint(c, shadows=(-0.02, 0.0, 0.04), mids=(-0.03, 0.0, 0.05), highlights=(-0.04, 0.0, 0.03))


def false_infrared(c):
    # Foliage glows white-pink, skies go dark, like an infrared print.
    r, g, b = c[..., 0], c[..., 1], c[..., 2]
    out = np.stack([np.clip(0.3 * r + 0.9 * g - 0.2 * b, 0, 1), np.clip(0.1 * r + 0.8 * g, 0, 1), np.clip(0.2 * r + 0.3 * g + 0.4 * b, 0, 1)], -1)
    return saturate(contrast(out, 0.2), 0.8)


def duotone_dusk(c):
    return duotone(c, (0.12, 0.08, 0.28), (1.0, 0.78, 0.45))


def duotone_ocean(c):
    return duotone(c, (0.02, 0.12, 0.2), (0.75, 0.95, 0.9))


def selenium(c):
    g = contrast(gray(c, 0.35, 0.5, 0.15), 0.25)
    return lift_blacks_toward(g, (0.12, 0.06, 0.1), 0.35)


def cyanotype(c):
    return duotone(contrast(c, 0.1), (0.03, 0.12, 0.3), (0.88, 0.94, 0.97))


def platinum(c):
    g = fade(contrast(gray(c, 0.3, 0.55, 0.15), -0.1), 0.06, 0.96)
    return tint(g, shadows=(0.02, 0.01, -0.005), highlights=(0.015, 0.01, 0.0))


def warm_sepia(c):
    return duotone(fade(c, 0.04), (0.16, 0.09, 0.04), (1.0, 0.93, 0.8))


def high_key(c):
    c = gamma(c, (0.75, 0.75, 0.75))
    return fade(saturate(contrast(c, -0.15), 0.85), 0.05, 1.0)


def low_key(c):
    c = gamma(c, (1.35, 1.35, 1.3))
    return saturate(contrast(c, 0.2), 0.9)


def seventies(c):
    c = gamma(c, (0.95, 1.0, 1.15))
    c = tint(c, shadows=(0.03, 0.02, -0.03), highlights=(0.05, 0.03, -0.06))
    c = hue_select(c, lambda h, s, v: (h + 12 * band(h, 120, 60), s, v))
    return fade(saturate(c, 0.85), 0.06, 0.95)


def instant(c):
    c = contrast(c, -0.05)
    c = tint(c, shadows=(0.0, 0.02, 0.05), mids=(0.01, 0.01, -0.01), highlights=(0.03, 0.02, -0.04))
    return fade(saturate(c, 0.8), 0.08, 0.93)


def vivid_summer(c):
    c = hue_select(c, lambda h, s, v: (h, s * (1 + 0.2 * band(h, 200, 60) + 0.2 * band(h, 40, 40)), v))
    return rolloff(saturate(contrast(c, 0.15), 1.25), 0.85)


def muted_earth(c):
    c = hue_select(c, lambda h, s, v: (h - 10 * band(h, 110, 50), s * (1 - 0.3 * band(h, 210, 60)), v))
    c = tint(c, mids=(0.02, 0.01, -0.02))
    return fade(saturate(contrast(c, 0.05), 0.7), 0.04, 0.97)


def blue_hour(c):
    c = tint(contrast(c, 0.12), shadows=(-0.02, 0.0, 0.05), mids=(-0.015, 0.0, 0.03), highlights=(0.03, 0.01, -0.01))
    return saturate(c, 0.95)


def matte_black(c):
    c = contrast(c, 0.2)
    return fade(saturate(c, 0.8), 0.12, 0.97)


def chrome(c):
    c = hue_select(c, lambda h, s, v: (h, s * (1 + 0.15 * (1 - band(h, 30, 30))), v * (1 - 0.08 * s)))
    return rolloff(contrast(c, 0.22), 0.85)


def sunset_pink(c):
    c = tint(c, shadows=(0.02, -0.01, 0.04), mids=(0.04, 0.0, 0.02), highlights=(0.05, 0.02, -0.01))
    return rolloff(saturate(contrast(c, 0.08), 1.05), 0.85)


def mint(c):
    c = tint(c, shadows=(-0.01, 0.025, 0.015), highlights=(0.0, 0.02, 0.01))
    c = hue_select(c, lambda h, s, v: (h + 15 * band(h, 120, 60), s * 0.85, v))
    return fade(c, 0.04)


def old_west(c):
    c = saturate(contrast(c, 0.3), 0.45)
    c = tint(c, shadows=(0.02, 0.0, -0.02), mids=(0.06, 0.03, -0.04), highlights=(0.05, 0.03, -0.03))
    return rolloff(c, 0.8)


def cherry_blossom(c):
    c = hue_select(c, lambda h, s, v: (h - 8 * band(h, 20, 30), s * (1 + 0.15 * band(h, 340, 40)), v))
    c = tint(c, shadows=(0.01, 0.0, 0.02), highlights=(0.03, 0.0, 0.02))
    return fade(contrast(c, -0.1), 0.05, 1.0)


def smoky(c):
    c = saturate(contrast(c, 0.1), 0.55)
    c = tint(c, shadows=(0.0, 0.005, 0.015), highlights=(0.01, 0.005, 0.0))
    return fade(c, 0.07, 0.92)


def velvet(c):
    c = contrast(c, 0.18)
    c = hue_select(c, lambda h, s, v: (h, s * (1 + 0.3 * band(h, 350, 40)), v * (1 - 0.06 * band(h, 350, 40))))
    return tint(c, shadows=(0.02, -0.01, 0.03))


def lavender(c):
    c = tint(c, shadows=(0.02, 0.0, 0.05), mids=(0.015, 0.0, 0.03), highlights=(0.01, 0.0, 0.015))
    return fade(saturate(contrast(c, -0.08), 0.8), 0.05)


def bronze(c):
    c = saturate(contrast(c, 0.2), 0.4)
    return tint(c, shadows=(0.01, 0.0, -0.02), mids=(0.05, 0.02, -0.04), highlights=(0.03, 0.02, -0.03))


def emerald(c):
    c = hue_select(c, lambda h, s, v: (h + 0.3 * (((160 - h + 180) % 360) - 180) * band(h, 130, 70), s * (1 + 0.2 * band(h, 150, 60)), v))
    return tint(contrast(c, 0.15), shadows=(-0.01, 0.02, 0.01))


def tungsten(c):
    return tint(c, shadows=(-0.04, 0.0, 0.06), mids=(-0.05, -0.005, 0.07), highlights=(-0.04, 0.0, 0.05))


def golden_bw(c):
    g = contrast(gray(c, 0.4, 0.45, 0.15), 0.2)
    return duotone(g, (0.06, 0.05, 0.05), (1.0, 0.95, 0.85))


def silver_bw(c):
    g = contrast(gray(c, 0.25, 0.5, 0.25), 0.35)
    return tint(rolloff(g, 0.85), shadows=(-0.005, 0.0, 0.01))


# (file name, title, transform). File names are also the ids of the bundled looks in the app
# (BuiltInLuts.kt), so a recipe keeps finding its look: never rename one.
BUNDLED = [
    ("teal_orange", "Teal & Orange", teal_orange),
    ("golden_hour", "Golden Hour", golden_hour),
    ("nordic", "Nordic", nordic),
    ("faded_film", "Faded Film", faded_film),
    ("bleach_bypass", "Bleach Bypass", bleach_bypass),
    ("noir", "Noir", noir),
    ("pastel", "Pastel", pastel),
    ("cross_process", "Cross Process", cross_process),
    ("soft_portrait", "Soft Portrait", soft_portrait),
    ("moody_green", "Moody Green", moody_green),
]

PACK = [
    ("autumn", "Autumn", autumn),
    ("desert", "Desert", desert),
    ("tropical", "Tropical", tropical),
    ("arctic", "Arctic", arctic),
    ("neon_night", "Neon Night", neon_night),
    ("day_for_night", "Day for Night", day_for_night),
    ("false_infrared", "False Infrared", false_infrared),
    ("duotone_dusk", "Duotone Dusk", duotone_dusk),
    ("duotone_ocean", "Duotone Ocean", duotone_ocean),
    ("selenium", "Selenium", selenium),
    ("cyanotype", "Cyanotype", cyanotype),
    ("platinum", "Platinum", platinum),
    ("warm_sepia", "Warm Sepia", warm_sepia),
    ("high_key", "High Key", high_key),
    ("low_key", "Low Key", low_key),
    ("seventies", "Seventies", seventies),
    ("instant", "Instant", instant),
    ("vivid_summer", "Vivid Summer", vivid_summer),
    ("muted_earth", "Muted Earth", muted_earth),
    ("blue_hour", "Blue Hour", blue_hour),
    ("matte_black", "Matte Black", matte_black),
    ("chrome", "Chrome", chrome),
    ("sunset_pink", "Sunset Pink", sunset_pink),
    ("mint", "Mint", mint),
    ("old_west", "Old West", old_west),
    ("cherry_blossom", "Cherry Blossom", cherry_blossom),
    ("smoky", "Smoky", smoky),
    ("velvet", "Velvet", velvet),
    ("lavender", "Lavender", lavender),
    ("bronze", "Bronze", bronze),
    ("emerald", "Emerald", emerald),
    ("tungsten", "Tungsten", tungsten),
    ("golden_bw", "Golden B&W", golden_bw),
    ("silver_bw", "Silver B&W", silver_bw),
]


def grid(n):
    """The n³ input colors of a .cube table, red varying fastest, then green, then blue."""
    v = np.linspace(0.0, 1.0, n)
    b, g, r = np.meshgrid(v, v, v, indexing="ij")
    return np.stack([r, g, b], -1).reshape(-1, 3)


def cube_text(title, fn, n):
    out = clip(fn(grid(n)))
    lines = [
        f'TITLE "{title}"',
        "# Photograin creative LUT, (c) the Photograin authors, GPL-3.0-or-later.",
        "# Made by tools/luts/generate.py: https://github.com/steve-linux/photograin",
        f"LUT_3D_SIZE {n}",
        "DOMAIN_MIN 0.0 0.0 0.0",
        "DOMAIN_MAX 1.0 1.0 1.0",
    ]
    lines += ["%.4f %.4f %.4f" % tuple(row) for row in out]
    return "\n".join(lines) + "\n"


PACK_README = """Photograin LUT pack
===================

{count} creative looks for Photograin, as .cube tables (33x33x33, sRGB in and out).
They also work in any program that reads .cube files.

To use them in Photograin: open a photo, go to Looks > LUT, tap "Import .cube" and pick this
zip file. Every look in it is added at once.

They were made from scratch by tools/luts/generate.py in the Photograin repository
(https://github.com/steve-linux/photograin), and are released under the GNU General Public
License, version 3 or later (see LICENSE in the repository).
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--assets", help="folder to write the bundled looks to")
    parser.add_argument("--pack", help="zip file to write the downloadable pack to")
    args = parser.parse_args()
    if not args.assets and not args.pack:
        parser.error("nothing to do: pass --assets and/or --pack")

    if args.assets:
        os.makedirs(args.assets, exist_ok=True)
        for name, title, fn in BUNDLED:
            with open(os.path.join(args.assets, name + ".cube"), "w", newline="\n") as f:
                f.write(cube_text(title, fn, 17))

    if args.pack:
        # Fixed timestamps, so the zip is the same bytes every time.
        def entry(name):
            info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            return info

        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as z:
            z.writestr(entry("README.txt"), PACK_README.format(count=len(PACK)))
            for name, title, fn in PACK:
                z.writestr(entry(f"luts/{name}.cube"), cube_text(title, fn, 33), compresslevel=9)
        with open(args.pack, "wb") as f:
            f.write(buffer.getvalue())


if __name__ == "__main__":
    main()
