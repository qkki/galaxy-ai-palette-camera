package com.example.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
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
 * Hardware-aware CameraX + Camera2Interop binder tailored for multi-lens flagships (Samsung Galaxy S25 Ultra):
 * - Enumerates logical + physical sub-camera IDs & focal ratios (0.6x UW, 1x 200MP Wide, 3x Tele, 5x Periscope)
 * - Queries standard, HighResolution, AND SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION (API 31+)
 * - Supports explicit switching across 12MP / 24MP / 50MP / 200MP with SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION
 * - Disables VDIS preview stabilization crop by default so 0.6x ultra-wide & 3x/5x physical lenses switch cleanly
 */
object CameraHardwareOptimizer {

  private const val TAG = "CamHardwareOpt"

  data class PhysicalLensSpec(
    val lens: FocalLens,
    val physicalId: String?,
    val isStandaloneId: Boolean,
    val equivFocalMm: Float,
    val maxSupportedMp: Int,
    val maxResSizes: List<Size>,
    val stdSizes: List<Size>,
  )

  data class DeviceCameraProfile(
    val logicalCameraId: String? = null,
    val lenses: Map<FocalLens, PhysicalLensSpec> = emptyMap(),
    val supportedTiers: List<ResolutionTier> = listOf(ResolutionTier.MP_12),
    val allAvailableSizes: List<Size> = emptyList(),
    val hasRawSensor: Boolean = false,
  )

  data class BoundResult(
    val camera: Camera,
    val imageCapture: ImageCapture,
    val imageAnalysis: ImageAnalysis?,
    val activeWidth: Int,
    val activeHeight: Int,
    val baseZoomMultiplier: Float,
    val activePhysicalId: String?,
    val profile: DeviceCameraProfile,
    val isSuperResBurstCapture: Boolean = false,
  )

  private val backProfileCache = ConcurrentHashMap<String, DeviceCameraProfile>()

  @OptIn(ExperimentalCamera2Interop::class)
  fun inspectBackHardware(context: Context, fallbackCameraInfo: CameraInfo? = null): DeviceCameraProfile {
    backProfileCache["back"]?.let { return it }

    val cm = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    val lensMap = mutableMapOf<FocalLens, PhysicalLensSpec>()
    val allSizes = LinkedHashSet<Size>()
    var logicalId: String? = null

    if (cm != null) {
      runCatching {
        val backIds = cm.cameraIdList.filter { id ->
          cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
        logicalId = backIds.firstOrNull { id ->
          cm.getCameraCharacteristics(id).physicalCameraIds.isNotEmpty()
        } ?: backIds.firstOrNull()

        val candidates = LinkedHashMap<String, Boolean>() // cameraId -> isStandalone
        logicalId?.let { lid ->
          candidates[lid] = true
          cm.getCameraCharacteristics(lid).physicalCameraIds.forEach { pid ->
            if (!candidates.containsKey(pid)) candidates[pid] = false
          }
        }
        backIds.forEach { id -> if (!candidates.containsKey(id)) candidates[id] = true }

        data class RawCandidate(
          val id: String,
          val standalone: Boolean,
          val equivMm: Float,
          val std: List<Size>,
          val maxRes: List<Size>,
        )

        val parsed = candidates.mapNotNull { (id, standalone) ->
          runCatching {
            val ch = cm.getCameraCharacteristics(id)
            val std = extractStdSizes(ch)
            val maxRes = extractMaxResSizes(ch)
            val focal = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 5f
            val sensorW = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 6.4f
            val equiv35 = (focal * 36f / sensorW.coerceAtLeast(1f)).coerceIn(8f, 300f)
            RawCandidate(id, standalone, equiv35, std, maxRes)
          }.getOrNull()
        }

        // Identify primary 1x wide reference (~22-27mm equiv, or logical default camera)
        val logicalEntry = parsed.firstOrNull { it.id == logicalId }
        val wideRef = parsed.filter { it.equivMm in 19f..30f }
          .maxByOrNull { c -> (c.std + c.maxRes).maxOfOrNull(::px) ?: 0L }
          ?: logicalEntry
        val refMm = (wideRef?.equivMm ?: 24f).coerceIn(18f, 32f)

        for (c in parsed) {
          allSizes.addAll(c.std)
          allSizes.addAll(c.maxRes)
          val ratio = c.equivMm / refMm
          val bucket = when {
            ratio < 0.78f -> FocalLens.ULTRA_WIDE
            ratio in 0.78f..1.65f -> FocalLens.WIDE
            ratio in 2.2f..3.9f -> FocalLens.TELE_3X
            ratio >= 3.95f -> FocalLens.TELE_5X
            else -> null
          } ?: continue

          val combined = (c.std + c.maxRes).distinct()
          val maxMp = ((combined.maxOfOrNull(::px) ?: 12_000_000L) / 1_000_000.0).roundToInt()
          val existing = lensMap[bucket]
          // Prefer true physical sub-camera ID or higher MP sensor for that focal bucket
          if (existing == null || (!c.standalone && existing.isStandaloneId) || maxMp > existing.maxSupportedMp) {
            lensMap[bucket] = PhysicalLensSpec(
              lens = bucket,
              physicalId = c.id,
              isStandaloneId = c.standalone,
              equivFocalMm = c.equivMm,
              maxSupportedMp = maxMp,
              maxResSizes = c.maxRes,
              stdSizes = c.std,
            )
          }
        }
      }.onFailure { Log.w(TAG, "Hardware inspect warn", it) }
    }

    // Also include Camera2CameraInfo sizes from the bound CameraInfo if CameraManager had fewer
    fallbackCameraInfo?.let { cam ->
      runCatching {
        val ch = Camera2CameraInfo.from(cam).let { c2 ->
          val map = c2.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
          val std = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
          val high = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
          val maxRes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            c2.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
              ?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
          } else emptyList()
          allSizes.addAll(std); allSizes.addAll(high); allSizes.addAll(maxRes)
        }
      }
    }

    var hasRaw = false
    if (cm != null) {
      logicalId?.let { lid ->
        runCatching {
          val caps = cm.getCameraCharacteristics(lid).get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
          hasRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        }
      }
    }
    val tierList = detectSupportedTiers(allSizes.toList())
    val profile = DeviceCameraProfile(
      logicalCameraId = logicalId,
      lenses = lensMap,
      supportedTiers = tierList,
      allAvailableSizes = allSizes.toList(),
      hasRawSensor = hasRaw,
    )
    if (allSizes.isNotEmpty()) backProfileCache["back"] = profile
    return profile
  }

  private fun extractStdSizes(ch: CameraCharacteristics): List<Size> {
    val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
    val std = map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
    val high = map.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
    return (std + high).distinct()
  }

  private fun extractMaxResSizes(ch: CameraCharacteristics): List<Size> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyList()
    val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
    val supportsUltraHigh = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)
    val maxMap = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
    val sizes = maxMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
    return if (supportsUltraHigh || sizes.isNotEmpty()) sizes else emptyList()
  }

  fun detectSupportedTiers(sizes: List<Size>): List<ResolutionTier> {
    if (sizes.isEmpty()) return listOf(ResolutionTier.MP_12, ResolutionTier.MP_24, ResolutionTier.MP_50)
    val fourThirds = sizes.filter(::isFourThirds).ifEmpty { sizes }
    // Always support 12MP + 24MP & 50MP (hardware native when available, Multi-Frame Super-Res when HAL caps at 12MP)
    val tiers = mutableListOf(ResolutionTier.MP_12, ResolutionTier.MP_24, ResolutionTier.MP_50)
    val maxPx = fourThirds.maxOfOrNull(::px) ?: 0L
    if (maxPx >= 150_000_000L || fourThirds.any { px(it) in ResolutionTier.MP_200.minPx..ResolutionTier.MP_200.maxPx }) {
      tiers.add(ResolutionTier.MP_200)
    }
    return tiers.sortedBy { it.targetMp }
  }

  fun rankSizesForTier(sizes: List<Size>, tier: ResolutionTier): List<Size> {
    if (sizes.isEmpty()) return sizes
    val pool = sizes.filter(::isFourThirds).ifEmpty { sizes }
    val targetPx = tier.targetMp.toLong() * 1_000_000L

    val ranked = pool.sortedWith(
      compareBy<Size>(
        { s ->
          val p = px(s)
          when {
            p in tier.minPx..tier.maxPx -> 0
            tier == ResolutionTier.MP_200 && p >= 100_000_000L -> 1
            tier == ResolutionTier.MP_50 && p in 35_000_000L..70_000_000L -> 1
            tier == ResolutionTier.MP_24 && p in 18_500_000L..34_000_000L -> 1
            tier == ResolutionTier.MP_12 && p in 11_800_000L..18_000_000L -> 1
            p >= 11_800_000L -> 2
            p >= 10_000_000L -> 3
            else -> 4
          }
        },
        { s -> if (tier == ResolutionTier.MP_12) -px(s) else abs(px(s) - targetPx) },
      )
    )
    return (ranked + sizes).distinct()
  }

  /** Backward-compatible overload used by unit tests & simple callers. */
  fun rankSizesForCapture(sizes: List<Size>, preferHighRes: Boolean): List<Size> {
    if (!preferHighRes) return rankSizesForTier(sizes, ResolutionTier.MP_12)
    val pool = sizes.filter(::isFourThirds).ifEmpty { sizes }
    val has24 = pool.any { px(it) in ResolutionTier.MP_24.minPx..ResolutionTier.MP_24.maxPx }
    val has50 = pool.any { px(it) in ResolutionTier.MP_50.minPx..ResolutionTier.MP_50.maxPx }
    val has200 = pool.any { px(it) in ResolutionTier.MP_200.minPx..ResolutionTier.MP_200.maxPx }
    val tier = when {
      has24 -> ResolutionTier.MP_24
      has50 -> ResolutionTier.MP_50
      has200 -> ResolutionTier.MP_200
      else -> ResolutionTier.MP_12
    }
    return rankSizesForTier(sizes, tier)
  }

  fun buildCaptureResolutionSelector(
    tier: ResolutionTier,
    extraPreferredSizes: List<Size> = emptyList(),
  ): ResolutionSelector {
    val exactTarget = rankSizesForTier(extraPreferredSizes, tier).firstOrNull()
    val strategy = if (exactTarget != null) {
      ResolutionStrategy(exactTarget, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
    } else if (tier.targetMp >= 24) {
      ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
    } else {
      ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
    }

    return ResolutionSelector.Builder()
      .setAllowedResolutionMode(
        if (tier != ResolutionTier.MP_12) ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
        else ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION
      )
      .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
      .setResolutionStrategy(strategy)
      .setResolutionFilter(ResolutionFilter { supported, _ ->
        val merged = (extraPreferredSizes + supported).distinct()
        rankSizesForTier(merged, tier)
      })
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

  @OptIn(ExperimentalCamera2Interop::class)
  fun bindSafely(
    context: Context,
    provider: ProcessCameraProvider,
    lifecycleOwner: LifecycleOwner,
    previewView: PreviewView,
    isBackCamera: Boolean,
    selectedLens: FocalLens,
    isContinuousZoom: Boolean,
    flashMode: Int,
    resolutionTier: ResolutionTier,
    targetRotation: Int,
    glProcessor: GlToneSurfaceProcessor,
    imageAnalysis: ImageAnalysis? = null,
  ): BoundResult {
    val logicalSelector = if (isBackCamera) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
    val logicalInfo = runCatching { provider.getCameraInfo(logicalSelector) }.getOrNull()
    val profile = if (isBackCamera) inspectBackHardware(context, logicalInfo) else DeviceCameraProfile()

    val physSpec = if (isBackCamera) profile.lenses[selectedLens] else null
    // Keep logical Multi-Camera bound cleanly so 0.6x/1x/3x/5x switches happen via HAL zoom with ZERO black screen!
    // Only pin a physical sub-camera if user explicitly selected 50MP/200MP AND hardware actually exposes MAXIMUM_RESOLUTION sizes.
    val wantPhysicalPin = isBackCamera && resolutionTier.requiresMaxResMode && physSpec != null &&
      !physSpec.isStandaloneId && physSpec.physicalId != null &&
      physSpec.maxResSizes.any { px(it) >= resolutionTier.minPx }

    val physicalSelector = if (wantPhysicalPin && profile.logicalCameraId != null) {
      runCatching {
        CameraSelector.Builder()
          .addCameraFilter { infos ->
            val match = infos.filter { runCatching { Camera2CameraInfo.from(it).cameraId == profile.logicalCameraId }.getOrDefault(false) }
            match.ifEmpty { infos }
          }
          .setPhysicalCameraId(physSpec.physicalId)
          .build()
      }.getOrNull()
    } else null

    val effectiveTier = adaptTierForLens(resolutionTier, isBackCamera, selectedLens, physSpec)
    val lensSizes = if (wantPhysicalPin) {
      (physSpec.maxResSizes + physSpec.stdSizes).distinct()
    } else {
      profile.allAvailableSizes
    }

    val previewRes = ResolutionSelector.Builder()
      .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
      .setResolutionStrategy(ResolutionStrategy(Size(1440, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
      .build()

    val ultraHdrSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
      effectiveTier.targetMp <= 50 &&
      logicalInfo?.let {
        runCatching { ImageCapture.getImageCaptureCapabilities(it).supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }.getOrNull()
      } == true

    val maxResModeNeeded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
      effectiveTier.requiresMaxResMode &&
      (lensSizes.any { px(it) >= effectiveTier.minPx })

    val candidates = buildList {
      if (physicalSelector != null && maxResModeNeeded) {
        add(BindAttempt(physicalSelector, physSpec!!.lens.ratio, physSpec.physicalId, effectiveTier, maxResPixelMode = true, ultraHdr = false, includeAnalysis = true))
        add(BindAttempt(physicalSelector, physSpec.lens.ratio, physSpec.physicalId, effectiveTier, maxResPixelMode = true, ultraHdr = false, includeAnalysis = false))
      }
      // Prefer full >=12MP standard JPEG or non-shrinking Ultra HDR on logical multi-camera (seamless 0.6x/1x/3x/5x zoom!)
      if (ultraHdrSupported) {
        add(BindAttempt(logicalSelector, 1.0f, null, effectiveTier, maxResModeNeeded, ultraHdr = true, includeAnalysis = true))
      }
      add(BindAttempt(logicalSelector, 1.0f, null, effectiveTier, maxResModeNeeded, ultraHdr = false, includeAnalysis = true))
      if (maxResModeNeeded) {
        add(BindAttempt(logicalSelector, 1.0f, null, effectiveTier, maxResPixelMode = true, ultraHdr = false, includeAnalysis = false))
      }
      add(BindAttempt(logicalSelector, 1.0f, null, ResolutionTier.MP_12, maxResPixelMode = false, ultraHdr = false, includeAnalysis = true))
    }

    var lastErr: Throwable? = null
    for (cfg in candidates) {
      try {
        val previewBuilder = Preview.Builder()
          .setResolutionSelector(previewRes)
          .setTargetRotation(targetRotation)

        // IMPORTANT: Keep VDIS preview stabilization OFF on back cameras so 0.6x/3x/5x physical lenses are never locked out;
        // rely on optical OIS + high quality distortion correction instead.
        Camera2Interop.Extender(previewBuilder).apply {
          setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            setCaptureRequestOption(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)
          }
        }
        val preview = previewBuilder.build().also { it.surfaceProvider = previewView.surfaceProvider }

        val hasNativeTierPixels = lensSizes.any { px(it) >= cfg.tier.minPx }
        val useFastBurstCapture = isBackCamera && resolutionTier.targetMp >= 24 && !hasNativeTierPixels
        val zslReady = useFastBurstCapture && flashMode == ImageCapture.FLASH_MODE_OFF &&
          runCatching { logicalInfo?.isZslSupported == true }.getOrDefault(false)
        val captureMode = when {
          zslReady -> ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
          useFastBurstCapture -> ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
          else -> ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        }

        val captureBuilder = ImageCapture.Builder()
          .setCaptureMode(captureMode)
          .setJpegQuality(if (useFastBurstCapture) 94 else 96)
          .setFlashMode(flashMode)
          .setTargetRotation(targetRotation)
          .setResolutionSelector(buildCaptureResolutionSelector(cfg.tier, lensSizes))

        if (cfg.ultraHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
          captureBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
        }
        Camera2Interop.Extender(captureBuilder).apply {
          setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
          if (cfg.maxResPixelMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setCaptureRequestOption(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
          }
        }
        val imageCapture = captureBuilder.build()

        val effect = object : CameraEffect(PREVIEW, glProcessor.glExecutor, glProcessor, { e -> Log.e(TAG, "Effect err", e) }) {}
        val activeAnalysis = if (cfg.includeAnalysis) imageAnalysis else null
        val group = UseCaseGroup.Builder()
          .addUseCase(preview)
          .addUseCase(imageCapture)
          .addEffect(effect)
          .apply { if (activeAnalysis != null) addUseCase(activeAnalysis) }
          .build()

        provider.unbindAll()
        val camera = provider.bindToLifecycle(lifecycleOwner, cfg.selector, group)
        val res = imageCapture.resolutionInfo?.resolution
        val actualPx = res?.let(::px) ?: 0L

        // Reject attempts that downgrade resolution below 12MP when standard JPEG can achieve >= 12MP (fixes Ultra HDR 11MP cap!)
        if (isBackCamera && cfg.ultraHdr && actualPx in 1L until 11_900_000L && cfg != candidates.last()) {
          Log.w(TAG, "UltraHDR capped JPEG to ${res?.width}x${res?.height} (<12MP), falling back to standard >=12MP JPEG")
          continue
        }

        val needsSuperRes = isBackCamera && resolutionTier.targetMp >= 24 && actualPx in 1L until 18_000_000L
        Log.i(
          TAG,
          "Bound phys=${cfg.physicalId ?: "logical"} baseZoom=${cfg.baseZoom} JPEG=${res?.width}x${res?.height} superRes=$needsSuperRes (~${(actualPx / 1_000_000.0).roundToInt()}MP)",
        )
        return BoundResult(
          camera = camera,
          imageCapture = imageCapture,
          imageAnalysis = activeAnalysis,
          activeWidth = res?.width ?: 4000,
          activeHeight = res?.height ?: 3000,
          baseZoomMultiplier = cfg.baseZoom,
          activePhysicalId = cfg.physicalId,
          profile = profile,
          isSuperResBurstCapture = needsSuperRes,
        )
      } catch (t: Throwable) {
        lastErr = t
        Log.w(TAG, "Bind attempt failed (phys=${cfg.physicalId}, tier=${cfg.tier}): ${t.message}")
      }
    }
    throw lastErr ?: IllegalStateException("Unable to bind CameraX")
  }

  private fun adaptTierForLens(
    requested: ResolutionTier,
    isBack: Boolean,
    lens: FocalLens,
    spec: PhysicalLensSpec?,
  ): ResolutionTier {
    if (!isBack) return ResolutionTier.MP_12
    val maxLensMp = spec?.maxSupportedMp ?: return requested
    // When hardware sensor is natively <20MP (e.g. 3x/5x), keep 24MP/50MP intent for Multi-Frame Super-Res
    return when {
      requested == ResolutionTier.MP_200 && maxLensMp < 150 -> if (maxLensMp >= 44) ResolutionTier.MP_50 else ResolutionTier.MP_50
      else -> requested
    }
  }

  private fun isFourThirds(s: Size): Boolean {
    val r = s.width.toFloat() / s.height.coerceAtLeast(1)
    return abs(r - 4f / 3f) < 0.08f || abs(r - 3f / 4f) < 0.08f
  }

  private fun px(s: Size): Long = s.width.toLong() * s.height.toLong()

  private data class BindAttempt(
    val selector: CameraSelector,
    val baseZoom: Float,
    val physicalId: String?,
    val tier: ResolutionTier,
    val maxResPixelMode: Boolean,
    val ultraHdr: Boolean,
    val includeAnalysis: Boolean,
  )
}
