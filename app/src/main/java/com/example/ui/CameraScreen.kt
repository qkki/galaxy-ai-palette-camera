package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.camera.CameraUiState
import com.example.camera.CameraViewModel
import com.example.camera.FilterPreset
import com.example.camera.FocalLens
import com.example.camera.ResolutionTier
import com.example.camera.ToneStyleParams
import com.example.camera.rememberDeviceOrientationState
import com.example.composition.CompositionControlStrip
import com.example.composition.CompositionOverlay
import com.example.composition.rememberCompositionAssistSession
import com.example.ui.components.CameraPermissionGate
import com.example.ui.components.CameraViewfinder
import com.example.ui.components.CompactCircleButton
import com.example.ui.components.SessionAlbumOverlay
import com.example.ui.components.SlideOutTonePad
import com.example.ui.components.openAppSettings
import com.example.ui.components.openSystemGallery
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraBlack
import com.example.ui.theme.CameraGlassBorder
import com.example.ui.theme.CameraSuccess
import com.example.ui.theme.CameraSurfaceElevated
import com.example.ui.theme.CameraTextPrimary
import com.example.ui.theme.CameraTextSecondary
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun CameraScreen(viewModel: CameraViewModel = viewModel()) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  var hasPermission by remember {
    mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
  }
  var permissionAsked by remember { mutableStateOf(false) }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    hasPermission = granted; permissionAsked = true
  }

  // Keep screen awake whenever camera is actively running in foreground, release immediately on pause
  DisposableEffect(lifecycleOwner, hasPermission, context) {
    val window = (context as? Activity)?.window
    val setAwake = { awake: Boolean ->
      if (awake) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    if (hasPermission && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) setAwake(true)
    val obs = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          if (hasPermission) setAwake(true)
          viewModel.pruneDeletedPhotos(context)
        }
        Lifecycle.Event.ON_PAUSE -> setAwake(false)
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(obs)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(obs)
      setAwake(false)
    }
  }

  LaunchedEffect(Unit) { if (!hasPermission) launcher.launch(Manifest.permission.CAMERA) }
  LaunchedEffect(uiState.toastMessageRes) { if (uiState.toastMessageRes != null) { delay(2000); viewModel.clearToast() } }

  Box(modifier = Modifier.fillMaxSize().background(CameraBlack)) {
    if (!hasPermission) {
      CameraPermissionGate(permissionAsked, { launcher.launch(Manifest.permission.CAMERA) }, { openAppSettings(context) })
    } else {
      FullScreenCameraWorkspace(
        uiState = uiState,
        viewModel = viewModel,
        onCaptured = { b, r, f, p, score, rollDeg, subjCtr, tgtPt ->
          viewModel.onCapturedAutoSave(context, b, r, f, p, score, rollDeg, subjCtr, tgtPt)
        },
        onOpenAlbum = { viewModel.openAlbum(context) { openSystemGallery(context, null) } },
      )
    }

    if (uiState.isAlbumOpen && uiState.sessionPhotos.isNotEmpty()) {
      SessionAlbumOverlay(
        photos = uiState.sessionPhotos,
        bestScoreUri = uiState.bestScoreUri,
        lowScoreCount = uiState.lowScoreCount,
        isBusy = uiState.isAlbumBusy,
        onOpenInSystemGallery = { openSystemGallery(context, it) },
        onDeletePhoto = { viewModel.deleteSessionPhoto(context, it) },
        onCleanLowScore = { viewModel.cleanLowScorePhotos(context) },
        onSaveRetouch = { uri, style, preset -> viewModel.saveRetouchedPhoto(context, uri, style, preset) },
        onSavePolaroidMagnet = { uri, title, score -> viewModel.savePolaroidMagnet(context, uri, title, score) },
        onClose = viewModel::closeAlbum,
      )
    }

    AnimatedVisibility(
      visible = uiState.toastMessageRes != null,
      enter = fadeIn() + slideInVertically { -it },
      exit = fadeOut() + slideOutVertically { -it },
      modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 66.dp),
    ) {
      uiState.toastMessageRes?.let { res ->
        Surface(shape = CircleShape, color = CameraSurfaceElevated.copy(alpha = 0.92f), modifier = Modifier.border(0.75.dp, CameraGlassBorder, CircleShape)) {
          Text(stringResource(res), style = MaterialTheme.typography.labelMedium, color = CameraTextPrimary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
      }
    }
  }
}

@Composable
private fun FullScreenCameraWorkspace(
  uiState: CameraUiState,
  viewModel: CameraViewModel,
  onCaptured: (ByteArray, Int, Boolean, ToneStyleParams, Int?, Float, Pair<Float, Float>?, Pair<Float, Float>?) -> Unit,
  onOpenAlbum: () -> Unit,
) {
  val haptic = LocalHapticFeedback.current
  val orientationState = rememberDeviceOrientationState()
  val animIconRot by animateFloatAsState(orientationState.relativeUiRotationDegrees, spring(stiffness = 400f), label = "iconRot")
  var captureTrigger by remember { mutableIntStateOf(0) }
  var toolbarSwipeAcc by remember { mutableFloatStateOf(0f) }

  val compHandles = rememberCompositionAssistSession(
    isBackCamera = uiState.isBackCamera,
    currentZoomRatio = uiState.currentZoomRatio,
    maxZoomRatio = uiState.maxZoomRatio,
    surfaceRotation = orientationState.surfaceRotation,
    onAutoPortraitZoom = viewModel::applyAutoPortraitZoom,
    onBestTakeAutoCapture = { if (!uiState.isCapturing) captureTrigger++ },
  )
  val compController = compHandles.controller
  val compState = compController.uiState

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val isWindowLandscape = maxWidth > maxHeight

    CameraViewfinder(
      isBackCamera = uiState.isBackCamera,
      selectedLens = uiState.selectedLens,
      flashMode = uiState.flashMode,
      resolutionTier = uiState.selectedResolutionTier,
      zoomRatio = uiState.currentZoomRatio,
      isContinuousZoom = uiState.isContinuousZoom,
      targetRotation = orientationState.surfaceRotation,
      showGrid = uiState.showGrid,
      styleParams = uiState.styleParams,
      captureTrigger = captureTrigger,
      imageAnalysisEnabled = compState.isEnabled,
      analyzerFactory = { compController.acquireAnalyzer { !uiState.isBackCamera } },
      overlayContent = {
        if (compState.isEnabled) {
          CompositionOverlay(
            state = compState,
            uiRotationDegrees = orientationState.relativeUiRotationDegrees,
            onResetSubjectLock = {
              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              compHandles.resetSubjectLock()
            },
          )
        }
      },
      onZoomBoundsKnown = viewModel::updateZoomBounds,
      onResolutionBound = viewModel::updateActiveResolution,
      onLiveZoomSync = viewModel::syncLiveZoom,
      onManualZoomGesture = compController::notifyManualZoom,
      onSwipeFilter = viewModel::stepPreset,
      onCaptureStarted = { viewModel.setCapturing(true) },
      onCapturedBytes = { b, r, f, p ->
        val scoreSnap = if (compState.isEnabled) compState.aestheticScore else null
        val rollSnap = if (compState.isEnabled) compState.tilt.rollDegrees else 0f
        val subjCenter = if (compState.isEnabled) compState.primarySubject?.box?.let { it.centerX to it.centerY } else null
        val tgtPt = if (compState.isEnabled) compState.targetPoint else null
        onCaptured(b, r, f, p, scoreSnap, rollSnap, subjCenter, tgtPt)
      },
      onCaptureError = viewModel::onCaptureFailed,
      modifier = Modifier.fillMaxSize(),
    )

    if (isWindowLandscape) {
      // Dedicated Pro Landscape Camera Rails (left tools + right shutter/lens deck)
      LandscapeCameraChrome(
        uiState = uiState,
        compState = compState,
        compHandles = compHandles,
        viewModel = viewModel,
        onCaptureClick = { if (!uiState.isCapturing) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); captureTrigger++ } },
        onOpenAlbum = onOpenAlbum,
      )
    } else {
      // Portrait / Portrait-Locked Workspace (with dynamic icon/badge orientation rotation)
      Column(
        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
          .background(Brush.verticalGradient(listOf(Color(0x99060709), Color.Transparent)))
          .statusBarsPadding().padding(top = 6.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Row(modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          CompactCircleButton(onClick = viewModel::cycleFlashMode, enabled = uiState.isBackCamera, testTag = "flash_toggle_button") {
            val (icon, desc) = when (uiState.flashMode) {
              ImageCapture.FLASH_MODE_AUTO -> Icons.Rounded.FlashAuto to stringResource(R.string.cd_flash_auto)
              ImageCapture.FLASH_MODE_ON -> Icons.Rounded.FlashOn to stringResource(R.string.cd_flash_on)
              else -> Icons.Rounded.FlashOff to stringResource(R.string.cd_flash_off)
            }
            Icon(icon, desc, tint = when { !uiState.isBackCamera -> CameraTextSecondary.copy(alpha = 0.35f); uiState.flashMode == ImageCapture.FLASH_MODE_OFF -> CameraTextPrimary; else -> CameraAmber }, modifier = Modifier.size(19.dp).rotate(animIconRot))
          }

          TopParameterCapsule(uiState.styleParams, { haptic.performHapticFeedback(HapticFeedbackType.LongPress); viewModel.resetStyle() }, Modifier.weight(1f, fill = false).padding(horizontal = 2.dp))

          Row(verticalAlignment = Alignment.CenterVertically) {
            CompactCircleButton(onClick = viewModel::toggleGrid, testTag = "grid_toggle_button") {
              Icon(if (uiState.showGrid) Icons.Rounded.GridOn else Icons.Rounded.GridOff, stringResource(R.string.cd_toggle_grid), tint = if (uiState.showGrid) CameraAmber else CameraTextPrimary, modifier = Modifier.size(18.dp).rotate(animIconRot))
            }
            CompactCircleButton(
              onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); compHandles.setAiEnabled(!compState.isEnabled) },
              isHighlighted = compState.isEnabled,
              testTag = "ai_composition_toggle_button",
            ) {
              Icon(Icons.Rounded.AutoAwesome, stringResource(R.string.cd_toggle_ai_composition), tint = if (compState.isEnabled) CameraAmber else CameraTextSecondary, modifier = Modifier.size(18.dp).rotate(animIconRot))
            }
          }
        }

        Spacer(Modifier.height(4.dp))

        TopStatusBadgesRow(uiState, animIconRot) {
          haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          viewModel.toggleResolutionMenu()
        }

        AnimatedVisibility(visible = uiState.isResolutionMenuOpen && uiState.canSwitchResolutionTiers, enter = fadeIn() + slideInVertically { -it / 2 }, exit = fadeOut()) {
          ResolutionTierBar(
            tiers = uiState.supportedResolutionTiers,
            selected = uiState.selectedResolutionTier,
            onSelect = { tier -> haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); viewModel.selectResolutionTier(tier) },
            modifier = Modifier.padding(top = 6.dp),
          )
        }
      }

      Column(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
          .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC060709), Color(0xEA060709))))
          .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Column(
          modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().draggable(
            orientation = Orientation.Vertical,
            state = rememberDraggableState { d ->
              toolbarSwipeAcc += d
              if (toolbarSwipeAcc < -36f && !uiState.isStylePanelExpanded) {
                toolbarSwipeAcc = 0f; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); viewModel.setStylePanelExpanded(true)
              } else if (toolbarSwipeAcc > 36f && uiState.isStylePanelExpanded) {
                toolbarSwipeAcc = 0f; viewModel.setStylePanelExpanded(false)
              }
            },
            onDragStopped = { toolbarSwipeAcc = 0f },
          ),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          if (compState.isEnabled) {
            CompositionControlStrip(
              state = compState,
              onSelectScheme = { scheme -> compController.notifyManualZoom(); compHandles.selectScheme(scheme) },
              onToggleAutoLens = { compHandles.setAutoLensEnabled(!compState.autoLensEnabled) },
              onToggleBestTake = { compHandles.setAutoBestTakeEnabled(!compState.autoBestTakeEnabled) },
              onToggleVoice = { compHandles.setVoiceEnabled(!compState.isVoiceEnabled) },
              modifier = Modifier.padding(bottom = 8.dp),
            )
          }

          if (uiState.isBackCamera) {
            FocalLensBar(uiState.selectedLens, uiState.currentZoomRatio, uiState.minZoomRatio, uiState.maxZoomRatio, animIconRot) {
              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              compController.notifyManualZoom()
              compController.notifyLensSwitch(950L)
              viewModel.selectLens(it)
            }
          } else {
            Box(modifier = Modifier.clip(CircleShape).background(Color(0x88101216)).border(0.6.dp, CameraGlassBorder, CircleShape).padding(horizontal = 12.dp, vertical = 4.dp)) {
              Text(stringResource(R.string.label_front_camera), style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary)
            }
          }
          Spacer(Modifier.height(10.dp))
          SubStyleIndicatorRow(uiState.styleParams.preset, uiState.isStylePanelExpanded, { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); viewModel.selectPreset(it) }, viewModel::toggleStylePanel)
          BottomShutterDeck(
            isCapturing = uiState.isCapturing,
            isCompositionReady = compState.isOptimalReady,
            bestTakeProgress = compState.bestTakeProgress,
            latestThumbnail = uiState.latestPhoto?.thumbnail,
            sessionCount = uiState.sessionPhotos.size,
            iconRotation = animIconRot,
            onCaptureClick = { if (!uiState.isCapturing) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); captureTrigger++ } },
            onSwitchCameraClick = {
              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              compController.notifyLensSwitch(1050L)
              viewModel.toggleCameraFacing()
            },
            onThumbnailClick = onOpenAlbum,
          )
          SlideOutTonePad(
            visible = uiState.isStylePanelExpanded,
            params = uiState.styleParams,
            onStyleAxisChange = viewModel::updateStyleAxis,
            onIntensityChange = viewModel::updateIntensity,
            onCollapse = { viewModel.setStylePanelExpanded(false) },
          )
        }
      }
    }
  }
}

@Composable
private fun LandscapeCameraChrome(
  uiState: CameraUiState,
  compState: com.example.composition.CompositionUiState,
  compHandles: com.example.composition.CompositionSessionHandles,
  viewModel: CameraViewModel,
  onCaptureClick: () -> Unit,
  onOpenAlbum: () -> Unit,
) {
  val haptic = LocalHapticFeedback.current
  Box(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
    // Left vertical tool rail
    Column(
      modifier = Modifier.align(Alignment.CenterStart).fillMaxHeight().padding(start = 10.dp, top = 12.dp, bottom = 12.dp),
      verticalArrangement = Arrangement.SpaceBetween,
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactCircleButton(onClick = viewModel::cycleFlashMode, enabled = uiState.isBackCamera, testTag = "flash_toggle_button") {
          val icon = when (uiState.flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> Icons.Rounded.FlashAuto
            ImageCapture.FLASH_MODE_ON -> Icons.Rounded.FlashOn
            else -> Icons.Rounded.FlashOff
          }
          Icon(icon, null, tint = if (uiState.flashMode == ImageCapture.FLASH_MODE_OFF) CameraTextPrimary else CameraAmber, modifier = Modifier.size(19.dp))
        }
        CompactCircleButton(onClick = viewModel::toggleGrid, testTag = "grid_toggle_button") {
          Icon(if (uiState.showGrid) Icons.Rounded.GridOn else Icons.Rounded.GridOff, null, tint = if (uiState.showGrid) CameraAmber else CameraTextPrimary, modifier = Modifier.size(18.dp))
        }
        CompactCircleButton(onClick = { compHandles.setAiEnabled(!compState.isEnabled) }, isHighlighted = compState.isEnabled, testTag = "ai_composition_toggle_button") {
          Icon(Icons.Rounded.AutoAwesome, null, tint = if (compState.isEnabled) CameraAmber else CameraTextSecondary, modifier = Modifier.size(18.dp))
        }
      }
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val mpLabel = stringResource(R.string.resolution_badge_format, uiState.activeMegapixels)
        Box(
          modifier = Modifier.clip(CircleShape).background(Color(0x99101216)).border(0.75.dp, CameraAmber.copy(alpha = 0.65f), CircleShape)
            .clickable(enabled = uiState.isBackCamera) {
              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              if (uiState.canSwitchResolutionTiers) viewModel.toggleHighResMode() else viewModel.toggleResolutionMenu()
            }
            .padding(horizontal = 10.dp, vertical = 5.dp).testTag("resolution_badge"),
        ) { Text(mpLabel, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = if (uiState.activeMegapixels >= 20) CameraAmber else CameraTextPrimary) }
        CompactCircleButton(onClick = viewModel::toggleStylePanel, isHighlighted = uiState.isStylePanelExpanded, testTag = "toggle_style_panel_button") {
          Icon(Icons.Rounded.Tune, null, tint = if (uiState.isStylePanelExpanded) CameraAmber else CameraTextPrimary, modifier = Modifier.size(18.dp))
        }
      }
    }

    // Center-top compact parameter & AI control strip in landscape
    Column(
      modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      TopParameterCapsule(uiState.styleParams, { viewModel.resetStyle() })
      if (compState.isEnabled) {
        CompositionControlStrip(
          state = compState,
          onSelectScheme = { compHandles.controller.notifyManualZoom(); compHandles.selectScheme(it) },
          onToggleAutoLens = { compHandles.setAutoLensEnabled(!compState.autoLensEnabled) },
          onToggleBestTake = { compHandles.setAutoBestTakeEnabled(!compState.autoBestTakeEnabled) },
          onToggleVoice = { compHandles.setVoiceEnabled(!compState.isVoiceEnabled) },
        )
      }
    }

    // Right vertical shutter & lens rail
    Column(
      modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 14.dp, top = 12.dp, bottom = 12.dp),
      verticalArrangement = Arrangement.SpaceBetween,
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      IconButton(onClick = { compHandles.controller.notifyLensSwitch(1050L); viewModel.toggleCameraFacing() }, modifier = Modifier.size(48.dp).clip(CircleShape).background(CameraSurfaceElevated.copy(alpha = 0.85f)).border(0.75.dp, CameraGlassBorder, CircleShape).testTag("switch_camera_button")) {
        Icon(Icons.Rounded.Cameraswitch, stringResource(R.string.cd_switch_camera), tint = CameraTextPrimary, modifier = Modifier.size(22.dp))
      }

      if (uiState.isBackCamera) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0x99101216)).border(0.6.dp, CameraGlassBorder, RoundedCornerShape(20.dp)).padding(4.dp)) {
          FocalLens.entries.forEach { lens ->
            val supported = lens.ratio >= uiState.minZoomRatio - 0.05f && lens.ratio <= uiState.maxZoomRatio + 0.05f
            val selected = uiState.selectedLens == lens
            Box(modifier = Modifier.size(40.dp, 28.dp).clip(CircleShape).background(if (selected) CameraAmber else Color.Transparent).clickable(enabled = supported) { compHandles.controller.notifyManualZoom(); compHandles.controller.notifyLensSwitch(950L); viewModel.selectLens(lens) }.testTag("lens_${lens.label}"), contentAlignment = Alignment.Center) {
              Text(lens.label, style = MaterialTheme.typography.labelSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = if (selected) CameraBlack else CameraTextPrimary)
            }
          }
        }
      }

      ShutterButtonRing(uiState.isCapturing, compState.isOptimalReady, compState.bestTakeProgress, onCaptureClick)

      Box(modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(CameraSurfaceElevated.copy(alpha = 0.85f)).border(1.dp, CameraGlassBorder, RoundedCornerShape(12.dp)).clickable(onClick = onOpenAlbum).testTag("gallery_thumbnail_button"), contentAlignment = Alignment.Center) {
        val thumb = uiState.latestPhoto?.thumbnail
        if (thumb != null && !thumb.isRecycled) Image(thumb.asImageBitmap(), stringResource(R.string.cd_open_last_photo), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Rounded.PhotoLibrary, stringResource(R.string.cd_open_last_photo), tint = CameraTextSecondary.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
      }
    }

    Box(modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 360.dp)) {
      SlideOutTonePad(uiState.isStylePanelExpanded, uiState.styleParams, viewModel::updateStyleAxis, viewModel::updateIntensity, { viewModel.setStylePanelExpanded(false) })
    }
  }
}

@Composable
private fun TopStatusBadgesRow(uiState: CameraUiState, iconRot: Float, onToggleResMenu: () -> Unit) {
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(modifier = Modifier.clip(CircleShape).background(Color(0x6608090C)).border(0.5.dp, CameraGlassBorder, CircleShape).padding(horizontal = 12.dp, vertical = 3.dp).testTag("style_category_badge")) {
      Text(stringResource(uiState.styleParams.preset.categoryRes), style = MaterialTheme.typography.labelMedium, color = CameraTextPrimary.copy(alpha = 0.9f))
    }
    Box(modifier = Modifier.clip(CircleShape).background(Color(0x7A08090C)).border(0.6.dp, CameraGlassBorder, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp).testTag("aspect_ratio_badge")) {
      Text(stringResource(R.string.ratio_badge_3_4), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = CameraTextPrimary)
    }
    val mpLabel = stringResource(R.string.resolution_badge_format, uiState.activeMegapixels)
    Box(
      modifier = Modifier.clip(CircleShape).background(Color(0x7A08090C))
        .border(0.6.dp, if (uiState.canSwitchResolutionTiers) CameraAmber.copy(alpha = 0.7f) else CameraGlassBorder, CircleShape)
        .clickable(enabled = uiState.isBackCamera, onClick = onToggleResMenu)
        .padding(horizontal = 10.dp, vertical = 3.dp)
        .testTag("resolution_badge"),
    ) {
      Text(mpLabel, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = if (uiState.activeMegapixels >= 20) CameraAmber else CameraTextPrimary, modifier = Modifier.rotate(iconRot))
    }
  }
}

@Composable
private fun ResolutionTierBar(
  tiers: List<ResolutionTier>,
  selected: ResolutionTier,
  onSelect: (ResolutionTier) -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier.clip(CircleShape).background(Color(0xD9101216)).border(0.75.dp, CameraAmber.copy(alpha = 0.55f), CircleShape).padding(horizontal = 6.dp, vertical = 4.dp).testTag("resolution_tier_bar"),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    tiers.forEach { tier ->
      val active = tier == selected
      Box(
        modifier = Modifier.clip(CircleShape).background(if (active) CameraAmber else Color.Transparent)
          .clickable { onSelect(tier) }
          .padding(horizontal = 10.dp, vertical = 4.dp)
          .testTag("tier_${tier.label}"),
      ) {
        Text(tier.label, style = MaterialTheme.typography.labelSmall, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, color = if (active) CameraBlack else CameraTextPrimary)
      }
    }
  }
}

@Composable
private fun TopParameterCapsule(params: ToneStyleParams, onReset: () -> Unit, modifier: Modifier = Modifier) {
  val toneNum = (params.toneShift * 100f).roundToInt()
  val colorNum = (params.colorShift * 100f).roundToInt()
  val intNum = params.intensity.roundToInt()
  val modified = !params.isDefaultForPreset
  Row(
    modifier = modifier.clip(CircleShape).background(Color(0x99101216))
      .border(0.75.dp, if (modified) CameraAmber.copy(alpha = 0.55f) else CameraGlassBorder, CircleShape)
      .padding(horizontal = 10.dp, vertical = 6.dp).testTag("top_parameter_capsule"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Text("${stringResource(R.string.label_tone_axis)} ${formatSigned(toneNum)}", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = if (abs(toneNum) >= 2) CameraAmber else CameraTextPrimary)
    Text("·", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = CameraTextSecondary)
    Text("${stringResource(R.string.label_color_axis)} ${formatSigned(colorNum)}", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = if (abs(colorNum) >= 2) CameraAmber else CameraTextPrimary)
    Text("·", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = CameraTextSecondary)
    Text("${stringResource(R.string.label_intensity_axis)} $intNum", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary)
    if (modified) Icon(Icons.Rounded.Refresh, stringResource(R.string.action_reset), tint = CameraAmber, modifier = Modifier.size(16.dp).clickable(onClick = onReset).testTag("reset_style_button"))
  }
}

@Composable
private fun SubStyleIndicatorRow(currentPreset: FilterPreset, isPadOpen: Boolean, onSelectPreset: (FilterPreset) -> Unit, onTogglePad: () -> Unit) {
  Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
    Spacer(Modifier.width(64.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
      Text(stringResource(currentPreset.nameRes), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = CameraAmber, modifier = Modifier.testTag("current_substyle_name"))
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("style_pagination_dots")) {
        FilterPreset.entries.forEach { preset ->
          val active = preset == currentPreset
          Box(Modifier.size(if (active) 7.dp else 5.dp).clip(CircleShape).background(if (active) CameraAmber else CameraTextSecondary.copy(alpha = 0.5f)).clickable { onSelectPreset(preset) })
        }
      }
    }
    Row(
      modifier = Modifier.width(64.dp).clip(CircleShape).background(if (isPadOpen) CameraAmber.copy(alpha = 0.2f) else Color(0x8816181D))
        .border(0.75.dp, if (isPadOpen) CameraAmber else CameraGlassBorder, CircleShape).clickable(onClick = onTogglePad).padding(horizontal = 8.dp, vertical = 5.dp).testTag("toggle_style_panel_button"),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
      Icon(Icons.Rounded.Tune, stringResource(R.string.style_panel_title), tint = if (isPadOpen) CameraAmber else CameraTextPrimary, modifier = Modifier.size(14.dp))
      Icon(if (isPadOpen) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp, null, tint = if (isPadOpen) CameraAmber else CameraTextPrimary, modifier = Modifier.size(14.dp))
    }
  }
}

@Composable
private fun FocalLensBar(selectedLens: FocalLens, currentZoomRatio: Float, minZoomRatio: Float, maxZoomRatio: Float, iconRot: Float, onSelectLens: (FocalLens) -> Unit) {
  Row(modifier = Modifier.clip(CircleShape).background(Color(0x99101216)).border(0.6.dp, CameraGlassBorder, CircleShape).padding(horizontal = 5.dp, vertical = 3.dp).testTag("focal_lens_bar"), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
    FocalLens.entries.forEach { lens ->
      val supported = lens.ratio >= minZoomRatio - 0.05f && lens.ratio <= maxZoomRatio + 0.05f
      val selected = selectedLens == lens
      val label = if (selected && abs(currentZoomRatio - lens.ratio) > 0.12f) String.format(Locale.US, "%.1fx", currentZoomRatio) else lens.label
      Box(modifier = Modifier.size(42.dp, 32.dp).clip(CircleShape).background(if (selected) CameraAmber else Color.Transparent).clickable(enabled = supported) { onSelectLens(lens) }.testTag("lens_${lens.label}"), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = when { selected -> CameraBlack; supported -> CameraTextPrimary; else -> CameraTextSecondary.copy(alpha = 0.35f) }, modifier = Modifier.rotate(iconRot))
      }
    }
  }
}

@Composable
private fun BottomShutterDeck(isCapturing: Boolean, isCompositionReady: Boolean, bestTakeProgress: Float, latestThumbnail: Bitmap?, sessionCount: Int, iconRotation: Float, onCaptureClick: () -> Unit, onSwitchCameraClick: () -> Unit, onThumbnailClick: () -> Unit) {
  Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
    Box(modifier = Modifier.size(50.dp).clip(RoundedCornerShape(13.dp)).background(CameraSurfaceElevated.copy(alpha = 0.85f)).border(1.dp, CameraGlassBorder, RoundedCornerShape(13.dp)).clickable(onClick = onThumbnailClick).testTag("gallery_thumbnail_button"), contentAlignment = Alignment.Center) {
      if (latestThumbnail != null && !latestThumbnail.isRecycled) {
        Image(latestThumbnail.asImageBitmap(), stringResource(R.string.cd_open_last_photo), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().rotate(iconRotation))
        if (sessionCount > 1) {
          Box(modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).clip(CircleShape).background(CameraBlack.copy(alpha = 0.72f)).padding(horizontal = 4.dp, vertical = 1.dp)) {
            Text("$sessionCount", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary)
          }
        }
      } else {
        Icon(Icons.Rounded.PhotoLibrary, stringResource(R.string.cd_open_last_photo), tint = CameraTextSecondary.copy(alpha = 0.7f), modifier = Modifier.size(21.dp).rotate(iconRotation))
      }
    }

    ShutterButtonRing(isCapturing, isCompositionReady, bestTakeProgress, onCaptureClick)

    IconButton(onClick = onSwitchCameraClick, modifier = Modifier.size(50.dp).clip(CircleShape).background(CameraSurfaceElevated.copy(alpha = 0.85f)).border(0.75.dp, CameraGlassBorder, CircleShape).testTag("switch_camera_button")) {
      Icon(Icons.Rounded.Cameraswitch, stringResource(R.string.cd_switch_camera), tint = CameraTextPrimary, modifier = Modifier.size(23.dp).rotate(iconRotation))
    }
  }
}

@Composable
private fun ShutterButtonRing(isCapturing: Boolean, isCompositionReady: Boolean, bestTakeProgress: Float = 0f, onCaptureClick: () -> Unit) {
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val scale by animateFloatAsState(if (pressed) 0.90f else 1f, spring(stiffness = 700f), label = "s")
  val ringColor: Color; val ringWidthDp: Float
  if (isCompositionReady && !isCapturing) {
    val pulse by rememberInfiniteTransition(label = "breath").animateFloat(0.45f, 1.0f, infiniteRepeatable(tween(750), RepeatMode.Reverse), label = "a")
    ringColor = CameraSuccess.copy(alpha = pulse); ringWidthDp = 3.5f + pulse * 1.5f
  } else {
    ringColor = CameraTextPrimary; ringWidthDp = 3.5f
  }
  Box(modifier = Modifier.size(76.dp).scale(scale), contentAlignment = Alignment.Center) {
    Box(modifier = Modifier.fillMaxSize().clip(CircleShape).border(ringWidthDp.dp, ringColor, CircleShape).padding(6.dp).clip(CircleShape).background(if (isCapturing) CameraAmber else CameraTextPrimary).clickable(interactionSource = interaction, indication = null, enabled = !isCapturing, onClick = onCaptureClick).testTag("shutter_button"), contentAlignment = Alignment.Center) {
      if (isCapturing) CircularProgressIndicator(color = CameraBlack, strokeWidth = 2.5.dp, modifier = Modifier.size(24.dp))
    }
    if (bestTakeProgress > 0.02f && !isCapturing) {
      Canvas(modifier = Modifier.fillMaxSize()) {
        drawArc(
          color = CameraSuccess,
          startAngle = -90f,
          sweepAngle = 360f * bestTakeProgress,
          useCenter = false,
          style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
        )
      }
    }
  }
}

private fun formatSigned(v: Int) = if (v > 0) "+$v" else "$v"
