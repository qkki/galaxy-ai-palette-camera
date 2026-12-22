package com.example.composition

import com.example.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 6-DoF AR Reticle calculator with:
 * - World-locked 1:1 visual servoing + Gyroscope angular dead-reckoning
 * - Committed target anchor (no mid-pan rule-of-thirds flipping)
 * - Schmitt Trigger Lock Hysteresis (enter <=0.075, exit >0.125) with magnetic snap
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
    minZoomRatio: Float = 0.6f,
    selectedScheme: CompositionScheme = CompositionScheme.AUTO_SMART,
    semanticDirective: SemanticDirective = SemanticDirective(),
    lighting: LightingStats = subject?.lighting ?: LightingStats(),
    autoLensEnabled: Boolean = true,
    autoBestTakeEnabled: Boolean = true,
    isVoiceEnabled: Boolean = false,
    committedTargetOverride: Pair<Float, Float>? = null,
    gyroOffsetX: Float = 0f,
    gyroOffsetY: Float = 0f,
    previousLocked: Boolean = false,
    isAcquiringScene: Boolean = false,
    isLensTransitioning: Boolean = false,
  ): CompositionUiState {
    if (!isEnabled) return CompositionUiState(isEnabled = false)

    if (isLensTransitioning) {
      return CompositionUiState(
        isEnabled = true,
        tilt = tilt,
        primarySubject = if (previousLocked) subject else null,
        arTarget = ArTargetState(offsetX = 0f, offsetY = 0f, isLocked = previousLocked),
        isSubjectLocked = previousLocked,
        isReticleHardLocked = previousLocked,
        isAcquiringScene = false,
        isLensTransitioning = true,
        isOptimalReady = false,
        isBestTakeReady = false,
        bestTakeProgress = 0f,
        aestheticScore = 75,
        selectedScheme = selectedScheme,
        autoLensEnabled = autoLensEnabled,
        autoBestTakeEnabled = autoBestTakeEnabled,
        isVoiceEnabled = isVoiceEnabled,
      )
    }

    val plans = buildPlans(tilt.mode, subject, isBackCamera, currentZoomRatio, maxZoomRatio, semanticDirective, committedTargetOverride)
    val resolvedPlan = resolvePlan(plans, selectedScheme)
    val clutter = subject?.depthClutter ?: DepthClutterMap(lighting = lighting)
    val baseTarget = committedTargetOverride ?: resolvedPlan.targetPoint
    val gradSol = AestheticGradientOptimizer.solveOptimalViewpoint(
      subject = subject,
      baseTarget = baseTarget,
      tilt = tilt,
      clutter = clutter,
      directive = semanticDirective,
      currentZoom = currentZoomRatio,
      maxZoom = maxZoomRatio,
    )
    val target = gradSol.optimalTargetX to gradSol.optimalTargetY
    val targetBox = resolvedPlan.targetBox
    val isPortrait = subject?.scene == CompositionSceneType.PORTRAIT
    val isLockedSubj = subject?.isSubjectLocked == true

    // Only interrupt lock for severe shake (>1.65f), preventing single-frame tremor from breaking lock
    if (!tilt.isSteady && (!previousLocked || tilt.shakeScore >= 1.65f)) {
      val ar = computeArTarget(subject, tilt, semanticDirective, gradSol, gyroOffsetX, gyroOffsetY, previousLocked = false)
      val score = computeAestheticScore(tilt, subject, 0.25f, lighting, semanticDirective, gradSol.fieldScore)
      return CompositionUiState(
        isEnabled = true, tilt = tilt, primarySubject = subject, targetPoint = target, targetBox = targetBox,
        arTarget = ar.copy(isLocked = false), semanticDirective = semanticDirective,
        hint = CompositionHintType.HOLD_STEADY, isPortraitModeActive = isPortrait,
        isSubjectLocked = isLockedSubj, isAcquiringScene = false, isLensTransitioning = false,
        suggestedZoomRatio = null, isOptimalReady = false, isBestTakeReady = false,
        aestheticScore = score, selectedScheme = selectedScheme,
        availablePlans = plans, activePlan = resolvedPlan, autoLensEnabled = autoLensEnabled,
        autoBestTakeEnabled = autoBestTakeEnabled, isVoiceEnabled = isVoiceEnabled,
      )
    }

    if (subject == null) {
      val ar = computeArTarget(null, tilt, semanticDirective, gradSol, 0f, 0f, previousLocked)
      val hint = when {
        tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
        tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.2f -> CompositionHintType.LEVEL_HORIZON
        semanticDirective.heightHint == HeightDeltaHint.LOWER_20CM -> CompositionHintType.LOWER_ANGLE
        ar.isLocked -> CompositionHintType.AR_LOCKED
        else -> CompositionHintType.NONE
      }
      val score = computeAestheticScore(tilt, null, 0.65f, lighting, semanticDirective, gradSol.fieldScore)
      return CompositionUiState(
        isEnabled = true, tilt = tilt, primarySubject = null, targetPoint = target, targetBox = targetBox,
        arTarget = ar, semanticDirective = semanticDirective, hint = hint,
        isPortraitModeActive = false, isSubjectLocked = false, isAcquiringScene = isAcquiringScene,
        suggestedZoomRatio = if (autoLensEnabled) gradSol.recommendedLensRatio else null,
        isOptimalReady = false, isBestTakeReady = false, aestheticScore = score, selectedScheme = selectedScheme,
        availablePlans = plans, activePlan = resolvedPlan, autoLensEnabled = autoLensEnabled,
        autoBestTakeEnabled = autoBestTakeEnabled, isVoiceEnabled = isVoiceEnabled,
      )
    }

    val box = subject.box
    val schemeZoom = computeSuggestedZoom(
      selectedScheme = selectedScheme,
      activePlan = resolvedPlan,
      scene = subject.scene,
      isBackCamera = isBackCamera,
      box = box,
      currentZoomRatio = currentZoomRatio,
      minZoomRatio = minZoomRatio,
      maxZoomRatio = maxZoomRatio,
    )
    val suggestedZoom = if (!autoLensEnabled) null else when {
      schemeZoom != null && schemeZoom < currentZoomRatio - 0.15f -> schemeZoom
      semanticDirective.recommendedZoom != null && abs(semanticDirective.recommendedZoom - currentZoomRatio) >= 0.22f ->
        semanticDirective.recommendedZoom.coerceIn(minZoomRatio, maxZoomRatio)
      else -> gradSol.recommendedLensRatio ?: schemeZoom
    }

    val minArea = when (resolvedPlan.scheme) {
      CompositionScheme.ENV_WIDE -> 0.010f
      CompositionScheme.HALF_PORTRAIT -> 0.055f
      else -> if (isPortrait) 0.015f else 0.032f
    }
    val maxArea = if (resolvedPlan.scheme == CompositionScheme.ENV_WIDE) 0.45f else 0.78f
    val dx = box.centerX - target.first
    val dy = box.centerY - target.second
    val ar = computeArTarget(subject, tilt, semanticDirective, gradSol, gyroOffsetX, gyroOffsetY, previousLocked)

    val hint = when {
      suggestedZoom != null && (semanticDirective.recommendedZoom != null || gradSol.recommendedLensRatio != null) && suggestedZoom >= 2.8f ->
        CompositionHintType.TELE_CLEAR_SWITCH
      suggestedZoom != null -> CompositionHintType.PORTRAIT_ZOOMING
      tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
      tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.5f -> CompositionHintType.LEVEL_HORIZON
      semanticDirective.diagnosis == SemanticDiagnosis.HEAD_DISTRACTION && semanticDirective.shiftX < -0.02f -> CompositionHintType.STEP_LEFT_CLEAR
      semanticDirective.diagnosis == SemanticDiagnosis.HEAD_DISTRACTION && semanticDirective.shiftX > 0.02f -> CompositionHintType.STEP_RIGHT_CLEAR
      semanticDirective.heightHint == HeightDeltaHint.LOWER_20CM && dy > 0.06f -> CompositionHintType.LOWER_ANGLE
      box.area < minArea -> CompositionHintType.MOVE_CLOSER
      box.area > maxArea -> CompositionHintType.STEP_BACK
      ar.isLocked -> when (subject.scene) {
        CompositionSceneType.PORTRAIT -> CompositionHintType.PORTRAIT_READY
        CompositionSceneType.PET -> CompositionHintType.PET_READY
        CompositionSceneType.ARCHITECTURE -> CompositionHintType.ARCH_READY
        CompositionSceneType.LANDSCAPE, CompositionSceneType.GENERAL -> CompositionHintType.GOOD_COMPOSITION
      }
      dx < -0.10f -> CompositionHintType.MOVE_LEFT
      dx > 0.10f -> CompositionHintType.MOVE_RIGHT
      dy < -0.12f -> CompositionHintType.MOVE_UP
      dy > 0.12f -> CompositionHintType.MOVE_DOWN
      else -> when (subject.scene) {
        CompositionSceneType.PORTRAIT -> CompositionHintType.PORTRAIT_READY
        CompositionSceneType.PET -> CompositionHintType.PET_READY
        CompositionSceneType.ARCHITECTURE -> CompositionHintType.ARCH_READY
        CompositionSceneType.LANDSCAPE, CompositionSceneType.GENERAL -> CompositionHintType.GOOD_COMPOSITION
      }
    }

    val aligned = box.area in minArea..maxArea && (ar.isLocked || (abs(dx) <= 0.11f && abs(dy) <= 0.12f)) && suggestedZoom == null
    val optimal = ar.isLocked && aligned && tilt.shakeScore < 1.55f && (tilt.isLeveled || previousLocked)
    val naturalExprOk = !isPortrait || subject.expression?.isNaturalPeak != false
    val bestTake = optimal && autoBestTakeEnabled && naturalExprOk
    val distNorm = (hypot(dx.toDouble(), dy.toDouble()).toFloat() / 0.45f).coerceIn(0f, 1f)
    val score = computeAestheticScore(tilt, subject, 1f - distNorm, lighting, semanticDirective, gradSol.fieldScore)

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
      isSubjectLocked = isLockedSubj,
      isAcquiringScene = isAcquiringScene,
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
   * Computes 1:1 world-anchored AR Reticle offset relative to screen center:
   * - Fuses IBVS visual error (subject - optimalTarget) with live gyroscope angular delta
   * - Dual-threshold Schmitt Trigger Hysteresis: strict enter (dist <= 0.072, roll <= 3.0 deg),
   *   wide exit (dist <= 0.145, roll <= 6.5 deg) so hand micro-jitter never flickers lock!
   */
  private fun computeArTarget(
    subject: DetectedSubject?,
    tilt: SensorTiltState,
    directive: SemanticDirective,
    gradSol: AestheticGradientOptimizer.GradientSolution,
    gyroOffsetX: Float,
    gyroOffsetY: Float,
    previousLocked: Boolean,
  ): ArTargetState {
    val pitchError = ((tilt.pitchFromVerticalDegrees - if (directive.heightHint == HeightDeltaHint.LOWER_20CM) 4f else 0f) / 48f).coerceIn(-0.18f, 0.18f)
    val rawX = if (subject != null) (gradSol.gradientStepX + gyroOffsetX).coerceIn(-0.44f, 0.44f) else gradSol.gradientStepX.coerceIn(-0.34f, 0.34f)
    val rawY = if (subject != null) (gradSol.gradientStepY + gyroOffsetY).coerceIn(-0.44f, 0.44f) else (pitchError + gradSol.gradientStepY).coerceIn(-0.34f, 0.34f)
    val dist = hypot(rawX.toDouble(), rawY.toDouble()).toFloat()

    val enterDist = 0.072f
    val exitDist = 0.145f
    val rollCap = if (previousLocked) 6.5f else 3.0f
    val levelOk = tilt.mode == LevelMode.OVERHEAD || abs(tilt.rollDegrees) <= rollCap
    val steadyOk = if (previousLocked) tilt.shakeScore < 1.65f else tilt.isSteady
    val locked = if (previousLocked) {
      dist <= exitDist && steadyOk && levelOk
    } else {
      dist <= enterDist && steadyOk && levelOk
    }

    return ArTargetState(
      offsetX = if (locked) 0f else rawX,
      offsetY = if (locked) 0f else rawY,
      depthRingDelta = gradSol.depthDelta,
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
    committedTargetOverride: Pair<Float, Float>? = null,
  ): List<CompositionPlan> {
    if (mode == LevelMode.OVERHEAD) {
      return listOf(
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.46f, 0.46f), isRecommended = true),
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, 0.333f to 0.333f, rectAround(0.333f, 0.333f, 0.38f, 0.38f)),
      )
    }

    val scene = subject?.scene ?: CompositionSceneType.GENERAL
    val nearestThird = committedTargetOverride ?: pickTargetPoint(mode, subject)
    val portraitRecZoom = directive.recommendedZoom ?: if (isBackCamera && subject != null && subject.box.height < 0.30f) {
      val s = (0.42f / subject.box.height.coerceAtLeast(0.09f)).coerceIn(1.1f, 2.5f)
      ((currentZoomRatio * s).coerceIn(1.0f, minOf(3.2f, maxZoomRatio)) * 10f).roundToInt() / 10f
    } else null

    return when (scene) {
      CompositionSceneType.PORTRAIT -> listOf(
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second + 0.04f, 0.34f, 0.46f), portraitRecZoom, isRecommended = directive.diagnosis != SemanticDiagnosis.SCENIC_WIDE),
        CompositionPlan(CompositionScheme.HALF_PORTRAIT, R.string.comp_scheme_half_body, 0.5f to 0.36f, rectAround(0.5f, 0.42f, 0.46f, 0.62f), if (isBackCamera) minOf(3.0f, maxZoomRatio) else null, isRecommended = directive.diagnosis == SemanticDiagnosis.CROWDED_BG),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, committedTargetOverride ?: if ((subject?.box?.centerX ?: 0.5f) < 0.5f) 0.333f to 0.55f else 0.667f to 0.55f, rectAround(if ((subject?.box?.centerX ?: 0.5f) < 0.5f) 0.333f else 0.667f, 0.56f, 0.24f, 0.34f), 1.0f, isRecommended = directive.diagnosis == SemanticDiagnosis.SCENIC_WIDE),
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.38f, rectAround(0.5f, 0.44f, 0.40f, 0.52f)),
      )
      CompositionSceneType.ARCHITECTURE -> listOf(
        CompositionPlan(CompositionScheme.CENTER_SYMMETRY, R.string.comp_scheme_center, 0.5f to 0.5f, rectAround(0.5f, 0.5f, 0.62f, 0.66f), isRecommended = true),
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, nearestThird, rectAround(nearestThird.first, nearestThird.second, 0.48f, 0.54f)),
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, 0.5f to 0.58f, rectAround(0.5f, 0.58f, 0.44f, 0.48f), 0.6f),
      )
      CompositionSceneType.LANDSCAPE -> listOf(
        CompositionPlan(CompositionScheme.ENV_WIDE, R.string.comp_scheme_env_wide, 0.5f to 0.38f, rectAround(0.5f, 0.5f, 0.68f, 0.52f), isRecommended = true),
        CompositionPlan(CompositionScheme.RULE_OF_THIRDS, R.string.comp_scheme_thirds, 0.5f to 0.333f, rectAround(0.5f, 0.48f, 0.64f, 0.54f)),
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

  fun computeZoomPreviewFrameBox(
    subject: DetectedSubject?,
    currentZoom: Float,
    targetZoom: Float,
    targetPoint: Pair<Float, Float>,
  ): NormalizedRect {
    val safeCur = currentZoom.coerceAtLeast(0.5f)
    val safeTgt = targetZoom.coerceAtLeast(0.5f)
    val cx = subject?.box?.centerX ?: targetPoint.first
    val cy = subject?.box?.centerY ?: targetPoint.second
    return if (safeTgt > safeCur) {
      // Zooming IN: draw green wireframe showing the exact cropped area that will fill the frame
      val scale = (safeCur / safeTgt).coerceIn(0.24f, 0.90f)
      val w = (scale * 0.94f).coerceIn(0.24f, 0.92f)
      val h = (scale * 0.94f).coerceIn(0.24f, 0.92f)
      val left = (cx - w * 0.5f).coerceIn(0.04f, 1f - 0.04f - w)
      val top = (cy - h * 0.5f).coerceIn(0.06f, 1f - 0.06f - h)
      NormalizedRect(left, top, left + w, top + h)
    } else {
      // Zooming OUT (pull-back): draw outer green expansion frame representing wider breathing room
      val pad = 0.04f
      val subjBox = subject?.box
      if (subjBox != null) {
        NormalizedRect(
          left = (minOf(subjBox.left, 0.14f) - pad).coerceIn(0.04f, 0.20f),
          top = (minOf(subjBox.top, 0.16f) - pad).coerceIn(0.06f, 0.22f),
          right = (maxOf(subjBox.right, 0.86f) + pad).coerceIn(0.80f, 0.96f),
          bottom = (maxOf(subjBox.bottom, 0.84f) + pad).coerceIn(0.78f, 0.94f),
        )
      } else {
        NormalizedRect(0.05f, 0.08f, 0.95f, 0.92f)
      }
    }
  }

  private fun computeSuggestedZoom(
    selectedScheme: CompositionScheme,
    activePlan: CompositionPlan,
    scene: CompositionSceneType,
    isBackCamera: Boolean,
    box: NormalizedRect,
    currentZoomRatio: Float,
    minZoomRatio: Float,
    maxZoomRatio: Float,
  ): Float? {
    if (!isBackCamera) return null
    val safeMin = minZoomRatio.coerceIn(0.5f, 1.0f)
    val isClipped = box.top < 0.05f || box.bottom > 0.96f || box.left < 0.05f || box.right > 0.96f
    val isPortrait = scene == CompositionSceneType.PORTRAIT

    // 1. Pull-back (zoom OUT) when subject/scene is too close or clipped at the edges
    val tooClose = when (scene) {
      CompositionSceneType.PORTRAIT -> box.height > 0.72f || (isClipped && box.height > 0.56f)
      CompositionSceneType.ARCHITECTURE, CompositionSceneType.LANDSCAPE -> isClipped || box.area > 0.68f
      CompositionSceneType.PET, CompositionSceneType.GENERAL -> box.area > 0.58f || (isClipped && box.area > 0.44f)
    }
    if (tooClose && currentZoomRatio > safeMin + 0.15f) {
      val desiredScale = when {
        isPortrait -> (0.50f / box.height.coerceAtLeast(0.52f)).coerceIn(0.45f, 0.85f)
        else -> 0.65f
      }
      val rawOut = (currentZoomRatio * desiredScale).coerceIn(safeMin, maxZoomRatio)
      val snappedOut = when {
        currentZoomRatio > 1.35f && rawOut in 0.85f..1.25f -> 1.0f
        rawOut <= 0.82f -> safeMin
        else -> (rawOut * 10f).roundToInt() / 10f
      }
      if (currentZoomRatio - snappedOut >= 0.20f) return snappedOut
    }

    // 2. Zoom IN for distant portraits (preserving existing portrait framing logic)
    if (!isPortrait) return null
    val targetHeight = when (activePlan.scheme) {
      CompositionScheme.HALF_PORTRAIT -> 0.56f
      CompositionScheme.ENV_WIDE -> return null
      else -> 0.42f
    }
    val threshold = if (activePlan.scheme == CompositionScheme.HALF_PORTRAIT) 0.42f else 0.30f
    if (selectedScheme != CompositionScheme.AUTO_SMART && selectedScheme != CompositionScheme.RULE_OF_THIRDS && selectedScheme != CompositionScheme.HALF_PORTRAIT) return null
    if (box.height >= threshold) return null
    val desiredScale = (targetHeight / box.height.coerceAtLeast(0.09f)).coerceIn(1.1f, 2.5f)
    val rawTarget = (currentZoomRatio * desiredScale).coerceIn(safeMin, minOf(3.2f, maxZoomRatio))
    val snapped = (rawTarget * 10f).roundToInt() / 10f
    return if (abs(snapped - currentZoomRatio) >= 0.22f) snapped else null
  }

  private fun computeAestheticScore(
    tilt: SensorTiltState,
    subject: DetectedSubject?,
    alignmentQuality: Float,
    lighting: LightingStats,
    directive: SemanticDirective,
    fieldScore: Int = 80,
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
    val base = (levelPts + steadyPts + alignPts + lightPts - clutterPenalty)
    return ((base * 0.65f + fieldScore * 0.35f)).roundToInt().coerceIn(45, 99)
  }

  fun pickTargetPoint(mode: LevelMode, subject: DetectedSubject?): Pair<Float, Float> {
    if (mode == LevelMode.OVERHEAD || subject == null) return 0.5f to 0.5f
    val pool = when (subject.scene) {
      CompositionSceneType.PORTRAIT -> listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.5f to 0.333f)
      CompositionSceneType.ARCHITECTURE -> listOf(0.5f to 0.5f, 0.333f to 0.5f, 0.667f to 0.5f)
      CompositionSceneType.LANDSCAPE -> listOf(0.5f to 0.38f, 0.5f to 0.5f)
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
