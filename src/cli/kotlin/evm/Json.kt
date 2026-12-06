package evm

import java.io.Reader

// Fixture integers can exceed both Long and IEEE-754 precision. Preserve their spelling.
internal class Json(private val input: Reader) {
    private var ch = input.read()
    private fun take(): Int = ch.also { ch = input.read() }
    private fun space() { while (ch == 32 || ch in 9..13) take() }
    fun document(): Any? = value().also { space(); require(ch == -1) { "trailing JSON" } }
    private fun value(): Any? {
        space()
        return when (ch) {
            123 -> {
                take(); space()
                val obj = linkedMapOf<String, Any?>()
                if (ch != 125) while (true) {
                    space(); val key = string(); space(); require(take() == 58)
                    obj[key] = value(); space()
                    if (ch != 44) break
                    take()
                }
                require(take() == 125); obj
            }
            91 -> {
                take(); space()
                val list = ArrayList<Any?>()
                if (ch != 93) while (true) {
                    list.add(value()); space()
                    if (ch != 44) break
                    take()
                }
                require(take() == 93); list
            }
            34 -> string()
            else -> {
                val token = buildString { while (ch > 32 && ch != 44 && ch != 93 && ch != 125) append(take().toChar()) }
                when (token) {
                    "null" -> null
                    "true" -> true
                    "false" -> false
                    else -> token.also { require(it.toBigDecimalOrNull() != null) { "invalid JSON token" } }
                }
            }
        }
    }
    private fun string(): String {
        require(take() == 34)
        return buildString {
            while (ch != 34) {
                require(ch >= 32)
                if (ch != 92) append(take().toChar())
                else {
                    take()
                    append(when (val c = take().toChar()) {
                        '"','/','\\' -> c
                        'b' -> '\b'
                        'f' -> '\u000c'
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        'u' -> { var x = 0; repeat(4) { x = 16*x + take().toChar().digitToInt(16) }; x.toChar() }
                        else -> error("invalid escape")
                    })
                }
            }
            take()
        }
    }
}
@Suppress("UNCHECKED_CAST")
internal fun Any?.obj() = this as Map<String, Any?>
internal fun Any?.items() = this as? List<*> ?: emptyList<Any?>()
internal fun json(x: Any?): String = when (x) {
    null -> "null"
    is String -> buildString {
        append('"')
        for (c in x) when (c) {
            '"','\\' -> { append('\\'); append(c) }
            else -> if (c.code < 32) append("\\u" + c.code.toString(16).padStart(4,'0')) else append(c)
        }
        append('"')
    }
    is Map<*,*> -> x.entries.joinToString(",", "{","}") { json(it.key) + ":" + json(it.value) }
    is Iterable<*> -> x.joinToString(",","[","]") { json(it) }
    is Boolean, is Number -> x.toString()
    else -> error("unsupported JSON value")
}
