package evm

import java.math.BigInteger

/**
 * Optimal ate pairing product check over Fp12 = Fp2[w]/(w^6 - xi), stored as
 * the tower Fp6[w]/(w^2 - v), Fp6 = Fp2[v]/(v^3 - xi). An element is six Fp2
 * slots holding the coefficients of w^0, w^2, w^4, w^1, w^3, w^5.
 *
 * A pair block is 12n limbs: P affine (2n), Q affine on the twist (4n) and the
 * Jacobian Miller accumulator T (6n).
 */
internal class Pairing(
    @JvmField val fp: Fp, coefficient: Long, private val nine: Boolean, private val mType: Boolean,
    private val loop: BigInteger, private val negative: Boolean, private val seed: Long, private val bn: Boolean,
    subgroupScalar: BigInteger
) {
    @JvmField val f2 = Fp2(fp)
    private val n = fp.w
    private val e2 = 2 * n
    private val e6 = 6 * n
    private val e12 = 12 * n
    @JvmField val pairSize = 12 * n
    @JvmField val g1 = Curve(fp, false, fp.constant(BigInteger.valueOf(coefficient)))
    private val gamma = LongArray(6 * e2)
    private val psiX: LongArray
    private val psiY: LongArray
    @JvmField val g2: Curve
    private val subgroup = scalarLimbs(subgroupScalar)

    init {
        val s = Arena()
        val xi = s.take(e2)
        val g = s.take(e2)
        val t = s.take(e2)
        f2.load(s, xi, f2.constant(BigInteger.valueOf(if (nine) 9 else 1), BigInteger.ONE))
        f2.powBig(s, g, xi, fp.modulus.subtract(BigInteger.ONE).divide(BigInteger.valueOf(6)))
        f2.one(s, t)
        for (k in 0..5) {
            System.arraycopy(s.m, t, gamma, k * e2, e2)
            f2.mul(s, t, t, g)
        }
        val x = s.take(e2)
        val y = s.take(e2)
        f2.load(s, x, gamma, 2 * e2)
        f2.load(s, y, gamma, 3 * e2)
        val b = s.take(e2)
        f2.load(s, b, f2.constant(BigInteger.valueOf(coefficient), BigInteger.ZERO))
        if (mType) {
            f2.inv(s, x, x)
            f2.inv(s, y, y)
            f2.mul(s, b, b, xi)
        } else {
            f2.inv(s, t, xi)
            f2.mul(s, b, b, t)
        }
        psiX = f2.snapshot(s, x)
        psiY = f2.snapshot(s, y)
        g2 = Curve(f2, false, f2.snapshot(s, b))
    }

    private fun mulXi(s: Arena, r: Int, a: Int) {
        val t = s.take(e2)
        if (nine) {
            f2.dbl(s, t, a)
            f2.dbl(s, t, t)
            f2.dbl(s, t, t)
            f2.add(s, t, t, a)
            fp.sub(s, t, t, a + n)
            fp.add(s, t + n, t + n, a)
        } else {
            fp.sub(s, t, a, a + n)
            fp.add(s, t + n, a, a + n)
        }
        f2.copy(s, r, t)
        s.sp = t
    }

    private fun copyRun(s: Arena, r: Int, a: Int, count: Int) {
        if (r == a) return
        val m = s.m
        for (i in 0 until count) m[r + i] = m[a + i]
    }

    private fun add6(s: Arena, r: Int, a: Int, b: Int) {
        for (i in 0 until 6) fp.add(s, r + i * n, a + i * n, b + i * n)
    }

    private fun sub6(s: Arena, r: Int, a: Int, b: Int) {
        for (i in 0 until 6) fp.sub(s, r + i * n, a + i * n, b + i * n)
    }

    private fun neg6(s: Arena, r: Int, a: Int) {
        for (i in 0 until 6) fp.neg(s, r + i * n, a + i * n)
    }

    private fun mul6(s: Arena, r: Int, a: Int, b: Int) {
        val t = s.take(7 * e2)
        val v0 = t
        val v1 = t + e2
        val v2 = t + 2 * e2
        val t0 = t + 3 * e2
        val t1 = t + 4 * e2
        val t2 = t + 5 * e2
        val t3 = t + 6 * e2
        f2.mul(s, v0, a, b)
        f2.mul(s, v1, a + e2, b + e2)
        f2.mul(s, v2, a + 2 * e2, b + 2 * e2)
        f2.add(s, t0, a + e2, a + 2 * e2)
        f2.add(s, t1, b + e2, b + 2 * e2)
        f2.mul(s, t0, t0, t1)
        f2.sub(s, t0, t0, v1)
        f2.sub(s, t0, t0, v2)
        mulXi(s, t0, t0)
        f2.add(s, t0, t0, v0)
        f2.add(s, t1, a, a + e2)
        f2.add(s, t2, b, b + e2)
        f2.mul(s, t1, t1, t2)
        f2.sub(s, t1, t1, v0)
        f2.sub(s, t1, t1, v1)
        mulXi(s, t2, v2)
        f2.add(s, t1, t1, t2)
        f2.add(s, t2, a, a + 2 * e2)
        f2.add(s, t3, b, b + 2 * e2)
        f2.mul(s, t2, t2, t3)
        f2.sub(s, t2, t2, v0)
        f2.sub(s, t2, t2, v2)
        f2.add(s, t2, t2, v1)
        copyRun(s, r, t0, 3 * e2)
        s.sp = t
    }

    private fun mulV6(s: Arena, r: Int, a: Int) {
        val t = s.take(e2)
        mulXi(s, t, a + 2 * e2)
        f2.copy(s, r + 2 * e2, a + e2)
        f2.copy(s, r + e2, a)
        f2.copy(s, r, t)
        s.sp = t
    }

    private fun inv6(s: Arena, r: Int, a: Int) {
        val t = s.take(5 * e2)
        val ca = t
        val cb = t + e2
        val cc = t + 2 * e2
        val ff = t + 3 * e2
        val u = t + 4 * e2
        val a0 = a
        val a1 = a + e2
        val a2 = a + 2 * e2
        f2.sqr(s, ca, a0)
        f2.mul(s, u, a1, a2)
        mulXi(s, u, u)
        f2.sub(s, ca, ca, u)
        f2.sqr(s, cb, a2)
        mulXi(s, cb, cb)
        f2.mul(s, u, a0, a1)
        f2.sub(s, cb, cb, u)
        f2.sqr(s, cc, a1)
        f2.mul(s, u, a0, a2)
        f2.sub(s, cc, cc, u)
        f2.mul(s, ff, a2, cb)
        f2.mul(s, u, a1, cc)
        f2.add(s, ff, ff, u)
        mulXi(s, ff, ff)
        f2.mul(s, u, a0, ca)
        f2.add(s, ff, ff, u)
        f2.inv(s, ff, ff)
        f2.mul(s, r, ca, ff)
        f2.mul(s, r + e2, cb, ff)
        f2.mul(s, r + 2 * e2, cc, ff)
        s.sp = t
    }

    private fun one12(s: Arena, r: Int) {
        val m = s.m
        for (i in 0 until e12) m[r + i] = 0L
        fp.one(s, r)
    }

    private fun isOne12(s: Arena, a: Int): Boolean {
        val t = s.take(e12)
        one12(s, t)
        val m = s.m
        var acc = 0L
        for (i in 0 until e12) acc = acc or (m[a + i] xor m[t + i])
        s.sp = t
        return acc == 0L
    }

    private fun mul12(s: Arena, r: Int, a: Int, b: Int) {
        val t = s.take(4 * e6)
        val v0 = t
        val v1 = t + e6
        val t0 = t + 2 * e6
        val t1 = t + 3 * e6
        mul6(s, v0, a, b)
        mul6(s, v1, a + e6, b + e6)
        add6(s, t0, a, a + e6)
        add6(s, t1, b, b + e6)
        mul6(s, t0, t0, t1)
        sub6(s, t0, t0, v0)
        sub6(s, t0, t0, v1)
        mulV6(s, t1, v1)
        add6(s, r, t1, v0)
        copyRun(s, r + e6, t0, e6)
        s.sp = t
    }

    private fun sqr12(s: Arena, r: Int, a: Int) {
        val t = s.take(3 * e6)
        val v0 = t
        val t0 = t + e6
        val t1 = t + 2 * e6
        mul6(s, v0, a, a + e6)
        add6(s, t0, a, a + e6)
        mulV6(s, t1, a + e6)
        add6(s, t1, t1, a)
        mul6(s, t0, t0, t1)
        sub6(s, t0, t0, v0)
        mulV6(s, t1, v0)
        sub6(s, r, t0, t1)
        add6(s, r + e6, v0, v0)
        s.sp = t
    }

    private fun conj12(s: Arena, r: Int, a: Int) {
        copyRun(s, r, a, e6)
        neg6(s, r + e6, a + e6)
    }

    private fun inv12(s: Arena, r: Int, a: Int) {
        val t = s.take(2 * e6)
        mul6(s, t, a, a)
        mul6(s, t + e6, a + e6, a + e6)
        mulV6(s, t + e6, t + e6)
        sub6(s, t, t, t + e6)
        inv6(s, t, t)
        mul6(s, r, a, t)
        mul6(s, r + e6, a + e6, t)
        neg6(s, r + e6, r + e6)
        s.sp = t
    }

    private fun frob12(s: Arena, r: Int, a: Int) {
        for (slot in 0 until 6) {
            val k = if (slot < 3) 2 * slot else 2 * (slot - 3) + 1
            f2.conj(s, r + slot * e2, a + slot * e2)
            if (k != 0) f2.mulTable(s, r + slot * e2, r + slot * e2, gamma, k * e2)
        }
    }

    /** The twist's untwist-Frobenius-twist endomorphism on affine or Jacobian X, Y. */
    fun psi(s: Arena, r: Int, q: Int) {
        f2.conj(s, r, q)
        f2.mulTable(s, r, r, psiX, 0)
        f2.conj(s, r + e2, q + e2)
        f2.mulTable(s, r + e2, r + e2, psiY, 0)
    }

    fun psiJacobian(s: Arena, r: Int, q: Int) {
        psi(s, r, q)
        f2.conj(s, r + 2 * e2, q + 2 * e2)
    }

    /** r = a (x + y v) for a sparse Fp6 multiplier. */
    private fun mul6Sparse(s: Arena, r: Int, a: Int, x: Int, y: Int) {
        val t = s.take(5 * e2)
        val v0 = t
        val v1 = t + e2
        val t0 = t + 2 * e2
        val t1 = t + 3 * e2
        val t2 = t + 4 * e2
        f2.mul(s, v0, a, x)
        f2.mul(s, v1, a + e2, y)
        f2.add(s, t0, a, a + e2)
        f2.add(s, t1, x, y)
        f2.mul(s, t0, t0, t1)
        f2.sub(s, t0, t0, v0)
        f2.sub(s, t0, t0, v1)
        f2.mul(s, t1, a + 2 * e2, y)
        mulXi(s, t1, t1)
        f2.mul(s, t2, a + 2 * e2, x)
        f2.add(s, r, v0, t1)
        f2.copy(s, r + e2, t0)
        f2.add(s, r + 2 * e2, v1, t2)
        s.sp = t
    }

    /**
     * f *= line, where the line has coefficients [la] for yP, [lb] for xP and
     * the constant [lc]. On a D-type twist they sit at w^0, w^1, w^3; on an
     * M-type twist (after scaling by w^3) at w^3, w^2, w^0.
     */
    private fun mulLine(s: Arena, f: Int, la: Int, lb: Int, lc: Int) {
        val t = s.take(3 * e6 + e2)
        val v0 = t
        val v1 = t + e6
        val t0 = t + 2 * e6
        val sum = t + 3 * e6
        add6(s, t0, f, f + e6)
        f2.add(s, sum, la, lb)
        if (mType) {
            mul6Sparse(s, v0, f, lc, lb)
            for (i in 0 until 3) f2.mul(s, v1 + i * e2, f + e6 + i * e2, la)
            mulV6(s, v1, v1)
            mul6Sparse(s, t0, t0, lc, sum)
        } else {
            for (i in 0 until 3) f2.mul(s, v0 + i * e2, f + i * e2, la)
            mul6Sparse(s, v1, f + e6, lb, lc)
            mul6Sparse(s, t0, t0, sum, lc)
        }
        sub6(s, t0, t0, v0)
        sub6(s, t0, t0, v1)
        mulV6(s, v1, v1)
        add6(s, f, v0, v1)
        copyRun(s, f + e6, t0, e6)
        s.sp = t
    }

    /** Granger-Scott squaring, valid in the cyclotomic subgroup. */
    private fun cyclotomicSquare(s: Arena, r: Int, a: Int) {
        val t = s.take(9 * e2)
        fun fp4(out: Int, x: Int, y: Int) {
            // (x + y s)^2 with s^2 = xi: out = x^2 + xi y^2, out + e2 = 2xy.
            val tmp = t + 6 * e2
            val u = t + 7 * e2
            val v = t + 8 * e2
            f2.mul(s, tmp, x, y)
            f2.add(s, u, x, y)
            mulXi(s, v, y)
            f2.add(s, v, v, x)
            f2.mul(s, u, u, v)
            f2.sub(s, u, u, tmp)
            mulXi(s, v, tmp)
            f2.sub(s, out, u, v)
            f2.add(s, out + e2, tmp, tmp)
        }
        val z0 = a
        val z4 = a + e2
        val z3 = a + 2 * e2
        val z2 = a + 3 * e2
        val z1 = a + 4 * e2
        val z5 = a + 5 * e2
        fp4(t, z0, z1)
        fp4(t + 2 * e2, z2, z3)
        fp4(t + 4 * e2, z4, z5)
        val t0 = t
        val t1 = t + e2
        val t2 = t + 2 * e2
        val t3 = t + 3 * e2
        val t4 = t + 4 * e2
        val t5 = t + 5 * e2
        val tmp = t + 6 * e2
        fun minus(out: Int, x: Int, z: Int) {
            // 3x - 2z
            f2.sub(s, tmp, x, z)
            f2.add(s, tmp, tmp, tmp)
            f2.add(s, out, tmp, x)
        }
        fun plus(out: Int, x: Int, z: Int) {
            // 3x + 2z
            f2.add(s, tmp, x, z)
            f2.add(s, tmp, tmp, tmp)
            f2.add(s, out, tmp, x)
        }
        minus(r, t0, z0)
        plus(r + 4 * e2, t1, z1)
        mulXi(s, t5, t5)
        plus(r + 3 * e2, t5, z2)
        minus(r + 2 * e2, t4, z3)
        minus(r + e2, t2, z4)
        plus(r + 5 * e2, t3, z5)
        s.sp = t
    }

    /**
     * Doubles the Jacobian twist point at [x] and writes the tangent line as
     * three Fp2 values: the yP factor, the xP factor and the constant.
     */
    private fun doubleCoefficients(s: Arena, x: Int, out: Int) {
        val y = x + e2
        val z = y + e2
        val t = s.take(6 * e2)
        val a = t
        val b = t + e2
        val c = t + 2 * e2
        val d = t + 3 * e2
        val e = t + 4 * e2
        val zz = t + 5 * e2
        val la = out
        val lb = out + e2
        val lc = out + 2 * e2
        f2.sqr(s, a, x)
        f2.sqr(s, b, y)
        f2.sqr(s, c, b)
        f2.add(s, d, x, b)
        f2.sqr(s, d, d)
        f2.sub(s, d, d, a)
        f2.sub(s, d, d, c)
        f2.dbl(s, d, d)
        f2.dbl(s, e, a)
        f2.add(s, e, e, a)
        f2.sqr(s, zz, z)
        f2.mul(s, lc, e, x)
        f2.sub(s, lc, lc, b)
        f2.sub(s, lc, lc, b)
        f2.mul(s, lb, e, zz)
        f2.neg(s, lb, lb)
        f2.mul(s, z, y, z)
        f2.dbl(s, z, z)
        f2.mul(s, la, z, zz)
        f2.sqr(s, a, e)
        f2.sub(s, a, a, d)
        f2.sub(s, a, a, d)
        f2.sub(s, d, d, a)
        f2.mul(s, d, e, d)
        f2.dbl(s, c, c)
        f2.dbl(s, c, c)
        f2.dbl(s, c, c)
        f2.sub(s, y, d, c)
        f2.copy(s, x, a)
        s.sp = t
    }

    /** Adds the affine twist point [q] to the accumulator at [x] and writes the chord line. */
    private fun addCoefficients(s: Arena, x: Int, q: Int, out: Int) {
        val y = x + e2
        val z = y + e2
        val t = s.take(6 * e2)
        val zz = t
        val h = t + e2
        val rr = t + 2 * e2
        val hh = t + 3 * e2
        val hhh = t + 4 * e2
        val v = t + 5 * e2
        val la = out
        val lb = out + e2
        val lc = out + 2 * e2
        f2.sqr(s, zz, z)
        f2.mul(s, h, q, zz)
        f2.mul(s, rr, q + e2, z)
        f2.mul(s, rr, rr, zz)
        f2.sub(s, h, h, x)
        f2.sub(s, rr, rr, y)
        f2.sqr(s, hh, h)
        f2.mul(s, hhh, h, hh)
        f2.mul(s, v, x, hh)
        f2.mul(s, z, z, h)
        f2.copy(s, la, z)
        f2.neg(s, lb, rr)
        f2.mul(s, lc, rr, q)
        f2.mul(s, zz, z, q + e2)
        f2.sub(s, lc, lc, zz)
        f2.sqr(s, zz, rr)
        f2.sub(s, zz, zz, hhh)
        f2.sub(s, zz, zz, v)
        f2.sub(s, zz, zz, v)
        f2.sub(s, v, v, zz)
        f2.mul(s, v, rr, v)
        f2.mul(s, hhh, y, hhh)
        f2.sub(s, y, v, hhh)
        f2.copy(s, x, zz)
        s.sp = t
    }

    /** f *= line evaluated at the affine G1 point [point]. */
    private fun applyLine(s: Arena, f: Int, point: Int, table: LongArray?, at: Int) {
        val t = s.take(2 * e2)
        val m = s.m
        if (table == null) {
            f2.scale(s, t, at, point + n)
            f2.scale(s, t + e2, at + e2, point)
            mulLine(s, f, t, t + e2, at + 2 * e2)
        } else {
            val u = s.take(3 * e2)
            System.arraycopy(table, at, m, u, 3 * e2)
            f2.scale(s, t, u, point + n)
            f2.scale(s, t + e2, u + e2, point)
            mulLine(s, f, t, t + e2, u + 2 * e2)
        }
        s.sp = t
    }

    private fun doubleStep(s: Arena, pair: Int, f: Int) {
        val t = s.take(3 * e2)
        doubleCoefficients(s, pair + 6 * n, t)
        applyLine(s, f, pair, null, t)
        s.sp = t
    }

    private fun addStep(s: Arena, pair: Int, q: Int, f: Int) {
        val t = s.take(3 * e2)
        addCoefficients(s, pair + 6 * n, q, t)
        applyLine(s, f, pair, null, t)
        s.sp = t
    }

    /** Number of line triples [prepare] emits. */
    private val lineCount = loop.bitLength() - 1 + loop.bitCount() - 1 + (if (bn) 2 else 0)

    /** Miller-loop lines of a fixed affine twist point, in evaluation order. */
    fun prepare(q: LongArray): LongArray {
        val s = Arena()
        val out = LongArray(lineCount * 3 * e2)
        val point = s.take(2 * e2)
        val acc = s.take(3 * e2)
        val line = s.take(3 * e2)
        val q1 = s.take(2 * e2)
        System.arraycopy(q, 0, s.m, point, 2 * e2)
        g2.fromAffine(s, acc, point)
        var index = 0
        fun emit() {
            System.arraycopy(s.m, line, out, index * 3 * e2, 3 * e2)
            index++
        }
        for (bit in loop.bitLength() - 2 downTo 0) {
            doubleCoefficients(s, acc, line)
            emit()
            if (loop.testBit(bit)) {
                addCoefficients(s, acc, point, line)
                emit()
            }
        }
        if (bn) {
            psi(s, q1, point)
            addCoefficients(s, acc, q1, line)
            emit()
            psi(s, q1, q1)
            f2.neg(s, q1 + e2, q1 + e2)
            addCoefficients(s, acc, q1, line)
            emit()
        }
        check(index == lineCount)
        return out
    }

    /**
     * Product check for [count] affine G1 points (2n limbs each, none at
     * infinity) against prepared twist points.
     */
    fun checkPrepared(s: Arena, points: Int, tables: Array<LongArray>, first: Int, count: Int): Boolean {
        if (count == 0) return true
        val f = s.take(e12)
        one12(s, f)
        var index = 0
        for (bit in loop.bitLength() - 2 downTo 0) {
            sqr12(s, f, f)
            for (i in 0 until count) applyLine(s, f, points + i * 2 * n, tables[first + i], index * 3 * e2)
            index++
            if (loop.testBit(bit)) {
                for (i in 0 until count) applyLine(s, f, points + i * 2 * n, tables[first + i], index * 3 * e2)
                index++
            }
        }
        if (bn) for (extra in 0..1) {
            for (i in 0 until count) applyLine(s, f, points + i * 2 * n, tables[first + i], index * 3 * e2)
            index++
        }
        if (negative) conj12(s, f, f)
        finalExponentiation(s, f)
        val ok = isOne12(s, f)
        s.sp = f
        return ok
    }

    private fun expSeed(s: Arena, r: Int, a: Int) {
        val t = s.take(e12)
        copyRun(s, t, a, e12)
        for (bit in 62 - java.lang.Long.numberOfLeadingZeros(seed) downTo 0) {
            cyclotomicSquare(s, t, t)
            if ((seed ushr bit) and 1L != 0L) mul12(s, t, t, a)
        }
        if (negative) conj12(s, r, t) else copyRun(s, r, t, e12)
        s.sp = t
    }

    private fun finalExponentiation(s: Arena, f: Int) {
        val t = s.take(17 * e12)
        fun v(i: Int) = t + i * e12
        inv12(s, v(0), f)
        conj12(s, v(1), f)
        mul12(s, v(0), v(1), v(0))
        frob12(s, v(1), v(0))
        frob12(s, v(1), v(1))
        mul12(s, f, v(1), v(0))
        if (bn) {
            val fp1 = v(0); val fp2 = v(1); val fp3 = v(2); val fu = v(3); val fu2 = v(4); val fu3 = v(5)
            val y3 = v(6); val fu2p = v(7); val fu3p = v(8); val y2 = v(9); val y0 = v(10); val y1 = v(11)
            val y4 = v(12); val y5 = v(13); val y6 = v(14); val t0 = v(15); val t1 = v(16)
            frob12(s, fp1, f)
            frob12(s, fp2, fp1)
            frob12(s, fp3, fp2)
            expSeed(s, fu, f)
            expSeed(s, fu2, fu)
            expSeed(s, fu3, fu2)
            frob12(s, y3, fu)
            frob12(s, fu2p, fu2)
            frob12(s, fu3p, fu3)
            frob12(s, y2, fu2)
            frob12(s, y2, y2)
            mul12(s, y0, fp1, fp2)
            mul12(s, y0, y0, fp3)
            conj12(s, y1, f)
            conj12(s, y5, fu2)
            conj12(s, y3, y3)
            mul12(s, y4, fu, fu2p)
            conj12(s, y4, y4)
            mul12(s, y6, fu3, fu3p)
            conj12(s, y6, y6)
            cyclotomicSquare(s, t0, y6)
            mul12(s, t0, t0, y4)
            mul12(s, t0, t0, y5)
            mul12(s, t1, y3, y5)
            mul12(s, t1, t1, t0)
            mul12(s, t0, t0, y2)
            cyclotomicSquare(s, t1, t1)
            mul12(s, t1, t1, t0)
            cyclotomicSquare(s, t1, t1)
            mul12(s, t0, t1, y1)
            mul12(s, t1, t1, y0)
            cyclotomicSquare(s, t0, t0)
            mul12(s, f, t0, t1)
        } else {
            // f^((x-1)^2 (x+p) (x^2+p^2-1) + 3), three times the hard exponent.
            val a = v(0); val b = v(1); val c = v(2); val u = v(3)
            expSeed(s, a, f)
            conj12(s, u, f)
            mul12(s, a, a, u)
            expSeed(s, b, a)
            conj12(s, u, a)
            mul12(s, a, b, u)
            expSeed(s, b, a)
            frob12(s, u, a)
            mul12(s, b, b, u)
            expSeed(s, c, b)
            expSeed(s, c, c)
            frob12(s, u, b)
            frob12(s, u, u)
            mul12(s, c, c, u)
            conj12(s, u, b)
            mul12(s, c, c, u)
            cyclotomicSquare(s, u, f)
            mul12(s, u, u, f)
            mul12(s, f, c, u)
        }
        s.sp = t
    }

    /** True when the product of pairings over [count] contiguous pair blocks is one. */
    fun check(s: Arena, pairs: Int, count: Int): Boolean {
        if (count == 0) return true
        val t = s.take(e12 + 2 * e2)
        val f = t
        val q1 = t + e12
        for (i in 0 until count) g2.fromAffine(s, pairs + i * pairSize + 6 * n, pairs + i * pairSize + 2 * n)
        one12(s, f)
        for (bit in loop.bitLength() - 2 downTo 0) {
            sqr12(s, f, f)
            for (i in 0 until count) {
                doubleStep(s, pairs + i * pairSize, f)
            }
            if (loop.testBit(bit)) for (i in 0 until count) {
                val pair = pairs + i * pairSize
                addStep(s, pair, pair + 2 * n, f)
            }
        }
        if (bn) for (i in 0 until count) {
            val pair = pairs + i * pairSize
            psi(s, q1, pair + 2 * n)
            addStep(s, pair, q1, f)
            psi(s, q1, q1)
            f2.neg(s, q1 + e2, q1 + e2)
            addStep(s, pair, q1, f)
        }
        if (negative) conj12(s, f, f)
        finalExponentiation(s, f)
        val ok = isOne12(s, f)
        s.sp = t
        return ok
    }

    /**
     * Order-r membership for an affine twist point. psi satisfies
     * X^2 - tX + p on the twist and acts on the order-r subgroup as p.
     * BN: (x+1) + x psi + x psi^2 - 2x psi^3 vanishes at p modulo r, and its
     * resultant with the characteristic polynomial meets the twist order in
     * exactly r, so the relation holds only on that subgroup.
     * BLS12: psi(Q) = [x]Q (Scott).
     */
    fun inG2(s: Arena, q: Int): Boolean {
        val size = g2.size
        val t = s.take(4 * size)
        val a = t
        val b = t + size
        val c = t + 2 * size
        val d = t + 3 * size
        g2.fromAffine(s, a, q)
        g2.mulConst(s, a, a, subgroup)
        val ok: Boolean
        if (bn) {
            psiJacobian(s, b, a)
            psiJacobian(s, c, b)
            g2.dbl(s, d, a)
            psiJacobian(s, d, d)
            psiJacobian(s, d, d)
            psiJacobian(s, d, d)
            g2.addMixed(s, a, a, q)
            g2.add(s, a, a, b)
            g2.add(s, a, a, c)
            g2.negate(s, d, d)
            g2.add(s, a, a, d)
            ok = g2.isInfinity(s, a)
        } else {
            psi(s, b, q)
            f2.neg(s, b + e2, b + e2)
            ok = g2.equalsAffine(s, a, b)
        }
        s.sp = t
        return ok
    }
}
