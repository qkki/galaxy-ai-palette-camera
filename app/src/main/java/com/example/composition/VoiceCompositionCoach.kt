package com.example.composition

import android.content.Context
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Decoupled on-device real-time voice guidance coach.
 * Lazily initializes TextToSpeech only when explicitly enabled, and releases immediately on mute/pause.
 */
class VoiceCompositionCoach(context: Context) {

  private val appContext = context.applicationContext
  private var tts: TextToSpeech? = null
  private var isReady = false
  private var isActive = false

  private var pendingHint: CompositionHintType = CompositionHintType.NONE
  private var pendingSinceMs = 0L
  private var lastSpokenHint: CompositionHintType = CompositionHintType.NONE
  private var lastSpokenMs = 0L

  private var lastCueKey: String = ""

  fun setActive(active: Boolean) {
    if (isActive == active) return
    isActive = active
    if (active) ensureTts() else shutdown()
  }

  fun speakStageCue(cueKey: String, textRes: Int, minCooldownMs: Long = 3200L) {
    if (!isActive || !isReady) return
    val now = SystemClock.elapsedRealtime()
    if (cueKey == lastCueKey && now - lastSpokenMs < 6500L) return
    if (cueKey != lastCueKey && now - lastSpokenMs < 1100L && lastCueKey.isNotEmpty()) return
    if (now - lastSpokenMs < minCooldownMs && cueKey == lastCueKey) return
    val text = appContext.getString(textRes)
    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "stage_$cueKey")
    lastCueKey = cueKey
    lastSpokenMs = now
  }

  fun onHintUpdated(hint: CompositionHintType) {
    if (!isActive || !isReady) return
    val voiceRes = hint.voiceRes ?: return
    val now = SystemClock.elapsedRealtime()
    if (hint != pendingHint) {
      pendingHint = hint
      pendingSinceMs = now
      return
    }
    if (now - pendingSinceMs < 650L) return
    val isReadyCue = voiceRes == com.example.R.string.voice_ready || voiceRes == com.example.R.string.voice_ar_locked
    val minCooldown = if (isReadyCue && lastSpokenHint != hint) 3000L else 4500L
    if (hint == lastSpokenHint && now - lastSpokenMs < 8000L) return
    if (now - lastSpokenMs < minCooldown) return

    val text = appContext.getString(voiceRes)
    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "comp_${hint.name}")
    lastSpokenHint = hint
    lastSpokenMs = now
  }

  fun shutdown() {
    isReady = false
    pendingHint = CompositionHintType.NONE
    lastSpokenHint = CompositionHintType.NONE
    lastCueKey = ""
    tts?.let { engine ->
      runCatching { engine.stop() }
      runCatching { engine.shutdown() }
    }
    tts = null
  }

  private fun ensureTts() {
    if (tts != null) return
    tts = TextToSpeech(appContext) { status ->
      if (status == TextToSpeech.SUCCESS && isActive) {
        val locale = Locale.getDefault()
        val res = tts?.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
          tts?.language = Locale.US
        }
        tts?.setSpeechRate(1.08f)
        isReady = true
      }
    }
  }
}
