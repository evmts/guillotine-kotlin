package evm

import java.math.BigInteger
import java.util.Random

/** Differential checks use BigInteger only in the test binary. */
object MathChecks {
    private val one = BigInteger.ONE
    private val zero = BigInteger.ZERO
    private val modulo = one.shiftLeft(256)
    private val mask = modulo.subtract(one)

    fun run() {
        val machine = U256()
        val random = Random(56473L)
        val words = LongArray(12)
        val special = listOf(zero, one, BigInteger.valueOf(2), one.shiftLeft(32).subtract(one),
            one.shiftLeft(64).subtract(one), one.shiftLeft(64), one.shiftLeft(255), mask)
        for (a in special) {
            for (b in special) checkPair(machine, words, a, b, mask)
        }
        repeat(3000) {
            val a = BigInteger(random.nextInt(257), random)
            val b = BigInteger(random.nextInt(257), random)
            val m = BigInteger(random.nextInt(257), random)
            checkPair(machine, words, a, b, m)
        }
        // One-limb divisors and moduli take the 128-by-64 path, including top-bit-set digits.
        repeat(6000) {
            val a = BigInteger(random.nextInt(257), random)
            var b = BigInteger(random.nextInt(65), random)
            var m = BigInteger(random.nextInt(65), random)
            if (it % 3 == 0) { b = b.setBit(63); m = m.setBit(63) }
            if (it % 7 == 0) b = b.or(one.shiftLeft(64).subtract(one).shiftRight(random.nextInt(8)))
            checkPair(machine, words, a, b, m)
            checkPair(machine, words, mask.subtract(a), b, m)
        }
        for (k in listOf(1L, 2L, 3L, 7L, 10L, 1000L, 65537L, (1L shl 31) - 1)) for (value in special) {
            write(words, 0, value)
            machine.divSmall(words, 0, k)
            check(read(words, 0) == value / BigInteger.valueOf(k)) { "divSmall $value / $k" }
        }

        for (count in listOf(0, 1, 7, 8, 15, 31, 32, 63, 64, 127, 128, 191, 192, 255, 256, 257)) {
            val amount = BigInteger.valueOf(count.toLong())
            for (value in special) {
                checkBinary(machine, words, 0x1b, amount, value, value.shiftLeft(count))
                checkBinary(machine, words, 0x1c, amount, value, value.shiftRight(count))
                checkBinary(machine, words, 0x1d, amount, value, signed(value).shiftRight(count))
                val byte = if (count >= 32) zero else value.shiftRight(8 * (31 - count)).and(BigInteger.valueOf(255))
                checkBinary(machine, words, 0x1a, amount, value, byte)
                val extend = if (count >= 31) value else {
                    val size = 8 * (1 + count)
                    val low = value.and(one.shiftLeft(size).subtract(one))
                    if (low.testBit(size - 1)) low.subtract(one.shiftLeft(size)) else low
                }
                checkBinary(machine, words, 0x0b, amount, value, extend)
            }
        }
        keccakVectors()
    }

    private fun checkPair(m: U256, w: LongArray, a: BigInteger, b: BigInteger, modulus: BigInteger) {
        checkBinary(m, w, 0x01, a, b, a + b)
        checkBinary(m, w, 0x02, a, b, a * b)
        checkBinary(m, w, 0x03, a, b, a - b)
        checkBinary(m, w, 0x04, a, b, if (b == zero) zero else a / b)
        checkBinary(m, w, 0x05, a, b, if (b == zero) zero else signed(a) / signed(b))
        checkBinary(m, w, 0x06, a, b, if (b == zero) zero else a % b)
        checkBinary(m, w, 0x07, a, b, if (b == zero) zero else signed(a) % signed(b))
        checkBinary(m, w, 0x0a, a, b, a.modPow(b, modulo))
        checkBinary(m, w, 0x10, a, b, bool(a < b))
        checkBinary(m, w, 0x11, a, b, bool(a > b))
        checkBinary(m, w, 0x12, a, b, bool(signed(a) < signed(b)))
        checkBinary(m, w, 0x13, a, b, bool(signed(a) > signed(b)))
        checkBinary(m, w, 0x14, a, b, bool(a == b))
        checkBinary(m, w, 0x16, a, b, a.and(b))
        checkBinary(m, w, 0x17, a, b, a.or(b))
        checkBinary(m, w, 0x18, a, b, a.xor(b))
        for (op in 0x08..0x09) {
            write(w, 0, modulus)
            write(w, 4, b)
            write(w, 8, a)
            m.ternary(op, w, 8, 4, 0)
            val expected = if (modulus == zero) zero else (if (op == 8) a + b else a * b) % modulus
            check(read(w, 0) == expected) { "op=$op a=$a b=$b modulus=$modulus" }
        }
        for (op in listOf(0x15, 0x19, 0x1e)) {
            write(w, 4, a)
            m.unary(op, w, 4)
            val expected = when (op) {
                0x15 -> bool(a == zero)
                0x19 -> a.xor(mask)
                else -> BigInteger.valueOf((256 - a.bitLength()).toLong())
            }
            check(read(w, 4) == expected)
        }
    }

    private fun checkBinary(m: U256, w: LongArray, op: Int, a: BigInteger, b: BigInteger, want: BigInteger) {
        write(w, 8, a)
        write(w, 4, b)
        m.binary(op, w, 8, 4)
        val result = read(w, 4)
        check(result == want.and(mask)) { "op=$op a=$a b=$b want=${want.and(mask)} got=$result" }
    }

    private fun write(w: LongArray, at: Int, n: BigInteger) {
        for (i in 0..3) w[at + i] = n.shiftRight(64 * i).toLong()
    }

    private fun read(w: LongArray, at: Int): BigInteger {
        val bytes = ByteArray(32) { i -> (w[at + 3 - i / 8] ushr (56 - 8 * (i % 8))).toByte() }
        return BigInteger(1, bytes)
    }

    private fun signed(value: BigInteger): BigInteger = if (value.testBit(255)) value - modulo else value

    private fun bool(value: Boolean): BigInteger = if (value) one else zero

    private fun keccakVectors() {
        val hash = Keccak()
        val word = LongArray(6)
        val digest = ByteArray(34)
        val vectors = listOf(
            byteArrayOf() to "c5d2460186f7233c927e7db2dcc703c0e500b653ca82273b7bfad8045d85a470",
            "abc".toByteArray() to "4e03657aea45a94fc7d47ba826c8d667c0d1e6e33a64a036ec44f58fa12d6c45",
            ByteArray(32) to "290decd9548b62a8d60345a988386fc84ba6bc95484008f6362f93160ef3e563",
            ByteArray(64) to "ad3228b676f7d3cd4284a5443f17f1962b36e491b30a40b2405849e597ba5fb5",
            // KeccakDigestTest.digests256 in Bouncy Castle.
            ByteArray(65536) { 0x61 } to "0047a916daa1f92130d870b542e22d3108444f5a7e4429f05762fb647e6ed9ed"
        )
        for ((message, expected) in vectors) {
            val input = byteArrayOf(99) + message + byteArrayOf(49)
            hash.hash(input, 1, message.size, word, 1)
            hash.hash(input, 1, message.size, digest, 1)
            val number = BigInteger(expected, 16)
            check(read(word, 1) == number) { "Keccak word size=${message.size}" }
            check(BigInteger(1, digest.copyOfRange(1, 33)) == number) { "Keccak bytes size=${message.size}" }
        }
    }
}
