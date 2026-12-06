package evm

import java.lang.Long.reverseBytes
import java.lang.Long.rotateLeft
import java.util.Arrays

/** Ethereum Keccak-256 (domain byte 0x01), with reusable state per worker. */
class Keccak {
    private val state = LongArray(25)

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

    private fun readLE(b: ByteArray, p: Int): Long =
        (b[p].toLong() and 255L) or ((b[p + 1].toLong() and 255L) shl 8) or
        ((b[p + 2].toLong() and 255L) shl 16) or ((b[p + 3].toLong() and 255L) shl 24) or
        ((b[p + 4].toLong() and 255L) shl 32) or ((b[p + 5].toLong() and 255L) shl 40) or
        ((b[p + 6].toLong() and 255L) shl 48) or (b[p + 7].toLong() shl 56)

    // Lane names encode (column, row). Keep them local through all 24 rounds.
    private fun permute() {
        var a00 = state[0]
        var a10 = state[1]
        var a20 = state[2]
        var a30 = state[3]
        var a40 = state[4]
        var a01 = state[5]
        var a11 = state[6]
        var a21 = state[7]
        var a31 = state[8]
        var a41 = state[9]
        var a02 = state[10]
        var a12 = state[11]
        var a22 = state[12]
        var a32 = state[13]
        var a42 = state[14]
        var a03 = state[15]
        var a13 = state[16]
        var a23 = state[17]
        var a33 = state[18]
        var a43 = state[19]
        var a04 = state[20]
        var a14 = state[21]
        var a24 = state[22]
        var a34 = state[23]
        var a44 = state[24]
        for (rc in RC) {
            // Theta.
            val c0 = a00 xor a01 xor a02 xor a03 xor a04
            val c1 = a10 xor a11 xor a12 xor a13 xor a14
            val c2 = a20 xor a21 xor a22 xor a23 xor a24
            val c3 = a30 xor a31 xor a32 xor a33 xor a34
            val c4 = a40 xor a41 xor a42 xor a43 xor a44
            val d0 = c4 xor rotateLeft(c1, 1)
            a00 = a00 xor d0
            a01 = a01 xor d0
            a02 = a02 xor d0
            a03 = a03 xor d0
            a04 = a04 xor d0
            val d1 = c0 xor rotateLeft(c2, 1)
            a10 = a10 xor d1
            a11 = a11 xor d1
            a12 = a12 xor d1
            a13 = a13 xor d1
            a14 = a14 xor d1
            val d2 = c1 xor rotateLeft(c3, 1)
            a20 = a20 xor d2
            a21 = a21 xor d2
            a22 = a22 xor d2
            a23 = a23 xor d2
            a24 = a24 xor d2
            val d3 = c2 xor rotateLeft(c4, 1)
            a30 = a30 xor d3
            a31 = a31 xor d3
            a32 = a32 xor d3
            a33 = a33 xor d3
            a34 = a34 xor d3
            val d4 = c3 xor rotateLeft(c0, 1)
            a40 = a40 xor d4
            a41 = a41 xor d4
            a42 = a42 xor d4
            a43 = a43 xor d4
            a44 = a44 xor d4

            // Rho + pi form a 24-lane cycle. Move backwards to preserve each source.
            val first = a10
            a10 = rotateLeft(a11, 44)
            a11 = rotateLeft(a41, 20)
            a41 = rotateLeft(a24, 61)
            a24 = rotateLeft(a42, 39)
            a42 = rotateLeft(a04, 18)
            a04 = rotateLeft(a20, 62)
            a20 = rotateLeft(a22, 43)
            a22 = rotateLeft(a32, 25)
            a32 = rotateLeft(a43, 8)
            a43 = rotateLeft(a34, 56)
            a34 = rotateLeft(a03, 41)
            a03 = rotateLeft(a40, 27)
            a40 = rotateLeft(a44, 14)
            a44 = rotateLeft(a14, 2)
            a14 = rotateLeft(a31, 55)
            a31 = rotateLeft(a13, 45)
            a13 = rotateLeft(a01, 36)
            a01 = rotateLeft(a30, 28)
            a30 = rotateLeft(a33, 21)
            a33 = rotateLeft(a23, 15)
            a23 = rotateLeft(a12, 10)
            a12 = rotateLeft(a21, 6)
            a21 = rotateLeft(a02, 3)
            a02 = rotateLeft(first, 1)

            // Chi mutates a row in place, retaining its first two lanes for wraparound.
            val first0 = a00
            val second0 = a10
            a00 = a00 xor (second0.inv() and a20)
            a10 = a10 xor (a20.inv() and a30)
            a20 = a20 xor (a30.inv() and a40)
            a30 = a30 xor (a40.inv() and first0)
            a40 = a40 xor (first0.inv() and second0)
            val first1 = a01
            val second1 = a11
            a01 = a01 xor (second1.inv() and a21)
            a11 = a11 xor (a21.inv() and a31)
            a21 = a21 xor (a31.inv() and a41)
            a31 = a31 xor (a41.inv() and first1)
            a41 = a41 xor (first1.inv() and second1)
            val first2 = a02
            val second2 = a12
            a02 = a02 xor (second2.inv() and a22)
            a12 = a12 xor (a22.inv() and a32)
            a22 = a22 xor (a32.inv() and a42)
            a32 = a32 xor (a42.inv() and first2)
            a42 = a42 xor (first2.inv() and second2)
            val first3 = a03
            val second3 = a13
            a03 = a03 xor (second3.inv() and a23)
            a13 = a13 xor (a23.inv() and a33)
            a23 = a23 xor (a33.inv() and a43)
            a33 = a33 xor (a43.inv() and first3)
            a43 = a43 xor (first3.inv() and second3)
            val first4 = a04
            val second4 = a14
            a04 = a04 xor (second4.inv() and a24)
            a14 = a14 xor (a24.inv() and a34)
            a24 = a24 xor (a34.inv() and a44)
            a34 = a34 xor (a44.inv() and first4)
            a44 = a44 xor (first4.inv() and second4)
            a00 = a00 xor rc
        }
        state[0] = a00
        state[1] = a10
        state[2] = a20
        state[3] = a30
        state[4] = a40
        state[5] = a01
        state[6] = a11
        state[7] = a21
        state[8] = a31
        state[9] = a41
        state[10] = a02
        state[11] = a12
        state[12] = a22
        state[13] = a32
        state[14] = a42
        state[15] = a03
        state[16] = a13
        state[17] = a23
        state[18] = a33
        state[19] = a43
        state[20] = a04
        state[21] = a14
        state[22] = a24
        state[23] = a34
        state[24] = a44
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
