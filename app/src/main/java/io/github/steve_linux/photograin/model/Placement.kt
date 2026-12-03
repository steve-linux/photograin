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

    companion object {
        const val MIN_SCALE = 0.2f
        const val MAX_SCALE = 5f
        const val MAX_SHIFT = 1.5f
    }
}
