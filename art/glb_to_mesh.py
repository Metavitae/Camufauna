"""Camufauna: an image-to-3D model (Hunyuan3D-2mv, from the animal's three-view sheet) -> the app's animal files.

- Turns the model so it stands on y = 0, length along x with the head at -x (picture-left in the sheet's side view),
  checking which end is the head by matching its outline against the sheet's side view.
- Slims it to about 90,000 small triangles (rounded, light enough for the phones), smooth normals.
- Writes app/src/main/assets/animals/<name>.mesh (float32 LE x y z nx ny nz, triangles), <name>.webp (sheet, edges bled)
  and <name>.txt (view boxes + extents the app paints with: flanks from the side view, face from the front, rump from the back).
Run: ~/.venvs/cutout/bin/python art/glb_to_mesh.py <model.glb> <sheet.jpg> <name> [faces, default 90000]
"""
import os, sys
import numpy as np, cv2, trimesh, fast_simplification
from PIL import Image
from scipy import ndimage

glb, sheet, name = sys.argv[1], sys.argv[2], sys.argv[3]
FACES = int(sys.argv[4]) if len(sys.argv) > 4 else 90000
OUTD = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals"); os.makedirs(OUTD, exist_ok=True)

# ---- the sheet's three views (same cut as sheet_mesh.py)
img = np.array(Image.open(sheet).convert("RGB")); H, W = img.shape[:2]
bg = np.median(np.concatenate([img[:8].reshape(-1, 3), img[-8:].reshape(-1, 3), img[:, :8].reshape(-1, 3), img[:, -8:].reshape(-1, 3)]), 0)
mask = (np.abs(img.astype(int) - bg).max(2) > 30).astype(np.uint8)
mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))
mask = cv2.morphologyEx(mask, cv2.MORPH_CLOSE, np.ones((7, 7), np.uint8))
n, lab, st, cen = cv2.connectedComponentsWithStats(mask, 8)
big = sorted(sorted(range(1, n), key=lambda i: -st[i, cv2.CC_STAT_AREA])[:3], key=lambda i: cen[i][0])
views = [dict(m=ndimage.binary_fill_holes(lab == i)[st[i, 1]:st[i, 1] + st[i, 3], st[i, 0]:st[i, 0] + st[i, 2]],
              x=st[i, 0], y=st[i, 1], w=st[i, 2], h=st[i, 3]) for i in big]
side, front, back = views

# ---- the model: find its long horizontal axis, put it along x
m = trimesh.load(glb, force="mesh")
v = m.vertices.copy(); f = m.faces.copy()
ext = v.max(0) - v.min(0)
up = 1                                                     # Hunyuan models stand on y
long_ax = 0 if ext[0] > ext[2] else 2
def place(v, sign):
    x = v[:, long_ax] * sign; z = v[:, 2 - long_ax] * (-sign if long_ax == 2 else sign)   # a turn, never a mirror (a mirror turns the body inside out)
    P = np.stack([x, v[:, up], z], 1)
    P -= [(P[:, 0].max() + P[:, 0].min()) / 2, P[:, 1].min(), (P[:, 2].max() + P[:, 2].min()) / 2]
    return P / (P[:, 0].max() - P[:, 0].min())
def iou(P):   # its side outline vs the sheet's side view
    sm = cv2.resize(side["m"].astype(np.uint8), (200, int(200 * side["h"] / side["w"])), interpolation=cv2.INTER_NEAREST)
    g = np.zeros_like(sm); hh = P[:, 1].max()
    xi = np.clip(((P[:, 0] + 0.5) * 199).astype(int), 0, 199); yi = np.clip(((1 - P[:, 1] / hh) * (g.shape[0] - 1)).astype(int), 0, g.shape[0] - 1)
    g[yi, xi] = 1; g = cv2.morphologyEx(g, cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
    return (g & sm).sum() / max(1, (g | sm).sum())
cands = {s: place(v, s) for s in (1, -1)}
scores = {s: iou(P) for s, P in cands.items()}
sign = max(scores, key=scores.get)
P = cands[sign]
print(f"{name}: head end chosen by side-view match {scores} -> {sign}")
# ---- slim it, smooth normals, outward winding
w0 = trimesh.Trimesh(P, f, process=True); w0.merge_vertices()   # join shared corners first
w0.update_faces(w0.unique_faces()); w0.update_faces(w0.nondegenerate_faces()); w0.remove_unreferenced_vertices()  # Hunyuan stores each face twice
P, f = w0.vertices, w0.faces
# the sheet's faint ground shadow becomes a thin plate under the feet: cut everything lower than 1.5% of the length
low = (P[f][:, :, 1] < 0.015).all(1)
f = f[~low]; P = P - [0, P[np.unique(f)][:, 1].min(), 0]
print(f"{name}: ground plate cut ({low.sum()} faces)")
if len(f) > FACES:
    P, f = fast_simplification.simplify(P.astype(np.float32), f.astype(np.int32), target_reduction=1 - FACES / len(f))
mm = trimesh.Trimesh(P, f, process=True)
mm.fix_normals()
# founder test 0.5.0 ("still black and patchy"): the bodies came out inside out (only ~13% of triangles faced outward),
# so the phone drew their insides and the ink outline covered them. Check outward-ness against the body's centre; flip if needed.
_c = mm.vertices.mean(0); _out = np.mean(np.sum(mm.face_normals * (mm.triangles_center - _c), 1) > 0)
if _out < 0.5: mm.invert()
print(f"{name}: triangles facing outward {max(_out, 1 - _out) * 100:.0f}%")
P, f = mm.vertices, mm.faces
# smooth surface directions (normals) from a softened copy: the shading and outline then follow the body's real shape,
# not every tiny bump of the 90,000 triangles (founder test 0.4.0: "patchy, not defined enough")
soft = mm.copy(); trimesh.smoothing.filter_taubin(soft, lamb=0.5, nu=-0.53, iterations=25)
N = soft.vertex_normals
data = np.concatenate([P[f].reshape(-1, 3), N[f].reshape(-1, 3)], 1).astype("<f4")
data.tofile(os.path.join(OUTD, name + ".mesh"))

# ---- paint + numbers
# Every pixel around the animals takes the colour of the nearest animal pixel, and the picture has NO see-through part:
# phones load see-through pixels as black, and the 3D body never matches the drawing's outline exactly, so wherever it
# poked past the outline it went black (founder test 0.5.0: "they look almost black now").
inside = mask > 0
_, (iy, ix) = ndimage.distance_transform_edt(~inside, return_indices=True)
filled = img[iy, ix]
# 2048 x 1024 (power of two sizes: phones can make smooth smaller copies of it); the view boxes are 0..1, so they still fit
Image.fromarray(filled).resize((2048, 1024), Image.LANCZOS).save(os.path.join(OUTD, name + ".webp"), quality=92)
def box(vw): return "%.5f %.5f %.5f %.5f" % (vw["x"] / W, vw["y"] / H, (vw["x"] + vw["w"]) / W, (vw["y"] + vw["h"]) / H)
hgt = P[:, 1].max(); wid = P[:, 2].max() - P[:, 2].min()
open(os.path.join(OUTD, name + ".txt"), "w").write(
    f"length 1\nheight {hgt:.5f}\nwidth {wid:.5f}\nside {box(side)}\nfront {box(front)}\nback {box(back)}\ntriangles {len(f)}\n")
print(f"{name}: {len(f)} triangles · height {hgt:.3f} · width {wid:.3f} · {data.nbytes // 1024} KB")
