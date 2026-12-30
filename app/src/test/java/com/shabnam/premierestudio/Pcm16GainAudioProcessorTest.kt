package com.shabnam.premierestudio

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(UnstableApi::class)
class Pcm16GainAudioProcessorTest {
    private fun process(gain: Float, vararg samples: Short): List<Short> {
        val processor = Pcm16GainAudioProcessor(gain)
        processor.configure(AudioProcessor.AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { input.putShort(it) }
        input.flip()
        processor.queueInput(input)

        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        val result = mutableListOf<Short>()
        while (output.remaining() >= 2) result.add(output.short)
        processor.reset()
        return result
    }

    @Test
    fun appliesHalfGainToPositiveAndNegativeSamples() {
        assertEquals(listOf(5_000.toShort(), (-5_000).toShort()), process(0.5f, 10_000, -10_000))
    }

    @Test
    fun zeroGainSilencesSamples() {
        assertEquals(listOf(0.toShort(), 0.toShort()), process(0f, 12_000, -12_000))
    }

    @Test
    fun gainAboveOneIsClampedToUnity() {
        assertEquals(listOf(30_000.toShort(), (-30_000).toShort()), process(2f, 30_000, -30_000))
    }
}
