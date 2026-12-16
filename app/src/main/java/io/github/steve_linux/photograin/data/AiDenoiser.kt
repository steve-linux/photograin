// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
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
 * [base] with its noise removed by [AiDenoiser] at strength [amount]: each region is decoded
 * with some context around it, so the model sees across its edges, and cut out of the result.
 */
class AiDenoiseSource(
    private val context: Context,
    private val base: RegionSource,
    private val amount: Float,
) : RegionSource {
    override val width get() = base.width
    override val height get() = base.height
    override val profile get() = base.profile
    override val rawColor get() = base.rawColor

    override fun decode(rect: Rect, sampleSize: Int): Bitmap {
        // The context is counted in decoded pixels, whatever the sample size.
        val margin = CONTEXT * sampleSize
        val left = max(0, rect.left - margin).let { it - it % sampleSize }
        val top = max(0, rect.top - margin).let { it - it % sampleSize }
        val right = min(base.width, rect.right + margin)
        val bottom = min(base.height, rect.bottom + margin)
        val original = base.decode(Rect(left, top, right, bottom), sampleSize)
        val result = try {
            val denoised = AiDenoiser.denoise(context, original) ?: throw IOException("AI noise reduction stopped")
            if (amount >= 1f) denoised else AiDenoiser.blend(original, denoised, amount).also { denoised.recycle() }
        } finally {
            original.recycle()
        }
        // Cut rect out of the larger region, at the scale it was decoded at.
        val cx = ((rect.left - left) / sampleSize).coerceIn(0, result.width - 1)
        val cy = ((rect.top - top) / sampleSize).coerceIn(0, result.height - 1)
        val cw = min(max(1, (rect.width() + sampleSize - 1) / sampleSize), result.width - cx)
        val ch = min(max(1, (rect.height() + sampleSize - 1) / sampleSize), result.height - cy)
        return Bitmap.createBitmap(result, cx, cy, cw, ch).also { if (it !== result) result.recycle() }
    }

    override fun close() = base.close()

    private companion object {
        /** Decoded pixels of context on each side: more than the model's blend between tiles. */
        const val CONTEXT = 48
    }
}
