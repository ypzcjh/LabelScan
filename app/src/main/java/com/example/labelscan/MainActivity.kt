package com.example.labelscan

import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

/**
 * 主活动：拍照/相册 → 自动定位铭牌绿框 → 裁两个红框字段 → 离线 ONNX OCR → 一行两列追加输出。
 */
class MainActivity : AppCompatActivity(), CoroutineScope by MainScope() {
    companion object {
        private const val TAG = "LabelScan"
        private const val PREFS_NAME = "label_scan_prefs"
        private const val KEY_ROI_MODEL_UL = "roi_model_u0v0"
        private const val KEY_ROI_MODEL_BR = "roi_model_u1v1"
        private const val KEY_ROI_SN_UL = "roi_sn_u0v0"
        private const val KEY_ROI_SN_BR = "roi_sn_u1v1"
    }

    private lateinit var previewView: PreviewView
    private lateinit var tvModel: TextView
    private lateinit var tvSerial: TextView
    private lateinit var btnScan: Button
    private lateinit var btnCalibrate: Button
    private lateinit var btnExport: Button
    private lateinit var btnShare: Button
    private lateinit var btnClear: Button
    private lateinit var btnUndo: Button
    private lateinit var recyclerView: RecyclerView

    private var imageCapture: ImageCapture? = null
    private val recordStore = RecordStore()
    private lateinit var recordAdapter: RecordAdapter

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) processUri(photoUri)
    }

    private val pickFromGallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) processUri(uri)
    }

    private var photoUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.preview_view)
        tvModel = findViewById(R.id.tv_model)
        tvSerial = findViewById(R.id.tv_serial)
        btnScan = findViewById(R.id.btn_scan)
        btnCalibrate = findViewById(R.id.btn_calibrate)
        btnExport = findViewById(R.id.btn_export)
        btnShare = findViewById(R.id.btn_share)
        btnClear = findViewById(R.id.btn_clear)
        btnUndo = findViewById(R.id.btn_undo)
        recyclerView = findViewById(R.id.recycler_records)

        recordAdapter = RecordAdapter(recordStore.records)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = recordAdapter

        startCamera()

        btnScan.setOnClickListener {
            val options = arrayOf(getString(R.string.btn_scan), getString(R.string.btn_calibrate))
            AlertDialog.Builder(this)
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> takePhoto()
                        1 -> pickFromGallery.launch("image/*")
                    }
                }
                .show()
        }

        btnCalibrate.setOnClickListener {
            startActivity(Intent(this, CalibrationActivity::class.java))
        }

        btnExport.setOnClickListener { exportXlsx() }
        btnShare.setOnClickListener { shareCsv() }
        btnClear.setOnClickListener { clearRecords() }
        btnUndo.setOnClickListener { undoLast() }
    }

    private fun startCamera() {
        val provider = ProcessCameraProvider.getInstance(this)
        provider.addListener({
            val cameraProvider = provider.get()
            val preview = androidx.camera.core.Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            } catch (e: Exception) {
                Toast.makeText(this, "Camera error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val file = File(externalMediaDirs.firstOrNull(), "LabelScan_${System.currentTimeMillis()}.jpg")
        file.parentFile?.mkdirs()
        val outputOptions = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(outputOptions, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                processUri(Uri.fromFile(file))
            }
            override fun onError(e: ImageCaptureException) {
                Toast.makeText(this@MainActivity, "Capture failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun processUri(uri: Uri?) {
        if (uri == null) return
        launch {
            tvModel.text = "..."
            tvSerial.text = "..."
            try {
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (bmp == null) {
                    Toast.makeText(this@MainActivity, R.string.msg_model_not_found, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                recognize(bmp)
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun recognize(bmp: Bitmap) {
        withContext(Dispatchers.Default) {
            val plate = PlateLocator.locate(bmp)
            if (plate == null) return@withContext
            val roi = RoiTemplate()
            val fModel = roi.cropField(plate, RoiTemplate.Field.MODEL)
            val fSerial = roi.cropField(plate, RoiTemplate.Field.SERIAL)
            val engine = OcrEngine()
            val modelText = engine.recognize(fModel)
            val serialText = engine.recognize(fSerial)
            withContext(Dispatchers.Main) {
                tvModel.text = modelText
                tvSerial.text = serialText
                if (modelText.isNotEmpty() || serialText.isNotEmpty()) {
                    recordStore.add(modelText, serialText)
                    recordAdapter.notifyItemInserted(recordStore.records.size - 1)
                }
            }
        }
    }

    private fun exportXlsx() {
        if (recordStore.records.isEmpty()) {
            Toast.makeText(this, R.string.msg_no_records, Toast.LENGTH_SHORT).show(); return
        }
        val file = File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "LabelScan_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.xlsx")
        file.parentFile?.mkdirs()
        try {
            XlsxWriter.write(file.absolutePath, recordStore.records)
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            Toast.makeText(this, "${getString(R.string.msg_exported)}: ${file.name}", Toast.LENGTH_LONG).show()
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareCsv() {
        if (recordStore.records.isEmpty()) {
            Toast.makeText(this, R.string.msg_no_records, Toast.LENGTH_SHORT).show(); return
        }
        val csv = buildString {
            append("模型型号,产品编号\n")
            recordStore.records.forEach { append("${it.first},${it.second}\n") }
        }
        val file = File(cacheDir, "LabelScan_${System.currentTimeMillis()}.csv")
        file.writeText(csv)
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        startActivity(Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    private fun clearRecords() {
        if (recordStore.records.isEmpty()) return
        AlertDialog.Builder(this)
            .setMessage("确定清空所有 ${recordStore.records.size} 条记录？")
            .setPositiveButton("确定") { _, _ ->
                recordStore.clear()
                recordAdapter.notifyDataSetChanged()
                tvModel.text = ""
                tvSerial.text = ""
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun undoLast() {
        if (recordStore.records.isEmpty()) return
        recordStore.removeLast()
        recordAdapter.notifyDataSetChanged()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancel()
    }
}
