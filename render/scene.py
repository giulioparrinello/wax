"""The room, in metres. Everything is modelled here, except plant and vase (Poly Haven, CC0).

Used by bake.py. Lights are kept apart on purpose: light is additive, so the app can sum the
separate renders live, with any colour and intensity, and the result is physically right.
Wall, plinth, desk and wax are neutral on purpose too: the app tints them through masks.
"""
import math
from pathlib import Path

import bmesh
import bpy
from mathutils import Matrix, Vector

# ---------- layout ----------
SPINDLE = Vector((-0.055, 0.0))       # on the plinth, from its centre
PIVOT_DIST, ARM_LEN, PIVOT_DEG = 0.222, 0.237, 38.0
PIVOT = SPINDLE + PIVOT_DIST * Vector((math.cos(math.radians(PIVOT_DEG)), math.sin(math.radians(PIVOT_DEG))))
REST_DEG = 272.0
FEET, PLINTH_H = 0.012, 0.050
DECK = FEET + PLINTH_H                # top of the plinth
PLATTER_TOP = DECK + 0.018
RECORD_TOP = PLATTER_TOP + 0.0042
PIVOT_Z = 0.1040
RECORD_R, LABEL_R = 0.1505, 0.0500
GROOVE_OUT, GROOVE_IN = 0.1460, 0.0600
WALL_Y = 0.36

FLAME = {"candleA": (-0.007, -0.003, 0.000), "candleB": (0.007, -0.003, 0.000), "candleC": (0.000, 0.005, 0.007)}
LIGHTS = list(FLAME) + ["lamp", "window", "wash", "spot"]
HEIGHTS = (0.128, 0.098, 0.070, 0.042, 0.018)      # of the candle, from new to burnt down
POOL = (0, 0.0335, 0.0375, 0.0415, 0.0450)          # and of the wax that has run into the dish, its radius

VIEWS = {
    # turntable offset, candle, lamp, sleeve, camera, target, lens, f-stop (0 = all sharp), focus point
    "room": dict(table=(0.045, 0.0), candle=(0.365, -0.035), lamp=(0.512, 0.190), sleeve="lean",
                 cam=(0.03, -1.32, 0.47), at=(0.045, 0.10, 0.118), lens=44, fstop=0, focus=(0, 0, 0.09)),
    "close": dict(table=(0.045, 0.0), candle=(0.325, 0.135), lamp=(0.60, 0.20), sleeve="lean",
                  cam=(-0.255, -0.405, 0.265), at=(0.050, 0.020, 0.099), lens=45, fstop=5.6, focus=(0.055, -0.045, 0.086)),
    "top": dict(table=(0.165, 0.0), candle=(-0.128, 0.182), lamp=None, sleeve="flat",
                cam=(-0.045, -0.0001, 1.26), at=(-0.045, 0.0, 0.0), lens=43, fstop=0, focus=(0, 0, 0.08)),
    "dark": dict(table=(0.0, 0.0), candle=(0.305, 0.060), lamp=None, sleeve=None,
                 cam=(-0.02, -1.05, 0.36), at=(0.035, 0.03, 0.080), lens=50, fstop=0, focus=(0, 0, 0.09)),
}


# ---------- mesh helpers ----------
def obj_from_bm(name, bm, mat=None, smooth=35):
    me = bpy.data.meshes.new(name)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    bm.to_mesh(me)
    bm.free()
    if smooth:
        me.shade_smooth()
        me.set_sharp_from_angle(angle=math.radians(smooth))
    ob = bpy.data.objects.new(name, me)
    bpy.context.scene.collection.objects.link(ob)
    if mat:
        me.materials.append(mat)
    return ob


def lathe(name, profile, mat, seg=128, smooth=35):
    """Revolves (radius, z) points around Z."""
    bm = bmesh.new()
    rings = []
    for r, z in profile:
        if r < 1e-6:
            rings.append([bm.verts.new((0, 0, z))])
        else:
            rings.append([bm.verts.new((r * math.cos(2 * math.pi * i / seg), r * math.sin(2 * math.pi * i / seg), z))
                          for i in range(seg)])
    for a, b in zip(rings, rings[1:]):
        for i in range(seg):
            j = (i + 1) % seg
            if len(a) == 1 and len(b) == 1:
                continue
            if len(a) == 1:
                bm.faces.new((a[0], b[i], b[j]))
            elif len(b) == 1:
                bm.faces.new((a[i], a[j], b[0]))
            else:
                bm.faces.new((a[i], a[j], b[j], b[i]))
    return obj_from_bm(name, bm, mat, smooth)


def slab(name, w, d, h, mat, corner=0.0, bevel=0.0, seg=12):
    """Box from z=0 to h with rounded vertical corners and softened edges."""
    bm = bmesh.new()
    pts = []
    if corner > 0:
        for cx, cy, a0 in ((w / 2 - corner, d / 2 - corner, 0), (-w / 2 + corner, d / 2 - corner, 90),
                           (-w / 2 + corner, -d / 2 + corner, 180), (w / 2 - corner, -d / 2 + corner, 270)):
            for i in range(seg + 1):
                a = math.radians(a0 + 90 * i / seg)
                pts.append((cx + corner * math.cos(a), cy + corner * math.sin(a)))
    else:
        pts = [(w / 2, d / 2), (-w / 2, d / 2), (-w / 2, -d / 2), (w / 2, -d / 2)]
    lo = [bm.verts.new((x, y, 0)) for x, y in pts]
    hi = [bm.verts.new((x, y, h)) for x, y in pts]
    bm.faces.new(lo[::-1])
    bm.faces.new(hi)
    n = len(pts)
    for i in range(n):
        bm.faces.new((lo[i], lo[(i + 1) % n], hi[(i + 1) % n], hi[i]))
    ob = obj_from_bm(name, bm, mat, 40)
    if bevel:
        m = ob.modifiers.new("bevel", "BEVEL")
        m.width, m.segments, m.limit_method, m.angle_limit = bevel, 4, "ANGLE", math.radians(50)
        m.harden_normals = True
    return ob


def rod(name, p0, p1, r0, r1, mat, seg=48, cap=0.0008):
    """A cylinder or cone between two points, with softened ends."""
    p0, p1 = Vector(p0), Vector(p1)
    ln = (p1 - p0).length
    c = min(cap, r0 * 0.4, r1 * 0.4, ln * 0.2)
    ob = lathe(name, [(0, 0), (r0 - c, 0), (r0, c), (r1, ln - c), (r1 - c, ln), (0, ln)], mat, seg, 50)
    ob.matrix_world = Matrix.Translation(p0) @ (p1 - p0).to_track_quat("Z", "Y").to_matrix().to_4x4()
    return ob


def join(name, obs):
    """Bakes modifiers and transforms of several objects into one mesh, in world space."""
    dg = bpy.context.evaluated_depsgraph_get()
    bpy.context.view_layer.update()
    dg.update()
    mats, bm = [], bmesh.new()
    for o in obs:
        me = bpy.data.meshes.new_from_object(o.evaluated_get(dg))
        me.transform(o.matrix_world)
        base = []
        for m in me.materials:
            if m not in mats:
                mats.append(m)
            base.append(mats.index(m))
        for p in me.polygons:
            p.material_index = base[p.material_index] if base else 0
        bm.from_mesh(me)
        bpy.data.meshes.remove(me)
    out = bpy.data.meshes.new(name)
    bm.to_mesh(out)
    bm.free()
    for m in mats:
        out.materials.append(m)
    for o in obs:
        bpy.data.objects.remove(o)
    ob = bpy.data.objects.new(name, out)
    bpy.context.scene.collection.objects.link(ob)
    return ob


# ---------- materials ----------
def principled(name, color, rough=0.5, metal=0.0, **kw):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*color, 1)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    for k, v in kw.items():
        b.inputs[k].default_value = v
    return m


class Nodes:
    """Shorthand to wire a material."""
    def __init__(self, mat):
        self.t = mat.node_tree
        self.bsdf = self.t.nodes["Principled BSDF"]

    def add(self, kind, **props):
        n = self.t.nodes.new(kind)
        for k, v in props.items():
            setattr(n, k, v)
        return n

    def link(self, a, b):
        self.t.links.new(a, b)

    def image(self, path, scale, linear, rot=0.0, offset=(0, 0, 0)):
        co = self.add("ShaderNodeTexCoord")
        mp = self.add("ShaderNodeMapping")
        mp.inputs["Scale"].default_value = (scale, scale, scale)
        mp.inputs["Rotation"].default_value = (0, 0, rot)
        mp.inputs["Location"].default_value = offset
        im = self.add("ShaderNodeTexImage", projection="BOX", projection_blend=0.15, interpolation="Cubic")
        im.image = bpy.data.images.load(str(path), check_existing=True)
        if linear:
            im.image.colorspace_settings.name = "Non-Color"
        self.link(co.outputs["Object"], mp.inputs["Vector"])
        self.link(mp.outputs["Vector"], im.inputs["Vector"])
        return im

    def ramp(self, src, stops):
        r = self.add("ShaderNodeValToRGB")
        els = r.color_ramp.elements
        while len(els) > 1:
            els.remove(els[-1])
        els[0].position, els[0].color = stops[0][0], (*stops[0][1], 1)
        for p, c in stops[1:]:
            e = els.new(p)
            e.color = (*c, 1)
        self.link(src, r.inputs["Fac"])
        return r.outputs["Color"]

    def bump(self, height, strength, dist):
        b = self.add("ShaderNodeBump")
        b.inputs["Strength"].default_value = strength
        b.inputs["Distance"].default_value = dist
        self.link(height, b.inputs["Height"])
        self.link(b.outputs["Normal"], self.bsdf.inputs["Normal"])


def g(v):
    return (v, v, v)


def wood(name, tex, scale, dark, light, r0, r1, coat=0.0, rot=0.0, offset=(0, 0, 0), bump=0.12):
    """Neutral wood: only the grain, in grey. The colour comes from the app."""
    m = principled(name, g(0.5))
    n = Nodes(m)
    im = n.image(tex / "diff.jpg", scale, False, rot, offset)
    bw = n.add("ShaderNodeRGBToBW")
    n.link(im.outputs["Color"], bw.inputs["Color"])
    n.link(n.ramp(bw.outputs["Val"], [(dark[0], g(dark[1])), (light[0], g(light[1]))]), n.bsdf.inputs["Base Color"])
    ro = n.image(tex / "rough.jpg", scale, True, rot, offset)
    n.link(n.ramp(ro.outputs["Color"], [(0.2, g(r0)), (0.85, g(r1))]), n.bsdf.inputs["Roughness"])
    n.bump(bw.outputs["Val"], bump, 0.0006)
    n.bsdf.inputs["Coat Weight"].default_value = coat
    n.bsdf.inputs["Coat Roughness"].default_value = 0.12
    return m


def make_materials(tex):
    M = {}
    M["plinth"] = wood("plinth", tex / "black_walnut_veneer_02", 1.6, (0.10, 0.20), (0.42, 0.62), 0.24, 0.42, 0.35,
                       offset=(0.13, 0.31, 0.2))
    M["desk"] = wood("desk", tex / "american_walnut_veneer", 0.95, (0.06, 0.16), (0.30, 0.50), 0.20, 0.42, 0.25,
                     offset=(0.4, 0.17, 0))

    # limewash: broad cloudy strokes over fine plaster
    m = M["wall"] = principled("wall", g(0.55), 0.92)
    n = Nodes(m)
    co = n.add("ShaderNodeTexCoord")
    clouds = []
    for sx, sz, det, seed in ((2.6, 3.4, 6, 0), (7.0, 5.0, 4, 7)):
        mp = n.add("ShaderNodeMapping")
        mp.inputs["Scale"].default_value = (sx, 1, sz)
        mp.inputs["Location"].default_value = (seed, seed, seed)
        no = n.add("ShaderNodeTexNoise")
        no.inputs["Scale"].default_value = 1.0
        no.inputs["Detail"].default_value = det
        no.inputs["Roughness"].default_value = 0.62
        no.inputs["Distortion"].default_value = 0.25
        n.link(co.outputs["Object"], mp.inputs["Vector"])
        n.link(mp.outputs["Vector"], no.inputs["Vector"])
        clouds.append(no.outputs["Fac"])
    mix = n.add("ShaderNodeMath", operation="ADD")
    n.link(clouds[0], mix.inputs[0])
    n.link(clouds[1], mix.inputs[1])
    half = n.add("ShaderNodeMath", operation="MULTIPLY")
    half.inputs[1].default_value = 0.5
    n.link(mix.outputs[0], half.inputs[0])
    n.link(n.ramp(half.outputs[0], [(0.30, g(0.40)), (0.52, g(0.54)), (0.72, g(0.68))]), n.bsdf.inputs["Base Color"])
    pl = n.image(tex / "painted_plaster_wall" / "rough.jpg", 0.9, True)
    h = n.add("ShaderNodeMath", operation="MULTIPLY_ADD")
    h.inputs[1].default_value = 0.6
    n.link(pl.outputs["Color"], h.inputs[0])
    n.link(half.outputs[0], h.inputs[2])
    n.bump(h.outputs[0], 0.30, 0.0030)

    # vinyl: highlights stretched across the grooves, plus rings of slightly different density
    m = M["vinyl"] = principled("vinyl", g(0.005), 0.30, **{"Anisotropic": 0.93, "Anisotropic Rotation": 0.25})
    n = Nodes(m)
    tg = n.add("ShaderNodeTangent", direction_type="RADIAL", axis="Z")
    n.link(tg.outputs["Tangent"], n.bsdf.inputs["Tangent"])
    co = n.add("ShaderNodeTexCoord")
    ln = n.add("ShaderNodeVectorMath", operation="LENGTH")
    flat = n.add("ShaderNodeVectorMath", operation="MULTIPLY")
    flat.inputs[1].default_value = (1, 1, 0)
    n.link(co.outputs["Object"], flat.inputs[0])
    n.link(flat.outputs[0], ln.inputs[0])
    no = n.add("ShaderNodeTexNoise", noise_dimensions="1D")
    no.inputs["Scale"].default_value = 1100
    no.inputs["Detail"].default_value = 5
    n.link(ln.outputs["Value"], no.inputs["W"])
    n.link(n.ramp(no.outputs["Fac"], [(0.35, g(0.27)), (0.65, g(0.36))]), n.bsdf.inputs["Roughness"])

    M["vinylflat"] = principled("vinylflat", g(0.006), 0.10)
    M["paper"] = principled("paper", g(0.80), 0.62, **{"Specular IOR Level": 0.25})
    M["kraft"] = principled("kraft", (0.34, 0.20, 0.105), 0.75)
    M["kraft2"] = principled("kraft2", (0.115, 0.022, 0.018), 0.60)
    M["felt"] = principled("felt", g(0.018), 0.95, **{"Sheen Weight": 0.25})
    M["rubber"] = principled("rubber", g(0.02), 0.7)
    M["steel"] = principled("steel", g(0.62), 0.24, 1.0)
    M["dark"] = principled("dark", (0.030, 0.029, 0.028), 0.34, 0.0)
    M["brass"] = principled("brass", (0.83, 0.58, 0.27), 0.20, 1.0)
    M["ivory"] = principled("ivory", (0.70, 0.62, 0.47), 0.32)
    M["wick"] = principled("wick", (0.02, 0.016, 0.012), 0.9)
    M["opal"] = principled("opal", g(0.82), 0.10, **{"Subsurface Weight": 0.5, "Subsurface Scale": 0.012, "Subsurface Radius": (1, 1, 1), "Coat Weight": 0.5})

    # brushed brass with a hint of patina
    m = M["brassold"] = principled("brassold", (0.72, 0.49, 0.22), 0.30, 1.0)
    n = Nodes(m)
    no = n.add("ShaderNodeTexNoise")
    no.inputs["Scale"].default_value = 45
    no.inputs["Detail"].default_value = 8
    n.link(n.ramp(no.outputs["Fac"], [(0.35, g(0.18)), (0.65, g(0.42))]), n.bsdf.inputs["Roughness"])

    M["wax"] = principled("wax", (0.90, 0.80, 0.64), 0.38, **{
        "Subsurface Weight": 1.0, "Subsurface Scale": 0.010, "Subsurface Radius": (1.0, 0.82, 0.62), "Coat Weight": 0.15})
    return M


# ---------- objects ----------
def turntable(M, at):
    """Everything but the moving arm, which the app draws live."""
    x, y = at
    out = {}
    base = Vector((x, y, 0))
    sp = Vector((x + SPINDLE.x, y + SPINDLE.y, 0))
    pv = Vector((x + PIVOT.x, y + PIVOT.y, 0))

    o = slab("plinth", 0.460, 0.360, PLINTH_H, M["plinth"], 0.034, 0.0045)
    o.location = base + Vector((0, 0, FEET))
    out["plinth"] = o
    for sx in (-1, 1):
        for sy in (-1, 1):
            f = lathe("foot", [(0, 0), (0.017, 0), (0.019, 0.002), (0.016, FEET), (0, FEET)], M["brass"], 48)
            f.location = base + Vector((sx * 0.185, sy * 0.135, 0))

    # brass ring let into the wood around the platter
    r = lathe("ring", [(0.1600, 0), (0.1602, 0.0009), (0.1622, 0.0009), (0.1624, 0)], M["brass"], 256)
    r.location = sp + Vector((0, 0, DECK))
    p = lathe("platter", [(0, 0.002), (0.1400, 0.002), (0.1530, 0.003), (0.1545, 0.0045), (0.1545, 0.0135),
                          (0.1520, 0.0165), (0.1500, 0.0170), (0, 0.0170)], M["steel"], 256, 25)
    p.location = sp + Vector((0, 0, DECK))
    f = lathe("mat", [(0, 0), (0.1475, 0), (0.1480, 0.0008), (0.1475, 0.0018), (0, 0.0018)], M["felt"], 192)
    f.location = sp + Vector((0, 0, DECK + 0.0170))

    t = RECORD_TOP
    rec = lathe("record", [(0.0600, 0.0020), (0.1462, 0.0020), (0.1478, 0.0025), (0.1495, 0.0024), (RECORD_R, 0.0014),
                           (0.1495, 0.0004), (0.0600, 0.0004)], M["vinyl"], 360, 60)
    rec.location = sp + Vector((0, 0, t - 0.0020))
    dead = lathe("deadwax", [(LABEL_R - 0.001, 0.0021), (0.0520, 0.0021), (0.0602, 0.0020)], M["vinylflat"], 256)
    dead.location = rec.location
    lab = lathe("label", [(0.0036, 0.0022), (LABEL_R - 0.0004, 0.0022), (LABEL_R, 0.0020)], M["paper"], 192)
    lab.location = rec.location
    out["record"], out["deadwax"], out["label"] = rec, dead, lab
    s = lathe("spindle", [(0.0036, -0.004), (0.0036, 0.0085), (0.0030, 0.0105), (0.0012, 0.0116), (0, 0.0118)], M["brass"], 48)
    s.location = Vector((sp.x, sp.y, t))

    # arm base: stepped brass, then a dark post the arm turns on
    z = DECK
    b = lathe("armbase", [(0, 0), (0.0270, 0), (0.0275, 0.0010), (0.0275, 0.0060), (0.0262, 0.0075), (0.0200, 0.0078),
                          (0.0190, 0.0085), (0.0190, 0.0190), (0.0180, 0.0200), (0, 0.0200)], M["brass"], 128, 30)
    b.location = pv + Vector((0, 0, z))
    b2 = lathe("armpost", [(0.0120, 0.0195), (0.0120, 0.0270), (0.0110, 0.0282), (0, 0.0282)], M["dark"], 96, 30)
    b2.location = b.location

    # arm rest
    a = math.radians(REST_DEG)
    rp = pv + Vector((math.cos(a) * 0.118, math.sin(a) * 0.118, 0))
    rod("restpost", (rp.x, rp.y, z), (rp.x, rp.y, PIVOT_Z - 0.0085), 0.0042, 0.0032, M["brass"])
    side = Vector((-math.sin(a), math.cos(a), 0))
    rod("restbar", rp + side * 0.0075 + Vector((0, 0, PIVOT_Z - 0.0085)), rp - side * 0.0075 + Vector((0, 0, PIVOT_Z - 0.0085)),
        0.0021, 0.0021, M["brass"])
    for s_ in (-1, 1):
        q = rp + side * 0.0075 * s_
        rod("restfork", (q.x, q.y, PIVOT_Z - 0.0095), (q.x, q.y, PIVOT_Z + 0.0015), 0.0019, 0.0015, M["brass"])

    # knob: fluted, with a flat polished cap
    bm = bmesh.new()
    n, prof = 72, [(0.0150, 0), (0.0150, 0.0110), (0.0138, 0.0128), (0, 0.0128)]
    rings = []
    for i, (r_, z_) in enumerate(prof):
        if r_ == 0:
            rings.append([bm.verts.new((0, 0, z_))])
            continue
        rr = [r_ - (0.00055 if (k % 2 and i < 2) else 0) for k in range(n)]
        rings.append([bm.verts.new((rr[k] * math.cos(2 * math.pi * k / n), rr[k] * math.sin(2 * math.pi * k / n), z_)) for k in range(n)])
    for a_, b_ in zip(rings, rings[1:]):
        for i in range(n):
            j = (i + 1) % n
            bm.faces.new((a_[i], a_[j], b_[0]) if len(b_) == 1 else (a_[i], a_[j], b_[j], b_[i]))
    k = obj_from_bm("knob", bm, M["brass"], 20)
    k.location = base + Vector((0.182, -0.132, DECK))
    return out


def arm(M):
    """The moving arm along +X, pivot at the origin. Exported as a mesh for the app."""
    parts = []
    parts.append(rod("tube", (-0.030, 0, 0), (ARM_LEN - 0.040, 0, 0), 0.0046, 0.0040, M["brass"], 40))
    parts.append(lathe("yoke", [(0, -0.0105), (0.0125, -0.0105), (0.0135, -0.0095), (0.0135, 0.0075), (0.0120, 0.0092), (0, 0.0096)],
                       M["dark"], 64, 30))
    parts.append(lathe("cap", [(0.0060, 0.0095), (0.0060, 0.0108), (0.0052, 0.0116), (0, 0.0118)], M["brass"], 40, 30))
    parts.append(rod("weight", (-0.066, 0, 0), (-0.034, 0, 0), 0.0165, 0.0165, M["dark"], 72, 0.0016))
    parts.append(rod("weightring", (-0.0385, 0, 0), (-0.0355, 0, 0), 0.0169, 0.0169, M["brass"], 72, 0.0004))
    parts.append(rod("collar", (ARM_LEN - 0.050, 0, 0), (ARM_LEN - 0.036, 0, 0), 0.0058, 0.0058, M["dark"], 40))

    # headshell, turned inwards like a real one
    hs = slab("shell", 0.046, 0.0175, 0.0024, M["dark"], 0.0045, 0.0005, 6)
    cart = slab("cart", 0.0250, 0.0150, 0.0130, M["ivory"], 0.0020, 0.0009, 4)
    nose = slab("nose", 0.0120, 0.0090, 0.0040, M["brass"], 0.0015, 0.0006, 4)
    a = math.radians(-21)
    c = Vector((ARM_LEN - 0.0170, 0.0, 0))
    R = Matrix.Rotation(a, 4, "Z")
    drop = RECORD_TOP - PIVOT_Z                      # height of the groove from the pivot
    hs.matrix_world = Matrix.Translation(c + Vector((0, 0, -0.0030))) @ R
    cart.matrix_world = Matrix.Translation(c + R @ Vector((0.0040, 0, -0.0160))) @ R
    nose.matrix_world = Matrix.Translation(c + R @ Vector((0.0110, 0, -0.0178))) @ R
    lift = rod("lift", c + R @ Vector((0.006, -0.0085, -0.0016)), c + R @ Vector((0.012, -0.0225, 0.0035)), 0.0011, 0.0009, M["brass"], 16)
    tip = c + R @ Vector((0.0182, 0, 0))
    can = rod("cantilever", c + R @ Vector((0.0120, 0, -0.0170)), (tip.x, tip.y, drop + 0.0006), 0.0005, 0.0004, M["steel"], 10, 0.0001)
    parts += [hs, cart, nose, lift, can]
    return join("arm", parts), (tip.x, tip.y)


def wax(M, at, h, pool=0):
    """The candle at one height, with its wick. Returns the objects and where the flame starts."""
    x, y = at
    r = 0.0285
    bm = bmesh.new()
    seg, rings = 160, []
    prof = [(0.0, 0.003), (r - 0.001, 0.003), (r, 0.0045), (r, h - 0.008), (r - 0.0002, h - 0.002), (r - 0.0014, h), (r - 0.0034, h - 0.0006),
            (r - 0.0062, h - 0.0065), (r - 0.0110, h - 0.0105), (r - 0.0190, h - 0.0118), (0.0, h - 0.0120)]
    for i, (rr, z) in enumerate(prof):
        if rr < 1e-6:
            rings.append([bm.verts.new((0, 0, z))])
            continue
        row = []
        for k in range(seg):
            a = 2 * math.pi * k / seg
            # uneven, melted rim
            w = 0.0022 * math.sin(a * 2 + 0.7) + 0.0012 * math.sin(a * 5 + 2.1) + 0.0006 * math.sin(a * 9)
            dz = w if 4 <= i <= 6 else (w * 0.3 if i == 7 else 0)
            dr = 0.0004 * math.sin(a * 3 + 1) if 2 <= i <= 5 else 0
            row.append(bm.verts.new(((rr + dr) * math.cos(a), (rr + dr) * math.sin(a), z + dz)))
        rings.append(row)
    for a_, b_ in zip(rings, rings[1:]):
        for i in range(seg):
            j = (i + 1) % seg
            if len(a_) == 1:
                bm.faces.new((a_[0], b_[i], b_[j]))
            elif len(b_) == 1:
                bm.faces.new((a_[i], a_[j], b_[0]))
            else:
                bm.faces.new((a_[i], a_[j], b_[j], b_[i]))
    w = obj_from_bm("wax", bm, M["wax"], 60)
    w.location = (x, y, 0)
    zt = h - 0.0125
    obs = [w, rod("wick", (x, y, zt), (x + 0.0012, y - 0.0006, zt + 0.0125), 0.0008, 0.0007, M["wick"], 12, 0.0001)]
    if pool:
        bm = bmesh.new()
        rows = []
        for f, z in ((1.0, 0.0030), (0.985, 0.0044), (0.95, 0.0051), (0.6, 0.0053)):
            rows.append([bm.verts.new(((pool * f + 0.0014 * math.sin(3 * a + 0.4) + 0.0008 * math.sin(7 * a + 1.9)) * math.cos(a),
                                       (pool * f + 0.0014 * math.sin(3 * a + 0.4) + 0.0008 * math.sin(7 * a + 1.9)) * math.sin(a), z))
                         for a in (2 * math.pi * k / seg for k in range(seg))])
        for a_, b_ in zip(rows, rows[1:]):
            for i in range(seg):
                j = (i + 1) % seg
                bm.faces.new((a_[i], a_[j], b_[j], b_[i]))
        bm.faces.new(rows[-1])
        p = obj_from_bm("waxpool", bm, M["wax"], 60)
        p.location = (x, y, 0)
        obs.append(p)
    return obs, Vector((x + 0.0012, y - 0.0006, zt + 0.0095))


def candle(M, at):
    lathe("dish", [(0, 0), (0.0430, 0), (0.0470, 0.0012), (0.0535, 0.0085), (0.0545, 0.0092), (0.0540, 0.0100), (0.0525, 0.0096),
                   (0.0460, 0.0032), (0, 0.0028)], M["brassold"], 160, 40).location = (*at, 0)
    w, base = wax(M, at, HEIGHTS[0])
    flames = {}
    for name, off in FLAME.items():
        m = bpy.data.materials.new(name)
        m.use_nodes = True
        t = m.node_tree
        t.nodes.clear()
        e, o = t.nodes.new("ShaderNodeEmission"), t.nodes.new("ShaderNodeOutputMaterial")
        e.inputs["Color"].default_value = (1.0, 0.52, 0.19, 1)      # about 1900 K
        e.inputs["Strength"].default_value = 1.0
        t.links.new(e.outputs[0], o.inputs[0])
        f = lathe(name, [(0, 0), (0.0026, 0.004), (0.0036, 0.010), (0.0030, 0.018), (0.0014, 0.027), (0, 0.033)], m, 24, 80)
        f.location = base + Vector(off)
        f.visible_camera = False
        flames[name] = f
    return w, flames, base


def sleeve(M, mode, tt):
    """The cover: 'lean' against the wall, or 'flat' on the desk. Returns the four corners of the front."""
    s = 0.315
    if mode == "flat":
        c, rx, rz = Vector((-0.318, -0.052, 0.0)), 0.0, math.radians(3.5)
        R = Matrix.Rotation(rz, 4, "Z")
    else:
        c = Vector((-0.390, WALL_Y - 0.0905, 0.0))
        R = Matrix.Rotation(math.radians(3.0), 4, "Z") @ Matrix.Rotation(math.radians(90 - 12.5), 4, "X")
    # local: x right, y up the cover, z out of the front
    o = slab("sleeve", s, s, 0.0036, M["paper"], 0, 0.0004)
    base = Matrix.Translation(c) @ R @ Matrix.Translation((0, 0 if mode == "flat" else s / 2, 0.0))
    o.matrix_world = base
    corners = [base @ Vector((sx * s / 2, sy * s / 2, 0.0036)) for sx, sy in ((-1, 1), (1, 1), (1, -1), (-1, -1))]
    if mode == "lean":
        for i, (dx, mt) in enumerate(((0.017, "kraft"), (0.038, "kraft2"))):
            b = slab("oldsleeve", s, s, 0.0034, M[mt], 0, 0.0004)
            b.matrix_world = base @ Matrix.Translation((dx, 0, -0.0046 * (i + 1)))
    return o, corners


def append(root, mid):
    with bpy.data.libraries.load(str(root / mid / f"{mid}.blend")) as (src, dst):
        dst.objects = src.objects
    obs = [o for o in dst.objects if o is not None and o.type == "MESH"]
    for o in obs:
        bpy.context.scene.collection.objects.link(o)
    return obs


def place(obs, loc, scale, rz=0.0):
    e = bpy.data.objects.new("holder", None)
    bpy.context.scene.collection.objects.link(e)
    for o in obs:
        if o.parent is None:
            o.parent = e
    e.location, e.scale, e.rotation_euler = loc, (scale,) * 3, (0, 0, rz)
    return e


def area(name, loc, target, size, power, color=(1, 1, 1), size_y=None):
    d = bpy.data.lights.new(name, "AREA")
    d.energy, d.color = power, color
    d.size = size
    if size_y:
        d.shape, d.size_y = "RECTANGLE", size_y
    o = bpy.data.objects.new(name, d)
    bpy.context.scene.collection.objects.link(o)
    o.location = loc
    o.rotation_euler = (Vector(target) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()
    o.visible_camera = False
    return o


class Room:
    """Builds one view and switches its lights."""

    def __init__(self, view, assets):
        bpy.ops.wm.read_factory_settings(use_empty=True)
        self.view, self.v = view, VIEWS[view]
        v, assets = self.v, Path(assets)
        M = self.M = make_materials(assets)
        self.groups = {k: [] for k in LIGHTS}
        self.props = []
        world = bpy.data.worlds.new("w")
        bpy.context.scene.world = world
        world.use_nodes = True
        world.node_tree.nodes["Background"].inputs["Strength"].default_value = 0

        # --- shell
        if view == "dark":
            m = principled("blackfloor", g(0.0), 0.20, **{"Specular IOR Level": 0.16})
            n = Nodes(m)                                    # mostly nothing, with a breath of reflection: black stays black
            mx, dk = n.add("ShaderNodeMixShader"), n.add("ShaderNodeEmission")
            dk.inputs["Strength"].default_value = 0
            mx.inputs["Fac"].default_value = 0.12
            out = next(x for x in m.node_tree.nodes if x.type == "OUTPUT_MATERIAL")
            n.link(dk.outputs[0], mx.inputs[1])
            n.link(n.bsdf.outputs[0], mx.inputs[2])
            n.link(mx.outputs[0], out.inputs["Surface"])
            f = slab("desk", 6, 6, 0.02, m, 0, 0)
            f.location = (0, 1.5, -0.02)
            self.desk = f
            self.wall = None
        else:
            self.desk = slab("desk", 3.2, 1.6, 0.04, M["desk"], 0, 0.003)
            self.desk.location = (0, WALL_Y - 0.035 - 0.8, -0.04)
            bm = bmesh.new()
            q = [bm.verts.new(p) for p in ((-3, WALL_Y, -1.2), (3, WALL_Y, -1.2), (3, WALL_Y, 2.6), (-3, WALL_Y, 2.6))]
            bm.faces.new(q)
            self.wall = obj_from_bm("wall", bm, M["wall"], 0)
            # the rest of the room, so that light bounces as in a room
            sh = principled("shell", g(0.32), 0.9)
            for pts in (((-3, -3, 2.6), (3, -3, 2.6), (3, WALL_Y, 2.6), (-3, WALL_Y, 2.6)),
                        ((3, -3, -1.2), (3, WALL_Y, -1.2), (3, WALL_Y, 2.6), (3, -3, 2.6)),
                        ((-3, -3, -1.2), (3, -3, -1.2), (3, WALL_Y, -1.2), (-3, WALL_Y, -1.2))):
                bm = bmesh.new()
                bm.faces.new([bm.verts.new(p) for p in pts])
                obj_from_bm("shell", bm, sh, 0)

        # --- things
        self.tt = turntable(M, v["table"])
        self.wax, flames, self.flame_base = candle(M, v["candle"])
        self.flames = flames
        for k, f in flames.items():
            self.groups[k].append(f)
        self.sleeve = self.cover_corners = None
        if v["sleeve"]:
            self.sleeve, self.cover_corners = sleeve(M, v["sleeve"], v["table"])
        if view in ("room", "close"):
            pl = append(assets, "potted_plant_02")
            place(pl, (-0.760, 0.055, 0), 0.50, math.radians(35))
        self.arm, self.tip = arm(M)
        t = v["table"]
        self.pivot = Vector((t[0] + PIVOT.x, t[1] + PIVOT.y, PIVOT_Z))
        self.spindle = Vector((t[0] + SPINDLE.x, t[1] + SPINDLE.y, RECORD_TOP))
        self.pose_arm(REST_DEG)

        self._lights(v)
        self._camera(v)
        self._render_settings()

    def burn(self, level):
        """The candle at one of HEIGHTS, its flame with it."""
        for o in self.wax:
            bpy.data.objects.remove(o, do_unlink=True)
        self.wax, self.flame_base = wax(self.M, self.v["candle"], HEIGHTS[level], POOL[level])
        for k, f in self.flames.items():
            f.location = self.flame_base + Vector(FLAME[k])

    # arm angle for a groove radius
    @staticmethod
    def arm_deg(r):
        L, D = ARM_LEN, PIVOT_DIST
        return 180 + PIVOT_DEG + math.degrees(math.acos((L * L + D * D - r * r) / (2 * L * D)))

    def pose_arm(self, deg, lift=0.0):
        self.arm.matrix_world = Matrix.Translation(self.pivot) @ Matrix.Rotation(math.radians(deg), 4, "Z") \
            @ Matrix.Rotation(math.radians(-lift), 4, "Y")

    def _lights(self, v):
        G = self.groups
        lampmat = self.M["opal"]
        self.lamp_mat = lampmat
        if v["lamp"]:
            x, y = v["lamp"]
            lathe("lampbase", [(0, 0), (0.046, 0), (0.048, 0.002), (0.046, 0.010), (0.012, 0.014), (0.0065, 0.020), (0.0060, 0.120),
                               (0.0200, 0.128), (0.0280, 0.134), (0, 0.134)], self.M["brassold"], 128, 35).location = (x, y, 0)
            r, cz = 0.070, 0.134 + 0.063
            prof = [(r * math.sin(a), -r * math.cos(a)) for a in (math.radians(20 + 160 * i / 40) for i in range(41))]
            prof[-1] = (0, r)
            gl = lathe("globe", prof, lampmat, 128, 80)
            gl.location = (x, y, cz)
            self.globe = gl
            inner = lathe("bulb", [(r * 0.90 * math.sin(math.pi * i / 24), -r * 0.90 * math.cos(math.pi * i / 24)) for i in range(25)], None, 48, 80)
            inner.location = gl.location
            m = bpy.data.materials.new("bulb")
            m.use_nodes = True
            t = m.node_tree
            t.nodes.clear()
            e, o = t.nodes.new("ShaderNodeEmission"), t.nodes.new("ShaderNodeOutputMaterial")
            e.inputs["Color"].default_value = (1.0, 0.66, 0.36, 1)
            t.links.new(e.outputs[0], o.inputs[0])
            inner.data.materials.append(m)
            # the glowing globe replaces the unlit glass while the lamp is on
            inner.scale = (1.112,) * 3
            G["lamp"].append(inner)
            self.lamp_emit = e
        else:
            G["lamp"].append(area("lamp", (0.85, 0.30, 0.75), (0.05, 0, 0.05), 0.20, 6.0, (1.0, 0.70, 0.42)))

        # moonlight or sunset: a low sun through a window with thin bars, on the left behind the camera
        d = Vector((0.66, 0.62, -0.42)).normalized()
        if self.view == "top":
            d = Vector((0.55, 0.30, -0.62)).normalized()
        sun = bpy.data.lights.new("sun", "SUN")
        sun.energy, sun.angle = 3.0, math.radians(1.1)
        so = bpy.data.objects.new("sun", sun)
        bpy.context.scene.collection.objects.link(so)
        so.rotation_euler = d.to_track_quat("-Z", "Y").to_euler()
        G["window"].append(so)
        # the window itself, standing across the light path
        c = Vector((0.02, 0.18, 0.15)) - d * 1.7
        q = d.to_track_quat("-Z", "Y").to_matrix().to_4x4()
        black = principled("gobo", g(0.0), 1.0)
        W, H, bar = 0.92, 0.86, 0.022
        cells = [(-2.4, 0, 3.0, 8), (2.4, 0, 4.8 - W * 2 + W * 0 - 0.0, 8)]
        frames = [((-W / 2 - 2, 0), (4, 9)), ((W / 2 + 2, 0), (4, 9)), ((0, H / 2 + 2), (W, 4)), ((0, -H / 2 - 2), (W, 4)),
                  ((-W / 6, 0), (bar, H)), ((W / 6, 0), (bar, H)), ((0, 0), (W, bar))]
        for (fx, fy), (fw, fh) in frames:
            bm = bmesh.new()
            bm.faces.new([bm.verts.new((fx + sx * fw / 2, fy + sy * fh / 2, 0)) for sx, sy in ((-1, -1), (1, -1), (1, 1), (-1, 1))])
            o = obj_from_bm("gobo", bm, black, 0)
            o.matrix_world = Matrix.Translation(c) @ q
            o.visible_camera = o.visible_glossy = o.visible_diffuse = False
            G["window"].append(o)
        G["window"].append(area("skyfill", tuple(c * 0.9), (0.05, 0.1, 0.05), 0.9, 1.6))

        # cove light behind the desk: takes the colours of the cover
        if self.view in ("dark",):
            G["wash"].append(area("rim", (-0.55, 0.55, 0.42), (0, 0, 0.07), 0.55, 5.0, size_y=0.12))
            G["spot"].append(area("fill", (-0.75, -1.0, 0.40), (0, 0, 0.03), 0.5, 1.1, (1.0, 0.78, 0.55)))
            off = bpy.data.collections.new("no floor")      # these two never touch the floor
            off.objects.link(self.desk)
            off.collection_objects[0].light_linking.link_state = "EXCLUDE"
            for o in (G["wash"][0], G["spot"][0]):
                o.light_linking.receiver_collection = off
        elif self.view == "top":
            G["wash"].append(area("wash", (-0.05, 0.345, 0.26), (0, -0.25, 0.02), 1.5, 5.0, size_y=0.05))
        else:
            G["wash"].append(area("wash", (0.02, WALL_Y - 0.0175, -0.030), (0.02, WALL_Y - 0.008, 1), 1.9, 7.0, size_y=0.022))

        # a small ceiling spot on cover and record, like a picture light
        sp = bpy.data.lights.new("spot", "SPOT")
        sp.energy, sp.color, sp.spot_size, sp.spot_blend, sp.shadow_soft_size = 26, (1.0, 0.80, 0.58), math.radians(56 if self.view == "top" else 44), 0.9, 0.035
        o = bpy.data.objects.new("spot", sp)
        bpy.context.scene.collection.objects.link(o)
        a, b = {"room": ((-0.20, -0.62, 1.25), (-0.15, 0.13, 0.10)), "close": ((-0.20, -0.62, 1.25), (-0.05, 0.08, 0.10)),
                "top": ((-0.70, -0.75, 1.15), (0.0, -0.05, 0.05)), "dark": ((-0.55, 0.35, 1.05), (0.0, 0.0, 0.08))}[self.view]
        o.location = a
        o.rotation_euler = (Vector(b) - Vector(a)).to_track_quat("-Z", "Y").to_euler()
        o.visible_camera = False
        G["spot"].append(o)

    def _camera(self, v):
        cd = bpy.data.cameras.new("cam")
        cd.sensor_width, cd.lens, cd.clip_start = 36, v["lens"], 0.01
        c = bpy.data.objects.new("cam", cd)
        bpy.context.scene.collection.objects.link(c)
        c.location = v["cam"]
        c.rotation_euler = (Vector(v["at"]) - Vector(v["cam"])).to_track_quat("-Z", "Y").to_euler()
        if v["fstop"]:
            cd.dof.use_dof = True
            cd.dof.aperture_fstop = v["fstop"]
            f = Vector(v["focus"])
            ax = (Vector(v["at"]) - Vector(v["cam"])).normalized()
            cd.dof.focus_distance = (f - Vector(v["cam"])).dot(ax)
        bpy.context.scene.camera = c
        self.cam = c

    def _render_settings(self):
        s = bpy.context.scene
        s.render.engine = "CYCLES"
        p = bpy.context.preferences.addons["cycles"].preferences
        p.compute_device_type = "OPTIX"
        p.get_devices()
        for d in p.devices:
            d.use = d.type == "OPTIX"
        c = s.cycles
        c.device = "GPU"
        c.use_adaptive_sampling, c.adaptive_threshold = True, 0.006
        c.use_denoising, c.denoiser = True, "OPENIMAGEDENOISE"
        c.denoising_input_passes, c.denoising_prefilter = "RGB_ALBEDO_NORMAL", "ACCURATE"
        c.max_bounces, c.diffuse_bounces, c.glossy_bounces, c.transmission_bounces = 10, 5, 5, 6
        c.caustics_reflective = c.caustics_refractive = False
        c.sample_clamp_indirect = 12
        s.view_settings.view_transform = "Standard"
        s.render.image_settings.file_format = "OPEN_EXR"
        s.render.image_settings.color_depth = "16"
        s.render.film_transparent = False

    POWER = {"candleA": 900.0, "candleB": 900.0, "candleC": 900.0, "lamp": 9.0}

    def only(self, *names):
        """Leaves on only the lights in names."""
        for k, obs in self.groups.items():
            for o in obs:
                o.hide_render = k not in names
        for k in FLAME:
            for o in self.groups[k]:
                o.data.materials[0].node_tree.nodes["Emission"].inputs["Strength"].default_value = self.POWER[k] / max(
                    1, sum(n in FLAME for n in names))
        if self.v["lamp"]:
            self.lamp_emit.inputs["Strength"].default_value = self.POWER["lamp"]
            self.globe.hide_render = "lamp" in names
