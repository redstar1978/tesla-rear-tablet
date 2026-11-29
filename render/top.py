# Blender: Model-Y-Innenraum in der Vogelperspektive (ohne Dach) für die Sitzheizungs-Karte.
# Aufruf: blender -b -P top.py -- <ausgabe.png> <hell|dunkel> <breite> <höhe> <samples>
import bpy, sys, math, json
from mathutils import Vector
from bpy_extras.object_utils import world_to_camera_view

argv = sys.argv[sys.argv.index("--") + 1:]
OUT, MODE, W, H = argv[0], argv[1], int(argv[2]), int(argv[3])
SAMPLES = int(argv[4]) if len(argv) > 4 else 128
DARK = MODE == "dunkel"

bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene

def mat(name, col, rough=0.55, metal=0.0, coat=0.0):
    m = bpy.data.materials.new(name); m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*col, 1)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    if "Coat Weight" in b.inputs: b.inputs["Coat Weight"].default_value = coat
    return m

if DARK:
    BODY = mat("body", (0.10, 0.105, 0.115), 0.28, coat=0.6)
    SEAT = mat("seat", (0.075, 0.077, 0.082), 0.5)
    TRIM = mat("trim", (0.045, 0.046, 0.05), 0.5)
    FLOOR = mat("floor", (0.02, 0.02, 0.022), 0.8)
else:
    BODY = mat("body", (0.86, 0.865, 0.875), 0.25, coat=0.6)
    SEAT = mat("seat", (0.93, 0.93, 0.935), 0.55)
    TRIM = mat("trim", (0.74, 0.745, 0.755), 0.5)
    FLOOR = mat("floor", (0.20, 0.205, 0.215), 0.85)
GLASS = mat("glass", (0.02, 0.025, 0.03), 0.05)
TIRE = mat("tire", (0.015, 0.015, 0.017), 0.8)
RIM = mat("rim", (0.55, 0.56, 0.58), 0.3, metal=0.9)
SCREEN = mat("screen", (0.01, 0.01, 0.012), 0.15)

def rbox(name, loc, size, bevel=0.04, segs=6, sub=2, rot=(0, 0, 0), material=SEAT):
    bpy.ops.mesh.primitive_cube_add(size=1, location=loc, rotation=[math.radians(a) for a in rot])
    o = bpy.context.object; o.name = name; o.scale = size
    bpy.ops.object.transform_apply(scale=True)
    m = o.modifiers.new("bev", "BEVEL"); m.width = bevel; m.segments = segs; m.limit_method = "NONE"
    if sub: s = o.modifiers.new("sub", "SUBSURF"); s.levels = sub; s.render_levels = sub
    o.data.materials.append(material); bpy.ops.object.shade_smooth()
    return o

def outline(name, pts, z0, z1, bevel, material, holes=()):
    """Geschlossene, geglättete 2D-Kontur (x, y) → extrudierter Körper; holes = innere Konturen (Aussparungen)."""
    cu = bpy.data.curves.new(name, "CURVE"); cu.dimensions = "2D"; cu.fill_mode = "BOTH"
    for poly in (pts,) + tuple(holes):
        sp = cu.splines.new("BEZIER"); sp.bezier_points.add(len(poly) - 1); sp.use_cyclic_u = True
        for bp, (x, y) in zip(sp.bezier_points, poly):
            bp.co = (x, y, 0); bp.handle_left_type = bp.handle_right_type = "AUTO"
    cu.extrude = (z1 - z0) / 2; cu.bevel_depth = bevel; cu.bevel_resolution = 6
    o = bpy.data.objects.new(name, cu); bpy.context.collection.objects.link(o)
    o.location.z = (z0 + z1) / 2; o.data.materials.append(material)
    return o

def mirrorx(pts): return pts + [(-x, y) for (x, y) in reversed(pts)]

# Model-Y-Grundriss (rechte Hälfte, von vorn nach hinten), Länge ≈ 4,75 m, Breite ≈ 1,92 m
half = [(0.0, 2.38), (0.55, 2.33), (0.80, 2.15), (0.93, 1.75), (0.96, 1.20), (0.965, 0.0), (0.96, -1.20), (0.94, -1.80), (0.86, -2.20), (0.55, -2.36), (0.0, -2.39)]
cabin = [(0.0, 1.30), (0.70, 1.26), (0.80, 1.05), (0.82, 0.0), (0.81, -1.20), (0.74, -1.48), (0.0, -1.52)]
body_pts = mirrorx(half)
cabin_pts = mirrorx(cabin)
outline("body", body_pts, 0.20, 0.78, 0.10, BODY, holes=[cabin_pts])   # Karosserie als Wanne mit Ausschnitt
outline("floor", cabin_pts, 0.16, 0.20, 0.0, FLOOR)
# Haube (leicht gewölbt) und Heckklappe über der Wanne
rbox("hood", (0, 1.82, 0.80), (1.62, 1.0, 0.06), bevel=0.25, segs=8, material=BODY)
rbox("tail", (0, -1.98, 0.84), (1.62, 0.86, 0.06), bevel=0.22, segs=8, material=BODY)
# Glas: Windschutzscheibe und Heckscheibe als dunkle Streifen
rbox("windshield", (0, 1.30, 0.86), (1.42, 0.22, 0.02), bevel=0.06, sub=1, material=GLASS)
rbox("rearglass", (0, -1.56, 0.88), (1.36, 0.16, 0.02), bevel=0.05, sub=1, material=GLASS)
# Räder mit Felgen (leicht unter der Karosserie hervorschauend), Außenspiegel
for wx in (-1, 1):
    for wy in (1.47, -1.42):
        rbox("tire", (wx * 0.97, wy, 0.33), (0.24, 0.74, 0.70), bevel=0.10, material=TIRE)
        rbox("rim", (wx * 1.08, wy, 0.33), (0.03, 0.52, 0.52), bevel=0.02, sub=1, material=RIM)
    rbox("mirror", (wx * 1.04, 1.02, 0.95), (0.20, 0.13, 0.09), bevel=0.045, material=BODY)
# Türverkleidungen mit Armlehnen
for wx in (-1, 1):
    rbox("doorpanel", (wx * 0.765, -0.10, 0.62), (0.08, 2.30, 0.22), bevel=0.035, material=TRIM)
    rbox("doorarm", (wx * 0.72, 0.10, 0.70), (0.06, 0.70, 0.05), bevel=0.02, material=SEAT)
# Armaturenbrett (geschwungen), Bildschirm, Lenkrad
outline("dash", mirrorx([(0.0, 1.32), (0.72, 1.24), (0.78, 1.08), (0.60, 1.00), (0.0, 1.02)]), 0.70, 0.92, 0.03, SEAT)
rbox("screen", (0, 1.00, 1.02), (0.40, 0.05, 0.25), bevel=0.015, sub=1, rot=(-70, 0, 0), material=SCREEN)
bpy.ops.mesh.primitive_torus_add(major_radius=0.19, minor_radius=0.025, location=(-0.40, 0.95, 1.00), rotation=(math.radians(64), 0, 0))
bpy.context.object.data.materials.append(TRIM); bpy.ops.object.shade_smooth()
rbox("hub", (-0.40, 0.96, 0.99), (0.13, 0.06, 0.09), bevel=0.03, rot=(-26, 0, 0), material=TRIM)
# Mittelkonsole mit Ablage und Becherhaltern
rbox("console", (0, 0.42, 0.52), (0.26, 1.05, 0.30), bevel=0.06, material=SEAT)
rbox("tray", (0, 0.72, 0.68), (0.18, 0.30, 0.02), bevel=0.01, sub=1, material=TRIM)
for cx in (-0.045, 0.045):
    bpy.ops.mesh.primitive_cylinder_add(radius=0.038, depth=0.02, location=(cx, 0.42, 0.68))
    bpy.context.object.data.materials.append(TRIM)
rbox("armrest", (0, 0.06, 0.70), (0.24, 0.40, 0.05), bevel=0.03, material=SEAT)

def front_seat(x):
    rbox("cushion", (x, 0.40, 0.55), (0.46, 0.50, 0.12), bevel=0.07)
    for s in (-1, 1): rbox("cbolster", (x + s * 0.20, 0.40, 0.60), (0.08, 0.46, 0.08), bevel=0.035)
    rbox("back", (x, 0.07, 0.86), (0.50, 0.15, 0.62), bevel=0.07, rot=(-14, 0, 0))
    for s in (-1, 1): rbox("bbolster", (x + s * 0.22, 0.10, 0.88), (0.08, 0.16, 0.56), bevel=0.035, rot=(-14, 0, s * 8))
    rbox("head", (x, 0.00, 1.27), (0.28, 0.12, 0.20), bevel=0.05, rot=(-10, 0, 0))
front_seat(-0.40); front_seat(0.40)
# Rückbank: drei Sitzflächen, durchgehende Lehne, drei Kopfstützen
rbox("bench_back", (0, -1.10, 0.82), (1.44, 0.17, 0.62), bevel=0.07, rot=(14, 0, 0))
for bx, bw in ((-0.48, 0.45), (0.0, 0.40), (0.48, 0.45)):
    rbox("bench_seat", (bx, -0.76, 0.52), (bw, 0.52, 0.13), bevel=0.06)
    rbox("bench_head", (bx, -1.18, 1.17), (0.25 if bx else 0.22, 0.11, 0.17), bevel=0.045, rot=(14, 0, 0))

# Kamera senkrecht von oben, orthografisch
bpy.ops.object.camera_add(location=(0, 0.0, 8.0))
cam = bpy.context.object; cam.data.type = "ORTHO"; cam.data.ortho_scale = 5.05; sc.camera = cam
# Licht: weiche Sonne schräg von vorn-links + große Fläche von oben
bpy.ops.object.light_add(type="SUN", rotation=(math.radians(24), math.radians(-20), 0))
S = bpy.context.object; S.data.energy = 1.6 if not DARK else 1.4; S.data.angle = math.radians(14)
bpy.ops.object.light_add(type="AREA", location=(0, 0, 4.0)); A = bpy.context.object
A.data.size = 5.0; A.data.energy = 260 if not DARK else 110
if DARK:
    bpy.ops.object.light_add(type="AREA", location=(0, 3.5, 2.5)); R = bpy.context.object
    R.data.size = 4.0; R.data.energy = 110; R.data.color = (0.78, 0.85, 1.0); R.rotation_euler = (math.radians(-45), 0, 0)
w = bpy.data.worlds.new("w"); sc.world = w; w.use_nodes = True
w.node_tree.nodes["Background"].inputs[0].default_value = (1, 1, 1, 1)
w.node_tree.nodes["Background"].inputs[1].default_value = 0.25 if not DARK else 0.05

sc.render.engine = "CYCLES"; sc.cycles.samples = SAMPLES; sc.cycles.use_denoising = True
sc.render.resolution_x, sc.render.resolution_y = W, H
sc.render.film_transparent = True
sc.view_settings.view_transform = "AgX"; sc.view_settings.look = "AgX - Medium High Contrast"
sc.view_settings.exposure = -0.9 if not DARK else 0.0
sc.render.filepath = OUT
bpy.ops.render.render(write_still=True)

pts = {"fl": (-0.40, 0.42, 0.62), "fr": (0.40, 0.42, 0.62), "rl": (-0.48, -0.74, 0.60), "rc": (0.0, -0.74, 0.60), "rr": (0.48, -0.74, 0.60)}
res = {}
for k, p in pts.items():
    v = world_to_camera_view(sc, cam, Vector(p)); res[k] = [round(v.x * W), round((1 - v.y) * H)]
print("COORDS", json.dumps(res))
