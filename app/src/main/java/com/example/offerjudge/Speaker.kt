package com.example.offerjudge

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 読み上げ。録音済みの声（花音）の部品があればそれをつないで鳴らし、なければ端末の読み上げを使う。
 * 読み上げ中は音楽・ナビを止めずに一時的に音量を下げてもらう（ダッキング）。
 * 新しい読み上げは前の読み上げを止めてから始める。
 */
class Speaker(context: Context) : TextToSpeech.OnInitListener {
    private val app = context.applicationContext
    private val am = app.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .build()
    private val tts = TextToSpeech(app, this)

    @Volatile private var ready = false
    @Volatile private var pending: String? = null
    @Volatile private var lastId: String? = null
    private var seq = 0
    private var players: List<MediaPlayer> = emptyList()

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

    /** clips があれば録音の声で、なければ（部品が足りなければ）text を端末の読み上げで読む */
    fun speak(text: String, clips: List<String>? = null) {
        stopClips()
        if (clips != null && playClips(clips)) {
            lastId = null
            tts.stop()
            return
        }
        speakTts(text)
    }

    private fun speakTts(text: String) {
        if (!ready) {
            pending = text
            return
        }
        am.requestAudioFocus(focus)
        val id = "offer-${++seq}"
        lastId = id
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) // 前の読み上げは止める
    }

    // 部品を前もって全部用意し、終わったら次が切れ目なく鳴るようにつなぐ
    private fun playClips(names: List<String>): Boolean {
        val ps = mutableListOf<MediaPlayer>()
        try {
            for (n in names) {
                val mp = MediaPlayer()
                ps += mp
                app.assets.openFd("voice/$n").use { fd ->
                    mp.setAudioAttributes(attrs)
                    mp.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                }
                mp.prepare()
            }
        } catch (e: Exception) {
            ps.forEach { it.release() }
            return false
        }
        for (i in 0 until ps.size - 1) ps[i].setNextMediaPlayer(ps[i + 1])
        val last = ps.last()
        last.setOnCompletionListener {
            if (players === ps) {
                stopClips()
                am.abandonAudioFocusRequest(focus)
            }
        }
        players = ps
        am.requestAudioFocus(focus)
        ps.first().start()
        return true
    }

    private fun stopClips() {
        val ps = players
        players = emptyList()
        ps.forEach {
            try {
                it.stop()
            } catch (_: Exception) {
            }
            it.release()
        }
    }

    // 前の読み上げが止められたときではなく、最後の読み上げが終わったときだけ音量を戻す
    private fun releaseIfLast(id: String?) {
        if (id == lastId) am.abandonAudioFocusRequest(focus)
    }

    fun shutdown() {
        stopClips()
        tts.stop()
        tts.shutdown()
        am.abandonAudioFocusRequest(focus)
    }
}
