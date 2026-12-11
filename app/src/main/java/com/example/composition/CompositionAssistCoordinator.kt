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
import kotlinx.coroutines.launch

/**
 * Decoupled AI Composition, Multi-Scheme Preview, Pose Overlay, Voice Coach & Portrait Auto-Zoom coordinator.
 * Zero sensor/analyzer/TTS/UI overhead when disabled or paused.
 */
class CompositionAssistController(
  appContext: Context,
  private val onLevelAchievedHaptic: () -> Unit,
  private val onAutoPortraitZoom: (Float) -> Unit,
) {
  private var isEnabled = false
  private var isBackCamera = true
  private var currentZoom = 1.0f
  private var maxZoom = 10.0f

  private var selectedScheme = CompositionScheme.AUTO_SMART
  private var activePose = PoseTemplate.NONE
  private var isPoseMirrored = false
  private var isPoseSelectorOpen = false
  private var isVoiceEnabled = false

  private var latestTilt = SensorTiltState()
  private var latestSubject: DetectedSubject? = null
  private var latestLighting = LightingStats()
  private var wasLeveled = false
  private var lastHapticMs = 0L
  private var manualZoomCooldownUntilMs = 0L
  private var lastAutoZoomMs = 0L
  private var portraitConsecutiveFrames = 0

  private val voiceCoach = VoiceCompositionCoach(appContext)

  var uiState by mutableStateOf(CompositionUiState(isEnabled = false))
    private set

  private val sensorTracker =
    OrientationSensorTracker(appContext) { tilt ->
      if (!isEnabled) return@OrientationSensorTracker
      latestTilt = tilt
      val now = SystemClock.elapsedRealtime()
      if (tilt.isLeveled && !wasLeveled && now - lastHapticMs > 650L) {
        lastHapticMs = now
        onLevelAchievedHaptic()
      }
      wasLeveled = tilt.isLeveled
      recompute()
    }

  private var analyzer: AiCompositionAnalyzer? = null

  fun syncCameraContext(isBack: Boolean, zoomRatio: Float, maxZoomRatio: Float) {
    isBackCamera = isBack
    currentZoom = zoomRatio
    maxZoom = maxZoomRatio
  }

  fun notifyManualZoom() {
    manualZoomCooldownUntilMs = SystemClock.elapsedRealtime() + 6000L
    portraitConsecutiveFrames = 0
  }

  fun setEnabled(enabled: Boolean) {
    if (isEnabled == enabled) return
    isEnabled = enabled
    if (enabled) {
      sensorTracker.start()
      voiceCoach.setActive(isVoiceEnabled)
      recompute()
    } else {
      sensorTracker.stop()
      voiceCoach.setActive(false)
      analyzer?.close(); analyzer = null
      latestTilt = SensorTiltState(); latestSubject = null; latestLighting = LightingStats()
      wasLeveled = false; portraitConsecutiveFrames = 0
      isPoseSelectorOpen = false
      uiState = CompositionUiState(isEnabled = false)
    }
  }

  fun setVoiceEnabled(enabled: Boolean) {
    if (isVoiceEnabled == enabled) return
    isVoiceEnabled = enabled
    voiceCoach.setActive(isEnabled && enabled)
    if (isEnabled) recompute()
  }

  fun selectScheme(scheme: CompositionScheme) {
    selectedScheme = scheme
    if (isEnabled) {
      recompute()
      val recZoom = uiState.activePlan?.recommendedZoom
      if (recZoom != null && isBackCamera && scheme != CompositionScheme.AUTO_SMART) {
        onAutoPortraitZoom(recZoom.coerceIn(1.0f, maxZoom))
      }
    }
  }

  fun togglePoseSelector() {
    if (!isEnabled) return
    isPoseSelectorOpen = !isPoseSelectorOpen
    recompute()
  }

  fun selectPose(pose: PoseTemplate) {
    activePose = pose
    if (pose == PoseTemplate.NONE) isPoseSelectorOpen = false
    if (isEnabled) recompute()
  }

  fun togglePoseMirror() {
    isPoseMirrored = !isPoseMirrored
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
    return AiCompositionAnalyzer(isFrontCameraProvider) { subject, lighting ->
      if (!isEnabled) return@AiCompositionAnalyzer
      latestSubject = subject
      latestLighting = lighting
      portraitConsecutiveFrames = if (subject?.scene == CompositionSceneType.PORTRAIT) portraitConsecutiveFrames + 1 else 0
      recompute()
      maybeTriggerPortraitAutoZoom()
    }.also { analyzer = it }
  }

  private fun maybeTriggerPortraitAutoZoom() {
    val suggested = uiState.suggestedZoomRatio ?: return
    val now = SystemClock.elapsedRealtime()
    if (portraitConsecutiveFrames >= 4 && now >= manualZoomCooldownUntilMs && now - lastAutoZoomMs >= 1800L) {
      lastAutoZoomMs = now
      onAutoPortraitZoom(suggested)
    }
  }

  fun release() {
    setEnabled(false)
    voiceCoach.shutdown()
  }

  private fun recompute() {
    val next = CompositionGuidanceEngine.evaluate(
      isEnabled = isEnabled,
      tilt = latestTilt,
      subject = latestSubject,
      isBackCamera = isBackCamera,
      currentZoomRatio = currentZoom,
      maxZoomRatio = maxZoom,
      selectedScheme = selectedScheme,
      lighting = latestLighting,
      activePose = activePose,
      isPoseMirrored = isPoseMirrored,
      isPoseSelectorOpen = isPoseSelectorOpen,
      isVoiceEnabled = isVoiceEnabled,
    )
    uiState = next
    if (isEnabled && isVoiceEnabled) voiceCoach.onHintUpdated(next.hint)
  }
}

data class CompositionSessionHandles(
  val controller: CompositionAssistController,
  val setAiEnabled: (Boolean) -> Unit,
  val setVoiceEnabled: (Boolean) -> Unit,
  val selectScheme: (CompositionScheme) -> Unit,
)

@Composable
fun rememberCompositionAssistSession(
  isBackCamera: Boolean,
  currentZoomRatio: Float,
  maxZoomRatio: Float,
  onAutoPortraitZoom: (Float) -> Unit,
): CompositionSessionHandles {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val haptic = LocalHapticFeedback.current
  val scope = rememberCoroutineScope()

  val enabledPersisted by CompositionPreferences.isEnabledFlow(context).collectAsState(initial = false)
  val voicePersisted by CompositionPreferences.isVoiceEnabledFlow(context).collectAsState(initial = false)
  val schemePersisted by CompositionPreferences.selectedSchemeFlow(context).collectAsState(initial = CompositionScheme.AUTO_SMART)

  val controller = remember {
    CompositionAssistController(
      appContext = context.applicationContext,
      onLevelAchievedHaptic = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
      onAutoPortraitZoom = onAutoPortraitZoom,
    )
  }

  controller.syncCameraContext(isBackCamera, currentZoomRatio, maxZoomRatio)
  LaunchedEffect(enabledPersisted) { controller.setEnabled(enabledPersisted) }
  LaunchedEffect(voicePersisted) { controller.setVoiceEnabled(voicePersisted) }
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
    selectScheme = { target ->
      controller.selectScheme(target)
      scope.launch { CompositionPreferences.setSelectedScheme(context, target) }
    },
  )
}
