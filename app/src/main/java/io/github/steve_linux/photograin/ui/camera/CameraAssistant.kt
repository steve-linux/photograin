// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.ShootingAction
import io.github.steve_linux.photograin.model.ShootingAdvisor
import io.github.steve_linux.photograin.model.ShootingHint
import io.github.steve_linux.photograin.model.ShootingHintKind
import kotlin.math.abs
import kotlin.math.sqrt

/** How the phone is held: its [roll] (see [ShootingAdvisor.roll]) and how fast it turns. */
data class PhoneMotion(val roll: Float? = null, val turning: Float = 0f)

/** The phone's roll and movement from its gravity and gyroscope sensors, while [enabled]. */
@Composable
internal fun rememberPhoneMotion(enabled: Boolean): State<PhoneMotion> {
    val context = LocalContext.current
    val motion = remember { mutableStateOf(PhoneMotion()) }
    DisposableEffect(enabled) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        if (!enabled || manager == null) {
            motion.value = PhoneMotion()
            return@DisposableEffect onDispose { }
        }
        val gravity = manager.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val gyro = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        var roll: Float? = null
        var turning = 0f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val v = event.values
                when (event.sensor.type) {
                    Sensor.TYPE_GYROSCOPE -> {
                        val speed = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                        // Smoothed over about half a second, so one jolt is not "moving".
                        turning += (speed - turning) * 0.1f
                    }
                    else -> {
                        val r = ShootingAdvisor.roll(v[0], v[1], v[2])
                        val last = roll
                        // A light low-pass that does not lag across the ±180° seam.
                        roll = if (r == null || last == null || abs(r - last) > 30f) r else last + (r - last) * 0.25f
                    }
                }
                motion.value = PhoneMotion(roll, turning)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        gravity?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        gyro?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { manager.unregisterListener(listener) }
    }
    return motion
}

/** A spirit level across the middle of the viewfinder: it lies along the true horizon and turns green when level. */
@Composable
internal fun LevelLine(roll: Float, modifier: Modifier = Modifier) {
    val level = abs(ShootingAdvisor.tilt(roll)) < 1f
    Canvas(modifier) {
        val color = if (level) Color(0xFF66DD77) else Color.White.copy(alpha = 0.8f)
        val half = 56.dp.toPx()
        // Positive roll is counterclockwise as the user sees the phone: the horizon then turns clockwise on screen.
        rotate(roll, pivot = center) {
            drawLine(color, Offset(center.x - half, center.y), Offset(center.x - 14.dp.toPx(), center.y), strokeWidth = 2.dp.toPx())
            drawLine(color, Offset(center.x + 14.dp.toPx(), center.y), Offset(center.x + half, center.y), strokeWidth = 2.dp.toPx())
        }
        drawCircle(color, radius = 3.dp.toPx(), center = center)
    }
}

/** One hint of the camera assistant, with its button if it has one. */
@Composable
internal fun ShootingHintCard(
    hint: ShootingHint,
    onAction: (ShootingAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.widthIn(max = 420.dp).background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = Color(0xFFFFD54F), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            hintText(hint),
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 8.dp),
        )
        hint.action?.let { action ->
            TextButton(onClick = { onAction(action) }) {
                Text(
                    stringResource(
                        when (action) {
                            ShootingAction.EV_DOWN -> R.string.hint_action_ev_down
                            ShootingAction.EV_UP -> R.string.hint_action_ev_up
                            ShootingAction.RAW -> R.string.hint_action_raw
                        },
                    ),
                    color = Color(0xFFFFD54F),
                )
            }
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Outlined.Close, stringResource(R.string.assistant_dismiss), tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun hintText(hint: ShootingHint): String = when (hint.kind) {
    ShootingHintKind.TILT -> stringResource(R.string.hint_tilt, String.format(java.util.Locale.getDefault(), "%.0f°", abs(hint.value)))
    ShootingHintKind.HIGHLIGHTS -> stringResource(R.string.hint_highlights)
    ShootingHintKind.SHADOWS -> stringResource(R.string.hint_shadows)
    ShootingHintKind.SHAKE -> stringResource(R.string.hint_shake, shutterLabel(hint.value))
    ShootingHintKind.HIGH_ISO -> stringResource(R.string.hint_high_iso, hint.value.toInt())
    ShootingHintKind.BACKLIT_FACE -> stringResource(R.string.hint_backlit_face)
    ShootingHintKind.FACE_AT_EDGE -> stringResource(R.string.hint_face_edge)
    ShootingHintKind.CENTERED_SUBJECT -> stringResource(R.string.hint_centered)
}

private fun shutterLabel(seconds: Float): String =
    if (seconds >= 0.5f) String.format(java.util.Locale.getDefault(), "%.1f s", seconds) else "1/${(1f / seconds).toInt()} s"
