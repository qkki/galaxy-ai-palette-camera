package com.example.composition

import android.media.Image
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Fast monocular single-frame depth & background clutter estimator (<0.25ms on 640x480 Y plane).
 * Measures foreground-vs-background luminance separation, left/right clutter asymmetry, and head-zone distractions.
 */
object DepthSaliencyEstimator {

  fun estimate(image: Image, subjectBox: NormalizedRect? = null): DepthClutterMap {
    return runCatching {
      val plane = image.planes.firstOrNull() ?: return DepthClutterMap()
      val buf = plane.buffer
      val rowStride = plane.rowStride
      val pxStride = plane.pixelStride
      val w = image.width.coerceAtLeast(16)
      val h = image.height.coerceAtLeast(16)

      val cols = 16
      val rows = 12
      val grid = FloatArray(cols * rows)
      var sum = 0.0
      var sumSq = 0.0

      for (r in 0 until rows) {
        val py = ((r + 0.5f) / rows * h).toInt().coerceIn(0, h - 1)
        val rowBase = py * rowStride
        for (c in 0 until cols) {
          val px = ((c + 0.5f) / cols * w).toInt().coerceIn(0, w - 1)
          val idx = rowBase + px * pxStride
          val l = if (idx in 0 until buf.limit()) (buf.get(idx).toInt() and 0xFF) / 255f else 0.5f
          grid[r * cols + c] = l
          sum += l
          sumSq += l * l
        }
      }

      val count = cols * rows
      val mean = (sum / count).toFloat().coerceIn(0f, 1f)
      val std = sqrt(((sumSq / count) - mean * mean).coerceAtLeast(0.0)).toFloat().coerceIn(0f, 0.5f)
      val lighting = LightingStats(mean, std)

      var leftEdge = 0f; var leftN = 0
      var rightEdge = 0f; var rightN = 0
      var centerEdge = 0f; var centerN = 0
      var headEdge = 0f; var headN = 0
      var subjLuma = 0f; var subjN = 0
      var bgLuma = 0f; var bgN = 0

      val sLeft = subjectBox?.left ?: 0.30f
      val sRight = subjectBox?.right ?: 0.70f
      val sTop = subjectBox?.top ?: 0.25f
      val sBottom = subjectBox?.bottom ?: 0.75f

      for (r in 1 until rows - 1) {
        val ny = (r + 0.5f) / rows
        for (c in 1 until cols - 1) {
          val nx = (c + 0.5f) / cols
          val i = r * cols + c
          val g = abs(grid[i + 1] - grid[i - 1]) + abs(grid[i + cols] - grid[i - cols])
          val insideSubject = nx in sLeft..sRight && ny in sTop..sBottom
          val inHeadBand = nx in (sLeft - 0.08f)..(sRight + 0.08f) && ny in (sTop - 0.16f).coerceAtLeast(0.02f)..(sTop + 0.06f)

          if (insideSubject) {
            subjLuma += grid[i]; subjN++
            centerEdge += g; centerN++
          } else {
            bgLuma += grid[i]; bgN++
            if (nx < 0.45f) { leftEdge += g; leftN++ }
            if (nx > 0.55f) { rightEdge += g; rightN++ }
          }
          if (inHeadBand) { headEdge += g; headN++ }
        }
      }

      val cEdge = if (centerN > 0) centerEdge / centerN else 0.12f
      val lClutter = (if (leftN > 0) leftEdge / leftN else 0.1f).coerceIn(0f, 1f)
      val rClutter = (if (rightN > 0) rightEdge / rightN else 0.1f).coerceIn(0f, 1f)
      val hClutter = (if (headN > 0) headEdge / headN else 0.1f).coerceIn(0f, 1f)
      val sLumaMean = if (subjN > 0) subjLuma / subjN else mean
      val bgLumaMean = if (bgN > 0) bgLuma / bgN else mean
      val isBacklit = subjectBox != null && (bgLumaMean - sLumaMean) > 0.20f && sLumaMean < 0.36f
      val clearSide = when {
        abs(lClutter - rClutter) < 0.06f -> 0
        lClutter < rClutter -> -1 // left side cleaner -> shift subject toward left / step right->left
        else -> 1
      }

      DepthClutterMap(
        lighting = lighting,
        bgClutterLeft = lClutter,
        bgClutterRight = rClutter,
        headRegionClutter = hClutter,
        centerFocusScore = (cEdge * 2.2f).coerceIn(0f, 1f),
        isBacklit = isBacklit,
        clearSideDirection = clearSide,
      )
    }.getOrDefault(DepthClutterMap())
  }
}
