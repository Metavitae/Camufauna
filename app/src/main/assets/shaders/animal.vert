attribute vec2 q;
uniform mat4 uVP; uniform mat4 uView;
uniform vec3 uBL; uniform vec3 uRight; uniform vec3 uUp;
varying vec2 vUv; varying vec4 vClip; varying float vDepth;
void main(){
  vec3 wp = uBL + uRight * (q.x + 0.5) + uUp * q.y;
  vUv = vec2(q.x + 0.5, 1.0 - q.y);
  vDepth = -(uView * vec4(wp, 1.0)).z;
  vClip = uVP * vec4(wp, 1.0);
  gl_Position = vClip;
}
