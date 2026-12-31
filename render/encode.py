"""Turns the baked floats into images the GPU can read.

    python render/encode.py <bake> <web> [view ...] [--burn <dir>] [--android <assets> --astcenc <astcenc.exe>]

Light is stored as e = sqrt(x / (x + k)): fine steps in the shadows, no hard limit in the highlights.
The three candle positions become one colour image plus their ratios, at half size.
--burn encodes only what candle.py has made: the candle burning down.
"""
import argparse, json, struct, subprocess, tempfile
from pathlib import Path
import numpy as np
from PIL import Image

LUM = np.array([0.2126, 0.7152, 0.0722], np.float32)
FLAMES = ("candleA", "candleB", "candleC")
STATIC = ("lamp", "window", "wash", "spot")
LEVELS = (0.16, 0.34, 0.60)       # roughness of the reflection levels; the last one after them is diffuse


def curve(x, k):
    x = np.maximum(x, 0)
    return np.sqrt(x / (x + k))


def astc(a, path, block, tool):
    """Compressed for the GPU from 16-bit floats, so that dark gradients keep steps finer than 8 bits."""
    h, w = a.shape[:2]
    px = np.ones((h, w, 4), np.float16)
    px[..., :a.shape[2]] = np.clip(a, 0, 1)
    head = b"\xabKTX 11\xbb\r\n\x1a\n" + struct.pack("<13I", 0x04030201, 0x140B, 2, 0x1908, 0x881A, 0x1908, w, h, 0, 0, 1, 1, 0)
    with tempfile.TemporaryDirectory() as t:
        k = Path(t) / "in.ktx"
        k.write_bytes(head + struct.pack("<I", px.nbytes) + px.tobytes())
        subprocess.run([str(tool), "-cl", str(k), str(path), block, "-medium", "-silent"], check=True)


def half(a):
    h, w = a.shape[0] // 2 * 2, a.shape[1] // 2 * 2
    a = a[:h, :w]
    return (a[0::2, 0::2] + a[1::2, 0::2] + a[0::2, 1::2] + a[1::2, 1::2]) / 4


def rgb9e5(a):
    a = np.clip(a, 0, 65408.0)
    m = a.max(-1)
    e = np.maximum(-16, np.floor(np.log2(np.maximum(m, 1e-20)))) + 16
    d = 2.0 ** (e - 24)
    up = np.floor(m / d + 0.5) == 512
    e, d = e + up, np.where(up, d * 2, d)
    q = np.floor(a / d[..., None] + 0.5).astype(np.uint32)
    return q[..., 0] | q[..., 1] << 9 | q[..., 2] << 18 | e.astype(np.uint32) << 27


def dirs(w, h):
    lon = ((np.arange(w) + 0.5) / w - 0.5) * 2 * np.pi
    lat = (0.5 - (np.arange(h) + 0.5) / h) * np.pi
    lon, lat = np.meshgrid(lon, lat)
    return np.stack([np.sin(lon) * np.cos(lat), np.cos(lon) * np.cos(lat), np.sin(lat)], -1).astype(np.float32), np.cos(lat).astype(np.float32)


def prefilter(envs):
    """Each becomes 128 x 256: three roughness levels and the diffuse one, stacked. All at once: the weights are the slow part."""
    d, sa = dirs(128, 64)
    D, A = d.reshape(-1, 3), sa.reshape(-1)
    C = np.stack([half(e).reshape(-1, 3) for e in envs], 1).reshape(len(A), -1)
    levels = []
    for r in LEVELS + (None,):
        n = 1.0 if r is None else 2 / r ** 4 - 2
        rows = []
        for i in range(0, len(D), 1024):
            w = np.clip(D[i:i + 1024] @ D.T, 1e-6, 1)
            w = np.exp(n * np.log(w)) * A
            rows.append(w @ C / w.sum(1, keepdims=True))
        levels.append(np.concatenate(rows))
    out = np.stack(levels).reshape(4 * 64, 128, len(envs), 3)
    return [out[:, :, i] for i in range(len(envs))]


MOST, OTHERS = 2.4, 5.0          # how much brighter than with a new candle: more than this is added, not multiplied; range for the other lights


def atlas(tiles, cols):
    """Same-size images side by side, each with its last pixels repeated up to a whole block."""
    h, w = tiles[0].shape[:2]
    ph, pw = -(-h // 6) * 6, -(-w // 6) * 6
    t = [np.pad(np.repeat(x, 3, -1) if x.shape[-1] == 1 else x, ((0, ph - h), (0, pw - w), (0, 0)), "edge") for x in tiles]
    t += [np.zeros_like(t[0])] * (-len(t) % cols)
    rows = [np.concatenate(t[i:i + cols], 1) for i in range(0, len(t), cols)]
    a = np.concatenate(rows, 0)
    H, W = a.shape[:2]
    return a, [w / W, h / H, pw / W, ph / H]


def burn(i, bake, info, image, data):
    """The candle at each height: how it lights the room, and itself. The room is the one of the plates, changed where it must."""
    c = json.loads((i / "candle.json").read_text())
    x0, y0, x1, y1 = c["box"]
    W, H = c["size"]
    small = 2 if info["fstop"] else 1                       # out of focus: half is enough
    cut = (lambda a: half(a)) if small == 2 else (lambda a: a)
    k = info["k"]
    load = lambda n: np.load(i / f"{n}.npy").astype(np.float32)
    flames = lambda n: [load(f"{n}-{f}") for f in FLAMES]
    lv0 = flames("level0")
    mean0 = sum(lv0) / 3
    m = mean0 @ LUM
    eps = float(np.percentile(m, 40)) * 0.05 + 1e-6
    mk, wax0 = load("behind-masks"), load("wax0-candle")
    free = np.ones_like(wax0[..., 3])                       # what stands in front of the candle hides it
    if (i / "hidden.npy").exists():
        free = np.where(wax0[..., 3] > 0.04, np.clip(load("hidden")[..., 0] / np.maximum(wax0[..., 3], 0.04), 0, 1), 0)
    tiles = [curve(cut(sum(flames("behind")) / 3), k["candle"])] + [curve(cut(load(f"behind-{n}")), k[n]) for n in STATIC]
    tiles += [cut(np.stack([mk[..., 3], mk[..., 4], mk[..., 6]], -1)), cut(np.stack([mk[..., 7], wax0[..., 3], free], -1))]
    a, base = atlas(tiles, 4)
    image(a, "burn-base", "6x6")
    for n in range(len(c["heights"])):
        lv = flames(f"level{n}")
        r = (sum(lv) / 3 @ LUM + eps) / (m + eps)
        soft = 1 / np.sqrt(1 + (r / MOST) ** 2) if n else np.ones_like(r)
        image(np.stack([(l @ LUM + eps) / (m + eps) / 3 * soft for l in lv], -1), f"burn-move{n}", "6x6")
        if n:
            q = r * soft
            image(curve((sum(lv) / 3 - mean0 * q[..., None]).clip(0) / q[..., None], k["candle"]), f"burn-add{n}", "6x6")
            other = []
            for s in STATIC:
                a0, a1 = load(f"level0-{s}") @ LUM, load(f"level{n}-{s}") @ LUM
                e = float(np.percentile(a0, 40)) * 0.05 + 1e-6
                other.append(np.sqrt(np.clip((a1 + e) / (a0 + e), 0, OTHERS) / OTHERS))
            image(np.stack(other, -1), f"burn-ratio{n}", "6x6")
        w = {s: load(f"wax{n}-{s}") for s in ("candle",) + STATIC}
        order = ("candle", "lamp", "window", "wash", "spot")
        a, wax = atlas([curve(cut(w[s][..., :3]), k[s]) for s in order] + [cut(w["candle"][..., 3:])], 3)
        image(a, f"burn-wax{n}", "6x6")
    probes = [sum(np.load(bake / f"probe-{f}.npy").astype(np.float32) for f in FLAMES) / 3] + [load(f"probe-level{n}") for n in range(1, len(c["heights"]))]
    for n, e in enumerate(prefilter(probes)):
        data(rgb9e5(half(e)).tobytes(), f"burn-probe{n}")
    info["burn"] = dict(box=[x0 / W, y0 / H, (x1 - x0) / W, (y1 - y0) / H], base=base, wax=wax, heights=c["heights"],
                        at=c["rim"][0][:2], radius=0.0285, flame=[b[2] for b in c["flameBase"]])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("bake", type=Path)
    ap.add_argument("web", type=Path)
    ap.add_argument("views", nargs="*")
    ap.add_argument("--burn", type=Path)
    ap.add_argument("--android", type=Path)
    ap.add_argument("--astcenc", type=Path)
    a = ap.parse_args()
    for d in filter(None, (a.web, a.android)):
        d.mkdir(parents=True, exist_ok=True)
        (d / "arm.bin").write_bytes((a.bake / "arm.bin").read_bytes())
    for v in a.views or [p.name for p in a.bake.iterdir() if (p / "view.json").exists()]:
        i, o = a.bake / v, a.web / v
        o.mkdir(exist_ok=True)

        def image(px, name, block):
            Image.fromarray((np.clip(px, 0, 1) * 255 + 0.5).astype(np.uint8)).save(o / f"{name}.webp", lossless=True, exact=True, method=4)
            if a.android:
                astc(px, a.android / f"{v}-{name}.astc", block, a.astcenc)

        def data(b, name):
            (o / f"{name}.bin").write_bytes(b)
            if a.android:
                (a.android / f"{v}-{name}.bin").write_bytes(b)

        def finish(info):
            (o / "view.json").write_text(json.dumps(info))
            if a.android:
                (a.android / f"{v}-view.json").write_text(json.dumps(info))

        if a.burn:
            info = json.loads((o / "view.json").read_text())
            burn(a.burn / v, i, info, image, data)
            finish(info)
            print(v, "burn", info["burn"]["box"], flush=True)
            continue
        info = json.loads((i / "view.json").read_text())
        L = {k: np.load(i / f"{k}.npy").astype(np.float32) for k in FLAMES + STATIC}
        L["candle"] = sum(L[k] for k in FLAMES) / 3
        info["k"] = {}
        for k in ("candle",) + STATIC:
            # fine steps where most of the image is, but enough of them left for the brightest spots
            info["k"][k] = kk = float(max(np.percentile(L[k] @ LUM, 93), np.percentile(L[k].max(-1), 99.8) / 10, 1e-4))
            image(curve(L[k], kk), k, "5x5")
        m = half(L["candle"] @ LUM)
        eps = float(np.percentile(m, 40)) * 0.05 + 1e-6
        image(np.stack([(half(L[k] @ LUM) + eps) / (m + eps) / 3 for k in FLAMES], -1), "candle-move", "6x6")
        mk = np.load(i / "masks.npy").astype(np.float32)
        for n in range(3):
            image(mk[..., n * 3:n * 3 + 3], f"mask{n}", "5x5" if n == 0 else "6x6")
        names = FLAMES + STATIC
        for k, e in zip(names, prefilter([np.load(i / f"probe-{k}.npy").astype(np.float32) for k in names])):
            data(rgb9e5(e).tobytes(), f"probe-{k}")
        info["size"] = [L["lamp"].shape[1], L["lamp"].shape[0]]
        if (o / "view.json").exists():
            info["burn"] = json.loads((o / "view.json").read_text()).get("burn")
        finish(info)
        print(v, {k: round(x, 5) for k, x in info["k"].items()}, flush=True)


main()
