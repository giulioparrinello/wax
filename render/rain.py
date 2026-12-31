"""What rain on a window does to the light that comes through, as an image that repeats: web/rain.png.

    python render/rain.py web/rain.png

R  water running down: the light it gathers in threads, 0.5 is no change
G  drops that stay where they are, small and out of focus
B  smooth noise: where the water is thick; it is what moves
"""
import sys
import numpy as np
from PIL import Image

N, S = 512, 2                                    # size, and how much finer it is drawn
M = N * S
rng = np.random.default_rng(11)
yy, xx = np.mgrid[0:M, 0:M] / M
fx, fy = np.meshgrid(np.fft.rfftfreq(M) * M, np.fft.fftfreq(M) * M)


def blur(a, sx, sy=None):                        # in parts of the image; goes round the edges
    sy = sx if sy is None else sy
    return np.fft.irfft2(np.fft.rfft2(a) * np.exp(-2 * np.pi ** 2 * ((fx * sx) ** 2 + (fy * sy) ** 2)), s=a.shape)


def unit(a):
    a = a - a.mean()
    return a / a.std()


def wave(n, power, seed):                        # a line that goes round, crooked
    r = np.random.default_rng(seed)
    k = np.arange(1, n + 1)
    return (np.sin(2 * np.pi * (k * yy[:, :1] + r.random(n))) * r.normal(size=n) / k ** power).sum(1)


# The pane is wet all over: a film that runs down in folds, thicker along a few crooked streams. Rays are bent by its slope and
# gather in bright threads on the wall, as at the bottom of a pool, but all drawn downwards.
film = unit(blur(rng.normal(size=(M, M)), 0.016, 0.085)) + 0.55 * unit(blur(rng.normal(size=(M, M)), 0.0075, 0.036))
warp = unit(blur(rng.normal(size=(M, M)), 0.02, 0.035)) * 0.0030
ridge = np.zeros((M, M))
for i in range(13):
    x = (i + rng.uniform(0.1, 0.9)) / 13 + wave(7, 1.0, 100 + i) * 0.012
    w = rng.uniform(0.0035, 0.0085) * (1 + 0.35 * np.clip(wave(9, 0.7, 200 + i), -1.4, 1.4) / 1.4)
    there = np.clip(0.70 + 0.45 * wave(4, 0.6, 300 + i), 0, 1)                      # it thins out here and there
    d = np.abs((xx + warp - x[:, None] + 0.5) % 1 - 0.5) / w[:, None]
    ridge = np.maximum(ridge, there[:, None] * np.exp(-d ** 2 / 2))
h = blur(film * 0.0125 + ridge * 0.060, 0.0012)
gx, gy = (np.roll(h, -1, 1) - np.roll(h, 1, 1)) * M / 2, (np.roll(h, -1, 0) - np.roll(h, 1, 0)) * M / 2
far = 0.0075
streams = np.zeros(M * M)
for ox in (0, 0.5):
    for oy in (0, 0.5):
        u, v = ((xx * M + ox) + gx * far * M) % M, ((yy * M + oy) + gy * far * M) % M
        streams += np.bincount((v.astype(int) % M * M + u.astype(int) % M).ravel(), minlength=M * M)
streams = blur(streams.reshape(M, M) / 4, 0.0019) - 1
streams = 0.72 * np.where(streams > 0, streams / (1 + 0.45 * streams), streams)

# drops between them, small and out of focus: a dark dot, and the light it has moved just below
drops = np.zeros((M, M))
placed = []
for r in np.sort(0.0016 * (1 - rng.random(1500)) ** -0.5)[::-1]:
    r = min(r, 0.0062)
    for _ in range(12):
        x, y = rng.random(2)
        if ridge[int(y * M), int(x * M)] < 0.25 and all((abs((x - a + .5) % 1 - .5)) ** 2 + (abs((y - b + .5) % 1 - .5)) ** 2 > (1.5 * (r + q)) ** 2 for a, b, q in placed):
            break
    else:
        continue
    placed.append((x, y, r))
    k = int(r * M * 3.5) + 2
    j, i = np.mgrid[-k:k + 1, -k:k + 1] / (r * M)
    at = np.ix_((int(y * M) + np.arange(-k, k + 1)) % M, (int(x * M) + np.arange(-k, k + 1)) % M)
    drops[at] += 0.55 * np.exp(-((i / 0.95) ** 2 + ((j - 0.95) / 0.8) ** 2)) - 0.95 * np.exp(-((i / 0.95) ** 2 + (j / 1.05) ** 2))
drops = blur(drops, 0.0026) * 1.3

noise = unit(blur(rng.normal(size=(M, M)), 0.035, 0.06) + 0.35 * blur(rng.normal(size=(M, M)), 0.014, 0.02) * 0.4)
out = np.stack([0.5 + 0.5 * np.clip(streams, -1, 1), 0.5 + 0.5 * np.clip(drops, -1, 1), np.clip(0.5 + 0.20 * noise, 0, 1)], -1)
out = out.reshape(N, S, N, S, 3).mean((1, 3))
Image.fromarray((out * 255 + 0.5).astype(np.uint8)).save(sys.argv[1], optimize=True)
print(round(float(streams.min()), 2), round(float(streams.max()), 2), len(placed), "drops", [round(float(out[..., i].mean()), 3) for i in range(3)])
