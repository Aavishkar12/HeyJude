"""
Draws the Hey Jude logo: one still frame of the app's orb (ui/Reactor.kt) in the Ember colours,
a black record with a glowing label inside a liquid, glowing edge, on the app's navy background.

Writes the Android adaptive-icon layers (mipmap-*/ic_launcher_{background,foreground,monochrome}.png)
and docs/logo.png for the README. Run from the project root:  python tools/make_icon.py
Needs: pip install pillow numpy
"""
import math
import os

import numpy as np
from PIL import Image, ImageFilter

# Ember theme (ui/Theme.kt): accent, second, bright.
ACCENT = np.array([0xFF, 0x6A, 0x3D]) / 255
SECOND = np.array([0xFF, 0x3D, 0x7F]) / 255
BRIGHT = np.array([0xFF, 0xB0, 0x8F]) / 255
BG_IN = np.array([0x1E, 0x25, 0x35]) / 255
BG_OUT = np.array([0x0D, 0x11, 0x1A]) / 255

SS = 2048          # drawing size (downscaled for each density)
TIME, ENERGY = 1.7, 0.13   # the frozen moment of the orb's motion


def grid(n):
    y, x = np.mgrid[0:n, 0:n].astype(np.float32) + 0.5
    return x, y


def smooth(e0, e1, v):
    t = np.clip((v - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def background(n):
    x, y = grid(n)
    d = np.hypot(x - n / 2, y - n * 0.47) / (n * 0.75)
    t = np.clip(d, 0, 1)[..., None]
    rgb = BG_IN * (1 - t) + BG_OUT * t
    glow = np.exp(-(np.hypot(x - n / 2, y - n / 2) / (n * 0.30)) ** 2)[..., None]
    rgb = rgb + ACCENT * 0.10 * glow
    return np.clip(rgb, 0, 1)


def blob_light(x, y, c, radius, color, k):
    """One liquid layer of the edge, as additive light (same maths as Reactor.blob)."""
    cx = c + radius * 0.05 * math.cos(TIME * (0.7 + 0.23 * k) + k)
    cy = c + radius * 0.05 * math.sin(TIME * (0.9 + 0.17 * k) + 2 * k)
    dx, dy = x - cx, y - cy
    a = np.arctan2(dy, dx)
    d = np.hypot(dx, dy)
    e = ENERGY * 1.3
    wob = (0.55 * np.sin(2 * a + TIME * (1.1 + 0.3 * k) + k)
           + 0.30 * np.sin(3 * a - TIME * (1.4 + 0.2 * k) + 2 * k)
           + 0.15 * np.sin(5 * a + TIME * (2.0 + 0.25 * k)))
    edge = radius * (0.90 + e * wob)
    inside = smooth(edge + 2, edge - 2, d)          # anti-aliased path edge
    g = d / (radius * 1.05)
    ramp = np.where(g < 0.82, 0.55 * smooth(0.55, 0.82, g), 0.55 + 0.45 * smooth(0.82, 1.0, g))
    return (inside * ramp * 0.75)[..., None] * color


def foreground(n):
    """The orb on transparency: returns RGBA floats."""
    x, y = grid(n)
    c = n / 2
    r = n * 0.335                        # whole orb fits the adaptive icon's safe zone
    edge_r = r * 0.70
    light = np.zeros((n, n, 3), np.float32)
    for i, col in enumerate([ACCENT, SECOND, BRIGHT, ACCENT]):
        light += blob_light(x, y, c, edge_r * (1 - i * 0.06), col, i + 1)
    # Bloom: a blurred copy of the edge light, plus the soft halo around everything.
    blur = Image.fromarray((np.clip(light, 0, 1) * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(n * 0.025))
    light += np.asarray(blur, np.float32) / 255 * 0.9
    d = np.hypot(x - c, y - c)
    light += (ACCENT * 0.28) * np.clip(1 - d / r, 0, 1)[..., None] ** 2

    alpha = np.clip(light.max(axis=2), 0, 1)
    rgb = np.where(alpha[..., None] > 1e-4, np.clip(light, 0, None) / np.maximum(alpha[..., None], 1e-4), 0)
    rgb = np.clip(rgb, 0, 1)

    # The record (opaque, drawn over the light).
    vr = r * 0.50
    disc = smooth(vr + 1.5, vr - 1.5, d)
    t = np.clip(d / vr, 0, 1)[..., None]
    vin = np.array([0x1E, 0x1A, 0x22]) / 255 * (1 - t) + np.array([0x0A, 0x09, 0x0D]) / 255 * t
    # Grooves.
    vin = vin * (1 + 0.18 * (0.5 + 0.5 * np.sin(d / vr * 120))[..., None] * (t > 0.45))
    # Two lamp reflections (sweep wedges at -75 and 105 degrees).
    ang = (np.degrees(np.arctan2(y - c, x - c)) + 360) % 360
    for start in (-75, 105):
        f = ((ang - start) % 360) / 360
        refl = np.where(f < 0.035, f / 0.035, np.where(f < 0.08, 1, np.where(f < 0.13, (0.13 - f) / 0.05, 0)))
        w = np.where(f < 0.06, 1.0, 0.0)
        tint = (w[..., None] * np.ones(3) * 0.20 + (1 - w[..., None]) * ACCENT * 0.28)
        vin = vin + tint * refl[..., None] * (t < 0.96)
    # Coloured rim.
    rim = smooth(vr * 0.022, 0, np.abs(d - vr * 0.985))[..., None]
    vin = vin * (1 - rim) + ACCENT * rim
    # Glowing label with a turn mark, a thin ring around it, and the spindle hole.
    lr = vr * 0.43
    lt = np.clip(d / lr, 0, 1)[..., None]
    lab = np.where(lt < 0.5, np.ones(3) * 0.95 * (1 - lt * 2) + ACCENT * (lt * 2), ACCENT * (1 - (lt - 0.5) * 0.5))
    lab_mask = smooth(lr + 1.5, lr - 1.5, d)[..., None]
    vin = vin * (1 - lab_mask) + lab * lab_mask
    mark = (np.abs(d - lr * 0.72) < lr * 0.04) & ((ang > 300) | (ang < 20))
    vin = np.where(mark[..., None], vin * 0.65, vin)
    ring = smooth(vr * 0.012, 0, np.abs(d - lr * 1.12))[..., None] * 0.55
    vin = vin * (1 - ring) + ACCENT * ring
    hole = smooth(vr * 0.06 - 1.5, vr * 0.06 + 1.5, d)[..., None]
    vin = np.array([0x0A, 0x09, 0x0D]) / 255 * (1 - hole) + vin * hole
    vin = np.clip(vin, 0, 1)

    dm = disc[..., None]
    rgb = rgb * (1 - dm) + vin * dm
    alpha = alpha * (1 - disc) + disc
    return np.dstack([rgb, alpha])


def monochrome(n):
    """Silhouette for Android 13+ themed icons: the record with its label and hole."""
    x, y = grid(n)
    c = n / 2
    d = np.hypot(x - c, y - c)
    vr = n * 0.335 * 0.62
    a = smooth(vr + 2, vr - 2, d)
    a = a * (1 - 0.65 * smooth(vr * 0.80 + 2, vr * 0.80 - 2, d) * smooth(vr * 0.45 - 2, vr * 0.45 + 2, d))
    a = a * smooth(vr * 0.08 - 2, vr * 0.08 + 2, d)
    return np.dstack([np.ones((n, n, 3)), a])


def save(arr, path, size, mode):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img = Image.fromarray((np.clip(arr, 0, 1) * 255).round().astype(np.uint8), mode)
    img.resize((size, size), Image.LANCZOS).save(path, optimize=True)


def main():
    res = "app/src/main/res"
    bg, fg, mono = background(SS), foreground(SS), monochrome(SS)
    for name, px in {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}.items():
        save(bg, f"{res}/mipmap-{name}/ic_launcher_background.png", px, "RGB")
        save(fg, f"{res}/mipmap-{name}/ic_launcher_foreground.png", px, "RGBA")
        save(mono, f"{res}/mipmap-{name}/ic_launcher_monochrome.png", px, "RGBA")

    # README logo: the layers combined, cut to a rounded square like a launcher would.
    a = fg[..., 3:4]
    full = bg * (1 - a) + fg[..., :3] * a
    # Launchers show only the middle 72 of the 108 dp: crop the same way.
    k = SS // 6
    full = full[k:SS - k, k:SS - k]
    n = full.shape[0]
    x, y = grid(n)
    m = n * 0.22
    qx = np.clip(np.abs(x - n / 2) - (n / 2 - m), 0, None)
    qy = np.clip(np.abs(y - n / 2) - (n / 2 - m), 0, None)
    shape = smooth(m + 1.5, m - 1.5, np.hypot(qx, qy))
    save(np.dstack([full, shape]), "docs/logo.png", 1024, "RGBA")
    print("icons written")


if __name__ == "__main__":
    main()
