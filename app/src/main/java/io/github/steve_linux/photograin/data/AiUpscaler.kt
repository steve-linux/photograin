// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import io.github.steve_linux.photograin.model.ColorProfile
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Real-ESRGAN (realesr-general-x4v3) through ncnn, on the GPU with Vulkan when there is one.
 * Its weights are mixed with those of realesr-general-wdn-x4v3, the same network trained to
 * remove less noise, as Real-ESRGAN's own denoise strength does. Both ship in the app's assets;
 * docs/MODELS.md says where they come from.
 */
object AiUpscaler {
    const val SCALE = 4
    private const val TAG = "AiUpscaler"
    private const val PARAM = "models/realesr_general_x4v3.ncnn.param"
    private const val MODEL = "models/realesr_general_x4v3.ncnn.bin"
    private const val WEAK_MODEL = "models/realesr_general_wdn_x4v3.ncnn.bin"

    /** Noise removal strengths offered in the export dialog: 1 is realesr-general-x4v3 alone. */
    val DENOISE_LEVELS = listOf(0.2f, 0.5f, 1f)
    const val DEFAULT_DENOISE = 0.5f

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_ai") }.isSuccess }
    private var handle = 0L

    @Volatile private var cancelled = false
    private var handleDenoise = Float.NaN

    val available: Boolean get() = loaded

    /** Loads the model for [denoise] once; later calls with the same strength reuse it. */
    @Synchronized
    private fun handle(context: Context, denoise: Float): Long {
        if (handle != 0L && handleDenoise == denoise) return handle
        free()
        if (!loaded) throw IOException("AI upscaling is not available on this device")
        handle = nativeLoad(context.applicationContext.assets, PARAM, MODEL, WEAK_MODEL, denoise.coerceIn(0f, 1f), true)
        handleDenoise = denoise
        Log.i(TAG, if (nativeUsesGpu(handle)) "Running on the GPU" else "Running on the CPU")
        return handle
    }

    /**
     * Stops the enlargement under way within a tile of the model (about a second on the GPU) and
     * makes later ones fail with [ExportCancelledException], until [resetCancel].
     */
    fun cancel() {
        cancelled = true
        if (loaded) nativeSetCancel(true)
    }

    /** Lets enlargements run again after [cancel]: call it before starting an export. */
    fun resetCancel() {
        cancelled = false
        if (loaded) nativeSetCancel(false)
    }

    /** Frees the model: it loads again the next time it is needed (see [AiModels]). */
    @Synchronized
    fun free() {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
        handleDenoise = Float.NaN
    }

    /**
     * [input] enlarged [SCALE] times, removing noise with strength [denoise] (0 to 1). Both are
     * ARGB_8888 in the same color space.
     */
    @Synchronized
    fun upscale(context: Context, input: Bitmap, denoise: Float = DEFAULT_DENOISE): Bitmap {
        if (cancelled) throw ExportCancelledException()
        val h = handle(context, denoise)
        val source = if (input.config == Bitmap.Config.ARGB_8888) input else input.copy(Bitmap.Config.ARGB_8888, false)
        val space = source.colorSpace ?: ColorSpaces.of(ColorProfile.SRGB)
        // A transparent PNG stays transparent: the model enlarges the colors, the alpha is interpolated.
        val alpha = source.hasAlpha()
        val out = Bitmap.createBitmap(source.width * SCALE, source.height * SCALE, Bitmap.Config.ARGB_8888, alpha, space)
        try {
            nativeRun(h, source, out, alpha)
        } catch (e: Exception) {
            out.recycle()
            if (cancelled) throw ExportCancelledException()
            throw e
        } finally {
            if (source !== input) source.recycle()
        }
        return out
    }

    @JvmStatic private external fun nativeLoad(
        assets: AssetManager,
        param: String,
        model: String,
        weakModel: String,
        denoise: Float,
        gpu: Boolean,
    ): Long
    @JvmStatic private external fun nativeUsesGpu(handle: Long): Boolean
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeRun(handle: Long, input: Bitmap, output: Bitmap, alpha: Boolean)
    @JvmStatic private external fun nativeSetCancel(cancel: Boolean)
}

/** An export stopped by the user (see AiUpscaler.cancel and EditorViewModel.cancelExport). */
class ExportCancelledException : IOException("Export cancelled")

/**
 * [base] enlarged [factor] times by [AiUpscaler] with noise removal [denoise]: each region is
 * decoded from the original with some context, run through the model at 4x and resized to [factor].
 */
class AiUpscaleSource(
    private val context: Context,
    private val base: RegionSource,
    private val factor: Double,
    private val denoise: Float = AiUpscaler.DEFAULT_DENOISE,
) : RegionSource {
    override val width = max(1, (base.width * factor).roundToInt())
    override val height = max(1, (base.height * factor).roundToInt())
    override val plain get() = base.plain
    override val profile get() = base.profile
    override val rawColor get() = base.rawColor

    override fun decode(rect: Rect, sampleSize: Int): Bitmap {
        // The original pixels behind rect, plus context so the model sees across the edges.
        val sx = base.width.toDouble() / width
        val sy = base.height.toDouble() / height
        val left = max(0, floor(rect.left * sx).toInt() - CONTEXT)
        val top = max(0, floor(rect.top * sy).toInt() - CONTEXT)
        val right = min(base.width, ceil(rect.right * sx).toInt() + CONTEXT)
        val bottom = min(base.height, ceil(rect.bottom * sy).toInt() + CONTEXT)
        val original = base.decode(Rect(left, top, right, bottom), 1)
        val enlarged = try {
            AiUpscaler.upscale(context, original, denoise)
        } finally {
            original.recycle()
        }
        // Resize the 4x result to this source's scale, then cut out rect.
        val rx = width.toDouble() / base.width
        val ry = height.toDouble() / base.height
        val fitted = shrink(enlarged, max(1, ((right - left) * rx).roundToInt()), max(1, ((bottom - top) * ry).roundToInt()))
        val cx = (rect.left - left * rx).roundToInt().coerceIn(0, fitted.width - 1)
        val cy = (rect.top - top * ry).roundToInt().coerceIn(0, fitted.height - 1)
        val cw = min(rect.width(), fitted.width - cx)
        val ch = min(rect.height(), fitted.height - cy)
        var region = Bitmap.createBitmap(fitted, cx, cy, cw, ch).also { if (it !== fitted) fitted.recycle() }
        if (sampleSize > 1) {
            region = Bitmap.createScaledBitmap(region, max(1, cw / sampleSize), max(1, ch / sampleSize), true)
                .also { if (it !== region) region.recycle() }
        }
        return region
    }

    override fun close() = base.close()

    private companion object {
        /**
         * Original pixels of context around each region, as the model sees 33 pixels each way:
         * with 8, the edges of the export's tiles came out up to 50 levels off (see upscaler.cpp).
         */
        const val CONTEXT = 32

        /**
         * [bitmap] resized to [w] x [h], recycling it. A filtered resize reads only the 2x2 pixels
         * around each point, so shrinking more than twice skips pixels and leaves jagged edges (from
         * 4x to the 1.4x of a 24 MP photo limited to 48 MP): halve first, then resize what is left.
         */
        fun shrink(bitmap: Bitmap, w: Int, h: Int): Bitmap {
            var current = bitmap
            while (current.width >= w * 2 && current.height >= h * 2) {
                val half = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
                if (half !== current) current.recycle()
                current = half
            }
            if (current.width == w && current.height == h) return current
            return Bitmap.createScaledBitmap(current, w, h, true).also { if (it !== current) current.recycle() }
        }
    }
}
