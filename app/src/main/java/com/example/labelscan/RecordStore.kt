package com.example.labelscan

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordStore(private val ctx: Context) {

    data class Row(val model: String, val serial: String, val time: String = "", val image: String = "")

    private val dir: File = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir
    val csvFile: File = File(dir, "铭牌记录.csv")
    /** 固定导出位置（公共文档目录），每次自动更新 */
    val autoXlsxFile: File by lazy {
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS) ?: dir
        val out = File(base, "LabelScan")
        if (!out.exists()) out.mkdirs()
        File(out, "铭牌记录.xlsx")
    }

    private val rows = ArrayList<Row>()

    init { runCatching { load() } }

    private fun load() {
        rows.clear(); if (!csvFile.exists()) return
        csvFile.readLines(Charsets.UTF_8).forEachIndexed { i, line ->
            if (i == 0 && line.trimStart('\uFEFF').startsWith("型号")) return@forEachIndexed
            val v = line.trimStart('\uFEFF').split(",")
            if (v.size >= 2 && v[0].isNotBlank()) rows.add(Row(v[0], v.getOrElse(1) { "" }, v.getOrElse(2) { "" }, v.getOrElse(3) { "" }))
        }
    }

    fun all(): List<Row> = rows.toList(); fun size(): Int = rows.size

    fun append(row: Row) {
        rows.add(row)
        rewrite()
    }

    /** 删除指定行（用于撤回某一条） */
    fun deleteAt(index: Int) { if (index in rows.indices) { rows.removeAt(index); rewrite() } }

    /** 修改指定行（用于识别后手动编辑） */
    fun setAt(index: Int, row: Row) { if (index in rows.indices) { rows[index] = row; rewrite() } }

    fun deleteLast() { if (rows.isEmpty()) return; rows.removeAt(rows.size - 1); rewrite() }
    fun clear() { rows.clear(); rewrite() }

    private fun rewrite() {
        val sb = StringBuilder("\uFEFF型号,产品编号,时间,来源\n")
        rows.forEach { sb.append(esc(it.model)).append(',').append(esc(it.serial)).append(',').append(esc(it.time)).append(',').append(esc(it.image)).append('\n') }
        csvFile.parentFile?.mkdirs(); csvFile.writeText(sb.toString(), Charsets.UTF_8)
    }

    private fun esc(s: String): String = if (s.contains(',') || s.contains('"') || s.contains('\n')) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun csvText(): String { val sb = StringBuilder("\uFEFF型号,产品编号,时间,来源\n"); rows.forEach { sb.append(it.model).append(',').append(it.serial).append(',').append(it.time).append(',').append(it.image).append('\n') }; return sb.toString() }

    fun writeXlsx(target: java.io.OutputStream) {
        // 4 列：型号、产品编号、时间、来源
        XlsxWriter.write4(target, listOf("型号", "产品编号", "时间", "来源"),
            rows.map { listOf(it.model, it.serial, it.time, it.image) })
    }

    /** 自动保存到公共 Documents/LabelScan/铭牌记录.xlsx，无需用户点导出 */
    fun autoSaveXlsx(): Boolean {
        return try {
            autoXlsxFile.parentFile?.mkdirs()
            autoXlsxFile.outputStream().use { writeXlsx(it) }
            true
        } catch (t: Throwable) { false }
    }

    fun shareCsvIntent(): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", csvFile)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, "铭牌记录 ${SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun shareXlsxIntent(): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", autoXlsxFile)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "铭牌记录 ${SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
