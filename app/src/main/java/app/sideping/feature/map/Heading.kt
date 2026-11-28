package app.sideping.feature.map

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The compass direction the phone's top points to (degrees from north), from the rotation
 * sensor, while this composable is on screen. Null if the phone has no such sensor. No
 * permission is needed and nothing leaves the phone.
 */
@Composable
fun rememberHeading(): State<Double?> {
    val context = LocalContext.current
    val heading = remember { mutableStateOf<Double?>(null) }
    DisposableEffect(context) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val matrix = FloatArray(9)
        val orientation = FloatArray(3)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                SensorManager.getOrientation(matrix, orientation)
                val raw = (Math.toDegrees(orientation[0].toDouble()) + displayRotation(context) + 360) % 360
                val previous = heading.value
                // Smooth jitter, taking the short way round 0°/360°.
                heading.value = if (previous == null) raw else {
                    val delta = ((raw - previous + 540) % 360) - 180
                    (previous + delta * 0.15 + 360) % 360
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sensor != null) sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensors?.unregisterListener(listener) }
    }
    return heading
}

@Suppress("DEPRECATION") // Display rotation via WindowManager works on all supported versions.
private fun displayRotation(context: Context): Int = when (context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation) {
    Surface.ROTATION_90 -> 90
    Surface.ROTATION_180 -> 180
    Surface.ROTATION_270 -> 270
    else -> 0
}
