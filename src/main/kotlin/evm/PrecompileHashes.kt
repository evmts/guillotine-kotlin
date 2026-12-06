package evm

internal object PrecompileHashes {
    private val left = intArrayOf(
        0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15, 7,4,13,1,10,6,15,3,12,0,9,5,2,14,11,8,
        3,10,14,4,9,15,8,1,2,7,0,6,13,11,5,12, 1,9,11,10,0,8,12,4,13,3,7,15,14,5,6,2,
        4,0,5,9,7,12,2,10,14,1,3,8,11,6,15,13)
    private val right = intArrayOf(
        5,14,7,0,9,2,11,4,13,6,15,8,1,10,3,12, 6,11,3,7,0,13,5,10,14,15,8,12,4,9,1,2,
        15,5,1,3,7,14,6,9,11,8,12,2,10,0,4,13, 8,6,4,1,3,11,15,0,5,12,2,13,9,7,10,14,
        12,15,10,4,1,5,8,7,6,2,13,14,0,3,9,11)
    private val ls = intArrayOf(
        11,14,15,12,5,8,7,9,11,13,14,15,6,7,9,8, 7,6,8,13,11,9,7,15,7,12,15,9,11,7,13,12,
        11,13,6,7,14,9,13,15,14,8,13,6,5,12,7,5, 11,12,14,15,14,15,9,8,9,14,5,6,8,6,5,12,
        9,15,5,11,6,8,13,12,5,12,13,14,11,8,5,6)
    private val rs = intArrayOf(
        8,9,9,11,13,15,15,5,7,7,8,11,14,14,12,6, 9,13,15,7,12,8,9,11,7,7,12,7,6,15,13,11,
        9,7,15,11,8,6,6,14,12,13,5,14,13,13,7,5, 15,5,8,11,14,14,6,14,6,9,12,9,12,5,15,8,
        8,5,12,9,12,5,14,6,8,13,6,5,15,13,11,11)
    private val lk = intArrayOf(0,0x5a827999,0x6ed9eba1,0x8f1bbcdc.toInt(),0xa953fd4e.toInt())
    private val rk = intArrayOf(0x50a28be6,0x5c4dd124,0x6d703ef3,0x7a6d76e9,0)
    private fun f(i: Int, x: Int, y: Int, z: Int) = when (i) {
        0 -> x xor y xor z
        1 -> (x and y) or (x.inv() and z)
        2 -> (x or y.inv()) xor z
        3 -> (x and z) or (y and z.inv())
        else -> x xor (y or z.inv())
    }

    fun ripemd160(input: ByteArray): ByteArray {
        val h = intArrayOf(0x67452301,0xefcdab89.toInt(),0x98badcfe.toInt(),0x10325476,0xc3d2e1f0.toInt())
        val block = IntArray(16)
        val blocks = (input.size.toLong() + 72) / 64
        val bits = input.size.toLong() * 8
        for (chunk in 0 until blocks) {
            for (i in 0 until 64) {
                val at = chunk * 64 + i
                val b = when {
                    at < input.size -> input[at.toInt()].toInt() and 255
                    at == input.size.toLong() -> 128
                    chunk + 1 == blocks && i >= 56 -> (bits ushr (8 * (i - 56))).toInt() and 255
                    else -> 0
                }
                val index = i ushr 2
                if (i and 3 == 0) block[index] = b else block[index] = block[index] or (b shl (8 * (i and 3)))
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]
            var aa = a; var bb = b; var cc = c; var dd = d; var ee = e
            for (i in 0 until 80) {
                val j = i ushr 4
                val t = Integer.rotateLeft(a + f(j,b,c,d) + block[left[i]] + lk[j], ls[i]) + e
                a = e; e = d; d = Integer.rotateLeft(c,10); c = b; b = t
                val u = Integer.rotateLeft(aa + f(4-j,bb,cc,dd) + block[right[i]] + rk[j], rs[i]) + ee
                aa = ee; ee = dd; dd = Integer.rotateLeft(cc,10); cc = bb; bb = u
            }
            val t = h[1] + c + dd
            h[1] = h[2] + d + ee
            h[2] = h[3] + e + aa
            h[3] = h[4] + a + bb
            h[4] = h[0] + b + cc
            h[0] = t
        }
        val out = ByteArray(32)
        for (i in 0 until 20) out[12+i] = (h[i ushr 2] ushr (8 * (i and 3))).toByte()
        return out
    }

    private val iv = longArrayOf(0x6a09e667f3bcc908L, -4942790177534073029L,0x3c6ef372fe94f82bL,
        -6534734903238641935L,0x510e527fade682d1L,-7276294671716946913L,0x1f83d9abfb41bd6bL,0x5be0cd19137e2179L)
    private val sigma = intArrayOf(
        0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15, 14,10,4,8,9,15,13,6,1,12,0,2,11,7,5,3,
        11,8,12,0,5,2,15,13,10,14,3,6,7,1,9,4, 7,9,3,1,13,12,11,14,2,6,5,10,4,0,15,8,
        9,0,5,7,2,4,10,15,14,1,11,12,6,8,3,13, 2,12,6,10,0,11,8,3,4,13,7,5,15,14,1,9,
        12,5,1,15,14,13,4,10,0,7,6,3,9,2,8,11, 13,11,7,14,12,1,3,9,5,0,15,4,8,6,2,10,
        6,15,14,9,11,3,0,8,12,2,13,7,1,4,10,5, 10,2,8,4,7,6,1,5,15,11,9,14,3,12,13,0)
    private fun leLong(input: ByteArray, at: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = value or ((input[at+i].toLong() and 255L) shl (8*i))
        return value
    }

    private fun mix(v: LongArray, a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
        v[a] += v[b] + x
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
        v[c] += v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
        v[a] += v[b] + y
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
        v[c] += v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
    }

    fun blake2f(input: ByteArray, rounds: Long): ByteArray {
        val v = LongArray(16)
        val m = LongArray(16) { leLong(input, 68 + it*8) }
        for (i in 0 until 8) {
            v[i] = leLong(input, 4 + i*8)
            v[8+i] = iv[i]
        }
        v[12] = v[12] xor leLong(input, 196)
        v[13] = v[13] xor leLong(input, 204)
        if (input[212] == 1.toByte()) v[14] = v[14].inv()
        var step = 0L
        var s = 0
        while (step < rounds) {
            for (j in 0 until 4) mix(v, j, 4+j, 8+j, 12+j, m[sigma[s+2*j]], m[sigma[s+2*j+1]])
            for (j in 0 until 4) mix(v, j, 4+(j+1)%4, 8+(j+2)%4, 12+(j+3)%4, m[sigma[s+8+2*j]], m[sigma[s+9+2*j]])
            s += 16
            if (s == 160) s = 0
            step++
        }
        val out = ByteArray(64)
        for (i in 0 until 8) {
            val word = leLong(input, 4 + i*8) xor v[i] xor v[i+8]
            for (j in 0 until 8) out[8*i+j] = (word ushr (8*j)).toByte()
        }
        return out
    }
}
