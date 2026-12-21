// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Rect
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.BrushRaster
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.MaskQuality
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.SubjectMask
import io.github.steve_linux.photograin.model.Subjects
import java.io.IOException
import kotlin.math.max

/**
 * Finds the main subject of a photo through ncnn, on the CPU, with the model of the quality
 * chosen in Settings (see [MaskQuality]): U^2-Net-p, small enough to take about a second and
 * shipped in the app's assets; IS-Net, finer but much slower; or BiRefNet, the finest. The last
 * two come in model packs (see [ModelPacks]); without the pack, or without the memory to run
 * it, the next smaller model is used. docs/MODELS.md says where they come from.
 */
object SubjectSegmenter {
    private const val TAG = "SubjectSegmenter"
    private const val PARAM = "models/u2netp.ncnn.param"
    private const val MODEL = "models/u2netp.ncnn.bin"

    /** IS-Net sees a 1024 square, with each channel as v / 255 - 0.5. */
    private const val ISNET_SIZE = 1024
    private val ISNET_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
    private val ISNET_DEVIATION = floatArrayOf(1f, 1f, 1f)

    /**
     * Free memory IS-Net needs to run: about 0.5 GB at its peak on ARM, with room to spare.
     * With less the system would kill the app, so the bundled model finds the subject instead.
     */
    private const val ISNET_MEMORY = 1L shl 30

    /** BiRefNet sees a 512 square normalized as ImageNet, and gives the mask in 0..1. */
    private const val BIREFNET_SIZE = 512
    private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val IMAGENET_DEVIATION = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * Free memory BiRefNet needs: its weights (224 MB) and about 0.9 GB of activations in
     * fp16 on ARM (1.5 GB in fp32 on a PC), with room to spare.
     */
    private const val BIREFNET_MEMORY = 3L shl 29

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_ai") }.isSuccess }
    private var handle = 0L

    /** The pack [handle] was loaded from, or null for the bundled model. */
    private var handlePack: ModelPack? = null
    private var size = SubjectMask.MODEL_SIZE

    val available: Boolean get() = loaded

    /** The pack of [quality], or null for the bundled model. */
    private fun packOf(quality: MaskQuality): ModelPack? = when (quality) {
        MaskQuality.LIGHT -> null
        MaskQuality.MEDIUM -> ModelPack.ISNET
        MaskQuality.HIGH -> ModelPack.BIREFNET
    }

    /**
     * Loads the model of the quality chosen in Settings, or of the next one down that is
     * installed and fits in memory; later calls reuse it until that choice changes.
     */
    @Synchronized
    private fun handle(context: Context): Long {
        val wanted = SettingsStore.get(context).value.subjectQuality
        val quality = MaskQuality.choose(wanted) { q ->
            val pack = packOf(q) ?: return@choose true
            val memory = if (pack == ModelPack.BIREFNET) BIREFNET_MEMORY else ISNET_MEMORY
            // A model already loaded holds its weights: the run needs the rest.
            val need = if (handle != 0L && pack == handlePack) memory - pack.bytes else memory
            ModelPacks.isInstalled(context, pack) && ModelPacks.roomFor(context, need, pack.id)
        }
        val pack = packOf(quality)
        if (handle != 0L && pack == handlePack) return handle
        if (!loaded) throw IOException("Subject detection is not available on this device")
        if (handle != 0L) nativeFree(handle)
        handle = 0L
        when (pack) {
            null -> {
                handle = nativeLoad(context.applicationContext.assets, PARAM, MODEL)
                size = SubjectMask.MODEL_SIZE
            }
            ModelPack.BIREFNET -> {
                val param = ModelPacks.file(context, pack, "birefnet.ncnn.param") ?: throw IOException("The model pack is gone")
                val model = ModelPacks.file(context, pack, "birefnet.ncnn.bin") ?: throw IOException("The model pack is gone")
                // Its sigmoid already gives the mask in 0..1: kept as it is.
                handle = nativeLoadFile(param.path, model.path, BIREFNET_SIZE, IMAGENET_MEAN, IMAGENET_DEVIATION, false)
                size = BIREFNET_SIZE
            }
            else -> {
                val param = ModelPacks.file(context, pack, "isnet.ncnn.param") ?: throw IOException("The model pack is gone")
                val model = ModelPacks.file(context, pack, "isnet.ncnn.bin") ?: throw IOException("The model pack is gone")
                handle = nativeLoadFile(param.path, model.path, ISNET_SIZE, ISNET_MEAN, ISNET_DEVIATION, true)
                size = ISNET_SIZE
            }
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
    }

    /**
     * The subject of [image], the whole source as stored, shown with orientation [base].
     * Blocking: call from a background thread.
     */
    @Synchronized
    fun segment(context: Context, image: Bitmap, base: BaseOrientation): SubjectMask {
        val h = handle(context)
        val grid = BrushRaster.size(image.width, image.height)
        val scaled = Bitmap.createScaledBitmap(image, grid.width, grid.height, true)
        val pixels = IntArray(grid.width * grid.height)
        scaled.getPixels(pixels, 0, grid.width, 0, 0, grid.width, grid.height)
        if (scaled !== image) scaled.recycle()
        val n = size
        val input = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        try {
            input.setPixels(SubjectMask.modelInput(pixels, grid.width, grid.height, base, n), 0, n, 0, 0, n, n)
            val raw = nativeRun(h, input) ?: throw IOException("Subject detection failed")
            return SubjectMask.fromModel(raw, base, grid.width, grid.height, n)
        } finally {
            input.recycle()
        }
    }

    /**
     * What the subject masks of [edit] cover in [source], or null without any: the main
     * subject, the objects their points select (see ObjectSelector), the sky, the parts of
     * people and landscape (see SceneSegmenter) and the depth (see DepthEstimator). The photo is decoded
     * at about the size of a mask's grid, so it works on photos of any size.
     */
    fun forEdit(context: Context, source: RegionSource, base: BaseOrientation, edit: EditState): Subjects? {
        val points = edit.masks.filter { it.enabled }.flatMap { it.mask.selections() }.filter { it.type == MaskType.SUBJECT }.map { it.points }
        val needsSky = edit.masks.filter { it.enabled }.any { it.mask.selections().any { m -> m.type == MaskType.SKY } }
        val regions = SceneSegmenter.regionsOf(edit)
        val needsDepth = DepthEstimator.needed(edit)
        if (points.isEmpty() && !needsSky && regions.isEmpty() && !needsDepth) return null
        var sample = 1
        while (max(source.width, source.height) / (sample * 2) >= BrushRaster.LONG_EDGE * 2) sample *= 2
        val bitmap = source.decode(Rect(0, 0, source.width, source.height), sample)
        return try {
            Subjects(
                sky = if (needsSky) SkySelector.select(context, bitmap, base) else null,
                main = if (points.any { it.isEmpty() }) segment(context, bitmap, base) else null,
                objects = points.filter { it.isNotEmpty() }.distinct().associateWith { ObjectSelector.select(context, bitmap, base, it) },
                // Without the masks pack, people and landscape masks keep only their strokes.
                regions = try {
                    SceneSegmenter.segment(context, bitmap, base, regions)
                } catch (_: SceneSegmenter.MissingPack) {
                    emptyMap()
                },
                // Without the depth pack, depth masks keep only their strokes too.
                depth = if (!needsDepth) null else try {
                    DepthEstimator.estimate(context, bitmap, base)
                } catch (_: DepthEstimator.MissingPack) {
                    null
                },
            )
        } finally {
            bitmap.recycle()
        }
    }

    @JvmStatic private external fun nativeLoad(assets: AssetManager, param: String, model: String): Long
    @JvmStatic private external fun nativeLoadFile(
        param: String,
        model: String,
        size: Int,
        mean: FloatArray,
        deviation: FloatArray,
        normalizeOutput: Boolean,
    ): Long
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeRun(handle: Long, input: Bitmap): ByteArray?
}
