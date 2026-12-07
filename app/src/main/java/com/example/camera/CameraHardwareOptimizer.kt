package com.example.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionFilter
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hardware-optimized CameraX binder for Samsung Galaxy S25 Ultra:
 * - Queries OutputSizes + HighResolutionOutputSizes (24MP -> 50MP -> 12MP)
 * - Enables PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE and skips Extensions in high-res mode
 * - Keeps ImageAnalysis strictly low-res (640x480) to avoid capture stream conflicts
 */
object CameraHardwareOptimizer {

  private const val TAG = "CamHardwareOpt"
  private const val PX_24MP = 24_000_000L
  private const val PX_50MP = 50_000_000L
  private const val MIN_HIGH_RES = 20_000_000L
  private const val MIN_12MP = 10_500_000L

  data class ResolutionProfile(
    val supports24Mp: Boolean = false,
    val highestMpSize: Size? = null,
    val size12Mp: Size? = null,
    val canToggle12MpAndMax: Boolean = false,
  )

  data class BoundResult(
    val camera: Camera,
    val imageCapture: ImageCapture,
    val activeWidth: Int,
    val activeHeight: Int,
    val profile: ResolutionProfile,
  )

  private val profileCache = ConcurrentHashMap<Boolean, ResolutionProfile>()

  @OptIn(ExperimentalCamera2Interop::class)
  fun inspectProfile(info: CameraInfo?, isBack: Boolean): ResolutionProfile {
    profileCache[isBack]?.let { return it }
    val sizes = info?.let { cam ->
      runCatching {
        val map = Camera2CameraInfo.from(cam).getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val std = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        val high = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        (std + high).distinct()
      }.getOrNull()
    }.orEmpty()

    val pool = sizes.filter(::isFourThirds).ifEmpty { sizes }
    val has24 = pool.any { px(it) in 20_000_000L..29_000_000L }
    val highMax = pool.filter { px(it) >= MIN_HIGH_RES }.maxByOrNull(::px)
    val s12 = pool.filter { px(it) in MIN_12MP..16_000_000L }.minByOrNull { abs(px(it) - 12_000_000L) }
      ?: pool.maxByOrNull(::px)
    val profile = ResolutionProfile(
      supports24Mp = has24,
      highestMpSize = highMax,
      size12Mp = s12,
      canToggle12MpAndMax = !has24 && highMax != null && s12 != null && px(highMax) > px(s12),
    )
    if (pool.isNotEmpty()) profileCache[isBack] = profile
    return profile
  }

  fun rankSizesForCapture(sizes: List<Size>, preferHighRes: Boolean): List<Size> {
    if (sizes.isEmpty()) return sizes
    val pool = sizes.filter(::isFourThirds).ifEmpty { sizes }
    val ranked = pool.sortedWith(
      compareBy<Size>(
        { s ->
          val p = px(s)
          if (!preferHighRes) {
            when {
              p in MIN_12MP..16_000_000L -> 0
              p >= MIN_HIGH_RES -> 1
              else -> 2
            }
          } else {
            when {
              p in 20_000_000L..29_000_000L -> 0 // 24MP priority
              p in 45_000_000L..56_000_000L -> 1 // 50MP secondary
              p >= MIN_HIGH_RES -> 2             // Any other >=20MP
              p >= MIN_12MP -> 3                 // 12MP fallback
              else -> 4
            }
          }
        },
        { s ->
          val p = px(s)
          when {
            !preferHighRes && p in MIN_12MP..16_000_000L -> abs(p - 12_000_000L)
            preferHighRes && p in 20_000_000L..29_000_000L -> abs(p - PX_24MP)
            preferHighRes && p in 45_000_000L..56_000_000L -> abs(p - PX_50MP)
            else -> -p
          }
        },
      )
    )
    return (ranked + sizes).distinct()
  }

  fun buildCaptureResolutionSelector(
    cameraInfo: CameraInfo?,
    preferHighRes: Boolean = true,
    isBack: Boolean = true,
  ): ResolutionSelector {
    val profile = inspectProfile(cameraInfo, isBack)
    val target = if (preferHighRes) (profile.highestMpSize ?: profile.size12Mp) else profile.size12Mp
    val strategy =
      if (target != null && !preferHighRes) {
        ResolutionStrategy(target, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
      } else {
        ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
      }

    return ResolutionSelector.Builder()
      .setAllowedResolutionMode(
        if (preferHighRes) ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
        else ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION
      )
      .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
      .setResolutionStrategy(strategy)
      .setResolutionFilter(ResolutionFilter { supported, _ -> rankSizesForCapture(supported, preferHighRes) })
      .build()
  }

  fun buildLowResAnalysis(rotation: Int, executor: Executor, analyzer: ImageAnalysis.Analyzer): ImageAnalysis =
    ImageAnalysis.Builder()
      .setResolutionSelector(
        ResolutionSelector.Builder()
          .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
          .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
          .build()
      )
      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
      .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
      .setTargetRotation(rotation)
      .build()
      .also { it.setAnalyzer(executor, analyzer) }

  fun bindSafely(
    provider: ProcessCameraProvider,
    lifecycleOwner: LifecycleOwner,
    previewView: PreviewView,
    isBackCamera: Boolean,
    flashMode: Int,
    preferHighRes: Boolean,
    glProcessor: GlToneSurfaceProcessor,
    imageAnalysis: ImageAnalysis? = null,
  ): BoundResult {
    val selector = if (isBackCamera) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
    val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
    val info = runCatching { provider.getCameraInfo(selector) }.getOrNull()
    val profile = inspectProfile(info, isBackCamera)
    val expectHighRes = preferHighRes && isBackCamera && profile.highestMpSize != null

    val previewRes =
      ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(Size(1440, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
        .build()
    val captureRes = buildCaptureResolutionSelector(info, preferHighRes, isBackCamera)

    val stab = info?.let { runCatching { Preview.getPreviewCapabilities(it).isStabilizationSupported }.getOrNull() } == true
    val fps = info?.supportedFrameRateRanges?.filter { it.upper >= 30 && it.lower <= 30 }?.maxByOrNull { it.upper * 100 - it.lower }
    val ultraHdr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
      info?.let {
        runCatching { ImageCapture.getImageCaptureCapabilities(it).supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }.getOrNull()
      } == true

    // Skip Extensions entirely in high-res mode to prevent vendor stream conflicts / 12MP cap
    val attempts = listOf(
      Attempt(stab, fps, ultraHdr, minPx = if (expectHighRes) MIN_HIGH_RES else MIN_12MP),
      Attempt(false, null, ultraHdr, minPx = if (expectHighRes) MIN_HIGH_RES else MIN_12MP),
      Attempt(false, null, false, minPx = if (expectHighRes) MIN_HIGH_RES else MIN_12MP),
      Attempt(false, null, false, minPx = MIN_12MP),
      Attempt(false, null, false, minPx = 0L),
    )

    var lastErr: Throwable? = null
    for (cfg in attempts) {
      try {
        val preview = Preview.Builder()
          .setResolutionSelector(previewRes)
          .setTargetRotation(rotation)
          .apply {
            if (cfg.stab) setPreviewStabilizationEnabled(true)
            cfg.fps?.let { setTargetFrameRate(it) }
          }
          .build()
          .also { it.surfaceProvider = previewView.surfaceProvider }

        val imageCapture = ImageCapture.Builder()
          .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
          .setJpegQuality(95)
          .setFlashMode(flashMode)
          .setTargetRotation(rotation)
          .setResolutionSelector(captureRes)
          .apply {
            if (cfg.ultraHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
              setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
            }
          }
          .build()

        val effect = object : CameraEffect(PREVIEW, glProcessor.glExecutor, glProcessor, { e -> Log.e(TAG, "Effect err", e) }) {}
        val group = UseCaseGroup.Builder()
          .addUseCase(preview)
          .addUseCase(imageCapture)
          .addEffect(effect)
          .apply { if (imageAnalysis != null) addUseCase(imageAnalysis) }
          .build()

        provider.unbindAll()
        val camera = provider.bindToLifecycle(lifecycleOwner, selector, group)
        val res = imageCapture.resolutionInfo?.resolution
        val actualPx = res?.let(::px) ?: 0L
        if (isBackCamera && cfg.minPx > 0L && actualPx in 1L until cfg.minPx) {
          Log.w(TAG, "Capture ${res?.width}x${res?.height} < ${cfg.minPx}px, shedding limiting features")
          continue
        }
        Log.i(TAG, "Bound JPEG=${res?.width}x${res?.height} (~${(actualPx / 1_000_000.0).roundToInt()}MP)")
        return BoundResult(camera, imageCapture, res?.width ?: 4000, res?.height ?: 3000, profile)
      } catch (t: Throwable) {
        lastErr = t
      }
    }
    throw lastErr ?: IllegalStateException("Unable to bind CameraX")
  }

  private fun isFourThirds(s: Size): Boolean {
    val r = s.width.toFloat() / s.height.coerceAtLeast(1)
    return abs(r - 4f / 3f) < 0.08f || abs(r - 3f / 4f) < 0.08f
  }

  private fun px(s: Size): Long = s.width.toLong() * s.height.toLong()

  private data class Attempt(val stab: Boolean, val fps: Range<Int>?, val ultraHdr: Boolean, val minPx: Long)
}
