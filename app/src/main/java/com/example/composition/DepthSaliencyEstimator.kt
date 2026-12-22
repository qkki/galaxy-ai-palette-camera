package com.example.composition

import android.media.Image
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Zero-allocation monocular single-frame depth, clutter, backlight & coherent geometric structure estimator:
 * - Preserves 16x12 luma grid for VisualInertialTracker optical flow
 * - Adds 24x18 coherent line, facade regularity, perspective convergence & low-texture/glare noise filtering
 */
object DepthSaliencyEstimator {

  private const val COLS = VisualInertialTracker.COLS
  private const val ROWS = VisualInertialTracker.ROWS
  private val scratchGrid = FloatArray(COLS * ROWS)

  private const val S_COLS = 24
  private const val S_ROWS = 18
  private val structGrid = FloatArray(S_COLS * S_ROWS)

  fun estimate(
    image: Image,
    subjectBox: NormalizedRect? = null,
    vioTracker: VisualInertialTracker? = null,
    imuX: Float = 0f,
    imuY: Float = 0f,
    imuZ: Float = 0f,
    lastScore: Int = 75,
  ): DepthClutterMap {
    return runCatching {
      val plane = image.planes.firstOrNull() ?: return DepthClutterMap()
      val buf = plane.buffer
      val rowStride = plane.rowStride
      val pxStride = plane.pixelStride
      val w = image.width.coerceAtLeast(16)
      val h = image.height.coerceAtLeast(16)
      val limit = buf.limit()

      var sum = 0.0
      var sumSq = 0.0
      for (r in 0 until ROWS) {
        val py = ((r + 0.5f) / ROWS * h).toInt().coerceIn(0, h - 1)
        val rowBase = py * rowStride
        for (c in 0 until COLS) {
          val px = ((c + 0.5f) / COLS * w).toInt().coerceIn(0, w - 1)
          val idx = rowBase + px * pxStride
          val l = if (idx in 0 until limit) (buf.get(idx).toInt() and 0xFF) / 255f else 0.5f
          scratchGrid[r * COLS + c] = l
          sum += l
          sumSq += l * l
        }
      }

      val count = COLS * ROWS
      val mean = (sum / count).toFloat().coerceIn(0f, 1f)
      val std = sqrt(((sumSq / count) - mean * mean).coerceAtLeast(0.0)).toFloat().coerceIn(0f, 0.5f)
      val lighting = LightingStats(mean, std)
      val lowLightOrLowContrast = mean < 0.28f || std < 0.14f

      // Adaptive noise gate suppresses sensor grain, plastic bag reflections & water stain speckles
      val edgeFloor = when {
        mean < 0.26f -> 0.095f
        std < 0.13f -> 0.082f
        else -> 0.055f
      }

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

      for (r in 1 until ROWS - 1) {
        val ny = (r + 0.5f) / ROWS
        for (c in 1 until COLS - 1) {
          val nx = (c + 0.5f) / COLS
          val i = r * COLS + c
          val curL = scratchGrid[i]
          val rawG = abs(scratchGrid[i + 1] - scratchGrid[i - 1]) + abs(scratchGrid[i + COLS] - scratchGrid[i - COLS])
          // Reject isolated specular highlight flares (glass glare, water drop highlights)
          val isSpecularSpike = curL > 0.94f && rawG > 0.35f
          val g = if (rawG < edgeFloor || isSpecularSpike) 0f else rawG
          val insideSubject = nx in sLeft..sRight && ny in sTop..sBottom
          val inHeadBand = nx in (sLeft - 0.08f)..(sRight + 0.08f) && ny in (sTop - 0.16f).coerceAtLeast(0.02f)..(sTop + 0.06f)

          if (insideSubject) {
            subjLuma += curL; subjN++
            centerEdge += g; centerN++
          } else {
            bgLuma += curL; bgN++
            if (nx < 0.45f) { leftEdge += g; leftN++ }
            if (nx > 0.55f) { rightEdge += g; rightN++ }
          }
          if (inHeadBand) { headEdge += g; headN++ }
        }
      }

      // Sample 24x18 grid for long coherent structural lines & perspective convergence
      for (r in 0 until S_ROWS) {
        val py = ((r + 0.5f) / S_ROWS * h).toInt().coerceIn(0, h - 1)
        val rowBase = py * rowStride
        for (c in 0 until S_COLS) {
          val px = ((c + 0.5f) / S_COLS * w).toInt().coerceIn(0, w - 1)
          val idx = rowBase + px * pxStride
          structGrid[r * S_COLS + c] = if (idx in 0 until limit) (buf.get(idx).toInt() and 0xFF) / 255f else mean
        }
      }

      var coherentEdges = 0
      var totalStructCells = 0
      var longVertColumns = 0
      var maxVertRunSeen = 0
      for (c in 1 until S_COLS - 1) {
        var runPos = 0
        var runNeg = 0
        var bestColRun = 0
        for (r in 1 until S_ROWS - 1) {
          val gx = structGrid[r * S_COLS + c + 1] - structGrid[r * S_COLS + c - 1]
          val l = structGrid[r * S_COLS + c]
          if (l <= 0.94f && gx > edgeFloor) {
            runPos++; runNeg = 0
          } else if (l <= 0.94f && gx < -edgeFloor) {
            runNeg++; runPos = 0
          } else {
            runPos = 0; runNeg = 0
          }
          val curRun = max(runPos, runNeg)
          if (curRun > bestColRun) bestColRun = curRun
          if (curRun >= 3) coherentEdges++
          totalStructCells++
        }
        if (bestColRun >= 6) longVertColumns++
        if (bestColRun > maxVertRunSeen) maxVertRunSeen = bestColRun
      }

      var longHorizRows = 0
      var maxHorizRunSeen = 0
      var leftDiagSupport = 0
      var rightDiagSupport = 0
      for (r in 1 until S_ROWS - 1) {
        var runPos = 0
        var runNeg = 0
        var bestRowRun = 0
        for (c in 1 until S_COLS - 1) {
          val idx = r * S_COLS + c
          val gy = structGrid[idx + S_COLS] - structGrid[idx - S_COLS]
          val l = structGrid[idx]
          if (l <= 0.94f && gy > edgeFloor) {
            runPos++; runNeg = 0
          } else if (l <= 0.94f && gy < -edgeFloor) {
            runNeg++; runPos = 0
          } else {
            runPos = 0; runNeg = 0
          }
          val curRun = max(runPos, runNeg)
          if (curRun > bestRowRun) bestRowRun = curRun
          if (curRun >= 3) coherentEdges++

          // Diagonal vanishing-line check: converging toward upper-center
          if (r < S_ROWS - 2) {
            val diagGrad = abs(structGrid[(r + 1) * S_COLS + c + 1] - structGrid[(r - 1) * S_COLS + c - 1])
            val antiDiagGrad = abs(structGrid[(r + 1) * S_COLS + c - 1] - structGrid[(r - 1) * S_COLS + c + 1])
            if (c < S_COLS / 2 && diagGrad > edgeFloor) leftDiagSupport++
            if (c >= S_COLS / 2 && antiDiagGrad > edgeFloor) rightDiagSupport++
          }
        }
        if (bestRowRun >= 7) longHorizRows++
        if (bestRowRun > maxHorizRunSeen) maxHorizRunSeen = bestRowRun
      }

      // Architecture geometry requires coherent multi-line facade/perspective structure, never random single edges
      val lineSpanRatio = ((maxVertRunSeen / (S_ROWS - 2f)) * 0.55f + (maxHorizRunSeen / (S_COLS - 2f)) * 0.45f).coerceIn(0f, 1f)
      val facadeRegularity = ((longVertColumns.coerceAtMost(4) / 3f) * 0.6f + (longHorizRows.coerceAtMost(3) / 2f) * 0.4f).coerceIn(0f, 1f)
      val diagPairs = minOf(leftDiagSupport, rightDiagSupport)
      val perspectiveScore = (diagPairs / 12f).coerceIn(0f, 1f)
      val structuralLineScore = if (longVertColumns >= 2 || (longVertColumns >= 1 && longHorizRows >= 1 && perspectiveScore >= 0.35f)) {
        (lineSpanRatio * 0.45f + facadeRegularity * 0.35f + perspectiveScore * 0.20f).coerceIn(0f, 1f)
      } else {
        (lineSpanRatio * 0.30f).coerceIn(0f, 0.38f)
      }
      val coherentTextureDensity = (coherentEdges.toFloat() / (totalStructCells * 2).coerceAtLeast(1) * 4.5f).coerceIn(0f, 1f)

      val cEdge = if (centerN > 0) centerEdge / centerN else 0.12f
      val lClutter = (if (leftN > 0) leftEdge / leftN else 0.1f).coerceIn(0f, 1f)
      val rClutter = (if (rightN > 0) rightEdge / rightN else 0.1f).coerceIn(0f, 1f)
      val hClutter = (if (headN > 0) headEdge / headN else 0.1f).coerceIn(0f, 1f)
      val sLumaMean = if (subjN > 0) subjLuma / subjN else mean
      val bgLumaMean = if (bgN > 0) bgLuma / bgN else mean
      val isBacklit = subjectBox != null && (
        ((bgLumaMean - sLumaMean) > 0.20f && sLumaMean < 0.36f) ||
          (bgLumaMean >= 0.62f && (bgLumaMean - sLumaMean) > 0.16f && sLumaMean < 0.44f)
        )
      val clearSide = when {
        abs(lClutter - rClutter) < 0.06f -> 0
        lClutter < rClutter -> -1
        else -> 1
      }

      val vio = vioTracker?.updateFrame(scratchGrid, subjectBox, imuX, imuY, imuZ, lastScore)

      DepthClutterMap(
        lighting = lighting,
        bgClutterLeft = lClutter,
        bgClutterRight = rClutter,
        headRegionClutter = hClutter,
        centerFocusScore = (cEdge * 2.2f).coerceIn(0f, 1f),
        isBacklit = isBacklit,
        clearSideDirection = clearSide,
        parallaxSeparation = vio?.parallaxSeparation ?: 0f,
        vioPullX = vio?.rememberedBestOffsetX ?: 0f,
        vioPullY = vio?.rememberedBestOffsetY ?: 0f,
        structuralLineScore = structuralLineScore,
        perspectiveConvergence = perspectiveScore,
        coherentTextureDensity = coherentTextureDensity,
        isLowLightOrLowContrast = lowLightOrLowContrast,
      )
    }.getOrDefault(DepthClutterMap())
  }
}
