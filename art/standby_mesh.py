"""Camufauna: a STANDBY wireframe (3D body, no paint yet) from an image-to-3D model and one side-view reference picture.

Same placing as glb_to_mesh.py: stands on y = 0, length along x, head at -x (picked by matching the reference's
outline), sheet-shadow plate cut, doubled faces removed, slimmed to about 90,000 small triangles.
When the animal's three-view sheet exists, it gets painted with glb_to_mesh.py instead.
Writes <out>/<name>.glb (the tidy wireframe) and <out>/<name>_preview.png (grey, three angles).
Run: ~/.venvs/cutout/bin/python art/standby_mesh.py <model.glb> <reference.png> <name> <out dir>
"""
import os, sys, math
import numpy as np, cv2, trimesh, fast_simplification
from PIL import Image

glb, ref, name, out = sys.argv[1:5]
FACES = 90000

img = np.array(Image.open(ref).convert("RGB"))
bg = np.median(np.concatenate([img[:6].reshape(-1, 3), img[-6:].reshape(-1, 3), img[:, :6].reshape(-1, 3), img[:, -6:].reshape(-1, 3)]), 0)
mask = (np.abs(img.astype(int) - bg).max(2) > 30).astype(np.uint8)
mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))
n, lab, st, _ = cv2.connectedComponentsWithStats(mask, 8)
i = 1 + int(np.argmax(st[1:, cv2.CC_STAT_AREA])); x, y, w, h = st[i, :4]
side = (lab[y:y + h, x:x + w] == i)

m = trimesh.load(glb, force="mesh"); m.merge_vertices()
m.update_faces(m.unique_faces()); m.update_faces(m.nondegenerate_faces()); m.remove_unreferenced_vertices()
v, f = m.vertices.copy(), m.faces.copy()
ext = v.max(0) - v.min(0); long_ax = 0 if ext[0] > ext[2] else 2
def place(sign):
    P = np.stack([v[:, long_ax] * sign, v[:, 1], v[:, 2 - long_ax] * (-sign if long_ax == 2 else sign)], 1)   # a turn, never a mirror
    P -= [(P[:, 0].max() + P[:, 0].min()) / 2, P[:, 1].min(), (P[:, 2].max() + P[:, 2].min()) / 2]
    return P / (P[:, 0].max() - P[:, 0].min())
def iou(P):
    sm = cv2.resize(side.astype(np.uint8), (200, max(2, int(200 * h / w))), interpolation=cv2.INTER_NEAREST)
    g = np.zeros_like(sm); hh = P[:, 1].max()
    xi = np.clip(((P[:, 0] + 0.5) * 199).astype(int), 0, 199); yi = np.clip(((1 - P[:, 1] / hh) * (g.shape[0] - 1)).astype(int), 0, g.shape[0] - 1)
    g[yi, xi] = 1; g = cv2.morphologyEx(g, cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
    return (g & sm).sum() / max(1, (g | sm).sum())
sc = {s: iou(place(s)) for s in (1, -1)}; sign = max(sc, key=sc.get); P = place(sign)
low = (P[f][:, :, 1] < 0.015).all(1); f = f[~low]
if len(f) > FACES:
    P, f = fast_simplification.simplify(P.astype(np.float32), f.astype(np.int32), target_reduction=1 - FACES / len(f))
mm = trimesh.Trimesh(P, f, process=True); mm.remove_unreferenced_vertices(); mm.fix_normals()
# founder test 0.5.0 ("still black and patchy"): the bodies came out inside out (only ~13% of triangles faced outward),
# so the phone drew their insides and the ink outline covered them. Check outward-ness against the body's centre; flip if needed.
_c = mm.vertices.mean(0); _out = np.mean(np.sum(mm.face_normals * (mm.triangles_center - _c), 1) > 0)
if _out < 0.5: mm.invert()
print(f"{name}: triangles facing outward {max(_out, 1 - _out) * 100:.0f}%")
mm.vertices -= [0, mm.vertices[:, 1].min(), 0]
os.makedirs(out, exist_ok=True); mm.export(os.path.join(out, name + ".glb"))

# grey preview from three angles (real triangle fill, light from above)
P, F, N = mm.vertices, mm.faces, mm.vertex_normals; H = P[:, 1].max()
def render(yaw, pitch, S=500):
    cy, sy, cp, sp = math.cos(yaw), math.sin(yaw), math.cos(pitch), math.sin(pitch)
    def rot(A, c=True):
        xx = A[:, 0] * cy + A[:, 2] * sy; zz = -A[:, 0] * sy + A[:, 2] * cy; yy = A[:, 1] - (0.4 * H if c else 0)
        return np.stack([xx, yy * cp - zz * sp, yy * sp + zz * cp], 1)
    R, RN = rot(P), rot(N, False); k = S * 0.75 / max(1, H)
    L = np.array([0.3, 0.8, 0.5]); L /= np.linalg.norm(L)
    sh = 0.25 + 0.7 * np.clip(RN @ L, 0, 1); sh[np.abs(RN[:, 2]) < 0.15] = 0.08
    X = (R[:, 0] * k + S / 2)[F]; Y = (S / 2 - R[:, 1] * k)[F]; Z = R[:, 2][F]; C = sh[F]
    img = np.full((S, S), 0.93)
    x0 = np.floor(X.min(1)).astype(int); y0 = np.floor(Y.min(1)).astype(int)
    den = (Y[:, 1] - Y[:, 2]) * (X[:, 0] - X[:, 2]) + (X[:, 2] - X[:, 1]) * (Y[:, 0] - Y[:, 2]); ok = np.abs(den) > 1e-9; den[~ok] = 1
    PX, PY, PZ, PC = [], [], [], []
    for dx in range(5):
        for dy in range(5):
            px, py = x0 + dx, y0 + dy; cx, cy2 = px + 0.5, py + 0.5
            a = ((Y[:, 1] - Y[:, 2]) * (cx - X[:, 2]) + (X[:, 2] - X[:, 1]) * (cy2 - Y[:, 2])) / den
            b = ((Y[:, 2] - Y[:, 0]) * (cx - X[:, 2]) + (X[:, 0] - X[:, 2]) * (cy2 - Y[:, 2])) / den; c = 1 - a - b
            mk = ok & (a >= -1e-3) & (b >= -1e-3) & (c >= -1e-3) & (px >= 0) & (px < S) & (py >= 0) & (py < S)
            PX.append(px[mk]); PY.append(py[mk]); PZ.append((a * Z[:, 0] + b * Z[:, 1] + c * Z[:, 2])[mk]); PC.append((a * C[:, 0] + b * C[:, 1] + c * C[:, 2])[mk])
    PX, PY, PZ, PC = map(np.concatenate, (PX, PY, PZ, PC)); o = np.argsort(PZ); img[PY[o], PX[o]] = PC[o]
    return img
row = np.concatenate([render(0.75, 0.3), render(1.57, 0.1), render(0.0, 0.05)], 1)
Image.fromarray((row * 255).astype(np.uint8)).save(os.path.join(out, name + "_preview.png"))
print(f"{name}: head end {sc} -> {sign} · {len(mm.faces)} triangles · height {H:.3f} · width {np.ptp(P[:, 2]):.3f}")
