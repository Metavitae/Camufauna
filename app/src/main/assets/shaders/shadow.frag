precision mediump float;
varying vec2 vQ; varying vec4 vClip; varying float vDepth; uniform float uDark;
uniform sampler2D uDepth; uniform float uDepthOn; uniform vec2 uC0; uniform vec2 uC1; uniform vec2 uC2; uniform vec2 uC3;
// a soft round shadow under her on the real floor; 0.9.12: behind real things it hides by the same rule as her body (animal.frag)
void main(){
  float r = length(vQ); if (r > 1.0) discard;
  float vis = 1.0;
  if (uDepthOn > 0.5) {
    vec2 s = (vClip.xy / vClip.w) * 0.5 + 0.5; vec2 cu = mix(mix(uC0, uC1, s.x), mix(uC2, uC3, s.x), s.y);
    highp vec2 ra = texture2D(uDepth, cu).ra;
    highp float mm = floor(dot(ra, vec2(255.0, 65280.0)) + 0.5);
    highp float unsure = step(32767.5, mm); highp float realM = (mm - unsure * 32768.0) / 1000.0;
    float gap = (0.15 + 0.05 * vDepth) * (1.0 + 0.6 * unsure);   // 0.9.17: tighter, the same as HuntGL.hidesNew
    if (realM > 0.05) vis = clamp((realM - vDepth + gap) / 0.15, 0.0, 1.0);
  }
  gl_FragColor = vec4(0.0, 0.0, 0.0, vis * uDark * (1.0 - smoothstep(0.35, 1.0, r)));
}
