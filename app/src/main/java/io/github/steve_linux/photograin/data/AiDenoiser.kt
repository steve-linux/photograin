// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.ModelPack
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * AI noise reduction: SCUNet through ncnn, on the GPU with Vulkan when there is one. The weights
 * come in a model pack (see [ModelPacks]); the model description ships with the app, so it can
 * change without a new pack. docs/MODELS.md says where both come from. It works
 * on the photo before every other edit, as a cleaner original; [blend] mixes it back with the
 * photo for strengths below the full one.
 */
object AiDenoiser {
    private const val TAG = "AiDenoiser"
    private const val MODEL = "scunet.ncnn.bin"

    /**
     * The model description, with the attention as ncnn's SDPA layer, which runs on the GPU. It
     * reads the weights of the pack as they are: the pack's own description, with MatMul layers
     * that ncnn runs only on the CPU, is no longer used.
     */
    private const val PARAM_ASSET = "models/scunet.ncnn.param"

    /**
     * Free memory the model needs to run on the CPU: about 0.45 GB for a tile in fp32 on the PC,
     * with room to spare. With less the system would kill the app, so the work is refused.
     */
    private const val MEMORY = 600L shl 20

    /** Long edge of the editor's denoised preview, see [denoisePreview]. */
    const val PREVIEW_LONG_EDGE = 1280

    /** Tells how many of the model's tiles are done; returning false stops the work. */
    fun interface Progress {
        fun step(done: Int, total: Int): Boolean
    }

    /** Thrown when the system has too little free memory to run the model. */
    class NotEnoughMemory : IOException("Not enough memory for AI noise reduction")

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_ai") }.isSuccess }
    private var handle = 0L

    /** Whether the native library loads; the model also needs its pack. */
    val available: Boolean get() = loaded

    /** Whether the model can run: the native library loads and the pack is installed. */
    fun isAvailable(context: Context): Boolean = loaded && ModelPacks.isInstalled(context, ModelPack.DENOISE)

    /** Loads the model once; later calls reuse it until the pack is removed. */
    @Synchronized
    private fun handle(context: Context): Long {
        val model = ModelPacks.file(context, ModelPack.DENOISE, MODEL)
        if (model == null) {
            if (handle != 0L) nativeFree(handle)
            handle = 0L
            throw IOException("The AI noise reduction pack is not installed")
        }
        if (handle != 0L) return handle
        if (!loaded) throw IOException("AI noise reduction is not available on this device")
        handle = nativeLoadFile(bundledParam(context).path, model.path, true)
        Log.i(TAG, if (nativeUsesGpu(handle)) "Running on the GPU" else "Running on the CPU")
        return handle
    }

    /** Frees the model: it loads again the next time it is needed (see [AiModels]). */
    @Synchronized
    fun free() {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
    }

    /**
     * [input] (ARGB_8888 or RGBA_F16) without its noise, as a new bitmap of the same size,
     * format and color space, or null when [progress] stopped the work. Blocking: call from a
     * background thread.
     */
    @Synchronized
    fun denoise(context: Context, input: Bitmap, progress: Progress = Progress { _, _ -> true }): Bitmap? {
        val h = handle(context)
        if (!nativeUsesGpu(h) && !roomFor(context, MEMORY)) throw NotEnoughMemory()
        val source = when (input.config) {
            Bitmap.Config.ARGB_8888, Bitmap.Config.RGBA_F16 -> input
            else -> input.copy(Bitmap.Config.ARGB_8888, false)
        }
        // Same color space as the photo, so the values are taken as they are, not converted.
        val space = source.colorSpace ?: ColorSpaces.of(ColorProfile.SRGB)
        val out = Bitmap.createBitmap(source.width, source.height, source.config!!, source.hasAlpha(), space)
        try {
            if (!nativeRun(h, source, out, progress)) {
                out.recycle()
                return null
            }
        } catch (e: Exception) {
            out.recycle()
            throw e
        } finally {
            if (source !== input) source.recycle()
        }
        return out
    }

    /**
     * [preview] without its noise, for the editor: worked out at [PREVIEW_LONG_EDGE] pixels on
     * the long side and enlarged back to the preview's size. A 2560-pixel preview takes 35 of the
     * model's tiles instead of 130, about 4 minutes instead of 16 on a mid-range phone's GPU, for a
     * softer look when zoomed in; the export still works on every pixel of the original.
     */
    fun denoisePreview(context: Context, preview: Bitmap, progress: Progress = Progress { _, _ -> true }): Bitmap? {
        val long = max(preview.width, preview.height)
        if (long <= PREVIEW_LONG_EDGE) return denoise(context, preview, progress)
        val scale = PREVIEW_LONG_EDGE.toFloat() / long
        val small = Bitmap.createScaledBitmap(
            preview, max(1, (preview.width * scale).roundToInt()), max(1, (preview.height * scale).roundToInt()), true,
        )
        val clean = try {
            denoise(context, small, progress)
        } finally {
            if (small !== preview) small.recycle()
        } ?: return null
        return Bitmap.createScaledBitmap(clean, preview.width, preview.height, true).also { if (it !== clean) clean.recycle() }
    }

    /** The model's tiles [denoisePreview] works through for [preview]. */
    fun previewTiles(preview: Bitmap): Int {
        val long = max(preview.width, preview.height)
        val scale = if (long <= PREVIEW_LONG_EDGE) 1f else PREVIEW_LONG_EDGE.toFloat() / long
        return DenoiseBlocks.modelTiles(max(1, (preview.width * scale).roundToInt()), max(1, (preview.height * scale).roundToInt()))
    }

    /**
     * [original] moved towards [denoised] by [amount] (0..1), as a new bitmap; both have the same
     * size and format, as [denoise] gives them.
     */
    fun blend(original: Bitmap, denoised: Bitmap, amount: Float): Bitmap {
        if (amount >= 1f) return denoised.copy(denoised.config!!, false)
        val out = denoised.copy(denoised.config!!, true)
        nativeBlend(original, denoised, out, amount.coerceIn(0f, 1f))
        return out
    }

    /** The bundled model description as a file, for ncnn to read; rewritten when it changes. */
    private fun bundledParam(context: Context): File {
        val bytes = context.assets.open(PARAM_ASSET).use { it.readBytes() }
        val file = File(context.noBackupFilesDir, "scunet.ncnn.param")
        if (!file.isFile || !file.readBytes().contentEquals(bytes)) {
            val temp = File(file.path + ".tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) throw IOException("Cannot write the AI noise reduction model")
        }
        return file
    }

    /** Whether the system has [bytes] of memory free, without running low. */
    private fun roomFor(context: Context, bytes: Long): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return true
        val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        val room = !info.lowMemory && info.availMem - info.threshold >= bytes
        if (!room) Log.w(TAG, "Not enough memory for AI noise reduction (${info.availMem shr 20} MB free)")
        return room
    }

    @JvmStatic private external fun nativeLoadFile(param: String, model: String, gpu: Boolean): Long
    @JvmStatic private external fun nativeUsesGpu(handle: Long): Boolean
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeRun(handle: Long, input: Bitmap, output: Bitmap, progress: Progress): Boolean
    @JvmStatic private external fun nativeBlend(original: Bitmap, denoised: Bitmap, output: Bitmap, amount: Float)
}

/**
 * [base] with its noise removed by [AiDenoiser] at strength [amount]. The photo is worked out in
 * [DenoiseBlocks] blocks, each once, whatever the regions asked for, and kept on disk: in
 * [cache] (see [DenoiseCache]) when there is one, so later exports of the same photo reuse them,
 * otherwise in a folder of their own for this export only. The editor works out its preview in
 * the same blocks for small photos (see [preview]), and a block either of them is working on is
 * waited for, then read, by the other (see [DenoiseCache.withBlock]).
 */
class AiDenoiseSource(
    private val context: Context,
    private val base: RegionSource,
    private val amount: Float,
    private val cache: File? = null,
) : RegionSource {
    override val width get() = base.width
    override val plain get() = base.plain
    override val height get() = base.height
    override val profile get() = base.profile
    override val rawColor get() = base.rawColor

    private val folder: File = cache ?: File(context.cacheDir, "ai-denoise/export-${System.nanoTime()}").apply { mkdirs() }

    /** The last blocks used, by sample size and position: neighbouring regions share them. */
    private val recent = LinkedHashMap<Triple<Int, Int, Int>, Bitmap>()

    override fun decode(rect: Rect, sampleSize: Int): Bitmap {
        val original = base.decode(rect, sampleSize)
        val out = try {
            denoised(rect, sampleSize, original)
        } catch (e: Throwable) {
            original.recycle()
            throw e
        }
        if (amount >= 1f) {
            original.recycle()
            return out
        }
        return try {
            AiDenoiser.blend(original, out, amount)
        } finally {
            original.recycle()
            out.recycle()
        }
    }

    /** The denoised pixels of [rect], the same size, format and color space as [original]. */
    private fun denoised(rect: Rect, sampleSize: Int, original: Bitmap): Bitmap {
        val decodedW = (width + sampleSize - 1) / sampleSize
        val decodedH = (height + sampleSize - 1) / sampleSize
        val ox = rect.left / sampleSize
        val oy = rect.top / sampleSize
        val out = Bitmap.createBitmap(original.width, original.height, original.config!!, original.hasAlpha(), original.colorSpace!!)
        val canvas = Canvas(out)
        val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        for (by in DenoiseBlocks.covering(oy, oy + out.height, decodedH)) {
            for (bx in DenoiseBlocks.covering(ox, ox + out.width, decodedW)) {
                val block = block(bx, by, sampleSize, decodedW, decodedH, original)
                val x = DenoiseBlocks.span(bx, decodedW).first - ox
                val y = DenoiseBlocks.span(by, decodedH).first - oy
                canvas.drawBitmap(block, x.toFloat(), y.toFloat(), paint)
            }
        }
        return out
    }

    /** Block [bx], [by] without its noise: from memory, from the cache or worked out now. */
    private fun block(
        bx: Int, by: Int, sampleSize: Int, decodedW: Int, decodedH: Int, like: Bitmap,
        progress: AiDenoiser.Progress = AiDenoiser.Progress { _, _ -> true },
    ): Bitmap {
        val key = Triple(sampleSize, bx, by)
        recent.remove(key)?.let { recent[key] = it; return it }
        val file = DenoiseCache.blockFile(folder, sampleSize, bx, by)
        // Read again once the lock is ours: the editor may have just written it.
        val block = DenoiseCache.withBlock(file) {
            DenoiseCache.read(file, like.colorSpace!!)?.takeIf { it.config == like.config }
                ?: compute(bx, by, sampleSize, decodedW, decodedH, progress).also { DenoiseCache.write(file, it) }
        }
        recent[key] = block
        // A 2048 px block in half floats takes 32 MB, and the model needs more while it runs:
        // the others are read back from disk, which takes a fraction of a second.
        while (recent.size > RECENT) recent.remove(recent.keys.first())?.recycle()
        return block
    }

    private fun compute(bx: Int, by: Int, sampleSize: Int, decodedW: Int, decodedH: Int, progress: AiDenoiser.Progress): Bitmap {
        val xs = DenoiseBlocks.withContext(bx, decodedW)
        val ys = DenoiseBlocks.withContext(by, decodedH)
        val region = Rect(
            xs.first * sampleSize, ys.first * sampleSize,
            minOf(width, (xs.last + 1) * sampleSize), minOf(height, (ys.last + 1) * sampleSize),
        )
        val original = base.decode(region, sampleSize)
        val denoised = try {
            AiDenoiser.denoise(context, original, progress) ?: throw Stopped()
        } finally {
            original.recycle()
        }
        // The block itself, without its context.
        val span = DenoiseBlocks.span(bx, decodedW)
        val rows = DenoiseBlocks.span(by, decodedH)
        val cx = (span.first - xs.first).coerceIn(0, denoised.width - 1)
        val cy = (rows.first - ys.first).coerceIn(0, denoised.height - 1)
        val cw = minOf(span.last + 1 - span.first, denoised.width - cx)
        val ch = minOf(rows.last + 1 - rows.first, denoised.height - cy)
        return Bitmap.createBitmap(denoised, cx, cy, cw, ch).also { if (it !== denoised) denoised.recycle() }
    }

    /**
     * The whole photo without its noise, at full strength, drawn at the size, format and color
     * space of [like] (the editor's preview), or null when [progress] stopped the work. It is
     * worked out on every pixel of the photo, in the same blocks an export uses, so with a
     * [cache] the export that follows reads them instead of running the model again; blocks
     * already there are only read. [progress] counts the model's tiles of the blocks still to do.
     */
    fun preview(like: Bitmap, progress: AiDenoiser.Progress): Bitmap? {
        val cols = DenoiseBlocks.count(width)
        val rows = DenoiseBlocks.count(height)
        fun stored(bx: Int, by: Int) = DenoiseCache.blockFile(folder, 1, bx, by).isFile
        var total = 0
        for (by in 0 until rows) for (bx in 0 until cols) {
            if (!stored(bx, by)) total += DenoiseBlocks.blockTiles(bx, by, width, height)
        }
        var done = 0
        if (!progress.step(0, total)) return null
        // The format and color space the blocks are decoded in, from a pixel of the photo.
        val sample = base.decode(Rect(0, 0, 1, 1), 1)
        val out = Bitmap.createBitmap(like.width, like.height, like.config!!, like.hasAlpha(), like.colorSpace!!)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        val sx = like.width / width.toFloat()
        val sy = like.height / height.toFloat()
        try {
            for (by in 0 until rows) for (bx in 0 until cols) {
                val tiles = if (stored(bx, by)) 0 else DenoiseBlocks.blockTiles(bx, by, width, height)
                val before = done
                val block = block(bx, by, 1, width, height, sample) { d, _ -> progress.step(before + d, total) }
                done += tiles
                val xs = DenoiseBlocks.span(bx, width)
                val ys = DenoiseBlocks.span(by, height)
                val dst = RectF(xs.first * sx, ys.first * sy, (xs.last + 1) * sx, (ys.last + 1) * sy)
                canvas.drawBitmap(block, null, dst, paint)
            }
        } catch (e: Stopped) {
            out.recycle()
            return null
        } catch (e: Throwable) {
            out.recycle()
            throw e
        } finally {
            sample.recycle()
        }
        return out
    }

    /** The model was stopped by its progress callback. */
    private class Stopped : IOException("AI noise reduction stopped")

    override fun close() {
        recent.values.forEach(Bitmap::recycle)
        recent.clear()
        if (cache == null) folder.deleteRecursively()
        base.close()
    }

    private companion object {
        const val RECENT = 2
    }
}
