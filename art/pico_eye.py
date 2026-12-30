"""Camufauna: Pico (toucan) came out of Hunyuan3D-2.1 with an eye on one cheek only (founder, Dec 30 2026: "The tucan is missing an eye").
His head is turned, so z -> -z (art/mirror_patch.py) does not fit: this mirrors the good cheek (eye, orange ring, white face) across the
head's OWN middle plane (fitted: mirrored head on itself, median gap 0.005) and puts both eye-shine points on the painted eyes.
Run ONCE after painted_to_mesh.py: ~/.venvs/cutout/bin/python art/pico_eye.py"""
import os, numpy as np
from PIL import Image
from scipy.spatial import cKDTree
A = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals")
n = np.array([0.9714661, 0.01152578, 0.23689825]); d = -0.23571121                 # middle plane: p.n = d; good cheek = below d
C0 = np.array([-0.23, 0.66, -0.05]); up = np.array([0, 1., 0]) - n * n[1]; up /= np.linalg.norm(up); fw = np.cross(n, up); fw *= np.sign(fw[2])
a = np.fromfile(f"{A}/pico.mesh", "<f4").reshape(-1, 3, 8).astype(float); P = a[:, :, :3]; UV = a[:, :, 6:8]
T = np.asarray(Image.open(f"{A}/pico.webp").convert("RGB")).astype(float); h, w = T.shape[:2]
def weight(p):   # 1 on the blind cheek, fading out at the middle line, the beak's base and down the throat
    s = p @ n - d; f = (p - C0) @ fw; u = (p - C0) @ up
    return np.clip(np.minimum(np.minimum(s / .01, (.03 - f) / .012), np.minimum((u + .13) / .03, np.where(u < -.07, (f + .10) / .02, 1))), 0, 1)
pos = np.full((h, w, 3), np.nan)
for t in np.where((weight(P) > 0).any(1))[0]:
    q = UV[t] * [w - 1, h - 1]; lo = np.floor(q.min(0)).astype(int) - 1; hi = np.ceil(q.max(0)).astype(int) + 1
    X, Y = np.meshgrid(np.arange(max(lo[0], 0), min(hi[0], w - 1) + 1), np.arange(max(lo[1], 0), min(hi[1], h - 1) + 1))
    M = np.array([q[1] - q[0], q[2] - q[0]]).T
    if abs(np.linalg.det(M)) < 1e-9: continue
    s = np.linalg.solve(M, np.stack([X.ravel() - q[0, 0], Y.ravel() - q[0, 1]])); l = np.stack([1 - s[0] - s[1], s[0], s[1]], 1)
    k = (l > -0.35).all(1); pos[Y.ravel()[k], X.ravel()[k]] = l[k] @ P[t]
yy, xx = np.where(~np.isnan(pos[:, :, 0])); p = pos[yy, xx]; k = weight(p); on = k > 0; yy, xx, p, k = yy[on], xx[on], p[on], k[on]
g = [(i / 6, j / 6) for i in range(7) for j in range(7 - i)]; L = np.array([[1 - u - v, u, v] for u, v in g])
nf = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0]); nf /= np.linalg.norm(nf, axis=1, keepdims=True) + 1e-12
far = ((P @ n - d < .01) & (P[:, :, 1] > .48)).all(1) & (nf @ n < -.05)      # the good cheek's outward skin
cloud = np.einsum("gk,tkc->tgc", L, P[far]).reshape(-1, 3); cuv = np.einsum("gk,tkc->tgc", L, UV[far]).reshape(-1, 2)
flat = lambda q: np.stack([(q - C0) @ fw, (q - C0) @ up], 1)                     # straight across (seen from the side): nearest points in 3D smeared the eye
dist, i = cKDTree(flat(cloud)).query(flat(p)); uv = cuv[i]
new = T[(uv[:, 1] * (h - 1)).round().astype(int).clip(0, h - 1), (uv[:, 0] * (w - 1)).round().astype(int).clip(0, w - 1)]
T[yy, xx] = T[yy, xx] * (1 - k[:, None]) + new * k[:, None]
Image.fromarray(T.clip(0, 255).astype(np.uint8)).save(f"{A}/pico.webp", "WEBP", quality=90)
# eye-shine: the painted eye's centre on each cheek's skin
aim = C0 - .0188 * fw + .0306 * up; V = P.reshape(-1, 3); e = []
for sg in (-1, 1):
    r = V - aim; off = r - (r @ n)[:, None] * n; c = np.where((np.linalg.norm(off, axis=1) < .008) & ((V @ n - d) * sg > .01))[0]
    e.append(aim + n * np.median((r @ n)[c]))
out = [l for l in open(f"{A}/pico.txt").read().splitlines() if not l.startswith("eyes")]
out += [f"eyes {e[0][0]:.4f} {e[0][1]:.4f} {abs(e[0][2]):.4f}", "eyes2 " + " ".join(f"{x:.4f}" for q in e for x in q)]
open(f"{A}/pico.txt", "w").write("\n".join(out) + "\n")
print(len(yy), "texels repainted; distance to the good cheek: median", np.median(dist).round(4), "max", dist.max().round(4)); print("\n".join(out))
