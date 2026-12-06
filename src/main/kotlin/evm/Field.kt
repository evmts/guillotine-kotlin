package evm

import java.math.BigInteger

/**
 * Thread-confined scratch for field and curve arithmetic. Elements are runs of
 * 32-bit limbs (one per Long, least significant first) addressed by offset.
 */
internal class Arena {
    @JvmField var m = LongArray(1 shl 15)
    @JvmField var sp = 0
    // One 640-bit scalar, or Curve.BATCH scalars of Curve.DIGITS digits each.
    @JvmField val naf = ByteArray(Curve.BATCH * Curve.DIGITS)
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
 * Prime field in Montgomery form on unsaturated limbs of [bits] bits. The
 * subclasses in FieldKernels.kt supply the unrolled multiply, square, add and
 * subtract; everything here is layout-independent.
 */
internal abstract class Fp(@JvmField val modulus: BigInteger, @JvmField val bits: Int) :
    Field((modulus.bitLength() + bits - 1) / bits) {
    private val n = w
    private val mask = (1L shl bits) - 1
    @JvmField protected val p = limbsOf(modulus, n, bits)
    @JvmField protected val k = BigInteger.ONE.shiftLeft(bits).subtract(modulus.modInverse(BigInteger.ONE.shiftLeft(bits))).toLong() and mask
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

    fun constant(value: BigInteger): LongArray = limbsOf(value.mod(modulus).multiply(radix).mod(modulus), n, bits)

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

    companion object {
        private const val MASK30 = (1L shl 30) - 1
        private val SECP256K1 = BigInteger("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f", 16)
        private val P256 = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)

        fun of(modulus: BigInteger): Fp = when {
            modulus == SECP256K1 -> FpSecp256k1()
            modulus == P256 -> FpP256()
            modulus.bitLength() <= 256 -> Fp9(modulus)
            else -> Fp14(modulus)
        }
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
