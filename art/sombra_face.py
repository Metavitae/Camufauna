"""Camufauna: Sombra's face after painted_to_mesh.py (sombra_1.glb of Dec 31, turn=-90).
1. Hunyuan made her whiskers as clumps of sticks: they are pressed back onto the muzzle and painted as pale fur.
2. Her eyes came out shut: the amber eyes of the approved drawing are laid on, straight from the front.
Run once, right after painted_to_mesh.py: python art/sombra_face.py <sombra_front_clean.png> [animals dir]"""
import os, sys, numpy as np
from PIL import Image
D = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "../app/src/main/assets/animals")
pic = np.asarray(Image.open(sys.argv[1]).convert("RGB")).astype(float)
a = np.fromfile(f"{D}/sombra.mesh", "<f4").reshape(-1, 8).astype(float); T = np.asarray(Image.open(f"{D}/sombra.webp").convert("RGB")).astype(float).copy(); h, w = T.shape[:2]
CZ, CY = -.026, .452                                                     # middle of the muzzle
P = a[:, :3]; org = P.copy()
zone = (P[:, 0] < -.405) & (P[:, 1] < .478) & (P[:, 1] > .38)
s = np.clip((P[:, 0] + .49) / .075, 0, 1); rz = .056 + .022 * s; ry = .047 - .004 * s
dz, dy = P[:, 2] - CZ, P[:, 1] - CY; r = np.sqrt((dz / rz) ** 2 + (dy / ry) ** 2)
out = zone & (r > 1) & (np.abs(dz) > .035)
k = 1 / r[out]; P[out, 2] = CZ + dz[out] * k; P[out, 1] = CY + dy[out] * k
nn = np.stack([np.full(out.sum(), -.25), dy[out] / ry[out], dz[out] / rz[out]], 1); a[out, 3:6] = nn / np.linalg.norm(nn, axis=1, keepdims=True)
tri = a.reshape(-1, 3, 8); hit = out.reshape(-1, 3).any(1); print("whisker faces pressed flat:", hit.sum())
def texels(t):                                                           # texels of one triangle and their place on the body
    q = t[:, 6:8] * [w, h] - .5; lo = np.floor(q.min(0)).astype(int) - 1; hi = np.ceil(q.max(0)).astype(int) + 2
    X, Y = np.meshgrid(np.arange(max(lo[0], 0), min(hi[0], w)), np.arange(max(lo[1], 0), min(hi[1], h)))
    d = (q[1, 0] - q[0, 0]) * (q[2, 1] - q[0, 1]) - (q[2, 0] - q[0, 0]) * (q[1, 1] - q[0, 1])
    if abs(d) < 1e-9: return None
    u = ((X - q[0, 0]) * (q[2, 1] - q[0, 1]) - (q[2, 0] - q[0, 0]) * (Y - q[0, 1])) / d; v = ((q[1, 0] - q[0, 0]) * (Y - q[0, 1]) - (X - q[0, 0]) * (q[1, 1] - q[0, 1])) / d
    e = .75 / max(np.ptp(q[:, 0]), np.ptp(q[:, 1]), 1); m = (u >= -e) & (v >= -e) & (u + v <= 1 + e)
    u, v = u[m], v[m]; return Y[m], X[m], (1 - u - v)[:, None] * t[0, :3] + u[:, None] * t[1, :3] + v[:, None] * t[2, :3]
mc = tri[:, :, :3].mean(1); side = (mc[:, 0] < -.395) & (mc[:, 1] < .49) & (mc[:, 1] > .39) & (np.abs(mc[:, 2] - CZ) > .03) & (np.abs(mc[:, 2] - CZ) < .1)
for t in tri[side | hit]:                                                # the whole side of the muzzle in one pale fur, soft edges, rows of whisker dots
    g = texels(t)
    if g is None: continue
    y, x, p = g; az = np.abs(p[:, 2] - CZ); low = np.clip((.462 - p[:, 1]) / .05, 0, 1)[:, None]
    b = np.clip((az - .040) / .012, 0, 1) * np.clip((.484 - p[:, 1]) / .012, 0, 1) * np.clip((-.400 - p[:, 0]) / .02, 0, 1)
    col = np.array([222, 203, 184]) * (1 - low) + np.array([170, 152, 144]) * low
    row = np.round((p[:, 1] - .441) / .0095); u = (p[:, 0] + .4) / .0105 + .5 * (row % 2); dot = (np.hypot((u - np.round(u)) * .0105, p[:, 1] - .441 - row * .0095) < .0021) & (row >= 0) & (row <= 2) & (p[:, 0] < -.428)
    col = np.where(dot[:, None], [58, 44, 42], col); b = b[:, None]; T[y, x] = T[y, x] * (1 - b) + col * b
n = np.cross(tri[:, 1, :3] - tri[:, 0, :3], tri[:, 2, :3] - tri[:, 0, :3]); c = tri[:, :, :3].mean(1); n /= np.linalg.norm(n, axis=1, keepdims=True) + 1e-12
for px, ez in ((413, CZ - .055), (530, CZ + .055)):                      # drawing column of the pupil, its place on the head
    near = (np.abs(c[:, 2] - ez) < .045) & (np.abs(c[:, 1] - .551) < .04) & (c[:, 0] < -.42) & (n[:, 0] < -.05)
    for t in tri[near]:
        g = texels(t)
        if g is None: continue
        y, x, p = g; U = (p[:, 2] - ez) * 1150; V = (.551 - p[:, 1]) * 1150; rr = np.sqrt((U / 38) ** 2 + (V / 32) ** 2)
        b = np.clip((1 - rr) / .22, 0, 1)[:, None]; fx, fy = (px + U).clip(0, 1022), (208 + V).clip(0, 1022); i, j = fx.astype(int), fy.astype(int); f, e = (fx - i)[:, None], (fy - j)[:, None]
        col = (pic[j, i] * (1 - f) + pic[j, i + 1] * f) * (1 - e) + (pic[j + 1, i] * (1 - f) + pic[j + 1, i + 1] * f) * e
        T[y, x] = T[y, x] * (1 - b) + col * b
    f = tri[near].reshape(-1, 8); q = f[np.hypot(f[:, 2] - ez, f[:, 1] - .551) < .012]; print("eye at", q[:, :3].mean(0).round(3).tolist())
a.astype("<f4").tofile(f"{D}/sombra.mesh"); Image.fromarray(T.clip(0, 255).astype(np.uint8)).save(f"{D}/sombra.webp", "WEBP", quality=92)
