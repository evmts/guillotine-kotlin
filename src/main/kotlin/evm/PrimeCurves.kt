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

internal data class Affine(val x: BigInteger, val y: BigInteger)

/** Nullable affine points represent infinity. Only used for public precompile inputs. */
internal class PrimeCurve(val p: BigInteger, val a: BigInteger, val b: BigInteger, val r: BigInteger) {
    fun contains(x: BigInteger, y: BigInteger): Boolean =
        x >= ZERO && x < p && y >= ZERO && y < p && y * y % p == (x * x % p * x + a * x + b).mod(p)

    fun add(u: Affine?, v: Affine?): Affine? {
        if (u == null) return v
        if (v == null) return u
        val m = if (u.x == v.x) {
            if (u.y != v.y || u.y == ZERO) return null
            (THREE * u.x * u.x + a) * u.y.shiftLeft(1).modInverse(p) % p
        } else (v.y - u.y).multiply((v.x - u.x).modInverse(p)).mod(p)
        val x = (m * m - u.x - v.x).mod(p)
        return Affine(x, (m * (u.x - x) - u.y).mod(p))
    }

    // Jacobian (X:Y:Z) maps to (X/Z^2, Y/Z^3). Each multiply pays for one inversion.
    private data class Jacobian(val x: BigInteger, val y: BigInteger, val z: BigInteger)

    private fun double(t: Jacobian): Jacobian? {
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

    private fun addMixed(t: Jacobian, u: Affine): Jacobian? {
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

    fun mul(u: Affine?, k: BigInteger): Affine? {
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
        return Affine(t.x * zz % p, t.y * zz % p * iz % p)
    }

    fun neg(point: Affine?): Affine? = point?.let { Affine(it.x, it.y.negate().mod(p)) }

    fun read(input: ByteArray, at: Int, width: Int): Affine? {
        val x = readUnsigned(input, at, width)
        val y = readUnsigned(input, at + width, width)
        if (x == ZERO && y == ZERO) return null
        require(contains(x, y))
        return Affine(x, y)
    }

    fun encode(point: Affine?, width: Int): ByteArray {
        val out = ByteArray(width * 2)
        point?.x?.writeFixed(out, 0, width)
        point?.y?.writeFixed(out, width, width)
        return out
    }
}

internal object Signatures {
    private val secp = PrimeCurve(
        hexInt("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f"), ZERO, BigInteger.valueOf(7),
        hexInt("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"))
    private val secpG = Affine(hexInt("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"),
        hexInt("483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8"))
    private val p256 = PrimeCurve(
        hexInt("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"), THREE.negate(),
        hexInt("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b"),
        hexInt("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"))
    private val p256G = Affine(hexInt("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"),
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
        val publicKey = secp.add(secp.mul(Affine(r, y), s * inverse % secp.r),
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
        val q = Affine(readUnsigned(input, 96, 32), readUnsigned(input, 128, 32))
        if (!p256.contains(q.x, q.y)) return EMPTY_PRECOMPILE_BYTES
        val w = s.modInverse(p256.r)
        val z = readUnsigned(input, 0, 32)
        val result = p256.add(p256.mul(p256G, z * w % p256.r), p256.mul(q, r * w % p256.r))
        return if (result != null && result.x % p256.r == r) booleanWord(true) else EMPTY_PRECOMPILE_BYTES
    }
}

internal fun booleanWord(value: Boolean): ByteArray = ByteArray(32).also { if (value) it[31] = 1 }
internal val EMPTY_PRECOMPILE_BYTES = ByteArray(0)
