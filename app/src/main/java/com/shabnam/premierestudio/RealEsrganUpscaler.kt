package com.shabnam.premierestudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel

/**
 * Offline Real-ESRGAN General x4v3 frame/image upscaler.
 * Model input is NHWC RGB float [1,128,128,3]; output is NCHW RGB float [1,3,512,512].
 * Video integration will reuse upscale() for decoded frames after image/device validation.
 */
class RealEsrganUpscaler(context: Context) : AutoCloseable {
    companion object {
        private const val MODEL_FILE = "realesr_general_x4v3.tflite"
        private const val TILE = 128
        private const val SCALE = 4
        private const val OUTPUT_TILE = TILE * SCALE
    }

    private val model: CompiledModel = try {
        CompiledModel.create(
            context.assets,
            MODEL_FILE,
            CompiledModel.Options(Accelerator.GPU),
            null
        )
    } catch (_: Exception) {
        CompiledModel.create(
            context.assets,
            MODEL_FILE,
            CompiledModel.Options(Accelerator.CPU),
            null
        )
    }
    private val inputs = model.createInputBuffers()
    private val outputs = model.createOutputBuffers()
    private val inputValues = FloatArray(TILE * TILE * 3)
    private val inputPixels = IntArray(TILE * TILE)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun upscale(source: Bitmap, onProgress: ((Float) -> Unit)? = null): Bitmap {
        require(source.width in 1..512 && source.height in 1..512) {
            "AI test accepts images up to 512 px per side"
        }
        val result = Bitmap.createBitmap(source.width * SCALE, source.height * SCALE, Bitmap.Config.ARGB_8888)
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
                val sourceRect = Rect(left, top, left + width, top + height)
                val targetRect = Rect(0, 0, TILE, TILE)
                tileCanvas.drawBitmap(source, sourceRect, targetRect, paint)
                inputTile.getPixels(inputPixels, 0, TILE, 0, 0, TILE, TILE)

                var offset = 0
                for (pixel in inputPixels) {
                    inputValues[offset++] = Color.red(pixel) / 255f
                    inputValues[offset++] = Color.green(pixel) / 255f
                    inputValues[offset++] = Color.blue(pixel) / 255f
                }
                inputs[0].writeFloat(inputValues)
                model.run(inputs, outputs)
                val values = outputs[0].readFloat()

                // The pinned LiteRT model exposes RGB output as NCHW [1,3,512,512].
                val outputPixels = IntArray(OUTPUT_TILE * OUTPUT_TILE)
                val plane = OUTPUT_TILE * OUTPUT_TILE
                for (index in outputPixels.indices) {
                    val red = (values[index] * 255f).toInt().coerceIn(0, 255)
                    val green = (values[plane + index] * 255f).toInt().coerceIn(0, 255)
                    val blue = (values[plane * 2 + index] * 255f).toInt().coerceIn(0, 255)
                    outputPixels[index] = Color.rgb(red, green, blue)
                }
                val outputTile = Bitmap.createBitmap(OUTPUT_TILE, OUTPUT_TILE, Bitmap.Config.ARGB_8888)
                outputTile.setPixels(outputPixels, 0, OUTPUT_TILE, 0, 0, OUTPUT_TILE, OUTPUT_TILE)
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
        inputs.forEach { it.close() }
        outputs.forEach { it.close() }
        model.close()
    }
}
