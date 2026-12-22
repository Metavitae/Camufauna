"""Camufauna: repaint a stained patch of a PAINTED animal with the paint of the same spot on its other side (z -> -z).
Everything inside the box changes, fading out over 0.015 at its edges, so the scales run on without a seam.
Run ONCE after painted_to_mesh.py: ~/.venvs/cutout/bin/python art/mirror_patch.py <name> x0,x1,y0,y1,z0,z1   (animal units, length = 1)"""
import os, sys, numpy as np
from PIL import Image
from scipy.spatial import cKDTree
A = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals")
name = sys.argv[1]; b = np.array(list(map(float, sys.argv[2].split(",")))).reshape(3, 2); FADE = 0.015
a = np.fromfile(f"{A}/{name}.mesh", "<f4").reshape(-1, 3, 8).astype(float); P = a[:, :, :3]; UV = a[:, :, 6:8]
T = np.asarray(Image.open(f"{A}/{name}.webp").convert("RGB")).astype(float); h, w = T.shape[:2]
box = ((P.max(1) > b[:, 0]) & (P.min(1) < b[:, 1])).all(1)
pos = np.full((h, w, 3), np.nan)                       # texel -> point on the body, for the faces in the box
for t in np.where(box)[0]:
    q = UV[t] * [w - 1, h - 1]; lo = np.floor(q.min(0)).astype(int) - 1; hi = np.ceil(q.max(0)).astype(int) + 1
    X, Y = np.meshgrid(np.arange(max(lo[0], 0), min(hi[0], w - 1) + 1), np.arange(max(lo[1], 0), min(hi[1], h - 1) + 1))
    M = np.array([q[1] - q[0], q[2] - q[0]]).T
    if abs(np.linalg.det(M)) < 1e-9: continue
    s = np.linalg.solve(M, np.stack([X.ravel() - q[0, 0], Y.ravel() - q[0, 1]])); l = np.stack([1 - s[0] - s[1], s[0], s[1]], 1)
    k = (l > -0.35).all(1); pos[Y.ravel()[k], X.ravel()[k]] = l[k] @ P[t]
yy, xx = np.where(~np.isnan(pos[:, :, 0])); p = pos[yy, xx]
k = np.clip(np.minimum(p - b[:, 0], b[:, 1] - p).min(1) / FADE, 0, 1); on = k > 0; yy, xx, p, k = yy[on], xx[on], p[on], k[on]
# the other side's surface as a dense cloud of points, each with its place in the paint
g = [(i / 6, j / 6) for i in range(7) for j in range(7 - i)]; L = np.array([[1 - u - v, u, v] for u, v in g])
o = (P * [1, 1, -1]); far = ((o.max(1) > b[:, 0] - .02) & (o.min(1) < b[:, 1] + .02)).all(1)
cloud = np.einsum("gk,tkc->tgc", L, P[far]).reshape(-1, 3); cuv = np.einsum("gk,tkc->tgc", L, UV[far]).reshape(-1, 2)
d, i = cKDTree(cloud).query(p * [1, 1, -1]); uv = cuv[i]
new = T[(uv[:, 1] * (h - 1)).round().astype(int).clip(0, h - 1), (uv[:, 0] * (w - 1)).round().astype(int).clip(0, w - 1)]
T[yy, xx] = T[yy, xx] * (1 - k[:, None]) + new * k[:, None]
Image.fromarray(T.clip(0, 255).astype(np.uint8)).save(f"{A}/{name}.webp", "WEBP", quality=90)
print(name, len(yy), "texels repainted; distance to the other side's skin: median", d.mean().round(4), "max", d.max().round(4))
