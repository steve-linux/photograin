// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finding skin blemishes (spots, pimples, small dark marks) to heal by themselves, inside the
 * skin that the people model of the masks pack finds. A classic detector, without a model of its
 * own: a blemish is a small, roundish blot on the skin that is darker or redder than the skin
 * around it by more than the skin's own texture (pores). Free of Android APIs so it can be tested
 * on the JVM.
 */
object Blemishes {
    /** A skin mask value at or above this counts as skin. */
    const val SKIN = 128

    /** A facial feature mask value at or above this counts as the feature (eyes, brows, lips). */
    const val FEATURE = 64

    /** The largest blemish radius, as a part of the long edge. */
    const val MAX_BLEMISH = 0.01

    /** How far around eyes, brows and lips nothing is looked for, as a part of the long edge. */
    const val FEATURE_MARGIN = 0.012

    /** The most a blemish may darken the skin around it, as a part of its brightness: darker is a nostril or a pupil. */
    const val MAX_DEPTH = 0.5

    /** The least part of the ring around a blemish that must be skin, so the edges of the face are left alone. */
    const val RING_SKIN = 0.9

    /** The part of the contrast factor that applies against the spread of the ring around a blemish. */
    private const val RING_FACTOR = 0.6

    /** The longest the found area should be, against the shortest side: longer is a crease or a hair. */
    private const val MAX_ASPECT = 3.0

    /** The least part of its box a blemish must fill. */
    private const val MIN_FILL = 0.35

    /** Sensitivity 0..1 to how many times the skin's texture a blemish must stand out by. */
    private fun contrastFactor(sensitivity: Float) = 4.0 - 2.5 * sensitivity.coerceIn(0f, 1f)

    /** Sensitivity 0..1 to the smallest darkening that counts, in 0..255 levels. */
    private fun minDark(sensitivity: Float) = 9.0 - 5.0 * sensitivity.coerceIn(0f, 1f)

    /** Sensitivity 0..1 to the smallest reddening that counts, in levels of red over the mean of green and blue. */
    private fun minRed(sensitivity: Float) = 8.0 - 4.0 * sensitivity.coerceIn(0f, 1f)

    /**
     * The skin to look in, [w] x [h], 0..255: the most of the face and body skin masks (either may
     * be null), with the facial [features] (eyes, brows, lips; same size) and [grow] pixels around
     * them taken out, so lashes, the corners of the eyes and the edge of the lips are not taken
     * for blemishes.
     */
    fun skin(face: ByteArray?, body: ByteArray?, features: List<ByteArray>, w: Int, h: Int, grow: Int): ByteArray {
        val out = ByteArray(w * h)
        for (i in out.indices) {
            val f = face?.let { it[i].toInt() and 0xFF } ?: 0
            val b = body?.let { it[i].toInt() and 0xFF } ?: 0
            out[i] = max(f, b).toByte()
        }
        if (features.isEmpty()) return out
        val feature = FloatArray(w * h)
        for (mask in features) {
            require(mask.size == w * h)
            for (i in mask.indices) if ((mask[i].toInt() and 0xFF) >= FEATURE) feature[i] = 1f
        }
        val near = Distractions.boxBlur(feature, w, h, max(0, grow))
        for (i in out.indices) if (near[i] > 0f) out[i] = 0
        return out
    }

    /**
     * The blemishes of the ARGB [rgb] picture ([w] x [h]) on its [skin] (0..255, as from [skin]),
     * strongest first, at most [limit], as specks with source-normalized centers and radii in
     * long-edge units. [sensitivity] (0..1) finds fainter ones.
     */
    fun find(rgb: IntArray, skin: ByteArray, w: Int, h: Int, sensitivity: Float, limit: Int = 60): List<Distractions.Speck> {
        require(rgb.size == w * h && skin.size == w * h)
        if (w < 16 || h < 16 || limit <= 0) return emptyList()
        val long = max(w, h)
        val maxR = max(3.0, long * MAX_BLEMISH)
        val far = ceil(maxR * 2.5).toInt()
        // Only the box around the skin is worked on: a face is often a small part of the photo.
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) for (x in 0 until w) {
            if ((skin[y * w + x].toInt() and 0xFF) < SKIN) continue
            l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y)
        }
        if (r < 0) return emptyList()
        l = max(0, l - far); t = max(0, t - far); r = min(w - 1, r + far); b = min(h - 1, b + far)
        val cw = r - l + 1
        val ch = b - t + 1
        val n = cw * ch
        val lum = FloatArray(n)
        val red = FloatArray(n)
        val inside = FloatArray(n)
        for (y in 0 until ch) for (x in 0 until cw) {
            val j = (t + y) * w + l + x
            val c = rgb[j]
            val cr = (c shr 16) and 0xFF
            val cg = (c shr 8) and 0xFF
            val cb = c and 0xFF
            val i = y * cw + x
            lum[i] = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb
            red[i] = cr - (cg + cb) / 2f
            if ((skin[j].toInt() and 0xFF) >= SKIN) inside[i] = 1f
        }
        // What the skin around each pixel is like, from skin pixels only, so hair and eyes do not count.
        val weight = Distractions.boxBlur(inside, cw, ch, far)
        fun around(v: FloatArray): FloatArray {
            val sum = Distractions.boxBlur(FloatArray(n) { v[it] * inside[it] }, cw, ch, far)
            for (i in 0 until n) sum[i] = if (weight[i] > 1e-4f) sum[i] / weight[i] else v[i]
            return sum
        }
        val smoothL = Distractions.boxBlur(lum, cw, ch, 1)
        val smoothR = Distractions.boxBlur(red, cw, ch, 1)
        val aroundL = around(lum)
        val aroundR = around(red)
        val textureL = around(FloatArray(n) { abs(lum[it] - aroundL[it]) })
        val textureR = around(FloatArray(n) { abs(red[it] - aroundR[it]) })
        val k = contrastFactor(sensitivity)
        val floorL = minDark(sensitivity)
        val floorR = minRed(sensitivity)
        val candidate = BooleanArray(n) {
            inside[it] > 0f && (
                aroundL[it] - smoothL[it] > max(floorL, k * textureL[it]) ||
                    smoothR[it] - aroundR[it] > max(floorR, k * textureR[it])
                )
        }
        val maxArea = PI * maxR * maxR
        val minArea = max(3.0, PI * (long * 0.0008) * (long * 0.0008))
        val found = mutableListOf<Distractions.Speck>()
        for (pixels in Distractions.components(candidate, cw, ch)) {
            if (pixels.size < minArea || pixels.size > maxArea) continue
            var bl = cw; var bt = ch; var br = -1; var bb = -1
            var sx = 0.0; var sy = 0.0
            var darkest = Float.MAX_VALUE
            var reddest = -Float.MAX_VALUE
            for (i in pixels) {
                val x = i % cw; val y = i / cw
                bl = min(bl, x); bt = min(bt, y); br = max(br, x); bb = max(bb, y)
                sx += x; sy += y
                darkest = min(darkest, smoothL[i])
                reddest = max(reddest, smoothR[i])
            }
            if (bl == 0 || bt == 0 || br == cw - 1 || bb == ch - 1) continue
            val bw = br - bl + 1
            val bh = bb - bt + 1
            if (max(bw, bh) > 2 * maxR) continue
            if (max(bw, bh) > MAX_ASPECT * min(bw, bh)) continue
            if (pixels.size < MIN_FILL * bw * bh) continue
            val cx = sx / pixels.size
            val cy = sy / pixels.size
            val size = sqrt(pixels.size / PI)
            val ring = ring(smoothL, smoothR, inside, cw, ch, cx, cy, size + 2, 2 * size + 4) ?: continue
            // At the edge of the skin (the hairline, the eyes, the lips) the ring is not all skin.
            if (ring.skin < RING_SKIN) continue
            val depth = ring.meanL - darkest
            val redder = reddest - ring.meanR
            // The ring is a few dozen pixels, so its spread is mostly the pores: a smaller multiple is enough.
            val dark = depth >= floorL + RING_FACTOR * k * ring.deviationL
            val reddish = redder >= floorR + RING_FACTOR * k * ring.deviationR
            if (!dark && !reddish) continue
            // Too dark for a blemish: a nostril, a pupil, the gap between the lips.
            if (depth > MAX_DEPTH * ring.meanL) continue
            val strength = max(
                if (dark) depth / max(ring.deviationL, 0.5) else 0.0,
                if (reddish) redder / max(ring.deviationR, 0.5) else 0.0,
            ).toFloat()
            val radius = size * 1.6 + 1.5
            found += Distractions.Speck(
                ((l + cx + 0.5) / w).toFloat(),
                ((t + cy + 0.5) / h).toFloat(),
                (radius / long).toFloat(),
                strength,
            )
        }
        return found.sortedByDescending { it.strength }.take(limit)
    }

    /**
     * Whether a source circle at pixel ([x], [y]) of radius [r] lies on the [skin] (0..255) of a
     * [w] x [h] picture: its center and four points around its edge, so a blemish is healed with
     * skin rather than with hair or the background.
     */
    fun onSkin(skin: ByteArray, w: Int, h: Int, x: Double, y: Double, r: Double): Boolean {
        val points = arrayOf(0.0 to 0.0, r to 0.0, -r to 0.0, 0.0 to r, 0.0 to -r)
        return points.all { (dx, dy) ->
            val px = (x + dx).roundToInt()
            val py = (y + dy).roundToInt()
            px in 0 until w && py in 0 until h && (skin[py * w + px].toInt() and 0xFF) >= SKIN
        }
    }

    private class Ring(
        val meanL: Double,
        val deviationL: Double,
        val meanR: Double,
        val deviationR: Double,
        val skin: Double,
    )

    /**
     * The skin of the ring between [inner] and [outer] pixels from ([cx], [cy]): mean and
     * standard deviation of luminance [lum] and redness [red] over its skin pixels, and the part
     * of it that is skin. Null when the ring leaves the picture or has no skin.
     */
    private fun ring(
        lum: FloatArray,
        red: FloatArray,
        inside: FloatArray,
        w: Int,
        h: Int,
        cx: Double,
        cy: Double,
        inner: Double,
        outer: Double,
    ): Ring? {
        val x0 = (cx - outer).toInt()
        val x1 = ceil(cx + outer).toInt()
        val y0 = (cy - outer).toInt()
        val y1 = ceil(cy + outer).toInt()
        if (x0 < 0 || y0 < 0 || x1 >= w || y1 >= h) return null
        var all = 0
        var n = 0
        var sl = 0.0; var ql = 0.0; var sr = 0.0; var qr = 0.0
        for (y in y0..y1) for (x in x0..x1) {
            val dx = x - cx
            val dy = y - cy
            val d2 = dx * dx + dy * dy
            if (d2 < inner * inner || d2 > outer * outer) continue
            all++
            val i = y * w + x
            if (inside[i] <= 0f) continue
            n++
            sl += lum[i]; ql += lum[i].toDouble() * lum[i]
            sr += red[i]; qr += red[i].toDouble() * red[i]
        }
        if (n == 0) return null
        val ml = sl / n
        val mr = sr / n
        return Ring(
            ml, sqrt(max(0.0, ql / n - ml * ml)),
            mr, sqrt(max(0.0, qr / n - mr * mr)),
            n.toDouble() / all,
        )
    }
}
