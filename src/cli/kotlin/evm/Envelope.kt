package evm

import java.math.BigInteger
import java.util.concurrent.atomic.AtomicReferenceArray

internal data class DecodedTx(val exception: String?, val sender: BigInteger?, val type: Int)

private val secpOrder = BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16)
private val halfOrder = secpOrder.shiftRight(1)
private val eip155Base = BigInteger.valueOf(35)
private const val INVALID = "INVALID_SIGNATURE_VRS"

private data class Item(val start: Int, val data: Int, val end: Int, val list: Boolean) {
    fun uint(raw: ByteArray): BigInteger? {
        if (list || end - data > 32 || (end > data && raw[data] == 0.toByte())) return null
        return if (end == data) ZERO else BigInteger(1, raw.copyOfRange(data, end))
    }
}

/** Reads one bounded, canonical RLP item and retains its original bytes for the signing payload. */
private fun item(raw: ByteArray, start: Int, limit: Int): Item? {
    if (start >= limit) return null
    val tag = raw[start].toInt() and 255
    if (tag < 128) return Item(start, start, start + 1, false)
    val list = tag >= 192
    val marker = tag - if (list) 192 else 128
    var data = start + 1
    val size = if (marker < 56) marker.toLong() else {
        val n = marker - 55
        if (n > 4 || n > limit - data || raw[data] == 0.toByte()) return null
        var size = 0L
        repeat(n) { size = (size shl 8) or (raw[data++].toLong() and 255) }
        if (size < 56) return null
        size
    }
    if (size > limit - data) return null
    if (!list && size == 1L && raw[data] >= 0) return null
    return Item(start, data, data + size.toInt(), list)
}

private class SignedAddress(val input: ByteArray, val address: BigInteger?)

private val signatures = AtomicReferenceArray<SignedAddress>(1 shl 16)

private class RecoveryCache {
    private val hash = Keccak()

    fun sender(signing: ByteArray, parity: Int, r: BigInteger, s: BigInteger): BigInteger? {
        val input = ByteArray(128)
        hash.hash(signing, 0, signing.size, input, 0)
        input[63] = (27 + parity).toByte()
        r.writeFixed(input, 64, 32)
        s.writeFixed(input, 96, 32)
        // Fork and chain eligibility were checked before reaching this fork-independent recovery.
        val slot = input.contentHashCode() and (signatures.length() - 1)
        val saved = signatures.get(slot)
        if (saved != null && saved.input.contentEquals(input)) return saved.address
        val bytes = Signatures.recover(input, hash)
        val address = if (bytes.size == 32) BigInteger(1, bytes) else null
        signatures.set(slot, SignedAddress(input, address))
        return address
    }
}

private val recovery = object : ThreadLocal<RecoveryCache>() {
    override fun initialValue() = RecoveryCache()
}

internal fun validateTxBytes(raw: ByteArray, fork: Int, chain: BigInteger): DecodedTx {
    // An omitted serialized transaction is permitted in old fixtures. The caller supplies its transaction fields.
    if (raw.isEmpty()) return DecodedTx(null, null, -1)
    val marker = raw[0].toInt() and 255
    val typed = marker < 128
    val type = if (typed) marker else 0
    val invalid = DecodedTx(INVALID, null, type)
    val signature = when (type) {
        0 -> if (typed) return invalid else 6
        1 -> 8
        2 -> 9
        3 -> 11
        4 -> 10
        else -> return DecodedTx("TYPE_NOT_SUPPORTED", null, type)
    }
    val root = item(raw, if (typed) 1 else 0, raw.size) ?: return invalid
    if (!root.list || root.end != raw.size) return invalid
    val fields = ArrayList<Item>(signature + 3)
    var at = root.data
    while (at < root.end && fields.size < signature + 3) {
        val field = item(raw, at, root.end) ?: return invalid
        fields.add(field)
        at = field.end
    }
    if (at != root.end || fields.size != signature + 3) return invalid
    val v = fields[signature].uint(raw) ?: return invalid
    val r = fields[signature + 1].uint(raw) ?: return invalid
    val s = fields[signature + 2].uint(raw) ?: return invalid
    if (r <= ZERO || r >= secpOrder || s <= ZERO || s >= secpOrder || (fork >= Fork.HOMESTEAD && s > halfOrder)) return invalid
    val unsigned = ArrayList<ByteArray>(signature + 3)
    for (i in 0 until signature) unsigned.add(raw.copyOfRange(fields[i].start, fields[i].end))
    val parity = when {
        typed -> {
            if (v > ONE) return invalid
            if (fields[0].uint(raw) != chain) return DecodedTx("INVALID_CHAINID", null, type)
            v.toInt()
        }
        v == BigInteger.valueOf(27) || v == BigInteger.valueOf(28) -> v.toInt() - 27
        else -> {
            if (fork < Fork.SPURIOUS || v < eip155Base) return invalid
            val adjusted = v.subtract(eip155Base)
            if (adjusted.shiftRight(1) != chain) return DecodedTx("INVALID_CHAINID", null, type)
            unsigned.add(Rlp.number(chain))
            unsigned.add(Rlp.number(ZERO))
            unsigned.add(Rlp.number(ZERO))
            if (adjusted.testBit(0)) 1 else 0
        }
    }
    val payload = Rlp.list(unsigned)
    val signing = if (typed) byteArrayOf(type.toByte()) + payload else payload
    val sender = recovery.get()!!.sender(signing, parity, r, s) ?: return invalid
    val active = when (type) {
        1 -> Fork.BERLIN
        2 -> Fork.LONDON
        3 -> Fork.CANCUN
        4 -> Fork.PRAGUE
        else -> Fork.FRONTIER
    }
    return if (fork < active) DecodedTx("TYPE_${type}_TX_PRE_FORK", sender, type) else DecodedTx(null, sender, type)
}
