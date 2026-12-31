// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.steve_linux.photograin.model.Culling
import io.github.steve_linux.photograin.model.SceneParsing
import io.github.steve_linux.photograin.model.ShotAnalysis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Measures photos for assisted culling (see [Culling]), one after the other in the background
 * and offline: a perceptual hash, focus and exposure from a small decode, and, with the masks
 * pack, the faces' landmarks for open eyes and focus at the eyes. Results are kept in the app's
 * storage by photo, so a photo is measured once; [analyses] holds them.
 */
object CullingAnalyzer {
    private const val TAG = "CullingAnalyzer"

    /** Long edge of the decode measured: enough to tell a sharp burst frame from a soft one. */
    private const val SIZE = 1024

    data class Progress(val done: Int, val total: Int)

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val _analyses = MutableStateFlow<Map<String, ShotAnalysis>>(emptyMap())
    /** What was measured, by photo key (see [RecipeStore.keyOf]). */
    val analyses: StateFlow<Map<String, ShotAnalysis>> = _analyses.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var loaded = false

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), ShotAnalysis.serializer())

    private fun file(context: Context) = File(context.applicationContext.filesDir, "culling.json")

    /** Reads what was measured before, once. */
    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val f = file(context)
        _analyses.value = runCatching {
            if (f.exists()) json.decodeFromString(serializer, f.readText()) else emptyMap()
        }.onFailure { Log.w(TAG, "Cannot read the culling analyses", it) }.getOrDefault(emptyMap())
    }

    /** Whether [analysis] is current: measured by this version, and with faces if they can now be looked for. */
    private fun current(analysis: ShotAnalysis?, faces: Boolean) =
        analysis != null && analysis.version == Culling.VERSION && (analysis.facesChecked || !faces)

    /** How many of [uris] still need measuring. */
    fun missing(context: Context, uris: List<Uri>): Int {
        load(context)
        val faces = SceneSegmenter.isInstalled(context)
        return uris.count { !current(_analyses.value[CatalogStore.keyOf(it)], faces) }
    }

    /** Measures those of [uris] not measured yet. A new request waits for the one running. */
    @Synchronized
    fun analyze(context: Context, uris: List<Uri>) {
        val app = context.applicationContext
        load(app)
        val previous = job
        job = scope.launch {
            previous?.join()
            val faces = SceneSegmenter.isInstalled(app)
            val todo = uris.distinct().filter { !current(_analyses.value[CatalogStore.keyOf(it)], faces) }
            var unsaved = 0
            todo.forEachIndexed { i, uri ->
                if (!isActive) return@forEachIndexed
                _progress.value = Progress(i, todo.size)
                val analysis = runCatching { measure(app, uri, faces) }
                    .onFailure { Log.w(TAG, "Cannot measure $uri", it) }
                    .getOrNull() ?: return@forEachIndexed
                _analyses.update { it + (CatalogStore.keyOf(uri) to analysis) }
                // Saved now and then, so a long run stopped halfway is not lost.
                if (++unsaved >= 25) {
                    save(app)
                    unsaved = 0
                }
            }
            if (unsaved > 0) save(app)
        }.also { it.invokeOnCompletion { finished() } }
    }

    @Synchronized
    private fun finished() {
        if (job?.isActive != true) _progress.value = null
    }

    @Synchronized
    fun cancel() {
        // Every request, not only the last: those before it would go on otherwise. The last stays
        // in [job], so that a new one still waits for what was running to stop.
        scope.coroutineContext.cancelChildren()
        _progress.value = null
    }

    @Synchronized
    private fun save(context: Context) {
        val f = file(context)
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, _analyses.value))
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }.onFailure { Log.w(TAG, "Cannot save the culling analyses", it) }
    }

    /** Forgets photos gone from the phone, for instance after moving the rejects to the trash. */
    fun forget(context: Context, uris: List<Uri>) {
        load(context)
        val keys = uris.map(CatalogStore::keyOf).toSet()
        _analyses.update { it - keys }
        // Outside [scope], so that cancelling the analysis does not cancel this.
        CoroutineScope(Dispatchers.IO).launch { save(context.applicationContext) }
    }

    private fun measure(context: Context, uri: Uri, faces: Boolean): ShotAnalysis? {
        val bitmap = ImageLoader.thumbnail(context, uri, SIZE) ?: return null
        try {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val gray = Culling.luma(pixels)
            var eyes = emptyList<Float>()
            var faceSharpness: Float? = null
            var checked = false
            if (faces) {
                try {
                    val found = SceneSegmenter.faceLandmarks(context, pixels, w, h)
                    checked = true
                    eyes = found.map { Culling.eyeOpenness(it.landmarks) }
                    // Focus where it matters in a portrait: around the eyes, of the largest face.
                    faceSharpness = found.firstNotNullOfOrNull { face ->
                        val box = Culling.eyeBox(face.landmarks)
                        fun x(v: Float) = (face.left + v / SceneParsing.FACE_SIZE * face.side).roundToInt()
                        fun y(v: Float) = (face.top + v / SceneParsing.FACE_SIZE * face.side).roundToInt()
                        Culling.sharpnessIn(gray, w, h, x(box[0]), y(box[1]), x(box[2]), y(box[3]))
                    }
                } catch (e: SceneSegmenter.MissingPack) {
                    checked = false
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot look for faces in $uri", e)
                    checked = true
                }
            }
            return ShotAnalysis(
                hash = Culling.perceptualHash(gray, w, h),
                color = Culling.meanColor(pixels).map { (it * 1000).roundToInt() / 1000f },
                sharpness = round(Culling.sharpness(gray, w, h)),
                faceSharpness = faceSharpness?.let(::round),
                clipped = round(Culling.clipped(gray)),
                eyes = eyes.map(::round),
                facesChecked = checked,
            )
        } finally {
            bitmap.recycle()
        }
    }

    /** Four significant digits are plenty and keep the file small. */
    private fun round(v: Float): Float {
        if (v <= 0f || !v.isFinite()) return 0f
        val scale = 10.0.pow(3 - floor(log10(v.toDouble())))
        return (Math.round(v * scale) / scale).toFloat()
    }
}
