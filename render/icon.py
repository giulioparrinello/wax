"""The logo, a record that fills the whole icon: pc/icons/ and the icon of the TV app.

    python render/icon.py pc/icons android/res/drawable/icon.png

Each size is drawn for itself: the small ones have a bigger label, a brighter edge and no grooves, or on a taskbar they would be a dark spot.
"""
import io, struct, sys
from pathlib import Path
import numpy as np
from PIL import Image

SIZES = [48, 16, 20, 24, 30, 32, 36, 40, 60, 64, 72, 96, 128, 256]        # the first is the one Tauri gives to the window
TRAY = [16, 20, 24, 28, 32, 40, 48]


def mix(a, b, t): return a + (np.asarray(b, float) - a) * np.clip(t, 0, 1)[..., None]


def disc(n):
    s = max(4, min(16, 1024 // n)); N = n * s; small = np.clip((64 - n) / 44, 0, 1)                         # 1: the tray, 0: big
    y, x = (np.mgrid[0:N, 0:N] + 0.5) / N * 2 - 1
    r, a = np.hypot(x, y), np.arctan2(y, x); px = 2 / N * s                                                  # one pixel of the icon
    edge = lambda R: (R - r) / (2 / N) + 0.5
    label, inner, hole = 0.40 + 0.08 * small, 0.155 + 0.02 * small, 0.045 + 0.035 * small
    # the light of the candle on the grooves: two bright wedges, one warm and strong, one behind it
    w = lambda c, k: np.exp(-(np.angle(np.exp(1j * (a - c))) / k) ** 2)
    sheen = 1.0 * w(-2.45, 0.30 + 0.10 * small) + 0.75 * w(0.69, 0.30 + 0.10 * small) + 0.18 * w(-0.9, 0.5) + 0.12 * w(2.3, 0.5)
    g = 1 - small
    groove = 1 + g * 0.16 * np.sin(r * 2 * np.pi * 34) * np.clip((n - 90) / 100, 0, 1)
    for R in (0.56, 0.70, 0.83): groove = groove * (1 - 0.45 * min(1, n / 200) * np.exp(-((r - R) / 0.006) ** 2) * (n > 90))
    c = np.empty((N, N, 3)); c[:] = np.array([30, 24, 22]) + 16 * small
    c = mix(c, [232, 168, 104], sheen * (0.62 + 0.10 * small) * groove * np.clip((r - label) / 0.10, 0.35, 1))
    rim = np.exp(-((r - (1 - 0.8 * px)) / (0.9 * px + 0.012)) ** 2)
    c = mix(c, [196, 142, 92], rim * (0.55 + 0.32 * small) * (0.55 + 0.45 * np.clip(sheen, 0, 1)))
    # the label: the flame's colours, from above
    t = np.clip((y / label + 1) / 2, 0, 1)
    lab = mix(np.broadcast_to(np.array([255., 176, 62]), c.shape), [226, 62, 34], t)
    c = mix(c, [18, 12, 10], edge(label + 0.035 + 0.02 * small) * 0.85)
    m = np.clip(edge(label), 0, 1)[..., None]; c = c * (1 - m) + lab * m
    m = np.clip(edge(inner), 0, 1)[..., None]; c = c * (1 - m) + np.array([255, 240, 214]) * m
    m = np.clip(edge(hole), 0, 1)[..., None]; c = c * (1 - m) + np.array([34, 22, 18]) * m
    al = np.clip(edge(1.0), 0, 1)[..., None]
    o = np.concatenate([c / 255 * al, al], 2).reshape(n, s, n, s, 4).mean((1, 3))
    o[..., :3] /= np.maximum(o[..., 3:], 1e-6)
    return Image.fromarray((np.clip(o, 0, 1) * 255 + 0.5).astype(np.uint8), "RGBA")


def ico(images, to):
    """An .ico with the images in this order (Pillow would sort them)."""
    head, body, at = struct.pack("<HHH", 0, 1, len(images)), b"", 6 + 16 * len(images)
    for im in images:
        n = im.width
        if n >= 128: b = io.BytesIO(); im.save(b, "PNG"); b = b.getvalue()
        else:
            p = np.asarray(im)[::-1, :, [2, 1, 0, 3]]; row = (n + 31) // 32 * 4
            b = struct.pack("<IiiHHIIiiII", 40, n, n * 2, 1, 32, 0, n * n * 4 + row * n, 0, 0, 0, 0) + p.tobytes() + bytes(row * n)
        head += struct.pack("<BBBBHHII", n % 256, n % 256, 0, 0, 1, 32, len(b), at); at += len(b); body += b
    Path(to).write_bytes(head + body)


if __name__ == "__main__":
    out = Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
    ico([disc(n) for n in SIZES], out / "icon.ico")
    big = disc(512); big.save(out / "icon.png", optimize=True)
    for n in TRAY: disc(n).save(out / f"tray-{n}.png", optimize=True)
    if len(sys.argv) > 2: big.save(sys.argv[2], optimize=True)
