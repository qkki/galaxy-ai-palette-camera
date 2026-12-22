package com.example.ui.components

import android.os.SystemClock
import android.util.Log
import android.util.Range
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.camera.CameraHardwareOptimizer
import com.example.camera.FocalLens
import com.example.camera.GlToneSurfaceProcessor
import com.example.camera.PhotoProcessor
import com.example.camera.ResolutionTier
import com.example.camera.SuperResolutionEngine
import com.example.camera.ToneStyleParams
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraBlack
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun CameraViewfinder(
  isBackCamera: Boolean,
  selectedLens: FocalLens,
  flashMode: Int,
  resolutionTier: ResolutionTier,
  zoomRatio: Float,
  isContinuousZoom: Boolean,
  targetRotation: Int,
  showGrid: Boolean,
  styleParams: ToneStyleParams,
  captureTrigger: Int,
  imageAnalysisEnabled: Boolean = false,
  analyzerFactory: (() -> ImageAnalysis.Analyzer?)? = null,
  overlayContent: @Composable () -> Unit = {},
  onZoomBoundsKnown: (minZoom: Float, maxZoom: Float) -> Unit,
  onResolutionBound: (width: Int, height: Int, supportedTiers: List<ResolutionTier>, physicalId: String?) -> Unit,
  onLiveZoomSync: (Float) -> Unit,
  onManualZoomGesture: () -> Unit = {},
  onSwipeFilter: (delta: Int) -> Unit,
  onCaptureStarted: () -> Unit,
  onCapturedBytes: (bytes: ByteArray, rotation: Int, isFront: Boolean, params: ToneStyleParams) -> Unit,
  onBurstCapturedBytes: (frames: List<SuperResolutionEngine.BurstFrame>, targetTier: ResolutionTier, isFront: Boolean, params: ToneStyleParams) -> Unit = { _, _, _, _ -> },
  onCaptureError: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val density = LocalDensity.current
  val haptic = LocalHapticFeedback.current

  val glProcessor = remember { GlToneSurfaceProcessor() }
  val captureExecutor = remember { Executors.newSingleThreadExecutor() }
  val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

  var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
  var boundCamera by remember { mutableStateOf<Camera?>(null) }
  var imageCaptureRef by remember { mutableStateOf<ImageCapture?>(null) }
  var imageAnalysisRef by remember { mutableStateOf<ImageAnalysis?>(null) }
  var isSuperResBurstCapture by remember { mutableStateOf(false) }
  var baseZoomMultiplier by remember { mutableFloatStateOf(1.0f) }
  var minLogicalZoom by remember { mutableFloatStateOf(0.6f) }
  var maxLogicalZoom by remember { mutableFloatStateOf(10f) }
  var liveDisplayZoom by remember { mutableFloatStateOf(1.0f) }

  var focusPoint by remember { mutableStateOf<Offset?>(null) }
  var isAeAfLocked by remember { mutableStateOf(false) }
  var exposureRange by remember { mutableStateOf(Range(0, 0)) }
  var exposureStep by remember { mutableFloatStateOf(0.1f) }
  var exposureIndex by remember { mutableIntStateOf(0) }
  val focusScale = remember { Animatable(1.3f) }
  var shutterFlash by remember { mutableStateOf(false) }
  val animatedZoom = remember { Animatable(1.0f) }

  LaunchedEffect(styleParams) { glProcessor.updateParams(styleParams) }

  // Dynamically keep ImageCapture and ImageAnalysis rotations synced with physical orientation without rebinding!
  LaunchedEffect(targetRotation, imageCaptureRef, imageAnalysisRef) {
    imageCaptureRef?.targetRotation = targetRotation
    imageAnalysisRef?.targetRotation = targetRotation
  }

  LaunchedEffect(zoomRatio, isContinuousZoom, baseZoomMultiplier, boundCamera) {
    val cam = boundCamera ?: return@LaunchedEffect
    if (!isContinuousZoom) {
      animatedZoom.snapTo(liveDisplayZoom)
      animatedZoom.animateTo(zoomRatio, tween(210)) {
        liveDisplayZoom = value
        val hwRatio = (value / baseZoomMultiplier).coerceIn(minLogicalZoom, maxLogicalZoom)
        cam.cameraControl.setZoomRatio(hwRatio)
      }
    }
  }

  LaunchedEffect(flashMode, imageCaptureRef) { imageCaptureRef?.flashMode = flashMode }

  LaunchedEffect(captureTrigger) {
    if (captureTrigger <= 0) return@LaunchedEffect
    val imageCapture = imageCaptureRef ?: return@LaunchedEffect
    imageCapture.targetRotation = targetRotation
    onCaptureStarted()
    shutterFlash = true
    scope.launch { delay(80); shutterFlash = false }
    val paramsSnap = styleParams
    val frontSnap = !isBackCamera
    val tierSnap = resolutionTier
    val runBurst = isSuperResBurstCapture && !frontSnap && tierSnap.targetMp >= 24

    if (!runBurst) {
      imageCapture.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
          val (bytes, rotation) = PhotoProcessor.extractJpegBytes(image)
          onCapturedBytes(bytes, rotation, frontSnap, paramsSnap)
        }
        override fun onError(exception: ImageCaptureException) {
          Log.e("CameraViewfinder", "Capture failed", exception)
          onCaptureError()
        }
      })
    } else {
      val burstStartMs = SystemClock.elapsedRealtime()
      val collected = ArrayList<SuperResolutionEngine.BurstFrame>(3)
      fun captureNext(remaining: Int) {
        imageCapture.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
          override fun onCaptureSuccess(image: ImageProxy) {
            val (bytes, rotation) = PhotoProcessor.extractJpegBytes(image)
            collected.add(SuperResolutionEngine.BurstFrame(bytes, rotation))
            val elapsed = SystemClock.elapsedRealtime() - burstStartMs
            if (remaining > 1 && elapsed < 420L) {
              captureNext(remaining - 1)
            } else {
              onBurstCapturedBytes(collected.toList(), tierSnap, frontSnap, paramsSnap)
            }
          }
          override fun onError(exception: ImageCaptureException) {
            if (collected.isNotEmpty()) {
              onBurstCapturedBytes(collected.toList(), tierSnap, frontSnap, paramsSnap)
            } else {
              Log.e("CameraViewfinder", "Burst capture failed", exception)
              onCaptureError()
            }
          }
        })
      }
      captureNext(3)
    }
  }

  DisposableEffect(Unit) {
    onDispose { glProcessor.release(); captureExecutor.shutdown(); analysisExecutor.shutdown() }
  }

  // Keep ONE logical Multi-Camera session bound across 0.6x/1x/3x/5x lens switches -> ZERO black screen!
  val effectiveBindTier = remember(isBackCamera, resolutionTier, context) {
    if (!isBackCamera) ResolutionTier.MP_12
    else {
      val supported = CameraHardwareOptimizer.inspectBackHardware(context).supportedTiers
      if (resolutionTier in supported) resolutionTier else supported.lastOrNull() ?: ResolutionTier.MP_12
    }
  }
  LaunchedEffect(isBackCamera, effectiveBindTier, imageAnalysisEnabled, previewViewRef, lifecycleOwner) {
    val previewView = previewViewRef ?: return@LaunchedEffect
    isAeAfLocked = false; focusPoint = null; exposureIndex = 0
    val providerFuture = ProcessCameraProvider.getInstance(context)
    providerFuture.addListener({
      val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
      previewView.post {
        runCatching {
          val analysis = if (imageAnalysisEnabled) {
            analyzerFactory?.invoke()?.let { CameraHardwareOptimizer.buildLowResAnalysis(targetRotation, analysisExecutor, it) }
          } else null

          val res = CameraHardwareOptimizer.bindSafely(
            context = context,
            provider = provider,
            lifecycleOwner = lifecycleOwner,
            previewView = previewView,
            isBackCamera = isBackCamera,
            selectedLens = selectedLens,
            isContinuousZoom = false,
            flashMode = flashMode,
            resolutionTier = effectiveBindTier,
            targetRotation = targetRotation,
            glProcessor = glProcessor,
            imageAnalysis = analysis,
          )
          boundCamera = res.camera
          imageCaptureRef = res.imageCapture
          imageAnalysisRef = res.imageAnalysis
          isSuperResBurstCapture = res.isSuperResBurstCapture
          baseZoomMultiplier = res.baseZoomMultiplier

          val initDisplayZoom = if (isBackCamera) zoomRatio else 1.0f
          liveDisplayZoom = initDisplayZoom
          scope.launch { animatedZoom.snapTo(initDisplayZoom) }

          onResolutionBound(
            res.activeWidth,
            res.activeHeight,
            res.profile.supportedTiers,
            res.activePhysicalId,
          )
          val exp = res.camera.cameraInfo.exposureState
          exposureRange = if (exp.isExposureCompensationSupported) exp.exposureCompensationRange else Range(0, 0)
          exposureStep = exp.exposureCompensationStep.toFloat().coerceAtLeast(0.05f)
          exposureIndex = exp.exposureCompensationIndex
          var appliedInitialZoom = false
          res.camera.cameraInfo.zoomState.observe(lifecycleOwner) { zs ->
            minLogicalZoom = zs.minZoomRatio
            maxLogicalZoom = zs.maxZoomRatio
            if (!appliedInitialZoom) {
              appliedInitialZoom = true
              val initialHw = (initDisplayZoom / res.baseZoomMultiplier).coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
              if (abs(zs.zoomRatio - initialHw) > 0.05f) {
                res.camera.cameraControl.setZoomRatio(initialHw)
              }
            }
            val effectiveMin = if (res.baseZoomMultiplier > 1.05f) 0.6f else zs.minZoomRatio
            val effectiveMax = zs.maxZoomRatio * res.baseZoomMultiplier
            onZoomBoundsKnown(effectiveMin, effectiveMax)
          }
        }.onFailure { Log.e("CameraViewfinder", "Camera bind failed", it) }
      }
    }, ContextCompat.getMainExecutor(context))
  }

  BoxWithConstraints(
    modifier = modifier.fillMaxSize().background(Color.Black).testTag("camera_viewfinder"),
    contentAlignment = Alignment.Center,
  ) {
    val frameAspect = if (maxWidth <= maxHeight) 3f / 4f else 4f / 3f
    val fitByWidth = (maxWidth / frameAspect) <= maxHeight
    val frameMod = if (fitByWidth) Modifier.fillMaxWidth().aspectRatio(frameAspect)
    else Modifier.fillMaxHeight().aspectRatio(frameAspect)

    Box(modifier = frameMod.clip(RoundedCornerShape(4.dp))) {
      AndroidView(
        factory = { ctx ->
          PreviewView(ctx).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            keepScreenOn = true
            previewViewRef = this
          }
        },
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
          val touchSlop = viewConfiguration.touchSlop.coerceAtLeast(18f)
          val longPressTimeout = viewConfiguration.longPressTimeoutMillis.coerceIn(320L, 480L)
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pressStart = SystemClock.uptimeMillis()
            var totalDx = 0f; var totalDy = 0f; var mode = 0; var swiped = false; var evAcc = 0f

            while (true) {
              val elapsed = SystemClock.uptimeMillis() - pressStart
              val event = if (mode == 0 && elapsed < longPressTimeout) {
                withTimeoutOrNull((longPressTimeout - elapsed).coerceAtLeast(10L)) { awaitPointerEvent() }
              } else awaitPointerEvent()

              if (event == null) {
                mode = 4
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                focusPoint = down.position; isAeAfLocked = true
                scope.launch { focusScale.snapTo(1.38f); focusScale.animateTo(1.0f, tween(200)) }
                val pv = previewViewRef; val cam = boundCamera
                if (pv != null && cam != null) {
                  val pt = pv.meteringPointFactory.createPoint(down.position.x, down.position.y)
                  cam.cameraControl.startFocusAndMetering(
                    FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).disableAutoCancel().build()
                  )
                }
                continue
              }

              val pressed = event.changes.filter { it.pressed }
              if (pressed.isEmpty()) break

              if (pressed.size >= 2) {
                mode = 3
                val zc = event.calculateZoom()
                if (zc != 1f) {
                  val maxAllowed = maxLogicalZoom * baseZoomMultiplier
                  val minAllowed = if (baseZoomMultiplier > 1.05f) 0.6f else minLogicalZoom
                  val nz = (liveDisplayZoom * zc).coerceIn(minAllowed, maxAllowed)
                  liveDisplayZoom = nz
                  val hwRatio = (nz / baseZoomMultiplier).coerceIn(minLogicalZoom, maxLogicalZoom)
                  boundCamera?.cameraControl?.setZoomRatio(hwRatio)
                  onLiveZoomSync(nz); onManualZoomGesture()
                }
                event.changes.forEach { it.consume() }
              } else {
                val ch = pressed.first(); val d = ch.position - ch.previousPosition
                totalDx += d.x; totalDy += d.y
                if (mode == 0 && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                  mode = if (abs(totalDx) > abs(totalDy)) 1 else 2
                }
                when (mode) {
                  1 -> {
                    ch.consume()
                    if (!swiped && abs(totalDx) > 72f) {
                      swiped = true; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                      onSwipeFilter(if (totalDx < 0f) 1 else -1)
                    }
                  }
                  2 -> {
                    ch.consume()
                    if (abs(d.y) > 0.2f) {
                      val maxAllowed = maxLogicalZoom * baseZoomMultiplier
                      val minAllowed = if (baseZoomMultiplier > 1.05f) 0.6f else minLogicalZoom
                      val nz = (liveDisplayZoom * exp(-d.y * 0.0035f)).coerceIn(minAllowed, maxAllowed)
                      liveDisplayZoom = nz
                      val hwRatio = (nz / baseZoomMultiplier).coerceIn(minLogicalZoom, maxLogicalZoom)
                      boundCamera?.cameraControl?.setZoomRatio(hwRatio)
                      onLiveZoomSync(nz); onManualZoomGesture()
                    }
                  }
                  4 -> {
                    ch.consume()
                    if (exposureRange.upper > exposureRange.lower && abs(d.y) > 0.5f) {
                      evAcc += -d.y
                      val stepDelta = (evAcc / 14f).toInt()
                      if (stepDelta != 0) {
                        evAcc -= stepDelta * 14f
                        val idx = (exposureIndex + stepDelta).coerceIn(exposureRange.lower, exposureRange.upper)
                        if (idx != exposureIndex) { exposureIndex = idx; boundCamera?.cameraControl?.setExposureCompensationIndex(idx) }
                      }
                    }
                  }
                }
              }
            }

            if (mode == 0) {
              val pv = previewViewRef ?: return@awaitEachGesture
              val cam = boundCamera ?: return@awaitEachGesture
              val tapPos = down.position
              isAeAfLocked = false; exposureIndex = 0; cam.cameraControl.setExposureCompensationIndex(0)
              focusPoint = tapPos
              scope.launch {
                focusScale.snapTo(1.35f); focusScale.animateTo(1.0f, tween(180))
                delay(1400); if (focusPoint == tapPos && !isAeAfLocked) focusPoint = null
              }
              val pt = pv.meteringPointFactory.createPoint(tapPos.x, tapPos.y)
              cam.cameraControl.startFocusAndMetering(
                FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
              )
            }
          }
        },
      )

      if (showGrid) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          val c = Color.White.copy(alpha = 0.26f); val sw = 0.8.dp.toPx()
          drawLine(c, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), sw)
          drawLine(c, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), sw)
          drawLine(c, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), sw)
          drawLine(c, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), sw)
        }
      }

      overlayContent()

      focusPoint?.let { pt ->
        val boxPx = with(density) { 64.dp.toPx() }
        Canvas(modifier = Modifier.offset { IntOffset((pt.x - boxPx / 2f).roundToInt(), (pt.y - boxPx / 2f).roundToInt()) }.size(64.dp)) {
          val sz = size * focusScale.value; val inset = (size.width - sz.width) / 2f
          drawRoundRect(CameraAmber, Offset(inset, inset), sz, CornerRadius(8.dp.toPx()), Stroke(if (isAeAfLocked) 2.3.dp.toPx() else 1.6.dp.toPx()))
        }
      }

      AnimatedVisibility(visible = isAeAfLocked, enter = fadeIn(tween(150)), exit = fadeOut(tween(150)), modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp)) {
        val evText = String.format(Locale.US, "%+.1f EV", exposureIndex * exposureStep)
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xB3101216)).border(0.8.dp, CameraAmber.copy(alpha = 0.65f), RoundedCornerShape(20.dp)).padding(horizontal = 12.dp, vertical = 10.dp).testTag("ae_af_lock_panel"),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.clickable {
              isAeAfLocked = false; focusPoint = null; exposureIndex = 0
              boundCamera?.cameraControl?.cancelFocusAndMetering(); boundCamera?.cameraControl?.setExposureCompensationIndex(0)
            }.padding(vertical = 2.dp),
          ) {
            Icon(Icons.Rounded.Lock, null, tint = CameraAmber, modifier = Modifier.size(13.dp))
            Text(stringResource(R.string.badge_ae_af_lock), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = CameraAmber)
          }
          if (exposureRange.upper > exposureRange.lower) {
            Text(evText, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = Color.White)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              Icon(Icons.Rounded.WbSunny, null, tint = CameraAmber, modifier = Modifier.size(16.dp))
              Slider(
                value = exposureIndex.toFloat(),
                onValueChange = { v ->
                  val idx = v.roundToInt().coerceIn(exposureRange.lower, exposureRange.upper)
                  if (idx != exposureIndex) { exposureIndex = idx; boundCamera?.cameraControl?.setExposureCompensationIndex(idx) }
                },
                valueRange = exposureRange.lower.toFloat()..exposureRange.upper.toFloat(),
                modifier = Modifier.width(126.dp).testTag("exposure_slider"),
                colors = SliderDefaults.colors(thumbColor = CameraAmber, activeTrackColor = CameraAmber, inactiveTrackColor = CameraBlack),
              )
            }
          }
        }
      }

      AnimatedVisibility(visible = shutterFlash, enter = fadeIn(tween(35)), exit = fadeOut(tween(120))) {
        Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.45f)))
      }
    }
  }
}
