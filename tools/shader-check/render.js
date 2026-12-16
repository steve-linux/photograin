// SPDX-License-Identifier: GPL-3.0-or-later
const { chromium } = require('playwright');
const fs = require('fs');
(async () => {
  const shaders = JSON.parse(fs.readFileSync(process.argv[2]));
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  const page = await browser.newPage();
  
  const res = await page.evaluate((S) => {
    const W = 16, H = 16;
    const canvas = document.createElement('canvas'); canvas.width = W; canvas.height = H;
    const gl = canvas.getContext('webgl2');
    const sh = (t, s) => { const x = gl.createShader(t); gl.shaderSource(x, s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw gl.getShaderInfoLog(x); return x; };
    const prog = gl.createProgram(); gl.attachShader(prog, sh(gl.VERTEX_SHADER, S.VERTEX)); gl.attachShader(prog, sh(gl.FRAGMENT_SHADER, S.COLOR)); gl.linkProgram(prog);
    if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) throw gl.getProgramInfoLog(prog);
    gl.useProgram(prog);
    const L = n => gl.getUniformLocation(prog, n);
    function tex2d(unit, pixels) { const t = gl.createTexture(); gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, t);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, W, H, 0, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE); return t; }
    // unused samplers on their own units with right types
    const c = gl.createTexture(); gl.activeTexture(gl.TEXTURE2); gl.bindTexture(gl.TEXTURE_2D, c);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(4));
    const l3 = gl.createTexture(); gl.activeTexture(gl.TEXTURE3); gl.bindTexture(gl.TEXTURE_3D, l3);
    gl.texImage3D(gl.TEXTURE_3D, 0, gl.RGBA8, 1, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(4));
    const ba = gl.createTexture(); gl.activeTexture(gl.TEXTURE4); gl.bindTexture(gl.TEXTURE_2D_ARRAY, ba);
    gl.texImage3D(gl.TEXTURE_2D_ARRAY, 0, gl.R8, 1, 1, 1, 0, gl.RED, gl.UNSIGNED_BYTE, new Uint8Array(1));
    const l6 = gl.createTexture(); gl.activeTexture(gl.TEXTURE6); gl.bindTexture(gl.TEXTURE_3D, l6);
    gl.texImage3D(gl.TEXTURE_3D, 0, gl.RGBA8, 1, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(4));
    gl.activeTexture(gl.TEXTURE5); gl.bindTexture(gl.TEXTURE_2D, gl.createTexture());
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(4));
    // Mask curves, 256x8: row 0 inverts, the others are identity.
    const curves = new Uint8Array(256 * 8 * 4);
    for (let row = 0; row < 8; row++) for (let i = 0; i < 256; i++) { const v = row === 0 ? 255 - i : i; curves.set([v, v, v, 255], (row * 256 + i) * 4); }
    gl.activeTexture(gl.TEXTURE7); gl.bindTexture(gl.TEXTURE_2D, gl.createTexture());
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 256, 8, 0, gl.RGBA, gl.UNSIGNED_BYTE, curves);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    gl.uniform1i(L('uProfileLut'), 6); gl.uniform1i(L('uBackdrop'), 5); gl.uniform1i(L('uLocCurves'), 7);
    gl.uniform1i(L('uGeo'), 0); gl.uniform1i(L('uBlur'), 1); gl.uniform1i(L('uCurve'), 2); gl.uniform1i(L('uLut'), 3); gl.uniform1i(L('uBrush'), 4);
    gl.uniform3f(L('uWb'), 1, 1, 1); gl.uniform4f(L('uImgMap'), 0, 0, 1, 1); gl.uniform2f(L('uGeoTexel'), 1 / W, 1 / H);
    gl.uniform2f(L('uAspect'), 1, 1); gl.uniform1f(L('uLongEdgePx'), W); gl.uniform3f(L('uLuma'), 0.2126, 0.7152, 0.0722);
    gl.uniform1f(L('uCompare'), -1); gl.uniform1i(L('uCutout'), -1); gl.uniform1i(L('uShowMask'), -1); gl.uniform1i(L('uPointShow'), -1);
    gl.uniform4f(L('uDst'), -1, -1, 1, 1); const vb = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, vb); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([0,0, 1,0, 0,1, 1,1]), gl.STATIC_DRAW); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0); gl.uniform4f(L('uSrc'), 0, 0, 1, 1);
    function render(img, setup) {
      tex2d(0, img); tex2d(1, img); setup && setup();
      gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      const out = new Uint8Array(W * H * 4); gl.readPixels(0, 0, W, H, gl.RGBA, gl.UNSIGNED_BYTE, out); return out;
    }
    const px = (buf, x, y) => Array.from(buf.slice((y * W + x) * 4, (y * W + x) * 4 + 3));
    function image(f) { const a = new Uint8Array(W * H * 4); for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) { const v = f(x, y); a.set([...v, 255], (y * W + x) * 4); } return a; }
    const err = gl.getError();
    // Left half orange, right half blue.
    const two = image((x) => x < 8 ? [230, 128, 51] : [51, 77, 230]);
    const out = {};
    out.base = [px(render(two), 2, 8), px(render(two), 13, 8)];
    // orange sample hsv: h=(0.5-0.2)/(0.9-0.2)... computed in Kotlin; approximate here
    const r = 0.9, g = 0.5, b = 0.2, mx = 0.9, mn = 0.2, h = ((g - b) / (mx - mn)) / 6;
    const point = () => { gl.uniform1i(L('uPointCount'), 1); gl.uniform4fv(L('uPointSample'), new Float32Array([h, (mx - mn) / mx, mx, 0.5, ...new Array(28).fill(0)]));
      gl.uniform3fv(L('uPointShift'), new Float32Array([0, -1, 0, ...new Array(21).fill(0)])); };
    const pc = render(two, point);
    out.pointDesat = [px(pc, 2, 8), px(pc, 13, 8)];
    const shown = render(two, () => { point(); gl.uniform3fv(L('uPointShift'), new Float32Array(24)); gl.uniform1i(L('uPointShow'), 0); });
    out.showRange = [px(shown, 2, 8), px(shown, 13, 8)];
    gl.uniform1i(L('uPointShow'), -1); gl.uniform1i(L('uPointCount'), 0);
    // Defringe: black | purple column | white, and a flat purple area at the bottom.
    const fr = image((x, y) => y >= 12 ? [140, 60, 200] : (x < 7 ? [0, 0, 0] : x == 7 ? [140, 60, 200] : [255, 255, 255]));
    out.noDefringe = [px(render(fr), 7, 4), px(render(fr), 7, 14)];
    const d = render(fr, () => { gl.uniform1i(L('uDefringe'), 1); gl.uniform1i(L('uDefringeAuto'), 1); });
    out.defringe = [px(d, 7, 4), px(d, 7, 14)];
    gl.uniform1i(L('uDefringeAuto'), 0);
    // Manual Defringe (hue low, high in degrees, amount): the fringe is purple, about 274 degrees.
    const manual = (purple, green) => () => { gl.uniform1i(L('uDefringe'), 1); gl.uniform4f(L('uFringePurple'), ...purple, 0); gl.uniform4f(L('uFringeGreen'), ...green, 0); };
    const mp = render(fr, manual([250, 320, 0.5], [80, 160, 0]));
    out.manualPurple = [px(mp, 7, 4), px(mp, 7, 14)];
    out.manualGreenOnly = px(render(fr, manual([250, 320, 0], [80, 160, 0.5])), 7, 4);
    // A yellow-green fringe (about 90 degrees) between black and white, with the default green range.
    const gf = image((x, y) => x < 7 ? [0, 0, 0] : x == 7 ? [120, 180, 40] : [255, 255, 255]);
    out.greenFringeBefore = px(render(gf, manual([250, 320, 0], [80, 160, 0])), 7, 4);
    out.manualGreen = px(render(gf, manual([250, 320, 0], [80, 160, 0.5])), 7, 4);
    // The automatic switch alone on the same yellow-green fringe, and on a flat green area.
    const auto = () => { manual([250, 320, 0], [80, 160, 0])(); gl.uniform1i(L('uDefringeAuto'), 1); };
    const noAuto = () => { manual([250, 320, 0], [80, 160, 0])(); gl.uniform1i(L('uDefringeAuto'), 0); };
    out.autoGreen = px(render(gf, auto), 7, 4);
    const flatGreen = image((x, y) => y >= 12 ? [120, 180, 40] : (x < 7 ? [0, 0, 0] : [255, 255, 255]));
    out.autoFlatGreen = [px(render(flatGreen, noAuto), 7, 14), px(render(flatGreen, auto), 7, 14)];
    // A wider yellow-green fringe, three pixels (x 6 to 8), as on a photo of a few thousand pixels.
    const wide = image((x, y) => x < 6 ? [0, 0, 0] : x <= 8 ? [120, 180, 40] : [255, 255, 255]);
    out.autoWideGreen = px(render(wide, auto), 7, 4);
    // Leaves: a fine checker of bright and dark green, strong local contrast but all green.
    const leaves = image((x, y) => (x + y) % 2 ? [90, 170, 40] : [20, 60, 10]);
    out.autoLeaves = [px(render(leaves, noAuto), 8, 7), px(render(leaves, auto), 8, 7), px(render(leaves, noAuto), 7, 7), px(render(leaves, auto), 7, 7)];
    gl.uniform1i(L('uDefringeAuto'), 0);
    out.manualOutsideRange = px(render(fr, manual([300, 340, 1], [80, 160, 0])), 7, 4);
    gl.uniform1i(L('uDefringe'), 0); gl.uniform4f(L('uFringePurple'), 0, 0, 0, 0); gl.uniform4f(L('uFringeGreen'), 0, 0, 0, 0);
    // Photo behind a cutout: a linear mask keeps the left half (x < 0.5); the backdrop, red on
    // top and green below, fills the right half the right way up.
    const backdrop = image((x, y) => y < 8 ? [220, 30, 30] : [30, 200, 60]);
    const cut = render(two, () => {
      gl.uniform1i(L('uMaskCount'), 1); gl.uniform1i(L('uCutout'), 0);
      gl.uniformMatrix3fv(L('uPosToSrc'), false, new Float32Array([1,0,0, 0,1,0, 0,0,1])); gl.uniform2f(L('uSrcAspect'), 1, 1);
      gl.uniform4fv(L('uMaskGeo'), new Float32Array([0.5, 0.5, 0.501, 0.5, ...new Array(28).fill(0)]));
      gl.uniform4fv(L('uMaskOpt'), new Float32Array(32)); gl.uniform4fv(L('uMaskRange'), new Float32Array(32));
      tex2d(5, backdrop); gl.uniform1i(L('uBackdrop'), 5); gl.uniform1i(L('uBackdropOn'), 1);
      gl.uniformMatrix3fv(L('uBackdropUv'), false, new Float32Array([1,0,0, 0,1,0, 0,0,1])); gl.uniform1i(L('uBackdropConvert'), 0);
    });
    out.backdrop = [px(cut, 2, 8), px(cut, 13, 2), px(cut, 13, 13)];
    // The same picture moved down by half the frame: red reaches the bottom, the top is black.
    const moved = render(two, () => {
      gl.uniformMatrix3fv(L('uBackdropUv'), false, new Float32Array([1,0,0, 0,1,0, 0,-0.5,1]));
    });
    out.movedBackdrop = [px(moved, 13, 2), px(moved, 13, 13)];
    gl.uniform1i(L('uBackdropOn'), 0); gl.uniform1i(L('uCutout'), -1);
    // A whole-photo mask (type 3) with one local setting at a time: uLocC is whites, blacks,
    // vibrance, sharpness; uLocEffects is texture, dehaze, noise, curve on.
    const zero = new Float32Array(32);
    const local = (c, e) => () => {
      gl.uniform1i(L('uMaskCount'), 1);
      gl.uniform4fv(L('uMaskOpt'), new Float32Array([3, 0, 0, 0, ...new Array(28).fill(0)]));
      gl.uniform4fv(L('uMaskRange'), zero); gl.uniform4fv(L('uLocA'), zero); gl.uniform4fv(L('uLocB'), zero);
      gl.uniform4fv(L('uLocC'), new Float32Array([...c, ...new Array(28).fill(0)]));
      gl.uniform4fv(L('uLocEffects'), new Float32Array([...e, ...new Array(28).fill(0)]));
    };
    const mid = image(() => [128, 128, 128]);
    out.localNone = px(render(mid, local([0, 0, 0, 0], [0, 0, 0, 0])), 8, 8);
    out.localWhites = px(render(mid, local([1, 0, 0, 0], [0, 0, 0, 0])), 8, 8);
    out.localBlacks = px(render(mid, local([0, -1, 0, 0], [0, 0, 0, 0])), 8, 8);
    out.localCurve = px(render(mid, local([0, 0, 0, 0], [0, 0, 0, 1])), 8, 8);
    const dull = image(() => [150, 120, 100]);
    out.dullNone = px(render(dull, local([0, 0, 0, 0], [0, 0, 0, 0])), 8, 8);
    out.dullVibrance = px(render(dull, local([0, 0, 1, 0], [0, 0, 0, 0])), 8, 8);
    // Checkerboard: softening and noise reduction flatten it, sharpening strengthens it.
    const checker = image((x, y) => (x + y) % 2 ? [160, 160, 160] : [100, 100, 100]);
    const spread = (buf) => Math.abs(px(buf, 8, 8)[0] - px(buf, 9, 8)[0]);
    gl.uniform1f(L('uSharpnessRadius'), 1);
    out.checkerNone = spread(render(checker, local([0, 0, 0, 0], [0, 0, 0, 0])));
    out.checkerSoft = spread(render(checker, local([0, 0, 0, -1], [0, 0, 0, 0])));
    out.checkerSharp = spread(render(checker, local([0, 0, 0, 1], [0, 0, 0, 0])));
    out.checkerNoise = spread(render(checker, local([0, 0, 0, 0], [0, 0, 1, 0])));
    // The same whole-photo mask grading its midtones red (hue 0, full intensity), then off again.
    const graded = (on) => () => {
      local([0, 0, 0, 0], [0, 0, 0, 0])();
      const g = new Float32Array(96); if (on) { g[4] = 0; g[5] = 1; g[6] = 0; }
      gl.uniform4fv(L('uLocGrade'), g);
    };
    out.localGrade = px(render(mid, graded(true)), 8, 8);
    out.localNoGrade = px(render(mid, graded(false)), 8, 8);
    // Off the mask (count 0) the grading does nothing.
    out.localGradeOff = px(render(mid, () => { graded(true)(); gl.uniform1i(L('uMaskCount'), 0); }), 8, 8);
    gl.uniform4fv(L('uLocGrade'), new Float32Array(96));
    gl.uniform1i(L('uMaskCount'), 0);
    // HDR: a flat gray photo pushed 2 stops past white, then a white one lifted by HDR highlights.
    const light = image(() => [200, 200, 200]);
    const white = image(() => [255, 255, 255]);
    const gray100 = image(() => [100, 100, 100]);
    const hdr = (on, lift, exposure, gainOut) => () => {
      gl.uniform1i(L('uHdrOn'), on); gl.uniform1f(L('uHdrHeadroom'), 2); gl.uniform1f(L('uHdrLift'), lift);
      gl.uniform1f(L('uExposure'), exposure); gl.uniform1i(L('uHdrOut'), gainOut);
    };
    out.hdrOffGain = px(render(light, hdr(0, 0, 2, 1)), 8, 8);
    out.hdrOffSdr = px(render(light, hdr(0, 0, 2, 0)), 8, 8);
    out.hdrPushedSdr = px(render(light, hdr(1, 0, 2, 0)), 8, 8);
    out.hdrPushedGain = px(render(light, hdr(1, 0, 2, 1)), 8, 8);
    out.hdrMidSdr = px(render(gray100, hdr(1, 0, 0, 0)), 8, 8);
    out.hdrMidGain = px(render(gray100, hdr(1, 1, 0, 1)), 8, 8);
    out.hdrWhiteGain = px(render(white, hdr(1, 0.5, 0, 1)), 8, 8);
    out.hdrWhiteGainNoLift = px(render(white, hdr(1, 0, 0, 1)), 8, 8);
    gl.uniform1i(L('uHdrOn'), 0); gl.uniform1i(L('uHdrOut'), 0); gl.uniform1f(L('uExposure'), 0);
    // Color mix: a sky blue halfway between Aqua and Blue (hue about 211), then pure blue.
    const sky = image(() => [100, 160, 230]);
    const pureBlue = image(() => [40, 40, 220]);
    const hsl = (bands) => () => {
      const v = new Float32Array(24); for (const [band, sat] of bands) v[band * 3 + 1] = sat;
      gl.uniform1f(L('uHslOn'), 1); gl.uniform3fv(L('uHsl'), v);
    };
    out.skyNone = px(render(sky), 8, 8);
    out.skyBlueAqua = px(render(sky, hsl([[4, -1], [5, -1]])), 8, 8);
    out.skyBlue = px(render(sky, hsl([[5, -1]])), 8, 8);
    out.blueBlue = px(render(pureBlue, hsl([[5, -1]])), 8, 8);
    out.blueGreen = px(render(pureBlue, hsl([[3, -1]])), 8, 8);
    gl.uniform1f(L('uHslOn'), 0);
    out.glError = gl.getError();
    return out;
  }, shaders);
  console.log(JSON.stringify(res));
  await browser.close();
  const gray = (p) => Math.max(...p) - Math.min(...p) <= 2;
  const same = (a, b) => a.every((v, i) => Math.abs(v - b[i]) <= 2);
  const checks = {
    'point color desaturates the picked color': gray(res.pointDesat[0]),
    'point color leaves other colors': same(res.pointDesat[1], res.base[1]),
    'show range keeps the picked color': same(res.showRange[0], res.base[0]),
    'show range grays the rest': gray(res.showRange[1]),
    'defringe clears a fringe on an edge': gray(res.defringe[0]),
    'defringe keeps flat purple': same(res.defringe[1], res.noDefringe[1]),
    'manual purple defringe clears a fringe on an edge': gray(res.manualPurple[0]),
    'manual purple defringe keeps flat purple': same(res.manualPurple[1], res.noDefringe[1]),
    'manual green defringe leaves a purple fringe': same(res.manualGreenOnly, res.noDefringe[0]),
    'manual green defringe clears a yellow-green fringe with the default range': !gray(res.greenFringeBefore) && gray(res.manualGreen),
    'automatic defringe clears a yellow-green fringe': !gray(res.greenFringeBefore) && gray(res.autoGreen),
    'automatic defringe clears a three-pixel yellow-green fringe': gray(res.autoWideGreen),
    'automatic defringe keeps flat green': same(res.autoFlatGreen[1], res.autoFlatGreen[0]),
    'automatic defringe keeps textured leaves': same(res.autoLeaves[1], res.autoLeaves[0]) && same(res.autoLeaves[3], res.autoLeaves[2]),
    'manual defringe leaves hues outside its range': same(res.manualOutsideRange, res.noDefringe[0]),
    'backdrop keeps the subject': same(res.backdrop[0], res.base[0]),
    'backdrop fills outside the subject, top': same(res.backdrop[1], [220, 30, 30]),
    'backdrop fills outside the subject, bottom': same(res.backdrop[2], [30, 200, 60]),
    'moved backdrop leaves black where it no longer covers': same(res.movedBackdrop[0], [0, 0, 0]),
    'moved backdrop shifts down': same(res.movedBackdrop[1], [220, 30, 30]),
    'HDR off: no gain map': same(res.hdrOffGain, [0, 0, 0]),
    'HDR on: mid tones keep their SDR value': same(res.hdrMidSdr, [100, 100, 100]),
    'HDR on: no lift for mid tones': same(res.hdrMidGain, [0, 0, 0]),
    'HDR on: SDR rolls off instead of clipping': res.hdrPushedSdr[0] >= 250 && res.hdrOffSdr[0] === 255,
    // 200/255 is 0.578 linear, 2.31 after +2 EV: about 1.2 stops above the rolled-off SDR white.
    'HDR on: light past white becomes gain': Math.abs(res.hdrPushedGain[0] - 0.6 * 255) <= 8,
    'HDR highlights lift white into the HDR range': Math.abs(res.hdrWhiteGain[0] - 0.53 * 255) <= 8,
    'HDR without lift leaves white almost as it is': res.hdrWhiteGainNoLift[0] <= 15,
    'mask whites brighten': res.localWhites[0] > res.localNone[0] + 5,
    'mask blacks darken': res.localBlacks[0] < res.localNone[0] - 5,
    'mask curve applies its own curve': Math.abs(res.localCurve[0] - (255 - res.localNone[0])) <= 3,
    'mask vibrance adds color': (Math.max(...res.dullVibrance) - Math.min(...res.dullVibrance)) > (Math.max(...res.dullNone) - Math.min(...res.dullNone)) + 5,
    'mask negative sharpness softens': res.checkerSoft < res.checkerNone - 10,
    'mask sharpness sharpens': res.checkerSharp > res.checkerNone + 10,
    'mask noise smooths': res.checkerNoise < res.checkerNone - 10,
    'mask grading tints the midtones': res.localGrade[0] > res.localGrade[2] + 20 && Math.abs(res.localGrade[1] - res.localNoGrade[1]) < 40,
    'neutral mask grading changes nothing': same(res.localNoGrade, res.localNone),
    'grading of no mask changes nothing': same(res.localGradeOff, res.localNone),
    'color mix: Aqua and Blue at -100 gray a sky blue': gray(res.skyBlueAqua),
    'color mix: Blue at -100 takes at least half the color of a sky blue': (Math.max(...res.skyBlue) - Math.min(...res.skyBlue)) <= (Math.max(...res.skyNone) - Math.min(...res.skyNone)) / 2,
    'color mix: Blue at -100 grays pure blue': gray(res.blueBlue),
    'color mix: Green leaves pure blue': same(res.blueGreen, [40, 40, 220]),
    'no GL error': res.glError === 0,
  };
  let failed = 0;
  for (const [name, ok] of Object.entries(checks)) { console.log((ok ? 'ok   ' : 'FAIL ') + name); if (!ok) failed++; }
  process.exit(failed ? 1 : 0);
})();
