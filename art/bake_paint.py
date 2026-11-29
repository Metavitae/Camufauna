"""Camufauna: bake ONE coherent paint for a sheet-painted animal (founder Nov 29: "check that the whole picture connects with itself
on its geometry" -- some animals had four eyes). The old way projected the side, front and back drawings straight through the body,
stretched by their boxes, so a feature could land twice (side eye on the cheek + front eyes on the face).
Now, for every view:
  - the drawing is lined up with the body's OWN outline seen from that side (top/bottom, then each row's left/right ends),
  - a spot on the body takes paint from a drawing only if that view can really SEE it (depth test), weighted by how square it faces it.
The result is a painted animal (like Pico): <name>.mesh (x y z nx ny nz u v), <name>.webp (the baked paint), <name>.txt ("painted 1").
Run: ~/.venvs/cutout/bin/python art/bake_paint.py <name> <views dir with <name>_left/_front/_back.png>
"""
import os, sys, numpy as np, cv2
from PIL import Image
from scipy import ndimage
name, vd = sys.argv[1], sys.argv[2]
A = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals")
cfg = {l.split()[0]: l.split()[1:] for l in open(f"{A}/{name}.txt")}
assert "painted" not in cfg, "already painted"
a = np.fromfile(f"{A}/{name}.mesh", "<f4").reshape(-1, 3, 6)
P = a[:, :, :3].astype(np.float64); N = a[:, :, 3:6].astype(np.float64)
T = len(P)

def drawing(v):
    im = np.asarray(Image.open(f"{vd}/{name}_{v}.png").convert("RGB")).astype(np.float32)
    m = (im.min(2) < 235)
    m = ndimage.binary_fill_holes(ndimage.binary_closing(m, iterations=2))
    lab, n = ndimage.label(m)
    if n > 1: m = lab == (np.argmax(ndimage.sum(m, lab, range(1, n + 1))) + 1)
    # never the paper: a pixel outside the drawing takes the nearest drawn pixel (white patches on the chest / crown otherwise)
    inner = ndimage.binary_erosion(m, iterations=2)
    iy, ix = ndimage.distance_transform_edt(~inner, return_distances=False, return_indices=True)
    im = im[iy, ix]
    return im, m

R = 512
def render(u, v, d):
    """orthographic depth map of the body: screen = (u, v up), d = distance from the viewer (smaller = nearer)"""
    lo = np.array([u.min(), v.min()]); span = max(u.max() - lo[0], v.max() - lo[1]) * 1.02
    def px(uu, vv): return (uu - lo[0]) / span * (R - 1), (R - 1) - (vv - lo[1]) / span * (R - 1)
    dep = np.full((R, R), np.inf, np.float32)
    x, y = px(u, v); dc = d.mean(1)
    for i in np.argsort(-dc):
        cv2.fillConvexPoly(dep, np.round(np.stack([x[i], y[i]], 1) * 4).astype(np.int32), float(dc[i]), shift=2)
    return dep, px

def aligner(dep, im, msk):
    """mesh-screen pixel (x, y) -> drawing pixel, lining up top/bottom, then each row's ends"""
    mm = np.isfinite(dep)
    ry = np.where(mm.any(1))[0]; dy = np.where(msk.any(1))[0]
    def row_ends(m, rows):
        L = np.array([np.where(m[r])[0].min() if m[r].any() else np.nan for r in rows]); Rr = np.array([np.where(m[r])[0].max() if m[r].any() else np.nan for r in rows])
        return L, Rr
    rows = np.arange(R); mL, mR = row_ends(mm, rows)
    drows = np.arange(msk.shape[0]); dL, dR = row_ends(msk, drows)
    def fill(x):
        ok = ~np.isnan(x); return np.interp(np.arange(len(x)), np.where(ok)[0], x[ok]) if ok.any() else x
    mL, mR, dL, dR = [ndimage.median_filter(fill(z), 9) for z in (mL, mR, dL, dR)]
    def f(x, y):
        t = (y - ry[0]) / max(1, ry[-1] - ry[0]); Y = dy[0] + t * (dy[-1] - dy[0])
        yi = np.clip(np.round(y).astype(int), 0, R - 1); Yi = np.clip(np.round(Y).astype(int), 0, msk.shape[0] - 1)
        s = (x - mL[yi]) / np.maximum(1, mR[yi] - mL[yi]); X = dL[Yi] + s * (dR[Yi] - dL[Yi])
        return np.clip(X, 0, im.shape[1] - 1), np.clip(Y, 0, im.shape[0] - 1)
    return f

# the views: (drawing, screen u, screen v, depth toward the viewer, direction to the viewer)
x, y, z = P[..., 0], P[..., 1], P[..., 2]
views = []
side = drawing("left"); front = drawing("front"); back = drawing("back")
def best_mirror(u, v, d, dr):
    out = []
    for sgn in (1, -1):
        dep, px = render(sgn * u, v, d); mm = np.isfinite(dep)
        dm = cv2.resize(dr[1].astype(np.uint8), (R, R), interpolation=cv2.INTER_NEAREST) > 0
        ys, xs = np.where(mm); ys2, xs2 = np.where(dm)
        a1 = mm[ys.min():ys.max() + 1, xs.min():xs.max() + 1].astype(np.uint8); a2 = dm[ys2.min():ys2.max() + 1, xs2.min():xs2.max() + 1].astype(np.uint8)
        a2 = cv2.resize(a2, (a1.shape[1], a1.shape[0]), interpolation=cv2.INTER_NEAREST)
        out.append(((a1 & a2).sum() / max(1, (a1 | a2).sum()), sgn, dep, px))
    return max(out, key=lambda o: o[0])
for nm, (u, v, d, toward, dr) in {
        "side+z": (x, y, -z, np.array([0, 0, 1.0]), side), "side-z": (x, y, z, np.array([0, 0, -1.0]), side),
        "front": (z, y, x, np.array([-1.0, 0, 0]), front), "back": (z, y, -x, np.array([1.0, 0, 0]), back)}.items():
    iou, sgn, dep, px = best_mirror(u, v, d, dr) if not nm.startswith("side") else (None, 1, *render(u, v, d))
    if nm.startswith("side"):  # side drawing faces left = head at -x: keep x as is
        iou = None
    views.append(dict(nm=nm, sgn=sgn, dep=dep, px=px, toward=toward, dr=dr, al=aligner(dep, *dr)))
    print(nm, "mirror" if sgn < 0 else "as is", "" if iou is None else "outline match %.2f" % iou)

# atlas: one small cell per triangle, triangles ordered by place on the body so far-away blur mixes neighbours only
TEX = 2048; C = 10; per = TEX // C; assert per * per >= T
c = P.mean(1); q = ((c - c.min(0)) / (np.ptp(c, 0).max() + 1e-9) * 1023).astype(np.int64)
def spread(v):
    v = (v | (v << 16)) & 0x030000FF; v = (v | (v << 8)) & 0x0300F00F; v = (v | (v << 4)) & 0x030C30C3; return (v | (v << 2)) & 0x09249249
order = np.argsort(spread(q[:, 0]) | (spread(q[:, 1]) << 1) | (spread(q[:, 2]) << 2))
slot = np.empty(T, int); slot[order] = np.arange(T)
cx = (slot % per) * C; cy = (slot // per) * C
# the cell pattern: every pixel of the C x C cell, mapped to barycentric weights of the triangle (lower-left half; the rest copies it)
jj, ii = np.mgrid[0:C, 0:C]; s_ = (ii + 0.5) / (C - 1.5); t_ = (jj + 0.5) / (C - 1.5)
over = s_ + t_ > 1; s2 = np.where(over, s_ / (s_ + t_), s_); t2 = np.where(over, t_ / (s_ + t_), t_)
s2 = np.clip(s2, 0, 1); t2 = np.clip(t2, 0, 1)
B = np.stack([1 - s2 - t2, s2, t2], -1).reshape(-1, 3)     # (C*C, 3)
img = np.zeros((TEX, TEX, 3), np.float32)
for k0 in range(0, T, 4000):
    sl = slice(k0, min(T, k0 + 4000))
    pts = np.einsum("pk,tkd->tpd", B, P[sl]); nr = np.einsum("pk,tkd->tpd", B, N[sl])
    nr /= np.linalg.norm(nr, axis=-1, keepdims=True) + 1e-9
    acc = np.zeros(pts.shape[:2] + (3,)); wsum = np.zeros(pts.shape[:2]); best = np.zeros(pts.shape[:2] + (3,)); bw = np.full(pts.shape[:2], -1.0)
    for vw in views:
        nm = vw["nm"]; X, Y, Z = pts[..., 0], pts[..., 1], pts[..., 2]
        if nm == "side+z": u, v, d = X, Y, -Z
        elif nm == "side-z": u, v, d = X, Y, Z
        elif nm == "front": u, v, d = Z, Y, X
        else: u, v, d = Z, Y, -X
        px, py = vw["px"](vw["sgn"] * u, v)
        xi = np.clip(np.round(px).astype(int), 0, R - 1); yi = np.clip(np.round(py).astype(int), 0, R - 1)
        seen = d <= vw["dep"][yi, xi] + 0.012
        face = np.clip(nr @ vw["toward"], 0, 1)
        w = np.where(seen, face, 0) ** 4
        DX, DY = vw["al"](px, py); im = vw["dr"][0]
        col = im[np.round(DY).astype(int), np.round(DX).astype(int)]
        acc += col * w[..., None]; wsum += w
        better = face > bw; best[better] = col[better]; bw[better] = face[better]
    out = np.where(wsum[..., None] > 1e-4, acc / np.maximum(wsum, 1e-9)[..., None], best)
    for t in range(sl.start, sl.stop):
        img[cy[t]:cy[t] + C, cx[t]:cx[t] + C] = out[t - sl.start].reshape(C, C, 3)
uv0 = np.stack([cx + 0.5, cy + 0.5], 1); uvs = np.stack([uv0, uv0 + [C - 1.5, 0], uv0 + [0, C - 1.5]], 1) / TEX   # (T,3,2): bary 0,1,2 corners
uvs = uvs[:, :, [0, 1]]
# barycentric (1-s-t, s, t): s runs along x (ii), t along y (jj)
data = np.concatenate([P, N, uvs], 2).astype("<f4")
data.tofile(f"{A}/{name}.mesh")
Image.fromarray(np.clip(img, 0, 255).astype(np.uint8)).save(f"{A}/{name}.webp", quality=90)
h, w = cfg["height"][0], cfg["width"][0]
keep = [l for l in open(f"{A}/{name}.txt") if l.split()[0] in ("eyes", "eyes2")]
open(f"{A}/{name}.txt", "w").write(f"painted 1\nheight {h}\nwidth {w}\n" + "".join(keep))
print(name, "baked:", T, "triangles,", os.path.getsize(f"{A}/{name}.webp") // 1024, "KB paint")
