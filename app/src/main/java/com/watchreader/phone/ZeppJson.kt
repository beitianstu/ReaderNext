package com.watchreader.phone

/** The watch protocol and local records use JSON objects with integral numeric fields. */
internal object ZeppJson {
    fun objectOf(text: String): Map<*, *> = Reader(text).document() as? Map<*, *>
        ?: throw IllegalArgumentException("需要 JSON 对象")

    fun encode(value: Any?): String = when (value) {
        is String -> buildString {
            append('"')
            for (ch in value) when (ch) {
                '"', '\\' -> append('\\').append(ch)
                in '\u0000'..'\u001f' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                else -> append(ch)
            }
            append('"')
        }
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { encode(it.key as String) + ":" + encode(it.value) }
        is List<*> -> value.joinToString(",", "[", "]") { encode(it) }
        is Int, is Long, is Boolean, null -> value.toString()
        else -> error("不支持的 JSON 值")
    }

    private class Reader(val source: String) {
        private var pos = 0
        private fun peek() = source.getOrNull(pos)
        private fun spaces() { while (peek() in listOf(' ', '\t', '\r', '\n')) pos++ }
        private fun take(ch: Char): Boolean {
            spaces()
            if (peek() != ch) return false
            pos++
            return true
        }
        fun document(): Any? {
            val parsed = value(0)
            spaces()
            require(pos == source.length)
            return parsed
        }
        private fun value(depth: Int): Any? {
            require(depth <= 12)
            spaces()
            return when (peek()) {
                '{' -> {
                    pos++
                    val map = linkedMapOf<String, Any?>()
                    if (!take('}')) {
                        do {
                            spaces()
                            val key = string()
                            require(!map.containsKey(key) && take(':'))
                            map[key] = value(depth + 1)
                        } while (take(','))
                        require(take('}'))
                    }
                    map
                }
                '[' -> {
                    pos++
                    val list = mutableListOf<Any?>()
                    if (!take(']')) {
                        do { list.add(value(depth + 1)) } while (take(','))
                        require(take(']'))
                    }
                    list
                }
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> {
                    val start = pos
                    if (peek() == '-') pos++
                    if (peek() == '0') pos++ else while (peek() in '0'..'9') pos++
                    source.substring(start, pos).toLong()
                }
            }
        }
        private fun literal(token: String, result: Boolean?): Boolean? {
            require(source.startsWith(token, pos))
            pos += token.length
            return result
        }
        private fun string(): String = buildString {
            require(source.getOrNull(pos++) == '"')
            while (pos < source.length) {
                val ch = source[pos++]
                if (ch == '"') return@buildString
                require(ch >= ' ')
                if (ch != '\\') append(ch) else {
                    append(when (val escaped = source.getOrNull(pos++)) {
                        '"', '\\', '/' -> escaped
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        'b' -> '\b'
                        'f' -> '\u000c'
                        'u' -> {
                            require(pos + 4 <= source.length)
                            val code = source.substring(pos, pos + 4)
                            pos += 4
                            require(code.all { it.digitToIntOrNull(16) != null })
                            code.toInt(16).toChar()
                        }
                        else -> throw IllegalArgumentException("无效的 JSON 转义")
                    })
                }
            }
            throw IllegalArgumentException("JSON 字符串未闭合")
        }
    }
}
