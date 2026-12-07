package com.example.composition

import android.graphics.Rect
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
import java.util.concurrent.atomic.AtomicBoolean

/** Lightweight <=15fps ML Kit analyzer with EMA smoothing and anti-flicker hysteresis. */
class AiCompositionAnalyzer(
  private val isFrontCameraProvider: () -> Boolean,
  private val onSubjectUpdated: (DetectedSubject?) -> Unit,
) : ImageAnalysis.Analyzer {

  private val faceDetector = FaceDetection.getClient(
    FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).setMinFaceSize(0.08f).build()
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

  private var smoothedBox: NormalizedRect? = null
  private var lastValidDetectMs = 0L
  private var stableScene = CompositionSceneType.GENERAL
  private var pendingScene = CompositionSceneType.GENERAL
  private var pendingSceneHits = 0
  private var cachedLabelScene = CompositionSceneType.GENERAL
  private var cachedLabelMs = 0L

  @OptIn(ExperimentalGetImage::class)
  override fun analyze(imageProxy: ImageProxy) {
    if (isClosed.get()) { imageProxy.close(); return }
    val now = SystemClock.elapsedRealtime()
    if (now - lastAnalyzeMs < 75L || !isBusy.compareAndSet(false, true)) { imageProxy.close(); return }
    val mediaImage = imageProxy.image
    if (mediaImage == null) { isBusy.set(false); imageProxy.close(); return }

    lastAnalyzeMs = now
    frameCounter++
    val rotation = imageProxy.imageInfo.rotationDegrees
    val uprightW = if (rotation % 180 == 90) imageProxy.height else imageProxy.width
    val uprightH = if (rotation % 180 == 90) imageProxy.width else imageProxy.height
    val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

    val faceTask = faceDetector.process(inputImage)
    val objTask = objectDetector.process(inputImage)
    val labelTask = if (frameCounter % 4 == 1) imageLabeler.process(inputImage) else null

    Tasks.whenAllComplete(listOfNotNull(faceTask, objTask, labelTask)).addOnCompleteListener {
      try {
        if (!isClosed.get()) {
          processDetections(
            faces = if (faceTask.isSuccessful) faceTask.result.orEmpty() else emptyList(),
            objects = if (objTask.isSuccessful) objTask.result.orEmpty() else emptyList(),
            labels = if (labelTask != null && labelTask.isSuccessful) labelTask.result else null,
            uprightW = uprightW,
            uprightH = uprightH,
            mirrorX = isFrontCameraProvider(),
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
    objects: List<DetectedObject>,
    labels: List<ImageLabel>?,
    uprightW: Int,
    uprightH: Int,
    mirrorX: Boolean,
    nowMs: Long,
  ) {
    if (labels != null) {
      val s = classifyFromLabels(labels)
      if (s != CompositionSceneType.GENERAL) { cachedLabelScene = s; cachedLabelMs = nowMs }
      else if (nowMs - cachedLabelMs > 1200L) cachedLabelScene = CompositionSceneType.GENERAL
    }

    val bestFace = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
    val bestObj = objects.filter { it.boundingBox.width() * it.boundingBox.height() > uprightW * uprightH * 0.015f }
      .maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }

    var candidateScene = CompositionSceneType.GENERAL
    var rawBox: NormalizedRect? = null
    var conf = 0.8f

    if (bestFace != null) {
      candidateScene = CompositionSceneType.PORTRAIT
      rawBox = expandPortraitBox(toNormalized(bestFace.boundingBox, uprightW, uprightH, mirrorX))
      conf = 0.95f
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
    if (pendingSceneHits >= 2 || (candidateScene == CompositionSceneType.PORTRAIT && bestFace != null)) stableScene = candidateScene

    val fd = FrameDimensions(uprightW, uprightH)
    if (rawBox != null) {
      val next = smoothedBox?.let { p ->
        val a = 0.36f
        NormalizedRect(p.left * (1f - a) + rawBox.left * a, p.top * (1f - a) + rawBox.top * a, p.right * (1f - a) + rawBox.right * a, p.bottom * (1f - a) + rawBox.bottom * a)
      } ?: rawBox
      smoothedBox = next; lastValidDetectMs = nowMs
      onSubjectUpdated(DetectedSubject(next, stableScene, conf, fd))
    } else if (smoothedBox != null && nowMs - lastValidDetectMs < 380L) {
      onSubjectUpdated(DetectedSubject(smoothedBox!!, stableScene, 0.6f, fd))
    } else {
      smoothedBox = null; onSubjectUpdated(null)
    }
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
    return if (mirror) NormalizedRect((1f - ri).coerceIn(0f, 1f), t, (1f - l).coerceIn(0f, 1f), b)
    else NormalizedRect(l, t, ri, b)
  }

  private fun expandPortraitBox(f: NormalizedRect) = NormalizedRect(
    (f.left - f.width * 0.25f).coerceIn(0f, 1f),
    (f.top - f.height * 0.16f).coerceIn(0f, 1f),
    (f.right + f.width * 0.25f).coerceIn(0f, 1f),
    (f.bottom + f.height * 0.45f).coerceIn(0f, 1f),
  )

  fun close() {
    if (isClosed.compareAndSet(false, true)) {
      runCatching { faceDetector.close() }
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
