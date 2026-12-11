package com.example.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * High-Res Sensor Margin Redundancy Post-Capture Processor:
 * - Uses outer sensor margin from 24MP/50MP captures to perform zero-corner horizon leveling
 * - Applies golden-ratio saliency recrop while strictly locking output aspect ratio to 3:4 (or 4:3 landscape)
 */
object HighResSaliencyCrop {

  fun applyHorizonAndGoldenCrop(
    source: Bitmap,
    rollDegrees: Float,
    subjectCenterNormalized: Pair<Float, Float>? = null,
    targetPointNormalized: Pair<Float, Float>? = null,
  ): Bitmap {
    val w = source.width
    val h = source.height
    if (w < 400 || h < 400) return source

    val pxCount = w.toLong() * h.toLong()
    val hasHighResMargin = pxCount >= 18_000_000L
    val clampedRoll = rollDegrees.coerceIn(-7.5f, 7.5f)
    val needsLevel = abs(clampedRoll) >= (if (hasHighResMargin) 0.7f else 2.2f)
    val dxFrac = if (hasHighResMargin && subjectCenterNormalized != null && targetPointNormalized != null) {
      (subjectCenterNormalized.first - targetPointNormalized.first).coerceIn(-0.06f, 0.06f)
    } else 0f
    val dyFrac = if (hasHighResMargin && subjectCenterNormalized != null && targetPointNormalized != null) {
      (subjectCenterNormalized.second - targetPointNormalized.second).coerceIn(-0.06f, 0.06f)
    } else 0f
    val needsSaliencyShift = hasHighResMargin && (abs(dxFrac) >= 0.025f || abs(dyFrac) >= 0.025f)

    if (!needsLevel && !needsSaliencyShift) return enforceThreeFourRatio(source)

    val rad = abs(clampedRoll) * (PI / 180.0)
    val aspectLongShort = max(w, h).toDouble() / min(w, h).coerceAtLeast(1)
    val levelScale = if (needsLevel) (1.0 / (cos(rad) + aspectLongShort * sin(rad))).toFloat().coerceIn(0.78f, 0.99f) else 1f
    val marginScale = if (needsSaliencyShift) 0.94f else 1f
    val scale = min(levelScale, marginScale)

    // Strictly lock 3:4 (portrait) or 4:3 (landscape)
    val isPortrait = h >= w
    val rawOutW = (w * scale).roundToInt()
    val rawOutH = (h * scale).roundToInt()
    val (cropW, cropH) = if (isPortrait) {
      val targetH = min(rawOutH, (rawOutW * 4f / 3f).roundToInt())
      val targetW = (targetH * 3f / 4f).roundToInt()
      targetW.coerceIn(1, w) to targetH.coerceIn(1, h)
    } else {
      val targetW = min(rawOutW, (rawOutH * 4f / 3f).roundToInt())
      val targetH = (targetW * 3f / 4f).roundToInt()
      targetW.coerceIn(1, w) to targetH.coerceIn(1, h)
    }

    val out = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val maxSlackX = ((w - cropW) * 0.4f).coerceAtLeast(0f)
    val maxSlackY = ((h - cropH) * 0.4f).coerceAtLeast(0f)
    val shiftX = (dxFrac * w).coerceIn(-maxSlackX, maxSlackX)
    val shiftY = (dyFrac * h).coerceIn(-maxSlackY, maxSlackY)

    val m = Matrix().apply {
      postTranslate(-w * 0.5f - shiftX, -h * 0.5f - shiftY)
      if (needsLevel) postRotate(-clampedRoll)
      postTranslate(cropW * 0.5f, cropH * 0.5f)
    }
    canvas.drawBitmap(source, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    return out
  }

  /** Ensures exact 3:4 (portrait) or 4:3 (landscape) output dimensions if sensor deviated slightly. */
  fun enforceThreeFourRatio(source: Bitmap): Bitmap {
    val w = source.width
    val h = source.height
    val isPortrait = h >= w
    val curRatio = w.toFloat() / h.coerceAtLeast(1)
    val targetRatio = if (isPortrait) 3f / 4f else 4f / 3f
    if (abs(curRatio - targetRatio) < 0.015f) return source

    val (cw, ch) = if (curRatio > targetRatio) {
      (h * targetRatio).roundToInt().coerceIn(1, w) to h
    } else {
      w to (w / targetRatio).roundToInt().coerceIn(1, h)
    }
    val x0 = ((w - cw) / 2).coerceAtLeast(0)
    val y0 = ((h - ch) / 2).coerceAtLeast(0)
    return Bitmap.createBitmap(source, x0, y0, cw, ch)
  }
}
