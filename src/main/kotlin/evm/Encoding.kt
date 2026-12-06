package evm

import java.io.ByteArrayOutputStream
import java.math.BigInteger

internal val ZERO = BigInteger.ZERO
internal val ONE = BigInteger.ONE
internal fun quantity(x: Any?): BigInteger {
    val s = x?.toString().orEmpty()
    return when {
        s.isEmpty() || s == "0x" -> ZERO
        s.startsWith("0x", true) -> BigInteger(s.substring(2), 16)
        else -> BigInteger(s, 10)
    }
}
internal fun unhex(value: String): ByteArray {
    val s = value.removePrefix("0x")
    val p = if (s.length % 2 != 0) "0$s" else s
    return ByteArray(p.length / 2) { ((p[it*2].digitToInt(16) shl 4) or p[it*2+1].digitToInt(16)).toByte() }
}
private const val HEX = "0123456789abcdef"
internal fun ByteArray.hex() = buildString(size * 2 + 2) {
    append("0x")
    for (b in this@hex) { append(HEX[(b.toInt() ushr 4) and 15]); append(HEX[b.toInt() and 15]) }
}
internal fun BigInteger.minBytes(): ByteArray = if (signum() == 0) ByteArray(0) else toByteArray().let {
    if (it[0].toInt() == 0) it.copyOfRange(1,it.size) else it
}
internal fun BigInteger.fixed(n: Int): ByteArray {
    val src = minBytes()
    require(src.size <= n)
    return ByteArray(n).also { src.copyInto(it,n-src.size) }
}
internal fun LongArray.wordBytes(i: Int) = ByteArray(32) { (this[i+3-it/8] ushr (56-8*(it%8))).toByte() }
internal fun LongArray.num(i: Int): BigInteger {
    if (this[i+1] or this[i+2] or this[i+3] == 0L && this[i] >= 0) return BigInteger.valueOf(this[i])
    return BigInteger(1,wordBytes(i))
}
internal fun LongArray.putNum(i: Int, v: BigInteger) {
    if (v.bitLength() < 64 && v.signum() >= 0) {
        this[i] = v.toLong()
        this[i+1] = 0; this[i+2] = 0; this[i+3] = 0
        return
    }
    var n = v
    for (j in 0..3) { this[i+j] = n.toLong(); n = n.shiftRight(64) }
}
private val encodingKeccak = object : ThreadLocal<Keccak>() {
    override fun initialValue() = Keccak()
}
internal fun hashBytes(b: ByteArray): ByteArray =
    ByteArray(32).also { encodingKeccak.get()!!.hash(b,0,b.size,it,0) }
internal object Rlp {
    private fun frame(prefix: Int, b: ByteArray): ByteArray {
        if (b.size <= 55) return byteArrayOf((prefix + b.size).toByte()) + b
        val n = BigInteger.valueOf(b.size.toLong()).minBytes()
        return byteArrayOf((prefix + 55 + n.size).toByte()) + n + b
    }
    fun bytes(b: ByteArray) = if (b.size == 1 && b[0] >= 0) b else frame(128,b)
    fun number(v: BigInteger) = bytes(v.minBytes())
    fun list(parts: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return frame(192,out.toByteArray())
    }
}
// All trie keys have a fixed 64-nibble secure hash. Nodes shorter than 32 bytes are inlined.
internal object Trie {
    private data class Entry(val path: String, val value: ByteArray)
    private fun compact(s: String, leaf: Boolean) =
        unhex((if (s.length % 2 == 0) (if (leaf) "20" else "00") else (if (leaf) "3" else "1")) + s)
    private fun ref(node: ByteArray) = if (node.size < 32) node else Rlp.bytes(hashBytes(node))
    private fun node(entries: List<Entry>, depth: Int): ByteArray {
        val first = entries.first().path
        if (entries.size == 1) return Rlp.list(listOf(Rlp.bytes(compact(first.substring(depth),true)), Rlp.bytes(entries[0].value)))
        var end = depth
        val last = entries.last().path
        while (end < first.length && first[end] == last[end]) end++
        if (end > depth) return Rlp.list(listOf(Rlp.bytes(compact(first.substring(depth,end),false)),ref(node(entries,end))))
        val empty = Rlp.bytes(ByteArray(0))
        val children = MutableList(17) { empty }
        var begin = 0
        while (begin < entries.size) {
            var next = begin + 1
            while (next < entries.size && entries[next].path[depth] == entries[begin].path[depth]) next++
            children[entries[begin].path[depth].digitToInt(16)] = ref(node(entries.subList(begin,next),depth+1))
            begin = next
        }
        return Rlp.list(children)
    }
    fun root(keys: List<Pair<ByteArray, ByteArray>>): ByteArray {
        if (keys.isEmpty()) return hashBytes(Rlp.bytes(ByteArray(0)))
        val entries = keys.map { Entry(hashBytes(it.first).hex().substring(2),it.second) }.sortedBy { it.path }
        return hashBytes(node(entries,0))
    }
}
