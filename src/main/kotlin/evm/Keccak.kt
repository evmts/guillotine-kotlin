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

    // Lane names encode (column, row). Two rounds per iteration alternate between two lane
    // sets, so each lane is read once and written once per round.
    private fun permute() {
        val state = this.state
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
        var e00 = 0L; var e10 = 0L; var e20 = 0L; var e30 = 0L; var e40 = 0L
        var e01 = 0L; var e11 = 0L; var e21 = 0L; var e31 = 0L; var e41 = 0L
        var e02 = 0L; var e12 = 0L; var e22 = 0L; var e32 = 0L; var e42 = 0L
        var e03 = 0L; var e13 = 0L; var e23 = 0L; var e33 = 0L; var e43 = 0L
        var e04 = 0L; var e14 = 0L; var e24 = 0L; var e34 = 0L; var e44 = 0L
        val rc = RC
        var round = 0
        while (round < 24) {
            run {
                val c0 = a00 xor a01 xor a02 xor a03 xor a04
                val c1 = a10 xor a11 xor a12 xor a13 xor a14
                val c2 = a20 xor a21 xor a22 xor a23 xor a24
                val c3 = a30 xor a31 xor a32 xor a33 xor a34
                val c4 = a40 xor a41 xor a42 xor a43 xor a44
                val d0 = c4 xor rotateLeft(c1, 1)
                val d1 = c0 xor rotateLeft(c2, 1)
                val d2 = c1 xor rotateLeft(c3, 1)
                val d3 = c2 xor rotateLeft(c4, 1)
                val d4 = c3 xor rotateLeft(c0, 1)
                val b00 = a00 xor d0
                val b10 = rotateLeft(a11 xor d1, 44)
                val b20 = rotateLeft(a22 xor d2, 43)
                val b30 = rotateLeft(a33 xor d3, 21)
                val b40 = rotateLeft(a44 xor d4, 14)
                e00 = b00 xor (b10.inv() and b20) xor rc[round]
                e10 = b10 xor (b20.inv() and b30)
                e20 = b20 xor (b30.inv() and b40)
                e30 = b30 xor (b40.inv() and b00)
                e40 = b40 xor (b00.inv() and b10)
                val b01 = rotateLeft(a30 xor d3, 28)
                val b11 = rotateLeft(a41 xor d4, 20)
                val b21 = rotateLeft(a02 xor d0, 3)
                val b31 = rotateLeft(a13 xor d1, 45)
                val b41 = rotateLeft(a24 xor d2, 61)
                e01 = b01 xor (b11.inv() and b21)
                e11 = b11 xor (b21.inv() and b31)
                e21 = b21 xor (b31.inv() and b41)
                e31 = b31 xor (b41.inv() and b01)
                e41 = b41 xor (b01.inv() and b11)
                val b02 = rotateLeft(a10 xor d1, 1)
                val b12 = rotateLeft(a21 xor d2, 6)
                val b22 = rotateLeft(a32 xor d3, 25)
                val b32 = rotateLeft(a43 xor d4, 8)
                val b42 = rotateLeft(a04 xor d0, 18)
                e02 = b02 xor (b12.inv() and b22)
                e12 = b12 xor (b22.inv() and b32)
                e22 = b22 xor (b32.inv() and b42)
                e32 = b32 xor (b42.inv() and b02)
                e42 = b42 xor (b02.inv() and b12)
                val b03 = rotateLeft(a40 xor d4, 27)
                val b13 = rotateLeft(a01 xor d0, 36)
                val b23 = rotateLeft(a12 xor d1, 10)
                val b33 = rotateLeft(a23 xor d2, 15)
                val b43 = rotateLeft(a34 xor d3, 56)
                e03 = b03 xor (b13.inv() and b23)
                e13 = b13 xor (b23.inv() and b33)
                e23 = b23 xor (b33.inv() and b43)
                e33 = b33 xor (b43.inv() and b03)
                e43 = b43 xor (b03.inv() and b13)
                val b04 = rotateLeft(a20 xor d2, 62)
                val b14 = rotateLeft(a31 xor d3, 55)
                val b24 = rotateLeft(a42 xor d4, 39)
                val b34 = rotateLeft(a03 xor d0, 41)
                val b44 = rotateLeft(a14 xor d1, 2)
                e04 = b04 xor (b14.inv() and b24)
                e14 = b14 xor (b24.inv() and b34)
                e24 = b24 xor (b34.inv() and b44)
                e34 = b34 xor (b44.inv() and b04)
                e44 = b44 xor (b04.inv() and b14)
            }
            run {
                val c0 = e00 xor e01 xor e02 xor e03 xor e04
                val c1 = e10 xor e11 xor e12 xor e13 xor e14
                val c2 = e20 xor e21 xor e22 xor e23 xor e24
                val c3 = e30 xor e31 xor e32 xor e33 xor e34
                val c4 = e40 xor e41 xor e42 xor e43 xor e44
                val d0 = c4 xor rotateLeft(c1, 1)
                val d1 = c0 xor rotateLeft(c2, 1)
                val d2 = c1 xor rotateLeft(c3, 1)
                val d3 = c2 xor rotateLeft(c4, 1)
                val d4 = c3 xor rotateLeft(c0, 1)
                val b00 = e00 xor d0
                val b10 = rotateLeft(e11 xor d1, 44)
                val b20 = rotateLeft(e22 xor d2, 43)
                val b30 = rotateLeft(e33 xor d3, 21)
                val b40 = rotateLeft(e44 xor d4, 14)
                a00 = b00 xor (b10.inv() and b20) xor rc[round + 1]
                a10 = b10 xor (b20.inv() and b30)
                a20 = b20 xor (b30.inv() and b40)
                a30 = b30 xor (b40.inv() and b00)
                a40 = b40 xor (b00.inv() and b10)
                val b01 = rotateLeft(e30 xor d3, 28)
                val b11 = rotateLeft(e41 xor d4, 20)
                val b21 = rotateLeft(e02 xor d0, 3)
                val b31 = rotateLeft(e13 xor d1, 45)
                val b41 = rotateLeft(e24 xor d2, 61)
                a01 = b01 xor (b11.inv() and b21)
                a11 = b11 xor (b21.inv() and b31)
                a21 = b21 xor (b31.inv() and b41)
                a31 = b31 xor (b41.inv() and b01)
                a41 = b41 xor (b01.inv() and b11)
                val b02 = rotateLeft(e10 xor d1, 1)
                val b12 = rotateLeft(e21 xor d2, 6)
                val b22 = rotateLeft(e32 xor d3, 25)
                val b32 = rotateLeft(e43 xor d4, 8)
                val b42 = rotateLeft(e04 xor d0, 18)
                a02 = b02 xor (b12.inv() and b22)
                a12 = b12 xor (b22.inv() and b32)
                a22 = b22 xor (b32.inv() and b42)
                a32 = b32 xor (b42.inv() and b02)
                a42 = b42 xor (b02.inv() and b12)
                val b03 = rotateLeft(e40 xor d4, 27)
                val b13 = rotateLeft(e01 xor d0, 36)
                val b23 = rotateLeft(e12 xor d1, 10)
                val b33 = rotateLeft(e23 xor d2, 15)
                val b43 = rotateLeft(e34 xor d3, 56)
                a03 = b03 xor (b13.inv() and b23)
                a13 = b13 xor (b23.inv() and b33)
                a23 = b23 xor (b33.inv() and b43)
                a33 = b33 xor (b43.inv() and b03)
                a43 = b43 xor (b03.inv() and b13)
                val b04 = rotateLeft(e20 xor d2, 62)
                val b14 = rotateLeft(e31 xor d3, 55)
                val b24 = rotateLeft(e42 xor d4, 39)
                val b34 = rotateLeft(e03 xor d0, 41)
                val b44 = rotateLeft(e14 xor d1, 2)
                a04 = b04 xor (b14.inv() and b24)
                a14 = b14 xor (b24.inv() and b34)
                a24 = b24 xor (b34.inv() and b44)
                a34 = b34 xor (b44.inv() and b04)
                a44 = b44 xor (b04.inv() and b14)
            }
            round += 2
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
