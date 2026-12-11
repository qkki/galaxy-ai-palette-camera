package com.example.composition

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 6-DoF Visual-Inertial IMU Pose & Shake tracker (Rotation Vector + Linear Acceleration + Gyroscope).
 * Zero overhead when unregistered/disabled.
 */
class OrientationSensorTracker(context: Context, private val onTiltChanged: (SensorTiltState) -> Unit) : SensorEventListener {

  private val appContext = context.applicationContext
  private val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
  private var registered = false
  private val rawR = FloatArray(9)
  private val outR = FloatArray(9)
  private val orientationAngles = FloatArray(3)
  private var hasGyro = false

  private var gx = 0f; private var gy = 1f; private var gz = 0f; private var shake = 0f
  private var pGx = 0f; private var pGy = 1f; private var pGz = 0f
  private var yawDeg = 0f
  private var relX = 0f; private var relY = 0f; private var relZ = 0f
  private var lastAccelNs = 0L
  private var lastLeveled = false; private var lastSteady = true; private var lastMode = LevelMode.HORIZONTAL

  fun start() {
    if (registered || sm == null) return
    val rot = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    val linAccel = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    hasGyro = gyro != null
    (rot ?: accel)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    linAccel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    registered = true
  }

  fun stop() {
    if (!registered) return
    sm?.unregisterListener(this); registered = false; shake = 0f
    relX = 0f; relY = 0f; relZ = 0f; lastAccelNs = 0L
    lastLeveled = false; lastSteady = true; lastMode = LevelMode.HORIZONTAL
  }

  override fun onSensorChanged(event: SensorEvent) {
    when (event.sensor.type) {
      Sensor.TYPE_ROTATION_VECTOR -> {
        SensorManager.getRotationMatrixFromVector(rawR, event.values)
        remap(rawR, outR)
        SensorManager.getOrientation(outR, orientationAngles)
        yawDeg = Math.toDegrees(orientationAngles[0].toDouble()).toFloat()
        smoothGravity(outR[6], outR[7], outR[8])
        emit()
      }
      Sensor.TYPE_LINEAR_ACCELERATION -> {
        if (lastAccelNs != 0L) {
          val dt = ((event.timestamp - lastAccelNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
          // Damped spring displacement estimator so phone motion guides AR reticle cleanly with zero drift
          relX = (relX * 0.90f + event.values[0] * dt * 0.45f).coerceIn(-0.22f, 0.22f)
          relY = (relY * 0.90f + event.values[1] * dt * 0.45f).coerceIn(-0.22f, 0.22f)
          relZ = (relZ * 0.90f + event.values[2] * dt * 0.45f).coerceIn(-0.22f, 0.22f)
        }
        lastAccelNs = event.timestamp
      }
      Sensor.TYPE_ACCELEROMETER -> {
        val norm = sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1] + event.values[2] * event.values[2]).coerceAtLeast(0.001f)
        val nx = event.values[0] / norm; val ny = event.values[1] / norm; val nz = event.values[2] / norm
        if (!hasGyro) {
          val d = abs(nx - pGx) + abs(ny - pGy) + abs(nz - pGz)
          shake = shake * 0.72f + (d * 8f) * 0.28f; pGx = nx; pGy = ny; pGz = nz
        }
        smoothGravity(nx, ny, nz); emit()
      }
      Sensor.TYPE_GYROSCOPE -> {
        val m = sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1] + event.values[2] * event.values[2])
        val a = if (m > shake) 0.45f else 0.16f
        shake = shake * (1f - a) + m * a; emit()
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
    val leveled = if (mode == LevelMode.OVERHEAD) xy < (if (lastLeveled) 0.065f else 0.042f) else abs(roll) < (if (lastLeveled) 1.9f else 1.25f)
    lastLeveled = leveled
    val steady = if (lastSteady) shake < 0.58f else shake < 0.30f
    lastSteady = steady
    onTiltChanged(
      SensorTiltState(
        rollDegrees = roll,
        pitchFromVerticalDegrees = pitch,
        yawDegrees = yawDeg,
        overheadOffsetX = gx.coerceIn(-1f, 1f),
        overheadOffsetY = gy.coerceIn(-1f, 1f),
        relShiftX = relX,
        relShiftY = relY,
        relShiftZ = relZ,
        shakeScore = shake,
        mode = mode,
        isLeveled = leveled,
        isSteady = steady,
      )
    )
  }

  private fun remap(inR: FloatArray, out: FloatArray) {
    val rot = (appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    when (rot) {
      Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(inR, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, out)
      Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(inR, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, out)
      Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(inR, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, out)
      else -> System.arraycopy(inR, 0, out, 0, 9)
    }
  }
}
