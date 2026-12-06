package evm

import java.math.BigInteger

/**
 * Short Weierstrass curve y^2 = x^3 + ax + b with a = 0 or a = -3. Points are
 * Jacobian (X, Y, Z) runs of 3w limbs, infinity has Z = 0. Affine points are
 * (x, y) runs of 2w limbs and never encode infinity.
 */
internal class Curve(@JvmField val f: Field, private val minusThree: Boolean, private val b: LongArray) {
    private val w = f.w
    @JvmField val size = 3 * w

    fun isInfinity(s: Arena, p: Int): Boolean = f.isZero(s, p + 2 * w)

    fun setInfinity(s: Arena, r: Int) {
        val m = s.m
        for (i in 0 until size) m[r + i] = 0L
    }

    fun copy(s: Arena, r: Int, p: Int) {
        if (r == p) return
        val m = s.m
        for (i in 0 until size) m[r + i] = m[p + i]
    }

    fun fromAffine(s: Arena, r: Int, q: Int) {
        f.copy(s, r, q)
        f.copy(s, r + w, q + w)
        f.one(s, r + 2 * w)
    }

    fun negate(s: Arena, r: Int, p: Int) {
        f.copy(s, r, p)
        f.neg(s, r + w, p + w)
        f.copy(s, r + 2 * w, p + 2 * w)
    }

    /** r = x^3 + ax + b. */
    fun rhs(s: Arena, r: Int, x: Int) {
        val t = s.take(2 * w)
        f.sqr(s, t, x)
        if (minusThree) {
            f.one(s, t + w)
            f.sub(s, t, t, t + w)
            f.sub(s, t, t, t + w)
            f.sub(s, t, t, t + w)
        }
        f.mul(s, t, t, x)
        f.load(s, t + w, b)
        f.add(s, r, t, t + w)
        s.sp = t
    }

    fun onCurve(s: Arena, q: Int): Boolean {
        val t = s.take(2 * w)
        rhs(s, t, q)
        f.sqr(s, t + w, q + w)
        val ok = f.eq(s, t, t + w)
        s.sp = t
        return ok
    }

    fun dbl(s: Arena, r: Int, p: Int) {
        val x = p
        val y = p + w
        val z = p + 2 * w
        if (f.isZero(s, z) || f.isZero(s, y)) {
            setInfinity(s, r)
            return
        }
        val t = s.take(6 * w)
        val a = t
        val bb = t + w
        val c = t + 2 * w
        val d = t + 3 * w
        val e = t + 4 * w
        val zn = t + 5 * w
        if (minusThree) {
            f.sqr(s, a, z)                  // delta
            f.sqr(s, bb, y)                 // gamma
            f.mul(s, c, x, bb)              // beta
            f.sub(s, d, x, a)
            f.add(s, e, x, a)
            f.mul(s, d, d, e)
            f.dbl(s, e, d)
            f.add(s, e, e, d)               // alpha
            f.add(s, zn, y, z)
            f.sqr(s, zn, zn)
            f.sub(s, zn, zn, bb)
            f.sub(s, zn, zn, a)
            f.dbl(s, c, c)
            f.dbl(s, c, c)                  // 4 beta
            f.sqr(s, a, e)
            f.sub(s, a, a, c)
            f.sub(s, a, a, c)               // X3
            f.sub(s, c, c, a)
            f.mul(s, c, e, c)
            f.sqr(s, bb, bb)
            f.dbl(s, bb, bb)
            f.dbl(s, bb, bb)
            f.dbl(s, bb, bb)
            f.sub(s, d, c, bb)              // Y3
        } else {
            f.sqr(s, a, x)
            f.sqr(s, bb, y)
            f.sqr(s, c, bb)
            f.add(s, d, x, bb)
            f.sqr(s, d, d)
            f.sub(s, d, d, a)
            f.sub(s, d, d, c)
            f.dbl(s, d, d)
            f.dbl(s, e, a)
            f.add(s, e, e, a)
            f.mul(s, zn, y, z)
            f.dbl(s, zn, zn)
            f.sqr(s, a, e)
            f.sub(s, a, a, d)
            f.sub(s, a, a, d)               // X3
            f.sub(s, d, d, a)
            f.mul(s, d, e, d)
            f.dbl(s, c, c)
            f.dbl(s, c, c)
            f.dbl(s, c, c)
            f.sub(s, d, d, c)               // Y3
        }
        f.copy(s, r, a)
        f.copy(s, r + w, d)
        f.copy(s, r + 2 * w, zn)
        s.sp = t
    }

    /** r = p + q for an affine q that does not alias r. */
    fun addMixed(s: Arena, r: Int, p: Int, q: Int) {
        if (isInfinity(s, p)) {
            fromAffine(s, r, q)
            return
        }
        val t = s.take(6 * w)
        val zz = t
        val h = t + w
        val rr = t + 2 * w
        val hh = t + 3 * w
        val hhh = t + 4 * w
        val v = t + 5 * w
        f.sqr(s, zz, p + 2 * w)
        f.mul(s, h, q, zz)
        f.mul(s, rr, q + w, p + 2 * w)
        f.mul(s, rr, rr, zz)
        f.sub(s, h, h, p)
        f.sub(s, rr, rr, p + w)
        if (f.isZero(s, h)) {
            val same = f.isZero(s, rr)
            s.sp = t
            if (same) dbl(s, r, p) else setInfinity(s, r)
            return
        }
        f.sqr(s, hh, h)
        f.mul(s, hhh, h, hh)
        f.mul(s, v, p, hh)
        f.mul(s, r + 2 * w, p + 2 * w, h)
        f.sqr(s, zz, rr)
        f.sub(s, zz, zz, hhh)
        f.sub(s, zz, zz, v)
        f.sub(s, zz, zz, v)                 // X3
        f.sub(s, v, v, zz)
        f.mul(s, v, rr, v)
        f.mul(s, hhh, p + w, hhh)
        f.sub(s, r + w, v, hhh)
        f.copy(s, r, zz)
        s.sp = t
    }

    fun add(s: Arena, r: Int, p: Int, q: Int) {
        if (isInfinity(s, p)) {
            copy(s, r, q)
            return
        }
        if (isInfinity(s, q)) {
            copy(s, r, p)
            return
        }
        val t = s.take(8 * w)
        val z1 = t
        val z2 = t + w
        val u1 = t + 2 * w
        val h = t + 3 * w
        val s1 = t + 4 * w
        val rr = t + 5 * w
        val v = t + 6 * w
        val zn = t + 7 * w
        f.sqr(s, z1, p + 2 * w)
        f.sqr(s, z2, q + 2 * w)
        f.mul(s, u1, p, z2)
        f.mul(s, h, q, z1)
        f.mul(s, s1, p + w, q + 2 * w)
        f.mul(s, s1, s1, z2)
        f.mul(s, rr, q + w, p + 2 * w)
        f.mul(s, rr, rr, z1)
        f.sub(s, h, h, u1)
        f.sub(s, rr, rr, s1)
        if (f.isZero(s, h)) {
            val same = f.isZero(s, rr)
            s.sp = t
            if (same) dbl(s, r, p) else setInfinity(s, r)
            return
        }
        f.mul(s, zn, p + 2 * w, q + 2 * w)
        f.mul(s, zn, zn, h)
        f.sqr(s, z1, h)                     // HH
        f.mul(s, z2, h, z1)                 // HHH
        f.mul(s, v, u1, z1)
        f.sqr(s, u1, rr)
        f.sub(s, u1, u1, z2)
        f.sub(s, u1, u1, v)
        f.sub(s, u1, u1, v)                 // X3
        f.sub(s, v, v, u1)
        f.mul(s, v, rr, v)
        f.mul(s, s1, s1, z2)
        f.sub(s, r + w, v, s1)
        f.copy(s, r, u1)
        f.copy(s, r + 2 * w, zn)
        s.sp = t
    }

    /** Writes the affine form to r (2w limbs). False for infinity. */
    fun toAffine(s: Arena, r: Int, p: Int): Boolean {
        if (isInfinity(s, p)) return false
        val t = s.take(2 * w)
        f.inv(s, t, p + 2 * w)
        f.sqr(s, t + w, t)
        f.mul(s, r, p, t + w)
        f.mul(s, t + w, t + w, t)
        f.mul(s, r + w, p + w, t + w)
        s.sp = t
        return true
    }

    /** Compares a Jacobian point with an affine one. */
    fun equalsAffine(s: Arena, p: Int, q: Int): Boolean {
        if (isInfinity(s, p)) return false
        val t = s.take(3 * w)
        f.sqr(s, t, p + 2 * w)
        f.mul(s, t + w, q, t)
        f.mul(s, t, t, p + 2 * w)
        f.mul(s, t + 2 * w, q + w, t)
        val ok = f.eq(s, t + w, p) && f.eq(s, t + 2 * w, p + w)
        s.sp = t
        return ok
    }

    /**
     * Width-[width] NAF of the raw scalar at [k] ([limbs] 32-bit limbs) into
     * s.naf[at...]. Returns the digit count.
     */
    private fun recode(s: Arena, k: Int, limbs: Int, width: Int, at: Int): Int {
        val m = s.m
        val naf = s.naf
        val bits = 32 * limbs
        val full = 1 shl width
        var pos = 0
        var carry = 0
        var length = 0
        while (pos < bits || carry != 0) {
            val bit = if (pos < bits) ((m[k + (pos ushr 5)] ushr (pos and 31)) and 1L).toInt() else 0
            if (bit == carry) {
                naf[at + pos] = 0
                pos++
                continue
            }
            var window = 0
            for (j in 0 until width) {
                val q = pos + j
                if (q < bits) window = window or ((((m[k + (q ushr 5)] ushr (q and 31)) and 1L).toInt()) shl j)
            }
            window += carry
            if (window >= full shr 1) {
                window -= full
                carry = 1
            } else carry = 0
            naf[at + pos] = window.toByte()
            length = pos + 1
            for (j in 1 until width) naf[at + pos + j] = 0
            pos += width
        }
        return length
    }

    private fun oddTable(s: Arena, table: Int, p: Int, count: Int, scratch: Int) {
        copy(s, table, p)
        dbl(s, scratch, p)
        for (i in 1 until count) add(s, table + i * size, table + (i - 1) * size, scratch)
    }

    private fun addDigit(s: Arena, acc: Int, table: Int, digit: Int, scratch: Int) {
        if (digit > 0) add(s, acc, acc, table + (digit shr 1) * size)
        else {
            negate(s, scratch, table + ((-digit) shr 1) * size)
            add(s, acc, acc, scratch)
        }
    }

    /** r = [k]p for the raw scalar of [limbs] limbs at [k]. */
    fun mul(s: Arena, r: Int, p: Int, k: Int, limbs: Int) {
        val length = recode(s, k, limbs, 5, 0)
        val t = s.take(10 * size)
        val acc = t + 8 * size
        val scratch = t + 9 * size
        oddTable(s, t, p, 8, scratch)
        setInfinity(s, acc)
        val naf = s.naf
        for (i in length - 1 downTo 0) {
            dbl(s, acc, acc)
            val digit = naf[i].toInt()
            if (digit != 0) addDigit(s, acc, t, digit, scratch)
        }
        copy(s, r, acc)
        s.sp = t
    }

    /**
     * r += sum of [k_i]P_i over [count] <= [BATCH] Jacobian points stored
     * contiguously at [points], with eight-limb raw scalars at [scalars]. The
     * points share one doubling chain (Straus).
     */
    fun mulMany(s: Arena, r: Int, points: Int, scalars: Int, count: Int) {
        val t = s.take(count * 8 * size + 2 * size + count)
        val acc = t + count * 8 * size
        val scratch = acc + size
        val lengths = scratch + size
        val m = s.m
        var longest = 0
        for (i in 0 until count) {
            val length = recode(s, scalars + 8 * i, 8, 5, i * DIGITS)
            m[lengths + i] = length.toLong()
            if (length > longest) longest = length
            oddTable(s, t + i * 8 * size, points + i * size, 8, scratch)
        }
        setInfinity(s, acc)
        val naf = s.naf
        for (bit in longest - 1 downTo 0) {
            dbl(s, acc, acc)
            for (i in 0 until count) {
                if (bit < s.m[lengths + i]) {
                    val digit = naf[i * DIGITS + bit].toInt()
                    if (digit != 0) addDigit(s, acc, t + i * 8 * size, digit, scratch)
                }
            }
        }
        add(s, r, r, acc)
        s.sp = t
    }

    fun mulConst(s: Arena, r: Int, p: Int, scalar: LongArray) {
        val t = s.take(scalar.size)
        System.arraycopy(scalar, 0, s.m, t, scalar.size)
        mul(s, r, p, t, scalar.size)
        s.sp = t
    }

    /** r = [k1]G + [k2]q where [base] holds affine odd multiples G, 3G, ..., 127G. */
    fun mulBase(s: Arena, r: Int, k1: Int, base: LongArray, k2: Int, q: Int, limbs: Int) {
        val length1 = recode(s, k1, limbs, BASE_WIDTH, 0)
        val length2 = recode(s, k2, limbs, 5, DIGITS)
        val t = s.take(10 * size)
        val acc = t + 8 * size
        val scratch = t + 9 * size
        oddTable(s, t, q, 8, scratch)
        setInfinity(s, acc)
        val naf = s.naf
        for (i in maxOf(length1, length2) - 1 downTo 0) {
            dbl(s, acc, acc)
            if (i < length1) {
                val digit = naf[i].toInt()
                if (digit != 0) {
                    val entry = (if (digit > 0) digit else -digit) shr 1
                    f.load(s, scratch, base, entry * 2 * w)
                    f.load(s, scratch + w, base, entry * 2 * w + w)
                    if (digit < 0) f.neg(s, scratch + w, scratch + w)
                    addMixed(s, acc, acc, scratch)
                }
            }
            if (i < length2) {
                val digit = naf[DIGITS + i].toInt()
                if (digit != 0) addDigit(s, acc, t, digit, scratch)
            }
        }
        copy(s, r, acc)
        s.sp = t
    }

    /** One-time table of affine odd multiples for [mulBase]. */
    fun baseTable(x: LongArray, y: LongArray): LongArray {
        val s = Arena()
        val count = 1 shl (BASE_WIDTH - 2)
        val out = LongArray(count * 2 * w)
        val g = s.take(size)
        val twice = s.take(size)
        val cur = s.take(size)
        val affine = s.take(2 * w)
        f.load(s, g, x)
        f.load(s, g + w, y)
        f.one(s, g + 2 * w)
        dbl(s, twice, g)
        copy(s, cur, g)
        for (i in 0 until count) {
            check(toAffine(s, affine, cur))
            System.arraycopy(s.m, affine, out, i * 2 * w, 2 * w)
            add(s, cur, cur, twice)
        }
        return out
    }

    companion object {
        const val BASE_WIDTH = 8
        const val BATCH = 8
        /** Room for the signed digits of one 256-bit scalar. */
        const val DIGITS = 264
    }
}

internal fun scalarLimbs(value: BigInteger): LongArray = limbsOf(value, maxOf(1, (value.bitLength() + 31) / 32))
