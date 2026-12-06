package evm

import java.math.BigInteger
import java.security.MessageDigest

// BigInteger reference implementation retained for differential checks only.
internal data class RefAffine(val x: BigInteger, val y: BigInteger)

/** Nullable affine points represent infinity. Only used for public precompile inputs. */
internal class RefPrimeCurve(val p: BigInteger, val a: BigInteger, val b: BigInteger, val r: BigInteger) {
    fun contains(x: BigInteger, y: BigInteger): Boolean =
        x >= ZERO && x < p && y >= ZERO && y < p && y * y % p == (x * x % p * x + a * x + b).mod(p)

    fun add(u: RefAffine?, v: RefAffine?): RefAffine? {
        if (u == null) return v
        if (v == null) return u
        val m = if (u.x == v.x) {
            if (u.y != v.y || u.y == ZERO) return null
            (THREE * u.x * u.x + a) * u.y.shiftLeft(1).modInverse(p) % p
        } else (v.y - u.y).multiply((v.x - u.x).modInverse(p)).mod(p)
        val x = (m * m - u.x - v.x).mod(p)
        return RefAffine(x, (m * (u.x - x) - u.y).mod(p))
    }

    // Jacobian (X:Y:Z) maps to (X/Z^2, Y/Z^3). Each multiply pays for one inversion.
    internal data class Jacobian(val x: BigInteger, val y: BigInteger, val z: BigInteger)

    internal fun double(t: Jacobian): Jacobian? {
        if (t.y == ZERO) return null
        val xx = t.x * t.x % p
        val yy = t.y * t.y % p
        val yyyy = yy * yy % p
        val s = (t.x * yy).shiftLeft(2) % p
        val m = if (a == ZERO) THREE * xx else {
            val zz = t.z * t.z % p
            THREE * xx + a * (zz * zz % p)
        }
        val x = (m * m - s.shiftLeft(1)).mod(p)
        val y = (m * (s - x) - yyyy.shiftLeft(3)).mod(p)
        return Jacobian(x, y, (t.y * t.z).shiftLeft(1) % p)
    }

    internal fun addMixed(t: Jacobian, u: RefAffine): Jacobian? {
        val zz = t.z * t.z % p
        val h = (u.x * zz - t.x).mod(p)
        val r = (u.y * zz % p * t.z - t.y).mod(p)
        if (h == ZERO) return if (r == ZERO) double(t) else null
        val hh = h * h % p
        val hhh = h * hh % p
        val v = t.x * hh % p
        val x = (r * r - hhh - v.shiftLeft(1)).mod(p)
        val y = (r * (v - x) - t.y * hhh).mod(p)
        return Jacobian(x, y, t.z * h % p)
    }

    fun mul(u: RefAffine?, k: BigInteger): RefAffine? {
        if (u == null || k == ZERO) return null
        val first = Jacobian(u.x, u.y, ONE)
        var t: Jacobian? = first
        for (i in k.bitLength() - 2 downTo 0) {
            if (t != null) t = double(t)
            if (k.testBit(i)) t = if (t == null) first else addMixed(t, u)
        }
        if (t == null) return null
        val iz = t.z.modInverse(p)
        val zz = iz * iz % p
        return RefAffine(t.x * zz % p, t.y * zz % p * iz % p)
    }

    fun neg(point: RefAffine?): RefAffine? = point?.let { RefAffine(it.x, it.y.negate().mod(p)) }

    fun read(input: ByteArray, at: Int, width: Int): RefAffine? {
        val x = readUnsigned(input, at, width)
        val y = readUnsigned(input, at + width, width)
        if (x == ZERO && y == ZERO) return null
        require(contains(x, y))
        return RefAffine(x, y)
    }

    fun encode(point: RefAffine?, width: Int): ByteArray {
        val out = ByteArray(width * 2)
        point?.x?.writeFixed(out, 0, width)
        point?.y?.writeFixed(out, width, width)
        return out
    }
}

internal object RefSignatures {
    internal val secp = RefPrimeCurve(
        hexInt("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f"), ZERO, BigInteger.valueOf(7),
        hexInt("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"))
    internal val secpG = RefAffine(hexInt("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"),
        hexInt("483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8"))
    internal val p256 = RefPrimeCurve(
        hexInt("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"), THREE.negate(),
        hexInt("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b"),
        hexInt("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"))
    internal val p256G = RefAffine(hexInt("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"),
        hexInt("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"))

    fun recover(input: ByteArray, keccak: Keccak): ByteArray {
        val z = readUnsigned(input, 0, 32)
        val v = readUnsigned(input, 32, 32)
        val r = readUnsigned(input, 64, 32)
        val s = readUnsigned(input, 96, 32)
        if (v != BigInteger.valueOf(27) && v != BigInteger.valueOf(28)) return EMPTY_PRECOMPILE_BYTES
        if (r <= ZERO || s <= ZERO || r >= secp.r || s >= secp.r) return EMPTY_PRECOMPILE_BYTES
        val y2 = (r * r % secp.p * r + secp.b) % secp.p
        var y = y2.modPow((secp.p + ONE).shiftRight(2), secp.p)
        if (y * y % secp.p != y2) return EMPTY_PRECOMPILE_BYTES
        if (y.testBit(0) == v.testBit(0)) y = secp.p - y
        val inverse = r.modInverse(secp.r)
        val publicKey = secp.add(secp.mul(RefAffine(r, y), s * inverse % secp.r),
            secp.mul(secpG, z.negate().multiply(inverse).mod(secp.r))) ?: return EMPTY_PRECOMPILE_BYTES
        val out = ByteArray(32)
        keccak.hash(secp.encode(publicKey, 32), 0, 64, out, 0)
        out.fill(0, 0, 12)
        return out
    }

    fun p256Verify(input: ByteArray): ByteArray {
        if (input.size != 160) return EMPTY_PRECOMPILE_BYTES
        val r = readUnsigned(input, 32, 32)
        val s = readUnsigned(input, 64, 32)
        if (r <= ZERO || s <= ZERO || r >= p256.r || s >= p256.r) return EMPTY_PRECOMPILE_BYTES
        val q = RefAffine(readUnsigned(input, 96, 32), readUnsigned(input, 128, 32))
        if (!p256.contains(q.x, q.y)) return EMPTY_PRECOMPILE_BYTES
        val w = s.modInverse(p256.r)
        val z = readUnsigned(input, 0, 32)
        val result = p256.add(p256.mul(p256G, z * w % p256.r), p256.mul(q, r * w % p256.r))
        return if (result != null && result.x % p256.r == r) booleanWord(true) else EMPTY_PRECOMPILE_BYTES
    }
}



internal data class RefFp2(val a: BigInteger, val b: BigInteger)
internal data class RefTwist(val x: RefFp2, val y: RefFp2)

/** Sextic twists over Fp[i]/(i²+1), with w⁶=xi for the degree-12 extension. */
internal class RefPairingCurve(val base: RefPrimeCurve, internal val xi: RefFp2, internal val multiplyTwist: Boolean) {
    val p = base.p
    val zero = RefFp2(ZERO, ZERO)
    val one = RefFp2(ONE, ZERO)
    internal val invXi = inv(xi)
    internal val twistB = scale(if (multiplyTwist) xi else invXi, base.b)
    internal val half = TWO.modInverse(p)
    internal val sqrtExponent = (p + ONE).shiftRight(2)
    internal val hardExponent = (p.pow(4) - p.pow(2) + ONE) / base.r
    // Exponent digits in radix p let four Frobenius conjugates share each squaring.
    internal val hardDigits = Array(4) { (hardExponent / p.pow(it)) % p }
    internal val frobenius: Array<RefFp2> by lazy {
        val factor = pow(xi, (p - ONE) / BigInteger.valueOf(6))
        val table = Array(6) { one }
        for (i in 1..5) table[i] = mul(table[i - 1], factor)
        table
    }

    internal fun frob(x: Array<RefFp2>): Array<RefFp2> = Array(6) {
        mul(RefFp2(x[it].a,x[it].b.negate()),frobenius[it])
    }

    fun add(x: RefFp2, y: RefFp2) = RefFp2((x.a + y.a).mod(p), (x.b + y.b).mod(p))
    fun sub(x: RefFp2, y: RefFp2) = RefFp2((x.a - y.a).mod(p), (x.b - y.b).mod(p))
    fun neg(x: RefFp2) = RefFp2(x.a.negate().mod(p), x.b.negate().mod(p))
    fun mul(x: RefFp2, y: RefFp2) = RefFp2((x.a * y.a - x.b * y.b).mod(p), (x.a * y.b + x.b * y.a).mod(p))
    fun scale(x: RefFp2, k: BigInteger) = RefFp2((x.a * k).mod(p), (x.b * k).mod(p))
    fun inv(x: RefFp2): RefFp2 {
        val i = (x.a * x.a + x.b * x.b).modInverse(p)
        return RefFp2(x.a * i % p, x.b.negate().multiply(i).mod(p))
    }
    internal fun pow(x: RefFp2, k: BigInteger): RefFp2 {
        var acc = one
        for (bit in k.bitLength() - 1 downTo 0) {
            acc = mul(acc, acc)
            if (k.testBit(bit)) acc = mul(acc, x)
        }
        return acc
    }

    fun sqrt(x: RefFp2): RefFp2? {
        if (x == zero) return zero
        if (x.b == ZERO) {
            val root = x.a.modPow(sqrtExponent, p)
            return if (root * root % p == x.a) RefFp2(root, ZERO) else RefFp2(ZERO, root)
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
        return RefFp2(a, x.b * a.shiftLeft(1).modInverse(p) % p)
    }

    fun ordinate2(x: RefFp2): RefFp2 = add(mul(mul(x, x), x), twistB)
    fun addPoint(u: RefTwist?, v: RefTwist?): RefTwist? {
        if (u == null) return v
        if (v == null) return u
        val m = if (u.x == v.x) {
            if (u.y != v.y || u.y == zero) return null
            mul(scale(mul(u.x,u.x), THREE), inv(scale(u.y,TWO)))
        } else mul(sub(v.y,u.y), inv(sub(v.x,u.x)))
        val x = sub(sub(mul(m,m),u.x),v.x)
        return RefTwist(x, sub(mul(m, sub(u.x,x)),u.y))
    }

    internal data class Jacobian(val x: RefFp2, val y: RefFp2, val z: RefFp2)

    internal fun double(t: Jacobian): Jacobian? {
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

    internal fun addMixed(t: Jacobian, q: RefTwist): Jacobian? {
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

    fun multiply(u: RefTwist?, k: BigInteger): RefTwist? {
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
        return RefTwist(mul(acc.x,zz),mul(mul(acc.y,zz),iz))
    }

    fun field(input: ByteArray, at: Int, width: Int): BigInteger {
        val k = readUnsigned(input, at, width)
        require(k < p)
        return k
    }

    fun field2(input: ByteArray, at: Int, width: Int, imaginaryFirst: Boolean): RefFp2 {
        val c = field(input, at, width)
        val d = field(input, at + width, width)
        return if (imaginaryFirst) RefFp2(d,c) else RefFp2(c,d)
    }

    fun read2(input: ByteArray, at: Int, width: Int, imaginaryFirst: Boolean): RefTwist? {
        val x = field2(input, at, width, imaginaryFirst)
        val y = field2(input, at + 2 * width, width, imaginaryFirst)
        if (x == zero && y == zero) return null
        require(mul(y,y) == ordinate2(x))
        return RefTwist(x,y)
    }

    fun encode2(q: RefTwist?): ByteArray {
        val out = ByteArray(256)
        if (q != null) {
            q.x.a.writeFixed(out, 0, 64)
            q.x.b.writeFixed(out, 64, 64)
            q.y.a.writeFixed(out, 128, 64)
            q.y.b.writeFixed(out, 192, 64)
        }
        return out
    }

    internal fun unit12() = Array(6) { if (it == 0) one else zero }

    // Accumulate each coefficient in Z before reducing it once modulo the field prime.
    internal fun product(x: Array<RefFp2>, y: Array<RefFp2>): Array<RefFp2> {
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
        return Array(6) { RefFp2(real[it].mod(p), imag[it].mod(p)) }
    }

    internal inner class MillerTerm(val g: RefAffine, q: RefTwist) {
        var accumulator: RefAffine? = g
        val qx = if (multiplyTwist) mul(q.x, invXi) else q.x
        val qy = if (multiplyTwist) mul(q.y, invXi) else q.y

        fun line(v: RefAffine?): Array<RefFp2> {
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
            accumulator = RefAffine(x, (slope * (u.x - x) - u.y).mod(p))
            val line = Array(6) { zero }
            line[0] = RefFp2((slope * u.x - u.y).mod(p), ZERO)
            line[if (multiplyTwist) 4 else 2] = scale(qx, slope.negate())
            line[3] = qy
            return line
        }
    }

    /** Shared reduced Tate pairing. Vertical denominators lie in Fp6 and vanish in the final power. */
    fun pairingCheck(points: List<Pair<RefAffine?, RefTwist?>>): Boolean {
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

internal object RefPairingCurves {
    val bn = RefPairingCurve(RefPrimeCurve(
        BigInteger("21888242871839275222246405745257275088696311157297823662689037894645226208583"),
        ZERO, THREE, BigInteger("21888242871839275222246405745257275088548364400416034343698204186575808495617")),
        RefFp2(BigInteger.valueOf(9),ONE),false)
    val bls = RefPairingCurve(RefPrimeCurve(
        hexInt("1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaaab"),
        ZERO, BigInteger.valueOf(4), hexInt("73eda753299d7d483339d80809a1d80553bda402fffe5bfeffffffff00000001")),
        RefFp2(ONE,ONE),true)
}


internal object RefKzg {
    internal val c = RefPairingCurves.bls
    internal val g = RefAffine(hexInt("17f1d3a73197d7942695638c4fa9ac0fc3688c4f9774b905a14e3a3f171bac586c55e83ff97a1aeffb3af00adb22c6bb"),
        hexInt("08b3f481e3aaa0f1a09e30ed741d8ae4fcf5e095d5d00af600db18cb2c04b3edd03cc744a2888ae40caa232946c5e7e1"))
    // The two monomial G2 points needed by the EIP-4844 single-opening verifier.
    internal val generator = setupPoint("93e02b6052719f607dacd3a088274f65596bd0d09920b61ab5da61bbdc7f5049334cf11213945d57e5ac7d055d042b7e024aa2b2f08f0a91260805272dc51051c6e47ad4fa403b02b4510b647ae3d1770bac0326a805bbefd48056c8c121bdb8")
    internal val monomial = setupPoint("b5bfd7dd8cdeb128843bc287230af38926187075cbfbefa81009a2ce615ac53d2914e5870cb452d2afaaab24f3499f72185cbfee53492714734429b7b38608e23926c911cceceac9a36851477ba4c60b087041de621000edc98edada20c1def2")

    internal fun setupPoint(hex: String): RefTwist {
        val bytes = unhex(hex)
        val high = bytes[0].toInt() and 32 != 0
        bytes[0] = (bytes[0].toInt() and 31).toByte()
        val x = c.field2(bytes,0,48,true)
        var y = checkNotNull(c.sqrt(c.ordinate2(x)))
        if (((if (y.b != ZERO) y.b else y.a).shiftLeft(1) > c.p) != high) y = c.neg(y)
        return RefTwist(x,y)
    }

    internal fun decompress(data: ByteArray, at: Int): RefAffine? {
        val raw = data.copyOfRange(at,at+48)
        val flags = raw[0].toInt() and 224
        require(flags and 128 != 0)
        raw[0] = (raw[0].toInt() and 31).toByte()
        val x = readUnsigned(raw,0,48)
        if (flags and 64 != 0) {
            require(flags == 192 && x == ZERO)
            return null
        }
        require(x < c.p)
        val square = (x * x % c.p * x + c.base.b) % c.p
        var y = square.modPow((c.p + ONE).shiftRight(2), c.p)
        require(y * y % c.p == square)
        if ((y.shiftLeft(1) > c.p) != (flags and 32 != 0)) y = c.p - y
        val g = RefAffine(x,y)
        require(c.base.mul(g,c.base.r) == null)
        return g
    }

    fun evaluate(input: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(input,96,48)
        val versioned = digest.digest()
        versioned[0] = 1
        for (i in versioned.indices) require(versioned[i] == input[i])
        val z = readUnsigned(input,32,32)
        val y = readUnsigned(input,64,32)
        require(z < c.base.r && y < c.base.r)
        val commitment = decompress(input,96)
        val proof = decompress(input,144)
        val lhs = c.base.add(commitment,c.base.neg(c.base.mul(g,y)))
        val zG2 = c.multiply(generator,z)
        val rhs = c.addPoint(monomial,zG2?.let { RefTwist(it.x,c.neg(it.y)) })
        require(c.pairingCheck(listOf(Pair(lhs,generator),Pair(c.base.neg(proof),rhs))))
        val out = ByteArray(64)
        out[30] = 16
        c.base.r.writeFixed(out,32,32)
        return out
    }
}

// RFC 9380, sections 6.6.2 and 8.8, appendices E.2 and E.3.
// Coefficients in ascending powers; monic denominator polynomials include the leading one.
internal object RefBlsMap {
    internal val c = RefPairingCurves.bls
    internal fun fp(a: String, b: String = "0") = RefFp2(hexInt(a), hexInt(b))
    internal val g1k1 = arrayOf(
        fp("11a05f2b1e833340b809101dd99815856b303e88a2d7005ff2627b56cdb4e2c85610c2d5f2e62d6eaeac1662734649b7"),
        fp("17294ed3e943ab2f0588bab22147a81c7c17e75b2f6a8417f565e33c70d1e86b4838f2a6f318c356e834eef1b3cb83bb"),
        fp("d54005db97678ec1d1048c5d10a9a1bce032473295983e56878e501ec68e25c958c3e3d2a09729fe0179f9dac9edcb0"),
        fp("1778e7166fcc6db74e0609d307e55412d7f5e4656a8dbf25f1b33289f1b330835336e25ce3107193c5b388641d9b6861"),
        fp("e99726a3199f4436642b4b3e4118e5499db995a1257fb3f086eeb65982fac18985a286f301e77c451154ce9ac8895d9"),
        fp("1630c3250d7313ff01d1201bf7a74ab5db3cb17dd952799b9ed3ab9097e68f90a0870d2dcae73d19cd13c1c66f652983"),
        fp("d6ed6553fe44d296a3726c38ae652bfb11586264f0f8ce19008e218f9c86b2a8da25128c1052ecaddd7f225a139ed84"),
        fp("17b81e7701abdbe2e8743884d1117e53356de5ab275b4db1a682c62ef0f2753339b7c8f8c8f475af9ccb5618e3f0c88e"),
        fp("80d3cf1f9a78fc47b90b33563be990dc43b756ce79f5574a2c596c928c5d1de4fa295f296b74e956d71986a8497e317"),
        fp("169b1f8e1bcfa7c42e0c37515d138f22dd2ecb803a0c5c99676314baf4bb1b7fa3190b2edc0327797f241067be390c9e"),
        fp("10321da079ce07e272d8ec09d2565b0dfa7dccdde6787f96d50af36003b14866f69b771f8c285decca67df3f1605fb7b"),
        fp("6e08c248e260e70bd1e962381edee3d31d79d7e22c837bc23c0bf1bc24c6b68c24b1b80b64d391fa9c8ba2e8ba2d229"))
    internal val g1k2 = arrayOf(
        fp("8ca8d548cff19ae18b2e62f4bd3fa6f01d5ef4ba35b48ba9c9588617fc8ac62b558d681be343df8993cf9fa40d21b1c"),
        fp("12561a5deb559c4348b4711298e536367041e8ca0cf0800c0126c2588c48bf5713daa8846cb026e9e5c8276ec82b3bff"),
        fp("b2962fe57a3225e8137e629bff2991f6f89416f5a718cd1fca64e00b11aceacd6a3d0967c94fedcfcc239ba5cb83e19"),
        fp("3425581a58ae2fec83aafef7c40eb545b08243f16b1655154cca8abc28d6fd04976d5243eecf5c4130de8938dc62cd8"),
        fp("13a8e162022914a80a6f1d5f43e7a07dffdfc759a12062bb8d6b44e833b306da9bd29ba81f35781d539d395b3532a21e"),
        fp("e7355f8e4e667b955390f7f0506c6e9395735e9ce9cad4d0a43bcef24b8982f7400d24bc4228f11c02df9a29f6304a5"),
        fp("772caacf16936190f3e0c63e0596721570f5799af53a1894e2e073062aede9cea73b3538f0de06cec2574496ee84a3a"),
        fp("14a7ac2a9d64a8b230b3f5b074cf01996e7f63c21bca68a81996e1cdf9822c580fa5b9489d11e2d311f7d99bbdcc5a5e"),
        fp("a10ecf6ada54f825e920b3dafc7a3cce07f8d1d7161366b74100da67f39883503826692abba43704776ec3a79a1d641"),
        fp("95fc13ab9e92ad4476d6e3eb3a56680f682b4ee96f7d03776df533978f31c1593174e4b4b7865002d6384d168ecdd0a"),
        c.one)
    internal val g1k3 = arrayOf(
        fp("90d97c81ba24ee0259d1f094980dcfa11ad138e48a869522b52af6c956543d3cd0c7aee9b3ba3c2be9845719707bb33"),
        fp("134996a104ee5811d51036d776fb46831223e96c254f383d0f906343eb67ad34d6c56711962fa8bfe097e75a2e41c696"),
        fp("cc786baa966e66f4a384c86a3b49942552e2d658a31ce2c344be4b91400da7d26d521628b00523b8dfe240c72de1f6"),
        fp("1f86376e8981c217898751ad8746757d42aa7b90eeb791c09e4a3ec03251cf9de405aba9ec61deca6355c77b0e5f4cb"),
        fp("8cc03fdefe0ff135caf4fe2a21529c4195536fbe3ce50b879833fd221351adc2ee7f8dc099040a841b6daecf2e8fedb"),
        fp("16603fca40634b6a2211e11db8f0a6a074a7d0d4afadb7bd76505c3d3ad5544e203f6326c95a807299b23ab13633a5f0"),
        fp("4ab0b9bcfac1bbcb2c977d027796b3ce75bb8ca2be184cb5231413c4d634f3747a87ac2460f415ec961f8855fe9d6f2"),
        fp("987c8d5333ab86fde9926bd2ca6c674170a05bfe3bdd81ffd038da6c26c842642f64550fedfe935a15e4ca31870fb29"),
        fp("9fc4018bd96684be88c9e221e4da1bb8f3abd16679dc26c1e8b6e6a1f20cabe69d65201c78607a360370e577bdba587"),
        fp("e1bba7a1186bdb5223abde7ada14a23c42a0ca7915af6fe06985e7ed1e4d43b9b3f7055dd4eba6f2bafaaebca731c30"),
        fp("19713e47937cd1be0dfd0b8f1d43fb93cd2fcbcb6caf493fd1183e416389e61031bf3a5cce3fbafce813711ad011c132"),
        fp("18b46a908f36f6deb918c143fed2edcc523559b8aaf0c2462e6bfe7f911f643249d9cdf41b44d606ce07c8a4d0074d8e"),
        fp("b182cac101b9399d155096004f53f447aa7b12a3426b08ec02710e807b4633f06c851c1919211f20d4c04f00b971ef8"),
        fp("245a394ad1eca9b72fc00ae7be315dc757b3b080d4c158013e6632d3c40659cc6cf90ad1c232a6442d9d3f5db980133"),
        fp("5c129645e44cf1102a159f748c4a3fc5e673d81d7e86568d9ab0f5d396a7ce46ba1049b6579afb7866b1e715475224b"),
        fp("15e6be4e990f03ce4ea50b3b42df2eb5cb181d8f84965a3957add4fa95af01b2b665027efec01c7704b456be69c8b604"))
    internal val g1k4 = arrayOf(
        fp("16112c4c3a9c98b252181140fad0eae9601a6de578980be6eec3232b5be72e7a07f3688ef60c206d01479253b03663c1"),
        fp("1962d75c2381201e1a0cbd6c43c348b885c84ff731c4d59ca4a10356f453e01f78a4260763529e3532f6102c2e49a03d"),
        fp("58df3306640da276faaae7d6e8eb15778c4855551ae7f310c35a5dd279cd2eca6757cd636f96f891e2538b53dbf67f2"),
        fp("16b7d288798e5395f20d23bf89edb4d1d115c5dbddbcd30e123da489e726af41727364f2c28297ada8d26d98445f5416"),
        fp("be0e079545f43e4b00cc912f8228ddcc6d19c9f0f69bbb0542eda0fc9dec916a20b15dc0fd2ededda39142311a5001d"),
        fp("8d9e5297186db2d9fb266eaac783182b70152c65550d881c5ecd87b6f0f5a6449f38db9dfa9cce202c6477faaf9b7ac"),
        fp("166007c08a99db2fc3ba8734ace9824b5eecfdfa8d0cf8ef5dd365bc400a0051d5fa9c01a58b1fb93d1a1399126a775c"),
        fp("16a3ef08be3ea7ea03bcddfabba6ff6ee5a4375efa1f4fd7feb34fd206357132b920f5b00801dee460ee415a15812ed9"),
        fp("1866c8ed336c61231a1be54fd1d74cc4f9fb0ce4c6af5920abc5750c4bf39b4852cfe2f7bb9248836b233d9d55535d4a"),
        fp("167a55cda70a6e1cea820597d94a84903216f763e13d87bb5308592e7ea7d4fbc7385ea3d529b35e346ef48bb8913f55"),
        fp("4d2f259eea405bd48f010a01ad2911d9c6dd039bb61a6290e591b36e636a5c871a5c29f4f83060400f8b49cba8f6aa8"),
        fp("accbb67481d033ff5852c1e48c50c477f94ff8aefce42d28c0f9a88cea7913516f968986f7ebbea9684b529e2561092"),
        fp("ad6b9514c767fe3c3613144b45f1496543346d98adf02267d5ceef9a00d9b8693000763e3b90ac11e99b138573345cc"),
        fp("2660400eb2e4f3b628bdd0d53cd76f2bf565b94e72927c1cb748df27942480e420517bd8714cc80d1fadc1326ed06f7"),
        fp("e0fa1d816ddc03e6b24255e0d7819c171c40f65e273b853324efcd6356caa205ca2f570f13497804415473a1d634b8f"),
        c.one)
    internal val g2k1 = arrayOf(
        fp("5c759507e8e333ebb5b7a9a47d7ed8532c52d39fd3a042a88b58423c50ae15d5c2638e343d9c71c6238aaaaaaaa97d6","5c759507e8e333ebb5b7a9a47d7ed8532c52d39fd3a042a88b58423c50ae15d5c2638e343d9c71c6238aaaaaaaa97d6"),
        fp("0","11560bf17baa99bc32126fced787c88f984f87adf7ae0c7f9a208c6b4f20a4181472aaa9cb8d555526a9ffffffffc71a"),
        fp("11560bf17baa99bc32126fced787c88f984f87adf7ae0c7f9a208c6b4f20a4181472aaa9cb8d555526a9ffffffffc71e","8ab05f8bdd54cde190937e76bc3e447cc27c3d6fbd7063fcd104635a790520c0a395554e5c6aaaa9354ffffffffe38d"),
        fp("171d6541fa38ccfaed6dea691f5fb614cb14b4e7f4e810aa22d6108f142b85757098e38d0f671c7188e2aaaaaaaa5ed1","0"))
    internal val g2k2 = arrayOf(
        fp("0","1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaa63"),
        fp("c","1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaa9f"),
        c.one)
    internal val g2k3 = arrayOf(
        fp("1530477c7ab4113b59a4c18b076d11930f7da5d4a07f649bf54439d87d27e500fc8c25ebf8c92f6812cfc71c71c6d706","1530477c7ab4113b59a4c18b076d11930f7da5d4a07f649bf54439d87d27e500fc8c25ebf8c92f6812cfc71c71c6d706"),
        fp("0","5c759507e8e333ebb5b7a9a47d7ed8532c52d39fd3a042a88b58423c50ae15d5c2638e343d9c71c6238aaaaaaaa97be"),
        fp("11560bf17baa99bc32126fced787c88f984f87adf7ae0c7f9a208c6b4f20a4181472aaa9cb8d555526a9ffffffffc71c","8ab05f8bdd54cde190937e76bc3e447cc27c3d6fbd7063fcd104635a790520c0a395554e5c6aaaa9354ffffffffe38f"),
        fp("124c9ad43b6cf79bfbf7043de3811ad0761b0f37a1e26286b0e977c69aa274524e79097a56dc4bd9e1b371c71c718b10","0"))
    internal val g2k4 = arrayOf(
        fp("1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffa8fb","1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffa8fb"),
        fp("0","1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffa9d3"),
        fp("12","1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaa99"),
        c.one)
    internal val g1A = fp("144698a3b8e9433d693a02c96d4982b0ea985383ee66a8d8e8981aefd881ac98936f8da0e0f97f5cf428082d584c1d")
    internal val g1B = fp("12e2908d11688030018b12e8753eee3b2016c1f0f24f4070a0b9c14fcef35ef55a23215a316ceaa5d1cc48e98e172be0")
    internal val g1H = hexInt("d201000000010001")
    internal val g2H = hexInt("bc69f08f2ee75b3584c6a0ea91b352888e2a8e9145ad7689986ff031508ffe1329c2f178731db956d82bf015d1212b02ec0ec69d7477c1ae954cbc06689f6a359894c0adebbf6b4e8020005aaa95551")

    internal fun poly(k: Array<RefFp2>, x: RefFp2): RefFp2 {
        var y = k.last()
        for (i in k.size - 2 downTo 0) y = c.add(c.mul(y,x), k[i])
        return y
    }

    internal fun sign(x: RefFp2) = if (x.a == ZERO) x.b.testBit(0) else x.a.testBit(0)

    internal fun swu(u: RefFp2, a: RefFp2, b: RefFp2, z: RefFp2, g1: Boolean): RefTwist {
        val t = c.mul(z, c.mul(u,u))
        val den = c.add(c.mul(t,t),t)
        val xNum = c.mul(b,c.add(den,c.one))
        val xDen = c.mul(a, if (den == c.zero) z else c.neg(den))
        var x = c.mul(xNum,c.inv(xDen))
        fun root(): RefFp2? {
            val y = c.sqrt(c.add(c.mul(c.add(c.mul(x,x),a),x),b))
            return if (g1 && y?.b != ZERO) null else y
        }
        var y = root()
        if (y == null) {
            x = c.mul(x,t)
            y = checkNotNull(root())
        }
        return RefTwist(x, if (sign(y) == sign(u)) y else c.neg(y))
    }

    internal fun iso(q: RefTwist, xn: Array<RefFp2>, xd: Array<RefFp2>, yn: Array<RefFp2>, yd: Array<RefFp2>): RefTwist? {
        val xDen = poly(xd,q.x)
        val yDen = poly(yd,q.x)
        if (xDen == c.zero || yDen == c.zero) return null
        val inverse = c.inv(c.mul(xDen,yDen))
        return RefTwist(c.mul(c.mul(poly(xn,q.x),yDen),inverse),
            c.mul(c.mul(c.mul(q.y,poly(yn,q.x)),xDen),inverse))
    }

    fun g1(u: RefFp2): RefAffine? {
        val q = swu(u,g1A,g1B,fp("b"),true)
        val r = iso(q,g1k1,g1k2,g1k3,g1k4) ?: return null
        return c.base.mul(RefAffine(r.x.a,r.y.a),g1H)
    }

    fun g2(u: RefFp2): RefTwist? {
        val q = swu(u,fp("0","f0"),fp("3f4","3f4"),c.neg(fp("2","1")),false)
        return c.multiply(iso(q,g2k1,g2k2,g2k3,g2k4),g2H)
    }
}

internal object RefPrecompiles {
    fun bn254(id: Int, input: ByteArray): ByteArray {
        val c = RefPairingCurves.bn
        return when (id) {
            6 -> c.base.encode(c.base.add(c.base.read(input,0,32),c.base.read(input,64,32)),32)
            7 -> c.base.encode(c.base.mul(c.base.read(input,0,32),readUnsigned(input,64,32)),32)
            else -> {
                val pairs = ArrayList<Pair<RefAffine?,RefTwist?>>(input.size / 192)
                for (i in input.indices step 192) {
                    val g = c.base.read(input,i,32)
                    val q = c.read2(input,i+64,32,true)
                    require(c.multiply(q,c.base.r) == null)
                    pairs.add(Pair(g,q))
                }
                booleanWord(c.pairingCheck(pairs))
            }
        }
    }

    fun bls(id: Int, input: ByteArray): ByteArray {
        val c = RefPairingCurves.bls
        return when (id) {
            11 -> c.base.encode(c.base.add(c.base.read(input,0,64),c.base.read(input,128,64)),64)
            12 -> {
                var sum: RefAffine? = null
                for (i in input.indices step 160) {
                    val g = c.base.read(input,i,64)
                    require(c.base.mul(g,c.base.r) == null)
                    sum = c.base.add(sum,c.base.mul(g,readUnsigned(input,i+128,32)))
                }
                c.base.encode(sum,64)
            }
            13 -> c.encode2(c.addPoint(c.read2(input,0,64,false),c.read2(input,256,64,false)))
            14 -> {
                var sum: RefTwist? = null
                for (i in input.indices step 288) {
                    val q = c.read2(input,i,64,false)
                    require(c.multiply(q,c.base.r) == null)
                    sum = c.addPoint(sum,c.multiply(q,readUnsigned(input,i+256,32)))
                }
                c.encode2(sum)
            }
            15 -> {
                val pairs = ArrayList<Pair<RefAffine?,RefTwist?>>(input.size / 384)
                for (i in input.indices step 384) {
                    val g = c.base.read(input,i,64)
                    val q = c.read2(input,i+128,64,false)
                    require(c.base.mul(g,c.base.r) == null && c.multiply(q,c.base.r) == null)
                    pairs.add(Pair(g,q))
                }
                booleanWord(c.pairingCheck(pairs))
            }
            16 -> c.base.encode(RefBlsMap.g1(RefFp2(c.field(input,0,64),ZERO)),64)
            else -> c.encode2(RefBlsMap.g2(c.field2(input,0,64,false)))
        }
    }

}
