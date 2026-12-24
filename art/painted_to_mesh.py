"""Camufauna: a PAINTED image-to-3D model (Hunyuan3D-2.1 /generation_all, from one side-view picture) -> the app's animal files.

The animal keeps the model's own paint (route 2, founder Nov 27): the app still adds the ink outline, the soft light,
the blend dial and the eye-shine on top.
- Stands it on y = 0, length along x = 1, head at -x (pass "flip" when the model's head points to +x: a turn, never a mirror).
- Writes app/src/main/assets/animals/<name>.mesh (float32 LE x y z nx ny nz u v, triangles, 32 bytes a vertex),
  <name>.webp (its paint) and <name>.txt ("painted 1", height, width, eyes).
- Eyes (the tell) are an estimate: the head end's upper sides. Check them in the preview.
Run: ~/.venvs/cutout/bin/python art/painted_to_mesh.py <model.glb> <name> [turn=<deg about y, so it faces -x>] [eyes=x,y,z]
(check with ~/Camufauna-tools/preview_app_mesh.py: side view = head LEFT, red dots on the eyes)
"""
import os, sys
import numpy as np, trimesh
from PIL import Image

glb, name = sys.argv[1], sys.argv[2]
opt = dict(a.split("=", 1) for a in sys.argv[3:])
OUTD = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals"); os.makedirs(OUTD, exist_ok=True)

m = trimesh.load(glb, force="mesh")
v = m.vertices.astype(np.float64).copy(); f = m.faces; uv = m.visual.uv.astype(np.float64)
tex = m.visual.material.baseColorTexture.convert("RGB")
ext = v.max(0) - v.min(0)
th = np.radians(float(opt.get("turn", 0)))                                 # a turn about y, never a mirror
v = np.stack([v[:, 0] * np.cos(th) + v[:, 2] * np.sin(th), v[:, 1], -v[:, 0] * np.sin(th) + v[:, 2] * np.cos(th)], 1)
v -= [(v[:, 0].max() + v[:, 0].min()) / 2, v[:, 1].min(), (v[:, 2].max() + v[:, 2].min()) / 2]
v /= v[:, 0].max() - v[:, 0].min()
if "cut" in opt:   # Hunyuan sometimes paints a thin floor slab under the feet: drop faces lying wholly below cut (share of length), refit
    low = (v[f][:, :, 1] < float(opt["cut"])).all(1); keep = np.unique(f[~low])
    remap = np.full(len(v), -1); remap[keep] = np.arange(len(keep)); f = remap[f[~low]]; v = v[keep]; uv = uv[keep]; k = v
    v -= [(k[:, 0].max() + k[:, 0].min()) / 2, k[:, 1].min(), (k[:, 2].max() + k[:, 2].min()) / 2]
    v /= k[:, 0].max() - k[:, 0].min(); print(f"floor slab cut ({low.sum()} faces)")
if "slab" in opt:  # a painted floor shadow left between the feet: drop the GREY faces lying wholly below slab (share of length); coloured feet stay
    ta = np.asarray(tex).astype(float); q = uv[f].mean(1); r = ta[((1 - q[:, 1]).clip(0, 1) * (ta.shape[0] - 1)).astype(int), (q[:, 0].clip(0, 1) * (ta.shape[1] - 1)).astype(int)]
    low = (v[f][:, :, 1] < float(opt["slab"])).all(1) & ((r.max(1) - r.min(1)) / (r.max(1) + 1) < 0.3); f = f[~low]
    w0 = trimesh.Trimesh(v, f, process=False); w0.merge_vertices(merge_tex=True, merge_norm=True)   # then the loose crumbs it leaves
    lab = trimesh.graph.connected_component_labels(w0.face_adjacency, node_count=len(w0.faces)); big = np.bincount(lab)[lab] > 60
    f = f[big]; print(f"grey floor patch cut ({low.sum()} faces, {(~big).sum()} crumbs)")
    keep = np.unique(f); remap = np.full(len(v), -1); remap[keep] = np.arange(len(keep)); f = remap[f]; v = v[keep]; uv = uv[keep]
    v -= [(v[:, 0].max() + v[:, 0].min()) / 2, v[:, 1].min(), (v[:, 2].max() + v[:, 2].min()) / 2]; v /= v[:, 0].max() - v[:, 0].min()
# smooth normals from the welded shape (UV seams split vertices; the light must not show the seams)
w = trimesh.Trimesh(v, f, process=False); w.merge_vertices(merge_tex=True, merge_norm=True)
key = {tuple(np.round(p, 6)): i for i, p in enumerate(w.vertices)}
vn = w.vertex_normals[[key[tuple(np.round(p, 6))] for p in v]]
# outward check: the body must not be inside out (Nov 27 lesson)
tri = v[f]; fn = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0]); out = ((tri.mean(1) - v.mean(0)) * fn).sum(1)
if (out > 0).mean() < 0.5: f = f[:, ::-1]; print("turned the faces outward")
data = np.concatenate([v[f].reshape(-1, 3), vn[f].reshape(-1, 3), np.stack([uv[:, 0], 1 - uv[:, 1]], 1)[f].reshape(-1, 2)], 1).astype("<f4")
data.tofile(os.path.join(OUTD, f"{name}.mesh"))
t = tex if max(tex.size) <= 1024 else tex.resize((1024, 1024), Image.LANCZOS)
t.save(os.path.join(OUTD, f"{name}.webp"), "WEBP", quality=88)
H = v[:, 1].max(); W = v[:, 2].max() - v[:, 2].min()
head = v[v[:, 0] < -0.5 + 0.18]; top = head[head[:, 1] > np.percentile(head[:, 1], 70)]
ex, ey = np.median(top[:, 0]), np.median(top[:, 1]); ez = np.percentile(np.abs(top[:, 2]), 90)
if "eyes" in opt: ex, ey, ez = map(float, opt["eyes"].split(","))
# a head turned to one side: give both eyes yourself, eyes2=x1,y1,z1,x2,y2,z2
eyes2 = ("eyes2 " + " ".join(opt["eyes2"].split(",")) + "\n") if "eyes2" in opt else ""
open(os.path.join(OUTD, f"{name}.txt"), "w").write(f"painted 1\nheight {H:.4f}\nwidth {W:.4f}\neyes {ex:.4f} {ey:.4f} {ez:.4f}\n{eyes2}")
print(name, len(f), "triangles · height", round(H, 3), "width", round(W, 3), "eyes", round(ex, 3), round(ey, 3), round(ez, 3))
