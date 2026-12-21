// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.BrushRaster
import io.github.steve_linux.photograin.model.MaskQuality
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.ObjectSelection
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.SubjectMask
import java.io.IOException
import java.lang.ref.WeakReference

/**
 * Selects the object under a tap through ncnn, on the CPU, with the model of the quality chosen
 * in Settings (see [MaskQuality]): MobileSAM, shipped in the app's assets, or SAM 2.1 tiny or
 * small from their model packs (see [ModelPacks]), more precise. Without the pack, or without
 * the memory to run it, the next smaller model is used. Reading the photo takes a few seconds,
 * once per photo; each selection on it then takes a fraction of a second. docs/MODELS.md says
 * where the models come from.
 */
object ObjectSelector {
    private const val ENCODER_PARAM = "models/mobilesam_encoder.ncnn.param"
    private const val ENCODER_MODEL = "models/mobilesam_encoder.ncnn.bin"
    private const val DECODER_PARAM = "models/mobilesam_decoder.ncnn.param"
    private const val DECODER_MODEL = "models/mobilesam_decoder.ncnn.bin"
    private const val PROMPT = "models/mobilesam_prompt.bin"

    /**
     * Free memory SAM 2.1 needs to read a photo: its weights (80 to 94 MB in fp16) and the
     * attention of its encoder over the whole 64 x 64 grid, about 0.5 GB at the peak on ARM,
     * with room to spare.
     */
    private const val SAM2_MEMORY = 1L shl 30

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_ai") }.isSuccess }
    private var handle = 0L

    /** The pack [handle] was loaded from, or null for the bundled model. */
    private var handlePack: ModelPack? = null

    /** The image last read by the model, and its upright size there. */
    private var encoded = WeakReference<Bitmap>(null)
    private var encodedBase: BaseOrientation? = null
    private var encodedSize = PxSize(1, 1)

    val available: Boolean get() = loaded

    /** The pack of [quality], or null for the bundled model. */
    private fun packOf(quality: MaskQuality): ModelPack? = when (quality) {
        MaskQuality.LIGHT -> null
        MaskQuality.MEDIUM -> ModelPack.SAM2_TINY
        MaskQuality.HIGH -> ModelPack.SAM2_SMALL
    }

    /**
     * Loads the model of the quality chosen in Settings, or of the next one down that is
     * installed and fits in memory; later calls reuse it until that choice changes.
     */
    @Synchronized
    private fun handle(context: Context): Long {
        val wanted = SettingsStore.get(context).value.selectionQuality
        val quality = MaskQuality.choose(wanted) { q ->
            val pack = packOf(q) ?: return@choose true
            // A model already loaded holds its weights: the run needs the rest.
            val need = if (handle != 0L && pack == handlePack) SAM2_MEMORY - pack.bytes else SAM2_MEMORY
            ModelPacks.isInstalled(context, pack) && ModelPacks.roomFor(context, need, pack.id)
        }
        val pack = packOf(quality)
        if (handle != 0L && pack == handlePack) return handle
        if (!loaded) throw IOException("Object selection is not available on this device")
        free()
        handle = if (pack == null) {
            nativeLoad(context.applicationContext.assets, ENCODER_PARAM, ENCODER_MODEL, DECODER_PARAM, DECODER_MODEL, PROMPT)
        } else {
            fun file(name: String) = ModelPacks.file(context, pack, name)?.path ?: throw IOException("The model pack is gone")
            nativeLoadSam2(
                file("sam2_encoder.ncnn.param"), file("sam2_encoder.ncnn.bin"),
                file("sam2_decoder.ncnn.param"), file("sam2_decoder.ncnn.bin"), file("sam2_prompt.bin"),
            )
        }
        handlePack = pack
        return handle
    }

    /** Frees the model: it loads again the next time it is needed (see [AiModels]). */
    @Synchronized
    fun free() {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
        handlePack = null
        // The image read by the model went with it.
        encoded.clear()
        encodedBase = null
    }

    /**
     * The object of [image], the whole source as stored and shown with orientation [base], at
     * [points] (see Mask.points). The model reads [image] only if it is not the one it read
     * last. Blocking: call from a background thread.
     */
    @Synchronized
    fun select(context: Context, image: Bitmap, base: BaseOrientation, points: List<Float>): SubjectMask {
        val h = handle(context)
        val grid = BrushRaster.size(image.width, image.height)
        if (encoded.get() !== image || encodedBase != base) {
            encoded.clear()
            val scaled = Bitmap.createScaledBitmap(image, grid.width, grid.height, true)
            val pixels = IntArray(grid.width * grid.height)
            scaled.getPixels(pixels, 0, grid.width, 0, 0, grid.width, grid.height)
            if (scaled !== image) scaled.recycle()
            val (upright, size) = ObjectSelection.upright(pixels, grid.width, grid.height, base)
            val input = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                input.setPixels(upright, 0, size.width, 0, 0, size.width, size.height)
                nativeEncode(h, input)
            } finally {
                input.recycle()
            }
            encoded = WeakReference(image)
            encodedBase = base
            encodedSize = size
        }
        // SAM 2.1 sees the photo stretched over its whole input square, MobileSAM in a corner.
        val stretched = handlePack != null
        val (coords, labels) = ObjectSelection.prompt(points, base, encodedSize, stretched)
        val logits = nativeSelect(h, coords, labels) ?: throw IOException("Object selection failed")
        return ObjectSelection.fromLogits(logits, encodedSize, base, grid.width, grid.height, stretched)
    }

    @JvmStatic private external fun nativeLoad(
        assets: AssetManager,
        encoderParam: String,
        encoderModel: String,
        decoderParam: String,
        decoderModel: String,
        prompt: String,
    ): Long

    @JvmStatic private external fun nativeLoadSam2(
        encoderParam: String,
        encoderModel: String,
        decoderParam: String,
        decoderModel: String,
        prompt: String,
    ): Long

    @JvmStatic private external fun nativeEncode(handle: Long, image: Bitmap)
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeSelect(handle: Long, coords: FloatArray, labels: IntArray): FloatArray?
}
