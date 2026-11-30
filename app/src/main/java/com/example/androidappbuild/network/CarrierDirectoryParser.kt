package com.example.androidappbuild.network

import java.io.ByteArrayOutputStream
import java.io.Reader

private val virtualOperatorLabel = Regex("""\b(?:MVNO|MVNE)\b""", RegexOption.IGNORE_CASE)

/** Extracts the unconditional network entries from Gitiles' AOSP carrier list textproto. */
internal fun parseCarrierDirectory(reader: Reader): Map<String, String> {
    val names = mutableMapOf<String, String>()
    val ambiguous = mutableSetOf<String>()
    var record: CarrierRecord? = null
    var attributes: CarrierAttributes? = null
    var version: Int? = null

    reader.forEachLine { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith('#')) return@forEachLine

        val currentRecord = record
        val currentAttributes = attributes
        if (currentAttributes != null) {
            when {
                line == "}" -> {
                    if (!currentAttributes.hasSelector) {
                        checkNotNull(currentRecord).codes.addAll(currentAttributes.codes)
                    }
                    attributes = null
                }
                line.startsWith("mccmnc_tuple:") -> {
                    val code = decodeProtoString(line.substringAfter(':').trim())
                    if (code.length in 5..6 && code.all { it in '0'..'9' }) {
                        currentAttributes.codes += code
                    }
                }
                else -> currentAttributes.hasSelector = true
            }
        } else if (currentRecord != null) {
            when {
                line == "carrier_attribute {" -> attributes = CarrierAttributes()
                line.startsWith("canonical_id:") -> Unit
                line.startsWith("carrier_name:") -> {
                    currentRecord.name = decodeProtoString(line.substringAfter(':').trim()).trim()
                }
                line == "}" -> {
                    val name = currentRecord.name
                    if (currentRecord.isBase && isPhysicalNetworkName(name)) {
                        for (code in currentRecord.codes) {
                            val previous = names.putIfAbsent(code, name)
                            if (previous != null && previous != name) ambiguous += code
                        }
                    }
                    record = null
                }
                // This includes parent_canonical_id and any future record-level criteria.
                else -> currentRecord.isBase = false
            }
        } else {
            when {
                line == "carrier_id {" -> record = CarrierRecord()
                line.startsWith("version:") -> version = line.substringAfter(':').trim().toIntOrNull()
                else -> throw IllegalArgumentException("Unexpected carrier directory field")
            }
        }
    }

    require(record == null && attributes == null && version != null) { "Incomplete carrier directory" }
    names.keys.removeAll(ambiguous)
    return names
}

private fun isPhysicalNetworkName(name: String): Boolean =
    name.isNotEmpty() && name.none { it.isISOControl() } &&
        !name.equals("Unknown", ignoreCase = true) && !virtualOperatorLabel.containsMatchIn(name)

private class CarrierRecord {
    var name = ""
    var isBase = true
    val codes = mutableListOf<String>()
}

private class CarrierAttributes {
    var hasSelector = false
    val codes = mutableListOf<String>()
}

// Protobuf TextFormat escapes non-ASCII bytes in quoted strings using octal notation.
private fun decodeProtoString(literal: String): String {
    require(literal.length >= 2 && literal.first() == '"' && literal.last() == '"') {
        "Expected a quoted carrier directory field"
    }
    val text = literal.substring(1, literal.length - 1)
    if ('\\' !in text) return text

    val output = ByteArrayOutputStream(text.length)
    var index = 0
    while (index < text.length) {
        val escape = text.indexOf('\\', index).let { if (it == -1) text.length else it }
        output.write(text.substring(index, escape).toByteArray(Charsets.UTF_8))
        if (escape == text.length) break

        index = escape + 1
        require(index < text.length) { "Unterminated carrier directory string escape" }
        val escaped = text[index++]
        val byte = when (escaped) {
            in '0'..'7' -> {
                var value = escaped.digitToInt()
                val end = minOf(index + 2, text.length)
                while (index < end && text[index] in '0'..'7') {
                    value = value * 8 + text[index++].digitToInt()
                }
                value
            }
            'a' -> 7
            'b' -> 8
            'f' -> 12
            'n' -> 10
            'r' -> 13
            't' -> 9
            'v' -> 11
            '\\', '"', '\'', '?' -> escaped.code
            else -> throw IllegalArgumentException("Unsupported carrier directory string escape")
        }
        output.write(byte)
    }
    return output.toString(Charsets.UTF_8.name())
}
