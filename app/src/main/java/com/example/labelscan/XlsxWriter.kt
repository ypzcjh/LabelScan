package com.example.labelscan

import java.io.FileOutputStream

/**
 * 手动生成标准 .xlsx（OOXML），不依赖 Apache POI。
 * 只写入基础格式：Sheet1、第一行表头、之后每行一条记录。
 */
object XlsxWriter {
    fun write(path: String, records: List<Pair<String, String>>) {
        FileOutputStream(path).use { fos ->
            fos.write(buildPackage(records))
        }
    }

    private fun buildPackage(records: List<Pair<String, String>>): ByteArray {
        val sheetXml = buildSheetXml(records)
        val sharedStrings = buildSharedStrings(records)
        val contentTypes = buildContentTypes()
        val rels = buildRels()
        val workbook = buildWorkbook()
        val app = buildApp()

        // 用 ZipOutputStream 打包
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("[Content_Types].xml"))
            zos.write(contentTypes.toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("_rels/.rels"))
            zos.write(rels.toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("xl/workbook.xml"))
            zos.write(workbook.toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("xl/_rels/workbook.xml.rels"))
            zos.write(buildWorkbookRels().toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("xl/sharedStrings.xml"))
            zos.write(sharedStrings.toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("xl/worksheets/sheet1.xml"))
            zos.write(sheetXml.toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("docProps/app.xml"))
            zos.write(app.toByteArray())
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun buildSheetXml(records: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<sheetData>""")
        // 表头
        sb.append("""<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>""")
        var rowIdx = 2
        for ((model, serial) in records) {
            sb.append("""<row r="$rowIdx"><c r="A$rowIdx" t="s"><v>$stringIdx</v></c><c r="B$rowIdx" t="s"><v>$((rowIdx - 1) * 2 + 1)</v></c></row>""".trimIndent()
                .replace("$rowIdx", rowIdx.toString())
                .replace("$stringIdx", ((rowIdx - 2) * 2 + 2).toString())
                .replace("$((rowIdx - 1) * 2 + 1)", ((rowIdx - 2) * 2 + 3).toString()))
            rowIdx++
        }
        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }

    private fun buildSharedStrings(records: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${records.size * 2 + 2}" uniqueCount="${records.size * 2 + 2}">
<si><t>模型型号</t></si>
<si><t>产品编号</t></si>""")
        for ((model, serial) in records) {
            sb.append("<si><t>${xmlEscape(model)}</t></si>")
            sb.append("<si><t>${xmlEscape(serial)}</t></si>")
        }
        sb.append("</sst>")
        return sb.toString()
    }

    private fun xmlEscape(s: String): String {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }

    private fun buildContentTypes(): String {
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>"""
    }

    private fun buildRels(): String {
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""
    }

    private fun buildWorkbook(): String {
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets>
</workbook>"""
    }

    private fun buildWorkbookRels(): String {
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
</Relationships>"""
    }

    private fun buildApp(): String {
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
<Application>LabelScan</Application>
</Properties>"""
    }
}
