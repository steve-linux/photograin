// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** White balance presets of a RAW file, as cameras and Lightroom name them. */
enum class WbPreset { AS_SHOT, AUTO, DAYLIGHT, CLOUDY, SHADE, TUNGSTEN, FLUORESCENT, FLASH, CUSTOM }

/**
 * White balance of a RAW file, applied to the sensor data before the camera's color matrix,
 * as a RAW developer does. [kelvin] and [tint] (Lightroom's scale, positive is magenta) hold
 * the result of [WbPreset.AUTO] and [WbPreset.CUSTOM]; the other presets come from the file.
 * Ignored for photos that are not RAW.
 */
@Serializable
data class RawWhiteBalance(
    val preset: WbPreset = WbPreset.AS_SHOT,
    val kelvin: Float = 0f,
    val tint: Float = 0f,
) {
    val isAsShot get() = preset == WbPreset.AS_SHOT

    companion object {
        const val MIN_KELVIN = 2000f
        const val MAX_KELVIN = 50000f
        const val MAX_TINT = 150f
    }
}

/**
 * The camera data white balance needs, read by LibRaw with the metadata. Multipliers are
 * R, G, B with green at 1. LibRaw developed the photo with [asShot] into [developedIn].
 *
 * @param rgbCam linear sRGB from white-balanced camera RGB (row-major 3x3).
 * @param presets the camera's own multipliers per preset, where the file records them.
 * @param camera "Make Model" as LibRaw names the camera, to match DNG camera profiles against.
 */
class RawColor(
    val asShot: DoubleArray,
    val daylight: DoubleArray,
    val rgbCam: DoubleArray,
    val presets: Map<WbPreset, DoubleArray>,
    val developedIn: ColorProfile = ColorProfile.DISPLAY_P3,
    val camera: String = "",
) {
    fun withCamera(name: String) = RawColor(asShot, daylight, rgbCam, presets, developedIn, name)

    /** Linear [developedIn] from white-balanced camera RGB. */
    private val outFromCam = Mat3.multiply(ColorProfile.SRGB.conversionTo(developedIn), rgbCam)
    private val camFromOut = Mat3.inverse(outFromCam)

    /**
     * Camera RGB from CIE XYZ, rebuilt as LibRaw built [rgbCam]: from the camera's matrix, with
     * rows scaled so D65 white gives 1 / [daylight].
     */
    private val camFromXyz = Mat3.multiply(
        Mat3.multiply(diagonal(DoubleArray(3) { 1 / daylight[it] }), Mat3.inverse(rgbCam)),
        Mat3.inverse(ColorProfile.SRGB.toXyz),
    )
    private val xyzFromCam = Mat3.inverse(camFromXyz)

    /** Multipliers that make light of [kelvin] and [tint] neutral. */
    fun multipliersFor(kelvin: Double, tint: Double): DoubleArray {
        val (x, y) = ColorTemperature.toXy(kelvin, tint)
        val neutral = Mat3.apply(camFromXyz, doubleArrayOf(x / y, 1.0, (1 - x - y) / y))
        return normalize(DoubleArray(3) { 1 / neutral[it].coerceAtLeast(1e-6) })
    }

    /** Temperature and tint of the light that [multipliers] make neutral. */
    fun temperatureOf(multipliers: DoubleArray): Pair<Double, Double> {
        val xyz = Mat3.apply(xyzFromCam, DoubleArray(3) { 1 / multipliers[it] })
        val sum = xyz[0] + xyz[1] + xyz[2]
        val (kelvin, tint) = ColorTemperature.fromXy(xyz[0] / sum, xyz[1] / sum)
        return kelvin.coerceIn(RawWhiteBalance.MIN_KELVIN.toDouble(), RawWhiteBalance.MAX_KELVIN.toDouble()) to
            tint.coerceIn(-RawWhiteBalance.MAX_TINT.toDouble(), RawWhiteBalance.MAX_TINT.toDouble())
    }

    /** Multipliers for [wb]: the camera's own preset where it has one, else Lightroom's light for it. */
    fun multipliers(wb: RawWhiteBalance): DoubleArray = when (wb.preset) {
        WbPreset.AS_SHOT -> asShot
        WbPreset.AUTO, WbPreset.CUSTOM ->
            if (wb.kelvin > 0f) multipliersFor(wb.kelvin.toDouble(), wb.tint.toDouble()) else asShot
        else -> presets[wb.preset] ?: STANDARD_LIGHTS.getValue(wb.preset).let { (k, t) -> multipliersFor(k, t) }
    }

    /** Temperature and tint to show for [wb], rounded as the sliders show them. */
    fun displayed(wb: RawWhiteBalance): Pair<Float, Float> {
        if ((wb.preset == WbPreset.AUTO || wb.preset == WbPreset.CUSTOM) && wb.kelvin > 0f) return wb.kelvin to wb.tint
        val (k, t) = temperatureOf(multipliers(wb))
        return (k / 50).roundToInt() * 50f to t.roundToInt().toFloat()
    }

    /**
     * Linear [developedIn] to linear [developedIn] matrix that turns the photo developed with
     * [asShot] into one developed with [wb]'s multipliers; null when that changes nothing.
     */
    fun correction(wb: RawWhiteBalance): DoubleArray? = correction(wb, null)

    /**
     * As above, also replacing LibRaw's standard color matrix with [profile]'s, blended for the
     * light [wb] makes neutral when the profile has two calibrations. A profile made for another
     * camera is left out (its matrices would mean nothing for this sensor).
     */
    fun correction(wb: RawWhiteBalance, profile: DcpCamera?): DoubleArray? {
        val target = multipliers(wb)
        val ratio = DoubleArray(3) { target[it] / asShot[it] }
        val dcp = profile?.takeIf { it.matches(camera) }
        if (dcp == null) {
            if (wb.isAsShot || ratio.all { abs(it - 1) < 1e-4 }) return null
            return Mat3.multiply(Mat3.multiply(outFromCam, diagonal(ratio)), camFromOut)
        }
        val profiled = runCatching {
            Mat3.multiply(ColorProfile.SRGB.conversionTo(developedIn), dcp.srgbFromCamera(DoubleArray(3) { 1 / target[it] }))
        }.getOrNull()?.takeIf { m -> m.all { it.isFinite() } } ?: return correction(wb, null)
        return Mat3.multiply(Mat3.multiply(profiled, diagonal(ratio)), camFromOut)
    }

    /**
     * Multipliers that make neutral a color that reads [rgb] (linear [developedIn]) in the
     * photo as developed, or null for a color too dark or clipped to judge.
     */
    fun neutralizing(rgb: DoubleArray): DoubleArray? {
        val cam = Mat3.apply(camFromOut, rgb)
        if (cam.any { it <= 1e-5 }) return null
        // The raw sensor values are the developed ones divided by the as-shot multipliers.
        return normalize(DoubleArray(3) { asShot[it] * cam[1] / cam[it] })
    }

    /** [wb] with temperature and tint making [multipliers] neutral, under [preset]. */
    fun whiteBalanceFor(multipliers: DoubleArray, preset: WbPreset): RawWhiteBalance {
        val (k, t) = temperatureOf(multipliers)
        return RawWhiteBalance(preset, ((k / 50).roundToInt() * 50).toFloat(), t.roundToInt().toFloat())
    }

    companion object {
        /** Floats RawImage.nativeProbe fills: colors, as shot, daylight, rgb_cam, six presets. */
        const val PACKED_SIZE = 34

        private val PACKED_PRESETS = listOf(
            WbPreset.DAYLIGHT, WbPreset.CLOUDY, WbPreset.SHADE, WbPreset.TUNGSTEN, WbPreset.FLUORESCENT, WbPreset.FLASH,
        )

        /** Lightroom's lights for each preset, for cameras that do not record their own. */
        val STANDARD_LIGHTS = mapOf(
            WbPreset.DAYLIGHT to (5500.0 to 10.0),
            WbPreset.CLOUDY to (6500.0 to 10.0),
            WbPreset.SHADE to (7500.0 to 10.0),
            WbPreset.TUNGSTEN to (2850.0 to 0.0),
            WbPreset.FLUORESCENT to (3800.0 to 21.0),
            WbPreset.FLASH to (5500.0 to 0.0),
        )

        /** Reads what nativeProbe wrote; null for sensors that are not RGB or lack a color matrix. */
        fun unpack(v: FloatArray): RawColor? {
            if (v.size < PACKED_SIZE || v[0].toInt() != 3) return null
            fun triple(at: Int) = DoubleArray(3) { v[at + it].toDouble() }
            val asShot = triple(1)
            val daylight = triple(4)
            val rgbCam = DoubleArray(9) { v[7 + it].toDouble() }
            if (!valid(asShot) || !valid(daylight)) return null
            val presets = HashMap<WbPreset, DoubleArray>()
            PACKED_PRESETS.forEachIndexed { i, preset ->
                triple(16 + 3 * i).takeIf(::valid)?.let { presets[preset] = it }
            }
            return runCatching { RawColor(asShot, daylight, rgbCam, presets) }.getOrNull()
                // A camera without a color matrix leaves rgb_cam as the identity: no temperatures then.
                ?.takeIf { !rgbCam.contentEquals(Mat3.IDENTITY) }
        }

        private fun valid(m: DoubleArray) = m.all { it.isFinite() && it > 0.05 && it < 20 }

        private fun normalize(m: DoubleArray) = DoubleArray(3) { m[it] / m[1] }

        private fun diagonal(d: DoubleArray) = doubleArrayOf(d[0], 0.0, 0.0, 0.0, d[1], 0.0, 0.0, 0.0, d[2])
    }
}

/**
 * Correlated color temperature and tint to and from CIE xy, by Robertson's method on the
 * isotemperature lines of Wyszecki and Stiles. Tint is the distance from the Planckian locus
 * in 1960 uv, scaled by -3000 as in the DNG specification: positive tint is magenta.
 */
object ColorTemperature {
    private const val TINT_SCALE = -3000.0

    // Reciprocal megakelvin, u, v and slope of each isotemperature line.
    private val TABLE = arrayOf(
        doubleArrayOf(0.0, 0.18006, 0.26352, -0.24341),
        doubleArrayOf(10.0, 0.18066, 0.26589, -0.25479),
        doubleArrayOf(20.0, 0.18133, 0.26846, -0.26876),
        doubleArrayOf(30.0, 0.18208, 0.27119, -0.28539),
        doubleArrayOf(40.0, 0.18293, 0.27407, -0.30470),
        doubleArrayOf(50.0, 0.18388, 0.27709, -0.32675),
        doubleArrayOf(60.0, 0.18494, 0.28021, -0.35156),
        doubleArrayOf(70.0, 0.18611, 0.28342, -0.37915),
        doubleArrayOf(80.0, 0.18740, 0.28668, -0.40955),
        doubleArrayOf(90.0, 0.18880, 0.28997, -0.44278),
        doubleArrayOf(100.0, 0.19032, 0.29326, -0.47888),
        doubleArrayOf(125.0, 0.19462, 0.30141, -0.58204),
        doubleArrayOf(150.0, 0.19962, 0.30921, -0.70471),
        doubleArrayOf(175.0, 0.20525, 0.31647, -0.84901),
        doubleArrayOf(200.0, 0.21142, 0.32312, -1.0182),
        doubleArrayOf(225.0, 0.21807, 0.32909, -1.2168),
        doubleArrayOf(250.0, 0.22511, 0.33439, -1.4512),
        doubleArrayOf(275.0, 0.23247, 0.33904, -1.7298),
        doubleArrayOf(300.0, 0.24010, 0.34308, -2.0637),
        doubleArrayOf(325.0, 0.24792, 0.34655, -2.4681),
        doubleArrayOf(350.0, 0.25591, 0.34951, -2.9641),
        doubleArrayOf(375.0, 0.26400, 0.35200, -3.5814),
        doubleArrayOf(400.0, 0.27218, 0.35407, -4.3633),
        doubleArrayOf(425.0, 0.28039, 0.35577, -5.3762),
        doubleArrayOf(450.0, 0.28863, 0.35714, -6.7262),
        doubleArrayOf(475.0, 0.29685, 0.35823, -8.5955),
        doubleArrayOf(500.0, 0.30505, 0.35907, -11.324),
        doubleArrayOf(525.0, 0.31320, 0.35968, -15.628),
        doubleArrayOf(550.0, 0.32129, 0.36011, -23.325),
        doubleArrayOf(575.0, 0.32931, 0.36038, -40.770),
        doubleArrayOf(600.0, 0.33724, 0.36051, -116.45),
    )

    /** CIE xy of light at [kelvin] with [tint]. */
    fun toXy(kelvin: Double, tint: Double): Pair<Double, Double> {
        val r = 1e6 / kelvin.coerceIn(1000.0, 1e6)
        var u = 0.0
        var v = 0.0
        for (i in 0 until TABLE.size - 1) {
            if (r < TABLE[i + 1][0] || i == TABLE.size - 2) {
                val f = ((TABLE[i + 1][0] - r) / (TABLE[i + 1][0] - TABLE[i][0])).coerceIn(0.0, 1.0)
                u = TABLE[i][1] * f + TABLE[i + 1][1] * (1 - f)
                v = TABLE[i][2] * f + TABLE[i + 1][2] * (1 - f)
                val (du1, dv1) = unit(TABLE[i][3])
                val (du2, dv2) = unit(TABLE[i + 1][3])
                var du = du1 * f + du2 * (1 - f)
                var dv = dv1 * f + dv2 * (1 - f)
                val len = sqrt(du * du + dv * dv)
                du /= len
                dv /= len
                u += du * tint / TINT_SCALE
                v += dv * tint / TINT_SCALE
                break
            }
        }
        val d = u - 4 * v + 2
        return 1.5 * u / d to v / d
    }

    /** Temperature in kelvin and tint of CIE xy ([x], [y]). */
    fun fromXy(x: Double, y: Double): Pair<Double, Double> {
        val d = 1.5 - x + 6 * y
        val u = 2 * x / d
        val v = 3 * y / d
        var lastDt = 0.0
        var lastDu = 0.0
        var lastDv = 0.0
        for (i in 1 until TABLE.size) {
            var (du, dv) = unit(TABLE[i][3])
            var uu = u - TABLE[i][1]
            var vv = v - TABLE[i][2]
            var dt = -uu * dv + vv * du
            if (dt <= 0 || i == TABLE.size - 1) {
                if (dt > 0) dt = 0.0
                dt = -dt
                val f = if (i == 1) 0.0 else dt / (lastDt + dt)
                val kelvin = 1e6 / (TABLE[i - 1][0] * f + TABLE[i][0] * (1 - f))
                uu = u - (TABLE[i - 1][1] * f + TABLE[i][1] * (1 - f))
                vv = v - (TABLE[i - 1][2] * f + TABLE[i][2] * (1 - f))
                du = du * (1 - f) + lastDu * f
                dv = dv * (1 - f) + lastDv * f
                val len = sqrt(du * du + dv * dv)
                du /= len
                dv /= len
                return kelvin to (uu * du + vv * dv) * TINT_SCALE
            }
            lastDt = dt
            lastDu = du
            lastDv = dv
        }
        return 6500.0 to 0.0
    }

    /** Unit vector (du, dv) along an isotemperature line of [slope]. */
    private fun unit(slope: Double): Pair<Double, Double> {
        val len = sqrt(1 + slope * slope)
        return 1 / len to slope / len
    }
}
