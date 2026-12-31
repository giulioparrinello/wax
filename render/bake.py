"""Renders what the app needs, one light at a time, in linear half floats.

    blender -b --factory-startup -P render/bake.py -- <assets> <out> <view> <width> <spp> [light,light | extras]

Per view:  <light>.npy  the scene lit by that light only, without the moving arm
           masks.npy    which pixels are cover, label, vinyl, plinth, wall, wax, desk, brass
           probe-<light>.npy  what the arm sees around it, for its reflections
           view.json    camera and key points;   arm.bin  the arm mesh
"""
import json, math, struct, sys
from pathlib import Path
import bpy
import numpy as np
from mathutils import Vector
sys.path.insert(0, str(Path(__file__).parent))
import scene as S
from shots import masks, shot

a = sys.argv[sys.argv.index("--") + 1:]
out, view, W, SPP = Path(a[1]) / a[2], a[2], int(a[3]), int(a[4])
only = a[5].split(",") if len(a) > 5 else S.LIGHTS + ["extras"]
H = W * 9 // 16
out.mkdir(parents=True, exist_ok=True)
R = S.Room(view, a[0])
sc = bpy.context.scene


R.arm.hide_render = True
for k in S.LIGHTS:
    if k in only:
        R.only(k)
        np.save(out / f"{k}.npy", shot(k, W, H, SPP).astype(np.float16))
        print("BAKED", view, k, flush=True)

if "extras" in only:
    # ---- reflections around the arm
    cam = sc.camera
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
    for f in S.FLAME:
        for o in R.groups[f]:
            o.visible_camera = True
    for k in S.LIGHTS:
        R.only(k)
        np.save(out / f"probe-{k}.npy", shot("p" + k, 256, 128, 256).astype(np.float16))
    for f in S.FLAME:
        for o in R.groups[f]:
            o.visible_camera = False
    sc.camera = cam

    np.save(out / "masks.npy", masks(R, W, H))

    # ---- arm mesh: position, normal, material
    R.arm.matrix_world.identity()
    me = R.arm.data
    me.calc_loop_triangles()
    ids = {"brass": 0, "dark": 1, "ivory": 2, "steel": 3}
    mi = [ids[m.name] for m in me.materials]
    nor = me.corner_normals
    verts, index, idx = {}, [], []
    for t in me.loop_triangles:
        for li in t.loops:
            v = me.vertices[me.loops[li].vertex_index].co
            n = nor[li].vector
            key = (round(v.x, 6), round(v.y, 6), round(v.z, 6), round(n.x, 2), round(n.y, 2), round(n.z, 2), mi[t.material_index])
            if key not in verts:
                verts[key] = len(verts)
            idx.append(verts[key])
    assert len(verts) < 65536
    with open(out.parent / "arm.bin", "wb") as f:
        f.write(struct.pack("<II", len(verts), len(idx)))
        f.write(np.array(list(verts), np.float32).tobytes())
        f.write(np.array(idx, np.uint16).tobytes())
    print("ARM", len(verts), "vertices", len(idx) // 3, "triangles")

    # ---- camera and key points
    sc.render.resolution_x, sc.render.resolution_y = W, H
    vp = cam.calc_matrix_camera(bpy.context.evaluated_depsgraph_get(), x=W, y=H) @ cam.matrix_world.inverted()
    fl = [list(R.flame_base + Vector(S.FLAME[k])) for k in S.FLAME]
    cd = cam.data
    spot = R.groups["spot"][-1].location
    info = dict(
        viewProj=[vp[r][c] for c in range(4) for r in range(4)],      # column-major
        eye=list(cam.location), spindle=list(R.spindle), pivot=list(R.pivot), tip=list(R.tip), armLen=S.ARM_LEN,
        pivotDist=S.PIVOT_DIST, pivotDeg=S.PIVOT_DEG, restDeg=S.REST_DEG, deckZ=S.DECK, recordR=S.RECORD_R, labelR=S.LABEL_R,
        grooveOut=S.GROOVE_OUT, grooveIn=S.GROOVE_IN, flames=fl, flameBase=list(R.flame_base), spot=list(spot),
        lamp=([*R.v["lamp"], 0.197] if R.v["lamp"] else [0.85, 0.30, 0.75]),
        cover=[list(c) for c in R.cover_corners] if R.cover_corners else None,
        fstop=R.v["fstop"], focus=cd.dof.focus_distance if R.v["fstop"] else 0, lens=cd.lens)
    (out / "view.json").write_text(json.dumps(info))
    print("BAKED", view, "extras", flush=True)
