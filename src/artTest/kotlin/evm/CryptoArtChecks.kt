@file:Suppress("DEPRECATION")

package evm

import android.os.Debug
import java.io.File
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

@Volatile private var sink: Any? = null
@Volatile private var sinkLong = 0L

private fun median(samples: LongArray): Long { samples.sort(); return samples[samples.size / 2] }

private inline fun measure(label: String, warmups: Int, rounds: Int, block: () -> Unit) {
    repeat(warmups) { block() }
    val times = LongArray(rounds)
    for (i in 0 until rounds) {
        val start = System.nanoTime()
        block()
        times[i] = System.nanoTime() - start
    }
    Debug.startAllocCounting()
    val objects = Debug.getThreadAllocCount()
    val bytes = Debug.getThreadAllocSize()
    repeat(8) { block() }
    val objectsPerCall = (Debug.getThreadAllocCount() - objects) / 8.0
    val bytesPerCall = (Debug.getThreadAllocSize() - bytes) / 8.0
    Debug.stopAllocCounting()
    println("ART $label median_us=${median(times) / 1000.0} objects_per_call=$objectsPerCall bytes_per_call=$bytesPerCall")
}

private const val MASK = 0xffff_ffffL
private fun below(a: Long, b: Long) = (a xor Long.MIN_VALUE) < (b xor Long.MIN_VALUE)

/** Comparison point: four 64-bit limbs with a split 32-bit high multiply. */
private fun montgomery4(a: LongArray, b: LongArray, p: LongArray, k: Long, out: LongArray) {
    var t0 = 0L; var t1 = 0L; var t2 = 0L; var t3 = 0L; var t4 = 0L
    for (i in 0..3) {
        val bi = b[i]
        var carry = 0L
        var lo = a[0] * bi; var hi = U256.mulHighUnsigned(a[0], bi)
        var x = t0 + lo; if (below(x, lo)) hi++; t0 = x; carry = hi
        lo = a[1] * bi; hi = U256.mulHighUnsigned(a[1], bi)
        x = t1 + lo; if (below(x, lo)) hi++; x += carry; if (below(x, carry)) hi++; t1 = x; carry = hi
        lo = a[2] * bi; hi = U256.mulHighUnsigned(a[2], bi)
        x = t2 + lo; if (below(x, lo)) hi++; x += carry; if (below(x, carry)) hi++; t2 = x; carry = hi
        lo = a[3] * bi; hi = U256.mulHighUnsigned(a[3], bi)
        x = t3 + lo; if (below(x, lo)) hi++; x += carry; if (below(x, carry)) hi++; t3 = x; carry = hi
        x = t4 + carry
        val top = if (below(x, carry)) 1L else 0L
        t4 = x
        val q = t0 * k
        lo = q * p[0]; hi = U256.mulHighUnsigned(q, p[0])
        x = t0 + lo; if (below(x, lo)) hi++; carry = hi
        lo = q * p[1]; hi = U256.mulHighUnsigned(q, p[1])
        x = t1 + lo; if (below(x, lo)) hi++; x += carry; if (below(x, carry)) hi++; t0 = x; carry = hi
        lo = q * p[2]; hi = U256.mulHighUnsigned(q, p[2])
        x = t2 + lo; if (below(x, lo)) hi++; x += carry; if (below(x, carry)) hi++; t1 = x; carry = hi
        lo = q * p[3]; hi = U256.mulHighUnsigned(q, p[3])
        x = t3 + lo; if (below(x, lo)) hi++; x += carry; if (below(x, carry)) hi++; t2 = x; carry = hi
        x = t4 + carry
        t3 = x
        t4 = top + if (below(x, carry)) 1L else 0L
    }
    out[0] = t0; out[1] = t1; out[2] = t2; out[3] = t3; out[4] = t4
}

private fun der(r: BigInteger, s: BigInteger): ByteArray {
    val a = r.toByteArray()
    val b = s.toByteArray()
    return byteArrayOf(0x30, (a.size + b.size + 4).toByte(), 2, a.size.toByte()) + a + byteArrayOf(2, b.size.toByte()) + b
}

fun main(args: Array<String>) {
    Debug.startAllocCounting()
    val before = Debug.getThreadAllocCount()
    repeat(100) { sink = ByteArray(64) }
    check(Debug.getThreadAllocCount() - before >= 100) { "ART thread allocation counter is inactive" }
    Debug.stopAllocCounting()

    // Field multiplication representations on this runtime.
    val bn = BigInteger("21888242871839275222246405745257275088696311157297823662689037894645226208583")
    val blsPrime = hexInt("1a0111ea397fe69a4b1ba7b6434bacd764774b84f38512bf6730d2a0f6b0f6241eabfffeb153ffffb9feffffffffaaab")
    val arena = Arena()
    val secp = hexInt("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f")
    val p256Prime = hexInt("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff")
    for ((prime, label) in listOf(bn to "bn254", secp to "secp256k1", p256Prime to "p256", blsPrime to "bls12_381")) {
        val field = Fp.of(prime)
        val bits = field.bits
        val len = if (prime.bitLength() > 256) 48 else 32
        val x = arena.take(field.w); val y = arena.take(field.w); val z = arena.take(field.w)
        check(field.read(arena, x, prime.subtract(BigInteger.valueOf(12345)).fixed(len), 0, len))
        check(field.read(arena, y, prime.shiftRight(1).fixed(len), 0, len))
        val name = "${label}_${field.w}x$bits"
        measure("mont_${name}_100k_mul", 20, 21) { repeat(100_000) { field.mul(arena, x, x, y) } }
        measure("mont_${name}_100k_sqr", 20, 21) { repeat(100_000) { field.sqr(arena, x, x) } }
        measure("mont_${name}_100k_add", 20, 21) { repeat(100_000) { field.add(arena, x, x, y) } }
        measure("mont_${name}_1k_inv_divsteps", 20, 21) { repeat(1_000) { field.inv(arena, z, x); field.add(arena, x, x, z) } }
        measure("mont_${name}_100_inv_fermat", 5, 11) { repeat(100) { field.invFermat(arena, z, x); field.add(arena, x, x, z) } }
    }
    val a4 = LongArray(4) { bn.subtract(BigInteger.valueOf(12345)).shiftRight(64 * it).toLong() }
    val b4 = LongArray(4) { bn.shiftRight(1).shiftRight(64 * it).toLong() }
    val p4 = LongArray(4) { bn.shiftRight(64 * it).toLong() }
    val k4 = bn.modInverse(BigInteger.ONE.shiftLeft(64)).negate().toLong()
    val out4 = LongArray(5)
    measure("mont_254bit_4x64_split_100k_mul", 20, 21) {
        repeat(100_000) { montgomery4(a4, b4, p4, k4, out4); a4[0] = out4[0]; a4[1] = out4[1]; a4[2] = out4[2]; a4[3] = out4[3] and Long.MAX_VALUE.ushr(2) }
    }
    val big = bn.shiftRight(1)
    var acc = bn.subtract(BigInteger.valueOf(12345))
    measure("biginteger_254_1k_mulmod", 20, 21) { repeat(1_000) { acc = acc.multiply(big).mod(bn) } }
    sink = acc

    var p256: ByteArray? = null
    for (line in File(args[0]).readLines()) {
        val row = line.split('\t')
        val id = row[1].toInt()
        val input = unhex(row[2])
        if (id == 256) p256 = input
        val expected = Precompiles.run(id, input, 100_000_000, Fork.OSAKA)!!
        check(expected.success) { row[0] }
        val heavy = id == 8 || id == 10
        measure("precompile_${row[0]}", if (heavy) 30 else 300, 21) {
            val result = Precompiles.run(id, input, 100_000_000, Fork.OSAKA)!!
            sinkLong += result.output.size
        }
    }

    val input = checkNotNull(p256) { "p256verify workload missing" }
    fun word(at: Int) = BigInteger(1, input.copyOfRange(at, at + 32))
    val parameters = AlgorithmParameters.getInstance("EC")
    parameters.init(ECGenParameterSpec("secp256r1"))
    val spec = parameters.getParameterSpec(ECParameterSpec::class.java)
    val factory = KeyFactory.getInstance("EC")
    val signature = der(word(32), word(64))
    val digest = input.copyOfRange(0, 32)
    var provider = ""
    fun verify(): Boolean {
        val key = factory.generatePublic(ECPublicKeySpec(ECPoint(word(96), word(128)), spec))
        val verifier = Signature.getInstance("NONEwithECDSA")
        verifier.initVerify(key)
        verifier.update(digest)
        provider = verifier.provider.name
        return verifier.verify(signature)
    }
    check(verify()) { "JCA rejected the workload signature" }
    measure("jca_p256_verify", 300, 21) { check(verify()) }
    println("ART jca_provider=$provider")
}
