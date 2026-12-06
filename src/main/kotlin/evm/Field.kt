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

internal fun limbsOf(value: BigInteger, count: Int): LongArray =
    LongArray(count) { value.shiftRight(32 * it).toLong() and M32 }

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

/** Prime field in Montgomery form with radix 2^(32n), n = 8 or 12. */
internal class Fp(@JvmField val modulus: BigInteger) : Field((modulus.bitLength() + 31) / 32) {
    private val n = w
    private val p = limbsOf(modulus, n)
    private val p0 = p[0]; private val p1 = p[1]; private val p2 = p[2]; private val p3 = p[3]
    private val p4 = p[4]; private val p5 = p[5]; private val p6 = p[6]; private val p7 = p[7]
    private val p8 = if (n > 8) p[8] else 0L
    private val p9 = if (n > 8) p[9] else 0L
    private val p10 = if (n > 8) p[10] else 0L
    private val p11 = if (n > 8) p[11] else 0L
    private val k = BigInteger.ONE.shiftLeft(32).subtract(modulus.modInverse(BigInteger.ONE.shiftLeft(32))).toLong() and M32
    private val radix = BigInteger.ONE.shiftLeft(32 * n)
    private val oneM = limbsOf(radix.mod(modulus), n)
    private val r2 = limbsOf(radix.multiply(radix).mod(modulus), n)
    private val inverseExponent = limbsOf(modulus.subtract(BigInteger.valueOf(2)), n)
    private val rootExponent = limbsOf(modulus.add(BigInteger.ONE).shiftRight(2), n)
    private val halfModulus = limbsOf(modulus.shiftRight(1), n)

    init {
        require(n == 8 || n == 12)
    }

    fun constant(value: BigInteger): LongArray = limbsOf(value.mod(modulus).multiply(radix).mod(modulus), n)

    override fun mul(s: Arena, r: Int, a: Int, b: Int) {
        if (n == 8) mul8(s.m, r, a, b) else mul12(s.m, r, a, b)
    }

    override fun sqr(s: Arena, r: Int, a: Int) {
        if (n == 8) mul8(s.m, r, a, a) else mul12(s.m, r, a, a)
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
            m[r + i] = x and M32
            borrow = x ushr 63
        }
    }

    override fun add(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        var carry = 0L
        for (i in 0 until n) {
            val x = m[a + i] + m[b + i] + carry
            m[r + i] = x and M32
            carry = x ushr 32
        }
        if (carry != 0L || atLeastModulus(m, r)) subtractModulus(m, r)
    }

    override fun sub(s: Arena, r: Int, a: Int, b: Int) {
        val m = s.m
        var borrow = 0L
        for (i in 0 until n) {
            val x = m[a + i] - m[b + i] - borrow
            m[r + i] = x and M32
            borrow = x ushr 63
        }
        if (borrow != 0L) {
            var carry = 0L
            for (i in 0 until n) {
                val x = m[r + i] + p[i] + carry
                m[r + i] = x and M32
                carry = x ushr 32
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
            m[r + i] = x and M32
            borrow = x ushr 63
        }
    }

    /** Fixed four-bit windows over a public exponent. */
    private fun pow(s: Arena, r: Int, a: Int, e: LongArray) {
        val t = s.take(17 * n)
        val acc = t + 16 * n
        one(s, t)
        copy(s, t + n, a)
        for (i in 2..15) mul(s, t + i * n, t + (i - 1) * n, t + n)
        one(s, acc)
        var started = false
        for (i in 8 * n - 1 downTo 0) {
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

    override fun inv(s: Arena, r: Int, a: Int) = pow(s, r, a, inverseExponent)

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
        val end = at + len
        for (i in 0 until n) {
            var x = 0L
            for (j in 0..3) {
                val index = end - 1 - (4 * i + j)
                if (index >= at && index < b.size) x = x or ((b[index].toLong() and 255L) shl (8 * j))
            }
            m[r + i] = x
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

    fun write(s: Arena, a: Int, out: ByteArray, at: Int, len: Int) {
        val t = s.take(n)
        raw(s, t, a)
        val m = s.m
        for (i in 0 until n) {
            val x = m[t + i]
            val base = at + len - 1 - 4 * i
            out[base] = x.toByte()
            out[base - 1] = (x ushr 8).toByte()
            out[base - 2] = (x ushr 16).toByte()
            out[base - 3] = (x ushr 24).toByte()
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
