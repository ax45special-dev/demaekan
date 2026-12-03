package com.example.offerjudge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    private fun v(rate: Int?, perKm: Int? = 200, overEnd: Boolean = false) =
        Judge.verdict(rate, good = 1500, ok = 1100, perKmTotal = perKm, minPerKm = 100, overEnd = overEnd)

    @Test fun judgesByHourlyRate() {
        assertEquals(Verdict.GOOD, v(1500))
        assertEquals(Verdict.OK, v(1499))
        assertEquals(Verdict.OK, v(1100))
        assertEquals(Verdict.SKIP, v(1099))
    }

    @Test fun lowYenPerKmDowngradesOneStep() {
        assertEquals(Verdict.OK, v(1800, perKm = 99))
        assertEquals(Verdict.SKIP, v(1200, perKm = 99))
        assertEquals(Verdict.SKIP, v(900, perKm = 99))   // 見送りはそれ以上下がらない
        assertEquals(Verdict.GOOD, v(1800, perKm = 100))  // 下限ちょうどは下げない
        assertEquals(Verdict.GOOD, v(1800, perKm = null)) // 距離不明なら下げない
    }

    @Test fun overEndAndUnknownComeFirst() {
        assertEquals(Verdict.OVER_END, v(2000, overEnd = true))
        assertEquals(Verdict.OVER_END, v(null, overEnd = true))
        assertEquals(Verdict.UNKNOWN, v(null))
    }

    @Test fun speechPutsConclusionFirst() {
        assertEquals("受けろ。時給、1800円です。4キロです。", Speech.text(Tone.PARTNER, Verdict.GOOD, 1800, 801, 4.0))
        assertEquals("まあまあ。時給、1200円です。2.6キロです。", Speech.text(Tone.PARTNER, Verdict.OK, 1200, 663, 2.6))
        assertEquals("見送りだ。時給、900円です。3.4キロです。", Speech.text(Tone.PARTNER, Verdict.SKIP, 900, 580, 3.4))
        assertEquals("時間不明。663円です。2.6キロです。", Speech.text(Tone.PARTNER, Verdict.UNKNOWN, null, 663, 2.6))
        assertEquals("受けなさいよね。時給、1800円です。4キロです。", Speech.text(Tone.TSUNDERE, Verdict.GOOD, 1800, 801, 4.0))
    }

    @Test fun clipsAreRoundedAndInRange() {
        assertEquals(
            listOf("head/PARTNER_GOOD.ogg", "rate/1800.ogg", "km/40.ogg"),
            Clips.list(Tone.PARTNER, Verdict.GOOD, 1849, 801, 4.0)
        )
        assertEquals(
            listOf("head/TSUNDERE_UNKNOWN.ogg", "yen/700.ogg", "km/26.ogg"),
            Clips.list(Tone.TSUNDERE, Verdict.UNKNOWN, null, 663, 2.6)
        )
        assertEquals(1900, Clips.yen(1850))
        assertEquals(100, Clips.yen(10))
        assertEquals(5000, Clips.yen(9800))
        assertEquals(1, Clips.kmTenths(0.0))
        assertEquals(99, Clips.kmTenths(9.94))
        assertEquals(100, Clips.kmTenths(9.96))
        assertEquals(130, Clips.kmTenths(12.5))
        assertEquals(300, Clips.kmTenths(45.0))
    }

    @Test fun everyClipFileExists() {
        // 読み上げで使いうる部品がすべて assets に入っていること
        val dir = listOf("src/main/assets/voice", "app/src/main/assets/voice").map { java.io.File(it) }
            .firstOrNull { it.isDirectory } ?: throw AssertionError("assets/voice が見つかりません")
        val names = mutableSetOf<String>()
        for (t in Tone.values()) for (v in Verdict.values()) {
            for (r in 0..6000 step 50) names += Clips.list(t, v, r, r, 0.0)
            for (k in 0..400) names += Clips.list(t, v, 1000, 500, k / 10.0)
        }
        val missing = names.filter { !java.io.File(dir, it).isFile }
        assertTrue("足りない部品: $missing", missing.isEmpty())
    }

    @Test fun everyToneHasEveryVerdict() {
        for (t in Tone.values()) for (verdict in Verdict.values()) {
            assertTrue(Speech.text(t, verdict, 1500, 500, 1.5).isNotBlank())
        }
    }

    @Test fun speechStaysShort() {
        // 短く言い切れる長さ
        for (t in Tone.values()) for (verdict in Verdict.values()) {
            val s = Speech.text(t, verdict, 1850, 1234, 12.5)
            assertTrue("$t/$verdict: $s", s.length <= 32)
        }
    }

    @Test fun sameOfferIsSpokenOnce() {
        val d = SpeechDeduper()
        assertTrue(d.shouldSpeak("a"))
        assertFalse(d.shouldSpeak("a"))
        assertTrue(d.shouldSpeak("b"))
        assertTrue(d.shouldSpeak("a"))
    }
}
