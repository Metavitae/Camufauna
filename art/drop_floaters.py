"""Camufauna: remove loose bits floating off an animal's body (founder Nov 29: the jaguar "has something floating under and on
the side of its face"). Keeps the main body and any piece that touches it (thin legs, antennae, a branch); drops pieces that are
more than 1 cm (at real size, length = 1) away from the body.
Run: ~/.venvs/cutout/bin/python art/drop_floaters.py <name> [<name> ...]"""
import os, sys, numpy as np, trimesh
from scipy.spatial import cKDTree
A = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/animals")
for name in sys.argv[1:]:
    st = 8 if "painted" in open(f"{A}/{name}.txt").read() else 6
    a = np.fromfile(f"{A}/{name}.mesh", "<f4").reshape(-1, 3, st)
    m = trimesh.Trimesh(a[:, :, :3].reshape(-1, 3), np.arange(len(a) * 3).reshape(-1, 3), process=False); m.merge_vertices()
    lab = trimesh.graph.connected_component_labels(m.face_adjacency, node_count=len(m.faces))
    cnt = np.bincount(lab); main = np.argmax(cnt)
    tree = cKDTree(m.vertices[np.unique(m.faces[lab == main])])
    keep = lab == main
    for c in range(len(cnt)):
        if c == main: continue
        d = tree.query(m.vertices[np.unique(m.faces[lab == c])])[0].min()
        if d < 0.01 and cnt[c] > 20: keep |= lab == c   # touches the body and is a real part
    a[keep].astype("<f4").tofile(f"{A}/{name}.mesh")
    lines = [l if not l.startswith("triangles") else f"triangles {keep.sum()}\n" for l in open(f"{A}/{name}.txt")]
    open(f"{A}/{name}.txt", "w").writelines(lines)
    print(name, "kept", keep.sum(), "of", len(a), "triangles, dropped", (~keep).sum(), "in", len(cnt) - 1 - len(set(lab[keep])) + 1, "loose bits")
