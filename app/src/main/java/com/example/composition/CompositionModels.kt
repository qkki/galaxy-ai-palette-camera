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

enum class CompositionScheme(@StringRes val labelRes: Int) {
  AUTO_SMART(R.string.comp_scheme_auto),
  RULE_OF_THIRDS(R.string.comp_scheme_thirds),
  HALF_PORTRAIT(R.string.comp_scheme_half_body),
  ENV_WIDE(R.string.comp_scheme_env_wide),
  CENTER_SYMMETRY(R.string.comp_scheme_center),
}

enum class PoseTemplate(@StringRes val labelRes: Int) {
  NONE(R.string.comp_pose_none),
  SOLO_STANDING(R.string.comp_pose_solo_stand),
  HALF_BODY_CHIC(R.string.comp_pose_half_body),
  WALKING_CANDID(R.string.comp_pose_walk),
  COUPLE_COZY(R.string.comp_pose_couple),
  BESTIES_DUO(R.string.comp_pose_duo),
}

enum class CompositionHintType(@StringRes val messageRes: Int?, @StringRes val voiceRes: Int? = null) {
  NONE(null, null),
  HOLD_STEADY(R.string.comp_hint_hold_steady, R.string.voice_hold_steady),
  LEVEL_HORIZON(R.string.comp_hint_level_horizon, R.string.voice_level_horizon),
  ALIGN_OVERHEAD(R.string.comp_hint_align_overhead, R.string.voice_align_overhead),
  MOVE_LEFT(R.string.comp_hint_move_left, R.string.voice_move_left),
  MOVE_RIGHT(R.string.comp_hint_move_right, R.string.voice_move_right),
  MOVE_UP(R.string.comp_hint_move_up, R.string.voice_move_up),
  MOVE_DOWN(R.string.comp_hint_move_down, R.string.voice_move_down),
  MOVE_CLOSER(R.string.comp_hint_move_closer, R.string.voice_move_closer),
  STEP_BACK(R.string.comp_hint_step_back, R.string.voice_step_back),
  PORTRAIT_ZOOMING(R.string.comp_hint_portrait_zooming, null),
  PORTRAIT_READY(R.string.comp_hint_portrait_ready, R.string.voice_ready),
  PET_READY(R.string.comp_hint_pet_ready, R.string.voice_ready),
  ARCH_READY(R.string.comp_hint_arch_ready, R.string.voice_ready),
  GOOD_COMPOSITION(R.string.comp_hint_good, R.string.voice_ready),
}

data class NormalizedRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val centerX: Float get() = (left + right) * 0.5f
  val centerY: Float get() = (top + bottom) * 0.5f
  val width: Float get() = (right - left).coerceAtLeast(0f)
  val height: Float get() = (bottom - top).coerceAtLeast(0f)
  val area: Float get() = width * height
}

data class FrameDimensions(val width: Int = 480, val height: Int = 640)

data class LightingStats(val lumaMean: Float = 0.5f, val lumaContrast: Float = 0.22f)

data class DetectedSubject(
  val box: NormalizedRect,
  val scene: CompositionSceneType,
  val confidence: Float,
  val frameDimensions: FrameDimensions,
  val lighting: LightingStats = LightingStats(),
)

data class CompositionPlan(
  val scheme: CompositionScheme,
  @StringRes val labelRes: Int,
  val targetPoint: Pair<Float, Float>,
  val targetBox: NormalizedRect,
  val recommendedZoom: Float? = null,
  val isRecommended: Boolean = false,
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
  val targetBox: NormalizedRect? = null,
  val hint: CompositionHintType = CompositionHintType.NONE,
  val isPortraitModeActive: Boolean = false,
  val suggestedZoomRatio: Float? = null,
  val isOptimalReady: Boolean = false,
  val aestheticScore: Int = 0,
  val selectedScheme: CompositionScheme = CompositionScheme.AUTO_SMART,
  val availablePlans: List<CompositionPlan> = emptyList(),
  val activePlan: CompositionPlan? = null,
  val activePose: PoseTemplate = PoseTemplate.NONE,
  val isPoseMirrored: Boolean = false,
  val isPoseSelectorOpen: Boolean = false,
  val isVoiceEnabled: Boolean = false,
)
