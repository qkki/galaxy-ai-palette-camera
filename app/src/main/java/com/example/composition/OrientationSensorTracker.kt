package com.example.composition

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Pure IMU Gyroscope + Game Rotation Vector Pose & Shake tracker:
 * - Prefers TYPE_GAME_ROTATION_VECTOR (magnetometer-free!) to avoid indoor metal magnetic jumps
 * - Integrates calibrated TYPE_GYROSCOPE rates cleanly in the active screen frame for smooth
 *   gimbal-lock-free angular deltas (replaces singular getOrientation()[0] compass azimuth!)
 */
class OrientationSensorTracker(
  context: Context,
  private val targetRotationProvider: () -> Int = { Surface.ROTATION_0 },
  private val onTiltChanged: (SensorTiltState) -> Unit,
) : SensorEventListener {

  private val appContext = context.applicationContext
  private val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
  private var registered = false
  private val rawR = FloatArray(9)
  private val outR = FloatArray(9)
  private var hasGyro = false

  private var gx = 0f; private var gy = 1f; private var gz = 0f; private var shake = 0f
  private var pGx = 0f; private var pGy = 1f; private var pGz = 0f
  private var cumYawDeg = 0f
  private var cumPitchDeg = 0f
  private var lastGyroNs = 0L
  private var lastLinAccelNs = 0L
  private var lastMotionActiveMs = 0L
  private var verticalVelMps = 0f
  private var verticalOffsetCm = 0f
  private var lastLeveled = false; private var lastSteady = true; private var lastMode = LevelMode.HORIZONTAL

  fun start() {
    if (registered || sm == null) return
    // Game rotation vector avoids indoor magnetometer swings (appliances, metal doors)
    val rot = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
      ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val linAccel = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    hasGyro = gyro != null
    (rot ?: accel)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    linAccel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    registered = true
  }

  fun stop() {
    if (!registered) return
    sm?.unregisterListener(this); registered = false; shake = 0f
    cumYawDeg = 0f; cumPitchDeg = 0f; lastGyroNs = 0L
    lastLinAccelNs = 0L; verticalVelMps = 0f; verticalOffsetCm = 0f
    lastLeveled = false; lastSteady = true; lastMode = LevelMode.HORIZONTAL
  }

  fun resetHeightOrigin() {
    verticalVelMps = 0f
    verticalOffsetCm = 0f
  }

  override fun onSensorChanged(event: SensorEvent) {
    when (event.sensor.type) {
      Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR -> {
        SensorManager.getRotationMatrixFromVector(rawR, event.values)
        remap(rawR, outR)
        smoothGravity(outR[6], outR[7], outR[8])
        emit()
      }
      Sensor.TYPE_ACCELEROMETER -> {
        val norm = sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1] + event.values[2] * event.values[2]).coerceAtLeast(0.001f)
        val rawX = event.values[0] / norm; val rawY = event.values[1] / norm; val rawZ = event.values[2] / norm
        val (nx, ny) = when (targetRotationProvider()) {
          Surface.ROTATION_90 -> -rawY to rawX
          Surface.ROTATION_180 -> -rawX to -rawY
          Surface.ROTATION_270 -> rawY to -rawX
          else -> rawX to rawY
        }
        if (!hasGyro) {
          val d = abs(nx - pGx) + abs(ny - pGy) + abs(rawZ - pGz)
          shake = shake * 0.72f + (d * 8f) * 0.28f; pGx = nx; pGy = ny; pGz = rawZ
        }
        smoothGravity(nx, ny, rawZ); emit()
      }
      Sensor.TYPE_LINEAR_ACCELERATION -> {
        val ax = event.values[0]; val ay = event.values[1]; val az = event.values[2]
        val (rx, ry) = when (targetRotationProvider()) {
          Surface.ROTATION_90 -> -ay to ax
          Surface.ROTATION_180 -> -ax to -ay
          Surface.ROTATION_270 -> ay to -ax
          else -> ax to ay
        }
        // Project linear acceleration onto Earth UP vector (gx, gy, gz in screen frame)
        val upAccel = rx * gx + ry * gy + az * gz
        if (lastLinAccelNs != 0L) {
          val dt = ((event.timestamp - lastLinAccelNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
          val nowMs = event.timestamp / 1_000_000L
          if (abs(upAccel) >= 0.18f) {
            lastMotionActiveMs = nowMs
            verticalVelMps = (verticalVelMps + upAccel * dt).coerceIn(-1.4f, 1.4f)
          } else {
            // Zero-Velocity Update (ZUPT) stops drift immediately once hand pauses vertically
            val idleMs = nowMs - lastMotionActiveMs
            verticalVelMps *= if (idleMs > 160L) 0.52f else 0.86f
            if (abs(verticalVelMps) < 0.015f) verticalVelMps = 0f
          }
          verticalOffsetCm = (verticalOffsetCm + verticalVelMps * dt * 100f).coerceIn(-85f, 85f)
          // Gentle long-horizon center leak (~18s time constant)
          verticalOffsetCm *= (1f - dt * 0.055f)
        }
        lastLinAccelNs = event.timestamp
        emit()
      }
      Sensor.TYPE_GYROSCOPE -> {
        val wx = event.values[0]; val wy = event.values[1]; val wz = event.values[2]
        if (lastGyroNs != 0L) {
          val dt = ((event.timestamp - lastGyroNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
          // Remap angular velocity into held upright screen coordinates (X = screen right, Y = screen up)
          val (pitchRateRad, yawRateRad) = when (targetRotationProvider()) {
            Surface.ROTATION_90 -> wy to -wx
            Surface.ROTATION_180 -> -wx to -wy
            Surface.ROTATION_270 -> -wy to wx
            else -> wx to wy
          }
          // Right-hand rule: panning camera right is negative yawRateRad around screen +Y; tilting up is positive pitchRateRad around +X
          val dYawDeg = Math.toDegrees((-yawRateRad * dt).toDouble()).toFloat()
          val dPitchDeg = Math.toDegrees((pitchRateRad * dt).toDouble()).toFloat()
          if (abs(dYawDeg) > 0.015f) cumYawDeg += dYawDeg
          if (abs(dPitchDeg) > 0.015f) cumPitchDeg += dPitchDeg
        }
        lastGyroNs = event.timestamp
        val m = sqrt(wx * wx + wy * wy + wz * wz)
        val a = if (m > shake) 0.35f else 0.18f
        shake = shake * (1f - a) + m * a
        emit()
      }
    }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

  private fun smoothGravity(nx: Float, ny: Float, nz: Float) {
    gx = gx * 0.76f + nx * 0.24f; gy = gy * 0.76f + ny * 0.24f; gz = gz * 0.76f + nz * 0.24f
  }

  private fun emit() {
    val xy = hypot(gx.toDouble(), gy.toDouble()).toFloat()
    val pitch = Math.toDegrees(atan2(-gz.toDouble(), xy.toDouble())).toFloat()
    val roll = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
    val mode = when {
      lastMode == LevelMode.HORIZONTAL && abs(gz) > 0.91f -> LevelMode.OVERHEAD
      lastMode == LevelMode.OVERHEAD && abs(gz) < 0.84f -> LevelMode.HORIZONTAL
      else -> lastMode
    }.also { lastMode = it }
    // Practical handheld level tolerance with wide hysteresis (enter < 2.2 deg, stay < 3.4 deg)
    val leveled = if (mode == LevelMode.OVERHEAD) xy < (if (lastLeveled) 0.08f else 0.055f) else abs(roll) < (if (lastLeveled) 3.4f else 2.2f)
    lastLeveled = leveled
    // Relaxed shake hysteresis so normal panning toward the target ring doesn't spam "Hold steady"
    val steady = if (lastSteady) shake < 1.35f else shake < 0.65f
    lastSteady = steady
    onTiltChanged(
      SensorTiltState(
        rollDegrees = roll,
        pitchFromVerticalDegrees = pitch,
        yawDegrees = cumYawDeg,
        overheadOffsetX = gx.coerceIn(-1f, 1f),
        overheadOffsetY = gy.coerceIn(-1f, 1f),
        relShiftX = cumYawDeg,
        relShiftY = cumPitchDeg,
        relShiftZ = verticalOffsetCm,
        verticalVelocityMps = verticalVelMps,
        verticalOffsetCm = verticalOffsetCm,
        shakeScore = shake,
        mode = mode,
        isLeveled = leveled,
        isSteady = steady,
      )
    )
  }

  private fun remap(inR: FloatArray, out: FloatArray) {
    when (targetRotationProvider()) {
      Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(inR, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, out)
      Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(inR, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, out)
      Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(inR, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, out)
      else -> System.arraycopy(inR, 0, out, 0, 9)
    }
  }
}
