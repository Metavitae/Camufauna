"""Camufauna: Cuernos after painted_to_mesh.py (Dec 29). The Hunyuan paint came out pale yellow with whitish feet; the approved
drawing is olive with black legs. Founder Dec 29: a beetle has six legs, the drawing had four -> adds the middle pair. Drops the two loose crumbs by the feet, and brings the paint back to the drawing's colours.
Run once, right after painted_to_mesh.py: ~/.venvs/cutout/bin/python art/cuernos_fix.py <clean side drawing.png>"""
import os, sys, numpy as np, trimesh
from PIL import Image
A = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals/cuernos")
a = np.fromfile(A + ".mesh", "<f4").reshape(-1, 3, 8)
m = trimesh.Trimesh(a[:, :, :3].reshape(-1, 3), np.arange(len(a) * 3).reshape(-1, 3), process=False); m.merge_vertices()
lab = trimesh.graph.connected_component_labels(m.face_adjacency, node_count=len(m.faces)); keep = lab == np.bincount(lab).argmax()
a = a[keep]; print("dropped", (~keep).sum(), "crumb triangles")
# the middle legs: each front leg from the knee out (shin and foot), turned about its knee to point out and a little back,
# its knee tucked into the belly between the front and the back knee
c = a[:, :, :3].mean(1); parts = [a]
for side in (1, -1):
    leg = a[(c[:, 2] * side > 0.148) & (c[:, 1] < 0.165) & (c[:, 0] > -0.21) & (c[:, 0] < 0.075)].copy()
    w = trimesh.Trimesh(leg[:, :, :3].reshape(-1, 3), np.arange(len(leg) * 3).reshape(-1, 3), process=False); w.merge_vertices()
    l2 = trimesh.graph.connected_component_labels(w.face_adjacency, node_count=len(w.faces)); leg = leg[l2 == np.bincount(l2).argmax()]
    knee = np.array([0.045, 0.0, 0.165 * side]); th = np.radians(102) * side
    R = np.array([[np.cos(th), 0, np.sin(th)], [0, 1, 0], [-np.sin(th), 0, np.cos(th)]])
    leg[:, :, :3] = (leg[:, :, :3] - knee) @ R.T + [0.125, 0.0, 0.142 * side]; leg[:, :, 3:6] = leg[:, :, 3:6] @ R.T
    parts.append(leg); print("middle leg", len(leg), "triangles")
a = np.concatenate(parts).astype("<f4"); a.tofile(A + ".mesh")
W = 2 * np.abs(a[:, :, 2]).max(); L = [l if not l.startswith("width") else f"width {W:.4f}\n" for l in open(A + ".txt")]; open(A + ".txt", "w").writelines(L)
sat = lambda t: (t.max(-1) - t.min(-1)) / (t.max(-1) + 1)
olive = lambda t: (sat(t) > 0.3) & (t[..., 0] > t[..., 2] + 25) & (t.max(-1) > 90)
d = np.asarray(Image.open(sys.argv[1]).convert("RGBA")).astype(float); d = d[d[..., 3] > 200][:, :3]
t = np.asarray(Image.open(A + ".webp").convert("RGB")).astype(float)
want, got = np.median(d[olive(d)], 0), np.median(t[olive(t)], 0); print("olive wanted", want, "got", got)
warm = np.clip((t[..., 0] - t[..., 2] - 8) / 25, 0, 1)[..., None]          # 1 = wing cases and belly, 0 = greys and blacks
dim = 1 - 0.6 * np.clip((t.max(-1) - 50) / 70, 0, 1)[..., None]             # bright greys go dark (no white feet), the black horn stays as it was
t = t * (want / got) * warm + t * dim * (1 - warm)
Image.fromarray(t.clip(0, 255).astype("uint8")).save(A + ".webp", "WEBP", quality=88)
