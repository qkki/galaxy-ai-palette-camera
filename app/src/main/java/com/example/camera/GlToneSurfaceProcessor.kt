package com.example.camera

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/** Lock-free OpenGL ES 2.0 SurfaceProcessor with zero-allocation per-frame draw loop. */
class GlToneSurfaceProcessor : SurfaceProcessor {

  private val glThread = HandlerThread("ToneCamGl").apply { start() }
  private val glHandler = Handler(glThread.looper)
  val glExecutor: Executor = Executor { r -> if (!isReleased) glHandler.post(r) }

  @Volatile private var presetId = 0
  @Volatile private var colorShift = 0f
  @Volatile private var toneShift = 0f
  @Volatile private var intensity = 0.75f
  @Volatile private var isReleased = false

  private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
  private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
  private var eglConfig: EGLConfig? = null
  private var tempPbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
  private var programId = 0
  private var aPosLoc = -1
  private var aTexLoc = -1
  private var uMatLoc = -1
  private var uTexLoc = -1
  private var uPresetLoc = -1
  private var uColorLoc = -1
  private var uToneLoc = -1
  private var uIntLoc = -1

  private var activeSt: SurfaceTexture? = null
  private var activeTexId = 0
  private var activeOut: SurfaceOutput? = null
  private var outputEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
  private var hasLatchedFrame = false

  private val texIdsScratch = IntArray(1)
  private val texMatrix = FloatArray(16)
  private val updatedMatrix = FloatArray(16)
  private val vertexBuf: FloatBuffer = directFloatBuf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
  private val texBuf: FloatBuffer = directFloatBuf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)

  init { glHandler.post { initGl() } }

  fun updateParams(params: ToneStyleParams) {
    presetId = params.preset.shaderId
    colorShift = params.colorShift.coerceIn(-1f, 1f)
    toneShift = params.toneShift.coerceIn(-1f, 1f)
    intensity = params.normalizedIntensity
    if (!isReleased && hasLatchedFrame) glHandler.post { drawCurrentFrame() }
  }

  override fun onInputSurface(request: SurfaceRequest) {
    if (isReleased) { request.willNotProvideSurface(); return }
    initGl(); makeTempCurrent()
    GLES20.glGenTextures(1, texIdsScratch, 0)
    val texId = texIdsScratch[0]
    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

    val st = SurfaceTexture(texId).apply {
      setDefaultBufferSize(request.resolution.width, request.resolution.height)
      setOnFrameAvailableListener({ handleFrameAvailable(this) }, glHandler)
    }
    val surface = Surface(st)
    activeSt = st; activeTexId = texId; hasLatchedFrame = false

    request.provideSurface(surface, glExecutor) {
      makeTempCurrent(); surface.release(); st.release()
      texIdsScratch[0] = texId
      if (texId != 0) GLES20.glDeleteTextures(1, texIdsScratch, 0)
      if (activeSt === st) { activeSt = null; activeTexId = 0; hasLatchedFrame = false }
    }
  }

  override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
    if (isReleased) { surfaceOutput.close(); return }
    initGl(); releaseOutputSurface()
    activeOut = surfaceOutput
    val surface = surfaceOutput.getSurface(glExecutor) { if (activeOut === surfaceOutput) releaseOutputSurface() }
    outputEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
    if (outputEglSurface == EGL14.EGL_NO_SURFACE) { releaseOutputSurface(); return }
    if (hasLatchedFrame) drawCurrentFrame()
  }

  private fun handleFrameAvailable(st: SurfaceTexture) {
    if (isReleased) return
    runCatching {
      makeTempCurrent()
      st.updateTexImage()
      if (st === activeSt) { hasLatchedFrame = true; drawCurrentFrame() }
    }
  }

  private fun drawCurrentFrame() {
    val st = activeSt ?: return
    val out = activeOut ?: return
    if (outputEglSurface == EGL14.EGL_NO_SURFACE || activeTexId == 0) return
    runCatching {
      EGL14.eglMakeCurrent(eglDisplay, outputEglSurface, outputEglSurface, eglContext)
      st.getTransformMatrix(texMatrix)
      out.updateTransformMatrix(updatedMatrix, texMatrix)
      GLES20.glViewport(0, 0, out.size.width, out.size.height)
      GLES20.glUseProgram(programId)
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
      GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, activeTexId)
      GLES20.glUniform1i(uTexLoc, 0)
      GLES20.glUniformMatrix4fv(uMatLoc, 1, false, updatedMatrix, 0)
      GLES20.glUniform1i(uPresetLoc, presetId)
      GLES20.glUniform1f(uColorLoc, colorShift)
      GLES20.glUniform1f(uToneLoc, toneShift)
      GLES20.glUniform1f(uIntLoc, intensity)
      vertexBuf.position(0); GLES20.glEnableVertexAttribArray(aPosLoc); GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)
      texBuf.position(0); GLES20.glEnableVertexAttribArray(aTexLoc); GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf)
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
      GLES20.glDisableVertexAttribArray(aPosLoc); GLES20.glDisableVertexAttribArray(aTexLoc)
      EGLExt.eglPresentationTimeANDROID(eglDisplay, outputEglSurface, st.timestamp)
      EGL14.eglSwapBuffers(eglDisplay, outputEglSurface)
    }.onFailure { Log.w(TAG, "Draw err", it) }
  }

  fun release() {
    if (isReleased) return
    isReleased = true
    glHandler.post {
      releaseOutputSurface()
      if (programId != 0) GLES20.glDeleteProgram(programId)
      if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (tempPbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, tempPbuffer)
        if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
        EGL14.eglTerminate(eglDisplay)
        eglDisplay = EGL14.EGL_NO_DISPLAY
      }
      glThread.quitSafely()
    }
  }

  private fun initGl() {
    if (eglDisplay != EGL14.EGL_NO_DISPLAY) return
    eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    EGL14.eglInitialize(eglDisplay, IntArray(2), 0, IntArray(2), 1)
    val cfgAttrs = intArrayOf(
      EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
      EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
    )
    val configs = arrayOfNulls<EGLConfig>(1)
    EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, configs, 0, 1, IntArray(1), 0)
    eglConfig = configs[0]
    eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
    tempPbuffer = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
    makeTempCurrent()

    val vs = compile(GLES20.GL_VERTEX_SHADER, ToneShader.VERTEX_SHADER)
    val fs = compile(GLES20.GL_FRAGMENT_SHADER, ToneShader.PREVIEW_FRAGMENT_SHADER)
    programId = GLES20.glCreateProgram().also {
      GLES20.glAttachShader(it, vs); GLES20.glAttachShader(it, fs); GLES20.glLinkProgram(it)
      GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs)
    }
    aPosLoc = GLES20.glGetAttribLocation(programId, "aPosition")
    aTexLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
    uMatLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
    uTexLoc = GLES20.glGetUniformLocation(programId, "uTexture")
    uPresetLoc = GLES20.glGetUniformLocation(programId, "uPreset")
    uColorLoc = GLES20.glGetUniformLocation(programId, "uColorShift")
    uToneLoc = GLES20.glGetUniformLocation(programId, "uToneShift")
    uIntLoc = GLES20.glGetUniformLocation(programId, "uIntensity")
  }

  private fun makeTempCurrent() {
    if (eglDisplay != EGL14.EGL_NO_DISPLAY && tempPbuffer != EGL14.EGL_NO_SURFACE) {
      EGL14.eglMakeCurrent(eglDisplay, tempPbuffer, tempPbuffer, eglContext)
    }
  }

  private fun releaseOutputSurface() {
    if (outputEglSurface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
      makeTempCurrent(); EGL14.eglDestroySurface(eglDisplay, outputEglSurface); outputEglSurface = EGL14.EGL_NO_SURFACE
    }
    activeOut?.close(); activeOut = null
  }

  private fun compile(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
  private fun directFloatBuf(vararg v: Float) = ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }

  companion object { private const val TAG = "GlToneSurfaceProcessor" }
}
