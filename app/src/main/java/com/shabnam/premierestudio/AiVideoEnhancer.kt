package com.shabnam.premierestudio

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Frame-by-frame offline AI video enhancement.
 * Frames are reduced to the model's safe input range, upscaled by Real-ESRGAN,
 * then resized to the source video dimensions before H.264 encoding.
 * The original audio stream is copied into the output MP4 without re-encoding.
 */
class AiVideoEnhancer(private val context: Context) {
    fun enhance(
        sourceUri: Uri,
        onProgress: (Float) -> Unit = {}
    ): File {
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var upscaler: RealEsrganUpscaler? = null
        var firstFrame: Bitmap? = null
        var outputFile: File? = null
        try {
            retriever.setDataSource(context, sourceUri)
            extractor.setDataSource(context, sourceUri, null)
            val videoTrack = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("Video track not found")
            val sourceFormat = extractor.getTrackFormat(videoTrack)
            val durationUs = sourceFormat.getLongOrDefault(MediaFormat.KEY_DURATION, 0L)
                .takeIf { it > 0L }
                ?: (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?: error("Video duration unavailable")) * 1000L
            val fps = sourceFormat.getIntegerOrDefault(MediaFormat.KEY_FRAME_RATE, 30).coerceIn(1, 60)
            val frameIntervalUs = 1_000_000L / fps
            val frameCount = max(1L, (durationUs * fps + 999_999L) / 1_000_000L)

            val initialFrame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: error("Could not decode first video frame")
            firstFrame = initialFrame
            val width = initialFrame.width and -2
            val height = initialFrame.height and -2
            require(width >= 2 && height >= 2) { "Unsupported video dimensions" }

            upscaler = RealEsrganUpscaler(context)
            val scaledFirst = prepareAiFrame(initialFrame, width, height, upscaler!!)
            initialFrame.recycle()
            firstFrame = null

            val encoderInfo = findEncoder()
            val colorFormat = encoderInfo.second
            val outputFormat = MediaFormat.createVideoFormat("video/avc", width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, max(2_000_000, width * height * 5))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val activeEncoder = MediaCodec.createByCodecName(encoderInfo.first)
            encoder = activeEncoder
            activeEncoder.configure(outputFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            activeEncoder.start()

            val output = File(context.cacheDir, "shabnam_ai_video_${System.currentTimeMillis()}.mp4")
            outputFile = output
            val activeMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer
            val audioTrack = (0 until extractor.trackCount).firstOrNull {
                it != videoTrack && extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            if (audioTrack != null) extractor.selectTrack(audioTrack)

            val bufferInfo = MediaCodec.BufferInfo()
            var muxerStarted = false
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            var inputEnded = false
            var outputEnded = false
            var frameIndex = 0L

            while (!outputEnded) {
                if (!inputEnded) {
                    val inputIndex = activeEncoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = activeEncoder.getInputBuffer(inputIndex)
                            ?: error("Encoder input buffer unavailable")
                        if (frameIndex >= frameCount) {
                            activeEncoder.queueInputBuffer(
                                inputIndex, 0, 0, frameIndex * frameIntervalUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEnded = true
                        } else {
                            val frame = if (frameIndex == 0L) {
                                scaledFirst
                            } else {
                                retriever.getFrameAtTime(
                                    min(frameIndex * frameIntervalUs, durationUs - 1L),
                                    MediaMetadataRetriever.OPTION_CLOSEST
                                ) ?: error("Could not decode video frame ${frameIndex + 1}")
                            }
                            val aiFrame = if (frameIndex == 0L) frame else prepareAiFrame(frame, width, height, upscaler!!)
                            if (frameIndex != 0L) frame.recycle()
                            val yuv = bitmapToYuv(aiFrame, colorFormat)
                            aiFrame.recycle()
                            inputBuffer.clear()
                            require(yuv.size <= inputBuffer.remaining()) { "Encoder input buffer is too small" }
                            inputBuffer.put(yuv)
                            activeEncoder.queueInputBuffer(
                                inputIndex, 0, yuv.size, frameIndex * frameIntervalUs, 0
                            )
                            frameIndex++
                            onProgress((frameIndex.toFloat() / frameCount.toFloat()).coerceIn(0f, 0.99f))
                        }
                    }
                }

                while (true) {
                    val outputIndex = activeEncoder.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!muxerStarted) { "Encoder output format changed twice" }
                            muxerVideoTrack = activeMuxer.addTrack(activeEncoder.outputFormat)
                            if (audioTrack != null) muxerAudioTrack = activeMuxer.addTrack(extractor.getTrackFormat(audioTrack))
                            activeMuxer.start()
                            muxerStarted = true
                        }
                        outputIndex >= 0 -> {
                            val encoded = activeEncoder.getOutputBuffer(outputIndex)
                                ?: error("Encoder output buffer unavailable")
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0) {
                                check(muxerStarted) { "Muxer has not started" }
                                encoded.position(bufferInfo.offset)
                                encoded.limit(bufferInfo.offset + bufferInfo.size)
                                activeMuxer.writeSampleData(muxerVideoTrack, encoded, bufferInfo)
                            }
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputEnded = true
                            }
                            activeEncoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }
            if (!scaledFirst.isRecycled) scaledFirst.recycle()

            if (audioTrack != null && muxerStarted && muxerAudioTrack >= 0) {
                val audioFormat = extractor.getTrackFormat(audioTrack)
                val maxBuffer = if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(256 * 1024, 8 * 1024 * 1024)
                } else 2 * 1024 * 1024
                val audioBuffer = ByteBuffer.allocateDirect(maxBuffer)
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    audioBuffer.clear()
                    val size = extractor.readSampleData(audioBuffer, 0)
                    if (size < 0 || extractor.sampleTime < 0L || extractor.sampleTime >= durationUs) break
                    audioInfo.set(0, size, extractor.sampleTime, extractor.sampleFlags)
                    audioBuffer.position(0)
                    audioBuffer.limit(size)
                    activeMuxer.writeSampleData(muxerAudioTrack, audioBuffer, audioInfo)
                    if (!extractor.advance()) break
                }
            }
            onProgress(1f)
            return output
        } catch (error: Throwable) {
            outputFile?.delete()
            throw error
        } finally {
            runCatching { firstFrame?.recycle() }
            runCatching { upscaler?.close() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.let { it.stop() } }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            runCatching { retriever.release() }
        }
    }

    private fun prepareAiFrame(frame: Bitmap, outputWidth: Int, outputHeight: Int, engine: RealEsrganUpscaler): Bitmap {
        val scale = min(512f / frame.width, 512f / frame.height).coerceAtMost(1f)
        val inputWidth = (frame.width * scale).toInt().coerceAtLeast(1)
        val inputHeight = (frame.height * scale).toInt().coerceAtLeast(1)
        val input = if (inputWidth == frame.width && inputHeight == frame.height) {
            frame
        } else {
            Bitmap.createScaledBitmap(frame, inputWidth, inputHeight, true)
        }
        val enhanced = engine.upscale(input)
        if (input !== frame) input.recycle()
        val output = Bitmap.createScaledBitmap(enhanced, outputWidth, outputHeight, true)
        if (output !== enhanced) enhanced.recycle()
        return output
    }

    private fun findEncoder(): Pair<String, Int> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        for (info in list.codecInfos.filter { it.isEncoder }) {
            if (!info.supportedTypes.any { it.equals("video/avc", true) }) continue
            val caps = info.getCapabilitiesForType("video/avc")
            val preferred = listOf(
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            ).firstOrNull { wanted -> caps.colorFormats.contains(wanted) }
            if (preferred != null) return info.name to preferred
        }
        error("No compatible H.264 YUV encoder is available on this device")
    }

    private fun bitmapToYuv(bitmap: Bitmap, colorFormat: Int): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val frameSize = width * height
        val chromaSize = frameSize / 4
        val output = ByteArray(frameSize + chromaSize * 2)
        var yIndex = 0
        var uIndex = frameSize
        var vIndex = frameSize + chromaSize
        for (row in 0 until height) {
            for (column in 0 until width) {
                val pixel = pixels[row * width + column]
                val r = (pixel shr 16) and 0xff
                val g = (pixel shr 8) and 0xff
                val b = pixel and 0xff
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                output[yIndex++] = y.coerceIn(0, 255).toByte()
                if (row % 2 == 0 && column % 2 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) {
                        output[uIndex++] = u.coerceIn(0, 255).toByte()
                        output[uIndex++] = v.coerceIn(0, 255).toByte()
                    } else {
                        output[uIndex++] = u.coerceIn(0, 255).toByte()
                        output[vIndex++] = v.coerceIn(0, 255).toByte()
                    }
                }
            }
        }
        return output
    }

    private fun MediaFormat.getLongOrDefault(key: String, fallback: Long): Long =
        if (containsKey(key)) getLong(key) else fallback

    private fun MediaFormat.getIntegerOrDefault(key: String, fallback: Int): Int =
        if (containsKey(key)) getInteger(key) else fallback
}
