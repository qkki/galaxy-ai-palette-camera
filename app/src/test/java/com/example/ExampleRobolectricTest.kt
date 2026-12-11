package com.example

import android.content.Context
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import com.example.camera.CameraHardwareOptimizer
import com.example.camera.CameraViewModel
import com.example.camera.FilterPreset
import com.example.camera.FocalLens
import com.example.composition.CompositionGuidanceEngine
import com.example.composition.CompositionHintType
import com.example.composition.CompositionPreferences
import com.example.composition.CompositionSceneType
import com.example.composition.DetectedSubject
import com.example.composition.FrameDimensions
import com.example.composition.LevelMode
import com.example.composition.NormalizedRect
import com.example.composition.SensorTiltState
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
  fun `capture resolution ranker prioritizes 24MP then 50MP then 12MP and supports 12MP toggle`() {
    val with24Mp = listOf(Size(2048, 1536), Size(4000, 3000), Size(5792, 4344), Size(8160, 6120))
    assertEquals(Size(5792, 4344), CameraHardwareOptimizer.rankSizesForCapture(with24Mp, true).first())

    val without24Mp = listOf(Size(2048, 1536), Size(4000, 3000), Size(8160, 6120))
    assertEquals(Size(8160, 6120), CameraHardwareOptimizer.rankSizesForCapture(without24Mp, true).first())
    assertEquals(Size(4000, 3000), CameraHardwareOptimizer.rankSizesForCapture(without24Mp, false).first())

    val vm = CameraViewModel()
    vm.updateActiveResolution(8160, 6120, canToggle12MpAndMax = true)
    assertEquals(50, vm.uiState.value.activeMegapixels)
    assertTrue(vm.uiState.value.preferHighResMode)
    vm.toggleHighResMode()
    assertFalse(vm.uiState.value.preferHighResMode)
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
  fun `ai composition defaults to off and persists toggle`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertFalse(CompositionPreferences.isEnabledFlow(context).first())
    CompositionPreferences.setEnabled(context, true)
    assertTrue(CompositionPreferences.isEnabledFlow(context).first())
    CompositionPreferences.setEnabled(context, false)
    assertFalse(CompositionPreferences.isEnabledFlow(context).first())
  }

  @Test
  fun `composition guidance supports portrait detection, auto-zoom, and shutter ready`() {
    val disabled = CompositionGuidanceEngine.evaluate(false, SensorTiltState(isSteady = false), null)
    assertFalse(disabled.isEnabled)

    val smallPortrait = DetectedSubject(
      box = NormalizedRect(0.42f, 0.35f, 0.58f, 0.55f), // height 0.20 < 0.30 -> should trigger portrait auto-zoom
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
      box = NormalizedRect(0.20f, 0.16f, 0.46f, 0.56f), // height 0.40, aligned at (0.33, 0.36)
      scene = CompositionSceneType.PORTRAIT,
      confidence = 0.95f,
      frameDimensions = FrameDimensions(480, 640),
    )
    val readyState = CompositionGuidanceEngine.evaluate(
      isEnabled = true,
      tilt = SensorTiltState(rollDegrees = 0.4f, mode = LevelMode.HORIZONTAL, isLeveled = true, isSteady = true),
      subject = framedPortrait,
    )
    assertNull(readyState.suggestedZoomRatio)
    assertTrue(readyState.isOptimalReady)
    assertEquals(CompositionHintType.PORTRAIT_READY, readyState.hint)
    assertTrue(readyState.availablePlans.size >= 4)
    assertTrue(readyState.aestheticScore >= 85)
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

    val bmp = android.graphics.Bitmap.createBitmap(80, 80, android.graphics.Bitmap.Config.ARGB_8888).apply {
      eraseColor(android.graphics.Color.rgb(128, 128, 128))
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
