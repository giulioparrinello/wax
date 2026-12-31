"""Quick look at a view with all lights on, tone mapped.  blender -b -P draft.py -- <assets> <out> <view[,view]> <w> <spp> [lights]"""
import sys
from pathlib import Path
import bpy
sys.path.insert(0, str(Path(__file__).parent))
import scene as S
a = sys.argv[sys.argv.index("--") + 1:]
assets, out, views, w, spp = a[0], a[1], a[2].split(","), int(a[3]), int(a[4])
sets = [x.split("+") for x in a[5].split(",")] if len(a) > 5 else [S.LIGHTS]
for v in views:
    r = S.Room(v, assets)
    s = bpy.context.scene
    s.render.resolution_x, s.render.resolution_y = w, w * 9 // 16
    s.cycles.samples = spp
    r.pose_arm(r.arm_deg(0.112))
    s.view_settings.view_transform = "AgX"
    s.view_settings.look = "AgX - Medium High Contrast"
    s.render.image_settings.file_format = "PNG"
    s.render.image_settings.color_depth = "8"
    for ls in sets:
        r.only(*ls)
        s.render.filepath = f"{out}/{v}{'-' + ls[0] if len(sets) > 1 else ''}.png"
        bpy.ops.render.render(write_still=True)
