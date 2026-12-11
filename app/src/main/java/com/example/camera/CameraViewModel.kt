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
  val preferHighResMode: Boolean = true,
  val activeWidth: Int = 4000,
  val activeHeight: Int = 3000,
  val canToggle12MpAndMax: Boolean = false,
  val isCapturing: Boolean = false,
  val isAlbumBusy: Boolean = false,
  val sessionPhotos: List<PhotoProcessor.SavedPhotoItem> = emptyList(),
  val isAlbumOpen: Boolean = false,
  val toastMessageRes: Int? = null,
) {
  val latestPhoto: PhotoProcessor.SavedPhotoItem? get() = sessionPhotos.lastOrNull()
  val activeMegapixels: Int get() = ((activeWidth.toLong() * activeHeight.toLong()) / 1_000_000.0).roundToInt().coerceAtLeast(1)
  val bestScoreUri: Uri? get() = if (sessionPhotos.size >= 2) sessionPhotos.maxByOrNull { it.aestheticScore }?.uri else null
  val lowScoreCount: Int get() = sessionPhotos.count { it.aestheticScore < LOW_SCORE_THRESHOLD }

  companion object {
    const val LOW_SCORE_THRESHOLD = 75
  }
}

class CameraViewModel : ViewModel() {

  private val _uiState = MutableStateFlow(CameraUiState())
  val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

  fun selectPreset(preset: FilterPreset) = _uiState.update { it.copy(styleParams = ToneStyleParams.fromPreset(preset)) }

  fun stepPreset(delta: Int) {
    val list = FilterPreset.entries
    val cur = list.indexOf(_uiState.value.styleParams.preset).coerceAtLeast(0)
    selectPreset(list[((cur + delta) % list.size + list.size) % list.size])
  }

  fun updateStyleAxis(colorShift: Float, toneShift: Float) =
    _uiState.update { it.copy(styleParams = it.styleParams.copy(colorShift = colorShift.coerceIn(-1f, 1f), toneShift = toneShift.coerceIn(-1f, 1f))) }

  fun updateIntensity(intensity: Float) =
    _uiState.update { it.copy(styleParams = it.styleParams.copy(intensity = intensity.coerceIn(0f, 100f))) }

  fun resetStyle() = _uiState.update { it.copy(styleParams = ToneStyleParams.fromPreset(it.styleParams.preset)) }
  fun setStylePanelExpanded(expanded: Boolean) = _uiState.update { it.copy(isStylePanelExpanded = expanded) }
  fun toggleStylePanel() = _uiState.update { it.copy(isStylePanelExpanded = !it.isStylePanelExpanded) }

  fun toggleCameraFacing() = _uiState.update {
    it.copy(isBackCamera = !it.isBackCamera, selectedLens = FocalLens.WIDE, currentZoomRatio = 1.0f, isContinuousZoom = false)
  }

  fun selectLens(lens: FocalLens) = _uiState.update {
    it.copy(selectedLens = lens, currentZoomRatio = lens.ratio.coerceIn(it.minZoomRatio, it.maxZoomRatio), isContinuousZoom = false)
  }

  fun applyAutoPortraitZoom(targetRatio: Float) = _uiState.update {
    val clamped = targetRatio.coerceIn(it.minZoomRatio, it.maxZoomRatio)
    val nearest = FocalLens.entries.minByOrNull { l -> abs(l.ratio - clamped) } ?: FocalLens.WIDE
    it.copy(currentZoomRatio = clamped, selectedLens = nearest, isContinuousZoom = false)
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

  fun updateActiveResolution(w: Int, h: Int, canToggle12MpAndMax: Boolean) =
    _uiState.update { it.copy(activeWidth = w, activeHeight = h, canToggle12MpAndMax = canToggle12MpAndMax) }

  fun toggleHighResMode() = _uiState.update {
    if (it.canToggle12MpAndMax) it.copy(preferHighResMode = !it.preferHighResMode) else it
  }

  fun cycleFlashMode() = _uiState.update {
    val next = when (it.flashMode) {
      ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
      ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
      else -> ImageCapture.FLASH_MODE_OFF
    }
    it.copy(flashMode = next)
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
