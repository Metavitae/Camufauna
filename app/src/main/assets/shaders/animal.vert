// Sombra in 3D: her body (art/sombra_mesh.py) placed in the room; her drawing is painted on from the side (Six Suns GP way)
attribute vec3 p; attribute vec3 n;
uniform mat4 uVP; uniform mat4 uView; uniform mat4 uModel;
varying vec2 vUv; varying vec4 vClip; varying float vDepth; varying vec3 vN; varying vec3 vToEye;
uniform vec3 uEyePos; uniform float uFeet;
void main(){
  vec4 wp = uModel * vec4(p, 1.0);
  // picture coordinates: x across her length, y down from the top (feet at uFeet of the picture's width)
  vUv = vec2(p.x + 0.5, (uFeet - p.y) / 0.58);
  vN = normalize((uModel * vec4(n, 0.0)).xyz);
  vToEye = uEyePos - wp.xyz;
  vDepth = -(uView * wp).z;
  vClip = uVP * wp;
  gl_Position = vClip;
}
