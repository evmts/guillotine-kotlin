package evm

import java.math.BigInteger

private const val M32 = 0xffff_ffffL

/**
 * Thread-confined scratch for field and curve arithmetic. Elements are runs of
 * 32-bit limbs (one per Long, least significant first) addressed by offset.
 */
internal class Arena {
    @JvmField var m = LongArray(1 shl 15)
    @JvmField var sp = 0
    @JvmField val naf = ByteArray(1536)
    @JvmField val keccak = Keccak()
    @JvmField val bytes = ByteArray(64)

    fun take(count: Int): Int {
        val at = sp
        sp = at + count
        return at
    }

    /** Grow before a computation starts. Offsets stay valid, array references do not. */
    fun reserve(count: Int) {
        if (sp + count > m.size) m = m.copyOf(maxOf(sp + count, m.size * 2))
    }

    companion object {
        private val local = object : ThreadLocal<Arena>() {
            override fun initialValue() = Arena()
        }

        /** Entry points only: resets the bump pointer. */
        fun get(): Arena {
            val arena = local.get()!!
            arena.sp = 0
            return arena
        }
    }
}

internal fun limbsOf(value: BigInteger, count: Int, bits: Int = 32): LongArray =
    LongArray(count) { value.shiftRight(bits * it).toLong() and ((1L shl bits) - 1) }

/** A 256-bit big-endian scalar, zero-extended past the end of [b], as eight 32-bit limbs. */
internal fun readScalar(s: Arena, r: Int, b: ByteArray, at: Int) {
    val m = s.m
    for (i in 0 until 8) {
        var x = 0L
        for (j in 0..3) {
            val index = at + 31 - (4 * i + j)
            if (index < b.size) x = x or ((b[index].toLong() and 255L) shl (8 * j))
        }
        m[r + i] = x
    }
}

/** Field elements occupy [w] limbs and are always fully reduced. */
internal abstract class Field(@JvmField val w: Int) {
    abstract fun mul(s: Arena, r: Int, a: Int, b: Int)
    abstract fun sqr(s: Arena, r: Int, a: Int)
    abstract fun add(s: Arena, r: Int, a: Int, b: Int)
    abstract fun sub(s: Arena, r: Int, a: Int, b: Int)
    abstract fun neg(s: Arena, r: Int, a: Int)
    abstract fun inv(s: Arena, r: Int, a: Int)
    abstract fun sqrt(s: Arena, r: Int, a: Int): Boolean
    abstract fun sgn0(s: Arena, a: Int): Boolean
    abstract fun one(s: Arena, r: Int)

    fun dbl(s: Arena, r: Int, a: Int) = add(s, r, a, a)

    fun isZero(s: Arena, a: Int): Boolean {
        val m = s.m
        var acc = 0L
        for (i in 0 until w) acc = acc or m[a + i]
        return acc == 0L
    }

    fun eq(s: Arena, a: Int, b: Int): Boolean {
        val m = s.m
        var acc = 0L
        for (i in 0 until w) acc = acc or (m[a + i] xor m[b + i])
        return acc == 0L
    }

    fun copy(s: Arena, r: Int, a: Int) {
        if (r == a) return
        val m = s.m
        for (i in 0 until w) m[r + i] = m[a + i]
    }

    fun zero(s: Arena, r: Int) {
        val m = s.m
        for (i in 0 until w) m[r + i] = 0L
    }

    fun load(s: Arena, r: Int, constant: LongArray) {
        val m = s.m
        for (i in 0 until w) m[r + i] = constant[i]
    }

    fun load(s: Arena, r: Int, table: LongArray, at: Int) {
        val m = s.m
        for (i in 0 until w) m[r + i] = table[at + i]
    }

    fun mulConst(s: Arena, r: Int, a: Int, constant: LongArray) {
        val t = s.take(w)
        load(s, t, constant)
        mul(s, r, a, t)
        s.sp = t
    }

    fun mulTable(s: Arena, r: Int, a: Int, table: LongArray, at: Int) {
        val t = s.take(w)
        load(s, t, table, at)
        mul(s, r, a, t)
        s.sp = t
    }

    /** Setup-time exponentiation. */
    fun powBig(s: Arena, r: Int, a: Int, e: BigInteger) {
        val t = s.take(2 * w)
        copy(s, t, a)
        one(s, t + w)
        for (bit in e.bitLength() - 1 downTo 0) {
            sqr(s, t + w, t + w)
            if (e.testBit(bit)) mul(s, t + w, t + w, t)
        }
        copy(s, r, t + w)
        s.sp = t
    }

    fun snapshot(s: Arena, a: Int): LongArray = s.m.copyOfRange(a, a + w)
}

/**
 * Prime field in Montgomery form. [bits] selects the limb layout: 32 keeps
 * saturated limbs with an interleaved carry chain, 29 and 28 keep headroom so
 * a whole product column accumulates in one Long before its carry.
 */
internal class Fp(@JvmField val modulus: BigInteger, @JvmField val bits: Int = defaultBits(modulus)) :
    Field((modulus.bitLength() + bits - 1) / bits) {
    private val n = w
    private val mask = (1L shl bits) - 1
    private val p = limbsOf(modulus, n, bits)
    private val p0 = p[0]; private val p1 = p[1]; private val p2 = p[2]; private val p3 = p[3]
    private val p4 = p[4]; private val p5 = p[5]; private val p6 = p[6]; private val p7 = p[7]
    private val p8 = if (n > 8) p[8] else 0L
    private val p9 = if (n > 9) p[9] else 0L
    private val p10 = if (n > 10) p[10] else 0L
    private val p11 = if (n > 11) p[11] else 0L
    private val k = BigInteger.ONE.shiftLeft(bits).subtract(modulus.modInverse(BigInteger.ONE.shiftLeft(bits))).toLong() and mask
    private val radix = BigInteger.ONE.shiftLeft(bits * n)
    private val oneM = limbsOf(radix.mod(modulus), n, bits)
    private val r2 = limbsOf(radix.multiply(radix).mod(modulus), n, bits)
    private val r3 = limbsOf(radix.pow(3).mod(modulus), n, bits)
    private val halfModulus = limbsOf(modulus.shiftRight(1), n, bits)
    /** Limbs of a canonical value as a 32-bit scalar. */
    @JvmField val scalarLimbs = (modulus.bitLength() + 31) / 32
    private val inverseExponent = limbsOf(modulus.subtract(BigInteger.valueOf(2)), scalarLimbs)
    private val rootExponent = limbsOf(modulus.add(BigInteger.ONE).shiftRight(2), scalarLimbs)
    // Signed 30-bit limbs for the divstep inversion.
    private val wide = (modulus.bitLength() + 2 + 29) / 30
    private val p30 = limbsOf(modulus, wide, 30)
    private val pInverse30 = modulus.modInverse(BigInteger.ONE.shiftLeft(30)).toLong()
    private val kernel = when {
        bits == 32 && n == 8 -> 0
        bits == 32 && n == 12 -> 1
        bits == 29 && n == 9 -> 2
        bits == 28 && n == 14 -> 3
        else -> throw IllegalArgumentException("unsupported field layout")
    }

    fun constant(value: BigInteger): LongArray = limbsOf(value.mod(modulus).multiply(radix).mod(modulus), n, bits)

    override fun mul(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        when (kernel) {
            0 -> mul8(m, r, a, b)
            1 -> mul12(m, r, a, b)
            2 -> mul9x29(m, r, a, b)
            else -> mul14x28(m, r, a, b)
        }
    }

    override fun sqr(s: Arena, r: Int, a: Int) {
        val m = s.m
        when (kernel) {
            0 -> mul8(m, r, a, a)
            1 -> mul12(m, r, a, a)
            2 -> sqr9x29(m, r, a)
            else -> sqr14x28(m, r, a)
        }
    }

    override fun one(s: Arena, r: Int) = load(s, r, oneM)

    private fun atLeastModulus(m: LongArray, r: Int): Boolean {
        for (i in n - 1 downTo 0) {
            val x = m[r + i]
            val y = p[i]
            if (x != y) return x > y
        }
        return true
    }

    private fun subtractModulus(m: LongArray, r: Int) {
        var borrow = 0L
        for (i in 0 until n) {
            val x = m[r + i] - p[i] - borrow
            m[r + i] = x and mask
            borrow = x ushr 63
        }
    }

    override fun add(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        if (kernel == 2) return add9x29(m, r, a, b)
        if (kernel == 3) return add14x28(m, r, a, b)
        val shift = bits
        var carry = 0L
        for (i in 0 until n) {
            val x = m[a + i] + m[b + i] + carry
            m[r + i] = x and mask
            carry = x ushr shift
        }
        if (carry != 0L || atLeastModulus(m, r)) subtractModulus(m, r)
    }

    override fun sub(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        if (kernel == 2) return sub9x29(m, r, a, b)
        if (kernel == 3) return sub14x28(m, r, a, b)
        var borrow = 0L
        for (i in 0 until n) {
            val x = m[a + i] - m[b + i] - borrow
            m[r + i] = x and mask
            borrow = x ushr 63
        }
        if (borrow != 0L) {
            val shift = bits
            var carry = 0L
            for (i in 0 until n) {
                val x = m[r + i] + p[i] + carry
                m[r + i] = x and mask
                carry = x ushr shift
            }
        }
    }

    override fun neg(s: Arena, r: Int, a: Int) {
        if (isZero(s, a)) {
            zero(s, r)
            return
        }
        val m = s.m
        var borrow = 0L
        for (i in 0 until n) {
            val x = p[i] - m[a + i] - borrow
            m[r + i] = x and mask
            borrow = x ushr 63
        }
    }

    /** Fixed four-bit windows over a public exponent of 32-bit limbs. */
    private fun pow(s: Arena, r: Int, a: Int, e: LongArray) {
        val t = s.take(17 * n)
        val acc = t + 16 * n
        one(s, t)
        copy(s, t + n, a)
        for (i in 2..15) mul(s, t + i * n, t + (i - 1) * n, t + n)
        one(s, acc)
        var started = false
        for (i in 8 * e.size - 1 downTo 0) {
            if (started) {
                sqr(s, acc, acc); sqr(s, acc, acc); sqr(s, acc, acc); sqr(s, acc, acc)
            }
            val digit = ((e[i ushr 3] ushr (4 * (i and 7))) and 15L).toInt()
            if (digit != 0) {
                mul(s, acc, acc, t + digit * n)
                started = true
            }
        }
        copy(s, r, acc)
        s.sp = t
    }

    /** Fermat inversion, kept as the reference for [inv]. */
    fun invFermat(s: Arena, r: Int, a: Int) = pow(s, r, a, inverseExponent)

    /**
     * Variable-time Bernstein-Yang divsteps in batches of 30 on signed 30-bit
     * limbs, so every transition-matrix product fits a Long. Zero maps to zero.
     */
    override fun inv(s: Arena, r: Int, a: Int) {
        val count = wide
        val t = s.take(4 * count + 2 * n)
        val m = s.m
        val d = t
        val e = t + count
        val f = t + 2 * count
        val g = t + 3 * count
        repack(m, a, bits, n, g, 30, count)
        for (i in 0 until count) {
            m[d + i] = 0L
            m[e + i] = 0L
            m[f + i] = p30[i]
        }
        m[e] = 1L
        var eta = -1L
        while (true) {
            var u = 1L
            var v = 0L
            var q = 0L
            var rr = 1L
            var f0 = m[f]
            var g0 = m[g]
            for (step in 0 until 30) {
                if (g0 and 1L != 0L) {
                    if (eta < 0) {
                        eta = -eta
                        val tf = f0; f0 = g0; g0 = -tf
                        val tu = u; u = q; q = -tu
                        val tv = v; v = rr; rr = -tv
                    }
                    g0 += f0
                    q += u
                    rr += v
                }
                g0 = g0 shr 1
                u = u shl 1
                v = v shl 1
                eta--
            }
            val sd = m[d + count - 1] shr 63
            val se = m[e + count - 1] shr 63
            var md = (u and sd) + (v and se)
            var me = (q and sd) + (rr and se)
            var cd = u * m[d] + v * m[e]
            var ce = q * m[d] + rr * m[e]
            md -= (pInverse30 * cd + md) and MASK30
            me -= (pInverse30 * ce + me) and MASK30
            cd = (cd + p30[0] * md) shr 30
            ce = (ce + p30[0] * me) shr 30
            var cf = (u * m[f] + v * m[g]) shr 30
            var cg = (q * m[f] + rr * m[g]) shr 30
            var rest = 0L
            for (i in 1 until count) {
                val di = m[d + i]
                val ei = m[e + i]
                val pi = p30[i]
                cd += u * di + v * ei + pi * md
                ce += q * di + rr * ei + pi * me
                m[d + i - 1] = cd and MASK30
                m[e + i - 1] = ce and MASK30
                cd = cd shr 30
                ce = ce shr 30
                val fi = m[f + i]
                val gi = m[g + i]
                cf += u * fi + v * gi
                cg += q * fi + rr * gi
                m[f + i - 1] = cf and MASK30
                val low = cg and MASK30
                m[g + i - 1] = low
                rest = rest or low
                cf = cf shr 30
                cg = cg shr 30
            }
            m[d + count - 1] = cd
            m[e + count - 1] = ce
            m[f + count - 1] = cf
            m[g + count - 1] = cg
            if (rest or cg == 0L) break
        }
        // f is 1 or -1 for a unit; d carries the matching sign.
        val negative = m[f + count - 1] < 0
        var carry = 0L
        for (i in 0 until count - 1) {
            val x = (if (negative) -m[d + i] else m[d + i]) + carry
            m[d + i] = x and MASK30
            carry = x shr 30
        }
        m[d + count - 1] = (if (negative) -m[d + count - 1] else m[d + count - 1]) + carry
        while (m[d + count - 1] < 0) {
            carry = 0L
            for (i in 0 until count - 1) {
                val x = m[d + i] + p30[i] + carry
                m[d + i] = x and MASK30
                carry = x shr 30
            }
            m[d + count - 1] += p30[count - 1] + carry
        }
        while (true) {
            var larger = true
            for (i in count - 1 downTo 0) {
                val x = m[d + i]
                val y = p30[i]
                if (x != y) {
                    larger = x > y
                    break
                }
            }
            if (!larger) break
            var borrow = 0L
            for (i in 0 until count) {
                val x = m[d + i] - p30[i] - borrow
                m[d + i] = x and MASK30
                borrow = x ushr 63
            }
        }
        val out = t + 4 * count
        repack(m, d, 30, count, out, bits, n)
        load(s, out + n, r3)
        mul(s, r, out, out + n)
        s.sp = t
    }

    /** a^((p+1)/4), a square root whenever one exists (p = 3 mod 4). */
    fun rootCandidate(s: Arena, r: Int, a: Int) = pow(s, r, a, rootExponent)

    override fun sqrt(s: Arena, r: Int, a: Int): Boolean {
        val t = s.take(2 * n)
        rootCandidate(s, t, a)
        sqr(s, t + n, t)
        val ok = eq(s, t + n, a)
        if (ok) copy(s, r, t)
        s.sp = t
        return ok
    }

    /** Leaves Montgomery form: r receives the canonical integer limbs. */
    fun raw(s: Arena, r: Int, a: Int) {
        val t = s.take(n)
        zero(s, t)
        s.m[t] = 1L
        mul(s, r, a, t)
        s.sp = t
    }

    /** The canonical integer as [scalarLimbs] 32-bit limbs. */
    fun scalar(s: Arena, r: Int, a: Int) {
        val t = s.take(n)
        raw(s, t, a)
        repack(s.m, t, bits, n, r, 32, scalarLimbs)
        s.sp = t
    }

    fun toMont(s: Arena, r: Int) = mulConst(s, r, r, r2)

    override fun sgn0(s: Arena, a: Int): Boolean {
        val t = s.take(n)
        raw(s, t, a)
        val odd = s.m[t] and 1L != 0L
        s.sp = t
        return odd
    }

    /** True when the canonical value exceeds (p-1)/2. */
    fun largest(s: Arena, a: Int): Boolean {
        val t = s.take(n)
        raw(s, t, a)
        val m = s.m
        var result = false
        for (i in n - 1 downTo 0) {
            val x = m[t + i]
            val y = halfModulus[i]
            if (x != y) {
                result = x > y
                break
            }
        }
        s.sp = t
        return result
    }

    /** Big-endian bytes, zero-extended past the end of [b], as raw limbs. */
    fun readRaw(s: Arena, r: Int, b: ByteArray, at: Int, len: Int) {
        val m = s.m
        for (i in 0 until n) m[r + i] = 0L
        val shift = bits
        for (j in 0 until len) {
            val index = at + len - 1 - j
            if (index >= b.size) continue
            val byte = b[index].toLong() and 255L
            val position = 8 * j
            val limb = position / shift
            val offset = position - limb * shift
            m[r + limb] = m[r + limb] or ((byte shl offset) and mask)
            if (offset + 8 > shift) m[r + limb + 1] = m[r + limb + 1] or (byte ushr (shift - offset))
        }
    }

    /** Reads a canonical element into Montgomery form. False when the value is not below p. */
    fun read(s: Arena, r: Int, b: ByteArray, at: Int, len: Int): Boolean {
        readRaw(s, r, b, at, len)
        if (atLeastModulus(s.m, r)) return false
        toMont(s, r)
        return true
    }

    /** Reads a value below 2p and reduces it. */
    fun readReduced(s: Arena, r: Int, b: ByteArray, at: Int, len: Int) {
        readRaw(s, r, b, at, len)
        if (atLeastModulus(s.m, r)) subtractModulus(s.m, r)
        toMont(s, r)
    }

    /** Reduces raw limbs below 2p in place. */
    fun reduceRaw(s: Arena, r: Int) {
        if (atLeastModulus(s.m, r)) subtractModulus(s.m, r)
    }

    /** Writes the canonical value big-endian into the last bytes of out[at, at+len). */
    fun write(s: Arena, a: Int, out: ByteArray, at: Int, len: Int) {
        val t = s.take(n)
        raw(s, t, a)
        val m = s.m
        val shift = bits
        val count = minOf(len, (shift * n + 7) / 8)
        for (j in 0 until count) {
            val position = 8 * j
            val limb = position / shift
            val offset = position - limb * shift
            var x = m[t + limb] ushr offset
            if (offset + 8 > shift && limb + 1 < n) x = x or (m[t + limb + 1] shl (shift - offset))
            out[at + len - 1 - j] = x.toByte()
        }
        s.sp = t
    }

    private fun mul8(m: LongArray, r: Int, a: Int, b: Int) {
        val a0 = m[a + 0]
        val a1 = m[a + 1]
        val a2 = m[a + 2]
        val a3 = m[a + 3]
        val a4 = m[a + 4]
        val a5 = m[a + 5]
        val a6 = m[a + 6]
        val a7 = m[a + 7]
        val p0 = this.p0
        val p1 = this.p1
        val p2 = this.p2
        val p3 = this.p3
        val p4 = this.p4
        val p5 = this.p5
        val p6 = this.p6
        val p7 = this.p7
        val k = this.k
        var t0 = 0L; var t1 = 0L; var t2 = 0L; var t3 = 0L; var t4 = 0L; var t5 = 0L; var t6 = 0L; var t7 = 0L; var t8 = 0L
        var i = 0
        while (i < 8) {
            val bi = m[b + i]
            var x = t0 + a0 * bi
            var c = x ushr 32
            val q = ((x and M32) * k) and M32
            var y = (x and M32) + q * p0
            var d = y ushr 32
            x = t1 + a1 * bi + c; c = x ushr 32; y = (x and M32) + q * p1 + d; t0 = y and M32; d = y ushr 32
            x = t2 + a2 * bi + c; c = x ushr 32; y = (x and M32) + q * p2 + d; t1 = y and M32; d = y ushr 32
            x = t3 + a3 * bi + c; c = x ushr 32; y = (x and M32) + q * p3 + d; t2 = y and M32; d = y ushr 32
            x = t4 + a4 * bi + c; c = x ushr 32; y = (x and M32) + q * p4 + d; t3 = y and M32; d = y ushr 32
            x = t5 + a5 * bi + c; c = x ushr 32; y = (x and M32) + q * p5 + d; t4 = y and M32; d = y ushr 32
            x = t6 + a6 * bi + c; c = x ushr 32; y = (x and M32) + q * p6 + d; t5 = y and M32; d = y ushr 32
            x = t7 + a7 * bi + c; c = x ushr 32; y = (x and M32) + q * p7 + d; t6 = y and M32; d = y ushr 32
            x = t8 + c + d; t7 = x and M32; t8 = x ushr 32
            i++
        }
        var z = t0 - p0; val u0 = z and M32; var w = z ushr 63
        z = t1 - p1 - w; val u1 = z and M32; w = z ushr 63
        z = t2 - p2 - w; val u2 = z and M32; w = z ushr 63
        z = t3 - p3 - w; val u3 = z and M32; w = z ushr 63
        z = t4 - p4 - w; val u4 = z and M32; w = z ushr 63
        z = t5 - p5 - w; val u5 = z and M32; w = z ushr 63
        z = t6 - p6 - w; val u6 = z and M32; w = z ushr 63
        z = t7 - p7 - w; val u7 = z and M32; w = z ushr 63
        if (t8 >= w) {
            m[r] = u0; m[r + 1] = u1; m[r + 2] = u2; m[r + 3] = u3; m[r + 4] = u4; m[r + 5] = u5; m[r + 6] = u6; m[r + 7] = u7
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7
        }
    }

    private fun mul12(m: LongArray, r: Int, a: Int, b: Int) {
        val a0 = m[a + 0]
        val a1 = m[a + 1]
        val a2 = m[a + 2]
        val a3 = m[a + 3]
        val a4 = m[a + 4]
        val a5 = m[a + 5]
        val a6 = m[a + 6]
        val a7 = m[a + 7]
        val a8 = m[a + 8]
        val a9 = m[a + 9]
        val a10 = m[a + 10]
        val a11 = m[a + 11]
        val p0 = this.p0
        val p1 = this.p1
        val p2 = this.p2
        val p3 = this.p3
        val p4 = this.p4
        val p5 = this.p5
        val p6 = this.p6
        val p7 = this.p7
        val p8 = this.p8
        val p9 = this.p9
        val p10 = this.p10
        val p11 = this.p11
        val k = this.k
        var t0 = 0L; var t1 = 0L; var t2 = 0L; var t3 = 0L; var t4 = 0L; var t5 = 0L; var t6 = 0L; var t7 = 0L; var t8 = 0L; var t9 = 0L; var t10 = 0L; var t11 = 0L; var t12 = 0L
        var i = 0
        while (i < 12) {
            val bi = m[b + i]
            var x = t0 + a0 * bi
            var c = x ushr 32
            val q = ((x and M32) * k) and M32
            var y = (x and M32) + q * p0
            var d = y ushr 32
            x = t1 + a1 * bi + c; c = x ushr 32; y = (x and M32) + q * p1 + d; t0 = y and M32; d = y ushr 32
            x = t2 + a2 * bi + c; c = x ushr 32; y = (x and M32) + q * p2 + d; t1 = y and M32; d = y ushr 32
            x = t3 + a3 * bi + c; c = x ushr 32; y = (x and M32) + q * p3 + d; t2 = y and M32; d = y ushr 32
            x = t4 + a4 * bi + c; c = x ushr 32; y = (x and M32) + q * p4 + d; t3 = y and M32; d = y ushr 32
            x = t5 + a5 * bi + c; c = x ushr 32; y = (x and M32) + q * p5 + d; t4 = y and M32; d = y ushr 32
            x = t6 + a6 * bi + c; c = x ushr 32; y = (x and M32) + q * p6 + d; t5 = y and M32; d = y ushr 32
            x = t7 + a7 * bi + c; c = x ushr 32; y = (x and M32) + q * p7 + d; t6 = y and M32; d = y ushr 32
            x = t8 + a8 * bi + c; c = x ushr 32; y = (x and M32) + q * p8 + d; t7 = y and M32; d = y ushr 32
            x = t9 + a9 * bi + c; c = x ushr 32; y = (x and M32) + q * p9 + d; t8 = y and M32; d = y ushr 32
            x = t10 + a10 * bi + c; c = x ushr 32; y = (x and M32) + q * p10 + d; t9 = y and M32; d = y ushr 32
            x = t11 + a11 * bi + c; c = x ushr 32; y = (x and M32) + q * p11 + d; t10 = y and M32; d = y ushr 32
            x = t12 + c + d; t11 = x and M32; t12 = x ushr 32
            i++
        }
        var z = t0 - p0; val u0 = z and M32; var w = z ushr 63
        z = t1 - p1 - w; val u1 = z and M32; w = z ushr 63
        z = t2 - p2 - w; val u2 = z and M32; w = z ushr 63
        z = t3 - p3 - w; val u3 = z and M32; w = z ushr 63
        z = t4 - p4 - w; val u4 = z and M32; w = z ushr 63
        z = t5 - p5 - w; val u5 = z and M32; w = z ushr 63
        z = t6 - p6 - w; val u6 = z and M32; w = z ushr 63
        z = t7 - p7 - w; val u7 = z and M32; w = z ushr 63
        z = t8 - p8 - w; val u8 = z and M32; w = z ushr 63
        z = t9 - p9 - w; val u9 = z and M32; w = z ushr 63
        z = t10 - p10 - w; val u10 = z and M32; w = z ushr 63
        z = t11 - p11 - w; val u11 = z and M32; w = z ushr 63
        if (t12 >= w) {
            m[r] = u0; m[r + 1] = u1; m[r + 2] = u2; m[r + 3] = u3; m[r + 4] = u4; m[r + 5] = u5; m[r + 6] = u6; m[r + 7] = u7; m[r + 8] = u8; m[r + 9] = u9; m[r + 10] = u10; m[r + 11] = u11
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8; m[r + 9] = t9; m[r + 10] = t10; m[r + 11] = t11
        }
    }

    private fun mul9x29(m: LongArray, r: Int, a: Int, b: Int) {
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        val b0 = m[b + 0]; val b1 = m[b + 1]; val b2 = m[b + 2]; val b3 = m[b + 3]; val b4 = m[b + 4]; val b5 = m[b + 5]; val b6 = m[b + 6]; val b7 = m[b + 7]; val b8 = m[b + 8]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]
        val k = this.k
        var acc = 0L
        acc += a0 * b0
        val q0 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q0 * p0) ushr 29
        acc += a0 * b1 + a1 * b0 + q0 * p1
        val q1 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q1 * p0) ushr 29
        acc += a0 * b2 + a1 * b1 + a2 * b0 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q2 * p0) ushr 29
        acc += a0 * b3 + a1 * b2 + a2 * b1 + a3 * b0 + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q3 * p0) ushr 29
        acc += a0 * b4 + a1 * b3 + a2 * b2 + a3 * b1 + a4 * b0 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q4 * p0) ushr 29
        acc += a0 * b5 + a1 * b4 + a2 * b3 + a3 * b2 + a4 * b1 + a5 * b0 + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q5 * p0) ushr 29
        acc += a0 * b6 + a1 * b5 + a2 * b4 + a3 * b3 + a4 * b2 + a5 * b1 + a6 * b0 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q6 * p0) ushr 29
        acc += a0 * b7 + a1 * b6 + a2 * b5 + a3 * b4 + a4 * b3 + a5 * b2 + a6 * b1 + a7 * b0 + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q7 * p0) ushr 29
        acc += a0 * b8 + a1 * b7 + a2 * b6 + a3 * b5 + a4 * b4 + a5 * b3 + a6 * b2 + a7 * b1 + a8 * b0 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q8 * p0) ushr 29
        acc += a1 * b8 + a2 * b7 + a3 * b6 + a4 * b5 + a5 * b4 + a6 * b3 + a7 * b2 + a8 * b1 + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += a2 * b8 + a3 * b7 + a4 * b6 + a5 * b5 + a6 * b4 + a7 * b3 + a8 * b2 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += a3 * b8 + a4 * b7 + a5 * b6 + a6 * b5 + a7 * b4 + a8 * b3 + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += a4 * b8 + a5 * b7 + a6 * b6 + a7 * b5 + a8 * b4 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += a5 * b8 + a6 * b7 + a7 * b6 + a8 * b5 + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += a6 * b8 + a7 * b7 + a8 * b6 + q6 * p8 + q7 * p7 + q8 * p6
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += a7 * b8 + a8 * b7 + q7 * p8 + q8 * p7
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * b8 + q8 * p8
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - p0; val d0 = y and MASK29
        y = t1 - p1 + (y shr 63); val d1 = y and MASK29
        y = t2 - p2 + (y shr 63); val d2 = y and MASK29
        y = t3 - p3 + (y shr 63); val d3 = y and MASK29
        y = t4 - p4 + (y shr 63); val d4 = y and MASK29
        y = t5 - p5 + (y shr 63); val d5 = y and MASK29
        y = t6 - p6 + (y shr 63); val d6 = y and MASK29
        y = t7 - p7 + (y shr 63); val d7 = y and MASK29
        y = t8 - p8 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }

    private fun sqr9x29(m: LongArray, r: Int, a: Int) {
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]
        val k = this.k
        var acc = 0L
        acc += a0 * a0
        val q0 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q0 * p0) ushr 29
        acc += ((a0 * a1) shl 1) + q0 * p1
        val q1 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q1 * p0) ushr 29
        acc += ((a0 * a2) shl 1) + a1 * a1 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q2 * p0) ushr 29
        acc += ((a0 * a3 + a1 * a2) shl 1) + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q3 * p0) ushr 29
        acc += ((a0 * a4 + a1 * a3) shl 1) + a2 * a2 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q4 * p0) ushr 29
        acc += ((a0 * a5 + a1 * a4 + a2 * a3) shl 1) + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q5 * p0) ushr 29
        acc += ((a0 * a6 + a1 * a5 + a2 * a4) shl 1) + a3 * a3 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q6 * p0) ushr 29
        acc += ((a0 * a7 + a1 * a6 + a2 * a5 + a3 * a4) shl 1) + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q7 * p0) ushr 29
        acc += ((a0 * a8 + a1 * a7 + a2 * a6 + a3 * a5) shl 1) + a4 * a4 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK29) * k) and MASK29
        acc = (acc + q8 * p0) ushr 29
        acc += ((a1 * a8 + a2 * a7 + a3 * a6 + a4 * a5) shl 1) + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val t0 = acc and MASK29
        acc = acc ushr 29
        acc += ((a2 * a8 + a3 * a7 + a4 * a6) shl 1) + a5 * a5 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2
        val t1 = acc and MASK29
        acc = acc ushr 29
        acc += ((a3 * a8 + a4 * a7 + a5 * a6) shl 1) + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3
        val t2 = acc and MASK29
        acc = acc ushr 29
        acc += ((a4 * a8 + a5 * a7) shl 1) + a6 * a6 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4
        val t3 = acc and MASK29
        acc = acc ushr 29
        acc += ((a5 * a8 + a6 * a7) shl 1) + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5
        val t4 = acc and MASK29
        acc = acc ushr 29
        acc += ((a6 * a8) shl 1) + a7 * a7 + q6 * p8 + q7 * p7 + q8 * p6
        val t5 = acc and MASK29
        acc = acc ushr 29
        acc += ((a7 * a8) shl 1) + q7 * p8 + q8 * p7
        val t6 = acc and MASK29
        acc = acc ushr 29
        acc += a8 * a8 + q8 * p8
        val t7 = acc and MASK29
        acc = acc ushr 29
        val t8 = acc
        var y = t0 - p0; val d0 = y and MASK29
        y = t1 - p1 + (y shr 63); val d1 = y and MASK29
        y = t2 - p2 + (y shr 63); val d2 = y and MASK29
        y = t3 - p3 + (y shr 63); val d3 = y and MASK29
        y = t4 - p4 + (y shr 63); val d4 = y and MASK29
        y = t5 - p5 + (y shr 63); val d5 = y and MASK29
        y = t6 - p6 + (y shr 63); val d6 = y and MASK29
        y = t7 - p7 + (y shr 63); val d7 = y and MASK29
        y = t8 - p8 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8
        }
    }

    private fun mul14x28(m: LongArray, r: Int, a: Int, b: Int) {
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]; val a9 = m[a + 9]; val a10 = m[a + 10]; val a11 = m[a + 11]; val a12 = m[a + 12]; val a13 = m[a + 13]
        val b0 = m[b + 0]; val b1 = m[b + 1]; val b2 = m[b + 2]; val b3 = m[b + 3]; val b4 = m[b + 4]; val b5 = m[b + 5]; val b6 = m[b + 6]; val b7 = m[b + 7]; val b8 = m[b + 8]; val b9 = m[b + 9]; val b10 = m[b + 10]; val b11 = m[b + 11]; val b12 = m[b + 12]; val b13 = m[b + 13]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]; val p9 = p[9]; val p10 = p[10]; val p11 = p[11]; val p12 = p[12]; val p13 = p[13]
        val k = this.k
        var acc = 0L
        acc += a0 * b0
        val q0 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q0 * p0) ushr 28
        acc += a0 * b1 + a1 * b0 + q0 * p1
        val q1 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q1 * p0) ushr 28
        acc += a0 * b2 + a1 * b1 + a2 * b0 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q2 * p0) ushr 28
        acc += a0 * b3 + a1 * b2 + a2 * b1 + a3 * b0 + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q3 * p0) ushr 28
        acc += a0 * b4 + a1 * b3 + a2 * b2 + a3 * b1 + a4 * b0 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q4 * p0) ushr 28
        acc += a0 * b5 + a1 * b4 + a2 * b3 + a3 * b2 + a4 * b1 + a5 * b0 + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q5 * p0) ushr 28
        acc += a0 * b6 + a1 * b5 + a2 * b4 + a3 * b3 + a4 * b2 + a5 * b1 + a6 * b0 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q6 * p0) ushr 28
        acc += a0 * b7 + a1 * b6 + a2 * b5 + a3 * b4 + a4 * b3 + a5 * b2 + a6 * b1 + a7 * b0 + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q7 * p0) ushr 28
        acc += a0 * b8 + a1 * b7 + a2 * b6 + a3 * b5 + a4 * b4 + a5 * b3 + a6 * b2 + a7 * b1 + a8 * b0 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q8 * p0) ushr 28
        acc += a0 * b9 + a1 * b8 + a2 * b7 + a3 * b6 + a4 * b5 + a5 * b4 + a6 * b3 + a7 * b2 + a8 * b1 + a9 * b0 + q0 * p9 + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val q9 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q9 * p0) ushr 28
        acc += a0 * b10 + a1 * b9 + a2 * b8 + a3 * b7 + a4 * b6 + a5 * b5 + a6 * b4 + a7 * b3 + a8 * b2 + a9 * b1 + a10 * b0 + q0 * p10 + q1 * p9 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2 + q9 * p1
        val q10 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q10 * p0) ushr 28
        acc += a0 * b11 + a1 * b10 + a2 * b9 + a3 * b8 + a4 * b7 + a5 * b6 + a6 * b5 + a7 * b4 + a8 * b3 + a9 * b2 + a10 * b1 + a11 * b0 + q0 * p11 + q1 * p10 + q2 * p9 + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3 + q9 * p2 + q10 * p1
        val q11 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q11 * p0) ushr 28
        acc += a0 * b12 + a1 * b11 + a2 * b10 + a3 * b9 + a4 * b8 + a5 * b7 + a6 * b6 + a7 * b5 + a8 * b4 + a9 * b3 + a10 * b2 + a11 * b1 + a12 * b0 + q0 * p12 + q1 * p11 + q2 * p10 + q3 * p9 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4 + q9 * p3 + q10 * p2 + q11 * p1
        val q12 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q12 * p0) ushr 28
        acc += a0 * b13 + a1 * b12 + a2 * b11 + a3 * b10 + a4 * b9 + a5 * b8 + a6 * b7 + a7 * b6 + a8 * b5 + a9 * b4 + a10 * b3 + a11 * b2 + a12 * b1 + a13 * b0 + q0 * p13 + q1 * p12 + q2 * p11 + q3 * p10 + q4 * p9 + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5 + q9 * p4 + q10 * p3 + q11 * p2 + q12 * p1
        val q13 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q13 * p0) ushr 28
        acc += a1 * b13 + a2 * b12 + a3 * b11 + a4 * b10 + a5 * b9 + a6 * b8 + a7 * b7 + a8 * b6 + a9 * b5 + a10 * b4 + a11 * b3 + a12 * b2 + a13 * b1 + q1 * p13 + q2 * p12 + q3 * p11 + q4 * p10 + q5 * p9 + q6 * p8 + q7 * p7 + q8 * p6 + q9 * p5 + q10 * p4 + q11 * p3 + q12 * p2 + q13 * p1
        val t0 = acc and MASK28
        acc = acc ushr 28
        acc += a2 * b13 + a3 * b12 + a4 * b11 + a5 * b10 + a6 * b9 + a7 * b8 + a8 * b7 + a9 * b6 + a10 * b5 + a11 * b4 + a12 * b3 + a13 * b2 + q2 * p13 + q3 * p12 + q4 * p11 + q5 * p10 + q6 * p9 + q7 * p8 + q8 * p7 + q9 * p6 + q10 * p5 + q11 * p4 + q12 * p3 + q13 * p2
        val t1 = acc and MASK28
        acc = acc ushr 28
        acc += a3 * b13 + a4 * b12 + a5 * b11 + a6 * b10 + a7 * b9 + a8 * b8 + a9 * b7 + a10 * b6 + a11 * b5 + a12 * b4 + a13 * b3 + q3 * p13 + q4 * p12 + q5 * p11 + q6 * p10 + q7 * p9 + q8 * p8 + q9 * p7 + q10 * p6 + q11 * p5 + q12 * p4 + q13 * p3
        val t2 = acc and MASK28
        acc = acc ushr 28
        acc += a4 * b13 + a5 * b12 + a6 * b11 + a7 * b10 + a8 * b9 + a9 * b8 + a10 * b7 + a11 * b6 + a12 * b5 + a13 * b4 + q4 * p13 + q5 * p12 + q6 * p11 + q7 * p10 + q8 * p9 + q9 * p8 + q10 * p7 + q11 * p6 + q12 * p5 + q13 * p4
        val t3 = acc and MASK28
        acc = acc ushr 28
        acc += a5 * b13 + a6 * b12 + a7 * b11 + a8 * b10 + a9 * b9 + a10 * b8 + a11 * b7 + a12 * b6 + a13 * b5 + q5 * p13 + q6 * p12 + q7 * p11 + q8 * p10 + q9 * p9 + q10 * p8 + q11 * p7 + q12 * p6 + q13 * p5
        val t4 = acc and MASK28
        acc = acc ushr 28
        acc += a6 * b13 + a7 * b12 + a8 * b11 + a9 * b10 + a10 * b9 + a11 * b8 + a12 * b7 + a13 * b6 + q6 * p13 + q7 * p12 + q8 * p11 + q9 * p10 + q10 * p9 + q11 * p8 + q12 * p7 + q13 * p6
        val t5 = acc and MASK28
        acc = acc ushr 28
        acc += a7 * b13 + a8 * b12 + a9 * b11 + a10 * b10 + a11 * b9 + a12 * b8 + a13 * b7 + q7 * p13 + q8 * p12 + q9 * p11 + q10 * p10 + q11 * p9 + q12 * p8 + q13 * p7
        val t6 = acc and MASK28
        acc = acc ushr 28
        acc += a8 * b13 + a9 * b12 + a10 * b11 + a11 * b10 + a12 * b9 + a13 * b8 + q8 * p13 + q9 * p12 + q10 * p11 + q11 * p10 + q12 * p9 + q13 * p8
        val t7 = acc and MASK28
        acc = acc ushr 28
        acc += a9 * b13 + a10 * b12 + a11 * b11 + a12 * b10 + a13 * b9 + q9 * p13 + q10 * p12 + q11 * p11 + q12 * p10 + q13 * p9
        val t8 = acc and MASK28
        acc = acc ushr 28
        acc += a10 * b13 + a11 * b12 + a12 * b11 + a13 * b10 + q10 * p13 + q11 * p12 + q12 * p11 + q13 * p10
        val t9 = acc and MASK28
        acc = acc ushr 28
        acc += a11 * b13 + a12 * b12 + a13 * b11 + q11 * p13 + q12 * p12 + q13 * p11
        val t10 = acc and MASK28
        acc = acc ushr 28
        acc += a12 * b13 + a13 * b12 + q12 * p13 + q13 * p12
        val t11 = acc and MASK28
        acc = acc ushr 28
        acc += a13 * b13 + q13 * p13
        val t12 = acc and MASK28
        acc = acc ushr 28
        val t13 = acc
        var y = t0 - p0; val d0 = y and MASK28
        y = t1 - p1 + (y shr 63); val d1 = y and MASK28
        y = t2 - p2 + (y shr 63); val d2 = y and MASK28
        y = t3 - p3 + (y shr 63); val d3 = y and MASK28
        y = t4 - p4 + (y shr 63); val d4 = y and MASK28
        y = t5 - p5 + (y shr 63); val d5 = y and MASK28
        y = t6 - p6 + (y shr 63); val d6 = y and MASK28
        y = t7 - p7 + (y shr 63); val d7 = y and MASK28
        y = t8 - p8 + (y shr 63); val d8 = y and MASK28
        y = t9 - p9 + (y shr 63); val d9 = y and MASK28
        y = t10 - p10 + (y shr 63); val d10 = y and MASK28
        y = t11 - p11 + (y shr 63); val d11 = y and MASK28
        y = t12 - p12 + (y shr 63); val d12 = y and MASK28
        y = t13 - p13 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8; m[r + 9] = t9; m[r + 10] = t10; m[r + 11] = t11; m[r + 12] = t12; m[r + 13] = t13
        }
    }

    private fun sqr14x28(m: LongArray, r: Int, a: Int) {
        val a0 = m[a + 0]; val a1 = m[a + 1]; val a2 = m[a + 2]; val a3 = m[a + 3]; val a4 = m[a + 4]; val a5 = m[a + 5]; val a6 = m[a + 6]; val a7 = m[a + 7]; val a8 = m[a + 8]; val a9 = m[a + 9]; val a10 = m[a + 10]; val a11 = m[a + 11]; val a12 = m[a + 12]; val a13 = m[a + 13]
        val p = this.p
        val p0 = p[0]; val p1 = p[1]; val p2 = p[2]; val p3 = p[3]; val p4 = p[4]; val p5 = p[5]; val p6 = p[6]; val p7 = p[7]; val p8 = p[8]; val p9 = p[9]; val p10 = p[10]; val p11 = p[11]; val p12 = p[12]; val p13 = p[13]
        val k = this.k
        var acc = 0L
        acc += a0 * a0
        val q0 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q0 * p0) ushr 28
        acc += ((a0 * a1) shl 1) + q0 * p1
        val q1 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q1 * p0) ushr 28
        acc += ((a0 * a2) shl 1) + a1 * a1 + q0 * p2 + q1 * p1
        val q2 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q2 * p0) ushr 28
        acc += ((a0 * a3 + a1 * a2) shl 1) + q0 * p3 + q1 * p2 + q2 * p1
        val q3 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q3 * p0) ushr 28
        acc += ((a0 * a4 + a1 * a3) shl 1) + a2 * a2 + q0 * p4 + q1 * p3 + q2 * p2 + q3 * p1
        val q4 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q4 * p0) ushr 28
        acc += ((a0 * a5 + a1 * a4 + a2 * a3) shl 1) + q0 * p5 + q1 * p4 + q2 * p3 + q3 * p2 + q4 * p1
        val q5 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q5 * p0) ushr 28
        acc += ((a0 * a6 + a1 * a5 + a2 * a4) shl 1) + a3 * a3 + q0 * p6 + q1 * p5 + q2 * p4 + q3 * p3 + q4 * p2 + q5 * p1
        val q6 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q6 * p0) ushr 28
        acc += ((a0 * a7 + a1 * a6 + a2 * a5 + a3 * a4) shl 1) + q0 * p7 + q1 * p6 + q2 * p5 + q3 * p4 + q4 * p3 + q5 * p2 + q6 * p1
        val q7 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q7 * p0) ushr 28
        acc += ((a0 * a8 + a1 * a7 + a2 * a6 + a3 * a5) shl 1) + a4 * a4 + q0 * p8 + q1 * p7 + q2 * p6 + q3 * p5 + q4 * p4 + q5 * p3 + q6 * p2 + q7 * p1
        val q8 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q8 * p0) ushr 28
        acc += ((a0 * a9 + a1 * a8 + a2 * a7 + a3 * a6 + a4 * a5) shl 1) + q0 * p9 + q1 * p8 + q2 * p7 + q3 * p6 + q4 * p5 + q5 * p4 + q6 * p3 + q7 * p2 + q8 * p1
        val q9 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q9 * p0) ushr 28
        acc += ((a0 * a10 + a1 * a9 + a2 * a8 + a3 * a7 + a4 * a6) shl 1) + a5 * a5 + q0 * p10 + q1 * p9 + q2 * p8 + q3 * p7 + q4 * p6 + q5 * p5 + q6 * p4 + q7 * p3 + q8 * p2 + q9 * p1
        val q10 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q10 * p0) ushr 28
        acc += ((a0 * a11 + a1 * a10 + a2 * a9 + a3 * a8 + a4 * a7 + a5 * a6) shl 1) + q0 * p11 + q1 * p10 + q2 * p9 + q3 * p8 + q4 * p7 + q5 * p6 + q6 * p5 + q7 * p4 + q8 * p3 + q9 * p2 + q10 * p1
        val q11 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q11 * p0) ushr 28
        acc += ((a0 * a12 + a1 * a11 + a2 * a10 + a3 * a9 + a4 * a8 + a5 * a7) shl 1) + a6 * a6 + q0 * p12 + q1 * p11 + q2 * p10 + q3 * p9 + q4 * p8 + q5 * p7 + q6 * p6 + q7 * p5 + q8 * p4 + q9 * p3 + q10 * p2 + q11 * p1
        val q12 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q12 * p0) ushr 28
        acc += ((a0 * a13 + a1 * a12 + a2 * a11 + a3 * a10 + a4 * a9 + a5 * a8 + a6 * a7) shl 1) + q0 * p13 + q1 * p12 + q2 * p11 + q3 * p10 + q4 * p9 + q5 * p8 + q6 * p7 + q7 * p6 + q8 * p5 + q9 * p4 + q10 * p3 + q11 * p2 + q12 * p1
        val q13 = ((acc and MASK28) * k) and MASK28
        acc = (acc + q13 * p0) ushr 28
        acc += ((a1 * a13 + a2 * a12 + a3 * a11 + a4 * a10 + a5 * a9 + a6 * a8) shl 1) + a7 * a7 + q1 * p13 + q2 * p12 + q3 * p11 + q4 * p10 + q5 * p9 + q6 * p8 + q7 * p7 + q8 * p6 + q9 * p5 + q10 * p4 + q11 * p3 + q12 * p2 + q13 * p1
        val t0 = acc and MASK28
        acc = acc ushr 28
        acc += ((a2 * a13 + a3 * a12 + a4 * a11 + a5 * a10 + a6 * a9 + a7 * a8) shl 1) + q2 * p13 + q3 * p12 + q4 * p11 + q5 * p10 + q6 * p9 + q7 * p8 + q8 * p7 + q9 * p6 + q10 * p5 + q11 * p4 + q12 * p3 + q13 * p2
        val t1 = acc and MASK28
        acc = acc ushr 28
        acc += ((a3 * a13 + a4 * a12 + a5 * a11 + a6 * a10 + a7 * a9) shl 1) + a8 * a8 + q3 * p13 + q4 * p12 + q5 * p11 + q6 * p10 + q7 * p9 + q8 * p8 + q9 * p7 + q10 * p6 + q11 * p5 + q12 * p4 + q13 * p3
        val t2 = acc and MASK28
        acc = acc ushr 28
        acc += ((a4 * a13 + a5 * a12 + a6 * a11 + a7 * a10 + a8 * a9) shl 1) + q4 * p13 + q5 * p12 + q6 * p11 + q7 * p10 + q8 * p9 + q9 * p8 + q10 * p7 + q11 * p6 + q12 * p5 + q13 * p4
        val t3 = acc and MASK28
        acc = acc ushr 28
        acc += ((a5 * a13 + a6 * a12 + a7 * a11 + a8 * a10) shl 1) + a9 * a9 + q5 * p13 + q6 * p12 + q7 * p11 + q8 * p10 + q9 * p9 + q10 * p8 + q11 * p7 + q12 * p6 + q13 * p5
        val t4 = acc and MASK28
        acc = acc ushr 28
        acc += ((a6 * a13 + a7 * a12 + a8 * a11 + a9 * a10) shl 1) + q6 * p13 + q7 * p12 + q8 * p11 + q9 * p10 + q10 * p9 + q11 * p8 + q12 * p7 + q13 * p6
        val t5 = acc and MASK28
        acc = acc ushr 28
        acc += ((a7 * a13 + a8 * a12 + a9 * a11) shl 1) + a10 * a10 + q7 * p13 + q8 * p12 + q9 * p11 + q10 * p10 + q11 * p9 + q12 * p8 + q13 * p7
        val t6 = acc and MASK28
        acc = acc ushr 28
        acc += ((a8 * a13 + a9 * a12 + a10 * a11) shl 1) + q8 * p13 + q9 * p12 + q10 * p11 + q11 * p10 + q12 * p9 + q13 * p8
        val t7 = acc and MASK28
        acc = acc ushr 28
        acc += ((a9 * a13 + a10 * a12) shl 1) + a11 * a11 + q9 * p13 + q10 * p12 + q11 * p11 + q12 * p10 + q13 * p9
        val t8 = acc and MASK28
        acc = acc ushr 28
        acc += ((a10 * a13 + a11 * a12) shl 1) + q10 * p13 + q11 * p12 + q12 * p11 + q13 * p10
        val t9 = acc and MASK28
        acc = acc ushr 28
        acc += ((a11 * a13) shl 1) + a12 * a12 + q11 * p13 + q12 * p12 + q13 * p11
        val t10 = acc and MASK28
        acc = acc ushr 28
        acc += ((a12 * a13) shl 1) + q12 * p13 + q13 * p12
        val t11 = acc and MASK28
        acc = acc ushr 28
        acc += a13 * a13 + q13 * p13
        val t12 = acc and MASK28
        acc = acc ushr 28
        val t13 = acc
        var y = t0 - p0; val d0 = y and MASK28
        y = t1 - p1 + (y shr 63); val d1 = y and MASK28
        y = t2 - p2 + (y shr 63); val d2 = y and MASK28
        y = t3 - p3 + (y shr 63); val d3 = y and MASK28
        y = t4 - p4 + (y shr 63); val d4 = y and MASK28
        y = t5 - p5 + (y shr 63); val d5 = y and MASK28
        y = t6 - p6 + (y shr 63); val d6 = y and MASK28
        y = t7 - p7 + (y shr 63); val d7 = y and MASK28
        y = t8 - p8 + (y shr 63); val d8 = y and MASK28
        y = t9 - p9 + (y shr 63); val d9 = y and MASK28
        y = t10 - p10 + (y shr 63); val d10 = y and MASK28
        y = t11 - p11 + (y shr 63); val d11 = y and MASK28
        y = t12 - p12 + (y shr 63); val d12 = y and MASK28
        y = t13 - p13 + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = y
        } else {
            m[r] = t0; m[r + 1] = t1; m[r + 2] = t2; m[r + 3] = t3; m[r + 4] = t4; m[r + 5] = t5; m[r + 6] = t6; m[r + 7] = t7; m[r + 8] = t8; m[r + 9] = t9; m[r + 10] = t10; m[r + 11] = t11; m[r + 12] = t12; m[r + 13] = t13
        }
    }

    private fun add9x29(m: LongArray, r: Int, a: Int, b: Int) {
        val p = this.p
        var x = m[a] + m[b]; val s0 = x and MASK29
        x = (x ushr 29) + m[a + 1] + m[b + 1]; val s1 = x and MASK29
        x = (x ushr 29) + m[a + 2] + m[b + 2]; val s2 = x and MASK29
        x = (x ushr 29) + m[a + 3] + m[b + 3]; val s3 = x and MASK29
        x = (x ushr 29) + m[a + 4] + m[b + 4]; val s4 = x and MASK29
        x = (x ushr 29) + m[a + 5] + m[b + 5]; val s5 = x and MASK29
        x = (x ushr 29) + m[a + 6] + m[b + 6]; val s6 = x and MASK29
        x = (x ushr 29) + m[a + 7] + m[b + 7]; val s7 = x and MASK29
        val s8 = (x ushr 29) + m[a + 8] + m[b + 8]
        var y = s0 - p[0]; val d0 = y and MASK29
        y = s1 - p[1] + (y shr 63); val d1 = y and MASK29
        y = s2 - p[2] + (y shr 63); val d2 = y and MASK29
        y = s3 - p[3] + (y shr 63); val d3 = y and MASK29
        y = s4 - p[4] + (y shr 63); val d4 = y and MASK29
        y = s5 - p[5] + (y shr 63); val d5 = y and MASK29
        y = s6 - p[6] + (y shr 63); val d6 = y and MASK29
        y = s7 - p[7] + (y shr 63); val d7 = y and MASK29
        y = s8 - p[8] + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = y
        } else {
            m[r] = s0; m[r + 1] = s1; m[r + 2] = s2; m[r + 3] = s3; m[r + 4] = s4; m[r + 5] = s5; m[r + 6] = s6; m[r + 7] = s7; m[r + 8] = s8
        }
    }

    private fun sub9x29(m: LongArray, r: Int, a: Int, b: Int) {
        var x = m[a] - m[b]; val d0 = x and MASK29
        x = m[a + 1] - m[b + 1] + (x shr 63); val d1 = x and MASK29
        x = m[a + 2] - m[b + 2] + (x shr 63); val d2 = x and MASK29
        x = m[a + 3] - m[b + 3] + (x shr 63); val d3 = x and MASK29
        x = m[a + 4] - m[b + 4] + (x shr 63); val d4 = x and MASK29
        x = m[a + 5] - m[b + 5] + (x shr 63); val d5 = x and MASK29
        x = m[a + 6] - m[b + 6] + (x shr 63); val d6 = x and MASK29
        x = m[a + 7] - m[b + 7] + (x shr 63); val d7 = x and MASK29
        x = m[a + 8] - m[b + 8] + (x shr 63); val d8 = x and MASK29
        if (x < 0) {
            val p = this.p
            var y = d0 + p[0]; m[r] = y and MASK29
            y = (y ushr 29) + d1 + p[1]; m[r + 1] = y and MASK29
            y = (y ushr 29) + d2 + p[2]; m[r + 2] = y and MASK29
            y = (y ushr 29) + d3 + p[3]; m[r + 3] = y and MASK29
            y = (y ushr 29) + d4 + p[4]; m[r + 4] = y and MASK29
            y = (y ushr 29) + d5 + p[5]; m[r + 5] = y and MASK29
            y = (y ushr 29) + d6 + p[6]; m[r + 6] = y and MASK29
            y = (y ushr 29) + d7 + p[7]; m[r + 7] = y and MASK29
            y = (y ushr 29) + d8 + p[8]; m[r + 8] = y and MASK29
        } else {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8
        }
    }

    private fun add14x28(m: LongArray, r: Int, a: Int, b: Int) {
        val p = this.p
        var x = m[a] + m[b]; val s0 = x and MASK28
        x = (x ushr 28) + m[a + 1] + m[b + 1]; val s1 = x and MASK28
        x = (x ushr 28) + m[a + 2] + m[b + 2]; val s2 = x and MASK28
        x = (x ushr 28) + m[a + 3] + m[b + 3]; val s3 = x and MASK28
        x = (x ushr 28) + m[a + 4] + m[b + 4]; val s4 = x and MASK28
        x = (x ushr 28) + m[a + 5] + m[b + 5]; val s5 = x and MASK28
        x = (x ushr 28) + m[a + 6] + m[b + 6]; val s6 = x and MASK28
        x = (x ushr 28) + m[a + 7] + m[b + 7]; val s7 = x and MASK28
        x = (x ushr 28) + m[a + 8] + m[b + 8]; val s8 = x and MASK28
        x = (x ushr 28) + m[a + 9] + m[b + 9]; val s9 = x and MASK28
        x = (x ushr 28) + m[a + 10] + m[b + 10]; val s10 = x and MASK28
        x = (x ushr 28) + m[a + 11] + m[b + 11]; val s11 = x and MASK28
        x = (x ushr 28) + m[a + 12] + m[b + 12]; val s12 = x and MASK28
        val s13 = (x ushr 28) + m[a + 13] + m[b + 13]
        var y = s0 - p[0]; val d0 = y and MASK28
        y = s1 - p[1] + (y shr 63); val d1 = y and MASK28
        y = s2 - p[2] + (y shr 63); val d2 = y and MASK28
        y = s3 - p[3] + (y shr 63); val d3 = y and MASK28
        y = s4 - p[4] + (y shr 63); val d4 = y and MASK28
        y = s5 - p[5] + (y shr 63); val d5 = y and MASK28
        y = s6 - p[6] + (y shr 63); val d6 = y and MASK28
        y = s7 - p[7] + (y shr 63); val d7 = y and MASK28
        y = s8 - p[8] + (y shr 63); val d8 = y and MASK28
        y = s9 - p[9] + (y shr 63); val d9 = y and MASK28
        y = s10 - p[10] + (y shr 63); val d10 = y and MASK28
        y = s11 - p[11] + (y shr 63); val d11 = y and MASK28
        y = s12 - p[12] + (y shr 63); val d12 = y and MASK28
        y = s13 - p[13] + (y shr 63)
        if (y >= 0) {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = y
        } else {
            m[r] = s0; m[r + 1] = s1; m[r + 2] = s2; m[r + 3] = s3; m[r + 4] = s4; m[r + 5] = s5; m[r + 6] = s6; m[r + 7] = s7; m[r + 8] = s8; m[r + 9] = s9; m[r + 10] = s10; m[r + 11] = s11; m[r + 12] = s12; m[r + 13] = s13
        }
    }

    private fun sub14x28(m: LongArray, r: Int, a: Int, b: Int) {
        var x = m[a] - m[b]; val d0 = x and MASK28
        x = m[a + 1] - m[b + 1] + (x shr 63); val d1 = x and MASK28
        x = m[a + 2] - m[b + 2] + (x shr 63); val d2 = x and MASK28
        x = m[a + 3] - m[b + 3] + (x shr 63); val d3 = x and MASK28
        x = m[a + 4] - m[b + 4] + (x shr 63); val d4 = x and MASK28
        x = m[a + 5] - m[b + 5] + (x shr 63); val d5 = x and MASK28
        x = m[a + 6] - m[b + 6] + (x shr 63); val d6 = x and MASK28
        x = m[a + 7] - m[b + 7] + (x shr 63); val d7 = x and MASK28
        x = m[a + 8] - m[b + 8] + (x shr 63); val d8 = x and MASK28
        x = m[a + 9] - m[b + 9] + (x shr 63); val d9 = x and MASK28
        x = m[a + 10] - m[b + 10] + (x shr 63); val d10 = x and MASK28
        x = m[a + 11] - m[b + 11] + (x shr 63); val d11 = x and MASK28
        x = m[a + 12] - m[b + 12] + (x shr 63); val d12 = x and MASK28
        x = m[a + 13] - m[b + 13] + (x shr 63); val d13 = x and MASK28
        if (x < 0) {
            val p = this.p
            var y = d0 + p[0]; m[r] = y and MASK28
            y = (y ushr 28) + d1 + p[1]; m[r + 1] = y and MASK28
            y = (y ushr 28) + d2 + p[2]; m[r + 2] = y and MASK28
            y = (y ushr 28) + d3 + p[3]; m[r + 3] = y and MASK28
            y = (y ushr 28) + d4 + p[4]; m[r + 4] = y and MASK28
            y = (y ushr 28) + d5 + p[5]; m[r + 5] = y and MASK28
            y = (y ushr 28) + d6 + p[6]; m[r + 6] = y and MASK28
            y = (y ushr 28) + d7 + p[7]; m[r + 7] = y and MASK28
            y = (y ushr 28) + d8 + p[8]; m[r + 8] = y and MASK28
            y = (y ushr 28) + d9 + p[9]; m[r + 9] = y and MASK28
            y = (y ushr 28) + d10 + p[10]; m[r + 10] = y and MASK28
            y = (y ushr 28) + d11 + p[11]; m[r + 11] = y and MASK28
            y = (y ushr 28) + d12 + p[12]; m[r + 12] = y and MASK28
            y = (y ushr 28) + d13 + p[13]; m[r + 13] = y and MASK28
        } else {
            m[r] = d0; m[r + 1] = d1; m[r + 2] = d2; m[r + 3] = d3; m[r + 4] = d4; m[r + 5] = d5; m[r + 6] = d6; m[r + 7] = d7; m[r + 8] = d8; m[r + 9] = d9; m[r + 10] = d10; m[r + 11] = d11; m[r + 12] = d12; m[r + 13] = d13
        }
    }

    companion object {
        private const val MASK28 = (1L shl 28) - 1
        private const val MASK29 = (1L shl 29) - 1
        private const val MASK30 = (1L shl 30) - 1

        fun defaultBits(modulus: BigInteger): Int = if (modulus.bitLength() <= 256) 29 else 28

        /** Regroups non-negative limbs of [from] bits into limbs of [to] bits. */
        fun repack(m: LongArray, src: Int, from: Int, count: Int, dst: Int, to: Int, outCount: Int) {
            val outMask = (1L shl to) - 1
            for (i in 0 until outCount) {
                val position = i * to
                var limb = position / from
                var offset = position - limb * from
                var x = 0L
                var filled = 0
                while (filled < to && limb < count) {
                    x = x or ((m[src + limb] ushr offset) shl filled)
                    filled += from - offset
                    offset = 0
                    limb++
                }
                m[dst + i] = x and outMask
            }
        }
    }
}

/** Fp[i]/(i^2+1). The real part comes first. */
internal class Fp2(@JvmField val f: Fp) : Field(2 * f.w) {
    private val n = f.w
    private val half = f.constant(BigInteger.valueOf(2).modInverse(f.modulus))

    override fun one(s: Arena, r: Int) {
        f.one(s, r)
        f.zero(s, r + n)
    }

    override fun add(s: Arena, r: Int, a: Int, b: Int) {
        f.add(s, r, a, b)
        f.add(s, r + n, a + n, b + n)
    }

    override fun sub(s: Arena, r: Int, a: Int, b: Int) {
        f.sub(s, r, a, b)
        f.sub(s, r + n, a + n, b + n)
    }

    override fun neg(s: Arena, r: Int, a: Int) {
        f.neg(s, r, a)
        f.neg(s, r + n, a + n)
    }

    fun conj(s: Arena, r: Int, a: Int) {
        f.copy(s, r, a)
        f.neg(s, r + n, a + n)
    }

    override fun mul(s: Arena, r: Int, a: Int, b: Int) {
        val t = s.take(4 * n)
        f.mul(s, t, a, b)
        f.mul(s, t + n, a + n, b + n)
        f.add(s, t + 2 * n, a, a + n)
        f.add(s, t + 3 * n, b, b + n)
        f.mul(s, t + 2 * n, t + 2 * n, t + 3 * n)
        f.sub(s, t + 2 * n, t + 2 * n, t)
        f.sub(s, r + n, t + 2 * n, t + n)
        f.sub(s, r, t, t + n)
        s.sp = t
    }

    override fun sqr(s: Arena, r: Int, a: Int) {
        val t = s.take(3 * n)
        f.add(s, t, a, a + n)
        f.sub(s, t + n, a, a + n)
        f.mul(s, t + 2 * n, a, a + n)
        f.mul(s, r, t, t + n)
        f.add(s, r + n, t + 2 * n, t + 2 * n)
        s.sp = t
    }

    /** Multiplies by a base-field element stored at [k]. */
    fun scale(s: Arena, r: Int, a: Int, k: Int) {
        f.mul(s, r, a, k)
        f.mul(s, r + n, a + n, k)
    }

    override fun inv(s: Arena, r: Int, a: Int) {
        val t = s.take(2 * n)
        f.sqr(s, t, a)
        f.sqr(s, t + n, a + n)
        f.add(s, t, t, t + n)
        f.inv(s, t, t)
        f.mul(s, r, a, t)
        f.mul(s, r + n, a + n, t)
        f.neg(s, r + n, r + n)
        s.sp = t
    }

    override fun sqrt(s: Arena, r: Int, a: Int): Boolean {
        if (isZero(s, a)) {
            zero(s, r)
            return true
        }
        val t = s.take(4 * n)
        var ok = true
        if (f.isZero(s, a + n)) {
            f.rootCandidate(s, t, a)
            f.sqr(s, t + n, t)
            if (f.eq(s, t + n, a)) {
                f.copy(s, r, t)
                f.zero(s, r + n)
            } else {
                f.copy(s, r + n, t)
                f.zero(s, r)
            }
        } else {
            val norm = t
            val g = t + n
            val delta = t + 2 * n
            val root = t + 3 * n
            f.sqr(s, norm, a)
            f.sqr(s, g, a + n)
            f.add(s, norm, norm, g)
            f.rootCandidate(s, g, norm)
            f.sqr(s, delta, g)
            if (!f.eq(s, delta, norm)) ok = false else {
                f.add(s, delta, a, g)
                f.mulConst(s, delta, delta, half)
                f.rootCandidate(s, root, delta)
                f.sqr(s, norm, root)
                if (!f.eq(s, norm, delta)) {
                    f.sub(s, delta, a, g)
                    f.mulConst(s, delta, delta, half)
                    f.rootCandidate(s, root, delta)
                }
                f.add(s, norm, root, root)
                f.inv(s, norm, norm)
                f.mul(s, norm, a + n, norm)
                f.copy(s, r, root)
                f.copy(s, r + n, norm)
            }
        }
        s.sp = t
        return ok
    }

    override fun sgn0(s: Arena, a: Int): Boolean = if (f.isZero(s, a)) f.sgn0(s, a + n) else f.sgn0(s, a)

    fun constant(real: BigInteger, imaginary: BigInteger): LongArray = f.constant(real) + f.constant(imaginary)
}
