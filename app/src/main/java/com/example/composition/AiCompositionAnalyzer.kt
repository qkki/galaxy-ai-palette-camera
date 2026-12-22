package com.example.composition

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.Image
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabel
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.DetectedObject
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Hardened Two-Phase Visual Perception & Sticky Subject-Lock Pipeline:
 * - Geometric + multi-frame confidence gating for Architecture (falls back cleanly to General/Still-Life)
 * - Strict face-area & full-upper-body pose-keypoint validation for Portrait (eliminates still-life false portraits)
 * - Specular/low-light clutter rejection & adaptive heavier smoothing on dim/low-contrast frames
 * - Target Stickiness: keeps current object ID/region until lost past timeout or strongly beaten for 3 frames
 * - Decoupled background re-labeling while stably locked + lens-switch guard support
 */
class AiCompositionAnalyzer(
  private val isFrontCameraProvider: () -> Boolean,
  private val semanticBrain: SemanticSceneBrain,
  private val vioStateProvider: () -> Triple<Float, Float, Int> = { Triple(0f, 0f, 75) },
  private val isSettledLockProvider: () -> Boolean = { false },
  private val onPerceptionUpdated: (DetectedSubject?, DepthClutterMap, Set<String>, isAcquiring: Boolean) -> Unit,
) : ImageAnalysis.Analyzer {

  private val vioTracker = VisualInertialTracker()
  private val faceDetector = FaceDetection.getClient(
    FaceDetectorOptions.Builder()
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
      .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
      .enableTracking()
      .setMinFaceSize(0.11f)
      .build()
  )
  private val poseDetector = PoseDetection.getClient(
    PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.STREAM_MODE).build()
  )
  private val objectDetector = ObjectDetection.getClient(
    ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.STREAM_MODE).enableClassification().build()
  )
  private val imageLabeler = ImageLabeling.getClient(
    ImageLabelerOptions.Builder().setConfidenceThreshold(0.58f).build()
  )

  private val isBusy = AtomicBoolean(false)
  private val isClosed = AtomicBoolean(false)
  private var lastAnalyzeMs = 0L
  private var frameCounter = 0

  @Volatile private var lensGuardUntilMs = 0L

  // Two-phase lock + stickiness state
  private var lockedScene: CompositionSceneType? = null
  private var lockedTrackingId: Int? = null
  private var lockedBox: NormalizedRect? = null
  private var lockedFaceNormHeight: Float? = null
  private var lockedTargetScore: Float = 0f
  private var lastLockedSeenMs = 0L

  private var challengerTrackingId: Int? = null
  private var challengerVotes = 0

  private var acquireCandidateScene = CompositionSceneType.GENERAL
  private var acquireVotes = 0
  private var consecutiveArchFrames = 0

  private var cachedLabelScene = CompositionSceneType.GENERAL
  private var cachedLabelSet: Set<String> = emptySet()
  private var cachedLabelMs = 0L

  fun resetSubjectLock() {
    lockedScene = null
    lockedTrackingId = null
    lockedBox = null
    lockedFaceNormHeight = null
    lockedTargetScore = 0f
    challengerTrackingId = null
    challengerVotes = 0
    acquireVotes = 0
    consecutiveArchFrames = 0
    vioTracker.reset()
  }

  fun notifyLensSwitchGuard(durationMs: Long = 950L) {
    lensGuardUntilMs = SystemClock.elapsedRealtime() + durationMs
    cachedLabelScene = CompositionSceneType.GENERAL
    cachedLabelSet = emptySet()
    resetSubjectLock()
  }

  @OptIn(ExperimentalGetImage::class)
  override fun analyze(imageProxy: ImageProxy) {
    if (isClosed.get()) { imageProxy.close(); return }
    val now = SystemClock.elapsedRealtime()
    if (now < lensGuardUntilMs) { imageProxy.close(); return }
    // ~7 Hz deliberate perception cadence (IMU bridges 60fps UI motion)
    if (now - lastAnalyzeMs < 145L || !isBusy.compareAndSet(false, true)) { imageProxy.close(); return }
    val mediaImage = imageProxy.image
    if (mediaImage == null) { isBusy.set(false); imageProxy.close(); return }

    lastAnalyzeMs = now
    frameCounter++
    val rotation = imageProxy.imageInfo.rotationDegrees
    val uprightW = if (rotation % 180 == 90) imageProxy.height else imageProxy.width
    val uprightH = if (rotation % 180 == 90) imageProxy.width else imageProxy.height
    val (imuX, imuY, lastScore) = vioStateProvider()
    val clutter = DepthSaliencyEstimator.estimate(mediaImage, lockedBox, vioTracker, imuX, imuY, 0f, lastScore)

    // Decouple heavy background VLM & ImageLabeling when already stably locked on target
    val settledLocked = lockedScene != null && isSettledLockProvider()
    if (!settledLocked) {
      semanticBrain.maybeAnalyzeFrameAsync { buildCompactLumaBitmap(mediaImage) }
    }

    val inputImage = InputImage.fromMediaImage(mediaImage, rotation)
    val faceTask = faceDetector.process(inputImage)
    val poseTask = poseDetector.process(inputImage)
    val objTask = objectDetector.process(inputImage)
    val labelInterval = if (settledLocked) 12 else 4
    val labelTask = if (frameCounter % labelInterval == 1) imageLabeler.process(inputImage) else null

    Tasks.whenAllComplete(listOfNotNull(faceTask, poseTask, objTask, labelTask)).addOnCompleteListener {
      try {
        val cbNow = SystemClock.elapsedRealtime()
        if (!isClosed.get() && cbNow >= lensGuardUntilMs) {
          processDetections(
            faces = if (faceTask.isSuccessful) faceTask.result.orEmpty() else emptyList(),
            pose = if (poseTask.isSuccessful) poseTask.result else null,
            objects = if (objTask.isSuccessful) objTask.result.orEmpty() else emptyList(),
            labels = if (labelTask != null && labelTask.isSuccessful) labelTask.result else null,
            uprightW = uprightW,
            uprightH = uprightH,
            mirrorX = isFrontCameraProvider(),
            clutter = clutter,
            nowMs = cbNow,
          )
        }
      } finally {
        isBusy.set(false)
        imageProxy.close()
      }
    }
  }

  private fun processDetections(
    faces: List<Face>,
    pose: Pose?,
    objects: List<DetectedObject>,
    labels: List<ImageLabel>?,
    uprightW: Int,
    uprightH: Int,
    mirrorX: Boolean,
    clutter: DepthClutterMap,
    nowMs: Long,
  ) {
    // 1. Geometric + Multi-Frame Gated Architecture & Landscape Scenery Classification
    val archGeoValid = clutter.structuralLineScore >= 0.50f &&
      (clutter.perspectiveConvergence >= 0.28f || clutter.structuralLineScore >= 0.62f)
    if (labels != null) {
      cachedLabelSet = labels.map { it.text.lowercase() }.toSet()
      val petLabel = labels.any { it.confidence >= 0.62f && it.text.lowercase() in PET_KEYWORDS }
      val archLabelStrong = labels.any { it.confidence >= 0.72f && it.text.lowercase() in ARCH_KEYWORDS }
      val landscapeLabelStrong = labels.any { it.confidence >= 0.62f && it.text.lowercase() in LANDSCAPE_KEYWORDS }
      if (archLabelStrong && archGeoValid) {
        consecutiveArchFrames++
      } else {
        consecutiveArchFrames = 0
      }

      val resolved = when {
        petLabel -> CompositionSceneType.PET
        consecutiveArchFrames >= 3 -> CompositionSceneType.ARCHITECTURE
        landscapeLabelStrong -> CompositionSceneType.LANDSCAPE
        else -> CompositionSceneType.GENERAL
      }
      if (resolved != CompositionSceneType.GENERAL) {
        cachedLabelScene = resolved
        cachedLabelMs = nowMs
      } else if (nowMs - cachedLabelMs > 1500L) {
        cachedLabelScene = CompositionSceneType.GENERAL
      }
    } else if (!archGeoValid && cachedLabelScene == CompositionSceneType.ARCHITECTURE) {
      consecutiveArchFrames = (consecutiveArchFrames - 1).coerceAtLeast(0)
      if (consecutiveArchFrames == 0 && nowMs - cachedLabelMs > 900L) {
        cachedLabelScene = CompositionSceneType.GENERAL
      }
    }

    val fd = FrameDimensions(uprightW, uprightH)
    val frameArea = (uprightW * uprightH).coerceAtLeast(1).toFloat()

    // 2. Strict Portrait Pre-Validation (faces + full upper-body landmarks)
    val validatedFaces = faces.filter { face ->
      val fn = toNormalized(face.boundingBox, uprightW, uprightH, mirrorX)
      val aspect = fn.width / fn.height.coerceAtLeast(0.01f)
      fn.area >= 0.012f &&
        aspect in 0.45f..1.85f &&
        abs(face.headEulerAngleY) <= 58f &&
        abs(face.headEulerAngleZ) <= 52f
    }
    val shoulderTilt = extractShoulderTilt(pose)
    val validatedPoseBox = extractValidatedPoseBodyBox(pose, uprightW, uprightH, mirrorX)

    // 3. Low-texture / specular glare object filtering
    val minObjFrac = if (clutter.isLowLightOrLowContrast || clutter.coherentTextureDensity < 0.14f) 0.045f else 0.030f
    val significantObjs = objects.filter { obj ->
      val nb = toNormalized(obj.boundingBox, uprightW, uprightH, mirrorX)
      val frac = (obj.boundingBox.width() * obj.boundingBox.height()) / frameArea
      val topLabelConf = obj.labels.firstOrNull()?.confidence ?: 0f
      val textureSupport = clutter.coherentTextureDensity >= 0.14f || topLabelConf >= 0.62f
      frac in minObjFrac..0.68f && nb.width < 0.88f && nb.height < 0.88f && textureSupport
    }

    // PHASE 2: Locked onto subject -> sticky tracking, zero false "scanning" takeover!
    val curLockedScene = lockedScene
    val prevBox = lockedBox
    if (curLockedScene != null && prevBox != null) {
      var matchedBox: NormalizedRect? = null
      var matchedFaceNormH: Float? = lockedFaceNormHeight
      var matchedId: Int? = lockedTrackingId
      var matchedScore = lockedTargetScore
      var matchedConf = 0.85f
      var expr: FaceExpressionState? = null

      if (curLockedScene == CompositionSceneType.PORTRAIT) {
        val matchedFace = validatedFaces.firstOrNull { it.trackingId != null && it.trackingId == lockedTrackingId }
          ?: validatedFaces.maxByOrNull { iou(toNormalized(it.boundingBox, uprightW, uprightH, mirrorX), prevBox) }
            ?.takeIf { iou(toNormalized(it.boundingBox, uprightW, uprightH, mirrorX), prevBox) >= 0.12f || prevBox.width > 0.22f }
        if (matchedFace != null) {
          matchedId = matchedFace.trackingId ?: matchedId
          val faceNorm = toNormalized(matchedFace.boundingBox, uprightW, uprightH, mirrorX)
          // Always anchor locked portrait to stable face-derived portrait box (never toggle between pose & face box!)
          matchedBox = expandPortraitBox(faceNorm)
          matchedFaceNormH = if (lockedFaceNormHeight != null) lockedFaceNormHeight!! * 0.72f + faceNorm.height * 0.28f else faceNorm.height
          matchedConf = 0.96f
          expr = parseFaceExpr(matchedFace)
        } else if (validatedPoseBox != null) {
          matchedBox = validatedPoseBox
          matchedConf = 0.86f
        }
      } else {
        val idMatchedObj = significantObjs.firstOrNull { it.trackingId != null && it.trackingId == lockedTrackingId }
        val iouMatchedObj = significantObjs.maxByOrNull { iou(toNormalized(it.boundingBox, uprightW, uprightH, mirrorX), prevBox) }
          ?.takeIf { cand ->
            val nb = toNormalized(cand.boundingBox, uprightW, uprightH, mirrorX)
            val centerJump = hypot((nb.centerX - prevBox.centerX).toDouble(), (nb.centerY - prevBox.centerY).toDouble()).toFloat()
            iou(nb, prevBox) >= 0.22f && centerJump <= 0.25f
          }
        val matchedObj = idMatchedObj ?: iouMatchedObj

        // Target Stickiness: only switch to a competing object if dramatically higher-scoring for 3 consecutive frames
        val topChallenger = significantObjs
          .filter { cand ->
            cand !== matchedObj &&
              (lockedTrackingId == null || cand.trackingId != lockedTrackingId) &&
              iou(toNormalized(cand.boundingBox, uprightW, uprightH, mirrorX), prevBox) < 0.15f
          }
          .maxByOrNull { scoreObject(toNormalized(it.boundingBox, uprightW, uprightH, mirrorX), it) }

        val challengerBox = topChallenger?.let { toNormalized(it.boundingBox, uprightW, uprightH, mirrorX) }
        val challengerScore = if (topChallenger != null && challengerBox != null) scoreObject(challengerBox, topChallenger) else 0f

        if (matchedObj != null && topChallenger != null && challengerBox != null && challengerScore > (lockedTargetScore * 1.48f).coerceAtLeast(0.24f)) {
          val cid = topChallenger.trackingId ?: (challengerBox.centerX * 100f).toInt()
          if (cid == challengerTrackingId) challengerVotes++ else { challengerTrackingId = cid; challengerVotes = 1 }
          if (challengerVotes >= 3) {
            matchedId = topChallenger.trackingId
            matchedBox = challengerBox
            matchedScore = challengerScore
            matchedConf = topChallenger.labels.firstOrNull()?.confidence ?: 0.80f
            challengerVotes = 0
          }
        } else {
          challengerVotes = 0
        }

        if (matchedBox == null && matchedObj != null) {
          val candidateBox = toNormalized(matchedObj.boundingBox, uprightW, uprightH, mirrorX)
          val centerJump = hypot((candidateBox.centerX - prevBox.centerX).toDouble(), (candidateBox.centerY - prevBox.centerY).toDouble()).toFloat()
          if (idMatchedObj != null || centerJump <= 0.25f) {
            matchedId = matchedObj.trackingId ?: matchedId
            matchedBox = candidateBox
            matchedScore = scoreObject(candidateBox, matchedObj)
            matchedConf = matchedObj.labels.firstOrNull()?.confidence ?: 0.78f
          }
        }
      }

      val graceMs = if (curLockedScene == CompositionSceneType.PORTRAIT) 2600L else 1400L
      if (matchedBox != null) {
        val smoothed = smoothBoxWithDeadband(prevBox, matchedBox, clutter.isLowLightOrLowContrast)
        lockedBox = smoothed
        lockedFaceNormHeight = matchedFaceNormH
        lockedTrackingId = matchedId
        lockedTargetScore = matchedScore
        lastLockedSeenMs = nowMs
        onPerceptionUpdated(
          DetectedSubject(smoothed, curLockedScene, matchedConf, fd, clutter.lighting, clutter, expr, shoulderTilt, matchedId, isSubjectLocked = true, faceNormHeight = matchedFaceNormH),
          clutter,
          cachedLabelSet,
          false,
        )
        return
      } else if (nowMs - lastLockedSeenMs < graceMs) {
        // Keep locked state silently across brief occlusion; NEVER flip top bar back to "Scanning..." or auto-capture on stale grace
        onPerceptionUpdated(
          DetectedSubject(prevBox, curLockedScene, 0.58f, fd, clutter.lighting, clutter, null, shoulderTilt, matchedId, isSubjectLocked = true, faceNormHeight = lockedFaceNormHeight),
          clutter,
          cachedLabelSet,
          false,
        )
        return
      } else {
        resetSubjectLock()
      }
    }

    // PHASE 1: Global scene perception (validated Portrait / Pet / geometry-gated Arch / General Object)
    val bestFace = validatedFaces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
    val bestObj = significantObjs.maxByOrNull { scoreObject(toNormalized(it.boundingBox, uprightW, uprightH, mirrorX), it) }

    var candidateScene = CompositionSceneType.GENERAL
    var rawBox: NormalizedRect? = null
    var rawFaceNormH: Float? = null
    var rawId: Int? = null
    var rawScore = 0f
    var conf = 0.75f
    var expr: FaceExpressionState? = null

    if (bestFace != null) {
      candidateScene = CompositionSceneType.PORTRAIT
      val faceBox = toNormalized(bestFace.boundingBox, uprightW, uprightH, mirrorX)
      rawBox = expandPortraitBox(faceBox)
      rawFaceNormH = faceBox.height
      rawId = bestFace.trackingId
      rawScore = rawBox.area
      conf = 0.96f
      expr = parseFaceExpr(bestFace)
    } else if (validatedPoseBox != null) {
      candidateScene = CompositionSceneType.PORTRAIT
      rawBox = validatedPoseBox
      rawScore = validatedPoseBox.area
      conf = 0.89f
    } else if (bestObj != null) {
      val cat = bestObj.labels.firstOrNull()?.text.orEmpty().lowercase()
      val catConf = bestObj.labels.firstOrNull()?.confidence ?: 0.72f
      candidateScene = when {
        cachedLabelScene == CompositionSceneType.PET -> CompositionSceneType.PET
        cachedLabelScene == CompositionSceneType.ARCHITECTURE && archGeoValid && consecutiveArchFrames >= 3 -> CompositionSceneType.ARCHITECTURE
        cat.contains("place") && archGeoValid && catConf >= 0.74f && consecutiveArchFrames >= 3 -> CompositionSceneType.ARCHITECTURE
        else -> CompositionSceneType.GENERAL
      }
      rawBox = toNormalized(bestObj.boundingBox, uprightW, uprightH, mirrorX)
      rawId = bestObj.trackingId
      rawScore = scoreObject(rawBox, bestObj)
      conf = catConf
    } else if (cachedLabelScene == CompositionSceneType.ARCHITECTURE && archGeoValid && consecutiveArchFrames >= 3) {
      candidateScene = CompositionSceneType.ARCHITECTURE
      rawBox = NormalizedRect(0.22f, 0.18f, 0.78f, 0.82f)
      rawScore = 0.36f
      conf = 0.76f
    } else if (cachedLabelScene == CompositionSceneType.LANDSCAPE || cachedLabelSet.any { it in LANDSCAPE_KEYWORDS }) {
      candidateScene = CompositionSceneType.LANDSCAPE
      rawBox = NormalizedRect(0.16f, 0.24f, 0.84f, 0.76f)
      rawScore = 0.32f
      conf = 0.78f
    }

    if (rawBox == null) {
      acquireVotes = 0
      onPerceptionUpdated(null, clutter, cachedLabelSet, true)
      return
    }

    if (candidateScene == acquireCandidateScene) acquireVotes++ else { acquireCandidateScene = candidateScene; acquireVotes = 1 }
    val requiredVotes = when (candidateScene) {
      CompositionSceneType.PORTRAIT -> 2
      CompositionSceneType.LANDSCAPE -> 2
      CompositionSceneType.ARCHITECTURE -> 3
      else -> 3
    }
    if (acquireVotes >= requiredVotes) {
      lockedScene = candidateScene
      lockedTrackingId = rawId
      lockedBox = rawBox
      lockedFaceNormHeight = rawFaceNormH
      lockedTargetScore = rawScore
      lastLockedSeenMs = nowMs
      onPerceptionUpdated(
        DetectedSubject(rawBox, candidateScene, conf, fd, clutter.lighting, clutter, expr, shoulderTilt, rawId, isSubjectLocked = true, faceNormHeight = rawFaceNormH),
        clutter,
        cachedLabelSet,
        false,
      )
    } else {
      onPerceptionUpdated(
        DetectedSubject(rawBox, candidateScene, conf, fd, clutter.lighting, clutter, expr, shoulderTilt, rawId, isSubjectLocked = false, faceNormHeight = rawFaceNormH),
        clutter,
        cachedLabelSet,
        true,
      )
    }
  }

  private fun scoreObject(box: NormalizedRect, obj: DetectedObject): Float {
    val conf = obj.labels.firstOrNull()?.confidence ?: 0.55f
    val distCenter = hypot((box.centerX - 0.5f).toDouble(), (box.centerY - 0.5f).toDouble()).toFloat()
    val centerBias = (1f - distCenter * 0.65f).coerceIn(0.3f, 1f)
    return box.area * (0.65f + conf * 0.55f) * centerBias
  }

  private fun smoothBoxWithDeadband(prev: NormalizedRect, next: NormalizedRect, heavySmooth: Boolean): NormalizedRect {
    val cxDiff = abs(prev.centerX - next.centerX)
    val cyDiff = abs(prev.centerY - next.centerY)
    val szDiff = abs(prev.width - next.width) + abs(prev.height - next.height)
    val centerDb = if (heavySmooth) 0.030f else 0.022f
    val sizeDb = if (heavySmooth) 0.042f else 0.032f
    if (cxDiff < centerDb && cyDiff < centerDb && szDiff < sizeDb) return prev
    val a = if (heavySmooth) 0.11f else 0.20f
    return NormalizedRect(
      left = prev.left * (1f - a) + next.left * a,
      top = prev.top * (1f - a) + next.top * a,
      right = prev.right * (1f - a) + next.right * a,
      bottom = prev.bottom * (1f - a) + next.bottom * a,
    )
  }

  private fun iou(a: NormalizedRect, b: NormalizedRect): Float {
    val ix1 = max(a.left, b.left); val iy1 = max(a.top, b.top)
    val ix2 = min(a.right, b.right); val iy2 = min(a.bottom, b.bottom)
    val iw = (ix2 - ix1).coerceAtLeast(0f); val ih = (iy2 - iy1).coerceAtLeast(0f)
    val inter = iw * ih
    val union = (a.area + b.area - inter).coerceAtLeast(1e-5f)
    return inter / union
  }

  private fun parseFaceExpr(face: Face): FaceExpressionState {
    val smile = face.smilingProbability ?: 0.4f
    val leftEye = face.leftEyeOpenProbability ?: 0.85f
    val rightEye = face.rightEyeOpenProbability ?: 0.85f
    val eyesOpen = minOf(leftEye, rightEye)
    val eulerY = face.headEulerAngleY
    val eulerZ = face.headEulerAngleZ
    val naturalPeak = eyesOpen >= 0.55f && (smile >= 0.48f || (abs(eulerY) in 6f..22f && smile >= 0.30f))
    return FaceExpressionState(eulerY, eulerZ, smile, eyesOpen, naturalPeak)
  }

  private fun extractShoulderTilt(pose: Pose?): Float? {
    val l = pose?.getPoseLandmark(PoseLandmark.LEFT_SHOULDER) ?: return null
    val r = pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER) ?: return null
    if (l.inFrameLikelihood < 0.72f || r.inFrameLikelihood < 0.72f) return null
    val dx = r.position.x - l.position.x
    val dy = r.position.y - l.position.y
    return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
  }

  /**
   * Strict human body check when relying on Pose without a detected face:
   * requires >=6 landmarks at >=0.72 likelihood, including head point + both shoulders + torso/arm point.
   */
  private fun extractValidatedPoseBodyBox(pose: Pose?, w: Int, h: Int, mirror: Boolean): NormalizedRect? {
    if (pose == null) return null
    val pts = pose.allPoseLandmarks.filter { it.inFrameLikelihood >= 0.72f }
    if (pts.size < 6) return null

    val hasHead = listOf(PoseLandmark.NOSE, PoseLandmark.LEFT_EYE, PoseLandmark.RIGHT_EYE, PoseLandmark.LEFT_EAR, PoseLandmark.RIGHT_EAR)
      .any { (pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f) >= 0.72f }
    val hasShoulders = (pose.getPoseLandmark(PoseLandmark.LEFT_SHOULDER)?.inFrameLikelihood ?: 0f) >= 0.72f &&
      (pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER)?.inFrameLikelihood ?: 0f) >= 0.72f
    val hasTorsoOrArm = listOf(PoseLandmark.LEFT_HIP, PoseLandmark.RIGHT_HIP, PoseLandmark.LEFT_ELBOW, PoseLandmark.RIGHT_ELBOW)
      .any { (pose.getPoseLandmark(it)?.inFrameLikelihood ?: 0f) >= 0.72f }
    if (!hasHead || !hasShoulders || !hasTorsoOrArm) return null

    val minX = pts.minOf { it.position.x } / w.coerceAtLeast(1)
    val maxX = pts.maxOf { it.position.x } / w.coerceAtLeast(1)
    val minY = pts.minOf { it.position.y } / h.coerceAtLeast(1)
    val maxY = pts.maxOf { it.position.y } / h.coerceAtLeast(1)
    val l = (minX - 0.05f).coerceIn(0f, 1f)
    val r = (maxX + 0.05f).coerceIn(0f, 1f)
    val t = (minY - 0.06f).coerceIn(0f, 1f)
    val b = (maxY + 0.06f).coerceIn(0f, 1f)
    val bw = (r - l).coerceAtLeast(0f)
    val bh = (b - t).coerceAtLeast(0f)
    if (bw * bh < 0.048f || bh < bw * 0.45f) return null
    return if (mirror) NormalizedRect((1f - r).coerceIn(0f, 1f), t, (1f - l).coerceIn(0f, 1f), b) else NormalizedRect(l, t, r, b)
  }

  private fun buildCompactLumaBitmap(image: Image): Bitmap? {
    val plane = image.planes.firstOrNull() ?: return null
    val w = 160; val h = 120
    val pixels = IntArray(w * h)
    val buf = plane.buffer; val rs = plane.rowStride; val ps = plane.pixelStride
    val iw = image.width.coerceAtLeast(1); val ih = image.height.coerceAtLeast(1)
    for (y in 0 until h) {
      val sy = (y * ih) / h
      val row = sy * rs
      for (x in 0 until w) {
        val sx = (x * iw) / w
        val idx = row + sx * ps
        val v = if (idx in 0 until buf.limit()) buf.get(idx).toInt() and 0xFF else 128
        pixels[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
      }
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
  }

  private fun toNormalized(r: Rect, w: Int, h: Int, mirror: Boolean): NormalizedRect {
    val fw = w.coerceAtLeast(1).toFloat(); val fh = h.coerceAtLeast(1).toFloat()
    val l = (r.left / fw).coerceIn(0f, 1f); val t = (r.top / fh).coerceIn(0f, 1f)
    val ri = (r.right / fw).coerceIn(0f, 1f); val b = (r.bottom / fh).coerceIn(0f, 1f)
    return if (mirror) NormalizedRect((1f - ri).coerceIn(0f, 1f), t, (1f - l).coerceIn(0f, 1f), b) else NormalizedRect(l, t, ri, b)
  }

  private fun expandPortraitBox(f: NormalizedRect) = NormalizedRect(
    (f.left - f.width * 0.25f).coerceIn(0f, 1f), (f.top - f.height * 0.16f).coerceIn(0f, 1f),
    (f.right + f.width * 0.25f).coerceIn(0f, 1f), (f.bottom + f.height * 0.45f).coerceIn(0f, 1f),
  )

  fun close() {
    if (isClosed.compareAndSet(false, true)) {
      runCatching { faceDetector.close() }
      runCatching { poseDetector.close() }
      runCatching { objectDetector.close() }
      runCatching { imageLabeler.close() }
    }
  }

  companion object {
    private val PET_KEYWORDS = setOf("dog", "cat", "pet", "puppy", "kitten", "animal", "bird", "mammal", "carnivore")
    private val ARCH_KEYWORDS = setOf("building", "architecture", "skyscraper", "tower", "bridge", "facade", "cityscape", "temple", "monument", "cathedral", "palace")
    private val LANDSCAPE_KEYWORDS = setOf(
      "sky", "nature", "landscape", "mountain", "tree", "forest", "water", "river", "lake",
      "sea", "ocean", "sunset", "sunrise", "cloud", "park", "garden", "grass", "meadow",
      "hill", "valley", "beach", "road", "street", "scenery", "horizon", "outdoor", "view"
    )
  }
}
