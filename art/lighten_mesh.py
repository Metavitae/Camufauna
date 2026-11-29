"""Camufauna: make an app animal body lighter (fewer triangles, same shape) so up to 10 animals stay smooth on the phones.
Works on the sheet-painted .mesh (x y z nx ny nz, 24 bytes a vertex); the .webp / .txt are untouched.
Run: ~/.venvs/cutout/bin/python art/lighten_mesh.py <name> [triangles, default 35000]"""
import os, sys
import numpy as np, trimesh, fast_simplification
name = sys.argv[1]; N = int(sys.argv[2]) if len(sys.argv) > 2 else 35000
p = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals", f"{name}.mesh")
a = np.fromfile(p, "<f4").reshape(-1, 6)
m = trimesh.Trimesh(a[:, :3].reshape(-1, 3), np.arange(len(a)).reshape(-1, 3), process=False); m.merge_vertices()
before = len(m.faces)
if before <= N: print(name, "already light:", before); sys.exit()
v, f = fast_simplification.simplify(m.vertices.astype(np.float32), m.faces.astype(np.int32), target_reduction=1 - N / before)
s = trimesh.Trimesh(v, f, process=False)
# keep the faces pointing outward like the original (Nov 27 lesson: inside-out bodies paint black)
tri = s.vertices[s.faces]; fn = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0]); out = ((tri.mean(1) - s.vertices.mean(0)) * fn).sum(1)
if (out > 0).mean() < 0.5: s.faces = s.faces[:, ::-1]
vn = s.vertex_normals
data = np.concatenate([s.vertices[s.faces].reshape(-1, 3), vn[s.faces].reshape(-1, 3)], 1).astype("<f4")
data.tofile(p)
txt = p[:-5] + ".txt"; lines = [l if not l.startswith("triangles") else f"triangles {len(s.faces)}\n" for l in open(txt)]; open(txt, "w").writelines(lines)
print(name, before, "->", len(s.faces), "triangles, outward", round((out > 0).mean(), 2), os.path.getsize(p) // 1024, "KB")
