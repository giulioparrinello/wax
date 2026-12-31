"""The candle burning down, on top of what bake.py has made for a view.

    blender -b --factory-startup -P render/candle.py -- <assets> <out> <view> <width> <spp> [preview | wax]

The candle becomes a layer of its own, so that it can get shorter while the room stays:
    behind-<light>.npy, behind-masks.npy   what is behind it, only where it stands
    level<n>-<light>.npy                   the room at each height, small: how the light changes
    wax<n>-<light>.npy                     the candle alone at each height, with transparency
    probe-level<n>.npy                     what the arm reflects at that height
    hidden.npy                             close-up only: the tall candle behind what stands in front of it
    candle.json                            where everything is
"""
import json, math, sys
from pathlib import Path
import bpy
import numpy as np
from mathutils import Vector
sys.path.insert(0, str(Path(__file__).parent))
import scene as S
from shots import masks, shot

a = sys.argv[sys.argv.index("--") + 1:]
out, view, W, SPP = Path(a[1]) / a[2], a[2], int(a[3]), int(a[4])
preview = len(a) > 5                     # only the candle itself
H = W * 9 // 16
SW, SH = 640, 360
out.mkdir(parents=True, exist_ok=True)
R = S.Room(view, a[0])
sc = bpy.context.scene
R.arm.hide_render = True
cam = sc.camera
sc.render.resolution_x, sc.render.resolution_y = W, H
vp = cam.calc_matrix_camera(bpy.context.evaluated_depsgraph_get(), x=W, y=H) @ cam.matrix_world.inverted()


def pixel(p):
    q = vp @ Vector((*p, 1))
    return (0.5 + 0.5 * q.x / q.w) * W, (0.5 - 0.5 * q.y / q.w) * H


# where the candle is on the plate, with room for the blur
x, y = R.v["candle"]
pts = [pixel((x + 0.047 * math.cos(t), y + 0.047 * math.sin(t), z)) for t in np.linspace(0, 6.2832, 24) for z in (0.0, S.HEIGHTS[0] + 0.006)]
pad = 8 + (0.012 * W if R.v["fstop"] else 0)
X0, Y0 = max(0, int(min(p[0] for p in pts) - pad)) // 4 * 4, max(0, int(min(p[1] for p in pts) - pad)) // 4 * 4
X1, Y1 = min(W, int(max(p[0] for p in pts) + pad + 4) // 4 * 4), min(H, int(max(p[1] for p in pts) + pad + 4) // 4 * 4)
box = (X0, Y0, X1, Y1)
print("BOX", view, box, flush=True)


def seen(on):
    for o in R.wax:
        o.visible_camera = on


def level(n):
    R.burn(n)
    seen(False)


levels = (0, 2, 4) if a[5:] == ["preview"] else range(len(S.HEIGHTS))
info = dict(box=box, size=[W, H], heights=S.HEIGHTS, rim=[], flameBase=[])
level(0)
if not preview:
    for k in S.LIGHTS:
        R.only(k)
        np.save(out / f"behind-{k}.npy", shot("b" + k, W, H, SPP, box=box).astype(np.float16))
    print("CANDLE", view, "behind", flush=True)

rest = [o for o in sc.objects if o.type == "MESH" and o not in R.wax]
for n in levels:
    level(n)
    if not preview:
        for k in S.LIGHTS:
            R.only(k)
            np.save(out / f"level{n}-{k}.npy", shot(f"l{n}{k}", SW, SH, 320).astype(np.float16))
    # the candle alone: the rest of the room is a hole, but still gives light and hides what it hides
    # in the close-up things stand in front of it: there it is whole, and what hides it is kept apart
    seen(True)
    clear = R.v["fstop"]
    if clear and n == 0:
        for o in rest:
            o.is_holdout = True
        R.only("spot")
        np.save(out / "hidden.npy", shot("hidden", W, H, 64, box=box, alpha=True)[..., 3:].astype(np.float16))
        for o in rest:
            o.is_holdout = False
    was = [o.visible_camera for o in rest]
    for o in rest:
        o.visible_camera, o.is_holdout = o.visible_camera and not clear, not clear
    for name, ks in (("candle", list(S.FLAME)), ("lamp", ["lamp"]), ("window", ["window"]), ("wash", ["wash"]), ("spot", ["spot"])):
        R.only(*ks)
        np.save(out / f"wax{n}-{name}.npy", shot(f"w{n}{name}", W, H, SPP, box=box, alpha=True).astype(np.float16))
    for o, v in zip(rest, was):
        o.visible_camera, o.is_holdout = v, False
    print("CANDLE", view, "level", n, flush=True)
for n in range(len(S.HEIGHTS)):
    R.burn(n)
    h = S.HEIGHTS[n]
    info["rim"].append([x, y, h])
    info["flameBase"].append(list(R.flame_base))
(out / "candle.json").write_text(json.dumps(info))

if not preview:
    # masks behind the candle
    level(0)
    np.save(out / "behind-masks.npy", masks(R, W, H, 48, box))
    # reflections around the arm
    pd = bpy.data.cameras.new("pano")
    pd.type = "PANO"
    for holder in (pd, getattr(pd, "cycles", None)):
        try:
            holder.panorama_type = "EQUIRECTANGULAR"
        except Exception:
            pass
    pd.clip_start = 0.005
    po = bpy.data.objects.new("pano", pd)
    sc.collection.objects.link(po)
    mid = (R.pivot + R.spindle) / 2
    po.location = (mid.x, mid.y, S.PIVOT_Z + 0.02)
    po.rotation_euler = (math.pi / 2, 0, 0)
    sc.camera = po
    for f in R.flames.values():
        f.visible_camera = True
    for n in range(1, len(S.HEIGHTS)):
        R.burn(n)
        R.only(*S.FLAME)
        np.save(out / f"probe-level{n}.npy", shot(f"p{n}", 256, 128, 256).astype(np.float16))
    print("CANDLE", view, "done", flush=True)
