"""Camufauna: Sombra's 3D body, made from her own drawing (the Six Suns GP way: our design on a real 3D shape).

Her outline (the cutout's alpha) is "inflated": every point inside gets a thickness from how far it is from the edge,
with a round cross-section, so legs come out thin, the body full, the tail a tube. Front and back halves meet at the edge.
Her drawing is then painted on from the side in the app (animal.frag), like SSGP's side views.

Units: her length = 1. x = -0.5 (picture left, her head) .. 0.5, y = 0 at her feet, up; z = across her body.
Output: app/src/main/assets/sombra.mesh = float32 little-endian, per vertex x y z nx ny nz, triangles.
Run: ~/.venvs/cutout/bin/python art/sombra_mesh.py
"""
import os, struct
import numpy as np, cv2
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "app/src/main/assets/sombra-colour.webp")
OUT = os.path.join(HERE, "..", "app/src/main/assets/sombra.mesh")
GRID_W = 150            # cells across her length (about 30k triangles: smooth enough, light for both phones)
DEPTH = 0.62            # body thinner across than tall (a jaguar is narrow seen from the front)

a = np.array(Image.open(SRC))[:, :, 3].astype(np.float32) / 255.0
H, W = a.shape
mask = (a > 0.35).astype(np.uint8)
# keep the biggest piece only (whiskers and specks would become thin walls)
n, lab, stats, _ = cv2.connectedComponentsWithStats(mask, 8)
mask = (lab == 1 + int(np.argmax(stats[1:, cv2.CC_STAT_AREA]))).astype(np.uint8)
mask = cv2.morphologyEx(mask, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))

d = cv2.distanceTransform(mask, cv2.DIST_L2, 5)                      # pixels to the edge
m = cv2.dilate(d, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (61, 61)))  # local "radius" of the limb here
m = cv2.GaussianBlur(m, (0, 0), 6)
dd = np.minimum(d, m)
z = np.sqrt(np.maximum(dd * (2 * m - dd), 0))                        # round cross-section of radius m
z = cv2.GaussianBlur(z, (0, 0), 2.5) * DEPTH / W                     # in units of her length

rows = np.where(mask.max(1) > 0)[0]; feet = rows.max()
GH = int(round(GRID_W * H / W))
xs = np.linspace(0, W - 1, GRID_W + 1); ys = np.linspace(0, H - 1, GH + 1)
gx, gy = np.meshgrid(xs, ys)
zi = cv2.remap(z.astype(np.float32), gx.astype(np.float32), gy.astype(np.float32), cv2.INTER_LINEAR)
ins = cv2.remap(mask.astype(np.float32), gx.astype(np.float32), gy.astype(np.float32), cv2.INTER_LINEAR) > 0.5
X = gx / W - 0.5
Y = (feet - gy) / W
# slopes for smooth normals
dzdx = np.gradient(zi, axis=1) / (xs[1] - xs[0]) * W
dzdy = -np.gradient(zi, axis=0) / (ys[1] - ys[0]) * W

def v(i, j, side):
    zz = zi[i, j] * side
    nx, ny, nz = -dzdx[i, j] * side, -dzdy[i, j] * side, side
    if zi[i, j] < 1e-4:        # on the edge: the normal points straight out of the outline
        nz = 0.0
    l = (nx * nx + ny * ny + nz * nz) ** 0.5 or 1.0
    return (X[i, j], Y[i, j], zz, nx / l, ny / l, nz / l)

out = []
for i in range(GH):
    for j in range(GRID_W):
        c = [(i, j), (i, j + 1), (i + 1, j + 1), (i + 1, j)]
        if sum(ins[p] for p in c) < 3:
            continue
        for side in (1, -1):
            q = [v(p[0], p[1], side) for p in c]
            # picture y goes down, our y goes up: the front (z+) winds counter-clockwise seen from +z
            tris = [(0, 2, 1), (0, 3, 2)] if side == 1 else [(0, 1, 2), (0, 2, 3)]
            for t in tris:
                for k in t:
                    out.append(q[k])
with open(OUT, "wb") as f:
    for p in out:
        f.write(struct.pack("<6f", *p))
xs_, ys_, zs_ = [p[0] for p in out], [p[1] for p in out], [p[2] for p in out]
print(f"{len(out)//3} triangles · x {min(xs_):.3f}..{max(xs_):.3f} · y {min(ys_):.3f}..{max(ys_):.3f} · z ±{max(zs_):.3f} · {os.path.getsize(OUT)//1024} KB")
