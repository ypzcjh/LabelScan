package com.example.labelscan

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import kotlin.math.ceil

/**
 * 字段级文字识别。
 * 主通道：RapidOCR PP-OCRv4 rec ONNX 本地推理
 * 兜底通道：TemplateFontOcr（纯算法字模匹配）
 */
class OcrEngine(private val ctx: Context) {

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var keys: List<String> = emptyList()
    private val fallback = TemplateFontOcr()

    var engineName: String = "未初始化"
        private set

    fun init() {
        try {
            val model = copyAsset("rec.onnx")
            val dict = copyAsset("keys.txt")
            if (model.length() < 1024 || dict.length() < 64) {
                engineName = "字模匹配（assets/ocr 未放模型）"
                return
            }
            keys = dict.readLines()
            val e = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions()
            val s = e.createSession(model.absolutePath, opts)
            opts.close()
            env = e
            session = s
            engineName = "RapidOCR PP-OCR rec · ONNX 本地离线"
        } catch (t: Throwable) {
            session = null; env = null
            engineName = "字模匹配（模型加载失败：${t.javaClass.simpleName}）"
        }
    }

    private fun copyAsset(name: String): File {
        val out = File(ctx.filesDir, "ocr/$name")
        if (!out.exists() || out.length() == 0L) {
            out.parentFile?.mkdirs()
            ctx.assets.open("ocr/$name").use { input ->
                FileOutputStream(out).use { output -> input.copyTo(output) }
            }
        }
        return out
    }

    fun recognize(bmp: Bitmap, kind: FieldKind): String {
        val s = session
        val raw = if (s != null) {
            try { onnx(bmp, s) } catch (t: Throwable) { fallback.recognize(bmp, kind) }
        } else { fallback.recognize(bmp, kind) }
        val cleaned = RoiTemplate.sanitize(raw, kind)
        return if (cleaned.length < 3) {
            RoiTemplate.sanitize(fallback.recognize(bmp, kind), kind)
        } else cleaned
    }

    private fun onnx(bmp: Bitmap, s: OrtSession): String {
        val imgC = 3; val imgH = 48; val imgW = 320
        val ratio = bmp.width.toFloat() / bmp.height.toFloat()
        val resizedW = ceil(imgH * ratio).toInt().coerceIn(1, imgW)
        val scaled = Bitmap.createScaledBitmap(bmp, resizedW, imgH, true)
        val px = IntArray(resizedW * imgH)
        scaled.getPixels(px, 0, resizedW, 0, 0, resizedW, imgH)
        val data = FloatArray(imgC * imgH * imgW)
        val plane = imgH * imgW
        for (y in 0 until imgH) {
            for (x in 0 until resizedW) {
                val c = px[y * resizedW + x]
                val i = y * imgW + x
                data[i] = (((c ushr 16) and 0xff) / 255f - 0.5f) / 0.5f
                data[plane + i] = (((c ushr 8) and 0xff) / 255f - 0.5f) / 0.5f
                data[2 * plane + i] = ((c and 0xff) / 255f - 0.5f) / 0.5f
            }
        }
        val e = env ?: return ""
        val tensor = OnnxTensor.createTensor(e, FloatBuffer.wrap(data), longArrayOf(1, imgC.toLong(), imgH.toLong(), imgW.toLong()))
        val result = s.run(mapOf(s.inputNames.first() to tensor))
        try {
            @Suppress("UNCHECKED_CAST")
            val frames = (result.get(0).value as Array<Array<FloatArray>>)[0]
            val sb = StringBuilder(); var prev = -1
            for (f in frames) {
                var best = 0; var bestVal = f[0]
                for (i in 1 until f.size) { if (f[i] > bestVal) { bestVal = f[i]; best = i } }
                if (best != 0 && best != prev) {
                    val ch = keys.getOrNull(best - 1)
                    if (!ch.isNullOrEmpty()) sb.append(ch[0])
                }
                prev = best
            }
            return sb.toString()
        } finally { result.close(); tensor.close() }
    }

    fun close() {
        try { session?.close() } catch (_: Throwable) { }
        try { env?.close() } catch (_: Throwable) { }
        session = null; env = null
    }
}
