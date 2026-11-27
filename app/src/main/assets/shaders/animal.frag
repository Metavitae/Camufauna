#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vUv; varying vec4 vClip; varying float vDepth;
uniform sampler2D uCol; uniform sampler2D uLin; uniform samplerExternalOES uCam; uniform sampler2D uDepth;
uniform vec2 uC0; uniform vec2 uC1; uniform vec2 uC2; uniform vec2 uC3;
uniform float uBlend; uniform float uDepthOn; uniform float uShine; uniform float uAlpha;
uniform vec3 uLight; uniform vec2 uEye0; uniform vec2 uEye1;
vec2 camUv(vec2 ndc){ vec2 s = ndc * 0.5 + 0.5; return mix(mix(uC0, uC1, s.x), mix(uC2, uC3, s.x), s.y); }
void main(){
  vec4 c = texture2D(uCol, vUv);
  float la = texture2D(uLin, vUv).a * 0.92;
  if (c.a < 0.01 && la < 0.01) discard;
  vec3 own = c.a > 0.0 ? c.rgb / c.a : vec3(0.0);
  vec2 cu = camUv(vClip.xy / vClip.w);
  // hidden behind real things: Google AR's depth of the room at this point
  float vis = 1.0;
  if (uDepthOn > 0.5) {
    vec2 depthRA = texture2D(uDepth, cu).ra;
    float realM = dot(depthRA, vec2(255.0, 65280.0)) / 1000.0;
    if (realM > 0.05) vis = clamp((realM - vDepth) / 0.08 + 0.5, 0.0, 1.0);
  }
  // the colours she borrows: the room around this point, blurred
  vec3 bg = vec3(0.0);
  for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) bg += texture2D(uCam, cu + vec2(float(i), float(j)) * 0.03).rgb;
  bg /= 9.0;
  float lum = dot(own, vec3(0.3, 0.59, 0.11));
  vec3 fill = mix(own, bg * (0.6 + 0.8 * lum), clamp(uBlend * 1.15, 0.0, 1.0));
  fill *= uLight;
  float fade = uBlend < 0.85 ? 1.0 : max(0.0, 1.0 - (uBlend - 0.85) / 0.15);
  vec3 rgb = mix(fill, vec3(0.05, 0.04, 0.05), la);
  float outA = max(c.a * fade, la);
  vec2 d0 = (vUv - uEye0) * vec2(1.0, 0.58); vec2 d1 = (vUv - uEye1) * vec2(1.0, 0.58);
  float sh = uShine * (exp(-dot(d0, d0) / 0.00015) + exp(-dot(d1, d1) / 0.00015));
  rgb += vec3(1.0, 0.85, 0.45) * sh;
  outA = max(outA, min(1.0, sh));
  gl_FragColor = vec4(rgb, outA * vis * uAlpha);
}
