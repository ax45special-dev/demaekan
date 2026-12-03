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
    /** 例：「受けろ。時給、1800円です。4キロです。」 時間不明のときは時給の代わりに金額を読む */
    fun text(tone: Tone, v: Verdict, hourly: Int?, yen: Int, km: Double): String {
        val body = if (hourly != null && v != Verdict.UNKNOWN) "時給、${hourly}円です。" else "${yen}円です。"
        return tone.head(v) + body + "${kmText(km)}キロです。"
    }

    fun kmText(km: Double): String =
        if (km == Math.floor(km)) km.toLong().toString() else String.format(Locale.ROOT, "%.1f", km)
}

/**
 * 録音済みの声（assets/voice/ の部品）をつなげて読む。
 * 金額は100円単位、距離は10km未満は0.1km単位・それ以上は1km単位に丸める。
 * 部品は tools/gen_voice.py で作る（ここの範囲を変えたらそちらも合わせる）。
 */
object Clips {
    const val YEN_MIN = 100
    const val YEN_MAX = 5000
    const val KM_MAX = 30

    fun yen(v: Int): Int = ((v + 50) / 100 * 100).coerceIn(YEN_MIN, YEN_MAX)

    /** 0.1km 単位の値（1〜99 は 0.1刻み、100 以上は 10 刻み） */
    fun kmTenths(km: Double): Int {
        val d = Math.round(km * 10).toInt().coerceAtLeast(1)
        return if (d < 100) d else (Math.round(km).toInt() * 10).coerceAtMost(KM_MAX * 10)
    }

    fun list(tone: Tone, v: Verdict, hourly: Int?, yen: Int, km: Double): List<String> = listOf(
        "head/${tone.name}_${v.name}.ogg",
        if (hourly != null && v != Verdict.UNKNOWN) "rate/${yen(hourly)}.ogg" else "yen/${yen(yen)}.ogg",
        "km/${kmTenths(km)}.ogg"
    )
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
