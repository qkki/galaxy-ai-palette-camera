package com.example.composition

import android.content.Context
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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Decoupled 6-DoF AR Reticle, Semantic Scene Brain, Sticky Lock & Anti-Flicker Coordinator:
 * - Speed-adaptive coordinate/roll/score filtering eliminates hand tremor while preserving fast pan responsiveness
 * - Minimum lock-hold (650ms) & minimum hint-dwell (1100ms) windows eliminate state & text flicker
 * - Countdown tolerance buffer lets Best-Take auto-capture complete smoothly across minor breathing shifts
 * - Lens transition guard (950ms) cleanly resets tracking/filtering across 0.6x/1x/3x/5x & auto-zoom switches
 */
class CompositionAssistController(
  appContext: Context,
  private val onLevelAchievedHaptic: () -> Unit,
  private val onAutoPortraitZoom: (Float) -> Unit,
  private val onBestTakeAutoCapture: () -> Unit,
) {
  private var isEnabled = false
  private var isBackCamera = true
  private var currentZoom = 1.0f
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

  // Gyro angular compensation snapshot captured at each completed vision analysis frame
  private var visionYawDeg = 0f
  private var visionPitchDeg = 0f
  private var visionTimestampMs = 0L
  private var visionSnapshotValid = false

  // Anchor pose captured when subject lock engages so large room pans (>38 deg) cleanly release stale lock
  private var lockAnchorYawDeg = 0f
  private var lockAnchorPitchDeg = 0f
  private var lockAnchorValid = false

  // Committed target point while subject stays locked
  private var committedTarget: Pair<Float, Float>? = null

  // Speed-adaptive AR reticle, roll, and score filters
  private var filteredOx = 0f
  private var filteredOy = 0f
  private var filteredRoll = 0f
  private var filteredScore = 75f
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
  private var lastHapticMs = 0L
  private var manualZoomCooldownUntilMs = 0L
  private var lensSwitchGuardUntilMs = 0L
  private var lastAutoZoomMs = 0L
  private var portraitOrSemanticHits = 0
  private var bestTakeHoldStartMs = 0L
  private var bestTakeBufferMissSinceMs = 0L
  private var lastAutoCaptureMs = 0L

  private var deviceSurfaceRotation = android.view.Surface.ROTATION_0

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

  fun syncCameraContext(isBack: Boolean, zoomRatio: Float, maxZoomRatio: Float, surfaceRotation: Int = deviceSurfaceRotation) {
    val zoomJumped = abs(zoomRatio - lastSyncedZoom) >= 0.40f
    if (isBack != isBackCamera || zoomJumped) {
      isBackCamera = isBack
      currentZoom = zoomRatio
      maxZoom = maxZoomRatio
      lastSyncedZoom = zoomRatio
      deviceSurfaceRotation = surfaceRotation
      if (isEnabled) notifyLensSwitch(durationMs = if (isBack != isBackCamera) 950L else 850L)
      return
    }
    isBackCamera = isBack
    currentZoom = zoomRatio
    maxZoom = maxZoomRatio
    lastSyncedZoom = zoomRatio
    deviceSurfaceRotation = surfaceRotation
  }

  fun notifyManualZoom() {
    manualZoomCooldownUntilMs = SystemClock.elapsedRealtime() + 6000L
    portraitOrSemanticHits = 0
  }

  /**
   * Lens Switch Protection Window (0.6x / 1x / 3x / 5x or Auto-Zoom):
   * Pauses AR lock & auto-capture and flushes tracking + smoothing filters until new optics & AE settle.
   */
  fun notifyLensSwitch(durationMs: Long = 950L) {
    val now = SystemClock.elapsedRealtime()
    lensSwitchGuardUntilMs = now + durationMs
    analyzer?.notifyLensSwitchGuard(durationMs)
    latestSubject = null
    isAcquiringScene = false
    resetLockAndFilters()
    if (isEnabled) recompute()
  }

  fun resetSubjectLock() {
    analyzer?.resetSubjectLock()
    resetLockAndFilters()
  }

  private fun resetLockAndFilters() {
    committedTarget = null
    visionSnapshotValid = false
    lockAnchorValid = false
    wasLocked = false
    wasOptimalReady = false
    lockEnteredAtMs = 0L
    bestTakeHoldStartMs = 0L
    bestTakeBufferMissSinceMs = 0L
    hasFilteredPose = false
    filteredOx = 0f
    filteredOy = 0f
    filteredRoll = latestTilt.rollDegrees
    filteredScore = 75f
    stableHint = CompositionHintType.NONE
    candidateHint = CompositionHintType.NONE
    hintCommittedAtMs = 0L
    stableDiagnosis = SemanticDiagnosis.CLEAR
    candidateDiagnosis = SemanticDiagnosis.CLEAR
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
      latestTilt = SensorTiltState(); latestSubject = null; latestClutter = DepthClutterMap()
      latestLabels = emptySet(); latestDirective = SemanticDirective(); isAcquiringScene = false
      lensSwitchGuardUntilMs = 0L
      resetLockAndFilters()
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
    if (selectedScheme != scheme) committedTarget = null
    selectedScheme = scheme
    if (isEnabled) {
      recompute()
      val recZoom = uiState.activePlan?.recommendedZoom
      if (recZoom != null && isBackCamera && scheme != CompositionScheme.AUTO_SMART && autoLensEnabled) {
        notifyLensSwitch(950L)
        onAutoPortraitZoom(recZoom.coerceIn(0.6f, maxZoom))
      }
    }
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
      if (!isEnabled) return@AiCompositionAnalyzer
      val now = SystemClock.elapsedRealtime()
      if (now < lensSwitchGuardUntilMs) return@AiCompositionAnalyzer

      val wasLockedSubject = latestSubject?.isSubjectLocked == true
      latestSubject = subject
      // Decouple scanning status: never flip back to "Scanning..." while already holding a locked subject
      isAcquiringScene = if (subject?.isSubjectLocked == true || wasLocked) false else acquiring
      latestClutter = clutter
      latestLabels = labels
      latestDirective = semanticBrain.evaluateSemanticDirective(subject, clutter, currentZoom, maxZoom, labels)

      visionYawDeg = latestTilt.yawDegrees
      visionPitchDeg = latestTilt.relShiftY
      visionTimestampMs = now
      visionSnapshotValid = subject != null

      if (subject == null || (!subject.isSubjectLocked && wasLockedSubject)) {
        committedTarget = null
        lockAnchorValid = false
      } else if (subject.isSubjectLocked) {
        if (!lockAnchorValid) {
          lockAnchorYawDeg = latestTilt.yawDegrees
          lockAnchorPitchDeg = latestTilt.relShiftY
          lockAnchorValid = true
        }
        if (committedTarget == null) {
          committedTarget = CompositionGuidanceEngine.pickTargetPoint(latestTilt.mode, subject)
        }
      }

      portraitOrSemanticHits =
        if (subject?.scene == CompositionSceneType.PORTRAIT || latestDirective.recommendedZoom != null) portraitOrSemanticHits + 1
        else 0
      recompute()
      maybeTriggerAutoZoom()
    }.also { analyzer = it }
  }

  private fun maybeTriggerAutoZoom() {
    if (!autoLensEnabled || !isBackCamera) return
    val now = SystemClock.elapsedRealtime()
    if (now < lensSwitchGuardUntilMs) return
    val suggested = uiState.suggestedZoomRatio ?: return
    if (portraitOrSemanticHits >= 2 && now >= manualZoomCooldownUntilMs && now - lastAutoZoomMs >= 2400L) {
      lastAutoZoomMs = now
      notifyLensSwitch(950L)
      onAutoPortraitZoom(suggested)
    }
  }

  fun release() {
    setEnabled(false)
    voiceCoach.shutdown()
    semanticBrain.release()
  }

  private fun recompute() {
    val now = SystemClock.elapsedRealtime()
    val inLensGuard = now < lensSwitchGuardUntilMs

    // Release stale subject lock when user intentionally pans >38 degrees to a new scene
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
      val dx = (yawSign * dYaw * zoomGain * decay / 62f).coerceIn(-0.12f, 0.12f)
      val dy = (dPitch * zoomGain * decay / 76f).coerceIn(-0.12f, 0.12f)
      dx to dy
    } else 0f to 0f

    val rawNext = CompositionGuidanceEngine.evaluate(
      isEnabled = isEnabled,
      tilt = latestTilt,
      subject = latestSubject,
      isBackCamera = isBackCamera,
      currentZoomRatio = currentZoom,
      maxZoomRatio = maxZoom,
      selectedScheme = selectedScheme,
      semanticDirective = latestDirective,
      lighting = latestClutter.lighting,
      autoLensEnabled = autoLensEnabled,
      autoBestTakeEnabled = autoBestTakeEnabled,
      isVoiceEnabled = isVoiceEnabled,
      committedTargetOverride = committedTarget,
      gyroOffsetX = gyroDx,
      gyroOffsetY = gyroDy,
      previousLocked = wasLocked,
      isAcquiringScene = if (latestSubject?.isSubjectLocked == true || wasLocked) false else isAcquiringScene,
      isLensTransitioning = inLensGuard,
    )

    if (inLensGuard) {
      bestTakeHoldStartMs = 0L
      bestTakeBufferMissSinceMs = 0L
      uiState = rawNext
      return
    }

    // 1. Minimum Lock Hold Window (650ms) prevents momentary hand jitter from breaking green lock
    val withinMinLockHold = wasLocked &&
      (now - lockEnteredAtMs < MIN_LOCK_HOLD_MS) &&
      rawNext.arTarget.distanceToLock <= 0.22f &&
      abs(latestTilt.rollDegrees) <= 7.5f &&
      latestTilt.shakeScore < 1.80f

    val effectiveLocked = rawNext.arTarget.isLocked || withinMinLockHold
    if (effectiveLocked && !wasLocked) {
      lockEnteredAtMs = now
    } else if (!effectiveLocked) {
      lockEnteredAtMs = 0L
    }

    // 2. Speed-Adaptive Reticle Coordinate, Roll & Score Filtering
    val targetOx = if (effectiveLocked) 0f else rawNext.arTarget.offsetX
    val targetOy = if (effectiveLocked) 0f else rawNext.arTarget.offsetY
    if (!hasFilteredPose) {
      filteredOx = targetOx
      filteredOy = targetOy
      filteredRoll = rawNext.tilt.rollDegrees
      filteredScore = rawNext.aestheticScore.toFloat()
      hasFilteredPose = true
    } else {
      val moveStep = hypot((targetOx - filteredOx).toDouble(), (targetOy - filteredOy).toDouble()).toFloat()
      val xyAlpha = if (effectiveLocked) 0.45f else (0.20f + moveStep * 9.0f).coerceIn(0.20f, 0.88f)
      filteredOx = filteredOx * (1f - xyAlpha) + targetOx * xyAlpha
      filteredOy = filteredOy * (1f - xyAlpha) + targetOy * xyAlpha

      val rollDelta = abs(rawNext.tilt.rollDegrees - filteredRoll)
      val rollAlpha = if (rollDelta < 1.2f) 0.24f else 0.58f
      filteredRoll = filteredRoll * (1f - rollAlpha) + rawNext.tilt.rollDegrees * rollAlpha
      filteredScore = filteredScore * 0.78f + rawNext.aestheticScore * 0.22f
    }

    val smoothedAr = rawNext.arTarget.copy(
      offsetX = if (effectiveLocked) 0f else filteredOx,
      offsetY = if (effectiveLocked) 0f else filteredOy,
      isLocked = effectiveLocked,
    )
    val effectiveOptimal = rawNext.isOptimalReady || (withinMinLockHold && wasOptimalReady)
    wasOptimalReady = effectiveOptimal

    // 3. Minimum Hint Dwell & Anti-Flicker Filter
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

    // 4. Buffered Auto-Best-Take Countdown (survives gentle breathing/micro-adjustments)
    if (autoBestTakeEnabled && now - lastAutoCaptureMs > 3800L) {
      val subjBox = latestSubject?.box
      val inCountdownSafeBuffer = subjBox != null &&
        smoothedAr.distanceToLock <= 0.175f &&
        subjBox.centerX in 0.10f..0.90f &&
        subjBox.centerY in 0.10f..0.90f &&
        latestTilt.shakeScore < 1.85f &&
        abs(latestTilt.rollDegrees) <= 6.8f

      if (rawNext.isBestTakeReady) {
        if (bestTakeHoldStartMs == 0L) bestTakeHoldStartMs = now
        bestTakeBufferMissSinceMs = 0L
      } else if (bestTakeHoldStartMs > 0L && inCountdownSafeBuffer) {
        // Hold countdown steady through brief breathing/blink micro-fluctuations up to 280ms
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

    val progress = if (bestTakeHoldStartMs > 0L) {
      ((now - bestTakeHoldStartMs) / BEST_TAKE_HOLD_MS.toFloat()).coerceIn(0f, 1f)
    } else 0f

    uiState = rawNext.copy(
      tilt = rawNext.tilt.copy(rollDegrees = filteredRoll),
      arTarget = smoothedAr,
      hint = nextHint,
      isSubjectLocked = rawNext.isSubjectLocked || effectiveLocked,
      isAcquiringScene = if (rawNext.isSubjectLocked || effectiveLocked) false else rawNext.isAcquiringScene,
      isOptimalReady = effectiveOptimal,
      isBestTakeReady = bestTakeHoldStartMs > 0L || rawNext.isBestTakeReady,
      bestTakeProgress = progress,
      aestheticScore = filteredScore.roundToInt().coerceIn(45, 99),
      semanticDirective = rawNext.semanticDirective.copy(diagnosis = nextDiag),
    )
    if (isEnabled && isVoiceEnabled) voiceCoach.onHintUpdated(nextHint)
  }

  private fun debounceHint(raw: CompositionHintType, justLockedNow: Boolean, now: Long): CompositionHintType {
    if (stableHint == CompositionHintType.NONE) {
      stableHint = raw
      candidateHint = raw
      candidateHintSinceMs = now
      hintCommittedAtMs = now
      return raw
    }
    if (raw == stableHint) {
      candidateHint = raw
      candidateHintSinceMs = now
      return stableHint
    }
    // Enforce minimum display dwell window (1100ms) so guidance copy never flashes frame-by-frame
    val timeSinceCommit = now - hintCommittedAtMs
    val isReadyCue = raw == CompositionHintType.PORTRAIT_READY ||
      raw == CompositionHintType.PET_READY ||
      raw == CompositionHintType.ARCH_READY ||
      raw == CompositionHintType.GOOD_COMPOSITION ||
      raw == CompositionHintType.AR_LOCKED
    if (justLockedNow && isReadyCue && timeSinceCommit >= 350L) {
      stableHint = raw
      candidateHint = raw
      candidateHintSinceMs = now
      hintCommittedAtMs = now
      return stableHint
    }
    if (timeSinceCommit < MIN_HINT_DWELL_MS) {
      return stableHint
    }

    if (raw != candidateHint) {
      candidateHint = raw
      candidateHintSinceMs = now
      return stableHint
    }
    val dwellMs = when {
      isReadyCue -> 260L
      raw == CompositionHintType.HOLD_STEADY -> 480L
      else -> 950L
    }
    if (now - candidateHintSinceMs >= dwellMs) {
      stableHint = raw
      hintCommittedAtMs = now
    }
    return stableHint
  }

  private fun debounceDiagnosis(raw: SemanticDiagnosis, now: Long): SemanticDiagnosis {
    if (raw == stableDiagnosis) {
      candidateDiagnosis = raw
      candidateDiagnosisSinceMs = now
      return stableDiagnosis
    }
    if (raw != candidateDiagnosis) {
      candidateDiagnosis = raw
      candidateDiagnosisSinceMs = now
      return stableDiagnosis
    }
    if (now - candidateDiagnosisSinceMs >= 1200L) {
      stableDiagnosis = raw
    }
    return stableDiagnosis
  }

  companion object {
    private const val MIN_LOCK_HOLD_MS = 650L
    private const val MIN_HINT_DWELL_MS = 1100L
    private const val BEST_TAKE_HOLD_MS = 750L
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
  surfaceRotation: Int = android.view.Surface.ROTATION_0,
  onAutoPortraitZoom: (Float) -> Unit,
  onBestTakeAutoCapture: () -> Unit,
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
    )
  }

  controller.syncCameraContext(isBackCamera, currentZoomRatio, maxZoomRatio, surfaceRotation)
  LaunchedEffect(enabledPersisted) { controller.setEnabled(enabledPersisted) }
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
