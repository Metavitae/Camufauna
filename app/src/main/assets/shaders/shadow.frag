precision mediump float;
varying vec2 vQ; uniform float uDark;
// a soft round shadow under her on the real floor
void main(){ float r = length(vQ); if (r > 1.0) discard; gl_FragColor = vec4(0.0, 0.0, 0.0, uDark * (1.0 - smoothstep(0.35, 1.0, r))); }
