package com.example.qqaihelper.agent

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object DeflatedDocxFixture {
    val png = Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a3XcAAAAASUVORK5CYII=",
        Base64.DEFAULT
    )

    fun bytes(): ByteArray {
        val relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val parts = mapOf(
                "[Content_Types].xml" to """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="png" ContentType="image/png"/>
                    <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>""",
                "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="main" Type="$relationships/officeDocument" Target="word/document.xml"/>
                    </Relationships>""",
                "word/document.xml" to """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                    <w:body><w:p><w:r><w:t>${"\u65e5\u7a0b"}</w:t></w:r></w:p>
                    <w:p><w:r><w:drawing><wp:inline xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">
                    <wp:docPr id="1" name="Fixture" descr="Fixture"/>
                    <a:blip xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                        xmlns:r="$relationships" r:embed="image"/>
                    </wp:inline></w:drawing></w:r></w:p></w:body></w:document>""",
                "word/_rels/document.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="image" Type="$relationships/image" Target="media/fixture.png"/>
                    </Relationships>"""
            )
            for ((name, xml) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("word/media/fixture.png"))
            zip.write(png)
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }
}
