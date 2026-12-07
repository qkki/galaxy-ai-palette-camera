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
 * Decoupled AI Composition & Portrait Auto-Zoom coordinator.
 * Zero sensor/analyzer/UI overhead when disabled or paused.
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

  private var latestTilt = SensorTiltState()
  private var latestSubject: DetectedSubject? = null
  private var wasLeveled = false
  private var lastHapticMs = 0L
  private var manualZoomCooldownUntilMs = 0L
  private var lastAutoZoomMs = 0L
  private var portraitConsecutiveFrames = 0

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
      recompute()
    } else {
      sensorTracker.stop()
      analyzer?.close(); analyzer = null
      latestTilt = SensorTiltState(); latestSubject = null
      wasLeveled = false; portraitConsecutiveFrames = 0
      uiState = CompositionUiState(isEnabled = false)
    }
  }

  fun onHostPaused() = sensorTracker.stop()
  fun onHostResumed() { if (isEnabled) sensorTracker.start() }

  fun acquireAnalyzer(isFrontCameraProvider: () -> Boolean): ImageAnalysis.Analyzer? {
    if (!isEnabled) return null
    analyzer?.close()
    return AiCompositionAnalyzer(isFrontCameraProvider) { subject ->
      if (!isEnabled) return@AiCompositionAnalyzer
      latestSubject = subject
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

  fun release() = setEnabled(false)

  private fun recompute() {
    uiState = CompositionGuidanceEngine.evaluate(isEnabled, latestTilt, latestSubject, isBackCamera, currentZoom, maxZoom)
  }
}

@Composable
fun rememberCompositionAssistSession(
  isBackCamera: Boolean,
  currentZoomRatio: Float,
  maxZoomRatio: Float,
  onAutoPortraitZoom: (Float) -> Unit,
): Pair<CompositionAssistController, (Boolean) -> Unit> {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val haptic = LocalHapticFeedback.current
  val scope = rememberCoroutineScope()

  val enabledPersisted by CompositionPreferences.isEnabledFlow(context).collectAsState(initial = false)
  val controller = remember {
    CompositionAssistController(
      appContext = context.applicationContext,
      onLevelAchievedHaptic = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
      onAutoPortraitZoom = onAutoPortraitZoom,
    )
  }

  controller.syncCameraContext(isBackCamera, currentZoomRatio, maxZoomRatio)
  LaunchedEffect(enabledPersisted) { controller.setEnabled(enabledPersisted) }

  DisposableEffect(lifecycleOwner) {
    val obs = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_PAUSE) controller.onHostPaused()
      else if (event == Lifecycle.Event.ON_RESUME) controller.onHostResumed()
    }
    lifecycleOwner.lifecycle.addObserver(obs)
    onDispose { lifecycleOwner.lifecycle.removeObserver(obs); controller.release() }
  }

  val setPersistedEnabled: (Boolean) -> Unit = { target ->
    scope.launch { CompositionPreferences.setEnabled(context, target) }
  }
  return controller to setPersistedEnabled
}
