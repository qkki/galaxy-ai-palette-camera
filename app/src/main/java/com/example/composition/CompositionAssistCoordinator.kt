package com.example.composition

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Decoupled 4-Step Guided AI Composition Coordinator:
 * - Stages: LOCKING -> (1) DISTANCE -> (2) HEIGHT -> (3) ANGLE -> (4) POSE
 * - Immediate hard reticle lock on subject recognition; strictly frozen before & during focal switches
 * - Two-phase auto-zoom: displays green wireframe framing box (680ms) before executing zoom-in or pull-back zoom-out
 * - Backlight auto-flash with hysteresis and 0.8-2.5m effective distance prompts
 * - Immediate stop + voice silence when album opens or host pauses
 */
class CompositionAssistController(
  appContext: Context,
  private val onLevelAchievedHaptic: () -> Unit,
  private val onAutoPortraitZoom: (Float) -> Unit,
  private val onBestTakeAutoCapture: () -> Unit,
  private val onAutoEnableFlash: (Boolean) -> Unit = {},
) {
  private var isEnabled = false
  private var isBackCamera = true
  private var currentZoom = 1.0f
  private var minZoom = 0.6f
  private var maxZoom = 10.0f
  private var lastSyncedZoom = 1.0f

  private var selectedScheme = CompositionScheme.AUTO_SMART
  private var autoLensEnabled = true
  private var autoBestTakeEnabled = false
  private var isVoiceEnabled = false

  private var latestTilt = SensorTiltState()
  private var latestSubject: DetectedSubject? = null
  private var isAcquiringScene = false
  private var latestClutter = DepthClutterMap()
  private var latestLabels: Set<String> = emptySet()
  private var latestDirective = SemanticDirective()

  // 4-step workflow tracking state
  private var currentStage = GuidanceStage.LOCKING
  private var distanceEnteredAtMs = 0L
  private var distanceOkSinceMs = 0L
  private var heightOkSinceMs = 0L
  private var angleOkSinceMs = 0L
  private var activePoseTipIdx = 0
  private var showPoseSheet = false

  // Gyro angular compensation snapshot
  private var visionYawDeg = 0f
  private var visionPitchDeg = 0f
  private var visionTimestampMs = 0L
  private var visionSnapshotValid = false

  // Anchor pose captured when subject lock engages
  private var lockAnchorYawDeg = 0f
  private var lockAnchorPitchDeg = 0f
  private var lockAnchorValid = false

  // Committed target point while subject stays locked
  private var committedTarget: Pair<Float, Float>? = null

  // World-locked AR goal pose in IMU degrees (prevents target circle from chasing user's pan)
  private var arGoalInitialized = false
  private var goalYawDeg = 0f
  private var goalPitchDeg = 0f
  private var lastMatchedVisionMs = 0L

  // Speed-adaptive AR reticle, roll, distance, height & score filters
  private var filteredOx = 0f
  private var filteredOy = 0f
  private var filteredRoll = 0f
  private var filteredScore = 75f
  private var filteredMeters = 2.0f
  private var filteredHeightDelta = 0f
  private var hasFilteredPose = false

  // Minimum Lock Hold & Hint Dwell Gates
  private var lockEnteredAtMs = 0L
  private var wasOptimalReady = false
  private var stableHint = CompositionHintType.NONE
  private var hintCommittedAtMs = 0L
  private var candidateHint = CompositionHintType.NONE
  private var candidateHintSinceMs = 0L

  private var stableDiagnosis = SemanticDiagnosis.CLEAR
  private var candidateDiagnosis = SemanticDiagnosis.CLEAR
  private var candidateDiagnosisSinceMs = 0L

  private var wasLocked = false
  private var reticleHardLocked = false
  private var lastHapticMs = 0L
  private var manualZoomCooldownUntilMs = 0L
  private var lensSwitchGuardUntilMs = 0L
  private var expectedAutoZoomRatio: Float? = null
  private var expectedAutoZoomUntilMs = 0L
  private var lastAutoZoomMs = 0L
  private var pendingZoomTargetRatio: Float? = null
  private var pendingZoomFrameBox: NormalizedRect? = null
  private var pendingZoomStartMs = 0L
  private var portraitOrSemanticHits = 0
  private var backlitHits = 0
  private var clearLightHits = 0
  private var autoFlashEnabledByAi = false
  private var bestTakeHoldStartMs = 0L
  private var bestTakeBufferMissSinceMs = 0L
  private var lastAutoCaptureMs = 0L

  private var deviceSurfaceRotation = android.view.Surface.ROTATION_0
  private val mainHandler = Handler(Looper.getMainLooper())
  private val zoomCommitRunnable = Runnable {
    if (isEnabled && pendingZoomTargetRatio != null) {
      maybeAdvanceAutoZoom(SystemClock.elapsedRealtime())
    }
  }

  private val voiceCoach = VoiceCompositionCoach(appContext)
  private val semanticBrain = SemanticSceneBrain()

  var uiState by mutableStateOf(CompositionUiState(isEnabled = false))
    private set

  private val sensorTracker =
    OrientationSensorTracker(appContext, targetRotationProvider = { deviceSurfaceRotation }) { tilt ->
      if (!isEnabled) return@OrientationSensorTracker
      latestTilt = tilt
      recompute()
    }

  private var analyzer: AiCompositionAnalyzer? = null

  fun syncCameraContext(
    isBack: Boolean,
    zoomRatio: Float,
    maxZoomRatio: Float,
    surfaceRotation: Int = deviceSurfaceRotation,
    minZoomRatio: Float = 0.6f,
  ) {
    val zoomJumped = abs(zoomRatio - lastSyncedZoom) >= 0.40f
    val facingChanged = isBack != isBackCamera
    isBackCamera = isBack
    currentZoom = zoomRatio
    minZoom = minZoomRatio.coerceIn(0.5f, 1.0f)
    maxZoom = maxZoomRatio
    lastSyncedZoom = zoomRatio
    deviceSurfaceRotation = surfaceRotation
    val now = SystemClock.elapsedRealtime()
    if (isEnabled && (facingChanged || zoomJumped)) {
      val matchesExpectedAuto = !facingChanged && (
        now <= expectedAutoZoomUntilMs ||
          (expectedAutoZoomRatio != null && abs(zoomRatio - expectedAutoZoomRatio!!) <= 0.35f)
        )
      if (matchesExpectedAuto && expectedAutoZoomRatio != null && abs(zoomRatio - expectedAutoZoomRatio!!) <= 0.15f) {
        expectedAutoZoomRatio = null
      }
      notifyLensSwitch(
        durationMs = if (facingChanged) 950L else 750L,
        preserveStage = matchesExpectedAuto,
        preserveReticleLock = matchesExpectedAuto,
      )
    }
  }

  fun notifyManualZoom() {
    manualZoomCooldownUntilMs = SystemClock.elapsedRealtime() + 6000L
    portraitOrSemanticHits = 0
    clearPendingZoomPreview()
  }

  private fun clearPendingZoomPreview() {
    mainHandler.removeCallbacks(zoomCommitRunnable)
    pendingZoomTargetRatio = null
    pendingZoomFrameBox = null
    pendingZoomStartMs = 0L
  }

  /** "重新构图" resets back to Height/Angle framing cleanly without turning off AI mode. */
  fun recompose() {
    if (!isEnabled) return
    bestTakeHoldStartMs = 0L
    bestTakeBufferMissSinceMs = 0L
    angleOkSinceMs = 0L
    heightOkSinceMs = 0L
    showPoseSheet = false
    arGoalInitialized = false
    sensorTracker.resetHeightOrigin()
    currentStage = if (latestSubject?.isSubjectLocked == true) GuidanceStage.HEIGHT else GuidanceStage.LOCKING
    committedTarget = null
    recompute()
  }

  fun togglePoseSheet() {
    showPoseSheet = !showPoseSheet
    if (isEnabled) recompute()
  }

  fun selectPoseTip(index: Int) {
    activePoseTipIdx = index.coerceIn(0, 3)
    showPoseSheet = false
    if (isEnabled) recompute()
  }

  /**
   * Lens Switch Protection Window (0.6x / 1x / 3x / 5x or Auto-Zoom):
   * Pauses AR lock & auto-capture and flushes tracking + smoothing filters until new optics & AE settle.
   */
  fun notifyLensSwitch(durationMs: Long = 950L, preserveStage: Boolean = false, preserveReticleLock: Boolean = false) {
    val now = SystemClock.elapsedRealtime()
    lensSwitchGuardUntilMs = now + durationMs
    analyzer?.notifyLensSwitchGuard(durationMs)
    if (!preserveReticleLock) {
      latestSubject = null
    }
    isAcquiringScene = false
    clearPendingZoomPreview()
    resetLockAndFilters(preserveStage = preserveStage, preserveReticleLock = preserveReticleLock)
    if (isEnabled) recompute()
  }

  fun resetSubjectLock() {
    analyzer?.resetSubjectLock()
    clearPendingZoomPreview()
    resetLockAndFilters(preserveStage = false, preserveReticleLock = false)
  }

  private fun resetLockAndFilters(preserveStage: Boolean, preserveReticleLock: Boolean = false) {
    if (!preserveReticleLock) {
      committedTarget = null
      lockAnchorValid = false
      arGoalInitialized = false
      reticleHardLocked = false
      wasLocked = false
      wasOptimalReady = false
      lockEnteredAtMs = 0L
    }
    visionSnapshotValid = false
    lastMatchedVisionMs = 0L
    bestTakeHoldStartMs = 0L
    bestTakeBufferMissSinceMs = 0L
    hasFilteredPose = preserveReticleLock
    filteredOx = 0f
    filteredOy = 0f
    filteredRoll = latestTilt.rollDegrees
    if (!preserveReticleLock) {
      filteredScore = 75f
      filteredMeters = 2.0f
      filteredHeightDelta = 0f
      stableHint = CompositionHintType.NONE
      candidateHint = CompositionHintType.NONE
      hintCommittedAtMs = 0L
      stableDiagnosis = SemanticDiagnosis.CLEAR
      candidateDiagnosis = SemanticDiagnosis.CLEAR
    }
    if (!preserveStage) {
      currentStage = GuidanceStage.LOCKING
      distanceEnteredAtMs = 0L
      distanceOkSinceMs = 0L
      heightOkSinceMs = 0L
      angleOkSinceMs = 0L
      showPoseSheet = false
      sensorTracker.resetHeightOrigin()
    }
  }

  fun setEnabled(enabled: Boolean) {
    if (isEnabled == enabled) return
    isEnabled = enabled
    if (enabled) {
      semanticBrain.warmup()
      sensorTracker.start()
      voiceCoach.setActive(isVoiceEnabled)
      recompute()
    } else {
      sensorTracker.stop()
      voiceCoach.setActive(false)
      analyzer?.close(); analyzer = null
      clearPendingZoomPreview()
      if (autoFlashEnabledByAi) {
        autoFlashEnabledByAi = false
        onAutoEnableFlash(false)
      }
      backlitHits = 0; clearLightHits = 0
      latestTilt = SensorTiltState(); latestSubject = null; latestClutter = DepthClutterMap()
      latestLabels = emptySet(); latestDirective = SemanticDirective(); isAcquiringScene = false
      lensSwitchGuardUntilMs = 0L
      resetLockAndFilters(preserveStage = false, preserveReticleLock = false)
      portraitOrSemanticHits = 0
      uiState = CompositionUiState(isEnabled = false)
    }
  }

  fun setVoiceEnabled(enabled: Boolean) {
    if (isVoiceEnabled == enabled) return
    isVoiceEnabled = enabled
    voiceCoach.setActive(isEnabled && enabled)
    if (isEnabled) recompute()
  }

  fun setAutoLensEnabled(enabled: Boolean) {
    autoLensEnabled = enabled
    if (isEnabled) recompute()
  }

  fun setAutoBestTakeEnabled(enabled: Boolean) {
    autoBestTakeEnabled = enabled
    bestTakeHoldStartMs = 0L
    bestTakeBufferMissSinceMs = 0L
    if (isEnabled) recompute()
  }

  fun selectScheme(scheme: CompositionScheme) {
    // Always use automatic optimal scheme selection after locking subject
    selectedScheme = CompositionScheme.AUTO_SMART
    if (isEnabled) recompute()
  }

  fun onHostPaused() {
    sensorTracker.stop()
    voiceCoach.setActive(false)
  }

  fun onHostResumed() {
    if (isEnabled) {
      sensorTracker.start()
      voiceCoach.setActive(isVoiceEnabled)
    }
  }

  fun acquireAnalyzer(isFrontCameraProvider: () -> Boolean): ImageAnalysis.Analyzer? {
    if (!isEnabled) return null
    analyzer?.close()
    return AiCompositionAnalyzer(
      isFrontCameraProvider = isFrontCameraProvider,
      semanticBrain = semanticBrain,
      vioStateProvider = { Triple(latestTilt.relShiftX, latestTilt.relShiftY, uiState.aestheticScore) },
      isSettledLockProvider = {
        val now = SystemClock.elapsedRealtime()
        wasLocked && (now - lockEnteredAtMs >= 300L) && latestSubject?.isSubjectLocked == true && latestTilt.isSteady
      },
    ) { subject, clutter, labels, acquiring ->
      onAnalysisFrame(subject, clutter, labels, acquiring)
    }.also { analyzer = it }
  }

  internal fun onAnalysisFrame(
    subject: DetectedSubject?,
    clutter: DepthClutterMap = DepthClutterMap(),
    labels: Set<String> = emptySet(),
    acquiring: Boolean = false,
  ) {
    if (!isEnabled) return
    val now = SystemClock.elapsedRealtime()
    if (now < lensSwitchGuardUntilMs) return

    val wasLockedSubject = latestSubject?.isSubjectLocked == true
    latestSubject = subject
    isAcquiringScene = if (subject?.isSubjectLocked == true || wasLocked) false else acquiring
    latestClutter = clutter
    latestLabels = labels
    latestDirective = semanticBrain.evaluateSemanticDirective(
      subject = subject,
      clutter = clutter,
      currentZoom = currentZoom,
      maxZoom = maxZoom,
      sceneLabels = labels,
      minZoom = minZoom,
    )

    // Backlight auto-flash hysteresis: turn ON quickly after 2 backlit frames, OFF calmly after 6 clear frames
    if (isBackCamera && subject != null && clutter.isBacklit) {
      backlitHits++
      clearLightHits = 0
      if (backlitHits >= 2 && !autoFlashEnabledByAi) {
        autoFlashEnabledByAi = true
        onAutoEnableFlash(true)
      }
    } else {
      clearLightHits++
      backlitHits = 0
      if (clearLightHits >= 6 && autoFlashEnabledByAi) {
        autoFlashEnabledByAi = false
        onAutoEnableFlash(false)
      }
    }

    visionYawDeg = latestTilt.yawDegrees
    visionPitchDeg = latestTilt.relShiftY
    visionTimestampMs = now
    visionSnapshotValid = subject != null

    if (subject == null || (!subject.isSubjectLocked && wasLockedSubject)) {
      if (!reticleHardLocked) {
        committedTarget = null
        lockAnchorValid = false
        arGoalInitialized = false
      }
    } else if (subject.isSubjectLocked) {
      // Immediately hard-lock reticle on subject recognition — prevent any drift before or during focal switches!
      reticleHardLocked = true
      if (!lockAnchorValid) {
        lockAnchorYawDeg = latestTilt.yawDegrees
        lockAnchorPitchDeg = latestTilt.relShiftY
        lockAnchorValid = true
      }
      if (committedTarget == null) {
        committedTarget = CompositionGuidanceEngine.pickTargetPoint(latestTilt.mode, subject)
      }
      // Pin world-anchored AR goal strictly ONCE; never mutate from subsequent frame jitter
      if (subject.confidence >= 0.72f) {
        lastMatchedVisionMs = now
        if (!arGoalInitialized) {
          val tgt = committedTarget ?: (0.5f to 0.333f)
          val visErrX = (subject.box.centerX - tgt.first).coerceIn(-0.42f, 0.42f)
          val visErrY = (subject.box.centerY - tgt.second).coerceIn(-0.42f, 0.42f)
          val hFov = 56f / currentZoom.coerceIn(0.6f, 8f)
          val vFov = 72f / currentZoom.coerceIn(0.6f, 8f)
          val yawSign = if (isBackCamera) 1f else -1f
          goalYawDeg = latestTilt.yawDegrees + yawSign * visErrX * hFov
          goalPitchDeg = latestTilt.relShiftY - visErrY * vFov
          arGoalInitialized = true
        }
      }
    }

    val needsZoom = subject != null && (subject.scene == CompositionSceneType.PORTRAIT || latestDirective.recommendedZoom != null)
    portraitOrSemanticHits = if (needsZoom || uiState.suggestedZoomRatio != null) portraitOrSemanticHits + 1 else 0
    recompute()
    maybeAdvanceAutoZoom(now)
  }

  internal fun maybeAdvanceAutoZoom(now: Long = SystemClock.elapsedRealtime()) {
    if (!autoLensEnabled || !isBackCamera) {
      clearPendingZoomPreview()
      return
    }
    if (now < lensSwitchGuardUntilMs) return

    // Phase 2: green wireframe preview dwell completed -> execute focal length switch with reticle kept locked!
    val pendingTarget = pendingZoomTargetRatio
    if (pendingTarget != null) {
      if (now - pendingZoomStartMs >= ZOOM_WIREFRAME_PREVIEW_MS) {
        clearPendingZoomPreview()
        lastAutoZoomMs = now
        expectedAutoZoomRatio = pendingTarget
        expectedAutoZoomUntilMs = now + 2400L
        notifyLensSwitch(durationMs = 850L, preserveStage = true, preserveReticleLock = true)
        onAutoPortraitZoom(pendingTarget)
      } else {
        recompute()
      }
      return
    }

    // Phase 1: after subject is locked, if zoom-in OR pull-back zoom-out is needed, show green wireframe box first!
    if (currentStage != GuidanceStage.LOCKING && currentStage != GuidanceStage.DISTANCE && currentStage != GuidanceStage.HEIGHT) return
    val suggested = uiState.suggestedZoomRatio ?: return
    val canSwitchCooldown = now >= manualZoomCooldownUntilMs && (lastAutoZoomMs == 0L || now - lastAutoZoomMs >= 2600L)
    if (reticleHardLocked && abs(suggested - currentZoom) >= 0.20f && canSwitchCooldown && portraitOrSemanticHits >= 1) {
      pendingZoomTargetRatio = suggested
      pendingZoomFrameBox = CompositionGuidanceEngine.computeZoomPreviewFrameBox(
        subject = latestSubject,
        currentZoom = currentZoom,
        targetZoom = suggested,
        targetPoint = committedTarget ?: (0.5f to 0.5f),
      )
      pendingZoomStartMs = now
      mainHandler.removeCallbacks(zoomCommitRunnable)
      mainHandler.postDelayed(zoomCommitRunnable, ZOOM_WIREFRAME_PREVIEW_MS + 30L)
      recompute()
    }
  }

  fun release() {
    mainHandler.removeCallbacks(zoomCommitRunnable)
    setEnabled(false)
    voiceCoach.shutdown()
    semanticBrain.release()
  }

  private fun recompute() {
    val now = SystemClock.elapsedRealtime()
    val inLensGuard = now < lensSwitchGuardUntilMs

    if (!inLensGuard && latestSubject?.isSubjectLocked == true && lockAnchorValid) {
      val panDistDeg = hypot(
        (latestTilt.yawDegrees - lockAnchorYawDeg).toDouble(),
        (latestTilt.relShiftY - lockAnchorPitchDeg).toDouble(),
      ).toFloat()
      if (panDistDeg > 38f) {
        latestSubject = null
        resetSubjectLock()
      }
    }

    val (gyroDx, gyroDy) = if (!inLensGuard && visionSnapshotValid && latestSubject != null) {
      val dYaw = (latestTilt.yawDegrees - visionYawDeg).coerceIn(-22f, 22f)
      val dPitch = (latestTilt.relShiftY - visionPitchDeg).coerceIn(-22f, 22f)
      val zoomGain = currentZoom.coerceIn(0.6f, 10f)
      val yawSign = if (isBackCamera) -1f else 1f
      val ageMs = (now - visionTimestampMs).coerceAtLeast(0L)
      val decay = if (ageMs <= 220L) 1f else exp(-(ageMs - 220L) / 350.0).toFloat()
      val dx = (yawSign * dYaw * zoomGain * decay / 56f).coerceIn(-0.14f, 0.14f)
      // Pitch up (+dPitch) moves subject down -> reticle moves +dy (down); pitch down (-dPitch) moves reticle -dy (up)
      val dy = (dPitch * zoomGain * decay / 72f).coerceIn(-0.14f, 0.14f)
      dx to dy
    } else 0f to 0f

    val rawNext = CompositionGuidanceEngine.evaluate(
      isEnabled = isEnabled,
      tilt = latestTilt,
      subject = latestSubject,
      isBackCamera = isBackCamera,
      currentZoomRatio = currentZoom,
      maxZoomRatio = maxZoom,
      minZoomRatio = minZoom,
      selectedScheme = selectedScheme,
      semanticDirective = latestDirective,
      lighting = latestClutter.lighting,
      autoLensEnabled = autoLensEnabled,
      autoBestTakeEnabled = autoBestTakeEnabled,
      isVoiceEnabled = isVoiceEnabled,
      committedTargetOverride = committedTarget,
      gyroOffsetX = gyroDx,
      gyroOffsetY = gyroDy,
      previousLocked = reticleHardLocked || wasLocked,
      isAcquiringScene = if (latestSubject?.isSubjectLocked == true || reticleHardLocked || wasLocked) false else isAcquiringScene,
      isLensTransitioning = inLensGuard,
    )

    val roundedMetersQuick = (filteredMeters * 10f).roundToInt() / 10f
    val flashDistOptimal = autoFlashEnabledByAi && roundedMetersQuick in 0.8f..2.5f
    val flashDistTip = if (!autoFlashEnabledByAi) null else when {
      roundedMetersQuick < 0.8f -> R.string.flash_dist_too_close
      roundedMetersQuick > 2.5f -> R.string.flash_dist_too_far
      else -> R.string.flash_dist_ok
    }

    if (inLensGuard) {
      bestTakeHoldStartMs = 0L
      bestTakeBufferMissSinceMs = 0L
      uiState = rawNext.copy(
        arTarget = ArTargetState(offsetX = 0f, offsetY = 0f, isLocked = reticleHardLocked || wasLocked),
        isSubjectLocked = reticleHardLocked || wasLocked,
        isReticleHardLocked = reticleHardLocked,
        pendingZoomTargetRatio = null,
        pendingZoomFrameBox = null,
        isBacklitFlashActive = autoFlashEnabledByAi,
        isFlashDistanceOptimal = flashDistOptimal,
        flashDistanceTipRes = flashDistTip,
        guided = uiState.guided.copy(stage = currentStage, activePoseTipIndex = activePoseTipIdx, showPoseSheet = showPoseSheet),
      )
      return
    }

    val subj = latestSubject

    // World-locked AR offsets during ANGLE / POSE: pure 60Hz IMU tracking against pinned world goal!
    val hasWorldGoal = arGoalInitialized && subj != null &&
      (currentStage == GuidanceStage.ANGLE || currentStage == GuidanceStage.POSE)
    val hFov = 56f / currentZoom.coerceIn(0.6f, 8f)
    val vFov = 72f / currentZoom.coerceIn(0.6f, 8f)
    val yawSign = if (isBackCamera) 1f else -1f
    val worldOx = if (hasWorldGoal) (yawSign * (goalYawDeg - latestTilt.yawDegrees) / hFov).coerceIn(-0.40f, 0.40f) else rawNext.arTarget.offsetX
    val worldOy = if (hasWorldGoal) ((latestTilt.relShiftY - goalPitchDeg) / vFov).coerceIn(-0.40f, 0.40f) else rawNext.arTarget.offsetY
    val worldDist = hypot(worldOx.toDouble(), worldOy.toDouble()).toFloat()

    val rollCap = if (wasLocked) 6.5f else 3.0f
    val levelOk = latestTilt.mode == LevelMode.OVERHEAD || abs(latestTilt.rollDegrees) <= rollCap
    val steadyOk = if (wasLocked) latestTilt.shakeScore < 1.65f else latestTilt.isSteady
    val rawLockedByPose = if (hasWorldGoal) {
      if (wasLocked) worldDist <= 0.145f && levelOk && steadyOk
      else worldDist <= 0.072f && levelOk && steadyOk
    } else {
      rawNext.arTarget.isLocked
    }

    // 1. Minimum Lock Hold Window (650ms) + Hard Reticle Lock once subject is recognized
    val withinMinLockHold = wasLocked &&
      (now - lockEnteredAtMs < MIN_LOCK_HOLD_MS) &&
      worldDist <= 0.22f &&
      abs(latestTilt.rollDegrees) <= 7.5f &&
      latestTilt.shakeScore < 1.80f

    val effectiveLocked = reticleHardLocked || pendingZoomTargetRatio != null || rawLockedByPose || withinMinLockHold
    if (effectiveLocked && !wasLocked) lockEnteredAtMs = now else if (!effectiveLocked) lockEnteredAtMs = 0L

    // 2. Speed-Adaptive Reticle Coordinate, Roll, Distance, Height & Score Filtering
    val targetOx = if (effectiveLocked) 0f else worldOx
    val targetOy = if (effectiveLocked) 0f else worldOy
    val rawMeters = when {
      subj == null -> filteredMeters
      subj.faceNormHeight != null -> ((0.145f * currentZoom.coerceIn(0.6f, 5f)) / subj.faceNormHeight.coerceAtLeast(0.03f)).coerceIn(0.4f, 6.0f)
      else -> {
        val effZoom = if (subj.box.height >= 0.50f && currentZoom > 1.3f) 1.0f + (currentZoom - 1.0f) * 0.35f else currentZoom
        val baseScale = if (subj.scene == CompositionSceneType.PORTRAIT) 0.72f else 0.58f
        (baseScale * effZoom.coerceIn(0.6f, 4.0f) / subj.box.height.coerceAtLeast(0.10f)).coerceIn(0.4f, 6.0f)
      }
    }

    val rawHeightDelta = computeRawHeightDelta(subj, latestTilt)

    if (!hasFilteredPose) {
      filteredOx = targetOx; filteredOy = targetOy
      filteredRoll = rawNext.tilt.rollDegrees
      filteredScore = rawNext.aestheticScore.toFloat()
      filteredMeters = rawMeters
      filteredHeightDelta = rawHeightDelta
      hasFilteredPose = true
    } else {
      val moveStep = hypot((targetOx - filteredOx).toDouble(), (targetOy - filteredOy).toDouble()).toFloat()
      val xyAlpha = when {
        effectiveLocked -> 0.45f
        hasWorldGoal -> (0.35f + moveStep * 6.0f).coerceIn(0.35f, 0.90f)
        else -> (0.20f + moveStep * 9.0f).coerceIn(0.20f, 0.88f)
      }
      filteredOx = filteredOx * (1f - xyAlpha) + targetOx * xyAlpha
      filteredOy = filteredOy * (1f - xyAlpha) + targetOy * xyAlpha

      val rollDelta = abs(rawNext.tilt.rollDegrees - filteredRoll)
      val rollAlpha = if (rollDelta < 1.2f) 0.24f else 0.58f
      filteredRoll = filteredRoll * (1f - rollAlpha) + rawNext.tilt.rollDegrees * rollAlpha
      val metersAlpha = if (abs(rawMeters - filteredMeters) > 1.0f) 0.42f else 0.20f
      filteredScore = filteredScore * 0.78f + rawNext.aestheticScore * 0.22f
      filteredMeters = filteredMeters * (1f - metersAlpha) + rawMeters * metersAlpha
      filteredHeightDelta = filteredHeightDelta * 0.78f + rawHeightDelta * 0.22f
    }

    val roundedMeters = (filteredMeters * 10f).roundToInt() / 10f
    val targetMeters = if (subj?.scene == CompositionSceneType.PORTRAIT) 1.8f else 1.4f
    val distanceProgress = ((roundedMeters - 0.4f) / 3.8f).coerceIn(0.04f, 0.96f)
    val inIdealDistRange = subj != null && (
      subj.scene == CompositionSceneType.LANDSCAPE ||
        subj.scene == CompositionSceneType.ARCHITECTURE ||
        (subj.box.height in 0.22f..0.80f && roundedMeters in 0.55f..3.6f)
      )

    val heightCue = when {
      subj == null -> HeightCue.LEVEL
      subj.scene == CompositionSceneType.PORTRAIT && filteredHeightDelta > 0.25f -> HeightCue.EYE
      subj.scene == CompositionSceneType.PORTRAIT && subj.box.height >= 0.46f -> HeightCue.WAIST
      subj.scene == CompositionSceneType.PORTRAIT && subj.box.height >= 0.28f -> HeightCue.CHEST
      subj.scene == CompositionSceneType.PORTRAIT -> HeightCue.EYE
      latestDirective.heightHint == HeightDeltaHint.LOWER_20CM -> HeightCue.LOW_ANGLE
      else -> HeightCue.LEVEL
    }
    val inIdealHeight = subj != null && abs(filteredHeightDelta) <= 0.26f && abs(filteredRoll) <= 4.8f

    // 3. Advance 4-Step Guided Composition State Machine (LOCKING -> DISTANCE -> HEIGHT -> ANGLE -> POSE)
    updateGuidedStageMachine(now, subj, inIdealDistRange, inIdealHeight, effectiveLocked, worldDist)

    val smoothedAr = rawNext.arTarget.copy(
      offsetX = if (effectiveLocked) 0f else filteredOx,
      offsetY = if (effectiveLocked) 0f else filteredOy,
      distanceToLock = worldDist,
      isLocked = effectiveLocked,
    )
    val effectiveOptimal = (effectiveLocked || (withinMinLockHold && wasOptimalReady)) &&
      (currentStage == GuidanceStage.ANGLE || currentStage == GuidanceStage.POSE)
    wasOptimalReady = effectiveOptimal

    val rawHintToDebounce = if (effectiveLocked && rawNext.hint == CompositionHintType.HOLD_STEADY) {
      when (rawNext.primarySubject?.scene) {
        CompositionSceneType.PORTRAIT -> CompositionHintType.PORTRAIT_READY
        CompositionSceneType.PET -> CompositionHintType.PET_READY
        CompositionSceneType.ARCHITECTURE -> CompositionHintType.ARCH_READY
        else -> CompositionHintType.GOOD_COMPOSITION
      }
    } else rawNext.hint

    val nextHint = debounceHint(rawHintToDebounce, effectiveLocked && !wasLocked, now)
    val nextDiag = debounceDiagnosis(rawNext.semanticDirective.diagnosis, now)

    if (effectiveLocked && !wasLocked && now - lastHapticMs > 700L) {
      lastHapticMs = now
      onLevelAchievedHaptic()
    }
    wasLocked = effectiveLocked

    // 4. Buffered Auto-Best-Take Countdown (ONLY triggers with fresh verified vision match — never on blind grace frame!)
    val visionFresh = subj != null && subj.confidence >= 0.72f && (now - lastMatchedVisionMs <= 1200L)
    val countdownEligible = autoBestTakeEnabled &&
      visionFresh &&
      (currentStage == GuidanceStage.POSE || (currentStage == GuidanceStage.ANGLE && effectiveLocked)) &&
      now - lastAutoCaptureMs > 3800L

    if (countdownEligible) {
      val subjBox = subj.box
      val inCountdownSafeBuffer = worldDist <= 0.175f &&
        subjBox.centerX in 0.10f..0.90f &&
        subjBox.centerY in 0.10f..0.90f &&
        latestTilt.shakeScore < 1.85f &&
        abs(latestTilt.rollDegrees) <= 6.8f

      if (rawNext.isBestTakeReady || (currentStage == GuidanceStage.POSE && effectiveLocked)) {
        if (bestTakeHoldStartMs == 0L) bestTakeHoldStartMs = now
        bestTakeBufferMissSinceMs = 0L
      } else if (bestTakeHoldStartMs > 0L && inCountdownSafeBuffer) {
        if (bestTakeBufferMissSinceMs == 0L) bestTakeBufferMissSinceMs = now
        else if (now - bestTakeBufferMissSinceMs > 280L) {
          bestTakeHoldStartMs = 0L
          bestTakeBufferMissSinceMs = 0L
        }
      } else {
        bestTakeHoldStartMs = 0L
        bestTakeBufferMissSinceMs = 0L
      }

      if (bestTakeHoldStartMs > 0L && now - bestTakeHoldStartMs >= BEST_TAKE_HOLD_MS) {
        bestTakeHoldStartMs = 0L
        bestTakeBufferMissSinceMs = 0L
        lastAutoCaptureMs = now
        onBestTakeAutoCapture()
      }
    } else {
      bestTakeHoldStartMs = 0L
      bestTakeBufferMissSinceMs = 0L
    }

    val progress = if (bestTakeHoldStartMs > 0L) ((now - bestTakeHoldStartMs) / BEST_TAKE_HOLD_MS.toFloat()).coerceIn(0f, 1f) else 0f

    val guidedState = GuidedStepState(
      stage = currentStage,
      estimatedMeters = roundedMeters,
      targetMeters = targetMeters,
      distanceProgress = distanceProgress,
      distanceOk = currentStage.stepIndex > 1 || inIdealDistRange,
      currentPitchDeg = latestTilt.pitchFromVerticalDegrees,
      targetHeightCue = heightCue,
      heightDeltaNorm = filteredHeightDelta.coerceIn(-1f, 1f),
      phoneHeightCmDelta = (abs(filteredHeightDelta) * 24f).roundToInt(),
      isPhoneHeightMoving = abs(latestTilt.verticalVelocityMps) >= 0.08f,
      heightOk = currentStage.stepIndex > 2 || inIdealHeight,
      angleOk = currentStage.stepIndex > 3 || (currentStage == GuidanceStage.ANGLE && effectiveLocked),
      poseOk = currentStage == GuidanceStage.POSE,
      activePoseTipIndex = activePoseTipIdx,
      showPoseSheet = showPoseSheet,
    )

    val updatedFlashDistOptimal = autoFlashEnabledByAi && roundedMeters in 0.8f..2.5f
    val updatedFlashDistTip = if (!autoFlashEnabledByAi) null else when {
      roundedMeters < 0.8f -> R.string.flash_dist_too_close
      roundedMeters > 2.5f -> R.string.flash_dist_too_far
      else -> R.string.flash_dist_ok
    }

    uiState = rawNext.copy(
      tilt = rawNext.tilt.copy(rollDegrees = filteredRoll),
      arTarget = smoothedAr,
      hint = nextHint,
      isSubjectLocked = rawNext.isSubjectLocked || effectiveLocked,
      isReticleHardLocked = reticleHardLocked,
      pendingZoomTargetRatio = pendingZoomTargetRatio,
      pendingZoomFrameBox = pendingZoomFrameBox,
      pendingZoomIsPullOut = pendingZoomTargetRatio?.let { it < currentZoom } ?: false,
      isBacklitFlashActive = autoFlashEnabledByAi,
      isFlashDistanceOptimal = updatedFlashDistOptimal,
      flashDistanceTipRes = updatedFlashDistTip,
      isAcquiringScene = if (rawNext.isSubjectLocked || effectiveLocked) false else rawNext.isAcquiringScene,
      isOptimalReady = effectiveOptimal,
      isBestTakeReady = bestTakeHoldStartMs > 0L || (visionFresh && rawNext.isBestTakeReady && currentStage == GuidanceStage.POSE),
      bestTakeProgress = progress,
      aestheticScore = filteredScore.roundToInt().coerceIn(45, 99),
      semanticDirective = rawNext.semanticDirective.copy(diagnosis = nextDiag),
      guided = guidedState,
    )

    if (isEnabled && isVoiceEnabled) speakForStage(guidedState, roundedMeters, nextHint)
  }

  private fun computeRawHeightDelta(subj: DetectedSubject?, tilt: SensorTiltState): Float {
    val pitchBias = (tilt.pitchFromVerticalDegrees / 14f).coerceIn(-0.85f, 0.85f)
    // Real-time physical elevation change (moving phone up reduces "raise" need, moving down reduces "lower" need)
    val verticalShiftComp = (tilt.verticalOffsetCm / 24f).coerceIn(-0.65f, 0.65f)
    if (subj == null) return (pitchBias - verticalShiftComp).coerceIn(-1f, 1f)
    val idealCenterY = when (subj.scene) {
      CompositionSceneType.PORTRAIT -> if (latestDirective.heightHint == HeightDeltaHint.LOWER_20CM) 0.40f else 0.44f
      CompositionSceneType.LANDSCAPE -> 0.50f
      else -> 0.48f
    }
    // If subject center is lower on screen or camera pitched downward -> negative delta ("lower phone")
    val centerErr = ((idealCenterY - subj.box.centerY) * 2.1f).coerceIn(-0.8f, 0.8f)
    val lowAngleBoost = if (latestDirective.heightHint == HeightDeltaHint.LOWER_20CM) -0.22f else 0f
    return (pitchBias * 0.50f + centerErr * 0.50f + lowAngleBoost - verticalShiftComp * 0.55f).coerceIn(-1f, 1f)
  }

  private fun updateGuidedStageMachine(
    now: Long,
    subj: DetectedSubject?,
    inIdealDistRange: Boolean,
    inIdealHeight: Boolean,
    angleLocked: Boolean,
    worldDist: Float,
  ) {
    if (subj == null || !subj.isSubjectLocked) {
      if (currentStage != GuidanceStage.LOCKING) {
        currentStage = GuidanceStage.LOCKING
        distanceEnteredAtMs = 0L; distanceOkSinceMs = 0L; heightOkSinceMs = 0L; angleOkSinceMs = 0L
        arGoalInitialized = false
      }
      return
    }

    when (currentStage) {
      GuidanceStage.LOCKING -> {
        if (subj.scene == CompositionSceneType.LANDSCAPE || subj.scene == CompositionSceneType.ARCHITECTURE) {
          currentStage = GuidanceStage.HEIGHT
          heightOkSinceMs = 0L
        } else {
          currentStage = GuidanceStage.DISTANCE
          distanceEnteredAtMs = now
          distanceOkSinceMs = 0L
        }
        sensorTracker.resetHeightOrigin()
      }
      GuidanceStage.DISTANCE -> {
        if (distanceEnteredAtMs == 0L) distanceEnteredAtMs = now
        val steadySettleReady = latestTilt.isSteady && (now - distanceEnteredAtMs >= 1800L)
        if (inIdealDistRange) {
          if (distanceOkSinceMs == 0L) distanceOkSinceMs = now
          if (now - distanceOkSinceMs >= 450L) {
            currentStage = GuidanceStage.HEIGHT
            heightOkSinceMs = 0L
            sensorTracker.resetHeightOrigin()
          }
        } else if (steadySettleReady) {
          // Auto-advance cleanly once user chooses their framing distance (no "Shoot Here" button needed)
          currentStage = GuidanceStage.HEIGHT
          heightOkSinceMs = 0L
          sensorTracker.resetHeightOrigin()
        } else {
          distanceOkSinceMs = 0L
        }
      }
      GuidanceStage.HEIGHT -> {
        if (inIdealHeight) {
          if (heightOkSinceMs == 0L) heightOkSinceMs = now
          else if (now - heightOkSinceMs >= 520L) {
            // Anchor AR target reticle strictly at the moment we enter ANGLE!
            val tgt = committedTarget ?: CompositionGuidanceEngine.pickTargetPoint(latestTilt.mode, subj)
            committedTarget = tgt
            val visErrX = (subj.box.centerX - tgt.first).coerceIn(-0.42f, 0.42f)
            val visErrY = (subj.box.centerY - tgt.second).coerceIn(-0.42f, 0.42f)
            val hFov = 56f / currentZoom.coerceIn(0.6f, 8f)
            val vFov = 72f / currentZoom.coerceIn(0.6f, 8f)
            val yawSign = if (isBackCamera) 1f else -1f
            goalYawDeg = latestTilt.yawDegrees + yawSign * visErrX * hFov
            goalPitchDeg = latestTilt.relShiftY - visErrY * vFov
            arGoalInitialized = true
            currentStage = GuidanceStage.ANGLE
            angleOkSinceMs = 0L
          }
        } else {
          heightOkSinceMs = 0L
        }
      }
      GuidanceStage.ANGLE -> {
        if (angleLocked) {
          if (angleOkSinceMs == 0L) angleOkSinceMs = now
          else if (now - angleOkSinceMs >= 380L) {
            currentStage = GuidanceStage.POSE
          }
        } else {
          angleOkSinceMs = 0L
        }
      }
      GuidanceStage.POSE -> {
        // Stay calmly in POSE unless user moved dramatically away from target
        if (!angleLocked && worldDist > 0.20f) {
          currentStage = GuidanceStage.ANGLE
          angleOkSinceMs = 0L
        }
      }
    }
  }

  private fun speakForStage(g: GuidedStepState, meters: Float, hint: CompositionHintType) {
    when (g.stage) {
      GuidanceStage.LOCKING -> voiceCoach.speakStageCue("lock", R.string.stage_locking, 4000L)
      GuidanceStage.DISTANCE -> {
        when {
          g.distanceOk -> voiceCoach.speakStageCue("dist_ok", R.string.dist_ok, 3000L)
          meters > 2.7f -> voiceCoach.speakStageCue("dist_near", R.string.voice_move_closer, 4200L)
          meters < 0.7f -> voiceCoach.speakStageCue("dist_far", R.string.voice_step_back, 4200L)
          else -> voiceCoach.speakStageCue("dist_chk", R.string.dist_checking, 4500L)
        }
      }
      GuidanceStage.HEIGHT -> {
        when {
          g.heightOk -> voiceCoach.speakStageCue("height_ok", R.string.height_ok, 3000L)
          g.heightDeltaNorm < -0.2f -> voiceCoach.speakStageCue("height_dn", R.string.height_move_down, 3800L)
          else -> voiceCoach.speakStageCue("height_up", R.string.height_move_up, 3800L)
        }
      }
      GuidanceStage.ANGLE -> voiceCoach.speakStageCue("angle_align", R.string.angle_align_circles, 4000L)
      GuidanceStage.POSE -> {
        if (bestTakeHoldStartMs > 0L) voiceCoach.speakStageCue("pose_cap", R.string.pose_capturing_soon, 2600L)
        else voiceCoach.speakStageCue("pose_ready", R.string.pose_ready_title, 4500L)
      }
    }
  }

  private fun debounceHint(raw: CompositionHintType, justLockedNow: Boolean, now: Long): CompositionHintType {
    if (stableHint == CompositionHintType.NONE) {
      stableHint = raw; candidateHint = raw; candidateHintSinceMs = now; hintCommittedAtMs = now
      return raw
    }
    if (raw == stableHint) {
      candidateHint = raw; candidateHintSinceMs = now; return stableHint
    }
    val timeSinceCommit = now - hintCommittedAtMs
    val isReadyCue = raw == CompositionHintType.PORTRAIT_READY ||
      raw == CompositionHintType.PET_READY ||
      raw == CompositionHintType.ARCH_READY ||
      raw == CompositionHintType.GOOD_COMPOSITION ||
      raw == CompositionHintType.AR_LOCKED
    if (justLockedNow && isReadyCue && timeSinceCommit >= 350L) {
      stableHint = raw; candidateHint = raw; candidateHintSinceMs = now; hintCommittedAtMs = now
      return stableHint
    }
    if (timeSinceCommit < MIN_HINT_DWELL_MS) return stableHint
    if (raw != candidateHint) { candidateHint = raw; candidateHintSinceMs = now; return stableHint }
    val dwellMs = when {
      isReadyCue -> 260L
      raw == CompositionHintType.HOLD_STEADY -> 480L
      else -> 950L
    }
    if (now - candidateHintSinceMs >= dwellMs) {
      stableHint = raw; hintCommittedAtMs = now
    }
    return stableHint
  }

  private fun debounceDiagnosis(raw: SemanticDiagnosis, now: Long): SemanticDiagnosis {
    if (raw == stableDiagnosis) { candidateDiagnosis = raw; candidateDiagnosisSinceMs = now; return stableDiagnosis }
    if (raw != candidateDiagnosis) { candidateDiagnosis = raw; candidateDiagnosisSinceMs = now; return stableDiagnosis }
    if (now - candidateDiagnosisSinceMs >= 1200L) stableDiagnosis = raw
    return stableDiagnosis
  }

  companion object {
    private const val MIN_LOCK_HOLD_MS = 650L
    private const val MIN_HINT_DWELL_MS = 1100L
    private const val BEST_TAKE_HOLD_MS = 750L
    internal const val ZOOM_WIREFRAME_PREVIEW_MS = 680L
  }
}

data class CompositionSessionHandles(
  val controller: CompositionAssistController,
  val setAiEnabled: (Boolean) -> Unit,
  val setVoiceEnabled: (Boolean) -> Unit,
  val setAutoLensEnabled: (Boolean) -> Unit,
  val setAutoBestTakeEnabled: (Boolean) -> Unit,
  val selectScheme: (CompositionScheme) -> Unit,
  val resetSubjectLock: () -> Unit,
)

@Composable
fun rememberCompositionAssistSession(
  isBackCamera: Boolean,
  currentZoomRatio: Float,
  maxZoomRatio: Float,
  minZoomRatio: Float = 0.6f,
  surfaceRotation: Int = android.view.Surface.ROTATION_0,
  isAlbumOpen: Boolean = false,
  onAutoPortraitZoom: (Float) -> Unit,
  onBestTakeAutoCapture: () -> Unit,
  onAutoEnableFlash: (Boolean) -> Unit = {},
): CompositionSessionHandles {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val haptic = LocalHapticFeedback.current
  val scope = rememberCoroutineScope()

  val enabledPersisted by CompositionPreferences.isEnabledFlow(context).collectAsState(initial = false)
  val voicePersisted by CompositionPreferences.isVoiceEnabledFlow(context).collectAsState(initial = false)
  val autoLensPersisted by CompositionPreferences.isAutoLensEnabledFlow(context).collectAsState(initial = true)
  val autoBestTakePersisted by CompositionPreferences.isAutoBestTakeEnabledFlow(context).collectAsState(initial = false)
  val schemePersisted by CompositionPreferences.selectedSchemeFlow(context).collectAsState(initial = CompositionScheme.AUTO_SMART)

  val controller = remember {
    CompositionAssistController(
      appContext = context.applicationContext,
      onLevelAchievedHaptic = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
      onAutoPortraitZoom = onAutoPortraitZoom,
      onBestTakeAutoCapture = onBestTakeAutoCapture,
      onAutoEnableFlash = onAutoEnableFlash,
    )
  }

  controller.syncCameraContext(isBackCamera, currentZoomRatio, maxZoomRatio, surfaceRotation, minZoomRatio)

  // Auto-disable AI composition + silence voice coach immediately whenever the user opens the album
  LaunchedEffect(isAlbumOpen) {
    if (isAlbumOpen && enabledPersisted) {
      controller.setEnabled(false)
      CompositionPreferences.setEnabled(context, false)
    }
  }

  LaunchedEffect(enabledPersisted, isAlbumOpen) { controller.setEnabled(enabledPersisted && !isAlbumOpen) }
  LaunchedEffect(voicePersisted) { controller.setVoiceEnabled(voicePersisted) }
  LaunchedEffect(autoLensPersisted) { controller.setAutoLensEnabled(autoLensPersisted) }
  LaunchedEffect(autoBestTakePersisted) { controller.setAutoBestTakeEnabled(autoBestTakePersisted) }
  LaunchedEffect(schemePersisted) { controller.selectScheme(schemePersisted) }

  DisposableEffect(lifecycleOwner) {
    val obs = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_PAUSE) controller.onHostPaused()
      else if (event == Lifecycle.Event.ON_RESUME) controller.onHostResumed()
    }
    lifecycleOwner.lifecycle.addObserver(obs)
    onDispose { lifecycleOwner.lifecycle.removeObserver(obs); controller.release() }
  }

  return CompositionSessionHandles(
    controller = controller,
    setAiEnabled = { target -> scope.launch { CompositionPreferences.setEnabled(context, target) } },
    setVoiceEnabled = { target -> scope.launch { CompositionPreferences.setVoiceEnabled(context, target) } },
    setAutoLensEnabled = { target -> scope.launch { CompositionPreferences.setAutoLensEnabled(context, target) } },
    setAutoBestTakeEnabled = { target -> scope.launch { CompositionPreferences.setAutoBestTakeEnabled(context, target) } },
    selectScheme = { target ->
      controller.selectScheme(target)
      scope.launch { CompositionPreferences.setSelectedScheme(context, target) }
    },
    resetSubjectLock = { controller.resetSubjectLock() },
  )
}
