package evm

import java.math.BigInteger

/** alt_bn128 precompiles (EIP-196, EIP-197). */
internal object Bn254 {
    private val seed = BigInteger.valueOf(4965661367192848881L)
    private val fp = Fp.of(BigInteger("21888242871839275222246405745257275088696311157297823662689037894645226208583"))
    private val pairing = Pairing(fp, 3, true, false, seed.multiply(BigInteger.valueOf(6)).add(TWO), false,
        seed.toLong(), true, seed)
    private val g1 = pairing.g1
    private val g2 = pairing.g2
    private val f2 = pairing.f2

    private val n = fp.w

    /** Reads an affine point. False for the encoding of infinity. */
    private fun readG1(s: Arena, r: Int, input: ByteArray, at: Int): Boolean {
        val okX = fp.read(s, r, input, at, 32)
        val okY = fp.read(s, r + n, input, at + 32, 32)
        require(okX && okY)
        if (fp.isZero(s, r) && fp.isZero(s, r + n)) return false
        require(g1.onCurve(s, r))
        return true
    }

    private fun encode(s: Arena, p: Int): ByteArray {
        val out = ByteArray(64)
        val t = s.take(2 * n)
        if (g1.toAffine(s, t, p)) {
            fp.write(s, t, out, 0, 32)
            fp.write(s, t + n, out, 32, 32)
        }
        return out
    }

    fun add(input: ByteArray): ByteArray {
        val s = Arena.get()
        val a = s.take(2 * n)
        val b = s.take(2 * n)
        val p = s.take(3 * n)
        val first = readG1(s, a, input, 0)
        val second = readG1(s, b, input, 64)
        if (first) g1.fromAffine(s, p, a) else g1.setInfinity(s, p)
        if (second) g1.addMixed(s, p, p, b)
        return encode(s, p)
    }

    fun mul(input: ByteArray): ByteArray {
        val s = Arena.get()
        val a = s.take(2 * n)
        val k = s.take(8)
        val p = s.take(3 * n)
        if (readG1(s, a, input, 0)) g1.fromAffine(s, p, a) else g1.setInfinity(s, p)
        readScalar(s, k, input, 64)
        g1.mul(s, p, p, k, 8)
        return encode(s, p)
    }

    fun pairing(input: ByteArray): ByteArray {
        val s = Arena.get()
        val count = input.size / 192
        s.reserve(count * pairing.pairSize + 8192)
        val pairs = s.take(count * pairing.pairSize)
        var used = 0
        for (i in 0 until count) {
            val at = i * 192
            val pair = pairs + used * pairing.pairSize
            val q = pair + 2 * n
            val first = readG1(s, pair, input, at)
            val ok = fp.read(s, q + n, input, at + 64, 32) and fp.read(s, q, input, at + 96, 32) and
                fp.read(s, q + 3 * n, input, at + 128, 32) and fp.read(s, q + 2 * n, input, at + 160, 32)
            require(ok)
            val second = !(f2.isZero(s, q) && f2.isZero(s, q + 2 * n))
            if (second) require(g2.onCurve(s, q) && pairing.inG2(s, q))
            if (first && second) used++
        }
        return booleanWord(pairing.check(s, pairs, used))
    }
}

/** BLS12-381 precompiles (EIP-2537) and the shared curve for EIP-4844. */
internal object Bls12 {
    val order = hexInt("73eda753299d7d483339d80809a1d80553bda402fffe5bfeffffffff00000001")
    private val seed = hexInt("d201000000010000")
    val fp = Fp.of(hexInt("1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaaab"))
    val pairing = Pairing(fp, 4, false, true, seed, true, seed.toLong(), false, seed)
    val g1 = pairing.g1
    val g2 = pairing.g2
    val f2 = pairing.f2
    val seedLimbs = scalarLimbs(seed)
    private val seedSquared = scalarLimbs(seed.multiply(seed))
    val n = fp.w
    val generator: LongArray = fp.constant(hexInt("17f1d3a73197d7942695638c4fa9ac0fc3688c4f9774b905a14e3a3f171bac586c55e83ff97a1aeffb3af00adb22c6bb")) +
        fp.constant(hexInt("08b3f481e3aaa0f1a09e30ed741d8ae4fcf5e095d5d00af600db18cb2c04b3edd03cc744a2888ae40caa232946c5e7e1"))
    // phi(x, y) = (beta x, y) acts on the order-r subgroup as [-x^2], and
    // phi^2 + phi + 1 = 0 with x^4 - x^2 + 1 = r makes the test exact.
    private val beta: LongArray

    init {
        val p = fp.modulus
        val root = p.subtract(THREE).modPow(p.add(ONE).shiftRight(2), p)
        val candidate = root.subtract(ONE).multiply(TWO.modInverse(p)).mod(p)
        val s = Arena()
        val g = s.take(2 * n)
        System.arraycopy(generator, 0, s.m, g, 2 * n)
        val first = fp.constant(candidate)
        val second = fp.constant(candidate.multiply(candidate).mod(p))
        val matchesFirst = endomorphismTest(s, g, first)
        val matchesSecond = endomorphismTest(s, g, second)
        check(matchesFirst != matchesSecond)
        beta = if (matchesFirst) first else second
    }

    private fun endomorphismTest(s: Arena, p: Int, coefficient: LongArray): Boolean {
        val t = s.take(g1.size + 2 * n)
        g1.fromAffine(s, t, p)
        g1.mulConst(s, t, t, seedSquared)
        fp.mulConst(s, t + g1.size, p, coefficient)
        fp.neg(s, t + g1.size + n, p + n)
        val ok = g1.equalsAffine(s, t, t + g1.size)
        s.sp = t
        return ok
    }

    fun inG1(s: Arena, p: Int): Boolean = endomorphismTest(s, p, beta)

    private fun readFp(s: Arena, r: Int, input: ByteArray, at: Int): Boolean {
        var high = 0
        for (i in at until at + 16) high = high or input[i].toInt()
        return (high == 0) and fp.read(s, r, input, at + 16, 48)
    }

    fun readField(s: Arena, r: Int, input: ByteArray, at: Int) = require(readFp(s, r, input, at))

    fun readG1(s: Arena, r: Int, input: ByteArray, at: Int): Boolean {
        val ok = readFp(s, r, input, at) and readFp(s, r + n, input, at + 64)
        require(ok)
        if (fp.isZero(s, r) && fp.isZero(s, r + n)) return false
        require(g1.onCurve(s, r))
        return true
    }

    fun readG2(s: Arena, r: Int, input: ByteArray, at: Int): Boolean {
        val ok = readFp(s, r, input, at) and readFp(s, r + n, input, at + 64) and
            readFp(s, r + 2 * n, input, at + 128) and readFp(s, r + 3 * n, input, at + 192)
        require(ok)
        if (f2.isZero(s, r) && f2.isZero(s, r + 2 * n)) return false
        require(g2.onCurve(s, r))
        return true
    }

    fun encodeG1(s: Arena, p: Int): ByteArray {
        val out = ByteArray(128)
        val t = s.take(2 * n)
        if (g1.toAffine(s, t, p)) {
            fp.write(s, t, out, 0, 64)
            fp.write(s, t + n, out, 64, 64)
        }
        return out
    }

    fun encodeG2(s: Arena, p: Int): ByteArray {
        val out = ByteArray(256)
        val t = s.take(4 * n)
        if (g2.toAffine(s, t, p)) for (i in 0..3) fp.write(s, t + n * i, out, 64 * i, 64)
        return out
    }

    fun g1Add(input: ByteArray): ByteArray {
        val s = Arena.get()
        val a = s.take(2 * n)
        val b = s.take(2 * n)
        val p = s.take(3 * n)
        val first = readG1(s, a, input, 0)
        val second = readG1(s, b, input, 128)
        if (first) g1.fromAffine(s, p, a) else g1.setInfinity(s, p)
        if (second) g1.addMixed(s, p, p, b)
        return encodeG1(s, p)
    }

    fun g1Msm(input: ByteArray): ByteArray {
        val s = Arena.get()
        val a = s.take(2 * n)
        val scalars = s.take(8 * Curve.BATCH)
        val points = s.take(Curve.BATCH * g1.size)
        val sum = s.take(g1.size)
        g1.setInfinity(s, sum)
        var held = 0
        for (at in input.indices step 160) {
            if (!readG1(s, a, input, at)) continue
            require(inG1(s, a))
            g1.fromAffine(s, points + held * g1.size, a)
            readScalar(s, scalars + 8 * held, input, at + 128)
            if (++held == Curve.BATCH) {
                g1.mulMany(s, sum, points, scalars, held)
                held = 0
            }
        }
        if (held != 0) g1.mulMany(s, sum, points, scalars, held)
        return encodeG1(s, sum)
    }

    fun g2Add(input: ByteArray): ByteArray {
        val s = Arena.get()
        val a = s.take(4 * n)
        val b = s.take(4 * n)
        val p = s.take(6 * n)
        val first = readG2(s, a, input, 0)
        val second = readG2(s, b, input, 256)
        if (first) g2.fromAffine(s, p, a) else g2.setInfinity(s, p)
        if (second) g2.addMixed(s, p, p, b)
        return encodeG2(s, p)
    }

    fun g2Msm(input: ByteArray): ByteArray {
        val s = Arena.get()
        val a = s.take(4 * n)
        val scalars = s.take(8 * Curve.BATCH)
        val points = s.take(Curve.BATCH * g2.size)
        val sum = s.take(g2.size)
        g2.setInfinity(s, sum)
        var held = 0
        for (at in input.indices step 288) {
            if (!readG2(s, a, input, at)) continue
            require(pairing.inG2(s, a))
            g2.fromAffine(s, points + held * g2.size, a)
            readScalar(s, scalars + 8 * held, input, at + 256)
            if (++held == Curve.BATCH) {
                g2.mulMany(s, sum, points, scalars, held)
                held = 0
            }
        }
        if (held != 0) g2.mulMany(s, sum, points, scalars, held)
        return encodeG2(s, sum)
    }

    fun pairing(input: ByteArray): ByteArray {
        val s = Arena.get()
        val count = input.size / 384
        s.reserve(count * pairing.pairSize + 16384)
        val pairs = s.take(count * pairing.pairSize)
        var used = 0
        for (i in 0 until count) {
            val pair = pairs + used * pairing.pairSize
            val first = readG1(s, pair, input, i * 384)
            val second = readG2(s, pair + 2 * n, input, i * 384 + 128)
            if (first) require(inG1(s, pair))
            if (second) require(pairing.inG2(s, pair + 2 * n))
            if (first && second) used++
        }
        return booleanWord(pairing.check(s, pairs, used))
    }
}
