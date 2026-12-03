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
        assertEquals("受けろ。時給1800円、4キロ。", Speech.text(Tone.PARTNER, Verdict.GOOD, 1800, 801, 4.0))
        assertEquals("まあまあ。時給1200円、2.6キロ。", Speech.text(Tone.PARTNER, Verdict.OK, 1200, 663, 2.6))
        assertEquals("見送りだ。時給900円、3.4キロ。", Speech.text(Tone.PARTNER, Verdict.SKIP, 900, 580, 3.4))
        assertEquals("時間不明。663円、2.6キロ。", Speech.text(Tone.PARTNER, Verdict.UNKNOWN, null, 663, 2.6))
        assertEquals("受けなさいよね。時給1800円、4キロ。", Speech.text(Tone.TSUNDERE, Verdict.GOOD, 1800, 801, 4.0))
    }

    @Test fun everyToneHasEveryVerdict() {
        for (t in Tone.values()) for (verdict in Verdict.values()) {
            assertTrue(Speech.text(t, verdict, 1500, 500, 1.5).isNotBlank())
        }
    }

    @Test fun speechStaysShort() {
        // 3秒以内に言い切れる長さ（だいたい25文字以内）
        for (t in Tone.values()) for (verdict in Verdict.values()) {
            val s = Speech.text(t, verdict, 1850, 1234, 12.5)
            assertTrue("$t/$verdict: $s", s.length <= 28)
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
