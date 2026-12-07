package com.example.composition

import androidx.annotation.StringRes
import com.example.R

enum class CompositionSceneType(@StringRes val labelRes: Int) {
  GENERAL(R.string.comp_scene_general),
  PORTRAIT(R.string.comp_scene_portrait),
  PET(R.string.comp_scene_pet),
  ARCHITECTURE(R.string.comp_scene_architecture),
}

enum class LevelMode { HORIZONTAL, OVERHEAD }

enum class CompositionHintType(@StringRes val messageRes: Int?) {
  NONE(null),
  HOLD_STEADY(R.string.comp_hint_hold_steady),
  LEVEL_HORIZON(R.string.comp_hint_level_horizon),
  ALIGN_OVERHEAD(R.string.comp_hint_align_overhead),
  MOVE_LEFT(R.string.comp_hint_move_left),
  MOVE_RIGHT(R.string.comp_hint_move_right),
  MOVE_UP(R.string.comp_hint_move_up),
  MOVE_DOWN(R.string.comp_hint_move_down),
  MOVE_CLOSER(R.string.comp_hint_move_closer),
  STEP_BACK(R.string.comp_hint_step_back),
  PORTRAIT_ZOOMING(R.string.comp_hint_portrait_zooming),
  PORTRAIT_READY(R.string.comp_hint_portrait_ready),
  PET_READY(R.string.comp_hint_pet_ready),
  ARCH_READY(R.string.comp_hint_arch_ready),
  GOOD_COMPOSITION(R.string.comp_hint_good),
}

data class NormalizedRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val centerX: Float get() = (left + right) * 0.5f
  val centerY: Float get() = (top + bottom) * 0.5f
  val width: Float get() = (right - left).coerceAtLeast(0f)
  val height: Float get() = (bottom - top).coerceAtLeast(0f)
  val area: Float get() = width * height
}

data class FrameDimensions(val width: Int = 480, val height: Int = 640)

data class DetectedSubject(
  val box: NormalizedRect,
  val scene: CompositionSceneType,
  val confidence: Float,
  val frameDimensions: FrameDimensions,
)

data class SensorTiltState(
  val rollDegrees: Float = 0f,
  val pitchFromVerticalDegrees: Float = 0f,
  val overheadOffsetX: Float = 0f,
  val overheadOffsetY: Float = 0f,
  val shakeScore: Float = 0f,
  val mode: LevelMode = LevelMode.HORIZONTAL,
  val isLeveled: Boolean = false,
  val isSteady: Boolean = true,
)

data class CompositionUiState(
  val isEnabled: Boolean = false,
  val tilt: SensorTiltState = SensorTiltState(),
  val primarySubject: DetectedSubject? = null,
  val targetPoint: Pair<Float, Float> = 0.5f to 0.5f,
  val hint: CompositionHintType = CompositionHintType.NONE,
  val isPortraitModeActive: Boolean = false,
  val suggestedZoomRatio: Float? = null,
  val isOptimalReady: Boolean = false,
)
