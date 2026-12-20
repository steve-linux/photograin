// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

import io.github.steve_linux.photograin.math.Affine
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.Background
import io.github.steve_linux.photograin.model.ColorGrade
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.Curves
import io.github.steve_linux.photograin.model.HslBand
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.MaskRange
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.Placement
import io.github.steve_linux.photograin.model.PointColor
import io.github.steve_linux.photograin.model.Mat3
import io.github.steve_linux.photograin.model.RangeType
import io.github.steve_linux.photograin.model.TonalRange
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Converts user-facing [Adjustments] into the values the color shader consumes.
 * Kept free of Android APIs so it can be unit tested on the JVM.
 */
object ShaderParams {
    /** Radius of the local-contrast blur, as a fraction of the output long edge. */
    const val LOCAL_SIGMA_FRACTION = 0.015

    /** Taps on each side of the separable blur kernel (see the blur shader). */
    const val BLUR_TAPS = 12

    /** Target sigma, in texels of the downsampled texture, the blur kernel is tuned for. */
    const val BLUR_SIGMA_TEXELS = 4.0

    /** White balance as per-channel gains, normalized to keep luminance constant. */
    fun whiteBalanceGains(a: Adjustments): FloatArray {
        val r = 1.0 + 0.35 * a.temperature
        val b = 1.0 - 0.35 * a.temperature
        val g = 1.0 - 0.25 * a.tint
        val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return floatArrayOf((r / lum).toFloat(), (g / lum).toFloat(), (b / lum).toFloat())
    }

    /** Blur sigma in pixels for an output whose long edge is [longEdgePx] at the current resolution. */
    fun localSigmaPx(longEdgePx: Int) = max(1.0, LOCAL_SIGMA_FRACTION * longEdgePx)

    /** Power-of-two downsampling factor that brings [sigmaPx] near [BLUR_SIGMA_TEXELS]. */
    fun blurDownsample(sigmaPx: Double): Int {
        val ratio = sigmaPx / BLUR_SIGMA_TEXELS
        if (ratio <= 1.0) return 1
        return 2.0.pow(ceil(log2(ratio))).toInt()
    }

    /** Extra pixels around a tile for the local blur, sharpening, and the narrower texture filter. */
    fun tileMarginPx(longEdgePx: Int): Int = ceil(3.5 * localSigmaPx(longEdgePx)).toInt() + 4

    /**
     * Extra pixels around a tile when [masks] defocus the photo: the lens blur gathers from as
     * far as its largest radius, plus the mipmap filter's reach at that radius. Without lens
     * blur, the plain [tileMarginPx].
     */
    fun tileMarginPx(longEdgePx: Int, masks: List<LocalAdjustment>): Int {
        val radius = lensBlurRadiusPx(maxLensBlur(masks), longEdgePx)
        if (radius <= 0.0) return tileMarginPx(longEdgePx)
        return tileMarginPx(longEdgePx) + ceil(radius * 1.25).toInt() + 2
    }

    /**
     * Extra pixels around a tile for [masks] and for the glow of [adjustments]: the glow's blur
     * reaches three and a half sigmas, plus the mipmap filter it starts from. Without glow,
     * the margin for the masks alone.
     */
    fun tileMarginPx(longEdgePx: Int, masks: List<LocalAdjustment>, adjustments: Adjustments): Int {
        var margin = tileMarginPx(longEdgePx, masks)
        for (bloom in listOfNotNull(glow(adjustments), halation(adjustments))) {
            val sigma = bloom.sigmaPx(longEdgePx)
            margin = max(margin, ceil(3.5 * sigma).toInt() + 2 * glowDownsample(sigma) + 4)
        }
        val streak = streakReachPx(adjustments, longEdgePx)
        if (streak > 0.0) {
            // The taps are read from the mip level that fills the gaps between them, which reaches
            // about one more spacing.
            val spacing = 2.0 * streak / STREAK_TAPS
            margin = max(margin, ceil(streak + 2.0 * spacing).toInt() + 4)
        }
        return margin
    }

    /** Glow sigma, as a fraction of the output long edge, at size 0 and at size 1. */
    const val GLOW_SIGMA_MIN = 0.004
    const val GLOW_SIGMA_MAX = 0.04

    /**
     * What the glow's blur depends on: how far it spreads ([sigmaFraction] of the output long
     * edge) and from which brightness the photo starts to glow ([threshold], 0..1).
     */
    data class Glow(val sigmaFraction: Double, val threshold: Float) {
        fun sigmaPx(longEdgePx: Int): Double = max(1.0, sigmaFraction * longEdgePx)
    }

    /** The glow's blur for [a], or null when the glow is off. */
    fun glow(a: Adjustments): Glow? {
        if (a.glow <= 0f) return null
        val size = a.glowSize.coerceIn(0f, 1f).toDouble()
        // Even steps of the slider feel even: each one multiplies the reach.
        val sigma = GLOW_SIGMA_MIN * (GLOW_SIGMA_MAX / GLOW_SIGMA_MIN).pow(size)
        return Glow(sigma, a.glowThreshold.coerceIn(0f, 1f))
    }

    /** Halation sigma, as a fraction of the output long edge, at size 0 and at size 1. */
    const val HALATION_SIGMA_MIN = 0.0015
    const val HALATION_SIGMA_MAX = 0.012

    /** Only strong lights leave a halation: the brightness the halo starts from (see [glowKnee]). */
    const val HALATION_THRESHOLD = 0.75f

    /**
     * The halation's blur for [a], or null when it is off: a bright-parts blur like the glow's,
     * tighter, from the strong lights only. The shader tints it red-orange.
     */
    fun halation(a: Adjustments): Glow? {
        if (a.halation <= 0f) return null
        val size = a.halationSize.coerceIn(0f, 1f).toDouble()
        val sigma = HALATION_SIGMA_MIN * (HALATION_SIGMA_MAX / HALATION_SIGMA_MIN).pow(size)
        return Glow(sigma, HALATION_THRESHOLD)
    }

    /** Length of the motion blur's streak at full strength, as a fraction of the output long edge. */
    const val MOTION_BLUR_FRACTION = 0.05

    /**
     * Length of the zoom blur's streak at full strength, as a fraction of the distance from its
     * center: the farther from the center, the longer the streak.
     */
    const val ZOOM_BLUR_FRACTION = 0.16

    /** Taps along a motion or zoom streak; must match STREAK_TAPS in the color shader. */
    const val STREAK_TAPS = 32

    /**
     * The motion blur as the shader's uMotion: the whole streak, centered on the pixel, in units of
     * the output long edge, x to the right and y down. The angle turns counterclockwise as seen.
     */
    fun motionVector(a: Adjustments): FloatArray {
        val length = a.motionBlur.coerceIn(0f, 1f) * MOTION_BLUR_FRACTION
        if (length <= 0.0) return floatArrayOf(0f, 0f)
        val angle = Math.toRadians(a.motionAngle.coerceIn(0f, 180f).toDouble())
        return floatArrayOf((length * cos(angle)).toFloat(), (-length * sin(angle)).toFloat())
    }

    /** The zoom blur as the shader's uZoom: center (0..1 of the output) and streak per unit of distance. */
    fun zoomUniform(a: Adjustments): FloatArray = floatArrayOf(
        a.zoomX.coerceIn(0f, 1f),
        a.zoomY.coerceIn(0f, 1f),
        (a.zoomBlur.coerceIn(0f, 1f) * ZOOM_BLUR_FRACTION).toFloat(),
    )

    /**
     * How far, in output pixels, a motion or zoom streak reads from the pixel it blurs: half of
     * the longest streak, which for the zoom is at the corner farthest from its center (at most
     * the diagonal of a square photo, in units of the long edge). 0 when both are off.
     */
    fun streakReachPx(a: Adjustments, longEdgePx: Int): Double {
        val motion = a.motionBlur.coerceIn(0f, 1f) * MOTION_BLUR_FRACTION
        val zoom = a.zoomBlur.coerceIn(0f, 1f) * ZOOM_BLUR_FRACTION * sqrt(2.0)
        return 0.5 * (motion + zoom) * longEdgePx
    }

    /**
     * What the light rays need: where the light is (0..1 of the output), how much of the way to
     * it each pixel gathers light from ([reach], 0..1) and how strong they are ([amount]).
     */
    data class LightRays(val x: Float, val y: Float, val reach: Float, val amount: Float)

    /** The light rays of [a], or null when they are off. */
    fun lightRays(a: Adjustments): LightRays? {
        if (a.lightRays <= 0f) return null
        return LightRays(
            a.lightRaysX.coerceIn(0f, 1f),
            a.lightRaysY.coerceIn(0f, 1f),
            0.15f + 0.85f * a.lightRaysLength.coerceIn(0f, 1f),
            a.lightRays.coerceIn(0f, 1f),
        )
    }

    /** Whether [a] uses the depth of the photo: fog or added light. */
    fun usesDepth(a: Adjustments): Boolean = a.fog > 0f || a.relight > 0f

    /**
     * The fog as the shader's uFog: strength, and the farness (0 nearest .. 1 farthest, the
     * opposite of [io.github.steve_linux.photograin.model.DepthMap]'s depth) where it starts.
     */
    fun fogUniform(a: Adjustments): FloatArray = floatArrayOf(
        a.fog.coerceIn(0f, 1f),
        FOG_START_MAX * a.fogDistance.coerceIn(0f, 1f),
    )

    /** Where the fog starts at fog distance 1, in farness; the farthest things always get some. */
    const val FOG_START_MAX = 0.8f

    /**
     * Display-referred color of the fog for its warmth: a light gray, bluish when cool, golden
     * when warm.
     */
    fun fogColor(a: Adjustments): FloatArray {
        val w = a.fogWarmth.coerceIn(-1f, 1f)
        return floatArrayOf(0.82f + 0.08f * w, 0.84f + 0.02f * w, 0.86f - 0.12f * w)
    }

    /**
     * The added light as the shader's uRelight: where it is (0..1 of the output), its strength,
     * and its reach in units of the output long edge.
     */
    fun relightUniform(a: Adjustments): FloatArray = floatArrayOf(
        a.relightX.coerceIn(0f, 1f),
        a.relightY.coerceIn(0f, 1f),
        a.relight.coerceIn(0f, 1f),
        RELIGHT_REACH_MIN + (RELIGHT_REACH_MAX - RELIGHT_REACH_MIN) * a.relightSize.coerceIn(0f, 1f),
    )

    const val RELIGHT_REACH_MIN = 0.06f
    const val RELIGHT_REACH_MAX = 0.6f

    /** Linear gains of the added light for its warmth, with the luminance of white light. */
    fun relightColor(a: Adjustments): FloatArray {
        val w = a.relightWarmth.coerceIn(-1f, 1f).toDouble()
        val r = 1.0 + 0.45 * w
        val g = 1.0 + 0.05 * w
        val b = 1.0 - 0.55 * w
        val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return floatArrayOf((r / lum).toFloat(), (g / lum).toFloat(), (b / lum).toFloat())
    }

    /** Taps the light rays gather per pixel; must match RAY_TAPS in the color shader. */
    const val RAY_TAPS = 40

    /**
     * Long edge of the small copy of the whole photo the light rays gather from in an export,
     * where each tile only holds its own part of the photo: rays are soft, so this is plenty.
     */
    const val OVERVIEW_LONG_EDGE = 1024

    /**
     * Brightness window, in display-referred luminance, over which a pixel starts to glow:
     * (lower edge, width). Threshold 0 lets every tone glow, 1 only the near-white ones.
     */
    fun glowKnee(threshold: Float): FloatArray {
        val lower = 0.85f * threshold.coerceIn(0f, 1f)
        return floatArrayOf(lower, 0.15f)
    }

    /**
     * Downsampling of the glow's blur: as for the local blur, but at least 2, since it starts
     * from a half-size copy of the photo's bright parts.
     */
    fun glowDownsample(sigmaPx: Double): Int = max(2, blurDownsample(sigmaPx))

    /** Largest lens blur radius, as a fraction of the output long edge (see [LocalAdjustment.blur]). */
    const val LENS_BLUR_FRACTION = 0.035

    /** Taps the lens blur gathers per pixel; must match LENS_TAPS in the color shader. */
    const val LENS_BLUR_TAPS = 48

    /** Lens blur radius in pixels for a blur [amount] (0..1) on an output of [longEdgePx]. */
    fun lensBlurRadiusPx(amount: Float, longEdgePx: Int): Double =
        amount.coerceIn(0f, 1f) * LENS_BLUR_FRACTION * longEdgePx

    /** Strongest lens blur among the masks the shader receives, 0 when none blurs. */
    fun maxLensBlur(masks: List<LocalAdjustment>): Float =
        masks.take(LocalAdjustment.MAX).filter { it.enabled }.maxOfOrNull { it.blur.coerceIn(0f, 1f) } ?: 0f

    /**
     * Grain cell size as a fraction of the output long edge. Expressing grain relative
     * to the image keeps the preview and the full-size export looking the same.
     */
    fun grainCellFraction(a: Adjustments): Float = (0.0004 + 0.0018 * a.grainSize).toFloat()

    /**
     * Shape of the grain for its roughness, as the shader's uGrainShape: weight of the second
     * and third noise octaves, the exponent that softens (above 1) or hardens (below 1) each
     * speck, and how much a coarse noise clumps the grain into denser and emptier patches.
     * Roughness 0.5 gives the grain of the versions before the slider: (0.5, 0, 1, 0).
     */
    fun grainShape(a: Adjustments): FloatArray {
        val r = a.grainRoughness.coerceIn(0f, 1f)
        return if (r <= 0.5f) {
            val t = r / 0.5f
            floatArrayOf(0.15f + 0.35f * t, 0f, 1.5f - 0.5f * t, 0f)
        } else {
            val t = (r - 0.5f) / 0.5f
            floatArrayOf(0.5f, 0.6f * t, 1f - 0.4f * t, 0.8f * t)
        }
    }

    /**
     * Reach of the color moiré removal, as a fraction of the output long edge, for a strength
     * [amount] (0..1): from 3 px to 16 px on a 2000 px wide photo, enough to cover the
     * stripes of a fabric without bleeding color across real edges, which the filter skips.
     */
    fun moireRadiusFraction(amount: Float): Float = 0.0015f + 0.0065f * amount.coerceIn(0f, 1f)

    /** HSL as 8 vec3 (hue shift, saturation, luminance) packed for glUniform3fv. */
    fun hslUniform(a: Adjustments): FloatArray {
        val out = FloatArray(HslBand.entries.size * 3)
        for (i in HslBand.entries.indices) {
            out[i * 3] = a.hsl.hue.getOrElse(i) { 0f }
            out[i * 3 + 1] = a.hsl.saturation.getOrElse(i) { 0f }
            out[i * 3 + 2] = a.hsl.luminance.getOrElse(i) { 0f }
        }
        return out
    }

    /**
     * Point colors packed for the shader: per point, the sample (hue, saturation, value, range)
     * in [samples] and the shifts (hue in turns, saturation, luminance) in [shifts]. Points that
     * change nothing are left out, except the one whose range is [shown] (its packed index, or -1).
     */
    class PointColorUniforms(val count: Int, val samples: FloatArray, val shifts: FloatArray, val shown: Int)

    fun pointColorUniforms(points: List<PointColor>, show: Int = -1): PointColorUniforms {
        val samples = FloatArray(PointColor.MAX * 4)
        val shifts = FloatArray(PointColor.MAX * 3)
        var n = 0
        var shown = -1
        for ((index, p) in points.withIndex()) {
            if (n == PointColor.MAX) break
            if (p.isNeutral && index != show) continue
            if (index == show) shown = n
            samples[n * 4] = p.hue
            samples[n * 4 + 1] = p.saturation
            samples[n * 4 + 2] = p.value
            samples[n * 4 + 3] = p.range.coerceIn(0f, 1f)
            shifts[n * 3] = p.hueShift.coerceIn(-1f, 1f) * PointColor.HUE_DEGREES / 360f
            shifts[n * 3 + 1] = p.saturationShift.coerceIn(-1f, 1f)
            shifts[n * 3 + 2] = p.luminanceShift.coerceIn(-1f, 1f)
            n++
        }
        return PointColorUniforms(n, samples, shifts, shown)
    }

    /** Geometry, ranges and per-mask adjustments packed for the color shader. */
    class MaskUniforms(
        val count: Int,
        val geo: FloatArray,
        val opt: FloatArray,
        val range: FloatArray,
        val locA: FloatArray,
        val locB: FloatArray,
        /** Per mask: texture, dehaze, noise, and 1 when its curve applies. */
        val effects: FloatArray,
        /** Lens blur of each mask, 0..1. */
        val blur: FloatArray,
        /** Per mask: whites, blacks, vibrance, sharpness. */
        val locC: FloatArray = FloatArray(LocalAdjustment.MAX * 4),
        /** Color moiré removal of each mask, -1..1, added to the global one. */
        val moire: FloatArray = FloatArray(LocalAdjustment.MAX),
        /**
         * Color grading of each mask, all zero when neutral: 12 values per mask, its shadows,
         * midtones and highlights as [gradeUniform] each followed by one more value, which
         * for the shadows is the balance (-1..1); the shader reads them as three vec4.
         */
        val grade: FloatArray = FloatArray(LocalAdjustment.MAX * 12),
    ) {
        /** Whether any mask defocuses the photo, so the shader runs the lens blur. */
        val lensBlur: Boolean get() = blur.any { it > 0f }

        /** Whether any mask adds color moiré removal, so the shader runs it even with none globally. */
        val removesMoire: Boolean get() = moire.any { it > 0f }
    }

    fun maskUniforms(masks: List<LocalAdjustment>): MaskUniforms {
        val n = minOf(masks.size, LocalAdjustment.MAX)
        val geo = FloatArray(LocalAdjustment.MAX * 4)
        val opt = FloatArray(LocalAdjustment.MAX * 4)
        val range = FloatArray(LocalAdjustment.MAX * 4)
        val locA = FloatArray(LocalAdjustment.MAX * 4)
        val locB = FloatArray(LocalAdjustment.MAX * 4)
        val effects = FloatArray(LocalAdjustment.MAX * 4)
        val blur = FloatArray(LocalAdjustment.MAX)
        val locC = FloatArray(LocalAdjustment.MAX * 4)
        val moire = FloatArray(LocalAdjustment.MAX)
        val grade = FloatArray(LocalAdjustment.MAX * 12)
        for (i in 0 until n) {
            val l = masks[i]
            val m = l.mask
            val k = i * 4
            if (m.type == MaskType.LINEAR) {
                geo[k] = m.x0; geo[k + 1] = m.y0; geo[k + 2] = m.x1; geo[k + 3] = m.y1
            } else {
                geo[k] = m.x0; geo[k + 1] = m.y0; geo[k + 2] = m.radiusX; geo[k + 3] = m.radiusY
            }
            opt[k] = if (m.parts.isNotEmpty()) 2f else when (m.type) {
                MaskType.LINEAR -> 0f
                MaskType.RADIAL -> 1f
                // A subject mask is a brush mask seeded with the model's result.
                MaskType.BRUSH, MaskType.SUBJECT, MaskType.SKY, MaskType.PEOPLE, MaskType.LANDSCAPE, MaskType.DEPTH -> 2f
                MaskType.FULL -> 3f
            }
            // A brush mask is drawn into the layer of the brush texture matching its index.
            opt[k + 1] = if (m.usesRaster) i.toFloat() else m.angle
            opt[k + 2] = m.feather
            opt[k + 3] = if (m.invert) 1f else 0f
            val r = m.range
            when (r.type) {
                RangeType.NONE -> Unit
                RangeType.LUMINANCE -> {
                    range[k] = 1f; range[k + 1] = r.low; range[k + 2] = r.high; range[k + 3] = r.smooth
                }
                RangeType.COLOR -> {
                    range[k] = 2f; range[k + 1] = r.hue; range[k + 2] = MaskRange.hueTolerance(r.tolerance)
                    range[k + 3] = r.saturation
                }
            }
            // Preserve mask indices/overlay geometry, but bypass every local adjustment.
            if (!l.enabled) continue
            locA[k] = l.exposure; locA[k + 1] = l.contrast; locA[k + 2] = l.highlights; locA[k + 3] = l.shadows
            locB[k] = l.temperature; locB[k + 1] = l.tint; locB[k + 2] = l.saturation; locB[k + 3] = l.clarity
            locC[k] = l.whites; locC[k + 1] = l.blacks; locC[k + 2] = l.vibrance; locC[k + 3] = l.sharpness
            effects[k] = l.texture
            effects[k + 1] = l.dehaze
            effects[k + 2] = l.noise
            effects[k + 3] = if (l.curves.isIdentity) 0f else 1f
            blur[i] = l.blur.coerceIn(0f, 1f)
            moire[i] = l.moire.coerceIn(-1f, 1f)
            if (!l.colorGrade.isNeutral) {
                val tones = gradeUniform(l.colorGrade)
                for (t in 0 until 3) tones.copyInto(grade, i * 12 + t * 4, t * 3, t * 3 + 3)
                grade[i * 12 + 3] = l.colorGrade.balance.coerceIn(-1f, 1f)
            }
        }
        return MaskUniforms(
            n, geo, opt, range, locA, locB, effects, blur, locC = locC, moire = moire,
            grade = grade,
        )
    }

    /**
     * [grade] for the shader's applyGrade: shadows, midtones and highlights, each as hue in
     * turns (0..1), intensity (0..1) and luminance (-1..1).
     */
    fun gradeUniform(grade: ColorGrade): FloatArray {
        val tones = FloatArray(9)
        for (range in TonalRange.entries) {
            val tone = grade[range]
            val i = range.ordinal * 3
            tones[i] = tone.hue.coerceIn(0f, 360f) / 360f
            tones[i + 1] = tone.intensity.coerceIn(0f, 1f)
            tones[i + 2] = tone.luminance.coerceIn(-1f, 1f)
        }
        return tones
    }

    /**
     * The curves of the first [LocalAdjustment.MAX] masks as a 256x8 RGBA8 lookup, one row per
     * mask index (see Curves.toLut); rows of masks without a curve stay identity.
     */
    fun maskCurvesLut(masks: List<LocalAdjustment>): ByteArray {
        val out = ByteArray(256 * 4 * LocalAdjustment.MAX)
        val identity = Curves().toLut()
        for (i in 0 until LocalAdjustment.MAX) {
            val curves = masks.getOrNull(i)?.curves
            val row = if (curves == null || curves.isIdentity) identity else curves.toLut()
            row.copyInto(out, i * 256 * 4)
        }
        return out
    }

    /**
     * What replaces the photo outside the cutout mask [local], for the shader's uCutoutFill:
     * the background color in the working space [working], encoded with the sRGB curve like
     * the pixels it mixes with, and 1 in the fourth value; all 0 for a transparent background.
     */
    fun cutoutFill(local: LocalAdjustment, working: ColorProfile): FloatArray {
        if (local.background != Background.COLOR) return FloatArray(4)
        val c = local.backgroundColor
        val srgb = doubleArrayOf((c shr 16 and 0xFF) / 255.0, (c shr 8 and 0xFF) / 255.0, (c and 0xFF) / 255.0)
        val linear = Mat3.apply(ColorProfile.SRGB.conversionTo(working), DoubleArray(3) { ColorProfile.SRGB.decode(srgb[it]) })
        return floatArrayOf(
            ColorProfile.SRGB.encode(linear[0]).toFloat(),
            ColorProfile.SRGB.encode(linear[1]).toFloat(),
            ColorProfile.SRGB.encode(linear[2]).toFloat(),
            1f,
        )
    }

    /**
     * How the shader samples a backdrop of [backdropWidth] x [backdropHeight] behind an output
     * of [outputWidth] x [outputHeight]: offset (x, y) and scale (z, w) around the centre, so
     * the picture fills the whole frame without stretching and is cropped evenly ("cover").
     */
    fun backdropMap(outputWidth: Int, outputHeight: Int, backdropWidth: Int, backdropHeight: Int): FloatArray {
        val out = outputWidth.toFloat() / max(1, outputHeight)
        val pic = backdropWidth.toFloat() / max(1, backdropHeight)
        return if (pic > out) floatArrayOf(0f, 0f, out / pic, 1f) else floatArrayOf(0f, 0f, 1f, pic / out)
    }

    /** The placement of a backdrop of [backdropWidth] x [backdropHeight] that covers the whole output. */
    fun coveringBackdrop(
        outputWidth: Int, outputHeight: Int, backdropWidth: Int, backdropHeight: Int, placement: Placement,
    ): Placement {
        val map = backdropMap(outputWidth, outputHeight, backdropWidth, backdropHeight)
        val w = max(1, outputWidth).toDouble()
        val h = max(1, outputHeight).toDouble()
        return placement.coveringFrame(w, h, w / map[2], h / map[3])
    }

    /**
     * Output position (0..1) -> backdrop UV: the "cover" fit of [backdropMap], after undoing
     * where [placement] moved the picture in the frame.
     */
    fun backdropUv(
        outputWidth: Int, outputHeight: Int, backdropWidth: Int, backdropHeight: Int, placement: Placement,
    ): Affine {
        val map = backdropMap(outputWidth, outputHeight, backdropWidth, backdropHeight)
        val w = max(1, outputWidth).toDouble()
        val h = max(1, outputHeight).toDouble()
        // The picture always covers the frame, also after a crop or for a placement saved before.
        val covering = coveringBackdrop(outputWidth, outputHeight, backdropWidth, backdropHeight, placement)
        return Affine.scale(w, h)
            .then(covering.toFrame(w, h).inverse())
            .then(Affine.scale(1 / w, 1 / h))
            .then(Affine.translate(-0.5, -0.5))
            .then(Affine.scale(map[2].toDouble(), map[3].toDouble()))
            .then(Affine.translate(0.5 + map[0], 0.5 + map[1]))
    }
}
