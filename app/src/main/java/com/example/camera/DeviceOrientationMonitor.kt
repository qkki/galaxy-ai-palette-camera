package com.example.camera

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

data class DeviceOrientationState(
  val surfaceRotation: Int = Surface.ROTATION_0,
  val relativeUiRotationDegrees: Float = 0f,
) {
  val isPhysicalLandscape: Boolean
    get() = surfaceRotation == Surface.ROTATION_90 || surfaceRotation == Surface.ROTATION_270
}

/**
 * Tracks real-time physical device orientation via OrientationEventListener with 15-degree hysteresis.
 * Computes both:
 * - [surfaceRotation]: absolute gravity-aligned rotation for ImageCapture / ImageAnalysis / IMU sensors
 * - [relativeUiRotationDegrees]: residual rotation needed by Compose HUD badges when Activity is portrait-locked
 */
@Composable
fun rememberDeviceOrientationState(): DeviceOrientationState {
  val context = LocalContext.current
  val config = LocalConfiguration.current
  var physicalSurfaceRot by remember { mutableIntStateOf(Surface.ROTATION_0) }

  DisposableEffect(context) {
    val listener = object : OrientationEventListener(context.applicationContext) {
      override fun onOrientationChanged(orientation: Int) {
        if (orientation == ORIENTATION_UNKNOWN) return
        val next = snapWithHysteresis(orientation, physicalSurfaceRot)
        if (next != physicalSurfaceRot) physicalSurfaceRot = next
      }
    }
    if (listener.canDetectOrientation()) listener.enable()
    onDispose { listener.disable() }
  }

  val windowRot = remember(config.orientation, physicalSurfaceRot) {
    runCatching {
      (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
    }.getOrNull() ?: Surface.ROTATION_0
  }

  val sensorDeg = surfaceToClockwiseDeg(physicalSurfaceRot)
  val windowDeg = surfaceToClockwiseDeg(windowRot)
  val delta = (((sensorDeg - windowDeg) % 360) + 360) % 360
  val uiRelDeg = when (delta) {
    90 -> 90f
    180 -> 180f
    270 -> -90f
    else -> 0f
  }

  return DeviceOrientationState(surfaceRotation = physicalSurfaceRot, relativeUiRotationDegrees = uiRelDeg)
}

private fun surfaceToClockwiseDeg(rot: Int): Int = when (rot) {
  Surface.ROTATION_90 -> 90
  Surface.ROTATION_180 -> 180
  Surface.ROTATION_270 -> 270
  else -> 0
}

private fun snapWithHysteresis(angle: Int, current: Int): Int {
  val a = ((angle % 360) + 360) % 360
  return when (current) {
    Surface.ROTATION_0 -> when {
      a in 60..120 -> Surface.ROTATION_270
      a in 150..210 -> Surface.ROTATION_180
      a in 240..300 -> Surface.ROTATION_90
      else -> Surface.ROTATION_0
    }
    Surface.ROTATION_90 -> when {
      a >= 330 || a <= 30 -> Surface.ROTATION_0
      a in 150..210 -> Surface.ROTATION_180
      a in 60..120 -> Surface.ROTATION_270
      else -> Surface.ROTATION_90
    }
    Surface.ROTATION_180 -> when {
      a >= 330 || a <= 30 -> Surface.ROTATION_0
      a in 60..120 -> Surface.ROTATION_270
      a in 240..300 -> Surface.ROTATION_90
      else -> Surface.ROTATION_180
    }
    Surface.ROTATION_270 -> when {
      a >= 330 || a <= 30 -> Surface.ROTATION_0
      a in 150..210 -> Surface.ROTATION_180
      a in 240..300 -> Surface.ROTATION_90
      else -> Surface.ROTATION_270
    }
    else -> Surface.ROTATION_0
  }
}
