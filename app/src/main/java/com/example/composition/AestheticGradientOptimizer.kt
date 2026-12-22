package com.example.composition

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * 3D Aesthetic Field & Image-Based Visual Servoing (IBVS) Optimizer:
 * - Places desired framing target with Gaze-Space ("Looking Room") + clean clearance shift
 * - Computes exact 1:1 normalized screen displacement error (subjectCenter - optimalTarget)
 *   so panning the camera toward the AR Target Circle converges strictly onto (0, 0) without running away!
 */
object AestheticGradientOptimizer {

  data class GradientSolution(
    val optimalTargetX: Float,
    val optimalTargetY: Float,
    val gradientStepX: Float,
    val gradientStepY: Float,
    val depthDelta: Float,
    val recommendedLensRatio: Float?,
    val fieldScore: Int,
  )

  fun solveOptimalViewpoint(
    subject: DetectedSubject?,
    baseTarget: Pair<Float, Float>,
    tilt: SensorTiltState,
    clutter: DepthClutterMap,
    directive: SemanticDirective,
    currentZoom: Float,
    maxZoom: Float,
  ): GradientSolution {
    // 1. Apply Gaze-Space bias only before target is locked; once locked, freeze optimal target coordinate so reticle never wanders
    val isLocked = subject?.isSubjectLocked == true
    val gazeBiasX = if (!isLocked) {
      subject?.expression?.let { expr ->
        when {
          expr.eulerY > 12f -> 0.045f
          expr.eulerY < -12f -> -0.045f
          else -> 0f
        }
      } ?: 0f
    } else 0f

    val optX = if (isLocked) {
      baseTarget.first.coerceIn(0.26f, 0.74f)
    } else {
      (baseTarget.first + gazeBiasX - directive.shiftX * 0.45f).coerceIn(0.28f, 0.72f)
    }
    val optY = if (isLocked) {
      baseTarget.second.coerceIn(0.26f, 0.68f)
    } else {
      (baseTarget.second - directive.shiftY * 0.35f).coerceIn(0.28f, 0.68f)
    }

    if (subject == null) {
      val fieldScore = evaluateFieldPotential(
        cx = 0.5f, cy = 0.5f, optX = optX, optY = optY,
        roll = tilt.rollDegrees, clutter = clutter, parallax = clutter.parallaxSeparation, zoom = currentZoom, isPortrait = false,
      )
      return GradientSolution(optX, optY, directive.shiftX, directive.shiftY, directive.depthZ, directive.recommendedZoom, fieldScore)
    }

    val sx = subject.box.centerX
    val sy = subject.box.centerY
    val aCenter = evaluateFieldPotential(sx, sy, optX, optY, tilt.rollDegrees, clutter, clutter.parallaxSeparation, currentZoom, subject.scene == CompositionSceneType.PORTRAIT)

    // 2. Pure 1:1 camera-space error:
    // If subject sits right of optimal target (sx > optX), user must pan camera right (+offsetX) to move subject left onto optX.
    // Moving camera +Delta moves subject -Delta in frame -> AR target circle stays pinned to physical world!
    val rawOffsetX = (sx - optX).coerceIn(-0.44f, 0.44f)
    val rawOffsetY = (sy - optY).coerceIn(-0.44f, 0.44f)

    val totalBgClutter = clutter.bgClutterLeft + clutter.bgClutterRight
    val recLens = directive.recommendedZoom ?: when {
      subject.scene == CompositionSceneType.PORTRAIT && currentZoom < 1.2f && totalBgClutter >= 0.34f && clutter.parallaxSeparation < 0.15f && maxZoom >= 3.0f -> 3.0f
      else -> null
    }

    return GradientSolution(
      optimalTargetX = optX,
      optimalTargetY = optY,
      gradientStepX = rawOffsetX,
      gradientStepY = rawOffsetY,
      depthDelta = directive.depthZ,
      recommendedLensRatio = recLens,
      fieldScore = aCenter.coerceIn(45, 99),
    )
  }

  private fun evaluateFieldPotential(
    cx: Float,
    cy: Float,
    optX: Float,
    optY: Float,
    roll: Float,
    clutter: DepthClutterMap,
    parallax: Float,
    zoom: Float,
    isPortrait: Boolean,
  ): Int {
    val dist = hypot((cx - optX).toDouble(), (cy - optY).toDouble()).toFloat()
    val gaussianGold = exp((-dist * dist / 0.055f).toDouble()).toFloat() * 38f
    val levelPts = (24f - abs(roll) * 2.1f).coerceIn(4f, 24f)
    val depthSeparationPts = (parallax * 14f + (if (zoom >= 2.8f) 6f else 0f)).coerceIn(2f, 14f)
    val lightPts = (14f - abs(clutter.lighting.lumaMean - 0.50f) * 24f + clutter.lighting.lumaContrast * 18f).coerceIn(4f, 16f)
    val edgeCleanPts = if (isPortrait && zoom < 1.15f && (cx < 0.22f || cx > 0.78f)) 2f else 9f
    val clutterPenalty = ((clutter.bgClutterLeft + clutter.bgClutterRight) * 10f).coerceIn(0f, 10f)
    return (gaussianGold + levelPts + depthSeparationPts + lightPts + edgeCleanPts - clutterPenalty).toInt().coerceIn(45, 99)
  }
}
