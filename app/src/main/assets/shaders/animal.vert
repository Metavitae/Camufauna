// A Camufauna animal in 3D: its body (art/glb_to_mesh.py, from its three-view sheet) placed in the room.
attribute vec3 p; attribute vec3 n; attribute vec2 t;   // t = its own paint's uv (painted animals only)
uniform mat4 uVP; uniform mat4 uView; uniform mat4 uModel; uniform vec3 uEyePos;
uniform float uOutline;   // > 0: the ink outline pass (the body pushed out a little, drawn from behind)
varying vec2 vUv; varying vec3 vP; varying vec3 vNm; varying vec4 vClip; varying float vDepth; varying vec3 vN; varying vec3 vToEye;
void main(){
  vec4 wp = uModel * vec4(p + n * uOutline, 1.0);
  vP = p; vNm = n; vUv = t;
  vN = normalize((uModel * vec4(n, 0.0)).xyz);
  vToEye = uEyePos - wp.xyz;
  vDepth = -(uView * wp).z;
  vClip = uVP * wp;
  gl_Position = vClip;
}
