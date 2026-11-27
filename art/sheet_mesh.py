"""Camufauna: an animal's 3D body from its three-view sheet (side · front · back, Leonardo), the Six Suns GP way.

1. Cut the three views out of the plain grey sheet (biggest three shapes, left to right = side, front, back).
2. Carve a block of tiny cubes: a cube stays if the side view AND the front view both cover it (four legs come out
   as four legs, not one slab). Smooth it, then wrap it in many small triangles (marching cubes), so it looks rounded.
3. Paint: the app projects the sheet back onto the body: flanks from the side view, chest/face from the front view,
   rump from the back view (blended by which way each bit of skin faces).

Model units: length (side view's width) = 1. x = -0.5 head end .. +0.5, y = 0 at the feet, z = across, centred.
Writes app/src/main/assets/animals/<name>.mesh (float32 LE x y z nx ny nz, triangles), <name>.webp (the sheet, edges bled),
and <name>.txt (the numbers the app needs to paint it).
Run: ~/.venvs/cutout/bin/python art/sheet_mesh.py <sheet.jpg> <name> [cells along the length, default 150]
"""
import os, sys, struct
import numpy as np, cv2
from PIL import Image
from scipy import ndimage
from skimage import measure

src, name = sys.argv[1], sys.argv[2]
NX = int(sys.argv[3]) if len(sys.argv) > 3 else 150
HERE = os.path.dirname(os.path.abspath(__file__))
OUTD = os.path.join(HERE, "..", "app/src/main/assets/animals"); os.makedirs(OUTD, exist_ok=True)

img = np.array(Image.open(src).convert("RGB")).astype(np.int16)
H, W = img.shape[:2]
border = np.concatenate([img[:8].reshape(-1, 3), img[-8:].reshape(-1, 3), img[:, :8].reshape(-1, 3), img[:, -8:].reshape(-1, 3)])
bg = np.median(border, 0)
diff = np.abs(img - bg).max(2)
mask = (diff > 30).astype(np.uint8)
mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))     # drops whiskers and the thin ground line
mask = cv2.morphologyEx(mask, cv2.MORPH_CLOSE, np.ones((7, 7), np.uint8))
n, lab, st, cen = cv2.connectedComponentsWithStats(mask, 8)
big = sorted(range(1, n), key=lambda i: -st[i, cv2.CC_STAT_AREA])[:3]
big = sorted(big, key=lambda i: cen[i][0])
views = []
for i in big:
    m = ndimage.binary_fill_holes(lab == i)
    x, y, w, h = st[i, :4]
    views.append(dict(m=m[y:y + h, x:x + w], x=x, y=y, w=w, h=h))
side, front, back = views
print("views (x y w h):", [(v["x"], v["y"], v["w"], v["h"]) for v in views])

# scale: the side view's width = 1; the front view is brought to the side view's height (same animal, same height)
L = side["w"]; hgt = side["h"] / L
fs = side["h"] / front["h"]                 # front pixels -> side pixels
width = front["w"] * fs / L                 # across, in model units
NY = int(np.ceil(NX * hgt)); NZ = int(np.ceil(NX * width))
def sample(m, u, v):   # u, v in 0..1 of the view's box (v = 0 at the top)
    iu = np.clip((u * m.shape[1]).astype(int), 0, m.shape[1] - 1); iv = np.clip((v * m.shape[0]).astype(int), 0, m.shape[0] - 1)
    return m[iv, iu]
xs = (np.arange(NX) + 0.5) / NX; ys = (np.arange(NY) + 0.5) / NY; zs = (np.arange(NZ) + 0.5) / NZ
S = sample(side["m"], xs[:, None], 1 - ys[None, :])            # [x, y]
F = sample(front["m"], zs[:, None], 1 - ys[None, :])           # [z, y]
occ = S[:, :, None] & F.T[None, :, :]                           # [x, y, z]
# Round it: a plain side x front carve has box-like slices (a head as wide as the body). Where a cube is near BOTH
# outlines' edges (a slice's corner), shave it off on a circle, sized by how thick the part is there:
# legs stay legs, the body and head come out round.
ds = ndimage.distance_transform_edt(np.pad(S, 1))[1:-1, 1:-1]          # [x, y] cells to the side outline's edge
df = ndimage.distance_transform_edt(np.pad(F, 1))[1:-1, 1:-1]          # [z, y] cells to the front outline's edge
ms = ndimage.gaussian_filter(ndimage.maximum_filter(ds, size=(9, 9)), 2)   # local thickness (radius) seen from the side
mf = ndimage.gaussian_filter(ndimage.maximum_filter(df, size=(9, 9)), 2)   # ... seen from the front
R = np.minimum(ms[:, :, None], mf.T[None, :, :]) * 0.95
a_ = np.maximum(R - ds[:, :, None], 0); b_ = np.maximum(R - df.T[None, :, :], 0)
occ &= (a_ * a_ + b_ * b_) <= R * R
# back view as a third check (it is the front mirrored: image right = -z)
B = sample(back["m"], 1 - zs[:, None], 1 - ys[None, :]) if abs(back["h"] - front["h"]) < 0.15 * front["h"] else None
if B is not None: occ &= (B.T[None, :, :] | F.T[None, :, :])
vol = ndimage.gaussian_filter(np.pad(occ.astype(np.float32), 3), 1.6)
verts, faces, normals, _ = measure.marching_cubes(vol, 0.5)
verts -= 3
cell = 1.0 / NX
P = np.stack([verts[:, 0] * cell - 0.5, verts[:, 1] * cell, verts[:, 2] * cell - width / 2], 1)
P[:, 1] -= P[:, 1].min()
N = normals / (np.linalg.norm(normals, axis=1, keepdims=True) + 1e-9)
# outward normals and counter-clockwise faces seen from outside
c = P.mean(0)
if np.mean(np.sum(N * (P - c), 1)) < 0: N = -N
a, b, d = P[faces[:, 0]], P[faces[:, 1]], P[faces[:, 2]]
fn = np.cross(b - a, d - a)
if np.mean(np.sum(fn * (N[faces[:, 0]] + N[faces[:, 1]] + N[faces[:, 2]]), 1)) < 0: faces = faces[:, ::-1]
data = np.concatenate([P[faces].reshape(-1, 3), N[faces].reshape(-1, 3)], 1).astype("<f4")
data.tofile(os.path.join(OUTD, name + ".mesh"))

# the sheet as the paint: grey around the animals replaced by their own edge colours (no grey fringe)
rgb = np.array(Image.open(src).convert("RGB"))
keep = (mask > 0).astype(np.uint8)
filled = cv2.inpaint(rgb, (1 - keep) * 255, 5, cv2.INPAINT_TELEA) if False else rgb.copy()
for _ in range(12):
    blur = cv2.blur(filled, (5, 5)); kb = cv2.blur(keep.astype(np.float32), (5, 5))
    grow = (keep == 0) & (kb > 0)
    filled[grow] = (cv2.blur(filled * keep[:, :, None], (5, 5))[grow] / kb[grow][:, None]).astype(np.uint8)
    keep = np.maximum(keep, grow.astype(np.uint8))
Image.fromarray(np.dstack([filled, (mask > 0).astype(np.uint8) * 255])).save(os.path.join(OUTD, name + ".webp"), quality=90)

# numbers for the app: each view's box in the sheet (0..1) and the model extents it covers
def box(v): return "%.5f %.5f %.5f %.5f" % (v["x"] / W, v["y"] / H, (v["x"] + v["w"]) / W, (v["y"] + v["h"]) / H)
meta = [f"length 1", f"height {hgt:.5f}", f"width {width:.5f}", f"side {box(side)}", f"front {box(front)}", f"back {box(back)}",
        f"triangles {len(faces)}"]
open(os.path.join(OUTD, name + ".txt"), "w").write("\n".join(meta) + "\n")
print(f"{name}: {len(faces)} triangles · height {hgt:.3f} · width {width:.3f} · {data.nbytes // 1024} KB")
