package com.shabnam.premierestudio

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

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


class TimelineVideoClipTest {
    private val source = mock(android.net.Uri::class.java)
    private val clip = TimelineVideoClip(id = "original", uri = source, startMs = 1_000L, endMs = 9_000L)

    @Test
    fun splitCreatesTwoAdjacentRangesWithIndependentIds() {
        val (left, right) = splitTimelineVideoClip(clip, 4_250L)!!
        assertEquals(1_000L, left.startMs)
        assertEquals(4_250L, left.endMs)
        assertEquals(4_250L, right.startMs)
        assertEquals(9_000L, right.endMs)
        assertEquals(source, left.uri)
        assertEquals(source, right.uri)
        assertEquals("original", left.id)
        org.junit.Assert.assertNotEquals(left.id, right.id)
    }

    @Test
    fun rejectsCutsAtOrOutsideClipBoundaries() {
        org.junit.Assert.assertNull(splitTimelineVideoClip(clip, 1_000L))
        org.junit.Assert.assertNull(splitTimelineVideoClip(clip, 9_000L))
        org.junit.Assert.assertNull(splitTimelineVideoClip(clip, 0L))
        org.junit.Assert.assertNull(splitTimelineVideoClip(clip, 10_000L))
    }

    @Test
    fun rejectsInvalidClipRanges() {
        org.junit.Assert.assertNull(splitTimelineVideoClip(clip.copy(endMs = clip.startMs), 2_000L))
        org.junit.Assert.assertNull(splitTimelineVideoClip(clip.copy(startMs = -1L), 2_000L))
    }

    @Test
    fun findsNextClipInTimelineOrder() {
        val second = clip.copy(id = "second", startMs = 9_000L, endMs = 12_000L)
        val third = clip.copy(id = "third", startMs = 0L, endMs = 3_000L)
        assertEquals(second, nextTimelineVideoClip(listOf(clip, second, third), "original"))
        assertEquals(third, nextTimelineVideoClip(listOf(clip, second, third), "second"))
    }

    @Test
    fun returnsNoNextClipAtEndOrForUnknownId() {
        assertEquals(null, nextTimelineVideoClip(listOf(clip), "original"))
        assertEquals(null, nextTimelineVideoClip(listOf(clip), "missing"))
    }
}
