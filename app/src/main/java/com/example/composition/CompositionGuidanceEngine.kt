package com.example.composition

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Pure geometry, rule-of-thirds guidance, and portrait auto-zoom calculator. */
object CompositionGuidanceEngine {

  private val THIRDS_POINTS = listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.333f to 0.667f, 0.667f to 0.667f)

  fun evaluate(
    isEnabled: Boolean,
    tilt: SensorTiltState,
    subject: DetectedSubject?,
    isBackCamera: Boolean = true,
    currentZoomRatio: Float = 1.0f,
    maxZoomRatio: Float = 10.0f,
  ): CompositionUiState {
    if (!isEnabled) return CompositionUiState(isEnabled = false)

    val target = pickTargetPoint(tilt.mode, subject)
    val isPortrait = subject?.scene == CompositionSceneType.PORTRAIT
    if (!tilt.isSteady) {
      return CompositionUiState(true, tilt, subject, target, CompositionHintType.HOLD_STEADY, isPortrait, null, false)
    }

    if (subject == null) {
      val hint = when {
        tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
        tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.2f -> CompositionHintType.LEVEL_HORIZON
        else -> CompositionHintType.NONE
      }
      return CompositionUiState(true, tilt, null, target, hint, false, null, false)
    }

    val box = subject.box
    // Portrait Auto-Zoom: smoothly bring distant portraits (~box.height < 0.30) to prominent framing (~0.42)
    val suggestedZoom =
      if (isPortrait && isBackCamera && box.height < 0.30f) {
        val desiredScale = (0.42f / box.height.coerceAtLeast(0.09f)).coerceIn(1.1f, 2.5f)
        val rawTarget = (currentZoomRatio * desiredScale).coerceIn(1.0f, minOf(3.2f, maxZoomRatio))
        val snapped = (rawTarget * 10f).roundToInt() / 10f
        if (abs(snapped - currentZoomRatio) >= 0.22f) snapped else null
      } else {
        null
      }

    val minArea = if (isPortrait) 0.015f else 0.032f
    val dx = box.centerX - target.first
    val dy = box.centerY - target.second

    val hint = when {
      suggestedZoom != null -> CompositionHintType.PORTRAIT_ZOOMING
      tilt.mode == LevelMode.OVERHEAD && !tilt.isLeveled -> CompositionHintType.ALIGN_OVERHEAD
      tilt.mode == LevelMode.HORIZONTAL && abs(tilt.rollDegrees) > 3.5f -> CompositionHintType.LEVEL_HORIZON
      box.area < minArea -> CompositionHintType.MOVE_CLOSER
      box.area > 0.74f -> CompositionHintType.STEP_BACK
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

    val aligned = box.area in minArea..0.74f && abs(dx) <= 0.10f && abs(dy) <= 0.12f && suggestedZoom == null
    return CompositionUiState(
      isEnabled = true,
      tilt = tilt,
      primarySubject = subject,
      targetPoint = target,
      hint = hint,
      isPortraitModeActive = isPortrait,
      suggestedZoomRatio = suggestedZoom,
      isOptimalReady = tilt.isSteady && tilt.isLeveled && aligned,
    )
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
}
