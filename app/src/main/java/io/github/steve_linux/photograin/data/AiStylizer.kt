// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import io.github.steve_linux.photograin.model.ArtStyle
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.FaceAlignment
import io.github.steve_linux.photograin.model.ModelPack
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The artistic styles of [ArtStyle]: the comic filter, and the AI styles of the styles pack
 * through ncnn, on the GPU with Vulkan when there is one. A style is worked out once on a small
 * copy of the photo (see [workCopy]), which gives [Maps], a guided filter that carries it over
 * the photo at any size and over any part of it ([apply]): the editor's preview and the export
 * read the same maps, worked out from the same copy, so they look alike.
 */
object AiStylizer {
    private const val TAG = "AiStylizer"

    /** The box radius and the smoothing of the guided maps, in pixels and values of the copy. */
    private const val MAP_RADIUS = 2
    private const val MAP_EPS = 1e-3f

    /** The side of the square DCT-Net's head model sees, as its pipeline crops the faces. */
    private const val HEAD_SIZE = 288

    /**
     * Faces with eyes closer than this, in pixels of the copy, are left to the model of the whole
     * photo: enlarged to [HEAD_SIZE], their head would only look blurred.
     */
    private const val MIN_EYE_DISTANCE = 20f

    /** Tells how many of the model's runs are done; returning false stops the work. */
    fun interface Progress {
        fun step(done: Int, total: Int): Boolean
    }

    /**
     * A style worked out on a [width] x [height] copy of a photo: for each of its pixels, the a
     * and b of R, G and B for which the styled pixel is a * photo + b.
     */
    /** [values] has 6 floats a pixel; with [nearest], each pixel of the photo reads the nearest one. */
    class Maps(val values: FloatArray, val width: Int, val height: Int, val nearest: Boolean = false)

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_ai") }.isSuccess }

    /** Loaded models by file, the last used last: a cartoon's two, and at most one more. */
    private val handles = LinkedHashMap<String, Long>()
    private var headMask: Bitmap? = null

    /** Whether the native library loads; the AI styles also need their pack. */
    val available: Boolean get() = loaded

    /** Whether [style] can be worked out: the library loads and, for an AI style, its pack is installed. */
    fun isAvailable(context: Context, style: ArtStyle): Boolean =
        loaded && (!style.needsPack || ModelPacks.isInstalled(context, ModelPack.STYLES))

    /** Frees the models: they load again the next time they are needed (see [AiModels]). */
    @Synchronized
    fun free() {
        handles.values.forEach(::nativeFree)
        handles.clear()
        headMask?.recycle()
        headMask = null
    }

    @Synchronized
    private fun handle(context: Context, kind: ArtStyle.Kind, name: String): Long = handle(context, kind.param, name, kind.native)

    @Synchronized
    private fun handle(context: Context, paramName: String?, name: String, native: Int): Long {
        val model = ModelPacks.file(context, ModelPack.STYLES, name)
        val param = paramName?.let { ModelPacks.file(context, ModelPack.STYLES, it) }
        if (model == null || param == null) {
            free()
            throw IOException("The styles pack is not installed")
        }
        if (!loaded) throw IOException("The AI styles are not available on this device")
        handles.remove(model.path)?.let {
            handles[model.path] = it
            return it
        }
        while (handles.size >= MAX_LOADED) nativeFree(handles.remove(handles.keys.first())!!)
        val handle = nativeLoad(param.path, model.path, native, true)
        Log.i(TAG, "${model.name} on the " + if (nativeUsesGpu(handle)) "GPU" else "CPU")
        handles[model.path] = handle
        return handle
    }

    /**
     * The copy of [photo] that [style] is worked out on: no more than the style's size on the
     * long side, ARGB_8888 with the values of [photo] as they are stored (no colour conversion:
     * the styles read them as sRGB-like values, and the maps give them back the same way).
     */
    fun workCopy(photo: Bitmap, style: ArtStyle): Bitmap {
        val long = max(photo.width, photo.height)
        val scale = minOf(1f, style.kind.workLongEdge.toFloat() / long)
        val w = max(1, (photo.width * scale).roundToInt())
        val h = max(1, (photo.height * scale).roundToInt())
        val small = if (w == photo.width && h == photo.height) photo else Bitmap.createScaledBitmap(photo, w, h, true)
        val source = if (small.config == Bitmap.Config.ARGB_8888 || small.config == Bitmap.Config.RGBA_F16) {
            small
        } else {
            small.copy(Bitmap.Config.ARGB_8888, false)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpaces.of(ColorProfile.SRGB))
        try {
            nativeCopy(source, out)
        } finally {
            if (source !== small && source !== photo) source.recycle()
            if (small !== photo) small.recycle()
        }
        return out
    }

    /**
     * [work] (a [workCopy], stored with orientation [base]) in [style], as a new bitmap of the same
     * size, or null when [progress] stopped the work. [optionA] and [optionB] are the sliders of the
     * filters ([Adjustments.artStyleA], [Adjustments.artStyleB]).
     * With the faces pack, DCT-Net's faces go through its head model, lined up as its pipeline
     * does. Blocking: call from a background thread.
     */
    @Synchronized
    fun stylize(
        context: Context,
        work: Bitmap,
        style: ArtStyle,
        base: BaseOrientation,
        optionA: Float,
        optionB: Float,
        /** For [ArtStyle.FROM_IMAGE], its code ([Adjustments.artStyleCode]). */
        code: String = "",
        progress: Progress = Progress { _, _ -> true },
    ): Bitmap? {
        val out = Bitmap.createBitmap(work.width, work.height, Bitmap.Config.ARGB_8888, false, work.colorSpace!!)
        try {
            val done = when (style.kind) {
                ArtStyle.Kind.FILTER -> {
                    if (!loaded) throw IOException("The styles are not available on this device")
                    if (!progress.step(0, 1)) false else {
                        nativeFilter(work, out, style.filter, optionA, optionB)
                        progress.step(1, 1)
                    }
                }
                ArtStyle.Kind.PAINTING -> nativeRun(handle(context, style.kind, style.model!!), work, out, progress)
                ArtStyle.Kind.TRANSFER -> {
                    val values = ArtStyle.decodeCode(code) ?: throw IOException("No picture for the style")
                    val handle = handle(context, style.kind, style.model!!)
                    nativeSetStyleCode(handle, values)
                    nativeRun(handle, work, out, progress)
                }
                ArtStyle.Kind.CARTOON -> cartoon(context, work, style, base, out, progress)
            }
            if (!done) {
                out.recycle()
                return null
            }
        } catch (e: Throwable) {
            out.recycle()
            throw e
        }
        return out
    }

    /**
     * The style code of the picture at [uri] ([ArtStyle.CODE_SIZE] floats), for
     * [ArtStyle.FROM_IMAGE]: its middle square, at the size the style prediction network reads.
     * Blocking: call from a background thread.
     */
    @Synchronized
    fun styleCode(context: Context, uri: android.net.Uri): FloatArray {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Cannot read the picture")
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= CODE_IMAGE) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = ColorSpaces.of(ColorProfile.SRGB)
            })
        } ?: throw IOException("Cannot read the picture")
        val side = minOf(decoded.width, decoded.height)
        val square = Bitmap.createBitmap(CODE_IMAGE, CODE_IMAGE, Bitmap.Config.ARGB_8888, false, ColorSpaces.of(ColorProfile.SRGB))
        try {
            val src = Rect((decoded.width - side) / 2, (decoded.height - side) / 2, 0, 0).apply {
                right = left + side
                bottom = top + side
            }
            Canvas(square).drawBitmap(decoded, src, Rect(0, 0, CODE_IMAGE, CODE_IMAGE), Paint(Paint.FILTER_BITMAP_FLAG))
            val handle = handle(context, ArtStyle.CODE_PARAM, ArtStyle.CODE_MODEL, CODE_KIND)
            return nativeStyleCode(handle, square) ?: throw IOException("Cannot work out the style of the picture")
        } finally {
            decoded.recycle()
            square.recycle()
        }
    }

    /**
     * The maps that carry [styled] (from [stylize]) over larger copies of the photo of [work], as
     * [style]'s [ArtStyle.mapping] says.
     */
    fun maps(work: Bitmap, styled: Bitmap, style: ArtStyle): Maps = Maps(
        nativeMaps(work, styled, MAP_RADIUS, MAP_EPS, style.mapping != ArtStyle.Mapping.GUIDED)
            ?: throw IOException("Cannot work out the style"),
        work.width,
        work.height,
        style.mapping == ArtStyle.Mapping.NEAREST,
    )

    /**
     * Moves [bitmap] (mutable, ARGB_8888 or RGBA_F16) towards the style of [maps] by [amount]
     * (0..1), in place. [bitmap] shows the area [rect] of a [photoWidth] x [photoHeight] photo,
     * which the maps cover whole, at [bitmap]'s own size.
     */
    fun apply(maps: Maps, bitmap: Bitmap, rect: Rect, photoWidth: Int, photoHeight: Int, amount: Float) {
        val kx = maps.width / photoWidth.toDouble()
        val ky = maps.height / photoHeight.toDouble()
        // The centre of each pixel of the bitmap, in the photo, then in the maps.
        val px = rect.width() / bitmap.width.toDouble()
        val py = rect.height() / bitmap.height.toDouble()
        val x0 = (rect.left + 0.5 * px) * kx - 0.5
        val y0 = (rect.top + 0.5 * py) * ky - 0.5
        nativeApply(maps.values, maps.width, maps.height, bitmap, x0, y0, px * kx, py * ky, amount, maps.nearest)
    }

    /** The cartoon of [work] into [out]: the model of the whole photo, then the faces. */
    private fun cartoon(context: Context, work: Bitmap, style: ArtStyle, base: BaseOrientation, out: Bitmap, progress: Progress): Boolean {
        // Upright, as the faces are found and lined up; the model of the whole photo does not mind.
        val toUpright = uprightMatrix(work.width, work.height, base)
        val upright = turned(work, toUpright, upright = true, base)
        val styled = Bitmap.createBitmap(upright.width, upright.height, Bitmap.Config.ARGB_8888, false, work.colorSpace!!)
        try {
            val faces = if (FaceRecognizer.isInstalled(context)) {
                runCatching { FaceRecognizer.detect(context, upright) }.onFailure { Log.w(TAG, "Cannot find the faces", it) }
                    .getOrDefault(emptyList())
                    .filter { f -> distance(f.landmarks) >= MIN_EYE_DISTANCE }
            } else {
                emptyList()
            }
            val model = handle(context, style.kind, style.model!!)
            var total = 0
            val ok = nativeRun(model, upright, styled) { d, t ->
                total = t + faces.size
                progress.step(d, total)
            }
            if (!ok) return false
            val head = if (faces.isEmpty()) 0L else handle(context, style.kind, style.head ?: style.model!!)
            for ((i, face) in faces.withIndex()) {
                if (!stylizeHead(context, head, upright, styled, face.landmarks)) return false
                if (!progress.step(total - faces.size + i + 1, total)) return false
            }
            val back = turned(styled, toUpright, upright = false, base)
            try {
                nativeCopy(back, out)
            } finally {
                if (back !== styled) back.recycle()
            }
            return true
        } finally {
            styled.recycle()
            if (upright !== work) upright.recycle()
        }
    }

    /**
     * The face with the five points [landmarks] (in [upright]) through the head model [head],
     * blended into [styled] as DCT-Net's pipeline does: lined up in a [HEAD_SIZE] square, styled,
     * turned back and laid over the rest with the pack's soft mask. False if it was not lined up.
     */
    private fun stylizeHead(context: Context, head: Long, upright: Bitmap, styled: Bitmap, landmarks: FloatArray): Boolean {
        val t = FaceAlignment.transform(landmarks, HEAD_TEMPLATE) ?: return true
        val toHead = Matrix().apply { setValues(floatArrayOf(t[0], t[1], t[2], t[3], t[4], t[5], 0f, 0f, 1f)) }
        val fromHead = Matrix()
        if (!toHead.invert(fromHead)) return true
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val crop = Bitmap.createBitmap(HEAD_SIZE, HEAD_SIZE, Bitmap.Config.ARGB_8888, false, upright.colorSpace!!)
        val result = Bitmap.createBitmap(HEAD_SIZE, HEAD_SIZE, Bitmap.Config.ARGB_8888, false, upright.colorSpace!!)
        val placed = Bitmap.createBitmap(upright.width, upright.height, Bitmap.Config.ARGB_8888, true, upright.colorSpace!!)
        val mask = Bitmap.createBitmap(upright.width, upright.height, Bitmap.Config.ALPHA_8)
        try {
            // Black beyond the photo, as OpenCV's warpAffine leaves it in DCT-Net's pipeline.
            crop.eraseColor(Color.BLACK)
            Canvas(crop).drawBitmap(upright, toHead, paint)
            if (!nativeRun(head, crop, result) { _, _ -> true }) return false
            Canvas(placed).drawBitmap(result, fromHead, paint)
            Canvas(mask).drawBitmap(headMask(context), fromHead, paint)
            nativeBlendHead(styled, placed, mask)
        } finally {
            crop.recycle()
            result.recycle()
            placed.recycle()
            mask.recycle()
        }
        return true
    }

    /** The pack's head mask, as alpha, [HEAD_SIZE] a side. */
    @Synchronized
    private fun headMask(context: Context): Bitmap {
        headMask?.let { return it }
        val file = ModelPacks.file(context, ModelPack.STYLES, ArtStyle.HEAD_MASK) ?: throw IOException("The styles pack is not installed")
        val decoded = BitmapFactory.decodeFile(file.path) ?: throw IOException("Cannot read the head mask")
        val scaled = Bitmap.createScaledBitmap(decoded, HEAD_SIZE, HEAD_SIZE, true)
        if (scaled !== decoded) decoded.recycle()
        val pixels = IntArray(HEAD_SIZE * HEAD_SIZE)
        scaled.getPixels(pixels, 0, HEAD_SIZE, 0, 0, HEAD_SIZE, HEAD_SIZE)
        scaled.recycle()
        val alpha = Bitmap.createBitmap(HEAD_SIZE, HEAD_SIZE, Bitmap.Config.ALPHA_8)
        // The mask is grey: its lightness becomes the alpha.
        val buffer = ByteBuffer.allocate(alpha.rowBytes * HEAD_SIZE)
        for (y in 0 until HEAD_SIZE) for (x in 0 until HEAD_SIZE) {
            buffer.put(y * alpha.rowBytes + x, Color.green(pixels[y * HEAD_SIZE + x]).toByte())
        }
        alpha.copyPixelsFromBuffer(buffer)
        headMask = alpha
        return alpha
    }

    /** The distance between the eyes of the five points [landmarks]. */
    private fun distance(landmarks: FloatArray): Float =
        kotlin.math.hypot(landmarks[2] - landmarks[0], landmarks[3] - landmarks[1])

    /**
     * The matrix that takes a [w] x [h] bitmap stored with orientation [base] upright: mirrored,
     * then turned clockwise a quarter at a time, as ObjectSelection.toUpright maps points.
     */
    private fun uprightMatrix(w: Int, h: Int, base: BaseOrientation): Matrix {
        val m = Matrix()
        if (base.mirror) {
            m.postScale(-1f, 1f)
            m.postTranslate(w.toFloat(), 0f)
        }
        var height = h
        var width = w
        repeat(base.quarterTurns.mod(4)) {
            m.postRotate(90f)
            m.postTranslate(height.toFloat(), 0f)
            height = width.also { width = height }
        }
        return m
    }

    /**
     * [bitmap] turned by [toUpright] ([upright]) or back by its inverse; [bitmap] itself when the
     * photo is stored upright.
     */
    private fun turned(bitmap: Bitmap, toUpright: Matrix, upright: Boolean, base: BaseOrientation): Bitmap {
        if (toUpright.isIdentity) return bitmap
        val sideways = base.quarterTurns.mod(2) == 1
        val w = if (sideways) bitmap.height else bitmap.width
        val h = if (sideways) bitmap.width else bitmap.height
        val matrix = if (upright) toUpright else Matrix().also { toUpright.invert(it) }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, bitmap.colorSpace!!)
        // Whole quarter turns and mirrors land on pixels: no filtering, the values stay exact.
        Canvas(out).drawBitmap(bitmap, matrix, null)
        return out
    }

    /**
     * Where DCT-Net's pipeline puts the eyes, nose tip and mouth corners in its [HEAD_SIZE] square:
     * the points of its aligner (96 x 112, squared to 112 x 112) brought in by 0.75 around the
     * centre, then scaled to the square (warp_and_crop_face with ratio 0.75).
     */
    private val HEAD_TEMPLATE: FloatArray = run {
        val reference = floatArrayOf(
            30.29459953f, 51.69630051f, 65.53179932f, 51.50139999f, 48.02519989f, 71.73660278f,
            33.54930115f, 92.3655014f, 62.72990036f, 92.20410156f,
        )
        FloatArray(10) { i ->
            // The aligner adds 1 to both coordinates, and squaring the crop 8 to x.
            val p = reference[i] + 1f + if (i % 2 == 0) 8f else 0f
            ((p - 56f) * 0.75f + 56f) * HEAD_SIZE / 112f
        }
    }

    private const val MAX_LOADED = 3

    /** Stylizer::kStyleCode, and the side of the picture it reads (Stylizer::kCodeImage). */
    private const val CODE_KIND = 2
    private const val CODE_IMAGE = 256

    @JvmStatic private external fun nativeLoad(param: String, model: String, kind: Int, gpu: Boolean): Long
    @JvmStatic private external fun nativeUsesGpu(handle: Long): Boolean
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeRun(handle: Long, input: Bitmap, output: Bitmap, progress: Progress): Boolean
    @JvmStatic private external fun nativeFilter(input: Bitmap, output: Bitmap, filter: Int, a: Float, b: Float)
    @JvmStatic private external fun nativeCopy(input: Bitmap, output: Bitmap)
    @JvmStatic private external fun nativeStyleCode(handle: Long, style: Bitmap): FloatArray?
    @JvmStatic private external fun nativeSetStyleCode(handle: Long, code: FloatArray)
    @JvmStatic private external fun nativeBlendHead(styled: Bitmap, head: Bitmap, mask: Bitmap)
    @JvmStatic private external fun nativeMaps(guide: Bitmap, styled: Bitmap, radius: Int, eps: Float, direct: Boolean): FloatArray?
    @JvmStatic private external fun nativeApply(
        maps: FloatArray, mw: Int, mh: Int, bitmap: Bitmap, x0: Double, y0: Double, sx: Double, sy: Double, amount: Float,
        nearest: Boolean,
    )
}

/**
 * [base] in the artistic style [style], by [amount]: the style is worked out once, on a small
 * copy of the whole photo (decoded from [base] without its slow AI steps, as the editor's preview
 * is made), and every region decoded after gets it through the same maps.
 */
class AiStyleSource(
    private val context: Context,
    private val base: RegionSource,
    private val orientation: BaseOrientation,
    private val style: ArtStyle,
    private val amount: Float,
    private val optionA: Float,
    private val optionB: Float,
    private val code: String = "",
) : RegionSource {
    override val width get() = base.width
    override val height get() = base.height
    override val profile get() = base.profile
    override val rawColor get() = base.rawColor
    override val plain get() = base.plain

    private val maps: AiStylizer.Maps by lazy {
        val source = base.plain
        val long = max(source.width, source.height)
        var sample = 1
        while (long / (sample * 2) >= style.kind.workLongEdge) sample *= 2
        val whole = source.decode(Rect(0, 0, source.width, source.height), sample)
        val work = try {
            AiStylizer.workCopy(whole, style)
        } finally {
            whole.recycle()
        }
        try {
            val styled = AiStylizer.stylize(context, work, style, orientation, optionA, optionB, code)
                ?: throw IOException("The style was stopped")
            try {
                AiStylizer.maps(work, styled, style)
            } finally {
                styled.recycle()
            }
        } finally {
            work.recycle()
        }
    }

    override fun decode(rect: Rect, sampleSize: Int): Bitmap {
        val maps = maps
        val decoded = base.decode(rect, sampleSize)
        val out = if (decoded.isMutable) decoded else decoded.copy(decoded.config!!, true).also { decoded.recycle() }
        try {
            AiStylizer.apply(maps, out, rect, width, height, amount)
        } catch (e: Throwable) {
            out.recycle()
            throw e
        }
        return out
    }

    override fun close() = base.close()
}
