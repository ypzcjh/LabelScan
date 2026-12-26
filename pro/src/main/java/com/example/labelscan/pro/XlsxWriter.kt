package com.example.labelscan.pro

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object XlsxWriter {

    fun write(out: OutputStream, headers: List<String>, rows: List<Pair<String, String>>) {
        write4(out, headers, rows.map { listOf(it.first, it.second) })
    }

    fun write4(out: OutputStream, headers: List<String>, rows: List<List<String>>) {
        ZipOutputStream(BufferedOutputStream(out)).use { z ->
            put(z, "[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            put(z, "_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            put(z, "xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="铭牌记录" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            put(z, "xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            val sb = StringBuilder()
            sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            sb.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            val colWidths = listOf(24, 26, 22, 18)
            sb.append("<cols>")
            colWidths.forEachIndexed { i, w -> sb.append("""<col min="${i + 1}" max="${i + 1}" width="$w" customWidth="1"/>""") }
            sb.append("</cols>")
            sb.append("<sheetData>")
            sb.append("""<row r="1">""")
            headers.forEachIndexed { i, h -> sb.append(cell(colLetter(i) + "1", h)) }
            sb.append("</row>")
            rows.forEachIndexed { ri, cols ->
                val r = ri + 2
                sb.append("""<row r="$r">""")
                cols.forEachIndexed { i, c -> sb.append(cell(colLetter(i) + r.toString(), c)) }
                sb.append("</row>")
            }
            sb.append("</sheetData></worksheet>")
            put(z, "xl/worksheets/sheet1.xml", sb.toString())
        }
    }

    private fun colLetter(i: Int): String = if (i < 26) ('A' + i).toString() else "" + ('A' + i / 26 - 1) + ('A' + i % 26)

    private fun cell(ref: String, value: String): String = "<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${esc(value)}</t></is></c>"
    private fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
    private fun put(z: ZipOutputStream, name: String, content: String) { z.putNextEntry(ZipEntry(name)); z.write(content.toByteArray(Charsets.UTF_8)); z.closeEntry() }
}
