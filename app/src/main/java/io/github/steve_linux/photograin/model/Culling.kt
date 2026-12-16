// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What assisted culling measured on one photo, once, so that grouping and ranking are quick.
 * Everything is computed on the phone from a small upright decode of the photo.
 */
@Serializable
data class ShotAnalysis(
    /** 64-bit perceptual hash (DCT of a 32 x 32 grayscale picture): near photos differ in few bits. */
    val hash: Long,
    /** Mean red, green and blue, 0..1: keeps apart photos whose hashes match only by chance. */
    val color: List<Float>,
    /** Focus of the sharpest part of the photo (see [Culling.sharpness]); only comparable within a scene. */
    val sharpness: Float,
    /** Focus around the eyes of the faces found, or null without faces. */
    val faceSharpness: Float? = null,
    /** Share of pixels blown to white or crushed to black. */
    val clipped: Float = 0f,
    /** Eye openness of each face found (see [Culling.eyeOpenness]), largest face first. */
    val eyes: List<Float> = emptyList(),
    /** Whether faces were looked for at all (the masks pack is needed for it). */
    val facesChecked: Boolean = false,
    val version: Int = Culling.VERSION,
)

/** A photo to cull: its [uri] as text, when it was taken and what was measured on it. */
data class Shot(val uri: String, val takenMillis: Long, val analysis: ShotAnalysis)

/** Why a photo was suggested or not, shown beside it. */
enum class CullReason { SHARPEST, EYES_OPEN, EYES_CLOSED, BLURRY, BADLY_EXPOSED, DUPLICATE }

data class CullVerdict(val shot: Shot, val score: Float, val best: Boolean, val reasons: List<CullReason>)

/** Photos that look alike, in shooting order, with the one [best] to keep. [duplicates] when they are copies of each other. */
data class CullGroup(val verdicts: List<CullVerdict>, val duplicates: Boolean) {
    val best: CullVerdict get() = verdicts.first { it.best }
    val startMillis: Long get() = verdicts.minOf { it.shot.takenMillis }
}

/**
 * Assisted culling, as Lightroom's: groups near-identical photos (bursts, retakes, copies) and
 * suggests the one to keep by focus, open eyes and exposure. Plain arithmetic, on the phone.
 */
object Culling {
    /** Bumped when the measures change, so older analyses are made again. */
    const val VERSION = 2

    /** Side of the grayscale picture the perceptual hash is taken from. */
    const val HASH_SIDE = 32

    /**
     * How alike photos must be to share a group: perceptual hash bits that may differ for
     * copies ([duplicateBits], whenever they were taken) and for similar shots
     * ([similarBits], taken at most [windowMillis] apart).
     */
    enum class Strictness(val duplicateBits: Int, val similarBits: Int, val windowMillis: Long) {
        STRICT(3, 10, 60_000L),
        NORMAL(5, 14, 3 * 60_000L),
        LOOSE(6, 18, 15 * 60_000L),
    }

    /** Eye openness below this is a closed eye (eye aspect ratio; open eyes measure about 0.25 to 0.35). */
    const val CLOSED_EYES = 0.18f

    /** A photo this much less sharp than the sharpest of its group is called blurry. */
    const val BLURRY = 0.6f

    /**
     * Mean chromaticities (each channel's share of the three) further apart than this keep
     * photos apart. Shares, not levels: a copy one stop brighter or darker keeps its shares.
     */
    const val COLOR_TOLERANCE = 0.04f

    // ---- Measures ----

    /** Grayscale 0..255 of ARGB [pixels]. */
    fun luma(pixels: IntArray): FloatArray = FloatArray(pixels.size) { i ->
        val c = pixels[i]
        0.299f * (c shr 16 and 0xFF) + 0.587f * (c shr 8 and 0xFF) + 0.114f * (c and 0xFF)
    }

    /** Mean red, green and blue of ARGB [pixels], 0..1. */
    fun meanColor(pixels: IntArray): List<Float> {
        if (pixels.isEmpty()) return listOf(0f, 0f, 0f)
        var r = 0L
        var g = 0L
        var b = 0L
        for (c in pixels) {
            r += c shr 16 and 0xFF
            g += c shr 8 and 0xFF
            b += c and 0xFF
        }
        val n = pixels.size * 255f
        return listOf(r / n, g / n, b / n)
    }

    /** [gray] ([w] x [h]) averaged down to [n] x [n], each value the mean of the pixels it covers. */
    fun shrink(gray: FloatArray, w: Int, h: Int, n: Int): FloatArray {
        require(gray.size == w * h && w > 0 && h > 0)
        val out = FloatArray(n * n)
        for (ty in 0 until n) {
            val y0 = ty * h / n
            val y1 = max(y0 + 1, (ty + 1) * h / n)
            for (tx in 0 until n) {
                val x0 = tx * w / n
                val x1 = max(x0 + 1, (tx + 1) * w / n)
                var sum = 0f
                for (y in y0 until y1) for (x in x0 until x1) sum += gray[y * w + x]
                out[ty * n + tx] = sum / ((y1 - y0) * (x1 - x0))
            }
        }
        return out
    }

    /**
     * The perceptual hash of [gray] ([w] x [h]): the 8 x 8 lowest frequencies of the discrete
     * cosine transform of a 32 x 32 picture, each bit saying whether one is above their median.
     * The small picture is first replaced by the ranks of its values, so any change of
     * exposure, contrast or tone curve that keeps darker parts darker leaves the hash as it was.
     * Robust to resizing and recompression too; a different framing or subject changes many bits.
     */
    fun perceptualHash(gray: FloatArray, w: Int, h: Int): Long {
        val n = HASH_SIDE
        val small = ranks(shrink(gray, w, h, n))
        val k = 8
        // Separable DCT-II: rows, then columns, only the first k frequencies of each.
        val basis = Array(k) { u -> FloatArray(n) { x -> cos((2 * x + 1) * u * PI / (2 * n)).toFloat() } }
        val rows = FloatArray(n * k)
        for (y in 0 until n) for (u in 0 until k) {
            var s = 0f
            for (x in 0 until n) s += small[y * n + x] * basis[u][x]
            rows[y * k + u] = s
        }
        val coefficients = FloatArray(k * k)
        for (v in 0 until k) for (u in 0 until k) {
            var s = 0f
            for (y in 0 until n) s += rows[y * k + u] * basis[v][y]
            coefficients[v * k + u] = s
        }
        // The DC term is the mean brightness: left out of the median, so exposure barely matters.
        val median = coefficients.drop(1).sorted().let { (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
        var hash = 0L
        for (i in 0 until k * k) if (coefficients[i] > median) hash = hash or (1L shl i)
        return hash
    }

    /** Each of [values] replaced by its rank, 0..1; equal values (clipped areas) share their mean rank. */
    fun ranks(values: FloatArray): FloatArray {
        val order = values.indices.sortedBy { values[it] }
        val out = FloatArray(values.size)
        val last = (values.size - 1).coerceAtLeast(1).toFloat()
        var i = 0
        while (i < order.size) {
            var j = i
            while (j + 1 < order.size && values[order[j + 1]] == values[order[i]]) j++
            val rank = (i + j) / 2f / last
            for (k in i..j) out[order[k]] = rank
            i = j + 1
        }
        return out
    }

    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /**
     * How sharp [gray] ([w] x [h]) is where it is sharpest: the variance of the Laplacian in each
     * cell of a 6 x 6 grid, averaged over the three best cells, so a sharp subject on a soft
     * background still counts as sharp. A light blur first keeps sensor noise from passing for detail.
     */
    fun sharpness(gray: FloatArray, w: Int, h: Int): Float {
        if (w < 8 || h < 8) return 0f
        val smooth = boxBlur(gray, w, h)
        val cells = 6
        val scores = ArrayList<Float>(cells * cells)
        for (cy in 0 until cells) for (cx in 0 until cells) {
            val x0 = max(1, cx * w / cells)
            val x1 = min(w - 1, (cx + 1) * w / cells)
            val y0 = max(1, cy * h / cells)
            val y1 = min(h - 1, (cy + 1) * h / cells)
            scores += laplacianVariance(smooth, w, x0, y0, x1, y1)
        }
        return scores.sortedDescending().take(3).average().toFloat()
    }

    /** The variance of the Laplacian of [gray] (width [w]) in the box [x0], [y0] to [x1], [y1] (exclusive), after a light blur. */
    fun sharpnessIn(gray: FloatArray, w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float? {
        val left = max(1, x0)
        val top = max(1, y0)
        val right = min(w - 1, x1)
        val bottom = min(h - 1, y1)
        if (right - left < 6 || bottom - top < 4) return null
        return laplacianVariance(boxBlur(gray, w, h), w, left, top, right, bottom)
    }

    private fun laplacianVariance(g: FloatArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var sum = 0.0
        var sum2 = 0.0
        var count = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * w + x
            val l = (g[i - 1] + g[i + 1] + g[i - w] + g[i + w] - 4 * g[i]).toDouble()
            sum += l
            sum2 += l * l
            count++
        }
        if (count == 0) return 0f
        val mean = sum / count
        return (sum2 / count - mean * mean).toFloat()
    }

    private fun boxBlur(g: FloatArray, w: Int, h: Int): FloatArray {
        val out = g.copyOf()
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            out[i] = (g[i] * 4 + g[i - 1] + g[i + 1] + g[i - w] + g[i + w]) / 8f
        }
        return out
    }

    /** Share of [gray] values blown out (above 250) or crushed (below 4). */
    fun clipped(gray: FloatArray): Float {
        if (gray.isEmpty()) return 0f
        return gray.count { it > 250f || it < 4f }.toFloat() / gray.size
    }

    // Six points around each eye in the face landmarks (MediaPipe Face Mesh numbering):
    // the two corners, then two above and two below, as the eye aspect ratio wants them.
    private val RIGHT_EYE = intArrayOf(33, 160, 158, 133, 153, 144)
    private val LEFT_EYE = intArrayOf(362, 385, 387, 263, 373, 380)

    /**
     * How open the eyes of one face are: the eye aspect ratio (Soukupová and Čech, 2016) of the
     * less open eye, from [landmarks] (x, y, z per point). About 0.3 open, below 0.18 closed.
     */
    fun eyeOpenness(landmarks: FloatArray): Float {
        fun ratio(ids: IntArray): Float {
            fun d(a: Int, b: Int) = hypot(landmarks[3 * ids[a]] - landmarks[3 * ids[b]], landmarks[3 * ids[a] + 1] - landmarks[3 * ids[b] + 1])
            val width = d(0, 3)
            return if (width <= 0f) 0f else (d(1, 5) + d(2, 4)) / (2 * width)
        }
        return min(ratio(RIGHT_EYE), ratio(LEFT_EYE))
    }

    /** The box around both eyes, as indices into [landmarks]' points, for [eyeBox]. */
    private val EYES_OUTLINE = RIGHT_EYE + LEFT_EYE

    /** Left, top, right and bottom of both eyes in [landmarks]' own coordinates, with a margin. */
    fun eyeBox(landmarks: FloatArray): FloatArray {
        val xs = EYES_OUTLINE.map { landmarks[3 * it] }
        val ys = EYES_OUTLINE.map { landmarks[3 * it + 1] }
        val margin = (xs.max() - xs.min()) * 0.1f
        return floatArrayOf(xs.min() - margin, ys.min() - margin * 2, xs.max() + margin, ys.max() + margin * 2)
    }

    // ---- Grouping and ranking ----

    /** Each channel's share of [color]; null when the photo is too dark to tell its color. */
    fun chromaticity(color: List<Float>): List<Float>? {
        val sum = color.sum()
        return if (sum < 0.03f) null else color.map { it / sum }
    }

    fun colorClose(a: ShotAnalysis, b: ShotAnalysis): Boolean {
        if (a.color.size != b.color.size) return false
        val ca = chromaticity(a.color) ?: return true
        val cb = chromaticity(b.color) ?: return true
        return ca.indices.all { abs(ca[it] - cb[it]) <= COLOR_TOLERANCE }
    }

    /**
     * The groups of [shots] that look alike, each ranked, newest group first. Copies are found
     * among all of them; similar shots only among those taken close in time, as a burst is.
     * Photos alike with no other are left out.
     */
    fun groups(shots: List<Shot>, strictness: Strictness = Strictness.NORMAL): List<CullGroup> {
        val sorted = shots.distinctBy { it.uri }.sortedBy { it.takenMillis }
        val n = sorted.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var j = i
            while (parent[j] != r) { val next = parent[j]; parent[j] = r; j = next }
            return r
        }
        fun union(a: Int, b: Int) { parent[find(a)] = find(b) }
        for (i in 0 until n) {
            val a = sorted[i].analysis
            for (j in i + 1 until n) {
                val b = sorted[j].analysis
                val bits = distance(a.hash, b.hash)
                val near = sorted[j].takenMillis - sorted[i].takenMillis <= strictness.windowMillis
                if (!colorClose(a, b)) continue
                if (bits <= strictness.duplicateBits || (near && bits <= strictness.similarBits)) union(i, j)
            }
        }
        return (0 until n).groupBy(::find).values.filter { it.size > 1 }
            .map { members ->
                val group = members.map { sorted[it] }
                val duplicates = group.all { a -> group.all { b -> distance(a.analysis.hash, b.analysis.hash) <= strictness.duplicateBits } }
                CullGroup(rank(group, duplicates), duplicates)
            }
            .sortedByDescending { it.startMillis }
    }

    /**
     * Scores the photos of one group against each other: focus relative to the sharpest (at the
     * eyes when every photo has faces), eyes open relative to the most open, and a penalty for
     * more clipping than the best exposed. The highest score is the suggested keeper; ties go
     * to the first taken.
     */
    fun rank(group: List<Shot>, duplicates: Boolean = false): List<CullVerdict> {
        require(group.isNotEmpty())
        val all = group.map { it.analysis }
        val useFaces = all.all { it.faceSharpness != null }
        fun focus(a: ShotAnalysis) = if (useFaces) a.faceSharpness!! else a.sharpness
        val sharpest = all.maxOf(::focus).takeIf { it > 0f } ?: 1f
        val withFaces = all.any { it.eyes.isNotEmpty() }
        val openest = all.maxOfOrNull { it.eyes.minOrNull() ?: 0f }?.takeIf { it > 0f } ?: 1f
        val leastClipped = all.minOf { it.clipped }
        val scores = all.map { a ->
            var score = sqrt(focus(a) / sharpest)
            if (withFaces) {
                val eyes = if (a.eyes.isEmpty()) 0.5f else (a.eyes.min() / openest).coerceIn(0f, 1f)
                val closed = if (a.eyes.isEmpty()) 0f else a.eyes.count { it < CLOSED_EYES }.toFloat() / a.eyes.size
                score += 0.5f * eyes - 0.75f * closed
            }
            score - 2f * (a.clipped - leastClipped)
        }
        val bestIndex = scores.indices.maxWith(compareBy<Int> { scores[it] }.thenByDescending { it })
        val minRelative = all.minOf { focus(it) / sharpest }
        val someClosed = all.any { a -> a.eyes.any { it < CLOSED_EYES } }
        return group.mapIndexed { i, shot ->
            val a = shot.analysis
            val relative = focus(a) / sharpest
            val closed = a.eyes.any { it < CLOSED_EYES }
            val reasons = buildList {
                if (i == bestIndex) {
                    if (relative >= 0.999f && minRelative < 0.85f) add(CullReason.SHARPEST)
                    if (someClosed && !closed && a.eyes.isNotEmpty()) add(CullReason.EYES_OPEN)
                }
                if (closed) add(CullReason.EYES_CLOSED)
                if (relative < BLURRY) add(CullReason.BLURRY)
                if (a.clipped - leastClipped > 0.05f) add(CullReason.BADLY_EXPOSED)
                if (duplicates && i != bestIndex) add(CullReason.DUPLICATE)
            }
            CullVerdict(shot, scores[i], i == bestIndex, reasons)
        }
    }
}
