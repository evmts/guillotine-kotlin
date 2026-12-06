package evm

import java.security.MessageDigest

/** EIP-4844 point evaluation. */
internal object Kzg {
    private val c = Bls12
    private val fp = c.fp
    private val fr = Fp(c.order)
    private val base: LongArray by lazy {
        c.g1.baseTable(c.generator.copyOfRange(0, 12), c.generator.copyOfRange(12, 24))
    }
    // The two monomial G2 points needed by the EIP-4844 single-opening verifier.
    private val generator = setupPoint("93e02b6052719f607dacd3a088274f65596bd0d09920b61ab5da61bbdc7f5049334cf11213945d57e5ac7d055d042b7e024aa2b2f08f0a91260805272dc51051c6e47ad4fa403b02b4510b647ae3d1770bac0326a805bbefd48056c8c121bdb8")
    private val monomial = setupPoint("b5bfd7dd8cdeb128843bc287230af38926187075cbfbefa81009a2ce615ac53d2914e5870cb452d2afaaab24f3499f72185cbfee53492714734429b7b38608e23926c911cceceac9a36851477ba4c60b087041de621000edc98edada20c1def2")

    /** Decompresses a trusted G2 point to affine limbs. */
    private fun setupPoint(hex: String): LongArray {
        val bytes = unhex(hex)
        val high = bytes[0].toInt() and 32 != 0
        bytes[0] = (bytes[0].toInt() and 31).toByte()
        val s = Arena()
        val f2 = c.f2
        val q = s.take(48)
        check(fp.read(s, q + 12, bytes, 0, 48) && fp.read(s, q, bytes, 48, 48))
        c.g2.rhs(s, q + 24, q)
        check(f2.sqrt(s, q + 24, q + 24))
        val part = if (fp.isZero(s, q + 36)) q + 24 else q + 36
        if (fp.largest(s, part) != high) f2.neg(s, q + 24, q + 24)
        check(c.g2.onCurve(s, q) && c.pairing.inG2(s, q))
        return s.m.copyOfRange(q, q + 48)
    }

    /** Reads a compressed G1 point into affine limbs. False for infinity. */
    private fun decompress(s: Arena, r: Int, data: ByteArray, at: Int): Boolean {
        val raw = s.bytes
        System.arraycopy(data, at, raw, 0, 48)
        val flags = raw[0].toInt() and 224
        require(flags and 128 != 0)
        raw[0] = (raw[0].toInt() and 31).toByte()
        val canonical = fp.read(s, r, raw, 0, 48)
        if (flags and 64 != 0) {
            require(flags == 192 && canonical && fp.isZero(s, r))
            return false
        }
        require(canonical)
        c.g1.rhs(s, r + 12, r)
        require(fp.sqrt(s, r + 12, r + 12))
        if (fp.largest(s, r + 12) != (flags and 32 != 0)) fp.neg(s, r + 12, r + 12)
        require(c.inG1(s, r))
        return true
    }

    fun evaluate(input: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(input, 96, 48)
        val versioned = digest.digest()
        versioned[0] = 1
        for (i in versioned.indices) require(versioned[i] == input[i])
        val s = Arena.get()
        val z = s.take(8)
        val y = s.take(8)
        val commitment = s.take(24)
        val proof = s.take(24)
        val sum = s.take(36)
        val pairs = s.take(2 * c.pairing.pairSize)
        require(fr.read(s, z, input, 32, 32) and fr.read(s, y, input, 64, 32))
        val hasCommitment = decompress(s, commitment, input, 96)
        val hasProof = decompress(s, proof, input, 144)
        // e(C - [y]G, G2) = e(proof, [tau - z]G2) rearranged so both G2 points are fixed:
        // e(C - [y]G + [z]proof, G2) e(-proof, [tau]G2) = 1.
        fr.neg(s, y, y)
        fr.raw(s, y, y)
        fr.raw(s, z, z)
        if (hasProof) c.g1.fromAffine(s, sum, proof) else c.g1.setInfinity(s, sum)
        c.g1.mulBase(s, sum, y, base, z, sum, 8)
        if (hasCommitment) c.g1.addMixed(s, sum, sum, commitment)
        var used = 0
        if (c.g1.toAffine(s, pairs, sum)) {
            System.arraycopy(generator, 0, s.m, pairs + 24, 48)
            used++
        }
        if (hasProof) {
            val pair = pairs + used * c.pairing.pairSize
            fp.copy(s, pair, proof)
            fp.neg(s, pair + 12, proof + 12)
            System.arraycopy(monomial, 0, s.m, pair + 24, 48)
            used++
        }
        require(c.pairing.check(s, pairs, used))
        val out = ByteArray(64)
        out[30] = 16
        c.order.writeFixed(out, 32, 32)
        return out
    }
}
