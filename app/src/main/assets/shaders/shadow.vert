attribute vec2 q; uniform mat4 uVP; uniform mat4 uModel; uniform mat4 uView; uniform float uShW; varying vec2 vQ; varying vec4 vClip; varying float vDepth;
void main(){ vQ = q; vec4 wp = uModel * vec4(q.x * 0.55, 0.004, q.y * uShW, 1.0); vDepth = -(uView * wp).z; vClip = uVP * wp; gl_Position = vClip; }
