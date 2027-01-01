"""Camufauna: a slimmer back and flanks for Sombra (founder Jan 1: "a little bit chubby"; A = 0.07). Face, height and tail stay.
Run ONCE, after sombra_face.py: python art/sombra_slim.py <in.mesh> <out.mesh> 0.07"""
import sys,numpy as np
src,dst,A=sys.argv[1],sys.argv[2],float(sys.argv[3])
a=np.fromfile(src,'<f4').reshape(-1,8).astype(float)
ss=lambda t:(lambda t:t*t*(3-2*t))(np.clip(t,0,1))
o,e=np.array([-.36,.66]),np.array([.19,.14]); L=np.linalg.norm(e-o); d=(e-o)/L; n=np.array([-d[1],d[0]])
if n[1]<0:n=-n
def warp(P):
    q=P[:,:2]-o; u=q@d/L; v=q@n                       # along the back, and out from it
    bump=ss((u-.02)/.38)*ss((1.12-u)/.45)
    depth=ss((v+.26)/.28)                              # chest side stays, back comes in
    Q=P.copy(); Q[:,:2]-=(A*bump*depth)[:,None]*n
    zc=-.026; body=ss((u-.05)/.3)*ss((1.1-u)/.3)*ss((P[:,1]-.10)/.12)
    Q[:,2]=zc+(P[:,2]-zc)*(1-1.3*A*body); return Q
P=a[:,:3]; h=1e-4
J=np.stack([(warp(P+h*np.eye(3)[i])-warp(P-h*np.eye(3)[i]))/(2*h) for i in range(3)],2)
print('smallest stretch',np.linalg.det(J).min().round(3))
N=np.einsum('nij,nj->ni',np.linalg.inv(J).transpose(0,2,1),a[:,3:6]); a[:,3:6]=N/(np.linalg.norm(N,axis=1,keepdims=True)+1e-12)
a[:,:3]=warp(P); print(P.min(0),P.max(0),a[:,:3].min(0),a[:,:3].max(0)); a.astype('<f4').tofile(dst)
