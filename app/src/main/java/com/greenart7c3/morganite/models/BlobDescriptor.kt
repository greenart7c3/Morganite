package com.greenart7c3.morganite.models

data class BlobDescriptor(
    val url: String,
    val sha256: String,
    val size: Long,
    val type: String,
    val uploaded: Long,
) {
    val nip94: List<List<String>>
        get() = listOf(
            listOf("url", url),
            listOf("m", type),
            listOf("x", sha256),
            listOf("ox", sha256),
            listOf("size", size.toString()),
        )

    fun toJson(): String {
        val builder = StringBuilder()
        builder.append("{")
        builder.append("\"url\":").appendJsonString(url).append(",")
        builder.append("\"sha256\":").appendJsonString(sha256).append(",")
        builder.append("\"size\":").append(size).append(",")
        builder.append("\"type\":").appendJsonString(type).append(",")
        builder.append("\"uploaded\":").append(uploaded).append(",")
        builder.append("\"nip94\":[")
        nip94.forEachIndexed { index, tag ->
            if (index > 0) builder.append(",")
            builder.append("[")
            tag.forEachIndexed { tagIndex, value ->
                if (tagIndex > 0) builder.append(",")
                builder.appendJsonString(value)
            }
            builder.append("]")
        }
        builder.append("]}")
        return builder.toString()
    }
}

private fun StringBuilder.appendJsonString(value: String): StringBuilder {
    append("\"")
    for (c in value) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }
    return append("\"")
}
