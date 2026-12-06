package evm

import java.lang.Long.compareUnsigned
import java.lang.Long.numberOfLeadingZeros

private const val MASK32 = 0xffff_ffffL
private const val RADIX = 0x1_0000_0000L

/** Scratch belongs to a single worker. EVM words use four least-significant-first limbs. */
class U256 {
    private val wide = LongArray(8)
    private val base = LongArray(4)
    private val product = LongArray(4)
    private val modulus = LongArray(4)
    // Normalized dividend, divisor and quotient digits for Knuth D in radix 2^32.
    private val u = LongArray(17)
    private val v = LongArray(8)
    private val q = LongArray(16)

    fun unary(op: Int, words: LongArray, top: Int) {
        when (op) {
            0x15 -> small(words, top, if (bits(words, top) == 0) 1 else 0)
            0x19 -> for (i in 0..3) words[top + i] = words[top + i].inv()
            0x1e -> small(words, top, (256 - bits(words, top)).toLong())
            else -> throw IllegalArgumentException("unary opcode")
        }
    }

    fun binary(op: Int, words: LongArray, top: Int, next: Int) {
        when (op) {
            0x01 -> add(words, top, next, words, next)
            0x02 -> {
                multiplyWord(words, top, words, next, words, next)
            }
            0x03 -> subtract(words, top, next)
            in 0x04..0x07 -> divide(op, words, top, next)
            0x0a -> power(words, top, next)
            0x0b -> signExtend(words, top, next)
            in 0x10..0x14 -> {
                val order = compare(words, top, next, op == 0x12 || op == 0x13)
                val truth = when (op) {
                    0x10, 0x12 -> order < 0
                    0x11, 0x13 -> order > 0
                    else -> order == 0
                }
                small(words, next, if (truth) 1 else 0)
            }
            0x16 -> for (i in 0..3) words[next + i] = words[top + i] and words[next + i]
            0x17 -> for (i in 0..3) words[next + i] = words[top + i] or words[next + i]
            0x18 -> for (i in 0..3) words[next + i] = words[top + i] xor words[next + i]
            0x1a -> {
                val index = limit(words, top)
                val byte = if (index >= 32) 0L
                    else (words[next + 3 - (index ushr 3)] ushr (8 * (7 - (index and 7)))) and 255L
                small(words, next, byte)
            }
            in 0x1b..0x1d -> shift(op, words, top, next)
            else -> throw IllegalArgumentException("binary opcode")
        }
    }

    fun ternary(op: Int, words: LongArray, top: Int, next: Int, third: Int) {
        if (bits(words, third) == 0) {
            small(words, third, 0)
            return
        }
        val limbs = when (op) {
            0x08 -> {
                wide[4] = add(words, top, next, wide, 0)
                5
            }
            0x09 -> {
                multiply(words, top, words, next, wide, 8)
                8
            }
            else -> throw IllegalArgumentException("ternary opcode")
        }
        if ((words[third + 1] or words[third + 2] or words[third + 3]) == 0L)
            divByLimb(wide, limbs, words[third], words, third, true)
        else divRem(wide, limbs, words, third, words, third, true)
    }

    private fun power(words: LongArray, top: Int, next: Int) {
        val count = bits(words, next)
        copy(words, top, base, 0)
        small(wide, 0, 1)
        for (i in 0 until count) {
            if ((words[next + (i ushr 6)] ushr (i and 63)) and 1L != 0L) {
                multiplyWord(wide, 0, base, 0, product, 0)
                copy(product, 0, wide, 0)
            }
            if (i + 1 < count) {
                multiplyWord(base, 0, base, 0, product, 0)
                copy(product, 0, base, 0)
            }
        }
        copy(wide, 0, words, next)
    }

    private fun divide(op: Int, words: LongArray, top: Int, next: Int) {
        val remainder = op == 0x06 || op == 0x07
        if (bits(words, next) == 0) return // Divisor and result share the same slot.
        val signed = op == 0x05 || op == 0x07
        val leftNegative = signed && words[top + 3] < 0
        val rightNegative = signed && words[next + 3] < 0
        if (!leftNegative && !rightNegative &&
            (words[top + 1] or words[top + 2] or words[top + 3] or
                words[next + 1] or words[next + 2] or words[next + 3]) == 0L) {
            val quotient = udiv(words[top], words[next])
            words[next] = if (remainder) words[top] - quotient * words[next] else quotient
            return
        }
        copy(words, top, wide, 0)
        copy(words, next, modulus, 0)
        if (leftNegative) negate(wide, 0)
        if (rightNegative) negate(modulus, 0)
        if ((modulus[1] or modulus[2] or modulus[3]) == 0L) divByLimb(wide, 4, modulus[0], words, next, remainder)
        else divRem(wide, 4, modulus, 0, words, next, remainder)
        if (leftNegative xor (!remainder && rightNegative)) negate(words, next)
    }

    /**
     * [limbs] 64-bit digits of [n] divided by one nonzero 64-bit digit. Each step is
     * a 128-by-64 division in two 32-bit halves (Hacker's Delight, divlu).
     */
    private fun divByLimb(n: LongArray, limbs: Int, d: Long, dst: LongArray, at: Int, remainder: Boolean) {
        val s = numberOfLeadingZeros(d)
        val v = d shl s
        val vn1 = v ushr 32
        val vn0 = v and MASK32
        var rem = 0L
        for (i in limbs - 1 downTo 0) {
            val u0 = n[i]
            var digit: Long
            if (rem == 0L && d > 0L && u0 >= 0L) {
                digit = u0 / d
                rem = u0 - digit * d
            } else if (rem == 0L && compareUnsigned(u0, d) < 0) {
                digit = 0L
                rem = u0
            } else {
                val un32 = if (s == 0) rem else (rem shl s) or (u0 ushr (64 - s))
                val un10 = u0 shl s
                val un1 = un10 ushr 32
                val un0 = un10 and MASK32
                var q1 = udiv(un32, vn1)
                var rhat = un32 - q1 * vn1
                while (q1 >= RADIX || compareUnsigned(q1 * vn0, (rhat shl 32) or un1) > 0) {
                    q1--
                    rhat += vn1
                    if (rhat >= RADIX) break
                }
                val un21 = (un32 shl 32) + un1 - q1 * v
                var q0 = udiv(un21, vn1)
                rhat = un21 - q0 * vn1
                while (q0 >= RADIX || compareUnsigned(q0 * vn0, (rhat shl 32) or un0) > 0) {
                    q0--
                    rhat += vn1
                    if (rhat >= RADIX) break
                }
                rem = ((un21 shl 32) + un0 - q0 * v) ushr s
                digit = (q1 shl 32) + q0
            }
            if (i < 4) q[i] = digit
        }
        if (remainder) small(dst, at, rem)
        else {
            dst[at] = q[0]; dst[at + 1] = q[1]; dst[at + 2] = q[2]; dst[at + 3] = q[3]
        }
    }

    private fun divRem(n: LongArray, limbs: Int, d: LongArray, di: Int, dst: LongArray, at: Int, remainder: Boolean) {
        for (i in 0 until limbs) {
            u[2 * i] = n[i] and MASK32
            u[2 * i + 1] = n[i] ushr 32
        }
        for (i in 0..3) {
            v[2 * i] = d[di + i] and MASK32
            v[2 * i + 1] = d[di + i] ushr 32
        }
        var un = limbs * 2
        var vn = 8
        while (un > 0 && u[un - 1] == 0L) un--
        while (v[vn - 1] == 0L) vn-- // Caller checked for a nonzero divisor.
        if (un < vn) {
            if (remainder) copy(n, 0, dst, at) else small(dst, at, 0)
            return
        }
        if (vn == 1) {
            var rem = 0L
            for (i in un - 1 downTo 0) {
                val numerator = (rem shl 32) or u[i]
                val digit = udiv(numerator, v[0])
                q[i] = digit
                rem = numerator - digit * v[0]
            }
            if (remainder) small(dst, at, rem) else pack(q, un, dst, at)
            return
        }

        // Set the high bit of the top divisor digit so each trial digit needs at most two corrections.
        val shift = numberOfLeadingZeros(v[vn - 1]) - 32
        normalize(v, vn, shift)
        u[un] = normalize(u, un, shift)
        val high = v[vn - 1]
        for (j in un - vn downTo 0) {
            val hi = u[j + vn]
            val lo = u[j + vn - 1]
            val numerator = (hi shl 32) or lo
            var guess = if (hi == high) MASK32 else udiv(numerator, high)
            var rem = if (hi == high) lo + high else numerator - guess * high
            while (rem < RADIX && compareUnsigned(guess * v[vn - 2], (rem shl 32) or u[j + vn - 2]) > 0) {
                guess--
                rem += high
            }
            var borrow = 0L
            for (i in 0 until vn) {
                val term = guess * v[i] + borrow
                val difference = u[j + i] - (term and MASK32)
                u[j + i] = difference and MASK32
                borrow = (term ushr 32) + (difference ushr 63)
            }
            val difference = hi - borrow
            u[j + vn] = difference and MASK32
            if (difference < 0) {
                guess--
                var carry = 0L
                for (i in 0 until vn) {
                    val sum = u[j + i] + v[i] + carry
                    u[j + i] = sum and MASK32
                    carry = sum ushr 32
                }
                u[j + vn] = (u[j + vn] + carry) and MASK32
            }
            q[j] = guess
        }
        if (!remainder) {
            pack(q, un - vn + 1, dst, at)
        } else {
            if (shift != 0) {
                for (i in 0 until vn) {
                    val upper = if (i + 1 == vn) 0 else u[i + 1]
                    u[i] = ((u[i] ushr shift) or (upper shl (32 - shift))) and MASK32
                }
            }
            pack(u, vn, dst, at)
        }
    }

    /** Divides the word at [at] by a constant in 1 until 2^31, one 32-bit digit per step. */
    fun divSmall(w: LongArray, at: Int, k: Long) {
        var rem = 0L
        for (i in 3 downTo 0) {
            val limb = w[at + i]
            val high = (rem shl 32) or (limb ushr 32)
            val qh = high / k
            rem = high - qh * k
            val low = (rem shl 32) or (limb and MASK32)
            val ql = low / k
            rem = low - ql * k
            w[at + i] = (qh shl 32) or ql
        }
    }

    private fun normalize(a: LongArray, count: Int, shift: Int): Long {
        var carry = 0L
        for (i in 0 until count) {
            val digit = (a[i] shl shift) or carry
            a[i] = digit and MASK32
            carry = digit ushr 32
        }
        return carry
    }

    private fun pack(a: LongArray, count: Int, dst: LongArray, at: Int) {
        for (i in 0..3) {
            val lo = if (i * 2 < count) a[i * 2] else 0L
            val hi = if (i * 2 + 1 < count) a[i * 2 + 1] else 0L
            dst[at + i] = lo or (hi shl 32)
        }
    }

    // Truncated Comba product. Inputs may alias the output.
    private fun multiplyWord(a: LongArray, ai: Int, b: LongArray, bi: Int, out: LongArray, at: Int) {
        val a0 = a[ai]
        val a1 = a[ai + 1]
        val a2 = a[ai + 2]
        val a3 = a[ai + 3]
        val b0 = b[bi]
        val b1 = b[bi + 1]
        val b2 = b[bi + 2]
        val b3 = b[bi + 3]
        val hi00 = mulHighUnsigned(a0, b0)
        out[at] = a0 * b0
        if ((a1 or a2 or a3 or b1 or b2 or b3) == 0L) {
            out[at + 1] = hi00
            out[at + 2] = 0L
            out[at + 3] = 0L
            return
        }
        val cross = hi00 + a0 * b1
        val col1 = cross + a1 * b0
        val carry1 = carry(cross, hi00) + carry(col1, cross)
        val step0 = carry1 + mulHighUnsigned(a0, b1)
        val step1 = step0 + mulHighUnsigned(a1, b0)
        val step2 = step1 + a0 * b2
        val step3 = step2 + a1 * b1
        val col2 = step3 + a2 * b0
        val carry2 = carry(step0, carry1) + carry(step1, step0) + carry(step2, step1) +
            carry(step3, step2) + carry(col2, step3)
        out[at + 1] = col1
        out[at + 2] = col2
        out[at + 3] = carry2 + mulHighUnsigned(a0, b2) + mulHighUnsigned(a1, b1) + mulHighUnsigned(a2, b0) +
            a0 * b3 + a1 * b2 + a2 * b1 + a3 * b0
    }

    private fun carry(sum: Long, operand: Long): Long = if (compareUnsigned(sum, operand) < 0) 1L else 0L

    private fun multiply(a: LongArray, ai: Int, b: LongArray, bi: Int, out: LongArray, limbs: Int) {
        var c0 = 0L
        var c1 = 0L
        for (k in 0 until limbs) {
            var c2 = 0L
            for (i in maxOf(0, k - 3)..minOf(k, 3)) {
                val left = a[ai + i]
                val right = b[bi + k - i]
                val lo = left * right
                c0 += lo
                if (k + 1 < limbs) {
                    val hi = mulHighUnsigned(left, right)
                    val added = c1 + hi
                    if (compareUnsigned(added, c1) < 0) c2++
                    c1 = added
                    if (compareUnsigned(c0, lo) < 0) {
                        c1++
                        if (c1 == 0L) c2++
                    }
                }
            }
            out[k] = c0
            c0 = c1
            c1 = c2
        }
    }

    private fun add(w: LongArray, a: Int, b: Int, dst: LongArray, at: Int): Long {
        var carry = 0L
        for (i in 0..3) {
            val left = w[a + i]
            val sum = left + w[b + i]
            dst[at + i] = sum + carry
            carry = if (compareUnsigned(sum, left) < 0 || (carry == 1L && sum == -1L)) 1 else 0
        }
        return carry
    }

    private fun subtract(w: LongArray, a: Int, b: Int) {
        var borrow = 0L
        for (i in 0..3) {
            val left = w[a + i]
            val right = w[b + i]
            w[b + i] = left - right - borrow
            borrow = if (compareUnsigned(left, right) < 0 || (left == right && borrow != 0L)) 1 else 0
        }
    }

    private fun negate(w: LongArray, at: Int) {
        var carry = 1L
        for (i in 0..3) {
            val neg = w[at + i].inv() + carry
            w[at + i] = neg
            if (neg != 0L) carry = 0L
        }
    }

    private fun compare(w: LongArray, a: Int, b: Int, signed: Boolean): Int {
        for (i in 3 downTo 0) {
            val left = w[a + i]
            val right = w[b + i]
            if (left != right) return if (signed && i == 3) left.compareTo(right) else compareUnsigned(left, right)
        }
        return 0
    }

    private fun signExtend(w: LongArray, top: Int, at: Int) {
        val byte = limit(w, top)
        if (byte >= 31) return
        val limb = byte ushr 3
        val shift = 8 * (7 - (byte and 7))
        val extended = (w[at + limb] shl shift) shr shift
        w[at + limb] = extended
        for (i in limb + 1..3) w[at + i] = extended shr 63
    }

    private fun shift(op: Int, w: LongArray, top: Int, at: Int) {
        val amount = limit(w, top)
        val whole = amount ushr 6
        val bits = amount and 63
        if (op == 0x1b) {
            for (i in 3 downTo 0) {
                val j = i - whole
                val lo = if (j >= 0) w[at + j] shl bits else 0L
                val carry = if (j > 0 && bits != 0) w[at + j - 1] ushr (64 - bits) else 0L
                w[at + i] = lo or carry
            }
        } else {
            val fill = if (op == 0x1d) w[at + 3] shr 63 else 0L
            for (i in 0..3) {
                val j = i + whole
                val lo = if (j < 4) w[at + j] else fill
                val hi = if (j + 1 < 4) w[at + j + 1] else fill
                w[at + i] = if (bits == 0) lo else (lo ushr bits) or (hi shl (64 - bits))
            }
        }
    }

    private fun limit(w: LongArray, at: Int): Int {
        val lo = w[at]
        return if ((w[at + 1] or w[at + 2] or w[at + 3]) == 0L && lo in 0..255L) lo.toInt() else 256
    }

    private fun small(w: LongArray, at: Int, value: Long) {
        w[at] = value
        w[at + 1] = 0
        w[at + 2] = 0
        w[at + 3] = 0
    }

    private fun copy(from: LongArray, i: Int, to: LongArray, j: Int) {
        to[j] = from[i]; to[j + 1] = from[i + 1]; to[j + 2] = from[i + 2]; to[j + 3] = from[i + 3]
    }

    companion object {
        fun bits(w: LongArray, at: Int): Int {
            for (i in 3 downTo 0) {
                if (w[at + i] != 0L) return 64 * (i + 1) - numberOfLeadingZeros(w[at + i])
            }
            return 0
        }

        /**
         * Unsigned quotient. `Long.divideUnsigned` allocates BigIntegers for dividends
         * of 2^63 and above on the OpenJDK 8 class library that Android 8 through 13 ship.
         */
        fun udiv(n: Long, d: Long): Long {
            if (d < 0) return if (compareUnsigned(n, d) < 0) 0 else 1
            if (n >= 0) return n / d
            val q = ((n ushr 1) / d) shl 1
            return if (compareUnsigned(n - q * d, d) >= 0) q + 1 else q
        }

        fun mulHighUnsigned(x: Long, y: Long): Long {
            val x0 = x and MASK32
            val x1 = x ushr 32
            val y0 = y and MASK32
            val y1 = y ushr 32
            val mid = x1 * y0 + ((x0 * y0) ushr 32)
            return x1 * y1 + (mid ushr 32) + (((mid and MASK32) + x0 * y1) ushr 32)
        }
    }
}
