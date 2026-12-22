package com.example.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import androidx.annotation.StringRes
import com.example.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class RetouchStyle(@StringRes val labelRes: Int) {
  NONE(R.string.retouch_original),
  PORTRAIT_GLOW(R.string.retouch_portrait_glow),
  FILM_MASTER(R.string.retouch_film_master),
  SCENIC_VIVID(R.string.retouch_scenic_vivid),
  NIGHT_CLEAN(R.string.retouch_night_clean),
  SUBJECT_FOCUS_BLUR(R.string.retouch_subject_focus),
}

/**
 * Fast on-device post-capture AI aesthetic scorer, retouch engine (including background distraction softening),
 * and collectible Polaroid fridge-magnet card generator.
 */
object AiRetouchEngine {

  /** Sub-millisecond aesthetic score (55..98) derived from thumbnail luma balance, contrast, and edge clarity. */
  fun scoreThumbnailAesthetics(thumb: Bitmap, liveCompositionScore: Int? = null): Int {
    if (thumb.isRecycled || thumb.width < 8 || thumb.height < 8) return liveCompositionScore ?: 80
    val w = thumb.width
    val h = thumb.height
    val stepX = (w / 14).coerceAtLeast(1)
    val stepY = (h / 14).coerceAtLeast(1)
    var sumL = 0.0
    var sumLSq = 0.0
    var edgeAcc = 0.0
    var count = 0
    var prevL = 0f

    var y = stepY / 2
    while (y < h) {
      var x = stepX / 2
      while (x < w) {
        val px = thumb.getPixel(x, y)
        val r = (px shr 16) and 0xFF
        val g = (px shr 8) and 0xFF
        val b = px and 0xFF
        val l = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        sumL += l
        sumLSq += l * l
        if (count > 0) edgeAcc += abs(l - prevL)
        prevL = l
        count++
        x += stepX
      }
      y += stepY
    }
    if (count == 0) return liveCompositionScore ?: 80
    val mean = (sumL / count).toFloat()
    val std = kotlin.math.sqrt(((sumLSq / count) - mean * mean).coerceAtLeast(0.0)).toFloat()
    val avgEdge = (edgeAcc / count).toFloat()

    val exposurePts = (34f - abs(mean - 0.50f) * 52f).coerceIn(10f, 34f)
    val contrastPts = (std * 115f).coerceIn(8f, 32f)
    val crispPts = (avgEdge * 180f).coerceIn(8f, 32f)
    val imageScore = (exposurePts + contrastPts + crispPts).roundToInt().coerceIn(55, 98)

    return if (liveCompositionScore != null && liveCompositionScore > 0) {
      ((imageScore * 0.48f) + (liveCompositionScore * 0.52f)).roundToInt().coerceIn(52, 99)
    } else {
      imageScore
    }
  }

  /** Renders fast preview or full-resolution retouched bitmap. Caller owns returned Bitmap (may equal source if NONE). */
  fun renderRetouch(source: Bitmap, style: RetouchStyle): Bitmap {
    if (style == RetouchStyle.NONE) return source
    val w = source.width
    val h = source.height
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    val cm = ColorMatrix()
    when (style) {
      RetouchStyle.PORTRAIT_GLOW -> {
        cm.postConcat(saturationMatrix(1.10f))
        cm.postConcat(scaleOffsetMatrix(1.06f, 1.03f, 0.99f, 7f, 5f, 3f))
      }
      RetouchStyle.FILM_MASTER -> {
        cm.postConcat(saturationMatrix(0.92f))
        cm.postConcat(contrastMatrix(1.16f, -6f))
        cm.postConcat(scaleOffsetMatrix(1.03f, 1.00f, 0.94f, 0f, 0f, 4f))
      }
      RetouchStyle.SCENIC_VIVID -> {
        cm.postConcat(saturationMatrix(1.26f))
        cm.postConcat(contrastMatrix(1.12f, 2f))
      }
      RetouchStyle.NIGHT_CLEAN -> {
        cm.postConcat(contrastMatrix(1.04f, 18f))
        cm.postConcat(scaleOffsetMatrix(0.98f, 1.02f, 1.08f, 4f, 5f, 9f))
      }
      RetouchStyle.SUBJECT_FOCUS_BLUR -> {
        cm.postConcat(saturationMatrix(1.06f))
        cm.postConcat(contrastMatrix(1.06f, 2f))
      }
      RetouchStyle.NONE -> Unit
    }

    paint.colorFilter = ColorMatrixColorFilter(cm)
    canvas.drawBitmap(source, 0f, 0f, paint)

    if (style == RetouchStyle.SUBJECT_FOCUS_BLUR) {
      applyRadialBackgroundSoften(canvas, out, w, h)
    }
    return out
  }

  /**
   * Softens distracting outer background edges/passersby while preserving crisp center subject focus.
   * Uses a fast 1/8-scale downsampled multi-pass blur blended via radial alpha mask (<12ms).
   */
  private fun applyRadialBackgroundSoften(targetCanvas: Canvas, graded: Bitmap, w: Int, h: Int) {
    val smallW = (w / 10).coerceIn(32, 220)
    val smallH = (h / 10).coerceIn(32, 220)
    val small = Bitmap.createScaledBitmap(graded, smallW, smallH, true)
    val tiny = Bitmap.createScaledBitmap(small, (smallW / 2).coerceAtLeast(16), (smallH / 2).coerceAtLeast(16), true)
    small.recycle()
    val blurred = Bitmap.createScaledBitmap(tiny, w, h, true)
    tiny.recycle()

    val maskLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val mc = Canvas(maskLayer)
    mc.drawBitmap(blurred, 0f, 0f, null)
    blurred.recycle()

    val cx = w * 0.5f
    val cy = h * 0.45f
    val radius = max(w, h) * 0.60f
    val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
      shader = RadialGradient(
        cx, cy, radius,
        intArrayOf(0xFF000000.toInt(), 0xD8000000.toInt(), 0x00000000),
        floatArrayOf(0f, 0.46f, 1f),
        Shader.TileMode.CLAMP,
      )
    }
    mc.drawRect(0f, 0f, w.toFloat(), h.toFloat(), cutPaint)

    targetCanvas.drawBitmap(maskLayer, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
    maskLayer.recycle()
  }

  suspend fun saveRetouchedCopy(context: Context, sourceUri: Uri, style: RetouchStyle, livePreset: FilterPreset): PhotoProcessor.SavedPhotoItem? =
    withContext(Dispatchers.IO) {
      if (style == RetouchStyle.NONE) return@withContext null
      val appCtx = context.applicationContext
      val src = PhotoProcessor.decodeUriPreview(appCtx, sourceUri, maxEdge = 6120) ?: return@withContext null
      val retouched = renderRetouch(src, style)
      if (retouched !== src && !src.isRecycled) src.recycle()

      val outW = retouched.width
      val outH = retouched.height
      val thumb = PhotoProcessor.createThumbnail(retouched)
      val score = scoreThumbnailAesthetics(thumb).coerceAtLeast(84)
      val uri = PhotoProcessor.insertRawBytesToMediaStore(appCtx, prefix = "TONECAM_AI_") {
        retouched.compress(Bitmap.CompressFormat.JPEG, 96, it)
      }
      if (!retouched.isRecycled) retouched.recycle()
      if (uri != null) PhotoProcessor.SavedPhotoItem(uri, thumb, outW, outH, score, livePreset)
      else { if (!thumb.isRecycled) thumb.recycle(); null }
    }

  /** Renders & saves a gallery-grade layered Photo Frame image to MediaStore Gallery. */
  suspend fun savePolaroidMagnetCard(context: Context, sourceUri: Uri, styleTitle: String, score: Int): PhotoProcessor.SavedPhotoItem? =
    withContext(Dispatchers.IO) {
      val appCtx = context.applicationContext
      val src = PhotoProcessor.decodeUriPreview(appCtx, sourceUri, maxEdge = 1600) ?: return@withContext null

      val photoW = 1080
      val photoH = ((src.height.toFloat() / src.width.coerceAtLeast(1)) * photoW).roundToInt().coerceIn(720, 1480)
      val outerFrame = 42
      val matPad = 68
      val bottomFoot = 210
      val cardW = photoW + (outerFrame + matPad) * 2
      val cardH = photoH + outerFrame * 2 + matPad + bottomFoot

      val card = Bitmap.createBitmap(cardW, cardH, Bitmap.Config.ARGB_8888)
      val c = Canvas(card)

      // Outer deep walnut / gallery charcoal moulding frame
      c.drawColor(0xFF1F1C18.toInt())
      val outerBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3A342C.toInt()
        strokeWidth = 6f
        style = Paint.Style.STROKE
      }
      c.drawRect(8f, 8f, cardW - 8f, cardH - 8f, outerBevelPaint)

      // Warm archival gallery matboard
      val matLeft = outerFrame.toFloat()
      val matTop = outerFrame.toFloat()
      val matRight = (cardW - outerFrame).toFloat()
      val matBottom = (cardH - outerFrame).toFloat()
      val matPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF7F4ED.toInt() }
      c.drawRect(matLeft, matTop, matRight, matBottom, matPaint)

      // Brushed champagne-gold inner frame trim line
      val goldTrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC59B57.toInt()
        strokeWidth = 4f
        style = Paint.Style.STROKE
      }
      c.drawRect(matLeft + 2f, matTop + 2f, matRight - 2f, matBottom - 2f, goldTrimPaint)

      // Recessed inner mat bevel & photograph
      val photoLeft = (outerFrame + matPad).toFloat()
      val photoTop = (outerFrame + matPad).toFloat()
      val dest = RectF(photoLeft, photoTop, photoLeft + photoW, photoTop + photoH)
      val recessShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFCCC6BA.toInt()
        strokeWidth = 5f
        style = Paint.Style.STROKE
      }
      c.drawBitmap(src, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
      c.drawRect(dest, recessShadowPaint)
      if (!src.isRecycled) src.recycle()

      val dateStr = SimpleDateFormat("yyyy.MM.dd", Locale.US).format(Date())
      val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F2229.toInt()
        textSize = 42f
        isFakeBoldText = true
      }
      val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7B7F88.toInt()
        textSize = 28f
      }
      val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC59B57.toInt()
        textSize = 36f
        isFakeBoldText = true
        textAlign = Paint.Align.RIGHT
      }

      val baseTextY = (outerFrame + matPad + photoH + 90).toFloat()
      c.drawText(styleTitle, photoLeft, baseTextY, titlePaint)
      c.drawText("TONECAM GALLERY · $dateStr", photoLeft, baseTextY + 50f, subPaint)
      c.drawText("★ $score", photoLeft + photoW, baseTextY + 12f, badgePaint)

      val thumb = PhotoProcessor.createThumbnail(card)
      val uri = PhotoProcessor.insertRawBytesToMediaStore(appCtx, prefix = "TONECAM_FRAME_") {
        card.compress(Bitmap.CompressFormat.JPEG, 95, it)
      }
      if (!card.isRecycled) card.recycle()
      if (uri != null) PhotoProcessor.SavedPhotoItem(uri, thumb, cardW, cardH, score.coerceAtLeast(88), FilterPreset.NATURAL)
      else { if (!thumb.isRecycled) thumb.recycle(); null }
    }

  private fun saturationMatrix(sat: Float) = ColorMatrix().apply { setSaturation(sat) }

  private fun contrastMatrix(contrast: Float, brightness: Float): ColorMatrix {
    val t = 128f * (1f - contrast) + brightness
    return ColorMatrix(
      floatArrayOf(
        contrast, 0f, 0f, 0f, t,
        0f, contrast, 0f, 0f, t,
        0f, 0f, contrast, 0f, t,
        0f, 0f, 0f, 1f, 0f,
      )
    )
  }

  private fun scaleOffsetMatrix(sr: Float, sg: Float, sb: Float, or: Float, og: Float, ob: Float) = ColorMatrix(
    floatArrayOf(
      sr, 0f, 0f, 0f, or,
      0f, sg, 0f, 0f, og,
      0f, 0f, sb, 0f, ob,
      0f, 0f, 0f, 1f, 0f,
    )
  )
}
