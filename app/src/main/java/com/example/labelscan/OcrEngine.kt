package com.example.labelscan

import android.content.res.AssetManager
import android.graphics.Bitmat
import java.nio.FloatBuffer
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 离线 ONNX OCR 引擎 - 使用 PP-OCRv4 rec 小模型进行纯本地推理。
 * 无需联网、无需 API Key。
 *
 * 前处理对齐 RapidOCR TextRecognizer.resize_norm_img：
 * - 缩放至高 48，宽 = ceil(48 * ratio)，≤ 320
 * - CHW layout，(x/255 - 0.5) / 0.5 归一化
 * - 右补零到 320
 * - CTC greedy 解码
 */
class OcrEngine(private val assets: AssetManager? = null) {
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var keys: List<String> = emptyList()
    private var loaded = false
    private val fallback = TemplateFontOcr()

    /** 初始化加载模型与字典。在首次 recognize 前调用，或自动延迟加载。 */
    fun load(): Boolean {
        if (loaded) return true
        try {
            env = OrtEnvironment.getEnvironment()
            val modelStream = (assets ?: return false).open("ocr/rec.onnx")
            session = env!!.createSession(modelStream.readBytes())
            modelStream.close()

            val reader = BufferedReader(InputStreamReader((assets ?: return false).open("ocr/keys.txt"), "utf-8"))
            keys = reader.readLines()
            reader.close()

            loaded = true
            return true
        } catch (e: Exception) {
            android.util.Log.w("OcrEngine", "Model load failed, will use fallback: ${e.message}")
            return false
        }
    }

    /**
     * 识别单张位图，返回识别文本。
     */
    fun recognize(bmp: Bitmap): String {
        // 尝试加载模型（首次调用自动加载）
        if (!loaded) load()

        // 有模型则 ONNX 推理
        if (loaded && session != null && env != null) {
            try {
                return onnxRecognize(bmp)
            } catch (e: Exception) {
                android.util.Log.w("OcrEngine", "ONNX inference failed: ${e.message}")
            }
        }

        // 回退到字模匹配
        return try {
            fallback.match(bmp)
        } catch (e: Exception) {
            android.util.Log.e("OcrEngine", "Fallback also failed: ${e.message}")
            ""
        }
    }

    private fun onnxRecognize(bmp: Bitmap): String {
        val h = 48
        val ratio = bmp.width.toFloat() / bmp.height.toFloat()
        var w = kotlin.math.ceil(h.toFloat() * ratio).toInt()
        w = w.coerceIn(32, 320)

        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

        // CHW, [1,3,48,320], 右补零
        val data = FloatArray(3 * h * 320)
        val plane = h * 320
        for (i in 0 until h * w) {
            val c = pixels[i]
            val r = ((c ushr 16) and 0xff) / 255f
            val g = ((c ushr 8) and 0xff) / 255f
            val b = (c and 0xff) / 255f
            val row = i / w
            val col = i % w
            val idx = row * 320 + col
            data[idx] = (r - 0.5f) / 0.5f
            data[plane + idx] = (g - 0.5f) / 0.5f
            data[2 * plane + idx] = (b - 0.5f) / 0.5f
        }

        val tensor = OnnxTensor.createTensor(
            env!!,
            FloatBuffer.wrap(data),
            longArrayOf(1, 3, h.toLong(), 320L)
        )

        val output = session!!.run(mapOf("x" to tensor))
        val result = output[0] as OnnxTensor
        val buffer = result.floatBuffer

        // CTC greedy 解码：argmax → 去重 → 跳过 blank (0)
        val totalSteps = buffer.capacity() / keys.size
        val sb = StringBuilder()
        var prevId = -1
        for (step in 0 until totalSteps) {
            var bestId = 0
            var bestScore = buffer.get(step * keys.size)
            for (k in 1 until keys.size) {
                val score = buffer.get(step * keys.size + k)
                if (score > bestScore) {
                    bestScore = score
                    bestId = k
                }
            }
            if (bestId != 0 && bestId != prevId && bestId - 1 < keys.size) {
                sb.append(keys[bestId - 1])
            }
            prevId = bestId
        }

        tensor.close()
        return sb.toString()
    }
}
