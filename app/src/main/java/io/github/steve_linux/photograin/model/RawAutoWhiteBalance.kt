// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/** Automatic white balance of a RAW file, worked out on the sensor data as LibRaw's own is. */
internal object RawAutoWhiteBalance {
    // Bitmap.getPixels returns sRGB values even when the preview uses a wider working space.
    private val linear = DoubleArray(256) { ColorProfile.SRGB.decode(it / 255.0) }

    /**
     * Gray world over the well exposed pixels of [samples]: their average is taken as neutral.
     * Strongly colored pixels are left out when enough others remain, so a red wall or a blue
     * sky does not pull the whole photo the other way.
     */
    fun estimate(samples: CropSamples, color: RawColor): RawWhiteBalance? {
        val toWorking = ColorProfile.SRGB.conversionTo(samples.profile)
        val muted = DoubleArray(3)
        val all = DoubleArray(3)
        var mutedCount = 0
        var allCount = 0
        samples.forEachPixel { r, g, b ->
            val min = minOf(r, g, b)
            val max = maxOf(r, g, b)
            if (min < 12 || max > 245) return@forEachPixel
            val rgb = Mat3.apply(toWorking, doubleArrayOf(linear[r], linear[g], linear[b]))
            for (c in 0..2) all[c] += rgb[c]
            allCount++
            if (max - min <= 0.5 * max) {
                for (c in 0..2) muted[c] += rgb[c]
                mutedCount++
            }
        }
        val sum = if (mutedCount >= 64) muted else if (allCount >= 16) all else return null
        val multipliers = color.neutralizing(sum) ?: return null
        return color.whiteBalanceFor(multipliers, WbPreset.AUTO)
    }
}
