package evm

import java.lang.Long.reverseBytes
import java.lang.Long.rotateLeft
import java.util.Arrays

/** Ethereum Keccak-256 (domain byte 0x01), with reusable state per worker. */
class Keccak {
    private val state = LongArray(25)
    private val scratch = LongArray(25)
    private val parity = LongArray(5)

    /** Writes the digest as a big-endian integer in four least-significant-first limbs. */
    fun hash(input: ByteArray, offset: Int, size: Int, out: LongArray, at: Int) {
        digest(input, offset, size)
        for (i in 0..3) out[at + 3 - i] = reverseBytes(state[i])
    }

    /** Writes the digest bytes in their conventional wire order. */
    fun hash(input: ByteArray, offset: Int, size: Int, out: ByteArray, at: Int) {
        digest(input, offset, size)
        for (i in 0 until 32) out[at + i] = (state[i ushr 3] ushr (8 * (i and 7))).toByte()
    }

    private fun digest(input: ByteArray, offset: Int, size: Int) {
        if (size == 0) {
            state[0] = EMPTY_0
            state[1] = EMPTY_1
            state[2] = EMPTY_2
            state[3] = EMPTY_3
            return
        }
        Arrays.fill(state, 0L)
        if (size == 32 || size == 64) {
            for (lane in 0 until size / 8) state[lane] = readLE(input, offset + 8 * lane)
            state[size / 8] = 1L
            state[16] = Long.MIN_VALUE
        } else {
            var ptr = offset
            var left = size
            while (left >= 136) {
                for (lane in 0 until 17) state[lane] = state[lane] xor readLE(input, ptr + 8 * lane)
                permute()
                ptr += 136
                left -= 136
            }
            val full = left ushr 3
            for (i in 0 until full) state[i] = state[i] xor readLE(input, ptr + 8 * i)
            var tail = 1L shl (8 * (left and 7))
            for (i in full * 8 until left) {
                tail = tail or ((input[ptr + i].toLong() and 255L) shl (8 * (i and 7)))
            }
            state[full] = state[full] xor tail
            state[16] = state[16] xor Long.MIN_VALUE
        }
        permute()
    }

    private fun readLE(b: ByteArray, p: Int): Long {
        var value = 0L
        for (i in 0..7) value = value or ((b[p + i].toLong() and 255L) shl (8 * i))
        return value
    }

    private fun permute() {
        for (i in 0..4) {
            parity[i] = state[i] xor state[5 + i] xor state[10 + i] xor state[15 + i] xor state[20 + i]
        }
        var i = 0
        while (i < 24) {
            round(state, scratch, RC[i])
            round(scratch, state, RC[i + 1])
            i += 2
        }
    }

    private fun round(a: LongArray, b: LongArray, rc: Long) {
        val d0 = parity[4] xor rotateLeft(parity[1], 1)
        val d1 = parity[0] xor rotateLeft(parity[2], 1)
        val d2 = parity[1] xor rotateLeft(parity[3], 1)
        val d3 = parity[2] xor rotateLeft(parity[4], 1)
        val d4 = parity[3] xor rotateLeft(parity[0], 1)
        Arrays.fill(parity, 0L)
        row(b, 0, a[0] xor d0, rotateLeft(a[6] xor d1, 44), rotateLeft(a[12] xor d2, 43),
            rotateLeft(a[18] xor d3, 21), rotateLeft(a[24] xor d4, 14), rc)
        row(b, 5, rotateLeft(a[3] xor d3, 28), rotateLeft(a[9] xor d4, 20), rotateLeft(a[10] xor d0, 3),
            rotateLeft(a[16] xor d1, 45), rotateLeft(a[22] xor d2, 61), 0)
        row(b, 10, rotateLeft(a[1] xor d1, 1), rotateLeft(a[7] xor d2, 6), rotateLeft(a[13] xor d3, 25),
            rotateLeft(a[19] xor d4, 8), rotateLeft(a[20] xor d0, 18), 0)
        row(b, 15, rotateLeft(a[4] xor d4, 27), rotateLeft(a[5] xor d0, 36), rotateLeft(a[11] xor d1, 10),
            rotateLeft(a[17] xor d2, 15), rotateLeft(a[23] xor d3, 56), 0)
        row(b, 20, rotateLeft(a[2] xor d2, 62), rotateLeft(a[8] xor d3, 55), rotateLeft(a[14] xor d4, 39),
            rotateLeft(a[15] xor d0, 41), rotateLeft(a[21] xor d1, 2), 0)
    }

    // Chi and iota form one row. Carry its column parities forward into the next round.
    private fun row(out: LongArray, at: Int, a: Long, b: Long, c: Long, d: Long, e: Long, rc: Long) {
        out[at] = a xor (b.inv() and c) xor rc
        out[at + 1] = b xor (c.inv() and d)
        out[at + 2] = c xor (d.inv() and e)
        out[at + 3] = d xor (e.inv() and a)
        out[at + 4] = e xor (a.inv() and b)
        for (i in 0..4) parity[i] = parity[i] xor out[at + i]
    }

    private companion object {
        const val EMPTY_0 = 0x3c23f7860146d2c5L
        const val EMPTY_1 = -0x3ffc38234d82816eL
        const val EMPTY_2 = 0x3b2782ca53b600e5L
        const val EMPTY_3 = 0x70a4855d04d8fa7bL
        val RC = longArrayOf(
            0x1L, 0x8082L, -0x7fffffffffff7f76L, -0x7fffffff7fff8000L,
            0x808bL, 0x80000001L, -0x7fffffff7fff7f7fL, -0x7fffffffffff7ff7L,
            0x8aL, 0x88L, 0x80008009L, 0x8000000aL,
            0x8000808bL, -0x7fffffffffffff75L, -0x7fffffffffff7f77L, -0x7fffffffffff7ffdL,
            -0x7fffffffffff7ffeL, -0x7fffffffffffff80L, 0x800aL, -0x7fffffff7ffffff6L,
            -0x7fffffff7fff7f7fL, -0x7fffffffffff7f80L, 0x80000001L, -0x7fffffff7fff7ff8L,
        )
    }
}
