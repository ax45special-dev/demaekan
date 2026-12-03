package com.example.offerjudge

import java.util.Locale

// 判定と読み上げ文の生成（Android に依存しない純粋な処理。単体テストあり）

/** 判定結果 */
enum class Verdict { SKIP, OK, GOOD, OVER_END, UNKNOWN }

/** 読み上げの口調。結論を先に、短く言い切る */
enum class Tone(val label: String, private val heads: Map<Verdict, String>) {
    PARTNER("相棒", mapOf(
        Verdict.GOOD to "受けろ。",
        Verdict.OK to "まあまあ。",
        Verdict.SKIP to "見送りだ。",
        Verdict.OVER_END to "終了時刻を過ぎる。",
        Verdict.UNKNOWN to "時間不明。"
    )),
    POLITE("丁寧", mapOf(
        Verdict.GOOD to "受けましょう。",
        Verdict.OK to "まあまあです。",
        Verdict.SKIP to "見送りましょう。",
        Verdict.OVER_END to "終了時刻を過ぎます。",
        Verdict.UNKNOWN to "時間が分かりません。"
    )),
    SIMPLE("シンプル", mapOf(
        Verdict.GOOD to "受ける。",
        Verdict.OK to "微妙。",
        Verdict.SKIP to "見送り。",
        Verdict.OVER_END to "終了超え。",
        Verdict.UNKNOWN to "時間不明。"
    )),
    TSUNDERE("ツンデレ", mapOf(
        Verdict.GOOD to "受けなさいよね。",
        Verdict.OK to "まあ、悪くないわね。",
        Verdict.SKIP to "やめときなさいよ。",
        Verdict.OVER_END to "時間過ぎちゃうわよ。",
        Verdict.UNKNOWN to "時間なんて読めないわよ。"
    ));

    fun head(v: Verdict): String = heads.getValue(v)
}

object Judge {
    /**
     * rate: 判定に使う時給（実質時給、なければ時給）。null = 時間不明
     * perKmTotal: 回送込みの1kmあたりの金額。これが minPerKm 未満なら一段階下げる
     */
    fun verdict(rate: Int?, good: Int, ok: Int, perKmTotal: Int?, minPerKm: Int, overEnd: Boolean): Verdict {
        if (overEnd) return Verdict.OVER_END
        if (rate == null) return Verdict.UNKNOWN
        var level = if (rate >= good) 2 else if (rate >= ok) 1 else 0
        if (isKmLow(perKmTotal, minPerKm) && level > 0) level--
        return listOf(Verdict.SKIP, Verdict.OK, Verdict.GOOD)[level]
    }

    fun isKmLow(perKmTotal: Int?, minPerKm: Int) = perKmTotal != null && perKmTotal < minPerKm
}

object Speech {
    /** 例：「受けろ。時給1800円、4キロ。」 時間不明のときは時給の代わりに金額を読む */
    fun text(tone: Tone, v: Verdict, hourly: Int?, yen: Int, km: Double): String {
        val body = if (hourly != null && v != Verdict.UNKNOWN) "時給${hourly}円、${kmText(km)}キロ。"
            else "${yen}円、${kmText(km)}キロ。"
        return tone.head(v) + body
    }

    fun kmText(km: Double): String =
        if (km == Math.floor(km)) km.toLong().toString() else String.format(Locale.ROOT, "%.1f", km)
}

/** 同じ案件を2回読まないための判定（新しい案件のときだけ true） */
class SpeechDeduper {
    private var lastKey: String? = null

    fun shouldSpeak(key: String): Boolean {
        if (key == lastKey) return false
        lastKey = key
        return true
    }
}
