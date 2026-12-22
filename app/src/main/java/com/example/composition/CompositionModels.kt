package com.example.composition

import androidx.annotation.StringRes
import com.example.R

enum class SceneMacroCategory(@StringRes val labelRes: Int) {
  PERSON(R.string.scene_macro_person),
  OBJECT(R.string.scene_macro_object),
  SCENERY(R.string.scene_macro_scenery),
}

enum class CompositionSceneType(@StringRes val labelRes: Int, val macro: SceneMacroCategory) {
  GENERAL(R.string.comp_scene_general, SceneMacroCategory.OBJECT),
  PORTRAIT(R.string.comp_scene_portrait, SceneMacroCategory.PERSON),
  PET(R.string.comp_scene_pet, SceneMacroCategory.OBJECT),
  ARCHITECTURE(R.string.comp_scene_architecture, SceneMacroCategory.SCENERY),
  LANDSCAPE(R.string.comp_scene_landscape, SceneMacroCategory.SCENERY),
}

enum class LevelMode { HORIZONTAL, OVERHEAD }

enum class CompositionScheme(@StringRes val labelRes: Int) {
  AUTO_SMART(R.string.comp_scheme_auto),
  RULE_OF_THIRDS(R.string.comp_scheme_thirds),
  HALF_PORTRAIT(R.string.comp_scheme_half_body),
  ENV_WIDE(R.string.comp_scheme_env_wide),
  CENTER_SYMMETRY(R.string.comp_scheme_center),
}

enum class SemanticDiagnosis(@StringRes val labelRes: Int) {
  CLEAR(R.string.sem_diag_clear),
  HEAD_DISTRACTION(R.string.sem_diag_head_pole),
  CROWDED_BG(R.string.sem_diag_crowded_bg),
  BACKLIT_PORTRAIT(R.string.sem_diag_backlit),
  WIDE_EDGE_DISTORTION(R.string.sem_diag_edge_stretch),
  SCENIC_WIDE(R.string.sem_diag_scenic_wide),
  TABLETOP_STILL(R.string.sem_diag_tabletop),
}

enum class DirectorCueType(@StringRes val messageRes: Int?) {
  NONE(null),
  CHIN_RIGHT_10(R.string.dir_chin_right),
  CHIN_LEFT_10(R.string.dir_chin_left),
  SMILE_NATURAL(R.string.dir_smile_natural),
  TILT_SOFTEN(R.string.dir_tilt_soften),
  BEST_TAKE_LOCKED(R.string.dir_best_take_locked),
}

enum class HeightDeltaHint { NONE, LOWER_20CM, RAISE_SLIGHT }

enum class GuidanceStage(val stepIndex: Int, @StringRes val labelRes: Int) {
  LOCKING(0, R.string.stage_locking),
  DISTANCE(1, R.string.stage_distance),
  HEIGHT(2, R.string.stage_height),
  ANGLE(3, R.string.stage_angle),
  POSE(4, R.string.stage_pose),
}

enum class HeightCue(@StringRes val labelRes: Int) {
  LOW_ANGLE(R.string.height_cue_low_angle),
  WAIST(R.string.height_cue_waist),
  CHEST(R.string.height_cue_chest),
  EYE(R.string.height_cue_eye),
  LEVEL(R.string.height_cue_level),
}

data class GuidedStepState(
  val stage: GuidanceStage = GuidanceStage.LOCKING,
  val estimatedMeters: Float = 2.0f,
  val targetMeters: Float = 1.8f,
  val distanceProgress: Float = 0.5f,
  val distanceOk: Boolean = false,
  val currentPitchDeg: Float = 0f,
  val targetHeightCue: HeightCue = HeightCue.CHEST,
  val heightDeltaNorm: Float = 0f,
  val phoneHeightCmDelta: Int = 0,
  val isPhoneHeightMoving: Boolean = false,
  val heightOk: Boolean = false,
  val angleOk: Boolean = false,
  val poseOk: Boolean = false,
  val activePoseTipIndex: Int = 0,
  val showPoseSheet: Boolean = false,
)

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
  LOWER_ANGLE(R.string.comp_hint_lower_angle, R.string.comp_hint_lower_angle),
  RAISE_ANGLE(R.string.comp_hint_raise_angle, R.string.comp_hint_raise_angle),
  STEP_LEFT_CLEAR(R.string.comp_hint_clear_left, R.string.comp_hint_clear_left),
  STEP_RIGHT_CLEAR(R.string.comp_hint_clear_right, R.string.comp_hint_clear_right),
  TELE_CLEAR_SWITCH(R.string.comp_hint_tele_switch, null),
  AR_LOCKED(R.string.comp_hint_ar_locked, R.string.voice_ar_locked),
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

/** Monocular background-clutter, head-distraction, VIO parallax, and backlight depth proxy. */
data class DepthClutterMap(
  val lighting: LightingStats = LightingStats(),
  val bgClutterLeft: Float = 0.1f,
  val bgClutterRight: Float = 0.1f,
  val headRegionClutter: Float = 0.1f,
  val centerFocusScore: Float = 0.5f,
  val isBacklit: Boolean = false,
  val clearSideDirection: Int = 0, // -1 = step left, +1 = step right, 0 = clear
  val parallaxSeparation: Float = 0f,
  val vioPullX: Float = 0f,
  val vioPullY: Float = 0f,
  val structuralLineScore: Float = 0f,
  val perspectiveConvergence: Float = 0f,
  val coherentTextureDensity: Float = 0.5f,
  val isLowLightOrLowContrast: Boolean = false,
)

data class FaceExpressionState(
  val eulerY: Float = 0f,
  val eulerZ: Float = 0f,
  val smilingProb: Float = 0.5f,
  val eyesOpenProb: Float = 0.9f,
  val isNaturalPeak: Boolean = false,
)

data class DetectedSubject(
  val box: NormalizedRect,
  val scene: CompositionSceneType,
  val confidence: Float,
  val frameDimensions: FrameDimensions,
  val lighting: LightingStats = LightingStats(),
  val depthClutter: DepthClutterMap = DepthClutterMap(lighting = lighting),
  val expression: FaceExpressionState? = null,
  val shoulderTiltDeg: Float? = null,
  val trackingId: Int? = null,
  val isSubjectLocked: Boolean = false,
  val faceNormHeight: Float? = null,
)

data class CompositionPlan(
  val scheme: CompositionScheme,
  @StringRes val labelRes: Int,
  val targetPoint: Pair<Float, Float>,
  val targetBox: NormalizedRect,
  val recommendedZoom: Float? = null,
  val isRecommended: Boolean = false,
)

data class SemanticDirective(
  val diagnosis: SemanticDiagnosis = SemanticDiagnosis.CLEAR,
  val recommendedZoom: Float? = null,
  val shiftX: Float = 0f, // -left .. +right normalized AR nudge
  val shiftY: Float = 0f, // -up .. +down normalized AR nudge
  val depthZ: Float = 0f, // -step back .. +move closer
  val heightHint: HeightDeltaHint = HeightDeltaHint.NONE,
  val directorCue: DirectorCueType = DirectorCueType.NONE,
  val usedOnDeviceVlm: Boolean = false,
  val vlmSummary: String? = null,
)

/** 6-DoF AR Reticle offset relative to screen center (0,0 = center dot inside target ring). */
data class ArTargetState(
  val offsetX: Float = 0f, // -0.45..+0.45 normalized screen offset
  val offsetY: Float = 0f,
  val depthRingDelta: Float = 0f, // -1..+1 controls outer depth arc
  val distanceToLock: Float = 0f,
  val isLocked: Boolean = false,
)

data class SensorTiltState(
  val rollDegrees: Float = 0f,
  val pitchFromVerticalDegrees: Float = 0f,
  val yawDegrees: Float = 0f,
  val overheadOffsetX: Float = 0f,
  val overheadOffsetY: Float = 0f,
  val relShiftX: Float = 0f,
  val relShiftY: Float = 0f,
  val relShiftZ: Float = 0f,
  val verticalVelocityMps: Float = 0f,
  val verticalOffsetCm: Float = 0f,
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
  val arTarget: ArTargetState = ArTargetState(),
  val semanticDirective: SemanticDirective = SemanticDirective(),
  val hint: CompositionHintType = CompositionHintType.NONE,
  val isPortraitModeActive: Boolean = false,
  val isSubjectLocked: Boolean = false,
  val isAcquiringScene: Boolean = false,
  val isLensTransitioning: Boolean = false,
  val suggestedZoomRatio: Float? = null,
  val pendingZoomTargetRatio: Float? = null,
  val pendingZoomFrameBox: NormalizedRect? = null,
  val pendingZoomIsPullOut: Boolean = false,
  val isBacklitFlashActive: Boolean = false,
  val isFlashDistanceOptimal: Boolean = false,
  @StringRes val flashDistanceTipRes: Int? = null,
  val isReticleHardLocked: Boolean = false,
  val isOptimalReady: Boolean = false,
  val isBestTakeReady: Boolean = false,
  val bestTakeProgress: Float = 0f,
  val aestheticScore: Int = 0,
  val selectedScheme: CompositionScheme = CompositionScheme.AUTO_SMART,
  val availablePlans: List<CompositionPlan> = emptyList(),
  val activePlan: CompositionPlan? = null,
  val autoLensEnabled: Boolean = true,
  val autoBestTakeEnabled: Boolean = false,
  val isVoiceEnabled: Boolean = false,
  val guided: GuidedStepState = GuidedStepState(),
)
