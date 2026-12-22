package com.example.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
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
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * High-speed GPU capture & MediaStore pipeline supporting up to 200MP (16320x12240):
 * - Zero-copy raw JPEG pass-through whenever embedded EXIF orientation matches capture rotation
 * - Cached Offscreen GL shader session for styled captures (avoids shader recompilation per shot)
 * - Texture-size & memory-guarded scaling for 50MP/200MP styled captures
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

  private val glLock = Any()
  private var glProgramCache: CachedOffscreenGl? = null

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
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
      val rawW = bounds.outWidth.coerceAtLeast(1)
      val rawH = bounds.outHeight.coerceAtLeast(1)
      val hasHighResMargin = rawW.toLong() * rawH.toLong() >= 18_000_000L
      val needsAutoCrop = abs(rollCorrectionDeg) >= (if (hasHighResMargin) 0.7f else 2.2f) ||
        (hasHighResMargin && subjectCenterNormalized != null && targetPointNormalized != null)

      val exifRot = if (noOp && !isFrontCamera && !needsAutoCrop) readExifRotationDegrees(jpegBytes) else -1
      // Ultra-fast zero-copy raw JPEG pass-through: preserves full 200MP/50MP/24MP/12MP natively in ~15ms
      if (noOp && !isFrontCamera && !needsAutoCrop && (rotationDegrees == 0 || exifRot == rotationDegrees)) {
        val (dispW, dispH) = if (rotationDegrees % 180 == 90) rawH to rawW else rawW to rawH
        var s = 1
        while (max(rawW, rawH) / s > 240) s *= 2
        val rawThumb = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, BitmapFactory.Options().apply { inSampleSize = s })
        val thumb = rawThumb?.let { rotateThumbnailIfNeeded(it, rotationDegrees) }
        val uri = insertRawBytesToMediaStore(appCtx) { it.write(jpegBytes) }
        if (uri != null && thumb != null) {
          val score = AiRetouchEngine.scoreThumbnailAesthetics(thumb, liveCompositionScore)
          return@withContext SavedPhotoItem(uri, thumb, dispW, dispH, score, params.preset)
        }
        thumb?.recycle()
      }

      // Styled or leveled captures cap decode edge cleanly to stay safe on heap & GL_MAX_TEXTURE_SIZE
      val maxDecodeEdge = if (noOp) 8400 else 5800
      val oriented = decodeOriented(jpegBytes, rotationDegrees, isFrontCamera, maxEdge = maxDecodeEdge)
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

  private fun readExifRotationDegrees(bytes: ByteArray): Int =
    runCatching {
      val exif = ExifInterface(ByteArrayInputStream(bytes))
      when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)) {
        ExifInterface.ORIENTATION_NORMAL -> 0
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> -1
      }
    }.getOrDefault(-1)

  private fun rotateThumbnailIfNeeded(bmp: Bitmap, rotDeg: Int): Bitmap {
    if (rotDeg == 0) return bmp
    val m = Matrix().apply { postRotate(rotDeg.toFloat()) }
    return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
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
      val raw = r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        ?: return@runCatching null
      val rot = r.openInputStream(uri)?.use { stream ->
        runCatching {
          when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
          }
        }.getOrDefault(0)
      } ?: 0
      rotateThumbnailIfNeeded(raw, rot)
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

  fun renderStyledBitmapOffscreen(source: Bitmap, params: ToneStyleParams): Bitmap = synchronized(glLock) {
    val w = source.width
    val h = source.height
    return try {
      val gl = glProgramCache ?: CachedOffscreenGl().also { glProgramCache = it }
      gl.render(source, w, h, params)
    } catch (_: Throwable) {
      glProgramCache?.release()
      glProgramCache = null
      source
    }
  }

  private class CachedOffscreenGl {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val cfg: EGLConfig
    private val context: EGLContext
    private val program: Int
    private val verts = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val texc = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
    private val maxTexEdge: Int

    init {
      EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
      val cfgAttrs = intArrayOf(
        EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
      )
      val configs = arrayOfNulls<EGLConfig>(1)
      EGL14.eglChooseConfig(display, cfgAttrs, 0, configs, 0, 1, IntArray(1), 0)
      cfg = configs[0] ?: throw IllegalStateException("No EGLConfig")
      context = EGL14.eglCreateContext(display, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
      val tmp = EGL14.eglCreatePbufferSurface(display, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
      EGL14.eglMakeCurrent(display, tmp, tmp, context)
      val maxArr = IntArray(1)
      GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxArr, 0)
      maxTexEdge = maxArr[0].coerceIn(2048, 8192)
      val vs = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER).also { GLES20.glShaderSource(it, ToneShader.VERTEX_SHADER); GLES20.glCompileShader(it) }
      val fs = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER).also { GLES20.glShaderSource(it, ToneShader.BITMAP_FRAGMENT_SHADER); GLES20.glCompileShader(it) }
      program = GLES20.glCreateProgram().also {
        GLES20.glAttachShader(it, vs); GLES20.glAttachShader(it, fs); GLES20.glLinkProgram(it)
        GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs)
      }
      EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
      EGL14.eglDestroySurface(display, tmp)
    }

    fun render(source: Bitmap, origW: Int, origH: Int, params: ToneStyleParams): Bitmap {
      val scale = min(1f, maxTexEdge.toFloat() / max(origW, origH).coerceAtLeast(1))
      val w = (origW * scale).toInt().coerceAtLeast(1)
      val h = (origH * scale).toInt().coerceAtLeast(1)
      val inputBmp = if (w != origW || h != origH) Bitmap.createScaledBitmap(source, w, h, true) else source

      var surface: EGLSurface = EGL14.EGL_NO_SURFACE
      val texIds = IntArray(1)
      return try {
        surface = EGL14.eglCreatePbufferSurface(display, cfg, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        if (surface == EGL14.EGL_NO_SURFACE) return source
        EGL14.eglMakeCurrent(display, surface, surface, context)

        GLES20.glGenTextures(1, texIds, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, inputBmp, 0)

        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(program)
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
        verts.position(0); texc.position(0)
        GLES20.glEnableVertexAttribArray(aPos); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, verts)
        GLES20.glEnableVertexAttribArray(aTex); GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texc)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glFinish()

        val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return source
        pixels.rewind()
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
      } finally {
        if (inputBmp !== source && !inputBmp.isRecycled) inputBmp.recycle()
        if (texIds[0] != 0) GLES20.glDeleteTextures(1, texIds, 0)
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
      }
    }

    fun release() {
      if (program != 0) GLES20.glDeleteProgram(program)
      if (display != EGL14.EGL_NO_DISPLAY) {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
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
