package com.example.camera

import android.content.Context
import android.net.Uri
import androidx.camera.core.ImageCapture
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CameraUiState(
  val styleParams: ToneStyleParams = ToneStyleParams(),
  val isStylePanelExpanded: Boolean = false,
  val isBackCamera: Boolean = true,
  val selectedLens: FocalLens = FocalLens.WIDE,
  val currentZoomRatio: Float = 1.0f,
  val isContinuousZoom: Boolean = false,
  val minZoomRatio: Float = 0.6f,
  val maxZoomRatio: Float = 10.0f,
  val flashMode: Int = ImageCapture.FLASH_MODE_OFF,
  val showGrid: Boolean = false,
  val selectedResolutionTier: ResolutionTier = ResolutionTier.MP_24,
  val supportedResolutionTiers: List<ResolutionTier> = listOf(ResolutionTier.MP_12),
  val isResolutionMenuOpen: Boolean = false,
  val activeWidth: Int = 4000,
  val activeHeight: Int = 3000,
  val activePhysicalId: String? = null,
  val isCapturing: Boolean = false,
  val isSuperResSynthesizing: Boolean = false,
  val isAlbumBusy: Boolean = false,
  val sessionPhotos: List<PhotoProcessor.SavedPhotoItem> = emptyList(),
  val isAlbumOpen: Boolean = false,
  val toastMessageRes: Int? = null,
) {
  val latestPhoto: PhotoProcessor.SavedPhotoItem? get() = sessionPhotos.lastOrNull()
  val hwMegapixels: Int get() = ((activeWidth.toLong() * activeHeight.toLong()) / 1_000_000.0).roundToInt().coerceAtLeast(1)
  val isSuperResMode: Boolean get() = isBackCamera && selectedResolutionTier.targetMp >= 24 && hwMegapixels < 18
  val activeMegapixels: Int get() = if (isSuperResMode) selectedResolutionTier.targetMp else hwMegapixels
  val preferHighResMode: Boolean get() = selectedResolutionTier != ResolutionTier.MP_12
  val canSwitchResolutionTiers: Boolean get() = isBackCamera && supportedResolutionTiers.size > 1
  val bestScoreUri: Uri? get() = if (sessionPhotos.size >= 2) sessionPhotos.maxByOrNull { it.aestheticScore }?.uri else null
  val lowScoreCount: Int get() = sessionPhotos.count { it.aestheticScore < LOW_SCORE_THRESHOLD }

  companion object {
    const val LOW_SCORE_THRESHOLD = 75
  }
}

class CameraViewModel : ViewModel() {

  private val _uiState = MutableStateFlow(CameraUiState())
  val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

  private var appContext: Context? = null
  private var hasRestoredTonePrefs = false
  private var hasUserModifiedStyle = false
  private var persistStyleJob: Job? = null

  fun restoreTonePreferences(context: Context): Job? {
    val ctx = context.applicationContext
    appContext = ctx
    if (hasRestoredTonePrefs) return null
    hasRestoredTonePrefs = true
    return viewModelScope.launch {
      val saved = runCatching { withContext(Dispatchers.IO) { ToneStylePreferences.loadToneStyle(ctx) } }.getOrNull() ?: return@launch
      if (!hasUserModifiedStyle) {
        _uiState.update { it.copy(styleParams = saved) }
      }
    }
  }

  fun flushTonePreferences(context: Context): Job {
    val ctx = context.applicationContext
    appContext = ctx
    persistStyleJob?.cancel()
    val snap = _uiState.value.styleParams
    return viewModelScope.launch {
      runCatching { withContext(Dispatchers.IO) { ToneStylePreferences.saveToneStyle(ctx, snap) } }
    }
  }

  private fun scheduleToneStylePersist(immediate: Boolean = false) {
    val ctx = appContext ?: return
    val snap = _uiState.value.styleParams
    persistStyleJob?.cancel()
    persistStyleJob = viewModelScope.launch {
      if (!immediate) delay(120)
      runCatching { withContext(Dispatchers.IO) { ToneStylePreferences.saveToneStyle(ctx, snap) } }
    }
  }

  fun selectPreset(preset: FilterPreset) {
    hasUserModifiedStyle = true
    _uiState.update { it.copy(styleParams = ToneStyleParams.fromPreset(preset)) }
    scheduleToneStylePersist(immediate = true)
  }

  fun stepPreset(delta: Int) {
    val list = FilterPreset.entries
    val cur = list.indexOf(_uiState.value.styleParams.preset).coerceAtLeast(0)
    selectPreset(list[((cur + delta) % list.size + list.size) % list.size])
  }

  fun updateStyleAxis(colorShift: Float, toneShift: Float) {
    hasUserModifiedStyle = true
    _uiState.update { it.copy(styleParams = it.styleParams.copy(colorShift = colorShift.coerceIn(-1f, 1f), toneShift = toneShift.coerceIn(-1f, 1f))) }
    scheduleToneStylePersist(immediate = false)
  }

  fun updateIntensity(intensity: Float) {
    hasUserModifiedStyle = true
    _uiState.update { it.copy(styleParams = it.styleParams.copy(intensity = intensity.coerceIn(0f, 100f))) }
    scheduleToneStylePersist(immediate = false)
  }

  fun resetStyle() {
    hasUserModifiedStyle = true
    _uiState.update { it.copy(styleParams = ToneStyleParams.fromPreset(it.styleParams.preset)) }
    scheduleToneStylePersist(immediate = true)
  }
  fun setStylePanelExpanded(expanded: Boolean) = _uiState.update { it.copy(isStylePanelExpanded = expanded, isResolutionMenuOpen = false) }
  fun toggleStylePanel() = _uiState.update { it.copy(isStylePanelExpanded = !it.isStylePanelExpanded, isResolutionMenuOpen = false) }

  fun toggleCameraFacing() = _uiState.update {
    it.copy(isBackCamera = !it.isBackCamera, selectedLens = FocalLens.WIDE, currentZoomRatio = 1.0f, isContinuousZoom = false, isResolutionMenuOpen = false)
  }

  fun selectLens(lens: FocalLens) = _uiState.update {
    it.copy(
      selectedLens = lens,
      currentZoomRatio = lens.ratio.coerceIn(it.minZoomRatio, it.maxZoomRatio),
      isContinuousZoom = false,
      isResolutionMenuOpen = false,
    )
  }

  fun applyAutoPortraitZoom(targetRatio: Float) = _uiState.update {
    val clamped = targetRatio.coerceIn(it.minZoomRatio, it.maxZoomRatio)
    val nearest = FocalLens.entries.minByOrNull { l -> abs(l.ratio - clamped) } ?: FocalLens.WIDE
    val snapToExact = abs(clamped - nearest.ratio) < 0.25f
    it.copy(
      currentZoomRatio = if (snapToExact) nearest.ratio else clamped,
      selectedLens = nearest,
      isContinuousZoom = !snapToExact,
    )
  }

  fun updateZoomBounds(minZoom: Float, maxZoom: Float) = _uiState.update {
    val safeMax = maxZoom.coerceAtLeast(minZoom)
    it.copy(minZoomRatio = minZoom, maxZoomRatio = safeMax, currentZoomRatio = it.currentZoomRatio.coerceIn(minZoom, safeMax))
  }

  fun syncLiveZoom(zoomRatio: Float) = _uiState.update {
    val clamped = zoomRatio.coerceIn(it.minZoomRatio, it.maxZoomRatio)
    val nearest = FocalLens.entries.minByOrNull { l -> abs(l.ratio - clamped) } ?: FocalLens.WIDE
    it.copy(currentZoomRatio = clamped, selectedLens = nearest, isContinuousZoom = true)
  }

  fun updateActiveResolution(w: Int, h: Int, supportedTiers: List<ResolutionTier>, physicalId: String? = null) =
    _uiState.update { s ->
      val validTiers = supportedTiers.ifEmpty { listOf(ResolutionTier.MP_12) }
      val resolvedTier = if (s.selectedResolutionTier in validTiers) s.selectedResolutionTier else validTiers.last()
      s.copy(
        activeWidth = w,
        activeHeight = h,
        supportedResolutionTiers = validTiers,
        selectedResolutionTier = resolvedTier,
        activePhysicalId = physicalId,
      )
    }

  fun toggleResolutionMenu() = _uiState.update {
    when {
      it.canSwitchResolutionTiers -> it.copy(isResolutionMenuOpen = !it.isResolutionMenuOpen)
      it.isBackCamera -> it.copy(toastMessageRes = R.string.toast_hal_12mp_cap)
      else -> it
    }
  }

  fun selectResolutionTier(tier: ResolutionTier) = _uiState.update { s ->
    if (tier !in s.supportedResolutionTiers) return@update s.copy(isResolutionMenuOpen = false)
    // 200MP requires the 1x primary HP2 sensor on S25 Ultra; switch smoothly to 1x if currently on 3x
    val adjustedLens = if (tier == ResolutionTier.MP_200 && s.selectedLens == FocalLens.TELE_3X) FocalLens.WIDE else s.selectedLens
    val adjustedZoom = if (adjustedLens != s.selectedLens) adjustedLens.ratio else s.currentZoomRatio
    s.copy(
      selectedResolutionTier = tier,
      selectedLens = adjustedLens,
      currentZoomRatio = adjustedZoom,
      isContinuousZoom = false,
      isResolutionMenuOpen = false,
    )
  }

  fun toggleHighResMode() = _uiState.update { s ->
    val tiers = s.supportedResolutionTiers
    if (tiers.size <= 1) return@update s
    val idx = tiers.indexOf(s.selectedResolutionTier).coerceAtLeast(0)
    val next = tiers[(idx + 1) % tiers.size]
    val adjustedLens = if (next == ResolutionTier.MP_200 && s.selectedLens == FocalLens.TELE_3X) FocalLens.WIDE else s.selectedLens
    s.copy(
      selectedResolutionTier = next,
      selectedLens = adjustedLens,
      currentZoomRatio = if (adjustedLens != s.selectedLens) adjustedLens.ratio else s.currentZoomRatio,
      isContinuousZoom = false,
      isResolutionMenuOpen = false,
    )
  }

  fun cycleFlashMode() = _uiState.update {
    val next = when (it.flashMode) {
      ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
      ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
      else -> ImageCapture.FLASH_MODE_OFF
    }
    it.copy(flashMode = next)
  }

  fun setFlashMode(mode: Int) = _uiState.update {
    if (it.flashMode == mode) it else it.copy(flashMode = mode)
  }

  fun toggleGrid() = _uiState.update { it.copy(showGrid = !it.showGrid) }
  fun setCapturing(capturing: Boolean) = _uiState.update { it.copy(isCapturing = capturing) }

  fun onCapturedAutoSave(
    ctx: Context,
    bytes: ByteArray,
    rot: Int,
    isFront: Boolean,
    params: ToneStyleParams,
    liveCompositionScore: Int? = null,
    rollCorrectionDeg: Float = 0f,
    subjectCenterNormalized: Pair<Float, Float>? = null,
    targetPointNormalized: Pair<Float, Float>? = null,
  ) {
    _uiState.update { it.copy(isCapturing = false) }
    val appCtx = ctx.applicationContext
    viewModelScope.launch {
      val saved = runCatching {
        PhotoProcessor.processAndSave(
          appCtx, bytes, rot, isFront, params, liveCompositionScore, rollCorrectionDeg, subjectCenterNormalized, targetPointNormalized
        )
      }.getOrNull()
      _uiState.update { s ->
        if (saved != null) s.copy(sessionPhotos = (s.sessionPhotos + saved).takeLast(30), toastMessageRes = R.string.toast_photo_saved)
        else s.copy(toastMessageRes = R.string.error_save_failed)
      }
    }
  }

  fun onBurstCapturedAutoSave(
    ctx: Context,
    frames: List<SuperResolutionEngine.BurstFrame>,
    isFront: Boolean,
    params: ToneStyleParams,
    targetTier: ResolutionTier,
    liveCompositionScore: Int? = null,
    rollCorrectionDeg: Float = 0f,
    subjectCenterNormalized: Pair<Float, Float>? = null,
    targetPointNormalized: Pair<Float, Float>? = null,
  ) {
    // Release shutter immediately so preview/shooting never lags; synthesize 24MP/50MP asynchronously
    _uiState.update { it.copy(isCapturing = false, isSuperResSynthesizing = true) }
    val appCtx = ctx.applicationContext
    viewModelScope.launch {
      val saved = runCatching {
        SuperResolutionEngine.synthesizeAndSave(
          context = appCtx,
          frames = frames,
          isFrontCamera = isFront,
          params = params,
          targetTier = targetTier,
          liveCompositionScore = liveCompositionScore,
          rollCorrectionDeg = rollCorrectionDeg,
          subjectCenterNormalized = subjectCenterNormalized,
          targetPointNormalized = targetPointNormalized,
        )
      }.getOrNull()
      _uiState.update { s ->
        if (saved != null) s.copy(isSuperResSynthesizing = false, sessionPhotos = (s.sessionPhotos + saved).takeLast(30), toastMessageRes = R.string.toast_super_res_saved)
        else s.copy(isSuperResSynthesizing = false, toastMessageRes = R.string.error_save_failed)
      }
    }
  }

  fun onCaptureFailed() = _uiState.update { it.copy(isCapturing = false, toastMessageRes = R.string.error_capture_failed) }

  fun pruneDeletedPhotos(context: Context) {
    val cur = _uiState.value.sessionPhotos
    if (cur.isEmpty()) return
    val appCtx = context.applicationContext
    viewModelScope.launch {
      val valid = withContext(Dispatchers.IO) { cur.filter { PhotoProcessor.uriExists(appCtx, it.uri) } }
      _uiState.update { it.copy(sessionPhotos = valid, isAlbumOpen = it.isAlbumOpen && valid.isNotEmpty()) }
    }
  }

  fun openAlbum(context: Context, onEmptyFallback: () -> Unit) {
    val cur = _uiState.value.sessionPhotos
    if (cur.isEmpty()) { onEmptyFallback(); return }
    val appCtx = context.applicationContext
    viewModelScope.launch {
      val valid = withContext(Dispatchers.IO) { cur.filter { PhotoProcessor.uriExists(appCtx, it.uri) } }
      if (valid.isEmpty()) {
        _uiState.update { it.copy(sessionPhotos = emptyList(), isAlbumOpen = false) }
        onEmptyFallback()
      } else {
        _uiState.update { it.copy(sessionPhotos = valid, isAlbumOpen = true) }
      }
    }
  }

  fun closeAlbum() = _uiState.update { it.copy(isAlbumOpen = false) }

  fun deleteSessionPhoto(context: Context, uri: Uri) {
    val appCtx = context.applicationContext
    viewModelScope.launch {
      withContext(Dispatchers.IO) { runCatching { appCtx.contentResolver.delete(uri, null, null) } }
      _uiState.update { s ->
        val rem = s.sessionPhotos.filterNot { it.uri == uri }
        s.copy(sessionPhotos = rem, isAlbumOpen = rem.isNotEmpty())
      }
    }
  }

  fun cleanLowScorePhotos(context: Context) {
    val targets = _uiState.value.sessionPhotos.filter { it.aestheticScore < CameraUiState.LOW_SCORE_THRESHOLD }
    if (targets.isEmpty()) return
    val targetUris = targets.map { it.uri }.toSet()
    val appCtx = context.applicationContext
    viewModelScope.launch {
      withContext(Dispatchers.IO) {
        targets.forEach { item -> runCatching { appCtx.contentResolver.delete(item.uri, null, null) } }
      }
      _uiState.update { s ->
        val rem = s.sessionPhotos.filterNot { it.uri in targetUris }
        s.copy(sessionPhotos = rem, isAlbumOpen = rem.isNotEmpty(), toastMessageRes = R.string.toast_photo_saved)
      }
    }
  }

  fun saveRetouchedPhoto(context: Context, sourceUri: Uri, style: RetouchStyle, preset: FilterPreset) {
    if (style == RetouchStyle.NONE || _uiState.value.isAlbumBusy) return
    val appCtx = context.applicationContext
    _uiState.update { it.copy(isAlbumBusy = true) }
    viewModelScope.launch {
      val saved = runCatching { AiRetouchEngine.saveRetouchedCopy(appCtx, sourceUri, style, preset) }.getOrNull()
      _uiState.update { s ->
        if (saved != null) s.copy(isAlbumBusy = false, sessionPhotos = (s.sessionPhotos + saved).takeLast(30), toastMessageRes = R.string.toast_retouch_saved)
        else s.copy(isAlbumBusy = false, toastMessageRes = R.string.error_save_failed)
      }
    }
  }

  fun savePolaroidMagnet(context: Context, sourceUri: Uri, styleTitle: String, score: Int) {
    if (_uiState.value.isAlbumBusy) return
    val appCtx = context.applicationContext
    _uiState.update { it.copy(isAlbumBusy = true) }
    viewModelScope.launch {
      val saved = runCatching { AiRetouchEngine.savePolaroidMagnetCard(appCtx, sourceUri, styleTitle, score) }.getOrNull()
      _uiState.update { s ->
        if (saved != null) s.copy(isAlbumBusy = false, sessionPhotos = (s.sessionPhotos + saved).takeLast(30), toastMessageRes = R.string.toast_magnet_saved)
        else s.copy(isAlbumBusy = false, toastMessageRes = R.string.error_save_failed)
      }
    }
  }

  fun clearToast() = _uiState.update { it.copy(toastMessageRes = null) }
}
