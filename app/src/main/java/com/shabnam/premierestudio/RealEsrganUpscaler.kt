package com.shabnam.premierestudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Offline Real-ESRGAN General x4v3 upscaler.
 * Reads the model's output tensor shape so either NHWC or NCHW exports are handled safely.
 */
class RealEsrganUpscaler(context: Context) : AutoCloseable {
    companion object {
        private const val MODEL_FILE = "realesr_general_x4v3.tflite"
        private const val TILE = 128
        private const val SCALE = 4
        private const val OUTPUT_TILE = TILE * SCALE
    }

    private val modelBuffer = context.assets.openFd(MODEL_FILE).use { asset ->
        FileInputStream(asset.fileDescriptor).channel.map(
            FileChannel.MapMode.READ_ONLY,
            asset.startOffset,
            asset.declaredLength
        ).order(ByteOrder.nativeOrder())
    }
    private val interpreter = Interpreter(modelBuffer, Interpreter.Options().setNumThreads(4))
    private val inputShape = interpreter.getInputTensor(0).shape()
    private val outputTensor = interpreter.getOutputTensor(0)
    private val outputShape = outputTensor.shape()
    private val outputIsNchw: Boolean
    private val input = Array(1) { Array(TILE) { Array(TILE) { FloatArray(3) } } }
    private val output: Any
    private val inputPixels = IntArray(TILE * TILE)
    private val outputPixels = IntArray(OUTPUT_TILE * OUTPUT_TILE)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        require(inputShape.contentEquals(intArrayOf(1, TILE, TILE, 3))) {
            "Unsupported AI model input shape: ${inputShape.contentToString()}"
        }
        require(outputTensor.dataType() == DataType.FLOAT32) {
            "Unsupported AI model output type: ${outputTensor.dataType()}"
        }
        outputIsNchw = when {
            outputShape.contentEquals(intArrayOf(1, 3, OUTPUT_TILE, OUTPUT_TILE)) -> true
            outputShape.contentEquals(intArrayOf(1, OUTPUT_TILE, OUTPUT_TILE, 3)) -> false
            else -> error("Unsupported AI model output shape: ${outputShape.contentToString()}")
        }
        output = if (outputIsNchw) {
            Array(1) { Array(3) { Array(OUTPUT_TILE) { FloatArray(OUTPUT_TILE) } } }
        } else {
            Array(1) { Array(OUTPUT_TILE) { Array(OUTPUT_TILE) { FloatArray(3) } } }
        }
    }

    fun upscale(source: Bitmap, onProgress: ((Float) -> Unit)? = null): Bitmap {
        require(!source.isRecycled) { "Source image is unavailable" }
        require(source.width in 1..2048 && source.height in 1..2048) {
            "AI image input must be no larger than 2048 px per side"
        }
        val result = Bitmap.createBitmap(
            source.width * SCALE, source.height * SCALE, Bitmap.Config.ARGB_8888
        )
        val resultCanvas = Canvas(result)
        val columns = (source.width + TILE - 1) / TILE
        val rows = (source.height + TILE - 1) / TILE
        val total = columns * rows
        var done = 0

        try {
            for (row in 0 until rows) {
                for (column in 0 until columns) {
                    val left = column * TILE
                    val top = row * TILE
                    val width = minOf(TILE, source.width - left)
                    val height = minOf(TILE, source.height - top)

                    java.util.Arrays.fill(inputPixels, 0)
                    source.getPixels(inputPixels, 0, TILE, left, top, width, height)
                    // Extend edge pixels instead of stretching partial tiles.
                    for (y in 0 until height) {
                        val edge = inputPixels[y * TILE + width - 1]
                        for (x in width until TILE) inputPixels[y * TILE + x] = edge
                    }
                    for (y in height until TILE) {
                        System.arraycopy(inputPixels, (height - 1) * TILE, inputPixels, y * TILE, TILE)
                    }

                    var pixelIndex = 0
                    for (y in 0 until TILE) {
                        for (x in 0 until TILE) {
                            val pixel = inputPixels[pixelIndex++]
                            input[0][y][x][0] = Color.red(pixel) / 255f
                            input[0][y][x][1] = Color.green(pixel) / 255f
                            input[0][y][x][2] = Color.blue(pixel) / 255f
                        }
                    }

                    interpreter.run(input, output)
                    for (y in 0 until OUTPUT_TILE) {
                        for (x in 0 until OUTPUT_TILE) {
                            val red: Float
                            val green: Float
                            val blue: Float
                            if (outputIsNchw) {
                                @Suppress("UNCHECKED_CAST")
                                val tensor = output as Array<Array<Array<FloatArray>>>
                                red = tensor[0][0][y][x]
                                green = tensor[0][1][y][x]
                                blue = tensor[0][2][y][x]
                            } else {
                                @Suppress("UNCHECKED_CAST")
                                val tensor = output as Array<Array<Array<FloatArray>>>
                                red = tensor[0][y][x][0]
                                green = tensor[0][y][x][1]
                                blue = tensor[0][y][x][2]
                            }
                            outputPixels[y * OUTPUT_TILE + x] = Color.rgb(
                                (red * 255f).toInt().coerceIn(0, 255),
                                (green * 255f).toInt().coerceIn(0, 255),
                                (blue * 255f).toInt().coerceIn(0, 255)
                            )
                        }
                    }

                    val outputTile = Bitmap.createBitmap(
                        OUTPUT_TILE, OUTPUT_TILE, Bitmap.Config.ARGB_8888
                    )
                    outputTile.setPixels(outputPixels, 0, OUTPUT_TILE, 0, 0, OUTPUT_TILE, OUTPUT_TILE)
                    val destination = Rect(
                        left * SCALE, top * SCALE,
                        (left + width) * SCALE, (top + height) * SCALE
                    )
                    resultCanvas.drawBitmap(
                        outputTile,
                        Rect(0, 0, width * SCALE, height * SCALE),
                        destination,
                        paint
                    )
                    outputTile.recycle()
                    done++
                    onProgress?.invoke(done.toFloat() / total)
                }
            }
            return result
        } catch (error: Throwable) {
            result.recycle()
            throw error
        }
    }

    override fun close() {
        interpreter.close()
    }
}
