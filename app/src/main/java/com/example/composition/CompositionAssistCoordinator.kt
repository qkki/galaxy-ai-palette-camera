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
 * Decoupled 6-DoF AR Reticle, Semantic Scene Brain, Auto-Lens, Voice Coach & Best Take coordinator.
 * Zero sensor/analyzer/VLM/TTS/UI overhead when disabled or paused.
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

  private var selectedScheme = CompositionScheme.AUTO_SMART
  private var autoLensEnabled = true
  private var autoBestTakeEnabled = false
  private var isVoiceEnabled = false

  private var latestTilt = SensorTiltState()
  private var latestSubject: DetectedSubject? = null
  private var latestClutter = DepthClutterMap()
  private var latestLabels: Set<String> = emptySet()
  private var latestDirective = SemanticDirective()

  private var wasLocked = false
  private var lastHapticMs = 0L
  private var manualZoomCooldownUntilMs = 0L
  private var lastAutoZoomMs = 0L
  private var portraitOrSemanticHits = 0
  private var bestTakeHoldStartMs = 0L
  private var lastAutoCaptureMs = 0L

  private val voiceCoach = VoiceCompositionCoach(appContext)
  private val semanticBrain = SemanticSceneBrain()

  var uiState by mutableStateOf(CompositionUiState(isEnabled = false))
    private set

  private val sensorTracker =
    OrientationSensorTracker(appContext) { tilt ->
      if (!isEnabled) return@OrientationSensorTracker
      latestTilt = tilt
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
    portraitOrSemanticHits = 0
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
      latestLabels = emptySet(); latestDirective = SemanticDirective()
      wasLocked = false; portraitOrSemanticHits = 0; bestTakeHoldStartMs = 0L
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
    if (isEnabled) recompute()
  }

  fun selectScheme(scheme: CompositionScheme) {
    selectedScheme = scheme
    if (isEnabled) {
      recompute()
      val recZoom = uiState.activePlan?.recommendedZoom
      if (recZoom != null && isBackCamera && scheme != CompositionScheme.AUTO_SMART && autoLensEnabled) {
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
    return AiCompositionAnalyzer(isFrontCameraProvider, semanticBrain) { subject, clutter, labels ->
      if (!isEnabled) return@AiCompositionAnalyzer
      latestSubject = subject
      latestClutter = clutter
      latestLabels = labels
      latestDirective = semanticBrain.evaluateSemanticDirective(subject, clutter, currentZoom, maxZoom, labels)
      portraitOrSemanticHits =
        if (subject?.scene == CompositionSceneType.PORTRAIT || latestDirective.recommendedZoom != null) portraitOrSemanticHits + 1
        else 0
      recompute()
      maybeTriggerAutoZoom()
    }.also { analyzer = it }
  }

  private fun maybeTriggerAutoZoom() {
    if (!autoLensEnabled || !isBackCamera) return
    val suggested = uiState.suggestedZoomRatio ?: return
    val now = SystemClock.elapsedRealtime()
    if (portraitOrSemanticHits >= 4 && now >= manualZoomCooldownUntilMs && now - lastAutoZoomMs >= 2000L) {
      lastAutoZoomMs = now
      onAutoPortraitZoom(suggested)
    }
  }

  fun release() {
    setEnabled(false)
    voiceCoach.shutdown()
    semanticBrain.release()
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
      semanticDirective = latestDirective,
      lighting = latestClutter.lighting,
      autoLensEnabled = autoLensEnabled,
      autoBestTakeEnabled = autoBestTakeEnabled,
      isVoiceEnabled = isVoiceEnabled,
    )
    val now = SystemClock.elapsedRealtime()
    if (next.arTarget.isLocked && !wasLocked && now - lastHapticMs > 700L) {
      lastHapticMs = now
      onLevelAchievedHaptic()
    }
    wasLocked = next.arTarget.isLocked

    if (next.isBestTakeReady && now - lastAutoCaptureMs > 3800L) {
      if (bestTakeHoldStartMs == 0L) bestTakeHoldStartMs = now
      else if (now - bestTakeHoldStartMs >= 550L) {
        bestTakeHoldStartMs = 0L
        lastAutoCaptureMs = now
        onBestTakeAutoCapture()
      }
    } else {
      bestTakeHoldStartMs = 0L
    }

    uiState = next
    if (isEnabled && isVoiceEnabled) voiceCoach.onHintUpdated(next.hint)
  }
}

data class CompositionSessionHandles(
  val controller: CompositionAssistController,
  val setAiEnabled: (Boolean) -> Unit,
  val setVoiceEnabled: (Boolean) -> Unit,
  val setAutoLensEnabled: (Boolean) -> Unit,
  val setAutoBestTakeEnabled: (Boolean) -> Unit,
  val selectScheme: (CompositionScheme) -> Unit,
)

@Composable
fun rememberCompositionAssistSession(
  isBackCamera: Boolean,
  currentZoomRatio: Float,
  maxZoomRatio: Float,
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

  controller.syncCameraContext(isBackCamera, currentZoomRatio, maxZoomRatio)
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
  )
}
