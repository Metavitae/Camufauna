"""Camufauna: light copies of the animals for the Kithe opening (about 20,000 triangles each, so both phones stay smooth).
Sombra and Tapon come from the app's painted bodies (assets/animals); the others from their standby wireframes in Drive.
Output: assets/intro/animals/<name>.bin = float32 LE x y z nx ny nz per vertex, triangles (length = 1, feet on y = 0).
Run: ~/.venvs/cutout/bin/python art/intro_meshes.py
"""
import os, numpy as np, trimesh, fast_simplification
HERE = os.path.dirname(os.path.abspath(__file__)); APP = os.path.join(HERE, "..", "app/src/main/assets")
OUT = os.path.join(APP, "intro/animals"); os.makedirs(OUT, exist_ok=True)
DRV = "/mnt/chromeos/shared/GoogleDrive/MyDrive/One_ring/03_Projects/Shelf Safari/Art/Working/3D standby wireframes"
def write(name, m, faces=20000):
    m.merge_vertices()
    if len(m.faces) > faces:
        P, f = fast_simplification.simplify(m.vertices.astype(np.float32), m.faces.astype(np.int32), target_reduction=1 - faces / len(m.faces)); m = trimesh.Trimesh(P, f, process=True)
    c = m.vertices.mean(0); out = np.mean(np.sum(m.face_normals * (m.triangles_center - c), 1) > 0)
    if out < 0.5: m.invert()
    soft = m.copy(); trimesh.smoothing.filter_taubin(soft, lamb=0.5, nu=-0.53, iterations=15)
    d = np.concatenate([m.vertices[m.faces].reshape(-1, 3), soft.vertex_normals[m.faces].reshape(-1, 3)], 1).astype("<f4"); d.tofile(os.path.join(OUT, name + ".bin"))
    print(name, len(m.faces), "triangles", "outward %.0f%%" % (100 * max(out, 1 - out)), "%d KB" % (d.nbytes // 1024))
for n in ["sombra", "tapon"]:
    v = np.fromfile(os.path.join(APP, "animals", n + ".mesh"), dtype="<f4").reshape(-1, 6)[:, :3]
    m = trimesh.Trimesh(v, np.arange(len(v)).reshape(-1, 3), process=True); write(n, m)
for n in ["rizo", "pico", "lento", "trasto", "caiman"]:
    write(n, trimesh.load(os.path.join(DRV, n + ".glb"), force="mesh"))
