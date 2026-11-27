package io.legado.app.help.storage

import android.util.Xml
import io.legado.app.constant.AppLog
import org.xmlpull.v1.XmlPullParser
import java.io.File

/** Read and write the existing SharedPreferences XML backup format. */
internal object BackupPreferences {
    fun write(file: File, values: Map<String, *>) {
        file.outputStream().buffered().use { output ->
            val xml = Xml.newSerializer()
            xml.setOutput(output, "UTF-8")
            xml.startDocument("UTF-8", true)
            xml.startTag(null, "map")
            values.forEach { (name, value) ->
                val tag = when (value) {
                    is String -> "string"
                    is Boolean -> "boolean"
                    is Int -> "int"
                    is Long -> "long"
                    is Float -> "float"
                    else -> return@forEach
                }
                xml.startTag(null, tag)
                xml.attribute(null, "name", name)
                if (value is String) xml.text(value) else xml.attribute(null, "value", value.toString())
                xml.endTag(null, tag)
            }
            xml.endTag(null, "map")
            xml.endDocument()
        }
    }

    fun read(file: File): Map<String, Any> = runCatching {
        readXml(file)
    }.getOrElse {
        AppLog.put("读取备份设置失败：${file.name}", it)
        emptyMap()
    }

    private fun readXml(file: File): Map<String, Any> {
        if (!file.isFile) return emptyMap()
        return file.inputStream().buffered().use { input ->
            val xml = Xml.newPullParser()
            xml.setInput(input, null)
            xml.nextTag()
            xml.require(XmlPullParser.START_TAG, null, "map")
            buildMap {
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType != XmlPullParser.START_TAG || xml.depth != 2) continue
                    val name = xml.getAttributeValue(null, "name") ?: continue
                    val value = xml.getAttributeValue(null, "value")
                    val decoded = when (xml.name) {
                        "string" -> xml.nextText()
                        "boolean" -> value?.toBooleanStrictOrNull()
                        "int" -> value?.toIntOrNull()
                        "long" -> value?.toLongOrNull()
                        "float" -> value?.toFloatOrNull()
                        else -> null
                    }
                    if (decoded != null) put(name, decoded)
                }
            }
        }
    }
}
