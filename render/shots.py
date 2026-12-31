"""Renders that come back as arrays, for bake.py and candle.py."""
import tempfile
from pathlib import Path
import bpy
import numpy as np

tmp = Path(tempfile.mkdtemp())


def shot(name, w, h, spp, denoise=True, box=None, alpha=False):
    """Top row first. box: only that part, in pixels from the top left: x0, y0, x1, y1."""
    r, c = bpy.context.scene.render, bpy.context.scene.cycles
    r.resolution_x, r.resolution_y, r.resolution_percentage = w, h, 100
    c.samples, c.use_denoising = spp, denoise
    r.use_border = r.use_crop_to_border = box is not None
    if box:
        r.border_min_x, r.border_max_x, r.border_min_y, r.border_max_y = box[0] / w, box[2] / w, 1 - box[3] / h, 1 - box[1] / h
    r.film_transparent = alpha
    r.image_settings.color_mode = "RGBA" if alpha else "RGB"
    r.filepath = str(tmp / f"{name}.exr")
    bpy.ops.render.render(write_still=True)
    im = bpy.data.images.load(r.filepath)
    im.colorspace_settings.name = "Non-Color"
    im.alpha_mode = "CHANNEL_PACKED"
    w, h = im.size
    px = np.empty(w * h * 4, np.float32)
    im.pixels.foreach_get(px)
    bpy.data.images.remove(im)
    return px.reshape(h, w, 4)[::-1, :, :4 if alpha else 3]


def masks(R, w, h, spp=48, box=None):
    """Which pixels are cover, label, vinyl, plinth, wall, wax, desk, brass: flat emission per material."""
    sc = bpy.context.scene
    R.only()
    for o in R.groups["window"]:
        o.hide_render = True
    if R.v["lamp"]:
        R.globe.hide_render = False
    chan = {"paper": None, "vinyl": 2, "vinylflat": 2, "plinth": 3, "wall": 4, "wax": 5, "desk": 6, "brass": 7, "brassold": 7}
    emis = {}

    def flat(ch, layer):
        key = ch if ch is not None and ch // 3 == layer else -1
        if key not in emis:
            m = bpy.data.materials.new(f"mask{key}")
            m.use_nodes = True
            t = m.node_tree
            t.nodes.clear()
            e, o = t.nodes.new("ShaderNodeEmission"), t.nodes.new("ShaderNodeOutputMaterial")
            c = [0, 0, 0]
            if key >= 0:
                c[key % 3] = 1
            e.inputs["Color"].default_value = (*c, 1)
            t.links.new(e.outputs[0], o.inputs[0])
            emis[key] = m
        return emis[key]

    slots = [(o, i, s.material) for o in sc.objects if o.type == "MESH" for i, s in enumerate(o.material_slots) if s.material]
    layers = []
    for layer in range(3):
        for o, i, m in slots:
            ch = chan.get(m.name)
            if m.name == "paper":
                ch = 1 if o.name.startswith("label") else 0
            o.material_slots[i].material = flat(ch, layer)
        layers.append(shot(f"m{layer}", w, h, spp, False, box))
    for o, i, m in slots:
        o.material_slots[i].material = m
    return np.clip(np.concatenate(layers, 2), 0, 1).astype(np.float16)
