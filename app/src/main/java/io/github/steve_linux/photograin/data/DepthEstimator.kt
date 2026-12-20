// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.BrushRaster
import io.github.steve_linux.photograin.model.DepthMap
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.SubjectMask
import io.github.steve_linux.photograin.render.ShaderParams
import java.io.IOException

/**
 * Estimates how far each part of a photo is, for depth masks and the lens blur by depth, with
 * Depth Anything V2 Small from the depth pack (see [ModelPack.DEPTH] and docs/MODELS.md), on
 * the CPU, offline. It takes a few seconds per photo, once per photo.
 */
object DepthEstimator {
    /** Thrown when the depth pack is not installed. */
    class MissingPack : IOException("The depth pack is not installed")

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_ai") }.isSuccess }

    // The ImageNet mean and deviation the model was trained with.
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val DEVIATION = floatArrayOf(0.229f, 0.224f, 0.225f)

    private var handle = 0L

    fun isInstalled(context: Context) = ModelPacks.isInstalled(context, ModelPack.DEPTH)

    /** Whether the enabled masks of [edit], its fog or its added light need the depth of the photo. */
    fun needed(edit: EditState): Boolean = ShaderParams.usesDepth(edit.adjustments) || edit.masks.filter { it.enabled }
        .any { local -> local.mask.selections().any { it.type == MaskType.DEPTH } }

    @Synchronized
    private fun handle(context: Context): Long {
        if (!isInstalled(context)) {
            free()
            throw MissingPack()
        }
        if (handle != 0L) return handle
        if (!loaded) throw IOException("Depth estimation is not available on this device")
        val param = ModelPacks.file(context, ModelPack.DEPTH, "depth.ncnn.param") ?: throw MissingPack()
        val bin = ModelPacks.file(context, ModelPack.DEPTH, "depth.ncnn.bin") ?: throw MissingPack()
        handle = nativeLoad(param.path, bin.path, DepthMap.MODEL_SIZE, MEAN, DEVIATION, 1)
        return handle
    }

    /** Frees the model, for instance after the pack was removed. */
    @Synchronized
    fun free() {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
    }

    /**
     * The depth of [image], the whole source as stored, shown with orientation [base].
     * Blocking: call from a background thread. Throws [MissingPack] without the depth pack.
     */
    @Synchronized
    fun estimate(context: Context, image: Bitmap, base: BaseOrientation): DepthMap {
        val h = handle(context)
        val grid = BrushRaster.size(image.width, image.height)
        val scaled = Bitmap.createScaledBitmap(image, grid.width, grid.height, true)
        val pixels = IntArray(grid.width * grid.height)
        try {
            scaled.getPixels(pixels, 0, grid.width, 0, 0, grid.width, grid.height)
        } finally {
            if (scaled !== image) scaled.recycle()
        }
        val n = DepthMap.MODEL_SIZE
        val input = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val raw = try {
            input.setPixels(SubjectMask.modelInput(pixels, grid.width, grid.height, base, n), 0, n, 0, 0, n, n)
            nativeRun(h, input)?.firstOrNull() ?: throw IOException("Depth estimation failed")
        } finally {
            input.recycle()
        }
        if (raw.size != n * n) throw IOException("Unexpected depth output: ${raw.size} values")
        // The brightness of the photo guides the depth's edges onto the photo's.
        val guide = FloatArray(pixels.size) {
            val c = pixels[it]
            (0.299f * (c shr 16 and 0xFF) + 0.587f * (c shr 8 and 0xFF) + 0.114f * (c and 0xFF)) / 255f
        }
        return DepthMap.fromModel(raw, base, grid.width, grid.height, n, guide)
    }

    @JvmStatic private external fun nativeLoad(
        param: String, model: String, size: Int, mean: FloatArray, deviation: FloatArray, outputs: Int,
    ): Long
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeRun(handle: Long, input: Bitmap): Array<FloatArray>?
}
