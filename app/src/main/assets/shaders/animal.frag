#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vUv; varying vec3 vP; varying vec3 vNm; varying vec4 vClip; varying float vDepth; varying vec3 vN; varying vec3 vToEye;
uniform sampler2D uCol; uniform samplerExternalOES uCam; uniform sampler2D uDepth;
uniform vec2 uC0; uniform vec2 uC1; uniform vec2 uC2; uniform vec2 uC3;
uniform float uVisMul;  // 0.9.12: 0 = real things cover it almost completely, so it hides whole (no shimmering slivers)
uniform float uBlend; uniform float uDepthOn; uniform float uShine; uniform float uAlpha; uniform float uOutline;
uniform float uGlow;  // the reveal: a pulsing warm glow on the ones nobody found
uniform float uFlash; // the blue of her wings lights up while she flutters (0 = as painted)
uniform vec3 uInk;    // the outline's colour (dark ink; orange on the ones nobody found)
uniform vec3 uLight;   // the room light's colour tint only (brightness comes from uCtr)
uniform vec2 uCtr;     // the animal's middle on screen (-1..1): the room's brightness right around it
uniform float uPainted;   // 1 = it brings its own paint (vUv), 0 = painted from its sheet's three views
// the sheet's three views (0..1 boxes: x0 y0 x1 y1) and the body's height and width (its length is 1)
uniform vec4 uSide; uniform vec4 uFront; uniform vec4 uBack; uniform float uH; uniform float uW;
uniform vec3 uEyeA; uniform vec3 uEyeB; uniform float uEyeR2;   // eye-shine reach, squared, in body lengths
vec2 camUv(vec2 ndc){ vec2 s = ndc * 0.5 + 0.5; return mix(mix(uC0, uC1, s.x), mix(uC2, uC3, s.x), s.y); }
vec2 inBox(vec4 b, float u, float v){ return vec2(mix(b.x, b.z, clamp(u, 0.0, 1.0)), mix(b.y, b.w, clamp(v, 0.0, 1.0))); }
void main(){
  vec2 cu = camUv(vClip.xy / vClip.w);
  // hidden behind real things: Google AR's depth of the room at this point
  float vis = 1.0;
  if (uDepthOn > 0.5) {
    highp vec2 depthRA = texture2D(uDepth, cu).ra;
    highp float mm = floor(dot(depthRA, vec2(255.0, 65280.0)) + 0.5);
    // founder test b7: "like a phantom, half of it then the whole thing" (noisy depth past ~2 m); 0.9.6: the floor's noise
    // hid floor animals; 0.9.7 then hid only within 1.5 m, and founder Dec 2: "I could see through the furniture".
    // 0.9.10 (routes 1+2): the depth comes in steadier (averaged ~0.5 s, see HuntGL.uploadDepth); something real hides the
    // animal at ANY distance when it is in front by a gap that grows with distance (25 cm + 12 %: about 60 cm at 3 m),
    // twice that gap where the depth is unsure (the top bit).
    highp float unsure = step(32767.5, mm);
    highp float realM = (mm - unsure * 32768.0) / 1000.0;
    float gap = (0.15 + 0.05 * vDepth) * (1.0 + 0.6 * unsure);   // 0.9.17: tighter, the same as HuntGL.hidesNew
    if (realM > 0.05) vis = clamp((realM - vDepth + gap) / 0.15, 0.0, 1.0);
  }
  vis *= uVisMul;
  // 1 · the ink outline: one clean, even line around the body (it always stays, even at "lines only")
  if (uOutline > 0.0) {
    if (vis < 0.02) discard;
    gl_FragColor = vec4(uInk, vis * max(uAlpha, step(0.01, uGlow)));
    return;
  }
  // 2 · the body, painted from the sheet like Six Suns GP's ships: each part takes ONE view (flank = side, face = front,
  // rump = back), with only a narrow blend where they meet, so the drawing stays sharp (founder: "patchy, not defined enough")
  float vv = 1.0 - vP.y / uH;
  vec3 s = texture2D(uCol, inBox(uSide, vP.x + 0.5, vv)).rgb;
  vec3 f = texture2D(uCol, inBox(uFront, vP.z / uW + 0.5, vv)).rgb;
  vec3 b = texture2D(uCol, inBox(uBack, 0.5 - vP.z / uW, vv)).rgb;
  vec3 m = normalize(vNm);
  float ws = pow(abs(m.z) + 0.35 * abs(m.y), 6.0); float wf = pow(max(-m.x, 0.0), 6.0); float wb = pow(max(m.x, 0.0), 6.0);
  vec3 own = (s * ws + f * wf + b * wb) / (ws + wf + wb + 0.00001);
  if (uPainted > 0.5) own = texture2D(uCol, vUv).rgb;
  float lum = dot(own, vec3(0.3, 0.59, 0.11));
  vec3 N = normalize(vN);
  // soft light from above: real volume without darkening the drawing much
  float lit = clamp(dot(N, normalize(vec3(0.25, 0.9, 0.35))) * 0.5 + 0.5, 0.0, 1.0);
  // the colours it borrows: the room around this point, blurred
  // (founder test 0.9.3: 13-14 fps with 10 animals -> 4 lookups here instead of 9, 2 for the light instead of 5)
  vec3 bg = (texture2D(uCam, cu + vec2(0.03, 0.03)).rgb + texture2D(uCam, cu + vec2(-0.03, 0.03)).rgb
           + texture2D(uCam, cu + vec2(0.03, -0.03)).rgb + texture2D(uCam, cu + vec2(-0.03, -0.03)).rgb) * 0.25;
  // its brightness = the camera picture around its middle (same for the whole body, so the drawing stays even), never below 60%:
  // in a dim corner it dims a little like the room, in a lit one it is fully bright (founder test 0.8.2: black silhouettes)
  vec2 cc0 = camUv(uCtr);
  vec3 around = (texture2D(uCam, cc0 + vec2(0.06, 0.04)).rgb + texture2D(uCam, cc0 - vec2(0.06, 0.04)).rgb) * 0.5;
  float roomLum = dot(around, vec3(0.3, 0.59, 0.11));
  float bright = clamp(roomLum / 0.42, 0.6, 1.15);
  vec3 fill = mix(own * (0.78 + 0.32 * lit) * bright * uLight, bg * (0.6 + 0.8 * lum), clamp(uBlend * 1.15, 0.0, 1.0));
  // "lines only" (hardest): the body fades away, the drawing's own dark lines and the outline stay
  float fade = uBlend < 0.85 ? 1.0 : max(0.0, 1.0 - (uBlend - 0.85) / 0.15);
  float ink = (1.0 - smoothstep(0.08, 0.16, lum)) * (1.0 - fade);
  fill += vec3(0.05, 0.35, 0.75) * uFlash * smoothstep(0.03, 0.25, own.b - own.r);
  vec3 rgb = mix(fill, vec3(0.05, 0.04, 0.05), ink);
  float outA = max(fade, ink);
  // the tell: eye-shine
  vec3 ea = vP - uEyeA; vec3 eb = vP - uEyeB;
  float sh = uShine * (exp(-dot(ea, ea) / uEyeR2) + exp(-dot(eb, eb) / uEyeR2));
  rgb += vec3(1.0, 0.85, 0.45) * sh * 1.6;
  rgb = mix(rgb, vec3(1.0, 0.62, 0.2), uGlow);
  outA = max(outA, min(1.0, sh));
  if (outA * vis < 0.02) discard;
  gl_FragColor = vec4(rgb, outA * vis * uAlpha);
}
