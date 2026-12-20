// SPDX-License-Identifier: GPL-3.0-or-later
// Runs the creative effects through the same passes as the app's Pipeline: halation (bright
// parts at half size, mipmapped, blurred, then tinted in the color shader), motion and zoom
// blur, light rays gathered from the mipmapped geometry texture, as in the preview, and the fog
// and added light from a depth map.
//
//   node effects.js shaders.json                     pixel checks on small synthetic photos
//   node effects.js shaders.json photo.png out/      also writes each effect on photo.png to out/
const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');
(async () => {
  const shaders = JSON.parse(fs.readFileSync(process.argv[2]));
  const photo = process.argv[3] ? 'data:image/png;base64,' + fs.readFileSync(process.argv[3]).toString('base64') : null;
  const outDir = process.argv[4];
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  const page = await browser.newPage();
  const res = await page.evaluate(async ([S, photo]) => {
    const canvas = document.createElement('canvas');
    const gl = canvas.getContext('webgl2', { preserveDrawingBuffer: true });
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
    const dummy2d = () => { const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(4)); return t; };
    const dummy3d = (kind, fmt, f) => { const t = gl.createTexture(); gl.bindTexture(kind, t); gl.texImage3D(kind, 0, fmt, 1, 1, 1, 0, f, gl.UNSIGNED_BYTE, new Uint8Array(4)); return t; };
    gl.activeTexture(gl.TEXTURE2); dummy2d(); gl.activeTexture(gl.TEXTURE5); dummy2d(); gl.activeTexture(gl.TEXTURE7); dummy2d();
    gl.activeTexture(gl.TEXTURE8); dummy2d();
    gl.activeTexture(gl.TEXTURE3); dummy3d(gl.TEXTURE_3D, gl.RGBA8, gl.RGBA); gl.activeTexture(gl.TEXTURE6); dummy3d(gl.TEXTURE_3D, gl.RGBA8, gl.RGBA);
    gl.activeTexture(gl.TEXTURE4); dummy3d(gl.TEXTURE_2D_ARRAY, gl.R8, gl.RED);

    // One photo: W x H pixels as RGBA bytes, top row first, uploaded mipmapped as the geometry target is.
    // depth: W x H bytes (0 farthest .. 255 nearest), top row first, as DepthMap holds them.
    function scene(W, H, pixels, depth) {
      canvas.width = W; canvas.height = H;
      const geo = gl.createTexture(); gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, geo); sampling(true);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, W, H, 0, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
      gl.generateMipmap(gl.TEXTURE_2D);
      const depthT = gl.createTexture(); gl.activeTexture(gl.TEXTURE11); gl.bindTexture(gl.TEXTURE_2D, depthT); sampling(false);
      gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, depth ? W : 1, depth ? H : 1, 0, gl.RED, gl.UNSIGNED_BYTE, depth || new Uint8Array(1));
      const HW = Math.ceil(W / 2), HH = Math.ceil(H / 2);
      const brightT = target(HW, HH, true), a = target(HW, HH, false), b = target(HW, HH, false);
      // As Pipeline's BrightBlur for a sigma in pixels, downsampling 2.
      function halation(kneeLow, sigmaPx) {
        brightT.bind(); gl.useProgram(bright); unit(0, geo);
        const L = (n) => gl.getUniformLocation(bright, n);
        gl.uniform1i(L('uTex'), 0); gl.uniform2i(L('uSize'), W, H); gl.uniform2f(L('uKnee'), kneeLow, 0.15);
        gl.uniform3f(L('uLuma'), 0.2126, 0.7152, 0.0722); gl.uniform1i(L('uEncode'), 0);
        draw(bright);
        gl.bindTexture(gl.TEXTURE_2D, brightT.t); gl.generateMipmap(gl.TEXTURE_2D);
        gl.useProgram(blur);
        const B = (n) => gl.getUniformLocation(blur, n);
        gl.uniform1f(B('uSigma'), sigmaPx / 2);
        a.bind(); unit(0, brightT.t); gl.uniform1i(B('uTex'), 0); gl.uniform1f(B('uLod'), 0); gl.uniform2f(B('uStep'), 2 / W, 0); draw(blur);
        b.bind(); unit(0, a.t); gl.uniform1f(B('uLod'), 0); gl.uniform2f(B('uStep'), 0, 1 / HH); draw(blur);
      }
      const C = (n) => gl.getUniformLocation(color, n);
      function render(o = {}) {
        gl.useProgram(color);
        gl.uniform1i(C('uGeo'), 0); gl.uniform1i(C('uBlur'), 1); gl.uniform1i(C('uCurve'), 2); gl.uniform1i(C('uLut'), 3); gl.uniform1i(C('uBrush'), 4);
        gl.uniform1i(C('uBackdrop'), 5); gl.uniform1i(C('uProfileLut'), 6); gl.uniform1i(C('uLocCurves'), 7); gl.uniform1i(C('uGlowTex'), 8);
        gl.uniform1i(C('uHalTex'), 9); gl.uniform1i(C('uRaysTex'), 10); gl.uniform1i(C('uDepth'), 11);
        gl.uniformMatrix3fv(C('uPosToSrc'), false, [1, 0, 0, 0, 1, 0, 0, 0, 1]);
        gl.uniform1i(C('uDepthOn'), o.fog || o.relight ? 1 : 0);
        gl.uniform2f(C('uFog'), o.fog || 0, o.fogStart || 0.32); gl.uniform3f(C('uFogColor'), 0.82, 0.84, 0.86);
        const rl = o.relight || [0.5, 0.5, 0, 0.3];
        gl.uniform4f(C('uRelight'), rl[0], rl[1], rl[2], rl[3]); gl.uniform3f(C('uRelightColor'), 1.3, 0.98, 0.6);
        gl.uniform3f(C('uWb'), 1, 1, 1); gl.uniform4f(C('uImgMap'), 0, 0, 1, 1); gl.uniform2f(C('uGeoTexel'), 1 / W, 1 / H);
        const long = Math.max(W, H);
        gl.uniform2f(C('uAspect'), W / long, H / long); gl.uniform1f(C('uLongEdgePx'), long); gl.uniform3f(C('uLuma'), 0.2126, 0.7152, 0.0722);
        gl.uniform1f(C('uCompare'), -1); gl.uniform1i(C('uCutout'), -1); gl.uniform1i(C('uShowMask'), -1); gl.uniform1i(C('uPointShow'), -1);
        unit(0, geo); unit(1, geo); unit(9, b.t); unit(10, geo); unit(11, depthT);
        gl.uniform1f(C('uExposure'), o.exposure || 0);
        gl.uniform1i(C('uGlowEncoded'), 0);
        gl.uniform1f(C('uHalation'), o.halation || 0);
        const motion = o.motion || [0, 0], zoom = o.zoom || [0.5, 0.5, 0];
        gl.uniform1i(C('uStreakOn'), motion[0] !== 0 || motion[1] !== 0 || zoom[2] > 0 ? 1 : 0);
        gl.uniform2f(C('uMotion'), motion[0], motion[1]); gl.uniform3f(C('uZoom'), zoom[0], zoom[1], zoom[2]);
        gl.uniform1i(C('uRaysOn'), o.rays ? 1 : 0); gl.uniform1i(C('uRaysOverview'), 0); gl.uniform2f(C('uRaysTexSize'), W, H);
        if (o.rays) gl.uniform4f(C('uRays'), o.rays[0], o.rays[1], o.rays[2], o.rays[3]);
        gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H);
        draw(color);
        const out = new Uint8Array(W * H * 4); gl.readPixels(0, 0, W, H, gl.RGBA, gl.UNSIGNED_BYTE, out); return out;
      }
      // Rows come back bottom-up from the screen; the vertex shader puts the image top in row 0.
      const px = (buf, x, y, c = 0) => buf[(y * W + x) * 4 + c];
      const png = (buf) => { const c2 = document.createElement('canvas'); c2.width = W; c2.height = H; const ctx = c2.getContext('2d');
        const id = ctx.createImageData(W, H); id.data.set(buf); ctx.putImageData(id, 0, 0); return c2.toDataURL('image/png'); };
      return { halation, render, px, png };
    }

    const out = {};
    {
      // Dark gray with a 4x4 white light at (30, 32) and a white vertical bar at x 60..61.
      const W = 96, H = 64, img = new Uint8Array(W * H * 4);
      for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
        let v = 40;
        if (x >= 28 && x < 32 && y >= 30 && y < 34) v = 255;
        if (x >= 60 && x < 62) v = 255;
        img.set([v, v, v, 255], (y * W + x) * 4);
      }
      const s = scene(W, H, img);
      s.halation(0.85 * 0.75, 3);
      const off = s.render(), hal = s.render({ halation: 1 });
      out.halation = {
        offNear: [s.px(off, 35, 32, 0), s.px(off, 35, 32, 1), s.px(off, 35, 32, 2)],
        onNear: [s.px(hal, 35, 32, 0), s.px(hal, 35, 32, 1), s.px(hal, 35, 32, 2)],
        onFar: s.px(hal, 10, 10, 0), offFar: s.px(off, 10, 10, 0),
        light: s.px(hal, 29, 31, 0),
      };
      // A horizontal motion blur smears the vertical bar sideways, a vertical one leaves it.
      const horizontal = s.render({ motion: [0.1, 0] }), vertical = s.render({ motion: [0, -0.1] });
      out.motion = { offSide: s.px(off, 56, 10), hSide: s.px(horizontal, 56, 10), vSide: s.px(vertical, 56, 10),
        hBar: s.px(horizontal, 60, 10), vBar: s.px(vertical, 60, 10) };
      // A zoom centered on the bar leaves its middle sharp; centered far away it streaks across.
      const zoomOn = s.render({ zoom: [61 / 96, 0.5, 0.3] });
      out.zoom = { centerBar: s.px(zoomOn, 60, 32), centerSide: s.px(zoomOn, 57, 32), offSide: s.px(off, 57, 32) };
      out.glError = gl.getError();
    }
    {
      // Light rays: a bright sky on top behind a dark wall, with or without a gap, dark below.
      const W = 96, H = 96;
      const wall = (gap) => { const img = new Uint8Array(W * H * 4);
        for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
          let v = 30;
          if (y < 20) v = 240;
          if (gap && y >= 20 && y < 26 && x >= 44 && x < 52) v = 240;
          img.set([v, v, v, 255], (y * W + x) * 4);
        }
        return img; };
      const rays = { rays: [0.5, 0.0, 1.0, 1.0] };
      const solid = scene(W, H, wall(false)), closed = solid.render(rays);
      const s = scene(W, H, wall(true));
      const off = s.render(), on = s.render(rays);
      out.rays = { offBelowGap: s.px(off, 48, 50), onBelowGap: s.px(on, 48, 50), closedBelowGap: solid.px(closed, 48, 50),
        onFarBelow: s.px(on, 48, 92) };
      out.raysError = gl.getError();
    }
    {
      // Fog and added light: mid gray, the left half near (255), the right half far (0).
      const W = 96, H = 64, img = new Uint8Array(W * H * 4).fill(100), depth = new Uint8Array(W * H);
      for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) { img[(y * W + x) * 4 + 3] = 255; depth[y * W + x] = x < 48 ? 255 : 0; }
      const s = scene(W, H, img, depth);
      const off = s.render(), fog = s.render({ fog: 1 });
      // The light set on the near half, 10 px from its edge: a far pixel as close across the photo gets little.
      const lit = s.render({ relight: [38 / 96, 0.5, 1, 0.3] });
      out.depth = { offNear: s.px(off, 20, 32), offFar: s.px(off, 75, 32), fogNear: s.px(fog, 20, 32), fogFar: s.px(fog, 75, 32),
        litAt: [s.px(lit, 38, 32, 0), s.px(lit, 38, 32, 2)], litNearSide: s.px(lit, 30, 32), litFarSide: s.px(lit, 50, 32) };
      out.depthError = gl.getError();
    }
    if (photo) {
      const im = new Image(); im.src = photo; await im.decode();
      const W = im.width, H = im.height;
      const c2 = document.createElement('canvas'); c2.width = W; c2.height = H; const ctx = c2.getContext('2d'); ctx.drawImage(im, 0, 0);
      // A made-up depth for the photo: farther towards the top.
      const depth = new Uint8Array(W * H);
      for (let y = 0; y < H; y++) depth.fill(Math.round(255 * y / (H - 1)), y * W, (y + 1) * W);
      const s = scene(W, H, new Uint8Array(ctx.getImageData(0, 0, W, H).data.buffer), depth);
      const long = Math.max(W, H);
      out.dump = {};
      out.dump.original = s.png(s.render());
      s.halation(0.85 * 0.75, 0.006 * long);
      out.dump.halation = s.png(s.render({ halation: 0.8 }));
      out.dump.motion = s.png(s.render({ motion: [0.035, -0.0] }));
      out.dump.zoom = s.png(s.render({ zoom: [0.5, 0.5, 0.12] }));
      out.dump.rays = s.png(s.render({ rays: [0.55, 0.05, 0.6, 0.8] }));
      out.dump.fog = s.png(s.render({ fog: 0.8 }));
      out.dump.relight = s.png(s.render({ relight: [0.3, 0.85, 0.8, 0.25] }));
    }
    return out;
  }, [shaders, photo]);
  const dump = res.dump; delete res.dump;
  console.log(JSON.stringify(res));
  await browser.close();
  if (res.error) { console.log('FAIL ' + res.error); process.exit(1); }
  if (dump && outDir) {
    fs.mkdirSync(outDir, { recursive: true });
    for (const [k, v] of Object.entries(dump)) fs.writeFileSync(path.join(outDir, k + '.png'), Buffer.from(v.split(',')[1], 'base64'));
  }
  const h = res.halation, m = res.motion, z = res.zoom, r = res.rays, d = res.depth;
  const checks = {
    'halation adds a red halo around a strong light': h.onNear[0] > h.offNear[0] + 10,
    'the halo is red-orange, not white': h.onNear[0] - h.offNear[0] > 2 * (h.onNear[2] - h.offNear[2]),
    'the halation fades with distance': Math.abs(h.onFar - h.offFar) <= 1,
    'the light itself stays white': h.light >= 250,
    'a horizontal motion blur smears a vertical bar sideways': m.hSide > m.offSide + 10 && m.hBar < 250,
    'a vertical motion blur leaves a vertical bar as it is': Math.abs(m.vSide - m.offSide) <= 2 && m.vBar >= 250,
    'the zoom center stays sharp': z.centerBar >= 250 && Math.abs(z.centerSide - z.offSide) <= 2,
    'light rays fall through the gap, away from the light': r.onBelowGap > r.offBelowGap + 8,
    'a gap in the wall lets a beam through that the closed wall stops': r.onBelowGap > r.closedBelowGap + 8,
    'the rays fade far from the light': r.onFarBelow < r.onBelowGap,
    'fog 0 and no light leave the photo as it is': d.offNear === 100 && d.offFar === 100,
    'fog veils what is far': d.fogFar > d.offFar + 60,
    'fog leaves what is near': Math.abs(d.fogNear - d.offNear) <= 2,
    'the added light brightens where it is, in its warm color': d.litAt[0] > d.offNear + 40 && d.litAt[0] > d.litAt[1] + 20,
    'the added light stays on its own depth': d.litNearSide > d.litFarSide + 30,
    'no GL error': res.glError === 0 && res.raysError === 0 && res.depthError === 0,
  };
  let failed = 0;
  for (const [name, ok] of Object.entries(checks)) { console.log((ok ? 'ok   ' : 'FAIL ') + name); if (!ok) failed++; }
  process.exit(failed ? 1 : 0);
})();
