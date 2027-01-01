// A Camufauna animal in 3D: its body (art/glb_to_mesh.py, from its three-view sheet) placed in the room.
attribute vec3 p; attribute vec3 n; attribute vec2 t;   // t = its own paint's uv (painted animals only)
uniform mat4 uVP; uniform mat4 uView; uniform mat4 uModel; uniform vec3 uEyePos;
uniform float uOutline;   // > 0: the ink outline pass (the body pushed out a little, drawn from behind)
uniform float uFlap;      // Azulita's wings: radians each wing opens outward from where it was painted (0 = still)
varying vec2 vUv; varying vec3 vP; varying vec3 vNm; varying vec4 vClip; varying float vDepth; varying vec3 vN; varying vec3 vToEye;
// the wings turn about the line along her back (x = length, y = up, z = across); body, legs and antennae stay still
void main(){
  vec3 q = p; vec3 m = n;
  if (uFlap > 0.001) {
    vec2 d = vec2(0.8725, -0.4886); vec2 o = vec2(0.4886, 0.8725);   // along her back; away from it
    vec2 c = p.xy - vec2(-0.05, 0.21); float r = dot(c, o);
    float t = uFlap * smoothstep(0.03, 0.15, r) * smoothstep(-0.30, -0.26, p.x) * smoothstep(0.02, 0.05, abs(p.z));
    float s = p.z < 0.0 ? -1.0 : 1.0; float cs = cos(t); float sn = sin(t);
    q = vec3(vec2(-0.05, 0.21) + d * dot(c, d) + o * (r * cs - abs(p.z) * sn), s * (abs(p.z) * cs + r * sn));
    float nr = dot(n.xy, o);
    m = vec3(d * dot(n.xy, d) + o * (nr * cs - s * n.z * sn), n.z * cs + s * nr * sn);
  }
  vec4 wp = uModel * vec4(q + m * uOutline, 1.0);
  vP = p; vNm = n; vUv = t;
  vN = normalize((uModel * vec4(m, 0.0)).xyz);
  vToEye = uEyePos - wp.xyz;
  vDepth = -(uView * wp).z;
  vClip = uVP * wp;
  gl_Position = vClip;
}
