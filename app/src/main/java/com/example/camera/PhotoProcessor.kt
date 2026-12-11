package com.example.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * High-speed GPU capture & MediaStore pipeline supporting up to 50MP (8400px):
 * - Zero-copy raw JPEG pass-through when neutral upright back-camera capture (~100x faster)
 * - Reusable EGL shader path for styled 24MP/50MP captures
 * - Computes fast capture aesthetic score on thumbnail
 */
object PhotoProcessor {

  data class SavedPhotoItem(
    val uri: Uri,
    val thumbnail: Bitmap,
    val width: Int,
    val height: Int,
    val aestheticScore: Int = 82,
    val preset: FilterPreset = FilterPreset.NATURAL,
  )

  suspend fun processAndSave(
    context: Context,
    jpegBytes: ByteArray,
    rotationDegrees: Int,
    isFrontCamera: Boolean,
    params: ToneStyleParams,
    liveCompositionScore: Int? = null,
    rollCorrectionDeg: Float = 0f,
    subjectCenterNormalized: Pair<Float, Float>? = null,
    targetPointNormalized: Pair<Float, Float>? = null,
  ): SavedPhotoItem? =
    withContext(Dispatchers.IO) {
      val appCtx = context.applicationContext
      val noOp =
        params.normalizedIntensity <= 0.001f ||
          (params.preset == FilterPreset.NATURAL && abs(params.colorShift) < 0.015f && abs(params.toneShift) < 0.015f)
      val needsAutoCrop = abs(rollCorrectionDeg) >= 0.7f || (subjectCenterNormalized != null && targetPointNormalized != null)

      // Ultra-fast zero-copy path for neutral upright JPEGs when no horizon leveling / crop is needed
      if (noOp && rotationDegrees == 0 && !isFrontCamera && !needsAutoCrop) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        val w = bounds.outWidth.coerceAtLeast(1)
        val h = bounds.outHeight.coerceAtLeast(1)
        var s = 1
        while (max(w, h) / s > 240) s *= 2
        val thumb = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, BitmapFactory.Options().apply { inSampleSize = s })
        val uri = insertRawBytesToMediaStore(appCtx) { it.write(jpegBytes) }
        if (uri != null && thumb != null) {
          val score = AiRetouchEngine.scoreThumbnailAesthetics(thumb, liveCompositionScore)
          return@withContext SavedPhotoItem(uri, thumb, w, h, score, params.preset)
        }
        thumb?.recycle()
      }

      val oriented = decodeOriented(jpegBytes, rotationDegrees, isFrontCamera, maxEdge = 8400)
      val cropped = if (needsAutoCrop) {
        HighResSaliencyCrop.applyHorizonAndGoldenCrop(oriented, rollCorrectionDeg, subjectCenterNormalized, targetPointNormalized)
      } else {
        HighResSaliencyCrop.enforceThreeFourRatio(oriented)
      }
      if (cropped !== oriented && !oriented.isRecycled) oriented.recycle()

      val graded = if (noOp) cropped else renderStyledBitmapOffscreen(cropped, params)
      if (graded !== cropped && !cropped.isRecycled) cropped.recycle()

      val outW = graded.width
      val outH = graded.height
      val thumb = createThumbnail(graded)
      val score = AiRetouchEngine.scoreThumbnailAesthetics(thumb, liveCompositionScore)
      val uri = insertRawBytesToMediaStore(appCtx) { graded.compress(Bitmap.CompressFormat.JPEG, 96, it) }
      if (!graded.isRecycled) graded.recycle()

      if (uri != null) SavedPhotoItem(uri, thumb, outW, outH, score, params.preset)
      else {
        if (!thumb.isRecycled) thumb.recycle()
        null
      }
    }

  fun extractJpegBytes(imageProxy: ImageProxy): Pair<ByteArray, Int> {
    val buffer = imageProxy.planes[0].buffer
    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val rotation = imageProxy.imageInfo.rotationDegrees
    imageProxy.close()
    return bytes to rotation
  }

  fun uriExists(context: Context, uri: Uri): Boolean =
    runCatching {
      context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } ?: false
    }.getOrDefault(false)

  fun decodeUriPreview(context: Context, uri: Uri, maxEdge: Int = 1800): Bitmap? =
    runCatching {
      val r = context.contentResolver
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
      var sample = 1
      val maxDim = max(bounds.outWidth, bounds.outHeight)
      while (maxDim / sample > maxEdge) sample *= 2
      r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    }.getOrNull()

  private fun decodeOriented(bytes: ByteArray, rot: Int, mirror: Boolean, maxEdge: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    val maxDim = max(bounds.outWidth, bounds.outHeight)
    while (maxDim / sample > maxEdge) sample *= 2

    val raw = BitmapFactory.decodeByteArray(
      bytes, 0, bytes.size,
      BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 },
    ) ?: throw IllegalStateException("Decode failed")

    if (rot == 0 && !mirror) return raw
    val m = Matrix().apply {
      if (rot != 0) postRotate(rot.toFloat())
      if (mirror) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
  }

  fun renderStyledBitmapOffscreen(source: Bitmap, params: ToneStyleParams): Bitmap {
    val w = source.width
    val h = source.height
    var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    var context: EGLContext = EGL14.EGL_NO_CONTEXT
    var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    var program = 0
    val texIds = IntArray(1)

    return try {
      display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
      EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
      val cfgAttrs = intArrayOf(
        EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
      )
      val configs = arrayOfNulls<EGLConfig>(1)
      EGL14.eglChooseConfig(display, cfgAttrs, 0, configs, 0, 1, IntArray(1), 0)
      val cfg = configs[0] ?: return source

      context = EGL14.eglCreateContext(display, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
      surface = EGL14.eglCreatePbufferSurface(display, cfg, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
      if (surface == EGL14.EGL_NO_SURFACE) return source
      EGL14.eglMakeCurrent(display, surface, surface, context)

      val vs = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER).also { GLES20.glShaderSource(it, ToneShader.VERTEX_SHADER); GLES20.glCompileShader(it) }
      val fs = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER).also { GLES20.glShaderSource(it, ToneShader.BITMAP_FRAGMENT_SHADER); GLES20.glCompileShader(it) }
      program = GLES20.glCreateProgram().also {
        GLES20.glAttachShader(it, vs); GLES20.glAttachShader(it, fs); GLES20.glLinkProgram(it)
        GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs)
      }

      GLES20.glGenTextures(1, texIds, 0)
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
      GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, source, 0)

      GLES20.glViewport(0, 0, w, h)
      GLES20.glUseProgram(program)

      val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
      val verts = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
      val texc = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }

      GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
      GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTexture"), 0)
      GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexMatrix"), 1, false, identity, 0)
      GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uPreset"), params.preset.shaderId)
      GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uColorShift"), params.colorShift.coerceIn(-1f, 1f))
      GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uToneShift"), params.toneShift.coerceIn(-1f, 1f))
      GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uIntensity"), params.normalizedIntensity)

      val aPos = GLES20.glGetAttribLocation(program, "aPosition")
      val aTex = GLES20.glGetAttribLocation(program, "aTexCoord")
      GLES20.glEnableVertexAttribArray(aPos); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, verts)
      GLES20.glEnableVertexAttribArray(aTex); GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texc)
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
      GLES20.glFinish()

      val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
      GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
      if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return source
      pixels.rewind()
      Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
    } catch (_: Throwable) {
      source
    } finally {
      if (texIds[0] != 0) GLES20.glDeleteTextures(1, texIds, 0)
      if (program != 0) GLES20.glDeleteProgram(program)
      if (display != EGL14.EGL_NO_DISPLAY) {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
      }
    }
  }

  fun createThumbnail(source: Bitmap): Bitmap {
    val scale = 144f / minOf(source.width, source.height).coerceAtLeast(1)
    return Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1), (source.height * scale).toInt().coerceAtLeast(1), true)
  }

  inline fun insertRawBytesToMediaStore(
    context: Context,
    prefix: String = "TONECAM_",
    writeBlock: (java.io.OutputStream) -> Unit,
  ): Uri? {
    val fileName = "$prefix${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}.jpg"
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
      put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/ToneCam")
        put(MediaStore.Images.Media.IS_PENDING, 1)
      }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    return try {
      resolver.openOutputStream(uri)?.use(writeBlock) ?: return null
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
      }
      uri
    } catch (t: Throwable) {
      resolver.delete(uri, null, null)
      throw t
    }
  }
}
