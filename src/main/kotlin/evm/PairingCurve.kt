package evm

import java.math.BigInteger

internal data class Fp2(val a: BigInteger, val b: BigInteger)
internal data class TwistPoint(val x: Fp2, val y: Fp2)

/** Sextic twists over Fp[i]/(i²+1), with w⁶=xi for the degree-12 extension. */
internal class PairingCurve(val base: PrimeCurve, private val xi: Fp2, private val multiplyTwist: Boolean) {
    val p = base.p
    val zero = Fp2(ZERO, ZERO)
    val one = Fp2(ONE, ZERO)
    private val invXi = inv(xi)
    private val twistB = scale(if (multiplyTwist) xi else invXi, base.b)
    private val half = TWO.modInverse(p)
    private val sqrtExponent = (p + ONE).shiftRight(2)
    private val hardExponent = (p.pow(4) - p.pow(2) + ONE) / base.r
    // Exponent digits in radix p let four Frobenius conjugates share each squaring.
    private val hardDigits = Array(4) { (hardExponent / p.pow(it)) % p }
    private val frobenius: Array<Fp2> by lazy {
        val factor = pow(xi, (p - ONE) / BigInteger.valueOf(6))
        val table = Array(6) { one }
        for (i in 1..5) table[i] = mul(table[i - 1], factor)
        table
    }

    private fun frob(x: Array<Fp2>): Array<Fp2> = Array(6) {
        mul(Fp2(x[it].a,x[it].b.negate()),frobenius[it])
    }

    fun add(x: Fp2, y: Fp2) = Fp2((x.a + y.a).mod(p), (x.b + y.b).mod(p))
    fun sub(x: Fp2, y: Fp2) = Fp2((x.a - y.a).mod(p), (x.b - y.b).mod(p))
    fun neg(x: Fp2) = Fp2(x.a.negate().mod(p), x.b.negate().mod(p))
    fun mul(x: Fp2, y: Fp2) = Fp2((x.a * y.a - x.b * y.b).mod(p), (x.a * y.b + x.b * y.a).mod(p))
    fun scale(x: Fp2, k: BigInteger) = Fp2((x.a * k).mod(p), (x.b * k).mod(p))
    fun inv(x: Fp2): Fp2 {
        val i = (x.a * x.a + x.b * x.b).modInverse(p)
        return Fp2(x.a * i % p, x.b.negate().multiply(i).mod(p))
    }
    private fun pow(x: Fp2, k: BigInteger): Fp2 {
        var acc = one
        for (bit in k.bitLength() - 1 downTo 0) {
            acc = mul(acc, acc)
            if (k.testBit(bit)) acc = mul(acc, x)
        }
        return acc
    }

    fun sqrt(x: Fp2): Fp2? {
        if (x == zero) return zero
        if (x.b == ZERO) {
            val root = x.a.modPow(sqrtExponent, p)
            return if (root * root % p == x.a) Fp2(root, ZERO) else Fp2(ZERO, root)
        }
        val norm = (x.a * x.a + x.b * x.b) % p
        val g = norm.modPow(sqrtExponent, p)
        if (g * g % p != norm) return null
        var delta = (x.a + g) * half % p
        var a = delta.modPow(sqrtExponent, p)
        if (a * a % p != delta) {
            delta = (x.a - g).multiply(half).mod(p)
            a = delta.modPow(sqrtExponent, p)
        }
        return Fp2(a, x.b * a.shiftLeft(1).modInverse(p) % p)
    }

    fun ordinate2(x: Fp2): Fp2 = add(mul(mul(x, x), x), twistB)
    fun addPoint(u: TwistPoint?, v: TwistPoint?): TwistPoint? {
        if (u == null) return v
        if (v == null) return u
        val m = if (u.x == v.x) {
            if (u.y != v.y || u.y == zero) return null
            mul(scale(mul(u.x,u.x), THREE), inv(scale(u.y,TWO)))
        } else mul(sub(v.y,u.y), inv(sub(v.x,u.x)))
        val x = sub(sub(mul(m,m),u.x),v.x)
        return TwistPoint(x, sub(mul(m, sub(u.x,x)),u.y))
    }

    private data class Jacobian(val x: Fp2, val y: Fp2, val z: Fp2)

    private fun double(t: Jacobian): Jacobian? {
        if (t.y == zero) return null
        val yy = mul(t.y,t.y)
        val yyyy = mul(yy, yy)
        val xyy = mul(t.x,yy)
        val s = scale(xyy,BigInteger.valueOf(4))
        val m = scale(mul(t.x,t.x),THREE)
        val x = sub(mul(m,m),add(s,s))
        val y = sub(mul(m,sub(s,x)),scale(yyyy,BigInteger.valueOf(8)))
        val yz = mul(t.y,t.z)
        return Jacobian(x,y,add(yz,yz))
    }

    private fun addMixed(t: Jacobian, q: TwistPoint): Jacobian? {
        val zz = mul(t.z,t.z)
        val h = sub(mul(q.x,zz),t.x)
        val r = sub(mul(mul(q.y,zz),t.z),t.y)
        if (h == zero) return if (r == zero) double(t) else null
        val hh = mul(h,h)
        val hhh = mul(h,hh)
        val v = mul(t.x,hh)
        val x = sub(sub(mul(r,r),hhh),add(v,v))
        val y = sub(mul(r,sub(v,x)),mul(t.y,hhh))
        return Jacobian(x,y,mul(t.z,h))
    }

    fun multiply(u: TwistPoint?, k: BigInteger): TwistPoint? {
        if (u == null || k == ZERO) return null
        val first = Jacobian(u.x,u.y,one)
        var acc: Jacobian? = first
        for (i in k.bitLength() - 2 downTo 0) {
            if (acc != null) acc = double(acc)
            if (k.testBit(i)) acc = if (acc == null) first else addMixed(acc,u)
        }
        if (acc == null) return null
        val iz = inv(acc.z)
        val zz = mul(iz,iz)
        return TwistPoint(mul(acc.x,zz),mul(mul(acc.y,zz),iz))
    }

    fun field(input: ByteArray, at: Int, width: Int): BigInteger {
        val k = readUnsigned(input, at, width)
        require(k < p)
        return k
    }

    fun field2(input: ByteArray, at: Int, width: Int, imaginaryFirst: Boolean): Fp2 {
        val c = field(input, at, width)
        val d = field(input, at + width, width)
        return if (imaginaryFirst) Fp2(d,c) else Fp2(c,d)
    }

    fun read2(input: ByteArray, at: Int, width: Int, imaginaryFirst: Boolean): TwistPoint? {
        val x = field2(input, at, width, imaginaryFirst)
        val y = field2(input, at + 2 * width, width, imaginaryFirst)
        if (x == zero && y == zero) return null
        require(mul(y,y) == ordinate2(x))
        return TwistPoint(x,y)
    }

    fun encode2(q: TwistPoint?): ByteArray {
        val out = ByteArray(256)
        if (q != null) {
            q.x.a.writeFixed(out, 0, 64)
            q.x.b.writeFixed(out, 64, 64)
            q.y.a.writeFixed(out, 128, 64)
            q.y.b.writeFixed(out, 192, 64)
        }
        return out
    }

    private fun unit12() = Array(6) { if (it == 0) one else zero }

    // Accumulate each coefficient in Z before reducing it once modulo the field prime.
    private fun product(x: Array<Fp2>, y: Array<Fp2>): Array<Fp2> {
        val real = Array(11) { ZERO }
        val imag = Array(11) { ZERO }
        for (i in 0..5) {
            val u = x[i]
            if (u == zero) continue
            for (j in 0..5) {
                val v = y[j]
                if (v == zero) continue
                real[i+j] += u.a * v.a - u.b * v.b
                imag[i+j] += u.a * v.b + u.b * v.a
            }
        }
        for (i in 6..10) {
            real[i-6] += real[i] * xi.a - imag[i] * xi.b
            imag[i-6] += real[i] * xi.b + imag[i] * xi.a
        }
        return Array(6) { Fp2(real[it].mod(p), imag[it].mod(p)) }
    }

    private inner class MillerTerm(val g: Affine, q: TwistPoint) {
        var accumulator: Affine? = g
        val qx = if (multiplyTwist) mul(q.x, invXi) else q.x
        val qy = if (multiplyTwist) mul(q.y, invXi) else q.y

        fun line(v: Affine?): Array<Fp2> {
            val u = accumulator
            if (u == null || v == null) {
                accumulator = u ?: v
                return unit12()
            }
            val slope = if (u.x == v.x) {
                if (u.y != v.y || u.y == ZERO) {
                    accumulator = null
                    return unit12()
                }
                THREE * u.x * u.x * u.y.shiftLeft(1).modInverse(p) % p
            } else (v.y - u.y).multiply((v.x - u.x).modInverse(p)).mod(p)
            val x = (slope * slope - u.x - v.x).mod(p)
            accumulator = Affine(x, (slope * (u.x - x) - u.y).mod(p))
            val line = Array(6) { zero }
            line[0] = Fp2((slope * u.x - u.y).mod(p), ZERO)
            line[if (multiplyTwist) 4 else 2] = scale(qx, slope.negate())
            line[3] = qy
            return line
        }
    }

    /** Shared reduced Tate pairing. Vertical denominators lie in Fp6 and vanish in the final power. */
    fun pairingCheck(points: List<Pair<Affine?, TwistPoint?>>): Boolean {
        val terms = ArrayList<MillerTerm>(points.size)
        for ((g,q) in points) if (g != null && q != null) terms.add(MillerTerm(g,q))
        if (terms.isEmpty()) return true
        var f = unit12()
        for (bit in base.r.bitLength() - 2 downTo 0) {
            f = product(f, f)
            for (term in terms) f = product(f,term.line(term.accumulator))
            if (base.r.testBit(bit)) for (term in terms) f = product(f,term.line(term.g))
        }
        // e = (p^6-1)(p^2+1)(p^4-p^2+1)/r. For a product-to-one test the
        // p^6-1 factor is just a membership test in the nonzero subfield Fp6.
        val easy = product(f, frob(frob(f)))
        val table = Array(16) { unit12() }
        var conjugate = easy
        for (j in 0..3) {
            val high = 1 shl j
            table[high] = conjugate
            for (i in 1 until high) table[high + i] = product(table[i],conjugate)
            if (j < 3) conjugate = frob(conjugate)
        }
        var acc = unit12()
        for (bit in p.bitLength() - 1 downTo 0) {
            acc = product(acc,acc)
            var mask = 0
            for (j in 0..3) if (hardDigits[j].testBit(bit)) mask = mask or (1 shl j)
            if (mask != 0) acc = product(acc,table[mask])
        }
        return acc[1] == zero && acc[3] == zero && acc[5] == zero &&
            (acc[0] != zero || acc[2] != zero || acc[4] != zero)
    }
}

internal object PairingCurves {
    val bn = PairingCurve(PrimeCurve(
        BigInteger("21888242871839275222246405745257275088696311157297823662689037894645226208583"),
        ZERO, THREE, BigInteger("21888242871839275222246405745257275088548364400416034343698204186575808495617")),
        Fp2(BigInteger.valueOf(9),ONE),false)
    val bls = PairingCurve(PrimeCurve(
        hexInt("1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaaab"),
        ZERO, BigInteger.valueOf(4), hexInt("73eda753299d7d483339d80809a1d80553bda402fffe5bfeffffffff00000001")),
        Fp2(ONE,ONE),true)
}
