"""Downloads the CC0 assets used by the scene from Poly Haven, and checks their MD5.

    python render/fetch_assets.py <folder>
"""
import hashlib, json, sys, urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

UA = {"User-Agent": "asset-fetch/1.0"}
TEXTURES = {  # id: resolution
    "black_walnut_veneer_02": "4k",  # plinth
    "american_walnut_veneer": "4k",  # console top
    "beige_wall_001": "2k",
    "painted_plaster_wall": "4k",
    "rough_linen": "2k",             # book cloth
}
MODELS = {"potted_plant_02": "2k", "decorative_book_set_01": "2k", "brass_vase_02": "2k"}
MAPS = {"Diffuse": "diff", "Rough": "rough", "nor_gl": "nor"}


def get(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60).read()


def save(job):
    url, md5, dst = job
    if dst.exists() and hashlib.md5(dst.read_bytes()).hexdigest() == md5:
        return f"ok   {dst.name}"
    data = get(url)
    if hashlib.md5(data).hexdigest() != md5:
        raise SystemExit(f"checksum mismatch: {url}")
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(data)
    return f"new  {dst.name} {len(data) // 1024} KB"


def main():
    root = Path(sys.argv[1])
    jobs = []
    for tid, res in TEXTURES.items():
        f = json.loads(get(f"https://api.polyhaven.com/files/{tid}"))
        for key, short in MAPS.items():
            m = f[key][res]["jpg"]
            jobs.append((m["url"], m["md5"], root / tid / f"{short}.jpg"))
    for mid, res in MODELS.items():
        m = json.loads(get(f"https://api.polyhaven.com/files/{mid}"))["blend"][res]["blend"]
        jobs.append((m["url"], m["md5"], root / mid / f"{mid}.blend"))
        for rel, inc in m["include"].items():
            if ".." in rel or rel.startswith(("/", "\\")):
                raise SystemExit(f"unsafe path: {rel}")
            jobs.append((inc["url"], inc["md5"], root / mid / rel))
    with ThreadPoolExecutor(6) as ex:
        for line in ex.map(save, jobs):
            print(line)


main()
