"""
Makes the sounds of the weather:  python render/sounds.py <out folder> [folder with the thunder recordings]
Rain, wind and snow are built from noise and thousands of drops, on a circle: the end runs into the beginning without a seam.
Needs numpy, scipy and ffmpeg.
"""
import subprocess
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np

SR, SEC = 48000, 40
N = SR * SEC
rng = np.random.default_rng(11)
F = np.fft.rfftfreq(N, 1 / SR)
T = np.arange(N) / SR


def db(x):
    return 10 ** (x / 20)


def curve(points, f=F):
    """Loudness by frequency from a few (Hz, dB) points."""
    x = np.log2(np.maximum(f, 10))
    p = np.array(points, float)
    return db(np.interp(x, np.log2(p[:, 0]), p[:, 1]))


def noise(points, same=0.35):
    """Stereo noise with that spectrum. `same` is how much left and right share."""
    a = [rng.normal(size=N) for _ in range(3)]
    H = curve(points)
    out = np.stack([np.fft.irfft(np.fft.rfft(np.sqrt(same) * a[0] + np.sqrt(1 - same) * a[i]) * H, N) for i in (1, 2)])
    return out / np.sqrt((out ** 2).mean())


def slow(period, lo, hi):
    """A slow wander between two values that ends where it starts."""
    k = np.arange(1, int(SEC / period) + 2)
    s = sum(rng.normal() * np.cos(2 * np.pi * n * T / SEC + rng.uniform(0, 7)) / np.sqrt(n) for n in k)
    s = (s - s.min()) / (s.max() - s.min())
    return lo + (hi - lo) * s


def drops(rate, kernels, spread=0.9, sigma=0.8):
    """That many drops a second, each with its own sound, loudness and place."""
    out = np.zeros((2, N))
    for k in kernels:
        n = rng.poisson(rate * SEC / len(kernels))
        at, amp, pan = rng.integers(0, N, n), np.exp(rng.normal(0, sigma, n)) * rng.choice([-1, 1], n), rng.uniform(-spread, spread, n)
        K = np.fft.rfft(k, N)
        for c, g in enumerate((np.sqrt((1 - pan) / 2), np.sqrt((1 + pan) / 2))):
            hits = np.bincount(at, amp * g, N)
            out[c] += np.fft.irfft(np.fft.rfft(hits) * K, N)
    return out / np.sqrt((out ** 2).mean())


def ping(hz, ms, noisy=0.5, glide=0.0):
    """One drop: a click with a short ring."""
    t = np.arange(int(SR * ms * 7 / 1000)) / SR
    env = np.exp(-t / (ms / 1000)) * np.minimum(1, t / 0.0004)
    ring = np.sin(2 * np.pi * (hz * t + glide * hz * t * t / (2 * t[-1])))
    hiss = np.convolve(rng.normal(size=len(t)), np.ones(4) / 2, "same") * np.exp(-t / (ms / 2500))
    k = env * ring * (1 - noisy) + hiss * noisy
    return k / np.sqrt((k ** 2).sum())


def room(x, seconds, wet, dark):
    """The same sound from inside the room."""
    n = int(SR * seconds * 2)
    t = np.arange(n) / SR
    out = np.empty_like(x)
    for c in range(2):
        ir = rng.normal(size=n) * np.exp(-6.9 * t / seconds)
        H = np.fft.rfft(ir / np.sqrt((ir ** 2).sum()), N) * curve(dark)
        out[c] = np.fft.irfft(np.fft.rfft(x[c]) * (1 - wet + wet * H), N)
    return out


def blow(gust, whistle=0.5, rustle=0.4):
    """Wind: a noise whose pitch and strength follow the gusts."""
    size, hop = 4096, 1024
    win = np.hanning(size + 1)[:-1]
    f = np.fft.rfftfreq(size, 1 / SR)
    lf = np.log2(np.maximum(f, 20))
    src = rng.normal(size=(3, N))
    out = np.zeros((2, N))
    body, high = curve([(20, -14), (70, 0), (220, -3), (700, -17), (2500, -38), (20000, -70)], f), curve([(20, -60), (900, -24), (2400, -12), (4800, -13), (10000, -26), (20000, -44)], f)
    drift = slow(9, -0.25, 0.25)
    for s in range(0, N, hop):
        i = (s + np.arange(size)) % N
        g = gust[(s + size // 2) % N]
        c = np.log2(260 + 420 * g) + drift[s]
        tone = np.exp(-((lf - c) / 0.16) ** 2) + 0.5 * np.exp(-((lf - c - 0.92) / 0.13) ** 2)
        H = body * (0.25 + 1.0 * g) + whistle * tone * g ** 1.5 * 0.9 + rustle * high * g ** 2
        for ch in range(2):
            out[ch, i] += np.fft.irfft(np.fft.rfft((0.55 * src[0, i] + 0.83 * src[ch + 1, i]) * win) * H, size) * win
    return out / np.sqrt((out ** 2).mean())


def rain(heavy):
    small = [ping(h, m, 0.75) for h, m in zip(rng.uniform(2400, 8200, 14), rng.uniform(0.7, 2.2, 14))]
    glass = [ping(h, m, 0.45) for h, m in zip(rng.uniform(900, 2600, 10), rng.uniform(3, 8, 10))]
    sill = [ping(h, m, 0.25) for h, m in zip(rng.uniform(240, 720, 8), rng.uniform(10, 24, 8))]
    bubble = [ping(h, m, 0.0, g) for h, m, g in zip(rng.uniform(700, 1700, 8), rng.uniform(7, 16, 8), rng.uniform(0.1, 0.5, 8))]
    far = noise([(20, -30), (90, -13), (400, -5), (1300, 0), (3500, -4), (8000, -12), (14000, -24), (20000, -40)])
    x = far * slow(5, db(-2.0), db(1.0)) * (1.0 if heavy else 0.75)
    x += drops(900 if heavy else 420, small, sigma=0.6) * (0.50 if heavy else 0.55) * slow(4, db(-2), db(1.5))
    x += drops(60 if heavy else 26, glass, sigma=0.5) * (0.36 if heavy else 0.34)
    x += drops(9 if heavy else 5, sill, 0.6, 0.35) * (0.20 if heavy else 0.17)
    x += drops(7, bubble, 0.7, 0.4) * 0.06
    # behind the glass of a closed window
    x = room(x, 0.35, 0.30, [(20, -6), (300, 0), (2500, -4), (9000, -18), (20000, -40)])
    return np.stack([np.fft.irfft(np.fft.rfft(c) * curve([(20, -18), (60, 1), (180, 4), (900, 1), (2200, -4), (5000, -10), (11000, -17), (20000, -30)]), N) for c in x])


# The strikes worth keeping of a real storm: part, from second, to second, average loudness of its loudest moment. First the near ones, then the far.
# "Thunderstorm after hot summer day, 17 minutes" by stephan (PDSounds), public domain, on Wikimedia Commons
STRIKES = [(3, 183.6, 199.5, -13), (2, 219.7, 236.0, -13), (2, 21.5, 31.0, -14), (3, 48.3, 58.8, -19), (1, 159.2, 173.0, -19), (2, 96.1, 108.5, -20)]


def thunder(folder, part, a, b, loud):
    """One strike, without the rain and the hiss that were around it."""
    path = folder / f"Thunderstorm_after_hot_summer_day_17_minutes_0{part}_of_04.ogg"
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", str(path), "-f", "f32le", "-ar", str(SR), "-ac", "2", "-"], capture_output=True, check=True).stdout
    x = np.frombuffer(raw, "<f4").reshape(-1, 2).T
    size, hop = 4096, 1024
    win = np.sqrt(np.hanning(size + 1)[:-1])
    spec = lambda y: np.stack([np.fft.rfft(y[:, s:s + size] * win) for s in range(0, y.shape[1] - size, hop)])
    # the quietest moments of the minute around it tell what is only rain
    near = np.abs(spec(x[:, max(0, int((a - 30) * SR)):int((b + 30) * SR)])) ** 2
    calm = near[np.argsort(near[:, :, 9:90].sum((1, 2)))[:len(near) // 6]].mean(0)
    y = x[:, int(a * SR):int(b * SR)]
    S = spec(y)
    P = np.abs(S) ** 2
    P = np.apply_along_axis(lambda v: np.convolve(v, np.ones(5) / 5, "same"), 0, P)
    S *= np.maximum(1 - 2.2 * calm / (P + 1e-12), 0.02) * curve([(20, -8), (45, 0), (900, 0), (3000, -4), (9000, -14), (20000, -30)], np.fft.rfftfreq(size, 1 / SR))
    out = np.zeros_like(y, dtype=float)
    for i, s in enumerate(range(0, y.shape[1] - size, hop)):
        out[:, s:s + size] += np.fft.irfft(S[i], size) * win / 2
    n, t = out.shape[1], np.arange(out.shape[1]) / SR
    out *= np.minimum(1, t / 0.12) * np.clip((n / SR - t) / 3.5, 0, 1) ** 1.5
    k = SR // 5
    peak = np.sqrt((out[:, :n // k * k].reshape(2, -1, k) ** 2).mean((0, 2)).max())
    return out / peak * db(loud), np.sqrt((out ** 2).mean()) / peak * db(loud)


def write(x, path, loud):
    """To an .ogg at that average loudness, with a soft ceiling."""
    x = x / np.sqrt((x ** 2).mean()) * db(loud)
    x = np.where(np.abs(x) > 0.5, np.sign(x) * (0.5 + 0.45 * np.tanh((np.abs(x) - 0.5) / 0.45)), x)
    p = subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", str(SR), "-ac", "2", "-i", "-", "-map_metadata", "-1", "-c:a", "libvorbis", "-q:a", "3", str(path)],
                       input=x.T.astype("<f4").tobytes())
    if p.returncode:
        raise SystemExit("ffmpeg failed")
    print(f"{path.name:14} {x.shape[1] / SR:5.1f} s  peak {np.abs(x).max():.2f}  {path.stat().st_size / 1e6:.2f} MB", flush=True)


def make(job):
    """One file, in its own process."""
    global rng
    name, out, folder = job
    rng = np.random.default_rng(sum(map(ord, name)))
    if name == "rain":
        x, loud = rain(False), -25
    elif name == "storm":
        x, loud = rain(True) + 0.55 * blow(slow(6, 0.05, 0.8), 0.25, 0.2), -22
    elif name == "wind":
        x, loud = blow(np.clip(slow(5, -0.1, 1), 0.02, 1)), -24
    elif name == "snow":
        x, loud = room(blow(slow(8, 0.05, 0.45), 0.12, 0.05), 0.5, 0.4, [(20, 0), (400, -3), (2000, -20), (20000, -60)]), -31
    else:
        x, average = thunder(folder, *STRIKES[int(name[-1]) - 1])
        loud = 20 * np.log10(average)
    write(x, out / f"{name}.ogg", loud)


if __name__ == "__main__":
    out, folder = Path(sys.argv[1]), Path(sys.argv[2]) if len(sys.argv) > 2 else None
    out.mkdir(parents=True, exist_ok=True)
    names = ["storm", "rain", "wind", "snow"] + ([f"thunder-{i + 1}" for i in range(len(STRIKES))] if folder else [])
    with ProcessPoolExecutor(4) as pool:
        list(pool.map(make, [(n, out, folder) for n in names]))
