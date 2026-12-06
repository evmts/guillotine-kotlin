package evm

import java.security.MessageDigest

internal object Kzg {
    private val c = PairingCurves.bls
    private val g = Affine(hexInt("17f1d3a73197d7942695638c4fa9ac0fc3688c4f9774b905a14e3a3f171bac586c55e83ff97a1aeffb3af00adb22c6bb"),
        hexInt("08b3f481e3aaa0f1a09e30ed741d8ae4fcf5e095d5d00af600db18cb2c04b3edd03cc744a2888ae40caa232946c5e7e1"))
    // The two monomial G2 points needed by the EIP-4844 single-opening verifier.
    private val generator = setupPoint("93e02b6052719f607dacd3a088274f65596bd0d09920b61ab5da61bbdc7f5049334cf11213945d57e5ac7d055d042b7e024aa2b2f08f0a91260805272dc51051c6e47ad4fa403b02b4510b647ae3d1770bac0326a805bbefd48056c8c121bdb8")
    private val monomial = setupPoint("b5bfd7dd8cdeb128843bc287230af38926187075cbfbefa81009a2ce615ac53d2914e5870cb452d2afaaab24f3499f72185cbfee53492714734429b7b38608e23926c911cceceac9a36851477ba4c60b087041de621000edc98edada20c1def2")

    private fun setupPoint(hex: String): TwistPoint {
        val bytes = unhex(hex)
        val high = bytes[0].toInt() and 32 != 0
        bytes[0] = (bytes[0].toInt() and 31).toByte()
        val x = c.field2(bytes,0,48,true)
        var y = checkNotNull(c.sqrt(c.ordinate2(x)))
        if (((if (y.b != ZERO) y.b else y.a).shiftLeft(1) > c.p) != high) y = c.neg(y)
        return TwistPoint(x,y)
    }

    private fun decompress(data: ByteArray, at: Int): Affine? {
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
        val g = Affine(x,y)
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
        val rhs = c.addPoint(monomial,zG2?.let { TwistPoint(it.x,c.neg(it.y)) })
        require(c.pairingCheck(listOf(Pair(lhs,generator),Pair(c.base.neg(proof),rhs))))
        val out = ByteArray(64)
        out[30] = 16
        c.base.r.writeFixed(out,32,32)
        return out
    }
}
