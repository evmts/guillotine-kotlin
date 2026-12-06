package evm

import java.math.BigInteger

internal val TWO = BigInteger.valueOf(2)
internal val THREE = BigInteger.valueOf(3)
internal fun hexInt(s: String) = BigInteger(s, 16)
internal fun readUnsigned(input: ByteArray, at: Int, n: Int): BigInteger {
    if (n == 0 || at >= input.size) return ZERO
    val used = minOf(input.size - at, n)
    return BigInteger(1, input.copyOfRange(at, at + used)).shiftLeft((n - used) * 8)
}
internal fun BigInteger.writeFixed(out: ByteArray, at: Int, len: Int) {
    val bytes = toByteArray()
    val n = minOf(bytes.size, len)
    System.arraycopy(bytes, bytes.size - n, out, at + len - n, n)
}

/** ECDSA over secp256k1 and P-256 on Montgomery limbs. Scalars and points are public. */
internal object Signatures {
    private val sp = Fp.of(hexInt("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f"))
    private val sn = Fp.of(hexInt("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"))
    private val seven = sp.constant(BigInteger.valueOf(7))
    private val secp = Curve(sp, false, seven)
    private val secpBase: LongArray by lazy {
        secp.baseTable(sp.constant(hexInt("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")),
            sp.constant(hexInt("483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8")))
    }
    private val pp = Fp.of(hexInt("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"))
    private val pn = Fp.of(hexInt("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"))
    private val p256 = Curve(pp, true, pp.constant(hexInt("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b")))
    private val p256Base: LongArray by lazy {
        p256.baseTable(pp.constant(hexInt("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296")),
            pp.constant(hexInt("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5")))
    }

    fun recover(input: ByteArray, keccak: Keccak): ByteArray = recover(input)

    fun recover(input: ByteArray): ByteArray {
        var high = 0
        for (i in 32 until 63) if (i < input.size) high = high or input[i].toInt()
        val v = if (input.size > 63) input[63].toInt() else 0
        if (high != 0 || (v != 27 && v != 28)) return EMPTY_PRECOMPILE_BYTES
        val s = Arena.get()
        val w = sp.w
        val r = s.take(w)
        val sig = s.take(w)
        val z = s.take(w)
        val u1 = s.take(w)
        val u2 = s.take(w)
        val point = s.take(3 * w)
        val affine = s.take(2 * w)
        if (!sn.read(s, r, input, 64, 32) || sn.isZero(s, r)) return EMPTY_PRECOMPILE_BYTES
        if (!sn.read(s, sig, input, 96, 32) || sn.isZero(s, sig)) return EMPTY_PRECOMPILE_BYTES
        sn.readReduced(s, z, input, 0, 32)
        sp.read(s, point, input, 64, 32)
        secp.rhs(s, affine, point)
        if (!sp.sqrt(s, point + w, affine)) return EMPTY_PRECOMPILE_BYTES
        if (sp.sgn0(s, point + w) == (v == 27)) sp.neg(s, point + w, point + w)
        sp.one(s, point + 2 * w)
        sn.inv(s, r, r)
        sn.mul(s, u1, z, r)
        sn.neg(s, u1, u1)
        sn.mul(s, u2, sig, r)
        sn.scalar(s, u1, u1)
        sn.scalar(s, u2, u2)
        secp.mulBase(s, point, u1, secpBase, u2, point, 8)
        if (!secp.toAffine(s, affine, point)) return EMPTY_PRECOMPILE_BYTES
        val encoded = s.bytes
        sp.write(s, affine, encoded, 0, 32)
        sp.write(s, affine + w, encoded, 32, 32)
        val out = ByteArray(32)
        s.keccak.hash(encoded, 0, 64, out, 0)
        out.fill(0, 0, 12)
        return out
    }

    fun p256Verify(input: ByteArray): ByteArray {
        if (input.size != 160) return EMPTY_PRECOMPILE_BYTES
        val s = Arena.get()
        val w = pp.w
        val r = s.take(w)
        val sig = s.take(w)
        val z = s.take(w)
        val u1 = s.take(w)
        val u2 = s.take(w)
        val point = s.take(3 * w)
        val affine = s.take(2 * w)
        if (!pn.read(s, r, input, 32, 32) || pn.isZero(s, r)) return EMPTY_PRECOMPILE_BYTES
        if (!pn.read(s, sig, input, 64, 32) || pn.isZero(s, sig)) return EMPTY_PRECOMPILE_BYTES
        if (!pp.read(s, affine, input, 96, 32) || !pp.read(s, affine + w, input, 128, 32) ||
            !p256.onCurve(s, affine)) return EMPTY_PRECOMPILE_BYTES
        pn.readReduced(s, z, input, 0, 32)
        pn.inv(s, sig, sig)
        pn.mul(s, u1, z, sig)
        pn.mul(s, u2, r, sig)
        pn.scalar(s, u1, u1)
        pn.scalar(s, u2, u2)
        p256.fromAffine(s, point, affine)
        p256.mulBase(s, point, u1, p256Base, u2, point, 8)
        if (!p256.toAffine(s, affine, point)) return EMPTY_PRECOMPILE_BYTES
        // The affine x is below p < 2n, so one subtraction reduces it modulo n.
        pp.raw(s, u1, affine)
        pn.reduceRaw(s, u1)
        pn.raw(s, u2, r)
        val m = s.m
        var difference = 0L
        for (i in 0 until w) difference = difference or (m[u1 + i] xor m[u2 + i])
        return if (difference == 0L) booleanWord(true) else EMPTY_PRECOMPILE_BYTES
    }
}

internal fun booleanWord(value: Boolean): ByteArray = ByteArray(32).also { if (value) it[31] = 1 }
internal val EMPTY_PRECOMPILE_BYTES = ByteArray(0)
