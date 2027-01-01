// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Rect
import android.net.Uri
import android.opengl.GLES30
import io.github.steve_linux.photograin.data.AiDenoiseSource
import io.github.steve_linux.photograin.data.DenoiseCache
import io.github.steve_linux.photograin.data.AiDenoiser
import io.github.steve_linux.photograin.data.AiStyleSource
import io.github.steve_linux.photograin.data.AiStylizer
import io.github.steve_linux.photograin.data.AiUpscaleSource
import io.github.steve_linux.photograin.data.ColorSpaces
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.data.HalfFloats
import io.github.steve_linux.photograin.data.RegionSource
import io.github.steve_linux.photograin.data.Retoucher
import io.github.steve_linux.photograin.math.Affine
import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.model.ArtStyle
import io.github.steve_linux.photograin.model.LensCorrection
import io.github.steve_linux.photograin.model.lensCorrection
import io.github.steve_linux.photograin.model.LensMapping
import io.github.steve_linux.photograin.math.then
import io.github.steve_linux.photograin.math.Vec2
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.FrameStyle
import io.github.steve_linux.photograin.model.GeometryMapper
import io.github.steve_linux.photograin.model.Hdr
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.RetouchSpot
import io.github.steve_linux.photograin.model.Subjects
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Renders an edit at full (or reduced) resolution, tile by tile, so images far larger than
 * the GPU's texture limit can be exported. Each tile decodes only the part of the original
 * it needs. Blocking: call from a background thread.
 */
object Exporter {
    private const val TILE = 1024

    /**
     * Larger tiles for AI enlargement and noise reduction: every tile also runs the model on its
     * margin, which at 1024 px roughly doubles the work.
     */
    private const val AI_TILE = 2048

    /**
     * Largest enlarged output, in pixels: the whole photo is held in memory as one bitmap
     * before encoding (4 bytes a pixel, so about 190 MB).
     */
    const val MAX_UPSCALED_PIXELS = 48_000_000L

    /** Size of the exported file: the photo (see [imageSize]) plus its frame. */
    fun outputSize(source: PxSize, base: BaseOrientation, edit: EditState, maxLongEdge: Int?, upscale: Int = 1): PxSize =
        edit.frame.layout(imageSize(source, base, edit, maxLongEdge, upscale)).size

    /**
     * Size of the photo itself for [edit] when the long edge is limited to [maxLongEdge] (null =
     * full size) or the photo is enlarged [upscale] times, up to [MAX_UPSCALED_PIXELS].
     */
    fun imageSize(source: PxSize, base: BaseOrientation, edit: EditState, maxLongEdge: Int?, upscale: Int = 1): PxSize {
        val full = GeometryMapper(source.width, source.height, base, edit.geometry).outputSize
        val scale = scaleFor(full, maxLongEdge, upscale)
        return PxSize(max(1, (full.width * scale).roundToInt()), max(1, (full.height * scale).roundToInt()))
    }

    /** Whether [upscale] had to be reduced to stay within [MAX_UPSCALED_PIXELS]. */
    fun upscaleLimited(source: PxSize, base: BaseOrientation, edit: EditState, upscale: Int): Boolean {
        val full = GeometryMapper(source.width, source.height, base, edit.geometry).outputSize
        return upscale > 1 && scaleFor(full, null, upscale) < upscale
    }

    /**
     * The source to render and the options to render it with: [original] without its noise when
     * the edit asks for the AI noise reduction (and its pack is installed), in the edit's artistic
     * style when it has one (see [AiStyleSource]), and for an AI
     * enlargement already enlarged by Real-ESRGAN, rendered at its own size. With [uri], the
     * photo [original] was opened from, the noise reduction is kept on disk for the next export.
     */
    fun prepare(
        context: Context,
        original: RegionSource,
        base: BaseOrientation,
        edit: EditState,
        options: ExportOptions,
        uri: Uri? = null,
    ): Pair<RegionSource, ExportOptions> {
        // The AI noise reduction comes first: the enlargement and every edit start from its result.
        val amount = edit.adjustments.aiDenoise
        val denoised = if (amount > 0f && AiDenoiser.isAvailable(context)) {
            AiDenoiseSource(context, original, amount, uri?.let { DenoiseCache.folder(context, it) })
        } else {
            original
        }
        // Then the artistic style, which every other edit starts from.
        val a = edit.adjustments
        val style = ArtStyle.of(a)
        val source = if (style != null && a.artStyleAmount > 0f && AiStylizer.isAvailable(context, style)) {
            AiStyleSource(context, denoised, base, style, a.artStyleAmount, a.artStyleA, a.artStyleB, a.artStyleCode)
        } else {
            denoised
        }
        if (!options.aiUpscale || options.upscale <= 1) return source to options
        val full = GeometryMapper(source.width, source.height, base, edit.geometry).outputSize
        val factor = scaleFor(full, null, options.upscale)
        if (factor <= 1.0) return source to options
        return AiUpscaleSource(context, source, factor, options.aiUpscaleDenoise) to options.copy(upscale = 1, maxLongEdge = null)
    }

    private fun scaleFor(full: PxSize, maxLongEdge: Int?, upscale: Int): Double {
        if (upscale > 1) {
            val pixels = full.width.toDouble() * full.height
            return max(1.0, min(upscale.toDouble(), sqrt(MAX_UPSCALED_PIXELS / pixels)))
        }
        return if (maxLongEdge == null || full.longEdge <= maxLongEdge) 1.0 else maxLongEdge.toDouble() / full.longEdge
    }

    /** Takes the photo as it is rendered: the first [rows] rows of [band] are those from [top] on. The bitmap is reused. */
    fun interface Band {
        fun write(band: Bitmap, top: Int, rows: Int)
    }

    /** Whether [edit] can be rendered in bands: nothing is drawn over or around the whole photo at the end. */
    fun canBand(edit: EditState): Boolean = edit.frame.style == FrameStyle.NONE && edit.shapes.isEmpty() && edit.texts.isEmpty()

    private fun largestTile(source: RegionSource) = if (source is AiUpscaleSource || source is AiDenoiseSource) AI_TILE else TILE

    /**
     * Renders [edit] of [source]. [subjects] is what its subject masks cover (see
     * SubjectSegmenter.forEdit). With [opaque], for formats without transparency, what a
     * cutout leaves transparent turns white. [inpaint] fills the object removal spots (see
     * ObjectRemover.with); without it they are left out. [backdrop] is the picture behind a
     * cutout whose background is a photo (see Backdrops.forEdit). With [gainMap], an edit in HDR
     * also gets its gain map attached (see [UltraHdr]), where this Android supports it, so a JPEG
     * of it is saved as Ultra HDR; without it, or elsewhere, the export is the SDR picture.
     * With [onBand] the bitmap returned is only the last band, to recycle.
     */
    fun render(
        source: RegionSource,
        base: BaseOrientation,
        edit: EditState,
        lut: CubeLut?,
        maxLongEdge: Int?,
        output: ColorProfile,
        upscale: Int = 1,
        deep: Boolean = false,
        subjects: Subjects? = null,
        opaque: Boolean = false,
        inpaint: Retoucher.Inpaint? = null,
        lensCorrection: LensCorrection? = null,
        backdrop: Bitmap? = null,
        /** The table of an imported profile (see LookLibrary.profileLut); built-in ones need none. */
        profileLut: CubeLut? = null,
        gainMap: Boolean = false,
        /** See [Band]: given, the photo is handed over in bands and never held whole in memory. */
        onBand: Band? = null,
        onProgress: (Float) -> Unit,
    ): Bitmap {
        require(onBand == null || canBand(edit) && opaque && !gainMap)
        val mapper = GeometryMapper(source.width, source.height, base, edit.geometry, LocalAdjustment.subjectPlacement(edit.masks))
        val lens = edit.lensCorrection(lensCorrection)?.mapping(source.width, source.height)
        val full = mapper.outputSize
        val scale = scaleFor(full, maxLongEdge, upscale)
        val out = imageSize(PxSize(source.width, source.height), base, edit, maxLongEdge, upscale)
        val layout = edit.frame.layout(out)
        // Enlarging needs a sharper filter than bilinear; a 1:1 export takes pixels as they are.
        val cubic = scale > 1.01
        // Output pixel -> source pixel, including the export scale.
        val outToSource = Affine.scale(full.width.toDouble() / out.width, full.height.toDouble() / out.height)
            .then(mapper.outputToSource())

        // The bitmaps are tagged with the output space so the encoder embeds its ICC profile. Tiles and
        // result share it, so drawing one onto the other copies the pixels without converting them.
        val colorSpace = ColorSpaces.of(output)
        return OffscreenGl().use {
            val pipeline = Pipeline()
            // A 16-bit export keeps the half-float precision the pipeline works in, where the GPU can render it.
            val halfFloat = deep && pipeline.halfFloatTargets
            val config = if (halfFloat) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888
            val bytesPerPixel = if (halfFloat) 8 else 4
            val resultHasAlpha = !opaque && edit.frame.style == FrameStyle.NONE
            // In bands, one row of tiles: they can only get smaller than this (see below).
            val resultHeight = if (onBand == null) layout.size.height else min(largestTile(source), layout.size.height)
            val result = Bitmap.createBitmap(layout.size.width, resultHeight, config, resultHasAlpha, colorSpace)
            val canvas = Canvas(result)
            // The gain map, at a quarter of the pixels; where there is no photo (the frame) it adds nothing.
            val gainScale = Hdr.GAIN_MAP_SCALE
            val gain = if (gainMap && edit.adjustments.hdr && UltraHdr.supported) {
                Bitmap.createBitmap(
                    ceil(layout.size.width / gainScale.toDouble()).toInt(),
                    ceil(layout.size.height / gainScale.toDouble()).toInt(),
                    Bitmap.Config.ARGB_8888,
                ).also { it.eraseColor(Color.BLACK) }
            } else {
                null
            }
            val gainCanvas = gain?.let(::Canvas)
            val gainPaint = Paint(Paint.FILTER_BITMAP_FLAG)
            // Colors given in sRGB are converted to the bitmap's space by the canvas.
            fun paintBackground() {
                if (edit.frame.style != FrameStyle.NONE) {
                    canvas.drawColor(edit.frame.color)
                } else if (opaque) {
                    canvas.drawColor(Color.WHITE)
                }
            }
            paintBackground()
            try {
                val margin = ShaderParams.tileMarginPx(out.longEdge, edit.masks, edit.adjustments)
                val maxTex = pipeline.maxTextureSize
                // Decoding at a lower sample size is enough when the export itself is downscaled.
                var sample = 1
                while (sample * 2 <= 1.0 / scale) sample *= 2
                var tile = largestTile(source)
                val stretch = mapper.perspectiveStretch()
                fun fitsTexture(tileSize: Int): Boolean {
                    if (lens == null) return regionSpan(tileSize, margin, scale, sample) * stretch <= maxTex
                    for (y in 0 until out.height step tileSize) for (x in 0 until out.width step tileSize) {
                        val region = sourceBounds(
                            outToSource, x - margin, y - margin, min(tileSize, out.width - x) + 2 * margin,
                            min(tileSize, out.height - y) + 2 * margin, source.width, source.height, lens,
                        )
                        if (maxOf(region.width(), region.height()).toLong() > maxTex.toLong() * sample) return false
                    }
                    return true
                }
                while (tile > 256 && !fitsTexture(tile)) tile /= 2
                // The light rays gather from the whole photo, which no tile holds.
                val overviewTexture = if (ShaderParams.lightRays(edit.adjustments) != null) {
                    renderOverview(pipeline, source, outToSource, out, lens)
                } else {
                    0
                }

                val cols = ceil(out.width / tile.toDouble()).toInt()
                val rows = ceil(out.height / tile.toDouble()).toInt()
                val tileBitmaps = HashMap<Long, Bitmap>()
                val pixels = ByteBuffer.allocateDirect(tile * tile * bytesPerPixel).order(ByteOrder.nativeOrder())
                val floats = if (halfFloat) ByteBuffer.allocateDirect(tile * tile * 16).order(ByteOrder.nativeOrder()) else null
                var sourceTexture = 0
                val target = RenderTargetHolder(halfFloat)
                val gainTarget = RenderTargetHolder(halfFloat = false)
                val gainTiles = HashMap<Long, Bitmap>()
                // Spots crossing several tiles are worked out once.
                val patches = HashMap<RetouchSpot, Retoucher.Patch>()

                for (row in 0 until rows) for (col in 0 until cols) {
                    if (onBand != null && col == 0 && row > 0) paintBackground()
                    val tx = col * tile
                    val ty = row * tile
                    val tw = min(tile, out.width - tx)
                    val th = min(tile, out.height - ty)
                    val gx = tx - margin
                    val gy = ty - margin
                    val gw = tw + 2 * margin
                    val gh = th + 2 * margin

                    val region = sourceBounds(outToSource, gx, gy, gw, gh, source.width, source.height, lens)
                    if (lens != null && sample > 1) {
                        region.left -= region.left % sample
                        region.top -= region.top % sample
                        region.right = min(source.width, (region.right + sample - 1) / sample * sample)
                        region.bottom = min(source.height, (region.bottom + sample - 1) / sample * sample)
                    }
                    val bitmap = retouched(source.decode(region, sample), region, sample, source, edit, patches, inpaint)
                    sourceTexture = GlUtil.uploadBitmap(bitmap, sourceTexture)
                    val coveredW = bitmap.width * sample.toDouble()
                    val coveredH = bitmap.height * sample.toDouble()
                    val textureSize = PxSize(bitmap.width, bitmap.height)
                    bitmap.recycle()

                    val toUv = if (lens == null) {
                        outToSource.then(Affine.translate(-region.left.toDouble(), -region.top.toDouble()))
                            .then(Affine.scale(1.0 / coveredW, 1.0 / coveredH))
                    } else {
                        outToSource.then(Affine.scale(1.0 / source.width, 1.0 / source.height))
                    }
                    pipeline.renderIntermediate(
                        sourceTexture, toUv, gx.toFloat(), gy.toFloat(), gw, gh, out.longEdge,
                        cubicSize = textureSize.takeIf { cubic },
                        lens = lens,
                        glow = ShaderParams.glow(edit.adjustments),
                        halation = ShaderParams.halation(edit.adjustments),
                        sourceRect = if (lens == null) Pipeline.UNIT_RECT else floatArrayOf(
                            region.left.toFloat() / source.width, region.top.toFloat() / source.height,
                            (coveredW / source.width).toFloat(), (coveredH / source.height).toFloat(),
                        ),
                    )

                    fun color(asGainMap: Boolean) = pipeline.renderColor(
                        adjustments = edit.adjustments,
                        lut = lut,
                        clipRect = Pipeline.FULL_CLIP,
                        geoUvRect = floatArrayOf(
                            margin.toFloat() / gw, margin.toFloat() / gh, tw.toFloat() / gw, th.toFloat() / gh,
                        ),
                        imageMap = floatArrayOf(
                            gx.toFloat() / out.width, gy.toFloat() / out.height,
                            gw.toFloat() / out.width, gh.toFloat() / out.height,
                        ),
                        outputWidth = out.width,
                        outputHeight = out.height,
                        compareSplit = -1f,
                        composite = false,
                        working = source.profile,
                        output = output,
                        masks = edit.masks,
                        backdrop = backdrop,
                        rawColor = source.rawColor,
                        profileLut = profileLut,
                        posToSource = mapper.normalizedOutputToSource(),
                        sourceWidth = source.width,
                        sourceHeight = source.height,
                        subjects = subjects,
                        lens = lens,
                        removeFringes = edit.removeChromaticAberration,
                        gainMap = asGainMap,
                        defringe = edit.defringe,
                    )

                    target.bind(tw, th)
                    color(asGainMap = false)
                    pixels.clear()
                    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
                    if (floats != null) {
                        readHalfFloat(tw, th, pixels, floats)
                    } else {
                        GLES30.glReadPixels(0, 0, tw, th, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
                    }
                    val tileBitmap = tileBitmaps.getOrPut((tw.toLong() shl 32) or th.toLong()) {
                        // Keep the shader's premultiplied coverage so Canvas can composite a cutout.
                        Bitmap.createBitmap(tw, th, config, true, colorSpace)
                    }
                    // A raw copy: setPixels() would treat the values as sRGB and convert them.
                    pixels.position(0)
                    tileBitmap.copyPixelsFromBuffer(pixels)
                    canvas.drawBitmap(tileBitmap, (tx + layout.imageLeft).toFloat(), if (onBand == null) (ty + layout.imageTop).toFloat() else 0f, null)
                    if (col == cols - 1) onBand?.write(result, ty, th)
                    if (gainCanvas != null) {
                        // The same tile once more, as gain: drawn smaller, it is averaged down to the map's size.
                        gainTarget.bind(tw, th)
                        color(asGainMap = true)
                        pixels.clear()
                        GLES30.glReadPixels(0, 0, tw, th, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
                        val gainTile = gainTiles.getOrPut((tw.toLong() shl 32) or th.toLong()) {
                            Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                        }
                        pixels.position(0)
                        gainTile.copyPixelsFromBuffer(pixels)
                        val left = (tx + layout.imageLeft).toFloat() / gainScale
                        val top = (ty + layout.imageTop).toFloat() / gainScale
                        gainCanvas.drawBitmap(gainTile, null, RectF(left, top, left + tw.toFloat() / gainScale, top + th.toFloat() / gainScale), gainPaint)
                    }
                    onProgress((row * cols + col + 1f) / (rows * cols))
                }
                GlUtil.deleteTexture(sourceTexture)
                if (overviewTexture != 0) {
                    pipeline.clearOverview()
                    GlUtil.deleteTexture(overviewTexture)
                }
                target.release()
                gainTarget.release()
                gainTiles.values.forEach(Bitmap::recycle)
                if (gain != null && UltraHdr.supported) UltraHdr.attach(result, gain, edit.adjustments.hdrHeadroom)
                patches.values.forEach { it.bitmap.recycle() }
                DecorPainter.drawShapes(canvas, layout.size, edit.shapes)
                DecorPainter.drawTexts(canvas, layout.size, edit.texts)
                tileBitmaps.values.forEach(Bitmap::recycle)
                result
            } catch (e: Throwable) {
                result.recycle()
                gain?.recycle()
                throw e
            } finally {
                pipeline.release()
            }
        }
    }

    /**
     * Reads a [w] x [h] half-float tile into [out] as half floats, the layout of an RGBA_F16
     * bitmap. Float reads are always allowed from a float buffer; half floats only when the
     * driver says so, which saves the conversion.
     */
    /**
     * Renders the small copy of the whole photo that the light rays gather from (see
     * [Pipeline.renderOverview]), from a quick decode of [source] at a fraction of its size, and
     * returns the texture it was drawn from, to delete once the export is done.
     */
    private fun renderOverview(pipeline: Pipeline, source: RegionSource, outToSource: Homography, out: PxSize, lens: LensMapping?): Int {
        val plain = source.plain
        var sample = 1
        while (max(plain.width, plain.height) / (sample * 2) >= ShaderParams.OVERVIEW_LONG_EDGE) sample *= 2
        val bitmap = plain.decode(Rect(0, 0, plain.width, plain.height), sample)
        val texture = try {
            GlUtil.uploadBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
        val k = min(1.0, ShaderParams.OVERVIEW_LONG_EDGE / out.longEdge.toDouble())
        val ow = max(1, (out.width * k).roundToInt())
        val oh = max(1, (out.height * k).roundToInt())
        // Overview pixel -> output pixel -> normalized source: the same area whatever the plain source's size.
        val toUv = Affine.scale(out.width.toDouble() / ow, out.height.toDouble() / oh)
            .then(outToSource)
            .then(Affine.scale(1.0 / source.width, 1.0 / source.height))
        pipeline.renderOverview(texture, toUv, ow, oh, lens)
        return texture
    }

    private fun readHalfFloat(w: Int, h: Int, out: ByteBuffer, floats: ByteBuffer) {
        val q = IntArray(2)
        GLES30.glGetIntegerv(GLES30.GL_IMPLEMENTATION_COLOR_READ_FORMAT, q, 0)
        GLES30.glGetIntegerv(GLES30.GL_IMPLEMENTATION_COLOR_READ_TYPE, q, 1)
        if (q[0] == GLES30.GL_RGBA && q[1] == GLES30.GL_HALF_FLOAT) {
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, out)
            return
        }
        floats.clear()
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_FLOAT, floats)
        val f = floats.asFloatBuffer()
        val s = out.asShortBuffer()
        for (i in 0 until w * h * 4) s.put(i, HalfFloats.fromFloat(f.get(i)))
    }

    /** [bitmap] of the source [region] with the edit's healing, clone and removal spots drawn in. */
    private fun retouched(
        bitmap: Bitmap,
        region: Rect,
        sample: Int,
        source: RegionSource,
        edit: EditState,
        patches: MutableMap<RetouchSpot, Retoucher.Patch>,
        inpaint: Retoucher.Inpaint?,
    ): Bitmap {
        if (edit.retouch.isEmpty()) return bitmap
        val target = if (bitmap.isMutable) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, true).also { bitmap.recycle() }
        Retoucher.apply(target, region, sample, source.width, source.height, edit.retouch, patches, inpaint) { rect, s ->
            source.decode(rect, s)
        }
        return target
    }

    /** Pixel span of the decoded region for a tile, in the worst (45 degree) case. */
    private fun regionSpan(tile: Int, margin: Int, scale: Double, sample: Int): Double =
        (tile + 2.0 * margin) / scale / sample * 1.4143 + 4

    /** Source rectangle covering the output block, padded for the filter's reach and clamped. */
    private fun sourceBounds(m: Homography, x: Int, y: Int, w: Int, h: Int, srcW: Int, srcH: Int, lens: LensMapping?): Rect {
        val corners = listOf(
            m.apply(Vec2(x.toDouble(), y.toDouble())),
            m.apply(Vec2((x + w).toDouble(), y.toDouble())),
            m.apply(Vec2(x.toDouble(), (y + h).toDouble())),
            m.apply(Vec2((x + w).toDouble(), (y + h).toDouble())),
        )
        val minX = corners.minOf { it.x }
        val minY = corners.minOf { it.y }
        val maxX = corners.maxOf { it.x }
        val maxY = corners.maxOf { it.y }
        val bounds = lens?.sourceBounds(
            (minX / srcW).coerceIn(0.0, 1.0), (minY / srcH).coerceIn(0.0, 1.0),
            (maxX / srcW).coerceIn(0.0, 1.0), (maxY / srcH).coerceIn(0.0, 1.0),
        )
        val l = floor(bounds?.left?.times(srcW) ?: minX).toInt() - 3
        val t = floor(bounds?.top?.times(srcH) ?: minY).toInt() - 3
        val r = ceil(bounds?.right?.times(srcW) ?: maxX).toInt() + 3
        val b = ceil(bounds?.bottom?.times(srcH) ?: maxY).toInt() + 3
        val left = l.coerceIn(0, srcW - 1)
        val top = t.coerceIn(0, srcH - 1)
        return Rect(left, top, r.coerceIn(left + 1, srcW), b.coerceIn(top + 1, srcH))
    }
}

/** Reusable output render target for export tiles. */
private class RenderTargetHolder(private val halfFloat: Boolean) {
    private var target: RenderTarget? = null

    fun bind(w: Int, h: Int) {
        val t = target?.takeIf { it.matches(w, h) } ?: run {
            target?.release()
            RenderTarget(w, h, mipmap = false, halfFloat = halfFloat).also { target = it }
        }
        t.bind()
    }

    fun release() {
        target?.release()
        target = null
    }
}
