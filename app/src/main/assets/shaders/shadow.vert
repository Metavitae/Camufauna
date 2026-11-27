attribute vec2 q; uniform mat4 uVP; uniform mat4 uModel; uniform float uShW; varying vec2 vQ;
void main(){ vQ = q; gl_Position = uVP * uModel * vec4(q.x * 0.55, 0.004, q.y * uShW, 1.0); }
