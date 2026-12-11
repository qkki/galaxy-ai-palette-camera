package com.example.composition

import com.example.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Multi-scheme composition planner, rule-of-thirds guidance, portrait auto-zoom, and live aesthetic scorer. */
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
    lighting: LightingStats = subject?.lighting ?: LightingStats(),
    activePose: PoseTemplate = PoseTemplate.NONE,
    isPoseMirrored: Boolean = false,
    isPoseSelectorOpen: Boolean = false,
    isVoiceEnabled: Boolean = false,
  ): CompositionUiState {
    if (!isEnabled) return CompositionUiState(isEnabled = false)

    val plans = buildPlans(tilt.mode, subject, isBackCamera, currentZoomRatio, maxZoomRatio)
    val resolvedPlan = resolvePlan(plans, selectedScheme)
    val target = resolvedPlan.targetPoint
    val targetBox = resolvedPlan.targetBox
    val isPortrait = subject?.scene == CompositionSceneType.PORTRAIT

    if (!tilt.isSteady) {
      val score = computeAestheticScore(tilt, subject, target, 0.25f, lighting)
      return CompositionUiState(
        isEnabled = true, tilt = tilt, primarySubject = subject, targetPoint = target, targetBox = targetBox,
        hint = CompositionHintType.HOLD_STEADY, isPortraitModeActive = isPortrait, suggestedZoomRatio = null,
        isOptimalReady = false, aestheticScore = score, selectedScheme = selectedScheme,
        availablePlans = plans, activePlan = resolvedPlan, activePose = activePose,
        isPoseMirrored = isPoseMirrored, isPoseSelectorOpen = isPoseSelectorOpen, isVoiceEnabled = isVoiceEnabled,
      )
    }

    if (subject == null) {
      val hint = when {
        tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
        tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.2f -> CompositionHintType.LEVEL_HORIZON
        else -> CompositionHintType.NONE
      }
      val score = computeAestheticScore(tilt, null, target, 0.65f, lighting)
      return CompositionUiState(
        isEnabled = true, tilt = tilt, primarySubject = null, targetPoint = target, targetBox = targetBox,
        hint = hint, isPortraitModeActive = false, suggestedZoomRatio = null,
        isOptimalReady = false, aestheticScore = score, selectedScheme = selectedScheme,
        availablePlans = plans, activePlan = resolvedPlan, activePose = activePose,
        isPoseMirrored = isPoseMirrored, isPoseSelectorOpen = isPoseSelectorOpen, isVoiceEnabled = isVoiceEnabled,
      )
    }

    val box = subject.box
    val suggestedZoom = computeSuggestedZoom(selectedScheme, resolvedPlan, isPortrait, isBackCamera, box, currentZoomRatio, maxZoomRatio)
    val minArea = when (resolvedPlan.scheme) {
      CompositionScheme.ENV_WIDE -> 0.010f
      CompositionScheme.HALF_PORTRAIT -> 0.055f
      else -> if (isPortrait) 0.015f else 0.032f
    }
    val maxArea = if (resolvedPlan.scheme == CompositionScheme.ENV_WIDE) 0.45f else 0.78f
    val dx = box.centerX - target.first
    val dy = box.centerY - target.second

    val hint = when {
      suggestedZoom != null -> CompositionHintType.PORTRAIT_ZOOMING
      tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
      tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.5f -> CompositionHintType.LEVEL_HORIZON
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

    val aligned = box.area in minArea..maxArea && abs(dx) <= 0.10f && abs(dy) <= 0.12f && suggestedZoom == null
    val distNorm = (hypot(dx.toDouble(), dy.toDouble()).toFloat() / 0.45f).coerceIn(0f, 1f)
    val score = computeAestheticScore(tilt, subject, target, 1f - distNorm, lighting)

    return CompositionUiState(
      isEnabled = true,
      tilt = tilt,
      primarySubject = subject,
      targetPoint = target,
      targetBox = targetBox,
      hint = hint,
      isPortraitModeActive = isPortrait,
      suggestedZoomRatio = suggestedZoom,
      isOptimalReady = tilt.isSteady && tilt.isLeveled && aligned,
      aestheticScore = score,
      selectedScheme = selectedScheme,
      availablePlans = plans,
      activePlan = resolvedPlan,
      activePose = activePose,
      isPoseMirrored = isPoseMirrored,
      isPoseSelectorOpen = isPoseSelectorOpen,
      isVoiceEnabled = isVoiceEnabled,
    )
  }

  fun buildPlans(
    mode: LevelMode,
    subject: DetectedSubject?,
    isBackCamera: Boolean,
    currentZoomRatio: Float,
    maxZoomRatio: Float,
  ): List<CompositionPlan> {
    if (mode == LevelMode.OVERHEAD) {
      return listOf(
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.46f, 0.46f), isRecommended = true),
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, 0.333f to 0.333f, rectAround(0.333f, 0.333f, 0.38f, 0.38f)),
      )
    }

    val scene = subject?.scene ?: CompositionSceneType.GENERAL
    val nearestThird = pickTargetPoint(mode, subject)
    val portraitRecZoom = if (isBackCamera && subject != null && subject.box.height < 0.30f) {
      val s = (0.42f / subject.box.height.coerceAtLeast(0.09f)).coerceIn(1.1f, 2.5f)
      ((currentZoomRatio * s).coerceIn(1.0f, minOf(3.2f, maxZoomRatio)) * 10f).roundToInt() / 10f
    } else null

    return when (scene) {
      CompositionSceneType.PORTRAIT -> listOf(
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second + 0.04f, 0.34f, 0.46f), portraitRecZoom, isRecommended = true),
        CompositionPlan(CompositionScheme.HALF_PORTRAIT, R.string.comp_scheme_half_body, 0.5f to 0.36f, rectAround(0.5f, 0.42f, 0.46f, 0.62f), if (isBackCamera) minOf(2.2f, maxZoomRatio) else null),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, if ((subject?.box?.centerX ?: 0.5f) < 0.5f) 0.333f to 0.55f else 0.667f to 0.55f, rectAround(if ((subject?.box?.centerX ?: 0.5f) < 0.5f) 0.333f else 0.667f, 0.56f, 0.24f, 0.34f), 1.0f),
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.38f, rectAround(0.5f, 0.44f, 0.40f, 0.52f)),
      )
      CompositionSceneType.ARCHITECTURE -> listOf(
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.62f, 0.66f), isRecommended = true),
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second, 0.48f, 0.54f)),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, 0.5f to 0.58f, rectAround(0.5f, 0.58f, 0.44f, 0.48f), 0.6f),
      )
      else -> listOf(
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second, 0.38f, 0.42f), isRecommended = true),
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.42f, 0.46f)),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, 0.333f to 0.55f, rectAround(0.333f, 0.55f, 0.26f, 0.30f), 1.0f),
      )
    }
  }

  private fun resolvePlan(plans: List<CompositionPlan>, selected: CompositionScheme): CompositionPlan {
    if (selected == CompositionScheme.AUTO_SMART) {
      return plans.firstOrNull { it.isRecommended } ?: plans.first()
    }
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
    if (selectedScheme != CompositionScheme.AUTO_SMART && selectedScheme != CompositionScheme.RULE_OF_THIRDS && selectedScheme != CompositionScheme.HALF_PORTRAIT) {
      return null
    }
    if (box.height >= threshold) return null
    val desiredScale = (targetHeight / box.height.coerceAtLeast(0.09f)).coerceIn(1.1f, 2.5f)
    val rawTarget = (currentZoomRatio * desiredScale).coerceIn(1.0f, minOf(3.2f, maxZoomRatio))
    val snapped = (rawTarget * 10f).roundToInt() / 10f
    return if (abs(snapped - currentZoomRatio) >= 0.22f) snapped else null
  }

  private fun computeAestheticScore(
    tilt: SensorTiltState,
    subject: DetectedSubject?,
    target: Pair<Float, Float>,
    alignmentQuality: Float,
    lighting: LightingStats,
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
    val lightPts = (11f - lumaPenalty + contrastBonus).coerceIn(4f, 15f)
    return (levelPts + steadyPts + alignPts + lightPts).roundToInt().coerceIn(48, 99)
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
