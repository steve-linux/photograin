// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.BrushRaster
import io.github.steve_linux.photograin.model.ContentAnalysis
import io.github.steve_linux.photograin.model.ContentTag
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.SceneParsing
import io.github.steve_linux.photograin.model.SceneRegion
import io.github.steve_linux.photograin.model.SubjectMask
import java.io.IOException

/**
 * Finds the parts of people and landscape for the people and landscape masks, with the three
 * models of the masks pack (see [ModelPack.MASKS] and docs/AI_MASKS.md) on the CPU, offline.
 * [SceneParsing] turns what they compute into masks.
 */
object SceneSegmenter {
    /** Thrown when the masks pack is not installed. */
    class MissingPack : IOException("The masks pack is not installed")

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_ai") }.isSuccess }

    private class Model(val file: String, val size: Int, val mean: Float, val deviation: Float, val outputs: Int)

    // The people and face models read 0..1, the scene model -1..1.
    private val PEOPLE = Model("people", SceneParsing.PEOPLE_SIZE, 0f, 1f, 1)
    private val FACE = Model("face", SceneParsing.FACE_SIZE, 0f, 1f, 2)
    private val LANDSCAPE = Model("landscape", SceneParsing.LANDSCAPE_SIZE, 0.5f, 0.5f, 1)

    private val handles = mutableMapOf<Model, Long>()

    fun isInstalled(context: Context) = ModelPacks.isInstalled(context, ModelPack.MASKS)

    /** The regions the enabled people and landscape masks of [edit] select. */
    fun regionsOf(edit: EditState): Set<SceneRegion> = edit.masks.filter { it.enabled }
        .flatMap { it.mask.selections() }.mapNotNull { it.sceneRegion }.toSet()

    @Synchronized
    private fun handle(context: Context, model: Model): Long {
        if (!isInstalled(context)) {
            free()
            throw MissingPack()
        }
        handles[model]?.let { return it }
        if (!loaded) throw IOException("AI masks are not available on this device")
        val param = ModelPacks.file(context, ModelPack.MASKS, "${model.file}.ncnn.param") ?: throw MissingPack()
        val bin = ModelPacks.file(context, ModelPack.MASKS, "${model.file}.ncnn.bin") ?: throw MissingPack()
        val h = nativeLoad(
            param.path, bin.path, model.size, FloatArray(3) { model.mean }, FloatArray(3) { model.deviation }, model.outputs,
        )
        handles[model] = h
        return h
    }

    /** Frees the models, for instance after the pack was removed. */
    @Synchronized
    fun free() {
        handles.values.forEach { nativeFree(it) }
        handles.clear()
    }

    @Synchronized
    private fun run(context: Context, model: Model, square: IntArray): Array<FloatArray> {
        val n = model.size
        val input = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        return try {
            input.setPixels(square, 0, n, 0, 0, n, n)
            nativeRun(handle(context, model), input) ?: throw IOException("AI mask failed")
        } finally {
            input.recycle()
        }
    }

    /**
     * The masks of [regions] in [image], the whole source as stored, shown with orientation
     * [base]; each is empty when nothing of it is found. Blocking: call from a background thread.
     * Throws [MissingPack] without the masks pack.
     */
    fun segment(context: Context, image: Bitmap, base: BaseOrientation, regions: Set<SceneRegion>): Map<SceneRegion, SubjectMask> {
        if (regions.isEmpty()) return emptyMap()
        val grid = BrushRaster.size(image.width, image.height)
        val scaled = Bitmap.createScaledBitmap(image, grid.width, grid.height, true)
        val pixels = IntArray(grid.width * grid.height)
        try {
            scaled.getPixels(pixels, 0, grid.width, 0, 0, grid.width, grid.height)
        } finally {
            if (scaled !== image) scaled.recycle()
        }
        val w = grid.width
        val h = grid.height
        val out = mutableMapOf<SceneRegion, SubjectMask>()
        val people = regions.filter { it.people }
        if (people.isNotEmpty()) {
            val n = SceneParsing.PEOPLE_SIZE
            val logits = run(context, PEOPLE, SubjectMask.modelInput(pixels, w, h, base, n))[0]
            for (region in people.filter { !it.facial }) {
                out[region] = SceneParsing.toMask(SceneParsing.peopleChance(logits, region, n), base, w, h, n)
            }
            val facial = people.filter { it.facial }
            if (facial.isNotEmpty()) {
                val faces = SceneParsing.faces(SceneParsing.peopleChance(logits, SceneRegion.FACE_SKIN, n), n)
                val upright = SceneParsing.upright(pixels, w, h, base)
                val uw = if (base.quarterTurns.mod(2) == 0) w else h
                val uh = if (base.quarterTurns.mod(2) == 0) h else w
                val shapes = facial.associateWith { mutableListOf<SceneParsing.Shape>() }
                for (face in faces) {
                    val (left, top, side) = SceneParsing.faceCrop(face, uw, uh)
                    val crop = SceneParsing.crop(upright, uw, uh, left, top, side, SceneParsing.FACE_SIZE)
                    val result = run(context, FACE, crop)
                    // The second output says how sure the model is that it sees a face.
                    if (result[1][0] <= 0f) continue
                    for (region in facial) shapes.getValue(region) += SceneParsing.facialShape(region, result[0], left, top, side, uw, uh)
                }
                for (region in facial) {
                    val drawn = SceneParsing.draw(shapes.getValue(region), uw, uh)
                    out[region] = SceneParsing.toMask(drawn, base, w, h, SceneParsing.FACE_CANVAS, minFound = 1)
                }
            }
        }
        val landscape = regions.filter { !it.people }
        if (landscape.isNotEmpty()) {
            val logits = run(context, LANDSCAPE, SubjectMask.modelInput(pixels, w, h, base, SceneParsing.LANDSCAPE_SIZE))[0]
            for (region in landscape) {
                val n = SceneParsing.LANDSCAPE_OUT
                out[region] = SceneParsing.toMask(SceneParsing.landscapeChance(logits, region, n), base, w, h, n)
            }
        }
        return out
    }

    /** One face's landmarks (x, y, z per point, in the face model's square) and the square [left], [top], [side] it was seen through, in upright pixels. */
    class FaceLandmarks(val landmarks: FloatArray, val left: Float, val top: Float, val side: Float)

    /**
     * The faces in the [w] x [h] upright ARGB [pixels], largest first, each with its landmarks,
     * as the facial masks find them. Blocking: call from a background thread. Throws
     * [MissingPack] without the masks pack.
     */
    fun faceLandmarks(context: Context, pixels: IntArray, w: Int, h: Int): List<FaceLandmarks> {
        val n = SceneParsing.PEOPLE_SIZE
        val logits = run(context, PEOPLE, SubjectMask.modelInput(pixels, w, h, BaseOrientation(), n))[0]
        val faces = SceneParsing.faces(SceneParsing.peopleChance(logits, SceneRegion.FACE_SKIN, n), n)
        return faces.mapNotNull { face ->
            val (left, top, side) = SceneParsing.faceCrop(face, w, h)
            val result = run(context, FACE, SceneParsing.crop(pixels, w, h, left, top, side, SceneParsing.FACE_SIZE))
            // The second output says how sure the model is that it sees a face.
            if (result[1][0] <= 0f) null else FaceLandmarks(result[0], left, top, side)
        }
    }

    /**
     * Where the people are in [image], the whole source as stored, shown with orientation
     * [base]: a mask over its [BrushRaster] grid, empty when nobody is there. For removing
     * people with [io.github.steve_linux.photograin.model.Distractions]. Blocking: call from
     * a background thread. Throws [MissingPack] without the masks pack.
     */
    fun people(context: Context, image: Bitmap, base: BaseOrientation): SubjectMask {
        val grid = BrushRaster.size(image.width, image.height)
        val scaled = Bitmap.createScaledBitmap(image, grid.width, grid.height, true)
        val pixels = IntArray(grid.width * grid.height)
        try {
            scaled.getPixels(pixels, 0, grid.width, 0, 0, grid.width, grid.height)
        } finally {
            if (scaled !== image) scaled.recycle()
        }
        val n = SceneParsing.PEOPLE_SIZE
        val logits = run(context, PEOPLE, SubjectMask.modelInput(pixels, grid.width, grid.height, base, n))[0]
        return SceneParsing.toMask(SceneParsing.personChance(logits, n), base, grid.width, grid.height, n, minFound = 1)
    }

    /**
     * What the upright photo [upright] shows (see [ContentTag]), for searching photos by their
     * content. Blocking: call from a background thread. Throws [MissingPack] without the masks pack.
     */
    fun classify(context: Context, upright: Bitmap): List<ContentTag> {
        val n = SceneParsing.LANDSCAPE_SIZE
        val out = SceneParsing.LANDSCAPE_OUT
        val logits = run(context, LANDSCAPE, pixelsOf(upright, n))[0]
        return ContentAnalysis.tags(logits, out, pixelsOf(upright, out))
    }

    /** [image] squeezed to an [n] square, as ARGB pixels. */
    private fun pixelsOf(image: Bitmap, n: Int): IntArray {
        val scaled = Bitmap.createScaledBitmap(image, n, n, true)
        val pixels = IntArray(n * n)
        try {
            scaled.getPixels(pixels, 0, n, 0, 0, n, n)
        } finally {
            if (scaled !== image) scaled.recycle()
        }
        return pixels
    }

    /**
     * Loads another model of the same kind (one RGBA square in, float tensors out; see
     * scene.h), for [FaceRecognizer] and [ContentEmbedder]. [mean] and [deviation] apply to every channel of v / 255.
     * Returns a handle for [runModel] and [freeModel].
     */
    internal fun loadModel(param: String, bin: String, size: Int, mean: Float, deviation: Float, outputs: Int): Long =
        loadModel(param, bin, size, FloatArray(3) { mean }, FloatArray(3) { deviation }, outputs)

    /** The same, with a [mean] and [deviation] for each channel, red first, for [ContentEmbedder]. */
    internal fun loadModel(param: String, bin: String, size: Int, mean: FloatArray, deviation: FloatArray, outputs: Int): Long {
        if (!loaded) throw IOException("AI models are not available on this device")
        return nativeLoad(param, bin, size, mean, deviation, outputs)
    }

    /** The outputs of the model [handle] for the ARGB_8888 square [input]. */
    internal fun runModel(handle: Long, input: Bitmap): Array<FloatArray> =
        nativeRun(handle, input) ?: throw IOException("The model failed")

    internal fun freeModel(handle: Long) = nativeFree(handle)

    @JvmStatic private external fun nativeLoad(
        param: String, model: String, size: Int, mean: FloatArray, deviation: FloatArray, outputs: Int,
    ): Long
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeRun(handle: Long, input: Bitmap): Array<FloatArray>?
}
