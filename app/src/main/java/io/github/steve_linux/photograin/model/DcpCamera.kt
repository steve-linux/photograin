// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.util.Locale
import kotlin.math.abs

/**
 * The color matrices of a DNG camera profile (.dcp), from the public DNG specification
 * (chapter 6, "Mapping Camera Color Space to CIE XYZ Space"): how the camera's sensor sees
 * color under one or two calibration lights. A RAW photo's white balance picks the blend of the
 * two, so a profile measured under tungsten and daylight renders both kinds of shots right.
 *
 * Matrices are row-major 3 x 3. [colorMatrix1] maps XYZ to camera RGB under [illuminant1] (an
 * EXIF LightSource code); [forwardMatrix1] maps white-balanced camera RGB to XYZ D50, and is
 * preferred when present, as the specification asks.
 */
class DcpCamera(
    val cameraModel: String?,
    val colorMatrix1: DoubleArray,
    val colorMatrix2: DoubleArray? = null,
    val forwardMatrix1: DoubleArray? = null,
    val forwardMatrix2: DoubleArray? = null,
    val illuminant1: Int = 0,
    val illuminant2: Int = 0,
) {
    init {
        require(colorMatrix1.size == 9) { "Bad color matrix" }
        require(colorMatrix2 == null || colorMatrix2.size == 9) { "Bad color matrix" }
    }

    private val dual: Boolean get() = colorMatrix2 != null && illuminant2 != 0

    /**
     * How much of the first calibration to use (1 all of it, 0 all of the second) for light of
     * [kelvin]: linear in inverse temperature between the two lights, as the DNG SDK does.
     */
    fun weightFor(kelvin: Double): Double {
        if (!dual) return 1.0
        val t1 = temperatureOf(illuminant1)
        val t2 = temperatureOf(illuminant2)
        if (t1 == t2) return 1.0
        return ((1 / kelvin - 1 / t2) / (1 / t1 - 1 / t2)).coerceIn(0.0, 1.0)
    }

    /**
     * The light a camera [neutral] (raw camera RGB of something white) was taken under, as
     * correlated temperature: found by iterating, since the matrix depends on the light.
     */
    fun temperatureFor(neutral: DoubleArray): Double {
        var x = D50_X
        var y = D50_Y
        var kelvin = 5000.0
        repeat(30) {
            kelvin = ColorTemperature.fromXy(x, y).first.coerceIn(1500.0, 50000.0)
            val xyz = Mat3.apply(Mat3.inverse(colorMatrixFor(weightFor(kelvin))), neutral)
            val sum = xyz[0] + xyz[1] + xyz[2]
            if (sum <= 0) return kelvin
            val nx = xyz[0] / sum
            val ny = xyz[1] / sum
            if (abs(nx - x) + abs(ny - y) < 1e-7) return ColorTemperature.fromXy(nx, ny).first
            x = nx
            y = ny
        }
        return kelvin
    }

    fun colorMatrixFor(weight: Double): DoubleArray = mix(colorMatrix1, colorMatrix2, weight)

    /**
     * Linear sRGB (D65) from white-balanced camera RGB (raw values divided by [neutral], so
     * white is 1, 1, 1 and comes out as 1, 1, 1), for a photo whose white is [neutral].
     */
    fun srgbFromCamera(neutral: DoubleArray): DoubleArray {
        val weight = weightFor(temperatureFor(neutral))
        val forward = forwardMatrix1?.let { mix(it, forwardMatrix2.takeIf { dual }, weight) }
        val srgbFromXyz = Mat3.inverse(ColorProfile.SRGB.toXyz)
        val out = if (forward != null) {
            // Forward matrices land on D50 by definition.
            Mat3.multiply(srgbFromXyz, Mat3.multiply(bradford(D50_XYZ, D65_XYZ), forward))
        } else {
            val xyzFromCam = Mat3.inverse(colorMatrixFor(weight))
            val white = Mat3.apply(xyzFromCam, neutral)
            val scaled = Mat3.multiply(xyzFromCam, diagonal(neutral))
            val toD65 = bradford(white, DoubleArray(3) { D65_XYZ[it] * white[1] })
            Mat3.multiply(srgbFromXyz, Mat3.multiply(toD65, scaled)).map { it / white[1] }.toDoubleArray()
        }
        // White exactly to white: the forward matrix's own D50 and rounding leave a trace.
        val gray = Mat3.apply(out, doubleArrayOf(1.0, 1.0, 1.0))
        return DoubleArray(9) { out[it] / gray[it / 3] }
    }

    /** Whether the profile was made for the camera named [camera] ("Make Model"), or is for any. */
    fun matches(camera: String): Boolean {
        val model = cameraModel?.let(::normalized)?.takeIf { it.isNotEmpty() } ?: return true
        val name = normalized(camera)
        if (name.isEmpty()) return false
        if (model == name) return true
        // "Canon EOS R5" against make "Canon" and model "EOS R5", or the model alone.
        val words = name.split(' ')
        val modelOnly = words.drop(1).joinToString(" ")
        return modelOnly.isNotEmpty() && (model == modelOnly || model.endsWith(" $modelOnly") && model.startsWith(words[0]))
    }

    companion object {
        private const val D50_X = 0.3457
        private const val D50_Y = 0.3585
        private val D50_XYZ = doubleArrayOf(0.96422, 1.0, 0.82521)
        private val D65_XYZ = doubleArrayOf(0.95047, 1.0, 1.08883)

        /** Bradford cone response, for adapting colors from one white to another. */
        private val BRADFORD = doubleArrayOf(
            0.8951, 0.2664, -0.1614,
            -0.7502, 1.7135, 0.0367,
            0.0389, -0.0685, 1.0296,
        )

        /** Correlated temperature of each EXIF LightSource, as the DNG SDK takes them. */
        fun temperatureOf(illuminant: Int): Double = when (illuminant) {
            17, 3 -> 2856.0 // standard light A, tungsten
            24 -> 3200.0 // ISO studio tungsten
            15 -> 3450.0 // white fluorescent
            2, 14 -> 4150.0 // fluorescent, cool white fluorescent
            18 -> 4874.0 // standard light B
            13 -> 5000.0 // day white fluorescent
            23 -> 5003.0 // D50
            1, 4, 9 -> 5500.0 // daylight, flash, fine weather
            20 -> 5503.0 // D55
            12 -> 6430.0 // daylight fluorescent
            10 -> 6500.0 // cloudy
            21 -> 6504.0 // D65
            19 -> 6774.0 // standard light C
            11 -> 7500.0 // shade
            22 -> 7504.0 // D75
            else -> 5000.0
        }

        private fun mix(a: DoubleArray, b: DoubleArray?, weight: Double): DoubleArray =
            if (b == null) a.copyOf() else DoubleArray(9) { a[it] * weight + b[it] * (1 - weight) }

        private fun diagonal(d: DoubleArray) = doubleArrayOf(d[0], 0.0, 0.0, 0.0, d[1], 0.0, 0.0, 0.0, d[2])

        /** XYZ under white [from] to XYZ under white [to]. */
        internal fun bradford(from: DoubleArray, to: DoubleArray): DoubleArray {
            val a = Mat3.apply(BRADFORD, from)
            val b = Mat3.apply(BRADFORD, to)
            val scale = diagonal(DoubleArray(3) { b[it] / a[it] })
            return Mat3.multiply(Mat3.inverse(BRADFORD), Mat3.multiply(scale, BRADFORD))
        }

        private fun normalized(s: String) =
            s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()
    }
}
