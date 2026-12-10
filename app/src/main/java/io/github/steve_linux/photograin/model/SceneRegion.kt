// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What a [MaskType.PEOPLE] or [MaskType.LANDSCAPE] mask selects, found by the models of the
 * masks pack (see docs/AI_MASKS.md). [people] regions come from the people model (the
 * first four) or from the face landmarks (the rest); landscape regions from the scene model,
 * as the sum of the chances of its [classes] (ADE20K ids, 1 based as the model numbers them).
 */
@Serializable
enum class SceneRegion(val people: Boolean, val classes: IntArray = IntArray(0)) {
    FACE_SKIN(true),
    BODY_SKIN(true),
    HAIR(true),
    CLOTHES(true),
    EYES(true),
    IRISES(true),
    EYEBROWS(true),
    LIPS(true),
    TEETH(true),

    // water, sea, river, swimming pool, waterfall, lake
    WATER(false, intArrayOf(22, 27, 61, 110, 114, 129)),

    // tree, grass, plant, field, flower, palm
    VEGETATION(false, intArrayOf(5, 10, 18, 30, 67, 73)),

    // mountain, hill
    MOUNTAINS(false, intArrayOf(17, 69)),

    // wall, building, house, skyscraper, bridge, hovel, tower
    ARCHITECTURE(false, intArrayOf(1, 2, 26, 49, 62, 80, 85)),

    // earth, rock, sand, dirt track, land
    NATURAL_GROUND(false, intArrayOf(14, 35, 47, 92, 95)),

    // floor, road, sidewalk, path, stairs, runway, stairway, step
    ARTIFICIAL_GROUND(false, intArrayOf(4, 7, 12, 53, 54, 55, 60, 122));

    /** Found from the face landmarks rather than from the people model's classes. */
    val facial: Boolean get() = people && ordinal >= EYES.ordinal

    companion object {
        val forPeople = entries.filter { it.people }
        val forLandscape = entries.filter { !it.people }

        /** The regions a mask of [type] can select, or none for other types. */
        fun of(type: MaskType): List<SceneRegion> = when (type) {
            MaskType.PEOPLE -> forPeople
            MaskType.LANDSCAPE -> forLandscape
            else -> emptyList()
        }
    }
}

/**
 * Turns what the models of the masks pack compute into [SubjectMask]s. Everything here works
 * in the upright photo squeezed to a square, normalized to 0..1, as [SubjectMask.modelInput]
 * prepares it, so a result goes back to the stored source through [SubjectMask.fromModel].
 */
object SceneParsing {
    /** The people model sees a 256 square; its classes, in order. */
    const val PEOPLE_SIZE = 256
    const val PEOPLE_CLASSES = 6
    private val peopleClass = mapOf(
        SceneRegion.HAIR to 1, SceneRegion.BODY_SKIN to 2, SceneRegion.FACE_SKIN to 3, SceneRegion.CLOTHES to 4,
    )

    /** The scene model sees a 513 square and gives the chances of 151 classes on a 129 square. */
    const val LANDSCAPE_SIZE = 513
    const val LANDSCAPE_OUT = 129
    const val LANDSCAPE_CLASSES = 151

    /** The face landmarks model sees a 256 square around a face and gives 478 points. */
    const val FACE_SIZE = 256
    const val FACE_POINTS = 478

    /** Facial regions are drawn on a square this large before going back to the source. */
    const val FACE_CANVAS = 768

    /** A model's chance below this counts as outside the region, above [INSIDE] as inside. */
    const val OUTSIDE = 0.3f
    const val INSIDE = 0.6f

    /** Fewer confident pixels than this part of the square: nothing found, an empty mask. */
    const val MIN_FOUND = 0.002f

    /**
     * The chance, 0..255, that each pixel of the people model's output [logits] (n x n x
     * [PEOPLE_CLASSES], channels last) belongs to [region], one of the model's classes.
     */
    fun peopleChance(logits: FloatArray, region: SceneRegion, n: Int = PEOPLE_SIZE): ByteArray {
        val k = peopleClass[region] ?: throw IllegalArgumentException("$region is not a class of the people model")
        require(logits.size == n * n * PEOPLE_CLASSES) { "Expected ${n * n * PEOPLE_CLASSES} values, got ${logits.size}" }
        return chance(logits, n * n, PEOPLE_CLASSES, intArrayOf(k))
    }

    /**
     * The chance, 0..255, that each pixel of the people model's output [logits] belongs to a
     * person at all: any of its classes but the background (class 0).
     */
    fun personChance(logits: FloatArray, n: Int = PEOPLE_SIZE): ByteArray {
        require(logits.size == n * n * PEOPLE_CLASSES) { "Expected ${n * n * PEOPLE_CLASSES} values, got ${logits.size}" }
        return chance(logits, n * n, PEOPLE_CLASSES, IntArray(PEOPLE_CLASSES - 1) { it + 1 })
    }

    /** The chance, 0..255, of [region] for each pixel of the scene model's output [logits], channels last. */
    fun landscapeChance(logits: FloatArray, region: SceneRegion, n: Int = LANDSCAPE_OUT): ByteArray {
        require(!region.people)
        require(logits.size == n * n * LANDSCAPE_CLASSES) { "Expected ${n * n * LANDSCAPE_CLASSES} values, got ${logits.size}" }
        return chance(logits, n * n, LANDSCAPE_CLASSES, region.classes)
    }

    /** Softmax of each of [pixels] rows of [classes] logits, summed over [wanted]. */
    private fun chance(logits: FloatArray, pixels: Int, classes: Int, wanted: IntArray): ByteArray {
        val out = ByteArray(pixels)
        for (p in 0 until pixels) {
            val o = p * classes
            var top = Float.NEGATIVE_INFINITY
            for (c in 0 until classes) top = max(top, logits[o + c])
            var sum = 0.0
            for (c in 0 until classes) sum += exp((logits[o + c] - top).toDouble())
            var part = 0.0
            for (c in wanted) part += exp((logits[o + c] - top).toDouble())
            out[p] = (part / sum * 255).roundToInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    /**
     * The mask for a source whose brush grid is [width] x [height], from the upright chances
     * [raw] ([n] squared), or an empty mask when fewer than [minFound] of its values are sure
     * (by default [MIN_FOUND] of the square).
     */
    fun toMask(
        raw: ByteArray, base: BaseOrientation, width: Int, height: Int, n: Int,
        minFound: Int = max(1, (n * n * MIN_FOUND).roundToInt()),
    ): SubjectMask {
        val sure = raw.count { (it.toInt() and 255) >= (INSIDE * 255).toInt() }
        if (sure < minFound) return SubjectMask(width, height, ByteArray(width * height))
        return SubjectMask.fromModel(raw, base, width, height, n, OUTSIDE, INSIDE)
    }

    /**
     * The [w] x [h] ARGB [pixels] of a photo stored with orientation [base], turned upright:
     * mirrored if [BaseOrientation.mirror], then turned clockwise [BaseOrientation.quarterTurns]
     * times, as [SubjectMask.uprightToStored] has it. An odd number of turns swaps the sides.
     */
    fun upright(pixels: IntArray, w: Int, h: Int, base: BaseOrientation): IntArray {
        require(pixels.size == w * h)
        val turns = base.quarterTurns.mod(4)
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var ux = if (base.mirror) w - 1 - x else x
            var uy = y
            var cw = w
            var ch = h
            // A clockwise turn moves (x, y) of a cw x ch image to (ch - 1 - y, x).
            repeat(turns) {
                val nx = ch - 1 - uy
                uy = ux
                ux = nx
                val t = cw; cw = ch; ch = t
            }
            out[uy * cw + ux] = pixels[y * w + x]
        }
        return out
    }

    /**
     * The square [left], [top], [side] (in pixels) of the [w] x [h] ARGB image [pixels], resampled
     * bilinearly to [n] x [n]; black outside the image.
     */
    fun crop(pixels: IntArray, w: Int, h: Int, left: Float, top: Float, side: Float, n: Int): IntArray {
        val out = IntArray(n * n)
        fun at(x: Int, y: Int): Int = if (x < 0 || y < 0 || x >= w || y >= h) 0xFF000000.toInt() else pixels[y * w + x]
        for (ty in 0 until n) for (tx in 0 until n) {
            val sx = left + (tx + 0.5f) * side / n - 0.5f
            val sy = top + (ty + 0.5f) * side / n - 0.5f
            val x0 = kotlin.math.floor(sx).toInt()
            val y0 = kotlin.math.floor(sy).toInt()
            val ax = sx - x0
            val ay = sy - y0
            val c00 = at(x0, y0); val c10 = at(x0 + 1, y0); val c01 = at(x0, y0 + 1); val c11 = at(x0 + 1, y0 + 1)
            var argb = 0xFF000000.toInt()
            for (shift in intArrayOf(16, 8, 0)) {
                fun ch(c: Int) = (c shr shift and 0xFF).toFloat()
                val top0 = ch(c00) * (1 - ax) + ch(c10) * ax
                val bottom = ch(c01) * (1 - ax) + ch(c11) * ax
                argb = argb or ((top0 * (1 - ay) + bottom * ay).roundToInt().coerceIn(0, 255) shl shift)
            }
            out[ty * n + tx] = argb
        }
        return out
    }

    /** A box in normalized upright coordinates. */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /**
     * The faces in the people model's face-skin [chance] (n squared bytes), as boxes in
     * normalized upright coordinates, largest first: each group of touching sure pixels big
     * enough to be a face. At most [limit].
     */
    fun faces(chance: ByteArray, n: Int = PEOPLE_SIZE, limit: Int = 8): List<Box> {
        require(chance.size == n * n)
        val sure = BooleanArray(n * n) { (chance[it].toInt() and 255) >= 128 }
        val seen = BooleanArray(n * n)
        val found = mutableListOf<Pair<Int, Box>>()
        val stack = IntArray(n * n)
        for (start in 0 until n * n) {
            if (!sure[start] || seen[start]) continue
            var size = 0
            var x0 = n
            var y0 = n
            var x1 = -1
            var y1 = -1
            var top = 0
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val p = stack[--top]
                val x = p % n
                val y = p / n
                size++
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                if (x > 0 && sure[p - 1] && !seen[p - 1]) { seen[p - 1] = true; stack[top++] = p - 1 }
                if (x < n - 1 && sure[p + 1] && !seen[p + 1]) { seen[p + 1] = true; stack[top++] = p + 1 }
                if (y > 0 && sure[p - n] && !seen[p - n]) { seen[p - n] = true; stack[top++] = p - n }
                if (y < n - 1 && sure[p + n] && !seen[p + n]) { seen[p + n] = true; stack[top++] = p + n }
            }
            // Smaller than about 8 x 8 model pixels, landmarks would be guesswork.
            if (size >= MIN_FACE_PIXELS) {
                found += size to Box(x0.toFloat() / n, y0.toFloat() / n, (x1 + 1f) / n, (y1 + 1f) / n)
            }
        }
        return found.sortedByDescending { it.first }.take(limit).map { it.second }
    }

    const val MIN_FACE_PIXELS = 64

    /**
     * The square, in upright pixels of a [w] x [h] photo, that the landmarks model sees for
     * the face [box]: centered on it and 1.5 times its longer side, as the model was trained
     * on a face with some margin. Returns left, top and side.
     */
    fun faceCrop(box: Box, w: Int, h: Int): Triple<Float, Float, Float> {
        val cx = (box.left + box.right) / 2 * w
        val cy = (box.top + box.bottom) / 2 * h
        val side = max(box.width * w, box.height * h) * 1.5f
        return Triple(cx - side / 2, cy - side / 2, side)
    }

    // Contours of the face landmarks, in order around each shape (MediaPipe Face Mesh numbering).
    val RIGHT_EYE = intArrayOf(33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246)
    val LEFT_EYE = intArrayOf(263, 249, 390, 373, 374, 380, 381, 382, 362, 398, 384, 385, 386, 387, 388, 466)
    val RIGHT_EYEBROW = intArrayOf(46, 53, 52, 65, 55, 107, 66, 105, 63, 70)
    val LEFT_EYEBROW = intArrayOf(276, 283, 282, 295, 285, 336, 296, 334, 293, 300)
    val LIPS_OUTER = intArrayOf(61, 146, 91, 181, 84, 17, 314, 405, 321, 375, 291, 409, 270, 269, 267, 0, 37, 39, 40, 185)
    val LIPS_INNER = intArrayOf(78, 95, 88, 178, 87, 14, 317, 402, 318, 324, 308, 415, 310, 311, 312, 13, 82, 81, 80, 191)

    /** Iris centers, each followed by four points on its edge. */
    const val RIGHT_IRIS = 468
    const val LEFT_IRIS = 473

    /** A shape in normalized upright coordinates: polygons filled, minus [holes], and [circles] (x, y, radius) inside [clip]. */
    class Shape(
        val polygons: List<FloatArray> = emptyList(),
        val holes: List<FloatArray> = emptyList(),
        val circles: List<Triple<Float, Float, Float>> = emptyList(),
        val clip: List<FloatArray> = emptyList(),
    )

    /**
     * The shape of the facial [region] from one face's [landmarks] (x, y, z per point, in the
     * model's [FACE_SIZE] square) seen through the crop [left], [top], [side] of a [w] x [h]
     * upright photo.
     */
    fun facialShape(region: SceneRegion, landmarks: FloatArray, left: Float, top: Float, side: Float, w: Int, h: Int): Shape {
        require(region.facial)
        require(landmarks.size >= FACE_POINTS * 3)
        fun x(i: Int) = (left + landmarks[3 * i] / FACE_SIZE * side) / w
        fun y(i: Int) = (top + landmarks[3 * i + 1] / FACE_SIZE * side) / h
        fun polygon(ids: IntArray) = FloatArray(ids.size * 2) { k -> if (k % 2 == 0) x(ids[k / 2]) else y(ids[k / 2]) }
        val eyes = listOf(polygon(RIGHT_EYE), polygon(LEFT_EYE))
        return when (region) {
            SceneRegion.EYES -> Shape(polygons = eyes)
            SceneRegion.IRISES -> {
                // The radius in pixels, as the mean distance of the four edge points from the center.
                fun iris(c: Int): Triple<Float, Float, Float> {
                    val cx = x(c) * w
                    val cy = y(c) * h
                    val r = (1..4).map { hypot(x(c + it) * w - cx, y(c + it) * h - cy) }.average().toFloat()
                    return Triple(x(c), y(c), r)
                }
                Shape(circles = listOf(iris(RIGHT_IRIS), iris(LEFT_IRIS)), clip = eyes)
            }
            SceneRegion.EYEBROWS -> Shape(polygons = listOf(polygon(RIGHT_EYEBROW), polygon(LEFT_EYEBROW)))
            SceneRegion.LIPS -> Shape(polygons = listOf(polygon(LIPS_OUTER)), holes = listOf(polygon(LIPS_INNER)))
            SceneRegion.TEETH -> Shape(polygons = listOf(polygon(LIPS_INNER)))
            else -> Shape()
        }
    }

    /**
     * Draws [shapes] on an [n] x [n] square of the upright photo (squeezed, so a circle's
     * radius, in pixels of the [w] x [h] photo, becomes an ellipse), with 4 x 4 samples a
     * pixel for smooth edges. Returns 0..255 coverage.
     */
    fun draw(shapes: List<Shape>, w: Int, h: Int, n: Int = FACE_CANVAS): ByteArray {
        val out = ByteArray(n * n)
        val s = 4
        for (shape in shapes) {
            val boxes = (shape.polygons.map { bounds(it) } + shape.circles.map { (cx, cy, r) ->
                Box(cx - r / w, cy - r / h, cx + r / w, cy + r / h)
            })
            for (b in boxes) {
                val px0 = (b.left * n).toInt().coerceIn(0, n - 1)
                val px1 = (b.right * n).toInt().coerceIn(0, n - 1)
                val py0 = (b.top * n).toInt().coerceIn(0, n - 1)
                val py1 = (b.bottom * n).toInt().coerceIn(0, n - 1)
                for (py in py0..py1) for (px in px0..px1) {
                    var hit = 0
                    for (sy in 0 until s) for (sx in 0 until s) {
                        val u = (px + (sx + 0.5f) / s) / n
                        val v = (py + (sy + 0.5f) / s) / n
                        if (covers(shape, u, v, w, h)) hit++
                    }
                    if (hit == 0) continue
                    val value = max(out[py * n + px].toInt() and 255, hit * 255 / (s * s))
                    out[py * n + px] = value.toByte()
                }
            }
        }
        return out
    }

    private fun covers(shape: Shape, u: Float, v: Float, w: Int, h: Int): Boolean {
        if (shape.holes.any { inside(it, u, v) }) return false
        if (shape.polygons.any { inside(it, u, v) }) return true
        if (shape.circles.isEmpty()) return false
        val inCircle = shape.circles.any { (cx, cy, r) -> hypot((u - cx) * w, (v - cy) * h) <= r }
        return inCircle && (shape.clip.isEmpty() || shape.clip.any { inside(it, u, v) })
    }

    private fun bounds(p: FloatArray): Box {
        var x0 = 1f; var y0 = 1f; var x1 = 0f; var y1 = 0f
        for (k in p.indices step 2) {
            x0 = min(x0, p[k]); x1 = max(x1, p[k]); y0 = min(y0, p[k + 1]); y1 = max(y1, p[k + 1])
        }
        return Box(x0, y0, x1, y1)
    }

    /** Even-odd test of the point ([x], [y]) against the closed polygon [p] (x, y pairs). */
    fun inside(p: FloatArray, x: Float, y: Float): Boolean {
        var result = false
        val count = p.size / 2
        var j = count - 1
        for (i in 0 until count) {
            val xi = p[2 * i]; val yi = p[2 * i + 1]
            val xj = p[2 * j]; val yj = p[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
                result = !result
            }
            j = i
        }
        return result
    }
}
