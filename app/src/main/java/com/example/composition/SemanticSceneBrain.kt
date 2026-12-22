package com.example.composition

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 0.5s asynchronous Semantic Scene Understanding Brain:
 * - Uses on-device Gemini Nano VLM via ML Kit GenAI Prompt API (AICore) when AVAILABLE on Android 8+/15+ devices
 * - Pairs continuously with Pose keypoints + Face Euler angles/smile + DepthClutterMap for zero-latency semantic decisions
 */
class SemanticSceneBrain {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val isInferring = AtomicBoolean(false)
  private var lastVlmAttemptMs = 0L

  @Volatile private var nanoModel: GenerativeModel? = null
  @Volatile private var nanoAvailable: Boolean = false
  @Volatile private var nanoChecked: Boolean = false
  @Volatile private var latestVlmDirective: SemanticDirective? = null
  @Volatile private var latestVlmMs: Long = 0L

  fun warmup() {
    if (nanoChecked || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    nanoChecked = true
    scope.launch {
      runCatching {
        val model = Generation.getClient()
        nanoModel = model
        val status = model.checkStatus()
        nanoAvailable = status == FeatureStatus.AVAILABLE
        if (nanoAvailable) runCatching { model.warmup() }
      }.onFailure {
        Log.d(TAG, "Gemini Nano AICore unavailable, using fast local visual-semantic analyzer")
        nanoAvailable = false
      }
    }
  }

  /** Triggers an asynchronous multimodal Gemini Nano VLM tick at most once every 500ms if AICore is ready. */
  fun maybeAnalyzeFrameAsync(bitmapProvider: () -> Bitmap?) {
    if (!nanoAvailable || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val now = SystemClock.elapsedRealtime()
    if (now - lastVlmAttemptMs < 500L || !isInferring.compareAndSet(false, true)) return
    val model = nanoModel ?: run { isInferring.set(false); return }
    val bmp = bitmapProvider() ?: run { isInferring.set(false); return }
    lastVlmAttemptMs = now

    scope.launch {
      try {
        val resp = model.generateContent(
          generateContentRequest(
            ImagePart(bmp),
            TextPart(
              "Evaluate photo composition briefly in one line: LENS=0.6|1|3|5 DIAG=CLEAR|CLUTTER|POLE|BACKLIT|SCENIC|STILL STEP=L|R|C PITCH=LOW|LEVEL|HIGH"
            ),
          ) {
            temperature = 0.1f
            maxOutputTokens = 40
          }
        )
        val txt = resp.candidates.firstOrNull()?.text.orEmpty()
        parseVlmDirective(txt)?.let {
          latestVlmDirective = it
          latestVlmMs = SystemClock.elapsedRealtime()
        }
      } catch (_: Throwable) {
        // Silent graceful fallback to deterministic visual semantic engine
      } finally {
        if (!bmp.isRecycled) bmp.recycle()
        isInferring.set(false)
      }
    }
  }

  fun evaluateSemanticDirective(
    subject: DetectedSubject?,
    clutter: DepthClutterMap,
    currentZoom: Float,
    maxZoom: Float,
    sceneLabels: Set<String>,
    minZoom: Float = 0.6f,
  ): SemanticDirective {
    val safeMin = minZoom.coerceIn(0.5f, 1.0f)
    val now = SystemClock.elapsedRealtime()
    val vlmActive = latestVlmDirective != null && (now - latestVlmMs) < 1800L
    val vlm = if (vlmActive) latestVlmDirective else null

    if (subject == null) {
      val isScenic = sceneLabels.any { it in SCENIC_LABELS } || clutter.bgClutterLeft < 0.14f && clutter.bgClutterRight < 0.14f
      if (vlm?.diagnosis == SemanticDiagnosis.SCENIC_WIDE || isScenic) {
        return SemanticDirective(
          diagnosis = SemanticDiagnosis.SCENIC_WIDE,
          recommendedZoom = if (currentZoom > 1.25f) 1.0f else null,
          shiftY = -0.04f,
          heightHint = HeightDeltaHint.LOWER_20CM,
          usedOnDeviceVlm = vlmActive,
          vlmSummary = vlm?.vlmSummary,
        )
      }
      return SemanticDirective(diagnosis = SemanticDiagnosis.CLEAR, usedOnDeviceVlm = vlmActive)
    }

    val box = subject.box
    val isPortrait = subject.scene == CompositionSceneType.PORTRAIT
    val isClipped = box.top < 0.05f || box.bottom > 0.96f || box.left < 0.05f || box.right > 0.96f
    val tooClose = (isPortrait && (box.height > 0.72f || (isClipped && box.height > 0.56f))) ||
      (!isPortrait && (box.area > 0.62f || (isClipped && box.area > 0.48f)))
    val hasEdgeStretch = currentZoom < 1.25f && (box.left < 0.14f || box.right > 0.86f)
    val avgBgClutter = (clutter.bgClutterLeft + clutter.bgClutterRight) * 0.5f
    val headCluttered = isPortrait && clutter.headRegionClutter > 0.25f
    val busyBg = avgBgClutter > 0.24f && box.area < 0.35f
    val isTabletop = sceneLabels.any { it in TABLETOP_LABELS }

    val diagnosis = when {
      vlm != null && vlm.diagnosis != SemanticDiagnosis.CLEAR -> vlm.diagnosis
      clutter.isBacklit -> SemanticDiagnosis.BACKLIT_PORTRAIT
      headCluttered -> SemanticDiagnosis.HEAD_DISTRACTION
      tooClose && currentZoom > safeMin + 0.15f -> SemanticDiagnosis.SCENIC_WIDE
      hasEdgeStretch && isPortrait -> SemanticDiagnosis.WIDE_EDGE_DISTORTION
      busyBg && isPortrait -> SemanticDiagnosis.CROWDED_BG
      isTabletop -> SemanticDiagnosis.TABLETOP_STILL
      else -> SemanticDiagnosis.CLEAR
    }

    val recZoom = when {
      vlm?.recommendedZoom != null -> vlm.recommendedZoom.coerceIn(safeMin, maxZoom)
      tooClose && currentZoom > 1.35f -> 1.0f
      tooClose && currentZoom > safeMin + 0.15f -> safeMin
      (diagnosis == SemanticDiagnosis.CROWDED_BG || diagnosis == SemanticDiagnosis.WIDE_EDGE_DISTORTION) &&
        !tooClose && currentZoom < 2.2f && maxZoom >= 3.0f -> 3.0f
      diagnosis == SemanticDiagnosis.TABLETOP_STILL && !tooClose && currentZoom < 2.0f && maxZoom >= 3.0f -> 3.0f
      diagnosis == SemanticDiagnosis.SCENIC_WIDE && currentZoom > 1.4f -> 1.0f
      (subject.scene == CompositionSceneType.ARCHITECTURE || subject.scene == CompositionSceneType.LANDSCAPE) &&
        isClipped && currentZoom > safeMin + 0.15f -> if (currentZoom > 1.35f) 1.0f else safeMin
      else -> null
    }

    val clearDir = clutter.clearSideDirection
    val shiftX = when {
      vlm != null && abs(vlm.shiftX) > 0.01f -> vlm.shiftX
      (headCluttered || busyBg) && clearDir != 0 -> clearDir * 0.08f
      else -> 0f
    }

    val heightHint = when {
      vlm?.heightHint != null && vlm.heightHint != HeightDeltaHint.NONE -> vlm.heightHint
      isPortrait && box.centerY > 0.56f -> HeightDeltaHint.LOWER_20CM
      diagnosis == SemanticDiagnosis.BACKLIT_PORTRAIT -> HeightDeltaHint.RAISE_SLIGHT
      else -> HeightDeltaHint.NONE
    }

    val directorCue = evaluateDirectorCue(subject)

    return SemanticDirective(
      diagnosis = diagnosis,
      recommendedZoom = recZoom,
      shiftX = shiftX,
      shiftY = when (heightHint) { HeightDeltaHint.LOWER_20CM -> -0.06f; HeightDeltaHint.RAISE_SLIGHT -> 0.06f; else -> 0f },
      depthZ = if (recZoom != null && recZoom > currentZoom + 0.8f) 0.45f else 0f,
      heightHint = heightHint,
      directorCue = directorCue,
      usedOnDeviceVlm = vlmActive,
      vlmSummary = vlm?.vlmSummary,
    )
  }

  private fun evaluateDirectorCue(subject: DetectedSubject): DirectorCueType {
    if (subject.scene != CompositionSceneType.PORTRAIT || subject.confidence < 0.88f) return DirectorCueType.NONE
    val expr = subject.expression ?: return DirectorCueType.NONE
    if (expr.isNaturalPeak) return DirectorCueType.BEST_TAKE_LOCKED
    return when {
      abs(expr.eulerY) < 4.5f && abs(expr.eulerZ) < 4.5f -> DirectorCueType.CHIN_RIGHT_10
      abs(subject.shoulderTiltDeg ?: 0f) < 2.2f && expr.smilingProb < 0.28f -> DirectorCueType.TILT_SOFTEN
      expr.smilingProb < 0.35f -> DirectorCueType.SMILE_NATURAL
      expr.eulerY > 24f -> DirectorCueType.CHIN_LEFT_10
      else -> DirectorCueType.NONE
    }
  }

  private fun parseVlmDirective(raw: String): SemanticDirective? {
    if (raw.isBlank()) return null
    val up = raw.uppercase()
    val diag = when {
      "POLE" in up -> SemanticDiagnosis.HEAD_DISTRACTION
      "CLUTTER" in up -> SemanticDiagnosis.CROWDED_BG
      "BACKLIT" in up -> SemanticDiagnosis.BACKLIT_PORTRAIT
      "SCENIC" in up -> SemanticDiagnosis.SCENIC_WIDE
      "STILL" in up -> SemanticDiagnosis.TABLETOP_STILL
      else -> SemanticDiagnosis.CLEAR
    }
    val zoom = when {
      "LENS=5" in up -> 5.0f
      "LENS=3" in up -> 3.0f
      "LENS=0.6" in up -> 0.6f
      "LENS=1" in up -> 1.0f
      else -> null
    }
    val shiftX = when {
      "STEP=L" in up -> -0.08f
      "STEP=R" in up -> 0.08f
      else -> 0f
    }
    val heightHint = when {
      "PITCH=LOW" in up -> HeightDeltaHint.LOWER_20CM
      "PITCH=HIGH" in up -> HeightDeltaHint.RAISE_SLIGHT
      else -> HeightDeltaHint.NONE
    }
    return SemanticDirective(
      diagnosis = diag,
      recommendedZoom = zoom,
      shiftX = shiftX,
      heightHint = heightHint,
      usedOnDeviceVlm = true,
      vlmSummary = raw.take(64),
    )
  }

  fun release() {
    scope.cancel()
    runCatching { nanoModel?.close() }
    nanoModel = null
    nanoAvailable = false
  }

  companion object {
    private const val TAG = "SemanticSceneBrain"
    private val SCENIC_LABELS = setOf("sky", "mountain", "ocean", "beach", "sea", "landscape", "cloud", "horizon", "sunset")
    private val TABLETOP_LABELS = setOf("coffee", "cup", "food", "table", "bowl", "plate", "drink", "bottle", "cake", "plant")
  }
}
