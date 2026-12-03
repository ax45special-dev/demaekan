package com.example.offerjudge

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 日本語の読み上げ。読み上げ中は音楽・ナビを止めずに一時的に音量を下げてもらう（ダッキング）。
 * 新しい読み上げは前の読み上げを止めてから始める。
 */
class Speaker(context: Context) : TextToSpeech.OnInitListener {
    private val am = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .build()
    private val tts = TextToSpeech(context.applicationContext, this)

    @Volatile private var ready = false
    @Volatile private var pending: String? = null
    @Volatile private var lastId: String? = null
    private var seq = 0

    /** 日本語の音声が入っていない端末では false */
    @Volatile var japaneseAvailable = true
        private set

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val r = tts.setLanguage(Locale.JAPAN)
        japaneseAvailable = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        tts.setSpeechRate(1.15f)
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = releaseIfLast(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = releaseIfLast(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = releaseIfLast(utteranceId)
        })
        ready = true
        pending?.let {
            pending = null
            speak(it)
        }
    }

    fun speak(text: String) {
        if (!ready) {
            pending = text
            return
        }
        am.requestAudioFocus(focus)
        val id = "offer-${++seq}"
        lastId = id
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) // 前の読み上げは止める
    }

    // 前の読み上げが止められたときではなく、最後の読み上げが終わったときだけ音量を戻す
    private fun releaseIfLast(id: String?) {
        if (id == lastId) am.abandonAudioFocusRequest(focus)
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
        am.abandonAudioFocusRequest(focus)
    }
}
