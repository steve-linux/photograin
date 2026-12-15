// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finding distractions to remove by themselves: people in the background, found by the people
 * model of the masks pack, and specks of sensor dust, found by looking for small, soft, dark
 * and round blots on smooth areas such as the sky. Also the "Visualize spots" view, which
 * shows the photo's fine detail in black and white so that dust stands out. Free of Android
 * APIs so it can be tested on the JVM.
 */
object Distractions {
    /** A person found in a mask grid: its box in grid pixels and how much of the grid it covers. */
    class Person(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val area: Int,
        /** The grid pixels of this person, as indices into the grid. */
        val pixels: IntArray,
    ) {
        val height get() = bottom - top + 1
    }

    /** A speck of dust: its center, source-normalized, and its radius in long-edge units. */
    data class Speck(val x: Float, val y: Float, val radius: Float, val strength: Float)

    /** A mask value at or above this counts as part of a person. */
    private const val PERSON_INSIDE = 128

    /** People smaller than this part of the photo are left alone: mostly noise of the model. */
    const val MIN_PERSON = 0.0004

    /** People larger than this part of the photo are never removed: there is not enough left to fill them from. */
    const val MAX_PERSON = 0.25

    /**
     * The largest person is the subject, and kept, when they cover at least this part of the
     * photo and are this many times larger than anybody else.
     */
    const val SUBJECT_AREA = 0.02
    const val SUBJECT_RATIO = 2.5

    /** The parts of a person the strokes are cut into, top to bottom. */
    private const val BANDS = 28

    /**
     * The people of the person [mask] ([w] x [h], 0..255): each set of touching pixels at
     * least [PERSON_INSIDE] is a person, largest first.
     */
    fun people(mask: ByteArray, w: Int, h: Int): List<Person> {
        require(mask.size == w * h)
        val inside = BooleanArray(w * h) { (mask[it].toInt() and 0xFF) >= PERSON_INSIDE }
        return components(inside, w, h).map { pixels ->
            var l = w; var t = h; var r = -1; var b = -1
            for (i in pixels) {
                val x = i % w; val y = i / w
                l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y)
            }
            Person(l, t, r, b, pixels.size, pixels)
        }.sortedByDescending { it.area }
    }

    /**
     * Which of [people] (largest first, as from [people]) in a grid of [total] pixels to
     * remove: not the tiny ones, not the very large ones, and not the subject of the photo.
     */
    fun removable(people: List<Person>, total: Int): List<Person> {
        val sized = people.filter { it.area >= MIN_PERSON * total }
        if (sized.isEmpty()) return emptyList()
        val first = sized[0]
        val second = sized.getOrNull(1)?.area ?: 0
        val subject = first.area >= SUBJECT_AREA * total && first.area >= SUBJECT_RATIO * second
        return sized.filterIndexed { i, p -> !(i == 0 && subject) && p.area <= MAX_PERSON * total }
    }

    /**
     * Brush strokes that cover [person] of a [w] x [h] grid with some room around, for a
     * [RetouchType.REMOVE] spot: one horizontal stroke for each run of the person in each of
     * [BANDS] bands, so the inpainting model fills the person and their soft edge.
     */
    fun strokes(person: Person, w: Int, h: Int): List<BrushStroke> {
        val step = max(1, ceil(person.height / BANDS.toDouble()).toInt())
        val margin = max(2.0, person.height * 0.04)
        val radiusPx = step * 0.75 + margin
        val long = max(w, h).toDouble()
        val radius = (radiusPx / long).toFloat()
        val inside = BooleanArray(w * h)
        for (i in person.pixels) inside[i] = true
        val out = mutableListOf<BrushStroke>()
        val columns = BooleanArray(w)
        var top = person.top
        while (top <= person.bottom) {
            val bottom = min(person.bottom, top + step - 1)
            columns.fill(false)
            for (y in top..bottom) for (x in person.left..person.right) if (inside[y * w + x]) columns[x] = true
            val cy = ((top + bottom + 1) / 2.0 / h).toFloat()
            var x = person.left
            while (x <= person.right) {
                if (!columns[x]) { x++; continue }
                var end = x
                // Gaps the brush covers anyway are part of the same run.
                while (true) {
                    var next = end + 1
                    while (next <= person.right && !columns[next]) next++
                    if (next > person.right || next - end > radiusPx) break
                    end = next
                }
                val x0 = ((x + 0.5) / w).toFloat()
                val x1 = ((end + 0.5) / w).toFloat()
                val points = if (end == x) listOf(x0, cy) else listOf(x0, cy, x1, cy)
                out += BrushStroke(points, radius, Removal.HARDNESS)
                x = end + 1
            }
            top += step
        }
        return out
    }

    /** Sensitivity 0..1 to how many times the local texture a speck must stand out by. */
    private fun contrastFactor(sensitivity: Float) = 5.0 - 3.0 * sensitivity.coerceIn(0f, 1f)

    /** Sensitivity 0..1 to the smallest darkening that counts, in 0..255 levels. */
    private fun minContrast(sensitivity: Float) = 6.0 - 4.0 * sensitivity.coerceIn(0f, 1f)

    /** The most a speck's surroundings may vary (standard deviation, 0..255 levels). */
    private const val SMOOTH = 3.0

    /** The most a speck may darken its surroundings, as a part of their brightness. */
    const val MAX_DEPTH = 0.35

    /** The most a speck's color may move from its surroundings', in chromaticity (r or g over r + g + b). */
    private const val MAX_COLOR_SHIFT = 0.05

    /** The largest speck, as a part of the long edge. */
    const val MAX_SPECK = 0.008

    /**
     * Specks of dust in a [w] x [h] picture of luminance [lum] (0..255), strongest first, at
     * most [limit]. A speck is a small round blot darker than its smooth surroundings by more
     * than the noise there; [sensitivity] (0..1) finds fainter ones. With the ARGB [rgb]
     * pixels the speck must also keep the color of what is around it, as dust does.
     *
     * Leaves and twigs against the sky are dark blots too, so a speck is also rejected when it
     * is too dark for dust ([MAX_DEPTH]), when other dark things are near it (the rest of the
     * branch), and when its color differs from the sky's.
     */
    fun dust(lum: FloatArray, w: Int, h: Int, sensitivity: Float, limit: Int = 60, rgb: IntArray? = null): List<Speck> {
        require(lum.size == w * h)
        require(rgb == null || rgb.size == w * h)
        if (w < 16 || h < 16 || limit <= 0) return emptyList()
        val long = max(w, h)
        val maxR = max(3.0, long * MAX_SPECK)
        val far = ceil(maxR * 2.5).toInt()
        val smooth = boxBlur(lum, w, h, 1)
        val around = boxBlur(lum, w, h, far)
        val deviation = FloatArray(w * h) { abs(lum[it] - around[it]) }
        val texture = boxBlur(deviation, w, h, far)
        val k = contrastFactor(sensitivity)
        val floor = minContrast(sensitivity)
        val dark = FloatArray(w * h) { around[it] - smooth[it] }
        val candidate = BooleanArray(w * h) { dark[it] > max(floor, k * texture[it]) }
        val maxArea = PI * maxR * maxR
        val found = mutableListOf<Speck>()
        for (pixels in components(candidate, w, h)) {
            if (pixels.size < 2 || pixels.size > maxArea) continue
            var l = w; var t = h; var r = -1; var b = -1
            var sum = 0.0; var sx = 0.0; var sy = 0.0; var peak = 0f; var tex = 0.0
            for (i in pixels) {
                val x = i % w; val y = i / w
                l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y)
                val d = dark[i]
                sum += d; sx += d * x; sy += d * y
                peak = max(peak, d)
                tex += texture[i]
            }
            // Dust is never cut by the edge of the frame, and it is round.
            if (l == 0 || t == 0 || r == w - 1 || b == h - 1) continue
            val bw = r - l + 1
            val bh = b - t + 1
            if (max(bw, bh) > 2 * maxR) continue
            if (max(bw, bh) > 2.5 * min(bw, bh)) continue
            if (pixels.size < 0.4 * bw * bh) continue
            // What is around must be smooth, and lighter than the speck on every side.
            val cx = sx / sum
            val cy = sy / sum
            val size = sqrt(pixels.size / PI)
            val ring = ring(smooth, w, h, cx, cy, size + 2, 2 * size + 4) ?: continue
            var darkest = Float.MAX_VALUE
            for (i in pixels) darkest = min(darkest, smooth[i])
            val depth = ring.mean - darkest
            if (depth < floor + k * ring.deviation || ring.lowest - darkest < floor * 0.5) continue
            // Dust only shows, and only gets found, on smooth areas such as the sky.
            if (ring.deviation > max(SMOOTH, depth * 0.1)) continue
            // Dust is a thin shadow on the sensor: it dims what is behind it, never blacks it out.
            if (depth > MAX_DEPTH * ring.mean) continue
            // Alone: a leaf has other leaves and its branch nearby, a speck has clear sky.
            if (!alone(pixels, dark, w, h, cx, cy, size, max(floor, depth * 0.4))) continue
            if (rgb != null && !sameColor(rgb, pixels, w, h, cx, cy, size + 2, 2 * size + 4)) continue
            val radius = size * 1.6 + 1.5
            val strength = (depth / max(ring.deviation, 0.5)).toFloat()
            found += Speck(
                ((sx / sum + 0.5) / w).toFloat(),
                ((sy / sum + 0.5) / h).toFloat(),
                (radius / long).toFloat(),
                strength,
            )
        }
        return found.sortedByDescending { it.strength }.take(limit)
    }

    /**
     * The "Visualize spots" view of a [w] x [h] picture of luminance [lum] (0..255): white
     * where the fine detail stands out from its surroundings by more than a threshold that
     * [level] (0..1) lowers, black elsewhere. Smooth areas go black, so dust shows as white rings.
     */
    fun spotView(lum: FloatArray, w: Int, h: Int, level: Float): ByteArray {
        require(lum.size == w * h)
        val radius = max(6, (max(w, h) * 0.01).roundToInt())
        val fine = boxBlur(lum, w, h, 1)
        val coarse = boxBlur(lum, w, h, radius)
        val threshold = 10f - 9f * level.coerceIn(0f, 1f)
        return ByteArray(w * h) { if (abs(fine[it] - coarse[it]) > threshold) -1 else 0 }
    }

    /** Luminance 0..255 of ARGB [pixels]. */
    fun luminance(pixels: IntArray): FloatArray = FloatArray(pixels.size) {
        val c = pixels[it]
        0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)
    }

    /** Average of [src] ([w] x [h]) over a square of side 2 [r] + 1, using only pixels inside the picture. */
    fun boxBlur(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        if (r <= 0) return src.copyOf()
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val o = y * w
            var sum = 0.0
            var count = 0
            for (x in 0..min(r, w - 1)) { sum += src[o + x]; count++ }
            for (x in 0 until w) {
                tmp[o + x] = (sum / count).toFloat()
                val add = x + r + 1
                val drop = x - r
                if (add < w) { sum += src[o + add]; count++ }
                if (drop >= 0) { sum -= src[o + drop]; count-- }
            }
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            var sum = 0.0
            var count = 0
            for (y in 0..min(r, h - 1)) { sum += tmp[y * w + x]; count++ }
            for (y in 0 until h) {
                out[y * w + x] = (sum / count).toFloat()
                val add = y + r + 1
                val drop = y - r
                if (add < h) { sum += tmp[add * w + x]; count++ }
                if (drop >= 0) { sum -= tmp[drop * w + x]; count-- }
            }
        }
        return out
    }

    /**
     * Whether a speck of [pixels] around ([cx], [cy]) of radius [size] is the only thing whose
     * darkening [dark] (against its surroundings) is above [above] within 5 times its radius (and at least 8 pixels): a few stray pixels are
     * allowed, for the noise.
     */
    private fun alone(pixels: IntArray, dark: FloatArray, w: Int, h: Int, cx: Double, cy: Double, size: Double, above: Double): Boolean {
        val reach = max(8.0, 5 * size)
        val own = pixels.toHashSet()
        val x0 = max(0, (cx - reach).toInt())
        val x1 = min(w - 1, ceil(cx + reach).toInt())
        val y0 = max(0, (cy - reach).toInt())
        val y1 = min(h - 1, ceil(cy + reach).toInt())
        var others = 0
        val allowed = max(2, pixels.size / 4)
        for (y in y0..y1) for (x in x0..x1) {
            val i = y * w + x
            if (dark[i] > above && i !in own) {
                others++
                if (others > allowed) return false
            }
        }
        return true
    }

    /**
     * Whether the speck of [pixels] has about the color of the ring between [inner] and
     * [outer] pixels from ([cx], [cy]) in the ARGB [rgb] picture: dust dims, it does not tint.
     */
    private fun sameColor(rgb: IntArray, pixels: IntArray, w: Int, h: Int, cx: Double, cy: Double, inner: Double, outer: Double): Boolean {
        val speck = chroma(rgb, pixels.asIterable())
        val ring = mutableListOf<Int>()
        val x0 = max(0, (cx - outer).toInt())
        val x1 = min(w - 1, ceil(cx + outer).toInt())
        val y0 = max(0, (cy - outer).toInt())
        val y1 = min(h - 1, ceil(cy + outer).toInt())
        for (y in y0..y1) for (x in x0..x1) {
            val d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy)
            if (d2 >= inner * inner && d2 <= outer * outer) ring += y * w + x
        }
        val around = chroma(rgb, ring)
        return abs(speck.first - around.first) <= MAX_COLOR_SHIFT && abs(speck.second - around.second) <= MAX_COLOR_SHIFT
    }

    /** Red and green over red + green + blue, of the summed [indices] of [rgb]. */
    private fun chroma(rgb: IntArray, indices: Iterable<Int>): Pair<Double, Double> {
        var r = 0.0; var g = 0.0; var b = 0.0
        for (i in indices) {
            val c = rgb[i]
            r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
        }
        val sum = max(r + g + b, 1.0)
        return r / sum to g / sum
    }

    private class Ring(val mean: Double, val deviation: Double, val lowest: Float)

    /**
     * Mean, standard deviation and lowest value of [v] ([w] x [h]) between [inner] and [outer]
     * pixels from ([cx], [cy]); null when the ring leaves the picture.
     */
    private fun ring(v: FloatArray, w: Int, h: Int, cx: Double, cy: Double, inner: Double, outer: Double): Ring? {
        val x0 = (cx - outer).toInt()
        val x1 = ceil(cx + outer).toInt()
        val y0 = (cy - outer).toInt()
        val y1 = ceil(cy + outer).toInt()
        if (x0 < 0 || y0 < 0 || x1 >= w || y1 >= h) return null
        var n = 0
        var sum = 0.0
        var sq = 0.0
        var lowest = Float.MAX_VALUE
        // The lowest is of the ring's sectors, so a dark side shows even if the rest is bright.
        val sectors = DoubleArray(8)
        val counts = IntArray(8)
        for (y in y0..y1) for (x in x0..x1) {
            val dx = x - cx
            val dy = y - cy
            val d2 = dx * dx + dy * dy
            if (d2 < inner * inner || d2 > outer * outer) continue
            val value = v[y * w + x]
            n++
            sum += value
            sq += value.toDouble() * value
            val sector = ((atan2(dy, dx) + PI) / (2 * PI) * 8).toInt().coerceIn(0, 7)
            sectors[sector] += value
            counts[sector]++
        }
        if (n == 0) return null
        for (i in 0 until 8) if (counts[i] > 0) lowest = min(lowest, (sectors[i] / counts[i]).toFloat())
        val mean = sum / n
        return Ring(mean, sqrt(max(0.0, sq / n - mean * mean)), lowest)
    }

    /** The sets of touching (side by side) pixels that are [on] in a [w] x [h] grid. */
    internal fun components(on: BooleanArray, w: Int, h: Int): List<IntArray> {
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = mutableListOf<IntArray>()
        for (start in 0 until w * h) {
            if (!on[start] || seen[start]) continue
            var top = 0
            val pixels = mutableListOf<Int>()
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val i = stack[--top]
                pixels += i
                val x = i % w
                val y = i / w
                if (x > 0 && on[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[top++] = i - 1 }
                if (x < w - 1 && on[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[top++] = i + 1 }
                if (y > 0 && on[i - w] && !seen[i - w]) { seen[i - w] = true; stack[top++] = i - w }
                if (y < h - 1 && on[i + w] && !seen[i + w]) { seen[i + w] = true; stack[top++] = i + w }
            }
            out += pixels.toIntArray()
        }
        return out
    }
}
