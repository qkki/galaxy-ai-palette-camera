package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import com.example.camera.CameraHardwareOptimizer
import com.example.camera.CameraViewModel
import com.example.camera.FilterPreset
import com.example.camera.FocalLens
import com.example.camera.HighResSaliencyCrop
import com.example.composition.CompositionGuidanceEngine
import com.example.composition.CompositionHintType
import com.example.composition.CompositionPreferences
import com.example.composition.CompositionSceneType
import com.example.composition.DepthClutterMap
import com.example.composition.DetectedSubject
import com.example.composition.DirectorCueType
import com.example.composition.FaceExpressionState
import com.example.composition.FrameDimensions
import com.example.composition.LevelMode
import com.example.composition.LightingStats
import com.example.composition.NormalizedRect
import com.example.composition.SemanticDiagnosis
import com.example.composition.SemanticSceneBrain
import com.example.composition.SensorTiltState
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("ToneCam", context.getString(R.string.app_name))
    assertFalse(context.getString(R.string.badge_ae_af_lock).isBlank())
    assertFalse(context.getString(R.string.comp_hint_portrait_zooming).isBlank())
    assertEquals("3:4", context.getString(R.string.ratio_badge_3_4))
  }

  @Test
  fun `preset stepping and reset behave accurately`() {
    val vm = CameraViewModel()
    assertEquals(FilterPreset.NATURAL, vm.uiState.value.styleParams.preset)
    vm.stepPreset(1)
    assertEquals(FilterPreset.FUJI_PORTRAIT, vm.uiState.value.styleParams.preset)
    vm.updateStyleAxis(0.8f, -0.6f)
    assertFalse(vm.uiState.value.styleParams.isDefaultForPreset)
    vm.resetStyle()
    assertTrue(vm.uiState.value.styleParams.isDefaultForPreset)
  }

  @Test
  fun `continuous zoom and focal lens clamp to bounds`() {
    val vm = CameraViewModel()
    vm.updateZoomBounds(0.6f, 100f)
    vm.selectLens(FocalLens.TELE_5X)
    assertEquals(5.0f, vm.uiState.value.currentZoomRatio, 0.001f)
    vm.syncLiveZoom(7.5f)
    assertEquals(7.5f, vm.uiState.value.currentZoomRatio, 0.001f)
    assertTrue(vm.uiState.value.isContinuousZoom)
    vm.toggleCameraFacing()
    assertEquals(1.0f, vm.uiState.value.currentZoomRatio, 0.001f)
    assertEquals(FocalLens.WIDE, vm.uiState.value.selectedLens)
  }

  @Test
  fun `capture resolution ranker prioritizes 12MP, 24MP, 50MP, and 200MP tiers`() {
    val fullHardwareSizes = listOf(
      Size(2048, 1536),
      Size(3840, 2880), // 11.06MP - must be outranked by 4000x3000 (12MP) and 4080x3060 (12.5MP)
      Size(4000, 3000),
      Size(4080, 3060),
      Size(5792, 4344),
      Size(8160, 6120),
      Size(16320, 12240),
    )
    val best12Mp = CameraHardwareOptimizer.rankSizesForTier(fullHardwareSizes, com.example.camera.ResolutionTier.MP_12).first()
    assertTrue(best12Mp.width.toLong() * best12Mp.height >= 12_000_000L)
    assertEquals(Size(5792, 4344), CameraHardwareOptimizer.rankSizesForTier(fullHardwareSizes, com.example.camera.ResolutionTier.MP_24).first())
    assertEquals(Size(8160, 6120), CameraHardwareOptimizer.rankSizesForTier(fullHardwareSizes, com.example.camera.ResolutionTier.MP_50).first())
    assertEquals(Size(16320, 12240), CameraHardwareOptimizer.rankSizesForTier(fullHardwareSizes, com.example.camera.ResolutionTier.MP_200).first())

    val tiers = listOf(
      com.example.camera.ResolutionTier.MP_12,
      com.example.camera.ResolutionTier.MP_24,
      com.example.camera.ResolutionTier.MP_50,
      com.example.camera.ResolutionTier.MP_200,
    )
    val vm = CameraViewModel()
    vm.updateZoomBounds(0.6f, 100f)
    vm.selectLens(FocalLens.TELE_3X)
    vm.updateActiveResolution(16320, 12240, supportedTiers = tiers, physicalId = "2")
    assertEquals(200, vm.uiState.value.activeMegapixels)
    assertTrue(vm.uiState.value.preferHighResMode)

    // Selecting 200MP automatically moves 3x lens to 1x (200MP HP2 sensor)
    vm.selectResolutionTier(com.example.camera.ResolutionTier.MP_200)
    assertEquals(com.example.camera.ResolutionTier.MP_200, vm.uiState.value.selectedResolutionTier)
    assertEquals(FocalLens.WIDE, vm.uiState.value.selectedLens)

    vm.selectResolutionTier(com.example.camera.ResolutionTier.MP_12)
    assertFalse(vm.uiState.value.preferHighResMode)
  }

  @Test
  fun `visual inertial tracker and 3d aesthetic gradient optimizer solve gaze-room and parallax`() {
    val vio = com.example.composition.VisualInertialTracker()
    val size = com.example.composition.VisualInertialTracker.GRID_SIZE
    val grid1 = FloatArray(size) { idx -> (idx % 16) / 16f }
    val grid2 = FloatArray(size) { idx -> ((idx + 1) % 16) / 16f }
    val box = NormalizedRect(0.35f, 0.3f, 0.6f, 0.7f)
    vio.updateFrame(grid1, box, 0f, 0f, 0f, 70)
    vio.updateFrame(grid2, box, 0.02f, 0f, 0f, 86)
    val state = vio.updateFrame(grid1, box, 0.0f, 0f, 0f, 75)
    assertTrue(state.rememberedBestScore >= 86)
    assertTrue(state.parallaxSeparation in 0f..1f)

    val subjectFacingLeft = DetectedSubject(
      box = NormalizedRect(0.40f, 0.25f, 0.65f, 0.65f),
      scene = CompositionSceneType.PORTRAIT,
      confidence = 0.94f,
      frameDimensions = FrameDimensions(480, 640),
      expression = FaceExpressionState(eulerY = 22f, eulerZ = 1f, smilingProb = 0.8f, eyesOpenProb = 0.96f, isNaturalPeak = true),
    )
    val grad = com.example.composition.AestheticGradientOptimizer.solveOptimalViewpoint(
      subject = subjectFacingLeft,
      baseTarget = 0.333f to 0.333f,
      tilt = SensorTiltState(rollDegrees = 0.2f, isLeveled = true, isSteady = true),
      clutter = DepthClutterMap(lighting = LightingStats(0.5f, 0.2f), bgClutterLeft = 0.1f, bgClutterRight = 0.1f, headRegionClutter = 0.05f, isBacklit = false, clearSideDirection = 0),
      directive = com.example.composition.SemanticDirective(),
      currentZoom = 1.0f,
      maxZoom = 10f,
    )
    assertTrue(grad.fieldScore in 45..99)
    // With +22 deg eulerY gaze bias (+0.045f), optimal X shifts right of 0.333f to preserve Looking Room
    assertTrue(grad.optimalTargetX > 0.35f)
  }

  @Test
  fun `empty session album falls back to system gallery launcher`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val vm = CameraViewModel()
    var fallbackCalled = false
    vm.openAlbum(context) { fallbackCalled = true }
    assertTrue(fallbackCalled)
    assertNull(vm.uiState.value.latestPhoto)
  }

  @Test
  fun `ai composition defaults and auto-lens auto-best-take preferences persist`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertFalse(CompositionPreferences.isEnabledFlow(context).first())
    CompositionPreferences.setEnabled(context, true)
    assertTrue(CompositionPreferences.isEnabledFlow(context).first())
    CompositionPreferences.setEnabled(context, false)
    assertFalse(CompositionPreferences.isEnabledFlow(context).first())

    assertTrue(CompositionPreferences.isAutoLensEnabledFlow(context).first())
    CompositionPreferences.setAutoLensEnabled(context, false)
    assertFalse(CompositionPreferences.isAutoLensEnabledFlow(context).first())
    CompositionPreferences.setAutoLensEnabled(context, true)

    assertFalse(CompositionPreferences.isAutoBestTakeEnabledFlow(context).first())
    CompositionPreferences.setAutoBestTakeEnabled(context, true)
    assertTrue(CompositionPreferences.isAutoBestTakeEnabledFlow(context).first())
    CompositionPreferences.setAutoBestTakeEnabled(context, false)
  }

  @Test
  fun `composition guidance supports 6-dof ar target lock, portrait auto-zoom, and best take`() {
    val disabled = CompositionGuidanceEngine.evaluate(false, SensorTiltState(isSteady = false), null)
    assertFalse(disabled.isEnabled)

    val smallPortrait = DetectedSubject(
      box = NormalizedRect(0.42f, 0.35f, 0.58f, 0.55f),
      scene = CompositionSceneType.PORTRAIT,
      confidence = 0.95f,
      frameDimensions = FrameDimensions(480, 640),
    )
    val autoZoomState = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 0.3f, mode = LevelMode.HORIZONTAL, isLeveled = true, isSteady = true),
      subject = smallPortrait,
      isBackCamera = true,
      currentZoomRatio = 1.0f,
      maxZoomRatio = 10.0f,
    )
    assertTrue(autoZoomState.isPortraitModeActive)
    assertNotNull(autoZoomState.suggestedZoomRatio)
    assertTrue(autoZoomState.suggestedZoomRatio!! > 1.5f)
    assertEquals(CompositionHintType.PORTRAIT_ZOOMING, autoZoomState.hint)

    val framedPortrait = DetectedSubject(
      box = NormalizedRect(0.20f, 0.16f, 0.46f, 0.56f),
      scene = CompositionSceneType.PORTRAIT,
      confidence = 0.95f,
      frameDimensions = FrameDimensions(480, 640),
      expression = FaceExpressionState(eulerY = 8f, eulerZ = 2f, smilingProb = 0.72f, eyesOpenProb = 0.95f, isNaturalPeak = true),
    )
    val readyState = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 0.4f, mode = LevelMode.HORIZONTAL, isLeveled = true, isSteady = true),
      subject = framedPortrait,
      autoBestTakeEnabled = true,
    )
    assertNull(readyState.suggestedZoomRatio)
    assertTrue(readyState.arTarget.isLocked)
    assertEquals(0f, readyState.arTarget.offsetX, 0.001f)
    assertTrue(readyState.isOptimalReady)
    assertTrue(readyState.isBestTakeReady)
    assertEquals(CompositionHintType.PORTRAIT_READY, readyState.hint)
    assertTrue(readyState.availablePlans.size >= 4)
    assertTrue(readyState.aestheticScore >= 85)

    // Dual-threshold Schmitt trigger hysteresis: holds lock across minor 0.11 displacement & 5.2 deg roll
    val slightDrift = framedPortrait.copy(box = NormalizedRect(0.28f, 0.16f, 0.54f, 0.56f))
    val heldLock = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 5.2f, mode = LevelMode.HORIZONTAL, isLeveled = false, isSteady = true, shakeScore = 0.8f),
      subject = slightDrift,
      committedTargetOverride = readyState.targetPoint,
      previousLocked = true,
    )
    assertTrue(heldLock.arTarget.isLocked)
    assertTrue(heldLock.isOptimalReady)

    // Strict enter tolerance rejects entering lock at 0.085 dist / 3.5 deg roll when unlocked
    val looseUnlocked = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 3.5f, mode = LevelMode.HORIZONTAL, isLeveled = false, isSteady = true),
      subject = slightDrift,
      committedTargetOverride = 0.333f to 0.333f,
      previousLocked = false,
    )
    assertFalse(looseUnlocked.arTarget.isLocked)

    // Strict enter succeeds cleanly within 0.072 dist & 2.5 deg roll
    val crispUnlocked = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 2.2f, mode = LevelMode.HORIZONTAL, isLeveled = true, isSteady = true),
      subject = framedPortrait.copy(box = NormalizedRect(0.22f, 0.16f, 0.48f, 0.56f)),
      committedTargetOverride = 0.333f to 0.333f,
      previousLocked = false,
    )
    assertTrue(crispUnlocked.arTarget.isLocked)

    // Lens transition guard pauses locking & auto-capture cleanly
    val transitioning = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 0.2f, isLeveled = true, isSteady = true),
      subject = framedPortrait,
      previousLocked = true,
      isLensTransitioning = true,
    )
    assertTrue(transitioning.isLensTransitioning)
    assertFalse(transitioning.arTarget.isLocked)
    assertFalse(transitioning.isBestTakeReady)

    // Releases cleanly when shifted well outside 0.145 exit radius
    val farSubject = framedPortrait.copy(box = NormalizedRect(0.46f, 0.16f, 0.72f, 0.56f))
    val releasedLock = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 0.4f, mode = LevelMode.HORIZONTAL, isLeveled = true, isSteady = true),
      subject = farSubject,
      committedTargetOverride = 0.333f to 0.333f,
      previousLocked = true,
    )
    assertFalse(releasedLock.arTarget.isLocked)
  }

  @Test
  fun `semantic scene brain detects crowded background telephoto switch and director cues`() {
    val brain = SemanticSceneBrain()
    try {
      val portraitSubject = DetectedSubject(
        box = NormalizedRect(0.32f, 0.25f, 0.62f, 0.62f),
        scene = CompositionSceneType.PORTRAIT,
        confidence = 0.92f,
        frameDimensions = FrameDimensions(480, 640),
        expression = FaceExpressionState(eulerY = 1.0f, eulerZ = 0.5f, smilingProb = 0.2f, eyesOpenProb = 0.9f, isNaturalPeak = false),
      )
      val busyClutter = DepthClutterMap(
        lighting = LightingStats(0.45f, 0.25f),
        bgClutterLeft = 0.34f,
        bgClutterRight = 0.14f,
        headRegionClutter = 0.12f,
        isBacklit = false,
        clearSideDirection = 1,
      )
      val directive = brain.evaluateSemanticDirective(
        subject = portraitSubject,
        clutter = busyClutter,
        currentZoom = 1.0f,
        maxZoom = 10.0f,
        sceneLabels = emptySet(),
      )
      assertEquals(SemanticDiagnosis.CROWDED_BG, directive.diagnosis)
      assertEquals(3.0f, directive.recommendedZoom ?: 0f, 0.01f)
      assertTrue(directive.shiftX > 0f)
      assertEquals(DirectorCueType.CHIN_RIGHT_10, directive.directorCue)

      val backlitDirective = brain.evaluateSemanticDirective(
        subject = portraitSubject,
        clutter = busyClutter.copy(isBacklit = true),
        currentZoom = 3.0f,
        maxZoom = 10.0f,
        sceneLabels = emptySet(),
      )
      assertEquals(SemanticDiagnosis.BACKLIT_PORTRAIT, backlitDirective.diagnosis)
    } finally {
      brain.release()
    }
  }

  @Test
  fun `high res saliency crop enforces strict 3 to 4 ratio and levels tilt`() {
    val portrait16by9 = Bitmap.createBitmap(900, 1600, Bitmap.Config.ARGB_8888).apply {
      eraseColor(Color.DKGRAY)
    }
    val strict34 = HighResSaliencyCrop.enforceThreeFourRatio(portrait16by9)
    assertEquals(0.75f, strict34.width.toFloat() / strict34.height, 0.01f)
    if (strict34 !== portrait16by9) strict34.recycle()
    portrait16by9.recycle()

    val source43 = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888).apply {
      eraseColor(Color.GRAY)
    }
    val leveled = HighResSaliencyCrop.applyHorizonAndGoldenCrop(
      source = source43,
      rollDegrees = 3.2f,
      subjectCenterNormalized = 0.38f to 0.36f,
      targetPointNormalized = 0.333f to 0.333f,
    )
    assertTrue(leveled.width in 900..1200)
    assertTrue(leveled.height in 1200..1600)
    assertEquals(0.75f, leveled.width.toFloat() / leveled.height, 0.02f)
    assertTrue(abs(leveled.width * 4 - leveled.height * 3) <= 12)
    leveled.recycle()
    source43.recycle()

    // 12MP (4000x3000) under normal tilt MUST NOT shrink to 11MP via saliency margin crop
    val shot12Mp = Bitmap.createBitmap(4000, 3000, Bitmap.Config.RGB_565)
    val preserved12Mp = HighResSaliencyCrop.applyHorizonAndGoldenCrop(
      source = shot12Mp,
      rollDegrees = 1.2f,
      subjectCenterNormalized = 0.40f to 0.40f,
      targetPointNormalized = 0.333f to 0.333f,
    )
    assertEquals(12_000_000L, preserved12Mp.width.toLong() * preserved12Mp.height)
    if (preserved12Mp !== shot12Mp) preserved12Mp.recycle()
    shot12Mp.recycle()
  }

  @Test
  fun `multi-scheme selection, voice preference, and ai retouch work properly`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertFalse(CompositionPreferences.isVoiceEnabledFlow(context).first())
    CompositionPreferences.setVoiceEnabled(context, true)
    assertTrue(CompositionPreferences.isVoiceEnabledFlow(context).first())
    CompositionPreferences.setVoiceEnabled(context, false)

    CompositionPreferences.setSelectedScheme(context, com.example.composition.CompositionScheme.HALF_PORTRAIT)
    assertEquals(com.example.composition.CompositionScheme.HALF_PORTRAIT, CompositionPreferences.selectedSchemeFlow(context).first())
    CompositionPreferences.setSelectedScheme(context, com.example.composition.CompositionScheme.AUTO_SMART)

    val bmp = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply {
      eraseColor(Color.rgb(128, 128, 128))
    }
    val score = com.example.camera.AiRetouchEngine.scoreThumbnailAesthetics(bmp, 90)
    assertTrue(score in 50..99)
    val retouched = com.example.camera.AiRetouchEngine.renderRetouch(bmp, com.example.camera.RetouchStyle.SUBJECT_FOCUS_BLUR)
    assertEquals(80, retouched.width)
    assertEquals(80, retouched.height)
    retouched.recycle()
    bmp.recycle()
  }
}
