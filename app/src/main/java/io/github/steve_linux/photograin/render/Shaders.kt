// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

/**
 * GLSL ES 3.00 sources of the rendering pipeline.
 *
 * Coordinates: offscreen buffers store the image top row first (row 0 at GL's bottom),
 * which matches how bitmaps are uploaded and read back. Only drawing to the screen flips Y.
 */
object Shaders {
    /** Draws a quad over [uDst] (clip space) and interpolates [uSrc] (origin.xy, size.zw) into vCoord. */
    const val VERTEX = """#version 300 es
layout(location = 0) in vec2 aPos;
uniform vec4 uDst;
uniform vec4 uSrc;
out vec2 vCoord;
void main() {
    gl_Position = vec4(mix(uDst.xy, uDst.zw, aPos), 0.0, 1.0);
    vCoord = uSrc.xy + aPos * uSrc.zw;
}
"""

    private const val LENS = """
uniform bool uLensOn;
uniform vec3 uLensAxes;
uniform vec4 uLensDist;
uniform float uLensDist4;
// Fisheye straightening: x is the projection (0 rectilinear, see LensProjection), y the focal length.
uniform vec2 uLensFish;

vec2 lensPoint(vec2 uv) {
    vec2 d = (uv - 0.5) * uLensAxes.z;
    float r = length(d * uLensAxes.xy);
    float p = r;
    if (uLensFish.x > 0.5 && r > 1e-6) {
        float f = uLensFish.y;
        float t = atan(r / f);
        int kind = int(uLensFish.x + 0.5);
        if (kind == 1) p = f * t;
        else if (kind == 2) p = 2.0 * f * sin(0.5 * t);
        else if (kind == 3) p = 2.0 * f * tan(0.5 * t);
        else if (kind == 4) p = f * sin(t);
        else p = 1.47 * f * sin(0.713 * t);
    }
    float gain = (((uLensDist4 * p + uLensDist.w) * p + uLensDist.z) * p + uLensDist.y) * p + uLensDist.x;
    if (r > 1e-6) gain *= p / r;
    return d * gain + 0.5;
}
"""

    /** Resamples the source through the geometry transform (projective); vCoord is in output pixels. */
    const val GEOMETRY = """#version 300 es
precision highp float;
uniform sampler2D uTex;
uniform mat3 uM;
uniform vec2 uTexSize;
uniform bool uCubic;
uniform vec4 uLensRegion;
uniform vec3 uLensRed;
uniform vec3 uLensBlue;
uniform vec4 uLensVignette;
$LENS
in vec2 vCoord;
out vec4 oColor;

// Catmull-Rom with 9 bilinear taps: sharper than bilinear when enlarging, without its blur.
vec3 catmullRom(vec2 uv) {
    vec2 pos = uv * uTexSize;
    vec2 p1 = floor(pos - 0.5) + 0.5;
    vec2 f = pos - p1;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 t0 = (p1 - 1.0) / uTexSize;
    vec2 t3 = (p1 + 2.0) / uTexSize;
    vec2 t12 = (p1 + w2 / w12) / uTexSize;
    vec3 c = vec3(0.0);
    c += textureLod(uTex, vec2(t0.x, t0.y), 0.0).rgb * w0.x * w0.y;
    c += textureLod(uTex, vec2(t12.x, t0.y), 0.0).rgb * w12.x * w0.y;
    c += textureLod(uTex, vec2(t3.x, t0.y), 0.0).rgb * w3.x * w0.y;
    c += textureLod(uTex, vec2(t0.x, t12.y), 0.0).rgb * w0.x * w12.y;
    c += textureLod(uTex, vec2(t12.x, t12.y), 0.0).rgb * w12.x * w12.y;
    c += textureLod(uTex, vec2(t3.x, t12.y), 0.0).rgb * w3.x * w12.y;
    c += textureLod(uTex, vec2(t0.x, t3.y), 0.0).rgb * w0.x * w3.y;
    c += textureLod(uTex, vec2(t12.x, t3.y), 0.0).rgb * w12.x * w3.y;
    c += textureLod(uTex, vec2(t3.x, t3.y), 0.0).rgb * w3.x * w3.y;
    return clamp(c, 0.0, 1.0);
}

vec3 sampleImage(vec2 uv) {
    return uCubic ? catmullRom(uv) : texture(uTex, uv).rgb;
}

vec2 tileUv(vec2 fullUv) {
    return clamp((clamp(fullUv, 0.0, 1.0) - uLensRegion.xy) / uLensRegion.zw, 0.0, 1.0);
}

vec3 correctedColor(vec2 uv) {
    vec2 green = lensPoint(uv);
    vec2 d = green - 0.5;
    float r = length(d * uLensAxes.xy);
    vec3 basis = vec3(1.0, r, r*r);
    vec3 c = sampleImage(tileUv(green));
    if (uLensRed != vec3(1.0, 0.0, 0.0)) c.r = sampleImage(tileUv(0.5 + d * dot(uLensRed, basis))).r;
    if (uLensBlue != vec3(1.0, 0.0, 0.0)) c.b = sampleImage(tileUv(0.5 + d * dot(uLensBlue, basis))).b;
    if (uLensVignette.xyz != vec3(0.0)) {
        // The PA vignetting model measures attenuation in linear light at the source radius.
        float v = r * uLensVignette.w;
        float v2 = v * v;
        float falloff = 1.0 + dot(uLensVignette.xyz, vec3(v2, v2*v2, v2*v2*v2));
        vec3 linear = mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
        linear = clamp(linear / max(falloff, 0.25), 0.0, 1.0);
        c = mix(linear * 12.92, 1.055 * pow(linear, vec3(1.0/2.4)) - 0.055, step(vec3(0.0031308), linear));
    }
    return c;
}

void main() {
    vec3 hm = uM * vec3(vCoord, 1.0);
    vec2 uv = hm.xy / hm.z;
    vec2 inside = step(vec2(-0.0005), uv) * step(uv, vec2(1.0005));
    vec2 st = clamp(uv, 0.0, 1.0);
    vec3 c = uLensOn ? correctedColor(st) : sampleImage(st);
    // The photo's own transparency (a PNG) goes on with the colors, which the texture holds
    // premultiplied by it; it used to be dropped, so transparent areas turned black.
    float alpha = texture(uTex, uLensOn ? tileUv(lensPoint(st)) : st).a;
    oColor = vec4(c, inside.x * inside.y * alpha);
}
"""

    /** One direction of a separable Gaussian; uLod lets the first pass downsample via mipmaps. */
    const val BLUR = """#version 300 es
precision highp float;
uniform sampler2D uTex;
uniform vec2 uStep;
uniform float uLod;
uniform float uSigma;
in vec2 vCoord;
out vec4 oColor;
void main() {
    vec4 acc = vec4(0.0);
    float wsum = 0.0;
    for (int i = -12; i <= 12; i++) {
        float x = float(i);
        float w = exp(-x * x / (2.0 * uSigma * uSigma));
        acc += w * textureLod(uTex, vCoord + uStep * x, uLod);
        wsum += w;
    }
    oColor = acc / wsum;
}
"""

    /**
     * The bright parts that glow, at half size: each output texel averages a 2x2 block of the
     * geometry texture after keeping, from each pixel, only the light above the threshold, so a
     * small bright light still glows rather than being averaged away first. Writes linear light,
     * or sRGB-encoded values when the target has only 8 bits ([uEncode]).
     */
    const val GLOW_BRIGHT = """#version 300 es
precision highp float;
uniform sampler2D uTex;
uniform ivec2 uSize;
uniform vec2 uKnee;
uniform vec3 uLuma;
uniform bool uEncode;
in vec2 vCoord;
out vec4 oColor;

vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}

vec3 toSrgb(vec3 c) {
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0/2.4)) - 0.055, step(vec3(0.0031308), c));
}

void main() {
    ivec2 base = ivec2(floor(gl_FragCoord.xy)) * 2;
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 4; i++) {
        ivec2 p = min(base + ivec2(i & 1, i >> 1), uSize - 1);
        vec4 c = texelFetch(uTex, p, 0);
        float w = smoothstep(uKnee.x, uKnee.x + uKnee.y, dot(c.rgb, uLuma));
        // Areas outside the photo (alpha 0) give no light.
        acc += toLinear(clamp(c.rgb, 0.0, 1.0)) * w * c.a;
    }
    acc *= 0.25;
    oColor = vec4(uEncode ? toSrgb(acc) : acc, 1.0);
}
"""

    /** All global adjustments. vCoord is the UV in the geometry texture. */
    const val COLOR = """#version 300 es
precision highp float;
// Mipmapped. Read it only with textureLod at gGeoLod: the filters that read it run in branches
// that differ from pixel to pixel (a mask's sharpening or noise reduction), where texture() picks
// a level from undefined derivatives and samples the wrong mip, leaving colored dots on edges.
uniform sampler2D uGeo;
// Mip level of uGeo for this pixel, set at the start of main().
float gGeoLod = 0.0;
uniform sampler2D uBlur;
// The blurred bright parts (see GLOW_BRIGHT), their strength, and whether they are sRGB-encoded.
uniform sampler2D uGlowTex;
uniform float uGlow;
uniform bool uGlowEncoded;
// The halation: the strong lights blurred as for the glow (encoded the same way), and its strength.
uniform sampler2D uHalTex;
uniform float uHalation;
// Motion and zoom blur: the motion streak (in units of the long edge, y down) and the zoom's
// center (0..1 of the output) with its streak per unit of distance from it.
uniform bool uStreakOn;
uniform vec2 uMotion;
uniform vec3 uZoom;
// Light rays: where the light is (xy, 0..1 of the output), how much of the way to it each pixel
// gathers from (z) and their strength (w). They gather from uRaysTex, mipmapped and of
// uRaysTexSize pixels: the whole photo when uRaysOverview, else the geometry texture (uGeo).
uniform bool uRaysOn;
uniform vec4 uRays;
uniform sampler2D uRaysTex;
uniform bool uRaysOverview;
uniform vec2 uRaysTexSize;
// The depth of the photo over the source (0 farthest .. 1 nearest), read through uPosToSrc,
// when the fog or the added light needs it and it is known.
uniform bool uDepthOn;
uniform mediump sampler2D uDepth;
// Fog: strength (x) and the farness (0 nearest .. 1 farthest) where it starts (y); its color.
uniform vec2 uFog;
uniform vec3 uFogColor;
// Added light: where it is (xy, 0..1 of the output), its strength (z) and reach (w, in long
// edges); its color as linear gains.
uniform vec4 uRelight;
uniform vec3 uRelightColor;
uniform vec2 uGeoTexel;
// Maps vCoord to the position in the whole output image (0..1): xy + vCoord * zw.
uniform vec4 uImgMap;
// Output width and height divided by its long edge.
uniform vec2 uAspect;
// Long edge of the output at the resolution being rendered (preview or export).
uniform float uLongEdgePx;

uniform vec3 uWb;
// RAW white balance: linear working space to itself, as if developed with other multipliers.
uniform bool uRawWbOn;
uniform mat3 uRawWb;
// Calibration: primaries' hue and saturation (linear matrix) and the green-magenta shadow tint
// (linear gains at full strength in the shadows).
uniform bool uCalibOn;
// Where each primary goes (columns), weighted by how far that channel stands above the others.
uniform mat3 uCalib;
uniform bool uShadowTintOn;
uniform vec3 uShadowTint;
// Profile: a 3D table applied before the tone controls, blended by uProfileAmount (0..2).
uniform highp sampler3D uProfileLut;
uniform bool uProfileOn;
uniform float uProfileAmount;
uniform float uProfileScale;
uniform float uProfileOffset;
uniform bool uProfileConvert;
uniform float uExposure;
uniform float uContrast;
uniform float uHighlights;
uniform float uShadows;
uniform float uWhites;
uniform float uBlacks;
uniform float uVibrance;
uniform float uSaturation;
uniform float uSharpness;
uniform float uSharpnessRadius;
uniform float uSharpnessMasking;
uniform float uTextureAmount;
uniform float uClarity;
uniform float uDehaze;
uniform float uVignette;
// Midpoint, feather, roundness, and highlight protection.
uniform vec4 uVignetteShape;
uniform float uGrain;
uniform float uGrainCell;
// Grain roughness: weights of the 2nd and 3rd octaves, speck exponent, clumping (ShaderParams.grainShape).
uniform vec4 uGrainShape;
uniform bool uDefringe;
// The automatic removal of the "Remove chromatic aberration" switch.
uniform bool uDefringeAuto;
// Manual removal: hue range low, high (degrees) and amount (0..1), for purple and for green.
uniform vec4 uFringePurple;
uniform vec4 uFringeGreen;
uniform float uLumaNr;
uniform float uChromaNr;
// Color moiré removal, 0..1; uMoireOn when it or any mask's (uLocMoire) is above 0.
uniform float uMoire;
uniform bool uMoireOn;
// 256x1 lookup: channel c at input i = curve_c(master(i)).
uniform sampler2D uCurve;
uniform float uCurvesOn;
// Per band: hue shift, saturation, luminance (-1..1).
uniform vec3 uHsl[8];
uniform float uHslOn;
// Point colors: sample (hue, saturation, value, range) and shift (hue in turns, saturation, luminance).
uniform int uPointCount;
uniform vec4 uPointSample[8];
uniform vec3 uPointShift[8];
// Packed index of the point whose range is shown (the rest of the photo in gray), or -1.
uniform int uPointShow;
uniform bool uMonochrome;
uniform vec4 uMonoLow;
uniform vec4 uMonoHigh;
uniform bool uGradeOn;
uniform vec3 uGrade[3];
uniform float uGradeBalance;
// Creative 3D LUT (.cube), sampled at texel centers: coord = v * uLutScale + uLutOffset.
uniform highp sampler3D uLut;
uniform float uLutOn;
uniform float uLutAmount;
uniform float uLutScale;
uniform float uLutOffset;
// LUTs are made for sRGB: working-space linear <-> sRGB linear around the lookup.
uniform float uLutConvert;
uniform mat3 uToSrgb;
uniform mat3 uFromSrgb;

// Working-space linear -> output linear, then the output transfer curve (gamma 0 = sRGB curve).
uniform float uOutConvert;
uniform mat3 uOutM;
uniform float uOutGamma;
// Luminance weights of the working space.
uniform vec3 uLuma;

// Local adjustments. uPosToSrc maps the output position (0..1) to the source (0..1); multiplying
// by uSrcAspect (width and height over the long edge) gives units where circles stay round.
uniform int uMaskCount;
uniform mat3 uPosToSrc;
$LENS
uniform vec2 uSrcAspect;
// Linear: start xy, end zw. Radial: center xy, radii zw (in long-edge units).
uniform vec4 uMaskGeo[8];
// Type (0 linear, 1 radial, 2 brush, 3 whole photo), angle (brush: layer of uBrush), feather, invert.
uniform vec4 uMaskOpt[8];
// Range: type (0 none, 1 luminance, 2 color), then low, high, smooth or hue, hue tolerance,
// saturation (negative: any).
uniform vec4 uMaskRange[8];
// Painted brush masks over the whole source, one layer per mask (see BrushRaster).
uniform mediump sampler2DArray uBrush;
// Exposure, contrast, highlights, shadows.
uniform vec4 uLocA[8];
// Temperature, tint, saturation, clarity.
uniform vec4 uLocB[8];
// Whites, blacks, vibrance, sharpness (below 0 softens).
uniform vec4 uLocC[8];
// Texture, dehaze, noise, and 1 when the mask's curve applies.
uniform vec4 uLocEffects[8];
// One 256-texel row per mask index: its curves, as uCurve (see ShaderParams.maskCurvesLut).
uniform sampler2D uLocCurves;
// Lens blur, 0..1, of each mask; uLensBlurOn when any is above 0.
uniform float uLocBlur[8];
// Color moiré removal of each mask, -1..1, added to uMoire.
uniform float uLocMoire[8];
// Color grading of each mask: shadows, midtones and highlights of mask i at 3i, 3i+1, 3i+2,
// each hue (turns), intensity, luminance as uGrade in xyz; the balance is the w of 3i.
uniform vec4 uLocGrade[24];
uniform bool uLensBlurOn;
// Index of the mask to tint red on screen, or -1.
uniform int uShowMask;
// Index of the mask that cuts the photo out, or -1. Outside it the photo becomes uCutoutFill.rgb
// (working space, sRGB curve) when uCutoutFill.a is 1, or transparent when it is 0.
uniform int uCutout;
uniform vec4 uCutoutFill;
// A picture behind the cutout instead: sampled at uBackdropUv * pos, which fills the frame like
// "cover" before the picture is moved, and turned from sRGB into the working space by uBackdropM.
// Where a moved picture leaves the frame uncovered it is black.
uniform bool uBackdropOn;
uniform sampler2D uBackdrop;
uniform mat3 uBackdropUv;
uniform bool uBackdropConvert;
uniform mat3 uBackdropM;

// Pixels left of this x (0..1 in the output) show the original. -1 disables comparison.
uniform float uCompare;
// 1.0 composites over uBg (screen); 0.0 writes the color with the geometry alpha (export).
uniform float uComposite;
uniform bool uHistogramSample;
uniform bool uShowClipping;
uniform vec3 uBg;
// HDR editing (see model/Hdr.kt): light above SDR white is kept, up to uHdrHeadroom stops, as a
// gain over the SDR picture; uHdrLift lifts the brightest SDR areas into that range.
uniform bool uHdrOn;
uniform float uHdrHeadroom;
uniform float uHdrLift;
// 0 writes the SDR picture; 1 writes the gain map instead: stops of gain / uHdrHeadroom, in gray.
uniform int uHdrOut;

in vec2 vCoord;
out vec4 oColor;

#define LUMA uLuma

vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}

vec3 toSrgb(vec3 c) {
    c = max(c, 0.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

vec3 contrastCurve(vec3 v, float k) {
    float e = exp2(k);
    vec3 lo = 0.5 * pow(2.0 * v, vec3(e));
    vec3 hi = 1.0 - 0.5 * pow(2.0 - 2.0 * v, vec3(e));
    return mix(lo, hi, step(0.5, v));
}

float hash(vec2 p) {
    p = fract(p * vec2(0.1031, 0.1030));
    p += dot(p, p.yx + 33.33);
    return fract((p.x + p.y) * p.x);
}

float valueNoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash(i);
    float b = hash(i + vec2(1.0, 0.0));
    float c = hash(i + vec2(0.0, 1.0));
    float d = hash(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

const float BAND_HUE[8] = float[8](0.0, 30.0, 60.0, 120.0, 180.0, 240.0, 270.0, 300.0);

vec3 rgbToHsv(vec3 c) {
    vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
    vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
    vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
    float d = q.x - min(q.w, q.y);
    float e = 1.0e-10;
    return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
}

vec3 hsvToRgb(vec3 c) {
    vec3 p = abs(fract(c.xxx + vec3(1.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0);
    return c.z * mix(vec3(1.0), clamp(p - 1.0, 0.0, 1.0), c.y);
}

float bandWeight(float hue, int i) {
    float d = abs(mod(hue - BAND_HUE[i] + 180.0, 360.0) - 180.0);
    float w = max(0.0, 1.0 - d / 45.0);
    return w * w;
}

float mixMonochrome(float gray, vec3 source) {
    float chroma = max(source.r, max(source.g, source.b)) - min(source.r, min(source.g, source.b));
    if (chroma <= 0.01) return gray;
    float hue = rgbToHsv(source).x * 360.0;
    float amount = 0.0;
    float total = 0.0;
    for (int i = 0; i < 8; i++) {
        float w = bandWeight(hue, i);
        float value = i < 4 ? uMonoLow[i] : uMonoHigh[i - 4];
        amount += w * value;
        total += w;
    }
    amount = 0.65 * amount / total * smoothstep(0.01, 0.25, chroma);
    return mix(gray, step(0.0, amount), abs(amount));
}

// Share of band i in a hue: 1 at the band's own hue, easing to 0 at its neighbours' hues, so the
// shares of the two bands around any hue add up to 1. With bandWeight a sky blue halfway between
// Aqua and Blue (about 210 degrees) got only 11% of each band, and both at -100 barely moved it.
float hslBandWeight(float hue, int i) {
    float before = BAND_HUE[(i + 7) % 8];
    float after = BAND_HUE[(i + 1) % 8];
    float d = mod(hue - BAND_HUE[i] + 180.0, 360.0) - 180.0;
    float span = d < 0.0 ? mod(BAND_HUE[i] - before + 360.0, 360.0) : mod(after - BAND_HUE[i] + 360.0, 360.0);
    float w = clamp(1.0 - abs(d) / span, 0.0, 1.0);
    return w * w * (3.0 - 2.0 * w);
}

vec3 applyHsl(vec3 v) {
    vec3 hsv = rgbToHsv(v);
    float h = hsv.x * 360.0;
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 8; i++) acc += hslBandWeight(h, i) * uHsl[i];
    hsv.x = fract(hsv.x + acc.x * 30.0 / 360.0 + 1.0);
    hsv.y = clamp(hsv.y * (1.0 + acc.y), 0.0, 1.0);
    // Luminance only moves colored pixels; grays have no hue to belong to.
    hsv.z = clamp(hsv.z * exp2(acc.z * 0.8 * hsv.y), 0.0, 1.0);
    return hsvToRgb(hsv);
}

// Same as PointColor.weight, on the source pixel's HSV.
float pointColorWeight(vec4 p, vec3 hsv) {
    float k = clamp(p.w, 0.0, 1.0);
    float dh = abs(hsv.x - p.x);
    dh = min(dh, 1.0 - dh);
    float th = 0.025 + 0.11 * k;
    float ts = 0.12 + 0.45 * k;
    float tv = 0.18 + 0.55 * k;
    float wh = 1.0 - smoothstep(th, th * 1.8 + 0.01, dh);
    float ws = 1.0 - smoothstep(ts, ts + 0.15, abs(hsv.y - p.y));
    float wv = 1.0 - smoothstep(tv, tv + 0.15, abs(hsv.z - p.z));
    return wh * ws * wv * smoothstep(0.04, 0.12, hsv.y);
}

// Matches on the untouched source, so the color picked stays selected whatever else changes.
vec3 applyPointColors(vec3 v, vec3 sourceHsv) {
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 8; i++) {
        if (i >= uPointCount) break;
        acc += pointColorWeight(uPointSample[i], sourceHsv) * uPointShift[i];
    }
    if (acc == vec3(0.0)) return v;
    vec3 hsv = rgbToHsv(v);
    hsv.x = fract(hsv.x + acc.x + 1.0);
    vec3 c = hsvToRgb(hsv);
    // Saturation keeps luminance, so a color fading to gray does not light up.
    float y = dot(c, LUMA);
    c = mix(vec3(y), c, max(0.0, 1.0 + acc.y));
    return clamp(c * exp2(acc.z * 0.8), 0.0, 1.0);
}

// Color grading of [tones] (shadows, midtones, highlights as uGrade) with [balance].
vec3 applyGrade(vec3 v, vec3 tones[3], float balance) {
    float luma = dot(v, LUMA);
    float tone = luma + balance * 0.2;
    float shadows = 1.0 - smoothstep(0.10, 0.50, tone);
    float highlights = smoothstep(0.50, 0.90, tone);
    vec3 weights = vec3(shadows, 1.0 - shadows - highlights, highlights);
    vec3 tint = vec3(0.0);
    float luminance = 0.0;
    for (int i = 0; i < 3; i++) {
        vec3 settings = tones[i];
        vec3 hue = hsvToRgb(vec3(settings.x, 1.0, 1.0));
        tint += weights[i] * settings.y * (hue - dot(hue, LUMA));
        luminance += weights[i] * settings.z;
    }
    // Grade the existing colors without shifting luma. Fade chroma at pure black and white.
    float headroom = min(luma, 1.0 - luma);
    vec3 delta = tint * headroom;
    // Fit the tint into the RGB gamut while preserving its direction and luma.
    vec3 room = mix(v, 1.0 - v, step(vec3(0.0), delta));
    vec3 limit = mix(vec3(1.0), room / max(abs(delta), vec3(1e-6)), step(vec3(1e-6), abs(delta)));
    v += delta * min(1.0, min(limit.r, min(limit.g, limit.b)));
    // Adjust luminance with a smooth move toward black or white.
    return mix(v, vec3(luminance > 0.0 ? 1.0 : 0.0), abs(luminance) * 0.5);
}

vec3 applyCurves(vec3 v) {
    vec3 t = v * (255.0 / 256.0) + 0.5 / 256.0;
    return vec3(
        texture(uCurve, vec2(t.r, 0.5)).r,
        texture(uCurve, vec2(t.g, 0.5)).g,
        texture(uCurve, vec2(t.b, 0.5)).b);
}

// The same lookup in the row of mask [i] of uLocCurves.
vec3 applyMaskCurves(vec3 v, int i) {
    vec3 t = v * (255.0 / 256.0) + 0.5 / 256.0;
    float row = (float(i) + 0.5) / 8.0;
    return vec3(
        texture(uLocCurves, vec2(t.r, row)).r,
        texture(uLocCurves, vec2(t.g, row)).g,
        texture(uLocCurves, vec2(t.b, row)).b);
}

// Edge-preserving luminance smoothing (5x5 bilateral) and chroma smoothing (5x5 Gaussian).
vec3 denoise(vec3 s, float lumaNr, float chromaNr) {
    float ls = dot(s, LUMA);
    float sigmaR = 0.02 + 0.12 * lumaNr;
    vec3 accL = vec3(0.0);
    float wL = 0.0;
    vec3 accC = vec3(0.0);
    float wC = 0.0;
    for (int y = -2; y <= 2; y++) {
        for (int x = -2; x <= 2; x++) {
            vec3 n = textureLod(uGeo, vCoord + vec2(float(x), float(y)) * uGeoTexel, gGeoLod).rgb;
            float ln = dot(n, LUMA);
            float ws = exp(-float(x * x + y * y) / 4.5);
            float wr = exp(-(ln - ls) * (ln - ls) / (2.0 * sigmaR * sigmaR));
            accL += ws * wr * n;
            wL += ws * wr;
            accC += ws * (n - ln);
            wC += ws;
        }
    }
    vec3 o = mix(s, accL / wL, lumaNr);
    float lo = dot(o, LUMA);
    return clamp(lo + mix(o - lo, accC / wC, chromaNr), 0.0, 1.0);
}

// Gaussian 5x5 blur scaled with the output, so a mask softens alike in preview and export.
vec3 soften(vec3 s) {
    vec2 r = uGeoTexel * max(1.0, 0.001 * uLongEdgePx);
    vec3 acc = vec3(0.0);
    float total = 0.0;
    for (int y = -2; y <= 2; y++) {
        for (int x = -2; x <= 2; x++) {
            float w = exp(-float(x * x + y * y) / 4.5);
            acc += w * textureLod(uGeo, vCoord + vec2(float(x), float(y)) * r, gGeoLod).rgb;
            total += w;
        }
    }
    return acc / total;
}

// Color moiré: fine patterns (fabrics, screens, roof tiles) beating against the sensor grid
// leave false-color stripes and rings. The color of the neighborhood is averaged over three
// rings of taps with the luminance kept, so the stripes go gray while the detail stays. Taps
// read the mipmap level matching their spacing, so every stripe in between counts and the
// filter does not alias on the pattern. A tap across a clear brightness step is skipped, so
// real colored edges keep their color; the step is judged at the same mipmap level, where the
// fine luminance pattern of the fabric itself has averaged out. The reach grows with [amount],
// as ShaderParams.moireRadiusFraction.
vec3 removeMoire(vec3 s, float amount) {
    vec2 lo = -uImgMap.xy / uImgMap.zw + 0.5 * uGeoTexel;
    vec2 hi = (vec2(1.0) - uImgMap.xy) / uImgMap.zw - 0.5 * uGeoTexel;
    float ls = dot(s, LUMA);
    float radius = max(1.5, (0.0015 + 0.0065 * amount) * uLongEdgePx);
    float sigma = 0.03 + 0.05 * amount;
    vec3 acc = s - ls;
    float total = 1.0;
    for (int ring = 1; ring <= 3; ring++) {
        float d = radius * float(ring) / 3.0;
        // Taps of a ring are 0.785 d apart.
        float lod = max(0.0, log2(d * 0.785398));
        float lc = dot(textureLod(uGeo, vCoord, lod).rgb, LUMA);
        float ws = exp(-1.2 * float(ring * ring) / 9.0);
        for (int k = 0; k < 8; k++) {
            float a = (float(k) + 0.5 * float(ring - 1)) * 0.7853982;
            vec2 uv = clamp(vCoord + vec2(cos(a), sin(a)) * d * uGeoTexel, lo, hi);
            vec4 t = textureLod(uGeo, uv, lod);
            if (t.a <= 0.001) continue;
            float ln = dot(t.rgb, LUMA);
            float dl = ln - lc;
            float w = ws * t.a * exp(-dl * dl / (2.0 * sigma * sigma));
            acc += w * (t.rgb - ln);
            total += w;
        }
    }
    return clamp(ls + mix(s - ls, acc / total, amount), 0.0, 1.0);
}

// Stops of gain from the SDR picture to the HDR one at this pixel, set by process().
float gHdrStops = 0.0;

// Same as Hdr.shoulder: unchanged up to the knee, then rolls off into 1 instead of clipping.
vec3 hdrShoulder(vec3 x) {
    const float KNEE = 0.9;
    vec3 rolled = KNEE + (1.0 - KNEE) * tanh((x - KNEE) / (1.0 - KNEE));
    return mix(x, rolled, step(KNEE, x));
}

// Same as Hdr.stops.
float hdrStops(float hdrLinear, float sdrLinear, float encodedLuma) {
    float kept = max(0.0, log2(max(hdrLinear, 1e-5) / max(sdrLinear, 1e-5)));
    float bright = smoothstep(0.55, 1.0, encodedLuma);
    return clamp(kept + uHdrLift * uHdrHeadroom * bright * bright, 0.0, uHdrHeadroom);
}

// Same as ShaderParams.whiteBalanceGains.
vec3 wbGains(float temp, float tint) {
    vec3 g = vec3(1.0 + 0.35 * temp, 1.0 - 0.25 * tint, 1.0 - 0.35 * temp);
    return g / dot(g, vec3(0.2126, 0.7152, 0.0722));
}

// Same as MaskRange.weight, on the pixel before any adjustment.
float rangeWeight(vec4 r, vec3 s) {
    if (r.x < 0.5) return 1.0;
    if (r.x < 1.5) {
        float l = dot(s, LUMA);
        float e = max(r.w, 0.001) * 0.25;
        return smoothstep(r.y - e, r.y + e, l) * (1.0 - smoothstep(r.z - e, r.z + e, l));
    }
    float mx = max(s.r, max(s.g, s.b));
    float mn = min(s.r, min(s.g, s.b));
    float c = mx - mn;
    float sat = mx > 0.0 ? c / mx : 0.0;
    float h = 0.0;
    if (c > 0.0) {
        if (mx == s.r) h = mod((s.g - s.b) / c, 6.0);
        else if (mx == s.g) h = (s.b - s.r) / c + 2.0;
        else h = (s.r - s.g) / c + 4.0;
        h /= 6.0;
    }
    float d = abs(h - r.y);
    d = min(d, 1.0 - d);
    float satMatch = 1.0;
    if (r.w >= 0.0) {
        // Same as MaskRange.saturationTolerance, from the hue tolerance.
        float ts = 0.05 + 0.6 * (r.z - 0.01) / 0.15;
        satMatch = 1.0 - smoothstep(ts, ts + 0.1, abs(sat - r.w));
    }
    return (1.0 - smoothstep(r.z, r.z + 0.04, d)) * smoothstep(0.06, 0.18, sat) * satMatch;
}

// Same as Mask.weight, narrowed by the mask's range on the pixel [s].
float maskWeight(int i, vec2 pos, vec3 s) {
    vec3 hp = uPosToSrc * vec3(pos, 1.0);
    vec2 source = hp.xy / hp.z;
    if (uLensOn) source = lensPoint(clamp(source, 0.0, 1.0));
    vec2 q = source * uSrcAspect;
    vec4 g = uMaskGeo[i];
    vec4 o = uMaskOpt[i];
    float w;
    if (o.x > 2.5) {
        w = 1.0;
    } else if (o.x > 1.5) {
        vec2 src = clamp(q / uSrcAspect, 0.0, 1.0);
        w = textureLod(uBrush, vec3(src, o.y), 0.0).r;
    } else if (o.x < 0.5) {
        vec2 a = g.xy * uSrcAspect;
        vec2 d = g.zw * uSrcAspect - a;
        float t = dot(q - a, d) / max(dot(d, d), 1e-8);
        w = 1.0 - smoothstep(0.0, 1.0, t);
    } else {
        vec2 d = q - g.xy * uSrcAspect;
        float cs = cos(o.y);
        float sn = sin(o.y);
        vec2 r = vec2(cs * d.x + sn * d.y, -sn * d.x + cs * d.y) / max(g.zw, vec2(1e-5));
        w = 1.0 - smoothstep(1.0 - max(o.z, 0.001), 1.0, length(r));
    }
    w = o.w > 0.5 ? 1.0 - w : w;
    return w * rangeWeight(uMaskRange[i], s);
}

// Largest lens blur radius as a fraction of the long edge, and taps per pixel: the same as
// ShaderParams.LENS_BLUR_FRACTION and LENS_BLUR_TAPS.
const float LENS_BLUR_FRACTION = 0.035;
const int LENS_TAPS = 48;
// How much of the lens blur replaced the pixel: 0 sharp, 1 fully defocused. Detail filters that
// read the unblurred neighbors (denoise, sharpening, texture) fade out as it grows.
float gDefocus = 0.0;

// Lens blur radius in output pixels at [pos], for the pixel [s] before any adjustment.
float lensRadius(vec2 pos, vec3 s) {
    float amount = 0.0;
    for (int i = 0; i < 8; i++) {
        if (i >= uMaskCount) break;
        if (uLocBlur[i] <= 0.0) continue;
        amount += maskWeight(i, pos, s) * uLocBlur[i];
    }
    return min(amount, 1.0) * LENS_BLUR_FRACTION * uLongEdgePx;
}

// Round defocus blur of [radius] output pixels around the current pixel [s]. Taps cover the disc
// on a golden-angle spiral, turned differently for each pixel so no tap pattern shows, and are
// read from the mipmaps, so the cost does not grow with the radius. A tap only counts where its
// own blur reaches this pixel (a gather that behaves like scattering), so sharp pixels never
// smear onto the blurred ones around them: no halo around an in-focus subject. Taps are averaged in linear light with bright ones weighted up, which
// turns small highlights into bokeh discs.
vec3 lensBlur(vec3 s, float radius) {
    vec2 lo = -uImgMap.xy / uImgMap.zw;
    vec2 hi = (vec2(1.0) - uImgMap.xy) / uImgMap.zw;
    // Spacing between neighboring taps; the mip level that fills it avoids gaps between them.
    float spacing = radius * 1.77 / sqrt(float(LENS_TAPS));
    float lod = max(0.0, log2(spacing));
    float turn = hash(gl_FragCoord.xy) * 6.2831853;
    vec3 acc = toLinear(s);
    float total = 1.0;
    for (int k = 0; k < LENS_TAPS; k++) {
        float d = sqrt((float(k) + 0.5) / float(LENS_TAPS)) * radius;
        float a = float(k) * 2.39996323 + turn;
        vec2 uv = vCoord + vec2(cos(a), sin(a)) * d * uGeoTexel;
        // Past the photo's edge there is nothing to gather.
        if (any(lessThan(uv, lo)) || any(greaterThan(uv, hi))) continue;
        vec4 t = textureLod(uGeo, uv, lod);
        // Near the edges the mip levels mix in the transparent surroundings: weigh them by coverage.
        if (t.a <= 0.001) continue;
        vec3 c = t.rgb;
        float reach = lensRadius(uImgMap.xy + uv * uImgMap.zw, c);
        float w = clamp(reach - d + 1.0, 0.0, 1.0) * t.a;
        vec3 lin = toLinear(c);
        w *= 1.0 + 3.0 * smoothstep(0.6, 1.0, max(lin.r, max(lin.g, lin.b)));
        acc += lin * w;
        total += w;
    }
    return toSrgb(acc / total);
}

const int STREAK_TAPS = 32;

// Motion and zoom blur of the pixel [s] at [pos]: the photo averaged in linear light along a
// streak centered on the pixel, the same everywhere for the motion and pointing away from the
// zoom's center, growing with the distance from it. The taps start at a different offset for
// each pixel, so no stepping shows, and are read from the mip level that fills the gaps.
vec3 streakBlur(vec3 s, vec2 pos) {
    vec2 streak = uMotion + (pos - uZoom.xy) * uAspect * uZoom.z;
    vec2 px = streak * uLongEdgePx;
    float len = length(px);
    if (len < 1.0) return s;
    vec2 lo = -uImgMap.xy / uImgMap.zw;
    vec2 hi = (vec2(1.0) - uImgMap.xy) / uImgMap.zw;
    float lod = max(0.0, log2(len / float(STREAK_TAPS)));
    float jitter = hash(gl_FragCoord.xy + 3.7);
    vec3 acc = vec3(0.0);
    float total = 0.0;
    for (int k = 0; k < STREAK_TAPS; k++) {
        float t = (float(k) + jitter) / float(STREAK_TAPS) - 0.5;
        vec2 uv = vCoord + px * t * uGeoTexel;
        // Past the photo's edge there is nothing to gather.
        if (any(lessThan(uv, lo)) || any(greaterThan(uv, hi))) continue;
        vec4 tx = textureLod(uGeo, uv, lod);
        if (tx.a <= 0.001) continue;
        acc += toLinear(tx.rgb) * tx.a;
        total += tx.a;
    }
    return total > 0.0 ? toSrgb(acc / total) : s;
}

const int RAY_TAPS = 40;

// Light rays reaching the pixel at [pos], in linear light before any adjustment: the bright
// parts of the photo on the way from the pixel towards the light, nearer ones weighing more, so
// each bright gap (sky through leaves, a window) casts a beam away from the light and darker
// things in between cast shadows in it. The rays fade with the distance from the light.
vec3 lightRays(vec2 pos) {
    vec2 toLight = (uRays.xy - pos) * uRays.z;
    // Spacing between taps in texels of the texture gathered from, for the mip level that fills it.
    vec2 scale = uRaysOverview ? vec2(1.0) : 1.0 / uImgMap.zw;
    vec2 spacing = abs(toLight * scale) * uRaysTexSize / float(RAY_TAPS);
    float lod = max(0.0, log2(max(max(spacing.x, spacing.y), 1.0)));
    float jitter = hash(gl_FragCoord.xy + 11.3);
    vec3 acc = vec3(0.0);
    for (int k = 0; k < RAY_TAPS; k++) {
        float t = (float(k) + jitter) / float(RAY_TAPS);
        vec2 p = pos + toLight * t;
        vec2 uv = uRaysOverview ? p : (p - uImgMap.xy) / uImgMap.zw;
        if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) continue;
        vec4 tx = textureLod(uRaysTex, uv, lod);
        vec3 lin = toLinear(tx.rgb) * tx.a;
        float near = 1.0 - t;
        float w = smoothstep(0.25, 0.75, dot(lin, LUMA)) * near * near;
        acc += lin * w;
    }
    float dist = length((uRays.xy - pos) * uAspect);
    return acc * (6.0 / float(RAY_TAPS)) / (1.0 + 6.0 * dist * dist);
}

// Depth of the photo (0 farthest .. 1 nearest) at the output position [pos].
float depthAt(vec2 pos) {
    vec3 hp = uPosToSrc * vec3(pos, 1.0);
    vec2 source = hp.xy / hp.z;
    if (uLensOn) source = lensPoint(clamp(source, 0.0, 1.0));
    return textureLod(uDepth, clamp(source, 0.0, 1.0), 0.0).r;
}

// How much depth counts against distance across the photo when the added light falls off: the
// depth model says what is nearer, not by how much, so this is a guess that looks natural.
const float RELIGHT_DEPTH_SCALE = 0.7;

// The added light reaching the pixel at [pos] of depth [d]: a lamp set at the depth of what is
// where it is put, falling off with the distance in the photo and in depth, so it lights the
// subject it is put on and not the background far behind it.
float relightFalloff(vec2 pos, float d) {
    float lightDepth = depthAt(uRelight.xy);
    vec3 toLight = vec3((uRelight.xy - pos) * uAspect, (lightDepth - d) * RELIGHT_DEPTH_SCALE);
    float r = uRelight.w;
    return exp(-dot(toLight, toLight) / (r * r));
}

// Unsharp mask on encoded RGB. The masking slider rejects weak luminance gradients.
vec3 sharpen(vec3 source, float amount) {
    vec2 radius = uGeoTexel * uSharpnessRadius;
    vec3 left = textureLod(uGeo, vCoord - vec2(radius.x, 0.0), gGeoLod).rgb;
    vec3 right = textureLod(uGeo, vCoord + vec2(radius.x, 0.0), gGeoLod).rgb;
    vec3 top = textureLod(uGeo, vCoord - vec2(0.0, radius.y), gGeoLod).rgb;
    vec3 bottom = textureLod(uGeo, vCoord + vec2(0.0, radius.y), gGeoLod).rgb;
    vec3 detail = source - 0.25 * (right + left + bottom + top);
    float weight = 1.0;
    if (uSharpnessMasking > 0.0) {
        vec2 gradient = vec2(dot(right - left, LUMA), dot(bottom - top, LUMA));
        // Normalize for radius so increasing it has less effect on the mask threshold.
        float edge = length(gradient) / max(1.0, uSharpnessRadius);
        float cutoff = 0.10 * uSharpnessMasking;
        weight = mix(1.0, smoothstep(cutoff, 2.0 * cutoff, edge), min(1.0, 4.0 * uSharpnessMasking));
    }
    return clamp(source + detail * amount * 1.5 * weight, 0.0, 1.0);
}

// Binomial 3x3 smoothing at two scales. Subtracting the two responses isolates
// mid-frequency detail and attenuates isolated pixel noise and gradual tone changes.
float textureSample(vec2 offset, vec2 lo, vec2 hi) {
    return dot(textureLod(uGeo, clamp(vCoord + offset, lo, hi), gGeoLod).rgb, LUMA);
}

float textureBlur(float center, vec2 radius, vec2 lo, vec2 hi, out float edge) {
    vec2 x = vec2(radius.x, 0.0);
    vec2 y = vec2(0.0, radius.y);
    float left = textureSample(-x, lo, hi);
    float right = textureSample(x, lo, hi);
    float top = textureSample(-y, lo, hi);
    float bottom = textureSample(y, lo, hi);
    float diagonals = textureSample(-x-y, lo, hi) + textureSample(x-y, lo, hi)
                    + textureSample(-x+y, lo, hi) + textureSample(x+y, lo, hi);
    edge = max(abs(right - left), abs(bottom - top));
    return 0.25 * center + 0.125 * (left + right + top + bottom) + 0.0625 * diagonals;
}

float textureDetail(vec3 original) {
    // Clip the neighborhood to the photo's output bounds in both preview and tiled export.
    vec2 lo = -uImgMap.xy / uImgMap.zw + 0.5 * uGeoTexel;
    vec2 hi = (vec2(1.0) - uImgMap.xy) / uImgMap.zw - 0.5 * uGeoTexel;
    float center = dot(original, LUMA);
    vec2 fine = uGeoTexel * max(0.75, 0.0007 * uLongEdgePx);
    vec2 coarse = uGeoTexel * max(2.0, 0.0025 * uLongEdgePx);
    float fineEdge, coarseEdge;
    float small = textureBlur(center, fine, lo, hi, fineEdge);
    float large = textureBlur(center, coarse, lo, hi, coarseEdge);
    float guard = 1.0 - smoothstep(0.08, 0.30, max(fineEdge, coarseEdge));
    return clamp(small - large, -0.10, 0.10) * guard;
}

vec3 applyVignette(vec3 color, vec2 pos) {
    // Blend a rounded rectangle fitted to the crop with a circle in image pixels.
    vec2 d = pos - 0.5;
    vec2 squared = d * d;
    float fitted = sqrt(length(squared) / length(vec2(0.25)));
    float circular = length(d * uAspect) / length(0.5 * uAspect);
    float radius = mix(fitted, circular, uVignetteShape.z);
    // Defaults reproduce the original smoothstep(0.3, 1.1, radius).
    float midpoint = mix(0.40, 1.00, uVignetteShape.x);
    float feather = mix(0.02, 0.78, uVignetteShape.y);
    float start = max(0.0, midpoint - feather);
    float weight = smoothstep(start, midpoint + feather, radius);
    if (uVignette < 0.0) {
        float protection = smoothstep(0.55, 0.98, dot(color, LUMA));
        return color * (1.0 + uVignette * weight * (1.0 - protection * uVignetteShape.w));
    }
    return mix(color, vec3(1.0), uVignette * weight * 0.8);
}

// Lateral chromatic aberration leaves purple and green fringes along high-contrast edges:
// near such an edge, those hues lose their color and keep their luminance.
// A manual amount (Lightroom's Defringe) works within its own hue range, and a higher one also
// reaches wider fringes and softer edges.
float manualFringe(float h, float saturation, float contrast, vec4 c) {
    float a = c.z;
    if (a <= 0.0) return 0.0;
    float band = smoothstep(c.x - 10.0, c.x, h) * (1.0 - smoothstep(c.y, c.y + 10.0, h));
    float edge = smoothstep(mix(0.10, 0.02, a), mix(0.25, 0.08, a), contrast);
    return min(1.0, 2.0 * a) * band * edge * smoothstep(0.04, 0.15, saturation);
}

// A green fringe is a line a few pixels wide along a strong edge; leaves and grass are areas of
// the same hues. Looking out to a few times the widest fringe, both ways in eight directions:
// x is the share of neighbors with this pixel's color (along the line only, for a fringe), and
// y is the luminance contrast across the edge.
vec2 greenSurround(vec3 s, float l) {
    vec2 r = uGeoTexel * max(3.0, 0.0035 * uLongEdgePx);
    vec3 chroma = s - l;
    float lo = l;
    float hi = l;
    float alike = 0.0;
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.7853982;
        vec2 o = vec2(cos(a), sin(a)) * r;
        for (int j = 1; j <= 2; j++) {
            vec3 c = textureLod(uGeo, vCoord + float(j) * o, gGeoLod).rgb;
            float n = dot(c, LUMA);
            lo = min(lo, n);
            hi = max(hi, n);
            vec3 k = c - n;
            float kl = length(k);
            alike += step(0.03, kl) * step(0.8 * length(chroma) * kl, dot(chroma, k));
        }
    }
    return vec2(alike / 16.0, hi - lo);
}

vec3 defringe(vec3 s) {
    float manual = max(uFringePurple.z, uFringeGreen.z);
    vec2 r = uGeoTexel * max(1.0, 0.0008 * uLongEdgePx) * (1.0 + 1.5 * manual);
    float l = dot(s, LUMA);
    float lo = l;
    float hi = l;
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.7853982;
        vec2 o = vec2(cos(a), sin(a)) * r;
        float n1 = dot(textureLod(uGeo, vCoord + o, gGeoLod).rgb, LUMA);
        float n2 = dot(textureLod(uGeo, vCoord + 2.0 * o, gGeoLod).rgb, LUMA);
        lo = min(lo, min(n1, n2));
        hi = max(hi, max(n1, n2));
    }
    float contrast = hi - lo;
    vec3 hsv = rgbToHsv(s);
    float h = hsv.x * 360.0;
    float fringe = 0.0;
    if (uDefringeAuto) {
        float purple = smoothstep(250.0, 275.0, h) * (1.0 - smoothstep(315.0, 340.0, h));
        fringe = purple * smoothstep(0.08, 0.25, hsv.y) * smoothstep(0.12, 0.30, contrast);
        // Green, from yellow-green to blue-green (80 to 160 degrees): only a thin line on a
        // strong edge, never a green area, however textured.
        float green = smoothstep(70.0, 80.0, h) * (1.0 - smoothstep(160.0, 170.0, h)) * smoothstep(0.06, 0.2, hsv.y);
        if (green > 0.0) {
            vec2 around = greenSurround(s, l);
            float thin = 1.0 - smoothstep(0.35, 0.6, around.x);
            fringe = max(fringe, green * thin * smoothstep(0.2, 0.4, around.y));
        }
    }
    if (contrast >= 0.02) {
        fringe = max(fringe, manualFringe(h, hsv.y, contrast, uFringePurple));
        fringe = max(fringe, manualFringe(h, hsv.y, contrast, uFringeGreen));
    }
    return mix(s, vec3(l), fringe);
}

// Calibration: only colors where a channel stands above the mean of the other two move with
// that primary, so a red primary shift leaves blues alone and grays stay gray.
vec3 calibrate(vec3 c) {
    vec3 w = max(c - 0.5 * (c.gbr + c.brg), 0.0);
    return max(c + uCalib * w, 0.0);
}

vec3 process(vec3 s, vec2 pos) {
    vec3 source = s;
    if (uDefringe) s = defringe(s);
    vec4 la = vec4(0.0);
    vec4 lb = vec4(0.0);
    vec4 lc = vec4(0.0);
    vec4 effects = vec4(0.0);
    // Strength of each mask whose curve applies, kept for the curves step.
    float curveWeight[8] = float[8](0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
    // Strength of each mask that grades colors, kept for the color grading step.
    float gradeWeight[8] = float[8](0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
    float moire = uMoire;
    for (int i = 0; i < 8; i++) {
        if (i >= uMaskCount) break;
        float w = maskWeight(i, pos, s);
        la += w * uLocA[i];
        lb += w * uLocB[i];
        lc += w * uLocC[i];
        effects += w * vec4(uLocEffects[i].xyz, 0.0);
        if (uLocEffects[i].w > 0.5) curveWeight[i] = w;
        vec3 gs = uLocGrade[i * 3].xyz;
        vec3 gm = uLocGrade[i * 3 + 1].xyz;
        vec3 gh = uLocGrade[i * 3 + 2].xyz;
        if (gs.y != 0.0 || gs.z != 0.0 || gm.y != 0.0 || gm.z != 0.0 || gh.y != 0.0 || gh.z != 0.0) gradeWeight[i] = w;
        moire += w * uLocMoire[i];
    }
    float textureAmount = clamp(uTextureAmount + effects.x, -1.0, 1.0);
    float dehaze = clamp(uDehaze + effects.y, -1.0, 1.0);
    // Build the same texture signal used by the global control, before sharpening or denoise.
    float textureDelta = textureAmount != 0.0 ? textureDetail(s) * textureAmount : 0.0;
    float clarity = uClarity + lb.w;

    // Defocused areas have no detail left to clean up or bring out.
    textureDelta *= 1.0 - gDefocus;
    moire = clamp(moire, 0.0, 1.0);
    if (uMoireOn && moire > 0.0 && gDefocus < 1.0) {
        s = mix(removeMoire(s, moire), s, gDefocus);
    }
    float lumaNr = clamp(uLumaNr + effects.z, 0.0, 1.0);
    float chromaNr = clamp(uChromaNr + 0.5 * effects.z, 0.0, 1.0);
    if ((lumaNr > 0.0 || chromaNr > 0.0) && gDefocus < 1.0) {
        s = mix(denoise(s, lumaNr, chromaNr), s, gDefocus);
    }

    float sharpness = clamp(uSharpness + lc.w, -1.0, 1.0);
    if (sharpness > 0.0 && gDefocus < 1.0) s = mix(sharpen(s, sharpness), s, gDefocus);
    else if (sharpness < 0.0 && gDefocus < 1.0) s = mix(s, soften(s), -sharpness * (1.0 - gDefocus));

    vec3 c = toLinear(s);
    vec3 bl = toLinear(texture(uBlur, vCoord).rgb);

    if (uRawWbOn) {
        // Highlights clipped in every channel stay white, as LibRaw's blend left them.
        float clipped = smoothstep(0.92, 1.0, min(c.r, min(c.g, c.b)));
        c = mix(max(uRawWb * c, 0.0), c, clipped);
        bl = max(uRawWb * bl, 0.0);
    }

    if (uCalibOn) {
        c = calibrate(c);
        bl = calibrate(bl);
    }
    if (uShadowTintOn) {
        float shade = 1.0 - smoothstep(0.0, 0.5, toSrgb(vec3(dot(c, LUMA))).x);
        c *= mix(vec3(1.0), uShadowTint, shade);
    }

    float gain = exp2(uExposure + la.x);
    vec3 wb = uMaskCount > 0 ? uWb * wbGains(lb.x, lb.y) : uWb;
    c *= wb * gain;
    bl *= wb * gain;

    if (uGlow > 0.0) {
        // Light spilling from the bright parts, brightened by the same exposure and white
        // balance as the photo, then screened on in linear light so whites never clip harder.
        vec3 g = texture(uGlowTex, vCoord).rgb;
        if (uGlowEncoded) g = toLinear(g);
        if (uRawWbOn) g = max(uRawWb * g, 0.0);
        g = clamp(g * wb * gain * (2.0 * uGlow), 0.0, 1.0);
        c += g * (1.0 - clamp(c, 0.0, 1.0));
    }

    if (uHalation > 0.0) {
        // Film's halation: light from the strong lights, scattered back by the film base into
        // the red layer, so the halo around them is red-orange whatever their color. Screened
        // on like the glow, it shows around the lights, not in them, which are white already.
        vec3 h = texture(uHalTex, vCoord).rgb;
        if (uGlowEncoded) h = toLinear(h);
        if (uRawWbOn) h = max(uRawWb * h, 0.0);
        float e = dot(h * wb * gain, LUMA);
        vec3 halo = clamp(e * vec3(1.0, 0.24, 0.06) * (3.0 * uHalation), 0.0, 1.0);
        c += halo * (1.0 - clamp(c, 0.0, 1.0));
    }

    if (uRaysOn) {
        // Brightened by the same exposure and white balance as the photo, and screened on.
        vec3 r = lightRays(pos);
        if (uRawWbOn) r = max(uRawWb * r, 0.0);
        r = clamp(r * wb * gain * (2.5 * uRays.w), 0.0, 1.0);
        c += r * (1.0 - clamp(c, 0.0, 1.0));
    }

    float depth = uDepthOn ? depthAt(pos) : 0.0;
    if (uDepthOn && uRelight.z > 0.0) {
        // Light falling on the surfaces: it multiplies what is there, so blacks stay black and
        // lit things brighten in the light's color.
        float lit = relightFalloff(pos, depth) * uRelight.z * 3.0;
        c *= vec3(1.0) + lit * uRelightColor;
    }

    // Shadows and highlights driven by local (blurred) luminance to limit halos.
    float localL = toSrgb(vec3(dot(bl, LUMA))).x;
    float wS = 1.0 - smoothstep(0.0, 0.6, localL);
    float wH = smoothstep(0.4, 1.0, localL);
    c *= exp2((uShadows + la.w) * 1.5 * wS + (uHighlights + la.z) * 1.5 * wH);

    vec3 v = toSrgb(c);
    vec3 bv = toSrgb(bl);

    if (dehaze > 0.0) {
        float haze = dehaze * 0.85 * min(min(bv.r, bv.g), bv.b);
        v = (v - haze) / max(1.0 - haze, 0.05);
    } else if (dehaze < 0.0) {
        v = mix(v, vec3(0.85), -dehaze * 0.5);
    }

    if (uDepthOn && uFog.x > 0.0) {
        // A veil that thickens with the distance: nothing before its start, then more and more.
        float far = 1.0 - depth;
        float veil = smoothstep(uFog.y - 0.2, 1.0, far) * uFog.x * 0.9;
        v = mix(v, uFogColor, veil);
    }

    float bp = -(uBlacks + lc.y) * 0.15;
    float wp = 1.0 - (uWhites + lc.x) * 0.2;
    v = (v - bp) / (wp - bp);
    if (uHdrOn) {
        // What was pushed past white is kept as gain; the SDR picture rolls it off smoothly.
        vec3 over = max(v, 0.0);
        float hdrY = dot(toLinear(over), LUMA);
        v = hdrShoulder(over);
        gHdrStops = hdrStops(hdrY, dot(toLinear(v), LUMA), dot(v, LUMA));
    }
    v = clamp(v, 0.0, 1.0);

    if (uProfileOn) {
        vec3 pv = v;
        if (uProfileConvert) pv = toSrgb(clamp(uToSrgb * toLinear(pv), 0.0, 1.0));
        vec3 pr = texture(uProfileLut, pv * uProfileScale + uProfileOffset).rgb;
        if (uProfileConvert) pr = toSrgb(uFromSrgb * toLinear(pr));
        v = clamp(mix(v, pr, uProfileAmount), 0.0, 1.0);
    }

    v = contrastCurve(v, uContrast + la.y);

    if (textureDelta != 0.0) {
        // An equal RGB shift changes texture luminance without boosting chroma.
        float low = min(v.r, min(v.g, v.b));
        float high = max(v.r, max(v.g, v.b));
        v += clamp(textureDelta, -low, 1.0 - high);
    }

    if (clarity != 0.0) {
        float lv = dot(v, LUMA);
        float lbl = dot(bv, LUMA);
        float mid = 1.0 - pow(abs(2.0 * lv - 1.0), 2.0);
        v += clarity * 1.5 * (lv - lbl) * mid;
    }

    if (uCurvesOn > 0.5) {
        v = applyCurves(clamp(v, 0.0, 1.0));
    }

    for (int i = 0; i < 8; i++) {
        if (i >= uMaskCount) break;
        if (curveWeight[i] > 0.0) v = mix(v, applyMaskCurves(clamp(v, 0.0, 1.0), i), curveWeight[i]);
    }

    float y = dot(v, LUMA);
    float sat = max(v.r, max(v.g, v.b)) - min(v.r, min(v.g, v.b));
    v = mix(vec3(y), v, 1.0 + (uVibrance + lc.z) * (1.0 - sat) * 1.2);
    v = mix(vec3(y), v, max(0.0, 1.0 + uSaturation + lb.z));

    if (uHslOn > 0.5) {
        v = applyHsl(clamp(v, 0.0, 1.0));
    }

    vec3 sourceHsv = uPointCount > 0 ? rgbToHsv(clamp(source, 0.0, 1.0)) : vec3(0.0);
    if (uPointCount > 0) v = applyPointColors(clamp(v, 0.0, 1.0), sourceHsv);

    if (uGradeOn) v = applyGrade(clamp(v, 0.0, 1.0), uGrade, uGradeBalance);

    // Each mask's grading goes over the global one, as strong as the mask.
    for (int i = 0; i < 8; i++) {
        if (i >= uMaskCount) break;
        if (gradeWeight[i] > 0.0) {
            vec3 tones[3] = vec3[3](uLocGrade[i * 3].xyz, uLocGrade[i * 3 + 1].xyz, uLocGrade[i * 3 + 2].xyz);
            v = mix(v, applyGrade(clamp(v, 0.0, 1.0), tones, uLocGrade[i * 3].w), gradeWeight[i]);
        }
    }

    if (uLutOn > 0.5) {
        vec3 lin = clamp(v, 0.0, 1.0);
        if (uLutConvert > 0.5) lin = toSrgb(clamp(uToSrgb * toLinear(lin), 0.0, 1.0));
        vec3 l = texture(uLut, lin * uLutScale + uLutOffset).rgb;
        if (uLutConvert > 0.5) l = toSrgb(uFromSrgb * toLinear(l));
        v = mix(v, l, uLutAmount);
    }

    if (uMonochrome) v = vec3(mixMonochrome(clamp(dot(v, LUMA), 0.0, 1.0), s));

    if (uVignette != 0.0) v = applyVignette(v, pos);

    if (uGrain > 0.0) {
        vec2 q = pos * uAspect / uGrainCell;
        float n = valueNoise(q) + uGrainShape.x * valueNoise(q * 2.07 + 17.0);
        if (uGrainShape.y > 0.0) n += uGrainShape.y * valueNoise(q * 4.31 + 41.0);
        n = n / (1.0 + uGrainShape.x + uGrainShape.y) - 0.5;
        // Rough grain has harsher specks; smooth grain fades the weak ones.
        if (uGrainShape.z != 1.0) n = sign(n) * 0.5 * pow(abs(2.0 * n), uGrainShape.z);
        // Rough grain clumps: denser in some patches, thinner in others.
        if (uGrainShape.w > 0.0) n *= mix(1.0, 0.3 + 1.4 * valueNoise(q * 0.29 + 53.0), uGrainShape.w);
        // When a grain cell is smaller than a screen pixel the preview averages it out.
        float cellPx = uGrainCell * uLongEdgePx;
        float visible = clamp(cellPx, 0.25, 1.0);
        float m = 1.0 - pow(abs(2.0 * dot(v, LUMA) - 1.0), 2.0);
        v += n * uGrain * 0.3 * m * visible;
    }

    if (uPointShow >= 0) {
        float w = pointColorWeight(uPointSample[uPointShow], sourceHsv);
        v = mix(vec3(dot(v, LUMA)), v, w);
    }

    return clamp(v, 0.0, 1.0);
}

vec3 toOutput(vec3 v) {
    vec3 l = clamp(uOutM * toLinear(v), 0.0, 1.0);
    return uOutGamma > 0.0 ? pow(l, vec3(1.0 / uOutGamma)) : toSrgb(l);
}

void main() {
    // The level texture() would pick, worked out here where every pixel runs: a zoomed-out preview
    // minifies, an export reads level 0.
    vec2 texels = vCoord / uGeoTexel;
    float footprint = max(length(dFdx(texels)), length(dFdy(texels)));
    gGeoLod = max(0.0, log2(max(footprint, 1e-6)));
    vec4 src = textureLod(uGeo, vCoord, gGeoLod);
    vec2 pos = uImgMap.xy + vCoord * uImgMap.zw;
    bool original = pos.x < uCompare;
    vec3 base = src.rgb;
    if (uLensBlurOn && !original && src.a > 0.0) {
        float radius = lensRadius(pos, src.rgb);
        gDefocus = clamp(radius - 0.5, 0.0, 1.0);
        if (radius > 0.5) base = lensBlur(src.rgb, radius);
    }
    if (uStreakOn && !original && src.a > 0.0) {
        // A streak gathers from the photo as it is, so where a mask's lens blur also works the
        // streak takes its place. Detail filters fade out over it, as over a lens blur.
        vec2 streak = (uMotion + (pos - uZoom.xy) * uAspect * uZoom.z) * uLongEdgePx;
        float len = length(streak);
        if (len >= 1.0) {
            base = streakBlur(src.rgb, pos);
            gDefocus = max(gDefocus, clamp(len / 4.0 - 0.25, 0.0, 1.0));
        }
    }
    vec3 rgb = original ? src.rgb : process(base, pos);
    // How much of the photo the cutout keeps; the original side of the comparison keeps it all.
    // A moved subject leaves part of the frame without photo (alpha 0): the background shows there.
    float keep = uCutout >= 0 && !original ? maskWeight(uCutout, pos, src.rgb) * src.a : 1.0;
    if (uBackdropOn && uCutout >= 0) {
        vec2 bu = (uBackdropUv * vec3(pos, 1.0)).xy;
        vec3 b = texture(uBackdrop, bu).rgb;
        if (any(lessThan(bu, vec2(0.0))) || any(greaterThan(bu, vec2(1.0)))) b = vec3(0.0);
        if (uBackdropConvert) b = toSrgb(clamp(uBackdropM * toLinear(b), 0.0, 1.0));
        rgb = mix(b, rgb, keep);
        keep = 1.0;
    } else if (uCutoutFill.a > 0.5) {
        rgb = mix(uCutoutFill.rgb, rgb, keep);
        keep = 1.0;
    }
    if (uHdrOut == 1) {
        // The gain map: only the edited photo gets brighter, never the original or what a cutout removes.
        float gain = uHdrOn && !original ? gHdrStops / uHdrHeadroom * keep * src.a : 0.0;
        oColor = vec4(vec3(gain), 1.0);
        return;
    }
    if (uShowMask >= 0) rgb = mix(rgb, vec3(1.0, 0.1, 0.1), 0.6 * maskWeight(uShowMask, pos, src.rgb));
    if (uOutConvert > 0.5) rgb = toOutput(rgb);
    if (uHistogramSample) {
        // Keep straight RGB so coverage cannot turn a translucent edge into a dark pixel.
        oColor = vec4(rgb, keep * src.a);
        return;
    }
    if (uComposite > 0.5) {
        if (uShowClipping && !original && keep * src.a >= 0.5) {
            float peak = max(rgb.r, max(rgb.g, rgb.b));
            // Match the end bins of an 8-bit RGB histogram.
            if (peak <= 0.5 / 255.0) rgb = vec3(0.15, 0.40, 1.0);
            else if (uHdrOn) {
                // HDR range: white is no longer the limit. Yellow to orange shows how far above SDR
                // a pixel goes; red marks what reaches the end of the headroom.
                if (gHdrStops >= uHdrHeadroom - 0.01) rgb = vec3(1.0, 0.13, 0.13);
                else if (gHdrStops > 0.05) rgb = mix(rgb, mix(vec3(1.0, 0.92, 0.2), vec3(1.0, 0.5, 0.1), gHdrStops / uHdrHeadroom), 0.65);
            }
            else if (peak >= 254.5 / 255.0) rgb = vec3(1.0, 0.13, 0.13);
        }
        // A transparent background shows as a checkerboard on screen.
        vec2 cell = floor(gl_FragCoord.xy / 12.0);
        vec3 bg = keep < 1.0 ? mix(vec3(0.42), vec3(0.58), mod(cell.x + cell.y, 2.0)) : uBg;
        // A cutout fills the whole frame: where a moved subject left no photo (alpha 0) its new
        // background shows, not the screen behind, just as in the export.
        float cover = uCutout >= 0 && !original ? 1.0 : src.a;
        oColor = vec4(mix(uBg, mix(bg, rgb, keep), cover), 1.0);
    } else if ((uCutout < 0 || original) && src.a < 1.0) {
        // The photo's own transparency (a PNG, or past the edge of a rotated photo) carries into
        // the export, where it used to come out black: a JPEG now shows the white behind it. The
        // colors came premultiplied from the photo; keep them within the alpha.
        oColor = vec4(min(rgb, vec3(src.a)), src.a);
    } else {
        // Premultiplied, as Android bitmaps hold their pixels.
        oColor = vec4(rgb * keep, keep);
    }
}
"""
}
