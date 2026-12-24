// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

import android.graphics.Bitmap
import android.opengl.GLES30
import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.Background
import io.github.steve_linux.photograin.model.Calibration
import io.github.steve_linux.photograin.model.CompoundRaster
import io.github.steve_linux.photograin.model.BrushRaster
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.Curves
import io.github.steve_linux.photograin.model.Hdr
import io.github.steve_linux.photograin.model.Defringe
import io.github.steve_linux.photograin.model.DepthMap
import io.github.steve_linux.photograin.model.LensMapping
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.Mat3
import io.github.steve_linux.photograin.model.Profile
import io.github.steve_linux.photograin.model.Profiles
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.RawColor
import io.github.steve_linux.photograin.model.Subjects
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.max

/**
 * The GPU pipeline shared by the live preview and the export:
 *
 *  1. geometry: source texture -> rotated/straightened/cropped image (mipmapped)
 *  2. blur: two separable passes on a downsampled copy (local luminance for
 *     shadows/highlights, clarity and dehaze)
 *  3. color: every global adjustment, to the screen or to an export tile
 *
 * With glow or halation on, step 2 also blurs the photo's bright parts, wider, for the halo
 * step 3 adds. Steps 1 and 2 only depend on geometry and on the size and threshold of those
 * halos, so moving any other slider re-runs step 3 alone. The light rays gather from the whole
 * photo: from the geometry target when it holds it all (the preview), else from a small copy
 * of the whole photo rendered once with [renderOverview] (an export, tile by tile).
 * Must be created, used and released on the thread that owns the GL context.
 */
internal class Pipeline {
    private val quad: Int
    private val geometryProgram = GlProgram(Shaders.VERTEX, Shaders.GEOMETRY)
    private val blurProgram = GlProgram(Shaders.VERTEX, Shaders.BLUR)
    private val colorProgram = GlProgram(Shaders.VERTEX, Shaders.COLOR)
    private val glowBrightProgram = GlProgram(Shaders.VERTEX, Shaders.GLOW_BRIGHT)
    /** Whether render targets can hold half floats; without them every pass rounds to 8 bits. */
    val halfFloatTargets = GlUtil.hasExtension("GL_EXT_color_buffer_half_float") ||
        GlUtil.hasExtension("GL_EXT_color_buffer_float")

    val maxTextureSize = GlUtil.maxTextureSize()

    var geo: RenderTarget? = null
        private set
    private var blurA: RenderTarget? = null
    private var blurB: RenderTarget? = null
    private val glowBlur = BrightBlur()
    private val halationBlur = BrightBlur()
    /** The whole photo, small, for the light rays of an export; see [renderOverview]. */
    private var overview: RenderTarget? = null
    private var overviewReady = false
    private var curveTexture = 0
    private var uploadedCurves: Curves? = null
    private var maskCurveTexture = 0
    private var uploadedMaskCurves: List<Curves?>? = null
    private var lutTexture = 0
    private var uploadedLut: CubeLut? = null
    private var profileTexture = 0
    private var uploadedProfile: CubeLut? = null
    private var brushTexture = 0
    private var depthTexture = 0
    private var uploadedDepth: DepthMap? = null
    private var backdropTexture = 0
    private var uploadedBackdrop: Bitmap? = null
    private var brushTextureSize: PxSize? = null
    private val brushRasters = arrayOfNulls<CompoundRaster>(LocalAdjustment.MAX)
    private var brushUpload: ByteBuffer? = null

    init {
        val vertices = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        val buffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(vertices).also { it.position(0) }
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        quad = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, buffer, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /**
     * Renders steps 1 and 2 for a [width] x [height] block of output pixels starting at
     * ([originX], [originY]). [outputToUv] maps output pixels to UVs of [sourceTexture].
     * [longEdgePx] is the long edge of the whole output at this resolution. With
     * [cubicSize] (the texture's size) the source is sampled with Catmull-Rom, for enlarging.
     */
    fun renderIntermediate(
        sourceTexture: Int,
        outputToUv: Homography,
        originX: Float,
        originY: Float,
        width: Int,
        height: Int,
        longEdgePx: Int,
        cubicSize: PxSize? = null,
        lens: LensMapping? = null,
        /** Texture origin and size in full-source UVs. */
        sourceRect: FloatArray = UNIT_RECT,
        /** The glow's blur, from [ShaderParams.glow], or null when the glow is off. */
        glow: ShaderParams.Glow? = null,
        /** The halation's blur, from [ShaderParams.halation], or null when it is off. */
        halation: ShaderParams.Glow? = null,
    ) {
        val geoTarget = geo?.takeIf { it.matches(width, height) } ?: run {
            geo?.release()
            RenderTarget(width, height, mipmap = true, halfFloat = halfFloatTargets).also { geo = it }
        }

        GLES30.glDisable(GLES30.GL_BLEND)
        geoTarget.bind()
        geometryProgram.use()
        geometryProgram.texture("uTex", 0, sourceTexture)
        geometryProgram.mat3("uM", outputToUv.toGlMat3())
        setLens(geometryProgram, lens)
        if (lens != null) {
            val profile = lens.profile
            geometryProgram.vec4("uLensRegion", sourceRect)
            geometryProgram.vec3("uLensRed", profile.red[0].toFloat(), profile.red[1].toFloat(), profile.red[2].toFloat())
            geometryProgram.vec3("uLensBlue", profile.blue[0].toFloat(), profile.blue[1].toFloat(), profile.blue[2].toFloat())
            geometryProgram.vec4("uLensVignette", floatArrayOf(
                profile.vignette[0].toFloat(), profile.vignette[1].toFloat(), profile.vignette[2].toFloat(),
                (profile.vignetteScale / profile.calibrationScale).toFloat(),
            ))
        }
        geometryProgram.int("uCubic", if (cubicSize != null) 1 else 0)
        geometryProgram.vec2("uTexSize", (cubicSize?.width ?: 1).toFloat(), (cubicSize?.height ?: 1).toFloat())
        drawQuad(geometryProgram, FULL_CLIP, floatArrayOf(originX, originY, width.toFloat(), height.toFloat()))
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, geoTarget.texture)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

        val sigma = ShaderParams.localSigmaPx(longEdgePx)
        val down = ShaderParams.blurDownsample(sigma)
        val bw = max(1, ceil(width / down.toDouble()).toInt())
        val bh = max(1, ceil(height / down.toDouble()).toInt())
        val a = blurA?.takeIf { it.matches(bw, bh) } ?: run {
            blurA?.release()
            RenderTarget(bw, bh, mipmap = false, halfFloat = halfFloatTargets).also { blurA = it }
        }
        val b = blurB?.takeIf { it.matches(bw, bh) } ?: run {
            blurB?.release()
            RenderTarget(bw, bh, mipmap = false, halfFloat = halfFloatTargets).also { blurB = it }
        }

        blurProgram.use()
        blurProgram.float("uSigma", (sigma / down).toFloat())

        a.bind()
        blurProgram.texture("uTex", 0, geoTarget.texture)
        blurProgram.float("uLod", log2(down.toFloat()))
        blurProgram.vec2("uStep", down.toFloat() / width, 0f)
        drawQuad(blurProgram, FULL_CLIP, UNIT_RECT)

        b.bind()
        blurProgram.texture("uTex", 0, a.texture)
        blurProgram.float("uLod", 0f)
        blurProgram.vec2("uStep", 0f, 1f / bh)
        drawQuad(blurProgram, FULL_CLIP, UNIT_RECT)

        glowBlur.ready = false
        if (glow != null) glowBlur.render(geoTarget, glow, longEdgePx)
        halationBlur.ready = false
        if (halation != null) halationBlur.render(geoTarget, halation, longEdgePx)
    }

    /**
     * Renders the whole output, [width] x [height] (a small copy, see
     * [ShaderParams.OVERVIEW_LONG_EDGE]), from [sourceTexture] into a mipmapped target the light
     * rays gather from, for an export whose tiles each hold only part of the photo. It stays in
     * use until [clearOverview]. [outputToUv] maps its pixels to UVs of [sourceTexture].
     */
    fun renderOverview(
        sourceTexture: Int,
        outputToUv: Homography,
        width: Int,
        height: Int,
        lens: LensMapping? = null,
    ) {
        val target = overview?.takeIf { it.matches(width, height) } ?: run {
            overview?.release()
            RenderTarget(width, height, mipmap = true, halfFloat = halfFloatTargets).also { overview = it }
        }
        GLES30.glDisable(GLES30.GL_BLEND)
        target.bind()
        geometryProgram.use()
        geometryProgram.texture("uTex", 0, sourceTexture)
        geometryProgram.mat3("uM", outputToUv.toGlMat3())
        setLens(geometryProgram, lens)
        if (lens != null) {
            val profile = lens.profile
            geometryProgram.vec4("uLensRegion", UNIT_RECT)
            geometryProgram.vec3("uLensRed", profile.red[0].toFloat(), profile.red[1].toFloat(), profile.red[2].toFloat())
            geometryProgram.vec3("uLensBlue", profile.blue[0].toFloat(), profile.blue[1].toFloat(), profile.blue[2].toFloat())
            geometryProgram.vec4("uLensVignette", floatArrayOf(
                profile.vignette[0].toFloat(), profile.vignette[1].toFloat(), profile.vignette[2].toFloat(),
                (profile.vignetteScale / profile.calibrationScale).toFloat(),
            ))
        }
        geometryProgram.int("uCubic", 0)
        geometryProgram.vec2("uTexSize", 1f, 1f)
        drawQuad(geometryProgram, FULL_CLIP, floatArrayOf(0f, 0f, width.toFloat(), height.toFloat()))
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.texture)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        overviewReady = true
    }

    /** Goes back to gathering the light rays from the geometry target. */
    fun clearOverview() {
        overviewReady = false
    }

    /**
     * A blur of the photo's bright parts: the glow's, and the halation's. [render] keeps a
     * half-size copy of the light above the threshold, mipmapped, then blurs it with a
     * separable Gaussian of the given size, as for the local blur.
     */
    private inner class BrightBlur {
        private var brightTarget: RenderTarget? = null
        private var firstPass: RenderTarget? = null
        private var secondPass: RenderTarget? = null
        /** Whether the last [renderIntermediate] blurred this into [texture]. */
        var ready = false

        val texture: Int get() = checkNotNull(secondPass).texture

        fun render(geoTarget: RenderTarget, glow: ShaderParams.Glow, longEdgePx: Int) {
            val width = geoTarget.width
            val height = geoTarget.height
            val hw = max(1, ceil(width / 2.0).toInt())
            val hh = max(1, ceil(height / 2.0).toInt())
            val bright = brightTarget?.takeIf { it.matches(hw, hh) } ?: run {
                brightTarget?.release()
                RenderTarget(hw, hh, mipmap = true, halfFloat = halfFloatTargets).also { brightTarget = it }
            }
            bright.bind()
            glowBrightProgram.use()
            glowBrightProgram.texture("uTex", 0, geoTarget.texture)
            glowBrightProgram.ivec2("uSize", width, height)
            val knee = ShaderParams.glowKnee(glow.threshold)
            glowBrightProgram.vec2("uKnee", knee[0], knee[1])
            glowBrightProgram.vec3("uLuma", 0.2126f, 0.7152f, 0.0722f)
            glowBrightProgram.int("uEncode", if (halfFloatTargets) 0 else 1)
            drawQuad(glowBrightProgram, FULL_CLIP, UNIT_RECT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bright.texture)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

            val sigma = glow.sigmaPx(longEdgePx)
            val down = ShaderParams.glowDownsample(sigma)
            val gw = max(1, ceil(width / down.toDouble()).toInt())
            val gh = max(1, ceil(height / down.toDouble()).toInt())
            val a = firstPass?.takeIf { it.matches(gw, gh) } ?: run {
                firstPass?.release()
                RenderTarget(gw, gh, mipmap = false, halfFloat = halfFloatTargets).also { firstPass = it }
            }
            val b = secondPass?.takeIf { it.matches(gw, gh) } ?: run {
                secondPass?.release()
                RenderTarget(gw, gh, mipmap = false, halfFloat = halfFloatTargets).also { secondPass = it }
            }

            blurProgram.use()
            blurProgram.float("uSigma", (sigma / down).toFloat())

            a.bind()
            blurProgram.texture("uTex", 0, bright.texture)
            // The half-size copy is already one level down.
            blurProgram.float("uLod", log2(down / 2f))
            blurProgram.vec2("uStep", down.toFloat() / width, 0f)
            drawQuad(blurProgram, FULL_CLIP, UNIT_RECT)

            b.bind()
            blurProgram.texture("uTex", 0, a.texture)
            blurProgram.float("uLod", 0f)
            blurProgram.vec2("uStep", 0f, 1f / gh)
            drawQuad(blurProgram, FULL_CLIP, UNIT_RECT)
            ready = true
        }

        fun release() {
            brightTarget?.release(); brightTarget = null
            firstPass?.release(); firstPass = null
            secondPass?.release(); secondPass = null
            ready = false
        }
    }

    /**
     * Runs step 3 into the currently bound framebuffer and viewport.
     *
     * @param clipRect where to draw, in clip space (x0, y0, x1, y1); y0 receives the image top.
     * @param geoUvRect which part of the geometry texture to draw (origin.xy, size.zw).
     * @param imageMap maps geometry UVs to positions in the whole output (origin.xy, size.zw).
     * @param lut the table for [Adjustments.look], or null when it is off or not available.
     * @param working the color space of the source pixels, which the adjustments work in.
     * @param output the color space to write: sRGB for the screen, the chosen profile for export.
     * @param masks local adjustments; [posToSource] maps output positions (0..1) to source
     *   positions (0..1), and [sourceWidth] x [sourceHeight] gives the source's shape.
     * @param subjects what the subject masks cover; until it is known they are empty.
     * @param showMask index of the mask to tint red, or -1.
     * @param removeFringes removes purple and green fringes along high-contrast edges.
     * @param defringe manual fringe removal: amounts and hue ranges for purple and green.
     * @param showPointColor index in [Adjustments.pointColors] whose range is shown, or -1.
     * @param backdrop the picture behind the cutout (sRGB), for a [Background.IMAGE] cutout.
     * @param gainMap writes the HDR gain map of the edit instead of its picture (see [Hdr]).
     */
    fun renderColor(
        adjustments: Adjustments,
        lut: CubeLut?,
        clipRect: FloatArray,
        geoUvRect: FloatArray,
        imageMap: FloatArray,
        outputWidth: Int,
        outputHeight: Int,
        compareSplit: Float,
        composite: Boolean,
        working: ColorProfile = ColorProfile.SRGB,
        output: ColorProfile = ColorProfile.SRGB,
        background: FloatArray = floatArrayOf(0f, 0f, 0f),
        masks: List<LocalAdjustment> = emptyList(),
        posToSource: Homography = Homography.IDENTITY,
        sourceWidth: Int = 1,
        sourceHeight: Int = 1,
        subjects: Subjects? = null,
        showMask: Int = -1,
        histogramSample: Boolean = false,
        showClipping: Boolean = false,
        lens: LensMapping? = null,
        showPointColor: Int = -1,
        removeFringes: Boolean = false,
        defringe: Defringe = Defringe(),
        backdrop: Bitmap? = null,
        rawColor: RawColor? = null,
        profileLut: CubeLut? = null,
        gainMap: Boolean = false,
    ) {
        val geoTarget = checkNotNull(geo) { "renderIntermediate() must run first" }
        val blurred = checkNotNull(blurB)
        val p = colorProgram
        p.use()
        p.texture("uGeo", 0, geoTarget.texture)
        p.texture("uBlur", 1, blurred.texture)
        p.vec2("uGeoTexel", 1f / geoTarget.width, 1f / geoTarget.height)
        p.vec4("uImgMap", imageMap)
        val long = max(outputWidth, outputHeight).toFloat()
        p.vec2("uAspect", outputWidth / long, outputHeight / long)
        p.float("uLongEdgePx", long)

        val wb = ShaderParams.whiteBalanceGains(adjustments)
        p.vec3("uWb", wb[0], wb[1], wb[2])
        // An imported DNG camera profile brings its own color matrices for the sensor.
        val dcp = profileLut?.camera?.takeIf { adjustments.profile.isActive && adjustments.profile.lutId != null }
        val rawWb = rawColor?.takeIf { working == it.developedIn }?.correction(adjustments.rawWhiteBalance, dcp)
        p.int("uRawWbOn", if (rawWb != null) 1 else 0)
        if (rawWb != null) p.mat3("uRawWb", Mat3.toGl(rawWb))
        val calibration = adjustments.calibration
        p.int("uCalibOn", if (calibration.primariesNeutral) 0 else 1)
        if (!calibration.primariesNeutral) p.mat3("uCalib", Mat3.toGl(calibration.matrix(working.luma)))
        p.int("uShadowTintOn", if (calibration.shadowTint == 0f) 0 else 1)
        if (calibration.shadowTint != 0f) {
            val g = Calibration.shadowTintGains(calibration.shadowTint, working.luma)
            p.vec3("uShadowTint", g[0], g[1], g[2])
        }
        // An imported profile comes from the caller's library; built-in ones are baked here.
        val profile = adjustments.profile
        val profileTable = if (!profile.isActive) null else if (profile.lutId != null) profileLut else Profiles.lut(profile.id)
        p.int("uProfileOn", if (profileTable != null) 1 else 0)
        // The sampler must always point at a 3D texture, even when unused.
        GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, profileTexture(profileTable))
        p.int("uProfileLut", 6)
        if (profileTable != null) {
            val n = profileTable.size.toFloat()
            p.float("uProfileAmount", profile.amount.coerceIn(0f, Profile.MAX_AMOUNT))
            p.float("uProfileScale", (n - 1f) / n)
            p.float("uProfileOffset", 0.5f / n)
        }
        // Imported tables are made for sRGB, like looks; built-in ones work in any space.
        val profileConvert = profileTable != null && profile.lutId != null && working != ColorProfile.SRGB
        p.int("uProfileConvert", if (profileConvert) 1 else 0)
        p.float("uExposure", adjustments.exposure)
        p.float("uContrast", adjustments.contrast)
        p.float("uHighlights", adjustments.highlights)
        p.float("uShadows", adjustments.shadows)
        p.float("uWhites", adjustments.whites)
        p.float("uBlacks", adjustments.blacks)
        p.float("uVibrance", adjustments.vibrance)
        p.float("uSaturation", adjustments.saturation)
        p.float("uSharpness", adjustments.sharpness)
        p.float("uSharpnessRadius", adjustments.sharpnessRadius.coerceIn(0.5f, 3f))
        p.float("uSharpnessMasking", adjustments.sharpnessMasking.coerceIn(0f, 1f))
        p.float("uTextureAmount", adjustments.texture.coerceIn(-1f, 1f))
        p.float("uClarity", adjustments.clarity)
        p.float("uDehaze", adjustments.dehaze)
        p.float("uVignette", adjustments.vignette)
        if (adjustments.vignette != 0f) {
            p.vec4("uVignetteShape", floatArrayOf(
                adjustments.vignetteMidpoint.coerceIn(0f, 1f),
                adjustments.vignetteFeather.coerceIn(0f, 1f),
                adjustments.vignetteRoundness.coerceIn(0f, 1f),
                adjustments.vignetteHighlights.coerceIn(0f, 1f),
            ))
        }
        val glowOn = glowBlur.ready && adjustments.glow > 0f
        p.float("uGlow", if (glowOn) adjustments.glow.coerceIn(0f, 1f) else 0f)
        p.int("uGlowEncoded", if (halfFloatTargets) 0 else 1)
        // The samplers must always point at a texture, even when unused.
        p.texture("uGlowTex", 8, if (glowOn) glowBlur.texture else blurred.texture)
        val halationOn = halationBlur.ready && adjustments.halation > 0f
        p.float("uHalation", if (halationOn) adjustments.halation.coerceIn(0f, 1f) else 0f)
        p.texture("uHalTex", 9, if (halationOn) halationBlur.texture else blurred.texture)
        val motion = ShaderParams.motionVector(adjustments)
        val zoom = ShaderParams.zoomUniform(adjustments)
        p.int("uStreakOn", if (motion[0] != 0f || motion[1] != 0f || zoom[2] > 0f) 1 else 0)
        p.vec2("uMotion", motion[0], motion[1])
        p.vec3("uZoom", zoom[0], zoom[1], zoom[2])
        val rays = ShaderParams.lightRays(adjustments)
        p.int("uRaysOn", if (rays != null) 1 else 0)
        val raysSource = if (overviewReady) overview!! else geoTarget
        p.int("uRaysOverview", if (overviewReady) 1 else 0)
        p.texture("uRaysTex", 10, raysSource.texture)
        p.vec2("uRaysTexSize", raysSource.width.toFloat(), raysSource.height.toFloat())
        if (rays != null) p.vec4("uRays", floatArrayOf(rays.x, rays.y, rays.reach, rays.amount))
        p.float("uGrain", adjustments.grain)
        p.float("uGrainCell", ShaderParams.grainCellFraction(adjustments))
        p.vec4("uGrainShape", ShaderParams.grainShape(adjustments))
        val manualFringes = defringe.sanitized()
        p.int("uDefringe", if (removeFringes || manualFringes.isActive) 1 else 0)
        p.int("uDefringeAuto", if (removeFringes) 1 else 0)
        p.vec4("uFringePurple", floatArrayOf(manualFringes.purpleHueLow, manualFringes.purpleHueHigh, manualFringes.purpleAmount, 0f))
        p.vec4("uFringeGreen", floatArrayOf(manualFringes.greenHueLow, manualFringes.greenHueHigh, manualFringes.greenAmount, 0f))
        p.float("uLumaNr", adjustments.noiseReduction)
        p.float("uChromaNr", adjustments.colorNoiseReduction)
        p.float("uMoire", adjustments.moire.coerceIn(0f, 1f))
        val curvesOn = !adjustments.curves.isIdentity
        p.float("uCurvesOn", if (curvesOn) 1f else 0f)
        p.texture("uCurve", 2, curveLut(adjustments.curves))
        val hslOn = !adjustments.hsl.isIdentity
        p.float("uHslOn", if (hslOn) 1f else 0f)
        if (hslOn) p.vec3Array("uHsl", ShaderParams.hslUniform(adjustments))
        val points = ShaderParams.pointColorUniforms(adjustments.pointColors, showPointColor)
        p.int("uPointCount", points.count)
        p.int("uPointShow", points.shown)
        if (points.count > 0) {
            p.vec4Array("uPointSample", points.samples)
            p.vec3Array("uPointShift", points.shifts)
        }
        val grade = adjustments.colorGrade
        p.int("uGradeOn", if (grade.isNeutral) 0 else 1)
        if (!grade.isNeutral) {
            p.vec3Array("uGrade", ShaderParams.gradeUniform(grade))
            p.float("uGradeBalance", grade.balance.coerceIn(-1f, 1f))
        }
        val monochrome = adjustments.monochrome
        p.int("uMonochrome", if (monochrome.enabled) 1 else 0)
        if (monochrome.enabled) {
            val bands = monochrome.uniform()
            p.vec4("uMonoLow", bands.copyOfRange(0, 4))
            p.vec4("uMonoHigh", bands.copyOfRange(4, 8))
        }
        val lutOn = lut != null && adjustments.look.isActive
        p.float("uLutOn", if (lutOn) 1f else 0f)
        // The sampler must always point at a 3D texture, even when unused.
        val lutTex = lutTexture(if (lutOn) lut else uploadedLut)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
        p.int("uLut", 3)
        if (lutOn) {
            val n = lut!!.size.toFloat()
            p.float("uLutAmount", adjustments.look.amount.coerceIn(0f, 1f))
            p.float("uLutScale", (n - 1f) / n)
            p.float("uLutOffset", 0.5f / n)
        }
        val luma = working.luma
        p.vec3("uLuma", luma[0].toFloat(), luma[1].toFloat(), luma[2].toFloat())
        val lutConvert = lutOn && working != ColorProfile.SRGB
        p.float("uLutConvert", if (lutConvert) 1f else 0f)
        if (lutConvert || profileConvert) {
            p.mat3("uToSrgb", Mat3.toGl(working.conversionTo(ColorProfile.SRGB)))
            p.mat3("uFromSrgb", Mat3.toGl(ColorProfile.SRGB.conversionTo(working)))
        }
        val outConvert = working != output
        p.float("uOutConvert", if (outConvert) 1f else 0f)
        if (outConvert) {
            p.mat3("uOutM", Mat3.toGl(working.conversionTo(output)))
            p.float("uOutGamma", output.gamma.toFloat())
        }
        // Until the depth is known (or when it cannot be estimated) a depth mask selects
        // nothing: an inverted one would otherwise blur or change the whole photo.
        val mu = ShaderParams.maskUniforms(masks.map {
            if (it.enabled && it.mask.selections().any { m -> m.type == MaskType.DEPTH } && subjects?.depth == null) it.copy(enabled = false) else it
        })
        p.int("uMaskCount", mu.count)
        setLens(p, lens)
        val shown = if (showMask in 0 until mu.count) showMask else -1
        p.int("uShowMask", shown)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, brushTexture(masks, sourceWidth, sourceHeight, subjects))
        p.int("uBrush", 4)
        // Fog and added light need the depth of the photo; until it is known they do nothing.
        val depth = subjects?.depth?.takeIf { ShaderParams.usesDepth(adjustments) }
        p.int("uDepthOn", if (depth != null) 1 else 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE11)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexture(depth))
        p.int("uDepth", 11)
        if (depth != null) {
            val fog = ShaderParams.fogUniform(adjustments)
            p.vec2("uFog", fog[0], fog[1])
            val fogColor = ShaderParams.fogColor(adjustments)
            p.vec3("uFogColor", fogColor[0], fogColor[1], fogColor[2])
            p.vec4("uRelight", ShaderParams.relightUniform(adjustments))
            val light = ShaderParams.relightColor(adjustments)
            p.vec3("uRelightColor", light[0], light[1], light[2])
        }
        if (mu.count > 0 || shown >= 0 || depth != null) {
            p.mat3("uPosToSrc", posToSource.toGlMat3())
            val srcLong = max(sourceWidth, sourceHeight).toFloat()
            p.vec2("uSrcAspect", sourceWidth / srcLong, sourceHeight / srcLong)
            p.vec4Array("uMaskGeo", mu.geo)
            p.vec4Array("uMaskOpt", mu.opt)
            p.vec4Array("uMaskRange", mu.range)
            p.vec4Array("uLocA", mu.locA)
            p.vec4Array("uLocB", mu.locB)
            p.vec4Array("uLocC", mu.locC)
            p.vec4Array("uLocEffects", mu.effects)
            p.floatArray("uLocBlur", mu.blur)
            p.floatArray("uLocMoire", mu.moire)
            p.vec4Array("uLocGrade", mu.grade)
        }
        // The sampler must always point at a texture, even when no mask has a curve.
        p.texture("uLocCurves", 7, maskCurvesLut(masks))
        p.int("uMoireOn", if (adjustments.moire > 0f || mu.removesMoire) 1 else 0)
        p.int("uLensBlurOn", if (mu.lensBlur) 1 else 0)
        val cutout = LocalAdjustment.cutoutIndex(masks).takeIf { it < mu.count } ?: -1
        p.int("uCutout", cutout)
        p.vec4("uCutoutFill", if (cutout >= 0) ShaderParams.cutoutFill(masks[cutout], working) else FloatArray(4))
        val backdropOn = cutout >= 0 && masks[cutout].background == Background.IMAGE && backdrop != null
        p.int("uBackdropOn", if (backdropOn) 1 else 0)
        // The sampler must always point at a texture, even when unused.
        p.texture("uBackdrop", 5, backdropTexture(if (backdropOn) backdrop else null))
        if (backdropOn) {
            val uv = ShaderParams.backdropUv(
                outputWidth, outputHeight, backdrop!!.width, backdrop.height, masks[cutout].backgroundPlacement,
            )
            p.mat3("uBackdropUv", uv.toGlMat3())
            val convert = working != ColorProfile.SRGB
            p.int("uBackdropConvert", if (convert) 1 else 0)
            if (convert) p.mat3("uBackdropM", Mat3.toGl(ColorProfile.SRGB.conversionTo(working)))
        }
        p.float("uCompare", compareSplit)
        p.float("uComposite", if (composite) 1f else 0f)
        p.int("uHistogramSample", if (histogramSample) 1 else 0)
        p.int("uShowClipping", if (showClipping) 1 else 0)
        p.vec3("uBg", background[0], background[1], background[2])
        p.int("uHdrOn", if (adjustments.hdr) 1 else 0)
        p.float("uHdrHeadroom", adjustments.hdrHeadroom.coerceIn(Hdr.MIN_HEADROOM, Hdr.MAX_HEADROOM))
        p.float("uHdrLift", adjustments.hdrHighlights.coerceIn(0f, 1f))
        p.int("uHdrOut", if (gainMap) 1 else 0)
        drawQuad(p, clipRect, geoUvRect)
    }

    private fun setLens(program: GlProgram, lens: LensMapping?) {
        program.int("uLensOn", if (lens != null) 1 else 0)
        if (lens != null) {
            program.vec3("uLensAxes", lens.axisX.toFloat(), lens.axisY.toFloat(), lens.scale.toFloat())
            program.vec4("uLensDist", lens.profile.distortion.take(4).map(Double::toFloat).toFloatArray())
            program.float("uLensDist4", lens.profile.distortion[4].toFloat())
            program.vec2("uLensFish", lens.profile.projection.ordinal.toFloat(), lens.profile.focal.toFloat())
        }
    }

    /** 256x1 lookup texture for [curves], re-uploaded only when the curves change. */
    private fun curveLut(curves: Curves): Int {
        if (curveTexture != 0 && curves == uploadedCurves) return curveTexture
        if (curveTexture == 0) curveTexture = GlUtil.genTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curveTexture)
        GlUtil.setSampling(mipmap = false)
        val data = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.nativeOrder()).put(curves.toLut())
        data.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 256, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, data,
        )
        uploadedCurves = curves
        return curveTexture
    }

    /** 256x8 lookup with one row per mask's curve, re-uploaded only when those curves change. */
    private fun maskCurvesLut(masks: List<LocalAdjustment>): Int {
        val curves = List(LocalAdjustment.MAX) { masks.getOrNull(it)?.curves }
        if (maskCurveTexture != 0 && curves == uploadedMaskCurves) return maskCurveTexture
        if (maskCurveTexture == 0) maskCurveTexture = GlUtil.genTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE7)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskCurveTexture)
        GlUtil.setSampling(mipmap = false)
        val bytes = ShaderParams.maskCurvesLut(masks)
        val data = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes)
        data.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 256, LocalAdjustment.MAX, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, data,
        )
        uploadedMaskCurves = curves
        return maskCurveTexture
    }

    /**
     * Mipmapped texture for [backdrop], re-uploaded only when it changes; with none, whatever
     * is there (or a 1x1 placeholder) keeps the sampler valid.
     */
    private fun backdropTexture(backdrop: Bitmap?): Int {
        if (backdropTexture != 0 && (backdrop == null || backdrop === uploadedBackdrop)) return backdropTexture
        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        val bitmap = backdrop ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        backdropTexture = GlUtil.uploadBitmap(bitmap, backdropTexture)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GlUtil.setSampling(mipmap = true)
        if (backdrop == null) bitmap.recycle()
        uploadedBackdrop = backdrop
        return backdropTexture
    }

    /**
     * 3D texture for [lut], re-uploaded only when it changes. Half-float storage keeps smooth
     * gradients free of banding and is filterable on every GLES 3.0 device (and WebGL 2).
     * With no LUT it holds a 2x2x2 identity so the sampler stays valid.
     */
    private fun lutTexture(lut: CubeLut?): Int {
        if (lutTexture != 0 && (lut == null || lut === uploadedLut)) return lutTexture
        if (lutTexture == 0) lutTexture = GlUtil.genTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        upload3d(lutTexture, lut ?: IDENTITY_LUT)
        uploadedLut = lut
        return lutTexture
    }

    /** Like [lutTexture], for the profile's table on texture unit 6. */
    private fun profileTexture(lut: CubeLut?): Int {
        if (profileTexture != 0 && (lut == null || lut === uploadedProfile)) return profileTexture
        if (profileTexture == 0) profileTexture = GlUtil.genTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
        upload3d(profileTexture, lut ?: IDENTITY_LUT)
        uploadedProfile = lut
        return profileTexture
    }

    /** Fills the 3D [texture], bound to the active unit, with [table]. */
    private fun upload3d(texture: Int, table: CubeLut) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texture)
        for (param in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_TEXTURE_WRAP_R)) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, param, GLES30.GL_CLAMP_TO_EDGE)
        }
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        val data = ByteBuffer.allocateDirect(table.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        data.put(table.data).position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB16F, table.size, table.size, table.size, 0,
            GLES30.GL_RGB, GLES30.GL_FLOAT, data,
        )
    }

    /**
     * Texture of the depth of the photo ([DepthMap]'s values over the source as stored), uploaded
     * again only when the map changes; with none, whatever is there (or a 1x1 placeholder) keeps
     * the sampler valid.
     */
    private fun depthTexture(depth: DepthMap?): Int {
        if (depthTexture != 0 && (depth == null || depth === uploadedDepth)) return depthTexture
        if (depthTexture == 0) depthTexture = GlUtil.genTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE11)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexture)
        GlUtil.setSampling(mipmap = false)
        val w = depth?.width ?: 1
        val h = depth?.height ?: 1
        val data = ByteBuffer.allocateDirect(w * h).order(ByteOrder.nativeOrder())
        if (depth != null) data.put(depth.map.data)
        data.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, data)
        uploadedDepth = depth
        return depthTexture
    }

    /**
     * Texture array with one layer per mask index, holding the rasters of the brush and
     * subject masks. Layers are re-uploaded only when their strokes or [subjects] change.
     * Without such masks it is a 1x1 texture, so the sampler stays valid.
     */
    private fun brushTexture(masks: List<LocalAdjustment>, sourceWidth: Int, sourceHeight: Int, subjects: Subjects?): Int {
        val hasBrush = masks.take(LocalAdjustment.MAX).any { it.mask.usesRaster }
        val size = if (hasBrush) {
            BrushRaster.size(sourceWidth, sourceHeight)
        } else {
            brushTextureSize ?: PxSize(1, 1)
        }
        if (brushTexture == 0 || size != brushTextureSize) {
            if (brushTexture == 0) brushTexture = GlUtil.genTexture()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, brushTexture)
            for (param in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) {
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, param, GLES30.GL_CLAMP_TO_EDGE)
            }
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexImage3D(
                GLES30.GL_TEXTURE_2D_ARRAY, 0, GLES30.GL_R8, size.width, size.height, LocalAdjustment.MAX, 0,
                GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null,
            )
            brushTextureSize = size
            brushRasters.fill(null)
        }
        if (!hasBrush) return brushTexture
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, brushTexture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        masks.take(LocalAdjustment.MAX).forEachIndexed { i, local ->
            if (!local.mask.usesRaster) return@forEachIndexed
            // A new raster is uploaded even when empty: the layer may hold another photo's paint.
            val created = brushRasters[i] == null
            val raster = brushRasters[i] ?: CompoundRaster(sourceWidth, sourceHeight).also { brushRasters[i] = it }
            if (raster.sync(local.mask, subjects) || created) {
                val buffer = brushUpload?.takeIf { it.capacity() == raster.data.size }
                    ?: ByteBuffer.allocateDirect(raster.data.size).also { brushUpload = it }
                buffer.clear()
                buffer.put(raster.data).position(0)
                GLES30.glTexSubImage3D(
                    GLES30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, i, raster.width, raster.height, 1,
                    GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buffer,
                )
            }
        }
        return brushTexture
    }

    private fun drawQuad(program: GlProgram, clipRect: FloatArray, srcRect: FloatArray) {
        program.vec4("uDst", clipRect)
        program.vec4("uSrc", srcRect)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun release() {
        geo?.release(); geo = null
        blurA?.release(); blurA = null
        blurB?.release(); blurB = null
        glowBlur.release()
        halationBlur.release()
        overview?.release(); overview = null
        overviewReady = false
        GlUtil.deleteTexture(curveTexture); curveTexture = 0
        GlUtil.deleteTexture(maskCurveTexture); maskCurveTexture = 0; uploadedMaskCurves = null
        GlUtil.deleteTexture(lutTexture); lutTexture = 0
        GlUtil.deleteTexture(profileTexture); profileTexture = 0
        uploadedProfile = null
        GlUtil.deleteTexture(brushTexture); brushTexture = 0
        GlUtil.deleteTexture(depthTexture); depthTexture = 0
        uploadedDepth = null
        GlUtil.deleteTexture(backdropTexture); backdropTexture = 0
        uploadedBackdrop = null
        brushTextureSize = null
        brushRasters.fill(null)
        uploadedLut = null
        geometryProgram.release()
        blurProgram.release()
        colorProgram.release()
        glowBrightProgram.release()
        GLES30.glDeleteBuffers(1, intArrayOf(quad), 0)
    }

    companion object {
        /** Whole viewport; y0 = -1 so the image top lands in buffer row 0. */
        val FULL_CLIP = floatArrayOf(-1f, -1f, 1f, 1f)
        val UNIT_RECT = floatArrayOf(0f, 0f, 1f, 1f)
        private val IDENTITY_LUT = CubeLut(null, 2, floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 1f, 0f, 1f, 0f, 1f, 1f, 1f, 1f, 1f))
    }
}

/** A linked program with cached uniform locations. */
internal class GlProgram(vertex: String, fragment: String) {
    private val id = GlUtil.compileProgram(vertex, fragment)
    private val locations = HashMap<String, Int>()

    fun use() = GLES30.glUseProgram(id)

    private fun loc(name: String) = locations.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun float(name: String, v: Float) = GLES30.glUniform1f(loc(name), v)
    fun int(name: String, v: Int) = GLES30.glUniform1i(loc(name), v)
    fun vec2(name: String, x: Float, y: Float) = GLES30.glUniform2f(loc(name), x, y)
    fun ivec2(name: String, x: Int, y: Int) = GLES30.glUniform2i(loc(name), x, y)
    fun vec3(name: String, x: Float, y: Float, z: Float) = GLES30.glUniform3f(loc(name), x, y, z)
    fun vec4(name: String, v: FloatArray) = GLES30.glUniform4f(loc(name), v[0], v[1], v[2], v[3])
    fun floatArray(name: String, v: FloatArray) = GLES30.glUniform1fv(loc(name), v.size, v, 0)
    fun vec2Array(name: String, v: FloatArray) = GLES30.glUniform2fv(loc(name), v.size / 2, v, 0)
    fun vec3Array(name: String, v: FloatArray) = GLES30.glUniform3fv(loc(name), v.size / 3, v, 0)
    fun vec4Array(name: String, v: FloatArray) = GLES30.glUniform4fv(loc(name), v.size / 4, v, 0)
    fun mat3(name: String, m: FloatArray) = GLES30.glUniformMatrix3fv(loc(name), 1, false, m, 0)
    fun mat4(name: String, m: FloatArray) = GLES30.glUniformMatrix4fv(loc(name), 1, false, m, 0)

    fun texture(name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(loc(name), unit)
    }

    fun release() = GLES30.glDeleteProgram(id)
}
