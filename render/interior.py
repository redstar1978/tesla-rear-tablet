# Blender-Szene: Model-Y-Innenraum aus Sicht der Rückbank, Gipsmodell-Look (Tesla-Rücksitzdisplay-Stil).
# Aufruf: blender -b -P interior.py -- <ausgabe.png> <hell|dunkel> <breite> <höhe>
import bpy, bmesh, sys, math, json
from mathutils import Vector
from bpy_extras.object_utils import world_to_camera_view

argv = sys.argv[sys.argv.index("--") + 1:]
OUT, MODE = argv[0], argv[1]
VIEW = argv[5] if len(argv) > 5 else "rear"      # rear = Sicht von der Rückbank, top = Vogelperspektive
W, H = int(argv[2]), int(argv[3])
DARK = MODE == "dunkel"

bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene

def mat(name, col, rough=0.55, emit=0.0, spec=0.3):
    m = bpy.data.materials.new(name); m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*col, 1)
    b.inputs["Roughness"].default_value = rough
    if "Specular IOR Level" in b.inputs: b.inputs["Specular IOR Level"].default_value = spec
    if emit:
        b.inputs["Emission Color"].default_value = (*col, 1); b.inputs["Emission Strength"].default_value = emit
    return m

TIRE = mat("tire", (0.02, 0.02, 0.022), 0.7)
if DARK:
    CLAY = mat("clay", (0.055, 0.057, 0.062), 0.5)
    CLAY2 = mat("clay2", (0.035, 0.036, 0.04), 0.45)
    SCREEN = mat("screen", (0.004, 0.004, 0.005), 0.15, spec=0.6)
    GLASS = mat("glass", (0.05, 0.055, 0.065), 0.2, emit=0.6)
else:
    CLAY = mat("clay", (0.86, 0.865, 0.87), 0.6)
    CLAY2 = mat("clay2", (0.70, 0.705, 0.715), 0.55)
    SCREEN = mat("screen", (0.70, 0.71, 0.72), 0.3)
    GLASS = mat("glass", (0.96, 0.97, 0.98), 0.2, emit=1.15)

def rbox(name, loc, size, bevel=0.04, segs=6, sub=2, rot=(0, 0, 0), material=CLAY):
    bpy.ops.mesh.primitive_cube_add(size=1, location=loc, rotation=[math.radians(a) for a in rot])
    o = bpy.context.object; o.name = name; o.scale = size
    bpy.ops.object.transform_apply(scale=True)
    m = o.modifiers.new("bev", "BEVEL"); m.width = bevel; m.segments = segs; m.limit_method = "NONE"
    if sub: s = o.modifiers.new("sub", "SUBSURF"); s.levels = sub; s.render_levels = sub
    o.data.materials.append(material)
    bpy.ops.object.shade_smooth()
    return o

def seat(x):
    # Lehne (leicht nach hinten geneigt), Seitenwangen, Kopfstütze, Rückentasche, Sitzfläche
    rbox("back", (x, 0.0, 0.88), (0.50, 0.13, 0.66), bevel=0.06, rot=(-12, 0, 0))
    for side in (-1, 1):
        rbox("bolster", (x + side * 0.215, 0.02, 0.86), (0.09, 0.17, 0.58), bevel=0.04, rot=(-12, 0, side * 6))
    rbox("head", (x, 0.08, 1.33), (0.27, 0.11, 0.20), bevel=0.05, rot=(-8, 0, 0))
    for side in (-1, 1):
        bpy.ops.mesh.primitive_cylinder_add(radius=0.009, depth=0.12, location=(x + side * 0.08, 0.065, 1.20))
        bpy.context.object.data.materials.append(CLAY2)
    rbox("pocket", (x, -0.085, 0.72), (0.36, 0.03, 0.26), bevel=0.02, sub=1, rot=(-12, 0, 0), material=CLAY2)
    rbox("cushion", (x, 0.30, 0.50), (0.52, 0.50, 0.14), bevel=0.06)
    rbox("base", (x, 0.25, 0.32), (0.40, 0.45, 0.22), bevel=0.04, material=CLAY2)

seat(-0.40); seat(0.40)
if VIEW == "top":
    rbox("bench_back", (0, -1.08, 0.78), (1.42, 0.16, 0.62), bevel=0.07, rot=(14, 0, 0))
    for bx in (-0.47, 0.0, 0.47):
        rbox("bench_seat", (bx, -0.78, 0.50), (0.44 if bx else 0.40, 0.50, 0.14), bevel=0.06)
        rbox("bench_head", (bx, -1.17, 1.13), (0.24, 0.10, 0.17), bevel=0.045, rot=(14, 0, 0))
    rbox("trunk", (0, -1.75, 0.45), (1.5, 0.9, 0.06), bevel=0.02, sub=0, material=CLAY2)
    # Karosserie von oben: Unterbau, Motorhaube, Heckklappe, Räder, Spiegel
    rbox("body", (0, -0.05, 0.30), (2.02, 4.75, 0.40), bevel=0.45, segs=8)
    rbox("hood", (0, 1.95, 0.78), (1.82, 1.05, 0.12), bevel=0.30, segs=8)
    rbox("tail", (0, -2.05, 0.82), (1.78, 0.60, 0.12), bevel=0.25, segs=8)
    for wx in (-1.0, 1.0):
        for wy in (1.42, -1.42):
            rbox("wheel", (wx, wy, 0.32), (0.16, 0.70, 0.62), bevel=0.08, material=TIRE)
        rbox("mirror", (wx * 1.06, 1.05, 1.0), (0.22, 0.12, 0.10), bevel=0.04)
# Mittelkonsole mit Armlehne und Lüftungsblende hinten
rbox("console", (0, 0.30, 0.42), (0.24, 1.05, 0.40), bevel=0.05)
rbox("armrest", (0, 0.05, 0.66), (0.23, 0.42, 0.07), bevel=0.035)
rbox("ventpanel", (0, -0.225, 0.40), (0.20, 0.02, 0.16), bevel=0.02, sub=1, material=CLAY2)
for i in range(4):
    rbox("slat", (0, -0.238, 0.36 + i * 0.03), (0.17, 0.008, 0.006), bevel=0.002, sub=0, material=CLAY)
# Armaturenbrett, Bildschirm, Lenkrad
rbox("dash", (0, 1.25, 0.86), (1.62, 0.42, 0.22), bevel=0.08)
rbox("dashtop", (0, 1.38, 0.98), (1.56, 0.30, 0.06), bevel=0.03)
rbox("screen", (0, 0.98, 1.10), (0.40, 0.025, 0.25), bevel=0.012, sub=1, rot=(-14, 0, 0), material=SCREEN)
rbox("screenarm", (0, 1.04, 0.97), (0.06, 0.06, 0.10), bevel=0.02)
bpy.ops.mesh.primitive_torus_add(major_radius=0.18, minor_radius=0.022, location=(-0.40, 0.92, 1.03), rotation=(math.radians(68), 0, 0))
bpy.context.object.data.materials.append(CLAY); bpy.ops.object.shade_smooth()
rbox("hub", (-0.40, 0.95, 1.02), (0.12, 0.05, 0.09), bevel=0.03, rot=(-22, 0, 0))
rbox("column", (-0.40, 1.08, 0.95), (0.08, 0.25, 0.08), bevel=0.03, rot=(-22, 0, 0))
# Türen, Säulen, Boden, Windschutzscheibe, Dachkante
for side in (-1, 1):
    rbox("door", (side * 0.86, 0.10, 0.66), (0.10, 2.4, 0.78), bevel=0.06, rot=(0, side * -4, 0))
    if VIEW != "top":
        bpy.ops.mesh.primitive_plane_add(size=1, location=(side * 0.80, 0.25, 1.30), rotation=(0, math.radians(90 + side * 14), 0))
        win = bpy.context.object; win.scale = (0.55, 2.2, 1); win.data.materials.append(GLASS)
    rbox("armrest_door", (side * 0.79, 0.25, 0.86), (0.07, 0.9, 0.06), bevel=0.025)
    if VIEW != "top":
        rbox("pillar", (side * 0.80, 1.20, 1.38), (0.08, 0.10, 0.60), bevel=0.03, rot=(32, 0, side * 10))
        rbox("bpillar", (side * 0.88, -0.35, 1.20), (0.08, 0.14, 0.80), bevel=0.03)
rbox("floor", (0, 0.0, 0.17), (1.9, 4.0, 0.04), bevel=0.01, sub=0, material=CLAY2)
if VIEW != "top": rbox("roof", (0, 0.2, 1.80), (1.9, 3.2, 0.05), bevel=0.02, sub=0, material=CLAY)
if VIEW != "top":
    bpy.ops.mesh.primitive_plane_add(size=1, location=(0, 1.62, 1.35), rotation=(math.radians(58), 0, 0))
    g = bpy.context.object; g.scale = (1.9, 1.0, 1); g.data.materials.append(GLASS)
    rbox("header", (0, 1.25, 1.72), (1.8, 0.12, 0.06), bevel=0.03)

# Kamera: Augenhöhe Rückbank Mitte, Blick nach vorn
if VIEW == "top":
    bpy.ops.object.camera_add(location=(0, -0.05, 6.0), rotation=(0, 0, 0))
    cam = bpy.context.object; cam.data.type = "ORTHO"; cam.data.ortho_scale = 5.0
    bpy.ops.object.light_add(type="SUN", rotation=(math.radians(28), math.radians(-18), 0))
    S = bpy.context.object; S.data.energy = 3.2 if not DARK else 0.9; S.data.angle = math.radians(12)
else:
    bpy.ops.object.camera_add(location=(0, -1.40, 1.10))
    cam = bpy.context.object
    d = Vector((0, 1.2, 0.86)) - cam.location
    cam.rotation_euler = d.to_track_quat("-Z", "Y").to_euler()
    cam.data.lens = 21; cam.data.sensor_width = 36
sc.camera = cam

# Licht: weiche Fläche von vorn (durch die Scheibe), Fülllicht von oben/hinten
bpy.ops.object.light_add(type="AREA", location=(0, 2.4, 1.9)); L = bpy.context.object
L.data.size = 3.0; L.data.energy = 220 if not DARK else 90; L.rotation_euler = (math.radians(-60), 0, 0)
bpy.ops.object.light_add(type="AREA", location=(0, -1.2, 2.4)); F = bpy.context.object
F.data.size = 2.0; F.data.energy = 90 if not DARK else 25; F.rotation_euler = (math.radians(20), 0, 0)
if DARK:
    for side in (-1, 1):   # Kantenlicht für Konturen im Dunkeln
        bpy.ops.object.light_add(type="AREA", location=(side * 1.4, 0.6, 1.6)); R = bpy.context.object
        R.data.size = 1.2; R.data.energy = 90; R.data.color = (0.75, 0.82, 1.0)
        R.rotation_euler = (0, math.radians(side * -70), 0)

w = bpy.data.worlds.new("w"); sc.world = w; w.use_nodes = True
w.node_tree.nodes["Background"].inputs[0].default_value = ((0.92, 0.92, 0.93, 1) if not DARK else (0.008, 0.008, 0.01, 1))
w.node_tree.nodes["Background"].inputs[1].default_value = 0.35 if not DARK else 0.2

sc.render.engine = "CYCLES"
sc.cycles.samples = int(argv[4]) if len(argv) > 4 else 96; sc.cycles.use_denoising = True
sc.render.resolution_x, sc.render.resolution_y = W, H
sc.render.film_transparent = VIEW == "top"
if VIEW == "top" and not DARK: sc.view_settings.exposure = -1.1
sc.view_settings.view_transform = "AgX" if not DARK else "Standard"
sc.view_settings.look = "AgX - Medium High Contrast" if not DARK else "None"
sc.render.filepath = OUT
bpy.ops.render.render(write_still=True)

# Bildkoordinaten für die App (Rückseite der Mittelkonsole = Power-Knopf)
pts = {"console": (0, -0.24, 0.55)} if VIEW != "top" else {
    "fl": (-0.40, 0.32, 0.58), "fr": (0.40, 0.32, 0.58), "rl": (-0.47, -0.75, 0.58), "rc": (0.0, -0.75, 0.58), "rr": (0.47, -0.75, 0.58)}
res = {}
for k, p in pts.items():
    v = world_to_camera_view(sc, cam, Vector(p)); res[k] = [round(v.x * W), round((1 - v.y) * H)]
print("COORDS", json.dumps(res))
