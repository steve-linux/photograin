// SPDX-License-Identifier: GPL-3.0-or-later
// Runs the glow through the same passes as the app's Pipeline: bright parts at half size
// (GLOW_BRIGHT), mipmapped, a separable blur (BLUR) and the color shader (COLOR), on a dark
// photo with one small white light and one mid-gray patch.
const { chromium } = require('playwright');
const fs = require('fs');
(async () => {
  const shaders = JSON.parse(fs.readFileSync(process.argv[2]));
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  const page = await browser.newPage();
  const res = await page.evaluate((S) => {
    const W = 64, H = 64, HW = 32, HH = 32;
    const canvas = document.createElement('canvas'); canvas.width = W; canvas.height = H;
    const gl = canvas.getContext('webgl2');
    if (!gl.getExtension('EXT_color_buffer_float')) return { error: 'no float targets' };
    const sh = (t, s) => { const x = gl.createShader(t); gl.shaderSource(x, s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw gl.getShaderInfoLog(x); return x; };
    const program = (frag) => { const p = gl.createProgram(); gl.attachShader(p, sh(gl.VERTEX_SHADER, S.VERTEX)); gl.attachShader(p, sh(gl.FRAGMENT_SHADER, frag)); gl.linkProgram(p);
      if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw gl.getProgramInfoLog(p); return p; };
    const bright = program(S.GLOW_BRIGHT), blur = program(S.BLUR), color = program(S.COLOR);
    const vb = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, vb); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([0,0, 1,0, 0,1, 1,1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    const draw = (p) => { gl.useProgram(p); gl.uniform4f(gl.getUniformLocation(p, 'uDst'), -1, -1, 1, 1); gl.uniform4f(gl.getUniformLocation(p, 'uSrc'), 0, 0, 1, 1); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); };
    const sampling = (mip) => {
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, mip ? gl.LINEAR_MIPMAP_LINEAR : gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE); };
    const target = (w, h, mip) => { const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); sampling(mip);
      gl.texStorage2D(gl.TEXTURE_2D, mip ? 1 + Math.floor(Math.log2(Math.max(w, h))) : 1, gl.RGBA16F, w, h);
      const fb = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, fb); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0);
      return { t, fb, w, h, bind() { gl.bindFramebuffer(gl.FRAMEBUFFER, fb); gl.viewport(0, 0, w, h); } }; };
    const unit = (u, t, kind = gl.TEXTURE_2D) => { gl.activeTexture(gl.TEXTURE0 + u); gl.bindTexture(kind, t); };

    // The photo: dark gray, a 2x2 white light at (20, 32), a mid-gray block at x 44..59, y 24..39.
    const img = new Uint8Array(W * H * 4);
    for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
      let v = 40;
      if (x >= 20 && x < 22 && y >= 32 && y < 34) v = 255;
      if (x >= 44 && x < 60 && y >= 24 && y < 40) v = 128;
      img.set([v, v, v, 255], (y * W + x) * 4);
    }
    const geo = gl.createTexture(); gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, geo); sampling(false);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, W, H, 0, gl.RGBA, gl.UNSIGNED_BYTE, img);
    const brightT = target(HW, HH, true), a = target(HW, HH, false), b = target(HW, HH, false);

    // Passes 1-3 for a threshold; as in Pipeline.renderGlow with a sigma of 3 px, downsampling 2.
    function glow(kneeLow, kneeWidth) {
      brightT.bind(); gl.useProgram(bright); unit(0, geo);
      const L = (n) => gl.getUniformLocation(bright, n);
      gl.uniform1i(L('uTex'), 0); gl.uniform2i(L('uSize'), W, H); gl.uniform2f(L('uKnee'), kneeLow, kneeWidth);
      gl.uniform3f(L('uLuma'), 0.2126, 0.7152, 0.0722); gl.uniform1i(L('uEncode'), 0);
      draw(bright);
      gl.bindTexture(gl.TEXTURE_2D, brightT.t); gl.generateMipmap(gl.TEXTURE_2D);
      gl.useProgram(blur);
      const B = (n) => gl.getUniformLocation(blur, n);
      gl.uniform1f(B('uSigma'), 1.5);
      a.bind(); unit(0, brightT.t); gl.uniform1i(B('uTex'), 0); gl.uniform1f(B('uLod'), 0); gl.uniform2f(B('uStep'), 2 / W, 0); draw(blur);
      b.bind(); unit(0, a.t); gl.uniform1f(B('uLod'), 0); gl.uniform2f(B('uStep'), 0, 1 / HH); draw(blur);
    }

    gl.useProgram(color);
    const C = (n) => gl.getUniformLocation(color, n);
    const dummy2d = () => { const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(4)); return t; };
    const dummy3d = (kind, fmt, f) => { const t = gl.createTexture(); gl.bindTexture(kind, t); gl.texImage3D(kind, 0, fmt, 1, 1, 1, 0, f, gl.UNSIGNED_BYTE, new Uint8Array(4)); return t; };
    gl.activeTexture(gl.TEXTURE2); dummy2d(); gl.activeTexture(gl.TEXTURE5); dummy2d(); gl.activeTexture(gl.TEXTURE7); dummy2d();
    gl.activeTexture(gl.TEXTURE3); dummy3d(gl.TEXTURE_3D, gl.RGBA8, gl.RGBA); gl.activeTexture(gl.TEXTURE6); dummy3d(gl.TEXTURE_3D, gl.RGBA8, gl.RGBA);
    gl.activeTexture(gl.TEXTURE4); dummy3d(gl.TEXTURE_2D_ARRAY, gl.R8, gl.RED);
    gl.uniform1i(C('uGeo'), 0); gl.uniform1i(C('uBlur'), 1); gl.uniform1i(C('uCurve'), 2); gl.uniform1i(C('uLut'), 3); gl.uniform1i(C('uBrush'), 4);
    gl.uniform1i(C('uBackdrop'), 5); gl.uniform1i(C('uProfileLut'), 6); gl.uniform1i(C('uLocCurves'), 7); gl.uniform1i(C('uGlowTex'), 8);
    gl.uniform3f(C('uWb'), 1, 1, 1); gl.uniform4f(C('uImgMap'), 0, 0, 1, 1); gl.uniform2f(C('uGeoTexel'), 1 / W, 1 / H);
    gl.uniform2f(C('uAspect'), 1, 1); gl.uniform1f(C('uLongEdgePx'), W); gl.uniform3f(C('uLuma'), 0.2126, 0.7152, 0.0722);
    gl.uniform1f(C('uCompare'), -1); gl.uniform1i(C('uCutout'), -1); gl.uniform1i(C('uShowMask'), -1); gl.uniform1i(C('uPointShow'), -1);

    function render(amount, exposure = 0) {
      gl.useProgram(color);
      unit(0, geo); unit(1, geo); unit(8, b.t);
      gl.uniform1f(C('uGlow'), amount); gl.uniform1i(C('uGlowEncoded'), 0); gl.uniform1f(C('uExposure'), exposure);
      gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H);
      draw(color);
      const out = new Uint8Array(W * H * 4); gl.readPixels(0, 0, W, H, gl.RGBA, gl.UNSIGNED_BYTE, out); return out;
    }
    // Rows come back bottom-up from the screen; the vertex shader puts the image top in row 0.
    const px = (buf, x, y) => buf[(y * W + x) * 4];
    const out = {};
    glow(0.85 * 0.6, 0.15);
    const off = render(0), on = render(1), half = render(0.5), darker = render(1, -1);
    const pick = (buf) => ({ light: px(buf, 20, 32), near: px(buf, 24, 32), far: px(buf, 5, 5), patch: px(buf, 51, 31), patchEdge: px(buf, 41, 31) });
    out.off = pick(off); out.on = pick(on); out.half = pick(half); out.darker = pick(darker);
    out.offDarker = pick(render(0, -1));
    glow(0, 0.15);
    out.low = pick(render(1));
    out.glError = gl.getError();
    return out;
  }, shaders);
  console.log(JSON.stringify(res));
  await browser.close();
  if (res.error) { console.log('FAIL ' + res.error); process.exit(1); }
  const checks = {
    'amount 0 leaves the photo as it is': res.off.near === 40 && res.off.far === 40 && res.off.patch === 128,
    'a small light glows around itself': res.on.near > res.off.near + 15,
    'the glow fades with distance': Math.abs(res.on.far - res.off.far) <= 1,
    'the light itself does not clip darker': res.on.light >= res.off.light,
    'more amount, more glow': res.on.near > res.half.near && res.half.near > res.off.near,
    'mid gray does not glow at the default threshold': Math.abs(res.on.patchEdge - res.off.patchEdge) <= 2,
    'a low threshold lets mid gray glow too': res.low.patchEdge > res.off.patchEdge + 5,
    'the glow follows exposure': res.darker.near - res.offDarker.near < res.on.near - res.off.near,
    'no GL error': res.glError === 0,
  };
  let failed = 0;
  for (const [name, ok] of Object.entries(checks)) { console.log((ok ? 'ok   ' : 'FAIL ') + name); if (!ok) failed++; }
  process.exit(failed ? 1 : 0);
})();
