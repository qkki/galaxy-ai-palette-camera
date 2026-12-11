package com.example.composition

import com.example.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 6-DoF AR Reticle calculator, multi-scheme composition planner, portrait/telephoto auto-zoom engine,
 * and live aesthetic scorer.
 */
object CompositionGuidanceEngine {

  private val THIRDS_POINTS = listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.333f to 0.667f, 0.667f to 0.667f)

  fun evaluate(
    isEnabled: Boolean,
    tilt: SensorTiltState,
    subject: DetectedSubject?,
    isBackCamera: Boolean = true,
    currentZoomRatio: Float = 1.0f,
    maxZoomRatio: Float = 10.0f,
    selectedScheme: CompositionScheme = CompositionScheme.AUTO_SMART,
    semanticDirective: SemanticDirective = SemanticDirective(),
    lighting: LightingStats = subject?.lighting ?: LightingStats(),
    autoLensEnabled: Boolean = true,
    autoBestTakeEnabled: Boolean = true,
    isVoiceEnabled: Boolean = false,
  ): CompositionUiState {
    if (!isEnabled) return CompositionUiState(isEnabled = false)

    val plans = buildPlans(tilt.mode, subject, isBackCamera, currentZoomRatio, maxZoomRatio, semanticDirective)
    val resolvedPlan = resolvePlan(plans, selectedScheme)
    val target = resolvedPlan.targetPoint
    val targetBox = resolvedPlan.targetBox
    val isPortrait = subject?.scene == CompositionSceneType.PORTRAIT

    if (!tilt.isSteady) {
      val ar = computeArTarget(subject, target, tilt, semanticDirective)
      val score = computeAestheticScore(tilt, subject, 0.25f, lighting, semanticDirective)
      return CompositionUiState(
        isEnabled = true, tilt = tilt, primarySubject = subject, targetPoint = target, targetBox = targetBox,
        arTarget = ar.copy(isLocked = false), semanticDirective = semanticDirective,
        hint = CompositionHintType.HOLD_STEADY, isPortraitModeActive = isPortrait, suggestedZoomRatio = null,
        isOptimalReady = false, isBestTakeReady = false, aestheticScore = score, selectedScheme = selectedScheme,
        availablePlans = plans, activePlan = resolvedPlan, autoLensEnabled = autoLensEnabled,
        autoBestTakeEnabled = autoBestTakeEnabled, isVoiceEnabled = isVoiceEnabled,
      )
    }

    if (subject == null) {
      val ar = computeArTarget(null, target, tilt, semanticDirective)
      val hint = when {
        tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
        tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.2f -> CompositionHintType.LEVEL_HORIZON
        semanticDirective.heightHint == HeightDeltaHint.LOWER_20CM -> CompositionHintType.LOWER_ANGLE
        ar.isLocked -> CompositionHintType.AR_LOCKED
        else -> CompositionHintType.NONE
      }
      val score = computeAestheticScore(tilt, null, 0.65f, lighting, semanticDirective)
      return CompositionUiState(
        isEnabled = true, tilt = tilt, primarySubject = null, targetPoint = target, targetBox = targetBox,
        arTarget = ar, semanticDirective = semanticDirective, hint = hint,
        isPortraitModeActive = false, suggestedZoomRatio = if (autoLensEnabled) semanticDirective.recommendedZoom else null,
        isOptimalReady = false, isBestTakeReady = false, aestheticScore = score, selectedScheme = selectedScheme,
        availablePlans = plans, activePlan = resolvedPlan, autoLensEnabled = autoLensEnabled,
        autoBestTakeEnabled = autoBestTakeEnabled, isVoiceEnabled = isVoiceEnabled,
      )
    }

    val box = subject.box
    val schemeZoom = computeSuggestedZoom(selectedScheme, resolvedPlan, isPortrait, isBackCamera, box, currentZoomRatio, maxZoomRatio)
    val suggestedZoom = if (autoLensEnabled) (semanticDirective.recommendedZoom ?: schemeZoom) else null

    val minArea = when (resolvedPlan.scheme) {
      CompositionScheme.ENV_WIDE -> 0.010f
      CompositionScheme.HALF_PORTRAIT -> 0.055f
      else -> if (isPortrait) 0.015f else 0.032f
    }
    val maxArea = if (resolvedPlan.scheme == CompositionScheme.ENV_WIDE) 0.45f else 0.78f
    val dx = box.centerX - target.first
    val dy = box.centerY - target.second
    val ar = computeArTarget(subject, target, tilt, semanticDirective)

    val hint = when {
      suggestedZoom != null && semanticDirective.recommendedZoom != null && suggestedZoom >= 2.8f -> CompositionHintType.TELE_CLEAR_SWITCH
      suggestedZoom != null -> CompositionHintType.PORTRAIT_ZOOMING
      tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
      tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.5f -> CompositionHintType.LEVEL_HORIZON
      semanticDirective.diagnosis == SemanticDiagnosis.HEAD_DISTRACTION && semanticDirective.shiftX < -0.02f -> CompositionHintType.STEP_LEFT_CLEAR
      semanticDirective.diagnosis == SemanticDiagnosis.HEAD_DISTRACTION && semanticDirective.shiftX > 0.02f -> CompositionHintType.STEP_RIGHT_CLEAR
      semanticDirective.heightHint == HeightDeltaHint.LOWER_20CM && dy > 0.05f -> CompositionHintType.LOWER_ANGLE
      box.area < minArea -> CompositionHintType.MOVE_CLOSER
      box.area > maxArea -> CompositionHintType.STEP_BACK
      dx < -0.10f -> CompositionHintType.MOVE_LEFT
      dx > 0.10f -> CompositionHintType.MOVE_RIGHT
      dy < -0.12f -> CompositionHintType.MOVE_UP
      dy > 0.12f -> CompositionHintType.MOVE_DOWN
      else -> when (subject.scene) {
        CompositionSceneType.PORTRAIT -> CompositionHintType.PORTRAIT_READY
        CompositionSceneType.PET -> CompositionHintType.PET_READY
        CompositionSceneType.ARCHITECTURE -> CompositionHintType.ARCH_READY
        CompositionSceneType.GENERAL -> CompositionHintType.GOOD_COMPOSITION
      }
    }

    val aligned = box.area in minArea..maxArea && abs(dx) <= 0.11f && abs(dy) <= 0.12f && suggestedZoom == null
    val optimal = tilt.isSteady && tilt.isLeveled && aligned && ar.isLocked
    val naturalExprOk = !isPortrait || subject.expression?.isNaturalPeak != false
    val bestTake = optimal && autoBestTakeEnabled && naturalExprOk
    val distNorm = (hypot(dx.toDouble(), dy.toDouble()).toFloat() / 0.45f).coerceIn(0f, 1f)
    val score = computeAestheticScore(tilt, subject, 1f - distNorm, lighting, semanticDirective)

    return CompositionUiState(
      isEnabled = true,
      tilt = tilt,
      primarySubject = subject,
      targetPoint = target,
      targetBox = targetBox,
      arTarget = ar,
      semanticDirective = semanticDirective,
      hint = hint,
      isPortraitModeActive = isPortrait,
      suggestedZoomRatio = suggestedZoom,
      isOptimalReady = optimal,
      isBestTakeReady = bestTake,
      aestheticScore = score,
      selectedScheme = selectedScheme,
      availablePlans = plans,
      activePlan = resolvedPlan,
      autoLensEnabled = autoLensEnabled,
      autoBestTakeEnabled = autoBestTakeEnabled,
      isVoiceEnabled = isVoiceEnabled,
    )
  }

  /**
   * Computes 6-DoF AR Reticle offset relative to screen center (0,0 = dead-on target).
   * Positive offset = target circle sits to the right/bottom; moving phone toward target slides center dot into the circle.
   */
  private fun computeArTarget(
    subject: DetectedSubject?,
    target: Pair<Float, Float>,
    tilt: SensorTiltState,
    directive: SemanticDirective,
  ): ArTargetState {
    val pitchError = ((tilt.pitchFromVerticalDegrees - if (directive.heightHint == HeightDeltaHint.LOWER_20CM) 4f else 0f) / 48f).coerceIn(-0.18f, 0.18f)
    val subjDx = if (subject != null) (subject.box.centerX - target.first) else 0f
    val subjDy = if (subject != null) (subject.box.centerY - target.second) else pitchError
    val rawX = (subjDx + directive.shiftX - tilt.relShiftX * 0.35f).coerceIn(-0.34f, 0.34f)
    val rawY = (subjDy + directive.shiftY - tilt.relShiftY * 0.35f).coerceIn(-0.34f, 0.34f)
    val dist = hypot(rawX.toDouble(), rawY.toDouble()).toFloat()
    val locked = dist <= 0.068f && tilt.isLeveled && tilt.isSteady
    return ArTargetState(
      offsetX = rawX,
      offsetY = rawY,
      depthRingDelta = directive.depthZ,
      distanceToLock = dist,
      isLocked = locked,
    )
  }

  fun buildPlans(
    mode: LevelMode,
    subject: DetectedSubject?,
    isBackCamera: Boolean,
    currentZoomRatio: Float,
    maxZoomRatio: Float,
    directive: SemanticDirective = SemanticDirective(),
  ): List<CompositionPlan> {
    if (mode == LevelMode.OVERHEAD) {
      return listOf(
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.46f, 0.46f), isRecommended = true),
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, 0.333f to 0.333f, rectAround(0.333f, 0.333f, 0.38f, 0.38f)),
      )
    }

    val scene = subject?.scene ?: CompositionSceneType.GENERAL
    val nearestThird = pickTargetPoint(mode, subject)
    val portraitRecZoom = directive.recommendedZoom ?: if (isBackCamera && subject != null && subject.box.height < 0.30f) {
      val s = (0.42f / subject.box.height.coerceAtLeast(0.09f)).coerceIn(1.1f, 2.5f)
      ((currentZoomRatio * s).coerceIn(1.0f, minOf(3.2f, maxZoomRatio)) * 10f).roundToInt() / 10f
    } else null

    return when (scene) {
      CompositionSceneType.PORTRAIT -> listOf(
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second + 0.04f, 0.34f, 0.46f), portraitRecZoom, isRecommended = directive.diagnosis != SemanticDiagnosis.SCENIC_WIDE),
        CompositionPlan(CompositionScheme.HALF_PORTRAIT, R.string.comp_scheme_half_body, 0.5f to 0.36f, rectAround(0.5f, 0.42f, 0.46f, 0.62f), if (isBackCamera) minOf(3.0f, maxZoomRatio) else null, isRecommended = directive.diagnosis == SemanticDiagnosis.CROWDED_BG),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, if ((subject?.box?.centerX ?: 0.5f) < 0.5f) 0.333f to 0.55f else 0.667f to 0.55f, rectAround(if ((subject?.box?.centerX ?: 0.5f) < 0.5f) 0.333f else 0.667f, 0.56f, 0.24f, 0.34f), 1.0f, isRecommended = directive.diagnosis == SemanticDiagnosis.SCENIC_WIDE),
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.38f, rectAround(0.5f, 0.44f, 0.40f, 0.52f)),
      )
      CompositionSceneType.ARCHITECTURE -> listOf(
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.62f, 0.66f), isRecommended = true),
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second, 0.48f, 0.54f)),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, 0.5f to 0.58f, rectAround(0.5f, 0.58f, 0.44f, 0.48f), 0.6f),
      )
      else -> listOf(
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second, 0.38f, 0.42f), isRecommended = directive.diagnosis != SemanticDiagnosis.SCENIC_WIDE),
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.42f, 0.46f)),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, 0.333f to 0.55f, rectAround(0.333f, 0.55f, 0.26f, 0.30f), 1.0f, isRecommended = directive.diagnosis == SemanticDiagnosis.SCENIC_WIDE),
      )
    }
  }

  private fun resolvePlan(plans: List<CompositionPlan>, selected: CompositionScheme): CompositionPlan {
    if (selected == CompositionScheme.AUTO_SMART) return plans.firstOrNull { it.isRecommended } ?: plans.first()
    return plans.firstOrNull { it.scheme == selected } ?: plans.first()
  }

  private fun computeSuggestedZoom(
    selectedScheme: CompositionScheme,
    activePlan: CompositionPlan,
    isPortrait: Boolean,
    isBackCamera: Boolean,
    box: NormalizedRect,
    currentZoomRatio: Float,
    maxZoomRatio: Float,
  ): Float? {
    if (!isPortrait || !isBackCamera) return null
    val targetHeight = when (activePlan.scheme) {
      CompositionScheme.HALF_PORTRAIT -> 0.56f
      CompositionScheme.ENV_WIDE -> return null
      else -> 0.42f
    }
    val threshold = if (activePlan.scheme == CompositionScheme.HALF_PORTRAIT) 0.42f else 0.30f
    if (selectedScheme != CompositionScheme.AUTO_SMART && selectedScheme != CompositionScheme.RULE_OF_THIRDS && selectedScheme != CompositionScheme.HALF_PORTRAIT) return null
    if (box.height >= threshold) return null
    val desiredScale = (targetHeight / box.height.coerceAtLeast(0.09f)).coerceIn(1.1f, 2.5f)
    val rawTarget = (currentZoomRatio * desiredScale).coerceIn(1.0f, minOf(3.2f, maxZoomRatio))
    val snapped = (rawTarget * 10f).roundToInt() / 10f
    return if (abs(snapped - currentZoomRatio) >= 0.22f) snapped else null
  }

  private fun computeAestheticScore(
    tilt: SensorTiltState,
    subject: DetectedSubject?,
    alignmentQuality: Float,
    lighting: LightingStats,
    directive: SemanticDirective,
  ): Int {
    val levelPts = when {
      tilt.isLeveled -> 25f
      tilt.mode == LevelMode.HORIZONTAL -> (25f - abs(tilt.rollDegrees) * 2.2f).coerceIn(6f, 22f)
      else -> 12f
    }
    val steadyPts = if (tilt.isSteady) 20f else (20f - tilt.shakeScore * 14f).coerceIn(4f, 16f)
    val alignPts = if (subject != null) 40f * alignmentQuality.coerceIn(0.15f, 1f) else 24f
    val lumaPenalty = abs(lighting.lumaMean - 0.50f) * 24f
    val contrastBonus = (lighting.lumaContrast * 36f).coerceIn(0f, 8f)
    val clutterPenalty = if (directive.diagnosis == SemanticDiagnosis.HEAD_DISTRACTION || directive.diagnosis == SemanticDiagnosis.CROWDED_BG) 6f else 0f
    val lightPts = (11f - lumaPenalty + contrastBonus).coerceIn(4f, 15f)
    return (levelPts + steadyPts + alignPts + lightPts - clutterPenalty).roundToInt().coerceIn(45, 99)
  }

  fun pickTargetPoint(mode: LevelMode, subject: DetectedSubject?): Pair<Float, Float> {
    if (mode == LevelMode.OVERHEAD || subject == null) return 0.5f to 0.5f
    val pool = when (subject.scene) {
      CompositionSceneType.PORTRAIT -> listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.5f to 0.333f)
      CompositionSceneType.ARCHITECTURE -> listOf(0.5f to 0.5f, 0.333f to 0.5f, 0.667f to 0.5f)
      CompositionSceneType.PET, CompositionSceneType.GENERAL -> THIRDS_POINTS
    }
    return pool.minBy { (px, py) -> hypot((subject.box.centerX - px).toDouble(), (subject.box.centerY - py).toDouble()) }
  }

  private fun rectAround(cx: Float, cy: Float, w: Float, h: Float) = NormalizedRect(
    left = (cx - w * 0.5f).coerceIn(0.06f, 0.94f),
    top = (cy - h * 0.5f).coerceIn(0.08f, 0.92f),
    right = (cx + w * 0.5f).coerceIn(0.06f, 0.94f),
    bottom = (cy + h * 0.5f).coerceIn(0.08f, 0.92f),
  )
}
