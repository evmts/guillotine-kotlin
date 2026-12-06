package evm

import java.math.BigInteger
import java.security.MessageDigest
import java.util.Random

/** Differential checks of the limb arithmetic against the BigInteger reference. */
object CryptoChecks {
    private val random = Random(0x6775696c6cL)
    private var compared = 0

    private fun reference(id: Int, input: ByteArray): ByteArray? = try {
        when (id) {
            1 -> RefSignatures.recover(input, Keccak())
            256 -> RefSignatures.p256Verify(input)
            6, 7, 8 -> RefPrecompiles.bn254(id, input)
            10 -> RefKzg.evaluate(input)
            else -> RefPrecompiles.bls(id, input)
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun actual(id: Int, input: ByteArray): ByteArray? {
        val result = Precompiles.run(id, input, Long.MAX_VALUE / 4, Fork.OSAKA)!!
        return if (result.success) result.output else null
    }

    private fun same(id: Int, input: ByteArray, label: String) {
        val want = reference(id, input)
        val got = actual(id, input)
        check(if (want == null) got == null else got != null && want.contentEquals(got)) {
            "precompile $id $label input=${input.hex()} want=${want?.hex()} got=${got?.hex()}"
        }
        compared++
    }

    private fun below(m: BigInteger): BigInteger = BigInteger(m.bitLength() + 8, random).mod(m)
    private fun word(v: BigInteger) = v.fixed(32)

    private fun fields() {
        val moduli = listOf(
            hexInt("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f"),
            hexInt("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"),
            hexInt("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"),
            hexInt("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"),
            BigInteger("21888242871839275222246405745257275088696311157297823662689037894645226208583"),
            hexInt("73eda753299d7d483339d80809a1d80553bda402fffe5bfeffffffff00000001"),
            hexInt("1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaaab"))
        val s = Arena()
        for (p in moduli) {
            val f = Fp.of(p)
            val bits = f.bits
            val len = if (p.bitLength() > 256) 48 else 32
            val a = s.take(f.w); val b = s.take(f.w); val r = s.take(f.w); val k = s.take(f.w)
            val out = ByteArray(len + 3)
            fun put(at: Int, v: BigInteger) = check(f.read(s, at, byteArrayOf(7) + v.fixed(len), 1, len))
            fun get(at: Int): BigInteger { out.fill(0); f.write(s, at, out, 2, len); check(out[0].toInt() == 0 && out[1].toInt() == 0 && out[len + 2].toInt() == 0); return BigInteger(1, out.copyOfRange(2, len + 2)) }
            val edge = listOf(ZERO, ONE, TWO, p - ONE, p - TWO, p.shiftRight(1), ONE.shiftLeft(p.bitLength() - 1))
            val maximum = ONE.shiftLeft(8 * len) - ONE
            check(!f.read(s, a, p.fixed(len), 0, len) && !f.read(s, a, (p + ONE).fixed(len), 0, len) &&
                !f.read(s, a, maximum.fixed(len), 0, len))
            check(f.read(s, a, byteArrayOf(0, 1), 0, len) && get(a) == ONE.shiftLeft(8 * (len - 2)))
            for (round in 0 until 600) {
                val x = if (round < 49) edge[round / 7] else below(p)
                val y = if (round < 49) edge[round % 7] else below(p)
                put(a, x); put(b, y)
                check(get(a) == x)
                f.mul(s, r, a, b); check(get(r) == x * y % p) { "mul $p $bits $x $y" }
                f.sqr(s, r, a); check(get(r) == x * x % p) { "sqr $p $bits $x" }
                f.add(s, r, a, b); check(get(r) == (x + y) % p) { "add $p $x $y" }
                f.sub(s, r, a, b); check(get(r) == (x - y).mod(p)) { "sub $p $x $y" }
                f.neg(s, r, a); check(get(r) == x.negate().mod(p))
                f.copy(s, r, a); f.mul(s, r, r, r); check(get(r) == x * x % p)
                f.copy(s, r, a); f.sqr(s, r, r); check(get(r) == x * x % p)
                f.copy(s, r, b); f.add(s, r, a, r); check(get(r) == (x + y) % p)
                f.copy(s, r, b); f.sub(s, r, a, r); check(get(r) == (x - y).mod(p))
                check(f.sgn0(s, a) == x.testBit(0) && f.largest(s, a) == (x.shiftLeft(1) > p))
                f.scalar(s, k, a)
                var packed = ZERO
                for (i in f.scalarLimbs - 1 downTo 0) packed = packed.shiftLeft(32).or(BigInteger.valueOf(s.m[k + i]))
                check(packed == x)
                f.inv(s, r, a)
                check(get(r) == if (x.signum() == 0) ZERO else x.modInverse(p)) { "inv $p $bits $x" }
                f.copy(s, r, a); f.inv(s, r, r)
                check(get(r) == if (x.signum() == 0) ZERO else x.modInverse(p))
                if (round % 8 == 0) {
                    f.invFermat(s, r, a)
                    check(get(r) == if (x.signum() == 0) ZERO else x.modInverse(p)) { "fermat $p $x" }
                    if (p.testBit(1)) {
                        val residue = x.signum() == 0 || x.modPow(p.shiftRight(1), p) == ONE
                        val found = f.sqrt(s, r, a)
                        check(found == residue && (!found || get(r) == x.modPow((p + ONE).shiftRight(2), p))) { "sqrt $p $x" }
                    }
                }
            }
            s.sp = 0
        }
    }

    private fun signatures() {
        val secp = RefSignatures.secp
        for (round in 0 until 80) {
            val z = BigInteger(256, random)
            val r = if (round % 9 == 8) BigInteger(256, random) else below(secp.r)
            val sig = below(secp.r)
            val v = if (round % 11 == 10) BigInteger.valueOf(random.nextInt(40).toLong()) else BigInteger.valueOf(27L + random.nextInt(2))
            same(1, word(z) + word(v) + word(r) + word(sig), "random")
        }
        val one = word(ONE)
        for (r in listOf(ZERO, ONE, secp.r - ONE, secp.r, secp.r + ONE, secp.p, ONE.shiftLeft(256) - ONE)) {
            for (sig in listOf(ZERO, ONE, secp.r - ONE, secp.r, ONE.shiftLeft(256) - ONE)) {
                for (z in listOf(ZERO, ONE, secp.r, ONE.shiftLeft(256) - ONE)) {
                    same(1, word(z) + word(BigInteger.valueOf(27)) + word(r) + word(sig), "edge")
                    same(1, word(z) + word(BigInteger.valueOf(28)) + word(r) + word(sig), "edge")
                }
            }
        }
        same(1, ByteArray(0), "empty")
        same(1, one + word(BigInteger.valueOf(27)) + one, "short")
        same(1, one + word(BigInteger.valueOf(27)) + one + one + one, "long")
        same(1, one + word(BigInteger.valueOf(27) + ONE.shiftLeft(64)) + one + one, "wide v")

        val curve = RefSignatures.p256
        val g = RefSignatures.p256G
        for (round in 0 until 40) {
            val d = below(curve.r - ONE) + ONE
            val q = curve.mul(g, d)!!
            val k = below(curve.r - ONE) + ONE
            val z = BigInteger(256, random)
            val r = curve.mul(g, k)!!.x.mod(curve.r)
            val sig = k.modInverse(curve.r) * (z + r * d) % curve.r
            val good = word(z) + word(r) + word(sig) + word(q.x) + word(q.y)
            same(256, good, "valid")
            check(actual(256, good)!!.size == 32)
            val bad = good.copyOf()
            val index = random.nextInt(160)
            bad[index] = (bad[index].toInt() xor (1 shl random.nextInt(8))).toByte()
            same(256, bad, "flipped")
            if (round < 6) {
                val special = listOf(ZERO, curve.r, curve.r + ONE, curve.p, ONE.shiftLeft(256) - ONE, curve.r - ONE)[round]
                same(256, word(z) + word(special) + word(sig) + word(q.x) + word(q.y), "r")
                same(256, word(z) + word(r) + word(special) + word(q.x) + word(q.y), "s")
                same(256, word(z) + word(r) + word(sig) + word(special) + word(q.y), "x")
                same(256, word(z) + word(r) + word(sig) + word(q.x) + word(special), "y")
                same(256, word(special) + word(r) + word(sig) + word(q.x) + word(q.y), "z")
            }
        }
        same(256, ByteArray(160), "zero")
        same(256, ByteArray(159), "short")
    }

    private fun twistPoint(c: RefPairingCurve, start: Long): RefTwist {
        var k = start
        while (true) {
            val x = RefFp2(BigInteger.valueOf(k), ONE)
            val square = c.ordinate2(x)
            val y = try { c.sqrt(square) } catch (_: ArithmeticException) { null }
            if (y != null && c.mul(y, y) == square) return RefTwist(x, y)
            k++
        }
    }

    private fun bn() {
        val c = RefPairingCurves.bn
        val p = c.p
        val order = c.base.r
        val g = RefAffine(ONE, TWO)
        fun g1(q: RefAffine?) = if (q == null) ByteArray(64) else word(q.x) + word(q.y)
        fun g2(q: RefTwist?) = if (q == null) ByteArray(128) else word(q.x.b) + word(q.x.a) + word(q.y.b) + word(q.y.a)
        val loose = twistPoint(c, 1)
        val h = c.multiply(loose, p.shiftLeft(1) - order)!!
        check(c.multiply(h, order) == null && c.multiply(loose, order) != null)
        val scalars = listOf(ZERO, ONE, TWO, order - ONE, order, order + ONE, ONE.shiftLeft(256) - ONE, p)
        val points = ArrayList<RefAffine?>()
        points.add(null); points.add(g)
        repeat(6) { points.add(c.base.mul(g, below(order))) }
        for (a in points) for (b in points) same(6, g1(a) + g1(b), "add")
        for (a in points) {
            same(6, g1(a) + g1(c.base.neg(a)), "inverse")
            for (k in scalars) same(7, g1(a) + word(k), "mul")
            repeat(3) { same(7, g1(a) + word(BigInteger(256, random)), "mul") }
        }
        val invalid = listOf(word(ONE) + word(ONE), word(p) + word(TWO), word(ONE) + word(p + TWO), word(ZERO) + word(ONE),
            word(ONE) + word(ZERO), word(p) + word(p), word(ONE.shiftLeft(256) - ONE) + word(TWO))
        for (bytes in invalid) {
            same(6, bytes + g1(g), "invalid")
            same(6, g1(g) + bytes, "invalid")
            same(7, bytes + word(TWO), "invalid")
            same(8, bytes + g2(h), "invalid")
        }
        same(6, ByteArray(0), "empty"); same(6, g1(g), "short"); same(6, g1(g) + g1(g) + g1(g), "long")
        same(7, g1(g), "short"); same(7, g1(g) + byteArrayOf(1), "short scalar")
        same(8, ByteArray(0), "empty")
        repeat(4) { round ->
            val a = below(order)
            val b = below(order)
            val pa = c.base.mul(g, a)
            val qb = c.multiply(h, b)
            val third = c.base.mul(g, (a * b).negate().mod(order))
            same(8, g1(pa) + g2(qb) + g1(third) + g2(h), "bilinear")
            same(8, g1(pa) + g2(qb) + g1(c.base.mul(g, a * b % order)) + g2(h), "unbalanced")
            same(8, g1(pa) + g2(qb), "single")
            if (round == 0) {
                same(8, g1(null) + g2(qb) + g1(pa) + g2(null), "infinite")
                same(8, g1(pa) + g2(qb) + g1(null) + g2(null) + g1(third) + g2(h), "padded")
                same(8, g1(pa) + g2(loose), "subgroup")
                same(8, g1(pa) + g2(c.multiply(loose, order)), "cofactor component")
                same(8, g1(pa) + g2(c.addPoint(h, c.multiply(loose, order))), "mixed component")
                same(8, g1(pa) + g2(RefTwist(h.x, c.neg(h.x))), "off curve")
                same(8, g1(pa) + word(p) + word(ZERO) + word(ZERO) + word(ZERO), "range")
                same(8, g1(pa) + g2(c.multiply(h, TWO)) + g1(c.base.mul(g, a)) + g2(c.multiply(h, order - TWO)), "double")
            }
        }
    }

    private fun bls() {
        val c = RefPairingCurves.bls
        val p = c.p
        val order = c.base.r
        fun fe(v: BigInteger) = v.fixed(64)
        fun g1(q: RefAffine?) = if (q == null) ByteArray(128) else fe(q.x) + fe(q.y)
        fun g2(q: RefTwist?) = if (q == null) ByteArray(256) else fe(q.x.a) + fe(q.x.b) + fe(q.y.a) + fe(q.y.b)
        val g = RefKzg.g
        val h = RefBlsMap.g2(RefFp2(BigInteger.valueOf(7), BigInteger.valueOf(11)))!!
        check(c.multiply(h, order) == null)
        var x = 1L
        var loose: RefAffine
        while (true) {
            val bx = BigInteger.valueOf(x++)
            val square = (bx.pow(3) + BigInteger.valueOf(4)).mod(p)
            val y = square.modPow((p + ONE).shiftRight(2), p)
            if (y * y % p == square) {
                loose = RefAffine(bx, y)
                if (c.base.mul(loose, order) != null) break
            }
        }
        val looseTwist = twistPoint(c, 1)
        check(c.multiply(looseTwist, order) != null)
        val points = ArrayList<RefAffine?>()
        points.add(null); points.add(g); points.add(loose)
        repeat(3) { points.add(c.base.mul(g, below(order))) }
        for (a in points) for (b in points) same(11, g1(a) + g1(b), "g1 add")
        for (a in points) same(11, g1(a) + g1(c.base.neg(a)), "g1 inverse")
        val twists = ArrayList<RefTwist?>()
        twists.add(null); twists.add(h); twists.add(looseTwist)
        repeat(2) { twists.add(c.multiply(h, below(order))) }
        for (a in twists) for (b in twists) same(13, g2(a) + g2(b), "g2 add")
        same(13, g2(h) + g2(RefTwist(h.x, c.neg(h.y))), "g2 inverse")
        val scalars = listOf(ZERO, ONE, order - ONE, order, ONE.shiftLeft(256) - ONE, BigInteger(256, random))
        for (k in scalars) {
            same(12, g1(g) + word(k), "g1 mul")
            same(14, g2(h) + word(k), "g2 mul")
        }
        same(12, g1(loose) + word(TWO), "g1 subgroup")
        same(14, g2(looseTwist) + word(TWO), "g2 subgroup")
        same(12, g1(c.base.mul(loose, order)) + word(TWO), "g1 cofactor component")
        same(14, g2(c.multiply(looseTwist, order)) + word(TWO), "g2 cofactor component")
        same(12, g1(c.base.add(g, c.base.mul(loose, order))) + word(TWO), "g1 mixed component")
        same(14, g2(c.addPoint(h, c.multiply(looseTwist, order))) + word(TWO), "g2 mixed component")
        var g1Many = ByteArray(0)
        var g2Many = ByteArray(0)
        for (i in 0 until 19) {
            val scalar = if (i == 5) ZERO else if (i == 6) order else BigInteger(256, random)
            g1Many += g1(if (i == 3) null else c.base.mul(g, below(order))) + word(scalar)
            if (i < 10) g2Many += g2(if (i == 2) null else c.multiply(h, below(order))) + word(scalar)
        }
        same(12, g1Many, "g1 msm batches")
        same(14, g2Many, "g2 msm batches")
        same(12, g1Many.copyOf(8 * 160), "g1 msm full batch")
        same(12, g1Many.copyOf(9 * 160), "g1 msm batch plus one")
        same(12, g1(null) + word(TWO) + g1(points[3]) + word(BigInteger(256, random)) + g1(points[4]) + word(BigInteger(256, random)), "g1 msm")
        same(14, g2(twists[3]) + word(BigInteger(256, random)) + g2(null) + word(TWO) + g2(twists[4]) + word(BigInteger(255, random)), "g2 msm")
        val invalid = listOf(fe(p) + fe(ONE), fe(ONE) + fe(ONE), fe(ONE.shiftLeft(384)) + fe(ZERO), fe(ZERO) + fe(TWO),
            fe(g.x + ONE.shiftLeft(511)) + fe(g.y), fe(g.x) + fe(p + g.y))
        for (bytes in invalid) {
            same(11, bytes + g1(g), "invalid")
            same(11, g1(g) + bytes, "invalid")
            same(12, bytes + word(TWO), "invalid")
            same(13, bytes + bytes + g2(h), "invalid")
            same(14, bytes + bytes + word(TWO), "invalid")
            same(15, bytes + g2(h), "invalid")
            same(15, g1(g) + bytes + bytes, "invalid")
            same(16, bytes.copyOfRange(0, 64), "invalid")
            same(17, bytes, "invalid")
        }
        val a = below(order)
        val b = below(order)
        val pa = c.base.mul(g, a)
        val qb = c.multiply(h, b)
        same(15, g1(pa) + g2(qb) + g1(c.base.mul(g, (a * b).negate().mod(order))) + g2(h), "bilinear")
        same(15, g1(pa) + g2(qb) + g1(c.base.mul(g, a * b % order)) + g2(h), "unbalanced")
        same(15, g1(pa) + g2(qb), "single")
        same(15, g1(null) + g2(qb) + g1(pa) + g2(null), "infinite")
        same(15, g1(loose) + g2(qb), "g1 subgroup")
        same(15, g1(pa) + g2(looseTwist), "g2 subgroup")
        for (u in listOf(ZERO, ONE, p - ONE, below(p), below(p), below(p))) same(16, fe(u), "map g1")
        for (u in listOf(Pair(ZERO, ZERO), Pair(ONE, ZERO), Pair(ZERO, ONE), Pair(below(p), below(p)), Pair(below(p), below(p))))
            same(17, fe(u.first) + fe(u.second), "map g2")

        // A constant polynomial opens anywhere with the identity proof.
        fun compressed(q: RefAffine?): ByteArray {
            if (q == null) return ByteArray(48).also { it[0] = 0xc0.toByte() }
            val out = q.x.fixed(48)
            out[0] = (out[0].toInt() or 0x80 or (if (q.y.shiftLeft(1) > p) 0x20 else 0)).toByte()
            return out
        }
        fun kzg(commitment: ByteArray, z: BigInteger, y: BigInteger, proof: ByteArray, label: String) {
            val hash = MessageDigest.getInstance("SHA-256").digest(commitment)
            hash[0] = 1
            same(10, hash + word(z) + word(y) + commitment + proof, label)
        }
        val value = below(order)
        val commitment = compressed(c.base.mul(g, value))
        kzg(commitment, below(order), value, compressed(null), "constant")
        check(actual(10, MessageDigest.getInstance("SHA-256").digest(commitment).also { it[0] = 1 } + word(TWO) + word(value) + commitment + compressed(null)) != null)
        kzg(commitment, below(order), value + ONE, compressed(null), "wrong value")
        kzg(commitment, below(order), value, compressed(pa), "wrong proof")
        kzg(compressed(null), below(order), ZERO, compressed(null), "zero")
        kzg(commitment, order, value, compressed(null), "z range")
        kzg(commitment, ONE, order, compressed(null), "y range")
        kzg(compressed(loose), ONE, ONE, compressed(null), "subgroup")
        kzg(commitment.copyOf().also { it[0] = (it[0].toInt() and 0x7f).toByte() }, ONE, value, compressed(null), "uncompressed flag")
        kzg(compressed(null).also { it[47] = 1 }, ONE, ZERO, compressed(null), "bad infinity")
        kzg(p.fixed(48).also { it[0] = (it[0].toInt() or 0x80).toByte() }, ONE, ZERO, compressed(null), "x range")
    }

    fun run() {
        fields()
        signatures()
        bn()
        bls()
        println("Passed $compared differential precompile comparisons and field checks")
    }
}
