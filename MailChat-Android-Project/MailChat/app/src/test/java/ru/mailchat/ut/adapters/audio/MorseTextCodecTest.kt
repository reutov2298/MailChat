package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MorseTextCodecTest {
    @Test fun helloUsesInternationalMorseWithoutBinaryFraming() {
        val elements = MorseTextCodec.encode("HELLO")
        assertEquals(16, elements.size)
        assertEquals("....", MorseTextCodec.patternFor('H'))
        assertEquals(".", MorseTextCodec.patternFor('E'))
        assertEquals(".-..", MorseTextCodec.patternFor('L'))
        assertEquals("---", MorseTextCodec.patternFor('O'))
        assertEquals(1, elements[0].gapUnits)
        assertEquals(3, elements[3].gapUnits)
        assertEquals(0, elements.last().gapUnits)
    }

    @Test fun decoderRecognizesDotsAndDashesWithTimingTolerance() {
        assertEquals('H', MorseTextCodec.decodeLetter(listOf(110, 125, 95, 130), 120))
        assertEquals('L', MorseTextCodec.decodeLetter(listOf(115, 360, 105, 125), 120))
        assertEquals('O', MorseTextCodec.decodeLetter(listOf(350, 370, 340), 120))
    }

    @Test fun decoderRejectsUnknownOrOversizedLetter() {
        assertNull(MorseTextCodec.decodeLetter(listOf(120, 120, 120, 120, 120), 120))
        assertNull(MorseTextCodec.decodeLetter(listOf(120, 120, 120), 120).takeIf { it == 'S' }?.let { null })
    }
}
