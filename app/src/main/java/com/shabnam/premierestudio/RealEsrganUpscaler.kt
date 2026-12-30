package com.shabnam.premierestudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Offline Real-ESRGAN General x4v3 image upscaler.
 * Input tensor: NHWC float [1,128,128,3].
 * Output tensor: NCHW float [1,3,512,512].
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
    private val interpreter = Interpreter(
        modelBuffer,
        Interpreter.Options().setNumThreads(4)
    )
    private val input = Array(1) { Array(TILE) { Array(TILE) { FloatArray(3) } } }
    private val output = Array(1) {
        Array(3) { Array(OUTPUT_TILE) { FloatArray(OUTPUT_TILE) } }
    }
    private val inputPixels = IntArray(TILE * TILE)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun upscale(source: Bitmap, onProgress: ((Float) -> Unit)? = null): Bitmap {
        require(source.width in 1..512 && source.height in 1..512) {
            "AI test accepts images up to 512 px per side"
        }
        val result = Bitmap.createBitmap(
            source.width * SCALE,
            source.height * SCALE,
            Bitmap.Config.ARGB_8888
        )
        val resultCanvas = Canvas(result)
        val columns = (source.width + TILE - 1) / TILE
        val rows = (source.height + TILE - 1) / TILE
        val total = columns * rows
        var done = 0

        for (row in 0 until rows) {
            for (column in 0 until columns) {
                val left = column * TILE
                val top = row * TILE
                val width = minOf(TILE, source.width - left)
                val height = minOf(TILE, source.height - top)

                val inputTile = Bitmap.createBitmap(TILE, TILE, Bitmap.Config.ARGB_8888)
                val tileCanvas = Canvas(inputTile)
                tileCanvas.drawBitmap(
                    source,
                    Rect(left, top, left + width, top + height),
                    Rect(0, 0, TILE, TILE),
                    paint
                )
                inputTile.getPixels(inputPixels, 0, TILE, 0, 0, TILE, TILE)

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

                val outputPixels = IntArray(OUTPUT_TILE * OUTPUT_TILE)
                var index = 0
                for (y in 0 until OUTPUT_TILE) {
                    for (x in 0 until OUTPUT_TILE) {
                        val red = (output[0][0][y][x] * 255f).toInt().coerceIn(0, 255)
                        val green = (output[0][1][y][x] * 255f).toInt().coerceIn(0, 255)
                        val blue = (output[0][2][y][x] * 255f).toInt().coerceIn(0, 255)
                        outputPixels[index++] = Color.rgb(red, green, blue)
                    }
                }

                val outputTile = Bitmap.createBitmap(
                    OUTPUT_TILE,
                    OUTPUT_TILE,
                    Bitmap.Config.ARGB_8888
                )
                outputTile.setPixels(
                    outputPixels,
                    0,
                    OUTPUT_TILE,
                    0,
                    0,
                    OUTPUT_TILE,
                    OUTPUT_TILE
                )
                val destination = Rect(
                    left * SCALE,
                    top * SCALE,
                    (left + width) * SCALE,
                    (top + height) * SCALE
                )
                resultCanvas.drawBitmap(outputTile, null, destination, paint)
                inputTile.recycle()
                outputTile.recycle()

                done++
                onProgress?.invoke(done.toFloat() / total)
            }
        }
        return result
    }

    override fun close() {
        interpreter.close()
    }
}
