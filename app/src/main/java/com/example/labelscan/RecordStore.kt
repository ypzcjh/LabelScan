package com.example.labelscan

import android.content.Context
import android.content.Intent
import android.net.Uri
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
    private val rows = ArrayList<Row>()

    init { runCatching { load() } }

    private fun load() {
        rows.clear(); if (!csvFile.exists()) return
        csvFile.readLines(Charsets.UTF_8).forEachIndexed { i, line ->
            if (i == 0 && line.trimStart('\uFEFF').startsWith("型号")) return@forEachIndexed
            val v = line.trimStart('\uFEFF').split(",")
            if (v.size >= 2 && v[0].isNotBlank()) rows.add(Row(v[0], v.getOrElse(1) { "" }))
        }
    }

    fun all(): List<Row> = rows.toList()
    fun size(): Int = rows.size

    fun append(row: Row) {
        rows.add(row)
        if (!csvFile.exists()) { csvFile.parentFile?.mkdirs(); csvFile.writeText("\uFEFF型号,产品编号\n", Charsets.UTF_8) }
        csvFile.appendText("${row.model},${row.serial}\n", Charsets.UTF_8)
    }

    fun deleteLast() { if (rows.isEmpty()) return; rows.removeAt(rows.size - 1); rewrite() }
    fun clear() { rows.clear(); rewrite() }

    private fun rewrite() {
        val sb = StringBuilder("\uFEFF型号,产品编号\n"); rows.forEach { sb.append(it.model).append(',').append(it.serial).append('\n') }
        csvFile.parentFile?.mkdirs(); csvFile.writeText(sb.toString(), Charsets.UTF_8)
    }

    fun csvText(): String { val sb = StringBuilder("\uFEFF型号,产品编号\n"); rows.forEach { sb.append(it.model).append(',').append(it.serial).append('\n') }; return sb.toString() }
    fun writeXlsx(target: java.io.OutputStream) { XlsxWriter.write(target, listOf("型号", "产品编号"), rows.map { it.model to it.serial }) }

    fun shareCsvIntent(): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", csvFile)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, "铭牌记录 ${SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
