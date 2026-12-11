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

/**
 * High-speed ML Kit vision perception base:
 * - Face detection with Euler Y/Z + Smile + Eyes Open classification
 * - Real-time skeletal Pose keypoints (PoseDetection STREAM_MODE)
 * - Object & ImageLabel classification + single-frame DepthClutterMap
 * - Triggers 0.5s async Gemini Nano VLM tick via SemanticSceneBrain when AICore is available
 */
class AiCompositionAnalyzer(
  private val isFrontCameraProvider: () -> Boolean,
  private val semanticBrain: SemanticSceneBrain,
  private val onPerceptionUpdated: (DetectedSubject?, DepthClutterMap, Set<String>) -> Unit,
) : ImageAnalysis.Analyzer {

  private val faceDetector = FaceDetection.getClient(
    FaceDetectorOptions.Builder()
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
      .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
      .setMinFaceSize(0.08f)
      .build()
  )
  private val poseDetector = PoseDetection.getClient(
    PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.STREAM_MODE).build()
  )
  private val objectDetector = ObjectDetection.getClient(
    ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.STREAM_MODE).enableClassification().build()
  )
  private val imageLabeler = ImageLabeling.getClient(
    ImageLabelerOptions.Builder().setConfidenceThreshold(0.56f).build()
  )

  private val isBusy = AtomicBoolean(false)
  private val isClosed = AtomicBoolean(false)
  private var lastAnalyzeMs = 0L
  private var frameCounter = 0

  private var smoothedBox: NormalizedRect? = null
  private var lastValidDetectMs = 0L
  private var stableScene = CompositionSceneType.GENERAL
  private var pendingScene = CompositionSceneType.GENERAL
  private var pendingSceneHits = 0
  private var cachedLabelScene = CompositionSceneType.GENERAL
  private var cachedLabelSet: Set<String> = emptySet()
  private var cachedLabelMs = 0L

  @OptIn(ExperimentalGetImage::class)
  override fun analyze(imageProxy: ImageProxy) {
    if (isClosed.get()) { imageProxy.close(); return }
    val now = SystemClock.elapsedRealtime()
    // Target ~20-30fps perception cadence while leaving GPU/UI completely uncontested
    if (now - lastAnalyzeMs < 40L || !isBusy.compareAndSet(false, true)) { imageProxy.close(); return }
    val mediaImage = imageProxy.image
    if (mediaImage == null) { isBusy.set(false); imageProxy.close(); return }

    lastAnalyzeMs = now
    frameCounter++
    val rotation = imageProxy.imageInfo.rotationDegrees
    val uprightW = if (rotation % 180 == 90) imageProxy.height else imageProxy.width
    val uprightH = if (rotation % 180 == 90) imageProxy.width else imageProxy.height
    val clutter = DepthSaliencyEstimator.estimate(mediaImage, smoothedBox)

    semanticBrain.maybeAnalyzeFrameAsync { buildCompactLumaBitmap(mediaImage) }

    val inputImage = InputImage.fromMediaImage(mediaImage, rotation)
    val faceTask = faceDetector.process(inputImage)
    val poseTask = poseDetector.process(inputImage)
    val objTask = objectDetector.process(inputImage)
    val labelTask = if (frameCounter % 5 == 1) imageLabeler.process(inputImage) else null

    Tasks.whenAllComplete(listOfNotNull(faceTask, poseTask, objTask, labelTask)).addOnCompleteListener {
      try {
        if (!isClosed.get()) {
          processDetections(
            faces = if (faceTask.isSuccessful) faceTask.result.orEmpty() else emptyList(),
            pose = if (poseTask.isSuccessful) poseTask.result else null,
            objects = if (objTask.isSuccessful) objTask.result.orEmpty() else emptyList(),
            labels = if (labelTask != null && labelTask.isSuccessful) labelTask.result else null,
            uprightW = uprightW,
            uprightH = uprightH,
            mirrorX = isFrontCameraProvider(),
            clutter = clutter,
            nowMs = SystemClock.elapsedRealtime(),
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
    if (labels != null) {
      cachedLabelSet = labels.map { it.text.lowercase() }.toSet()
      val s = classifyFromLabels(labels)
      if (s != CompositionSceneType.GENERAL) { cachedLabelScene = s; cachedLabelMs = nowMs }
      else if (nowMs - cachedLabelMs > 1200L) cachedLabelScene = CompositionSceneType.GENERAL
    }

    val bestFace = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
    val bestObj = objects.filter { it.boundingBox.width() * it.boundingBox.height() > uprightW * uprightH * 0.015f }
      .maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }

    val shoulderTilt = extractShoulderTilt(pose)
    val poseBodyBox = extractPoseBodyBox(pose, uprightW, uprightH, mirrorX)

    var candidateScene = CompositionSceneType.GENERAL
    var rawBox: NormalizedRect? = null
    var conf = 0.8f
    var expression: FaceExpressionState? = null

    if (bestFace != null) {
      candidateScene = CompositionSceneType.PORTRAIT
      val faceBox = toNormalized(bestFace.boundingBox, uprightW, uprightH, mirrorX)
      rawBox = poseBodyBox ?: expandPortraitBox(faceBox)
      conf = 0.96f
      val smile = bestFace.smilingProbability ?: 0.4f
      val leftEye = bestFace.leftEyeOpenProbability ?: 0.85f
      val rightEye = bestFace.rightEyeOpenProbability ?: 0.85f
      val eyesOpen = minOf(leftEye, rightEye)
      val eulerY = bestFace.headEulerAngleY
      val eulerZ = bestFace.headEulerAngleZ
      val naturalPeak = eyesOpen >= 0.55f && (smile >= 0.48f || (abs(eulerY) in 6f..22f && smile >= 0.30f))
      expression = FaceExpressionState(eulerY, eulerZ, smile, eyesOpen, naturalPeak)
    } else if (poseBodyBox != null) {
      candidateScene = CompositionSceneType.PORTRAIT
      rawBox = poseBodyBox
      conf = 0.88f
    } else if (bestObj != null) {
      val cat = bestObj.labels.firstOrNull()?.text.orEmpty().lowercase()
      candidateScene = when {
        cachedLabelScene != CompositionSceneType.GENERAL -> cachedLabelScene
        cat.contains("place") -> CompositionSceneType.ARCHITECTURE
        cat.contains("fashion") -> CompositionSceneType.PORTRAIT
        else -> CompositionSceneType.GENERAL
      }
      rawBox = toNormalized(bestObj.boundingBox, uprightW, uprightH, mirrorX)
      conf = bestObj.labels.firstOrNull()?.confidence ?: 0.72f
    } else if (cachedLabelScene == CompositionSceneType.ARCHITECTURE) {
      candidateScene = CompositionSceneType.ARCHITECTURE
      rawBox = NormalizedRect(0.20f, 0.18f, 0.80f, 0.82f)
      conf = 0.70f
    }

    if (candidateScene == pendingScene) pendingSceneHits++ else { pendingScene = candidateScene; pendingSceneHits = 1 }
    if (pendingSceneHits >= 2 || (candidateScene == CompositionSceneType.PORTRAIT && (bestFace != null || poseBodyBox != null))) {
      stableScene = candidateScene
    }

    val fd = FrameDimensions(uprightW, uprightH)
    if (rawBox != null) {
      val next = smoothedBox?.let { p ->
        val a = 0.38f
        NormalizedRect(p.left * (1f - a) + rawBox.left * a, p.top * (1f - a) + rawBox.top * a, p.right * (1f - a) + rawBox.right * a, p.bottom * (1f - a) + rawBox.bottom * a)
      } ?: rawBox
      smoothedBox = next; lastValidDetectMs = nowMs
      onPerceptionUpdated(
        DetectedSubject(next, stableScene, conf, fd, clutter.lighting, clutter, expression, shoulderTilt),
        clutter,
        cachedLabelSet,
      )
    } else if (smoothedBox != null && nowMs - lastValidDetectMs < 380L) {
      onPerceptionUpdated(
        DetectedSubject(smoothedBox!!, stableScene, 0.6f, fd, clutter.lighting, clutter, expression, shoulderTilt),
        clutter,
        cachedLabelSet,
      )
    } else {
      smoothedBox = null
      onPerceptionUpdated(null, clutter, cachedLabelSet)
    }
  }

  private fun extractShoulderTilt(pose: Pose?): Float? {
    val l = pose?.getPoseLandmark(PoseLandmark.LEFT_SHOULDER) ?: return null
    val r = pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER) ?: return null
    if (l.inFrameLikelihood < 0.45f || r.inFrameLikelihood < 0.45f) return null
    val dx = r.position.x - l.position.x
    val dy = r.position.y - l.position.y
    return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
  }

  private fun extractPoseBodyBox(pose: Pose?, w: Int, h: Int, mirror: Boolean): NormalizedRect? {
    val pts = pose?.allPoseLandmarks?.filter { it.inFrameLikelihood >= 0.55f } ?: return null
    if (pts.size < 4) return null
    val minX = pts.minOf { it.position.x } / w.coerceAtLeast(1)
    val maxX = pts.maxOf { it.position.x } / w.coerceAtLeast(1)
    val minY = pts.minOf { it.position.y } / h.coerceAtLeast(1)
    val maxY = pts.maxOf { it.position.y } / h.coerceAtLeast(1)
    val l = (minX - 0.05f).coerceIn(0f, 1f)
    val r = (maxX + 0.05f).coerceIn(0f, 1f)
    val t = (minY - 0.06f).coerceIn(0f, 1f)
    val b = (maxY + 0.06f).coerceIn(0f, 1f)
    if ((r - l) * (b - t) < 0.02f) return null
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

  private fun classifyFromLabels(labels: List<ImageLabel>): CompositionSceneType {
    for (l in labels) {
      val t = l.text.lowercase()
      if (t in PET_KEYWORDS) return CompositionSceneType.PET
      if (t in ARCH_KEYWORDS) return CompositionSceneType.ARCHITECTURE
      if (t in PORTRAIT_KEYWORDS) return CompositionSceneType.PORTRAIT
    }
    return CompositionSceneType.GENERAL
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
    private val ARCH_KEYWORDS = setOf("building", "architecture", "skyscraper", "house", "tower", "bridge", "facade", "cityscape", "temple", "roof", "interior")
    private val PORTRAIT_KEYWORDS = setOf("person", "human", "smile", "selfie", "portrait", "face", "man", "woman", "child")
  }
}
