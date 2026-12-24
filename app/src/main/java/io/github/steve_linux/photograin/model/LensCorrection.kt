// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import io.github.steve_linux.photograin.math.Vec2
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** Lensfun coefficients evaluated at the photo's focal length and aperture. */
data class LensCorrection(
    val name: String,
    val calibrationScale: Double,
    val vignetteScale: Double,
    val distortion: List<Double>,
    val red: List<Double>,
    val blue: List<Double>,
    val vignette: List<Double>,
    /** How the lens projects the scene: fisheyes get straightened to a rectilinear picture. */
    val projection: LensProjection = LensProjection.RECTILINEAR,
    /** Focal length in the profile's units (half the calibration frame's shorter side); fisheyes only. */
    val focal: Double = 0.0,
) {
    fun mapping(width: Int, height: Int) = LensMapping(this, width, height)

    /**
     * The radius on the lens's own ideal image for corrected (rectilinear) radius [r], in the
     * profile's units: [r] itself for a rectilinear lens, the fisheye's projection otherwise.
     * Distortion is then measured on that radius, as Lensfun does.
     */
    internal fun projected(r: Double): Double {
        if (projection == LensProjection.RECTILINEAR || focal <= 0) return r
        val theta = atan(r / focal)
        return when (projection) {
            LensProjection.RECTILINEAR -> r
            LensProjection.EQUIDISTANT -> focal * theta
            LensProjection.EQUISOLID -> 2 * focal * sin(theta / 2)
            LensProjection.STEREOGRAPHIC -> 2 * focal * tan(theta / 2)
            LensProjection.ORTHOGRAPHIC -> focal * sin(theta)
            LensProjection.THOBY -> 1.47 * focal * sin(0.713 * theta)
        }
    }
}

/**
 * Lens projections Lensfun describes, numbered as the shaders read them (uLensFish.x).
 * Fisheyes are mapped to rectilinear, so straight lines come out straight.
 */
enum class LensProjection(val lensfunType: String) {
    RECTILINEAR("rectilinear"),
    EQUIDISTANT("fisheye"),
    EQUISOLID("equisolid"),
    STEREOGRAPHIC("stereographic"),
    ORTHOGRAPHIC("orthographic"),
    THOBY("fisheye_thoby");

    companion object {
        fun fromLensfun(type: String?): LensProjection? =
            if (type.isNullOrEmpty()) RECTILINEAR else entries.firstOrNull { it.lensfunType == type }
    }
}

/** No correction at all: the base for manual distortion and vignetting when the lens has no profile. */
private val MANUAL = LensCorrection(
    name = "",
    calibrationScale = 1.0,
    vignetteScale = 1.0,
    distortion = listOf(1.0, 0.0, 0.0, 0.0, 0.0),
    red = listOf(1.0, 0.0, 0.0),
    blue = listOf(1.0, 0.0, 0.0),
    vignette = listOf(0.0, 0.0, 0.0),
)

/** Distortion coefficient (on r², the radius 1 at the corners) at full manual slider. */
internal const val MANUAL_DISTORTION = 0.15

/** Vignetting coefficient (on r², in linear light) at full manual slider: a stop at the corners. */
internal const val MANUAL_VIGNETTING = 0.5

/**
 * The correction this edit asks for: [profile] when [EditState.correctLens] is on, with the
 * manual distortion and vignetting added on top; null when there is nothing to correct.
 */
fun EditState.lensCorrection(profile: LensCorrection?): LensCorrection? {
    val base = profile?.takeIf { correctLens }
    val distortion = lensDistortion.coerceIn(-1f, 1f).toDouble()
    val vignetting = lensVignetting.coerceIn(-1f, 1f).toDouble()
    if (distortion == 0.0 && vignetting == 0.0) return base
    val start = base ?: MANUAL
    val d = start.distortion.toMutableList().apply { while (size < 5) add(0.0) }
    // Corrected radius r reads the original at r * (1 + k r²): k < 0 pulls in a barrel lens's bulge.
    d[2] -= MANUAL_DISTORTION * distortion
    val v = start.vignette.toMutableList().apply { while (size < 3) add(0.0) }
    // The shader divides by 1 + k1 v² + ...: a smaller divisor brightens the corners.
    v[0] -= MANUAL_VIGNETTING * vignetting
    return start.copy(distortion = d, vignette = v)
}

/** Maps corrected UVs (before rotation/crop) to the original stored image. */
class LensMapping internal constructor(val profile: LensCorrection, width: Int, height: Int) {
    private val diagonal = hypot(width.toDouble(), height.toDouble())
    val axisX = 2 * width / diagonal * profile.calibrationScale
    val axisY = 2 * height / diagonal * profile.calibrationScale
    private val channels = listOf(listOf(1.0), profile.red, profile.blue)
    // Before scale: fitScale() reads it.
    private val fisheye = profile.projection != LensProjection.RECTILINEAR && profile.focal > 0
    val scale: Double = fitScale()

    /** Source radius over corrected radius: the distortion, and for a fisheye its projection too. */
    private fun factor(r: Double): Double {
        if (!fisheye) return radial(profile.distortion, r)
        val p = profile.projected(r)
        return (if (r > 1e-9) p / r else 1.0) * radial(profile.distortion, p)
    }

    fun toOriginal(point: Vec2): Vec2 {
        val x = (point.x - 0.5) * scale
        val y = (point.y - 0.5) * scale
        val factor = factor(hypot(x * axisX, y * axisY))
        return Vec2(0.5 + x * factor, 0.5 + y * factor)
    }

    fun fromOriginal(point: Vec2): Vec2 {
        val x = point.x - 0.5
        val y = point.y - 0.5
        val distorted = hypot(x * axisX, y * axisY)
        if (distorted == 0.0) return point
        var lo = 0.0
        // Straightening a fisheye spreads the picture far beyond the frame it came from.
        var hi = profile.calibrationScale * (if (fisheye) 16 else 1)
        repeat(if (fisheye) 40 else 24) {
            val r = (lo + hi) / 2
            if (r * factor(r) < distorted) lo = r else hi = r
        }
        val factor = (lo + hi) / (2 * distorted * scale)
        return Vec2(0.5 + x * factor, 0.5 + y * factor)
    }

    /** Conservative source UV bounds for all three channels over an output UV rectangle. */
    fun sourceBounds(left: Double, top: Double, right: Double, bottom: Double): Bounds {
        // Cells keep polynomial interval bounds tight, even for moustache distortion.
        val cells = 4
        var l = Double.POSITIVE_INFINITY
        var t = Double.POSITIVE_INFINITY
        var r = Double.NEGATIVE_INFINITY
        var b = Double.NEGATIVE_INFINITY
        for (y in 0 until cells) for (x in 0 until cells) {
            val cell = bounds(
                left + (right - left) * x / cells, top + (bottom - top) * y / cells,
                left + (right - left) * (x + 1) / cells, top + (bottom - top) * (y + 1) / cells, scale,
            )
            l = min(l, cell.left)
            t = min(t, cell.top)
            r = max(r, cell.right)
            b = max(b, cell.bottom)
        }
        return Bounds(l, t, r, b)
    }

    data class Bounds(val left: Double, val top: Double, val right: Double, val bottom: Double)

    private fun bounds(left: Double, top: Double, right: Double, bottom: Double, scale: Double): Bounds {
        val x0 = (left - 0.5) * scale
        val y0 = (top - 0.5) * scale
        val x1 = (right - 0.5) * scale
        val y1 = (bottom - 0.5) * scale
        val nearX = 0.0.coerceIn(x0, x1)
        val nearY = 0.0.coerceIn(y0, y1)
        val minR = hypot(nearX * axisX, nearY * axisY)
        val maxR = hypot(max(abs(x0), abs(x1)) * axisX, max(abs(y0), abs(y1)) * axisY)
        val d = factorBounds(minR, maxR)
        val minDistorted = minR * d.first.coerceAtLeast(0.0)
        val maxDistorted = maxR * d.second.coerceAtLeast(0.0)
        val ca = channels.map { polynomialBounds(it, minDistorted, maxDistorted) }
        val low = (d.first * ca.minOf { it.first }).coerceAtLeast(0.0)
        val high = (d.second * ca.maxOf { it.second }).coerceAtLeast(low)
        return Bounds(
            0.5 + minOf(x0 * low, x0 * high), 0.5 + minOf(y0 * low, y0 * high),
            0.5 + maxOf(x1 * low, x1 * high), 0.5 + maxOf(y1 * low, y1 * high),
        )
    }

    /** Bounds of [factor] over radii [near]..[far]. */
    private fun factorBounds(near: Double, far: Double): Pair<Double, Double> {
        if (!fisheye) return polynomialBounds(profile.distortion, near, far)
        // No closed form through the projection: sample densely, with a little slack.
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        val steps = 32
        for (i in 0..steps) {
            val f = factor(near + (far - near) * i / steps)
            lo = min(lo, f)
            hi = max(hi, f)
        }
        val slack = (hi - lo) * 0.02 + 1e-6
        return (lo - slack) to (hi + slack)
    }

    private fun fitScale(): Double {
        fun fits(scale: Double): Boolean {
            val cells = 12
            // The profile is radial about the center, so one quadrant covers all four.
            for (y in 0 until cells) for (x in 0 until cells) {
                val cell = bounds(
                    0.5 + x * 0.5 / cells, 0.5 + y * 0.5 / cells,
                    0.5 + (x + 1) * 0.5 / cells, 0.5 + (y + 1) * 0.5 / cells, scale,
                )
                if (cell.right > 1.0000001 || cell.bottom > 1.0000001) return false
            }
            return true
        }
        if (fits(1.0)) {
            if (!fisheye) return 1.0
            // Straightened at the center's scale, a fisheye fills the frame with only its middle:
            // widen until the corners reach the edge of what it saw.
            var lo = 1.0
            var hi = 2.0
            while (fits(hi) && hi < 64) {
                lo = hi
                hi *= 2
            }
            repeat(18) {
                val mid = (lo + hi) / 2
                if (fits(mid)) lo = mid else hi = mid
            }
            return lo
        }
        var lo = 0.0
        var hi = 1.0
        repeat(18) {
            val mid = (lo + hi) / 2
            if (fits(mid)) lo = mid else hi = mid
        }
        return lo
    }

    private companion object {
        fun radial(coeff: List<Double>, r: Double): Double = coeff.asReversed().fold(0.0) { acc, c -> acc * r + c }

        fun polynomialBounds(coeff: List<Double>, near: Double, far: Double): Pair<Double, Double> {
            var lo = 0.0
            var hi = 0.0
            var nearPower = 1.0
            var farPower = 1.0
            for (c in coeff) {
                lo += minOf(c * nearPower, c * farPower)
                hi += maxOf(c * nearPower, c * farPower)
                nearPower *= near
                farPower *= far
            }
            return lo to hi
        }
    }
}
