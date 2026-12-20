// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import io.github.steve_linux.photograin.math.Affine
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Where a layer sits in the frame: moved by ([x], [y]) fractions of the frame's width and
 * height, scaled by [scale] and turned by [rotation] degrees (clockwise) around the frame's
 * centre. Used for the cut-out subject and for the picture behind it.
 */
@Serializable
data class Placement(
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
) {
    val isIdentity: Boolean get() = this == Placement()

    /** Layer pixel -> frame pixel, for a frame of [width] x [height] pixels. */
    fun toFrame(width: Double, height: Double): Affine =
        Affine.translate(-width / 2, -height / 2)
            .then(Affine.scale(scale.toDouble(), scale.toDouble()))
            .then(Affine.rotate(rotation * PI / 180))
            .then(Affine.translate(width / 2 + x * width, height / 2 + y * height))

    /**
     * How much larger than the frame the part of the layer it shows can be: the layer region
     * behind a frame tile grows when the layer is shrunk or turned.
     */
    val coverage: Double
        get() {
            val r = rotation * PI / 180
            return (abs(cos(r)) + abs(sin(r))) / scale
        }

    /** Moved by ([dx], [dy]) of the frame, scaled by [zoom] and turned by [degrees] more. */
    fun moved(dx: Float, dy: Float, zoom: Float, degrees: Float): Placement {
        var turn = (rotation + degrees) % 360f
        if (turn > 180f) turn -= 360f
        if (turn < -180f) turn += 360f
        return Placement(
            x = (x + dx).coerceIn(-MAX_SHIFT, MAX_SHIFT),
            y = (y + dy).coerceIn(-MAX_SHIFT, MAX_SHIFT),
            scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE),
            rotation = turn,
        )
    }

    /**
     * The nearest placement that still covers the whole frame of [width] x [height] with a layer
     * of [layerWidth] x [layerHeight] (frame pixels, unmoved and centred): scaled up as far as
     * the turn needs, then moved back only as far as the edges need. For the picture behind a
     * cutout, which must leave no empty corner however it is dragged or turned.
     */
    fun coveringFrame(width: Double, height: Double, layerWidth: Double, layerHeight: Double): Placement {
        if (width <= 0 || height <= 0 || layerWidth <= 0 || layerHeight <= 0) return this
        val r = rotation * PI / 180
        val cs = cos(r)
        val sn = sin(r)
        val hw = width / 2
        val hh = height / 2
        // Half the frame's extent along the layer's axes, before scaling.
        val ex = hw * abs(cs) + hh * abs(sn)
        val ey = hw * abs(sn) + hh * abs(cs)
        val s = maxOf(scale.toDouble(), ex / (layerWidth / 2), ey / (layerHeight / 2))
        // The shift in layer units (undoing the turn and the scale), kept within what the edges allow.
        val tx = x * width
        val ty = y * height
        val roomX = maxOf(0.0, layerWidth / 2 - ex / s)
        val roomY = maxOf(0.0, layerHeight / 2 - ey / s)
        val ux = ((cs * tx + sn * ty) / s).coerceIn(-roomX, roomX)
        val uy = ((-sn * tx + cs * ty) / s).coerceIn(-roomY, roomY)
        val covered = Placement(
            x = ((cs * ux - sn * uy) * s / width).toFloat(),
            y = ((sn * ux + cs * uy) * s / height).toFloat(),
            scale = s.toFloat(),
            rotation = rotation,
        )
        // Leave a placement that already covers untouched, so rounding never nudges it.
        return if (abs(covered.x - x) < 1e-5f && abs(covered.y - y) < 1e-5f && abs(covered.scale - scale) < 1e-5f) this else covered
    }

    companion object {
        const val MIN_SCALE = 0.2f
        const val MAX_SCALE = 5f
        const val MAX_SHIFT = 1.5f
    }
}
